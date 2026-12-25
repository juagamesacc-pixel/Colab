package com.jua.colab.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddToDrive
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.domain.model.DownloadStatus
import com.jua.colab.domain.model.DownloadTask
import com.jua.colab.domain.model.FileKind
import com.jua.colab.domain.model.RemoteFileItem
import com.jua.colab.domain.model.RemoteFilePreview
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.fileExtensionOf
import com.jua.colab.domain.model.fileKindFor
import com.jua.colab.domain.model.isNotebookPath
import com.jua.colab.ui.components.EmptyStateCard
import com.jua.colab.ui.components.GlassCard
import com.jua.colab.ui.components.GradientButton
import com.jua.colab.ui.components.formatFileSize
import com.jua.colab.ui.theme.BrandBrush
import com.jua.colab.ui.theme.OnBrandGradient
import com.jua.colab.ui.theme.McpBrush
import com.jua.colab.ui.theme.McpTeal
import com.jua.colab.ui.theme.StatusGreen
import com.jua.colab.ui.theme.EmberBrush
import com.jua.colab.ui.viewers.CodeFileViewer
import com.jua.colab.ui.viewers.CsvViewer
import com.jua.colab.ui.viewers.ImageViewer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class FileFilter(val label: String) {
    ALL("All"), FOLDERS("Folders"), NOTEBOOKS("Notebooks"), CODE("Code"),
    IMAGES("Images"), CSV("CSV"), TEXT("Text")
}

private enum class FileSort(val label: String) {
    NAME("Name"), SIZE("Size"), DATE("Modified"), TYPE("Kind")
}

private enum class CreateKind(val label: String, val extension: String) {
    FOLDER("Folder", ""), TEXT("Text file", "txt"), CODE("Code file", "py"),
    CSV("CSV file", "csv"), MARKDOWN("Markdown", "md"), NOTEBOOK("Notebook", "ipynb")
}

private data class DestRequest(
    val items: List<RemoteFileItem>,
    val move: Boolean,
    val extract: Boolean = false
)

private fun parentPath(path: String): String = path.trim('/').substringBeforeLast("/", "")

private fun joinPath(dir: String, name: String): String {
    val d = dir.trim('/')
    val n = name.trim('/')
    return if (d.isEmpty()) n else "$d/$n"
}

private fun displayPath(path: String): String =
    "/content" + if (path.isBlank()) "" else "/" + path.trim('/')

private fun kindLabel(item: RemoteFileItem): String = when {
    item.type == "directory" -> "Folder"
    else -> when (fileKindFor(item.path)) {
        FileKind.NOTEBOOK -> "Notebook"
        FileKind.CODE -> "Code"
        FileKind.CSV -> "CSV data"
        FileKind.IMAGE -> "Image"
        FileKind.MARKDOWN -> "Markdown"
        FileKind.TEXT -> "Text"
        FileKind.DATA -> "Data"
        FileKind.BINARY -> "File"
    }
}

private fun kindIcon(item: RemoteFileItem): ImageVector = when {
    item.type == "directory" -> Icons.Default.Folder
    else -> when (fileKindFor(item.path)) {
        FileKind.NOTEBOOK -> Icons.Default.Book
        FileKind.CODE -> Icons.Default.Code
        FileKind.CSV -> Icons.Default.TableChart
        FileKind.IMAGE -> Icons.Default.Image
        FileKind.MARKDOWN, FileKind.TEXT -> Icons.Default.Description
        FileKind.DATA -> Icons.Default.TableChart
        FileKind.BINARY -> Icons.Default.InsertDriveFile
    }
}

private fun kindBrush(item: RemoteFileItem): Brush = when {
    item.type == "directory" -> BrandBrush
    else -> when (fileKindFor(item.path)) {
        FileKind.NOTEBOOK -> McpBrush
        FileKind.CODE -> BrandBrush
        FileKind.CSV -> Brush.linearGradient(listOf(StatusGreen, McpTeal, Color(0xFF5EEAD4)))
        FileKind.IMAGE -> EmberBrush
        FileKind.MARKDOWN -> EmberBrush
        FileKind.TEXT -> Brush.linearGradient(listOf(Color(0xFF8B82B3), Color(0xFF5C5486)))
        FileKind.DATA -> Brush.linearGradient(listOf(McpTeal, Color(0xFF5EEAD4)))
        FileKind.BINARY -> Brush.linearGradient(listOf(Color(0xFF5C5486), Color(0xFF3A3360)))
    }
}

private fun kindTile(item: RemoteFileItem, size: androidx.compose.ui.unit.Dp) {
    // kept for symmetry; actual rendering is inline in rows/grids
    @Suppress("UNUSED_EXPRESSION") size
}

