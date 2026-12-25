package com.jua.colab.data.download

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.jua.colab.data.colab.ColabControlApi
import com.jua.colab.data.jupyter.JupyterSessionClient
import com.jua.colab.data.local.FileDownloadDao
import com.jua.colab.data.local.FileDownloadEntity
import com.jua.colab.domain.model.DownloadStatus
import com.jua.colab.domain.model.DownloadTask
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.service.ColabMcpForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class FileDownloadManager(
    private val context: Context,
    private val downloadDao: FileDownloadDao,
    private val jupyterClient: JupyterSessionClient,
    private val colabControlApi: ColabControlApi,
    private val runtimeStateFlow: StateFlow<RuntimeSessionState>,
    private val restoreInterruptedOnStart: Boolean = true
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private val speedByTaskId = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val ownedTaskIds = ConcurrentHashMap.newKeySet<String>()
    private var workerJob: Job? = null

    val downloads: StateFlow<List<DownloadTask>> = combine(
        downloadDao.observeAllDownloads(),
        speedByTaskId
    ) { entities, speeds ->
        entities.map { e ->
            val st = runCatching { DownloadStatus.valueOf(e.status) }.getOrDefault(DownloadStatus.FAILED)
            DownloadTask(
                id = e.id,
                remotePath = e.remotePath,
                fileName = e.fileName,
                totalBytes = e.totalBytes,
                downloadedBytes = e.downloadedBytes,
                status = st,
                localUri = e.localUri,
                localDisplayPath = e.localDisplayPath,
                errorMessage = e.errorMessage,
                speedBytesPerSec = if (st == DownloadStatus.DOWNLOADING) (speeds[e.id] ?: 0L) else 0L,
                createdAtMs = e.createdAtMs,
                updatedAtMs = e.updatedAtMs
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        if (restoreInterruptedOnStart) {
            scope.launch {
                restoreInterruptedDownloads()
            }
        }
        scope.launch {
            runtimeStateFlow.collect { state ->
                if (state is RuntimeSessionState.Connected) {
                    val pending = downloadDao.getIncompleteDownloads().filter { it.id in ownedTaskIds }
                    if (pending.isNotEmpty()) {
                        runCatching { ColabMcpForegroundService.startDownloadKeepAlive(context) }
                        ensureWorkerRunning()
                    }
                }
            }
        }
    }

    private suspend fun restoreInterruptedDownloads() {
        val incomplete = downloadDao.getIncompleteDownloads()
        val now = System.currentTimeMillis()
        for (item in incomplete) {
            ownedTaskIds.add(item.id)
            if (item.status == DownloadStatus.DOWNLOADING.name) {
                downloadDao.upsert(
                    item.copy(
                        status = DownloadStatus.QUEUED.name,
                        downloadedBytes = partFileFor(item.id).length().coerceAtLeast(0L),
                        errorMessage = null,
                        updatedAtMs = now
                    )
                )
            }
        }
        if (incomplete.isNotEmpty() && runtimeStateFlow.value is RuntimeSessionState.Connected) {
            runCatching { ColabMcpForegroundService.startDownloadKeepAlive(context) }
            ensureWorkerRunning()
        }
    }

    suspend fun enqueueDownload(
        remotePath: String,
        fileName: String,
        expectedSizeBytes: Long? = null
    ): DownloadTask {
        val cleanName = fileName.substringAfterLast('/').ifBlank { "download_${System.currentTimeMillis()}" }
        val now = System.currentTimeMillis()
        val entity = FileDownloadEntity(
            id = UUID.randomUUID().toString(),
            remotePath = remotePath.trimStart('/'),
            fileName = cleanName,
            totalBytes = expectedSizeBytes?.takeIf { it > 0L } ?: -1L,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED.name,
            localUri = null,
            localDisplayPath = null,
            errorMessage = null,
            createdAtMs = now,
            updatedAtMs = now
        )
        ownedTaskIds.add(entity.id)
        downloadDao.upsert(entity)
        runCatching { ColabMcpForegroundService.startDownloadKeepAlive(context) }
        ensureWorkerRunning()
        return DownloadTask(
            id = entity.id,
            remotePath = entity.remotePath,
            fileName = entity.fileName,
            totalBytes = entity.totalBytes,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED,
            createdAtMs = now,
            updatedAtMs = now
        )
    }

    fun cancelDownload(id: String) {
        scope.launch {
            activeJobs.remove(id)?.cancel(CancellationException("Cancelled by user"))
            pausedTaskIds.remove(id)
            speedByTaskId.update { it - id }
            downloadDao.markStopped(
                id = id,
                status = DownloadStatus.CANCELLED.name,
                errorMessage = "Cancelled",
                updatedAtMs = System.currentTimeMillis()
            )
            cleanupPartFile(id)
        }
    }

    /**
     * Pauses a download without discarding the partial .part file, so
     * [resumeDownload] can continue from the exact byte offset on disk.
     */
    fun pauseDownload(id: String) {
        scope.launch {
            pausedTaskIds.add(id)
            val activeJob = activeJobs.remove(id)
            val wasActive = activeJob?.isActive == true
            activeJob?.cancel(CancellationException("Paused by user"))
            speedByTaskId.update { it - id }
            if (!wasActive) {
                // Not currently running (queued): pause in place, keeping bytes.
                val existing = downloadDao.getById(id) ?: return@launch
                if (existing.status == DownloadStatus.QUEUED.name) {
                    downloadDao.updateProgress(
                        id = id,
                        downloadedBytes = partFileFor(id).length().coerceAtLeast(0L),
                        totalBytes = existing.totalBytes,
                        status = DownloadStatus.PAUSED.name,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            }
            // If active, executeSingleDownload's CancellationException catch
            // persists PAUSED status + exact part-file length.
        }
    }

    fun resumeDownload(id: String) {
        scope.launch {
            val existing = downloadDao.getById(id) ?: return@launch
            if (existing.status == DownloadStatus.QUEUED.name ||
                existing.status == DownloadStatus.DOWNLOADING.name ||
                existing.status == DownloadStatus.COMPLETED.name
            ) {
                return@launch
            }
            pausedTaskIds.remove(id)
            ownedTaskIds.add(id)
            downloadDao.upsert(
                existing.copy(
                    status = DownloadStatus.QUEUED.name,
                    downloadedBytes = partFileFor(id).length().coerceAtLeast(0L),
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            runCatching { ColabMcpForegroundService.startDownloadKeepAlive(context) }
            ensureWorkerRunning()
        }
    }

    fun cancelAllActiveDownloads() {
        scope.launch {
            val active = downloadDao.getIncompleteDownloads()
            for (item in active) {
                activeJobs.remove(item.id)?.cancel(CancellationException("Cancelled by user"))
                speedByTaskId.update { it - item.id }
                downloadDao.markStopped(
                    id = item.id,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = "Cancelled",
                    updatedAtMs = System.currentTimeMillis()
                )
                cleanupPartFile(item.id)
            }
        }
    }

    fun retryDownload(id: String) {
        scope.launch {
            val existing = downloadDao.getById(id) ?: return@launch
            ownedTaskIds.add(id)
            pausedTaskIds.remove(id)
            // Retry = restart from scratch (discard any partial .part).
            cleanupPartFile(id)
            downloadDao.upsert(
                existing.copy(
                    status = DownloadStatus.QUEUED.name,
                    downloadedBytes = 0L,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            runCatching { ColabMcpForegroundService.startDownloadKeepAlive(context) }
            ensureWorkerRunning()
        }
    }

    fun removeDownload(id: String) {
        scope.launch {
            activeJobs.remove(id)?.cancel(CancellationException("Removed by user"))
            pausedTaskIds.remove(id)
            speedByTaskId.update { it - id }
            downloadDao.deleteById(id)
            cleanupPartFile(id)
        }
    }

    fun clearFinished() {
        scope.launch {
            downloadDao.clearFinished()
        }
    }

    private fun ensureWorkerRunning() {
        scope.launch {
            queueMutex.withLock {
                if (workerJob?.isActive == true) return@withLock
                workerJob = scope.launch {
                    processQueueLoop()
                }
            }
        }
    }

    private suspend fun processQueueLoop() {
        while (true) {
            val pending = downloadDao.getIncompleteDownloads().filter { it.id in ownedTaskIds }
            val next = pending.firstOrNull { it.status == DownloadStatus.QUEUED.name }
                ?: pending.firstOrNull()
                ?: break

            if (runtimeStateFlow.value !is RuntimeSessionState.Connected) {
                // Keep queued until runtime reconnects or user cancels
                break
            }

            val job = scope.launch {
                executeSingleDownload(next)
            }
            activeJobs[next.id] = job
            job.join()
            activeJobs.remove(next.id)
            speedByTaskId.update { it - next.id }
        }
    }

    private suspend fun executeSingleDownload(task: FileDownloadEntity) {
        val partFile = partFileFor(task.id)
        var keepPartFile = false
        var lastPersistAtMs = 0L
        var lastSpeedSampleAtMs = System.currentTimeMillis()
        var lastSpeedSampleBytes = 0L

        try {
            // Refresh runtime proxy token right before large download if close to expiry
            val connected = runtimeStateFlow.value as? RuntimeSessionState.Connected
                ?: throw IOException("No Colab runtime connected")
            if (connected.runtime.proxyTokenExpireTimeMs - System.currentTimeMillis() < 5 * 60_000L) {
                colabControlApi.getRuntime(connected.runtime.runtimeId).onSuccess { refreshed ->
                    if (refreshed.proxyToken.isNotBlank()) {
                        jupyterClient.updateProxyToken(refreshed.proxyToken)
                    }
                }
            }

            // Resume from the partial .part left by pause/interruption when present.
            var resumeOffset = partFile.length().coerceAtLeast(0L)
            if (task.totalBytes > 0L && resumeOffset > task.totalBytes) {
                partFile.delete()
                resumeOffset = 0L
            }

            downloadDao.updateProgress(
                id = task.id,
                downloadedBytes = resumeOffset,
                totalBytes = task.totalBytes,
                status = DownloadStatus.DOWNLOADING.name,
                updatedAtMs = System.currentTimeMillis()
            )

            val result = jupyterClient.downloadFileToFile(
                remotePath = task.remotePath,
                destinationFile = partFile,
                expectedSizeBytes = task.totalBytes,
                resumeOffsetBytes = resumeOffset
            ) { downloaded, total ->
                val now = System.currentTimeMillis()
                val dt = (now - lastSpeedSampleAtMs).coerceAtLeast(1L)
                if (dt >= 400L) {
                    val deltaBytes = (downloaded - lastSpeedSampleBytes).coerceAtLeast(0L)
                    val speed = (deltaBytes * 1000L) / dt
                    speedByTaskId.update { it + (task.id to speed) }
                    lastSpeedSampleAtMs = now
                    lastSpeedSampleBytes = downloaded
                }
                if (now - lastPersistAtMs >= 350L) {
                    lastPersistAtMs = now
                    scope.launch {
                        downloadDao.updateProgress(
                            id = task.id,
                            downloadedBytes = downloaded,
                            totalBytes = if (total > 0L) total else task.totalBytes,
                            status = DownloadStatus.DOWNLOADING.name,
                            updatedAtMs = now
                        )
                    }
                }
            }

            val finalSize = result.getOrThrow()
            val (localUri, displayPath) = saveTempFileToDownloads(partFile, task.fileName)
            speedByTaskId.update { it - task.id }
            downloadDao.markCompleted(
                id = task.id,
                localUri = localUri,
                localDisplayPath = displayPath,
                totalBytes = finalSize,
                updatedAtMs = System.currentTimeMillis()
            )
        } catch (ce: CancellationException) {
            speedByTaskId.update { it - task.id }
            if (pausedTaskIds.remove(task.id)) {
                // Paused by user: keep the .part file so resume can continue
                // from the exact byte offset already on disk.
                keepPartFile = true
                downloadDao.updateProgress(
                    id = task.id,
                    downloadedBytes = partFile.length().coerceAtLeast(0L),
                    totalBytes = task.totalBytes,
                    status = DownloadStatus.PAUSED.name,
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                downloadDao.markStopped(
                    id = task.id,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = "Cancelled",
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        } catch (t: Throwable) {
            speedByTaskId.update { it - task.id }
            downloadDao.markStopped(
                id = task.id,
                status = DownloadStatus.FAILED.name,
                errorMessage = t.message ?: "Download failed",
                updatedAtMs = System.currentTimeMillis()
            )
        } finally {
            if (!keepPartFile) {
                runCatching { partFile.delete() }
                pausedTaskIds.remove(task.id)
            }
        }
    }

    private fun saveTempFileToDownloads(partFile: File, originalName: String): Pair<String, String> {
        val safeName = originalName
            .substringAfterLast('/')
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .ifBlank { "colab_file_${System.currentTimeMillis()}" }

        val ext = safeName.substringAfterLast('.', "").lowercase()
        val mimeType = if (ext.isNotBlank()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        } else {
            "application/octet-stream"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ColabMCP")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Unable to create Downloads entry for $safeName")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(partFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                    out.flush()
                } ?: throw IOException("Unable to open Downloads output stream")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                return uri.toString() to "Downloads/ColabMCP/$safeName"
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        } else {
            val baseDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ColabMCP")
            baseDir.mkdirs()
            val target = deduplicateFile(baseDir, safeName)
            FileInputStream(partFile).use { input ->
                target.outputStream().use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                    out.flush()
                }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
            return uri.toString() to "Files/Download/ColabMCP/${target.name}"
        }
    }

    private fun deduplicateFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($counter)$ext")
            counter++
        }
        return candidate
    }

    private fun partFileFor(id: String): File {
        val dir = File(context.cacheDir, "downloads").apply { mkdirs() }
        return File(dir, "$id.part")
    }

    private fun cleanupPartFile(id: String) {
        runCatching {
            partFileFor(id).delete()
        }
    }
}
