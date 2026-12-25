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
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.jua.colab.domain.model.AccountStatus
import com.jua.colab.domain.model.SubscriptionTier
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
        private const val KEY_ACCOUNTS_INDEX = "multi_accounts_index_json"
        private const val KEY_ACTIVE_ACCOUNT_ID = "multi_active_account_id"

        // Legacy & per-account credential field names
        private const val FIELD_AUTH_STATE = "appauth_state_json"
        private const val FIELD_MANUAL_TOKEN = "manual_access_token"
        private const val FIELD_MANUAL_TOKEN_EXPIRY = "manual_token_expiry_ms"
        private const val FIELD_GMS_TOKEN = "gms_access_token"
        private const val FIELD_GMS_TOKEN_EXPIRY = "gms_token_expiry_ms"
        private const val FIELD_PERSISTENT_REFRESH_TOKEN = "persistent_refresh_token"
        private const val FIELD_PERSISTENT_ACCESS_TOKEN = "persistent_access_token"
        private const val FIELD_PERSISTENT_TOKEN_EXPIRY = "persistent_token_expiry_ms"
        private const val FIELD_PERSISTENT_CLIENT_ID = "persistent_client_id"
        private const val FIELD_PERSISTENT_CLIENT_SECRET = "persistent_client_secret"
        private const val FIELD_PERSISTENT_TOKEN_URI = "persistent_token_uri"
        private const val FIELD_USER_EMAIL = "user_email"
        private const val FIELD_USER_NAME = "user_name"
        private const val FIELD_SUB_TIER = "subscription_tier"

        // Shared global settings
        private const val KEY_DESKTOP_CLIENT_ID = "desktop_oauth_client_id"
        private const val KEY_DESKTOP_CLIENT_SECRET = "desktop_oauth_client_secret"
        private const val KEY_DESKTOP_TOKEN_URI = "desktop_oauth_token_uri"
        private const val KEY_SAVED_GMAILS = "saved_gmails_json"

        private val PER_ACCOUNT_FIELDS = listOf(
            FIELD_AUTH_STATE,
            FIELD_MANUAL_TOKEN,
            FIELD_MANUAL_TOKEN_EXPIRY,
            FIELD_GMS_TOKEN,
            FIELD_GMS_TOKEN_EXPIRY,
            FIELD_PERSISTENT_REFRESH_TOKEN,
            FIELD_PERSISTENT_ACCESS_TOKEN,
            FIELD_PERSISTENT_TOKEN_EXPIRY,
            FIELD_PERSISTENT_CLIENT_ID,
            FIELD_PERSISTENT_CLIENT_SECRET,
            FIELD_PERSISTENT_TOKEN_URI,
            FIELD_USER_EMAIL,
            FIELD_USER_NAME,
            FIELD_SUB_TIER
        )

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

    private val accountsLock = Any()
    private val accountRefreshMutexes = ConcurrentHashMap<String, Mutex>()
    private val accountNeedsReauth = ConcurrentHashMap<String, Boolean>()
    private val accountAuthStates = ConcurrentHashMap<String, AuthState>()

    @Volatile
    private var activeLoopbackSocket: ServerSocket? = null
    private var authService: AuthorizationService? = null

    private val _activeAccountId = MutableStateFlow<String?>(null)
    val activeAccountId: StateFlow<String?> = _activeAccountId.asStateFlow()

    private val _accounts = MutableStateFlow<List<AccountStatus>>(emptyList())
    val accounts: StateFlow<List<AccountStatus>> = _accounts.asStateFlow()

    private val _accountStatus = MutableStateFlow(AccountStatus())
    val accountStatus: StateFlow<AccountStatus> = _accountStatus.asStateFlow()

    private val _knownGmails = MutableStateFlow<List<String>>(emptyList())
    val knownGmails: StateFlow<List<String>> = _knownGmails.asStateFlow()

    private val _desktopOAuthConfig = MutableStateFlow(DesktopOAuthConfig())
    val desktopOAuthConfig: StateFlow<DesktopOAuthConfig> = _desktopOAuthConfig.asStateFlow()

    init {
        migrateLegacySingleAccountIfNeeded()
        reloadAccountsState()
        _knownGmails.value = loadKnownGmails()
        _desktopOAuthConfig.value = loadDesktopOAuthConfig()
    }

    private fun acctKey(accountId: String, field: String): String = "acct.$accountId.$field"

    private fun refreshMutexFor(accountId: String): Mutex =
        accountRefreshMutexes.getOrPut(accountId) { Mutex() }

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

    /**
     * Migrates a pre-multi-account single credential set seamlessly into the
     * namespaced multi-account store on first launch after update.
     */
    private fun migrateLegacySingleAccountIfNeeded() {
        synchronized(accountsLock) {
            val existingIds = loadAccountIdsLocked()
            if (existingIds.isNotEmpty()) return

            val hasLegacyCreds =
                !encryptedPrefs.getString(FIELD_PERSISTENT_REFRESH_TOKEN, null).isNullOrBlank() ||
                    !encryptedPrefs.getString(FIELD_AUTH_STATE, null).isNullOrBlank() ||
                    !encryptedPrefs.getString(FIELD_GMS_TOKEN, null).isNullOrBlank() ||
                    !encryptedPrefs.getString(FIELD_MANUAL_TOKEN, null).isNullOrBlank()
            if (!hasLegacyCreds) return

            val legacyEmail = encryptedPrefs.getString(FIELD_USER_EMAIL, null)
            val migratedId = generateAccountId(legacyEmail)
            val editor = encryptedPrefs.edit()
            for (field in PER_ACCOUNT_FIELDS) {
                if (!encryptedPrefs.contains(field)) continue
                when (field) {
                    FIELD_MANUAL_TOKEN_EXPIRY,
                    FIELD_GMS_TOKEN_EXPIRY,
                    FIELD_PERSISTENT_TOKEN_EXPIRY -> {
                        val v = encryptedPrefs.getLong(field, 0L)
                        if (v > 0L) editor.putLong(acctKey(migratedId, field), v)
                    }
                    else -> {
                        val v = encryptedPrefs.getString(field, null)
                        if (v != null) editor.putString(acctKey(migratedId, field), v)
                    }
                }
                editor.remove(field)
            }
            editor.putString(KEY_ACCOUNTS_INDEX, JSONArray(listOf(migratedId)).toString())
            editor.putString(KEY_ACTIVE_ACCOUNT_ID, migratedId)
            editor.apply()
        }
    }

    private fun generateAccountId(emailHint: String?): String {
        val clean = emailHint?.trim()?.lowercase()?.takeIf { it.contains("@") }
        return if (clean != null) {
            val digest = MessageDigest.getInstance("SHA-256").digest(clean.toByteArray(Charsets.UTF_8))
            "acct_" + digest.take(6).joinToString("") { "%02x".format(it) }
        } else {
            "acct_" + UUID.randomUUID().toString().replace("-", "").take(12)
        }
    }

    private fun loadAccountIdsLocked(): List<String> {
        val raw = runCatching { encryptedPrefs.getString(KEY_ACCOUNTS_INDEX, null) }.getOrNull()
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }.distinct()
        }.getOrDefault(emptyList())
    }

    private fun saveAccountIdsLocked(ids: List<String>) {
        encryptedPrefs.edit()
            .putString(KEY_ACCOUNTS_INDEX, JSONArray(ids.distinct()).toString())
            .apply()
    }

    private fun loadAuthStateFor(accountId: String): AuthState {
        return accountAuthStates.getOrPut(accountId) {
            runCatching {
                val raw = encryptedPrefs.getString(acctKey(accountId, FIELD_AUTH_STATE), null)
                if (!raw.isNullOrBlank()) AuthState.jsonDeserialize(raw) else AuthState()
            }.getOrElse { AuthState() }
        }
    }

    private fun persistAuthStateFor(accountId: String, state: AuthState) {
        accountAuthStates[accountId] = state
        runCatching {
            encryptedPrefs.edit()
                .putString(acctKey(accountId, FIELD_AUTH_STATE), state.jsonSerializeString())
                .apply()
        }
        reloadAccountsState()
    }

    private fun resolveTargetAccountId(
        emailHint: String?,
        explicitAccountId: String? = null,
        preferNewAccount: Boolean = false
    ): String {
        synchronized(accountsLock) {
            val ids = loadAccountIdsLocked()
            if (!explicitAccountId.isNullOrBlank()) {
                if (explicitAccountId !in ids) {
                    saveAccountIdsLocked(ids + explicitAccountId)
                }
                return explicitAccountId
            }

            val cleanEmail = emailHint?.trim()?.lowercase()?.takeIf { it.contains("@") }
            if (cleanEmail != null) {
                val match = ids.firstOrNull { id ->
                    encryptedPrefs.getString(acctKey(id, FIELD_USER_EMAIL), null)
                        ?.trim()?.lowercase() == cleanEmail
                }
                if (match != null) return match
            }

            if (preferNewAccount || ids.isEmpty()) {
                var newId = generateAccountId(cleanEmail)
                while (newId in ids) {
                    newId = generateAccountId(null)
                }
                saveAccountIdsLocked(ids + newId)
                return newId
            }

            val active = _activeAccountId.value ?: encryptedPrefs.getString(KEY_ACTIVE_ACCOUNT_ID, null)
            if (!active.isNullOrBlank() && active in ids) {
                val activeEmail = encryptedPrefs.getString(acctKey(active, FIELD_USER_EMAIL), null)
                    ?.trim()?.lowercase()
                // If user supplied a different email than the active account, add it as a separate account
                if (cleanEmail != null && !activeEmail.isNullOrBlank() && activeEmail != cleanEmail) {
                    var newId = generateAccountId(cleanEmail)
                    while (newId in ids) {
                        newId = generateAccountId(null)
                    }
                    saveAccountIdsLocked(ids + newId)
                    return newId
                }
                return active
            }

            return ids.first()
        }
    }

    private fun setActiveAccountIdInternal(accountId: String) {
        synchronized(accountsLock) {
            val ids = loadAccountIdsLocked()
            if (accountId !in ids) {
                saveAccountIdsLocked(ids + accountId)
            }
            encryptedPrefs.edit().putString(KEY_ACTIVE_ACCOUNT_ID, accountId).apply()
        }
        reloadAccountsState()
    }

    private fun effectiveAccountId(accountId: String?): String? {
        if (!accountId.isNullOrBlank()) return accountId
        return _activeAccountId.value
            ?: runCatching { encryptedPrefs.getString(KEY_ACTIVE_ACCOUNT_ID, null) }.getOrNull()
            ?: synchronized(accountsLock) { loadAccountIdsLocked().firstOrNull() }
    }

    private fun reloadAccountsState() {
        val (ids, activeId) = synchronized(accountsLock) {
            val list = loadAccountIdsLocked()
            val storedActive = runCatching { encryptedPrefs.getString(KEY_ACTIVE_ACCOUNT_ID, null) }.getOrNull()
            val resolvedActive = when {
                !storedActive.isNullOrBlank() && storedActive in list -> storedActive
                list.isNotEmpty() -> list.first().also {
                    encryptedPrefs.edit().putString(KEY_ACTIVE_ACCOUNT_ID, it).apply()
                }
                else -> null
            }
            list to resolvedActive
        }

        val statuses = ids.map { buildAccountStatusFor(it) }
        _accounts.value = statuses
        _activeAccountId.value = activeId
        _accountStatus.value = statuses.firstOrNull { it.accountId == activeId } ?: AccountStatus()
    }

    fun getAccountStatus(accountId: String?): AccountStatus {
        val id = effectiveAccountId(accountId) ?: return AccountStatus()
        return buildAccountStatusFor(id)
    }

    fun observeAccountStatus(accountId: String): kotlinx.coroutines.flow.Flow<AccountStatus> =
        accounts.map { list -> list.firstOrNull { it.accountId == accountId } ?: AccountStatus(accountId = accountId) }
            .distinctUntilChanged()

    fun setActiveAccount(accountId: String) {
        val exists = synchronized(accountsLock) { accountId in loadAccountIdsLocked() }
        if (!exists) return
        setActiveAccountIdInternal(accountId)
    }

    private fun buildAccountStatusFor(accountId: String): AccountStatus {
        return runCatching {
            val authState = loadAuthStateFor(accountId)
            val persistentRefresh = encryptedPrefs.getString(acctKey(accountId, FIELD_PERSISTENT_REFRESH_TOKEN), null)
            val persistentExpiry = encryptedPrefs.getLong(acctKey(accountId, FIELD_PERSISTENT_TOKEN_EXPIRY), 0L).takeIf { it > 0L }
            val manualToken = encryptedPrefs.getString(acctKey(accountId, FIELD_MANUAL_TOKEN), null)
            val gmsToken = encryptedPrefs.getString(acctKey(accountId, FIELD_GMS_TOKEN), null)
            val hasPersistent = !persistentRefresh.isNullOrBlank()
            val hasAppAuthRefresh = authState.isAuthorized && !authState.refreshToken.isNullOrBlank()
            val authorized = hasPersistent || authState.isAuthorized || !gmsToken.isNullOrBlank() || !manualToken.isNullOrBlank()
            val hasRefreshToken = hasPersistent || hasAppAuthRefresh
            val email = encryptedPrefs.getString(acctKey(accountId, FIELD_USER_EMAIL), null)
            val name = encryptedPrefs.getString(acctKey(accountId, FIELD_USER_NAME), null)
            val tierName = encryptedPrefs.getString(acctKey(accountId, FIELD_SUB_TIER), SubscriptionTier.UNKNOWN.name)
            val tier = runCatching { SubscriptionTier.valueOf(tierName ?: SubscriptionTier.UNKNOWN.name) }
                .getOrDefault(SubscriptionTier.UNKNOWN)
            val gmsExpiry = encryptedPrefs.getLong(acctKey(accountId, FIELD_GMS_TOKEN_EXPIRY), 0L).takeIf { it > 0L }
            val manualExpiry = encryptedPrefs.getLong(acctKey(accountId, FIELD_MANUAL_TOKEN_EXPIRY), 0L).takeIf { it > 0L }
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
            val needsReauth = accountNeedsReauth[accountId] == true

            AccountStatus(
                accountId = accountId,
                isSignedIn = authorized,
                email = email,
                displayName = name,
                subscriptionTier = tier,
                tokenExpiresAtMs = expiresAt,
                needsReauth = authorized && needsReauth,
                hasRefreshToken = hasRefreshToken,
                authMode = authMode
            )
        }.getOrElse { AccountStatus(accountId = accountId) }
    }

    private fun loadDesktopOAuthConfig(): DesktopOAuthConfig {
        return runCatching {
            DesktopOAuthConfig(
                clientId = encryptedPrefs.getString(KEY_DESKTOP_CLIENT_ID, null).orEmpty(),
                hasClientSecret = !encryptedPrefs.getString(KEY_DESKTOP_CLIENT_SECRET, null).isNullOrBlank()
            )
        }.getOrDefault(DesktopOAuthConfig())
    }

    // --- Gmail Account Discovery & Selection ---

    fun refreshKnownGmails(): List<String> {
        val discovered = runCatching {
            AccountManager.get(context).getAccountsByType("com.google").map { it.name }
        }.getOrDefault(emptyList())

        val stored = loadStoredGmails()
        val signedInEmails = _accounts.value.mapNotNull { it.email }
        val merged = (discovered + signedInEmails + stored)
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
        selectedGmail: String?,
        preferNewAccount: Boolean = false
    ): PlayServicesAuthOutcome {
        val availability = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity)
        }.getOrDefault(ConnectionResult.SERVICE_MISSING)

        if (availability != ConnectionResult.SUCCESS) {
            return PlayServicesAuthOutcome.Failed(
                IllegalStateException("Google Play Services unavailable (code $availability). Configure an OAuth Client ID or use optional access token.")
            )
        }

        // Evict GMS cache only if re-authenticating an existing matching account
        if (!preferNewAccount) {
            val matchingId = findAccountIdByEmail(selectedGmail) ?: _activeAccountId.value
            if (matchingId != null) {
                val existingGms = runCatching { encryptedPrefs.getString(acctKey(matchingId, FIELD_GMS_TOKEN), null) }.getOrNull()
                val existingExpiry = runCatching { encryptedPrefs.getLong(acctKey(matchingId, FIELD_GMS_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
                if (!existingGms.isNullOrBlank() &&
                    (accountNeedsReauth[matchingId] == true || System.currentTimeMillis() >= existingExpiry - TOKEN_REFRESH_BUFFER_MS)
                ) {
                    withContext(Dispatchers.IO) {
                        runCatching { GoogleAuthUtil.clearToken(context, existingGms) }
                    }
                }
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
            val resolvedProfile = fetchUserInfo(token)
            val finalEmail = resolvedProfile?.first ?: selectedGmail
            val accountId = resolveTargetAccountId(finalEmail, preferNewAccount = preferNewAccount)
            saveGmsToken(accountId, token, finalEmail, resolvedExpiry)
            if (!resolvedProfile?.second.isNullOrBlank() || !finalEmail.isNullOrBlank()) {
                updateUserEmailIfMissing(finalEmail, resolvedProfile?.second, accountId)
            }
            PlayServicesAuthOutcome.Authorized(finalEmail)
        } else {
            outcome
        }
    }

    suspend fun handleAuthorizationClientResult(
        data: Intent?,
        selectedGmail: String?,
        preferNewAccount: Boolean = false
    ): Result<String?> = withContext(Dispatchers.IO) {
        if (data == null) return@withContext Result.failure(IllegalArgumentException("Sign-in cancelled"))
        runCatching {
            val authResult = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = authResult.accessToken
                ?: throw IllegalStateException("Google did not return an OAuth access token")
            val resolvedExpiry = resolveTokenExpiryMs(token)
            val profile = fetchUserInfo(token)
            val finalEmail = profile?.first ?: selectedGmail
            val accountId = resolveTargetAccountId(finalEmail, preferNewAccount = preferNewAccount)
            saveGmsToken(accountId, token, finalEmail, resolvedExpiry)
            updateUserEmailIfMissing(finalEmail, profile?.second, accountId)
            if (!finalEmail.isNullOrBlank()) rememberGmail(finalEmail)
            finalEmail
        }
    }

    suspend fun enrichProfileIfAuthorized(selectedGmail: String?, accountId: String? = null) {
        val targetId = effectiveAccountId(accountId) ?: return
        val persistentAccess = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_ACCESS_TOKEN), null) }.getOrNull()
        val manualToken = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_MANUAL_TOKEN), null) }.getOrNull()
        val gmsToken = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_GMS_TOKEN), null) }.getOrNull()
        val token = persistentAccess ?: manualToken ?: gmsToken ?: loadAuthStateFor(targetId).accessToken
        if (!token.isNullOrBlank()) {
            fetchAndStoreUserInfo(token, selectedGmail, targetId)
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
        accountId: String,
        token: String,
        emailHint: String?,
        resolvedExpiryMs: Long? = null
    ) {
        val previousToken = runCatching { encryptedPrefs.getString(acctKey(accountId, FIELD_GMS_TOKEN), null) }.getOrNull()
        val previousExpiry = runCatching { encryptedPrefs.getLong(acctKey(accountId, FIELD_GMS_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
        val expiryMs = when {
            resolvedExpiryMs != null && resolvedExpiryMs > 0L -> resolvedExpiryMs
            token == previousToken && previousExpiry > 0L -> previousExpiry
            else -> System.currentTimeMillis() + 55 * 60_000L
        }
        accountNeedsReauth[accountId] = false
        encryptedPrefs.edit()
            .putString(acctKey(accountId, FIELD_GMS_TOKEN), token)
            .putLong(acctKey(accountId, FIELD_GMS_TOKEN_EXPIRY), expiryMs)
            .remove(acctKey(accountId, FIELD_MANUAL_TOKEN))
            .remove(acctKey(accountId, FIELD_MANUAL_TOKEN_EXPIRY))
            .apply {
                if (!emailHint.isNullOrBlank()) {
                    putString(acctKey(accountId, FIELD_USER_EMAIL), emailHint.trim())
                }
            }
            .putString(KEY_ACTIVE_ACCOUNT_ID, accountId)
            .apply()
        if (!emailHint.isNullOrBlank()) rememberGmail(emailHint)
        reloadAccountsState()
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
                    return@withContext 1L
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

    private suspend fun fetchUserInfo(accessToken: String): Pair<String?, String?>? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://www.googleapis.com/oauth2/v3/userinfo")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val email = obj.optString("email").takeIf { it.isNotBlank() }
                val name = obj.optString("name").takeIf { it.isNotBlank() }
                email to name
            }
        }.getOrNull()
    }

    private suspend fun fetchAndStoreUserInfo(accessToken: String, fallbackEmail: String?, accountId: String) {
        val info = fetchUserInfo(accessToken)
        val email = info?.first ?: fallbackEmail
        val name = info?.second
        updateUserEmailIfMissing(email, name, accountId)
        if (!email.isNullOrBlank()) rememberGmail(email)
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
        preferNewAccount: Boolean = false,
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
                    val idProfile = parseProfileFromIdToken(idToken)
                    val userInfo = fetchUserInfo(accessToken)
                    val resolvedEmail = userInfo?.first ?: idProfile?.first ?: loginHint
                    val resolvedName = userInfo?.second ?: idProfile?.second
                    val accountId = resolveTargetAccountId(
                        emailHint = resolvedEmail,
                        preferNewAccount = preferNewAccount
                    )
                    savePersistentCredentials(
                        accountId = accountId,
                        refreshToken = refreshToken,
                        accessToken = accessToken,
                        expiresAtMs = expiresAtMs,
                        clientId = cleanClientId,
                        clientSecret = effectiveSecret.takeIf { it.isNotBlank() },
                        tokenUri = tokenUri,
                        emailHint = resolvedEmail,
                        displayName = resolvedName
                    )
                    Result.success(resolvedEmail)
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
        emailHint: String? = null,
        preferNewAccount: Boolean = false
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
                val profile = fetchUserInfo(result.accessToken)
                val resolvedEmail = profile?.first ?: emailHint
                val accountId = resolveTargetAccountId(
                    emailHint = resolvedEmail,
                    preferNewAccount = preferNewAccount
                )
                savePersistentCredentials(
                    accountId = accountId,
                    refreshToken = activeRefresh,
                    accessToken = result.accessToken,
                    expiresAtMs = result.expiresAtMs,
                    clientId = cleanClientId,
                    clientSecret = effectiveSecret.takeIf { it.isNotBlank() },
                    tokenUri = cleanTokenUri,
                    emailHint = resolvedEmail,
                    displayName = profile?.second
                )
                Result.success(resolvedEmail)
            }
            is TokenRefreshResult.PermanentError -> Result.failure(IllegalStateException(result.message))
            is TokenRefreshResult.TransientError -> Result.failure(IllegalStateException(result.message))
        }
    }

    suspend fun refreshIfPersistentAndExpiring() {
        val ids = synchronized(accountsLock) { loadAccountIdsLocked() }
        for (id in ids) {
            val hasPersistent = !runCatching {
                encryptedPrefs.getString(acctKey(id, FIELD_PERSISTENT_REFRESH_TOKEN), null)
            }.getOrNull().isNullOrBlank()
            if (hasPersistent) {
                getValidAccessToken(accountId = id, forceRefresh = false)
            }
        }
    }

    private fun savePersistentCredentials(
        accountId: String,
        refreshToken: String,
        accessToken: String,
        expiresAtMs: Long,
        clientId: String,
        clientSecret: String?,
        tokenUri: String,
        emailHint: String?,
        displayName: String? = null
    ) {
        accountNeedsReauth[accountId] = false
        accountAuthStates[accountId] = AuthState()
        encryptedPrefs.edit()
            .putString(acctKey(accountId, FIELD_PERSISTENT_REFRESH_TOKEN), refreshToken)
            .putString(acctKey(accountId, FIELD_PERSISTENT_ACCESS_TOKEN), accessToken)
            .putLong(acctKey(accountId, FIELD_PERSISTENT_TOKEN_EXPIRY), expiresAtMs)
            .putString(acctKey(accountId, FIELD_PERSISTENT_CLIENT_ID), clientId)
            .apply {
                if (!clientSecret.isNullOrBlank()) {
                    putString(acctKey(accountId, FIELD_PERSISTENT_CLIENT_SECRET), clientSecret)
                } else {
                    remove(acctKey(accountId, FIELD_PERSISTENT_CLIENT_SECRET))
                }
                putString(acctKey(accountId, FIELD_PERSISTENT_TOKEN_URI), sanitizeTokenUri(tokenUri))
                if (!emailHint.isNullOrBlank()) {
                    putString(acctKey(accountId, FIELD_USER_EMAIL), emailHint.trim())
                }
                if (!displayName.isNullOrBlank()) {
                    putString(acctKey(accountId, FIELD_USER_NAME), displayName.trim())
                }
            }
            .remove(acctKey(accountId, FIELD_AUTH_STATE))
            .remove(acctKey(accountId, FIELD_MANUAL_TOKEN))
            .remove(acctKey(accountId, FIELD_MANUAL_TOKEN_EXPIRY))
            .remove(acctKey(accountId, FIELD_GMS_TOKEN))
            .remove(acctKey(accountId, FIELD_GMS_TOKEN_EXPIRY))
            .putString(KEY_ACTIVE_ACCOUNT_ID, accountId)
            .apply()
        if (!emailHint.isNullOrBlank()) rememberGmail(emailHint)
        reloadAccountsState()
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

    suspend fun handleAuthorizationResult(
        data: Intent?,
        emailHint: String? = null,
        preferNewAccount: Boolean = false
    ): Result<String?> {
        if (data == null) return Result.failure(IllegalArgumentException("Authorization cancelled"))
        val response = AuthorizationResponse.fromIntent(data)
        val ex = AuthorizationException.fromIntent(data)
        if (response == null) {
            return Result.failure(ex ?: IllegalStateException("Missing OAuth authorization response"))
        }

        val tempState = AuthState(response, ex)
        val tokenRequest = response.createTokenExchangeRequest()
        val tokenPair = suspendCancellableCoroutine<Result<Pair<String?, String?>>> { cont ->
            getOrCreateAuthService().performTokenRequest(tokenRequest) { tokenResponse, tokenEx ->
                tempState.update(tokenResponse, tokenEx)
                if (tokenResponse != null) {
                    if (cont.isActive) {
                        cont.resume(Result.success(tokenResponse.accessToken to tokenResponse.idToken))
                    }
                } else {
                    if (cont.isActive) {
                        cont.resume(Result.failure(tokenEx ?: IllegalStateException("Token exchange failed")))
                    }
                }
            }
        }

        return tokenPair.fold(
            onSuccess = { (accessToken, idToken) ->
                val idProfile = parseProfileFromIdToken(idToken)
                val userInfo = if (!accessToken.isNullOrBlank()) fetchUserInfo(accessToken) else null
                val resolvedEmail = userInfo?.first ?: idProfile?.first ?: emailHint
                val resolvedName = userInfo?.second ?: idProfile?.second
                val accountId = resolveTargetAccountId(
                    emailHint = resolvedEmail,
                    preferNewAccount = preferNewAccount
                )
                accountNeedsReauth[accountId] = false
                encryptedPrefs.edit()
                    .remove(acctKey(accountId, FIELD_PERSISTENT_REFRESH_TOKEN))
                    .remove(acctKey(accountId, FIELD_PERSISTENT_ACCESS_TOKEN))
                    .remove(acctKey(accountId, FIELD_PERSISTENT_TOKEN_EXPIRY))
                    .remove(acctKey(accountId, FIELD_PERSISTENT_CLIENT_ID))
                    .remove(acctKey(accountId, FIELD_PERSISTENT_CLIENT_SECRET))
                    .remove(acctKey(accountId, FIELD_PERSISTENT_TOKEN_URI))
                    .remove(acctKey(accountId, FIELD_MANUAL_TOKEN))
                    .remove(acctKey(accountId, FIELD_MANUAL_TOKEN_EXPIRY))
                    .remove(acctKey(accountId, FIELD_GMS_TOKEN))
                    .remove(acctKey(accountId, FIELD_GMS_TOKEN_EXPIRY))
                    .apply {
                        if (!resolvedEmail.isNullOrBlank()) putString(acctKey(accountId, FIELD_USER_EMAIL), resolvedEmail)
                        if (!resolvedName.isNullOrBlank()) putString(acctKey(accountId, FIELD_USER_NAME), resolvedName)
                    }
                    .putString(KEY_ACTIVE_ACCOUNT_ID, accountId)
                    .apply()
                if (!resolvedEmail.isNullOrBlank()) rememberGmail(resolvedEmail)
                persistAuthStateFor(accountId, tempState)
                Result.success(resolvedEmail)
            },
            onFailure = { err -> Result.failure(err) }
        )
    }

    // --- Optional Manual Bearer Token Login ---

    fun setManualAccessToken(
        token: String,
        email: String? = null,
        preferNewAccount: Boolean = false
    ): String {
        val clean = token.trim()
        if (clean.isEmpty()) return effectiveAccountId(null).orEmpty()
        val accountId = resolveTargetAccountId(emailHint = email, preferNewAccount = preferNewAccount)
        accountNeedsReauth[accountId] = false
        encryptedPrefs.edit()
            .putString(acctKey(accountId, FIELD_MANUAL_TOKEN), clean)
            .putLong(acctKey(accountId, FIELD_MANUAL_TOKEN_EXPIRY), System.currentTimeMillis() + 55 * 60_000L)
            .apply {
                if (!email.isNullOrBlank()) putString(acctKey(accountId, FIELD_USER_EMAIL), email.trim())
            }
            .putString(KEY_ACTIVE_ACCOUNT_ID, accountId)
            .apply()
        if (!email.isNullOrBlank()) rememberGmail(email)
        reloadAccountsState()
        return accountId
    }

    suspend fun syncManualTokenExpiry(accountId: String? = null) {
        val targetId = effectiveAccountId(accountId) ?: return
        val manual = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_MANUAL_TOKEN), null) }.getOrNull() ?: return
        val resolved = resolveTokenExpiryMs(manual) ?: return
        encryptedPrefs.edit().putLong(acctKey(targetId, FIELD_MANUAL_TOKEN_EXPIRY), resolved).apply()
        if (resolved <= System.currentTimeMillis()) {
            accountNeedsReauth[targetId] = true
        }
        reloadAccountsState()
    }

    fun updateSubscriptionTier(tier: SubscriptionTier, accountId: String? = null) {
        val targetId = effectiveAccountId(accountId) ?: return
        encryptedPrefs.edit().putString(acctKey(targetId, FIELD_SUB_TIER), tier.name).apply()
        reloadAccountsState()
    }

    fun updateUserEmailIfMissing(email: String?, displayName: String? = null, accountId: String? = null) {
        val targetId = effectiveAccountId(accountId) ?: return
        encryptedPrefs.edit().apply {
            if (!email.isNullOrBlank()) putString(acctKey(targetId, FIELD_USER_EMAIL), email.trim())
            if (!displayName.isNullOrBlank()) putString(acctKey(targetId, FIELD_USER_NAME), displayName.trim())
        }.apply()
        reloadAccountsState()
    }

    fun markNeedsReauth(accountId: String? = null) {
        val targetId = effectiveAccountId(accountId) ?: return
        if (accountNeedsReauth[targetId] != true) {
            accountNeedsReauth[targetId] = true
            reloadAccountsState()
        }
    }

    suspend fun getValidAccessToken(
        forceRefresh: Boolean = false,
        accountId: String? = null
    ): String? {
        val targetId = effectiveAccountId(accountId) ?: return null
        return refreshMutexFor(targetId).withLock {
            val now = System.currentTimeMillis()

            val persistentRefresh = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_REFRESH_TOKEN), null) }.getOrNull()
            val persistentClientId = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_CLIENT_ID), null) }.getOrNull()
            if (!persistentRefresh.isNullOrBlank() && !persistentClientId.isNullOrBlank()) {
                val persistentAccess = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_ACCESS_TOKEN), null) }.getOrNull()
                val persistentExpiry = runCatching { encryptedPrefs.getLong(acctKey(targetId, FIELD_PERSISTENT_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
                if (!forceRefresh && !persistentAccess.isNullOrBlank() && persistentExpiry > 1L && now < (persistentExpiry - TOKEN_REFRESH_BUFFER_MS)) {
                    return@withLock persistentAccess
                }
                val persistentSecret = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_CLIENT_SECRET), null) }.getOrNull()
                val tokenUri = sanitizeTokenUri(runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_TOKEN_URI), null) }.getOrNull())
                val refreshResult = withContext(Dispatchers.IO) {
                    performRefreshRequest(persistentRefresh, persistentClientId, persistentSecret, tokenUri)
                }
                when (refreshResult) {
                    is TokenRefreshResult.Success -> {
                        accountNeedsReauth[targetId] = false
                        encryptedPrefs.edit()
                            .putString(acctKey(targetId, FIELD_PERSISTENT_ACCESS_TOKEN), refreshResult.accessToken)
                            .putLong(acctKey(targetId, FIELD_PERSISTENT_TOKEN_EXPIRY), refreshResult.expiresAtMs)
                            .apply {
                                if (!refreshResult.rotatedRefreshToken.isNullOrBlank()) {
                                    putString(acctKey(targetId, FIELD_PERSISTENT_REFRESH_TOKEN), refreshResult.rotatedRefreshToken)
                                }
                            }
                            .apply()
                        reloadAccountsState()
                        return@withLock refreshResult.accessToken
                    }
                    is TokenRefreshResult.PermanentError -> {
                        encryptedPrefs.edit().putLong(acctKey(targetId, FIELD_PERSISTENT_TOKEN_EXPIRY), 1L).apply()
                        markNeedsReauth(targetId)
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

            val manual = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_MANUAL_TOKEN), null) }.getOrNull()
            if (!manual.isNullOrBlank()) {
                val manualExpiry = runCatching { encryptedPrefs.getLong(acctKey(targetId, FIELD_MANUAL_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
                if (forceRefresh || (manualExpiry > 0L && now >= manualExpiry)) {
                    markNeedsReauth(targetId)
                    return@withLock null
                }
                return@withLock manual
            }

            val gmsToken = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_GMS_TOKEN), null) }.getOrNull()
            val gmsExpiry = runCatching { encryptedPrefs.getLong(acctKey(targetId, FIELD_GMS_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
            if (!gmsToken.isNullOrBlank()) {
                val needsGmsRefresh = forceRefresh || gmsExpiry <= 1L || now >= (gmsExpiry - TOKEN_REFRESH_BUFFER_MS)
                if (!needsGmsRefresh) {
                    return@withLock gmsToken
                }

                withContext(Dispatchers.IO) {
                    runCatching { GoogleAuthUtil.clearToken(context, gmsToken) }
                }

                val renewed = silentRenewGmsToken(targetId)
                if (!renewed.isNullOrBlank()) {
                    val resolvedExpiry = resolveTokenExpiryMs(renewed)
                    val email = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_USER_EMAIL), null) }.getOrNull()
                    if (resolvedExpiry == 1L) {
                        markNeedsReauth(targetId)
                        return@withLock null
                    }
                    if (renewed == gmsToken && resolvedExpiry == null && (forceRefresh || now >= gmsExpiry)) {
                        markNeedsReauth(targetId)
                        return@withLock null
                    }
                    saveGmsToken(targetId, renewed, email, resolvedExpiry)
                    return@withLock renewed
                }

                if (!forceRefresh && gmsExpiry > 1L && now < gmsExpiry - 30_000L) {
                    return@withLock gmsToken
                }
                markNeedsReauth(targetId)
                return@withLock null
            }

            val authState = loadAuthStateFor(targetId)
            if (!authState.isAuthorized) return@withLock null

            if (forceRefresh) {
                authState.needsTokenRefresh = true
            }

            val freshToken = suspendCancellableCoroutine { cont ->
                authState.performActionWithFreshTokens(getOrCreateAuthService()) { accessToken, _, ex ->
                    if (ex != null || accessToken.isNullOrBlank()) {
                        if (cont.isActive) cont.resume(null)
                    } else {
                        accountNeedsReauth[targetId] = false
                        persistAuthStateFor(targetId, authState)
                        if (cont.isActive) cont.resume(accessToken)
                    }
                }
            }
            if (freshToken == null) {
                markNeedsReauth(targetId)
            }
            freshToken
        }
    }

    suspend fun invalidateAndRefreshAccessToken(
        failedToken: String?,
        accountId: String? = null
    ): String? {
        val targetId = effectiveAccountId(accountId) ?: return null
        return refreshMutexFor(targetId).withLock {
            val persistentRefresh = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_REFRESH_TOKEN), null) }.getOrNull()
            val persistentClientId = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_CLIENT_ID), null) }.getOrNull()
            if (!persistentRefresh.isNullOrBlank() && !persistentClientId.isNullOrBlank()) {
                val persistentAccess = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_ACCESS_TOKEN), null) }.getOrNull()
                val persistentExpiry = runCatching { encryptedPrefs.getLong(acctKey(targetId, FIELD_PERSISTENT_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
                if (!persistentAccess.isNullOrBlank() && persistentAccess != failedToken && persistentExpiry > System.currentTimeMillis() + 60_000L) {
                    return@withLock persistentAccess
                }
                val persistentSecret = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_CLIENT_SECRET), null) }.getOrNull()
                val tokenUri = sanitizeTokenUri(runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_PERSISTENT_TOKEN_URI), null) }.getOrNull())
                return@withLock when (val refreshResult = withContext(Dispatchers.IO) {
                    performRefreshRequest(persistentRefresh, persistentClientId, persistentSecret, tokenUri)
                }) {
                    is TokenRefreshResult.Success -> {
                        accountNeedsReauth[targetId] = false
                        encryptedPrefs.edit()
                            .putString(acctKey(targetId, FIELD_PERSISTENT_ACCESS_TOKEN), refreshResult.accessToken)
                            .putLong(acctKey(targetId, FIELD_PERSISTENT_TOKEN_EXPIRY), refreshResult.expiresAtMs)
                            .apply {
                                if (!refreshResult.rotatedRefreshToken.isNullOrBlank()) {
                                    putString(acctKey(targetId, FIELD_PERSISTENT_REFRESH_TOKEN), refreshResult.rotatedRefreshToken)
                                }
                            }
                            .apply()
                        reloadAccountsState()
                        refreshResult.accessToken
                    }
                    is TokenRefreshResult.PermanentError -> {
                        encryptedPrefs.edit().putLong(acctKey(targetId, FIELD_PERSISTENT_TOKEN_EXPIRY), 1L).apply()
                        markNeedsReauth(targetId)
                        null
                    }
                    is TokenRefreshResult.TransientError -> null
                }
            }

            val manual = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_MANUAL_TOKEN), null) }.getOrNull()
            if (!manual.isNullOrBlank()) {
                if (manual != failedToken) return@withLock manual
                encryptedPrefs.edit().putLong(acctKey(targetId, FIELD_MANUAL_TOKEN_EXPIRY), 1L).apply()
                markNeedsReauth(targetId)
                return@withLock null
            }

            val gmsToken = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_GMS_TOKEN), null) }.getOrNull()
            if (!gmsToken.isNullOrBlank()) {
                val gmsExpiry = runCatching { encryptedPrefs.getLong(acctKey(targetId, FIELD_GMS_TOKEN_EXPIRY), 0L) }.getOrDefault(0L)
                if (gmsToken != failedToken && gmsExpiry > System.currentTimeMillis() + 60_000L) {
                    return@withLock gmsToken
                }
                withContext(Dispatchers.IO) {
                    runCatching { GoogleAuthUtil.clearToken(context, gmsToken) }
                }
                val renewed = silentRenewGmsToken(targetId)
                if (!renewed.isNullOrBlank() && renewed != failedToken) {
                    val resolvedExpiry = resolveTokenExpiryMs(renewed)
                    if (resolvedExpiry != 1L) {
                        val email = runCatching { encryptedPrefs.getString(acctKey(targetId, FIELD_USER_EMAIL), null) }.getOrNull()
                        saveGmsToken(targetId, renewed, email, resolvedExpiry)
                        return@withLock renewed
                    }
                }
                encryptedPrefs.edit().putLong(acctKey(targetId, FIELD_GMS_TOKEN_EXPIRY), 1L).apply()
                markNeedsReauth(targetId)
                return@withLock null
            }

            val authState = loadAuthStateFor(targetId)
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
                        accountNeedsReauth[targetId] = false
                        persistAuthStateFor(targetId, authState)
                        if (cont.isActive) cont.resume(accessToken)
                    }
                }
            }
            if (freshToken == null) {
                markNeedsReauth(targetId)
            }
            freshToken
        }
    }

    suspend fun getDriveMountTokenInfo(
        forceRefresh: Boolean = false,
        accountId: String? = null
    ): DriveTokenInfo? {
        val targetId = effectiveAccountId(accountId) ?: return null
        var token = getValidAccessToken(forceRefresh = forceRefresh, accountId = targetId) ?: return null
        var inspected = inspectTokenForDrive(token)
        if (inspected != null && inspected.first == 1L) {
            token = invalidateAndRefreshAccessToken(token, accountId = targetId) ?: return null
            inspected = inspectTokenForDrive(token)
        }
        val status = getAccountStatus(targetId)
        val fallbackExpiry = status.tokenExpiresAtMs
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

    private suspend fun silentRenewGmsToken(accountId: String): String? = suspendCancellableCoroutine { cont ->
        runCatching {
            val email = encryptedPrefs.getString(acctKey(accountId, FIELD_USER_EMAIL), null)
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

    fun removeAccount(accountId: String) {
        cancelDesktopLoopback()
        accountNeedsReauth.remove(accountId)
        accountAuthStates.remove(accountId)
        accountRefreshMutexes.remove(accountId)
        synchronized(accountsLock) {
            val editor = encryptedPrefs.edit()
            for (field in PER_ACCOUNT_FIELDS) {
                editor.remove(acctKey(accountId, field))
            }
            val remaining = loadAccountIdsLocked().filterNot { it == accountId }
            editor.putString(KEY_ACCOUNTS_INDEX, JSONArray(remaining).toString())
            val currentActive = encryptedPrefs.getString(KEY_ACTIVE_ACCOUNT_ID, null)
            if (currentActive == accountId) {
                val next = remaining.firstOrNull()
                if (next != null) {
                    editor.putString(KEY_ACTIVE_ACCOUNT_ID, next)
                } else {
                    editor.remove(KEY_ACTIVE_ACCOUNT_ID)
                }
            }
            editor.apply()
        }
        reloadAccountsState()
    }

    fun signOut() {
        val targetId = effectiveAccountId(null) ?: return
        removeAccount(targetId)
    }

    fun dispose() {
        cancelDesktopLoopback()
        runCatching { authService?.dispose() }
        authService = null
    }

    private fun findAccountIdByEmail(email: String?): String? {
        val clean = email?.trim()?.lowercase()?.takeIf { it.contains("@") } ?: return null
        return synchronized(accountsLock) {
            loadAccountIdsLocked().firstOrNull { id ->
                encryptedPrefs.getString(acctKey(id, FIELD_USER_EMAIL), null)
                    ?.trim()?.lowercase() == clean
            }
        }
    }

    private fun parseProfileFromIdToken(idToken: String?): Pair<String?, String?>? {
        if (idToken.isNullOrBlank()) return null
        return runCatching {
            val parts = idToken.split(".")
            if (parts.size >= 2) {
                val payloadJson = String(
                    android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
                )
                val obj = JSONObject(payloadJson)
                val email = obj.optString("email").takeIf { it.isNotBlank() }
                val name = obj.optString("name").takeIf { it.isNotBlank() }
                email to name
            } else null
        }.getOrNull()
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
