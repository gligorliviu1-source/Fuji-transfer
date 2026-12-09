package dev.fujitransfer.core.protocol

import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.core.protocol.metadata.FujiMakerNoteParser
import dev.fujitransfer.core.protocol.metadata.MediaPairGrouper
import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.core.protocol.ptp.PtpObjectInfo
import dev.fujitransfer.core.protocol.transfer.PartFileTransfer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class MakerNoteAndTransferTests {
    @Test
    fun `parses color and bw film simulations and recipe details from maker note`() {
        val reala = FujiMakerNoteParser.parseJpegHeader(
            FakeMediaFactory.minimalJpeg(filmMode = 0xB00, iso = 800, dynamicRange = 4, orientation = 6),
        )
        assertEquals(FilmSimulation.REALA_ACE, reala.filmSimulation)
        assertEquals(800, reala.iso)
        assertEquals("DR400", reala.dynamicRange)
        assertEquals(6, reala.orientation)
        assertEquals(6, FujiMakerNoteParser.parseExifOrientation(FakeMediaFactory.minimalJpeg(orientation = 6)))

        val acrosR = FujiMakerNoteParser.parseJpegHeader(
            FakeMediaFactory.minimalJpeg(filmMode = null, saturation = 0x501),
        )
        assertEquals(FilmSimulation.ACROS_R, acrosR.filmSimulation)
        assertEquals(1, acrosR.orientation)
    }

    @Test
    fun `groups JPEG and RAF pairs by base filename`() {
        val items = listOf(
            PtpObjectInfo(10u, "DSCF0100.JPG", 5_000_000L),
            PtpObjectInfo(11u, "DSCF0100.RAF", 40_000_000L),
            PtpObjectInfo(12u, "DSCF0101.MOV", 80_000_000L),
        )
        val groups = MediaPairGrouper.group(items)
        assertEquals(2, groups.size)
        assertTrue(groups[0].hasPair)
        assertEquals("DSCF0100.JPG", groups[0].jpeg?.filename)
        assertEquals("DSCF0100.RAF", groups[0].raw?.filename)
        assertEquals("DSCF0101.MOV", groups[1].video?.filename)
    }

    @Test
    fun `part file transfer resumes from 512-byte boundary and verifies sha256`() = runTest {
        val payload = FakeMediaFactory.minimalJpeg(paddingBytes = 1500)
        val dir = Files.createTempDirectory("part-resume-test").toFile()
        try {
            val part = File(dir, "DSCF0001.JPG.part")
            // Simulate crash after 700 bytes (unaligned -> should rewind to 512)
            part.writeBytes(payload.copyOfRange(0, 700))

            var minRequestedOffset = Long.MAX_VALUE
            val result = PartFileTransfer.download(
                partFile = part,
                kind = MediaKind.JPEG,
                expectedSizeBytes = payload.size.toLong(),
                chunkSizeBytes = 512,
                readSlice = { offset, len ->
                    minRequestedOffset = minOf(minRequestedOffset, offset)
                    val end = minOf(payload.size, offset.toInt() + len)
                    payload.copyOfRange(offset.toInt(), end)
                },
            )

            assertEquals(512L, minRequestedOffset)
            assertEquals(payload.size.toLong(), result.bytesTransferred)
            assertContentEquals(payload, part.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }
}
