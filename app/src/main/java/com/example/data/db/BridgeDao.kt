package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BridgedMediaDao {
    @Query("SELECT * FROM bridged_media ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<BridgedMediaEntity>>

    @Query("SELECT * FROM bridged_media ORDER BY updatedAtMs DESC")
    suspend fun getAllSnapshot(): List<BridgedMediaEntity>

    @Query("SELECT * FROM bridged_media WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): BridgedMediaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: BridgedMediaEntity)

    @Query(
        "UPDATE bridged_media SET status = :status, transcodeProgress = :progress, " +
            "errorMessage = :errorMessage, updatedAtMs = :updatedAt WHERE id = :id"
    )
    suspend fun updateTranscodeProgress(
        id: String,
        status: String,
        progress: Int,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE bridged_media SET status = :status, transcodeProgress = 100, " +
            "transcodedFilePath = :outputPath, transcodedFileBytes = :outputBytes, " +
            "errorMessage = NULL, updatedAtMs = :updatedAt WHERE id = :id"
    )
    suspend fun markTranscodeCompleted(
        id: String,
        status: String,
        outputPath: String,
        outputBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM bridged_media WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE bridged_media SET transcodedFilePath = NULL, transcodedFileBytes = 0, transcodeProgress = 0, status = 'PROBED'")
    suspend fun clearAllTranscodedReferences()
}

@Dao
interface RequestLogDao {
    @Query("SELECT * FROM request_logs ORDER BY timestampMs DESC LIMIT 150")
    fun observeRecentLogs(): Flow<List<RequestLogEntity>>

    @Insert
    suspend fun insert(log: RequestLogEntity)

    @Query("DELETE FROM request_logs WHERE id NOT IN (SELECT id FROM request_logs ORDER BY timestampMs DESC LIMIT 200)")
    suspend fun trimOldLogs()

    @Query("DELETE FROM request_logs")
    suspend fun clearAll()
}
