package com.example.data

import com.example.data.db.AppDatabase
import com.example.data.db.BridgedMediaEntity
import com.example.data.db.RequestLogEntity
import com.example.data.model.CodecFilterConfig
import com.example.data.model.TvProfile
import com.example.data.prefs.SettingsRepository
import kotlinx.coroutines.flow.Flow

class BridgeRepository(
    database: AppDatabase,
    private val settingsRepository: SettingsRepository
) {
    private val mediaDao = database.bridgedMediaDao()
    private val logDao = database.requestLogDao()

    val configFlow: Flow<CodecFilterConfig> = settingsRepository.configFlow
    val bridgedMediaFlow: Flow<List<BridgedMediaEntity>> = mediaDao.observeAll()
    val requestLogsFlow: Flow<List<RequestLogEntity>> = logDao.observeRecentLogs()

    suspend fun getConfig(): CodecFilterConfig = settingsRepository.getCurrentConfig()

    suspend fun applyTvProfile(profile: TvProfile) = settingsRepository.applyTvProfile(profile)

    suspend fun updateConfig(transform: (CodecFilterConfig) -> CodecFilterConfig) =
        settingsRepository.updateConfig(transform)

    suspend fun getAllMediaSnapshot(): List<BridgedMediaEntity> = mediaDao.getAllSnapshot()

    suspend fun getMediaById(id: String): BridgedMediaEntity? = mediaDao.getById(id)

    suspend fun upsertMedia(entity: BridgedMediaEntity) = mediaDao.upsert(entity)

    suspend fun updateTranscodeProgress(
        id: String,
        status: String,
        progress: Int,
        errorMessage: String? = null
    ) = mediaDao.updateTranscodeProgress(id, status, progress, errorMessage)

    suspend fun markTranscodeCompleted(
        id: String,
        status: String,
        outputPath: String,
        outputBytes: Long
    ) = mediaDao.markTranscodeCompleted(id, status, outputPath, outputBytes)

    suspend fun deleteMedia(id: String) = mediaDao.deleteById(id)

    suspend fun clearAllTranscodedReferences() = mediaDao.clearAllTranscodedReferences()

    suspend fun recordRequestLog(log: RequestLogEntity) {
        logDao.insert(log)
        logDao.trimOldLogs()
    }

    suspend fun clearLogs() = logDao.clearAll()
}
