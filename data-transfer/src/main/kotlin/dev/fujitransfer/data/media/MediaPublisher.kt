package dev.fujitransfer.data.media

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.data.prefs.SubfolderMode
import java.io.File
import java.util.Calendar

data class PublishContext(
    val cameraModel: String? = null,
    val captureDateTime: String? = null,
    val subfolderMode: SubfolderMode = SubfolderMode.FLAT,
)

object MediaSubfolderFormatter {
    fun relativePath(rootDirectory: String, context: PublishContext): String {
        val base = "$rootDirectory/FujiTransfer"
        return when (context.subfolderMode) {
            SubfolderMode.FLAT -> base
            SubfolderMode.BY_DATE -> {
                val datePart = extractDateFolder(context.captureDateTime)
                if (datePart != null) "$base/$datePart" else base
            }
            SubfolderMode.BY_CAMERA -> {
                val camPart = context.cameraModel
                    ?.trim()
                    ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    ?.trim('_')
                    ?.takeIf { it.isNotEmpty() }
                if (camPart != null) "$base/$camPart" else base
            }
        }
    }

    fun extractDateFolder(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        // Handles "2026:12:09 10:15:00" and "20261209T101500"
        val digits = raw.filter { it.isDigit() }
        if (digits.length < 8) return null
        val y = digits.substring(0, 4)
        val m = digits.substring(4, 6)
        val d = digits.substring(6, 8)
        return "$y-$m-$d"
    }

    fun parseEpochMillis(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val digits = raw.filter { it.isDigit() }
        if (digits.length < 14) return null
        val year = digits.substring(0, 4).toIntOrNull() ?: return null
        val month = digits.substring(4, 6).toIntOrNull() ?: return null
        val day = digits.substring(6, 8).toIntOrNull() ?: return null
        val hour = digits.substring(8, 10).toIntOrNull() ?: return null
        val minute = digits.substring(10, 12).toIntOrNull() ?: return null
        val second = digits.substring(12, 14).toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
            return null
        }
        return Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute, second)
        }.timeInMillis
    }
}

interface MediaPublisher {
    fun availableBytes(kind: MediaKind): Long
    suspend fun publish(
        partFile: File,
        filename: String,
        kind: MediaKind,
        publishContext: PublishContext = PublishContext(),
    ): String

    fun requirePublicationSpace(kind: MediaKind, requiredBytes: Long) {
        val margin = 16L * 1024L * 1024L
        if (availableBytes(kind) < requiredBytes + margin) {
            throw ProtocolFailure(
                FailureReason.STORAGE_FULL,
                message = "Insufficient storage space ($requiredBytes bytes required)",
            )
        }
    }
}
