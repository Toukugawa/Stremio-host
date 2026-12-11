package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "bridged_media")
data class BridgedMediaEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourceUri: String,
    val isLocalFile: Boolean,
    val containerFormat: String,
    val videoMime: String,
    val audioMime: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val contentLengthBytes: Long,
    val needsVideoTranscode: Boolean,
    val needsAudioTranscode: Boolean,
    val needsContainerRemux: Boolean,
    val verdictTitle: String,
    val verdictDetail: String,
    val status: String,
    val transcodeProgress: Int = 0,
    val transcodedFilePath: String? = null,
    val transcodedFileBytes: Long = 0L,
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "request_logs")
data class RequestLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val clientIp: String,
    val method: String,
    val path: String,
    val rangeHeader: String?,
    val statusCode: Int,
    val mimeType: String,
    val bytesServed: Long,
    val latencyMs: Long,
    val diagnosis: String,
    val isError: Boolean
)
