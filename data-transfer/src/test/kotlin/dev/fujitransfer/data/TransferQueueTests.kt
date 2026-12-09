package dev.fujitransfer.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.fujitransfer.core.protocol.FakeFujiCamera
import dev.fujitransfer.core.protocol.FakeMediaFactory
import dev.fujitransfer.core.protocol.FakeMediaItem
import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.core.protocol.ptp.FujiUsbSession
import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.data.db.FujiTransferDatabase
import dev.fujitransfer.data.db.TransferJobStatus
import dev.fujitransfer.data.diagnostics.RedactedDiagnostics
import dev.fujitransfer.data.media.MediaPublisher
import dev.fujitransfer.data.media.MediaSubfolderFormatter
import dev.fujitransfer.data.media.PublishContext
import dev.fujitransfer.data.prefs.SubfolderMode
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TransferQueueTests {
    private lateinit var db: FujiTransferDatabase
    private lateinit var tempDir: File
    private lateinit var repo: FujiTransferRepository
    private val publishedFiles = mutableListOf<String>()

    private val fakePublisher = object : MediaPublisher {
        override fun availableBytes(kind: MediaKind): Long = 1024L * 1024L * 1024L
        override suspend fun publish(
            partFile: File,
            filename: String,
            kind: MediaKind,
            publishContext: PublishContext,
        ): String {
            publishedFiles.add(filename)
            partFile.delete()
            return "content://media/external/images/media/${publishedFiles.size}"
        }
    }

    @BeforeTest
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FujiTransferDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = Files.createTempDirectory("ft-data-test").toFile()
        repo = FujiTransferRepository(
            db = db,
            mediaPublisher = fakePublisher,
            mediaCache = CameraMedia(tempDir),
            diagnostics = RedactedDiagnostics(tempDir),
            partsDir = File(tempDir, "parts"),
        )
    }

    @AfterTest
    fun teardown() {
        repo.disconnect()
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `connects over USB groups JPEG and RAF extracts film sim and completes queue with dedup`() = runBlocking {
        val jpg = FakeMediaFactory.minimalJpeg(filmMode = 0x600, paddingBytes = 1024)
        val raf = FakeMediaFactory.minimalRaf(jpg)
        val camera = FakeFujiCamera(
            media = mutableListOf(
                FakeMediaItem(1u, "DSCF0001.JPG", jpg),
                FakeMediaItem(2u, "DSCF0001.RAF", raf),
            ),
        )

        repo.connectUsb("usb:test", "X-T30 III", FujiUsbSession(camera.openUsbTransport()))

        // Wait for Ready + both paired items hydrated
        var attempts = 0
        while (repo.frameGroups.value.none { it.group.hasPair } && attempts < 200) {
            delay(25)
            attempts++
        }
        val groups = repo.frameGroups.value
        assertEquals(1, groups.size, "conn=${repo.connectionState.value} groups=$groups")
        assertTrue(groups[0].group.hasPair, "Expected paired JPG+RAF, got $groups")
        assertEquals(FilmSimulation.CLASSIC_CHROME, groups[0].filmSimulation)

        val enqueued = repo.enqueue(listOf(1u, 2u))
        assertEquals(2, enqueued)

        attempts = 0
        while (attempts < 150) {
            val jobs = repo.transferJobs.first()
            if (jobs.size == 2 && jobs.all { it.status == TransferJobStatus.COMPLETED.name }) break
            delay(20)
            attempts++
        }
        val completed = repo.transferJobs.first()
        assertEquals(2, completed.size)
        assertTrue(completed.all { it.status == TransferJobStatus.COMPLETED.name })
        assertEquals(listOf("DSCF0001.JPG", "DSCF0001.RAF"), publishedFiles)

        // Second enqueue with skipDuplicates=true should enqueue 0
        val secondEnqueue = repo.enqueue(listOf(1u, 2u), skipDuplicates = true)
        assertEquals(0, secondEnqueue)
    }

    @Test
    fun `redacts MAC addresses and passphrases in diagnostics`() {
        val raw = "ble=AA:BB:CC:11:22:33 passphrase=supersecretpassword token=abcd1234"
        val redacted = RedactedDiagnostics.redact(raw)
        assertFalse(redacted.contains("AA:BB:CC:11:22:33"))
        assertFalse(redacted.contains("supersecretpassword"))
        assertFalse(redacted.contains("abcd1234"))
        assertTrue(redacted.contains("[REDACTED-MAC]"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `formats media subfolder relative paths by date and camera`() {
        assertEquals(
            "DCIM/FujiTransfer",
            MediaSubfolderFormatter.relativePath("DCIM", PublishContext(subfolderMode = SubfolderMode.FLAT)),
        )
        assertEquals(
            "DCIM/FujiTransfer/2026-12-09",
            MediaSubfolderFormatter.relativePath(
                "DCIM",
                PublishContext(captureDateTime = "2026:12:09 10:15:00", subfolderMode = SubfolderMode.BY_DATE),
            ),
        )
        assertEquals(
            "DCIM/FujiTransfer/X-T30_III",
            MediaSubfolderFormatter.relativePath(
                "DCIM",
                PublishContext(cameraModel = "X-T30 III", subfolderMode = SubfolderMode.BY_CAMERA),
            ),
        )
        val exifEpoch = MediaSubfolderFormatter.parseEpochMillis("2026:12:09 10:15:00")
        val ptpEpoch = MediaSubfolderFormatter.parseEpochMillis("20261209T101500")
        assertTrue(exifEpoch != null && exifEpoch > 0L)
        assertEquals(exifEpoch, ptpEpoch)
    }
}
