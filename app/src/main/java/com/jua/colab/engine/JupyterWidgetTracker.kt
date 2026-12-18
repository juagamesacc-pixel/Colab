package com.jua.colab.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Tracks Jupyter `ipywidgets` comms (`comm_open`, `comm_msg`, `comm_close`) and maps
 * `tqdm.notebook` / progress widget trees to canonical tqdm-style progress lines so
 * live progress cards update smoothly in real time during cell execution.
 */
class JupyterWidgetTracker {

    data class WidgetUpdate(
        val rootWidgetId: String,
        val cellId: String,
        val renderedText: String
    )

    private data class WidgetNode(
        val commId: String,
        val modelName: String = "",
        val children: List<String> = emptyList(),
        val value: Double? = null,
        val min: Double? = null,
        val max: Double? = null,
        val barStyle: String? = null,
        val textValue: String? = null,
        val description: String? = null
    )

    private val lock = Any()
    private val nodes = HashMap<String, WidgetNode>()
    private val childToParent = HashMap<String, String>()
    private val widgetToCellId = HashMap<String, String>()

    fun clear() {
        synchronized(lock) {
            nodes.clear()
            childToParent.clear()
            widgetToCellId.clear()
        }
    }

    fun onCommOpen(
        commId: String,
        targetName: String,
        data: JSONObject,
        cellId: String?
    ) {
        if (commId.isBlank()) return
        val state = data.optJSONObject("state") ?: JSONObject()
        if (targetName.isNotBlank() &&
            !targetName.startsWith("jupyter.widget") &&
            !state.has("_model_name")
        ) {
            return
        }

        synchronized(lock) {
            val node = mergeStateLocked(WidgetNode(commId = commId), state)
            nodes[commId] = node
            linkChildrenLocked(commId, node.children)
            if (!cellId.isNullOrBlank()) {
                val rootId = resolveRootIdLocked(commId)
                widgetToCellId.putIfAbsent(rootId, cellId)
            }
        }
    }

    fun registerDisplayWidget(widgetModelId: String, cellId: String): String? {
        if (widgetModelId.isBlank() || cellId.isBlank()) return null
        synchronized(lock) {
            widgetToCellId[widgetModelId] = cellId
            return renderWidgetLineLocked(widgetModelId)
        }
    }

    fun onCommMsg(
        commId: String,
        data: JSONObject,
        fallbackCellId: String?
    ): WidgetUpdate? {
        if (commId.isBlank()) return null
        val method = data.optString("method")
        val state = data.optJSONObject("state")
            ?: if (method.isBlank() && (data.has("value") || data.has("bar_style") || data.has("max"))) data else return null

        synchronized(lock) {
            val prev = nodes[commId] ?: WidgetNode(commId = commId)
            val updated = mergeStateLocked(prev, state)
            nodes[commId] = updated
            if (state.has("children")) {
                linkChildrenLocked(commId, updated.children)
            }

            val rootId = resolveRootIdLocked(commId)
            val cellId = widgetToCellId[rootId]
                ?: widgetToCellId[commId]
                ?: fallbackCellId?.also { widgetToCellId.putIfAbsent(rootId, it) }
                ?: return null

            val rendered = renderWidgetLineLocked(rootId) ?: return null
            return WidgetUpdate(
                rootWidgetId = rootId,
                cellId = cellId,
                renderedText = rendered
            )
        }
    }

    fun onCommClose(commId: String) {
        if (commId.isBlank()) return
        synchronized(lock) {
            // Keep widgetToCellId/rendered output history intact so completed bars remain visible,
            // only unlink parent pointer if this was an orphan.
            if (commId !in widgetToCellId) {
                nodes.remove(commId)
                childToParent.remove(commId)
            }
        }
    }

    private fun mergeStateLocked(existing: WidgetNode, state: JSONObject): WidgetNode {
        val modelName = state.optString("_model_name").takeIf { it.isNotBlank() } ?: existing.modelName
        val children = if (state.has("children")) {
            parseChildrenArray(state.optJSONArray("children"))
        } else {
            existing.children
        }

        val rawVal = if (state.has("value") && !state.isNull("value")) state.opt("value") else null
        val numValue = (rawVal as? Number)?.toDouble() ?: existing.value
        val strValue = (rawVal as? String) ?: existing.textValue

        val minVal = if (state.has("min") && state.opt("min") is Number) {
            (state.opt("min") as Number).toDouble()
        } else {
            existing.min
        }
        val maxVal = if (state.has("max") && state.opt("max") is Number) {
            (state.opt("max") as Number).toDouble()
        } else {
            existing.max
        }
        val barStyle = if (state.has("bar_style")) {
            state.optString("bar_style")
        } else {
            existing.barStyle
        }
        val description = if (state.has("description")) {
            state.optString("description")
        } else {
            existing.description
        }

        return existing.copy(
            modelName = modelName,
            children = children,
            value = numValue,
            min = minVal,
            max = maxVal,
            barStyle = barStyle,
            textValue = strValue,
            description = description
        )
    }

