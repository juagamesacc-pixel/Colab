package com.jua.colab.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.auth.DesktopOAuthConfig
import com.jua.colab.domain.model.AccountStatus
import com.jua.colab.domain.model.ColabSessionSummary
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.ui.theme.JetBrainsMonoFontFamily
import com.jua.colab.ui.theme.StatusGreen

private const val GOOGLE_CLOUD_CREDENTIALS_URL = "https://console.cloud.google.com/apis/credentials"

private enum class AuthWorkflowStep(val index: Int, val label: String) {
    SELECT_EMAIL(0, "Account"),
    AUTH_JSON(1, "Auth JSON"),
    CONNECT_SAVE(2, "Save")
}

@Composable
fun AuthOnboardingScreen(
    accountStatus: AccountStatus,
    sessions: List<ColabSessionSummary> = emptyList(),
    knownGmails: List<String>,
    selectedGmail: String?,
    isAddingAccount: Boolean = false,
    isAuthenticating: Boolean,
    authSetupError: String?,
    lastSavedAccountEmail: String? = null,
    appPackageName: String,
    appSigningSha1: String,
    initialClientId: String,
    initialQuotaProject: String,
    desktopOAuthConfig: DesktopOAuthConfig,
    onSelectGmail: (String) -> Unit,
    onPickDeviceGmail: () -> Unit,
    onLoginWithSelectedGmail: () -> Unit,
    onCancelAuth: () -> Unit,
    onSaveDesktopOAuthConfig: (clientId: String, clientSecret: String?, quotaProject: String) -> Unit,
    onSignInDesktopLoopback: (clientId: String, clientSecret: String?) -> Unit,
    onImportRefreshCredentials: (
        refreshToken: String,
        clientId: String,
        clientSecret: String?,
        email: String?,
        onDone: () -> Unit
    ) -> Unit,
    onImportOAuthJsonText: (
        rawJson: String,
        email: String?,
        onClientLoaded: (clientId: String, hasSecret: Boolean) -> Unit
    ) -> Unit,
    onImportOAuthJsonUri: (
        uri: Uri,
        email: String?,
        onClientLoaded: (clientId: String, hasSecret: Boolean) -> Unit
    ) -> Unit,
    onSaveOAuthConfig: (clientId: String, quotaProject: String) -> Unit,
    onSaveAndSignInOAuth: (clientId: String, quotaProject: String) -> Unit,
    onDismissAuthSetupError: () -> Unit,
    onShowMessage: (String) -> Unit,
    onApplyManualToken: (token: String, email: String?) -> Unit,
    onRefreshSubscription: () -> Unit,
    onSignOut: () -> Unit,
    onSwitchSession: (String) -> Unit = {},
    onAddAnotherAccount: () -> Unit = {},
    onContinueToWorkspace: () -> Unit
) {
    val context = LocalContext.current

    var currentStep by remember {
        mutableIntStateOf(
            when {
                !lastSavedAccountEmail.isNullOrBlank() -> AuthWorkflowStep.CONNECT_SAVE.index
                isAuthenticating -> AuthWorkflowStep.CONNECT_SAVE.index
                !isAddingAccount && accountStatus.isSignedIn && sessions.isNotEmpty() -> AuthWorkflowStep.CONNECT_SAVE.index
                else -> AuthWorkflowStep.SELECT_EMAIL.index
            }
        )
    }

    var clientId by remember(initialClientId) { mutableStateOf(initialClientId) }
    var quotaProject by remember(initialQuotaProject) { mutableStateOf(initialQuotaProject) }
    var desktopClientId by remember(desktopOAuthConfig.clientId) { mutableStateOf(desktopOAuthConfig.clientId) }
    var desktopClientSecret by remember { mutableStateOf("") }
    var showAdvancedOptions by remember { mutableStateOf(false) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var showRefreshTokenDialog by remember { mutableStateOf(false) }
    var showAddGmailDialog by remember { mutableStateOf(false) }

    // Automatically advance to Step 3 whenever authentication begins, completes, or errors.
    LaunchedEffect(isAuthenticating, lastSavedAccountEmail, authSetupError) {
        when {
            isAuthenticating -> currentStep = AuthWorkflowStep.CONNECT_SAVE.index
            !lastSavedAccountEmail.isNullOrBlank() -> currentStep = AuthWorkflowStep.CONNECT_SAVE.index
            !authSetupError.isNullOrBlank() -> currentStep = AuthWorkflowStep.CONNECT_SAVE.index
        }
    }

    // Reset to Step 1 when the user explicitly starts adding another account.
    LaunchedEffect(isAddingAccount) {
        if (isAddingAccount && !isAuthenticating && lastSavedAccountEmail.isNullOrBlank()) {
            currentStep = AuthWorkflowStep.SELECT_EMAIL.index
        }
    }

    val jsonFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            currentStep = AuthWorkflowStep.CONNECT_SAVE.index
            onDismissAuthSetupError()
            onImportOAuthJsonUri(it, selectedGmail) { loadedId, _ ->
                if (loadedId.isNotBlank()) desktopClientId = loadedId
            }
        }
    }

    val copyToClipboard: (String, String) -> Unit = { label, value ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        onShowMessage("Copied $label")
    }

    val openBrowserUrl: (String) -> Unit = { url ->
        val uri = Uri.parse(url)
        runCatching {
            CustomTabsIntent.Builder().build().launchUrl(context, uri)
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            }.onFailure {
                onShowMessage("No browser found to open URL")
            }
        }
    }

    BackHandler(enabled = currentStep > 0 || accountStatus.isSignedIn || isAddingAccount) {
        when {
            isAuthenticating -> onCancelAuth()
            currentStep == AuthWorkflowStep.AUTH_JSON.index -> currentStep = AuthWorkflowStep.SELECT_EMAIL.index
            currentStep == AuthWorkflowStep.CONNECT_SAVE.index && lastSavedAccountEmail.isNullOrBlank() -> {
                onDismissAuthSetupError()
                currentStep = AuthWorkflowStep.AUTH_JSON.index
            }
            accountStatus.isSignedIn || isAddingAccount -> onContinueToWorkspace()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Top bar with Back / Close when accounts already exist
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isAddingAccount) "Add Google Account" else "Sign in to Colab MCP",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isAddingAccount) {
                            "Existing sessions & running VMs stay alive."
                        } else {
                            "Authenticate one or more Google accounts in 3 quick steps."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (sessions.isNotEmpty() || accountStatus.isSignedIn) {
                    TextButton(onClick = onContinueToWorkspace) {
                        Text("Workspace")
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Modern 3-Step Horizontal Stepper
            WorkflowStepperHeader(
                currentStep = currentStep,
                hasSavedSuccess = !lastSavedAccountEmail.isNullOrBlank() || (!isAddingAccount && accountStatus.isSignedIn && sessions.isNotEmpty()),
                onStepClick = { targetIndex ->
                    if (!isAuthenticating && targetIndex <= currentStep) {
                        onDismissAuthSetupError()
                        currentStep = targetIndex
                    }
                }
            )

            // Animated step content
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + fadeIn())
                        .togetherWith(slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + fadeOut())
                },
                label = "auth_workflow_step"
            ) { step ->
                when (step) {
                    AuthWorkflowStep.SELECT_EMAIL.index -> {
                        SelectEmailStep(
                            knownGmails = knownGmails,
                            selectedGmail = selectedGmail,
                            onSelectGmail = onSelectGmail,
                            onPickDeviceGmail = onPickDeviceGmail,
                            onOpenEnterGmailDialog = { showAddGmailDialog = true },
                            onNext = {
                                onDismissAuthSetupError()
                                currentStep = AuthWorkflowStep.AUTH_JSON.index
                            }
                        )
                    }

                    AuthWorkflowStep.AUTH_JSON.index -> {
                        AuthJsonStep(
                            selectedGmail = selectedGmail,
                            desktopOAuthConfig = desktopOAuthConfig,
                            isAuthenticating = isAuthenticating,
                            showAdvancedOptions = showAdvancedOptions,
                            clientId = clientId,
                            quotaProject = quotaProject,
                            appPackageName = appPackageName,
                            appSigningSha1 = appSigningSha1,
                            onChangeEmail = { currentStep = AuthWorkflowStep.SELECT_EMAIL.index },
                            onGetAuthJsonUrl = { openBrowserUrl(GOOGLE_CLOUD_CREDENTIALS_URL) },
                            onPickJsonFile = {
                                jsonFilePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            onReuseSavedDesktopClient = {
                                currentStep = AuthWorkflowStep.CONNECT_SAVE.index
                                onDismissAuthSetupError()
                                onSignInDesktopLoopback(
                                    desktopOAuthConfig.clientId,
                                    desktopClientSecret.takeIf { it.isNotBlank() }
                                )
                            },
                            onToggleAdvanced = { showAdvancedOptions = !showAdvancedOptions },
                            onOpenRefreshDialog = { showRefreshTokenDialog = true },
                            onOpenTokenDialog = { showTokenDialog = true },
                            onOpenPlayground = { openBrowserUrl(AuthRepository.OAUTH_PLAYGROUND_URL) },
                            onClientIdChange = { clientId = it },
                            onQuotaProjectChange = { quotaProject = it },
                            onSaveOAuthConfig = onSaveOAuthConfig,
                            onSaveAndSignInOAuth = { cid, qp ->
                                currentStep = AuthWorkflowStep.CONNECT_SAVE.index
                                onSaveAndSignInOAuth(cid, qp)
                            },
                            onCopy = copyToClipboard,
                            onBack = { currentStep = AuthWorkflowStep.SELECT_EMAIL.index }
                        )
                    }

                    else -> {
                        ConnectAndSaveStep(
                            selectedGmail = selectedGmail,
                            lastSavedAccountEmail = lastSavedAccountEmail,
                            accountStatus = accountStatus,
                            sessions = sessions,
                            isAuthenticating = isAuthenticating,
                            isAddingAccount = isAddingAccount,
                            authSetupError = authSetupError,
                            desktopOAuthConfig = desktopOAuthConfig,
                            onCancelAuth = onCancelAuth,
                            onRetry = {
                                onDismissAuthSetupError()
                                if (desktopOAuthConfig.clientId.isNotBlank()) {
                                    onSignInDesktopLoopback(
                                        desktopOAuthConfig.clientId,
                                        desktopClientSecret.takeIf { it.isNotBlank() }
                                    )
                                } else {
                                    onLoginWithSelectedGmail()
                                }
                            },
                            onBackToJsonStep = {
                                onDismissAuthSetupError()
                                currentStep = AuthWorkflowStep.AUTH_JSON.index
                            },
                            onPickJsonFile = {
                                jsonFilePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            onSwitchSession = onSwitchSession,
                            onRefreshSubscription = onRefreshSubscription,
                            onSignOut = onSignOut,
                            onAddAnotherAccount = {
                                onAddAnotherAccount()
                                currentStep = AuthWorkflowStep.SELECT_EMAIL.index
                            },
                            onContinueToWorkspace = onContinueToWorkspace
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    if (showAddGmailDialog) {
        var gmailInput by remember { mutableStateOf(selectedGmail.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showAddGmailDialog = false },
            title = { Text("Enter Email Address") },
            text = {
                OutlinedTextField(
                    value = gmailInput,
                    onValueChange = { gmailInput = it },
                    label = { Text("Google / Gmail address") },
                    placeholder = { Text("you@gmail.com") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("enter_gmail_dialog_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSelectGmail(gmailInput.trim())
                        showAddGmailDialog = false
                    },
                    enabled = gmailInput.contains("@") && gmailInput.contains("."),
                    modifier = Modifier.testTag("confirm_enter_gmail_button")
                ) {
                    Text("Select")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddGmailDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showTokenDialog) {
        var tokenInput by remember { mutableStateOf("") }
        var emailInput by remember { mutableStateOf(selectedGmail.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = { Text("Temporary OAuth Access Token") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Paste a 1-hour OAuth Bearer token scoped to colaboratory. For persistent auto-refresh, use an Auth .json file instead.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Bearer Access Token") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_token_input")
                    )
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { emailInput = it },
                        label = { Text("Email (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showTokenDialog = false
                        currentStep = AuthWorkflowStep.CONNECT_SAVE.index
                        onApplyManualToken(tokenInput, emailInput.ifBlank { null })
                    },
                    enabled = tokenInput.isNotBlank(),
                    modifier = Modifier.testTag("confirm_manual_token_button")
                ) {
                    Text("Save Token")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTokenDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showRefreshTokenDialog) {
        var jsonInput by remember { mutableStateOf("") }
        var refreshTokenInput by remember { mutableStateOf("") }
        var cidInput by remember { mutableStateOf(desktopClientId) }
        var secretInput by remember { mutableStateOf(desktopClientSecret) }
        var emailInput by remember { mutableStateOf(selectedGmail.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showRefreshTokenDialog = false },
            title = { Text("Paste JSON or Refresh Token") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Paste JSON from Google Cloud Console, colab-cli, or gcloud ADC — or enter a refresh_token with Client ID & Secret.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = jsonInput,
                        onValueChange = { jsonInput = it },
                        label = { Text("Paste OAuth / ADC JSON (optional)") },
                        placeholder = { Text("{\"client_id\":\"...\",\"client_secret\":\"...\",\"refresh_token\":\"1//...\"}") },
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_oauth_json_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                showRefreshTokenDialog = false
                                jsonFilePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Pick .json File", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = {
                                showRefreshTokenDialog = false
                                currentStep = AuthWorkflowStep.CONNECT_SAVE.index
                                onImportOAuthJsonText(jsonInput, emailInput.ifBlank { null }) { loadedId, _ ->
                                    if (loadedId.isNotBlank()) {
                                        desktopClientId = loadedId
                                        cidInput = loadedId
                                    }
                                }
                            },
                            enabled = jsonInput.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("apply_oauth_json_button")
                        ) {
                            Text("Import JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    OutlinedTextField(
                        value = refreshTokenInput,
                        onValueChange = { refreshTokenInput = it },
                        label = { Text("Refresh Token (1//...)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("refresh_token_input")
                    )
                    OutlinedTextField(
                        value = cidInput,
                        onValueChange = { cidInput = it },
                        label = { Text("OAuth Client ID") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("refresh_client_id_input")
                    )
                    OutlinedTextField(
                        value = secretInput,
                        onValueChange = { secretInput = it },
                        label = {
                            Text(
                                if (desktopOAuthConfig.hasClientSecret && secretInput.isBlank() && cidInput == desktopClientId) {
                                    "Client Secret (using saved secret)"
                                } else {
                                    "OAuth Client Secret"
                                }
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("refresh_client_secret_input")
                    )
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { emailInput = it },
                        label = { Text("Email (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        currentStep = AuthWorkflowStep.CONNECT_SAVE.index
                        onImportRefreshCredentials(
                            refreshTokenInput,
                            cidInput,
                            secretInput.takeIf { it.isNotBlank() },
                            emailInput.ifBlank { null }
                        ) {
                            showRefreshTokenDialog = false
                        }
                    },
                    enabled = refreshTokenInput.isNotBlank() && cidInput.isNotBlank() && !isAuthenticating,
                    modifier = Modifier.testTag("confirm_refresh_token_button")
                ) {
                    Text(if (isAuthenticating) "Verifying..." else "Verify & Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRefreshTokenDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun WorkflowStepperHeader(
    currentStep: Int,
    hasSavedSuccess: Boolean,
    onStepClick: (Int) -> Unit
) {
    val steps = AuthWorkflowStep.entries
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            steps.forEachIndexed { idx, step ->
                val isCompleted = idx < currentStep || (idx == 2 && currentStep == 2 && hasSavedSuccess)
                val isCurrent = idx == currentStep
                val canTap = idx < currentStep

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = canTap) { onStepClick(idx) }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isCompleted -> StatusGreen
                                    isCurrent -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isCompleted) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.size(15.dp)
                            )
                        } else {
                            Text(
                                text = "${idx + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isCurrent) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = step.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            isCompleted -> StatusGreen
                            isCurrent -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1
                    )
                }

                if (idx < steps.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp),
                        thickness = 1.5.dp,
                        color = if (idx < currentStep) StatusGreen else MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectEmailStep(
    knownGmails: List<String>,
    selectedGmail: String?,
    onSelectGmail: (String) -> Unit,
    onPickDeviceGmail: () -> Unit,
    onOpenEnterGmailDialog: () -> Unit,
    onNext: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Email,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Step 1: Select Google Account",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Choose an email from this device to authenticate with Colab.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Primary device account picker button
            FilledTonalButton(
                onClick = onPickDeviceGmail,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("pick_device_gmail_button")
            ) {
                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Pick Email from Device")
            }

            if (knownGmails.isNotEmpty()) {
                Text(
                    text = "Device & Recent Emails",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    knownGmails.forEachIndexed { idx, gmail ->
                        val isSelected = gmail.equals(selectedGmail, ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            contentColor = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectGmail(gmail) }
                                .testTag("gmail_account_option_$idx")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceContainerHigh
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = gmail.firstOrNull()?.uppercase() ?: "G",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = gmail,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onSelectGmail(gmail) }
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                TextButton(
                    onClick = onOpenEnterGmailDialog,
                    modifier = Modifier.testTag("add_gmail_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Enter email manually")
                }
            }

            Button(
                onClick = onNext,
                enabled = !selectedGmail.isNullOrBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("step1_continue_button")
            ) {
                Text(
                    text = if (!selectedGmail.isNullOrBlank()) "Continue with $selectedGmail" else "Select an Email to Continue",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun AuthJsonStep(
    selectedGmail: String?,
    desktopOAuthConfig: DesktopOAuthConfig,
    isAuthenticating: Boolean,
    showAdvancedOptions: Boolean,
    clientId: String,
    quotaProject: String,
    appPackageName: String,
    appSigningSha1: String,
    onChangeEmail: () -> Unit,
    onGetAuthJsonUrl: () -> Unit,
    onPickJsonFile: () -> Unit,
    onReuseSavedDesktopClient: () -> Unit,
    onToggleAdvanced: () -> Unit,
    onOpenRefreshDialog: () -> Unit,
    onOpenTokenDialog: () -> Unit,
    onOpenPlayground: () -> Unit,
    onClientIdChange: (String) -> Unit,
    onQuotaProjectChange: (String) -> Unit,
    onSaveOAuthConfig: (String, String) -> Unit,
    onSaveAndSignInOAuth: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
    onBack: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Selected account pill
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.AccountCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = selectedGmail.orEmpty().ifBlank { "No email selected" },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                TextButton(onClick = onChangeEmail) {
                    Text("Change")
                }
            }
        }

        // Option 1: Get Auth .json file (Google Cloud direct launch)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("option_get_auth_json_card")
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Option 1 • Get Auth .json File",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Open Google Cloud Console to download a Desktop app OAuth JSON.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = "In Google Cloud: Credentials → Create Credentials → OAuth client ID → Desktop app → Download JSON.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = onGetAuthJsonUrl,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_google_cloud_json_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Open Google Cloud Console")
                }
            }
        }

        // Option 2: Pick .json file (SAF)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("option_pick_json_saf_card")
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Option 2 • Pick .json File",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Select your downloaded client_secret_*.json, refresh token JSON, or ADC file via Android file picker.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Button(
                    onClick = onPickJsonFile,
                    enabled = !isAuthenticating,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("import_oauth_json_file_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Pick .json File (SAF)")
                }

                if (desktopOAuthConfig.clientId.isNotBlank()) {
                    FilledTonalButton(
                        onClick = onReuseSavedDesktopClient,
                        enabled = !isAuthenticating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reuse_saved_desktop_client_button")
                    ) {
                        Icon(Icons.Default.Autorenew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Reuse Saved OAuth Client & Sign In",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Compact expandable advanced options so existing flows remain accessible
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onToggleAdvanced),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Other / Advanced Auth Options",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Icon(
                        imageVector = if (showAdvancedOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle advanced options"
                    )
                }

                AnimatedVisibility(visible = showAdvancedOptions) {
                    Column(
                        modifier = Modifier.padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenRefreshDialog,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("open_refresh_token_dialog_button")
                            ) {
                                Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Paste JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onOpenTokenDialog,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("paste_oauth_token_button")
                            ) {
                                Text("Bearer Token", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        OutlinedButton(
                            onClick = onOpenPlayground,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("optional_oauth_playground_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("OAuth Playground")
                        }

                        OutlinedTextField(
                            value = clientId,
                            onValueChange = onClientIdChange,
                            label = { Text("Android OAuth Client ID (optional)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("oauth_client_id_input")
                        )
                        OutlinedTextField(
                            value = quotaProject,
                            onValueChange = onQuotaProjectChange,
                            label = { Text("GCP Quota Project ID (optional)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("gcp_quota_project_input")
                        )
                        CopyableConfigRow("Package Name", appPackageName) { onCopy("Package Name", appPackageName) }
                        CopyableConfigRow("APK SHA-1", appSigningSha1) { onCopy("APK SHA-1", appSigningSha1) }
                        CopyableConfigRow("Redirect URI", AuthRepository.REDIRECT_URI) { onCopy("Redirect URI", AuthRepository.REDIRECT_URI) }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                        ) {
                            OutlinedButton(
                                onClick = { onSaveOAuthConfig(clientId, quotaProject) },
                                modifier = Modifier.testTag("save_oauth_config_button")
                            ) {
                                Text("Save")
                            }
                            Button(
                                onClick = { onSaveAndSignInOAuth(clientId, quotaProject) },
                                enabled = clientId.isNotBlank() && !isAuthenticating,
                                modifier = Modifier.testTag("save_and_sign_in_oauth_button")
                            ) {
                                Text("Sign In")
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start
        ) {
            TextButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Back to Account")
            }
        }
    }
}

@Composable
private fun ConnectAndSaveStep(
    selectedGmail: String?,
    lastSavedAccountEmail: String?,
    accountStatus: AccountStatus,
    sessions: List<ColabSessionSummary>,
    isAuthenticating: Boolean,
    isAddingAccount: Boolean,
    authSetupError: String?,
    desktopOAuthConfig: DesktopOAuthConfig,
    onCancelAuth: () -> Unit,
    onRetry: () -> Unit,
    onBackToJsonStep: () -> Unit,
    onPickJsonFile: () -> Unit,
    onSwitchSession: (String) -> Unit,
    onRefreshSubscription: () -> Unit,
    onSignOut: () -> Unit,
    onAddAnotherAccount: () -> Unit,
    onContinueToWorkspace: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when {
            isAuthenticating -> {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.size(40.dp))
                        Text(
                            text = "Connecting & Saving Account…",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Complete sign-in in the browser for ${selectedGmail ?: "your Google account"}. Credentials will be encrypted and saved automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onCancelAuth,
                            modifier = Modifier.testTag("cancel_auth_button")
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }

            !authSetupError.isNullOrBlank() -> {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_setup_required_card")
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Could Not Connect Account",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = authSetupError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onBackToJsonStep,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Back")
                            }
                            if (desktopOAuthConfig.clientId.isNotBlank()) {
                                Button(
                                    onClick = onRetry,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Retry")
                                }
                            } else {
                                Button(
                                    onClick = onPickJsonFile,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Pick .json")
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                val savedLabel = lastSavedAccountEmail?.takeIf { it.isNotBlank() }
                    ?: accountStatus.email?.takeIf { it.isNotBlank() }
                    ?: "Google Account"
                // Saved / Ready state
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.5.dp, StatusGreen.copy(alpha = 0.8f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = null,
                                tint = StatusGreen,
                                modifier = Modifier.size(30.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (!lastSavedAccountEmail.isNullOrBlank()) "Account Connected & Saved" else "Active Account",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = StatusGreen
                                )
                                Text(
                                    text = savedLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = accountStatus.subscriptionTier.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Text(
                            text = if (accountStatus.hasRefreshToken) {
                                "Auto-refresh enabled. You can now add more Google accounts or head straight to the Colab workspace."
                            } else {
                                "Session saved. Switch anytime using the account capsule in the Colab workspace."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onRefreshSubscription,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("verify_subscription_button")
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Verify Tier")
                            }
                            OutlinedButton(
                                onClick = onSignOut,
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sign_out_button")
                            ) {
                                Text("Remove")
                            }
                        }
                    }
                }

                // Saved accounts quick switcher
                if (sessions.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Saved Accounts (${sessions.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            sessions.forEach { session ->
                                val title = session.email?.takeIf { it.isNotBlank() } ?: "Google Account"
                                val vmLabel = when (val rt = session.runtimeState) {
                                    is RuntimeSessionState.Connected -> rt.runtime.label
                                    is RuntimeSessionState.Provisioning -> "Connecting..."
                                    is RuntimeSessionState.Error -> "Error"
                                    RuntimeSessionState.Disconnected -> "No active VM"
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (session.isActive) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                    contentColor = if (session.isActive) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (session.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSwitchSession(session.sessionId) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (session.isActive) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.surfaceContainerHigh
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = title.firstOrNull()?.uppercase() ?: "G",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = if (session.isActive) MaterialTheme.colorScheme.onPrimary
                                                else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "$vmLabel • ${session.subscriptionTier.label}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (session.runtimeState is RuntimeSessionState.Connected) StatusGreen
                                                else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (session.isActive) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = "Active",
                                                tint = StatusGreen,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Actions: Add Another Account & Go to Workspace
                FilledTonalButton(
                    onClick = onAddAnotherAccount,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("add_another_account_button")
                ) {
                    Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add Another Google Account")
                }

                Button(
                    onClick = onContinueToWorkspace,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("enter_workspace_button")
                ) {
                    Text(
                        text = if (isAddingAccount || sessions.size > 1) "Go to Colab Cells" else "Open Colab Workspace",
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun CopyableConfigRow(
    label: String,
    value: String,
    onCopy: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = JetBrainsMonoFontFamily,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy $label")
            }
        }
    }
}