/**
 * Full file manager for the Colab VM (/content):
 * breadcrumbs, search, kind filters, sorting, list/grid views, multi-select
 * with download/copy/move/rename/delete, create folder/file/notebook,
 * upload, Drive mount, properties — and built-in viewers for CSV, code,
 * text/markdown and images. Only `.ipynb` files route to the Notebook tab.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(
    files: List<RemoteFileItem>,
    currentDirectory: String,
    runtimeState: RuntimeSessionState,
    previewFileContent: RemoteFilePreview?,
    downloads: List<DownloadTask> = emptyList(),
    onRefresh: (String) -> Unit,
    onOpenItem: (RemoteFileItem) -> Unit,
    onDownloadItem: (RemoteFileItem) -> Unit = {},
    onDeleteItem: (RemoteFileItem) -> Unit,
    onDeleteItems: (List<RemoteFileItem>) -> Unit = {},
    onUploadFile: () -> Unit,
    onUploadMultipleFiles: () -> Unit = {},
    onDismissPreview: () -> Unit,
    onMountDrive: () -> Unit = {},
    onOpenDownloadManager: () -> Unit = {},
    onCreateDirectory: (String) -> Unit = {},
    onCreateFile: (String, String) -> Unit = { _, _ -> },
    onCreateNotebookFile: (String) -> Unit = {},
    onRenameItem: (RemoteFileItem, String) -> Unit = { _, _ -> },
    onCopyItemTo: (RemoteFileItem, String) -> Unit = { _, _ -> },
    onMoveItemTo: (RemoteFileItem, String) -> Unit = { _, _ -> },
    onFetchDirectory: (String, (List<RemoteFileItem>) -> Unit, (String?) -> Unit) -> Unit =
        { _, ok, _ -> ok(emptyList()) },
    onZipItem: (RemoteFileItem, () -> Unit) -> Unit = { _, done -> done() },
    onUnzipItem: (RemoteFileItem, String, () -> Unit) -> Unit = { _, _, done -> done() },
    onFetchFolderSize: (String, (Long?) -> Unit) -> Unit = { _, callback -> callback(null) },
    onSavePreviewFile: (String, String) -> Unit = { _, _ -> },
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // ── Built-in viewers take over the tab while a preview is open ──────────
    if (previewFileContent != null) {
        val preview = previewFileContent
        val matching = files.firstOrNull { it.path == preview.path }
            ?: RemoteFileItem(
                name = preview.fileName,
                path = preview.path,
                type = "file",
                sizeBytes = preview.sizeBytes
            )
        Box(modifier = modifier.fillMaxSize()) {
            when (preview.kind) {
                FileKind.CSV -> CsvViewer(
                    preview = preview,
                    onDismiss = onDismissPreview,
                    onSave = { content -> onSavePreviewFile(preview.path, content) },
                    onDownload = { onDownloadItem(matching) }
                )
                FileKind.IMAGE -> ImageViewer(
                    preview = preview,
                    onDismiss = onDismissPreview,
                    onDownload = { onDownloadItem(matching) }
                )
                FileKind.CODE, FileKind.TEXT, FileKind.MARKDOWN -> CodeFileViewer(
                    preview = preview,
                    onDismiss = onDismissPreview,
                    onSave = { content -> onSavePreviewFile(preview.path, content) },
                    onDownload = { onDownloadItem(matching) }
                )
                FileKind.NOTEBOOK -> {
                    // Safety net: notebooks belong in the Notebook tab.
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = preview.fileName,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = "Notebooks open in the Notebook tab.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.size(16.dp))
                        GradientButton(
                            text = "Open in Notebook tab",
                            onClick = {
                                onDismissPreview()
                                onOpenItem(matching)
                            },
                            brush = McpBrush,
                            contentColor = com.jua.colab.ui.theme.OnAquaGradient,
                            modifier = Modifier.fillMaxWidth(0.75f),
                            testTag = "preview_open_notebook_button"
                        )
                    }
                }
                FileKind.DATA, FileKind.BINARY -> {
                    BackHandler { onDismissPreview() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(kindBrush(matching)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        kindIcon(matching),
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                Spacer(Modifier.size(14.dp))
                                Text(
                                    text = preview.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.size(6.dp))
                                Text(
                                    text = if (preview.format == "binary") {
                                        "This file is too large or has no built-in viewer. Download it to open it on your device."
                                    } else {
                                        "There's no built-in viewer for this file type yet. Download it to open it on your device."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                preview.sizeBytes?.let { size ->
                                    Spacer(Modifier.size(8.dp))
                                    Text(
                                        text = formatFileSize(size),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.size(18.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    TextButton(
                                        onClick = onDismissPreview,
                                        modifier = Modifier.testTag("preview_close_button")
                                    ) { Text("Close") }
                                    GradientButton(
                                        text = "Download",
                                        onClick = { onDownloadItem(matching) },
                                        icon = Icons.Default.Download,
                                        modifier = Modifier.weight(1f),
                                        testTag = "preview_download_file_button"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val isConnected = runtimeState is RuntimeSessionState.Connected
    val isDriveMounted = files.any { it.name.equals("drive", ignoreCase = true) }
    val activeDownloads = downloads.filter {
        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
    }

    // ── Local file-manager state ────────────────────────────────────────────
    var query by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(FileFilter.ALL) }
    var sortBy by remember { mutableStateOf(FileSort.NAME) }
    var sortAsc by remember { mutableStateOf(true) }
    var gridView by remember { mutableStateOf(false) }
    var selection by remember(currentDirectory) { mutableStateOf<Set<String>>(emptySet()) }
    var clipboard by remember { mutableStateOf<Pair<List<RemoteFileItem>, Boolean>?>(null) }
    var createInitialKind by remember { mutableStateOf<CreateKind?>(null) }
    var renameTarget by remember { mutableStateOf<RemoteFileItem?>(null) }
    var deleteTargets by remember { mutableStateOf<List<RemoteFileItem>?>(null) }
    var propsTarget by remember { mutableStateOf<RemoteFileItem?>(null) }
    var destRequest by remember { mutableStateOf<DestRequest?>(null) }
    var archiveBusy by remember { mutableStateOf<String?>(null) }
    var pendingArchiveCount by remember { mutableIntStateOf(0) }
    var createMenuOpen by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }
    val refreshScope = rememberCoroutineScope()
    val refreshTransition = rememberInfiniteTransition(label = "files_refresh_spin")
    val refreshSpin by refreshTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(650, easing = LinearEasing)),
        label = "files_refresh_spin_value"
    )

    fun triggerRefresh(path: String = currentDirectory) {
        onRefresh(path)
        isRefreshing = true
        refreshScope.launch {
            delay(1600L)
            isRefreshing = false
        }
    }

    // Stop the spin as soon as the refreshed listing lands.
    LaunchedEffect(files) {
        if (isRefreshing) {
            delay(350L)
            isRefreshing = false
        }
    }

    val selectionMode = selection.isNotEmpty()
    val selectedItems = files.filter { it.path in selection }

    fun toggleSelect(item: RemoteFileItem) {
        selection = if (item.path in selection) selection - item.path else selection + item.path
    }

    fun beginArchiveBusy(label: String, count: Int = 1) {
        pendingArchiveCount = count
        archiveBusy = label
    }

    fun finishArchiveItem() {
        pendingArchiveCount--
        if (pendingArchiveCount <= 0) archiveBusy = null
    }

    fun handleItemClick(item: RemoteFileItem) {
        if (selectionMode) toggleSelect(item) else onOpenItem(item)
    }

    BackHandler(enabled = currentDirectory.isNotBlank() || selection.isNotEmpty()) {
        if (selection.isNotEmpty()) {
            selection = emptySet()
        } else {
            onRefresh(parentPath(currentDirectory))
        }
    }

    val visibleItems = remember(files, query, filter, sortBy, sortAsc) {
        val filtered = files.filter { item ->
            val matchesQuery = query.isBlank() || item.name.contains(query, ignoreCase = true)
            val matchesFilter = when (filter) {
                FileFilter.ALL -> true
                FileFilter.FOLDERS -> item.type == "directory"
                FileFilter.NOTEBOOKS -> item.type != "directory" && fileKindFor(item.path) == FileKind.NOTEBOOK
                FileFilter.CODE -> item.type != "directory" && fileKindFor(item.path) == FileKind.CODE
                FileFilter.IMAGES -> item.type != "directory" && fileKindFor(item.path) == FileKind.IMAGE
                FileFilter.CSV -> item.type != "directory" &&
                    (fileKindFor(item.path) == FileKind.CSV || fileKindFor(item.path) == FileKind.DATA)
                FileFilter.TEXT -> item.type != "directory" &&
                    (fileKindFor(item.path) == FileKind.TEXT || fileKindFor(item.path) == FileKind.MARKDOWN)
            }
            matchesQuery && matchesFilter
        }
        filtered.sortedWith(Comparator { a, b ->
            val aDir = a.type == "directory"
            val bDir = b.type == "directory"
            if (aDir != bDir) {
                if (aDir) -1 else 1
            } else {
                var primary = when (sortBy) {
                    FileSort.NAME -> a.name.lowercase().compareTo(b.name.lowercase())
                    FileSort.SIZE -> (a.sizeBytes ?: 0L).compareTo(b.sizeBytes ?: 0L)
                    FileSort.DATE -> (a.lastModified ?: "").compareTo(b.lastModified ?: "")
                    FileSort.TYPE -> kindLabel(a).compareTo(kindLabel(b))
                }
                if (!sortAsc) primary = -primary
                if (primary != 0) primary else a.name.lowercase().compareTo(b.name.lowercase())
            }
        })
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(6.dp))

        // ── Header ──────────────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectionMode) {
                IconButton(
                    onClick = { selection = emptySet() },
                    modifier = Modifier.testTag("files_selection_close")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Clear selection")
                }
            } else if (currentDirectory.isNotBlank()) {
                IconButton(
                    onClick = { onRefresh(parentPath(currentDirectory)) },
                    modifier = Modifier.testTag("files_back_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Parent folder",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (selectionMode) {
                        "${selection.size} selected"
                    } else {
                        "Colab VM Files"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = displayPath(currentDirectory),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selectionMode) {
                TextButton(
                    onClick = {
                        selection = visibleItems.map { it.path }.toSet()
                    },
                    modifier = Modifier.testTag("files_select_all_button")
                ) { Text("Select all") }
            } else {
                IconButton(
                    onClick = {
                        showSearch = !showSearch
                        if (!showSearch) query = ""
                    },
                    modifier = Modifier.testTag("files_search_toggle")
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Search files",
                        tint = if (query.isNotEmpty() || showSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
                Box {
                    IconButton(
                        onClick = { sortMenuOpen = true },
                        modifier = Modifier.testTag("files_sort_button")
                    ) {
                        Icon(
                            Icons.Default.Sort,
                            contentDescription = "Sort files",
                            tint = if (sortBy != FileSort.NAME) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(if (sortAsc) "Ascending" else "Descending") },
                            leadingIcon = {
                                Icon(
                                    if (sortAsc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = {
                                sortAsc = !sortAsc
                                sortMenuOpen = false
                            }
                        )
                        FileSort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label, fontWeight = if (sortBy == option) FontWeight.Bold else FontWeight.Normal) },
                                leadingIcon = {
                                    if (sortBy == option) {
                                        Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                },
                                onClick = {
                                    sortBy = option
                                    sortMenuOpen = false
                                }
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { gridView = !gridView },
                    modifier = Modifier.testTag("files_view_toggle")
                ) {
                    Icon(
                        if (gridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                        contentDescription = if (gridView) "List view" else "Grid view",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = onOpenDownloadManager,
                    modifier = Modifier.testTag("open_download_manager_button")
                ) {
                    BadgedBox(
                        badge = {
                            if (activeDownloads.isNotEmpty()) {
                                Badge { Text(activeDownloads.size.toString()) }
                            } else if (downloads.isNotEmpty()) {
                                Badge(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                ) { Text(downloads.size.toString()) }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = if (activeDownloads.isNotEmpty()) Icons.Default.Downloading else Icons.Default.Download,
                            contentDescription = "Open download manager",
                            tint = if (activeDownloads.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                IconButton(
                    onClick = { triggerRefresh(currentDirectory) },
                    enabled = isConnected,
                    modifier = Modifier.testTag("refresh_files_button")
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "Refresh files",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.graphicsLayer {
                            rotationZ = if (isRefreshing) refreshSpin else 0f
                        }
                    )
                }
            }
        }

        // ── Breadcrumbs ─────────────────────────────────────────────────────
        if (!selectionMode) {
            val segments = currentDirectory.trim('/').split("/").filter { it.isNotEmpty() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BreadcrumbChip(label = "/content", selected = segments.isEmpty()) {
                    onRefresh("")
                }
                segments.forEachIndexed { index, segment ->
                    Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                    val prefix = segments.take(index + 1).joinToString("/")
                    BreadcrumbChip(label = segment, selected = index == segments.lastIndex) {
                        onRefresh(prefix)
                    }
                }
            }
        }

        // ── Search ──────────────────────────────────────────────────────────
        AnimatedVisibility(visible = showSearch && !selectionMode) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search this folder…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .testTag("files_search_field")
            )
        }

        // ── Filter chips ────────────────────────────────────────────────────
        if (!selectionMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FileFilter.entries.forEach { option ->
                    val isSelected = filter == option
                    Surface(
                        onClick = { filter = option },
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Transparent,
                        modifier = Modifier.testTag("files_filter_${option.name.lowercase()}")
                    ) {
                        Box(
                            modifier = Modifier.background(
                                if (isSelected) BrandBrush
                                else Brush.linearGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surfaceContainerHigh,
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    )
                                )
                            )
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isSelected) OnBrandGradient else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        // ── Stats line ──────────────────────────────────────────────────────
        if (!selectionMode) {
            val folderCount = files.count { it.type == "directory" }
            val totalSize = files.sumOf { it.sizeBytes ?: 0L }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = buildString {
                        append("${files.size} items")
                        if (folderCount > 0) append(" · $folderCount folders")
                        if (totalSize > 0) append(" · ${formatFileSize(totalSize)}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${sortBy.label} ${if (sortAsc) "↑" else "↓"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ── Active download mini pill ───────────────────────────────────────
        AnimatedVisibility(visible = activeDownloads.isNotEmpty()) {
            val current = activeDownloads.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                ?: activeDownloads.firstOrNull()
            if (current != null) {
                Surface(
                    onClick = onOpenDownloadManager,
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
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

        // ── Selection action bar ────────────────────────────────────────────
        AnimatedVisibility(visible = selectionMode) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .testTag("files_selection_bar")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SelectionAction(
                        icon = Icons.Default.Download,
                        label = "Download",
                        tag = "files_action_download"
                    ) {
                        selectedItems.filter { it.type != "directory" }.forEach { onDownloadItem(it) }
                        selection = emptySet()
                    }
                    SelectionAction(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy",
                        tag = "files_action_copy"
                    ) {
                        clipboard = selectedItems to false
                        onShowMessage("Copied ${selectedItems.size} item(s) — tap + → Paste")
                        selection = emptySet()
                    }
                    SelectionAction(
                        icon = Icons.Default.FolderOpen,
                        label = "Move",
                        tag = "files_action_move"
                    ) {
                        destRequest = DestRequest(selectedItems, move = true)
                    }
                    if (selectedItems.size == 1) {
                        SelectionAction(
                            icon = Icons.Default.CreateNewFolder,
                            label = "Rename",
                            tag = "files_action_rename"
                        ) {
                            renameTarget = selectedItems.first()
                        }
                    }
                    SelectionAction(
                        icon = Icons.Default.Archive,
                        label = "Zip",
                        tag = "files_action_zip"
                    ) {
                        if (selectedItems.isNotEmpty()) {
                            beginArchiveBusy("Zipping ${selectedItems.size} item(s)…", selectedItems.size)
                            selectedItems.forEach { item ->
                                onZipItem(item) { finishArchiveItem() }
                            }
                            selection = emptySet()
                        }
                    }
                    SelectionAction(
                        icon = Icons.Default.DeleteOutline,
                        label = "Delete",
                        tag = "files_action_delete",
                        tint = MaterialTheme.colorScheme.error
                    ) {
                        deleteTargets = selectedItems
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ── Content ─────────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when {
                !isConnected -> {
                    EmptyStateCard(
                        icon = Icons.Default.FolderOpen,
                        title = "No Active VM Connected",
                        subtitle = "Provision a Colab runtime to browse /content, upload or download datasets, preview CSVs and code, or open .ipynb notebooks."
                    )
                }
                visibleItems.isEmpty() -> {
                    EmptyStateCard(
                        icon = if (query.isNotBlank() || filter != FileFilter.ALL) Icons.Default.Search else Icons.Default.Folder,
                        title = if (query.isNotBlank() || filter != FileFilter.ALL) "Nothing matches" else "Directory is empty",
                        subtitle = if (query.isNotBlank() || filter != FileFilter.ALL) {
                            "Try a different search or filter."
                        } else {
                            "Upload a file, create a notebook, or mount Google Drive to get started."
                        },
                        actionText = "Refresh",
                        onAction = { triggerRefresh(currentDirectory) },
                        actionLoading = isRefreshing
                    )
                }
                gridView -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 108.dp),
                        contentPadding = PaddingValues(bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        gridItems(visibleItems, key = { it.path }) { item ->
                            FileGridCard(
                                item = item,
                                selectionMode = selectionMode,
                                selected = item.path in selection,
                                isConnected = isConnected,
                                onClick = { handleItemClick(item) },
                                onLongClick = {
                                    if (!selectionMode) selection = selection + item.path
                                },
                                onDownload = { onDownloadItem(item) },
                                onZip = {
                                    beginArchiveBusy("Zipping ${item.name}…")
                                    onZipItem(item) { finishArchiveItem() }
                                },
                                onExtractHere = {
                                    beginArchiveBusy("Extracting ${item.name}…")
                                    onUnzipItem(item, parentPath(item.path)) { finishArchiveItem() }
                                },
                                onExtractCustom = { destRequest = DestRequest(listOf(item), move = false, extract = true) },
                                onRename = { renameTarget = item },
                                onCopyTo = { destRequest = DestRequest(listOf(item), move = false) },
                                onMoveTo = { destRequest = DestRequest(listOf(item), move = true) },
                                onProperties = { propsTarget = item },
                                onDelete = { deleteTargets = listOf(item) }
                            )
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(visibleItems, key = { it.path }) { item ->
                            FileListRow(
                                item = item,
                                selectionMode = selectionMode,
                                selected = item.path in selection,
                                onClick = { handleItemClick(item) },
                                onLongClick = {
                                    if (!selectionMode) selection = selection + item.path
                                },
                                onDownload = { onDownloadItem(item) },
                                onZip = {
                                    beginArchiveBusy("Zipping ${item.name}…")
                                    onZipItem(item) { finishArchiveItem() }
                                },
                                onExtractHere = {
                                    beginArchiveBusy("Extracting ${item.name}…")
                                    onUnzipItem(item, parentPath(item.path)) { finishArchiveItem() }
                                },
                                onExtractCustom = { destRequest = DestRequest(listOf(item), move = false, extract = true) },
                                onRename = { renameTarget = item },
                                onCopyTo = { destRequest = DestRequest(listOf(item), move = false) },
                                onMoveTo = { destRequest = DestRequest(listOf(item), move = true) },
                                onProperties = { propsTarget = item },
                                onDelete = { deleteTargets = listOf(item) }
                            )
                        }
                    }
                }
            }

            // ── Create FAB + menu ───────────────────────────────────────────
            if (isConnected && !selectionMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 14.dp, end = 2.dp)
                ) {
                    Surface(
                        onClick = { createMenuOpen = true },
                        shape = RoundedCornerShape(20.dp),
                        color = Color.Transparent,
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .size(58.dp)
                            .testTag("files_create_fab")
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(BrandBrush),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Create or upload", tint = OnBrandGradient, modifier = Modifier.size(26.dp))
                        }
                    }
                    DropdownMenu(
                        expanded = createMenuOpen,
                        onDismissRequest = { createMenuOpen = false }
                    ) {
                        clipboard?.let { (clipItems, clipMove) ->
                            DropdownMenuItem(
                                text = { Text("Paste ${clipItems.size} item(s) here") },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                onClick = {
                                    createMenuOpen = false
                                    var pasted = 0
                                    clipItems.forEach { clipItem ->
                                        if (parentPath(clipItem.path) != currentDirectory) {
                                            if (clipMove) onMoveItemTo(clipItem, currentDirectory)
                                            else onCopyItemTo(clipItem, currentDirectory)
                                            pasted++
                                        }
                                    }
                                    if (pasted == 0) {
                                        onShowMessage("Those items are already in this folder")
                                    }
                                    clipboard = null
                                },
                                modifier = Modifier.testTag("files_paste_button")
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("New folder") },
                            leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                createMenuOpen = false
                                createInitialKind = CreateKind.FOLDER
                            },
                            modifier = Modifier.testTag("create_folder_menu_item")
                        )
                        DropdownMenuItem(
                            text = { Text("New file…") },
                            leadingIcon = { Icon(Icons.Default.InsertDriveFile, contentDescription = null) },
                            onClick = {
                                createMenuOpen = false
                                createInitialKind = CreateKind.TEXT
                            },
                            modifier = Modifier.testTag("create_file_menu_item")
                        )
                        DropdownMenuItem(
                            text = { Text("New notebook (.ipynb)") },
                            leadingIcon = { Icon(Icons.Default.NoteAdd, contentDescription = null) },
                            onClick = {
                                createMenuOpen = false
                                createInitialKind = CreateKind.NOTEBOOK
                            },
                            modifier = Modifier.testTag("create_notebook_menu_item")
                        )
                        DropdownMenuItem(
                            text = { Text("Upload file") },
                            leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
                            onClick = {
                                createMenuOpen = false
                                onUploadFile()
                            },
                            modifier = Modifier.testTag("upload_file_button")
                        )
                        DropdownMenuItem(
                            text = { Text("Upload multiple files") },
                            leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
                            onClick = {
                                createMenuOpen = false
                                onUploadMultipleFiles()
                            },
                            modifier = Modifier.testTag("upload_multiple_files_button")
                        )
                        DropdownMenuItem(
                            text = { Text(if (isDriveMounted) "Google Drive mounted" else "Mount Google Drive") },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.AddToDrive,
                                    contentDescription = null,
                                    tint = if (isDriveMounted) StatusGreen else MaterialTheme.colorScheme.primary
                                )
                            },
                            onClick = {
                                createMenuOpen = false
                                onMountDrive()
                            },
                            modifier = Modifier.testTag("mount_drive_files_button")
                        )
                    }
                }
            }
        }
    }

    // ── Dialogs ─────────────────────────────────────────────────────────────
    createInitialKind?.let { initial ->
        CreateItemDialog(
            initialKind = initial,
            currentDirectory = currentDirectory,
            onDismiss = { createInitialKind = null },
            onCreateFolder = { path ->
                onCreateDirectory(path)
                createInitialKind = null
            },
            onCreateFile = { path, content ->
                onCreateFile(path, content)
                createInitialKind = null
            },
            onCreateNotebook = { path ->
                onCreateNotebookFile(path)
                createInitialKind = null
            }
        )
    }

    renameTarget?.let { target ->
        RenameItemDialog(
            item = target,
            currentDirectory = currentDirectory,
            onDismiss = { renameTarget = null },
            onRename = { item, newPath ->
                onRenameItem(item, newPath)
                renameTarget = null
                selection = emptySet()
            }
        )
    }

    deleteTargets?.let { targets ->
        DeleteItemsDialog(
            items = targets,
            onDismiss = { deleteTargets = null },
            onConfirm = { confirmed ->
                if (confirmed.size == 1) {
                    onDeleteItem(confirmed.first())
                } else {
                    onDeleteItems(confirmed)
                }
                deleteTargets = null
                selection = emptySet()
            }
        )
    }

    propsTarget?.let { target ->
        FilePropertiesDialog(item = target, onDismiss = { propsTarget = null }, onFetchFolderSize = onFetchFolderSize)
    }

    destRequest?.let { request ->
        DestinationPickerDialog(
            request = request,
            onDismiss = { destRequest = null },
            onFetchDirectory = onFetchDirectory,
            onConfirm = { destDir ->
                if (request.extract) {
                    val item = request.items.firstOrNull()
                    if (item != null) {
                        beginArchiveBusy("Extracting ${item.name}…")
                        onUnzipItem(item, destDir) { finishArchiveItem() }
                    }
                } else {
                    request.items.forEach { item ->
                        if (request.move) onMoveItemTo(item, destDir) else onCopyItemTo(item, destDir)
                    }
                    selection = emptySet()
                }
                destRequest = null
            }
        )
    }

    archiveBusy?.let { message ->
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Working on VM…") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(message)
                }
            },
            confirmButton = { }
        )
    }
}

@Composable
private fun BreadcrumbChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun SelectionAction(
    icon: ImageVector,
    label: String,
    tag: String,
    tint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = Color.Transparent,
        modifier = Modifier.testTag(tag)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(21.dp))
            Spacer(Modifier.height(3.dp))
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
        }
    }
}

@Composable
private fun KindTile(item: RemoteFileItem, tileSize: androidx.compose.ui.unit.Dp, corner: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(tileSize)
            .clip(RoundedCornerShape(corner))
            .background(kindBrush(item)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            kindIcon(item),
            contentDescription = kindLabel(item),
            tint = Color.White,
            modifier = Modifier.size(tileSize * 0.52f)
        )
    }
}

@Composable
private fun SelectionBadge(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (selected) McpBrush else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
            .background(if (selected) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(Icons.Default.Check, contentDescription = "Selected", tint = Color.White, modifier = Modifier.size(15.dp))
        } else {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    item: RemoteFileItem,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDownload: () -> Unit,
    onZip: () -> Unit,
    onExtractHere: () -> Unit,
    onExtractCustom: () -> Unit,
    onRename: () -> Unit,
    onCopyTo: () -> Unit,
    onMoveTo: () -> Unit,
    onProperties: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember(item.path) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("file_item_${item.name}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectionMode) {
                SelectionBadge(selected = selected)
            } else {
                KindTile(item = item, tileSize = 44.dp, corner = 14.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isNotebookPath(item.path)) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "NOTEBOOK",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                Text(
                    text = buildString {
                        append(kindLabel(item).uppercase())
                        item.sizeBytes?.let { append("  ·  ${formatFileSize(it)}") }
                        item.lastModified?.let { append("  ·  ${it.substringBefore("T")}") }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!selectionMode) {
                if (item.type != "directory") {
                    IconButton(
                        onClick = onDownload,
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("download_file_${item.name}")
                    ) {
                        Icon(
                            Icons.Default.Download,
                            contentDescription = "Download ${item.name}",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("file_menu_${item.name}")
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Actions for ${item.name}", modifier = Modifier.size(19.dp))
                    }
                    FileItemMenu(
                        item = item,
                        expanded = menuOpen,
                        onDismiss = { menuOpen = false },
                        onOpen = {
                            menuOpen = false
                            onClick()
                        },
                        onDownload = {
                            menuOpen = false
                            onDownload()
                        },
                        onZip = {
                            menuOpen = false
                            onZip()
                        },
                        onExtractHere = {
                            menuOpen = false
                            onExtractHere()
                        },
                        onExtractCustom = {
                            menuOpen = false
                            onExtractCustom()
                        },
                        onRename = {
                            menuOpen = false
                            onRename()
                        },
                        onCopyTo = {
                            menuOpen = false
                            onCopyTo()
                        },
                        onMoveTo = {
                            menuOpen = false
                            onMoveTo()
                        },
                        onProperties = {
                            menuOpen = false
                            onProperties()
                        },
                        onDelete = {
                            menuOpen = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridCard(
    item: RemoteFileItem,
    selectionMode: Boolean,
    selected: Boolean,
    isConnected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDownload: () -> Unit,
    onZip: () -> Unit,
    onExtractHere: () -> Unit,
    onExtractCustom: () -> Unit,
    onRename: () -> Unit,
    onCopyTo: () -> Unit,
    onMoveTo: () -> Unit,
    onProperties: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember(item.path) { mutableStateOf(false) }
    Box {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (selected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            border = BorderStroke(
                1.dp,
                if (selected) MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .testTag("file_grid_item_${item.name}")
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 14.dp)
            ) {
                if (isNotebookPath(item.path)) {
                    Text(
                        text = "NOTEBOOK",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer)
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                }
                KindTile(item = item, tileSize = 52.dp, corner = 16.dp)
                Spacer(Modifier.height(9.dp))
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append(kindLabel(item))
                        item.sizeBytes?.let { append(" · ${formatFileSize(it)}") }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!selectionMode && item.type != "directory") {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = onDownload,
                            modifier = Modifier
                                .size(34.dp)
                                .testTag("download_file_${item.name}")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = "Download ${item.name}", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                        }
                        IconButton(
                            onClick = { menuOpen = true },
                            modifier = Modifier
                                .size(34.dp)
                                .testTag("file_menu_${item.name}")
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Actions for ${item.name}", modifier = Modifier.size(17.dp))
                        }
                    }
                } else if (!selectionMode) {
                    Spacer(Modifier.height(6.dp))
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("file_menu_${item.name}")
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Actions for ${item.name}", modifier = Modifier.size(17.dp))
                    }
                }
            }
        }
        if (selectionMode) {
            SelectionBadge(
                selected = selected,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            )
        }
        FileItemMenu(
            item = item,
            expanded = menuOpen,
            onDismiss = { menuOpen = false },
            onOpen = {
                menuOpen = false
                onClick()
            },
            onDownload = {
                menuOpen = false
                onDownload()
            },
            onZip = {
                menuOpen = false
                onZip()
            },
            onExtractHere = {
                menuOpen = false
                onExtractHere()
            },
            onExtractCustom = {
                menuOpen = false
                onExtractCustom()
            },
            onRename = {
                menuOpen = false
                onRename()
            },
            onCopyTo = {
                menuOpen = false
                onCopyTo()
            },
            onMoveTo = {
                menuOpen = false
                onMoveTo()
            },
            onProperties = {
                menuOpen = false
                onProperties()
            },
            onDelete = {
                menuOpen = false
                onDelete()
            }
        )
    }
}

@Composable
private fun FileItemMenu(
    item: RemoteFileItem,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onZip: () -> Unit,
    onExtractHere: () -> Unit,
    onExtractCustom: () -> Unit,
    onRename: () -> Unit,
    onCopyTo: () -> Unit,
    onMoveTo: () -> Unit,
    onProperties: () -> Unit,
    onDelete: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(openLabel(item)) },
            leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
            onClick = onOpen,
            modifier = Modifier.testTag("file_action_open_${item.name}")
        )
        if (item.type != "directory") {
            DropdownMenuItem(
                text = { Text("Download") },
                leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                onClick = onDownload
            )
        }
        if (item.type != "directory" && fileExtensionOf(item.path) == "zip") {
            var extractSubOpen by remember(item.path) { mutableStateOf(false) }
            Box {
                DropdownMenuItem(
                    text = { Text("Extract to") },
                    leadingIcon = { Icon(Icons.Default.Unarchive, contentDescription = null) },
                    trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
                    onClick = { extractSubOpen = true },
                    modifier = Modifier.testTag("file_action_extract_${item.name}")
                )
                DropdownMenu(expanded = extractSubOpen, onDismissRequest = { extractSubOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Here") },
                        leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                        onClick = {
                            extractSubOpen = false
                            onExtractHere()
                        },
                        modifier = Modifier.testTag("file_extract_here_${item.name}")
                    )
                    DropdownMenuItem(
                        text = { Text("Custom Path…") },
                        leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
                        onClick = {
                            extractSubOpen = false
                            onExtractCustom()
                        },
                        modifier = Modifier.testTag("file_extract_custom_${item.name}")
                    )
                }
            }
        } else {
            DropdownMenuItem(
                text = { Text("Compress (.zip)") },
                leadingIcon = { Icon(Icons.Default.Archive, contentDescription = null) },
                onClick = onZip,
                modifier = Modifier.testTag("file_action_zip_${item.name}")
            )
        }
        DropdownMenuItem(
            text = { Text("Rename") },
            leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
            onClick = onRename
        )
        DropdownMenuItem(
            text = { Text("Copy to…") },
            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
            onClick = onCopyTo
        )
        DropdownMenuItem(
            text = { Text("Move to…") },
            leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
            onClick = onMoveTo
        )
        DropdownMenuItem(
            text = { Text("Properties") },
            leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
            onClick = onProperties
        )
        DropdownMenuItem(
            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
            leadingIcon = {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            },
            onClick = onDelete,
            modifier = Modifier.testTag("delete_file_${item.name}")
        )
    }
}

private fun openLabel(item: RemoteFileItem): String = when {
    item.type == "directory" -> "Open folder"
    isNotebookPath(item.path) -> "Open in Notebook tab"
    else -> when (fileKindFor(item.path)) {
        FileKind.CSV -> "View spreadsheet"
        FileKind.IMAGE -> "View image"
        FileKind.CODE, FileKind.TEXT, FileKind.MARKDOWN -> "Open in code editor"
        else -> "Preview"
    }
}

// ── Create dialog ───────────────────────────────────────────────────────────

private data class CodeTemplate(val label: String, val extension: String, val content: String)

private val codeTemplates = listOf(
    CodeTemplate("Python", "py", "#!/usr/bin/env python3\n\n"),
    CodeTemplate("JSON", "json", "{}\n"),
    CodeTemplate("Shell", "sh", "#!/usr/bin/env bash\nset -euo pipefail\n\n"),
    CodeTemplate("JavaScript", "js", "// JavaScript\n\n"),
    CodeTemplate("Kotlin", "kt", "// Kotlin\n\n")
)

@Composable
private fun CreateItemDialog(
    initialKind: CreateKind,
    currentDirectory: String,
    onDismiss: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onCreateFile: (String, String) -> Unit,
    onCreateNotebook: (String) -> Unit
) {
    var kind by remember { mutableStateOf(initialKind) }
    var name by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(codeTemplates[0]) }

    fun resolvedName(): String {
        val trimmed = name.trim()
        return when (kind) {
            CreateKind.FOLDER -> trimmed
            CreateKind.NOTEBOOK -> if (trimmed.endsWith(".ipynb", ignoreCase = true)) trimmed else "$trimmed.ipynb"
            CreateKind.CODE -> {
                val ext = template.extension
                if (trimmed.substringAfterLast(".", "").isEmpty()) "$trimmed.$ext" else trimmed
            }
            else -> {
                val ext = kind.extension
                if (ext.isNotEmpty() && trimmed.substringAfterLast(".", "").isEmpty()) "$trimmed.$ext" else trimmed
            }
        }
    }

    val resolved = resolvedName()
    val valid = resolved.isNotBlank() && !name.contains("/")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New ${kind.label.lowercase()}") },
        text = {
            Column {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CreateKind.entries.forEach { option ->
                        val isSelected = kind == option
                        Surface(
                            onClick = { kind = option },
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Transparent,
                            modifier = Modifier.testTag("create_kind_${option.name.lowercase()}")
                        ) {
                            Box(
                                modifier = Modifier.background(
                                    if (isSelected) BrandBrush
                                    else Brush.linearGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.surfaceContainerHigh,
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        )
                                    )
                                )
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isSelected) OnBrandGradient else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                if (kind == CreateKind.CODE) {
                    Spacer(Modifier.size(10.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        codeTemplates.forEach { option ->
                            val isSelected = template == option
                            Surface(
                                onClick = { template = option },
                                shape = RoundedCornerShape(999.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.size(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    placeholder = {
                        Text(
                            when (kind) {
                                CreateKind.FOLDER -> "my-folder"
                                CreateKind.NOTEBOOK -> "Experiment"
                                CreateKind.CSV -> "data"
                                CreateKind.MARKDOWN -> "notes"
                                CreateKind.CODE -> "script"
                                CreateKind.TEXT -> "notes"
                            }
                        )
                    },
                    singleLine = true,
                    isError = name.contains("/"),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_item_name_field")
                )
                if (name.contains("/")) {
                    Text(
                        text = "Names can't contain “/”.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Text(
                    text = displayPath(joinPath(currentDirectory, resolved.ifBlank { "…" })),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val target = joinPath(currentDirectory, resolved)
                    when (kind) {
                        CreateKind.FOLDER -> onCreateFolder(target)
                        CreateKind.NOTEBOOK -> onCreateNotebook(target)
                        CreateKind.CODE -> onCreateFile(target, template.content)
                        CreateKind.CSV -> onCreateFile(target, "column1,column2,column3\n")
                        CreateKind.MARKDOWN -> onCreateFile(target, "# Title\n\nWrite here…\n")
                        CreateKind.TEXT -> onCreateFile(target, "")
                    }
                },
                enabled = valid,
                modifier = Modifier.testTag("create_item_confirm")
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ── Rename dialog ───────────────────────────────────────────────────────────

@Composable
private fun RenameItemDialog(
    item: RemoteFileItem,
    currentDirectory: String,
    onDismiss: () -> Unit,
    onRename: (RemoteFileItem, String) -> Unit
) {
    var newName by remember(item.path) { mutableStateOf(item.name) }
    val parent = parentPath(item.path)
    val newPath = joinPath(parent, newName.trim())
    val valid = newName.isNotBlank() && !newName.contains("/") && newPath != item.path
    val notebookWarning = isNotebookPath(item.path) && !isNotebookPath(newPath)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            Column {
                KindTile(item = item, tileSize = 40.dp, corner = 12.dp)
                Spacer(Modifier.size(12.dp))
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New name") },
                    singleLine = true,
                    isError = newName.contains("/"),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_name_field")
                )
                if (newName.contains("/")) {
                    Text(
                        text = "Names can't contain “/”. Use Move to… for other folders.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (notebookWarning) {
                    Text(
                        text = "Heads up: only .ipynb files open in the Notebook tab. This file will open in a viewer instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                Text(
                    text = displayPath(newPath.ifBlank { "…" }),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onRename(item, newPath) },
                enabled = valid,
                modifier = Modifier.testTag("rename_confirm")
            ) { Text("Rename") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ── Delete confirmation ─────────────────────────────────────────────────────

@Composable
private fun DeleteItemsDialog(
    items: List<RemoteFileItem>,
    onDismiss: () -> Unit,
    onConfirm: (List<RemoteFileItem>) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (items.size == 1) "Delete ${items.first().name}?" else "Delete ${items.size} items?")
        },
        text = {
            Column {
                Text(
                    text = if (items.size == 1) {
                        "This permanently deletes the item from the Colab VM. This can't be undone."
                    } else {
                        "These items will be permanently deleted from the Colab VM. This can't be undone."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.size(10.dp))
                items.take(5).forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        Icon(
                            kindIcon(item),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (items.size > 5) {
                    Text(
                        text = "…and ${items.size - 5} more",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(items) },
                modifier = Modifier.testTag("delete_confirm")
            ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ── Properties dialog ───────────────────────────────────────────────────────

@Composable
private fun FilePropertiesDialog(
    item: RemoteFileItem,
    onDismiss: () -> Unit,
    onFetchFolderSize: (String, (Long?) -> Unit) -> Unit = { _, callback -> callback(null) }
) {
    var folderSize by remember(item.path) { mutableStateOf<Long?>(null) }
    var folderSizeLoading by remember(item.path) { mutableStateOf(item.type == "directory") }
    LaunchedEffect(item.path) {
        if (item.type == "directory") {
            folderSizeLoading = true
            onFetchFolderSize(item.path) { size ->
                folderSize = size
                folderSizeLoading = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Properties") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KindTile(item = item, tileSize = 44.dp, corner = 14.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(kindLabel(item), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.size(16.dp))
                PropertyRow(label = "Path", value = displayPath(item.path))
                PropertyRow(label = "Kind", value = kindLabel(item))
                PropertyRow(
                    label = "Extension",
                    value = fileExtensionOf(item.path).uppercase().ifBlank { "—" }
                )
                if (item.type == "directory") {
                    PropertyRow(
                        label = "Size",
                        value = if (folderSizeLoading) {
                            "Calculating…"
                        } else {
                            folderSize?.let { formatFileSize(it) } ?: "—"
                        }
                    )
                } else {
                    item.sizeBytes?.let { PropertyRow(label = "Size", value = formatFileSize(it)) }
                }
                item.lastModified?.let {
                    PropertyRow(label = "Modified", value = it.replace("T", " ").substringBefore("."))
                }
                PropertyRow(label = "Location", value = displayPath(parentPath(item.path)))
                if (isNotebookPath(item.path)) {
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = "Opens in the Notebook tab.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("properties_close")) { Text("Done") }
        }
    )
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}

// ── Destination picker (copy/move) ──────────────────────────────────────────

@Composable
private fun DestinationPickerDialog(
    request: DestRequest,
    onDismiss: () -> Unit,
    onFetchDirectory: (String, (List<RemoteFileItem>) -> Unit, (String?) -> Unit) -> Unit,
    onConfirm: (String) -> Unit
) {
    var dir by remember(request) { mutableStateOf("") }
    var folders by remember(request) { mutableStateOf<List<RemoteFileItem>>(emptyList()) }
    var loading by remember(request) { mutableStateOf(true) }
    var error by remember(request) { mutableStateOf<String?>(null) }

    LaunchedEffect(dir, request) {
        loading = true
        error = null
        onFetchDirectory(
            dir,
            { items ->
                folders = items.filter { it.type == "directory" }
                loading = false
            },
            { message ->
                error = message ?: "Couldn't list folders"
                folders = emptyList()
                loading = false
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (request.extract) {
                    "Extract ${request.items.firstOrNull()?.name ?: "archive"} to…"
                } else if (request.move) {
                    "Move ${request.items.size} item(s) to…"
                } else {
                    "Copy ${request.items.size} item(s) to…"
                }
            )
        },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dir.isNotEmpty()) {
                        IconButton(
                            onClick = { dir = parentPath(dir) },
                            modifier = Modifier
                                .size(34.dp)
                                .testTag("dest_picker_up")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up one folder", modifier = Modifier.size(17.dp))
                        }
                    }
                    Text(
                        text = displayPath(dir),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.size(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                ) {
                    when {
                        loading -> {
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        }
                        error != null -> {
                            Text(
                                text = error ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                        folders.isEmpty() -> {
                            Text(
                                text = "No subfolders here — items will go straight into ${displayPath(dir)}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(16.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                        else -> {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(folders, key = { it.path }) { folder ->
                                    Surface(
                                        onClick = { dir = folder.path },
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.6f),
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 6.dp)
                                            .testTag("dest_folder_${folder.name}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Default.Folder,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                folder.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(dir) },
                modifier = Modifier.testTag("dest_picker_confirm")
            ) { Text(when { request.extract -> "Extract here"; request.move -> "Move here"; else -> "Copy here" }) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
