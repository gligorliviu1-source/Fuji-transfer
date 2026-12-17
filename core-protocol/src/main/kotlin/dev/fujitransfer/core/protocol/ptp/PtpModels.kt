package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val PTP_OK = 0x2001
const val PTP_GENERAL_ERROR = 0x2002
const val PTP_PARAMETER_NOT_SUPPORTED = 0x2006
const val PTP_INVALID_OBJECT_HANDLE = 0x2009
const val PTP_PROP_NOT_SUPPORTED = 0x200A
const val PTP_ACCESS_DENIED = 0x200F
const val PTP_STORE_NOT_AVAILABLE = 0x2013
const val PTP_BUSY = 0x2019
const val PTP_INVALID_PROP_VALUE = 0x201C
const val PTP_SESSION_ALREADY_OPEN = 0x201E

const val MAX_PACKET_DATA = 64 * 1024 * 1024

object Op {
    const val GET_DEVICE_INFO = 0x1001
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val STORAGE_IDS = 0x1004
    const val GET_STORAGE_INFO = 0x1005
    const val GET_NUM_OBJECTS = 0x1006
    const val OBJECT_HANDLES = 0x1007
    const val OBJECT_INFO = 0x1008
    const val GET_OBJECT = 0x1009
    const val GET_THUMB = 0x100A
    const val GET_PROP = 0x1015
    const val SET_PROP = 0x1016
    const val TERMINATE_OPEN_CAPTURE = 0x1018
    const val GET_PARTIAL_OBJECT = 0x101B
    const val INITIATE_OPEN_CAPTURE = 0x101C
    const val GET_OBJECT_PROP_VALUE = 0x9803
    const val FUJI_REMOTE_DEVICE_INFO = 0x902B

    // Fujifilm Wi-Fi gallery setup opcodes
    const val FUJI_UNKNOWN_9050 = 0x9050
    const val FUJI_UNKNOWN_9053 = 0x9053
    const val FUJI_UNKNOWN_9054 = 0x9054
    const val FUJI_UNKNOWN_9055 = 0x9055
}

object Prop {
    const val OBJECT_SIZE = 0xDC04u
    const val OBJECT_FILE_NAME = 0xDC07u
    const val DATE_CREATED = 0xDC08u

    const val EVENTS = 0xD212u
    const val COMPRESSION = 0xD226u
    const val REAL_SIZE = 0xD227u
    const val UNKNOWN_D22B = 0xD22Bu
    const val RESIZE_RATE = 0xD22Eu
    const val CHUNK_HINT = 0xD235u
    const val OBJECT_COUNT = 0xD620u
    const val OBJECT_HANDLES = 0xD621u
    const val OBJECT_COUNT_EVENT = 0xD401

    const val CAMERA_STATE = 0xDF00
    const val CLIENT_STATE = 0xDF01u
    const val VERSION_DF21 = 0xDF21u
    const val VERSION_DF22 = 0xDF22u
    const val VERSION_DF24 = 0xDF24u
    const val VERSION_DF25 = 0xDF25u
    const val VIEW_VERSION = 0xDF28u
}

enum class MediaKind(val extension: String, val mimeType: String) {
    JPEG("JPG", "image/jpeg"),
    RAF("RAF", "image/x-fuji-raf"),
    MOV("MOV", "video/quicktime"),
    MP4("MP4", "video/mp4"),
    HEIF("HIF", "image/heif");

    companion object {
        fun fromFilename(name: String): MediaKind? {
            val dot = name.lastIndexOf('.')
            if (dot < 0 || dot == name.length - 1) return null
            return when (name.substring(dot + 1).uppercase()) {
                "JPG", "JPEG" -> JPEG
                "RAF" -> RAF
                "MOV" -> MOV
                "MP4" -> MP4
                "HIF", "HEIC", "HEIF" -> HEIF
                else -> null
            }
        }
    }
}

data class PtpReply(
    val code: Int,
    val params: List<UInt> = emptyList(),
    val bytes: ByteArray = ByteArray(0),
) {
    fun checked(): PtpReply {
        if (code == PTP_OK) return this
        val reason = when (code) {
            PTP_BUSY -> FailureReason.PTP_BUSY
            else -> FailureReason.PTP_ERROR
        }
        throw ProtocolFailure(reason, ptpCode = code, message = "PTP 0x${code.toString(16)}")
    }
}

data class PtpDeviceInfo(
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
    val operationsSupported: Set<Int> = emptySet(),
    val propertiesSupported: Set<Int> = emptySet(),
)

data class PtpObjectInfo(
    val handle: UInt,
    val filename: String,
    val sizeBytes: Long,
    val captureTimeRaw: String = "",
    val thumbSizeBytes: Int = 0,
    val objectFormat: Int = 0,
    val storageId: UInt = 0u,
) {
    val isFolder: Boolean get() = objectFormat == 0x3001
    val kind: MediaKind? get() = MediaKind.fromFilename(filename)
    val baseName: String
        get() {
            val dot = filename.lastIndexOf('.')
            return if (dot > 0) filename.substring(0, dot) else filename
        }
}

fun leBuffer(capacity: Int): ByteBuffer = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN)

