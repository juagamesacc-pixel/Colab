package com.jua.colab.ui.viewers

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.domain.model.FileKind
import com.jua.colab.domain.model.RemoteFilePreview
import com.jua.colab.domain.model.fileExtensionOf
import com.jua.colab.ui.components.GlassCard
import com.jua.colab.ui.components.GradientIconBox
import com.jua.colab.ui.components.MarkdownOutputView
import com.jua.colab.ui.components.StatusPill
import com.jua.colab.ui.components.SyntaxHighlightedCodeEditor
import com.jua.colab.ui.theme.BrandBrush
import com.jua.colab.ui.theme.OnBrandGradient
import com.jua.colab.ui.theme.StatusWarning
import kotlinx.coroutines.delay

/**
 * Built-in editable code / text / markdown viewer with syntax highlighting,
 * line numbers, undo, font sizing and save-back-to-VM.
 */
@Composable
fun CodeFileViewer(
    preview: RemoteFilePreview,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var text by remember(preview.path) { mutableStateOf(preview.content) }
    var fontSize by remember(preview.path) { mutableIntStateOf(13) }
    val history = remember(preview.path) { mutableStateListOf<String>() }
    var copied by remember { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }
    var markdownPreview by remember(preview.path) { mutableStateOf(true) }

    val dirty = text != preview.content
    val isMarkdown = preview.kind == FileKind.MARKDOWN
    val lineCount = remember(text) { text.count { it == '\n' } + 1 }

    fun attemptDismiss() {
        if (dirty) showDiscard = true else onDismiss()
    }
    BackHandler { attemptDismiss() }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600L)
            copied = false
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // ── Header ──────────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { attemptDismiss() }, modifier = Modifier.testTag("code_viewer_back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to files")
            }
            GradientIconBox(icon = Icons.Default.Code, size = 36.dp, corner = 11.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preview.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = preview.path,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = {
                    if (history.isNotEmpty()) {
                        text = history.removeAt(history.lastIndex)
                    }
                },
                enabled = history.isNotEmpty(),
                modifier = Modifier.testTag("code_viewer_undo")
            ) {
                Icon(
                    Icons.Default.Undo,
                    contentDescription = "Undo",
                    tint = if (history.isNotEmpty()) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    }
                )
            }
            IconButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(preview.fileName, text))
                    copied = true
                },
                modifier = Modifier.testTag("code_viewer_copy")
            ) {
                Icon(
                    if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                    contentDescription = if (copied) "Copied" else "Copy all"
                )
            }
            IconButton(onClick = onDownload, modifier = Modifier.testTag("code_viewer_download")) {
                Icon(Icons.Default.Download, contentDescription = "Download file")
            }
        }

        // ── Meta row ────────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val ext = fileExtensionOf(preview.path).ifBlank { "txt" }.uppercase()
            StatusPill(
                text = ext,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
            StatusPill(
                text = "$lineCount lines",
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (dirty) {
                StatusPill(
                    text = "Unsaved changes",
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    dotColor = StatusWarning
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = { fontSize = (fontSize - 1).coerceAtLeast(10) },
                modifier = Modifier.size(36.dp).testTag("code_viewer_font_down")
            ) {
                Icon(Icons.Default.TextDecrease, contentDescription = "Decrease font size", modifier = Modifier.size(18.dp))
            }
            Text(
                text = "${fontSize}sp",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            IconButton(
                onClick = { fontSize = (fontSize + 1).coerceAtMost(20) },
                modifier = Modifier.size(36.dp).testTag("code_viewer_font_up")
            ) {
                Icon(Icons.Default.TextIncrease, contentDescription = "Increase font size", modifier = Modifier.size(18.dp))
            }
        }

        if (isMarkdown) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { markdownPreview = true },
                    shape = RoundedCornerShape(12.dp),
                    color = if (markdownPreview) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (markdownPreview) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("code_viewer_preview_tab")
                ) {
                    Text(
                        text = "Preview",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(vertical = 9.dp)
                    )
                }
                Surface(
                    onClick = { markdownPreview = false },
                    shape = RoundedCornerShape(12.dp),
                    color = if (!markdownPreview) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (!markdownPreview) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("code_viewer_edit_tab")
                ) {
                    Text(
                        text = "Edit",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(vertical = 9.dp)
                    )
                }
            }
        }

        // ── Editor / markdown preview ───────────────────────────────────────
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
        ) {
            GlassCard(modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                if (isMarkdown && markdownPreview) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp)
                    ) {
                        MarkdownOutputView(markdown = text)
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        SyntaxHighlightedCodeEditor(
                            code = text,
                            onCodeChange = { newText ->
                                if (history.lastOrNull() != text) {
                                    history.add(text)
                                    if (history.size > 60) history.removeAt(0)
                                }
                                text = newText
                            },
                            isMarkdown = isMarkdown,
                            cellTestTag = "code_file_editor",
                            language = fileExtensionOf(preview.path),
                            placeholder = "Empty file — start typing…",
                            fontSizeSp = fontSize
                        )
                    }
                }
            }
        }

        // ── Footer / save ───────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${text.length} chars · edits save back to the VM",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Surface(
                onClick = { if (dirty) onSave(text) },
                enabled = dirty,
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("code_viewer_save")
            ) {
                Row(
                    modifier = Modifier
                        .background(if (dirty) BrandBrush else androidx.compose.ui.graphics.Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainerHigh)))
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Save,
                        contentDescription = null,
                        tint = if (dirty) OnBrandGradient else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = if (dirty) "Save to VM" else "Saved",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (dirty) OnBrandGradient else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("You have unsaved edits to ${preview.fileName}. Closing now will lose them.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscard = false
                        onDismiss()
                    },
                    modifier = Modifier.testTag("code_viewer_discard_confirm")
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscard = false }) { Text("Keep editing") }
            }
        )
    }
}
