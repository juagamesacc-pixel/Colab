package com.jua.colab

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.local.ColabMcpDatabase
import com.jua.colab.data.local.PreferencesRepository
import com.jua.colab.engine.ColabSessionManager
import com.jua.colab.engine.ColabWorkspaceEngine
import com.jua.colab.mcp.EmbeddedMcpServer
import com.jua.colab.mcp.McpToolDispatcher
import com.jua.colab.service.ColabMcpForegroundService
import com.jua.colab.tunnel.CloudflaredTunnelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ColabMcpApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    val database by lazy { ColabMcpDatabase.getInstance(this) }
    val preferencesRepository by lazy { PreferencesRepository(this) }
    val authRepository by lazy { AuthRepository(this) }

    val sessionManager by lazy {
        ColabSessionManager(
            context = this,
            database = database,
            preferencesRepository = preferencesRepository,
            authRepository = authRepository
        )
    }

    val workspaceEngine: ColabWorkspaceEngine
        get() = sessionManager.activeEngine

    val fileDownloadManager
        get() = sessionManager.activeDownloadManager

    val mcpDispatcher by lazy { McpToolDispatcher(sessionManager, database) }
    val mcpServer by lazy { EmbeddedMcpServer(sessionManager, mcpDispatcher, preferencesRepository) }
    val tunnelManager by lazy { CloudflaredTunnelManager(this, sessionManager) }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            preferencesRepository.ensureBearerToken()
            authRepository.refreshIfPersistentAndExpiring()
        }
        observeVmConnectionForKeepAlive()
        registerNetworkChangeListener()
    }

    private fun observeVmConnectionForKeepAlive() {
        appScope.launch {
            var wasAnyVmActive = false
            sessionManager.hasAnyActiveVm.collect { anyActive ->
                if (anyActive && !wasAnyVmActive) {
                    wasAnyVmActive = true
                    runCatching { ColabMcpForegroundService.startVmKeepAlive(this@ColabMcpApplication) }
                } else if (!anyActive) {
                    wasAnyVmActive = false
                }
            }
        }
    }

    private fun registerNetworkChangeListener() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            var activeNetworkSeen = false
            var lastNetworkId: Network? = null
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!activeNetworkSeen) {
                        activeNetworkSeen = true
                        lastNetworkId = network
                        return
                    }
                    if (lastNetworkId != network) {
                        lastNetworkId = network
                        sessionManager.onNetworkConnectivityRestored()
                    }
                }

                override fun onLost(network: Network) {
                    if (lastNetworkId == network) {
                        lastNetworkId = null
                    }
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }
    }

    override fun onTerminate() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        }
        authRepository.dispose()
        super.onTerminate()
    }
}
