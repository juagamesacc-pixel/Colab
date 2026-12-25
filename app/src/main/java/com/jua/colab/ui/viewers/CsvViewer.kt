package com.jua.colab.ui.viewers

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.domain.model.RemoteFilePreview
import com.jua.colab.domain.model.fileExtensionOf
import com.jua.colab.ui.components.GlassCard
import com.jua.colab.ui.components.GradientIconBox
import com.jua.colab.ui.components.StatusPill
import com.jua.colab.ui.theme.BrandBrush
import com.jua.colab.ui.theme.OnBrandGradient
import com.jua.colab.ui.theme.McpBrush
import com.jua.colab.ui.theme.StatusWarning

private const val CSV_DISPLAY_CAP = 1000

/**
 * Built-in gorgeous CSV/TSV viewer: typed columns, sticky gradient header,
 * tap-to-edit cells, row/column editing, column sort, row search and
 * save-back-to-VM (disabled when the file is too large to show in full, so a
 * truncated view can never silently drop rows on save).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CsvViewer(
    preview: RemoteFilePreview,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val delimiter = if (fileExtensionOf(preview.path) == "tsv") '\t' else ','
    val parsed = remember(preview.path, preview.content) {
        CsvParser.parse(preview.content, delimiter)
    }
    val rows = remember(preview.path) {
        mutableStateListOf<List<String>>().apply { addAll(parsed) }
    }
    val truncated = parsed.size > CSV_DISPLAY_CAP + 1

    var dirty by remember(preview.path) { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var sortCol by remember { mutableStateOf(-1) }
    var sortAsc by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var editText by remember { mutableStateOf("") }
    var rowMenuFor by remember { mutableStateOf<Int?>(null) }

    val colCount = rows.maxOfOrNull { it.size } ?: 0
    val dataRowCount = (rows.size - 1).coerceAtLeast(0)

    fun attemptDismiss() {
        if (dirty) showDiscard = true else onDismiss()
    }
    BackHandler { attemptDismiss() }

    fun setCell(rowIdx: Int, colIdx: Int, value: String) {
        if (rowIdx !in rows.indices) return
        val row = rows[rowIdx].toMutableList()
        while (row.size <= colIdx) row.add("")
        if (row[colIdx] == value) return
        row[colIdx] = value
        rows[rowIdx] = row
        dirty = true
    }

    fun addRow(afterIdx: Int) {
        val newRow = List(colCount.coerceAtLeast(1)) { "" }
        if (afterIdx < 0 || afterIdx >= rows.lastIndex) rows.add(newRow) else rows.add(afterIdx + 1, newRow)
        dirty = true
    }

    fun addColumn() {
        val name = "column_${colCount + 1}"
        rows.indices.forEach { idx ->
            rows[idx] = if (idx == 0) rows[idx] + name else rows[idx] + ""
        }
        dirty = true
    }

    // Column typing + widths (recomputed from current rows; cheap at preview scale)
    val colTypes: List<Boolean> = (0 until colCount).map { col ->
        var seen = 0
        var numeric = 0
        for (r in 1 until rows.size) {
            val v = rows[r].getOrElse(col) { "" }.trim().removeSuffix("%").replace(",", "")
            if (v.isNotEmpty()) {
                seen++
                if (v.toDoubleOrNull() != null) numeric++
            }
            if (seen >= 30) break
        }
        seen > 0 && numeric.toFloat() / seen >= 0.8f
    }
    val indexWidthDp = 48
    val colWidths: List<Int> = (0 until colCount).map { col ->
        var maxLen = rows.getOrElse(0) { emptyList() }.getOrElse(col) { "" }.length
        for (r in 1 until minOf(rows.size, 201)) {
            val len = rows[r].getOrElse(col) { "" }.length
            if (len > maxLen) maxLen = len
        }
        (maxLen * 8 + 30).coerceIn(88, 248)
    }
    val totalWidthDp = indexWidthDp + colWidths.sum()

    val visibleUpper = minOf(rows.size, CSV_DISPLAY_CAP + 1)
    val dataIndices: List<Int> = if (rows.size > 1) (1 until visibleUpper).toList() else emptyList()
    val filtered: List<Int> = if (query.isBlank()) {
        dataIndices
    } else {
        dataIndices.filter { idx -> rows[idx].any { it.contains(query, ignoreCase = true) } }
    }
    val ordered: List<Int> = if (sortCol < 0) {
        filtered
    } else {
        val numeric = colTypes.getOrElse(sortCol) { false }
        val cmp = Comparator<Int> { a, b ->
            val va = rows[a].getOrElse(sortCol) { "" }.trim()
            val vb = rows[b].getOrElse(sortCol) { "" }.trim()
            val result = if (numeric) {
                val na = va.removeSuffix("%").replace(",", "").toDoubleOrNull()
                val nb = vb.removeSuffix("%").replace(",", "").toDoubleOrNull()
                when {
                    na == null && nb == null -> va.compareTo(vb, ignoreCase = true)
                    na == null -> 1
                    nb == null -> -1
                    else -> na.compareTo(nb)
                }
            } else {
                va.compareTo(vb, ignoreCase = true)
            }
            if (sortAsc) result else -result
        }
        filtered.sortedWith(cmp)
    }

    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()

    Column(modifier = modifier.fillMaxSize()) {
        // ── Header ──────────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { attemptDismiss() }, modifier = Modifier.testTag("csv_viewer_back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to files")
            }
            GradientIconBox(
                icon = Icons.Default.TableChart,
                brush = McpBrush,
                iconTint = com.jua.colab.ui.theme.OnAquaGradient,
                size = 36.dp,
                corner = 11.dp
            )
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
            Surface(
                onClick = { if (dirty && !truncated) onSave(CsvParser.serialize(rows, delimiter)) },
                enabled = dirty && !truncated,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("csv_viewer_save")
            ) {
                Row(
                    modifier = Modifier
                        .background(
                            if (dirty && !truncated) BrandBrush
                            else Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.surfaceContainerHigh,
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                )
                            )
                        )
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Save,
                        contentDescription = null,
                        tint = if (dirty && !truncated) OnBrandGradient else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Save",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (dirty && !truncated) OnBrandGradient else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = onDownload, modifier = Modifier.testTag("csv_viewer_download")) {
                Icon(Icons.Default.Download, contentDescription = "Download CSV")
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("csv_viewer_menu")) {
                    Icon(Icons.Default.MoreVert, contentDescription = "CSV actions")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Add row at end") },
                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            addRow(-1)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Add column") },
                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            addColumn()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (showSearch) "Hide search" else "Search rows") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            showSearch = !showSearch
                            if (!showSearch) query = ""
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Reset sort") },
                        leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            sortCol = -1
                        }
                    )
                }
            }
        }

        // ── Meta + toolbar ──────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(
                text = "$dataRowCount rows × $colCount cols",
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            )
            StatusPill(
                text = "${colTypes.count { it }} numeric",
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (dirty) {
                StatusPill(
                    text = "Unsaved",
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    dotColor = StatusWarning
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = {
                    showSearch = !showSearch
                    if (!showSearch) query = ""
                },
                modifier = Modifier.size(38.dp).testTag("csv_viewer_search_toggle")
            ) {
                Icon(Icons.Default.Search, contentDescription = "Search rows")
            }
            TextButton(
                onClick = { addRow(-1) },
                modifier = Modifier.testTag("csv_viewer_add_row")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Row")
            }
        }

        if (showSearch) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter rows…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag("csv_viewer_search_field")
            )
        }

        if (truncated) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f),
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Showing the first $CSV_DISPLAY_CAP rows of $dataRowCount. Download the file for the full dataset — saving is disabled here so no rows can be lost.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // ── Table ───────────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
        ) {
            GlassCard(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
            ) {
                if (rows.isEmpty() || colCount == 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "This CSV is empty.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .horizontalScroll(hScroll)
                    ) {
                        Column(modifier = Modifier.width(totalWidthDp.dp)) {
                            // Header row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .background(
                                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                                    ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.width(indexWidthDp.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "#",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                                for (col in 0 until colCount) {
                                    val headerName = rows[0].getOrElse(col) { "" }.ifBlank { "column_${col + 1}" }
                                    val numeric = colTypes.getOrElse(col) { false }
                                    val isSorted = sortCol == col
                                    Box(
                                        modifier = Modifier
                                            .width(colWidths[col].dp)
                                            .combinedClickable(
                                                onClick = {
                                                    when {
                                                        sortCol != col -> {
                                                            sortCol = col
                                                            sortAsc = true
                                                        }
                                                        sortAsc -> sortAsc = false
                                                        else -> sortCol = -1
                                                    }
                                                },
                                                onLongClick = {
                                                    editTarget = 0 to col
                                                    editText = rows[0].getOrElse(col) { "" }
                                                }
                                            )
                                            .padding(horizontal = 10.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = headerName,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = if (numeric) "NUMBER" else "TEXT",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                                                    maxLines = 1
                                                )
                                            }
                                            if (isSorted) {
                                                Icon(
                                                    if (sortAsc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                    contentDescription = if (sortAsc) "Sorted ascending" else "Sorted descending",
                                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

                            // Data rows
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .verticalScroll(vScroll)
                            ) {
                                Column(modifier = Modifier.width(totalWidthDp.dp)) {
                                    ordered.forEachIndexed { position, rowIdx ->
                                        val row = rows[rowIdx]
                                        val zebra = position % 2 == 1
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(
                                                    if (zebra) {
                                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                                    } else {
                                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.25f)
                                                    }
                                                )
                                                .height(40.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(indexWidthDp.dp)
                                                    .combinedClickable(
                                                        onClick = { rowMenuFor = rowIdx },
                                                        onLongClick = { rowMenuFor = rowIdx }
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = rowIdx.toString(),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                            for (col in 0 until colCount) {
                                                val value = row.getOrElse(col) { "" }
                                                val numericCell = colTypes.getOrElse(col) { false }
                                                Box(
                                                    modifier = Modifier
                                                        .width(colWidths[col].dp)
                                                        .combinedClickable(
                                                            onClick = {
                                                                editTarget = rowIdx to col
                                                                editText = value
                                                            },
                                                            onLongClick = { rowMenuFor = rowIdx }
                                                        )
                                                        .padding(horizontal = 10.dp),
                                                    contentAlignment = if (numericCell) Alignment.CenterEnd else Alignment.CenterStart
                                                ) {
                                                    Text(
                                                        text = value.ifBlank { "—" },
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = if (value.isBlank()) {
                                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                                        } else if (numericCell) {
                                                            MaterialTheme.colorScheme.secondary
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurface
                                                        },
                                                        fontWeight = if (numericCell) FontWeight.Medium else FontWeight.Normal,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        textAlign = if (numericCell) TextAlign.End else TextAlign.Start
                                                    )
                                                }
                                            }
                                        }
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                            thickness = 0.5.dp
                                        )
                                    }
                                    if (ordered.isEmpty()) {
                                        Text(
                                            text = if (query.isBlank()) "No data rows." else "No rows match “$query”.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Text(
            text = "Tap a cell to edit · tap # or long-press a row for row actions · tap a header to sort",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    // ── Cell editor dialog ──────────────────────────────────────────────────
    editTarget?.let { (rowIdx, colIdx) ->
        val headerName = rows.getOrElse(0) { emptyList() }.getOrElse(colIdx) { "column_${colIdx + 1}" }
            .ifBlank { "column_${colIdx + 1}" }
        val numeric = colTypes.getOrElse(colIdx) { false }
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text(if (rowIdx == 0) "Edit header" else "Edit cell · row $rowIdx") },
            text = {
                Column {
                    Text(
                        text = "$headerName · ${if (numeric) "number" else "text"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(10.dp))
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        label = { Text(headerName) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("csv_cell_editor_field")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        setCell(rowIdx, colIdx, editText)
                        editTarget = null
                    },
                    modifier = Modifier.testTag("csv_cell_editor_save")
                ) { Text("Save cell") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            setCell(rowIdx, colIdx, "")
                            editTarget = null
                        }
                    ) { Text("Clear") }
                    TextButton(onClick = { editTarget = null }) { Text("Cancel") }
                }
            }
        )
    }

    // ── Row actions dialog ──────────────────────────────────────────────────
    rowMenuFor?.let { rowIdx ->
        AlertDialog(
            onDismissRequest = { rowMenuFor = null },
            title = { Text("Row $rowIdx") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = {
                        addRow(rowIdx)
                        rowMenuFor = null
                    }, modifier = Modifier.testTag("csv_row_add_below")) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add row below")
                    }
                    TextButton(onClick = {
                        if (rowIdx in rows.indices) {
                            rows.add(rowIdx + 1, rows[rowIdx])
                            dirty = true
                        }
                        rowMenuFor = null
                    }, modifier = Modifier.testTag("csv_row_duplicate")) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Duplicate row")
                    }
                    TextButton(onClick = {
                        if (rows.size > 1 && rowIdx in rows.indices) {
                            rows.removeAt(rowIdx)
                            dirty = true
                        }
                        rowMenuFor = null
                    }, modifier = Modifier.testTag("csv_row_delete")) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Delete row", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { rowMenuFor = null }) { Text("Close") }
            }
        )
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("You have unsaved edits in ${preview.fileName}. Closing now will lose them.") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscard = false
                    onDismiss()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscard = false }) { Text("Keep editing") }
            }
        )
    }
}

/** Minimal RFC-4180-style CSV parser/serializer (quoted fields, "" escapes). */
object CsvParser {

    fun parse(text: String, delimiter: Char = ','): List<List<String>> {
        if (text.isEmpty()) return emptyList()
        val rows = mutableListOf<MutableList<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> if (field.isEmpty()) inQuotes = true else field.append(ch)
                    delimiter -> {
                        row.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> Unit
                    '\n' -> {
                        row.add(field.toString())
                        field.setLength(0)
                        rows.add(row)
                        row = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows
    }

    fun serialize(rows: List<List<String>>, delimiter: Char = ','): String {
        val sb = StringBuilder()
        for (row in rows) {
            row.forEachIndexed { index, value ->
                if (index > 0) sb.append(delimiter)
                val needsQuotes = value.contains(delimiter) || value.contains('"') ||
                    value.contains('\n') || value.contains('\r')
                if (needsQuotes) {
                    sb.append('"')
                    sb.append(value.replace("\"", "\"\""))
                    sb.append('"')
                } else {
                    sb.append(value)
                }
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}
