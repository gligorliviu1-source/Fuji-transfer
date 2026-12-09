package dev.fujitransfer.feature

import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.core.protocol.metadata.MediaFrameGroup
import dev.fujitransfer.core.protocol.ptp.PtpObjectInfo
import dev.fujitransfer.data.FrameGroupItem
import kotlin.test.Test
import kotlin.test.assertEquals

class GalleryFilteringTests {
    private val sample = listOf(
        FrameGroupItem(
            group = MediaFrameGroup(
                baseName = "DSCF0001",
                jpeg = PtpObjectInfo(1u, "DSCF0001.JPG", 5_000_000L),
                raw = PtpObjectInfo(2u, "DSCF0001.RAF", 40_000_000L),
            ),
            filmSimulation = FilmSimulation.CLASSIC_CHROME,
            captureDateTime = "2026:12:09 10:00:00",
            jpegImported = true,
            rawImported = false,
            videoImported = false,
            storageId = 0x0001_0001u,
        ),
        FrameGroupItem(
            group = MediaFrameGroup(
                baseName = "DSCF0002",
                jpeg = PtpObjectInfo(3u, "DSCF0002.JPG", 4_000_000L),
            ),
            filmSimulation = FilmSimulation.ACROS_R,
            captureDateTime = "2026:12:08 18:05:00",
            jpegImported = true,
            rawImported = false,
            videoImported = false,
            storageId = 0x0002_0001u,
        ),
    )

    @Test
    fun `filters by film simulation raw presence and unimported status`() {
        assertEquals(1, GalleryFilterLogic.filter(sample, GalleryFilterState(rawOnly = true)).size)
        assertEquals(1, GalleryFilterLogic.filter(sample, GalleryFilterState(unimportedOnly = true)).size)
        assertEquals(
            listOf("DSCF0002"),
            GalleryFilterLogic.filter(sample, GalleryFilterState(filmSimulation = FilmSimulation.ACROS_R))
                .map { it.group.baseName },
        )
        assertEquals(
            listOf("DSCF0001"),
            GalleryFilterLogic.filter(sample, GalleryFilterState(storageId = 0x0001_0001u))
                .map { it.group.baseName },
        )
        assertEquals(
            listOf("DSCF0002"),
            GalleryFilterLogic.filter(sample, GalleryFilterState(dateFolder = "2026-12-08"))
                .map { it.group.baseName },
        )
    }

    @Test
    fun `resolves JPEG RAW and Both handles for paired frames`() {
        val selected = setOf("DSCF0001")
        assertEquals(listOf(1u), GalleryFilterLogic.resolveHandles(sample, selected, PairImportChoice.JPEG_ONLY))
        assertEquals(listOf(2u), GalleryFilterLogic.resolveHandles(sample, selected, PairImportChoice.RAW_ONLY))
        assertEquals(listOf(1u, 2u), GalleryFilterLogic.resolveHandles(sample, selected, PairImportChoice.BOTH))
    }

    @Test
    fun `groups gallery items into date sections and formats speed and eta`() {
        val sections = groupByDateSection(sample)
        assertEquals(2, sections.size)
        assertEquals(listOf("DSCF0001"), sections[0].second.map { it.group.baseName })
        assertEquals("2026-12-08", sections[1].first)

        assertEquals("10.0 MB/s", formatSpeed(10L * 1024L * 1024L))
        assertEquals("500 KB/s", formatSpeed(500L * 1024L))
        assertEquals("45s", formatEta(45))
        assertEquals("2m 10s", formatEta(130))
    }
}
