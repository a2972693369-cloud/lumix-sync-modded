package com.lumixmonitor.lumix

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Цикл получения 帧 liveview.
 *
 * Повторяет правила, выверенные на практике в референсе:
 *  - **один 帧 в полёте**: новый 帧 не запрашивается, пока не пришёл предыдущий,
 *    иначе на медленном USB запросы накапливаются и поток разваливается;
 *  - **декодирование вне критического пути**: захват и декодирование идут в разных
 *    потоках, поэтому JPEG-декодирование перекрывается с передачей по USB;
 *  - **новейший 帧 побеждает**: если декодирование отстаёт, старый неразобранный
 *    帧 выбрасывается, а не ставится в очередь;
 *  - **暂停 при пустом кадре**: DeviceBusy — норма (камера занята автофокусом),
 *    поэтому цикл отступает, а не крутится вхолостую.
 */
class LiveviewLoop(
    private val camera: LumixCamera,
    private val onFrame: (Bitmap, LiveviewFrame) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val onStopped: (Boolean) -> Unit = {},
    /** Вызывается, когда перезапуск передачи уже не помогает: нужен полный переподключ. */
    private val onDead: () -> Unit = {},
) {
    @Volatile
    private var running = false

    private var grabThread: Thread? = null
    private var decodeThread: Thread? = null
    private val slot = LatestSlot<LiveviewFrame>()
    private val mainHandler = Handler(Looper.getMainLooper())

    val isRunning: Boolean get() = running

    fun start() {
        if (running) return
        running = true

        grabThread = Thread({ grabLoop() }, "lumix-liveview-grab").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
        decodeThread = Thread({ decodeLoop() }, "lumix-liveview-decode").apply {
            start()
        }
    }

    /**
     * Останавливает цикл.
     *
     * @param join ждать выхода потоков. Нужно перед сменой режима liveview: иначе
     *   незавершённое чтение кадра перехватит ответ камеры на следующую команду.
     *   С join нельзя вызывать / главного потока — заблокирует интерфейс.
     */
    fun stop(join: Boolean = false) {
        if (!running) return
        running = false
        slot.close()
        grabThread?.interrupt()
        decodeThread?.interrupt()
        if (join) {
            try {
                grabThread?.join(STOP_JOIN_MS)
            } catch (_: InterruptedException) {
                // штатная остановка
            }
            try {
                decodeThread?.join(STOP_JOIN_MS)
            } catch (_: InterruptedException) {
                // штатная остановка
            }
        }
        grabThread = null
        decodeThread = null
    }

    private fun grabLoop() {
        var emptyStreak = 0
        var stallRestarts = 0
        var errorStreak = 0
        try {
            while (running) {
                val frame = try {
                    camera.getLiveviewImage()
                } catch (t: Throwable) {
                    if (running) {
                        errorStreak += 1
                        Log.w(TAG, "取帧出错（$errorStreak/$MAX_ERROR_STREAK）", t)
                        postError(t)
                        // Одиночный сбой (таймаут, занятая камера) не должен
                        // убивать поток: иначе картинка замирает навсегда и
                        // помогает только переподключение. Сдаёмся только
                        // после серии подряд.
                        if (errorStreak < MAX_ERROR_STREAK) {
                            try {
                                Thread.sleep(ERROR_BACKOFF_MS)
                            } catch (_: InterruptedException) {
                                break
                            }
                            continue
                        }
                    }
                    break
                }
                errorStreak = 0

                if (frame != null) {
                    emptyStreak = 0
                    stallRestarts = 0
                    slot.offer(frame)
                    // Паузы 无: тянем так быстро, как позволяет USB.
                } else {
                    emptyStreak += 1
                    // Долгая тишина — камера перестала отдавать кадры.
                    // Просим передачу заново, иначе картинка замирает навсегда.
                    if (emptyStreak == STALL_FRAMES) {
                        stallRestarts += 1
                        if (stallRestarts >= STALL_RESTARTS_MAX) {
                            // Повторный startLiveview не помогает: канал PTP уже
                            // разрушен (типично после смены режима или сна
                            // камеры). Лечится только полным переподключением.
                            Log.w(TAG, "重启取景无效 — 需要重新连接")
                            mainHandler.post { onDead() }
                            break
                        }
                        Log.w(TAG, "帧不再到达 — 重新请求取景")
                        try {
                            camera.startLiveview()
                        } catch (t: Throwable) {
                            Log.w(TAG, "重启取景失败", t)
                        }
                    }
                    // 相机 занята — отступаем, чтобы не забивать шину.
                    Thread.sleep(BACKOFF_MS)
                }
            }
        } catch (_: InterruptedException) {
            // штатная остановка
        } finally {
            slot.close()
            // unexpected = true, если поток завершился сам (ошибка/зависание),
            // а не по команде stop(). Это позволяет ViewModel отличить
            // «пользователь отключил» от «поток умер» и переподключиться только
            // во втором случае.
            val unexpected = running
            mainHandler.post { onStopped(unexpected) }
        }
    }

    private fun decodeLoop() {
        try {
            while (true) {
                val frame = slot.take() ?: break
                // Без inBitmap: кадр живёт в интерфейсе и в анализе, а повторное
                // использование того же объекта дало бы «рваную» картинку.
                val bitmap = try {
                    BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size)
                } catch (t: Throwable) {
                    Log.w(TAG, "帧解码失败", t)
                    null
                }

                if (bitmap != null) {
                    mainHandler.post { onFrame(bitmap, frame) }
                }
            }
        } catch (_: InterruptedException) {
            // штатная остановка
        }
    }

    private fun postError(t: Throwable) {
        mainHandler.post { onError(t) }
    }

    companion object {
        private const val TAG = "LiveviewLoop"

        /** Пауза при пустом кадре: камера занята. */
        private const val BACKOFF_MS = 200L

        /** Сколько ждать выхода потоков при остановке с join. */
        private const val STOP_JOIN_MS = 2_500L

        /** Сколько пустых 帧 подряд считаем зависанием передачи (~3 с). */
        private const val STALL_FRAMES = 15

        /** Сколько подряд ошибок получения кадра терпим, прежде чем сдаться. */
        private const val MAX_ERROR_STREAK = 6

        /** Пауза после ошибки получения кадра. */
        private const val ERROR_BACKOFF_MS = 250L

        /**
         * Сколько раз подряд разрешено «оживлять» передачу командой startLiveview.
         * Дальше считается, что канал мёртв, и приложение переподключается целиком.
         */
        private const val STALL_RESTARTS_MAX = 3
    }
}

/**
 * Ячейка на один элемент, где новый элемент вытесняет старый.
 * Нужна, чтобы декодировщик всегда получал самый свежий 帧 и не копил очередь.
 */
private class LatestSlot<T> {
    private val lock = java.lang.Object()
    private var value: T? = null
    private var closed = false

    fun offer(item: T) {
        synchronized(lock) {
            value = item
            lock.notifyAll()
        }
    }

    /** @return элемент или null, если ячейка закрыта и пуста. */
    fun take(): T? {
        synchronized(lock) {
            while (value == null && !closed) {
                lock.wait()
            }
            val result = value
            value = null
            return result
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }
}
