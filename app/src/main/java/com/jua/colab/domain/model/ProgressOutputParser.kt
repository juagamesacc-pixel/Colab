package com.jua.colab.domain.model

data class ParsedLoaderItem(
    val id: String,
    val label: String,
    val percent: Int?,
    val progressFraction: Float?,
    val isIndeterminate: Boolean,
    val countText: String?,
    val timingText: String?,
    val rawLine: String,
    val isCompleted: Boolean = (percent == 100),
    val isSuperseded: Boolean = false
)

data class ParsedStreamContent(
    val loaders: List<ParsedLoaderItem>,
    val logText: String
)

object ProgressOutputParser {

    // Matches standard tqdm / datasets / huggingface_hub bars:
    // e.g. "Tokenizing:  42%|████▏     | 565296/1345944 [00:18<00:25, 30512.14it/s]"
    //      "data/coco-00000-of-00001.parquet: reconstructing file:   0%|          | "
    //      "data/coco-00000-of-00001.parquet: downloading bytes:             | "
    //      "100%|██████████| 100/100 [00:02<00:00, 48.12it/s]"
    private val TQDM_BAR_REGEX = Regex(
        """^(?:(?<label>.+?):\s*)?(?:(?<pct>\d{1,3})%\s*)?\|(?<bar>[^|\r\n]{2,})\|\s*(?<tail>.*)$"""
    )

    // Matches tqdm without total (indeterminate iteration counter):
    // e.g. "Processing: 1250it [00:03, 412.50it/s]" or "1250it [00:03, 412.50it/s]"
    private val TQDM_ITER_ONLY_REGEX = Regex(
        """^(?:(?<label>.+?):\s*)?(?<count>\d[\d.,]*\s*(?:it|[kKMGT]?B))\s*\[(?<timing>[^\]]+)]\s*$"""
    )

    // Matches single-pipe tqdm / huggingface_hub unknown-total bars:
    // e.g. "data/coco-00000-of-00001.parquet: downloading bytes:        | 0.00B"
    //      "data/coco-00000-of-00001.parquet: downloading bytes: | 12.4MB [00:02, 6.2MB/s]"
    private val TQDM_SINGLE_PIPE_REGEX = Regex(
        """^(?<label>.+?):(?<gap>\s+)(?:(?<pct>\d{1,3})%\s*)?\|\s*(?<tail>.*)$"""
    )
    private val PROGRESS_TAIL_REGEX = Regex(
        """^(?:\d[\d.,]*\s*(?:[kKMGT]?i?B|it|examples?)\b(?:\s*/\s*\d[\d.,]*\s*(?:[kKMGT]?i?B|it|examples?)?)?|\d[\d.,]*\s*/\s*\d[\d.,]*).*$""",
        RegexOption.IGNORE_CASE
    )

    // Matches rich / pip modern progress bars:
    // e.g. "━━━━━╸━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━ 12.4/45.2 MB 8.2 MB/s eta 0:00:04"
    private val RICH_BAR_REGEX = Regex(
        """^(?:(?<label>.+?)\s+)?[━─■□░▒▓█]+\s+(?<tail>.+)$"""
    )

    private val BRACKET_TIMING_REGEX = Regex("""\[([^\]]+)]""")
    private val RICH_FRACTION_REGEX = Regex("""(\d+(?:\.\d+)?\s*/\s*\d+(?:\.\d+)?\s*[kKMGT]?i?B?)""")
    private val PERCENT_ANY_REGEX = Regex("""(\d{1,3})%""")
    private val MULTI_TQDM_PIPE_REGEX = Regex("""\d{1,3}%\s*\|""")
    private val GLUED_LABEL_SPLIT_REGEX = Regex("""(?=[A-Za-z0-9_./-][^\n:|]{0,72}:\s*\d{1,3}%\s*\|)""")
    private val COUNT_RATIO_REGEX = Regex("""^(\S+)\s*/\s*(\S+)$""")

    fun parseCombinedStreams(outputs: List<CellOutput>): ParsedStreamContent {
        val rawLines = mutableListOf<String>()
        outputs.forEach { out ->
            when (out) {
                is CellOutput.Stream -> {
                    val formatted = formatStreamTextForDisplay(out.text)
                    if (formatted.isNotEmpty()) {
                        rawLines += formatted.split('\n')
                    }
                }
                is CellOutput.TextResult -> {
                    val formatted = formatStreamTextForDisplay(out.text)
                    if (formatted.isNotEmpty()) {
                        rawLines += formatted.split('\n')
                    }
                }
                else -> Unit
            }
        }
        return parseLines(rawLines)
    }

    fun parseText(text: String): ParsedStreamContent {
        val formatted = formatStreamTextForDisplay(text)
        if (formatted.isEmpty()) return ParsedStreamContent(emptyList(), "")
        return parseLines(formatted.split('\n'))
    }

