package dev.fujitransfer.core.protocol.firewall

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.Op
import dev.fujitransfer.core.protocol.ptp.Prop
import dev.fujitransfer.core.protocol.ptp.smallUInt

/**
 * Deny-by-default firewall for all PTP operations and property mutations.
 * Blocks destructive operations such as DeleteObject (0x100B), FormatStore (0x100F),
 * SendObjectInfo (0x100C), and SendObject (0x100D) before any bytes leave the device.
 */
class ReadOnlyPtpFirewall {
    private var lastDf28Read: ByteArray? = null
    private var lastDf24Read: ByteArray? = null
    private var lastDf21Read: ByteArray? = null
    private var lastDf22Read: ByteArray? = null
    private var lastDf25Read: ByteArray? = null

    fun resetSessionState() {
        lastDf28Read = null
        lastDf24Read = null
        lastDf21Read = null
        lastDf22Read = null
        lastDf25Read = null
    }

    fun recordPropertyRead(prop: UInt, bytes: ByteArray) {
        when (prop) {
            Prop.VIEW_VERSION -> lastDf28Read = bytes.copyOf()
            Prop.VERSION_DF24 -> lastDf24Read = bytes.copyOf()
            Prop.VERSION_DF21 -> lastDf21Read = bytes.copyOf()
            Prop.VERSION_DF22 -> lastDf22Read = bytes.copyOf()
            Prop.VERSION_DF25 -> lastDf25Read = bytes.copyOf()
        }
    }

    fun checkOperation(opcode: Int, params: List<UInt>, data: ByteArray?): Boolean {
        if (opcode !in ALLOWED_OPCODES) return false
        if (opcode == Op.SET_PROP) {
            if (params.isEmpty() || data == null || data.size !in 1..4) return false
            val prop = params[0]
            return when (prop) {
                Prop.CLIENT_STATE -> {
                    val v = data.smallUInt().toInt()
                    v in setOf(2, 3, 4, 5, 20)
                }
                Prop.VIEW_VERSION -> {
                    val expected = lastDf28Read
                    expected != null && expected.isNotEmpty() && data.contentEquals(expected)
                }
                Prop.VERSION_DF24 -> {
                    val expected = lastDf24Read
                    expected != null && expected.isNotEmpty() && data.contentEquals(expected)
                }
                Prop.VERSION_DF21 -> {
                    val expected = lastDf21Read
                    expected != null && expected.isNotEmpty() && data.contentEquals(expected)
                }
                Prop.VERSION_DF22 -> {
                    val expected = lastDf22Read
                    expected != null && expected.isNotEmpty() && data.contentEquals(expected)
                }
                Prop.VERSION_DF25 -> {
                    val expected = lastDf25Read
                    expected != null && expected.isNotEmpty() && data.contentEquals(expected)
                }
                Prop.COMPRESSION -> {
                    val v = data.smallUInt().toInt()
                    v in 0..2
                }
                Prop.REAL_SIZE, Prop.RESIZE_RATE -> {
                    val v = data.smallUInt().toInt()
                    v in 0..1
                }
                else -> false
            }
        }
        if (opcode == Op.GET_PROP && params.isEmpty()) return false
        return true
    }

    fun enforce(opcode: Int, params: List<UInt>, data: ByteArray?) {
        if (!checkOperation(opcode, params, data)) {
            throw ProtocolFailure(
                FailureReason.PTP_POLICY_BLOCKED,
                message = "Blocked PTP opcode 0x${opcode.toString(16)} params=$params",
            )
        }
    }

    companion object {
        val ALLOWED_OPCODES = setOf(
            Op.GET_DEVICE_INFO,
            Op.OPEN_SESSION,
            Op.CLOSE_SESSION,
            Op.STORAGE_IDS,
            Op.OBJECT_HANDLES,
            Op.OBJECT_INFO,
            Op.GET_OBJECT,
            Op.GET_THUMB,
            Op.GET_PROP,
            Op.SET_PROP,
            Op.TERMINATE_OPEN_CAPTURE,
            Op.GET_PARTIAL_OBJECT,
            Op.INITIATE_OPEN_CAPTURE,
            Op.GET_OBJECT_PROP_VALUE,
            Op.FUJI_REMOTE_DEVICE_INFO,
            Op.FUJI_UNKNOWN_9050,
            Op.FUJI_UNKNOWN_9053,
            Op.FUJI_UNKNOWN_9054,
            Op.FUJI_UNKNOWN_9055,
        )
    }
}
