package com.jua.colab.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jua.colab.domain.model.ActorSource
import com.jua.colab.domain.model.CellExecState
import com.jua.colab.domain.model.CellOutput
import com.jua.colab.domain.model.CellType
import com.jua.colab.domain.model.NotebookCell
import com.jua.colab.domain.model.NotebookDocument
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.WorkspaceEvent
import com.jua.colab.ui.components.CellOutputsPanel
import com.jua.colab.ui.components.SyntaxHighlightedCodeEditor
import com.jua.colab.ui.theme.BrandBrush
import com.jua.colab.ui.theme.OnBrandGradient
import com.jua.colab.ui.theme.McpCyan
import com.jua.colab.ui.theme.StatusGreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotebookWorkspaceScreen(
    notebook: NotebookDocument,
    runtimeState: RuntimeSessionState,
    isKernelReconnecting: Boolean,
    followAgent: Boolean,
    latestAgentEvent: WorkspaceEvent?,
    onToggleFollowAgent: (Boolean) -> Unit,
    onOpenHardwareSheet: () -> Unit,
    onDismissRuntimeError: () -> Unit,
    onAddCell: (CellType, Int?) -> Unit,
    onUpdateCell: (String, String) -> Unit,
    onDeleteCell: (String) -> Unit,
    onMoveCell: (String, Int) -> Unit,
    onClearOutputs: (String?) -> Unit,
    onRunCell: (String) -> Unit,
    onRunAll: () -> Unit,
    onInterruptKernel: () -> Unit,
    onRestartKernel: () -> Unit,
    onSaveNotebook: (String?) -> Unit,
    onNewNotebook: (String) -> Unit,
    onSendCellInput: (String, String) -> Unit = { _, _ -> },
    refreshingCellIds: Set<String> = emptySet(),
    onRefreshCellOutput: (String) -> Unit = {},
    needsReauth: Boolean = false,
    onOpenAuthSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isVmConnected = runtimeState is RuntimeSessionState.Connected
    val listState = rememberLazyListState()
    val notebookScope = rememberCoroutineScope()
    // Cells start collapsed; the toolbar toggle flips every cell at once
    // (bumping the generation clears per-cell overrides).
    var globalCellsExpanded by remember { mutableStateOf(false) }
    var globalCellsGeneration by remember { mutableIntStateOf(0) }
    // Discreet scroll button: hidden near the top (scrolled < 3 cells),
    // points down mid-list, and flips to up near the bottom.
    val scrollButtonDirection by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            val first = listState.firstVisibleItemIndex
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: first
            val fromBottom = (total - 1) - last
            when {
                total <= 5 -> null
                first >= 3 && fromBottom <= 2 -> "up"
                first >= 3 -> "down"
                else -> null
            }
        }
    }
    var showNewNotebookDialog by remember { mutableStateOf(false) }
    var showInterruptConfirmDialog by remember { mutableStateOf(false) }

    // Auto-scroll to MCP-touched cell when Follow Agent is enabled
    LaunchedEffect(latestAgentEvent?.id, followAgent) {
        val targetId = latestAgentEvent?.targetCellId
        if (followAgent && targetId != null) {
            val idx = notebook.cells.indexOfFirst { it.cellId == targetId }
            if (idx >= 0) {
                listState.animateScrollToItem(idx)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Live Agent Activity & Notebook Action Bar
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = notebook.name + if (notebook.isDirty) " •" else "",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${notebook.cells.size} cells · ${if (notebook.isDirty) "Unsaved changes" else "Saved"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        FilterChip(
                            selected = followAgent,
                            onClick = { onToggleFollowAgent(!followAgent) },
                            label = {
                                Text(
                                    text = if (followAgent) "Follow Agent" else "Manual View",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.testTag("follow_agent_chip")
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onRunAll,
                            modifier = Modifier.testTag("run_all_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.PlaylistPlay,
                                contentDescription = "Run all cells",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        val hasAnyBusyCell = notebook.cells.any {
                            it.state == CellExecState.RUNNING || it.state == CellExecState.QUEUED
                        }
                        if (isVmConnected || hasAnyBusyCell) {
                            IconButton(
                                onClick = {
                                    if (isVmConnected) showInterruptConfirmDialog = true
                                    else onInterruptKernel()
                                },
                                modifier = Modifier.testTag("interrupt_kernel_button")
                            ) {
                                Icon(
                                    Icons.Default.Stop,
                                    contentDescription = "Interrupt kernel",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (isVmConnected) {
                            IconButton(
                                onClick = onRestartKernel,
                                modifier = Modifier.testTag("restart_kernel_button")
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Restart kernel",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        IconButton(
                            onClick = { onSaveNotebook(null) },
                            modifier = Modifier.testTag("save_notebook_button")
                        ) {
                            Icon(
                                Icons.Default.Save,
                                contentDescription = "Save notebook",
                                tint = if (notebook.isDirty) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        IconButton(
                            onClick = {
                                globalCellsExpanded = !globalCellsExpanded
                                globalCellsGeneration++
                            },
                            modifier = Modifier.testTag("notebook_toggle_cells_button")
                        ) {
                            Icon(
                                imageVector = if (globalCellsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (globalCellsExpanded) "Collapse all cells" else "Expand all cells",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = { showNewNotebookDialog = true },
                            modifier = Modifier.testTag("new_notebook_button")
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "New notebook",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = latestAgentEvent != null && runtimeState !is RuntimeSessionState.Error) {
                    latestAgentEvent?.let { ev ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (ev.actor == ActorSource.MCP_AGENT) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            contentColor = if (ev.actor == ActorSource.MCP_AGENT) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                        ) {
                            Text(
                                text = ev.message,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (ev.actor == ActorSource.MCP_AGENT) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = runtimeState is RuntimeSessionState.Provisioning) {
                    (runtimeState as? RuntimeSessionState.Provisioning)?.let { prov ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = prov.message,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = runtimeState is RuntimeSessionState.Error) {
                    (runtimeState as? RuntimeSessionState.Error)?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .testTag("vm_connection_error_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "VM Connection Failed",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = err.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                TextButton(onClick = onOpenHardwareSheet) {
                                    Text("Retry")
                                }
                                IconButton(
                                    onClick = onDismissRuntimeError,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Dismiss VM error",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = needsReauth) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.75f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .testTag("credentials_expired_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Google Credentials Expired",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                                Text(
                                    text = "Refresh login to keep VM proxy token alive during long runs.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            TextButton(
                                onClick = onOpenAuthSettings,
                                modifier = Modifier.testTag("refresh_auth_banner_button")
                            ) {
                                Text("Refresh Auth")
                            }
                        }
                    }
                }
            }
        }

        val isImeVisible = WindowInsets.isImeVisible

        // Notebook Cell List
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = 14.dp,
                bottom = if (isImeVisible) 56.dp else 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(notebook.cells, key = { _, c -> c.cellId }) { index, cell ->
                NotebookCellCard(
                    index = index,
                    totalCells = notebook.cells.size,
                    cell = cell,
                    isVmConnected = isVmConnected,
                    isKernelReconnecting = isKernelReconnecting,
                    isRefreshingOutput = cell.cellId in refreshingCellIds,
                    globalExpanded = globalCellsExpanded,
                    globalGeneration = globalCellsGeneration,
                    onUpdateSource = { onUpdateCell(cell.cellId, it) },
                    onRun = { onRunCell(cell.cellId) },
                    onRequestInterrupt = { showInterruptConfirmDialog = true },
                    onMoveUp = { onMoveCell(cell.cellId, index - 1) },
                    onMoveDown = { onMoveCell(cell.cellId, index + 1) },
                    onClearOutputs = { onClearOutputs(cell.cellId) },
                    onDelete = { onDeleteCell(cell.cellId) },
                    onSendCellInput = { input -> onSendCellInput(cell.cellId, input) },
                    onRefreshOutput = { onRefreshCellOutput(cell.cellId) }
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FilledTonalButton(
                        onClick = { onAddCell(CellType.CODE, null) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_code_cell_button")
                    ) {
                        Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("+ Code")
                    }
                    OutlinedButton(
                        onClick = { onAddCell(CellType.MARKDOWN, null) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_markdown_cell_button")
                    ) {
                        Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("+ Markdown")
                    }
                }
            }
        }

        val scrollFabAlpha by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (scrollButtonDirection != null) 1f else 0f,
            label = "scroll_fab_alpha"
        )
        scrollButtonDirection?.let { direction ->
            Surface(
                onClick = {
                    val totalItems = listState.layoutInfo.totalItemsCount
                    notebookScope.launch {
                        if (direction == "up") {
                            listState.animateScrollToItem(0)
                        } else if (totalItems > 0) {
                            listState.animateScrollToItem(totalItems - 1)
                        }
                    }
                },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.62f),
                contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 18.dp)
                    .alpha(scrollFabAlpha)
                    .testTag(
                        if (direction == "up") "notebook_scroll_top_button" else "notebook_scroll_bottom_button"
                    )
            ) {
                Icon(
                    imageVector = if (direction == "up") Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (direction == "up") "Scroll to top" else "Scroll to bottom",
                    modifier = Modifier.padding(10.dp).size(22.dp)
                )
            }
        }
        }
    }

    if (showNewNotebookDialog) {
        var nameInput by remember { mutableStateOf("Experiment.ipynb") }
        AlertDialog(
            onDismissRequest = { showNewNotebookDialog = false },
            title = { Text("New Notebook") },
            text = {
                Column {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Notebook filename") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "The .ipynb extension is added automatically — only .ipynb files open in this tab.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onNewNotebook(nameInput.ifBlank { "Untitled.ipynb" })
                    showNewNotebookDialog = false
                }) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewNotebookDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showInterruptConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showInterruptConfirmDialog = false },
            title = { Text("Interrupt Execution?") },
            text = { Text("This will send an interrupt (SIGINT) to the Colab VM and stop the currently running Python cell. Any ongoing model training or data processing will be stopped.") },
            confirmButton = {
                Button(
                    onClick = {
                        showInterruptConfirmDialog = false
                        onInterruptKernel()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Stop Execution")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInterruptConfirmDialog = false }) {
                    Text("Keep Running")
                }
            }
        )
    }
}

@Composable
private fun NotebookCellCard(
    index: Int,
    totalCells: Int,
    cell: NotebookCell,
    isVmConnected: Boolean,
    isKernelReconnecting: Boolean,
    isRefreshingOutput: Boolean,
    globalExpanded: Boolean,
    globalGeneration: Int,
    onUpdateSource: (String) -> Unit,
    onRun: () -> Unit,
    onRequestInterrupt: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onClearOutputs: () -> Unit,
    onDelete: () -> Unit,
    onSendCellInput: (String) -> Unit,
    onRefreshOutput: () -> Unit
) {
    val isMcpEdited = cell.activeEditor == ActorSource.MCP_AGENT
    val isBusy = isVmConnected && (cell.state == CellExecState.RUNNING || cell.state == CellExecState.QUEUED)
    val borderColor by animateColorAsState(
        targetValue = when {
            isMcpEdited -> McpCyan
            isBusy && cell.state == CellExecState.RUNNING -> MaterialTheme.colorScheme.primary
            cell.state == CellExecState.ERROR -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.outlineVariant
        },
        label = "cell_border_anim"
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(if (isMcpEdited) 1.5.dp else 1.dp, borderColor),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cell_card_$index")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (cell.type == CellType.CODE) {
                        var elapsedSeconds by remember(cell.cellId, cell.executionStartedAtMs, isBusy) {
                            mutableLongStateOf(
                                if (isBusy) {
                                    cell.executionStartedAtMs?.let {
                                        ((System.currentTimeMillis() - it) / 1000L).coerceAtLeast(0L)
                                    } ?: 0L
                                } else 0L
                            )
                        }
                        LaunchedEffect(cell.cellId, cell.state, cell.executionStartedAtMs, isBusy) {
                            val startedAt = cell.executionStartedAtMs
                            if (isBusy && startedAt != null) {
                                while (true) {
                                    elapsedSeconds = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(0L)
                                    delay(500L)
                                }
                            } else {
                                elapsedSeconds = 0L
                            }
                        }

                        Surface(
                            onClick = { if (isBusy) onRequestInterrupt() else onRun() },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isBusy) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                            contentColor = if (isBusy) MaterialTheme.colorScheme.onPrimaryContainer else OnBrandGradient,
                            modifier = Modifier.testTag("run_cell_button_$index")
                        ) {
                            Row(
                                modifier = Modifier
                                    .background(if (isBusy) androidx.compose.ui.graphics.Brush.linearGradient(listOf(androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color.Transparent)) else BrandBrush)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Run cell ${index + 1}",
                                        tint = OnBrandGradient,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "[${cell.executionCount ?: " "}]",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isBusy) MaterialTheme.colorScheme.onPrimaryContainer else OnBrandGradient
                                )
                            }
                        }

                        if (isBusy) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("cell_progress_timer_$index")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Schedule,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = when {
                                            cell.state == CellExecState.QUEUED -> "Queued • ${elapsedSeconds}s"
                                            isKernelReconnecting -> "Reconnecting • ${elapsedSeconds}s"
                                            else -> "Running • ${elapsedSeconds}s"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        } else if (cell.lastExecutionDurationMs != null) {
                            val secText = if (cell.lastExecutionDurationMs < 1000L) {
                                "<1s"
                            } else {
                                "${cell.lastExecutionDurationMs / 1000L}s"
                            }
                            Text(
                                text = secText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Text(
                                text = "MARKDOWN",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }

                    if (isMcpEdited) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "Edited by MCP",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (index > 0) {
                        IconButton(onClick = onMoveUp, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Move cell up", modifier = Modifier.size(16.dp))
                        }
                    }
                    if (index < totalCells - 1) {
                        IconButton(onClick = onMoveDown, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "Move cell down", modifier = Modifier.size(16.dp))
                        }
                    }
                    if (cell.outputs.isNotEmpty()) {
                        IconButton(onClick = onClearOutputs, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.CleaningServices, contentDescription = "Clear outputs", modifier = Modifier.size(16.dp))
                        }
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete cell",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            if (isBusy) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(8.dp))

            // Per-cell collapse: tall cells show 10 full lines plus ~5 lines
            // fading out, with the expand button centred in the fade.
            // Collapsed is the default; the toolbar toggle flips all cells.
            val cellLineCount = remember(cell.source) { cell.source.count { it == '\n' } + 1 }
            val canCollapse = cellLineCount > 15
            var cellExpandedOverride by remember(cell.cellId, globalGeneration) { mutableStateOf<Boolean?>(null) }
            val effectiveExpanded = cellExpandedOverride ?: globalExpanded
            val collapsedEditorHeight = with(LocalDensity.current) { (15 * 20).sp.toDp() } + 20.dp
            Box {
                Box(
                    modifier = Modifier.then(
                        if (canCollapse && !effectiveExpanded) {
                            Modifier.height(collapsedEditorHeight).clip(RoundedCornerShape(10.dp))
                        } else {
                            Modifier
                        }
                    )
                ) {
                    SyntaxHighlightedCodeEditor(
                        code = cell.source,
                        onCodeChange = onUpdateSource,
                        isMarkdown = cell.type == CellType.MARKDOWN,
                        cellTestTag = "cell_editor_$index"
                    )
                }
                if (canCollapse && !effectiveExpanded) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(105.dp)
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    listOf(
                                        androidx.compose.ui.graphics.Color.Transparent,
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.97f)
                                    )
                                )
                            )
                    )
                    Surface(
                        onClick = { cellExpandedOverride = true },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 34.dp)
                            .testTag("cell_expand_$index")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = "Expand cell",
                            modifier = Modifier.padding(7.dp).size(20.dp)
                        )
                    }
                }
            }
            if (canCollapse && effectiveExpanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    TextButton(
                        onClick = { cellExpandedOverride = false },
                        modifier = Modifier.testTag("cell_collapse_$index")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ExpandLess,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Collapse cell")
                    }
                }
            }

            if (isVmConnected && cell.activeInputPrompt != null) {
                InteractiveCellInputPrompt(
                    promptText = cell.activeInputPrompt,
                    isPassword = cell.isInputPassword,
                    cellId = cell.cellId,
                    outputs = cell.outputs,
                    onSubmit = onSendCellInput
                )
            }

            CellOutputsPanel(
                outputs = cell.outputs,
                cellId = cell.cellId,
                showWhenEmpty = cell.type == CellType.CODE && (isBusy || cell.executionCount != null || cell.lastExecutionDurationMs != null),
                isCellBusy = isBusy,
                isRefreshing = isRefreshingOutput,
                isVmConnected = isVmConnected,
                onRefreshOutput = if (cell.type == CellType.CODE) onRefreshOutput else null
            )
        }
    }
}

