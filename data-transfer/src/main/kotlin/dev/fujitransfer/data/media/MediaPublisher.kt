package dev.fujitransfer.data.media

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.MediaKind
import java.io.File

interface MediaPublisher {
    fun availableBytes(kind: MediaKind): Long
    suspend fun publish(partFile: File, filename: String, kind: MediaKind): String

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
