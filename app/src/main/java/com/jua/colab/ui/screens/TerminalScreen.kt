package com.jua.colab.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.ripple
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jua.colab.data.jupyter.TerminalConnectionStatus
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.ui.terminal.parseAnsiLineToAnnotatedString
import com.jua.colab.ui.theme.MontserratFontFamily
import com.jua.colab.ui.theme.StatusGreen
import com.jua.colab.ui.theme.TerminalTextStyle
import com.jua.colab.ui.theme.UbuntuMonoFontFamily

private val TermuxBg = Color(0xFF07090D)
private val TermuxHeaderBg = Color(0xFF0F141D)
private val TermuxKeyBarBg = Color(0xFF101620)
private val TermuxKeyBg = Color(0xFF1A2230)
private val TermuxKeyActiveBg = Color(0xFF14B8A6)
private val TermuxBorder = Color(0xFF232C3B)

@Composable
fun TerminalScreen(
    lines: List<String>,
    runtimeState: RuntimeSessionState,
    terminalStatus: TerminalConnectionStatus,
    onEnsureConnected: (rows: Int, cols: Int) -> Unit,
    onSendInput: (String) -> Unit,
    onClearScreen: () -> Unit,
    onRestartTerminal: (rows: Int, cols: Int) -> Unit,
    onResizeTerminal: (rows: Int, cols: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var commandInput by remember { mutableStateOf("") }
    var fontSizeSp by remember { mutableIntStateOf(13) }
    var ctrlArmed by remember { mutableStateOf(false) }
    val commandHistory = remember { mutableStateListOf<String>() }
    var historyCursor by remember { mutableIntStateOf(-1) }

    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val isVmConnected = runtimeState is RuntimeSessionState.Connected
    val isPtyLive = terminalStatus is TerminalConnectionStatus.Connected

    var currentCols by remember { mutableIntStateOf(64) }
    var currentRows by remember { mutableIntStateOf(32) }

    val lastLineTail = lines.lastOrNull().orEmpty()
    LaunchedEffect(lines.size, lastLineTail) {
        if (lines.isNotEmpty()) {
            listState.scrollToItem(lines.lastIndex)
        }
    }

    LaunchedEffect(isVmConnected) {
        if (isVmConnected && terminalStatus is TerminalConnectionStatus.Disconnected) {
            onEnsureConnected(currentRows, currentCols)
        }
    }

    fun submitCommandLine() {
        val cmd = commandInput
        if (cmd.isNotBlank()) {
            if (commandHistory.lastOrNull() != cmd) {
                commandHistory.add(cmd)
                if (commandHistory.size > 100) commandHistory.removeAt(0)
            }
        }
        historyCursor = -1
        commandInput = ""
        onSendInput("$cmd\n")
    }

    fun recallHistory(stepBack: Boolean) {
        if (commandHistory.isEmpty()) return
        if (stepBack) {
            historyCursor = if (historyCursor == -1) {
                commandHistory.lastIndex
            } else {
                (historyCursor - 1).coerceAtLeast(0)
            }
            commandInput = commandHistory[historyCursor]
        } else {
            if (historyCursor == -1) return
            if (historyCursor >= commandHistory.lastIndex) {
                historyCursor = -1
                commandInput = ""
            } else {
                historyCursor++
                commandInput = commandHistory[historyCursor]
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(TermuxBg)
    ) {
        // Termux Header Strip (Montserrat)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TermuxHeaderBg)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = null,
                    tint = if (isPtyLive) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = if (runtimeState is RuntimeSessionState.Connected) {
                            "colab@${runtimeState.runtime.accelerator.lowercase()}:~"
                        } else {
                            "colab-term:~"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = MontserratFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFE6EDF3)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        !isVmConnected -> Color(0xFF6E7681)
                                        isPtyLive -> StatusGreen
                                        terminalStatus is TerminalConnectionStatus.Connecting -> Color(0xFFE3B341)
                                        terminalStatus is TerminalConnectionStatus.Error -> Color(0xFFFF6E6E)
                                        else -> Color(0xFF6E7681)
                                    }
                                )
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = when {
                                !isVmConnected -> "VM Disconnected"
                                terminalStatus is TerminalConnectionStatus.Connected -> "PTY #${terminalStatus.termName} • ${currentCols}x${currentRows}"
                                terminalStatus is TerminalConnectionStatus.Connecting -> "Attaching PTY..."
                                terminalStatus is TerminalConnectionStatus.Error -> "PTY Error"
                                else -> "PTY Idle"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = MontserratFontFamily,
                                color = Color(0xFF8B949E)
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(10) },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Default.TextDecrease,
                        contentDescription = "Decrease terminal font size",
                        tint = Color(0xFFB1BAC4),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = { fontSizeSp = (fontSizeSp + 1).coerceAtMost(18) },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Default.TextIncrease,
                        contentDescription = "Increase terminal font size",
                        tint = Color(0xFFB1BAC4),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onClearScreen,
                    modifier = Modifier.size(40.dp).testTag("terminal_clear_button")
                ) {
                    Icon(
                        Icons.Default.ClearAll,
                        contentDescription = "Clear terminal",
                        tint = Color(0xFFB1BAC4),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = {
                        if (isVmConnected) onRestartTerminal(currentRows, currentCols)
                    },
                    enabled = isVmConnected,
                    modifier = Modifier.size(40.dp).testTag("terminal_restart_button")
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "Restart Colab PTY",
                        tint = if (isVmConnected) Color(0xFFB1BAC4) else Color(0xFF484F58),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Quick Preset Shell Commands Strip (Ubuntu Mono)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TermuxHeaderBg.copy(alpha = 0.7f))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("cd /content", "ls -la", "nvidia-smi", "df -h", "python3 --version", "free -h").forEach { preset ->
                Surface(
                    onClick = { if (isVmConnected) onSendInput("$preset\n") },
                    enabled = isVmConnected,
                    shape = RoundedCornerShape(6.dp),
                    color = TermuxKeyBg,
                    border = BorderStroke(1.dp, TermuxBorder)
                ) {
                    Text(
                        text = preset,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = UbuntuMonoFontFamily,
                            color = if (isVmConnected) Color(0xFFC9D1D9) else Color(0xFF484F58)
                        ),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
            }
        }

        HorizontalDivider(color = TermuxBorder, thickness = 1.dp)

        // Error Retry Strip if PTY errored while VM is connected
        if (isVmConnected && terminalStatus is TerminalConnectionStatus.Error) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF2D1519))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = terminalStatus.message,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = UbuntuMonoFontFamily,
                        color = Color(0xFFFF7B72)
                    ),
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Button(
                    onClick = { onEnsureConnected(currentRows, currentCols) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Reconnect", fontFamily = MontserratFontFamily)
                }
            }
        }

        // Main Termux Console Viewport (Ubuntu Mono + ANSI colors)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(TermuxBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    focusRequester.requestFocus()
                    keyboardController?.show()
                }
        ) {
            val charWidthDp = (fontSizeSp * 0.56f).coerceAtLeast(5.5f)
            val lineHeightDp = (fontSizeSp + 5).toFloat()
            val computedCols = ((maxWidth.value - 20f) / charWidthDp).toInt().coerceIn(32, 160)
            val computedRows = ((maxHeight.value - 16f) / lineHeightDp).toInt().coerceIn(12, 80)

            LaunchedEffect(computedCols, computedRows, isPtyLive) {
                currentCols = computedCols
                currentRows = computedRows
                if (isPtyLive) {
                    onResizeTerminal(computedRows, computedCols)
                }
            }

            SelectionContainer(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(
                        items = lines,
                        key = { index, _ -> index }
                    ) { _, rawLine ->
                        val styled = remember(rawLine) {
                            parseAnsiLineToAnnotatedString(rawLine)
                        }
                        Text(
                            text = styled,
                            style = TerminalTextStyle.copy(
                                fontFamily = UbuntuMonoFontFamily,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp + 5).sp,
                                color = Color(0xFFE6EDF3)
                            )
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = TermuxBorder, thickness = 1.dp)

        // Termux Extra Keys Bar (Directly above Prompt / Keyboard)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TermuxKeyBarBg)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TermuxKeyButton(
                label = "CTRL",
                active = ctrlArmed,
                enabled = isVmConnected,
                onClick = { ctrlArmed = !ctrlArmed }
            )
            TermuxKeyButton(
                label = "^C",
                enabled = isVmConnected,
                onClick = {
                    ctrlArmed = false
                    onSendInput("\u0003")
                }
            )
            TermuxKeyButton(
                label = "TAB",
                enabled = isVmConnected,
                onClick = {
                    val pending = commandInput
                    if (pending.isNotEmpty()) {
                        commandInput = ""
                        onSendInput(pending + "\t")
                    } else {
                        onSendInput("\t")
                    }
                }
            )
            TermuxKeyButton(
                label = "ESC",
                enabled = isVmConnected,
                onClick = { onSendInput("\u001B") }
            )
            TermuxKeyButton(
                label = "↑",
                enabled = isVmConnected,
                onClick = {
                    if (commandHistory.isNotEmpty()) {
                        recallHistory(stepBack = true)
                    } else {
                        onSendInput("\u001B[A")
                    }
                }
            )
            TermuxKeyButton(
                label = "↓",
                enabled = isVmConnected,
                onClick = {
                    if (commandHistory.isNotEmpty() && historyCursor != -1) {
                        recallHistory(stepBack = false)
                    } else {
                        onSendInput("\u001B[B")
                    }
                }
            )
            listOf("/", "-", "~", "|", ">", "&", ".").forEach { sym ->
                TermuxKeyButton(
                    label = sym,
                    enabled = isVmConnected,
                    onClick = { commandInput += sym }
                )
            }
            TermuxKeyButton(
                label = "^D",
                enabled = isVmConnected,
                onClick = {
                    ctrlArmed = false
                    onSendInput("\u0004")
                }
            )
            TermuxKeyButton(
                label = "^L",
                enabled = isVmConnected,
                onClick = {
                    ctrlArmed = false
                    onClearScreen()
                }
            )
        }

        // Interactive Termux Prompt Input Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TermuxHeaderBg)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (ctrlArmed) "^" else "$",
                style = TerminalTextStyle.copy(
                    fontFamily = UbuntuMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = if (ctrlArmed) Color(0xFFF2CC60) else if (isPtyLive) StatusGreen else Color(0xFF6E7681)
                )
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (commandInput.isEmpty()) {
                    Text(
                        text = if (isVmConnected) {
                            if (ctrlArmed) "Tap a key for Ctrl+<key>..." else "Enter command (e.g. ls -la, nvidia-smi)..."
                        } else {
                            "Connect a Colab runtime to run shell commands..."
                        },
                        style = TerminalTextStyle.copy(
                            fontFamily = UbuntuMonoFontFamily,
                            fontSize = 14.sp,
                            color = Color(0xFF6E7681)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = commandInput,
                    onValueChange = { next ->
                        if (ctrlArmed && next.length == commandInput.length + 1) {
                            val ch = next.last()
                            if (ch in 'a'..'z' || ch in 'A'..'Z') {
                                val ctrlByte = (ch.uppercaseChar().code - 64).toChar().toString()
                                ctrlArmed = false
                                onSendInput(ctrlByte)
                                return@BasicTextField
                            }
                        }
                        commandInput = next
                    },
                    enabled = isVmConnected,
                    singleLine = true,
                    textStyle = TerminalTextStyle.copy(
                        fontFamily = UbuntuMonoFontFamily,
                        fontSize = 14.sp,
                        color = Color(0xFFE6EDF3)
                    ),
                    cursorBrush = SolidColor(StatusGreen),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { submitCommandLine() }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag("terminal_command_input")
                )
            }
            IconButton(
                onClick = { submitCommandLine() },
                enabled = isVmConnected,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("terminal_send_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardReturn,
                    contentDescription = "Execute command",
                    tint = if (isVmConnected) StatusGreen else Color(0xFF484F58)
                )
            }
        }
    }
}

@Composable
private fun TermuxKeyButton(
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val bg = when {
        active -> TermuxKeyActiveBg
        enabled -> TermuxKeyBg
        else -> TermuxKeyBarBg
    }
    val fg = when {
        active -> Color(0xFF07090D)
        enabled -> Color(0xFFE6EDF3)
        else -> Color(0xFF484F58)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 40.dp, minHeight = 36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = UbuntuMonoFontFamily,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                fontSize = 12.sp,
                color = fg
            )
        )
    }
}
