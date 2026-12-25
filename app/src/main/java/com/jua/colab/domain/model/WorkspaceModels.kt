package com.jua.colab.domain.model

import java.util.UUID

enum class ActorSource {
    USER_GUI,
    MCP_AGENT
}

enum class CellType {
    CODE,
    MARKDOWN
}

enum class CellExecState {
    IDLE,
    QUEUED,
    RUNNING,
    ERROR
}

sealed interface CellOutput {
    val id: String
    val displayId: String? get() = null

    data class Stream(
        override val id: String = UUID.randomUUID().toString(),
        val name: String, // "stdout" or "stderr"
        val text: String
    ) : CellOutput

    data class TextResult(
        override val id: String = UUID.randomUUID().toString(),
        val text: String,
        val executionCount: Int? = null,
        override val displayId: String? = null
    ) : CellOutput

    data class ImageOutput(
        override val id: String = UUID.randomUUID().toString(),
        val mimeType: String, // "image/png", "image/jpeg", "image/svg+xml"
        val base64Data: String,
        override val displayId: String? = null
    ) : CellOutput

    data class HtmlOutput(
        override val id: String = UUID.randomUUID().toString(),
        val html: String,
        override val displayId: String? = null
    ) : CellOutput

    data class ErrorOutput(
        override val id: String = UUID.randomUUID().toString(),
        val ename: String,
        val evalue: String,
        val traceback: List<String>
    ) : CellOutput
}

data class NotebookCell(
    val cellId: String = UUID.randomUUID().toString(),
    val type: CellType = CellType.CODE,
    val source: String = "",
    val executionCount: Int? = null,
    val state: CellExecState = CellExecState.IDLE,
    val outputs: List<CellOutput> = emptyList(),
    val activeEditor: ActorSource? = null,
    val executionStartedAtMs: Long? = null,
    val lastExecutionDurationMs: Long? = null,
    val activeInputPrompt: String? = null,
    val isInputPassword: Boolean = false
)

data class NotebookDocument(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Untitled.ipynb",
    val path: String? = null,
    val cells: List<NotebookCell> = listOf(
        NotebookCell(
            type = CellType.CODE,
            source = "# Connect a Colab runtime and run cells from the app or an MCP agent\nimport sys\nprint(f'Python {sys.version}')"
        )
    ),
    val isDirty: Boolean = false,
    val lastModifiedBy: ActorSource = ActorSource.USER_GUI,
    val updatedAtMs: Long = System.currentTimeMillis()
)

enum class SubscriptionTier(val label: String) {
    FREE("Free"),
    PRO("Colab Pro"),
    PRO_PLUS("Colab Pro+"),
    UNKNOWN("Unverified")
}

data class AccountStatus(
    val accountId: String = "",
    val isSignedIn: Boolean = false,
    val email: String? = null,
    val displayName: String? = null,
    val subscriptionTier: SubscriptionTier = SubscriptionTier.UNKNOWN,
    val gcpQuotaProject: String = "",
    val oauthClientId: String = "",
    val tokenExpiresAtMs: Long? = null,
    val needsReauth: Boolean = false,
    val hasRefreshToken: Boolean = false,
    val authMode: String = ""
)

data class ColabSessionSummary(
    val sessionId: String,
    val accountId: String,
    val email: String?,
    val displayName: String?,
    val subscriptionTier: SubscriptionTier,
    val authMode: String,
    val hasRefreshToken: Boolean,
    val needsReauth: Boolean,
    val runtimeState: RuntimeSessionState,
    val isActive: Boolean
)

data class RuntimeSpec(
    val id: String,
    val label: String,
    val accelerator: String, // "NONE", "T4", "L4", "A100", "H100", "V5E1", "V6E1"
    val variant: String,     // "VARIANT_CPU", "VARIANT_GPU", "VARIANT_TPU"
    val vramLabel: String,
    val ramLabel: String,
    val isEligible: Boolean = true,
    val shape: String = "SHAPE_STANDARD" // "SHAPE_STANDARD", "SHAPE_HIGHMEM"
)

