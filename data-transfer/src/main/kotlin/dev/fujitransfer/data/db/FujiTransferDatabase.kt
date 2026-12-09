package dev.fujitransfer.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "camera_profiles")
data class CameraProfileEntity(
    @PrimaryKey val profileKey: String,
    val displayName: String,
    val bleAddress: String? = null,
    val bleProfileKind: String = "BASIC",
    val basicTokenHex: String? = null,
    val lastConnectedEpochMs: Long = System.currentTimeMillis(),
)

enum class TransferJobStatus {
    QUEUED,
    IN_PROGRESS,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Entity(
    tableName = "transfer_jobs",
    indices = [Index(value = ["profileKey", "filename", "expectedBytes"], unique = false)],
)
data class TransferJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileKey: String,
    val handle: Long,
    val filename: String,
    val mediaKind: String,
    val expectedBytes: Long,
    val bytesWritten: Long = 0L,
    val partPath: String,
    val status: String = TransferJobStatus.QUEUED.name,
    val failureReason: String? = null,
    val publishedUri: String? = null,
    val sha256: String? = null,
    val filmSimulation: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "imported_files",
    indices = [Index(value = ["profileKey", "filename", "sizeBytes"], unique = true)],
)
data class ImportedFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileKey: String,
    val filename: String,
    val sizeBytes: Long,
    val sha256: String,
    val publishedUri: String,
    val importedAtEpochMs: Long = System.currentTimeMillis(),
)

@Dao
interface CameraProfileDao {
    @Query("SELECT * FROM camera_profiles ORDER BY lastConnectedEpochMs DESC")
    fun observeAll(): Flow<List<CameraProfileEntity>>

    @Query("SELECT * FROM camera_profiles WHERE profileKey = :key LIMIT 1")
    suspend fun find(key: String): CameraProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: CameraProfileEntity)

    @Query("DELETE FROM camera_profiles WHERE profileKey = :key")
    suspend fun delete(key: String)
}

@Dao
interface TransferJobDao {
    @Query("SELECT * FROM transfer_jobs ORDER BY id DESC")
    fun observeAll(): Flow<List<TransferJobEntity>>

    @Query("SELECT * FROM transfer_jobs WHERE status IN ('QUEUED', 'IN_PROGRESS') ORDER BY id ASC")
    suspend fun pendingJobs(): List<TransferJobEntity>

    @Query("SELECT * FROM transfer_jobs WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): TransferJobEntity?

    @Insert
    suspend fun insert(job: TransferJobEntity): Long

    @Query("UPDATE transfer_jobs SET bytesWritten = :bytes, status = :status, updatedAtEpochMs = :now WHERE id = :id")
    suspend fun updateProgress(id: Long, bytes: Long, status: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE transfer_jobs SET status = :status, failureReason = :reason, updatedAtEpochMs = :now WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, reason: String? = null, now: Long = System.currentTimeMillis())

    @Query("UPDATE transfer_jobs SET status = 'COMPLETED', bytesWritten = :bytes, sha256 = :sha256, publishedUri = :uri, failureReason = NULL, updatedAtEpochMs = :now WHERE id = :id")
    suspend fun markCompleted(id: Long, bytes: Long, sha256: String, uri: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE transfer_jobs SET status = 'PAUSED', updatedAtEpochMs = :now WHERE status IN ('QUEUED', 'IN_PROGRESS')")
    suspend fun pauseActive(now: Long = System.currentTimeMillis())

    @Query("UPDATE transfer_jobs SET status = 'QUEUED', failureReason = NULL, updatedAtEpochMs = :now WHERE status IN ('PAUSED', 'FAILED')")
    suspend fun requeuePausedAndFailed(now: Long = System.currentTimeMillis())

    @Query("UPDATE transfer_jobs SET status = 'CANCELLED', updatedAtEpochMs = :now WHERE status IN ('QUEUED', 'IN_PROGRESS', 'PAUSED')")
    suspend fun cancelAllActive(now: Long = System.currentTimeMillis())

    @Query("DELETE FROM transfer_jobs WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearFinished()
}

@Dao
interface ImportedFileDao {
    @Query("SELECT filename || ':' || sizeBytes FROM imported_files WHERE profileKey = :profileKey")
    fun observeImportedKeys(profileKey: String): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM imported_files WHERE profileKey = :profileKey AND filename = :filename AND sizeBytes = :sizeBytes)")
    suspend fun exists(profileKey: String, filename: String, sizeBytes: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ImportedFileEntity)
}

@Database(
    entities = [CameraProfileEntity::class, TransferJobEntity::class, ImportedFileEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class FujiTransferDatabase : RoomDatabase() {
    abstract fun cameraProfiles(): CameraProfileDao
    abstract fun transferJobs(): TransferJobDao
    abstract fun importedFiles(): ImportedFileDao
}
