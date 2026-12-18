package com.jua.colab.data.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.jua.colab.domain.model.AccountStatus
import com.jua.colab.domain.model.SubscriptionTier
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest as AppAuthRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

sealed interface PlayServicesAuthOutcome {
    data class Authorized(val email: String?) : PlayServicesAuthOutcome
    data class NeedsResolution(val pendingIntent: PendingIntent) : PlayServicesAuthOutcome
    data class Failed(val error: Throwable) : PlayServicesAuthOutcome
}

data class DriveTokenInfo(
    val accessToken: String,
    val expiresAtMs: Long,
    val hasDriveScope: Boolean
)

data class DesktopOAuthConfig(
    val clientId: String = "",
    val hasClientSecret: Boolean = false
)

data class ParsedOAuthJson(
    val clientId: String = "",
    val clientSecret: String = "",
    val refreshToken: String = "",
    val accessToken: String = "",
    val tokenUri: String = AuthRepository.DEFAULT_TOKEN_URI,
    val quotaProject: String = ""
)

private sealed interface TokenRefreshResult {
    data class Success(
        val accessToken: String,
        val expiresAtMs: Long,
        val rotatedRefreshToken: String?
    ) : TokenRefreshResult

    data class PermanentError(val message: String) : TokenRefreshResult
    data class TransientError(val message: String) : TokenRefreshResult
}

