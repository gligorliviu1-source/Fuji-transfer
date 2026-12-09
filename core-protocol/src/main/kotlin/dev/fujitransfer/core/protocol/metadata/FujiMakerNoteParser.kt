package dev.fujitransfer.core.protocol.metadata

import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.core.protocol.ptp.PtpObjectInfo

enum class FilmSimulation(val displayName: String) {
    PROVIA("Provia"),
    VELVIA("Velvia"),
    ASTIA("Astia"),
    PRO_NEG_STD("PRO Neg. Std"),
    PRO_NEG_HI("PRO Neg. Hi"),
    MONOCHROME("Monochrome"),
    MONOCHROME_R("Monochrome+R"),
    MONOCHROME_YE("Monochrome+Ye"),
    MONOCHROME_G("Monochrome+G"),
    SEPIA("Sepia"),
    CLASSIC_CHROME("Classic Chrome"),
    ACROS("Acros"),
    ACROS_R("Acros+R"),
    ACROS_YE("Acros+Ye"),
    ACROS_G("Acros+G"),
    ETERNA("Eterna"),
    CLASSIC_NEG("Classic Neg."),
    ETERNA_BLEACH_BYPASS("Bleach Bypass"),
    NOSTALGIC_NEG("Nostalgic Neg."),
    REALA_ACE("Reala Ace"),
    UNKNOWN("Unknown");

    companion object {
        fun fromMakerNote(filmMode: Int?, saturation: Int?): FilmSimulation {
            val bw = when (saturation) {
                0x300 -> MONOCHROME
                0x301 -> MONOCHROME_R
                0x302 -> MONOCHROME_YE
                0x303 -> MONOCHROME_G
                0x310 -> SEPIA
                0x500 -> ACROS
                0x501 -> ACROS_R
                0x502 -> ACROS_YE
                0x503 -> ACROS_G
                else -> null
            }
            if (bw != null) return bw
            return when (filmMode) {
                0x000 -> PROVIA
                0x120 -> ASTIA
                0x200, 0x400 -> VELVIA
                0x500 -> PRO_NEG_STD
                0x501 -> PRO_NEG_HI
                0x600 -> CLASSIC_CHROME
                0x700 -> ETERNA
                0x800 -> CLASSIC_NEG
                0x900 -> ETERNA_BLEACH_BYPASS
                0xA00 -> NOSTALGIC_NEG
                0xB00 -> REALA_ACE
                else -> UNKNOWN
            }
        }
    }
}

data class FujiExifSummary(
    val captureDateTime: String? = null,
    val filmSimulation: FilmSimulation = FilmSimulation.UNKNOWN,
)

/**
 * Extracts capture date and Fujifilm MakerNote (0x927C) film simulation from
 * the leading bytes (typically 64 KiB) of a JPEG or embedded RAF preview.
 */
