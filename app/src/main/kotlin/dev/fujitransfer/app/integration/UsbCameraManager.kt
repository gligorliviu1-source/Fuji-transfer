package dev.fujitransfer.app.integration

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.fujitransfer.core.protocol.ptp.FujiUsbSession
import dev.fujitransfer.data.FujiTransferRepository
import dev.fujitransfer.data.diagnostics.RedactedDiagnostics
import dev.fujitransfer.data.transport.AndroidUsbEndpointTransport
import dev.fujitransfer.data.transport.UsbFujiIds

class UsbCameraManager(
    private val context: Context,
    private val repository: FujiTransferRepository,
    private val diagnostics: RedactedDiagnostics,
) {
    private val usbManager = context.getSystemService(UsbManager::class.java)
    private var activeDeviceId: Int? = null
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.parcelableUsbDevice() ?: return
            if (device.vendorId != UsbFujiIds.FUJIFILM_VENDOR_ID) return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> handleDevice(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (activeDeviceId == device.deviceId) {
                        activeDeviceId = null
                        repository.disconnect()
                    }
                }
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) openUsbSession(device)
                    else diagnostics.log("usb_permission_denied", category = "usb")
                }
            }
        }
    }

    fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
        usbManager?.deviceList?.values
            ?.firstOrNull { it.vendorId == UsbFujiIds.FUJIFILM_VENDOR_ID }
            ?.let(::handleDevice)
    }

    fun unregister() {
        if (!registered) return
        runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    fun onIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            intent.parcelableUsbDevice()
                ?.takeIf { it.vendorId == UsbFujiIds.FUJIFILM_VENDOR_ID }
                ?.let(::handleDevice)
        }
    }

    private fun handleDevice(device: UsbDevice) {
        val manager = usbManager ?: return
        if (manager.hasPermission(device)) {
            openUsbSession(device)
        } else {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val pi = PendingIntent.getBroadcast(
                context,
                device.deviceId,
                Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                flags,
            )
            manager.requestPermission(device, pi)
        }
    }

    private fun openUsbSession(device: UsbDevice) {
        val manager = usbManager ?: return
        if (activeDeviceId == device.deviceId) return
        runCatching {
            val transport = AndroidUsbEndpointTransport.open(manager, device)
            activeDeviceId = device.deviceId
            val model = device.productName ?: "Fujifilm USB"
            val profileKey = "usb:${device.vendorId}:${device.productId}:${device.serialNumber ?: "default"}"
            repository.connectUsb(
                profileKey = profileKey,
                displayName = model,
                usbSession = FujiUsbSession(transport),
            )
        }.onFailure { err ->
            diagnostics.log("usb_open_failed", category = "usb", detail = err.message ?: "unknown")
        }
    }

    private fun Intent.parcelableUsbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    companion object {
        const val ACTION_USB_PERMISSION = "dev.fujitransfer.app.USB_PERMISSION"
    }
}
