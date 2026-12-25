package com.jua.colab.data.jupyter

import com.jua.colab.domain.model.ActorSource
import com.jua.colab.domain.model.CellExecState
import com.jua.colab.domain.model.CellOutput
import com.jua.colab.domain.model.CellType
import com.jua.colab.domain.model.NotebookCell
import com.jua.colab.domain.model.NotebookDocument
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

object IpynbSerializer {

    private val prettyJson = Json { prettyPrint = true }
    private val compactJson = Json { prettyPrint = false }

    fun toIpynbJson(doc: NotebookDocument, pretty: Boolean = true): String {
        val root = buildJsonObject {
            put("nbformat", 4)
            put("nbformat_minor", 5)
            putJsonObject("metadata") {
                putJsonObject("kernelspec") {
                    put("display_name", "Python 3")
                    put("language", "python")
                    put("name", "python3")
                }
                putJsonObject("language_info") {
                    put("name", "python")
                }
            }
            putJsonArray("cells") {
                doc.cells.forEach { cell ->
                    add(buildJsonObject {
                        put("id", cell.cellId)
                        put("cell_type", if (cell.type == CellType.CODE) "code" else "markdown")
                        putJsonObject("metadata") {}
                        val lines = cell.source.split("\n")
                        putJsonArray("source") {
                            lines.forEachIndexed { idx, line ->
                                add(JsonPrimitive(if (idx < lines.lastIndex) "$line\n" else line))
                            }
                        }
                        if (cell.type == CellType.CODE) {
                            put("execution_count", cell.executionCount?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("outputs", serializeOutputs(cell.outputs))
                        }
                    })
                }
            }
        }
        return if (pretty) prettyJson.encodeToString(JsonObject.serializer(), root)
        else compactJson.encodeToString(JsonObject.serializer(), root)
    }

    fun fromIpynbJson(
        rawJson: String,
        name: String,
        path: String? = null,
        id: String = UUID.randomUUID().toString()
    ): NotebookDocument {
        val root = compactJson.parseToJsonElement(rawJson).jsonObject
        val cellsArr = root["cells"]?.jsonArray ?: JsonArray(emptyList())
        val cells = cellsArr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val cellType = when (obj["cell_type"]?.jsonPrimitive?.contentOrNull) {
                "markdown", "raw" -> CellType.MARKDOWN
                else -> CellType.CODE
            }
            val cellId = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()
            val source = extractStringOrLines(obj["source"])
            val execCount = obj["execution_count"]?.jsonPrimitive?.intOrNull
            val outputs = if (cellType == CellType.CODE) {
                parseOutputs(obj["outputs"] as? JsonArray ?: JsonArray(emptyList()))
            } else {
                emptyList()
            }
            NotebookCell(
                cellId = cellId,
                type = cellType,
                source = source,
                executionCount = execCount,
                state = CellExecState.IDLE,
                outputs = outputs
            )
        }
        return NotebookDocument(
            id = id,
            name = name,
            path = path,
            cells = cells.ifEmpty { listOf(NotebookCell()) },
            isDirty = false,
            lastModifiedBy = ActorSource.USER_GUI
        )
    }

    private fun serializeOutputs(outputs: List<CellOutput>): JsonArray = buildJsonArray {
        outputs.forEach { out ->
            when (out) {
                is CellOutput.Stream -> add(buildJsonObject {
                    put("output_type", "stream")
                    put("name", out.name)
                    put("text", out.text)
                })
                is CellOutput.TextResult -> add(buildJsonObject {
                    put("output_type", "execute_result")
                    put("execution_count", out.executionCount?.let { JsonPrimitive(it) } ?: JsonNull)
                    putJsonObject("data") { put("text/plain", out.text) }
                    putJsonObject("metadata") {}
                })
                is CellOutput.ImageOutput -> add(buildJsonObject {
                    put("output_type", "display_data")
                    putJsonObject("data") { put(out.mimeType, out.base64Data) }
                    putJsonObject("metadata") {}
                })
                is CellOutput.HtmlOutput -> add(buildJsonObject {
                    put("output_type", "display_data")
                    putJsonObject("data") { put("text/html", out.html) }
                    putJsonObject("metadata") {}
                })
                is CellOutput.ErrorOutput -> add(buildJsonObject {
                    put("output_type", "error")
                    put("ename", out.ename)
                    put("evalue", out.evalue)
                    putJsonArray("traceback") { out.traceback.forEach { add(JsonPrimitive(it)) } }
                })
            }
        }
    }

    private fun parseOutputs(arr: JsonArray): List<CellOutput> = buildList {
        arr.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            when (obj["output_type"]?.jsonPrimitive?.contentOrNull) {
                "stream" -> add(
                    CellOutput.Stream(
                        name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "stdout",
                        text = extractStringOrLines(obj["text"])
                    )
                )
                "execute_result", "display_data" -> {
                    val data = obj["data"] as? JsonObject ?: return@forEach
                    val execCount = obj["execution_count"]?.jsonPrimitive?.intOrNull
                    when {
                        data.containsKey("image/png") -> add(
                            CellOutput.ImageOutput(
                                mimeType = "image/png",
                                base64Data = extractStringOrLines(data["image/png"])
                            )
                        )
                        data.containsKey("image/jpeg") -> add(
                            CellOutput.ImageOutput(
                                mimeType = "image/jpeg",
                                base64Data = extractStringOrLines(data["image/jpeg"])
                            )
                        )
                        data.containsKey("text/html") -> add(
                            CellOutput.HtmlOutput(html = extractStringOrLines(data["text/html"]))
                        )
                        data.containsKey("text/plain") -> add(
                            CellOutput.TextResult(
                                text = extractStringOrLines(data["text/plain"]),
                                executionCount = execCount
                            )
                        )
                    }
                }
                "error" -> {
                    val tbArr = obj["traceback"] as? JsonArray ?: JsonArray(emptyList())
                    val tb = tbArr.mapNotNull { it.jsonPrimitive.contentOrNull }
                    add(
                        CellOutput.ErrorOutput(
                            ename = obj["ename"]?.jsonPrimitive?.contentOrNull ?: "Error",
                            evalue = obj["evalue"]?.jsonPrimitive?.contentOrNull ?: "",
                            traceback = tb
                        )
                    )
                }
            }
        }
    }

    fun extractStringOrLines(value: JsonElement?): String = when (value) {
        is JsonPrimitive -> value.contentOrNull.orEmpty()
        is JsonArray -> value.joinToString("") { it.jsonPrimitive.contentOrNull.orEmpty() }
        else -> ""
    }
}
