package com.jua.colab

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.colab.ColabControlApi
import com.jua.colab.data.download.FileDownloadManager
import com.jua.colab.data.jupyter.JupyterSessionClient
import com.jua.colab.data.local.ColabMcpDatabase
import com.jua.colab.data.local.PreferencesRepository
import com.jua.colab.domain.model.RuntimeSessionState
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
    val colabControlApi by lazy { ColabControlApi(authRepository, preferencesRepository) }
    val jupyterClient by lazy { JupyterSessionClient() }

    val workspaceEngine by lazy {
        ColabWorkspaceEngine(
            database = database,
            preferencesRepository = preferencesRepository,
            authRepository = authRepository,
            colabControlApi = colabControlApi,
            jupyterClient = jupyterClient
        )
    }

    val fileDownloadManager by lazy {
        FileDownloadManager(
            context = this,
            downloadDao = database.fileDownloadDao(),
            jupyterClient = jupyterClient,
            colabControlApi = colabControlApi,
            runtimeStateFlow = workspaceEngine.runtimeState
        )
    }

    val mcpDispatcher by lazy { McpToolDispatcher(workspaceEngine, database) }
    val mcpServer by lazy { EmbeddedMcpServer(workspaceEngine, mcpDispatcher, preferencesRepository) }
    val tunnelManager by lazy { CloudflaredTunnelManager(this, workspaceEngine) }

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
            var lastConnectedRuntimeId: String? = null
            workspaceEngine.runtimeState.collect { state ->
                if (state is RuntimeSessionState.Connected) {
                    val rtId = state.runtime.runtimeId
                    if (lastConnectedRuntimeId != rtId) {
                        lastConnectedRuntimeId = rtId
                        runCatching { ColabMcpForegroundService.startVmKeepAlive(this@ColabMcpApplication) }
                    }
                } else if (state is RuntimeSessionState.Disconnected) {
                    lastConnectedRuntimeId = null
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
                        workspaceEngine.onNetworkConnectivityRestored()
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