class AuthRepository(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "colab_mcp_encrypted_auth"
        private const val KEY_AUTH_STATE = "appauth_state_json"
        private const val KEY_MANUAL_TOKEN = "manual_access_token"
        private const val KEY_MANUAL_TOKEN_EXPIRY = "manual_token_expiry_ms"
        private const val KEY_GMS_TOKEN = "gms_access_token"
        private const val KEY_GMS_TOKEN_EXPIRY = "gms_token_expiry_ms"
        private const val KEY_PERSISTENT_REFRESH_TOKEN = "persistent_refresh_token"
        private const val KEY_PERSISTENT_ACCESS_TOKEN = "persistent_access_token"
        private const val KEY_PERSISTENT_TOKEN_EXPIRY = "persistent_token_expiry_ms"
        private const val KEY_PERSISTENT_CLIENT_ID = "persistent_client_id"
        private const val KEY_PERSISTENT_CLIENT_SECRET = "persistent_client_secret"
        private const val KEY_PERSISTENT_TOKEN_URI = "persistent_token_uri"
        private const val KEY_DESKTOP_CLIENT_ID = "desktop_oauth_client_id"
        private const val KEY_DESKTOP_CLIENT_SECRET = "desktop_oauth_client_secret"
        private const val KEY_DESKTOP_TOKEN_URI = "desktop_oauth_token_uri"
        private const val KEY_USER_EMAIL = "user_email"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_SUB_TIER = "subscription_tier"
        private const val KEY_SAVED_GMAILS = "saved_gmails_json"
        private const val TOKEN_REFRESH_BUFFER_MS = 5 * 60_000L
        private const val LOOPBACK_TIMEOUT_MS = 180_000

        const val DEFAULT_TOKEN_URI = "https://oauth2.googleapis.com/token"
        private val ALLOWED_TOKEN_HOSTS = setOf("oauth2.googleapis.com", "accounts.google.com")
        private val AUTH_ENDPOINT = Uri.parse("https://accounts.google.com/o/oauth2/v2/auth")
        private val TOKEN_ENDPOINT = Uri.parse(DEFAULT_TOKEN_URI)
        const val REDIRECT_URI = "com.jua.colab:/oauth2redirect"
        const val LOOPBACK_RETURN_URI = "colabmcp://auth-complete"

        val SCOPES = listOf(
            "https://www.googleapis.com/auth/colaboratory",
            "https://www.googleapis.com/auth/drive",
            "https://www.googleapis.com/auth/drive.readonly",
            "https://www.googleapis.com/auth/drive.file",
            "openid",
            "email",
            "profile"
        )

        val OAUTH_PLAYGROUND_URL: String =
            "https://developers.google.com/oauthplayground/#step1&scopes=" +
                Uri.encode(SCOPES.joinToString(" "))
    }

    private val encryptedPrefs: SharedPreferences by lazy {
        createResilientEncryptedPrefs()
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val tokenRefreshMutex = Mutex()
    @Volatile
    private var needsReauthFlag: Boolean = false
    @Volatile
    private var activeLoopbackSocket: ServerSocket? = null
    private var authService: AuthorizationService? = null
    private var authState: AuthState = loadAuthState()

    private val _accountStatus = MutableStateFlow(buildAccountStatus())
    val accountStatus: StateFlow<AccountStatus> = _accountStatus.asStateFlow()

    private val _knownGmails = MutableStateFlow(loadKnownGmails())
    val knownGmails: StateFlow<List<String>> = _knownGmails.asStateFlow()

    private val _desktopOAuthConfig = MutableStateFlow(loadDesktopOAuthConfig())
    val desktopOAuthConfig: StateFlow<DesktopOAuthConfig> = _desktopOAuthConfig.asStateFlow()

    private fun createResilientEncryptedPrefs(): SharedPreferences {
        fun openEncrypted(): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        return try {
            openEncrypted()
        } catch (_: Throwable) {
            runCatching { context.deleteSharedPreferences(PREFS_NAME) }
            try {
                openEncrypted()
            } catch (_: Throwable) {
                context.getSharedPreferences("${PREFS_NAME}_fallback", Context.MODE_PRIVATE)
            }
        }
    }

    private fun getOrCreateAuthService(): AuthorizationService {
        return authService ?: AuthorizationService(context).also { authService = it }
    }

    private fun loadAuthState(): AuthState {
        return runCatching {
            val raw = encryptedPrefs.getString(KEY_AUTH_STATE, null)
            if (!raw.isNullOrBlank()) AuthState.jsonDeserialize(raw) else AuthState()
        }.getOrElse { AuthState() }
    }

    private fun persistAuthState() {
        runCatching {
            encryptedPrefs.edit()
                .putString(KEY_AUTH_STATE, authState.jsonSerializeString())
                .apply()
        }
        _accountStatus.value = buildAccountStatus()
    }

    private fun loadDesktopOAuthConfig(): DesktopOAuthConfig {
        return runCatching {
            DesktopOAuthConfig(
                clientId = encryptedPrefs.getString(KEY_DESKTOP_CLIENT_ID, null).orEmpty(),
                hasClientSecret = !encryptedPrefs.getString(KEY_DESKTOP_CLIENT_SECRET, null).isNullOrBlank()
            )
        }.getOrDefault(DesktopOAuthConfig())
    }

    private fun buildAccountStatus(): AccountStatus {
        return runCatching {
            val persistentRefresh = encryptedPrefs.getString(KEY_PERSISTENT_REFRESH_TOKEN, null)
            val persistentExpiry = encryptedPrefs.getLong(KEY_PERSISTENT_TOKEN_EXPIRY, 0L).takeIf { it > 0L }
            val manualToken = encryptedPrefs.getString(KEY_MANUAL_TOKEN, null)
            val gmsToken = encryptedPrefs.getString(KEY_GMS_TOKEN, null)
            val hasPersistent = !persistentRefresh.isNullOrBlank()
            val hasAppAuthRefresh = authState.isAuthorized && !authState.refreshToken.isNullOrBlank()
            val authorized = hasPersistent || authState.isAuthorized || !gmsToken.isNullOrBlank() || !manualToken.isNullOrBlank()
            val hasRefreshToken = hasPersistent || hasAppAuthRefresh
            val email = encryptedPrefs.getString(KEY_USER_EMAIL, null)
            val name = encryptedPrefs.getString(KEY_USER_NAME, null)
            val tierName = encryptedPrefs.getString(KEY_SUB_TIER, SubscriptionTier.UNKNOWN.name)
            val tier = runCatching { SubscriptionTier.valueOf(tierName ?: SubscriptionTier.UNKNOWN.name) }
                .getOrDefault(SubscriptionTier.UNKNOWN)
            val gmsExpiry = encryptedPrefs.getLong(KEY_GMS_TOKEN_EXPIRY, 0L).takeIf { it > 0L }
            val manualExpiry = encryptedPrefs.getLong(KEY_MANUAL_TOKEN_EXPIRY, 0L).takeIf { it > 0L }
            val expiresAt = when {
                hasPersistent -> persistentExpiry
                !manualToken.isNullOrBlank() -> manualExpiry
                !gmsToken.isNullOrBlank() -> gmsExpiry
                else -> authState.accessTokenExpirationTime
            }
            val authMode = when {
                hasPersistent -> "Persistent OAuth (auto-refresh)"
                hasAppAuthRefresh -> "AppAuth OAuth (auto-refresh)"
                authState.isAuthorized -> "AppAuth OAuth (session)"
                !gmsToken.isNullOrBlank() -> "Google Play Services"
                !manualToken.isNullOrBlank() -> "Temporary Bearer Token"
                else -> ""
            }

            AccountStatus(
                isSignedIn = authorized,
                email = email,
                displayName = name,
                subscriptionTier = tier,
                tokenExpiresAtMs = expiresAt,
                needsReauth = authorized && needsReauthFlag,
                hasRefreshToken = hasRefreshToken,
                authMode = authMode
            )
        }.getOrElse { AccountStatus() }
    }

    // --- Gmail Account Discovery & Selection ---

    fun refreshKnownGmails(): List<String> {
        val discovered = runCatching {
            AccountManager.get(context).getAccountsByType("com.google").map { it.name }
        }.getOrDefault(emptyList())

        val stored = loadStoredGmails()
        val merged = (discovered + stored)
            .map { it.trim() }
            .filter { it.contains("@") }
            .distinctBy { it.lowercase() }

        saveStoredGmails(merged)
        _knownGmails.value = merged
        return merged
    }

    fun rememberGmail(email: String) {
        val clean = email.trim()
        if (!clean.contains("@")) return
        val updated = (listOf(clean) + loadStoredGmails())
            .distinctBy { it.lowercase() }
        saveStoredGmails(updated)
        _knownGmails.value = updated
    }

    fun buildChooseGmailAccountIntent(preselectedEmail: String? = null): Intent {
        val preselected = preselectedEmail?.takeIf { it.contains("@") }?.let { Account(it, "com.google") }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            AccountManager.newChooseAccountIntent(
                preselected,
                null,
                arrayOf("com.google"),
                null,
                null,
                null,
                null
            )
        } else {
            @Suppress("DEPRECATION")
            AccountManager.newChooseAccountIntent(
                preselected,
                null,
                arrayOf("com.google"),
                false,
                null,
                null,
                null,
                null
            )
        }
    }

    // --- Primary Direct Login: Google Identity Services AuthorizationClient ---

    suspend fun authorizeWithPlayServices(
        activity: Activity,
        selectedGmail: String?
    ): PlayServicesAuthOutcome {
        val availability = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity)
        }.getOrDefault(ConnectionResult.SERVICE_MISSING)

        if (availability != ConnectionResult.SUCCESS) {
            return PlayServicesAuthOutcome.Failed(
                IllegalStateException("Google Play Services unavailable (code $availability). Configure an OAuth Client ID or use optional access token.")
            )
        }

        // If re-authenticating or previous token was marked expired, evict GMS cache first
        val existingGms = runCatching { encryptedPrefs.getString(KEY_GMS_TOKEN, null) }.getOrNull()
        val existingExpiry = runCatching { encryptedPrefs.getLong(KEY_GMS_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
        if (!existingGms.isNullOrBlank() && (needsReauthFlag || System.currentTimeMillis() >= existingExpiry - TOKEN_REFRESH_BUFFER_MS)) {
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, existingGms) }
            }
        }

        val outcome = suspendCancellableCoroutine { cont ->
            try {
                val builder = AuthorizationRequest.builder()
                    .setRequestedScopes(SCOPES.map { Scope(it) })
                if (!selectedGmail.isNullOrBlank() && selectedGmail.contains("@")) {
                    builder.setAccount(Account(selectedGmail.trim(), "com.google"))
                }

                Identity.getAuthorizationClient(activity)
                    .authorize(builder.build())
                    .addOnSuccessListener { result ->
                        if (result.hasResolution()) {
                            val pi = result.pendingIntent
                            if (pi != null) {
                                if (cont.isActive) cont.resume(PlayServicesAuthOutcome.NeedsResolution(pi))
                            } else {
                                if (cont.isActive) {
                                    cont.resume(PlayServicesAuthOutcome.Failed(IllegalStateException("Missing resolution PendingIntent")))
                                }
                            }
                        } else {
                            val token = result.accessToken
                            if (!token.isNullOrBlank()) {
                                if (cont.isActive) cont.resume(PlayServicesAuthOutcome.Authorized(token))
                            } else {
                                if (cont.isActive) {
                                    cont.resume(PlayServicesAuthOutcome.Failed(IllegalStateException("Empty access token returned")))
                                }
                            }
                        }
                    }
                    .addOnFailureListener { ex ->
                        if (cont.isActive) cont.resume(PlayServicesAuthOutcome.Failed(ex))
                    }
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(PlayServicesAuthOutcome.Failed(t))
            }
        }

        return if (outcome is PlayServicesAuthOutcome.Authorized) {
            val token = outcome.email ?: ""
            val resolvedExpiry = resolveTokenExpiryMs(token)
            saveGmsToken(token, selectedGmail, resolvedExpiry)
            PlayServicesAuthOutcome.Authorized(selectedGmail)
        } else {
            outcome
        }
    }

    suspend fun handleAuthorizationClientResult(
        data: Intent?,
        selectedGmail: String?
    ): Result<String?> = withContext(Dispatchers.IO) {
        if (data == null) return@withContext Result.failure(IllegalArgumentException("Sign-in cancelled"))
        runCatching {
            val authResult = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = authResult.accessToken
                ?: throw IllegalStateException("Google did not return an OAuth access token")
            val resolvedExpiry = resolveTokenExpiryMs(token)
            saveGmsToken(token, selectedGmail, resolvedExpiry)
            fetchAndStoreUserInfo(token, selectedGmail)
            encryptedPrefs.getString(KEY_USER_EMAIL, selectedGmail)
        }
    }

    suspend fun enrichProfileIfAuthorized(selectedGmail: String?) {
        val persistentAccess = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_ACCESS_TOKEN, null) }.getOrNull()
        val manualToken = runCatching { encryptedPrefs.getString(KEY_MANUAL_TOKEN, null) }.getOrNull()
        val gmsToken = runCatching { encryptedPrefs.getString(KEY_GMS_TOKEN, null) }.getOrNull()
        val token = persistentAccess ?: manualToken ?: gmsToken ?: authState.accessToken
        if (!token.isNullOrBlank()) {
            fetchAndStoreUserInfo(token, selectedGmail)
        }
    }

    fun isUnregisteredOnApiConsole(error: Throwable?): Boolean {
        if (error == null) return false
        val msg = error.message.orEmpty()
        if (msg.contains("UNREGISTERED_ON_API_CONSOLE", ignoreCase = true)) return true
        return error is ApiException && msg.contains("UNREGISTERED", ignoreCase = true)
    }

    fun getAppSigningSha1(): String {
        return runCatching {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo
                if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val certBytes = signatures?.firstOrNull()?.toByteArray() ?: return@runCatching "Unavailable"
            val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrDefault("Unavailable")
    }

    private fun saveGmsToken(
        token: String,
        emailHint: String?,
        resolvedExpiryMs: Long? = null
    ) {
        val previousToken = runCatching { encryptedPrefs.getString(KEY_GMS_TOKEN, null) }.getOrNull()
        val previousExpiry = runCatching { encryptedPrefs.getLong(KEY_GMS_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
        val expiryMs = when {
            resolvedExpiryMs != null && resolvedExpiryMs > 0L -> resolvedExpiryMs
            token == previousToken && previousExpiry > 0L -> previousExpiry
            else -> System.currentTimeMillis() + 55 * 60_000L
        }
        needsReauthFlag = false
        encryptedPrefs.edit()
            .putString(KEY_GMS_TOKEN, token)
            .putLong(KEY_GMS_TOKEN_EXPIRY, expiryMs)
            .remove(KEY_MANUAL_TOKEN)
            .remove(KEY_MANUAL_TOKEN_EXPIRY)
            .apply {
                if (!emailHint.isNullOrBlank()) {
                    putString(KEY_USER_EMAIL, emailHint.trim())
                }
            }
            .apply()
        if (!emailHint.isNullOrBlank()) rememberGmail(emailHint)
        _accountStatus.value = buildAccountStatus()
    }

    private suspend fun resolveTokenExpiryMs(accessToken: String): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val enc = URLEncoder.encode(accessToken, "UTF-8")
            val req = Request.Builder()
                .url("https://oauth2.googleapis.com/tokeninfo?access_token=$enc")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 400 || resp.code == 401) {
                    return@withContext 1L // Explicitly expired / invalid
                }
                if (!resp.isSuccessful) return@withContext null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val expiresIn = obj.optString("expires_in").toLongOrNull()
                    ?: obj.optLong("expires_in", -1L).takeIf { it >= 0L }
                    ?: return@withContext null
                System.currentTimeMillis() + expiresIn * 1000L
            }
        }.getOrNull()
    }

    private suspend fun fetchAndStoreUserInfo(accessToken: String, fallbackEmail: String?) {
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("https://www.googleapis.com/oauth2/v3/userinfo")
                    .header("Authorization", "Bearer $accessToken")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val obj = JSONObject(resp.body?.string().orEmpty())
                        val email = obj.optString("email").takeIf { it.isNotBlank() } ?: fallbackEmail
                        val name = obj.optString("name").takeIf { it.isNotBlank() }
                        updateUserEmailIfMissing(email, name)
                        if (!email.isNullOrBlank()) rememberGmail(email)
                    }
                }
            }
        }
    }

    // --- Persistent OAuth 2.0 (colab-cli Style: Desktop Loopback + Refresh Token) ---

    fun saveDesktopOAuthConfig(
        clientId: String,
        clientSecret: String? = null,
        tokenUri: String = DEFAULT_TOKEN_URI
    ) {
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret?.trim()
        val cleanUri = sanitizeTokenUri(tokenUri)
        encryptedPrefs.edit().apply {
            if (cleanId.isNotBlank()) {
                putString(KEY_DESKTOP_CLIENT_ID, cleanId)
            } else {
                remove(KEY_DESKTOP_CLIENT_ID)
            }
            if (!cleanSecret.isNullOrBlank()) {
                putString(KEY_DESKTOP_CLIENT_SECRET, cleanSecret)
            }
            putString(KEY_DESKTOP_TOKEN_URI, cleanUri)
        }.apply()
        _desktopOAuthConfig.value = loadDesktopOAuthConfig()
    }

    fun clearDesktopOAuthSecret() {
        encryptedPrefs.edit()
            .remove(KEY_DESKTOP_CLIENT_SECRET)
            .apply()
        _desktopOAuthConfig.value = loadDesktopOAuthConfig()
    }

    fun parseOAuthJson(rawJson: String): Result<ParsedOAuthJson> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "JSON content is empty." }
        val root = JSONObject(trimmed)
        val nested = root.optJSONObject("installed") ?: root.optJSONObject("web") ?: root

        val clientId = nested.optString("client_id").ifBlank { root.optString("client_id") }.trim()
        val clientSecret = nested.optString("client_secret").ifBlank { root.optString("client_secret") }.trim()
        val refreshToken = nested.optString("refresh_token").ifBlank { root.optString("refresh_token") }.trim()
        val accessToken = nested.optString("access_token")
            .ifBlank { nested.optString("token") }
            .ifBlank { root.optString("access_token") }
            .ifBlank { root.optString("token") }
            .trim()
        val tokenUri = sanitizeTokenUri(
            nested.optString("token_uri").ifBlank { root.optString("token_uri") }
        )
        val quotaProject = root.optString("quota_project_id").trim()

        require(clientId.isNotBlank() || refreshToken.isNotBlank()) {
            "JSON must contain client_id or refresh_token."
        }
        ParsedOAuthJson(
            clientId = clientId,
            clientSecret = clientSecret,
            refreshToken = refreshToken,
            accessToken = accessToken,
            tokenUri = tokenUri,
            quotaProject = quotaProject
        )
    }

    suspend fun authorizeWithDesktopLoopback(
        clientId: String,
        clientSecret: String?,
        loginHint: String? = null,
        onLaunchAuthUrl: (String) -> Unit
    ): Result<String?> = withContext(Dispatchers.IO) {
        val cleanClientId = clientId.trim()
        if (cleanClientId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a Desktop OAuth Client ID first."))
        }
        val storedClientId = encryptedPrefs.getString(KEY_DESKTOP_CLIENT_ID, null).orEmpty()
        val storedSecret = encryptedPrefs.getString(KEY_DESKTOP_CLIENT_SECRET, null).orEmpty()
        val effectiveSecret = clientSecret?.trim()?.takeIf { it.isNotBlank() }
            ?: if (cleanClientId == storedClientId) storedSecret else ""
        val tokenUri = sanitizeTokenUri(encryptedPrefs.getString(KEY_DESKTOP_TOKEN_URI, null))

        saveDesktopOAuthConfig(cleanClientId, effectiveSecret.takeIf { it.isNotBlank() }, tokenUri)

        val codeVerifier = generateUrlSafeRandom(48)
        val codeChallenge = computeS256CodeChallenge(codeVerifier)
        val expectedState = generateUrlSafeRandom(24)

        cancelDesktopLoopback()
        var serverSocket: ServerSocket? = null
        try {
            serverSocket = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).apply {
                soTimeout = LOOPBACK_TIMEOUT_MS
            }
            activeLoopbackSocket = serverSocket
            val port = serverSocket.localPort
            val redirectUri = "http://127.0.0.1:$port"

            val authUrl = AUTH_ENDPOINT.buildUpon()
                .appendQueryParameter("client_id", cleanClientId)
                .appendQueryParameter("redirect_uri", redirectUri)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", SCOPES.joinToString(" "))
                .appendQueryParameter("access_type", "offline")
                .appendQueryParameter("prompt", "consent select_account")
                .appendQueryParameter("include_granted_scopes", "true")
                .appendQueryParameter("code_challenge", codeChallenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("state", expectedState)
                .apply {
                    if (!loginHint.isNullOrBlank()) {
                        appendQueryParameter("login_hint", loginHint.trim())
                    }
                }
                .build()
                .toString()

            withContext(Dispatchers.Main) {
                onLaunchAuthUrl(authUrl)
            }

            val callbackParams = awaitLoopbackCallback(serverSocket)
                ?: return@withContext Result.failure(IllegalStateException("Sign-in cancelled or timed out waiting for browser redirect."))

            val error = callbackParams["error"]
            if (!error.isNullOrBlank()) {
                val desc = callbackParams["error_description"]?.takeIf { it.isNotBlank() } ?: error
                return@withContext Result.failure(IllegalStateException("Google OAuth denied: $desc"))
            }

            val returnedState = callbackParams["state"]
            if (returnedState != expectedState) {
                return@withContext Result.failure(SecurityException("OAuth state mismatch. Please retry sign-in."))
            }

            val code = callbackParams["code"]?.takeIf { it.isNotBlank() }
                ?: return@withContext Result.failure(IllegalStateException("Google did not return an authorization code."))

            val tokenResult = exchangeAuthorizationCode(
                code = code,
                redirectUri = redirectUri,
                codeVerifier = codeVerifier,
                clientId = cleanClientId,
                clientSecret = effectiveSecret.takeIf { it.isNotBlank() },
                tokenUri = tokenUri
            )

            tokenResult.fold(
                onSuccess = { (accessToken, refreshToken, expiresAtMs, idToken) ->
                    if (refreshToken.isNullOrBlank()) {
                        return@withContext Result.failure(
                            IllegalStateException("Google did not return a refresh token. Revoke prior app access at myaccount.google.com/permissions and retry.")
                        )
                    }
                    savePersistentCredentials(
                        refreshToken = refreshToken,
                        accessToken = accessToken,
                        expiresAtMs = expiresAtMs,
                        clientId = cleanClientId,
                        clientSecret = effectiveSecret.takeIf { it.isNotBlank() },
                        tokenUri = tokenUri,
                        emailHint = loginHint
                    )
                    extractProfileFromIdToken(idToken)
                    fetchAndStoreUserInfo(accessToken, loginHint)
                    Result.success(encryptedPrefs.getString(KEY_USER_EMAIL, loginHint))
                },
                onFailure = { err -> Result.failure(err) }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            if (activeLoopbackSocket === serverSocket) {
                activeLoopbackSocket = null
            }
            runCatching { serverSocket?.close() }
        }
    }

    fun cancelDesktopLoopback() {
        runCatching { activeLoopbackSocket?.close() }
        activeLoopbackSocket = null
    }

    suspend fun importPersistentRefreshCredentials(
        refreshToken: String,
        clientId: String,
        clientSecret: String?,
        tokenUri: String = DEFAULT_TOKEN_URI,
        emailHint: String? = null
    ): Result<String?> = withContext(Dispatchers.IO) {
        val cleanRefresh = refreshToken.trim()
        val cleanClientId = clientId.trim()
        if (cleanRefresh.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Refresh token is required."))
        }
        if (cleanClientId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("OAuth Client ID is required to refresh tokens."))
        }
        val storedClientId = encryptedPrefs.getString(KEY_DESKTOP_CLIENT_ID, null).orEmpty()
        val storedSecret = encryptedPrefs.getString(KEY_DESKTOP_CLIENT_SECRET, null).orEmpty()
        val effectiveSecret = clientSecret?.trim()?.takeIf { it.isNotBlank() }
            ?: if (cleanClientId == storedClientId) storedSecret else ""
        val cleanTokenUri = sanitizeTokenUri(tokenUri)

        when (val result = performRefreshRequest(cleanRefresh, cleanClientId, effectiveSecret.takeIf { it.isNotBlank() }, cleanTokenUri)) {
            is TokenRefreshResult.Success -> {
                val activeRefresh = result.rotatedRefreshToken?.takeIf { it.isNotBlank() } ?: cleanRefresh
                saveDesktopOAuthConfig(cleanClientId, effectiveSecret.takeIf { it.isNotBlank() }, cleanTokenUri)
                savePersistentCredentials(
                    refreshToken = activeRefresh,
                    accessToken = result.accessToken,
                    expiresAtMs = result.expiresAtMs,
                    clientId = cleanClientId,
                    clientSecret = effectiveSecret.takeIf { it.isNotBlank() },
                    tokenUri = cleanTokenUri,
                    emailHint = emailHint
                )
                fetchAndStoreUserInfo(result.accessToken, emailHint)
                Result.success(encryptedPrefs.getString(KEY_USER_EMAIL, emailHint))
            }
            is TokenRefreshResult.PermanentError -> Result.failure(IllegalStateException(result.message))
            is TokenRefreshResult.TransientError -> Result.failure(IllegalStateException(result.message))
        }
    }

    suspend fun refreshIfPersistentAndExpiring() {
        val hasPersistent = !runCatching { encryptedPrefs.getString(KEY_PERSISTENT_REFRESH_TOKEN, null) }
            .getOrNull()
            .isNullOrBlank()
        if (hasPersistent) {
            getValidAccessToken(forceRefresh = false)
        }
    }

    private fun savePersistentCredentials(
        refreshToken: String,
        accessToken: String,
        expiresAtMs: Long,
        clientId: String,
        clientSecret: String?,
        tokenUri: String,
        emailHint: String?
    ) {
        needsReauthFlag = false
        authState = AuthState()
        encryptedPrefs.edit()
            .putString(KEY_PERSISTENT_REFRESH_TOKEN, refreshToken)
            .putString(KEY_PERSISTENT_ACCESS_TOKEN, accessToken)
            .putLong(KEY_PERSISTENT_TOKEN_EXPIRY, expiresAtMs)
            .putString(KEY_PERSISTENT_CLIENT_ID, clientId)
            .apply {
                if (!clientSecret.isNullOrBlank()) {
                    putString(KEY_PERSISTENT_CLIENT_SECRET, clientSecret)
                } else {
                    remove(KEY_PERSISTENT_CLIENT_SECRET)
                }
                putString(KEY_PERSISTENT_TOKEN_URI, sanitizeTokenUri(tokenUri))
                if (!emailHint.isNullOrBlank()) {
                    putString(KEY_USER_EMAIL, emailHint.trim())
                }
            }
            .remove(KEY_AUTH_STATE)
            .remove(KEY_MANUAL_TOKEN)
            .remove(KEY_MANUAL_TOKEN_EXPIRY)
            .remove(KEY_GMS_TOKEN)
            .remove(KEY_GMS_TOKEN_EXPIRY)
            .apply()
        if (!emailHint.isNullOrBlank()) rememberGmail(emailHint)
        _accountStatus.value = buildAccountStatus()
    }

    private fun awaitLoopbackCallback(serverSocket: ServerSocket): Map<String, String>? {
        val deadline = System.currentTimeMillis() + LOOPBACK_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && !serverSocket.isClosed) {
            val socket = try {
                serverSocket.accept()
            } catch (_: SocketTimeoutException) {
                return null
            } catch (_: Throwable) {
                return null
            }
            try {
                socket.soTimeout = 5000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val requestLine = reader.readLine()
                if (requestLine.isNullOrBlank()) {
                    socket.close()
                    continue
                }
                val parts = requestLine.split(" ")
                val rawTarget = parts.getOrNull(1).orEmpty()
                if (rawTarget.startsWith("/favicon.ico")) {
                    val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(notFound.toByteArray(Charsets.UTF_8))
                    socket.close()
                    continue
                }

                val query = rawTarget.substringAfter("?", "")
                val params = parseQueryParams(query)
                val isError = !params["error"].isNullOrBlank()
                val html = buildLoopbackResultHtml(isError = isError)
                val htmlBytes = html.toByteArray(Charsets.UTF_8)
                val responseHeader = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${htmlBytes.size}\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(responseHeader.toByteArray(Charsets.UTF_8))
                    write(htmlBytes)
                    flush()
                }
                socket.close()
                if (params.containsKey("code") || params.containsKey("error")) {
                    return params
                }
            } catch (_: Throwable) {
                runCatching { socket.close() }
            }
        }
        return null
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = linkedMapOf<String, String>()
        for (pair in query.split("&")) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
            val decodedVal = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            map[decodedKey] = decodedVal
        }
        return map
    }

    private fun buildLoopbackResultHtml(isError: Boolean): String {
        val title = if (isError) "Authorization Cancelled" else "Signed In to Colab MCP"
        val subtitle = if (isError) {
            "Returning to Colab MCP..."
        } else {
            "Persistent OAuth session saved. Returning to Colab MCP..."
        }
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>$title</title>
              <style>
                body { font-family: system-ui, -apple-system, sans-serif; background: #0f1419; color: #e6edf3; display: flex; align-items: center; justify-content: center; min-height: 100vh; margin: 0; padding: 24px; text-align: center; }
                .card { max-width: 380px; background: #161b22; border: 1px solid #30363d; border-radius: 16px; padding: 28px 22px; }
                h2 { margin: 0 0 10px 0; font-size: 20px; }
                p { margin: 0 0 20px 0; color: #8b949e; font-size: 14px; line-height: 1.5; }
                a.btn { display: inline-block; background: #3fb950; color: #0f1419; text-decoration: none; font-weight: 600; padding: 12px 20px; border-radius: 10px; font-size: 14px; }
              </style>
            </head>
            <body>
              <div class="card">
                <h2>$title</h2>
                <p>$subtitle</p>
                <a class="btn" href="$LOOPBACK_RETURN_URI">Return to Colab MCP</a>
              </div>
              <script>
                try { window.location.replace("$LOOPBACK_RETURN_URI"); } catch (e) {}
                setTimeout(function () { try { window.close(); } catch (e) {} }, 900);
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private data class CodeExchangeResult(
        val accessToken: String,
        val refreshToken: String?,
        val expiresAtMs: Long,
        val idToken: String?
    )

    private fun exchangeAuthorizationCode(
        code: String,
        redirectUri: String,
        codeVerifier: String,
        clientId: String,
        clientSecret: String?,
        tokenUri: String
    ): Result<CodeExchangeResult> = runCatching {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("client_id", clientId)
            .add("code_verifier", codeVerifier)
            .apply {
                if (!clientSecret.isNullOrBlank()) {
                    add("client_secret", clientSecret)
                }
            }
            .build()

        val req = Request.Builder()
            .url(sanitizeTokenUri(tokenUri))
            .post(form)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful) {
                val errCode = obj?.optString("error").orEmpty()
                val errDesc = obj?.optString("error_description").orEmpty()
                val msg = listOf(errCode, errDesc).filter { it.isNotBlank() }.joinToString(": ")
                    .ifBlank { "OAuth token exchange failed (${resp.code})" }
                throw IllegalStateException(msg)
            }
            val json = obj ?: throw IllegalStateException("Empty OAuth token response")
            val accessToken = json.optString("access_token")
            require(accessToken.isNotBlank()) { "Missing access_token in OAuth response" }
            val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
            val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
            val idToken = json.optString("id_token").takeIf { it.isNotBlank() }
            CodeExchangeResult(
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAtMs = System.currentTimeMillis() + expiresIn * 1000L,
                idToken = idToken
            )
        }
    }

    private fun performRefreshRequest(
        refreshToken: String,
        clientId: String,
        clientSecret: String?,
        tokenUri: String
    ): TokenRefreshResult {
        return try {
            val form = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", clientId)
                .apply {
                    if (!clientSecret.isNullOrBlank()) {
                        add("client_secret", clientSecret)
                    }
                }
                .build()

            val req = Request.Builder()
                .url(sanitizeTokenUri(tokenUri))
                .post(form)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    val errCode = obj?.optString("error").orEmpty()
                    val errDesc = obj?.optString("error_description").orEmpty()
                    val detail = listOf(errCode, errDesc).filter { it.isNotBlank() }.joinToString(": ")
                        .ifBlank { "HTTP ${resp.code}" }
                    return if (resp.code == 400 || resp.code == 401 ||
                        errCode == "invalid_grant" || errCode == "invalid_client" || errCode == "unauthorized_client"
                    ) {
                        TokenRefreshResult.PermanentError("OAuth refresh rejected ($detail)")
                    } else {
                        TokenRefreshResult.TransientError("OAuth refresh temporary error ($detail)")
                    }
                }
                val json = obj ?: return TokenRefreshResult.TransientError("Empty token refresh response")
                val accessToken = json.optString("access_token")
                if (accessToken.isBlank()) {
                    return TokenRefreshResult.TransientError("Missing access_token in refresh response")
                }
                val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
                val rotatedRefresh = json.optString("refresh_token").takeIf { it.isNotBlank() }
                TokenRefreshResult.Success(
                    accessToken = accessToken,
                    expiresAtMs = System.currentTimeMillis() + expiresIn * 1000L,
                    rotatedRefreshToken = rotatedRefresh
                )
            }
        } catch (t: Throwable) {
            TokenRefreshResult.TransientError(t.message ?: "Network error refreshing OAuth token")
        }
    }

    private fun sanitizeTokenUri(candidate: String?): String {
        val raw = candidate?.trim().orEmpty()
        if (raw.isBlank()) return DEFAULT_TOKEN_URI
        val parsed = runCatching { Uri.parse(raw) }.getOrNull() ?: return DEFAULT_TOKEN_URI
        val scheme = parsed.scheme?.lowercase()
        val host = parsed.host?.lowercase()
        return if (scheme == "https" && host in ALLOWED_TOKEN_HOSTS) raw else DEFAULT_TOKEN_URI
    }

    private fun generateUrlSafeRandom(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return android.util.Base64.encodeToString(
            bytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )
    }

    private fun computeS256CodeChallenge(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return android.util.Base64.encodeToString(
            digest,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )
    }

    // --- Fallback OAuth 2.0 PKCE via AppAuth ---

    fun buildAuthorizationIntent(clientId: String, loginHint: String? = null): Intent {
        val serviceConfig = AuthorizationServiceConfiguration(AUTH_ENDPOINT, TOKEN_ENDPOINT)
        val builder = AppAuthRequest.Builder(
            serviceConfig,
            clientId.trim(),
            ResponseTypeValues.CODE,
            Uri.parse(REDIRECT_URI)
        )
            .setScopes(SCOPES)
            .setPrompt("consent select_account")
            .setAdditionalParameters(
                mapOf(
                    "access_type" to "offline",
                    "include_granted_scopes" to "true"
                )
            )

        if (!loginHint.isNullOrBlank()) {
            builder.setLoginHint(loginHint.trim())
        }
        return getOrCreateAuthService().getAuthorizationRequestIntent(builder.build())
    }

    suspend fun handleAuthorizationResult(data: Intent?): Result<Unit> {
        if (data == null) return Result.failure(IllegalArgumentException("Authorization cancelled"))
        val response = AuthorizationResponse.fromIntent(data)
        val ex = AuthorizationException.fromIntent(data)
        authState.update(response, ex)
        persistAuthState()

        if (response == null) {
            return Result.failure(ex ?: IllegalStateException("Missing OAuth authorization response"))
        }

        val tokenRequest = response.createTokenExchangeRequest()
        return suspendCancellableCoroutine { cont ->
            getOrCreateAuthService().performTokenRequest(tokenRequest) { tokenResponse, tokenEx ->
                authState.update(tokenResponse, tokenEx)
                if (tokenResponse != null) {
                    needsReauthFlag = false
                    extractProfileFromIdToken(tokenResponse.idToken)
                    encryptedPrefs.edit()
                        .remove(KEY_PERSISTENT_REFRESH_TOKEN)
                        .remove(KEY_PERSISTENT_ACCESS_TOKEN)
                        .remove(KEY_PERSISTENT_TOKEN_EXPIRY)
                        .remove(KEY_PERSISTENT_CLIENT_ID)
                        .remove(KEY_PERSISTENT_CLIENT_SECRET)
                        .remove(KEY_PERSISTENT_TOKEN_URI)
                        .remove(KEY_MANUAL_TOKEN)
                        .remove(KEY_MANUAL_TOKEN_EXPIRY)
                        .remove(KEY_GMS_TOKEN)
                        .remove(KEY_GMS_TOKEN_EXPIRY)
                        .apply()
                    persistAuthState()
                    if (cont.isActive) cont.resume(Result.success(Unit))
                } else {
                    persistAuthState()
                    if (cont.isActive) {
                        cont.resume(Result.failure(tokenEx ?: IllegalStateException("Token exchange failed")))
                    }
                }
            }
        }
    }

    // --- Optional Manual Bearer Token Login ---

    fun setManualAccessToken(token: String, email: String? = null) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        needsReauthFlag = false
        encryptedPrefs.edit()
            .putString(KEY_MANUAL_TOKEN, clean)
            .putLong(KEY_MANUAL_TOKEN_EXPIRY, System.currentTimeMillis() + 55 * 60_000L)
            .apply {
                if (!email.isNullOrBlank()) putString(KEY_USER_EMAIL, email.trim())
            }
            .apply()
        if (!email.isNullOrBlank()) rememberGmail(email)
        _accountStatus.value = buildAccountStatus()
    }

    suspend fun syncManualTokenExpiry() {
        val manual = runCatching { encryptedPrefs.getString(KEY_MANUAL_TOKEN, null) }.getOrNull() ?: return
        val resolved = resolveTokenExpiryMs(manual) ?: return
        encryptedPrefs.edit().putLong(KEY_MANUAL_TOKEN_EXPIRY, resolved).apply()
        if (resolved <= System.currentTimeMillis()) {
            needsReauthFlag = true
        }
        _accountStatus.value = buildAccountStatus()
    }

    fun updateSubscriptionTier(tier: SubscriptionTier) {
        encryptedPrefs.edit().putString(KEY_SUB_TIER, tier.name).apply()
        _accountStatus.value = buildAccountStatus()
    }

    fun updateUserEmailIfMissing(email: String?, displayName: String? = null) {
        encryptedPrefs.edit().apply {
            if (!email.isNullOrBlank()) putString(KEY_USER_EMAIL, email)
            if (!displayName.isNullOrBlank()) putString(KEY_USER_NAME, displayName)
        }.apply()
        _accountStatus.value = buildAccountStatus()
    }

    fun markNeedsReauth() {
        if (!needsReauthFlag) {
            needsReauthFlag = true
            _accountStatus.value = buildAccountStatus()
        }
    }

    suspend fun getValidAccessToken(forceRefresh: Boolean = false): String? = tokenRefreshMutex.withLock {
        val now = System.currentTimeMillis()

        val persistentRefresh = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_REFRESH_TOKEN, null) }.getOrNull()
        val persistentClientId = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_CLIENT_ID, null) }.getOrNull()
        if (!persistentRefresh.isNullOrBlank() && !persistentClientId.isNullOrBlank()) {
            val persistentAccess = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_ACCESS_TOKEN, null) }.getOrNull()
            val persistentExpiry = runCatching { encryptedPrefs.getLong(KEY_PERSISTENT_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
            if (!forceRefresh && !persistentAccess.isNullOrBlank() && persistentExpiry > 1L && now < (persistentExpiry - TOKEN_REFRESH_BUFFER_MS)) {
                return@withLock persistentAccess
            }
            val persistentSecret = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_CLIENT_SECRET, null) }.getOrNull()
            val tokenUri = sanitizeTokenUri(runCatching { encryptedPrefs.getString(KEY_PERSISTENT_TOKEN_URI, null) }.getOrNull())
            val refreshResult = withContext(Dispatchers.IO) {
                performRefreshRequest(persistentRefresh, persistentClientId, persistentSecret, tokenUri)
            }
            when (refreshResult) {
                is TokenRefreshResult.Success -> {
                    needsReauthFlag = false
                    encryptedPrefs.edit()
                        .putString(KEY_PERSISTENT_ACCESS_TOKEN, refreshResult.accessToken)
                        .putLong(KEY_PERSISTENT_TOKEN_EXPIRY, refreshResult.expiresAtMs)
                        .apply {
                            if (!refreshResult.rotatedRefreshToken.isNullOrBlank()) {
                                putString(KEY_PERSISTENT_REFRESH_TOKEN, refreshResult.rotatedRefreshToken)
                            }
                        }
                        .apply()
                    _accountStatus.value = buildAccountStatus()
                    return@withLock refreshResult.accessToken
                }
                is TokenRefreshResult.PermanentError -> {
                    encryptedPrefs.edit().putLong(KEY_PERSISTENT_TOKEN_EXPIRY, 1L).apply()
                    markNeedsReauth()
                    return@withLock null
                }
                is TokenRefreshResult.TransientError -> {
                    if (!forceRefresh && !persistentAccess.isNullOrBlank() && persistentExpiry > 1L && now < (persistentExpiry - 15_000L)) {
                        return@withLock persistentAccess
                    }
                    return@withLock null
                }
            }
        }

        val manual = runCatching { encryptedPrefs.getString(KEY_MANUAL_TOKEN, null) }.getOrNull()
        if (!manual.isNullOrBlank()) {
            val manualExpiry = runCatching { encryptedPrefs.getLong(KEY_MANUAL_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
            if (forceRefresh || (manualExpiry > 0L && now >= manualExpiry)) {
                markNeedsReauth()
                return@withLock null
            }
            return@withLock manual
        }

        val gmsToken = runCatching { encryptedPrefs.getString(KEY_GMS_TOKEN, null) }.getOrNull()
        val gmsExpiry = runCatching { encryptedPrefs.getLong(KEY_GMS_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
        if (!gmsToken.isNullOrBlank()) {
            val needsGmsRefresh = forceRefresh || gmsExpiry <= 1L || now >= (gmsExpiry - TOKEN_REFRESH_BUFFER_MS)
            if (!needsGmsRefresh) {
                return@withLock gmsToken
            }

            // Evict cached token in Play Services so GMS fetches a genuinely new token instead of returning the expiring one
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, gmsToken) }
            }

            val renewed = silentRenewGmsToken()
            if (!renewed.isNullOrBlank()) {
                val resolvedExpiry = resolveTokenExpiryMs(renewed)
                val email = runCatching { encryptedPrefs.getString(KEY_USER_EMAIL, null) }.getOrNull()
                if (resolvedExpiry == 1L) {
                    // Returned token is already invalid
                    markNeedsReauth()
                    return@withLock null
                }
                if (renewed == gmsToken && resolvedExpiry == null && (forceRefresh || now >= gmsExpiry)) {
                    // GMS returned the same stale token without a verified future expiry
                    markNeedsReauth()
                    return@withLock null
                }
                saveGmsToken(renewed, email, resolvedExpiry)
                return@withLock renewed
            }

            // Silent GMS renewal failed (e.g. needs interactive resolution).
            // Only keep using current token if we are NOT forcing refresh and it hasn't actually expired yet.
            if (!forceRefresh && gmsExpiry > 1L && now < gmsExpiry - 30_000L) {
                return@withLock gmsToken
            }
            markNeedsReauth()
            return@withLock null
        }

        if (!authState.isAuthorized) return@withLock null

        if (forceRefresh) {
            authState.needsTokenRefresh = true
        }

        val freshToken = suspendCancellableCoroutine { cont ->
            authState.performActionWithFreshTokens(getOrCreateAuthService()) { accessToken, _, ex ->
                if (ex != null || accessToken.isNullOrBlank()) {
                    if (cont.isActive) cont.resume(null)
                } else {
                    needsReauthFlag = false
                    persistAuthState()
                    if (cont.isActive) cont.resume(accessToken)
                }
            }
        }
        if (freshToken == null) {
            markNeedsReauth()
        }
        freshToken
    }

    suspend fun invalidateAndRefreshAccessToken(failedToken: String?): String? = tokenRefreshMutex.withLock {
        val persistentRefresh = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_REFRESH_TOKEN, null) }.getOrNull()
        val persistentClientId = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_CLIENT_ID, null) }.getOrNull()
        if (!persistentRefresh.isNullOrBlank() && !persistentClientId.isNullOrBlank()) {
            val persistentAccess = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_ACCESS_TOKEN, null) }.getOrNull()
            val persistentExpiry = runCatching { encryptedPrefs.getLong(KEY_PERSISTENT_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
            if (!persistentAccess.isNullOrBlank() && persistentAccess != failedToken && persistentExpiry > System.currentTimeMillis() + 60_000L) {
                return@withLock persistentAccess
            }
            val persistentSecret = runCatching { encryptedPrefs.getString(KEY_PERSISTENT_CLIENT_SECRET, null) }.getOrNull()
            val tokenUri = sanitizeTokenUri(runCatching { encryptedPrefs.getString(KEY_PERSISTENT_TOKEN_URI, null) }.getOrNull())
            return@withLock when (val refreshResult = withContext(Dispatchers.IO) {
                performRefreshRequest(persistentRefresh, persistentClientId, persistentSecret, tokenUri)
            }) {
                is TokenRefreshResult.Success -> {
                    needsReauthFlag = false
                    encryptedPrefs.edit()
                        .putString(KEY_PERSISTENT_ACCESS_TOKEN, refreshResult.accessToken)
                        .putLong(KEY_PERSISTENT_TOKEN_EXPIRY, refreshResult.expiresAtMs)
                        .apply {
                            if (!refreshResult.rotatedRefreshToken.isNullOrBlank()) {
                                putString(KEY_PERSISTENT_REFRESH_TOKEN, refreshResult.rotatedRefreshToken)
                            }
                        }
                        .apply()
                    _accountStatus.value = buildAccountStatus()
                    refreshResult.accessToken
                }
                is TokenRefreshResult.PermanentError -> {
                    encryptedPrefs.edit().putLong(KEY_PERSISTENT_TOKEN_EXPIRY, 1L).apply()
                    markNeedsReauth()
                    null
                }
                is TokenRefreshResult.TransientError -> null
            }
        }

        val manual = runCatching { encryptedPrefs.getString(KEY_MANUAL_TOKEN, null) }.getOrNull()
        if (!manual.isNullOrBlank()) {
            if (manual != failedToken) return@withLock manual
            encryptedPrefs.edit().putLong(KEY_MANUAL_TOKEN_EXPIRY, 1L).apply()
            markNeedsReauth()
            return@withLock null
        }

        val gmsToken = runCatching { encryptedPrefs.getString(KEY_GMS_TOKEN, null) }.getOrNull()
        if (!gmsToken.isNullOrBlank()) {
            val gmsExpiry = runCatching { encryptedPrefs.getLong(KEY_GMS_TOKEN_EXPIRY, 0L) }.getOrDefault(0L)
            if (gmsToken != failedToken && gmsExpiry > System.currentTimeMillis() + 60_000L) {
                return@withLock gmsToken
            }
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, gmsToken) }
            }
            val renewed = silentRenewGmsToken()
            if (!renewed.isNullOrBlank() && renewed != failedToken) {
                val resolvedExpiry = resolveTokenExpiryMs(renewed)
                if (resolvedExpiry != 1L) {
                    val email = runCatching { encryptedPrefs.getString(KEY_USER_EMAIL, null) }.getOrNull()
                    saveGmsToken(renewed, email, resolvedExpiry)
                    return@withLock renewed
                }
            }
            encryptedPrefs.edit().putLong(KEY_GMS_TOKEN_EXPIRY, 1L).apply()
            markNeedsReauth()
            return@withLock null
        }

        if (!authState.isAuthorized) return@withLock null
        val currentAppAuth = authState.accessToken
        if (!currentAppAuth.isNullOrBlank() && currentAppAuth != failedToken && !authState.needsTokenRefresh) {
            return@withLock currentAppAuth
        }
        authState.needsTokenRefresh = true
        val freshToken = suspendCancellableCoroutine { cont ->
            authState.performActionWithFreshTokens(getOrCreateAuthService()) { accessToken, _, ex ->
                if (ex != null || accessToken.isNullOrBlank()) {
                    if (cont.isActive) cont.resume(null)
                } else {
                    needsReauthFlag = false
                    persistAuthState()
                    if (cont.isActive) cont.resume(accessToken)
                }
            }
        }
        if (freshToken == null) {
            markNeedsReauth()
        }
        freshToken
    }

    suspend fun getDriveMountTokenInfo(forceRefresh: Boolean = false): DriveTokenInfo? {
        var token = getValidAccessToken(forceRefresh = forceRefresh) ?: return null
        var inspected = inspectTokenForDrive(token)
        if (inspected != null && inspected.first == 1L) {
            token = invalidateAndRefreshAccessToken(token) ?: return null
            inspected = inspectTokenForDrive(token)
        }
        val fallbackExpiry = _accountStatus.value.tokenExpiresAtMs
            ?.takeIf { it > System.currentTimeMillis() + 60_000L }
            ?: (System.currentTimeMillis() + 50 * 60_000L)
        val expiresAtMs = inspected?.first?.takeIf { it > 1L } ?: fallbackExpiry
        val hasDriveScope = inspected?.second ?: true
        return DriveTokenInfo(
            accessToken = token,
            expiresAtMs = expiresAtMs,
            hasDriveScope = hasDriveScope
        )
    }

    private suspend fun inspectTokenForDrive(accessToken: String): Pair<Long, Boolean>? = withContext(Dispatchers.IO) {
        runCatching {
            val enc = URLEncoder.encode(accessToken, "UTF-8")
            val req = Request.Builder()
                .url("https://oauth2.googleapis.com/tokeninfo?access_token=$enc")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 400 || resp.code == 401) {
                    return@withContext 1L to false
                }
                if (!resp.isSuccessful) return@withContext null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val expiresIn = obj.optString("expires_in").toLongOrNull()
                    ?: obj.optLong("expires_in", -1L).takeIf { it >= 0L }
                    ?: 3000L
                val scopeRaw = obj.optString("scope")
                val hasDrive = scopeRaw.isBlank() || scopeRaw.split(" ").any { s ->
                    s == "https://www.googleapis.com/auth/drive" ||
                        s == "https://www.googleapis.com/auth/drive.file" ||
                        s == "https://www.googleapis.com/auth/drive.readonly"
                }
                (System.currentTimeMillis() + expiresIn * 1000L) to hasDrive
            }
        }.getOrNull()
    }

    private suspend fun silentRenewGmsToken(): String? = suspendCancellableCoroutine { cont ->
        runCatching {
            val email = encryptedPrefs.getString(KEY_USER_EMAIL, null)
            val builder = AuthorizationRequest.builder()
                .setRequestedScopes(SCOPES.map { Scope(it) })
            if (!email.isNullOrBlank()) {
                builder.setAccount(Account(email, "com.google"))
            }
            Identity.getAuthorizationClient(context)
                .authorize(builder.build())
                .addOnSuccessListener { result ->
                    val token = if (!result.hasResolution()) result.accessToken else null
                    if (cont.isActive) cont.resume(token)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
        }.onFailure {
            if (cont.isActive) cont.resume(null)
        }
    }

    fun signOut() {
        cancelDesktopLoopback()
        val savedGmails = loadStoredGmails()
        val savedDesktopClientId = runCatching { encryptedPrefs.getString(KEY_DESKTOP_CLIENT_ID, null) }.getOrNull()
        val savedDesktopSecret = runCatching { encryptedPrefs.getString(KEY_DESKTOP_CLIENT_SECRET, null) }.getOrNull()
        val savedDesktopTokenUri = runCatching { encryptedPrefs.getString(KEY_DESKTOP_TOKEN_URI, null) }.getOrNull()
        needsReauthFlag = false
        authState = AuthState()
        runCatching { encryptedPrefs.edit().clear().apply() }
        saveStoredGmails(savedGmails)
        if (!savedDesktopClientId.isNullOrBlank() || !savedDesktopSecret.isNullOrBlank()) {
            encryptedPrefs.edit().apply {
                if (!savedDesktopClientId.isNullOrBlank()) putString(KEY_DESKTOP_CLIENT_ID, savedDesktopClientId)
                if (!savedDesktopSecret.isNullOrBlank()) putString(KEY_DESKTOP_CLIENT_SECRET, savedDesktopSecret)
                if (!savedDesktopTokenUri.isNullOrBlank()) putString(KEY_DESKTOP_TOKEN_URI, savedDesktopTokenUri)
            }.apply()
        }
        _desktopOAuthConfig.value = loadDesktopOAuthConfig()
        _accountStatus.value = buildAccountStatus()
    }

    fun dispose() {
        cancelDesktopLoopback()
        runCatching { authService?.dispose() }
        authService = null
    }

    private fun extractProfileFromIdToken(idToken: String?) {
        if (idToken.isNullOrBlank()) return
        runCatching {
            val parts = idToken.split(".")
            if (parts.size >= 2) {
                val payloadJson = String(
                    android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
                )
                val obj = JSONObject(payloadJson)
                val email = obj.optString("email").takeIf { it.isNotBlank() }
                val name = obj.optString("name").takeIf { it.isNotBlank() }
                updateUserEmailIfMissing(email, name)
                if (!email.isNullOrBlank()) rememberGmail(email)
            }
        }
    }

    private fun loadKnownGmails(): List<String> = runCatching { refreshKnownGmails() }.getOrDefault(emptyList())

    private fun loadStoredGmails(): List<String> {
        val raw = runCatching { encryptedPrefs.getString(KEY_SAVED_GMAILS, null) }.getOrNull() ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun saveStoredGmails(list: List<String>) {
        runCatching {
            encryptedPrefs.edit().putString(KEY_SAVED_GMAILS, JSONArray(list).toString()).apply()
        }
    }
}