data class ActiveRuntime(
    val runtimeId: String,
    val label: String,
    val accelerator: String,
    val variant: String,
    val proxyUrl: String,
    val proxyToken: String,
    val proxyTokenExpireTimeMs: Long,
    val sessionId: String? = null,
    val kernelId: String? = null,
    val kernelState: String = "starting",
    val shape: String = "SHAPE_STANDARD"
)

sealed interface RuntimeSessionState {
    data object Disconnected : RuntimeSessionState
    data class Provisioning(val accelerator: String, val message: String) : RuntimeSessionState
    data class Connected(val runtime: ActiveRuntime) : RuntimeSessionState
    data class Error(val message: String) : RuntimeSessionState
}

data class WorkspaceEvent(
    val id: String = UUID.randomUUID().toString(),
    val actor: ActorSource,
    val message: String,
    val targetCellId: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

data class RemoteFileItem(
    val name: String,
    val path: String,
    val type: String, // "file", "directory", "notebook"
    val sizeBytes: Long? = null,
    val lastModified: String? = null
)

/** Content loaded for the built-in file viewers (CSV / code / image / text). */
data class RemoteFilePreview(
    val path: String,
    val content: String,
    val format: String = "text", // "text" | "base64" | "binary" (not loaded)
    val sizeBytes: Long? = null
) {
    val fileName: String get() = path.substringAfterLast("/")
    val kind: FileKind get() = fileKindFor(path)
}

enum class FileKind {
    NOTEBOOK, CODE, CSV, IMAGE, MARKDOWN, TEXT, DATA, BINARY
}

/**
 * The Notebook tab opens **only** `.ipynb` files. Every other file routes to
 * the built-in viewers (or the download manager) instead.
 */
fun isNotebookPath(path: String): Boolean =
    path.substringBefore("?").endsWith(".ipynb", ignoreCase = true)

fun fileKindFor(path: String): FileKind {
    val ext = path.substringAfterLast(".", "").substringBefore("?").lowercase()
    return when (ext) {
        "ipynb" -> FileKind.NOTEBOOK
        "csv", "tsv" -> FileKind.CSV
        "png", "jpg", "jpeg", "gif", "webp", "bmp" -> FileKind.IMAGE
        "md", "markdown" -> FileKind.MARKDOWN
        "py", "js", "ts", "tsx", "jsx", "java", "kt", "kts", "c", "h", "cpp", "hpp",
        "cs", "go", "rs", "rb", "php", "swift", "scala", "sh", "bash", "zsh",
        "json", "jsonl", "yaml", "yml", "toml", "xml", "html", "htm", "css", "sql", "r", "svg" ->
            FileKind.CODE
        "txt", "log", "ini", "cfg", "conf", "env", "gitignore", "dockerfile" -> FileKind.TEXT
        "parquet", "xlsx", "xls", "ods" -> FileKind.DATA
        else -> FileKind.BINARY
    }
}

fun fileExtensionOf(path: String): String =
    path.substringAfterLast(".", "").substringBefore("?").lowercase()

data class TerminalEntry(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val isCommand: Boolean = false,
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class McpAuditLog(
    val id: Long = 0,
    val timestampMs: Long,
    val method: String,
    val toolName: String?,
    val argsSummary: String,
    val durationMs: Long,
    val status: String // "OK", "ERROR", "DENIED"
)

sealed interface McpServerState {
    data object Stopped : McpServerState
    data class Running(val port: Int, val activeSseClients: Int = 0) : McpServerState
    data class Error(val message: String) : McpServerState
}

sealed interface TunnelState {
    data object Stopped : TunnelState
    data object Starting : TunnelState
    data class Connected(val publicUrl: String) : TunnelState
    data class BinaryMissing(val guidance: String) : TunnelState
    data class Error(val message: String, val retryInSec: Int? = null) : TunnelState
}

data class CellExecutionResult(
    val cellId: String,
    val executionCount: Int?,
    val state: CellExecState,
    val outputs: List<CellOutput>,
    val durationMs: Long
)

data class PendingExecutionApproval(
    val id: String,
    val toolName: String,
    val summary: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadTask(
    val id: String,
    val remotePath: String,
    val fileName: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: DownloadStatus,
    val localUri: String? = null,
    val localDisplayPath: String? = null,
    val errorMessage: String? = null,
    val speedBytesPerSec: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}