object FujiMakerNoteParser {
    fun parseJpegHeader(bytes: ByteArray): FujiExifSummary {
        if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) {
            return FujiExifSummary()
        }
        var pos = 2
        while (pos + 4 <= bytes.size) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) break
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= bytes.size) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xDA || marker == 0xD9) break // SOS / EOI
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (pos + 2 > bytes.size) break
            val segLen = u16BE(bytes, pos)
            if (segLen < 2 || pos + segLen > bytes.size) break
            if (marker == 0xE1 && segLen >= 8 &&
                bytes[pos + 2] == 'E'.code.toByte() &&
                bytes[pos + 3] == 'x'.code.toByte() &&
                bytes[pos + 4] == 'i'.code.toByte() &&
                bytes[pos + 5] == 'f'.code.toByte() &&
                bytes[pos + 6] == 0.toByte() &&
                bytes[pos + 7] == 0.toByte()
            ) {
                val tiffStart = pos + 8
                val tiffEnd = pos + segLen
                return parseTiff(bytes, tiffStart, tiffEnd)
            }
            pos += segLen
        }
        return FujiExifSummary()
    }

    private fun parseTiff(bytes: ByteArray, start: Int, end: Int): FujiExifSummary {
        if (start + 8 > end) return FujiExifSummary()
        val littleEndian = when {
            bytes[start] == 'I'.code.toByte() && bytes[start + 1] == 'I'.code.toByte() -> true
            bytes[start] == 'M'.code.toByte() && bytes[start + 1] == 'M'.code.toByte() -> false
            else -> return FujiExifSummary()
        }
        if (u16(bytes, start + 2, littleEndian) != 0x002A) return FujiExifSummary()
        val ifd0Rel = u32(bytes, start + 4, littleEndian)
        if (ifd0Rel < 8 || start + ifd0Rel + 2 > end) return FujiExifSummary()

        var exifIfdRel: Int? = null
        var dateTime: String? = null
        visitIfd(bytes, start + ifd0Rel, end, littleEndian) { tag, type, count, valueOffset ->
            when (tag) {
                0x8769 -> exifIfdRel = valueOffset
                0x0132 -> if (dateTime == null && type == 2) {
                    dateTime = readAscii(bytes, start, end, count, valueOffset, littleEndian)
                }
            }
        }

        val exifOff = exifIfdRel?.let { start + it } ?: return FujiExifSummary(captureDateTime = dateTime)
        var dateOriginal: String? = null
        var makerNoteRange: IntRange? = null
        visitIfd(bytes, exifOff, end, littleEndian) { tag, type, count, valueOffset ->
            when (tag) {
                0x9003 -> if (type == 2) {
                    dateOriginal = readAscii(bytes, start, end, count, valueOffset, littleEndian)
                }
                0x927C -> if (count > 12 && valueOffset >= 0 && start + valueOffset + count <= end) {
                    makerNoteRange = (start + valueOffset) until (start + valueOffset + count)
                }
            }
        }

        val filmSim = makerNoteRange?.let { parseFujiMakerNote(bytes, it.first, it.last + 1) }
            ?: FilmSimulation.UNKNOWN

        return FujiExifSummary(
            captureDateTime = dateOriginal ?: dateTime,
            filmSimulation = filmSim,
        )
    }

    private fun parseFujiMakerNote(bytes: ByteArray, mnStart: Int, mnEnd: Int): FilmSimulation {
        if (mnStart + 12 > mnEnd) return FilmSimulation.UNKNOWN
        val magic = String(bytes, mnStart, 8, Charsets.US_ASCII)
        if (magic != "FUJIFILM") return FilmSimulation.UNKNOWN
        val ifdRel = u32(bytes, mnStart + 8, littleEndian = true)
        if (ifdRel < 12 || mnStart + ifdRel + 2 > mnEnd) return FilmSimulation.UNKNOWN

        var filmMode: Int? = null
        var saturation: Int? = null
        visitIfd(bytes, mnStart + ifdRel, mnEnd, littleEndian = true) { tag, type, count, rawVal ->
            if (type == 3 && count == 1) {
                val shortVal = rawVal and 0xFFFF
                when (tag) {
                    0x1401 -> filmMode = shortVal
                    0x1003 -> saturation = shortVal
                }
            }
        }
        return FilmSimulation.fromMakerNote(filmMode, saturation)
    }

    private inline fun visitIfd(
        bytes: ByteArray,
        ifdPos: Int,
        end: Int,
        littleEndian: Boolean,
        onEntry: (tag: Int, type: Int, count: Int, valueOrOffset: Int) -> Unit,
    ) {
        if (ifdPos < 0 || ifdPos + 2 > end) return
        val count = u16(bytes, ifdPos, littleEndian)
        var entryPos = ifdPos + 2
        for (i in 0 until count) {
            if (entryPos + 12 > end) break
            val tag = u16(bytes, entryPos, littleEndian)
            val type = u16(bytes, entryPos + 2, littleEndian)
            val valCount = u32(bytes, entryPos + 4, littleEndian)
            val valOrOffset = if (type == 3 && valCount == 1) {
                u16(bytes, entryPos + 8, littleEndian)
            } else {
                u32(bytes, entryPos + 8, littleEndian)
            }
            onEntry(tag, type, valCount, valOrOffset)
            entryPos += 12
        }
    }

    private fun readAscii(
        bytes: ByteArray,
        tiffStart: Int,
        tiffEnd: Int,
        count: Int,
        valueOffset: Int,
        littleEndian: Boolean,
    ): String? {
        if (count <= 0) return null
        val start = if (count <= 4) return null else tiffStart + valueOffset
        if (start < tiffStart || start + count > tiffEnd) return null
        return String(bytes, start, count, Charsets.US_ASCII).trimEnd('\u0000').ifBlank { null }
    }

    private fun u16BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u16(b: ByteArray, off: Int, littleEndian: Boolean): Int =
    if (littleEndian) ((b[off].toInt() and 0xFF)) or ((b[off + 1].toInt() and 0xFF) shl 8)
    else ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, off: Int, littleEndian: Boolean): Int =
    if (littleEndian) {
            (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 3].toInt() and 0xFF) shl 24)
        } else {
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)
        }
}

data class MediaFrameGroup(
    val baseName: String,
    val jpeg: PtpObjectInfo? = null,
    val raw: PtpObjectInfo? = null,
    val video: PtpObjectInfo? = null,
    val heif: PtpObjectInfo? = null,
) {
    val primary: PtpObjectInfo
        get() = jpeg ?: heif ?: raw ?: video ?: error("Empty MediaFrameGroup")

    val allItems: List<PtpObjectInfo>
        get() = listOfNotNull(jpeg, heif, raw, video)

    val hasPair: Boolean
        get() = (jpeg != null || heif != null) && raw != null
}

object MediaPairGrouper {
    fun group(items: List<PtpObjectInfo>): List<MediaFrameGroup> {
        val groups = LinkedHashMap<String, MutableList<PtpObjectInfo>>()
        for (item in items) {
            groups.getOrPut(item.baseName) { mutableListOf() }.add(item)
        }
        return groups.map { (base, list) ->
            MediaFrameGroup(
                baseName = base,
                jpeg = list.firstOrNull { it.kind == MediaKind.JPEG },
                raw = list.firstOrNull { it.kind == MediaKind.RAF },
                video = list.firstOrNull { it.kind == MediaKind.MOV || it.kind == MediaKind.MP4 },
                heif = list.firstOrNull { it.kind == MediaKind.HEIF },
            )
        }
    }
}
