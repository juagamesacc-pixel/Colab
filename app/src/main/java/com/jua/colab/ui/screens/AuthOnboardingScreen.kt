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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jua.colab.R
import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.auth.DesktopOAuthConfig
import com.jua.colab.domain.model.AccountStatus
import com.jua.colab.ui.theme.JetBrainsMonoFontFamily
import com.jua.colab.ui.theme.StatusGreen

@Composable
fun AuthOnboardingScreen(
    accountStatus: AccountStatus,
    knownGmails: List<String>,
    selectedGmail: String?,
    isAuthenticating: Boolean,
    authSetupError: String?,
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
    onContinueToWorkspace: () -> Unit
) {
    val context = LocalContext.current
    var clientId by remember(initialClientId) { mutableStateOf(initialClientId) }
    var quotaProject by remember(initialQuotaProject) { mutableStateOf(initialQuotaProject) }
    var desktopClientId by remember(desktopOAuthConfig.clientId) { mutableStateOf(desktopOAuthConfig.clientId) }
    var desktopClientSecret by remember { mutableStateOf("") }
    var showDesktopSecret by remember { mutableStateOf(false) }
    var showPersistentSection by remember {
        mutableStateOf(!accountStatus.hasRefreshToken || desktopOAuthConfig.clientId.isNotBlank())
    }
    var showOptionalSection by remember { mutableStateOf(false) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var showRefreshTokenDialog by remember { mutableStateOf(false) }
    var showAddGmailDialog by remember { mutableStateOf(false) }

    val jsonFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            onImportOAuthJsonUri(it, selectedGmail) { loadedId, _ ->
                if (loadedId.isNotBlank()) desktopClientId = loadedId
            }
        }
    }

    LaunchedEffect(authSetupError) {
        if (!authSetupError.isNullOrBlank()) {
            showPersistentSection = true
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

    if (accountStatus.isSignedIn) {
        BackHandler { onContinueToWorkspace() }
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Hero Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(RoundedCornerShape(20.dp))
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_auth_hero),
                    contentDescription = "Colab MCP workspace hero banner",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.92f),
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
                                    Color.Transparent
                                )
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(18.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = "ONE CHANNEL • MCP + COLAB",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Colab MCP",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Select your Gmail account to sign in and control Colab runtimes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Primary Direct Gmail Selection & Login Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    when {
                        accountStatus.needsReauth -> MaterialTheme.colorScheme.error
                        accountStatus.isSignedIn -> StatusGreen
                        else -> MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = when {
                                    accountStatus.needsReauth -> Icons.Default.WarningAmber
                                    accountStatus.isSignedIn -> Icons.Default.VerifiedUser
                                    else -> Icons.Default.AccountCircle
                                },
                                contentDescription = null,
                                tint = when {
                                    accountStatus.needsReauth -> MaterialTheme.colorScheme.error
                                    accountStatus.isSignedIn -> StatusGreen
                                    else -> MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (accountStatus.isSignedIn) {
                                        accountStatus.email ?: "Signed in with Google"
                                    } else {
                                        "Select Gmail & Sign In"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (accountStatus.isSignedIn) {
                                        if (accountStatus.needsReauth) {
                                            "Session expired — refresh credentials without stopping your VM"
                                        } else if (accountStatus.hasRefreshToken) {
                                            val who = accountStatus.displayName ?: "Persistent session"
                                            "$who • Auto-refreshes like colab-cli"
                                        } else {
                                            val mode = accountStatus.authMode.ifBlank { "Temporary session" }
                                            "$mode • Short-lived (use Persistent OAuth below)"
                                        }
                                    } else {
                                        "Choose a Google account on this device or add your Gmail"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = when {
                                        accountStatus.needsReauth -> MaterialTheme.colorScheme.error
                                        accountStatus.isSignedIn && accountStatus.hasRefreshToken -> StatusGreen
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }

                        if (accountStatus.isSignedIn) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = accountStatus.subscriptionTier.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    if (!accountStatus.isSignedIn) {
                        // Gmail account list selector
                        if (knownGmails.isNotEmpty()) {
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
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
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
                                                    .size(32.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = gmail.firstOrNull()?.uppercase() ?: "G",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                text = gmail,
                                                style = MaterialTheme.typography.bodyLarge,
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
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "No Gmail selected yet. Pick one from your device or add your Gmail address.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        // Device Gmail picker + Add Gmail row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onPickDeviceGmail,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pick_device_gmail_button")
                            ) {
                                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Device Gmail")
                            }
                            OutlinedButton(
                                onClick = { showAddGmailDialog = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("add_gmail_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Enter Gmail")
                            }
                        }

                        // Direct Login CTA
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    if (desktopOAuthConfig.clientId.isNotBlank()) {
                                        onSignInDesktopLoopback(desktopOAuthConfig.clientId, desktopClientSecret.takeIf { it.isNotBlank() })
                                    } else if (selectedGmail.isNullOrBlank()) {
                                        onPickDeviceGmail()
                                    } else {
                                        onLoginWithSelectedGmail()
                                    }
                                },
                                enabled = !isAuthenticating,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .testTag("google_sign_in_button")
                            ) {
                                if (isAuthenticating) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text("Signing in...")
                                } else {
                                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = when {
                                            desktopOAuthConfig.clientId.isNotBlank() && !selectedGmail.isNullOrBlank() ->
                                                "Persistent Login ($selectedGmail)"
                                            desktopOAuthConfig.clientId.isNotBlank() ->
                                                "Persistent Browser Login"
                                            !selectedGmail.isNullOrBlank() ->
                                                "Login with $selectedGmail"
                                            else ->
                                                "Select Gmail & Login"
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (isAuthenticating) {
                                OutlinedButton(
                                    onClick = onCancelAuth,
                                    modifier = Modifier
                                        .height(52.dp)
                                        .testTag("cancel_auth_button")
                                ) {
                                    Text("Cancel")
                                }
                            }
                        }
                    } else {
                        if (accountStatus.needsReauth) {
                            Button(
                                onClick = {
                                    if (desktopOAuthConfig.clientId.isNotBlank() || !selectedGmail.isNullOrBlank()) {
                                        onLoginWithSelectedGmail()
                                    } else {
                                        onPickDeviceGmail()
                                    }
                                },
                                enabled = !isAuthenticating,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("refresh_credentials_button")
                            ) {
                                if (isAuthenticating) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text("Refreshing token...")
                                } else {
                                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Refresh Credentials (Keep VM)")
                                }
                            }
                        } else {
                            FilledTonalButton(
                                onClick = {
                                    if (accountStatus.hasRefreshToken || desktopOAuthConfig.clientId.isNotBlank() || !selectedGmail.isNullOrBlank()) {
                                        onLoginWithSelectedGmail()
                                    } else {
                                        onPickDeviceGmail()
                                    }
                                },
                                enabled = !isAuthenticating,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("refresh_credentials_button")
                            ) {
                                Icon(
                                    imageVector = if (accountStatus.hasRefreshToken) Icons.Default.Autorenew else Icons.Default.Lock,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(if (accountStatus.hasRefreshToken) "Test Auto-Refresh Now" else "Refresh Google Token")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                                Text("Switch / Sign Out")
                            }
                        }
                    }
                }
            }

            // Actionable guidance when Google Play Services returns UNREGISTERED_ON_API_CONSOLE
            AnimatedVisibility(visible = !authSetupError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_setup_required_card")
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Google Console Registration Needed",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = onDismissAuthSetupError
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss sign-in notice",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Text(
                            text = authSetupError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Text(
                            text = "Use Persistent OAuth (colab-cli style) below: import a Google Desktop OAuth JSON / refresh token, or grab a short-lived token in your browser.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { openBrowserUrl(AuthRepository.OAUTH_PLAYGROUND_URL) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("open_oauth_playground_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Get Token", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FilledTonalButton(
                                onClick = { showRefreshTokenDialog = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("quick_import_refresh_token_button")
                            ) {
                                Icon(Icons.Default.Autorenew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Import Refresh", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            // Persistent OAuth (colab-cli style: Desktop Loopback + Refresh Token)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (accountStatus.hasRefreshToken) StatusGreen.copy(alpha = 0.7f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("persistent_auth_card")
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showPersistentSection = !showPersistentSection },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Autorenew,
                                contentDescription = null,
                                tint = if (accountStatus.hasRefreshToken) StatusGreen else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Persistent OAuth (colab-cli Style)",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (accountStatus.hasRefreshToken) {
                                        "Auto-refresh active — survives 1h token expiry & restarts"
                                    } else {
                                        "Desktop browser loopback or refresh-token JSON (no Play Services or SHA-1)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (accountStatus.hasRefreshToken) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = { showPersistentSection = !showPersistentSection }) {
                            Icon(
                                imageVector = if (showPersistentSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Toggle persistent OAuth settings"
                            )
                        }
                    }

                    AnimatedVisibility(visible = showPersistentSection) {
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Sign in once using a Google Cloud 'Desktop app' OAuth client (client_secret_*.json) or import your refresh token / gcloud ADC JSON. Tokens are encrypted on-device and auto-refresh silently.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        jsonFilePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                    },
                                    enabled = !isAuthenticating,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("import_oauth_json_file_button")
                                ) {
                                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { showRefreshTokenDialog = true },
                                    enabled = !isAuthenticating,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("open_refresh_token_dialog_button")
                                ) {
                                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Refresh Token", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            OutlinedTextField(
                                value = desktopClientId,
                                onValueChange = { desktopClientId = it },
                                label = { Text("Desktop OAuth Client ID") },
                                placeholder = { Text("1234567890-abc.apps.googleusercontent.com") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("desktop_client_id_input")
                            )

                            OutlinedTextField(
                                value = desktopClientSecret,
                                onValueChange = { desktopClientSecret = it },
                                label = {
                                    Text(
                                        if (desktopOAuthConfig.hasClientSecret && desktopClientSecret.isBlank()) {
                                            "Desktop Client Secret (saved securely)"
                                        } else {
                                            "Desktop Client Secret"
                                        }
                                    )
                                },
                                placeholder = {
                                    Text(
                                        if (desktopOAuthConfig.hasClientSecret) "Leave blank to keep saved secret" else "GOCSPX-..."
                                    )
                                },
                                singleLine = true,
                                visualTransformation = if (showDesktopSecret) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showDesktopSecret = !showDesktopSecret }) {
                                        Icon(
                                            imageVector = if (showDesktopSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showDesktopSecret) "Hide client secret" else "Show client secret"
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("desktop_client_secret_input")
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                            ) {
                                TextButton(
                                    onClick = { openBrowserUrl("https://console.cloud.google.com/apis/credentials") }
                                ) {
                                    Text("Create Desktop ID")
                                }
                                OutlinedButton(
                                    onClick = {
                                        onSaveDesktopOAuthConfig(
                                            desktopClientId,
                                            desktopClientSecret.takeIf { it.isNotBlank() },
                                            quotaProject
                                        )
                                    },
                                    enabled = desktopClientId.isNotBlank(),
                                    modifier = Modifier.testTag("save_desktop_oauth_button")
                                ) {
                                    Text("Save")
                                }
                                Button(
                                    onClick = {
                                        onSignInDesktopLoopback(
                                            desktopClientId,
                                            desktopClientSecret.takeIf { it.isNotBlank() }
                                        )
                                    },
                                    enabled = desktopClientId.isNotBlank() && !isAuthenticating,
                                    modifier = Modifier.testTag("desktop_loopback_sign_in_button")
                                ) {
                                    Text("Browser Sign-In")
                                }
                            }
                        }
                    }
                }
            }

            // Optional: Android OAuth & Manual Bearer Token
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showOptionalSection = !showOptionalSection },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Optional: Auth Token & OAuth Config",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Token-based login, Android OAuth Client ID, or APK SHA-1",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { showOptionalSection = !showOptionalSection }) {
                            Icon(
                                imageVector = if (showOptionalSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Toggle optional auth settings"
                            )
                        }
                    }

                    AnimatedVisibility(visible = showOptionalSection) {
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { showTokenDialog = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("paste_oauth_token_button")
                                ) {
                                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Paste Token", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { openBrowserUrl(AuthRepository.OAUTH_PLAYGROUND_URL) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("optional_oauth_playground_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("OAuth Playground", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            OutlinedTextField(
                                value = clientId,
                                onValueChange = { clientId = it },
                                label = { Text("Android OAuth Client ID (browser PKCE fallback)") },
                                placeholder = { Text("1234567890-abc.apps.googleusercontent.com") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("oauth_client_id_input")
                            )
                            OutlinedTextField(
                                value = quotaProject,
                                onValueChange = { quotaProject = it },
                                label = { Text("GCP Quota Project ID (optional)") },
                                placeholder = { Text("my-colab-gcp-project") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gcp_quota_project_input")
                            )

                            CopyableConfigRow(
                                label = "Android Package Name",
                                value = appPackageName,
                                onCopy = { copyToClipboard("Package Name", appPackageName) }
                            )

                            CopyableConfigRow(
                                label = "APK Signing SHA-1",
                                value = appSigningSha1,
                                onCopy = { copyToClipboard("APK SHA-1", appSigningSha1) }
                            )

                            CopyableConfigRow(
                                label = "AppAuth Redirect URI",
                                value = AuthRepository.REDIRECT_URI,
                                onCopy = { copyToClipboard("Redirect URI", AuthRepository.REDIRECT_URI) }
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                            ) {
                                TextButton(
                                    onClick = { openBrowserUrl("https://console.cloud.google.com/apis/credentials") }
                                ) {
                                    Text("GCP Console")
                                }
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
                                    Text("Save & Sign In")
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onContinueToWorkspace,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("enter_workspace_button")
            ) {
                Text(
                    text = if (accountStatus.isSignedIn) "Open Notebook Workspace" else "Continue to Workspace (Local / MCP)",
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showAddGmailDialog) {
        var gmailInput by remember { mutableStateOf(selectedGmail.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showAddGmailDialog = false },
            title = { Text("Enter Gmail Address") },
            text = {
                OutlinedTextField(
                    value = gmailInput,
                    onValueChange = { gmailInput = it },
                    label = { Text("Gmail / Google Workspace email") },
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
                        onSelectGmail(gmailInput)
                        showAddGmailDialog = false
                    },
                    enabled = gmailInput.contains("@"),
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
                        text = "Paste a 1-hour OAuth Bearer token scoped to colaboratory. For persistent auto-refresh, use Persistent OAuth above.",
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
                        label = { Text("Gmail (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onApplyManualToken(tokenInput, emailInput.ifBlank { null })
                        showTokenDialog = false
                    },
                    enabled = tokenInput.isNotBlank(),
                    modifier = Modifier.testTag("confirm_manual_token_button")
                ) {
                    Text("Connect")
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
            title = { Text("Import Refresh Token / JSON") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Paste JSON from colab-cli, gcloud ADC, or Google Cloud Console, OR enter a refresh_token + Client ID/Secret from OAuth Playground.",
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
                                onImportOAuthJsonText(jsonInput, emailInput.ifBlank { null }) { loadedId, _ ->
                                    if (loadedId.isNotBlank()) {
                                        desktopClientId = loadedId
                                        cidInput = loadedId
                                    }
                                }
                                showRefreshTokenDialog = false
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
                        label = { Text("Gmail (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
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
private fun CopyableConfigRow(
    label: String,
    value: String,
    onCopy: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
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