fun u16Bytes(value: Int): ByteArray = leBuffer(2).putShort(value.toShort()).array()

fun u32Bytes(value: UInt): ByteArray = leBuffer(4).putInt(value.toInt()).array()

fun ByteArray.u16(offset: Int): Int {
    if (offset < 0 || offset + 2 > size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    return ((this[offset].toInt() and 0xFF)) or ((this[offset + 1].toInt() and 0xFF) shl 8)
}

fun ByteArray.u32(offset: Int): UInt {
    if (offset < 0 || offset + 4 > size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val v = (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16) or
        ((this[offset + 3].toInt() and 0xFF) shl 24)
    return v.toUInt()
}

fun ByteArray.u64(offset: Int): Long {
    if (offset < 0 || offset + 8 > size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    var v = 0L
    for (i in 0 until 8) {
        v = v or ((this[offset + i].toLong() and 0xFFL) shl (8 * i))
    }
    return v
}

fun ByteArray.smallUInt(): UInt = when (size) {
    2 -> u16(0).toUInt()
    4 -> u32(0)
    else -> throw ProtocolFailure(FailureReason.BAD_PACKET)
}

fun ByteArray.ptpString(offset: Int): Pair<String, Int> {
    if (offset < 0 || offset >= size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val count = this[offset].toInt() and 0xFF
    if (count == 0) return "" to (offset + 1)
    val byteCount = count * 2
    val end = offset + 1 + byteCount
    if (end > size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val raw = String(this, offset + 1, byteCount, Charsets.UTF_16LE)
    val trimmed = raw.trimEnd('\u0000')
    return trimmed to end
}

fun decodeHandles(bytes: ByteArray): List<UInt> {
    if (bytes.size < 4) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val count = bytes.u32(0).toInt()
    if (count < 0 || 4L + count.toLong() * 4L > bytes.size) {
        throw ProtocolFailure(FailureReason.BAD_PACKET)
    }
    return List(count) { i -> bytes.u32(4 + i * 4) }
}

fun decodeStorageIds(bytes: ByteArray): List<UInt> = decodeHandles(bytes)

fun decodeEvents(bytes: ByteArray): Map<Int, UInt> {
    if (bytes.size < 2) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val count = bytes.u16(0)
    if (2 + count * 6 > bytes.size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val result = LinkedHashMap<Int, UInt>(count)
    for (i in 0 until count) {
        val base = 2 + i * 6
        result[bytes.u16(base)] = bytes.u32(base + 2)
    }
    return result
}

fun parseDeviceInfo(bytes: ByteArray): PtpDeviceInfo {
    if (bytes.size < 8) throw ProtocolFailure(FailureReason.BAD_PACKET)
    var pos = 8
    val (manufacturer, p1) = bytes.ptpString(pos); pos = p1
    val (version, p2) = bytes.ptpString(pos); pos = p2
    val ops = parseU16Array(bytes, pos).also { pos = it.second }.first.toSet()
    val events = parseU16Array(bytes, pos).also { pos = it.second }.first
    val props = parseU16Array(bytes, pos).also { pos = it.second }.first.toSet()
    val captureFormats = parseU16Array(bytes, pos).also { pos = it.second }.first
    val imageFormats = parseU16Array(bytes, pos).also { pos = it.second }.first
    val (mfg2, p3) = if (pos < bytes.size) bytes.ptpString(pos) else (manufacturer to pos); pos = p3
    val (model, p4) = if (pos < bytes.size) bytes.ptpString(pos) else ("" to pos); pos = p4
    val (devVersion, p5) = if (pos < bytes.size) bytes.ptpString(pos) else (version to pos); pos = p5
    val (serial, _) = if (pos < bytes.size) bytes.ptpString(pos) else ("" to pos)
    events.size
    captureFormats.size
    imageFormats.size
    return PtpDeviceInfo(
        manufacturer = mfg2.ifBlank { manufacturer },
        model = model,
        deviceVersion = devVersion.ifBlank { version },
        serialNumber = serial,
        operationsSupported = ops,
        propertiesSupported = props,
    )
}

private fun parseU16Array(bytes: ByteArray, offset: Int): Pair<List<Int>, Int> {
    if (offset + 4 > bytes.size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val count = bytes.u32(offset).toInt()
    val end = offset + 4 + count * 2
    if (count < 0 || end > bytes.size) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val items = List(count) { i -> bytes.u16(offset + 4 + i * 2) }
    return items to end
}

fun parseObjectInfo(handle: UInt, bytes: ByteArray): PtpObjectInfo {
    if (bytes.size < 53) throw ProtocolFailure(FailureReason.BAD_PACKET)
    val storageId = bytes.u32(0)
    val format = bytes.u16(4)
    val compressedSize = bytes.u32(8).toLong()
    val thumbSize = bytes.u32(14).toInt()
    val (filename, nextPos) = bytes.ptpString(52)
    val captureDate = if (nextPos < bytes.size) bytes.ptpString(nextPos).first else ""
    return PtpObjectInfo(
        handle = handle,
        filename = filename,
        sizeBytes = compressedSize,
        captureTimeRaw = captureDate,
        thumbSizeBytes = thumbSize,
        objectFormat = format,
        storageId = storageId,
    )
}
