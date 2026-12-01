package com.lumixmonitor.ptp

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock

/** Ответ PTP: код и параметры. */
class PtpResponse(
    val resCode: Int,
    val parameters: IntArray = IntArray(0),
) {
    val isOk: Boolean get() = resCode == PtpResponseCode.OK
}

/** Ответ PTP вместе с данными (фаза Data). */
class PtpDataResponse(
    val resCode: Int,
    val parameters: IntArray,
    val data: ByteArray,
)

/**
 * Транспорт PTP поверх USB bulk-эндпоинтов.
 *
 * Реализует последовательность инициализации, без которой камера не отвечает:
 * сброс автомата PTP запросом Device Reset Request, снятие halt с эндпоинтов,
 * чтение событий с interrupt-эндпоинта, проверку transaction ID с
 * ресинхронизацией и выравнивание запросов чтения до размера пакета.
 *
 * Все транзакции сериализованы: PTP не допускает перемешивания обмена.
 */
class PtpUsbTransport(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val endpointIn: UsbEndpoint,
    private val endpointOut: UsbEndpoint,
    private val endpointEvent: UsbEndpoint?,
) {
    private val ioLock = ReentrantLock(true)
    private var transactionCounter = SHARED_TRANSACTION_ID.get()

    @Volatile
    private var closed = false

    /** Буфер для чтения событий камеры. */
    private val eventBuffer = ByteArray(maxOf(endpointEvent?.maxPacketSize ?: 0, 1024))

    /** Поток, читающий события камеры с interrupt-эндпоинта. */
    private var eventThread: Thread? = null

    /** Асинхронный запрос чтения событий: его нужно отменять при закрытии. */
    @Volatile
    private var eventRequest: UsbRequest? = null

    /** Текущий способ чтения событий (см. startEventReader). */
    @Volatile
    private var eventMode = EventMode.BULK

    /** Когда последний раз приходило событие: по этому счётчику переключается режим. */
    @Volatile
    private var lastEventAtMs = System.currentTimeMillis()

    /** Сколько раз подряд не удалась запись в bulk-OUT. */
    @Volatile
    private var writeFailureStreak = 0

    private enum class EventMode { BULK, REQUEST, OFF }

    /**
     * Подробная запись обмена. 画幅ы liveview идут десятками в секунду, и
     * писать про каждый — значит забить журнал и нагрузить ввод-вывод.
     */
    private var verboseTransactions = true

    private var liveviewFrames = 0

    /** Слушатель асинхронных событий камеры. */
    var eventListener: ((PtpContainer) -> Unit)? = null

    val isOpen: Boolean get() = !closed

    // ------------------------------------------------------------- инициализация

    /**
     * Инициализация USB-уровня. Вызывать после claimInterface и до первой команды.
     */
    fun setup() {
        logDeviceDescriptor()

        if (MINIMAL_SETUP) {
            // v3: без Device Reset Request (0x66) и без clearHalt — они мешали
            // свежему подключению. Поток событий ВКЛЮЧЁН: камеру нужно читать,
            // иначе её interrupt-буфер заполняется и liveview замирает.
            PtpLog.add("最简路径：不发送 0x66、不清除 halt、启用事件线程")
            if (endpointEvent == null) {
                PtpLog.add("缺少 interrupt 端点：无法获取相机事件")
            } else {
                startEventReader()
            }
            settle(SETTLE_AFTER_OPEN_MS, "相机打开之后")
            return
        }

        // "Device Reset Request" (bRequest 0x66) — сброс PTP-автомата камеры.
        //
        // Рабочий референс делает его после usb.reset() (полной пересборки
        // USB-устройства), которой в Android 无. Ранее он был убран по
        // ошибочному подозрению, что «вешает» камеру; на деле отказы вызывали
        // неверный номер транзакции и команда до открытия сессии. Без 0x66
        // камера, прошедшая через несколько неудачных сессий, остаётся с
        // «грязным» состоянием PTP-автомата: принимает команду OpenSession, но
        // не отвечает на неё (при этом шлёт на interrupt heartbeat 0xC101).
        val resetResult = connection.controlTransfer(
            REQUEST_TYPE_CLASS_INTERFACE,
            DEVICE_RESET_REQUEST,
            0,
            usbInterface.id,
            null,
            0,
            CONTROL_TIMEOUT_MS,
        )
        PtpLog.add("Device Reset Request (0x66) -> $resetResult")

        // Снятие halt с эндпоинтов: лечит застрявший эндпоинт после прошлой
        // неудачной сессии.
        clearHalt(endpointOut.address, "OUT")
        clearHalt(endpointIn.address, "IN")

        // Поток событий запускается до паузы и до первой команды: камера шлёт
        // события сразу после захвата интерфейса, и их надо забирать непрерывно,
        // иначе буфер interrupt-эндпоинта забивается и камера перестаёт отвечать.
        if (endpointEvent == null) {
            PtpLog.add("缺少 interrupt 端点：无法获取相机事件")
        } else if (EVENT_READER_ENABLED) {
            startEventReader()
        } else {
            PtpLog.add("事件读取已关闭（实验：检查与 bulk-IN 的竞争）")
        }

        // Пауза после сброса: камере нужно время, чтобы снова начать слушать
        // команды. Заменяет собой usb.reset() / референса, которого в Android
        // 无.
        settle(SETTLE_AFTER_OPEN_MS, "相机复位之后")
    }

    /**
     * Снимает halt с эндпоинта.
     *
     * В Android 无 публичного clearHalt, поэтому используется стандартный
     * control-запрос CLEAR_FEATURE(ENDPOINT_HALT): requestType 0x02 —
     * host-to-device, standard, получатель endpoint; request 0x01; value 0;
     * index — адрес эндпоинта.
     */
    private fun clearHalt(endpointAddress: Int, label: String) {
        val result = connection.controlTransfer(
            REQUEST_TYPE_STANDARD_ENDPOINT,
            CLEAR_FEATURE,
            FEATURE_ENDPOINT_HALT,
            endpointAddress,
            null,
            0,
            CONTROL_TIMEOUT_MS,
        )
        PtpLog.add("clearHalt($label 0x%02X) -> %d".format(endpointAddress, result))
    }

    /**
     * Пауза, которую нужно выдержать, прежде чем камера снова примет команду.
     * Прерывание — штатный выход при закрытии, а не ошибка.
     */
    private fun settle(millis: Long, what: String) {
        PtpLog.add("暂停 $millis 毫秒 $what")
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun logDeviceDescriptor() {        PtpLog.add(
            "USB 设备：VID=0x%04X PID=0x%04X 接口类数=%d"
                .format(device.vendorId, device.productId, device.interfaceCount),
        )
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            PtpLog.add(
                "  接口 $i: class=${iface.interfaceClass} " +
                    "subclass=${iface.interfaceSubclass} protocol=${iface.interfaceProtocol} " +
                    "端点数=${iface.endpointCount}",
            )
            for (j in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(j)
                PtpLog.add(
                    "    端点 0x%02X 类型=%d 方向=%d maxPacket=%d"
                        .format(ep.address, ep.type, ep.direction, ep.maxPacketSize),
                )
            }
        }
        PtpLog.add(
            "已选用：IN=0x%02X OUT=0x%02X EVENT=%s".format(
                endpointIn.address,
                endpointOut.address,
                endpointEvent?.let { "0x%02X".format(it.address) } ?: "无",
            ),
        )
    }

    /**
     * Канал событий: способ чтения выбирается в рантайме.
     *
     * Практика на живых устройствах противоречива:
     *  - interrupt-эндпоинт по спецификации читается асинхронным запросом
     *    (UsbRequest), но на части хостов постоянно висящий асинхронный запрос
     *    ломает синхронную запись в bulk-OUT — bulkTransfer мгновенно
     *    возвращает -1, и ни одна команда не уходит;
     *  - bulkTransfer по interrupt-эндпоинту, наоборот, на части хостов вообще
     *    не даёт событий, и буфер камеры переполняется.
     *
     * Поэтому режим переключается сам:
     *   BULK    — по умолчанию (так работает рабочий референс);
     *   REQUEST — если 5 секунд не пришло ни одного события;
     *   OFF     — если запись в bulk-OUT трижды подряд провалилась: перестаём
     *             читать события совсем, лишь бы команды проходили.
     * Каждый переход пишется в журнал, так что по логу видно, что произошло.
     */
    private fun startEventReader() {
        val endpoint = endpointEvent ?: return

        eventThread = Thread({
            // Всё тело потока под try/catch: необработанное исключение в фоновом
            // потоке убивает процесс целиком, а этого допускать нельзя.
            try {
                PtpLog.add("事件线程已启动（模式：bulk）")
                eventLoop(endpoint)
            } catch (t: Throwable) {
                PtpLog.add("事件线程结束：$t")
            }
            PtpLog.add("事件线程已停止")
        }, "lumix-ptp-events").apply { isDaemon = true }
        eventThread?.start()
    }

    /**
     * Цикл чтения событий — только bulkTransfer.
     *
     * Асинхронный UsbRequest убран совсем: на живом устройстве висящий
     * асинхронный запрос приводит к тому, что синхронная запись в bulk-OUT
     * начинает мгновенно возвращать -1, и камера перестаёт принимать команды.
     * Именно так выглядел отказ в журнале:
     *   «bulk 5 秒无事件 — 改用 UsbRequest» → через 2 секунды «写入：中断于 0 / 16».
     * Поэтому способ чтения больше не меняется на ходу; выключить события можно
     * только вручную (диагностический переключатель).
     */
    private fun eventLoop(endpoint: UsbEndpoint) {
        try {
            while (!closed) {
                if (eventMode == EventMode.OFF) {
                    Thread.sleep(EVENT_POLL_PAUSE_MS * 5)
                    continue
                }
                val read = try {
                    connection.bulkTransfer(
                        endpoint, eventBuffer, eventBuffer.size, EVENT_TIMEOUT_MS,
                    )
                } catch (t: Throwable) {
                    if (!closed) PtpLog.add("事件：读取错误 ${t.message}")
                    -1
                }
                if (read >= PtpContainer.HEADER_SIZE) {
                    deliverEvent(eventBuffer, read)
                } else {
                    Thread.sleep(EVENT_POLL_PAUSE_MS)
                }
            }
        } catch (_: InterruptedException) {
            // штатная остановка
        } catch (t: Throwable) {
            PtpLog.add("事件循环结束：$t")
        } finally {
            eventRequest = null
        }
    }

    /**
     * Принудительно включает или выключает чтение событий.
     *
     * Нужно для диагностики на устройствах, где асинхронное чтение событий
     * конфликтует с записью в bulk-OUT: если с выключенным чтением команды
     * проходят, а с включённым — нет, причина именно в этом.
     */
    fun setEventReading(enabled: Boolean) {
        eventMode = if (enabled) EventMode.BULK else EventMode.OFF
        lastEventAtMs = System.currentTimeMillis()
        try {
            if (!enabled) eventRequest?.cancel()
        } catch (_: Throwable) {
            // запрос мог быть уже завершён
        }
        PtpLog.add(if (enabled) "事件读取：手动开启" else "事件读取：手动关闭")
    }

    /**
     * Последняя попытка оживить канал, который остался «застрявшим» от прошлого
     * запуска приложения.
     *
     * Если приложение закрыли, не закрыв сессию, камера остаётся с открытой
     * сессией и остановленным bulk-OUT: следующая запись возвращает -1 сразу,
     * сколько ни снимай halt. Тут отправляется вендорский «Device Reset Request»
     * (bRequest 0x66) — сброс PTP-автомата камеры, после которого она снова
     * принимает команды.
     */
    fun recoverLink(): Boolean {
        PtpLog.add("尝试恢复链路：Device Reset (0x66) + clearHalt")
        val result = try {
            connection.controlTransfer(
                REQUEST_TYPE_CLASS_INTERFACE,
                DEVICE_RESET_REQUEST,
                0,
                usbInterface.id,
                null,
                0,
                RECOVERY_CONTROL_TIMEOUT_MS,
            )
        } catch (t: Throwable) {
            PtpLog.add("Device Reset (0x66) 失败：${t.message}")
            -1
        }
        clearHalt(endpointOut.address, "OUT")
        clearHalt(endpointIn.address, "IN")
        writeFailureStreak = 0
        eventMode = EventMode.BULK
        transactionCounter = SHARED_TRANSACTION_ID.get()
        try {
            Thread.sleep(RECOVERY_SETTLE_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        PtpLog.add("Device Reset (0x66) -> $result")
        return result >= 0
    }

    /**
     * Реакция на неудачную запись в bulk-OUT.
     *
     * Три подряд проваленные попытки — достаточный повод считать, что виноват
     * висящий асинхронный запрос на interrupt-эндпоинте. Тогда события
     * отключаются совсем: команды важнее, а интерфейс всё равно показывает
     * состояние по опросу.
     */
    private fun onWriteFailure() {
        writeFailureStreak += 1
        if (writeFailureStreak >= WRITE_FAILURES_BEFORE_EVENTS_OFF &&
            eventMode != EventMode.OFF
        ) {
            PtpLog.add("写入连续失败 — 关闭事件读取（兼容模式），让命令先通过")
            eventMode = EventMode.OFF
            try {
                eventRequest?.cancel()
            } catch (_: Throwable) {
                // запрос мог быть уже завершён
            }
        }
    }

    /** Разбирает контейнер события и отдаёт слушателю. */
    private fun deliverEvent(raw: ByteArray, length: Int) {
        lastEventAtMs = System.currentTimeMillis()
        try {
            val header = PtpContainer.parseHeader(raw)
            val payloadLength = (header.length - PtpContainer.HEADER_SIZE)
                .coerceIn(0, length - PtpContainer.HEADER_SIZE)
            val payload = raw.copyOfRange(
                PtpContainer.HEADER_SIZE,
                PtpContainer.HEADER_SIZE + payloadLength,
            )
            val container = PtpContainer(
                header.type, header.code, header.transactionId, payload,
            )
            PtpLog.add("事件 0x%04X tid=%d".format(container.code, container.transactionId))
            eventListener?.invoke(container)
        } catch (t: Throwable) {
            PtpLog.add("事件：无法解析（${t.message})")
        }
    }

    /**
     * Закрывает соединение.
     *
     * Порядок важен: сначала останавливается поток событий и ожидается его выход,
     * и только потом закрывается USB-соединение. 关闭 соединение, пока другой
     * поток внутри bulkTransfer, нельзя — это гонка на уровне USB-стека.
     * bulkTransfer не прерывается через interrupt, поэтому ожидание рассчитано
     * на его таймаут.
     */
    fun close() {
        if (closed) return
        closed = true

        // Отменяем ожидающий асинхронный запрос: requestWait() без этого висит
        // до прихода события или до закрытия соединения.
        try {
            eventRequest?.cancel()
        } catch (_: Throwable) {
            // запрос мог быть уже завершён
        }

        val thread = eventThread
        try {
            thread?.interrupt()
        } catch (_: Throwable) {
            // поток уже завершён
        }
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(EVENT_THREAD_JOIN_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        try {
            connection.releaseInterface(usbInterface)
        } catch (_: Throwable) {
            // интерфейс мог быть уже освобождён
        }
        connection.close()
    }

    // ----------------------------------------------------------------- операции

    /** Команда без данных: Command -> Response. */
    fun sendCommand(
        opcode: Int,
        parameters: IntArray = IntArray(0),
        expected: IntArray = intArrayOf(PtpResponseCode.OK),
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        readAttempts: Int = BULK_IN_READ_ATTEMPTS,
    ): PtpResponse {
        ioLock.lock()
        try {
            verboseTransactions = opcode != LIVEVIEW_IMAGE_OPCODE
            var attempt = 0
            var writeRetries = 0
            while (true) {
                attempt++
                val tid = nextTransactionId()
                try {
                    writeCommand(opcode, tid, parameters, timeoutMs)
                } catch (e: PtpWriteException) {
                    writeRetries++
                    if (writeRetries >= WRITE_ATTEMPTS) throw e
                    Thread.sleep(WRITE_RETRY_DELAY_MS)
                    continue
                }
                val container = waitBulkIn(tid, COMMAND_MAX_BYTES, timeoutMs, readAttempts)

                if (container.type != PtpContainerType.RESPONSE) {
                    throw PtpException(
                        "期望响应，实际收到类型 ${container.type}",
                    )
                }
                if (retryIfBusy(container.code, expected, attempt, opcode)) continue

                return PtpResponse(container.code, container.parameters())
            }
        } finally {
            ioLock.unlock()
        }
    }

    /** Команда с исходящими данными: Command -> Data -> Response. */
    fun sendData(
        opcode: Int,
        parameters: IntArray,
        payload: ByteArray,
        expected: IntArray = intArrayOf(PtpResponseCode.OK),
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        readAttempts: Int = BULK_IN_READ_ATTEMPTS,
    ): PtpResponse {
        ioLock.lock()
        try {
            verboseTransactions = opcode != LIVEVIEW_IMAGE_OPCODE
            var attempt = 0
            var writeRetries = 0
            while (true) {
                attempt++
                val tid = nextTransactionId()
                try {
                    writeCommand(opcode, tid, parameters, timeoutMs)
                    writeData(opcode, tid, payload, timeoutMs)
                } catch (e: PtpWriteException) {
                    writeRetries++
                    if (writeRetries >= WRITE_ATTEMPTS) throw e
                    Thread.sleep(WRITE_RETRY_DELAY_MS)
                    continue
                }
                val container = waitBulkIn(tid, COMMAND_MAX_BYTES, timeoutMs, readAttempts)

                if (container.type != PtpContainerType.RESPONSE) {
                    throw PtpException("期望响应，实际收到类型 ${container.type}")
                }
                if (retryIfBusy(container.code, expected, attempt, opcode)) continue

                return PtpResponse(container.code, container.parameters())
            }
        } finally {
            ioLock.unlock()
        }
    }

    /** Команда, возвращающая данные: Command -> Data -> Response. */
    fun receiveData(
        opcode: Int,
        parameters: IntArray = IntArray(0),
        expected: IntArray = intArrayOf(PtpResponseCode.OK),
        maxBytes: Int = DEFAULT_MAX_DATA_BYTES,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        readAttempts: Int = BULK_IN_READ_ATTEMPTS,
    ): PtpDataResponse {
        ioLock.lock()
        try {
            verboseTransactions = opcode != LIVEVIEW_IMAGE_OPCODE
            var attempt = 0
            var writeRetries = 0
            while (true) {
                attempt++
                val tid = nextTransactionId()
                try {
                    writeCommand(opcode, tid, parameters, timeoutMs)
                } catch (e: PtpWriteException) {
                    writeRetries++
                    if (writeRetries >= WRITE_ATTEMPTS) throw e
                    Thread.sleep(WRITE_RETRY_DELAY_MS)
                    continue
                }
                val first = waitBulkIn(tid, maxBytes, timeoutMs, readAttempts)

                // 相机 может ответить сразу, без фазы данных.
                if (first.type == PtpContainerType.RESPONSE) {
                    if (retryIfBusy(first.code, expected, attempt, opcode)) continue
                    return PtpDataResponse(first.code, first.parameters(), ByteArray(0))
                }

                if (first.type != PtpContainerType.DATA) {
                    throw PtpException("期望数据，实际收到类型 ${first.type}")
                }

                val second = waitBulkIn(tid, COMMAND_MAX_BYTES, timeoutMs, readAttempts)
                if (second.type != PtpContainerType.RESPONSE) {
                    throw PtpException("期望数据之后收到响应，实际收到 ${second.type}")
                }
                if (retryIfBusy(second.code, expected, attempt, opcode)) continue

                if (opcode == LIVEVIEW_IMAGE_OPCODE && second.code == PtpResponseCode.OK) {
                    liveviewFrames++
                    if (liveviewFrames == 1) {
                        PtpLog.add("首个取景帧：${first.payload.size} 字节")
                    } else if (liveviewFrames % 100 == 0) {
                        PtpLog.add("liveview: $liveviewFrames 帧")
                    }
                }
                return PtpDataResponse(second.code, second.parameters(), first.payload)
            }
        } finally {
            ioLock.unlock()
        }
    }

    /**
     * 相机 занята — это штатный ответ, а не ошибка: она в этот момент
     * может выполнять автофокус или запись. Ждём и повторяем.
     * @return true, если нужно повторить транзакцию.
     */
    private fun retryIfBusy(
        resCode: Int,
        expected: IntArray,
        attempt: Int,
        opcode: Int,
    ): Boolean {
        if (resCode != PtpResponseCode.DEVICE_BUSY) return false
        if (expected.contains(PtpResponseCode.DEVICE_BUSY)) return false
        if (attempt >= TRY_COUNT) {
            throw PtpException(
                "相机忙：opcode 0x%04X 已重试 ${TRY_COUNT} 次".format(opcode),
            )
        }
        Thread.sleep(TRY_INTERVAL_MS)
        return true
    }

    // -------------------------------------------------------------- обмен

    private fun nextTransactionId(): Int {
        transactionCounter += 1
        // 0xFFFFFFFE — максимальный допустимый номер транзакции PTP
        // (0xFFFFFFFF зарезервирован). Сравнение идёт в Long: 0xFFFFFFFE как Int
        // отрицательный, поэтому прежняя проверка
        // «transactionCounter > 0xFFFFFFFE.toInt()» была истинна при каждом
        // вызове и прибивала номер транзакции к 1. Из-за этого все команды
        // уходили с tid=1, а камера, получив команду с уже использованным
        // номером, перестаёт принимать данные.
        if (transactionCounter.toLong() > 0xFFFFFFFEL) {
            transactionCounter = 1
        }
        // Счётчик общий на весь процесс: переподключение без перетыкания кабеля
        // не должно начинать нумерацию заново. 相机 помнит номера транзакций
        // в пределах одной USB-сессии и на повторный tid=1 после переподключения
        // может ответить InvalidTransactionID или промолчать.
        SHARED_TRANSACTION_ID.set(transactionCounter)
        return transactionCounter
    }

    /**
     * Запись контейнера.
     *
     * Повторять тот же контейнер с тем же transaction id нельзя: камера в этом
     * случае молчит или отвечает ошибкой, а эндпоинт остаётся в halt. Поэтому
     * сбой записи превращается в [PtpWriteException], а повтор делает вызывающий
     * цикл — уже с новым tid.
     */
    private fun writeFully(data: ByteArray, timeoutMs: Int) {
        try {
            writeFullyOnce(data, timeoutMs)
            writeFailureStreak = 0
        } catch (e: PtpException) {
            onWriteFailure()
            PtpLog.add("写入失败（${e.message}）— 解除 halt，换新 tid 重试整笔事务")
            clearHalt(endpointOut.address, "OUT")
            throw PtpWriteException(e.message ?: "запись не удалась", e)
        }
    }

    private fun writeFullyOnce(data: ByteArray, timeoutMs: Int) {
        var offset = 0
        while (offset < data.size) {
            val written = connection.bulkTransfer(
                endpointOut, data, offset, data.size - offset, timeoutMs,
            )
            if (written <= 0) {
                PtpLog.add("写入：中断于 $offset / ${data.size}（代码 $written)")
                throw PtpException("写入中断于 $offset / ${data.size}（代码 $written)")
            }
            offset += written
        }
        if (verboseTransactions) PtpLog.add("写入：已发送 ${data.size} 字节")
    }

    private fun writeCommand(opcode: Int, tid: Int, parameters: IntArray, timeoutMs: Int) {
        if (verboseTransactions) {
            PtpLog.add(
                "> 命令 0x%04X tid=%d 参数=%d".format(opcode, tid, parameters.size),
            )
        }
        writeFully(PtpContainer.buildCommand(opcode, tid, parameters), timeoutMs)
    }

    private fun writeData(opcode: Int, tid: Int, payload: ByteArray, timeoutMs: Int) {
        PtpLog.add("> 数据 0x%04X tid=%d 字节=%d".format(opcode, tid, payload.size))
        writeFully(PtpContainer.buildData(opcode, tid, payload), timeoutMs)
    }

    /**
     * Читает контейнер, ожидая конкретный transaction ID.
     *
     * Чужой ID означает рассинхронизацию потока (например, остатки прерванной
     * транзакции). Такие контейнеры отбрасываются, при накоплении — снимается
     * halt, чтобы восстановить канал, а не падать сразу.
     */
    private fun waitBulkIn(
        expectedTid: Int,
        maxBytes: Int,
        timeoutMs: Int,
        attempts: Int,
    ): PtpContainer {
        var mismatches = 0
        while (true) {
            val container = readContainer(maxBytes, timeoutMs, attempts)

            if (container.transactionId == expectedTid) {
                if (verboseTransactions) {
                    PtpLog.add(
                        "< 类型=%d 代码=0x%04X tid=%d 字节=%d".format(
                            container.type, container.code, container.transactionId,
                            container.payload.size,
                        ),
                    )
                }
                return container
            }

            mismatches++
            PtpLog.add(
                "! 外来 tid=%d（期望 %d），类型=%d 代码=0x%04X — 跳过 %d".format(
                    container.transactionId, expectedTid, container.type,
                    container.code, mismatches,
                ),
            )

            // Событие, пришедшее в общий канал, всё равно доставляем слушателю.
            if (container.type == PtpContainerType.EVENT) {
                try {
                    eventListener?.invoke(container)
                } catch (_: Throwable) {
                    // обработчик события не должен ломать обмен
                }
            }

            if (mismatches >= RESYNC_MAX_SKIPS) {
                throw PtpException(
                    "无法重新同步通道：$mismatches 个外来容器",
                )
            }
            if (mismatches % RESYNC_CLEAR_HALT_EVERY == 0) {
                clearHalt(endpointIn.address, "IN")
            }
        }
    }

    /**
     * Читает один контейнер целиком.
     *
     * Запросы выровнены до размера пакета: невыровненный последний пакет
     * может привести к ошибке передачи.
     */
    private fun readContainer(maxBytes: Int, timeoutMs: Int, attempts: Int): PtpContainer {
        val firstRequest = minOf(
            BULK_IN_FIRST_REQUEST,
            align(maxBytes + PtpContainer.HEADER_SIZE),
        )
        val first = ByteArray(firstRequest)

        // Первое чтение повторяется: после сброса PTP-автомата камера может
        // ответить не с первой попытки. Если она молчит совсем, это видно по
        // журналу — там будет столько строк, сколько было попыток.
        var firstRead = -1
        for (attempt in 1..attempts) {
            firstRead = connection.bulkTransfer(endpointIn, first, 0, firstRequest, timeoutMs)
            if (firstRead >= PtpContainer.HEADER_SIZE) break
            PtpLog.add(
                "读取：第 $attempt/$attempts — $firstRead 字节，耗时 $timeoutMs 毫秒",
            )
            if (closed) break
        }
        if (firstRead < PtpContainer.HEADER_SIZE) {
            throw PtpTimeoutException(
                "相机未应答：$attempts 次尝试，每次 $timeoutMs 毫秒 " +
                    "（最后一次读取 $firstRead 字节）",
            )
        }

        val header = PtpContainer.parseHeader(first)
        if (header.length < PtpContainer.HEADER_SIZE ||
            header.length > maxBytes + PtpContainer.HEADER_SIZE
        ) {
            // Показать сырые 字节ы: если камера отвечает мусором, а не молчит,
            // это видно только здесь.
            val hex = first.take(16).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
            PtpLog.add("读取：无法解析报头，前几个字节：$hex")
            throw PtpException(
                "容器长度不正确：${header.length}（类型 ${header.type}，代码 0x%04X）"
                    .format(header.code),
            )
        }

        val totalLength = header.length
        val payloadLength = totalLength - PtpContainer.HEADER_SIZE
        val payload = ByteArray(payloadLength)

        val firstPayload = (minOf(firstRead, totalLength) - PtpContainer.HEADER_SIZE)
            .coerceAtLeast(0)
        if (firstPayload > 0) {
            System.arraycopy(first, PtpContainer.HEADER_SIZE, payload, 0, firstPayload)
        }
        var received = firstPayload

        while (received < payloadLength) {
            val remaining = payloadLength - received
            val request = align(remaining)
            val chunk = ByteArray(request)
            val read = connection.bulkTransfer(endpointIn, chunk, 0, request, timeoutMs)
            if (read <= 0) {
                throw PtpException("读取中断于 $received / $payloadLength")
            }
            val copy = minOf(read, remaining)
            System.arraycopy(chunk, 0, payload, received, copy)
            received += copy
        }

        return PtpContainer(header.type, header.code, header.transactionId, payload)
    }

    /** Округление вверх до размера пакета. */
    private fun align(byteLength: Int): Int {
        if (byteLength <= 0) return BULK_IN_ALIGNMENT
        return ((byteLength + BULK_IN_ALIGNMENT - 1) / BULK_IN_ALIGNMENT) * BULK_IN_ALIGNMENT
    }

    
    // ================= 松下私有命令（已在真机 PC 端验证） =================

    /** 松下专用会话建立（0x9102，参数为存储 ID 0x00010001）。 */
    fun panaOpenSession(): Boolean =
        runCatching {
            sendCommand(0x9102, intArrayOf(0x00010001)).isOk
        }.getOrDefault(false)

    /** 松下专用会话关闭。 */
    fun panaCloseSession(): Boolean =
        runCatching { sendCommand(0x9103).isOk }.getOrDefault(false)

    /** 触发自动对焦 + 测光（Rec Ctrl AF AE）。 */
    fun panaAfAe(): Boolean =
        runCatching {
            // 真机验证：0x9405 + 0x03000024 有效，可连续多次触发。
            sendCommand(0x9405, intArrayOf(0x03000024)).isOk
        }.getOrDefault(false)

    /** 快门（Rec Ctrl Release）。 */
    fun panaCapture(): Boolean =
        runCatching {
            // 真机验证：0x9404 + 0x03000011 才真正拍照（相机咔嚓）
            sendCommand(0x9404, intArrayOf(0x03000011)).isOk
        }.getOrDefault(false)

    /** 手动对焦驱动：direction 1=近 2=远，step=步数。 */
    fun panaManualFocus(direction: Int, step: Int): Boolean =
        runCatching {
            sendCommand(0x9416, intArrayOf(direction, step)).isOk
        }.getOrDefault(false)

    /** 录像控制：start=true 开始，false 停止。 */
    fun panaMovieRec(start: Boolean): Boolean =
        runCatching {
            val arg = if (start) 0x07000011 else 0x07000012
            sendCommand(0x940C, intArrayOf(arg)).isOk
        }.getOrDefault(false)

    /** 设置对焦目标点（点画面对焦）。 */
    fun panaSetCaptureTarget(target: Int): Boolean =
        runCatching {
            sendCommand(0x940B, intArrayOf(target)).isOk
        }.getOrDefault(false)

    /** 读当前对焦目标点（0x940A）。 */
    fun panaGetCaptureTarget(): PtpDataResponse =
        receiveData(0x940A, IntArray(0), timeoutMs = 2_500)

    /** 设置对焦目标点（0x940B）。 */
    fun panaSetTarget(value: Int): Boolean =
        runCatching { sendCommand(0x940B, intArrayOf(value), timeoutMs = 2_500).isOk }
            .getOrDefault(false)

    /** 读松下属性并带回数据（0x9402）。 */
    fun panaReadProp(prop: Int): PtpDataResponse =
        receiveData(0x9402, intArrayOf(prop), timeoutMs = 2_500)

    /** 读松下属性。 */
    fun panaGetProperty(id: Int): PtpResponse =
        sendCommand(0x9402, intArrayOf(id))


companion object {
        private const val TAG = "PtpUsbTransport"

        /** Сквозной счётчик транзакций на процесс: не сбрасывается при переподключении. */
        private val SHARED_TRANSACTION_ID = java.util.concurrent.atomic.AtomicInteger(0)

        const val DEFAULT_TIMEOUT_MS = 5_000
        const val CONTROL_TIMEOUT_MS = 2_000

        /**
         * Минимальный путь инициализации (эксперимент v2): пропустить 0x66,
         * clearHalt и поток событий — как это делает Windows. Проверяем, не эти
         * ли шаги мешают камере ответить на OpenSession.
         */
        private const val MINIMAL_SETUP = true

        /**
         * Включать ли фоновый поток чтения событий.
         *
         * true — как в рабочем референсе (interrupt-канал читается непрерывно).
         * Отключение оставлено для экспериментов на MediaTek-хостах.
         */
        private const val EVENT_READER_ENABLED = true

        /** Таймаут чтения события с interrupt-эндпоинта. */
        private const val EVENT_TIMEOUT_MS = 300

        /** Пауза между попытками чтения, когда событий 无. */
        private const val EVENT_POLL_PAUSE_MS = 20L

        /** Столько тишины в bulk-режиме — повод перейти на UsbRequest. */
        private const val EVENT_BULK_STALE_MS = 5_000L

        /** Столько тишины в режиме UsbRequest — повод вернуться на bulk. */
        private const val EVENT_REQUEST_STALE_MS = 3_000L

        /** Сколько подряд неудачных записей считаем конфликтом с чтением событий. */
        private const val WRITE_FAILURES_BEFORE_EVENTS_OFF = 3

        /** Сколько раз повторять запись одного контейнера. */
        private const val WRITE_ATTEMPTS = 3

        /** Пауза между попытками записи (после снятия halt). */
        private const val WRITE_RETRY_DELAY_MS = 40L

        /** Таймаут control-запроса сброса при восстановлении канала. */
        private const val RECOVERY_CONTROL_TIMEOUT_MS = 1_500

        /** Пауза после Device Reset: камере нужно время снова начать слушать. */
        private const val RECOVERY_SETTLE_MS = 700L

        /** Ожидание выхода потока событий при закрытии: больше EVENT_TIMEOUT_MS. */
        private const val EVENT_THREAD_JOIN_MS = 1_500L

        /** Верхняя граница данных одного ответа. */
        const val DEFAULT_MAX_DATA_BYTES = 10_000_000
        private const val COMMAND_MAX_BYTES = 12 + 4 * 5

        private const val TRY_COUNT = 30
        private const val TRY_INTERVAL_MS = 100L
        private const val RESYNC_MAX_SKIPS = 8
        private const val RESYNC_CLEAR_HALT_EVERY = 4

        private const val BULK_IN_FIRST_REQUEST = 16 * 1024

        /**
         * Сколько раз повторять первое чтение ответа. 相机 после сброса
         * PTP-автомата отвечает не всегда с первой попытки; если она молчит
         * совсем, каждая попытка оставляет строку в журнале.
         */
        private const val BULK_IN_READ_ATTEMPTS = 2

        /**
         * Пауза перед первой командой после открытия интерфейса. Заменяет собой
         * usb.reset() / рабочего референса, которого в Android 无.
         */
        private const val SETTLE_AFTER_OPEN_MS = 600L

        /** Кратно размерам пакета bulk для FS/HS/SS (64/512/1024). */
        private const val BULK_IN_ALIGNMENT = 1024

        /** Opcode кадра liveview: их десятки в секунду, логировать каждый нельзя. */
        private const val LIVEVIEW_IMAGE_OPCODE = 0x9706

        // Управляющие запросы USB.
        private const val REQUEST_TYPE_CLASS_INTERFACE = 0x21
        private const val REQUEST_TYPE_STANDARD_ENDPOINT = 0x02
        private const val DEVICE_RESET_REQUEST = 0x66
        private const val CLEAR_FEATURE = 0x01
        private const val FEATURE_ENDPOINT_HALT = 0x0000

        // Интерфейс PTP: класс Still Image, подкласс PTP, протокол PTP.
        const val USB_CLASS_STILL_IMAGE = 6
        const val USB_SUBCLASS_PTP = 1
        const val USB_PROTOCOL_PTP = 1

        fun hex(value: Int, digits: Int = 4): String = "0x%0${digits}X".format(value)
    }
}
