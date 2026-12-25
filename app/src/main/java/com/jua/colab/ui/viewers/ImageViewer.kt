package com.jua.colab.ui.viewers

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RotateRight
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.domain.model.RemoteFilePreview
import com.jua.colab.domain.model.fileExtensionOf
import com.jua.colab.ui.components.GlowDot
import com.jua.colab.ui.components.GradientButton
import com.jua.colab.ui.components.StatusPill
import com.jua.colab.ui.components.formatFileSize
import com.jua.colab.ui.theme.glowBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Built-in image viewer: pinch-zoom, pan, double-tap zoom, rotate and
 * fit/reset — over a deep backdrop with a soft cyan glow.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImageViewer(
    preview: RemoteFilePreview,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onDismiss() }

    var painter by remember(preview.path) { mutableStateOf<BitmapPainter?>(null) }
    var dimensions by remember(preview.path) { mutableStateOf<Pair<Int, Int>?>(null) }
    var failed by remember(preview.path) { mutableStateOf(false) }

    var scale by remember(preview.path) { mutableFloatStateOf(1f) }
    var offset by remember(preview.path) { mutableStateOf(Offset.Zero) }
    var rotation by remember(preview.path) { mutableFloatStateOf(0f) }

    LaunchedEffect(preview.path) {
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = if (preview.format == "base64") {
                    Base64.decode(preview.content, Base64.DEFAULT)
                } else {
                    preview.content.toByteArray(Charsets.ISO_8859_1)
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }
        if (decoded == null) {
            failed = true
        } else {
            dimensions = decoded.width to decoded.height
            painter = BitmapPainter(decoded.asImageBitmap())
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF050310))
    ) {
        // Ambient cyan glow behind the image
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(420.dp)
                .background(glowBrush(MaterialTheme.colorScheme.secondary, 0.14f))
        )

        val currentPainter = painter
        if (currentPainter != null) {
            Image(
                painter = currentPainter,
                contentDescription = preview.fileName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("image_viewer_image")
                    .pointerInput(preview.path) {
                        detectTransformGestures { _, pan, zoom, rot ->
                            scale = (scale * zoom).coerceIn(0.4f, 8f)
                            offset += pan
                            if (rot != 0f) rotation += rot
                        }
                    }
                    .pointerInput(preview.path) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                    rotation = 0f
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                        rotationZ = rotation
                    }
            )
        } else if (!failed) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = MaterialTheme.colorScheme.secondary
            )
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    Icons.Default.BrokenImage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(52.dp)
                )
                Spacer(Modifier.size(14.dp))
                Text(
                    text = "Couldn't decode this image",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFF1ECFF)
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = "The format may be unsupported. Download the original file to view it elsewhere.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFA99DCB)
                )
                Spacer(Modifier.size(18.dp))
                GradientButton(
                    text = "Download original",
                    onClick = onDownload,
                    icon = Icons.Default.Download,
                    modifier = Modifier.fillMaxWidth(0.8f)
                )
            }
        }

        // ── Top bar ─────────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                    )
                )
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("image_viewer_back")) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to files",
                        tint = Color.White
                    )
                }
                GlowDot(color = MaterialTheme.colorScheme.secondary, size = 7.dp)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = preview.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildString {
                        append(fileExtensionOf(preview.path).uppercase().ifBlank { "IMAGE" })
                        dimensions?.let { append(" · ${it.first}×${it.second}") }
                        preview.sizeBytes?.let { append(" · ${formatFileSize(it)}") }
                        if (scale != 1f) append(" · ${(scale * 100).toInt()}%")
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFC9C0E6),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDownload, modifier = Modifier.testTag("image_viewer_download")) {
                    Icon(Icons.Default.Download, contentDescription = "Download image", tint = Color.White)
                }
            }
        }

        // ── Bottom control pill ─────────────────────────────────────────────
        if (currentPainter != null) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xFF120E20).copy(alpha = 0.82f),
                contentColor = Color.White,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 22.dp)
                    .testTag("image_viewer_controls")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            scale = 1f
                            offset = Offset.Zero
                            rotation = 0f
                        },
                        modifier = Modifier.testTag("image_viewer_reset")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reset view", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    IconButton(
                        onClick = { rotation += 90f },
                        modifier = Modifier.testTag("image_viewer_rotate")
                    ) {
                        Icon(Icons.Default.RotateRight, contentDescription = "Rotate 90°", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    StatusPill(
                        text = if (scale == 1f) "Fit" else "${(scale * 100).toInt()}%",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        text = "Pinch · drag · double-tap",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFA99DCB)
                    )
                }
            }
        }

        // Decorative image glyph in a corner when there's no bitmap yet
        if (currentPainter == null && !failed) {
            Icon(
                Icons.Default.Image,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.25f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(120.dp)
                    .padding(top = 40.dp)
            )
        }
    }
}
