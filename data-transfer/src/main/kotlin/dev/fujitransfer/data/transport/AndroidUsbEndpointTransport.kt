package dev.fujitransfer.data.transport

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.UsbBulkEndpointTransport
import dev.fujitransfer.core.protocol.ptp.UsbBulkPtpTransport
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object UsbFujiIds {
    const val FUJIFILM_VENDOR_ID = 0x04CB
}

class AndroidUsbEndpointTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkOutEndpoint: UsbEndpoint,
    private val bulkInEndpoint: UsbEndpoint,
) : UsbBulkEndpointTransport {
    override val maxPacketSize: Int = bulkOutEndpoint.maxPacketSize

    override suspend fun bulkOut(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        withContext(Dispatchers.IO) {
            val transferred = connection.bulkTransfer(bulkOutEndpoint, bytes, offset, length, timeoutMs)
            if (transferred < 0) throw IOException("USB bulk OUT failed")
            transferred
        }

    override suspend fun bulkIn(buffer: ByteArray, timeoutMs: Int): Int =
        withContext(Dispatchers.IO) {
            val transferred = connection.bulkTransfer(bulkInEndpoint, buffer, buffer.size, timeoutMs)
            if (transferred < 0) throw IOException("USB bulk IN failed")
            transferred
        }

    override fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    companion object {
        fun open(usbManager: UsbManager, device: UsbDevice): UsbBulkPtpTransport {
            if (!usbManager.hasPermission(device)) {
                throw ProtocolFailure(FailureReason.USB_PERMISSION_DENIED)
            }
            val ptpInterface = findPtpInterface(device)
                ?: throw ProtocolFailure(FailureReason.USB_IO_FAILED, message = "No PTP interface on USB device")
            var bulkIn: UsbEndpoint? = null
            var bulkOut: UsbEndpoint? = null
            for (i in 0 until ptpInterface.endpointCount) {
                val ep = ptpInterface.getEndpoint(i)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) bulkIn = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT) bulkOut = ep
                }
            }
            if (bulkIn == null || bulkOut == null) {
                throw ProtocolFailure(FailureReason.USB_IO_FAILED, message = "Missing bulk endpoints")
            }
            val conn = usbManager.openDevice(device)
                ?: throw ProtocolFailure(FailureReason.USB_IO_FAILED, message = "openDevice returned null")
            if (!conn.claimInterface(ptpInterface, true)) {
                conn.close()
                throw ProtocolFailure(FailureReason.USB_IO_FAILED, message = "claimInterface failed")
            }
            return UsbBulkPtpTransport(
                AndroidUsbEndpointTransport(conn, ptpInterface, bulkOut, bulkIn),
            )
        }

        fun findPtpInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE) return intf
            }
            return if (device.interfaceCount > 0) device.getInterface(0) else null
        }
    }
}
