package com.jua.colab.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddToDrive
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.domain.model.DownloadStatus
import com.jua.colab.domain.model.DownloadTask
import com.jua.colab.domain.model.RemoteFileItem
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.ui.theme.CodeTextStyle
import com.jua.colab.ui.theme.StatusGreen

@Composable
fun FilesScreen(
    files: List<RemoteFileItem>,
    currentDirectory: String,
    runtimeState: RuntimeSessionState,
    previewFileContent: Pair<String, String>?,
    downloads: List<DownloadTask> = emptyList(),
    onRefresh: (String) -> Unit,
    onOpenItem: (RemoteFileItem) -> Unit,
    onDownloadItem: (RemoteFileItem) -> Unit = {},
    onDeleteItem: (RemoteFileItem) -> Unit,
    onUploadFile: () -> Unit,
    onDismissPreview: () -> Unit,
    onMountDrive: () -> Unit = {},
    onOpenDownloadManager: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isConnected = runtimeState is RuntimeSessionState.Connected
    val isDriveMounted = files.any { it.name.equals("drive", ignoreCase = true) }
    val activeDownloads = downloads.filter {
        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                if (currentDirectory.isNotBlank()) {
                    IconButton(onClick = {
                        val parent = currentDirectory.substringBeforeLast("/", "")
                        onRefresh(parent)
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Parent folder")
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Colab VM Files",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "/content" + if (currentDirectory.isNotBlank()) "/$currentDirectory" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onMountDrive,
                    enabled = isConnected,
                    modifier = Modifier.testTag("mount_drive_files_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AddToDrive,
                        contentDescription = if (isDriveMounted) "Google Drive mounted" else "Mount Google Drive",
                        tint = when {
                            !isConnected -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            isDriveMounted -> StatusGreen
                            else -> MaterialTheme.colorScheme.primary
                        }
                    )
                }
                IconButton(
                    onClick = onOpenDownloadManager,
                    modifier = Modifier.testTag("open_download_manager_button")
                ) {
                    BadgedBox(
                        badge = {
                            if (activeDownloads.isNotEmpty()) {
                                Badge {
                                    Text(activeDownloads.size.toString())
                                }
                            } else if (downloads.isNotEmpty()) {
                                Badge(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                ) {
                                    Text(downloads.size.toString())
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = if (activeDownloads.isNotEmpty()) {
                                Icons.Default.Downloading
                            } else {
                                Icons.Default.Download
                            },
                            contentDescription = "Open download manager",
                            tint = if (activeDownloads.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
                IconButton(
                    onClick = { onRefresh(currentDirectory) },
                    enabled = isConnected,
                    modifier = Modifier.testTag("refresh_files_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh files")
                }
                IconButton(
                    onClick = onUploadFile,
                    enabled = isConnected,
                    modifier = Modifier.testTag("upload_file_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudUpload,
                        contentDescription = "Upload file",
                        tint = if (isConnected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        }
                    )
                }
            }
        }

        AnimatedVisibility(visible = activeDownloads.isNotEmpty()) {
            val current = activeDownloads.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                ?: activeDownloads.firstOrNull()
            if (current != null) {
                Surface(
                    onClick = onOpenDownloadManager,
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .testTag("active_downloads_mini_pill")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Downloading,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (activeDownloads.size > 1) {
                                        "Downloading ${current.fileName} (+${activeDownloads.size - 1} queued)"
                                    } else {
                                        "Downloading ${current.fileName}"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "Manage",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        val frac = current.progressFraction
                        if (frac != null) {
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (!isConnected) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("No Active VM Connected", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Provision a Colab runtime to browse /content, upload or download datasets, or open .ipynb notebooks.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (files.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Directory is empty", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { onRefresh(currentDirectory) }) {
                        Text("Reload")
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(files, key = { it.path }) { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenItem(item) }
                            .testTag("file_item_${item.name}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = when {
                                    item.type == "directory" -> Icons.Default.Folder
                                    item.name.endsWith(".ipynb") -> Icons.Default.Code
                                    else -> Icons.Default.Description
                                },
                                contentDescription = item.type,
                                tint = when {
                                    item.type == "directory" -> MaterialTheme.colorScheme.primary
                                    item.name.endsWith(".ipynb") -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val meta = buildString {
                                    append(item.type.uppercase())
                                    item.sizeBytes?.let { append(" • ${formatSize(it)}") }
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (item.type != "directory") {
                                IconButton(
                                    onClick = { onDownloadItem(item) },
                                    modifier = Modifier.testTag("download_file_${item.name}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Download ${item.name}",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteItem(item) },
                                    modifier = Modifier.testTag("delete_file_${item.name}")
                                ) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = "Delete ${item.name}",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    previewFileContent?.let { (path, content) ->
        val fileName = path.substringAfterLast("/")
        val matchingItem = files.firstOrNull { it.path == path }
            ?: RemoteFileItem(
                name = fileName,
                path = path,
                type = "file",
                sizeBytes = content.toByteArray().size.toLong(),
                lastModified = null
            )
        AlertDialog(
            onDismissRequest = onDismissPreview,
            title = { Text(fileName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = content.take(8000),
                        style = CodeTextStyle
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(
                    onClick = {
                        onDownloadItem(matchingItem)
                        onDismissPreview()
                    },
                    modifier = Modifier.testTag("preview_download_file_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPreview) {
                    Text("Close")
                }
            }
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}
