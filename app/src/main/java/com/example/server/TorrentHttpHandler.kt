package com.example.server

import com.example.data.model.CodecFilterConfig
import com.example.diagnostics.DiagnosticLogCategory
import com.example.diagnostics.DiagnosticLogLevel
import com.example.diagnostics.DiagnosticLogRecorder
import com.example.media.TorrentStreamEngine
import com.example.media.WorkloadCoordinator
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.util.Locale

/**
 * Handles Stremio-compatible P2P BitTorrent streaming routes:
 * - GET/POST /:infoHash/create
 * - GET /:infoHash/stats.json & /:infoHash/:fileIdx/stats.json
 * - GET/POST /:infoHash/remove & /:infoHash/destroy
 * - GET/HEAD /:infoHash/:fileIdx (RFC 7233 HTTP 206 byte-range sequential streaming)
 */
class TorrentHttpHandler(
    private val torrentEngine: TorrentStreamEngine,
    private val workloadCoordinator: WorkloadCoordinator,
    private val diagnostics: DiagnosticLogRecorder? = null
) {
    data class P2pServeResult(
        val statusCode: Int,
        val mimeType: String,
        val bytesSent: Long,
        val diagnosis: String,
        val isError: Boolean = statusCode >= 400
    )

    suspend fun handleInfoHashRoute(
        method: String,
        path: String,
        rawQuery: String,
        requestBody: String,
        rangeHeader: String?,
        sendBody: Boolean,
        config: CodecFilterConfig,
        output: OutputStream,
        downstreamLimitMbpsProvider: () -> Int,
        streamChunkBytesProvider: () -> Int,
        isServerAlive: () -> Boolean
    ): P2pServeResult {
        val trimmed = path.removePrefix("/")
        val segments = trimmed.split('/').filter { it.isNotEmpty() }
        val infoHash = segments.firstOrNull()?.lowercase(Locale.US)
            ?: return respondError(output, 400, "Bad Request", "Missing infoHash", sendBody)

        if (!config.p2pEnabled) {
            val msg = "P2P BitTorrent engine is disabled in StreamBridge Settings."
            val body = JSONObject().put("error", "p2p_disabled").put("message", msg)
                .toString().toByteArray(Charsets.UTF_8)
            writeJsonResponse(output, 503, "Service Unavailable", body, sendBody, retryAfterSec = 5)
            return P2pServeResult(503, "application/json", if (sendBody) body.size.toLong() else 0L, msg, isError = true)
        }

        val second = segments.getOrNull(1)?.lowercase(Locale.US)
        val third = segments.getOrNull(2)?.lowercase(Locale.US)

        // 1. /:infoHash/create
        if (second == "create") {
            val trackers = extractTrackers(requestBody, rawQuery)
            diagnostics?.record(
                level = DiagnosticLogLevel.INFO,
                category = DiagnosticLogCategory.P2P,
                message = "TV requested P2P create for ${infoHash.take(8)} (${trackers.size} trackers)",
                flushImmediately = true
            )
            val started = torrentEngine.ensureTorrentStarted(infoHash, extraTrackers = trackers)
            if (!started) {
                val err = torrentEngine.engineStatus.value.lastError ?: "Failed to initialize P2P swarm"
                diagnostics?.record(
                    level = DiagnosticLogLevel.ERROR,
                    category = DiagnosticLogCategory.P2P,
                    message = "P2P create failed for ${infoHash.take(8)}: $err",
                    flushImmediately = true
                )
                return respondError(output, 503, "Service Unavailable", err, sendBody)
            }
            // Wait briefly for quick metadata resolution (non-fatal if still connecting to peers)
            torrentEngine.awaitMetadata(infoHash, timeoutMs = 8_000L)
            val snap = torrentEngine.getStatsSnapshot(infoHash)
            val json = buildCreateJson(infoHash, snap).toByteArray(Charsets.UTF_8)
            writeJsonResponse(output, 200, "OK", json, sendBody)
            val diag = if (snap != null && snap.files.isNotEmpty()) {
                "P2P swarm ready (${snap.files.size} files, ${snap.peers} peers)"
            } else {
                "P2P swarm initialized · resolving peers & metadata"
            }
            return P2pServeResult(200, "application/json", if (sendBody) json.size.toLong() else 0L, diag)
        }

        // 2. /:infoHash/stats.json or /:infoHash/:fileIdx/stats.json
        if (second == "stats.json" || third == "stats.json") {
            val requestedIdx = if (third == "stats.json") second?.toIntOrNull() else null
            val snap = torrentEngine.getStatsSnapshot(infoHash, requestedIdx)
            val json = buildStatsJson(infoHash, snap).toByteArray(Charsets.UTF_8)
            writeJsonResponse(output, 200, "OK", json, sendBody)
            val diag = if (snap != null) {
                "P2P stats · ${snap.peers} peers · ${(snap.downloadSpeed / 1024)} KB/s"
            } else {
                "P2P stats requested (swarm standby)"
            }
            return P2pServeResult(200, "application/json", if (sendBody) json.size.toLong() else 0L, diag)
        }

        // 3. /:infoHash/remove or /:infoHash/destroy
        if (second == "remove" || second == "destroy") {
            torrentEngine.removeSwarm(infoHash)
            val body = """{"ok":true,"removed":"$infoHash"}""".toByteArray(Charsets.UTF_8)
            writeJsonResponse(output, 200, "OK", body, sendBody)
            return P2pServeResult(200, "application/json", if (sendBody) body.size.toLong() else 0L, "P2P swarm stopped & cache purged")
        }

        // 4. /:infoHash/:fileIdx (or /:infoHash/:fileIdx.mp4 or /:infoHash/:fileIdx/Movie.mkv) -> Sequential HTTP 206 P2P video stream
        val requestedFileIdx = second?.substringBefore('.')?.toIntOrNull() ?: -1
        val queryTrackers = extractTrackers(requestBody, rawQuery)

        val prepared = torrentEngine.prepareFileForStreaming(
            infoHashRaw = infoHash,
            requestedFileIdx = requestedFileIdx,
            extraTrackers = queryTrackers,
            strictMp4Mime = config.legacyHlsStrictMp4,
            metadataTimeoutMs = 40_000L
        )
        if (prepared == null) {
            val snap = torrentEngine.getStatsSnapshot(infoHash)
            val peerNote = if (snap != null) " (${snap.peers} peers connected)" else ""
            val msg = "Resolving P2P torrent metadata for ${infoHash.take(8)}…$peerNote — TV will retry automatically."
            val body = JSONObject()
                .put("error", "metadata_pending")
                .put("message", msg)
                .toString()
                .toByteArray(Charsets.UTF_8)
            writeJsonResponse(output, 503, "Service Unavailable", body, sendBody, retryAfterSec = 3)
            return P2pServeResult(503, "application/json", if (sendBody) body.size.toLong() else 0L, msg, isError = true)
        }

        if (prepared.fileSize <= 0L) {
            return respondError(output, 404, "Not Found", "Selected torrent file is empty", sendBody)
        }

        val parsedRange = parseByteRange(rangeHeader, prepared.fileSize)
            ?: run {
                writeRangeNotSatisfiable(output, prepared.fileSize)
                return P2pServeResult(416, prepared.mimeType, 0L, "TV requested out-of-bounds P2P range", isError = true)
            }

        val (start, end, isPartial) = parsedRange
        val length = end - start + 1L
        val code = if (isPartial) 206 else 200
        val reason = if (isPartial) "Partial Content" else "OK"

        if (!sendBody) {
            writeP2pMediaHeaders(
                output = output,
                code = code,
                reason = reason,
                mimeType = prepared.mimeType,
                fileName = prepared.fileName,
                contentLength = length,
                start = start,
                end = end,
                totalLength = prepared.fileSize,
                isPartial = isPartial
            )
            output.flush()
            return P2pServeResult(
                statusCode = code,
                mimeType = prepared.mimeType,
                bytesSent = 0L,
                diagnosis = "P2P HEAD OK · ${prepared.fileName} (${prepared.fileSize / (1024 * 1024)} MB)"
            )
        }

        torrentEngine.beginStreamRead(infoHash)
        var totalSent = 0L
        var raf: RandomAccessFile? = null
        try {
            // Ensure the first requested piece is actually downloaded before sending 206/200 headers.
            // Legacy Smart TV players (e.g. Samsung Tizen AVPlay) abort if headers arrive followed by silence.
            val firstReqAbsOffset = prepared.fileOffsetInTorrent + start
            val firstReqPiece = (firstReqAbsOffset / prepared.pieceLength).toInt()
                .coerceIn(prepared.firstPiece, prepared.lastPiece)
            diagnostics?.record(
                level = DiagnosticLogLevel.INFO,
                category = DiagnosticLogCategory.P2P,
                message = "TV play request ${infoHash.take(8)}/#${prepared.fileIndex} · awaiting piece #$firstReqPiece (range=${rangeHeader ?: "full"})",
                flushImmediately = true
            )
            val firstPieceReady = torrentEngine.awaitPieceReady(
                prepared = prepared,
                pieceIndex = firstReqPiece,
                timeoutMs = 18_000L
            )
            if (!firstPieceReady) {
                val snap = torrentEngine.getStatsSnapshot(infoHash, prepared.fileIndex)
                val peers = snap?.peers ?: 0
                val progressPct = ((snap?.streamProgress ?: 0.0) * 100.0).toInt()
                val msg = "Buffering P2P piece #$firstReqPiece for ${prepared.fileName} ($peers peers, $progressPct%) — TV will retry."
                diagnostics?.record(
                    level = DiagnosticLogLevel.WARN,
                    category = DiagnosticLogCategory.P2P,
                    message = msg,
                    flushImmediately = true
                )
                val body = JSONObject()
                    .put("error", "buffering_first_piece")
                    .put("piece", firstReqPiece)
                    .put("peers", peers)
                    .put("progress", progressPct)
                    .put("message", msg)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                writeJsonResponse(output, 503, "Service Unavailable", body, sendBody = true, retryAfterSec = 2)
                return P2pServeResult(503, "application/json", body.size.toLong(), msg, isError = true)
            }

            writeP2pMediaHeaders(
                output = output,
                code = code,
                reason = reason,
                mimeType = prepared.mimeType,
                fileName = prepared.fileName,
                contentLength = length,
                start = start,
                end = end,
                totalLength = prepared.fileSize,
                isPartial = isPartial
            )
            output.flush()
            diagnostics?.record(
                level = DiagnosticLogLevel.INFO,
                category = DiagnosticLogCategory.P2P,
                message = "Piece #$firstReqPiece ready -> sent HTTP $code headers for ${prepared.fileName}",
                flushImmediately = true
            )

            val rateLimiter = StreamRateLimiter(
                limitMbpsProvider = downstreamLimitMbpsProvider,
                isActiveProvider = isServerAlive
            )
            val buffer = workloadCoordinator.borrowBuffer(streamChunkBytesProvider())
            try {
                var currentPos = start
                var remaining = length

                while (remaining > 0L && isServerAlive()) {
                    val absOffset = prepared.fileOffsetInTorrent + currentPos
                    val pieceIdx = (absOffset / prepared.pieceLength).toInt()
                        .coerceIn(prepared.firstPiece, prepared.lastPiece)

                    val pieceReady = torrentEngine.awaitPieceReady(
                        prepared = prepared,
                        pieceIndex = pieceIdx,
                        timeoutMs = 45_000L
                    )
                    if (!pieceReady) {
                        break
                    }

                    // Wait briefly for filesystem visibility right after the very first piece flushes
                    if (raf == null) {
                        var waitTries = 0
                        while (!prepared.localFile.exists() && waitTries < 30) {
                            delay(50L)
                            waitTries++
                        }
                        if (!prepared.localFile.exists()) break
                        raf = RandomAccessFile(prepared.localFile, "r")
                    }

                    val pieceEndAbs = ((pieceIdx.toLong() + 1L) * prepared.pieceLength.toLong())
                    val bytesUntilPieceEnd = (pieceEndAbs - absOffset).coerceAtLeast(1L)
                    var toSendFromPiece = minOf(remaining, bytesUntilPieceEnd)

                    raf.seek(currentPos)
                    var emptyReads = 0
                    while (toSendFromPiece > 0L && isServerAlive()) {
                        val chunkLen = minOf(buffer.size.toLong(), toSendFromPiece).toInt()
                        val read = raf.read(buffer, 0, chunkLen)
                        if (read <= 0) {
                            emptyReads++
                            if (emptyReads >= 40) {
                                remaining = 0L
                                break
                            }
                            delay(50L)
                            raf.seek(currentPos)
                            continue
                        }
                        emptyReads = 0
                        rateLimiter.acquire(read)
                        output.write(buffer, 0, read)
                        output.flush()
                        currentPos += read
                        remaining -= read
                        toSendFromPiece -= read
                        totalSent += read
                    }
                }
            } finally {
                workloadCoordinator.releaseBuffer(buffer)
            }

            val capMbps = downstreamLimitMbpsProvider()
            val capSuffix = if (capMbps > 0) " · Cap ${capMbps}M" else ""
            val snap = torrentEngine.getStatsSnapshot(infoHash, prepared.fileIndex)
            val peerInfo = snap?.let { " · ${it.peers} peers" } ?: ""
            return P2pServeResult(
                statusCode = code,
                mimeType = prepared.mimeType,
                bytesSent = totalSent,
                diagnosis = "P2P $code Stream · ${prepared.fileName}$peerInfo$capSuffix"
            )
        } finally {
            runCatching { raf?.close() }
            torrentEngine.endStreamRead(infoHash)
        }
    }

    private fun extractTrackers(requestBody: String, rawQuery: String): List<String> {
        val result = mutableListOf<String>()
        // Query ?tr=...
        if (rawQuery.isNotBlank()) {
            rawQuery.split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val key = pair.substring(0, eq).lowercase(Locale.US)
                    if (key == "tr" || key == "tracker") {
                        val decoded = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }
                            .getOrDefault(pair.substring(eq + 1))
                        normalizeTrackerUrl(decoded)?.let { result.add(it) }
                    }
                }
            }
        }
        // Stremio JSON body: { "sources": ["tracker:udp://..."], "trackers": [...], "peerSearch": { "sources": [...] } }
        if (requestBody.isNotBlank()) {
            runCatching {
                val json = JSONObject(requestBody)
                collectTrackersFromJsonArray(json.optJSONArray("sources"), result)
                collectTrackersFromJsonArray(json.optJSONArray("trackers"), result)
                json.optJSONObject("peerSearch")?.let { ps ->
                    collectTrackersFromJsonArray(ps.optJSONArray("sources"), result)
                }
            }
        }
        return result.distinct()
    }

    private fun collectTrackersFromJsonArray(arr: JSONArray?, out: MutableList<String>) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i, "")
            normalizeTrackerUrl(raw)?.let { out.add(it) }
        }
    }

    private fun normalizeTrackerUrl(raw: String): String? {
        val stripped = raw.trim().removePrefix("tracker:").trim()
        return if (
            stripped.startsWith("udp://", ignoreCase = true) ||
            stripped.startsWith("http://", ignoreCase = true) ||
            stripped.startsWith("https://", ignoreCase = true)
        ) stripped else null
    }

    private fun buildCreateJson(infoHash: String, snap: TorrentStreamEngine.TorrentStatsSnapshot?): String {
        val filesArr = JSONArray()
        snap?.files?.forEach { f ->
            filesArr.put(
                JSONObject().apply {
                    put("name", f.name)
                    put("path", f.name)
                    put("length", f.sizeBytes)
                }
            )
        }
        return JSONObject().apply {
            put("infoHash", infoHash)
            put("name", snap?.name ?: "Torrent ${infoHash.take(8)}")
            put("files", filesArr)
            put("guessedFileIdx", snap?.guessedFileIdx ?: 0)
        }.toString()
    }

    private fun buildStatsJson(infoHash: String, snap: TorrentStreamEngine.TorrentStatsSnapshot?): String {
        val filesArr = JSONArray()
        snap?.files?.forEach { f ->
            filesArr.put(
                JSONObject().apply {
                    put("name", f.name)
                    put("path", f.name)
                    put("length", f.sizeBytes)
                }
            )
        }
        return JSONObject().apply {
            put("infoHash", infoHash)
            put("name", snap?.name ?: infoHash)
            put("downloadSpeed", snap?.downloadSpeed ?: 0L)
            put("uploadSpeed", snap?.uploadSpeed ?: 0L)
            put("downloaded", snap?.downloadedBytes ?: 0L)
            put("uploaded", snap?.uploadedBytes ?: 0L)
            put("peers", snap?.peers ?: 0)
            put("unchoked", snap?.seeders ?: 0)
            put("swarmConnections", snap?.peers ?: 0)
            put("swarmPeers", snap?.peers ?: 0)
            put("streamProgress", snap?.streamProgress ?: 0.0)
            put("streamLen", snap?.streamLen ?: 0L)
            put("streamName", snap?.streamName ?: "")
            put("files", filesArr)
        }.toString()
    }

    private data class ByteRange(val start: Long, val end: Long, val isPartial: Boolean)

    private fun parseByteRange(rangeHeader: String?, totalLength: Long): ByteRange? {
        if (totalLength <= 0L) return null
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return ByteRange(0L, totalLength - 1L, isPartial = false)
        }
        val spec = rangeHeader.substringAfter("=", "").substringBefore(',').trim()
        val dashIdx = spec.indexOf('-')
        if (dashIdx < 0) return null

        val startStr = spec.substring(0, dashIdx).trim()
        val endStr = spec.substring(dashIdx + 1).trim()

        val start: Long
        val end: Long
        if (startStr.isEmpty()) {
            val suffixLen = endStr.toLongOrNull() ?: return null
            start = (totalLength - suffixLen).coerceAtLeast(0L)
            end = totalLength - 1L
        } else {
            start = startStr.toLongOrNull() ?: return null
            end = if (endStr.isEmpty()) totalLength - 1L else (endStr.toLongOrNull() ?: return null)
        }
        if (start < 0L || start >= totalLength || end < start) return null
        return ByteRange(start, minOf(end, totalLength - 1L), isPartial = true)
    }

    private fun respondError(
        output: OutputStream,
        code: Int,
        reason: String,
        message: String,
        sendBody: Boolean
    ): P2pServeResult {
        val body = JSONObject().put("error", message).toString().toByteArray(Charsets.UTF_8)
        writeJsonResponse(output, code, reason, body, sendBody)
        return P2pServeResult(code, "application/json", if (sendBody) body.size.toLong() else 0L, message, isError = true)
    }

    private fun writeJsonResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        body: ByteArray,
        sendBody: Boolean,
        retryAfterSec: Int? = null
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $reason\r\n")
        sb.append("Server: StreamBridge/1.0\r\n")
        sb.append("Content-Type: application/json\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        if (retryAfterSec != null) {
            sb.append("Retry-After: $retryAfterSec\r\n")
        }
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, HEAD, POST, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: *\r\n")
        sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
        sb.append("Cache-Control: no-cache, no-transform\r\n")
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (sendBody && body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun writeP2pMediaHeaders(
        output: OutputStream,
        code: Int,
        reason: String,
        mimeType: String,
        fileName: String,
        contentLength: Long,
        start: Long,
        end: Long,
        totalLength: Long,
        isPartial: Boolean
    ) {
        val safeName = fileName.replace("\"", "").replace("\r", "").replace("\n", "").ifBlank { "stream.mp4" }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $reason\r\n")
        sb.append("Server: StreamBridge/1.0\r\n")
        sb.append("Content-Type: $mimeType\r\n")
        sb.append("Content-Disposition: inline; filename=\"$safeName\"\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Content-Length: $contentLength\r\n")
        if (isPartial) {
            sb.append("Content-Range: bytes $start-$end/$totalLength\r\n")
        }
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, HEAD, POST, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: *\r\n")
        sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, Content-Type, Content-Disposition\r\n")
        sb.append("Cache-Control: no-cache, no-transform\r\n")
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    private fun writeRangeNotSatisfiable(output: OutputStream, totalLength: Long) {
        val headers = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
            "Content-Range: bytes */$totalLength\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: 0\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
    }
}
