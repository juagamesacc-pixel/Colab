package com.jua.colab.mcp

import com.jua.colab.data.jupyter.IpynbSerializer
import com.jua.colab.data.local.ColabMcpDatabase
import com.jua.colab.domain.model.ActorSource
import com.jua.colab.domain.model.CellOutput
import com.jua.colab.domain.model.CellType
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.engine.ColabSessionManager
import com.jua.colab.engine.ColabWorkspaceEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class McpToolDispatcher(
    private val sessionManager: ColabSessionManager,
    private val database: ColabMcpDatabase
) {
    private val engine: ColabWorkspaceEngine
        get() = sessionManager.activeEngine

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    suspend fun handleJsonRpc(rawBody: String): Pair<String?, Pair<String?, String>> {
        val parsed = runCatching { json.parseToJsonElement(rawBody) }.getOrNull()
            ?: return errorResponse(JsonNull, -32700, "Parse error: invalid JSON") to ("parse_error" to "ERROR")

        if (parsed is JsonArray) {
            if (parsed.isEmpty()) {
                return errorResponse(JsonNull, -32600, "Invalid Request: empty batch") to ("invalid_request" to "ERROR")
            }
            val responses = mutableListOf<JsonElement>()
            var lastMethod: String? = null
            var lastStatus = "OK"
            for (item in parsed) {
                val itemObj = item as? JsonObject
                if (itemObj == null) {
                    responses += json.parseToJsonElement(errorResponse(JsonNull, -32600, "Invalid Request"))
                    lastStatus = "ERROR"
                    continue
                }
                val (respStr, meta) = handleSingleObject(itemObj)
                lastMethod = meta.first ?: lastMethod
                if (meta.second != "OK") lastStatus = meta.second
                if (respStr != null) {
                    responses += json.parseToJsonElement(respStr)
                }
            }
            val out = if (responses.isEmpty()) null else JsonArray(responses).toString()
            return out to (lastMethod to lastStatus)
        }

        val root = parsed as? JsonObject
            ?: return errorResponse(JsonNull, -32600, "Invalid Request: expected JSON object") to ("invalid_request" to "ERROR")

        return handleSingleObject(root)
    }

    private suspend fun handleSingleObject(root: JsonObject): Pair<String?, Pair<String?, String>> {
        val idElement = root["id"]
        val method = root.str("method").orEmpty()
        val params = root.obj("params") ?: buildJsonObject {}

        // JSON-RPC notifications have no id
        if (idElement == null || idElement is JsonNull) {
            return null to (method to "OK")
        }

        return when (method) {
            "initialize" -> {
                val clientProto = params.str("protocolVersion") ?: "2025-11-25"
                val supported = setOf("2026-07-28", "2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
                val negotiated = if (clientProto in supported) clientProto else "2025-03-26"
                val result = buildJsonObject {
                    put("protocolVersion", negotiated)
                    putJsonObject("capabilities") {
                        putJsonObject("tools") { put("listChanged", false) }
                        putJsonObject("resources") { put("subscribe", false); put("listChanged", false) }
                        putJsonObject("logging") {}
                    }
                    putJsonObject("serverInfo") {
                        put("name", "colab-mcp-android")
                        put("version", "1.0.0")
                    }
                }
                successResponse(idElement, result) to (method to "OK")
            }

            "ping" -> successResponse(idElement, buildJsonObject {}) to (method to "OK")

            "tools/list" -> {
                val result = buildJsonObject { put("tools", buildToolCatalog()) }
                successResponse(idElement, result) to (method to "OK")
            }

            "tools/call" -> {
                val toolName = params.str("name").orEmpty()
                val args = params.obj("arguments") ?: buildJsonObject {}
                val (toolPayload, status) = dispatchTool(toolName, args)
                successResponse(idElement, toolPayload) to (toolName to status)
            }

            "resources/list" -> {
                val result = buildJsonObject {
                    putJsonArray("resources") {
                        add(resourceMeta("colab://notebook/current", "Current Notebook (.ipynb)", "application/x-ipynb+json"))
                        add(resourceMeta("colab://runtime/status", "Active Runtime & Kernel Status", "application/json"))
                        add(resourceMeta("colab://logs/recent", "Recent MCP Audit Logs", "application/json"))
                    }
                }
                successResponse(idElement, result) to (method to "OK")
            }

            "resources/read" -> {
                val uri = params.str("uri").orEmpty()
                val readResult = readResource(uri)
                if (readResult == null) {
                    errorResponse(idElement, -32602, "Unknown resource URI: $uri") to (method to "ERROR")
                } else {
                    successResponse(idElement, readResult) to (method to "OK")
                }
            }

            else -> errorResponse(idElement, -32601, "Method not found: $method") to (method to "ERROR")
        }
    }

    private suspend fun dispatchTool(
        name: String,
        args: JsonObject
    ): Pair<JsonObject, String> {
        val targetEngine = sessionManager.resolveEngine(args.str("session_id"))
        // Optional user approval gate for sensitive execution / deletion actions
        val sensitiveTools = setOf("run_cell", "run_all_cells", "run_shell_command", "delete_runtime", "delete_file")
        if (name in sensitiveTools) {
            val approved = targetEngine.requestExecutionApprovalIfEnabled(name, args.toString().take(160))
            if (!approved) {
                return toolError("Execution denied or timed out awaiting user confirmation on Android device.") to "DENIED"
            }
        }

        return when (name) {
            "list_sessions" -> {
                val arr = buildJsonArray {
                    sessionManager.sessions.value.forEach { s ->
                        val rtStatus = when (val rt = s.runtimeState) {
                            is RuntimeSessionState.Connected -> "connected"
                            is RuntimeSessionState.Provisioning -> "provisioning"
                            is RuntimeSessionState.Error -> "error"
                            RuntimeSessionState.Disconnected -> "disconnected"
                        }
                        val rtLabel = (s.runtimeState as? RuntimeSessionState.Connected)?.runtime?.label.orEmpty()
                        add(buildJsonObject {
                            put("session_id", s.sessionId)
                            put("account_id", s.accountId)
                            put("email", s.email ?: "")
                            put("display_name", s.displayName ?: "")
                            put("subscription_tier", s.subscriptionTier.label)
                            put("auth_mode", s.authMode)
                            put("needs_reauth", s.needsReauth)
                            put("runtime_status", rtStatus)
                            put("runtime_label", rtLabel)
                            put("is_active", s.isActive)
                        })
                    }
                }
                toolText(arr.toString()) to "OK"
            }

            "switch_session" -> {
                val target = args.str("session_id") ?: args.str("email")
                    ?: return toolError("Missing required parameter: session_id (or email)") to "ERROR"
                val switched = sessionManager.switchToSession(target)
                    ?: return toolError("Session not found for '$target'. Call list_sessions to see available sessions.") to "ERROR"
                val acc = switched.engine.accountStatus.value
                toolText(
                    buildJsonObject {
                        put("status", "switched")
                        put("session_id", switched.sessionId)
                        put("account_id", switched.accountId)
                        put("email", acc.email ?: "")
                        put("subscription_tier", acc.subscriptionTier.label)
                    }.toString()
                ) to "OK"
            }

            "get_account_status" -> {
                val acc = targetEngine.accountStatus.value
                toolText(
                    buildJsonObject {
                        put("is_signed_in", acc.isSignedIn)
                        put("account_id", acc.accountId)
                        put("email", acc.email ?: "")
                        put("display_name", acc.displayName ?: "")
                        put("subscription_tier", acc.subscriptionTier.label)
                        put("gcp_quota_project", acc.gcpQuotaProject)
                        put("total_sessions", sessionManager.sessions.value.size)
                    }.toString()
                ) to "OK"
            }

            "list_hardware_specs" -> {
                targetEngine.refreshAccountAndSpecs()
                val specs = targetEngine.runtimeSpecs.value
                val arr = buildJsonArray {
                    specs.forEach { s ->
                        add(buildJsonObject {
                            put("id", s.id)
                            put("label", s.label)
                            put("accelerator", s.accelerator)
                            put("variant", s.variant)
                            put("shape", s.shape)
                            put("vram", s.vramLabel)
                            put("ram", s.ramLabel)
                            put("eligible", s.isEligible)
                        })
                    }
                }
                toolText(arr.toString()) to "OK"
            }

            "get_active_runtime" -> {
                toolText(runtimeStatusJson(targetEngine).toString()) to "OK"
            }

            "create_runtime" -> {
                val accel = args.str("accelerator") ?: "T4"
                val variant = args.str("variant") ?: "VARIANT_GPU"
                val shape = args.str("shape") ?: "SHAPE_STANDARD"
                val res = targetEngine.provisionRuntime(accel, variant, ActorSource.MCP_AGENT, shape)
                res.fold(
                    onSuccess = { rt ->
                        toolText(buildJsonObject {
                            put("status", "connected")
                            put("runtime_id", rt.runtimeId)
                            put("label", rt.label)
                            put("kernel_id", rt.kernelId ?: "")
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Failed to create runtime") to "ERROR" }
                )
            }

            "delete_runtime" -> {
                val res = targetEngine.disconnectRuntime(ActorSource.MCP_AGENT)
                res.fold(
                    onSuccess = { toolText("{\"status\":\"disconnected\"}") to "OK" },
                    onFailure = { err -> toolError(err.message ?: "Failed to delete runtime") to "ERROR" }
                )
            }

            "get_notebook" -> {
                val doc = targetEngine.notebook.value
                val out = buildJsonObject {
                    put("id", doc.id)
                    put("name", doc.name)
                    put("path", doc.path ?: "")
                    put("is_dirty", doc.isDirty)
                    putJsonArray("cells") {
                        doc.cells.forEachIndexed { idx, c ->
                            add(buildJsonObject {
                                put("index", idx)
                                put("cell_id", c.cellId)
                                put("type", c.type.name)
                                put("execution_count", c.executionCount)
                                put("state", c.state.name)
                                put("source", c.source)
                                put("outputs_count", c.outputs.size)
                            })
                        }
                    }
                }
                toolText(out.toString()) to "OK"
            }

            "new_notebook" -> {
                val nbName = args.str("name") ?: "Untitled.ipynb"
                val doc = targetEngine.newNotebook(nbName, ActorSource.MCP_AGENT)
                toolText(buildJsonObject {
                    put("id", doc.id)
                    put("name", doc.name)
                }.toString()) to "OK"
            }

            "open_notebook" -> {
                val path = args.str("path")
                    ?: return toolError("Missing required parameter: path") to "ERROR"
                targetEngine.openNotebook(path, ActorSource.MCP_AGENT).fold(
                    onSuccess = { doc ->
                        toolText(buildJsonObject {
                            put("name", doc.name)
                            put("cells", doc.cells.size)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Failed to open notebook") to "ERROR" }
                )
            }

            "save_notebook" -> {
                val path = args.str("path")
                targetEngine.saveNotebook(path, ActorSource.MCP_AGENT).fold(
                    onSuccess = { saved ->
                        toolText(buildJsonObject {
                            put("saved_path", saved)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Failed to save notebook") to "ERROR" }
                )
            }

            "create_cell" -> {
                val idx = args.int("index")
                val typeStr = args.str("type")?.uppercase() ?: "CODE"
                val cellType = if (typeStr == "MARKDOWN") CellType.MARKDOWN else CellType.CODE
                val source = args.str("source") ?: ""
                val created = targetEngine.createCell(idx, cellType, source, ActorSource.MCP_AGENT)
                toolText(buildJsonObject {
                    put("cell_id", created.cellId)
                    put("type", created.type.name)
                }.toString()) to "OK"
            }

            "update_cell" -> {
                val cellId = args.str("cell_id")
                    ?: return toolError("Missing required parameter: cell_id") to "ERROR"
                val source = args.str("source")
                    ?: return toolError("Missing required parameter: source") to "ERROR"
                targetEngine.updateCell(cellId, source, ActorSource.MCP_AGENT).fold(
                    onSuccess = { c ->
                        toolText(buildJsonObject {
                            put("cell_id", c.cellId)
                            put("updated", true)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Update failed") to "ERROR" }
                )
            }

            "delete_cell" -> {
                val cellId = args.str("cell_id")
                    ?: return toolError("Missing required parameter: cell_id") to "ERROR"
                targetEngine.deleteCell(cellId, ActorSource.MCP_AGENT).fold(
                    onSuccess = { toolText("{\"deleted\":true}") to "OK" },
                    onFailure = { err -> toolError(err.message ?: "Delete failed") to "ERROR" }
                )
            }

            "move_cell" -> {
                val cellId = args.str("cell_id")
                    ?: return toolError("Missing required parameter: cell_id") to "ERROR"
                val newIdx = args.int("new_index")
                    ?: return toolError("Missing required parameter: new_index") to "ERROR"
                targetEngine.moveCell(cellId, newIdx, ActorSource.MCP_AGENT).fold(
                    onSuccess = {
                        toolText(buildJsonObject {
                            put("moved", true)
                            put("new_index", newIdx)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Move failed") to "ERROR" }
                )
            }

            "clear_outputs" -> {
                val cellId = args.str("cell_id")
                targetEngine.clearOutputs(cellId, ActorSource.MCP_AGENT)
                toolText("{\"cleared\":true}") to "OK"
            }

            "run_cell" -> {
                val cellId = args.str("cell_id")
                    ?: return toolError("Missing required parameter: cell_id") to "ERROR"
                val timeout = args.int("timeout_sec")?.takeIf { it > 0 }
                targetEngine.runCell(cellId, timeout, ActorSource.MCP_AGENT).fold(
                    onSuccess = { res -> formatExecutionContent(res.outputs, res.executionCount, res.durationMs) to "OK" },
                    onFailure = { err -> toolError(err.message ?: "Execution failed") to "ERROR" }
                )
            }

            "run_all_cells" -> {
                targetEngine.runAllCells(ActorSource.MCP_AGENT).fold(
                    onSuccess = { results ->
                        val summary = buildJsonArray {
                            results.forEach { r ->
                                add(buildJsonObject {
                                    put("cell_id", r.cellId)
                                    put("state", r.state.name)
                                    put("duration_ms", r.durationMs)
                                    put("outputs_count", r.outputs.size)
                                })
                            }
                        }
                        toolText(summary.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Run all failed") to "ERROR" }
                )
            }

            "interrupt_kernel" -> {
                targetEngine.interruptKernel(ActorSource.MCP_AGENT).fold(
                    onSuccess = { toolText("{\"interrupted\":true}") to "OK" },
                    onFailure = { err -> toolError(err.message ?: "Interrupt failed") to "ERROR" }
                )
            }

            "restart_kernel" -> {
                targetEngine.restartKernel(ActorSource.MCP_AGENT).fold(
                    onSuccess = { toolText("{\"restarted\":true}") to "OK" },
                    onFailure = { err -> toolError(err.message ?: "Restart failed") to "ERROR" }
                )
            }

            "mount_google_drive" -> {
                targetEngine.mountGoogleDrive(ActorSource.MCP_AGENT).fold(
                    onSuccess = { msg ->
                        toolText(buildJsonObject {
                            put("mounted", true)
                            put("message", msg)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Drive mount failed") to "ERROR" }
                )
            }

            "send_input" -> {
                val cellId = args.str("cell_id")
                    ?: return toolError("Missing required parameter: cell_id") to "ERROR"
                val value = args.str("value")
                    ?: return toolError("Missing required parameter: value") to "ERROR"
                val ok = targetEngine.sendCellInput(cellId, value)
                if (ok) toolText("{\"submitted\":true}") to "OK"
                else toolError("Failed to submit input: kernel socket not ready") to "ERROR"
            }

            "get_cell_output" -> {
                val cellId = args.str("cell_id")
                    ?: return toolError("Missing required parameter: cell_id") to "ERROR"
                val cell = targetEngine.notebook.value.cells.firstOrNull { it.cellId == cellId }
                    ?: return toolError("Cell $cellId not found") to "ERROR"
                formatExecutionContent(cell.outputs, cell.executionCount, 0L) to "OK"
            }

            "list_files" -> {
                val path = args.str("path") ?: ""
                targetEngine.listFiles(path, ActorSource.MCP_AGENT).fold(
                    onSuccess = { list ->
                        val arr = buildJsonArray {
                            list.forEach { f ->
                                add(buildJsonObject {
                                    put("name", f.name)
                                    put("path", f.path)
                                    put("type", f.type)
                                    put("size_bytes", f.sizeBytes)
                                })
                            }
                        }
                        toolText(arr.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "List files failed") to "ERROR" }
                )
            }

            "read_file" -> {
                val path = args.str("path")
                    ?: return toolError("Missing required parameter: path") to "ERROR"
                targetEngine.readFile(path).fold(
                    onSuccess = { (content, format) ->
                        toolText(buildJsonObject {
                            put("path", path)
                            put("format", format)
                            put("content", content)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Read file failed") to "ERROR" }
                )
            }

            "write_file" -> {
                val path = args.str("path")
                    ?: return toolError("Missing required parameter: path") to "ERROR"
                val content = args.str("content")
                    ?: return toolError("Missing required parameter: content") to "ERROR"
                val isBase64 = args.bool("is_base64") ?: false
                targetEngine.writeFile(path, content, isBase64, ActorSource.MCP_AGENT).fold(
                    onSuccess = {
                        toolText(buildJsonObject {
                            put("written", path)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Write file failed") to "ERROR" }
                )
            }

            "delete_file" -> {
                val path = args.str("path")
                    ?: return toolError("Missing required parameter: path") to "ERROR"
                targetEngine.deleteFile(path, ActorSource.MCP_AGENT).fold(
                    onSuccess = {
                        toolText(buildJsonObject {
                            put("deleted", path)
                        }.toString()) to "OK"
                    },
                    onFailure = { err -> toolError(err.message ?: "Delete file failed") to "ERROR" }
                )
            }

            "run_shell_command" -> {
                val cmd = args.str("cmd")
                    ?: return toolError("Missing required parameter: cmd") to "ERROR"
                targetEngine.runShellCommand(cmd, ActorSource.MCP_AGENT).fold(
                    onSuccess = { out -> toolText(out.ifBlank { "(no output)" }) to "OK" },
                    onFailure = { err -> toolError(err.message ?: "Shell command failed") to "ERROR" }
                )
            }

            else -> toolError("Unknown tool: $name") to "ERROR"
        }
    }

    private suspend fun readResource(uri: String): JsonObject? = when (uri) {
        "colab://notebook/current" -> {
            val ipynb = IpynbSerializer.toIpynbJson(engine.notebook.value)
            buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        put("uri", uri)
                        put("mimeType", "application/x-ipynb+json")
                        put("text", ipynb)
                    })
                }
            }
        }
        "colab://runtime/status" -> {
            buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        put("uri", uri)
                        put("mimeType", "application/json")
                        put("text", runtimeStatusJson().toString())
                    })
                }
            }
        }
        "colab://logs/recent" -> {
            val logs = database.mcpAuditDao().getRecentLogs(50)
            val arr = buildJsonArray {
                logs.forEach {
                    add(buildJsonObject {
                        put("timestamp_ms", it.timestampMs)
                        put("method", it.method)
                        put("tool", it.toolName ?: "")
                        put("args", it.argsSummary)
                        put("duration_ms", it.durationMs)
                        put("status", it.status)
                    })
                }
            }
            buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        put("uri", uri)
                        put("mimeType", "application/json")
                        put("text", arr.toString())
                    })
                }
            }
        }
        else -> null
    }

    private fun runtimeStatusJson(targetEngine: ColabWorkspaceEngine = engine): JsonObject = when (val rt = targetEngine.runtimeState.value) {
        is RuntimeSessionState.Connected -> buildJsonObject {
            put("status", "connected")
            put("runtime_id", rt.runtime.runtimeId)
            put("label", rt.runtime.label)
            put("accelerator", rt.runtime.accelerator)
            put("kernel_id", rt.runtime.kernelId ?: "")
            put("kernel_state", rt.runtime.kernelState)
        }
        is RuntimeSessionState.Provisioning -> buildJsonObject {
            put("status", "provisioning")
            put("accelerator", rt.accelerator)
            put("message", rt.message)
        }
        is RuntimeSessionState.Error -> buildJsonObject {
            put("status", "error")
            put("message", rt.message)
        }
        RuntimeSessionState.Disconnected -> buildJsonObject {
            put("status", "disconnected")
        }
    }

    private fun formatExecutionContent(
        outputs: List<CellOutput>,
        executionCount: Int?,
        durationMs: Long
    ): JsonObject {
        val textParts = mutableListOf<String>()
        val imageBlocks = mutableListOf<Pair<String, String>>()

        outputs.forEach { out ->
            when (out) {
                is CellOutput.Stream -> textParts += "[${out.name}] ${out.text}"
                is CellOutput.TextResult -> textParts += out.text
                is CellOutput.HtmlOutput -> textParts += "[html] ${out.html.take(500)}"
                is CellOutput.ErrorOutput -> textParts += "${out.ename}: ${out.evalue}\n${out.traceback.joinToString("\n")}"
                is CellOutput.ImageOutput -> imageBlocks += (out.mimeType to out.base64Data)
            }
        }

        val header = "Execution #${executionCount ?: "-"} (${durationMs}ms)"
        val combinedText = if (textParts.isEmpty()) "$header: completed with ${imageBlocks.size} image(s)"
        else "$header\n${textParts.joinToString("\n")}"

        return buildJsonObject {
            putJsonArray("content") {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", combinedText)
                })
                imageBlocks.forEach { (mime, b64) ->
                    add(buildJsonObject {
                        put("type", "image")
                        put("data", b64.trim())
                        put("mimeType", mime)
                    })
                }
            }
            put("isError", outputs.any { it is CellOutput.ErrorOutput })
        }
    }

    private fun buildToolCatalog(): JsonArray = buildJsonArray {
        add(toolDef("list_sessions", "List all authenticated Google accounts and their independent Colab sessions/runtimes", emptyMap()))
        add(toolDef("switch_session", "Switch the active Colab session by session_id or Google account email", mapOf("session_id" to "string", "email" to "string")))
        add(toolDef("get_account_status", "Get Google Colab sign-in and subscription tier status", emptyMap()))
        add(toolDef("list_hardware_specs", "List eligible Colab CPU, GPU (T4/L4/A100), and TPU specs", emptyMap()))
        add(toolDef("get_active_runtime", "Get current active Colab runtime and kernel state", emptyMap()))
        add(toolDef("create_runtime", "Provision a Colab runtime", mapOf("accelerator" to "string", "variant" to "string", "shape" to "string"), listOf("accelerator")))
        add(toolDef("delete_runtime", "Terminate and disconnect the active Colab runtime", emptyMap()))
        add(toolDef("get_notebook", "Return current notebook structure and all cells", emptyMap()))
        add(toolDef("new_notebook", "Create a new empty notebook", mapOf("name" to "string")))
        add(toolDef("open_notebook", "Open an .ipynb file from the Colab VM", mapOf("path" to "string"), listOf("path")))
        add(toolDef("save_notebook", "Save current notebook to .ipynb path", mapOf("path" to "string")))
        add(toolDef("create_cell", "Add a CODE or MARKDOWN cell at index", mapOf("index" to "integer", "type" to "string", "source" to "string")))
        add(toolDef("update_cell", "Replace source code of a cell", mapOf("cell_id" to "string", "source" to "string"), listOf("cell_id", "source")))
        add(toolDef("delete_cell", "Delete a cell by cell_id", mapOf("cell_id" to "string"), listOf("cell_id")))
        add(toolDef("move_cell", "Reorder a cell to new_index", mapOf("cell_id" to "string", "new_index" to "integer"), listOf("cell_id", "new_index")))
        add(toolDef("clear_outputs", "Clear outputs of a cell or entire notebook", mapOf("cell_id" to "string")))
        add(toolDef("run_cell", "Execute a code cell and return text + image outputs. Omit timeout_sec for indefinite execution (model training/downloads).", mapOf("cell_id" to "string", "timeout_sec" to "integer"), listOf("cell_id")))
        add(toolDef("run_all_cells", "Execute all code cells sequentially", emptyMap()))
        add(toolDef("interrupt_kernel", "Interrupt running Python kernel", emptyMap()))
        add(toolDef("restart_kernel", "Restart Python kernel", emptyMap()))
        add(toolDef("get_cell_output", "Fetch latest outputs for a cell", mapOf("cell_id" to "string"), listOf("cell_id")))
        add(toolDef("list_files", "List files in Colab VM directory", mapOf("path" to "string")))
        add(toolDef("read_file", "Read a file from the Colab VM", mapOf("path" to "string"), listOf("path")))
        add(toolDef("write_file", "Write text or base64 file to Colab VM", mapOf("path" to "string", "content" to "string", "is_base64" to "boolean"), listOf("path", "content")))
        add(toolDef("delete_file", "Delete a file from Colab VM", mapOf("path" to "string"), listOf("path")))
        add(toolDef("run_shell_command", "Run a bash shell command inside the Colab VM", mapOf("cmd" to "string"), listOf("cmd")))
        add(toolDef("mount_google_drive", "Mount Google Drive at /content/drive in the Colab runtime VM", emptyMap()))
        add(toolDef("send_input", "Submit user or agent response to an interactive kernel input prompt", mapOf("cell_id" to "string", "value" to "string"), listOf("cell_id", "value")))
    }

    private fun toolDef(
        name: String,
        description: String,
        props: Map<String, String>,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                props.forEach { (k, t) ->
                    putJsonObject(k) { put("type", t) }
                }
            }
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            }
        }
    }

    private fun resourceMeta(uri: String, name: String, mimeType: String): JsonObject = buildJsonObject {
        put("uri", uri)
        put("name", name)
        put("mimeType", mimeType)
    }

    private fun toolText(text: String): JsonObject = buildJsonObject {
        putJsonArray("content") {
            add(buildJsonObject {
                put("type", "text")
                put("text", text)
            })
        }
        put("isError", false)
    }

    private fun toolError(message: String): JsonObject = buildJsonObject {
        putJsonArray("content") {
            add(buildJsonObject {
                put("type", "text")
                put("text", message)
            })
        }
        put("isError", true)
    }

    private fun successResponse(id: JsonElement, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }.toString()

    private fun errorResponse(id: JsonElement, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.obj(key: String): JsonObject? =
        this[key] as? JsonObject

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}
