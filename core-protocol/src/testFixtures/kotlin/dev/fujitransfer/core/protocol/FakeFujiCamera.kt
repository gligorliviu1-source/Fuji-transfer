package dev.fujitransfer.core.protocol

import dev.fujitransfer.core.protocol.ptp.Op
import dev.fujitransfer.core.protocol.ptp.PTP_BUSY
import dev.fujitransfer.core.protocol.ptp.PTP_OK
import dev.fujitransfer.core.protocol.ptp.PTP_PROP_NOT_SUPPORTED
import dev.fujitransfer.core.protocol.ptp.PTP_SESSION_ALREADY_OPEN
import dev.fujitransfer.core.protocol.ptp.Prop
import dev.fujitransfer.core.protocol.ptp.PtpByteTransport
import dev.fujitransfer.core.protocol.ptp.PtpChannel
import dev.fujitransfer.core.protocol.ptp.leBuffer
import dev.fujitransfer.core.protocol.ptp.u16
import dev.fujitransfer.core.protocol.ptp.u16Bytes
import dev.fujitransfer.core.protocol.ptp.u32
import dev.fujitransfer.core.protocol.ptp.u32Bytes
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class FakeMediaItem(
    val handle: UInt,
    val filename: String,
    val bytes: ByteArray,
    val thumbnailBytes: ByteArray = FakeMediaFactory.minimalJpeg(),
    val dateCreated: String = "20261209T101500",
    val objectFormat: Int = 0x3801,
    val storageId: UInt = 0x0001_0001u,
)

object FakeMediaFactory {
    fun minimalJpeg(
        filmMode: Int? = 0x600, // Classic Chrome
        saturation: Int? = null,
        dateTimeOriginal: String = "2026:12:09 10:15:00",
        paddingBytes: Int = 64,
        iso: Int? = null,
        dynamicRange: Int? = null,
        orientation: Int? = null,
    ): ByteArray {
        val tiff = buildExifTiff(filmMode, saturation, dateTimeOriginal, iso, dynamicRange, orientation)
        val app1Len = 2 + 6 + tiff.size
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8) // SOI
        out.write(0xFF); out.write(0xE1) // APP1
        out.write((app1Len ushr 8) and 0xFF); out.write(app1Len and 0xFF)
        out.write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
        out.write(tiff)
        // Dummy quantization/image bytes + EOI
        out.write(0xFF); out.write(0xDB); out.write(0x00); out.write(0x04); out.write(0x00); out.write(0x00)
        repeat(paddingBytes) { out.write((it and 0x7F)) }
        out.write(0xFF); out.write(0xD9) // EOI
        return out.toByteArray()
    }

    fun minimalRaf(embeddedJpeg: ByteArray = minimalJpeg(filmMode = 0x800)): ByteArray {
        val header = ByteArray(128)
        "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII).copyInto(header, 0)
        ByteBuffer.wrap(header, 84, 8).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(128)
            putInt(embeddedJpeg.size)
        }
        return header + embeddedJpeg + ByteArray(256) { 0x42 }
    }

    fun minimalMov(size: Int = 2048): ByteArray {
        val out = ByteArray(maxOf(size, 32))
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(20)
        "ftypqt  ".toByteArray(Charsets.US_ASCII).copyInto(out, 4)
        return out
    }

    private fun buildExifTiff(
        filmMode: Int?,
        saturation: Int?,
        dateTimeOriginal: String,
        iso: Int?,
        dynamicRange: Int?,
        orientation: Int?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Little-endian TIFF header
        out.write('I'.code); out.write('I'.code)
        out.write(0x2A); out.write(0x00)
        out.write(0x08); out.write(0x00); out.write(0x00); out.write(0x00) // IFD0 at 8

        // IFD0: 1 or 2 entries (0x0112 Orientation optional, 0x8769 ExifIFD)
        val ifd0Count = if (orientation != null) 2 else 1
        val exifIfdOffset = 8 + 2 + ifd0Count * 12 + 4
        writeU16LE(out, ifd0Count)
        if (orientation != null) {
            writeIfdEntryLE(out, 0x0112, 3, 1, orientation)
        }
        writeIfdEntryLE(out, 0x8769, 4, 1, exifIfdOffset)
        writeU32LE(out, 0)

        // ExifIFD: 2 or 3 entries (0x8827 ISO optional, 0x9003 DateTimeOriginal, 0x927C MakerNote)
        val entryCount = if (iso != null) 3 else 2
        val dateBytes = (dateTimeOriginal + "\u0000").toByteArray(Charsets.US_ASCII)
        val dateOffset = exifIfdOffset + 2 + entryCount * 12 + 4
        val makerNoteBytes = buildFujifilmMakerNote(filmMode, saturation, dynamicRange)
        val makerNoteOffset = dateOffset + dateBytes.size

        writeU16LE(out, entryCount)
        if (iso != null) {
            writeIfdEntryLE(out, 0x8827, 3, 1, iso)
        }
        writeIfdEntryLE(out, 0x9003, 2, dateBytes.size, dateOffset)
        writeIfdEntryLE(out, 0x927C, 7, makerNoteBytes.size, makerNoteOffset)
        writeU32LE(out, 0)
        out.write(dateBytes)
        out.write(makerNoteBytes)
        return out.toByteArray()
    }

    private fun buildFujifilmMakerNote(filmMode: Int?, saturation: Int?, dynamicRange: Int?): ByteArray {
        val tags = mutableListOf<Pair<Int, Int>>()
        if (saturation != null) tags.add(0x1003 to saturation)
        if (filmMode != null) tags.add(0x1401 to filmMode)
        if (dynamicRange != null) tags.add(0x1402 to dynamicRange)
        val out = ByteArrayOutputStream()
        out.write("FUJIFILM".toByteArray(Charsets.US_ASCII))
        writeU32LE(out, 12) // IFD starts at offset 12
        writeU16LE(out, tags.size)
        for ((tag, value) in tags) {
            writeIfdEntryLE(out, tag, 3, 1, value)
        }
        writeU32LE(out, 0)
        return out.toByteArray()
    }

    private fun writeU16LE(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
    }

    private fun writeU32LE(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    private fun writeIfdEntryLE(out: ByteArrayOutputStream, tag: Int, type: Int, count: Int, valOrOff: Int) {
        writeU16LE(out, tag)
        writeU16LE(out, type)
        writeU32LE(out, count)
        writeU32LE(out, valOrOff)
    }
}

