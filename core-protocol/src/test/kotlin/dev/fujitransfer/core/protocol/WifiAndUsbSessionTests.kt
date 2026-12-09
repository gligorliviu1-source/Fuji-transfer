package dev.fujitransfer.core.protocol

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.core.protocol.ptp.FujiUsbSession
import dev.fujitransfer.core.protocol.ptp.FujiWifiSession
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class WifiAndUsbSessionTests {
    @Test
    fun `wifi session retries busy init polls approval and reads real original size`() = runTest {
        val jpegBytes = FakeMediaFactory.minimalJpeg(filmMode = 0x600, paddingBytes = 2048)
        val camera = FakeFujiCamera(
            media = mutableListOf(FakeMediaItem(1u, "DSCF0001.JPG", jpegBytes)),
            initFailuresRemaining = 2,
            approvalPollsRemaining = 1,
            returnDatePlaceholder = true,
            lieSizeInCatalogBytes = 102_400L,
        )

        val session = FujiWifiSession(
            transport = camera.openWifiTransport(),
            reopenTransport = { camera.openWifiTransport() },
        )
        session.useSession {
            val handles = session.listHandles()
            assertEquals(listOf(1u), handles)

            val catalogInfo = session.describe(1u)
            assertEquals("DSCF0001.JPG", catalogInfo.filename)
            assertEquals("", catalogInfo.captureTimeRaw) // placeholder "2" rejected
            assertEquals(102_400L, catalogInfo.sizeBytes)

            val exif = session.probeExifAndRecipe(catalogInfo)
            assertEquals(FilmSimulation.CLASSIC_CHROME, exif.filmSimulation)
            assertEquals("2026:12:09 10:15:00", exif.captureDateTime)

            val thumb = session.thumbnail(1u)
            assertTrue(thumb.size > 4)

            val originals = session.startOriginalReads(listOf(1u))
            assertEquals(jpegBytes.size.toLong(), originals[1u]?.sizeBytes)

            val downloaded = session.partialObject(1u, 0L, jpegBytes.size)
            assertContentEquals(jpegBytes, downloaded)
        }
        assertTrue(camera.sessionClosed)
    }

    @Test
    fun `wifi session falls back to GetObjectInfo when GetObjectPropValue unsupported`() = runTest {
        val jpegBytes = FakeMediaFactory.minimalJpeg(paddingBytes = 1024)
        val camera = FakeFujiCamera(
            media = mutableListOf(FakeMediaItem(10u, "DSCF0010.JPG", jpegBytes)),
            supportObjectProps = false,
        )
        val session = FujiWifiSession(camera.openWifiTransport())
        session.useSession {
            val info = session.describe(10u)
            assertEquals("DSCF0010.JPG", info.filename)
        }
    }

    @Test
    fun `wifi session rejects unprepared original read`() = runTest {
        val jpegBytes = FakeMediaFactory.minimalJpeg()
        val camera = FakeFujiCamera(media = mutableListOf(FakeMediaItem(5u, "DSCF0005.JPG", jpegBytes)))
        val session = FujiWifiSession(camera.openWifiTransport())
        session.useSession {
            assertFailsWith<ProtocolFailure> {
                session.partialObject(5u, 0L, 512)
            }.also { assertEquals(FailureReason.ORIGINAL_READ_NOT_PREPARED, it.reason) }
        }
    }

    @Test
    fun `usb session handles stale OpenSession and reads RAF embedded JPEG and MOV`() = runTest {
        val embeddedJpeg = FakeMediaFactory.minimalJpeg(filmMode = 0x800, paddingBytes = 512)
        val rafBytes = FakeMediaFactory.minimalRaf(embeddedJpeg)
        val movBytes = FakeMediaFactory.minimalMov(4096)
        val camera = FakeFujiCamera(
            media = mutableListOf(
                FakeMediaItem(1u, "DSCF0001.RAF", rafBytes),
                FakeMediaItem(2u, "DSCF0002.MOV", movBytes),
            ),
            staleSessionOnce = true,
        )

        val session = FujiUsbSession(camera.openUsbTransport())
        session.useSession {
            val handles = session.listHandles()
            assertEquals(listOf(1u, 2u), handles)

            val rafInfo = session.describe(1u)
            val exif = session.probeExifAndRecipe(rafInfo)
            assertEquals(FilmSimulation.CLASSIC_NEG, exif.filmSimulation)

            val extracted = session.usbRafEmbeddedJpeg(1u)
            assertContentEquals(embeddedJpeg, extracted)

            val movData = session.partialObject(2u, 0L, movBytes.size)
            assertContentEquals(movBytes, movData)
        }
        assertTrue(camera.sessionClosed)
    }
}
