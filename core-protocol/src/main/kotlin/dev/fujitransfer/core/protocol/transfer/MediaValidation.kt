package dev.fujitransfer.core.protocol.transfer

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.MediaKind
import java.io.File
import java.security.MessageDigest

object MediaValidation {
    private val RAF_MAGIC = "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII)

    fun jpeg(bytes: ByteArray): ByteArray {
        if (bytes.size < 4 ||
            (bytes[0].toInt() and 0xFF) != 0xFF ||
            (bytes[1].toInt() and 0xFF) != 0xD8 ||
            (bytes[bytes.size - 2].toInt() and 0xFF) != 0xFF ||
            (bytes[bytes.size - 1].toInt() and 0xFF) != 0xD9
        ) {
            throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Invalid JPEG markers")
        }
        return bytes
    }

    fun validateHeaderAndTrailer(file: File, kind: MediaKind) {
        if (!file.exists() || file.length() < 16L) {
            throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Media file too small")
        }
        file.inputStream().use { input ->
            val head = ByteArray(16)
            if (input.read(head) < 16) throw ProtocolFailure(FailureReason.BAD_MEDIA)
            when (kind) {
                MediaKind.JPEG -> {
                    if ((head[0].toInt() and 0xFF) != 0xFF || (head[1].toInt() and 0xFF) != 0xD8) {
                        throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Missing JPEG SOI")
                    }
                    java.io.RandomAccessFile(file, "r").use { raf ->
                        raf.seek(file.length() - 2)
                        val b0 = raf.read()
                        val b1 = raf.read()
                        if (b0 != 0xFF || b1 != 0xD9) {
                            throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Missing JPEG EOI")
                        }
                    }
                }
                MediaKind.RAF -> {
                    if (!head.copyOfRange(0, 16).contentEquals(RAF_MAGIC)) {
                        throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Missing RAF magic header")
                    }
                }
                MediaKind.MOV, MediaKind.MP4, MediaKind.HEIF -> {
                    // ISO BMFF box: 4-byte size + "ftyp"
                    if (head[4] != 'f'.code.toByte() ||
                        head[5] != 't'.code.toByte() ||
                        head[6] != 'y'.code.toByte() ||
                        head[7] != 'p'.code.toByte()
                    ) {
                        throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Missing ISO BMFF ftyp box")
                    }
                }
            }
        }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }
}
