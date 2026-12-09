package dev.fujitransfer.feature

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.data.FrameGroupItem
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    baseName: String,
    viewModel: FujiTransferViewModel,
    onBack: () -> Unit,
) {
    val groups by viewModel.filteredGroups.collectAsState()
    val initialIndex = remember(baseName, groups) {
        groups.indexOfFirst { it.group.baseName == baseName }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { groups.size.coerceAtLeast(1) })
    val item = groups.getOrNull(pagerState.currentPage)

    var showExifSheet by remember { mutableStateOf(false) }
    var zoomedPage by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        zoomedPage = false
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(item?.group?.primary?.filename ?: baseName, color = Color.White)
                        item?.captureDateTime?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                actions = {
                    if (item != null) {
                        IconButton(onClick = { showExifSheet = true }) {
                            Icon(Icons.Default.Info, contentDescription = "EXIF and Recipe", tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black.copy(alpha = 0.7f)),
            )
        },
        bottomBar = {
            if (item != null) {
                Surface(color = Color.Black.copy(alpha = 0.85f)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (item.filmSimulation != FilmSimulation.UNKNOWN) {
                                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(6.dp)) {
                                    Text(
                                        item.filmSimulation.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            val exif = item.exif
                            val exposureSnippet = listOfNotNull(
                                exif.focalLengthMm?.let { "${it.toInt()}mm" },
                                exif.fNumber?.let { "f/${"%.1f".format(Locale.US, it)}" },
                                exif.exposureTimeLabel,
                                exif.iso?.let { "ISO $it" },
                            ).joinToString(" • ")
                            if (exposureSnippet.isNotEmpty()) {
                                Text(exposureSnippet, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            } else if (item.group.hasPair) {
                                Text("Paired JPG + RAF", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.importSingleGroup(item, PairImportChoice.JPEG_ONLY) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null)
                                Text(" Import Primary")
                            }
                            if (item.group.raw != null) {
                                OutlinedButton(
                                    onClick = { viewModel.importSingleGroup(item, PairImportChoice.BOTH) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Import JPG + RAF", color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        if (groups.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                Text("No media selected", color = Color.LightGray)
            }
        } else {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomedPage,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(Color.Black),
            ) { page ->
                val pageItem = groups[page]
                ViewerPage(
                    item = pageItem,
                    loadFull = { viewModel.loadFullPreview(pageItem.group.primary.handle) },
                    loadThumb = { viewModel.loadThumbnail(pageItem.group.primary.handle) },
                    onZoomChanged = { zoomed ->
                        if (page == pagerState.currentPage) zoomedPage = zoomed
                    },
                )
            }
        }
    }

    if (showExifSheet && item != null) {
        ModalBottomSheet(onDismissRequest = { showExifSheet = false }) {
            ExifAndRecipeSheet(item = item)
        }
    }
}

@Composable
private fun ViewerPage(
    item: FrameGroupItem,
    loadFull: suspend () -> ByteArray?,
    loadThumb: suspend () -> ByteArray?,
    onZoomChanged: (Boolean) -> Unit,
) {
    var previewBitmap by remember(item.group.primary.handle) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(item.group.primary.handle) { mutableStateOf(true) }
    var scale by remember(item.group.primary.handle) { mutableFloatStateOf(1f) }
    var offset by remember(item.group.primary.handle) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(item.group.primary.handle) {
        loading = true
        val bytes = loadFull() ?: loadThumb()
        previewBitmap = bytes?.let {
            withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
            }
        }
        loading = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(item.group.primary.handle) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                            onZoomChanged(false)
                        } else {
                            scale = 2.5f
                            onZoomChanged(true)
                        }
                    },
                )
            }
            .pointerInput(item.group.primary.handle) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 6f)
                    scale = nextScale
                    offset = if (nextScale <= 1.02f) Offset.Zero else offset + pan
                    onZoomChanged(nextScale > 1.02f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> CircularProgressIndicator()
            previewBitmap != null -> Image(
                bitmap = previewBitmap!!,
                contentDescription = item.group.baseName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
            else -> Text("Preview unavailable", color = Color.LightGray)
        }
    }
}

@Composable
private fun ExifAndRecipeSheet(item: FrameGroupItem) {
    val exif = item.exif
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Frame & Recipe Details", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        InfoRow("File", item.group.primary.filename)
        item.group.raw?.let { InfoRow("RAW Pair", "${it.filename} (${it.sizeBytes / (1024 * 1024)} MB)") }
        exif.cameraModel?.let { InfoRow("Camera", it) }
        item.captureDateTime?.let { InfoRow("Captured", it) }

        val shotMeta = listOfNotNull(
            exif.focalLengthMm?.let { "${it.toInt()} mm" },
            exif.fNumber?.let { "f/${"%.1f".format(Locale.US, it)}" },
            exif.exposureTimeLabel,
            exif.iso?.let { "ISO $it" },
        ).joinToString("  •  ")
        if (shotMeta.isNotEmpty()) {
            InfoRow("Exposure", shotMeta)
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Text("Fujifilm Film Recipe", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        InfoRow("Film Simulation", item.filmSimulation.displayName)
        exif.dynamicRange?.let { InfoRow("Dynamic Range", it) }
        exif.highlightTone?.let { InfoRow("Highlight Tone", it) }
        exif.shadowTone?.let { InfoRow("Shadow Tone", it) }
        exif.colorChrome?.let { InfoRow("Color Chrome Effect", it) }
        exif.sharpness?.let { InfoRow("Sharpness", it) }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