    private data class TrackedLoader(
        val item: ParsedLoaderItem,
        val lastSeenSeq: Int
    )

    private fun parseLines(lines: List<String>): ParsedStreamContent {
        val expandedLines = expandGluedLoaderLines(lines)
        val loaderMap = LinkedHashMap<String, TrackedLoader>()
        val nonLoaderLines = ArrayList<String>(expandedLines.size)
        var seqCounter = 0

        for (rawLine in expandedLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                if (nonLoaderLines.isNotEmpty() && nonLoaderLines.last().isNotEmpty()) {
                    nonLoaderLines += ""
                }
                continue
            }

            val parsed = tryParseLoaderLine(trimmed)
            if (parsed != null) {
                seqCounter++
                val existing = loaderMap[parsed.id]
                if (existing == null || shouldReplaceLoader(existing.item, parsed)) {
                    loaderMap[parsed.id] = TrackedLoader(
                        item = parsed,
                        lastSeenSeq = seqCounter
                    )
                }
            } else {
                nonLoaderLines += rawLine
            }
        }

        val trackedList = loaderMap.values.toList()
        val finalLoaders = trackedList.mapIndexed { idx, tracked ->
            val item = tracked.item
            if (item.isCompleted) {
                item
            } else {
                val atZero = (item.percent ?: 0) == 0 && (item.progressFraction ?: 0f) <= 0.001f
                val laterLoaderAdvanced = trackedList.any { other ->
                    other.lastSeenSeq > tracked.lastSeenSeq && (
                        other.item.isCompleted ||
                            (other.item.percent ?: 0) > 0 ||
                            (other.item.progressFraction ?: 0f) > 0.01f
                        )
                }
                val newerDistinctStageCount = trackedList.drop(idx + 1).size
                val superseded = (atZero && laterLoaderAdvanced) ||
                    (atZero && newerDistinctStageCount >= 3 && looksLikeSubStepOfPipeline(item.label))
                item.copy(isSuperseded = superseded)
            }
        }

        val collapsedLogs = collapseRepeatedLines(nonLoaderLines)
            .joinToString("\n")
            .trim('\n')