@Composable
private fun InteractiveCellInputPrompt(
    promptText: String,
    isPassword: Boolean,
    cellId: String,
    outputs: List<CellOutput>,
    onSubmit: (String) -> Unit
) {
    val context = LocalContext.current
    var inputVal by remember(cellId, promptText) { mutableStateOf("") }

    val urlRegex = Regex("""https?://[^\s"'<>]+""")
    val promptUrl = remember(promptText, outputs) {
        urlRegex.find(promptText)?.value ?: run {
            outputs.filterIsInstance<CellOutput.Stream>()
                .firstNotNullOfOrNull { urlRegex.find(it.text)?.value }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f),
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.tertiary),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag("cell_input_prompt_$cellId")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Kernel Input Required",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = promptText.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (!promptUrl.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(promptUrl)))
                        }
                    },
                    modifier = Modifier.testTag("open_auth_url_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Authorization Link in Browser")
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = inputVal,
                    onValueChange = { inputVal = it },
                    placeholder = { Text(if (isPassword) "Enter secret..." else "Paste auth code or type...") },
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (inputVal.isNotBlank() || !isPassword) {
                                onSubmit(inputVal)
                            }
                        }
                    ),
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("cell_input_field_$cellId")
                )

                Button(
                    onClick = { onSubmit(inputVal) },
                    modifier = Modifier.testTag("cell_input_submit_$cellId")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Submit", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Submit")
                }
            }
        }
    }
}
