package com.jua.colab.mcp

import com.jua.colab.data.local.PreferencesRepository
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.engine.ColabSessionManager
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class EmbeddedMcpServer(
    private val sessionManager: ColabSessionManager,
    private val dispatcher: McpToolDispatcher,
    private val preferencesRepository: PreferencesRepository
) {
    private val lifecycleMutex = Mutex()
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var boundPort: Int? = null
    private val activeSseClients = AtomicInteger(0)

    suspend fun start(port: Int = 8765) = lifecycleMutex.withLock {
        if (server != null) {
            if (boundPort == port) return@withLock
            runCatching { server?.stop(gracePeriodMillis = 200, timeoutMillis = 1000) }
            server = null
            boundPort = null
        }
        preferencesRepository.ensureBearerToken()

        runCatching {
            val ktorServer = embeddedServer(CIO, host = "127.0.0.1", port = port) {
                routing {
                    get("/health") {
                        call.respondText("{\"status\":\"ok\"}", ContentType.Application.Json)
                    }

                    post("/mcp") {
                        val prefs = preferencesRepository.preferencesFlow.first()
                        if (prefs.mcpRequireAuth && !isAuthorized(call.request.header(HttpHeaders.Authorization), prefs.mcpBearerToken)) {
                            sessionManager.activeEngine.logMcpAudit("auth", null, "Rejected unauthorized POST /mcp", 0L, "DENIED")
                            call.respondText(
                                "{\"error\":\"Unauthorized\"}",
                                ContentType.Application.Json,
                                HttpStatusCode.Unauthorized
                            )
                            return@post
                        }

                        val startMs = System.currentTimeMillis()
                        val body = call.receiveText()
                        val (responseJson, meta) = dispatcher.handleJsonRpc(body)
                        val (toolOrMethod, status) = meta
                        val duration = System.currentTimeMillis() - startMs

                        if (toolOrMethod != null && toolOrMethod !in setOf("ping", "notifications/initialized")) {
                            sessionManager.activeEngine.logMcpAudit(
                                method = "POST /mcp",
                                toolName = toolOrMethod,
                                argsSummary = body.take(140),
                                durationMs = duration,
                                status = status
                            )
                        }

                        if (responseJson == null) {
                            call.respondText("", ContentType.Application.Json, HttpStatusCode.Accepted)
                        } else {
                            call.respondText(responseJson, ContentType.Application.Json, HttpStatusCode.OK)
                        }
                    }

                    delete("/mcp") {
                        val prefs = preferencesRepository.preferencesFlow.first()
                        if (prefs.mcpRequireAuth && !isAuthorized(call.request.header(HttpHeaders.Authorization), prefs.mcpBearerToken)) {
                            call.respondText(
                                "{\"error\":\"Unauthorized\"}",
                                ContentType.Application.Json,
                                HttpStatusCode.Unauthorized
                            )
                            return@delete
                        }
                        call.respondText("", ContentType.Application.Json, HttpStatusCode.NoContent)
                    }

                    get("/mcp") {
                        val prefs = preferencesRepository.preferencesFlow.first()
                        if (prefs.mcpRequireAuth && !isAuthorized(call.request.header(HttpHeaders.Authorization), prefs.mcpBearerToken)) {
                            call.respondText(
                                "{\"error\":\"Unauthorized\"}",
                                ContentType.Application.Json,
                                HttpStatusCode.Unauthorized
                            )
                            return@get
                        }

                        val count = activeSseClients.incrementAndGet()
                        sessionManager.updateMcpServerState(McpServerState.Running(port, count))
                        try {
                            call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                                val writeMutex = Mutex()
                                write("event: endpoint\ndata: /mcp\n\n")
                                flush()

                                coroutineScope {
                                    val heartbeatJob = launch {
                                        while (isActive) {
                                            delay(15_000L)
                                            writeMutex.withLock {
                                                write(": keepalive\n\n")
                                                flush()
                                            }
                                        }
                                    }
                                    try {
                                        sessionManager.activeEngine.workspaceEvents.collect { event ->
                                            val payload = buildJsonObject {
                                                put("actor", event.actor.name)
                                                put("message", event.message)
                                            }.toString()
                                            writeMutex.withLock {
                                                write("event: workspace_event\ndata: $payload\n\n")
                                                flush()
                                            }
                                        }
                                    } finally {
                                        heartbeatJob.cancel()
                                    }
                                }
                            }
                        } finally {
                            val remaining = activeSseClients.decrementAndGet().coerceAtLeast(0)
                            if (server != null) {
                                sessionManager.updateMcpServerState(McpServerState.Running(port, remaining))
                            }
                        }
                    }
                }
            }.start(wait = false)

            server = ktorServer
            boundPort = port
            sessionManager.updateMcpServerState(McpServerState.Running(port, activeSseClients.get()))
        }.onFailure { err ->
            server = null
            boundPort = null
            sessionManager.updateMcpServerState(McpServerState.Error(err.message ?: "Failed to bind 127.0.0.1:$port"))
        }
    }

    fun stop() {
        runCatching { server?.stop(gracePeriodMillis = 400, timeoutMillis = 1500) }
        server = null
        boundPort = null
        activeSseClients.set(0)
        sessionManager.updateMcpServerState(McpServerState.Stopped)
    }

    private fun isAuthorized(authHeader: String?, expectedToken: String): Boolean {
        if (authHeader.isNullOrBlank() || expectedToken.isBlank()) return false
        val prefix = "Bearer "
        if (!authHeader.startsWith(prefix, ignoreCase = true)) return false
        val provided = authHeader.substring(prefix.length).trim()
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            expectedToken.toByteArray(Charsets.UTF_8)
        )
    }
}
