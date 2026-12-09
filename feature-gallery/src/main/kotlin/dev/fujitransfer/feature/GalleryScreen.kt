package dev.fujitransfer.feature

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.data.ConnectionState
import dev.fujitransfer.data.FrameGroupItem
import dev.fujitransfer.data.media.MediaSubfolderFormatter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun GalleryScreen(
    viewModel: FujiTransferViewModel,
    onOpenViewer: (baseName: String) -> Unit,
) {
    val connection by viewModel.connectionState.collectAsState()
    val groups by viewModel.filteredGroups.collectAsState()
    val selected by viewModel.selectedBaseNames.collectAsState()
    val filter by viewModel.filterState.collectAsState()
    val filmSims by viewModel.availableFilmSimulations.collectAsState()
    val storageIds by viewModel.storageIds.collectAsState()
    val dates by viewModel.availableDates.collectAsState()
    val importChoice by viewModel.importChoice.collectAsState()

    Scaffold(
        bottomBar = {
            if (selected.isNotEmpty()) {
                BottomAppBar {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${selected.size} selected", fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { viewModel.clearSelection() }) { Text("Clear") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    val next = when (importChoice) {
                                        PairImportChoice.JPEG_ONLY -> PairImportChoice.BOTH
                                        PairImportChoice.BOTH -> PairImportChoice.RAW_ONLY
                                        PairImportChoice.RAW_ONLY -> PairImportChoice.JPEG_ONLY
                                    }
                                    viewModel.setImportChoice(next)
                                },
                            ) {
                                Text(importChoice.label)
                            }
                            Button(onClick = { viewModel.importSelected() }) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(" Import", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (connection !is ConnectionState.Ready) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(48.dp))
                        Text("Connect a Fujifilm camera on Home to browse photos.")
                    }
                }
                return@Column
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { viewModel.selectAllVisibleUnimported() }) {
                    Icon(Icons.Default.SelectAll, contentDescription = "Select all unimported")
                }
                if (dates.isNotEmpty()) {
                    IconButton(onClick = { viewModel.selectLatestDateUnimported() }) {
                        Icon(Icons.Default.Today, contentDescription = "Select latest shoot date")
                    }
                }
                FilterChip(
                    selected = filter.unimportedOnly,
                    onClick = { viewModel.setUnimportedOnly(!filter.unimportedOnly) },
                    label = { Text("New only") },
                )
                FilterChip(
                    selected = filter.rawOnly,
                    onClick = { viewModel.setRawOnly(!filter.rawOnly) },
                    label = { Text("Has RAF") },
                )
                if (storageIds.size > 1) {
                    storageIds.forEachIndexed { idx, slotId ->
                        FilterChip(
                            selected = filter.storageId == slotId,
                            onClick = {
                                viewModel.setStorageIdFilter(if (filter.storageId == slotId) null else slotId)
                            },
                            label = { Text("Slot ${idx + 1}") },
                        )
                    }
                }
                for (date in dates.take(5)) {
                    FilterChip(
                        selected = filter.dateFolder == date,
                        onClick = {
                            viewModel.setDateFilter(if (filter.dateFolder == date) null else date)
                        },
                        label = { Text(date) },
                    )
                }
                for (sim in filmSims) {
                    FilterChip(
                        selected = filter.filmSimulation == sim,
                        onClick = {
                            viewModel.setFilmSimulationFilter(if (filter.filmSimulation == sim) null else sim)
                        },
                        label = { Text(sim.displayName) },
                    )
                }
            }

            val sections = remember(groups) { groupByDateSection(groups) }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 116.dp),
                contentPadding = PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                sections.forEach { (sectionTitle, sectionItems) ->
                    item(
                        key = "header_$sectionTitle",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        Text(
                            text = sectionTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                        )
                    }
                    items(sectionItems, key = { it.group.baseName }) { item ->
                        GalleryGroupTile(
                            item = item,
                            selected = item.group.baseName in selected,
                            onVisible = { viewModel.prioritizeHandle(item.group.primary.handle) },
                            loadThumbnail = { viewModel.loadThumbnail(item.group.primary.handle) },
                            onClick = {
                                if (selected.isNotEmpty()) viewModel.toggleSelect(item.group.baseName)
                                else onOpenViewer(item.group.baseName)
                            },
                            onLongClick = { viewModel.toggleSelect(item.group.baseName) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryGroupTile(
    item: FrameGroupItem,
    selected: Boolean,
    onVisible: () -> Unit,
    loadThumbnail: suspend () -> ByteArray?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var bitmap by remember(item.group.primary.handle) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.group.primary.handle, item.exif.orientation) {
        onVisible()
        val bytes = loadThumbnail()
        if (bytes != null) {
            bitmap = withContext(Dispatchers.Default) {
                OrientedBitmapDecoder.decode(bytes, fallbackOrientation = item.exif.orientation)
            }
        }
    }

    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(
                if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape)
                else Modifier,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = item.group.primary.filename,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Top-left format / pair badge
        val formatBadge = when {
            item.group.hasPair -> "JPG+RAW"
            item.group.raw != null -> "RAF"
            item.group.video != null -> "MOV"
            else -> null
        }
        if (formatBadge != null) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
            ) {
                Text(
                    text = formatBadge,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
        }

        // Top-right imported/selected indicator
        if (selected || (item.jpegImported && (item.group.raw == null || item.rawImported))) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF4CAF50),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(20.dp),
            )
        }

        // Bottom Film Simulation badge
        if (item.filmSimulation != FilmSimulation.UNKNOWN) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp),
            ) {
                Text(
                    text = item.filmSimulation.displayName,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
        }
    }
}

internal fun groupByDateSection(
    groups: List<FrameGroupItem>,
    nowMillis: Long = System.currentTimeMillis(),
): List<Pair<String, List<FrameGroupItem>>> {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val today = fmt.format(cal.time)
    cal.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = fmt.format(cal.time)

    val bucketed = LinkedHashMap<String, MutableList<FrameGroupItem>>()
    for (item in groups) {
        val dateStr = MediaSubfolderFormatter.extractDateFolder(item.captureDateTime)
        val label = when (dateStr) {
            null -> "Other"
            today -> "Today"
            yesterday -> "Yesterday"
            else -> dateStr
        }
        bucketed.getOrPut(label) { mutableListOf() }.add(item)
    }
    return bucketed.entries.map { it.key to it.value }
}
