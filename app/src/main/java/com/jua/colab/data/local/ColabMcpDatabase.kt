package com.jua.colab.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "cached_notebooks")
data class CachedNotebookEntity(
    @PrimaryKey val id: String,
    val name: String,
    val remotePath: String?,
    val ipynbJson: String,
    val isDirty: Boolean,
    val updatedAtMs: Long
)

@Entity(tableName = "cell_history")
data class CellHistoryEntity(
    @PrimaryKey(autoGenerate = true) val historyId: Long = 0,
    val notebookId: String,
    val cellId: String,
    val source: String,
    val actor: String,
    val timestampMs: Long
)

@Entity(tableName = "mcp_audit_logs")
data class McpAuditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val method: String,
    val toolName: String?,
    val argsSummary: String,
    val durationMs: Long,
    val status: String
)

@Entity(tableName = "file_downloads")
data class FileDownloadEntity(
    @PrimaryKey val id: String,
    val remotePath: String,
    val fileName: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: String,
    val localUri: String?,
    val localDisplayPath: String?,
    val errorMessage: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Dao
interface CachedNotebookDao {
    @Query("SELECT * FROM cached_notebooks ORDER BY updatedAtMs DESC")
    fun observeAllNotebooks(): Flow<List<CachedNotebookEntity>>

    @Query("SELECT * FROM cached_notebooks WHERE id = :id LIMIT 1")
    suspend fun getNotebookById(id: String): CachedNotebookEntity?

    @Query("SELECT * FROM cached_notebooks ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun getLatestNotebook(): CachedNotebookEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotebook(entity: CachedNotebookEntity)

    @Query("DELETE FROM cached_notebooks WHERE id = :id")
    suspend fun deleteNotebook(id: String)
}

@Dao
interface CellHistoryDao {
    @Query("SELECT * FROM cell_history WHERE cellId = :cellId ORDER BY timestampMs DESC LIMIT 20")
    fun observeCellHistory(cellId: String): Flow<List<CellHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(entry: CellHistoryEntity)
}

@Dao
interface McpAuditDao {
    @Query("SELECT * FROM mcp_audit_logs ORDER BY timestampMs DESC LIMIT 200")
    fun observeAuditLogs(): Flow<List<McpAuditEntity>>

    @Query("SELECT * FROM mcp_audit_logs ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentLogs(limit: Int = 50): List<McpAuditEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(entity: McpAuditEntity): Long

    @Query("DELETE FROM mcp_audit_logs")
    suspend fun clearAll()
}

@Dao
interface FileDownloadDao {
    @Query("SELECT * FROM file_downloads ORDER BY createdAtMs DESC")
    fun observeAllDownloads(): Flow<List<FileDownloadEntity>>

    @Query("SELECT * FROM file_downloads WHERE status IN ('QUEUED', 'DOWNLOADING') ORDER BY createdAtMs ASC")
    suspend fun getIncompleteDownloads(): List<FileDownloadEntity>

    @Query("SELECT * FROM file_downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): FileDownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FileDownloadEntity)

    @Query("UPDATE file_downloads SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, status = :status, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun updateProgress(id: String, downloadedBytes: Long, totalBytes: Long, status: String, updatedAtMs: Long)

    @Query("UPDATE file_downloads SET status = 'COMPLETED', downloadedBytes = :totalBytes, totalBytes = :totalBytes, localUri = :localUri, localDisplayPath = :localDisplayPath, errorMessage = NULL, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun markCompleted(id: String, localUri: String, localDisplayPath: String, totalBytes: Long, updatedAtMs: Long)

    @Query("UPDATE file_downloads SET status = :status, errorMessage = :errorMessage, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun markStopped(id: String, status: String, errorMessage: String?, updatedAtMs: Long)

    @Query("DELETE FROM file_downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM file_downloads WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinished()
}

@Database(
    entities = [
        CachedNotebookEntity::class,
        CellHistoryEntity::class,
        McpAuditEntity::class,
        FileDownloadEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class ColabMcpDatabase : RoomDatabase() {
    abstract fun cachedNotebookDao(): CachedNotebookDao
    abstract fun cellHistoryDao(): CellHistoryDao
    abstract fun mcpAuditDao(): McpAuditDao
    abstract fun fileDownloadDao(): FileDownloadDao

    companion object {
        @Volatile
        private var INSTANCE: ColabMcpDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `file_downloads` (
                        `id` TEXT NOT NULL,
                        `remotePath` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `localUri` TEXT,
                        `localDisplayPath` TEXT,
                        `errorMessage` TEXT,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): ColabMcpDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ColabMcpDatabase::class.java,
                    "colab_mcp.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