class FakeFujiCamera(
    val media: MutableList<FakeMediaItem> = mutableListOf(),
    val model: String = "X-T30 III",
    val firmware: String = "1.10",
    var requireObjectInfoPriming: Boolean = true,
    var supportObjectProps: Boolean = true,
    var returnDatePlaceholder: Boolean = false,
    var initFailuresRemaining: Int = 0,
    var staleSessionOnce: Boolean = false,
    var approvalPollsRemaining: Int = 0,
    var lieSizeInCatalogBytes: Long = 102_400L,
    val storageIds: List<UInt> = listOf(0x0001_0001u),
    val legacyCrWifiMode: Boolean = false,
) {
    val executedOpcodes = mutableListOf<Int>()
    var sessionClosed = false

    fun openWifiTransport(): PtpByteTransport = FakeTransport(wifi = true)
    fun openUsbTransport(): PtpByteTransport = FakeTransport(wifi = false)

    private inner class FakeTransport(private val wifi: Boolean) : PtpByteTransport {
        override val localIpv4: UInt = 0xC0A80002u // 192.168.0.2
        private val outQueue = ByteArrayOutputStream()
        private var outPos = 0
        private var outSnapshot = ByteArray(0)

        private var wifiInitDone = !wifi
        private var realSizeMode = false
        private var compressionMode = 0
        private var primedHandle: UInt? = null
        private var sessionOpen = false

        override suspend fun writeAll(bytes: ByteArray, timeoutMs: Int) {
            if (!wifiInitDone) {
                handleWifiInit(bytes)
                return
            }
            if (wifi && bytes.size == 8 && bytes.u32(0) == 8u && bytes.u32(4) == 0xFFFF_FFFFu) {
                return
            }
            val cmdLen = bytes.u32(0).toInt()
            val type = bytes.u16(4)
            val opcode = bytes.u16(6)
            val txId = bytes.u32(8)
            require(type == PtpChannel.TYPE_COMMAND)
            executedOpcodes.add(opcode)

            val paramCount = (cmdLen - 12) / 4
            val params = List(paramCount) { i -> bytes.u32(12 + i * 4) }
            val dataPayload = if (bytes.size > cmdLen) {
                val dataLen = bytes.u32(cmdLen).toInt()
                bytes.copyOfRange(cmdLen + 12, cmdLen + dataLen)
            } else null

            handlePtpCommand(opcode, txId, params, dataPayload)
        }

        override suspend fun readExact(length: Int, timeoutMs: Int): ByteArray {
            if (outPos >= outSnapshot.size) {
                outSnapshot = outQueue.toByteArray()
                outQueue.reset()
                outPos = 0
            }
            val available = outSnapshot.size - outPos
            val take = minOf(length, available)
            val slice = outSnapshot.copyOfRange(outPos, outPos + take)
            outPos += take
            return slice
        }

        override fun close() {}

        private fun handleWifiInit(bytes: ByteArray) {
            require(bytes.size == 82 && bytes.u32(0) == 82u && bytes.u32(4) == 1u)
            if (initFailuresRemaining > 0) {
                initFailuresRemaining--
                val fail = leBuffer(12).putInt(12).putInt(5).putInt(PTP_BUSY).array()
                outQueue.write(fail)
                return
            }
            wifiInitDone = true
            val ack = leBuffer(68).apply {
                putInt(68)
                putInt(2)
                putInt(1)
                put(byteArrayOf(
                    0x08, 0x70, 0xB0.toByte(), 0x61, 0x0A, 0x8B.toByte(), 0x45, 0x93.toByte(),
                    0xB2.toByte(), 0xE7.toByte(), 0x93.toByte(), 0x57, 0xDD.toByte(), 0x36, 0xE0.toByte(), 0x50,
                ))
            }.array()
            outQueue.write(ack)
        }

        private fun handlePtpCommand(opcode: Int, txId: UInt, params: List<UInt>, data: ByteArray?) {
            when (opcode) {
                Op.OPEN_SESSION -> {
                    if (staleSessionOnce) {
                        staleSessionOnce = false
                        emitResponse(PTP_SESSION_ALREADY_OPEN, txId)
                    } else {
                        sessionOpen = true
                        emitResponse(PTP_OK, txId)
                    }
                }
                Op.CLOSE_SESSION -> {
                    sessionOpen = false
                    sessionClosed = true
                    emitResponse(PTP_OK, txId)
                }
                Op.GET_DEVICE_INFO -> {
                    emitDataAndOk(opcode, txId, buildDeviceInfo())
                }
                Op.STORAGE_IDS -> {
                    val buf = leBuffer(4 + storageIds.size * 4).apply {
                        putInt(storageIds.size)
                        storageIds.forEach { putInt(it.toInt()) }
                    }.array()
                    emitDataAndOk(opcode, txId, buf)
                }
                Op.GET_PROP -> {
                    val prop = params[0]
                    handleGetProp(opcode, txId, prop)
                }
                Op.SET_PROP -> {
                    val prop = params[0]
                    val value = data?.smallInt() ?: 0
                    if (legacyCrWifiMode && wifi) {
                        when {
                            prop == Prop.CLIENT_STATE && value == 20 -> {
                                emitResponse(0x201C, txId)
                                return
                            }
                            prop == Prop.COMPRESSION -> {
                                emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
                                return
                            }
                        }
                    }
                    when (prop) {
                        Prop.REAL_SIZE -> realSizeMode = (value == 1)
                        Prop.COMPRESSION -> compressionMode = value
                    }
                    emitResponse(PTP_OK, txId)
                }
                Op.FUJI_UNKNOWN_9050, Op.FUJI_UNKNOWN_9053, Op.FUJI_UNKNOWN_9054, Op.FUJI_UNKNOWN_9055 -> {
                    emitResponse(PTP_OK, txId)
                }
                Op.OBJECT_HANDLES -> {
                    if (legacyCrWifiMode && wifi) {
                        emitResponse(0x2013, txId)
                        return
                    }
                    val requestedStorage = params.firstOrNull() ?: 0xFFFF_FFFFu
                    val matching = if (requestedStorage == 0xFFFF_FFFFu) {
                        media
                    } else {
                        media.filter { it.storageId == requestedStorage }
                    }
                    val buf = leBuffer(4 + matching.size * 4).apply {
                        putInt(matching.size)
                        matching.forEach { putInt(it.handle.toInt()) }
                    }.array()
                    emitDataAndOk(opcode, txId, buf)
                }
                Op.OBJECT_INFO -> {
                    val handle = params[0]
                    val item = media.firstOrNull { it.handle == handle }
                    if (item == null) {
                        emitResponse(0x2009, txId)
                    } else {
                        primedHandle = handle
                        val announcedSize = if (!wifi || realSizeMode) item.bytes.size.toLong() else lieSizeInCatalogBytes
                        emitDataAndOk(opcode, txId, buildObjectInfo(item, announcedSize))
                    }
                }
                Op.GET_OBJECT_PROP_VALUE -> {
                    if (!supportObjectProps) {
                        emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
                        return
                    }
                    val handle = params[0]
                    val prop = params[1]
                    val item = media.first { it.handle == handle }
                    when (prop) {
                        Prop.OBJECT_SIZE -> {
                            val size = if (!wifi || realSizeMode) item.bytes.size.toLong() else lieSizeInCatalogBytes
                            emitDataAndOk(opcode, txId, u32Bytes(size.toUInt()))
                        }
                        Prop.OBJECT_FILE_NAME -> emitDataAndOk(opcode, txId, encodePtpString(item.filename))
                        Prop.DATE_CREATED -> {
                            val d = if (returnDatePlaceholder) "2" else item.dateCreated
                            emitDataAndOk(opcode, txId, encodePtpString(d))
                        }
                        else -> emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
                    }
                }
                Op.GET_THUMB -> {
                    val handle = params[0]
                    if (requireObjectInfoPriming && primedHandle != handle) {
                        error("Camera hung: GetThumb called without GetObjectInfo priming for handle $handle")
                    }
                    val item = media.first { it.handle == handle }
                    emitDataAndOk(opcode, txId, item.thumbnailBytes)
                }
                Op.GET_PARTIAL_OBJECT -> {
                    val handle = params[0]
                    val offset = params[1].toInt()
                    val length = params[2].toInt()
                    if (requireObjectInfoPriming && primedHandle != handle) {
                        error("Camera hung: GetPartialObject called without GetObjectInfo priming for handle $handle")
                    }
                    val item = media.first { it.handle == handle }
                    val end = minOf(item.bytes.size, offset + length)
                    val slice = if (offset >= item.bytes.size) ByteArray(0) else item.bytes.copyOfRange(offset, end)
                    emitDataAndOk(opcode, txId, slice, listOf(slice.size.toUInt()))
                }
                else -> emitResponse(0x2005, txId)
            }
        }

        private fun handleGetProp(opcode: Int, txId: UInt, prop: UInt) {
            when (prop) {
                Prop.EVENTS -> {
                    val ready = if (approvalPollsRemaining > 0) {
                        approvalPollsRemaining--
                        0
                    } else if (legacyCrWifiMode) 6 else 1
                    val buf = if (legacyCrWifiMode && ready != 0) {
                        leBuffer(14)
                            .putShort(2)
                            .putShort(Prop.CAMERA_STATE.toShort()).putInt(ready)
                            .putShort(Prop.OBJECT_COUNT_EVENT.toShort()).putInt(media.size)
                            .array()
                    } else {
                        leBuffer(8).putShort(1).putShort(Prop.CAMERA_STATE.toShort()).putInt(ready).array()
                    }
                    emitDataAndOk(opcode, txId, buf)
                }
                Prop.VERSION_DF24 -> emitDataAndOk(opcode, txId, u32Bytes(if (legacyCrWifiMode) 0x20004u else 1u))
                Prop.VERSION_DF21, Prop.VERSION_DF22, Prop.VERSION_DF25, Prop.UNKNOWN_D22B -> {
                    emitDataAndOk(opcode, txId, u32Bytes(1u))
                }
                Prop.VIEW_VERSION -> {
                    if (legacyCrWifiMode) emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
                    else emitDataAndOk(opcode, txId, u32Bytes(2u))
                }
                Prop.OBJECT_COUNT -> {
                    if (legacyCrWifiMode) emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
                    else emitDataAndOk(opcode, txId, u32Bytes(media.size.toUInt()))
                }
                Prop.OBJECT_HANDLES -> {
                    if (legacyCrWifiMode) {
                        emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
                        return
                    }
                    val buf = leBuffer(4 + media.size * 4).apply {
                        putInt(media.size)
                        media.forEach { putInt(it.handle.toInt()) }
                    }.array()
                    emitDataAndOk(opcode, txId, buf)
                }
                else -> emitResponse(PTP_PROP_NOT_SUPPORTED, txId)
            }
        }

        private fun emitDataAndOk(opcode: Int, txId: UInt, data: ByteArray, params: List<UInt> = emptyList()) {
            val dLen = 12 + data.size
            val dBuf = leBuffer(dLen).apply {
                putInt(dLen)
                putShort(PtpChannel.TYPE_DATA.toShort())
                putShort(opcode.toShort())
                putInt(txId.toInt())
                put(data)
            }.array()
            outQueue.write(dBuf)
            emitResponse(PTP_OK, txId, params)
        }

        private fun emitResponse(code: Int, txId: UInt, params: List<UInt> = emptyList()) {
            val rLen = 12 + params.size * 4
            val rBuf = leBuffer(rLen).apply {
                putInt(rLen)
                putShort(PtpChannel.TYPE_RESPONSE.toShort())
                putShort(code.toShort())
                putInt(txId.toInt())
                params.forEach { putInt(it.toInt()) }
            }.array()
            outQueue.write(rBuf)
        }

        private fun ByteArray.smallInt(): Int = if (size == 2) u16(0) else u32(0).toInt()

        private fun buildDeviceInfo(): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(ByteArray(8))
            out.write(encodePtpString("FUJIFILM"))
            out.write(encodePtpString(firmware))
            out.write(u32Bytes(0u)) // ops
            out.write(u32Bytes(0u)) // events
            out.write(u32Bytes(0u)) // props
            out.write(u32Bytes(0u)) // capture
            out.write(u32Bytes(0u)) // image
            out.write(encodePtpString("FUJIFILM"))
            out.write(encodePtpString(model))
            out.write(encodePtpString(firmware))
            out.write(encodePtpString("SN-FAKE-001"))
            return out.toByteArray()
        }

        private fun buildObjectInfo(item: FakeMediaItem, size: Long): ByteArray {
            val buf = ByteArrayOutputStream()
            val fixed = ByteArray(52)
            ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x0001_0001)
                putShort(item.objectFormat.toShort())
                putShort(0)
                putInt(size.toInt())
                putShort(0x3801)
                putInt(item.thumbnailBytes.size)
            }
            buf.write(fixed)
            buf.write(encodePtpString(item.filename))
            buf.write(encodePtpString(if (returnDatePlaceholder) "2" else item.dateCreated))
            return buf.toByteArray()
        }

        private fun encodePtpString(value: String): ByteArray {
            if (value.isEmpty()) return byteArrayOf(0)
            val units = (value + "\u0000").toByteArray(Charsets.UTF_16LE)
            return byteArrayOf((value.length + 1).toByte()) + units
        }
    }
}
