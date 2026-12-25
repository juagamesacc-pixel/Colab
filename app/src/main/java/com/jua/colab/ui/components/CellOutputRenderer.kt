package com.jua.colab.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LinearScale
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jua.colab.domain.model.CellOutput
import com.jua.colab.domain.model.ParsedLoaderItem
import com.jua.colab.domain.model.ProgressOutputParser
import com.jua.colab.domain.model.coalesceStreamOutputs
import com.jua.colab.domain.model.formatStreamTextForDisplay
import com.jua.colab.ui.theme.CodeTextStyle
import com.jua.colab.ui.theme.StatusGreen
import com.jua.colab.ui.theme.UbuntuMonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun CellOutputsPanel(
    outputs: List<CellOutput>,
    cellId: String = "",
    showWhenEmpty: Boolean = false,
    isCellBusy: Boolean = false,
    isRefreshing: Boolean = false,
    isVmConnected: Boolean = false,
    onRefreshOutput: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (outputs.isEmpty() && !showWhenEmpty) return

    val context = LocalContext.current
    val coalescedOutputs = remember(outputs) { coalesceStreamOutputs(outputs) }
    val parsedSummary = remember(coalescedOutputs) {
        ProgressOutputParser.parseCombinedStreams(coalescedOutputs)
    }

    // Outputs stay collapsed by default; they auto-expand while the cell is
    // running and auto-collapse again when it finishes — unless the user
    // manually expanded them, which then sticks.
    var manualOutputExpanded by rememberSaveable(cellId) { mutableStateOf<Boolean?>(null) }
    val collapsed = manualOutputExpanded?.let { !it } ?: !isCellBusy
    var renderMarkdown by rememberSaveable(cellId) { mutableStateOf(false) }
    var showRawText by rememberSaveable(cellId) { mutableStateOf(false) }
    var wrapOverride by rememberSaveable(cellId) { mutableStateOf<Boolean?>(null) }
    var copiedRecently by remember { mutableStateOf(false) }
    var zoomedImage by remember { mutableStateOf<ImageBitmap?>(null) }

    val useVisualLoaders = !showRawText && !renderMarkdown && parsedSummary.loaders.isNotEmpty()
    // Single parsing pass for all three derived flags (previously each
    // remember re-parsed every output text on every stream update).
    val outputSummary = remember(coalescedOutputs, useVisualLoaders, renderMarkdown) {
        var count = if (useVisualLoaders) 1 else 0
        var hasMonoText = false
        var autoWrap = false
        coalescedOutputs.forEach { out ->
            val txt = when (out) {
                is CellOutput.Stream -> if (useVisualLoaders) ProgressOutputParser.parseText(out.text).logText else formatStreamTextForDisplay(out.text)
                is CellOutput.TextResult -> if (useVisualLoaders) ProgressOutputParser.parseText(out.text).logText else formatStreamTextForDisplay(out.text)
                else -> {
                    count++
                    ""
                }
            }
            if (txt.isNotEmpty()) {
                count++
                if (!renderMarkdown) hasMonoText = true
                if (shouldWrapMonospaceText(txt)) autoWrap = true
            }
        }
        Triple(count, hasMonoText, autoWrap)
    }
    val renderedBlocksCount = outputSummary.first
    val hasMonospaceText = outputSummary.second
    val autoWrapsDefault = outputSummary.third

    LaunchedEffect(copiedRecently) {
        if (copiedRecently) {
            delay(1500L)
            copiedRecently = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = if (collapsed) 0.dp else 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { manualOutputExpanded = collapsed }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (renderedBlocksCount > 0) "OUTPUT ($renderedBlocksCount)" else "OUTPUT",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Icon(
                    imageVector = if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    contentDescription = if (collapsed) "Expand outputs" else "Collapse outputs",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (onRefreshOutput != null) {
                    // Refresh output button: syncs real VM kernel state & recovers buffered logs
                    Surface(
                        onClick = { if (!isRefreshing) onRefreshOutput() },
                        shape = RoundedCornerShape(7.dp),
                        color = if (isRefreshing) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isRefreshing) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        ),
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("refresh_cell_output_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    strokeWidth = 1.75.dp,
                                    modifier = Modifier.size(14.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh cell output from VM",
                                    tint = if (isVmConnected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                if (hasMonospaceText) {
                    val wrapActive = wrapOverride ?: autoWrapsDefault
                    Surface(
                        onClick = { wrapOverride = !wrapActive },
                        shape = RoundedCornerShape(7.dp),
                        color = if (wrapActive) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (wrapActive) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        ),
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("toggle_output_wrap_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.WrapText,
                                contentDescription = if (wrapActive) "Disable log line wrapping" else "Wrap log lines",
                                tint = if (wrapActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                if (parsedSummary.loaders.isNotEmpty() && !renderMarkdown) {
                    val loadersActive = !showRawText
                    Surface(
                        onClick = { showRawText = !showRawText },
                        shape = RoundedCornerShape(7.dp),
                        color = if (loadersActive) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (loadersActive) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        ),
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("toggle_loader_cards_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.LinearScale,
                                contentDescription = if (loadersActive) "Show raw loader text" else "Show progress loader bars",
                                tint = if (loadersActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                if (coalescedOutputs.isNotEmpty()) {
                    // Mini icon button #1: Copy entire cell output to clipboard
                    Surface(
                        onClick = {
                            val plainOutput = buildCopyableOutputText(coalescedOutputs)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Cell Output", plainOutput))
                            copiedRecently = true
                        },
                        shape = RoundedCornerShape(7.dp),
                        color = if (copiedRecently) {
                            StatusGreen.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (copiedRecently) StatusGreen.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("copy_cell_output_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (copiedRecently) Icons.Default.Check else Icons.Default.ContentCopy,
                                contentDescription = if (copiedRecently) "Copied output" else "Copy cell output",
                                tint = if (copiedRecently) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    // Mini icon button #2: Toggle Markdown rendering ON/OFF
                    Surface(
                        onClick = { renderMarkdown = !renderMarkdown },
                        shape = RoundedCornerShape(7.dp),
                        color = if (renderMarkdown) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (renderMarkdown) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        ),
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("toggle_output_markdown_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (renderMarkdown) Icons.AutoMirrored.Filled.Article else Icons.Default.Code,
                                contentDescription = if (renderMarkdown) "Disable Markdown rendering" else "Enable Markdown rendering",
                                tint = if (renderMarkdown) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = !collapsed) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (coalescedOutputs.isEmpty()) {
                    Text(
                        text = if (isRefreshing) "Syncing output from VM..." else "No output captured yet. Tap refresh to sync from VM.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (useVisualLoaders) {
                    LoaderProgressSection(
                        loaders = parsedSummary.loaders,
                        isCellBusy = isCellBusy,
                        cellId = cellId
                    )
                }
                coalescedOutputs.forEach { out ->
                    when (out) {
                        is CellOutput.Stream -> {
                            val isErr = out.name == "stderr"
                            val displayText = if (useVisualLoaders) {
                                ProgressOutputParser.parseText(out.text).logText
                            } else {
                                formatStreamTextForDisplay(out.text)
                            }
                            if (displayText.isNotEmpty()) {
                                if (renderMarkdown && !isErr) {
                                    MarkdownOutputView(
                                        markdown = displayText,
                                        baseColor = MaterialTheme.colorScheme.onSurface
                                    )
                                } else {
                                    val wrapText = wrapOverride ?: shouldWrapMonospaceText(displayText)
                                    MonospaceOutputBlock(
                                        text = displayText,
                                        color = if (isErr) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        softWrap = wrapText
                                    )
                                }
                            }
                        }
                        is CellOutput.TextResult -> {
                            val displayText = if (useVisualLoaders) {
                                ProgressOutputParser.parseText(out.text).logText
                            } else {
                                formatStreamTextForDisplay(out.text)
                            }
                            if (displayText.isNotEmpty()) {
                                if (renderMarkdown) {
                                    MarkdownOutputView(
                                        markdown = displayText,
                                        baseColor = MaterialTheme.colorScheme.secondary
                                    )
                                } else {
                                    val wrapText = wrapOverride ?: shouldWrapMonospaceText(displayText)
                                    MonospaceOutputBlock(
                                        text = displayText,
                                        color = MaterialTheme.colorScheme.secondary,
                                        softWrap = wrapText
                                    )
                                }
                            }
                        }
                        is CellOutput.ErrorOutput -> {
                            SelectionContainer {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f))
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        text = "${out.ename}: ${out.evalue}",
                                        style = CodeTextStyle.copy(
                                            fontFamily = UbuntuMonoFontFamily,
                                            color = MaterialTheme.colorScheme.error,
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                    if (out.traceback.isNotEmpty()) {
                                        Spacer(Modifier.padding(top = 4.dp))
                                        val density = LocalDensity.current
                                        var traceWidthPx by remember { mutableIntStateOf(0) }
                                        val minW = with(density) { traceWidthPx.toDp() }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .onSizeChanged { traceWidthPx = it.width }
                                                .horizontalScroll(rememberScrollState())
                                        ) {
                                            Text(
                                                text = out.traceback.joinToString("\n"),
                                                softWrap = false,
                                                style = CodeTextStyle.copy(
                                                    fontFamily = UbuntuMonoFontFamily,
                                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                                    fontSize = CodeTextStyle.fontSize * 0.9f
                                                ),
                                                modifier = Modifier
                                                    .widthIn(min = minW)
                                                    .padding(end = 12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is CellOutput.ImageOutput -> {
                            val bitmap by produceState<ImageBitmap?>(null, out.base64Data) {
                                value = withContext(Dispatchers.IO) { decodeBase64Bitmap(out.base64Data) }
                            }
                            if (bitmap != null) {
                                val imageBitmap = requireNotNull(bitmap)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White)
                                        .clickable { zoomedImage = imageBitmap }
                                ) {
                                    Image(
                                        bitmap = imageBitmap,
                                        contentDescription = "Cell plot output",
                                        contentScale = ContentScale.FillWidth,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 320.dp)
                                            .padding(4.dp)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = Color.Black.copy(alpha = 0.65f),
                                        contentColor = Color.White,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ZoomIn,
                                            contentDescription = "Zoom plot",
                                            tint = Color.White,
                                            modifier = Modifier
                                                .padding(6.dp)
                                                .size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                        is CellOutput.HtmlOutput -> {
                            AndroidView(
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        settings.javaScriptEnabled = false
                                        settings.allowFileAccess = false
                                        settings.allowContentAccess = false
                                        isHorizontalScrollBarEnabled = true
                                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    }
                                },
                                update = { webView ->
                                    val wrapped = """
                                        <html><body style="color:#E6EDF3;font-family:sans-serif;font-size:13px;margin:0;overflow-x:auto;">
                                        ${out.html}
                                        </body></html>
                                    """.trimIndent()
                                    webView.loadDataWithBaseURL(null, wrapped, "text/html", "utf-8", null)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 40.dp, max = 260.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    zoomedImage?.let { img ->
        Dialog(
            onDismissRequest = { zoomedImage = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            var scale by remember { mutableFloatStateOf(1f) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.95f))
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                        }
                    }
            ) {
                Image(
                    bitmap = img,
                    contentDescription = "Zoomed plot output",
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(scaleX = scale, scaleY = scale)
                        .padding(16.dp)
                )
                IconButton(
                    onClick = { zoomedImage = null },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close zoomed plot",
                        tint = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun LoaderProgressSection(
    loaders: List<ParsedLoaderItem>,
    isCellBusy: Boolean,
    cellId: String
) {
    var showAllLoaders by rememberSaveable(cellId) { mutableStateOf(false) }

    val (collapsedLoaders, featuredLoaders) = remember(loaders) {
        if (loaders.size <= 2) {
            emptyList<ParsedLoaderItem>() to loaders
        } else {
            val activeNonSuperseded = loaders.filter { !it.isCompleted && !it.isSuperseded }
            val featuredIds: Set<String> = when {
                activeNonSuperseded.isNotEmpty() -> {
                    activeNonSuperseded.takeLast(3).mapTo(HashSet()) { it.id }
                }
                else -> {
                    // All loaders either completed or superseded — feature the latest step card
                    setOf(loaders.last().id)
                }
            }
            val hidden = loaders.filterNot { it.id in featuredIds }
            val visible = loaders.filter { it.id in featuredIds }
            hidden to visible
        }
    }

    val completedCount = remember(loaders) { loaders.count { it.isCompleted } }
    val collapsedCompletedCount = remember(collapsedLoaders) { collapsedLoaders.count { it.isCompleted } }
    val collapsedEarlierCount = remember(collapsedLoaders) { collapsedLoaders.size - collapsedCompletedCount }

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cell_loader_progress_section")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "PROGRESS (${loaders.size})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            if (loaders.size > 1) {
                val summaryBadge = when {
                    completedCount == loaders.size -> "All $completedCount done"
                    completedCount > 0 -> "$completedCount/${loaders.size} done"
                    isCellBusy -> "Running"
                    else -> "Stopped"
                }
                Text(
                    text = summaryBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (completedCount == loaders.size) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (collapsedLoaders.isNotEmpty()) {
            val summaryLabel = buildString {
                if (collapsedCompletedCount > 0) {
                    append("$collapsedCompletedCount completed")
                }
                if (collapsedEarlierCount > 0) {
                    if (isNotEmpty()) append(" • ")
                    append("$collapsedEarlierCount earlier ${if (collapsedEarlierCount == 1) "step" else "steps"}")
                }
            }
            Surface(
                onClick = { showAllLoaders = !showAllLoaders },
                shape = RoundedCornerShape(9.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (collapsedCompletedCount == collapsedLoaders.size) {
                        StatusGreen.copy(alpha = 0.4f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("toggle_collapsed_loaders_button")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (collapsedCompletedCount > 0) Icons.Default.DoneAll else Icons.Default.LinearScale,
                        contentDescription = null,
                        tint = if (collapsedCompletedCount == collapsedLoaders.size) {
                            StatusGreen
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = summaryLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (showAllLoaders) "Hide" else "Show all",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        imageVector = if (showAllLoaders) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (showAllLoaders) "Hide earlier progress bars" else "Show all progress bars",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            AnimatedVisibility(visible = showAllLoaders) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    collapsedLoaders.forEach { loader ->
                        CanvasLoaderCard(
                            loader = loader,
                            isCellBusy = isCellBusy
                        )
                    }
                }
            }
        }

        featuredLoaders.forEach { loader ->
            CanvasLoaderCard(
                loader = loader,
                isCellBusy = isCellBusy
            )
        }
    }
}

@Composable
private fun CanvasLoaderCard(
    loader: ParsedLoaderItem,
    isCellBusy: Boolean
) {
    val isComplete = loader.isCompleted
    val isActivelyRunning = isCellBusy && !isComplete && !loader.isSuperseded
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    val animatedFraction by animateFloatAsState(
        targetValue = (loader.progressFraction ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 220),
        label = "loader_fraction"
    )

    val indeterminateShift = if (loader.isIndeterminate && isActivelyRunning) {
        val transition = rememberInfiniteTransition(label = "loader_indeterminate")
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.05f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1250, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "loader_sweep"
        ).value
    } else {
        0f
    }

    val pulseAlpha = if (isActivelyRunning) {
        val pulseTransition = rememberInfiniteTransition(label = "loader_dot_pulse")
        pulseTransition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "loader_dot_alpha"
        ).value
    } else {
        1f
    }

    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            width = 1.dp,
            color = when {
                isComplete -> StatusGreen.copy(alpha = 0.45f)
                isActivelyRunning -> primary.copy(alpha = 0.35f)
                else -> MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("loader_card_${loader.id}")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isComplete) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Completed",
                        tint = StatusGreen,
                        modifier = Modifier.size(14.dp)
                    )
                } else {
                    val dotColor = if (isActivelyRunning) primary.copy(alpha = pulseAlpha) else onSurfaceVariant.copy(alpha = 0.6f)
                    Canvas(modifier = Modifier.size(8.dp)) {
                        drawCircle(color = dotColor)
                    }
                }

                Text(
                    text = loader.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (loader.isSuperseded) onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                val badgeText = when {
                    isComplete -> "100%"
                    loader.isSuperseded -> "Earlier"
                    loader.isIndeterminate && isActivelyRunning -> "Running"
                    !isCellBusy && (loader.percent == null || loader.percent == 0) -> "Stopped"
                    !isCellBusy && loader.percent != null -> "${loader.percent}% • Stopped"
                    loader.percent != null -> "${loader.percent}%"
                    else -> "${(animatedFraction * 100).toInt()}%"
                }
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = UbuntuMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = when {
                        isComplete -> StatusGreen
                        isActivelyRunning -> primary
                        else -> onSurfaceVariant
                    }
                )
            }

            // Custom Canvas horizontal loader bar
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
            ) {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = trackColor,
                    cornerRadius = radius
                )

                if (loader.isIndeterminate && isActivelyRunning) {
                    val pillW = size.width * 0.34f
                    val startX = (indeterminateShift * size.width).coerceAtLeast(0f)
                    val endX = (indeterminateShift * size.width + pillW).coerceAtMost(size.width)
                    val visibleW = (endX - startX).coerceAtLeast(0f)
                    if (visibleW > 0f) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    primary.copy(alpha = 0.25f),
                                    primary,
                                    secondary
                                ),
                                startX = startX,
                                endX = startX + visibleW
                            ),
                            topLeft = Offset(startX, 0f),
                            size = Size(visibleW, size.height),
                            cornerRadius = radius
                        )
                    }
                } else {
                    val fillWidth = (size.width * animatedFraction).coerceIn(0f, size.width)
                    if (fillWidth > 0f) {
                        val barBrush = if (isComplete) {
                            Brush.horizontalGradient(listOf(StatusGreen.copy(alpha = 0.82f), StatusGreen))
                        } else {
                            Brush.horizontalGradient(listOf(primary, secondary))
                        }
                        drawRoundRect(
                            brush = barBrush,
                            topLeft = Offset.Zero,
                            size = Size(fillWidth, size.height),
                            cornerRadius = radius
                        )
                        if (isActivelyRunning && fillWidth >= size.height) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.65f),
                                radius = size.height * 0.28f,
                                center = Offset(fillWidth - size.height * 0.5f, size.height / 2f)
                            )
                        }
                    }
                }
            }

            if (loader.countText != null || loader.timingText != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = loader.countText.orEmpty(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = UbuntuMonoFontFamily
                        ),
                        color = onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (loader.timingText != null) {
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = loader.timingText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = UbuntuMonoFontFamily
                            ),
                            color = onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonospaceOutputBlock(
    text: String,
    color: Color,
    softWrap: Boolean
) {
    if (softWrap) {
        SelectionContainer {
            Text(
                text = text,
                softWrap = true,
                style = CodeTextStyle.copy(
                    fontFamily = UbuntuMonoFontFamily,
                    color = color
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    } else {
        HorizontalScrollMonospaceOutput(text = text, color = color)
    }
}

private fun shouldWrapMonospaceText(text: String): Boolean {
    if (text.contains('\u2500') || text.contains('\u2502') || text.contains('\u250C') ||
        text.contains('\u2514') || text.contains('\u2550') || text.contains('\u2551')
    ) {
        return false
    }
    val lines = text.lineSequence().take(40).toList()
    val tabularLines = lines.count { line ->
        line.contains("+---") ||
            line.contains("---->") ||
            line.contains("^^^^") ||
            Regex("""^\s*\|.+\|\s*$""").matches(line) ||
            Regex("""\S\s{4,}\S""").containsMatchIn(line)
    }
    return tabularLines < 2
}

@Composable
private fun HorizontalScrollMonospaceOutput(
    text: String,
    color: Color
) {
    SelectionContainer {
        // BoxWithConstraints avoids an onSizeChanged state write (and the
        // recomposition it triggers) every time the pane is measured.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            val minWidth = maxWidth
            Text(
                text = text,
                softWrap = false,
                style = CodeTextStyle.copy(
                    fontFamily = UbuntuMonoFontFamily,
                    color = color
                ),
                modifier = Modifier
                    .widthIn(min = minWidth)
                    .padding(end = 12.dp)
            )
        }
    }
}

private fun buildCopyableOutputText(outputs: List<CellOutput>): String {
    val htmlTagRegex = Regex("<[^>]+>")
    return outputs.mapNotNull { out ->
        when (out) {
            is CellOutput.Stream -> formatStreamTextForDisplay(out.text)
            is CellOutput.TextResult -> formatStreamTextForDisplay(out.text)
            is CellOutput.ErrorOutput -> buildString {
                append("${out.ename}: ${out.evalue}")
                if (out.traceback.isNotEmpty()) {
                    append('\n')
                    append(out.traceback.joinToString("\n"))
                }
            }
            is CellOutput.HtmlOutput -> out.html.replace(htmlTagRegex, "").trim()
            is CellOutput.ImageOutput -> "[${out.mimeType} image]"
        }.takeIf { it.isNotEmpty() }
    }.joinToString("\n\n")
}

private fun decodeBase64Bitmap(raw: String): ImageBitmap? {
    return runCatching {
        val cleaned = raw.substringAfter("base64,").trim()
        val bytes = Base64.decode(cleaned, Base64.DEFAULT)
        // Downsample very large plots so decode + memory stay cheap; the
        // on-card display caps at 320.dp tall and zoom still gets ~1600px.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > 1600 || bounds.outHeight / sampleSize > 1600) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }.getOrNull()
}
