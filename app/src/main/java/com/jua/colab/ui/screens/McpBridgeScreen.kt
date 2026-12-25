package com.jua.colab.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PublicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.jua.colab.data.local.AppPreferences
import com.jua.colab.domain.model.McpAuditLog
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.TunnelState
import com.jua.colab.ui.components.GlassCard
import com.jua.colab.ui.components.McpGradientButton
import com.jua.colab.ui.theme.JetBrainsMonoFontFamily
import com.jua.colab.ui.theme.StatusGreen
import com.jua.colab.ui.theme.ColabAmber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpBridgeScreen(
    preferences: AppPreferences,
    mcpServerState: McpServerState,
    tunnelState: TunnelState,
    auditLogs: List<McpAuditLog>,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onRestartTunnel: () -> Unit,
    onRegenerateToken: () -> Unit,
    onToggleTunnel: (Boolean) -> Unit,
    onToggleMcpRequireAuth: (Boolean) -> Unit,
    onToggleFollowAgent: (Boolean) -> Unit,
    onToggleConfirmExecution: (Boolean) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onClearAuditLogs: () -> Unit,
    onOpenAccountSettings: () -> Unit,
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showToken by remember { mutableStateOf(false) }
    val isServerRunning = mcpServerState is McpServerState.Running

    val endpointUrl = if (preferences.mcpTunnelEnabled && tunnelState is TunnelState.Connected) {
        tunnelState.publicUrl
    } else {
        "http://127.0.0.1:${preferences.mcpPort}/mcp"
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        // Master Bridge Control Card
        item {
            GlassCard(
                shape = RoundedCornerShape(22.dp),
                borderColor = if (isServerRunning) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("MCP Bridge & Tunnel", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = when (mcpServerState) {
                                    is McpServerState.Running -> "Ktor CIO active on 127.0.0.1:${mcpServerState.port}/mcp • ${mcpServerState.activeSseClients} SSE"
                                    is McpServerState.Error -> "Error: ${mcpServerState.message}"
                                    McpServerState.Stopped -> "Embedded server stopped"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isServerRunning) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isServerRunning,
                            onCheckedChange = { checked ->
                                if (checked) onStartService() else onStopService()
                            },
                            modifier = Modifier.testTag("mcp_service_master_switch")
                        )
                    }

                    // Cloudflare Tunnel Toggle
                    SettingSwitchRow(
                        title = "Cloudflare Tunnel",
                        subtitle = if (preferences.mcpTunnelEnabled) {
                            "Expose localhost MCP via public *.trycloudflare.com URL"
                        } else {
                            "Off — localhost MCP only (127.0.0.1:${preferences.mcpPort})"
                        },
                        checked = preferences.mcpTunnelEnabled,
                        onCheckedChange = onToggleTunnel,
                        tag = "mcp_tunnel_switch"
                    )

                    // Tunnel status badge
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (preferences.mcpTunnelEnabled) Icons.Default.Public else Icons.Default.PublicOff,
                                    contentDescription = null,
                                    tint = if (!preferences.mcpTunnelEnabled) {
                                        if (isServerRunning) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        when (tunnelState) {
                                            is TunnelState.Connected -> ColabAmber
                                            is TunnelState.Error -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    }
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = if (!preferences.mcpTunnelEnabled) {
                                            "Localhost MCP Mode (Tunnel Off)"
                                        } else {
                                            when (tunnelState) {
                                                is TunnelState.Connected -> "Public Cloudflare Tunnel"
                                                TunnelState.Starting -> "Starting trycloudflare tunnel..."
                                                is TunnelState.BinaryMissing -> "Local Bridge Mode (adb forward)"
                                                is TunnelState.Error -> "Tunnel Reconnecting"
                                                TunnelState.Stopped -> "Tunnel Inactive"
                                            }
                                        },
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    Text(
                                        text = if (!preferences.mcpTunnelEnabled) {
                                            "http://127.0.0.1:${preferences.mcpPort}/mcp (adb forward tcp:${preferences.mcpPort} tcp:${preferences.mcpPort})"
                                        } else {
                                            when (tunnelState) {
                                                is TunnelState.Connected -> tunnelState.publicUrl
                                                is TunnelState.BinaryMissing -> tunnelState.guidance
                                                is TunnelState.Error -> "${tunnelState.message}${tunnelState.retryInSec?.let { " (retry in ${it}s)" } ?: ""}"
                                                TunnelState.Starting -> "Waiting for *.trycloudflare.com URL..."
                                                TunnelState.Stopped -> endpointUrl
                                            }
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (isServerRunning && preferences.mcpTunnelEnabled) {
                                IconButton(
                                    onClick = onRestartTunnel,
                                    modifier = Modifier.testTag("restart_tunnel_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Restart tunnel")
                                }
                            }
                        }
                    }

                    // MCP Server Authentication Mode Selector (Auth vs No-Auth)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "MCP Authentication",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = preferences.mcpRequireAuth,
                                onClick = { onToggleMcpRequireAuth(true) },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("mcp_auth_mode_bearer")
                            ) {
                                Text("Auth (Bearer)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            SegmentedButton(
                                selected = !preferences.mcpRequireAuth,
                                onClick = { onToggleMcpRequireAuth(false) },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.LockOpen,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("mcp_auth_mode_none")
                            ) {
                                Text("No Auth", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    // Bearer Token Display (Auth Mode) or No-Auth Notice
                    AnimatedVisibility(visible = preferences.mcpRequireAuth) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Bearer Token (256-bit)", style = MaterialTheme.typography.labelSmall)
                                    Text(
                                        text = if (showToken) preferences.mcpBearerToken else "cmcp_••••••••••••••••••••",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { showToken = !showToken }) {
                                    Icon(
                                        imageVector = if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (showToken) "Hide token" else "Reveal token"
                                    )
                                }
                                IconButton(
                                    onClick = onRegenerateToken,
                                    modifier = Modifier.testTag("rotate_token_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Rotate bearer token")
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = !preferences.mcpRequireAuth) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LockOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "No-Auth active: MCP clients can connect directly without an Authorization Bearer header.",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // One-Tap Copy JSON Config
                    McpGradientButton(
                        text = "Copy MCP Client JSON Config",
                        icon = Icons.Default.ContentCopy,
                        onClick = {
                            val argsList = buildList {
                                add("\"-y\"")
                                add("\"mcp-remote\"")
                                add("\"$endpointUrl\"")
                                if (endpointUrl.startsWith("http://")) {
                                    add("\"--allow-http\"")
                                }
                                if (preferences.mcpRequireAuth) {
                                    add("\"--header\"")
                                    add("\"Authorization: Bearer ${preferences.mcpBearerToken}\"")
                                }
                            }.joinToString(",\n        ")
                            val jsonConfig = """
                                {
                                  "mcpServers": {
                                    "colab-android": {
                                      "command": "npx",
                                      "args": [
                                        $argsList
                                      ]
                                    }
                                  }
                                }
                            """.trimIndent()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("MCP Client Config", jsonConfig))
                            onShowMessage("Copied MCP client config ($endpointUrl)")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "copy_mcp_config_button"
                    )
                }
            }
        }

        // Security & Workspace Controls
        item {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                shadowElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Spacer(Modifier.width(8.dp))
                        Text("Agent Safety & Workspace", style = MaterialTheme.typography.titleMedium)
                    }

                    SettingSwitchRow(
                        title = "Follow AI Agent",
                        subtitle = "Auto-scroll to cells modified or executed via MCP",
                        checked = preferences.followAgent,
                        onCheckedChange = onToggleFollowAgent,
                        tag = "setting_follow_agent"
                    )
                    SettingSwitchRow(
                        title = "Confirm Code Execution",
                        subtitle = "Prompt on device before MCP runs cells, bash, or deletes",
                        checked = preferences.confirmCodeExecution,
                        onCheckedChange = onToggleConfirmExecution,
                        tag = "setting_confirm_execution"
                    )
                    SettingSwitchRow(
                        title = "Obsidian Dark Mode",
                        subtitle = "High-contrast dark IDE theme",
                        checked = preferences.darkTheme,
                        onCheckedChange = onToggleDarkTheme,
                        tag = "setting_dark_theme"
                    )

                    OutlinedButton(
                        onClick = onOpenAccountSettings,
                        colors = ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_account_settings_button")
                    ) {
                        Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Google Account & OAuth Settings")
                    }
                }
            }
        }

        // Audit Log Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Live MCP Request Audit Log", style = MaterialTheme.typography.titleMedium)
                if (auditLogs.isNotEmpty()) {
                    TextButton(onClick = onClearAuditLogs) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Clear")
                    }
                }
            }
        }

        if (auditLogs.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No MCP tool calls logged yet. Start the bridge and connect Claude Desktop, Cursor, or another MCP client.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(auditLogs, key = { it.id }) { log ->
                AuditLogRow(log)
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun AuditLogRow(log: McpAuditLog) {
    val timeStr = remember(log.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestampMs))
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$timeStr • ${log.toolName ?: log.method}",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = JetBrainsMonoFontFamily
                )
                Text(
                    text = "${log.durationMs}ms • ${log.argsSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = when (log.status) {
                    "OK" -> MaterialTheme.colorScheme.primaryContainer
                    "DENIED" -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.errorContainer
                }
            ) {
                Text(
                    text = log.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (log.status == "OK") StatusGreen else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
        }
    }
}