    private fun parseChildrenArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i).trim()
            if (raw.isNotEmpty()) {
                list += raw.removePrefix("IPY_MODEL_")
            }
        }
        return list
    }

    private fun linkChildrenLocked(parentId: String, children: List<String>) {
        children.forEach { childId ->
            childToParent[childId] = parentId
        }
    }

    private fun resolveRootIdLocked(commId: String): String {
        var cur = commId
        val visited = HashSet<String>()
        while (visited.add(cur)) {
            if (cur in widgetToCellId) return cur
            val parent = childToParent[cur] ?: break
            cur = parent
        }
        return cur
    }

    private fun renderWidgetLineLocked(rootId: String): String? {
        val orderedNodes = ArrayList<WidgetNode>()
        val visited = HashSet<String>()
        fun dfs(id: String) {
            if (!visited.add(id)) return
            val node = nodes[id] ?: return
            orderedNodes += node
            node.children.forEach { dfs(it) }
        }
        dfs(rootId)
        if (orderedNodes.isEmpty()) return null

        val progressIdx = orderedNodes.indexOfFirst { isProgressModel(it) }
        if (progressIdx < 0) return null
        val pbar = orderedNodes[progressIdx]

        val beforeProgressTexts = orderedNodes
            .subList(0, progressIdx)
            .filter { isTextModel(it) }
            .mapNotNull { it.textValue?.let(::cleanHtmlText)?.takeIf { t -> t.isNotBlank() } }

        val afterProgressTexts = if (progressIdx + 1 < orderedNodes.size) {
            orderedNodes
                .subList(progressIdx + 1, orderedNodes.size)
                .filter { isTextModel(it) }
                .mapNotNull { it.textValue?.let(::cleanHtmlText)?.takeIf { t -> t.isNotBlank() } }
        } else {
            emptyList()
        }

        val leftText = beforeProgressTexts.joinToString(" ").trim()
        val rightText = afterProgressTexts.joinToString(" ").trim()
        val rawLabel = leftText.ifBlank { pbar.description?.let(::cleanHtmlText).orEmpty() }

        val minVal = pbar.min ?: 0.0
        val maxVal = pbar.max
        val curVal = pbar.value
        val hasKnownTotal = (maxVal != null && maxVal > minVal) && (
            maxVal > 1.0 ||
                leftText.contains('%') ||
                rightText.contains('/')
            )

        val percent: Int? = when {
            pbar.barStyle.equals("success", ignoreCase = true) -> 100
            hasKnownTotal && maxVal != null && curVal != null -> {
                (((curVal - minVal) / (maxVal - minVal)) * 100.0).roundToInt().coerceIn(0, 100)
            }
            else -> PERCENT_REGEX.find(leftText)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
        }

        val cleanLabel = rawLabel
            .replace(TRAILING_PCT_REGEX, "")
            .trim()
            .trimEnd(':')
            .trim()
            .ifBlank { "Progress" }

        val tail = rightText.ifBlank {
            if (hasKnownTotal && maxVal != null && curVal != null) {
                "${formatNumber(curVal)}/${formatNumber(maxVal)}"
            } else {
                ""
            }
        }

        return if (percent != null) {
            val bar = if (percent >= 100) "██████████" else "████      "
            "$cleanLabel: $percent%|$bar| $tail".trimEnd()
        } else {
            "$cleanLabel: |          | $tail".trimEnd()
        }
    }

    private fun isProgressModel(node: WidgetNode): Boolean {
        val m = node.modelName
        return m.contains("Progress", ignoreCase = true) ||
            (node.children.isEmpty() && node.max != null && node.value != null)
    }

    private fun isTextModel(node: WidgetNode): Boolean {
        val m = node.modelName
        return m.contains("HTML", ignoreCase = true) ||
            m.contains("Label", ignoreCase = true) ||
            (node.children.isEmpty() && node.textValue != null && !isProgressModel(node))
    }

    private fun cleanHtmlText(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace(HTML_TAG_REGEX, "")
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace('\u2007', ' ')
            .replace('\u00A0', ' ')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private fun formatNumber(v: Double): String {
        val rounded = v.roundToInt()
        return if (kotlin.math.abs(v - rounded.toDouble()) < 1e-6) {
            rounded.toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", v)
        }
    }

    private companion object {
        val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        val PERCENT_REGEX = Regex("""(\d{1,3})%""")
        val TRAILING_PCT_REGEX = Regex("""\s*\d{1,3}%\s*$""")
        val MULTI_SPACE_REGEX = Regex("""[ \t]+""")
    }
}
