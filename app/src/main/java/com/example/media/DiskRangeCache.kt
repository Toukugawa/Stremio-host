package com.example.media

import android.content.Context
import com.example.data.model.CodecFilterConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class UpstreamMetadata(
    val resolvedUrl: String,
    val contentLength: Long,
    val contentType: String,
    val supportsRanges: Boolean
)

data class CachedChunkResult(
    val bytes: ByteArray,
    val fromCache: Boolean
)

class DiskRangeCache(context: Context) {

    val cacheDir: File = File(context.cacheDir, "streambridge_chunks")
    val transcodedDir: File = File(context.filesDir, "streambridge_transcoded")

    fun ensureDirectories() {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        if (!transcodedDir.exists()) transcodedDir.mkdirs()
    }

    private val metadataCache = ConcurrentHashMap<String, UpstreamMetadata>()

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun resolveMetadata(
        url: String,
        config: CodecFilterConfig,
        extraHeaders: Map<String, String> = emptyMap()
    ): UpstreamMetadata {
        val cacheKey = if (extraHeaders.isEmpty()) url else "$url|${extraHeaders["Referer"].orEmpty()}"
        metadataCache[cacheKey]?.let { return it }

        val headReq = buildRequest(url, config, extraHeaders).head().build()
        try {
            httpClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val type = normalizeVideoMime(resp.header("Content-Type"), resp.request.url.toString(), config.legacyHlsStrictMp4)
                    val acceptRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    val meta = UpstreamMetadata(
                        resolvedUrl = resp.request.url.toString(),
                        contentLength = len,
                        contentType = type,
                        supportsRanges = acceptRanges || len > 0
                    )
                    if (len > 0) {
                        metadataCache[cacheKey] = meta
                        return meta
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to bytes=0-0 probe
        }

        // Fallback probe using Range: bytes=0-0 (many CDNs reject HEAD or omit Content-Length)
        val probeReq = buildRequest(url, config, extraHeaders)
            .header("Range", "bytes=0-0")
            .get()
            .build()
        httpClient.newCall(probeReq).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("Upstream returned HTTP ${resp.code} ${resp.message}")
            }
            val contentRange = resp.header("Content-Range")
            val totalFromRange = contentRange?.substringAfter('/')?.toLongOrNull()
            val contentLen = totalFromRange ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L
            val type = normalizeVideoMime(resp.header("Content-Type"), resp.request.url.toString(), config.legacyHlsStrictMp4)
            val meta = UpstreamMetadata(
                resolvedUrl = resp.request.url.toString(),
                contentLength = contentLen,
                contentType = type,
                supportsRanges = resp.code == 206 || contentLen > 0
            )
            metadataCache[cacheKey] = meta
            return meta
        }
    }

    fun fetchAlignedBlock(
        meta: UpstreamMetadata,
        blockIndex: Long,
        config: CodecFilterConfig,
        extraHeaders: Map<String, String> = emptyMap()
    ): CachedChunkResult {
        val blockFile = blockFileFor(meta.resolvedUrl, blockIndex)
        if (blockFile.exists() && blockFile.length() > 0) {
            blockFile.setLastModified(System.currentTimeMillis())
            return CachedChunkResult(blockFile.readBytes(), fromCache = true)
        }

        val start = blockIndex * BLOCK_SIZE_BYTES
        val end = if (meta.contentLength > 0) {
            minOf(start + BLOCK_SIZE_BYTES - 1, meta.contentLength - 1)
        } else {
            start + BLOCK_SIZE_BYTES - 1
        }
        if (meta.contentLength > 0 && start >= meta.contentLength) {
            return CachedChunkResult(ByteArray(0), fromCache = false)
        }

        val req = buildRequest(meta.resolvedUrl, config, extraHeaders)
            .header("Range", "bytes=$start-$end")
            .get()
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("Upstream fetch failed with HTTP ${resp.code}")
            }
            val data = resp.body?.bytes() ?: ByteArray(0)
            if (data.isNotEmpty()) {
                ensureDirectories()
                val tmp = File(cacheDir, "${blockFile.name}.tmp")
                tmp.writeBytes(data)
                tmp.renameTo(blockFile)
                enforceCacheLimit(config.maxCacheSizeMb.toLong() * 1024L * 1024L)
            }
            return CachedChunkResult(data, fromCache = false)
        }
    }

    fun prefetchNextBlockAsync(
        meta: UpstreamMetadata,
        nextBlockIndex: Long,
        config: CodecFilterConfig,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        if (meta.contentLength <= 0) return
        val start = nextBlockIndex * BLOCK_SIZE_BYTES
        if (start >= meta.contentLength) return
        val blockFile = blockFileFor(meta.resolvedUrl, nextBlockIndex)
        if (blockFile.exists()) return
        runCatching { fetchAlignedBlock(meta, nextBlockIndex, config, extraHeaders) }
    }

    fun getDiskCacheSizeBytes(): Long = directorySize(cacheDir)

    fun getTranscodedSizeBytes(): Long = directorySize(transcodedDir)

    fun clearStreamCache() {
        metadataCache.clear()
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    fun clearTranscodedFiles() {
        transcodedDir.listFiles()?.forEach { it.delete() }
    }

    fun clearInMemoryMetadata(): Int {
        val count = metadataCache.size
        metadataCache.clear()
        return count
    }

    fun evictIdleConnections() {
        runCatching { httpClient.connectionPool.evictAll() }
    }

    fun sweepOrphanTempFiles(skipActiveTranscode: Boolean): Int {
        var removed = 0
        val staleCutoffMs = System.currentTimeMillis() - 10_000L
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".tmp") && file.lastModified() < staleCutoffMs) {
                if (file.delete()) removed++
            }
        }
        if (!skipActiveTranscode) {
            transcodedDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".tmp.mp4")) {
                    if (file.delete()) removed++
                }
            }
        }
        return removed
    }

    fun outputFileForMedia(id: String): File {
        if (!transcodedDir.exists()) transcodedDir.mkdirs()
        return File(transcodedDir, "$id.mp4")
    }

    fun dirtyFragFileForMedia(id: String): File {
        if (!transcodedDir.exists()) transcodedDir.mkdirs()
        return File(transcodedDir, "$id.frag.mp4")
    }

    private fun enforceCacheLimit(maxBytes: Long) {
        val files = cacheDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        for (file in sortedOldestFirst) {
            if (total <= (maxBytes * 85) / 100) break
            val len = file.length()
            if (file.delete()) {
                total -= len
            }
        }
    }

    private fun directorySize(dir: File): Long {
        return dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    private fun blockFileFor(url: String, blockIndex: Long): File {
        val key = sha256Short(url)
        return File(cacheDir, "${key}_b${blockIndex}.chk")
    }

    fun buildRequest(
        url: String,
        config: CodecFilterConfig,
        extraHeaders: Map<String, String> = emptyMap()
    ): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", config.customUserAgent)
            .header("Accept", "*/*")
        if (config.customReferer.isNotBlank()) {
            builder.header("Referer", config.customReferer.trim())
        }
        extraHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() &&
                !k.equals("Host", ignoreCase = true) &&
                !k.equals("Range", ignoreCase = true) &&
                !k.equals("Content-Length", ignoreCase = true)
            ) {
                builder.header(k.trim(), v.trim())
            }
        }
        return builder
    }

    private fun normalizeVideoMime(headerType: String?, url: String, strictMp4: Boolean = true): String {
        val cleanHeader = headerType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (cleanHeader.contains("mpegurl")) {
            return "application/vnd.apple.mpegurl"
        }
        val lowerUrl = url.substringBefore('?').lowercase()
        if (lowerUrl.endsWith(".m3u8")) return "application/vnd.apple.mpegurl"
        if (lowerUrl.endsWith(".vtt")) return "text/vtt"
        if (strictMp4 && (cleanHeader == "application/octet-stream" || cleanHeader.isEmpty() || lowerUrl.endsWith(".mp4"))) {
            return "video/mp4"
        }
        if (cleanHeader.startsWith("video/")) {
            return cleanHeader
        }
        return when {
            lowerUrl.endsWith(".mkv") -> if (strictMp4) "video/mp4" else "video/x-matroska"
            lowerUrl.endsWith(".webm") -> "video/webm"
            lowerUrl.endsWith(".ts") -> "video/mp2t"
            lowerUrl.endsWith(".mov") -> "video/quicktime"
            else -> "video/mp4"
        }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val BLOCK_SIZE_BYTES = 2L * 1024L * 1024L // 2 MB aligned cache blocks
    }
}