        return ParsedStreamContent(
            loaders = finalLoaders,
            logText = collapsedLogs
        )
    }

    private fun expandGluedLoaderLines(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            if (MULTI_TQDM_PIPE_REGEX.findAll(line).take(2).count() >= 2) {
                val parts = line.split(GLUED_LABEL_SPLIT_REGEX).filter { it.isNotBlank() }
                if (parts.size > 1) {
                    out += parts
                    continue
                }
            }
            out += line
        }
        return out
    }

    private fun looksLikeSubStepOfPipeline(label: String): Boolean {
        val lower = label.lowercase()
        return lower.contains("dataset_infos") ||
            lower.contains("reconstructing") ||
            lower.contains("downloading") ||
            lower.contains("generating") ||
            lower.contains("fetching") ||
            lower.contains(".parquet") ||
            lower.contains(".json")
    }

    private fun shouldReplaceLoader(existing: ParsedLoaderItem, incoming: ParsedLoaderItem): Boolean {
        val curPct = existing.percent ?: -1
        val newPct = incoming.percent ?: -1

        // Never allow stale out-of-order 0% / lower-percentage chunks to downgrade completed or active progress
        // unless the total item count clearly changed (indicating a fresh stage reusing the same label).
        if (curPct > newPct && curPct >= 0) {
            val curTotal = extractDenominator(existing.countText)
            val newTotal = extractDenominator(incoming.countText)
            if (curTotal != null && newTotal != null && curTotal != newTotal) {
                return true
            }
            return false
        }

        if (existing.isCompleted && !incoming.isCompleted) {
            val curTotal = extractDenominator(existing.countText)
            val newTotal = extractDenominator(incoming.countText)
            return curTotal != null && newTotal != null && curTotal != newTotal
        }

        if (newPct == curPct && curPct == 0) {
            // Prefer updates that carry concrete counts/timing over empty 0% stubs
            val existingScore = (if (existing.countText != null) 1 else 0) +
                (if (existing.timingText != null) 1 else 0) +
                (if (!existing.isIndeterminate) 1 else 0)
            val incomingScore = (if (incoming.countText != null) 1 else 0) +
                (if (incoming.timingText != null) 1 else 0) +
                (if (!incoming.isIndeterminate) 1 else 0)
            return incomingScore >= existingScore
        }

        return newPct >= curPct
    }

    private fun extractDenominator(countText: String?): String? {
        if (countText.isNullOrBlank()) return null
        val match = COUNT_RATIO_REGEX.matchEntire(countText.trim()) ?: return null
        return match.groupValues[2].trim().takeIf { it.isNotEmpty() && it != "?" }
    }

    private fun isCompletedCountRatio(countText: String?): Boolean {
        if (countText.isNullOrBlank()) return false
        val match = COUNT_RATIO_REGEX.matchEntire(countText.trim()) ?: return false
        val num = match.groupValues[1].trim()
        val den = match.groupValues[2].trim()
        return num == den && num.any { it in '1'..'9' }
    }

    private fun tryParseLoaderLine(line: String): ParsedLoaderItem? {
        // 1. Standard tqdm / datasets / huggingface_hub bar with pipes: `label:  0%|   | count [time]`
        TQDM_BAR_REGEX.matchEntire(line)?.let { m ->
            val rawLabel = m.groups["label"]?.value?.trim().orEmpty()
            val pctStr = m.groups["pct"]?.value
            val barBody = m.groups["bar"]?.value.orEmpty()
            val tail = m.groups["tail"]?.value?.trim().orEmpty()

            // Avoid false positives on markdown tables or ASCII banners unless it genuinely looks like a progress bar
            val looksLikeTqdm = pctStr != null ||
                barBody.all { it == ' ' || it in '\u2580'..'\u259F' || it == '#' || it == '=' || it == '-' || it == '>' || it == '.' } ||
                tail.contains('[') ||
                rawLabel.contains("downloading", ignoreCase = true) ||
                rawLabel.contains("reconstructing", ignoreCase = true)

            if (!looksLikeTqdm) return@let

            val timingMatch = BRACKET_TIMING_REGEX.find(tail)
            val timingRaw = timingMatch?.groupValues?.get(1)?.trim()
            val countRaw = (if (timingMatch != null) tail.substring(0, timingMatch.range.first) else tail)
                .trim()
                .trimEnd(',')
                .takeIf { it.isNotBlank() && it != "?" }

            val rawPct = pctStr?.toIntOrNull()?.coerceIn(0, 100)
            val inferredDone = (rawPct == null || rawPct == 100) &&
                isCompletedCountRatio(countRaw) &&
                timingRaw?.contains("<00:00") == true
            val pct = if (inferredDone) 100 else rawPct

            val barGlyphRatio = computeUnicodeBarFillRatio(barBody)
            val fraction = when {
                pct != null && pct > 0 -> (pct / 100f).coerceIn(0f, 1f)
                barGlyphRatio != null && barGlyphRatio > 0f -> barGlyphRatio
                pct == 0 && timingRaw?.contains("<00:00") == true && isCompletedCountRatio(countRaw) -> 1f
                else -> null
            }

            val unknownRateOrEta = timingRaw == null || timingRaw.contains("?") || timingRaw.contains("<?,")
            val indeterminate = (pct == null && fraction == null) ||
                (pct == 0 && (fraction == null || fraction == 0f) && unknownRateOrEta)

            val cleanLabel = rawLabel.ifBlank { "Progress" }
            val cleanTiming = formatTiming(timingRaw)
            val completed = pct == 100 || (fraction != null && fraction >= 0.999f)

            return ParsedLoaderItem(
                id = normalizeLoaderKey(cleanLabel),
                label = cleanLabel,
                percent = if (completed && pct == null) 100 else pct,
                progressFraction = if (completed) 1f else if (indeterminate) null else (fraction ?: 0f),
                isIndeterminate = if (completed) false else indeterminate,
                countText = countRaw,
                timingText = cleanTiming,
                rawLine = line,
                isCompleted = completed
            )
        }

        // 1b. Single-pipe tqdm / huggingface_hub bar (unknown total or empty bar spacer before `|`)
        TQDM_SINGLE_PIPE_REGEX.matchEntire(line)?.let { m ->
            val rawLabel = m.groups["label"]?.value?.trim().orEmpty()
            val gap = m.groups["gap"]?.value.orEmpty()
            val pctStr = m.groups["pct"]?.value
            val tail = m.groups["tail"]?.value?.trim().orEmpty()

            val isKnownLoaderLabel = looksLikeSubStepOfPipeline(rawLabel) ||
                rawLabel.contains("progress", ignoreCase = true) ||
                rawLabel.contains("tokeniz", ignoreCase = true)
            val tailLooksProgress = (tail.isNotEmpty() && PROGRESS_TAIL_REGEX.matches(tail)) ||
                BRACKET_TIMING_REGEX.containsMatchIn(tail)

            val looksLikeSinglePipeTqdm = (pctStr != null && tailLooksProgress) ||
                ((gap.length >= 2 || isKnownLoaderLabel) && (tailLooksProgress || (tail.isEmpty() && isKnownLoaderLabel)))

            if (!looksLikeSinglePipeTqdm) return@let

            val timingMatch = BRACKET_TIMING_REGEX.find(tail)
            val timingRaw = timingMatch?.groupValues?.get(1)?.trim()
            val countRaw = (if (timingMatch != null) tail.substring(0, timingMatch.range.first) else tail)
                .trim()
                .trimEnd(',')
                .takeIf { it.isNotBlank() && it != "?" }

            val rawPct = pctStr?.toIntOrNull()?.coerceIn(0, 100)
            val inferredDone = (rawPct == null || rawPct == 100) &&
                isCompletedCountRatio(countRaw) &&
                timingRaw?.contains("<00:00") == true
            val pct = if (inferredDone) 100 else rawPct
            val fraction = pct?.takeIf { it > 0 }?.let { (it / 100f).coerceIn(0f, 1f) }
            val completed = pct == 100
            val indeterminate = !completed && (pct == null || pct == 0)

            val cleanLabel = rawLabel.ifBlank { "Progress" }
            return ParsedLoaderItem(
                id = normalizeLoaderKey(cleanLabel),
                label = cleanLabel,
                percent = if (completed && pct == null) 100 else pct,
                progressFraction = if (completed) 1f else if (indeterminate) null else (fraction ?: 0f),
                isIndeterminate = if (completed) false else indeterminate,
                countText = countRaw,
                timingText = formatTiming(timingRaw),
                rawLine = line,
                isCompleted = completed
            )
        }

        // 2. Iter-only tqdm without known total
        TQDM_ITER_ONLY_REGEX.matchEntire(line)?.let { m ->
            val cleanLabel = m.groups["label"]?.value?.trim()?.ifBlank { null } ?: "Processing"
            val countText = m.groups["count"]?.value?.trim()
            val timingRaw = m.groups["timing"]?.value?.trim()
            return ParsedLoaderItem(
                id = normalizeLoaderKey(cleanLabel),
                label = cleanLabel,
                percent = null,
                progressFraction = null,
                isIndeterminate = true,
                countText = countText,
                timingText = formatTiming(timingRaw),
                rawLine = line,
                isCompleted = false
            )
        }

        // 3. Rich / pip style bar
        RICH_BAR_REGEX.matchEntire(line)?.let { m ->
            val rawLabel = m.groups["label"]?.value?.trim()?.trimEnd(':')?.ifBlank { null } ?: "Downloading"
            val tail = m.groups["tail"]?.value?.trim().orEmpty()
            val pct = PERCENT_ANY_REGEX.find(tail)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
            val countText = RICH_FRACTION_REGEX.find(tail)?.groupValues?.get(1)?.trim()
            val timingText = tail
                .replace(PERCENT_ANY_REGEX, "")
                .let { t -> if (countText != null) t.replace(countText, "") else t }
                .trim()
                .takeIf { it.isNotBlank() }
            val completed = pct == 100

            return ParsedLoaderItem(
                id = normalizeLoaderKey(rawLabel),
                label = rawLabel,
                percent = pct,
                progressFraction = pct?.let { it / 100f },
                isIndeterminate = pct == null,
                countText = countText,
                timingText = timingText,
                rawLine = line,
                isCompleted = completed
            )
        }

        return null
    }

    private fun computeUnicodeBarFillRatio(barBody: String): Float? {
        if (barBody.isEmpty()) return null
        var filled = 0f
        for (ch in barBody) {
            when (ch) {
                '█', '#' -> filled += 1f
                '▉' -> filled += 0.875f
                '▊' -> filled += 0.75f
                '▋' -> filled += 0.625f
                '▌' -> filled += 0.5f
                '▍' -> filled += 0.375f
                '▎' -> filled += 0.25f
                '▏' -> filled += 0.125f
            }
        }
        return if (filled > 0f) (filled / barBody.length.toFloat()).coerceIn(0f, 1f) else null
    }

    private fun formatTiming(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" • ")
    }

    private fun normalizeLoaderKey(label: String): String =
        label.trim().lowercase().replace(Regex("""\s+"""), " ")

    /**
     * Collapses noisy identical warnings/lines (like repeated HF_TOKEN UserWarning blocks)
     * while preserving order and attaching a compact `(×N)` badge.
     */
    private fun collapseRepeatedLines(lines: List<String>): List<String> {
        if (lines.size <= 1) return lines
        val counts = LinkedHashMap<String, Int>()
        for (line in lines) {
            val t = line.trim()
            if (t.length >= 16) {
                counts[t] = (counts[t] ?: 0) + 1
            }
        }
        val emitted = HashSet<String>()
        val result = ArrayList<String>(lines.size)
        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty()) {
                if (result.isNotEmpty() && result.last().isNotEmpty()) {
                    result += ""
                }
                continue
            }
            val total = counts[t] ?: 1
            if (total >= 2 && t.length >= 16) {
                if (emitted.add(t)) {
                    result += "$line  (×$total)"
                }
            } else {
                result += line
            }
        }
        return result
    }
}
