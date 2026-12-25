package com.jua.colab.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jua.colab.domain.model.ActiveRuntime
import com.jua.colab.domain.model.PendingExecutionApproval
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.RuntimeSpec
import com.jua.colab.ui.theme.StatusGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwarePickerBottomSheet(
    runtimeSpecs: List<RuntimeSpec>,
    runtimeState: RuntimeSessionState,
    isSignedIn: Boolean,
    needsReauth: Boolean = false,
    remoteRuntimes: List<ActiveRuntime> = emptyList(),
    onSelectSpec: (RuntimeSpec) -> Unit,
    onAttachRuntime: (ActiveRuntime) -> Unit = {},
    onTerminateRemoteRuntime: (String) -> Unit = {},
    onRefreshRemoteRuntimes: () -> Unit = {},
    onDisconnect: () -> Unit,
    onOpenSignIn: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val connectedRuntimeId = (runtimeState as? RuntimeSessionState.Connected)?.runtime?.runtimeId
    val unattachedRemote = remoteRuntimes.filter { it.runtimeId != connectedRuntimeId }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Colab Runtime Hardware",
                    style = MaterialTheme.typography.titleLarge
                )
                if (isSignedIn) {
                    IconButton(
                        onClick = onRefreshRemoteRuntimes,
                        modifier = Modifier.testTag("refresh_remote_runtimes_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh active runtimes"
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isSignedIn) {
                    "Select an accelerator preset or reconnect to an active Colab runtime"
                } else {
                    "Sign in with Google OAuth 2.0 to provision live Colab VMs."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(16.dp))

            if (!isSignedIn || needsReauth) {
                Button(
                    onClick = {
                        onDismiss()
                        onOpenSignIn()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sheet_sign_in_button")
                ) {
                    Text(
                        if (!isSignedIn) "Configure Google OAuth Sign-In"
                        else "Credentials Expired — Refresh Google Auth"
                    )
                }
                Spacer(Modifier.height(12.dp))
            }

            if (runtimeState is RuntimeSessionState.Error) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Last VM Connection Failed",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = runtimeState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (runtimeState is RuntimeSessionState.Connected) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    border = BorderStroke(1.dp, StatusGreen),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Connected: ${runtimeState.runtime.label}",
                                style = MaterialTheme.typography.titleMedium,
                                color = StatusGreen
                            )
                            Text(
                                text = "Kernel: ${runtimeState.runtime.kernelState} • ${runtimeState.runtime.runtimeId.take(12)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = onDisconnect,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.testTag("disconnect_runtime_button")
                        ) {
                            Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Terminate")
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            if (unattachedRemote.isNotEmpty()) {
                Text(
                    text = "Existing Active Colab Runtimes",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    unattachedRemote.forEach { remote ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("existing_remote_runtime_${remote.runtimeId}")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "${remote.label} (${remote.runtimeId.take(12)})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Running on Colab — reconnect to resume or terminate to free slot",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = { onAttachRuntime(remote) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("reconnect_remote_runtime_button")
                                    ) {
                                        Text("Reconnect")
                                    }
                                    OutlinedButton(
                                        onClick = { onTerminateRemoteRuntime(remote.runtimeId) },
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("terminate_remote_runtime_button")
                                    ) {
                                        Text("Terminate")
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(
                    items = runtimeSpecs,
                    key = { index, spec -> "${index}_${spec.id}" }
                ) { _, spec ->
                    val isCurrent = (runtimeState as? RuntimeSessionState.Connected)?.runtime?.let {
                        it.accelerator == spec.accelerator &&
                            it.variant == spec.variant &&
                            it.shape == spec.shape
                    } == true
                    val isProvisioning = runtimeState is RuntimeSessionState.Provisioning

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = isSignedIn && !isCurrent && !isProvisioning) {
                                onSelectSpec(spec)
                            }
                            .testTag("runtime_spec_${spec.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (spec.accelerator == "NONE") Icons.Default.Memory else Icons.Default.Bolt,
                                contentDescription = null,
                                tint = if (spec.accelerator == "NONE") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = spec.label,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${spec.vramLabel} • ${spec.ramLabel}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Active runtime",
                                    tint = StatusGreen
                                )
                            } else {
                                Text(
                                    text = if (spec.isEligible) "Connect" else "Pro",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isSignedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ExecutionApprovalDialog(
    approval: PendingExecutionApproval,
    onApprove: () -> Unit,
    onDeny: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDeny,
        title = { Text("Confirm MCP Agent Action") },
        text = {
            Column {
                Text(
                    text = "Tool: ${approval.toolName}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = approval.summary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                modifier = Modifier.testTag("approve_mcp_execution_button")
            ) {
                Text("Allow")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDeny,
                modifier = Modifier.testTag("deny_mcp_execution_button")
            ) {
                Text("Deny")
            }
        }
    )
}
