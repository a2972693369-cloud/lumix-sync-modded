package com.lumixmonitor.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.lumixmonitor.ptp.PtpException
import com.lumixmonitor.ptp.PtpLog
import com.lumixmonitor.ptp.PtpUsbTransport

/**
 * Поиск камеры на USB, запрос разрешения и открытие PTP-транспорта.
 *
 * Отдельно от транспорта, потому что требует Context и работы с системным
 * диалогом разрешения, который нельзя ни стилизовать, ни обойти.
 */
class LumixUsbConnector(private val appContext: Context) {

    /**
     * Контекст активной Activity.
     *
     * На части прошивок (ColorOS/Oplus) диалог разрешения USB показывается
     * только если запрос идёт от Activity: с Application-контекстом система
     * молча отвечает «отказано» за несколько миллисекунд.
     */
    private val context: Context
        get() = currentActivity ?: appContext

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var permissionReceiver: BroadcastReceiver? = null
    private var permissionCallback: ((Boolean) -> Unit)? = null
    private var permissionTimeout: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Все подключённые устройства, у которых есть PTP-интерфейс. */
    fun findPtpDevices(): List<UsbDevice> =
        usbManager.deviceList.values.filter { it.findPtpInterface() != null }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    /**
     * Запрашивает разрешение на доступ к устройству.
     * Системный диалог показывается всегда, если разрешения ещё 无.
     */
    fun requestPermission(device: UsbDevice, onResult: (Boolean) -> Unit) {
        // Объект UsbDevice мог устареть: после переоткрытия/переподключения
        // система держит новый экземпляр, а старый hasPermission() уже не
        // отражает реальность. Берём актуальный по имени устройства.
        val fresh = usbManager.deviceList.values
            .firstOrNull { it.deviceName == device.deviceName } ?: device
        if (usbManager.hasPermission(fresh) || canOpenDevice(fresh)) {
            PtpLog.add("USB：权限已存在，无需请求")
            onResult(true)
            return
        }

        releaseReceiver()
        permissionCallback = onResult

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action != ACTION_USB_PERMISSION) return
                val granted = intent.getBooleanExtra(
                    UsbManager.EXTRA_PERMISSION_GRANTED, false,
                )
                PtpLog.add("USB：权限 ${if (granted) "已授予" else "被拒绝"}")
                // Система может ответить «отказано», хотя доступ уже выдан
                // (например, приложение запущено по событию подключения —
                // тогда разрешение выдаётся автоматически и диалога нет).
                // Перепроверяем фактическое состояние, а не только extras.
                finishPermission(granted || usbManager.hasPermission(device))
            }
        }
        permissionReceiver = receiver

        val permFilter = IntentFilter(ACTION_USB_PERMISSION)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, permFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, permFilter)
        }

        // Таймаут ответа системы. Без него на прошивках, которые не показывают
        // диалог (无 активной Activity) и не шлют ответ, приложение залипало в
        // состоянии Connecting и больше не реагировало на кнопку подключения.
        val timeout = Runnable {
            PtpLog.add(
                "USB：系统在 " +
                    "$PERMISSION_TIMEOUT_MS 毫秒",
            )
            finishPermission(usbManager.hasPermission(device))
        }
        permissionTimeout = timeout
        mainHandler.postDelayed(timeout, PERMISSION_TIMEOUT_MS)

        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Система дописывает extras в этот интент, поэтому нужен MUTABLE.
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, flags)

        usbManager.requestPermission(device, pendingIntent)
    }

    /**
     * Реальная проверка доступа: пробуем открыть устройство и сразу закрываем.
     *
     * hasPermission() на части прошивок врёт (возвращает false, хотя запись о
     * разрешении есть), а openDevice() при этом отдаёт соединение. Поэтому
     * считаем доступ выданным, если устройство реально открывается.
     */
    private fun canOpenDevice(device: UsbDevice): Boolean = try {
        val connection = usbManager.openDevice(device)
        if (connection != null) {
            connection.close()
            true
        } else {
            false
        }
    } catch (t: Throwable) {
        false
    }

    /**
     * Открывает устройство и возвращает готовый транспорт.
     * Требует уже выданного разрешения.
     *
     * Захват интерфейса повторяется: после неудачного прошлого подключения
     * интерфейс может остаться занятым (закрытие соединения асинхронное на
     * уровне USB-стека), и первая попытка claimInterface возвращает false.
     * Со стороны это выглядит как «иногда подключается, иногда 无».
     */
    fun open(device: UsbDevice): PtpUsbTransport {
        var lastError: Throwable? = null
        for (attempt in 1..OPEN_ATTEMPTS) {
            try {
                return openOnce(device)
            } catch (t: Throwable) {
                lastError = t
                PtpLog.add(
                    "打开设备：第 $attempt / $OPEN_ATTEMPTS " +
                        "失败 — ${t.message}",
                )
                if (attempt < OPEN_ATTEMPTS) {
                    try {
                        Thread.sleep(OPEN_RETRY_DELAY_MS * attempt)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
        }
        val error = lastError ?: PtpException("无法打开设备")
        throw if (error is PtpException) error else PtpException(error.message ?: "USB 错误", error)
    }

    private fun openOnce(device: UsbDevice): PtpUsbTransport {
        val usbInterface = device.findPtpInterface()
            ?: throw PtpException("该设备没有 PTP 接口")

        PtpLog.add(
            "USB：配置数=${device.configurationCount}, " +
                "接口=${usbInterface.id}, alt=${usbInterface.alternateSetting}",
        )

        val connection = usbManager.openDevice(device)
            ?: throw PtpException("打开设备失败（是否缺少权限？）")
        PtpLog.add("USB：设备已打开")

        // Интерфейс мог остаться занятым от предыдущей неудачной попытки.
        try {
            connection.releaseInterface(usbInterface)
        } catch (t: Throwable) {
            Log.d(TAG, "占用前 releaseInterface：${t.message}")
        }

        if (!connection.claimInterface(usbInterface, true)) {
            connection.close()
            PtpLog.add("USB：占用 PTP 接口失败")
            throw PtpException("占用 PTP 接口失败")
        }
        PtpLog.add("USB：已占用 PTP 接口")

        val endpointIn = usbInterface.findBulkEndpoint(UsbConstants.USB_DIR_IN)
        val endpointOut = usbInterface.findBulkEndpoint(UsbConstants.USB_DIR_OUT)
        val endpointEvent = usbInterface.findInterruptEndpoint(UsbConstants.USB_DIR_IN)

        if (endpointIn == null || endpointOut == null) {
            connection.releaseInterface(usbInterface)
            connection.close()
            throw PtpException("未找到 PTP 的 bulk 端点")
        }

        Log.i(TAG, "已打开设备 ${device.deviceName} " +
            "(VID=0x%04X PID=0x%04X)".format(device.vendorId, device.productId))

        val transport = PtpUsbTransport(
            device = device,
            connection = connection,
            usbInterface = usbInterface,
            endpointIn = endpointIn,
            endpointOut = endpointOut,
            endpointEvent = endpointEvent,
        )

        // Сброс состояния камеры и снятие halt — без этого она не отвечает.
        transport.setup()
        return transport
    }

    fun release() {
        releaseReceiver()
        permissionCallback = null
    }

    /** Однократно доставляет результат запроса разрешения и снимает таймаут. */
    private fun finishPermission(granted: Boolean) {
        permissionTimeout?.let { mainHandler.removeCallbacks(it) }
        permissionTimeout = null
        val callback = permissionCallback
        releaseReceiver()
        permissionCallback = null
        callback?.invoke(granted)
    }

    private fun releaseReceiver() {
        permissionTimeout?.let { mainHandler.removeCallbacks(it) }
        permissionTimeout = null
        val receiver = permissionReceiver ?: return
        try {
            context.unregisterReceiver(receiver)
        } catch (t: Throwable) {
            Log.w(TAG, "注销权限接收器失败", t)
        }
        permissionReceiver = null
    }

    companion object {
        /** Живая Activity, выставляется из MainActivity в onResume. */
        @Volatile
        var currentActivity: Context? = null

        private const val TAG = "LumixUsbConnector"
        private const val ACTION_USB_PERMISSION = "com.lumixmonitor.USB_PERMISSION"

        /** Сколько раз пытаться занять интерфейс. */
        private const val OPEN_ATTEMPTS = 3

        /** Базовая 暂停 между попытками: вторая и третья длиннее. */
        private const val OPEN_RETRY_DELAY_MS = 350L

        /**
         * Сколько ждать ответа системы на запрос разрешения.
         *
         * На части прошивок (MIUI, ColorOS) диалог разрешения не появляется без
         * активной Activity, и широковещательный ответ не приходит вообще.
         * Без таймаута приложение навсегда оставалось в состоянии Connecting,
         * блокируя повторное нажатие «连接».
         */
        private const val PERMISSION_TIMEOUT_MS = 20_000L
    }
}

/** Ищет интерфейс PTP: класс Still Image, подкласс PTP, протокол PTP. */
internal fun UsbDevice.findPtpInterface(): UsbInterface? {
    for (i in 0 until interfaceCount) {
        val candidate = getInterface(i)
        if (candidate.interfaceClass == PtpUsbTransport.USB_CLASS_STILL_IMAGE &&
            candidate.interfaceSubclass == PtpUsbTransport.USB_SUBCLASS_PTP &&
            candidate.interfaceProtocol == PtpUsbTransport.USB_PROTOCOL_PTP
        ) {
            return candidate
        }
    }
    // Резерв: некоторые камеры объявляют PTP нестандартно, но bulk-эндпоинты есть.
    for (i in 0 until interfaceCount) {
        val candidate = getInterface(i)
        if (candidate.findBulkEndpoint(UsbConstants.USB_DIR_IN) != null &&
            candidate.findBulkEndpoint(UsbConstants.USB_DIR_OUT) != null
        ) {
            return candidate
        }
    }
    return null
}

internal fun UsbInterface.findBulkEndpoint(direction: Int): UsbEndpoint? {
    for (i in 0 until endpointCount) {
        val endpoint = getEndpoint(i)
        if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
            endpoint.direction == direction
        ) {
            return endpoint
        }
    }
    return null
}

/** События PTP приходят на interrupt-эндпоинт, а не на bulk. */
internal fun UsbInterface.findInterruptEndpoint(direction: Int): UsbEndpoint? {
    for (i in 0 until endpointCount) {
        val endpoint = getEndpoint(i)
        if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_INT &&
            endpoint.direction == direction
        ) {
            return endpoint
        }
    }
    return null
}
