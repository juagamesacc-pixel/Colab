package com.jua.colab.data.local

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.SecureRandom

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "colab_mcp_settings")

data class AppPreferences(
    val mcpBearerToken: String = "",
    val mcpRequireAuth: Boolean = true,
    val mcpTunnelEnabled: Boolean = true,
    val mcpPort: Int = 8765,
    val followAgent: Boolean = true,
    val confirmCodeExecution: Boolean = false,
    val oauthClientId: String = "",
    val gcpQuotaProject: String = "",
    val darkTheme: Boolean = true
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val MCP_BEARER_TOKEN = stringPreferencesKey("mcp_bearer_token")
        val MCP_REQUIRE_AUTH = booleanPreferencesKey("mcp_require_auth")
        val MCP_TUNNEL_ENABLED = booleanPreferencesKey("mcp_tunnel_enabled")
        val MCP_PORT = intPreferencesKey("mcp_port")
        val FOLLOW_AGENT = booleanPreferencesKey("follow_agent")
        val CONFIRM_EXECUTION = booleanPreferencesKey("confirm_code_execution")
        val OAUTH_CLIENT_ID = stringPreferencesKey("oauth_client_id")
        val GCP_QUOTA_PROJECT = stringPreferencesKey("gcp_quota_project")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
    }

    val preferencesFlow: Flow<AppPreferences> = context.dataStore.data.map { prefs ->
        AppPreferences(
            mcpBearerToken = prefs[Keys.MCP_BEARER_TOKEN].orEmpty(),
            mcpRequireAuth = prefs[Keys.MCP_REQUIRE_AUTH] ?: true,
            mcpTunnelEnabled = prefs[Keys.MCP_TUNNEL_ENABLED] ?: true,
            mcpPort = prefs[Keys.MCP_PORT] ?: 8765,
            followAgent = prefs[Keys.FOLLOW_AGENT] ?: true,
            confirmCodeExecution = prefs[Keys.CONFIRM_EXECUTION] ?: false,
            oauthClientId = prefs[Keys.OAUTH_CLIENT_ID].orEmpty(),
            gcpQuotaProject = prefs[Keys.GCP_QUOTA_PROJECT].orEmpty(),
            darkTheme = prefs[Keys.DARK_THEME] ?: true
        )
    }

    suspend fun ensureBearerToken(): String {
        val current = context.dataStore.data.first()[Keys.MCP_BEARER_TOKEN]
        if (!current.isNullOrBlank()) return current
        val fresh = generateSecureToken()
        context.dataStore.edit { it[Keys.MCP_BEARER_TOKEN] = fresh }
        return fresh
    }

    suspend fun regenerateBearerToken(): String {
        val fresh = generateSecureToken()
        context.dataStore.edit { it[Keys.MCP_BEARER_TOKEN] = fresh }
        return fresh
    }

    suspend fun setMcpRequireAuth(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MCP_REQUIRE_AUTH] = enabled }
    }

    suspend fun setMcpTunnelEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MCP_TUNNEL_ENABLED] = enabled }
    }

    suspend fun setFollowAgent(enabled: Boolean) {
        context.dataStore.edit { it[Keys.FOLLOW_AGENT] = enabled }
    }

    suspend fun setConfirmCodeExecution(enabled: Boolean) {
        context.dataStore.edit { it[Keys.CONFIRM_EXECUTION] = enabled }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setOAuthConfig(clientId: String, quotaProject: String) {
        context.dataStore.edit {
            it[Keys.OAUTH_CLIENT_ID] = clientId.trim()
            it[Keys.GCP_QUOTA_PROJECT] = quotaProject.trim()
        }
    }

    private fun generateSecureToken(): String {
        val bytes = ByteArray(32) // 256-bit random token
        SecureRandom().nextBytes(bytes)
        return "cmcp_" + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
