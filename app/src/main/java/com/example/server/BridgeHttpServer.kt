package com.example.server

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import com.example.data.BridgeRepository
import com.example.data.db.BridgedMediaEntity
import com.example.data.db.RequestLogEntity
import com.example.data.model.CodecFilterConfig
import com.example.data.model.ConnectedTvClient
import com.example.data.model.ServerStats
import com.example.diagnostics.DiagnosticLogCategory
import com.example.diagnostics.DiagnosticLogLevel
import com.example.diagnostics.DiagnosticLogRecorder
import com.example.media.CodecInspector
import com.example.media.DiskRangeCache
import com.example.media.SocPerformanceMonitor
import com.example.media.TorrentStreamEngine
import com.example.media.WorkloadCoordinator
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class BridgeHttpServer(
    private val context: Context,
    private val repository: BridgeRepository,
    private val diskRangeCache: DiskRangeCache,
    private val codecInspector: CodecInspector,
    private val torrentEngine: TorrentStreamEngine,
    private val socPerformanceMonitor: SocPerformanceMonitor,
    private val workloadCoordinator: WorkloadCoordinator,
    private val diagnostics: DiagnosticLogRecorder? = null,
    private val onIdleSessionEnded: (() -> Unit)? = null
) {
    private val serverExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        diagnostics?.record(
            level = DiagnosticLogLevel.ERROR,
            category = DiagnosticLogCategory.SERVER,
            message = "Recovered from HTTP server coroutine error",
            throwable = throwable,
            flushImmediately = true
        )
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + serverExceptionHandler)
    private val torrentHandler = TorrentHttpHandler(torrentEngine, workloadCoordinator, diagnostics)

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var idleCleanupJob: Job? = null
    private var clientReaperJob: Job? = null

    private data class ClientSession(
        val ip: String,
        val deviceLabel: String,
        val clientAppTag: String,
        val lastActivity: String,
        val lastSeenMs: Long,
        val openSockets: Int,
        val currentThroughputBps: Long = 0L,
        val totalBytesSent: Long = 0L,
        val requestCount: Long = 0L
    )

    private val connectedClientsMap = ConcurrentHashMap<String, ClientSession>()

    private val activeConnections = AtomicInteger(0)
    private val activeMediaStreams = AtomicInteger(0)
    private val downstreamLimitMbps = AtomicInteger(0)
    private val totalRequests = AtomicLong(0)
    private val totalBytesServed = AtomicLong(0)
    private val cacheHits = AtomicLong(0)
    private val cacheMisses = AtomicLong(0)

    val currentActiveConnections: Int
        get() = activeConnections.get()

    private val _stats = MutableStateFlow(ServerStats())
    val stats: StateFlow<ServerStats> = _stats.asStateFlow()

    fun updateDownstreamLimitMbps(limitMbps: Int) {
        downstreamLimitMbps.set(limitMbps.coerceIn(0, 100))
    }

    fun start(port: Int, lanIp: String) {
        stop()
        try {
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port), 64)
            }
            serverSocket = socket
            diagnostics?.record(
                level = DiagnosticLogLevel.INFO,
                category = DiagnosticLogCategory.SERVER,
                message = "Bridge HTTP server listening on http://$lanIp:$port",
                flushImmediately = true
            )
            _stats.update {
                it.copy(
                    isRunning = true,
                    lanIp = lanIp,
                    port = port,
                    diskCacheBytes = diskRangeCache.getDiskCacheSizeBytes(),
                    transcodedBytes = diskRangeCache.getTranscodedSizeBytes(),
                    p2pCacheBytes = torrentEngine.getP2pCacheSizeBytes(),
                    activeP2pSwarms = torrentEngine.activeSwarmCount,
                    lastError = null
                )
            }
            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    try {
                        val client = socket.accept()
                        val telemetry = socPerformanceMonitor.telemetry.value
                        val tcpBufBytes = (telemetry.resolvedTcpBufferKb * 1024).coerceIn(65_536, 1_048_576)
                        runCatching {
                            client.tcpNoDelay = true
                            client.soTimeout = 30_000
                            client.sendBufferSize = tcpBufBytes
                            client.receiveBufferSize = (tcpBufBytes / 2).coerceIn(65_536, 524_288)
                            // IPTOS_LOWDELAY (0x10) | IPTOS_THROUGHPUT (0x08) for responsive LAN TV streaming
                            client.trafficClass = 0x18
                        }
                        launch(workloadCoordinator.tvStreamDispatcher) { handleClient(client) }
                    } catch (e: IOException) {
                        if (!socket.isClosed) {
                            _stats.update { it.copy(lastError = e.message) }
                            diagnostics?.record(
                                level = DiagnosticLogLevel.ERROR,
                                category = DiagnosticLogCategory.SERVER,
                                message = "Server accept loop interrupted: ${e.message}",
                                throwable = e,
                                flushImmediately = true
                            )
                        }
                        break
                    } catch (t: Throwable) {
                        diagnostics?.record(
                            level = DiagnosticLogLevel.ERROR,
                            category = DiagnosticLogCategory.SERVER,
                            message = "Suppressed error while accepting TV socket",
                            throwable = t,
                            flushImmediately = true
                        )
                    }
                }
            }
            clientReaperJob = scope.launch {
                while (isActive && serverSocket != null) {
                    delay(5_000L)
                    pruneExpiredClientsAndPublish()
                }
            }
        } catch (t: Throwable) {
            diagnostics?.record(
                level = DiagnosticLogLevel.ERROR,
                category = DiagnosticLogCategory.SERVER,
                message = "Cannot bind HTTP port $port",
                throwable = t,
                flushImmediately = true
            )
            _stats.update {
                it.copy(
                    isRunning = false,
                    lastError = "Cannot bind port $port: ${t.message}"
                )
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
        clientReaperJob?.cancel()
        clientReaperJob = null
        connectedClientsMap.clear()
        activeConnections.set(0)
        activeMediaStreams.set(0)
        socPerformanceMonitor.setActiveTvStreamCount(0)
        _stats.update {
            it.copy(
                isRunning = false,
                activeConnections = 0,
                connectedClients = emptyList(),
                currentThroughputBps = 0L,
                nsdRegistered = false
            )
        }
    }

    fun updateLanIp(lanIp: String) {
        _stats.update { it.copy(lanIp = lanIp) }
    }

    fun updateNsdRegistered(registered: Boolean) {
        _stats.update { it.copy(nsdRegistered = registered) }
    }

    fun refreshStorageStats() {
        _stats.update {
            it.copy(
                diskCacheBytes = diskRangeCache.getDiskCacheSizeBytes(),
                transcodedBytes = diskRangeCache.getTranscodedSizeBytes(),
                p2pCacheBytes = torrentEngine.getP2pCacheSizeBytes(),
                activeP2pSwarms = torrentEngine.activeSwarmCount
            )
        }
    }

    private suspend fun handleClient(socket: Socket) {
        val startNs = System.nanoTime()
        val clientIp = (socket.inetAddress?.hostAddress ?: "unknown").removePrefix("::ffff:")
        val isRemoteClient = !isLoopbackIp(clientIp)
        idleCleanupJob?.cancel()
        idleCleanupJob = null
        activeConnections.incrementAndGet()
        if (isRemoteClient) {
            recordClientSocketOpened(clientIp)
        }
        publishLiveCounters(_stats.value.currentThroughputBps)

        var method = "GET"
        var rawTarget = "/"
        var rangeHeader: String? = null
        var statusCode = 200
        var responseMime = "application/json"
        var bytesWritten = 0L
        var diagnosis = "OK"
        var isError = false

        var isMediaRoute = false
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val outBufBytes = (socPerformanceMonitor.telemetry.value.resolvedStreamChunkKb * 1024)
                .coerceIn(32_768, 262_144)
            val output = BufferedOutputStream(socket.getOutputStream(), outBufBytes)

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            method = parts[0].uppercase(Locale.US)
            rawTarget = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }
            rangeHeader = headers["range"]
            val reqContentLen = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
            val requestBody = if (reqContentLen > 0) {
                val bodyBuf = ByteArrayOutputStream(reqContentLen)
                val chunk = ByteArray(minOf(reqContentLen, 4096))
                var toRead = reqContentLen
                while (toRead > 0) {
                    val n = input.read(chunk, 0, minOf(chunk.size, toRead))
                    if (n <= 0) break
                    bodyBuf.write(chunk, 0, n)
                    toRead -= n
                }
                bodyBuf.toString(Charsets.UTF_8.name())
            } else {
                ""
            }

            // Always answer CORS preflight immediately (fixes WebOS / Tizen / Stremio Web fetch blocks)
            if (method == "OPTIONS") {
                statusCode = 204
                responseMime = "text/plain"
                diagnosis = "CORS preflight passed for Smart TV / Web client"
                writeSimpleResponse(output, 204, "No Content", "text/plain", ByteArray(0), sendBody = false)
                return
            }

            val path = rawTarget.substringBefore('?')
            val rawQuery = rawTarget.substringAfter('?', "")
            val queryParams = parseQueryParams(rawQuery)
            val config = repository.getConfig()
            val sendBody = method != "HEAD"

            isMediaRoute = sendBody && (
                path.startsWith("/stream/") ||
                    path.startsWith("/proxy") ||
                    (isBitTorrentInfoHashRoute(path) && !path.endsWith("/create") && !path.endsWith("/stats.json") && !path.endsWith("/remove") && !path.endsWith("/destroy"))
                )
            if (isMediaRoute) {
                socPerformanceMonitor.setActiveTvStreamCount(activeMediaStreams.incrementAndGet())
            }

            if (isRemoteClient) {
                recordClientRequest(
                    ip = clientIp,
                    userAgent = headers["user-agent"],
                    path = path
                )
                publishLiveCounters(_stats.value.currentThroughputBps)
            }

            when {
                path == "/" || path == "/index.html" -> {
                    val html = buildLanWebPanelHtml(config)
                    responseMime = "text/html; charset=utf-8"
                    val bytes = html.toByteArray(Charsets.UTF_8)
                    bytesWritten = if (sendBody) bytes.size.toLong() else 0L
                    diagnosis = "LAN Web Control Panel served"
                    writeSimpleResponse(output, 200, "OK", responseMime, bytes, sendBody)
                }

                path == "/health" -> {
                    val json = JSONObject().apply {
                        put("status", "ok")
                        put("server", "StreamBridge")
                        put("port", _stats.value.port)
                        put("rangeSupport", true)
                        put("corsEnabled", true)
                    }.toString().toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) json.size.toLong() else 0L
                    diagnosis = "Health check OK"
                    writeSimpleResponse(output, 200, "OK", responseMime, json, sendBody)
                }

                path == "/settings" -> {
                    // Stremio & Nuvio Streaming Server handshake endpoint (GET & POST)
                    val json = buildStremioSettingsJson(config).toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) json.size.toLong() else 0L
                    diagnosis = if (method == "POST") {
                        "Stremio/Nuvio server settings sync accepted"
                    } else {
                        "Stremio/Nuvio server handshake accepted"
                    }
                    writeSimpleResponse(output, 200, "OK", responseMime, json, sendBody)
                }

                path == "/device-info" -> {
                    val hwList = if (config.useSoftwareEncoder) JSONArray() else JSONArray(listOf("mediacodec"))
                    val json = JSONObject().apply {
                        put("availableHardwareAccelerations", hwList)
                    }.toString().toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) json.size.toLong() else 0L
                    diagnosis = "Stremio device hardware capabilities served"
                    writeSimpleResponse(output, 200, "OK", responseMime, json, sendBody)
                }

                path == "/capabilities" -> {
                    val json = JSONObject().apply {
                        put("streaming", true)
                        put("proxy", true)
                        put("hls", true)
                        put("transcode", true)
                        put("torrent", config.p2pEnabled)
                        put("p2p", config.p2pEnabled)
                    }.toString().toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) json.size.toLong() else 0L
                    diagnosis = if (config.p2pEnabled) {
                        "Server capabilities served (P2P BitTorrent + HTTP/Debrid/HLS bridge)"
                    } else {
                        "Server capabilities served (HTTP/Debrid/HLS bridge)"
                    }
                    writeSimpleResponse(output, 200, "OK", responseMime, json, sendBody)
                }

                path == "/stats.json" -> {
                    val s = _stats.value
                    val json = JSONObject().apply {
                        put("online", s.isRunning)
                        put("activeConnections", s.activeConnections)
                        put("totalRequests", s.totalRequestsServed)
                        put("totalBytesServed", s.totalBytesServed)
                        put("cacheHitPercent", s.cacheHitRatioPercent)
                        put("diskCacheBytes", diskRangeCache.getDiskCacheSizeBytes())
                        put("transcodedBytes", diskRangeCache.getTranscodedSizeBytes())
                        put("p2pCacheBytes", torrentEngine.getP2pCacheSizeBytes())
                        put("activeP2pSwarms", torrentEngine.activeSwarmCount)
                        put("p2pRunning", torrentEngine.engineStatus.value.isRunning)
                    }.toString().toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) json.size.toLong() else 0L
                    diagnosis = "Server telemetry snapshot served"
                    writeSimpleResponse(output, 200, "OK", responseMime, json, sendBody)
                }

                path == "/manifest.json" -> {
                    val manifest = buildStremioAddonManifest().toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) manifest.size.toLong() else 0L
                    diagnosis = "Stremio/Nuvio Addon manifest delivered"
                    writeSimpleResponse(output, 200, "OK", responseMime, manifest, sendBody)
                }

                path == "/catalog/movie/streambridge_library.json" -> {
                    val catalog = buildStremioCatalogJson().toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) catalog.size.toLong() else 0L
                    diagnosis = "Stremio/Nuvio catalog synced"
                    writeSimpleResponse(output, 200, "OK", responseMime, catalog, sendBody)
                }

                path.startsWith("/meta/movie/") && path.endsWith(".json") -> {
                    val rawId = path.removePrefix("/meta/movie/").removeSuffix(".json")
                    val mediaId = rawId.removePrefix("sb_")
                    val metaJson = buildStremioMetaJson(mediaId).toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) metaJson.size.toLong() else 0L
                    diagnosis = "Served item metadata for Stremio/Nuvio addon"
                    writeSimpleResponse(output, 200, "OK", responseMime, metaJson, sendBody)
                }

                path.startsWith("/stream/movie/") && path.endsWith(".json") -> {
                    val rawId = path.removePrefix("/stream/movie/").removeSuffix(".json")
                    val mediaId = rawId.removePrefix("sb_")
                    val streamJson = buildStremioStreamJson(mediaId).toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) streamJson.size.toLong() else 0L
                    diagnosis = "Resolved TV-safe stream URLs for Stremio/Nuvio"
                    writeSimpleResponse(output, 200, "OK", responseMime, streamJson, sendBody)
                }

                path == "/selftest.bin" -> {
                    val payload = ByteArray(65_536) { (it % 251).toByte() }
                    responseMime = "video/mp4"
                    val res = serveByteArrayWithRange(output, payload, responseMime, rangeHeader, sendBody)
                    statusCode = res.statusCode
                    bytesWritten = res.bytesSent
                    diagnosis = res.diagnosis
                    isError = statusCode >= 400
                }

                path == "/selftest.m3u8" -> {
                    val playlist = buildSelfTestHlsPlaylist(config)
                    val bytes = playlist.toByteArray(Charsets.UTF_8)
                    responseMime = "application/vnd.apple.mpegurl"
                    bytesWritten = if (sendBody) bytes.size.toLong() else 0L
                    diagnosis = if (config.legacyHlsStrictMp4) {
                        "Self-test Legacy HLS v3 manifest served (Tizen 2.4 safe)"
                    } else {
                        "Self-test HLS v4 manifest served"
                    }
                    writeSimpleResponse(output, 200, "OK", responseMime, bytes, sendBody)
                }

                path.startsWith("/hls/") && path.endsWith(".m3u8") -> {
                    val mediaId = path.removePrefix("/hls/").substringBefore('/')
                    val media = repository.getMediaById(mediaId)
                    if (media == null) {
                        statusCode = 404
                        isError = true
                        diagnosis = "HLS playlist requested for unknown media ID"
                        writeSimpleResponse(output, 404, "Not Found", "text/plain", "Media not found".toByteArray(), sendBody)
                    } else {
                        val playlist = buildHlsPlaylist(media, config)
                        val bytes = playlist.toByteArray(Charsets.UTF_8)
                        responseMime = "application/vnd.apple.mpegurl"
                        bytesWritten = if (sendBody) bytes.size.toLong() else 0L
                        diagnosis = if (config.legacyHlsStrictMp4) {
                            "Legacy HLS v3 .m3u8 manifest served (Tizen 2.4 AVPlay safe)"
                        } else {
                            "HLS v4 .m3u8 manifest served for Apple TV / Nuvio / WebOS"
                        }
                        writeSimpleResponse(output, 200, "OK", responseMime, bytes, sendBody)
                    }
                }

                path.startsWith("/stream/") -> {
                    val mediaId = path.removePrefix("/stream/").substringBefore('.').substringBefore('/')
                    val media = repository.getMediaById(mediaId)
                    if (media == null) {
                        statusCode = 404
                        isError = true
                        diagnosis = "Stream ID not found in bridge library"
                        writeSimpleResponse(output, 404, "Not Found", "text/plain", "Stream not found".toByteArray(), sendBody)
                    } else {
                        val res = serveBridgedMedia(output, media, rangeHeader, sendBody, config)
                        statusCode = res.statusCode
                        responseMime = res.mimeType
                        bytesWritten = res.bytesSent
                        diagnosis = res.diagnosis
                        isError = statusCode >= 400
                    }
                }

                path == "/proxy" -> {
                    val targetUrl = queryParams["url"]
                    if (targetUrl.isNullOrBlank() || (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://"))) {
                        statusCode = 400
                        isError = true
                        diagnosis = "Missing or invalid ?url= parameter on /proxy"
                        writeSimpleResponse(output, 400, "Bad Request", "text/plain", "Invalid url parameter".toByteArray(), sendBody)
                    } else {
                        val res = serveRemoteCachedUrl(output, targetUrl, rangeHeader, sendBody, config)
                        statusCode = res.statusCode
                        responseMime = res.mimeType
                        bytesWritten = res.bytesSent
                        diagnosis = res.diagnosis
                        isError = statusCode >= 400
                    }
                }

                path.startsWith("/proxy/") -> {
                    // Stremio native HTTP proxy format: /proxy/d=<encodedOrigin>[&h=<Header:Value>...]/<restPath>?<query>
                    val parsedProxy = parseStremioProxyPath(path, rawQuery)
                    if (parsedProxy == null) {
                        statusCode = 400
                        isError = true
                        diagnosis = "Malformed Stremio /proxy/d=... stream request"
                        writeSimpleResponse(output, 400, "Bad Request", "text/plain", "Invalid Stremio proxy path".toByteArray(), sendBody)
                    } else {
                        val res = serveRemoteCachedUrl(
                            output = output,
                            targetUrl = parsedProxy.targetUrl,
                            rangeHeader = rangeHeader,
                            sendBody = sendBody,
                            config = config,
                            extraHeaders = parsedProxy.extraHeaders
                        )
                        statusCode = res.statusCode
                        responseMime = res.mimeType
                        bytesWritten = res.bytesSent
                        diagnosis = "Stremio Proxy · ${res.diagnosis}"
                        isError = statusCode >= 400
                    }
                }

                path == "/hlsv2/probe" -> {
                    val mediaUrl = queryParams["mediaURL"] ?: queryParams["url"]
                    if (mediaUrl.isNullOrBlank()) {
                        statusCode = 400
                        isError = true
                        diagnosis = "Missing mediaURL on /hlsv2/probe"
                        writeSimpleResponse(output, 400, "Bad Request", "application/json", """{"error":"missing mediaURL"}""".toByteArray(), sendBody)
                    } else {
                        val probeJson = buildStremioHlsProbeJson(mediaUrl, config).toByteArray(Charsets.UTF_8)
                        responseMime = "application/json"
                        bytesWritten = if (sendBody) probeJson.size.toLong() else 0L
                        diagnosis = "Stremio HLSv2 media probe completed"
                        writeSimpleResponse(output, 200, "OK", responseMime, probeJson, sendBody)
                    }
                }

                path.startsWith("/hlsv2/") && path.endsWith("/destroy") -> {
                    val body = """{"ok":true}""".toByteArray(Charsets.UTF_8)
                    responseMime = "application/json"
                    bytesWritten = if (sendBody) body.size.toLong() else 0L
                    diagnosis = "Stremio HLSv2 session closed cleanly"
                    writeSimpleResponse(output, 200, "OK", responseMime, body, sendBody)
                }

                path.startsWith("/hlsv2/") && path.endsWith(".m3u8") -> {
                    val mediaUrl = queryParams["mediaURL"] ?: queryParams["url"]
                    if (mediaUrl.isNullOrBlank()) {
                        statusCode = 400
                        isError = true
                        diagnosis = "Missing mediaURL on Stremio /hlsv2 playlist"
                        writeSimpleResponse(output, 400, "Bad Request", "text/plain", "Missing mediaURL".toByteArray(), sendBody)
                    } else {
                        val playlist = buildRemoteHlsWrapperPlaylist(mediaUrl, config)
                        val bytes = playlist.toByteArray(Charsets.UTF_8)
                        responseMime = "application/vnd.apple.mpegurl"
                        bytesWritten = if (sendBody) bytes.size.toLong() else 0L
                        diagnosis = "Stremio HLSv2 bridge playlist served (local HTTP TLS-bypass)"
                        writeSimpleResponse(output, 200, "OK", responseMime, bytes, sendBody)
                    }
                }

                path == "/subtitles.vtt" -> {
                    val fromUrl = queryParams["from"]
                    if (fromUrl.isNullOrBlank()) {
                        statusCode = 400
                        isError = true
                        diagnosis = "Missing ?from= subtitle URL"
                        writeSimpleResponse(output, 400, "Bad Request", "text/plain", "Missing from parameter".toByteArray(), sendBody)
                    } else {
                        val res = serveSubtitlesAsVtt(output, fromUrl, sendBody, config)
                        statusCode = res.statusCode
                        responseMime = res.mimeType
                        bytesWritten = res.bytesSent
                        diagnosis = res.diagnosis
                        isError = statusCode >= 400
                    }
                }

                isBitTorrentInfoHashRoute(path) -> {
                    val res = torrentHandler.handleInfoHashRoute(
                        method = method,
                        path = path,
                        rawQuery = rawQuery,
                        requestBody = requestBody,
                        rangeHeader = rangeHeader,
                        sendBody = sendBody,
                        config = config,
                        output = output,
                        downstreamLimitMbpsProvider = { downstreamLimitMbps.get() },
                        streamChunkBytesProvider = {
                            (socPerformanceMonitor.telemetry.value.resolvedStreamChunkKb * 1024)
                                .coerceIn(32_768, 262_144)
                        },
                        isServerAlive = { serverSocket != null }
                    )
                    statusCode = res.statusCode
                    responseMime = res.mimeType
                    bytesWritten = res.bytesSent
                    diagnosis = res.diagnosis
                    isError = res.isError
                }

                else -> {
                    statusCode = 404
                    isError = true
                    responseMime = "text/plain"
                    diagnosis = "Unknown route $path"
                    writeSimpleResponse(output, 404, "Not Found", responseMime, "Not found".toByteArray(), sendBody)
                }
            }
        } catch (e: IOException) {
            // Client closed connection mid-stream (normal when TV seeks rapidly!)
            val msg = e.message.orEmpty()
            if (msg.contains("Broken pipe", ignoreCase = true) || msg.contains("Connection reset", ignoreCase = true)) {
                diagnosis = "TV closed socket (normal during rapid scrubbing/seeking)"
            } else {
                statusCode = 502
                isError = true
                diagnosis = "Stream I/O error: ${e.message ?: "Upstream unreachable"}"
                diagnostics?.record(
                    level = DiagnosticLogLevel.WARN,
                    category = DiagnosticLogCategory.SERVER,
                    message = "TV stream I/O error on $method $rawTarget",
                    detail = "client=$clientIp range=$rangeHeader",
                    throwable = e
                )
            }
        } catch (t: Throwable) {
            statusCode = 500
            isError = true
            diagnosis = "Bridge error: ${t.message ?: t.javaClass.simpleName}"
            diagnostics?.record(
                level = DiagnosticLogLevel.ERROR,
                category = DiagnosticLogCategory.SERVER,
                message = "Recovered from fatal handler error on $method $rawTarget",
                detail = "client=$clientIp range=$rangeHeader",
                throwable = t,
                flushImmediately = true
            )
        } finally {
            runCatching { socket.close() }
            if (isMediaRoute) {
                socPerformanceMonitor.setActiveTvStreamCount(
                    activeMediaStreams.decrementAndGet().coerceAtLeast(0)
                )
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val remaining = activeConnections.decrementAndGet().coerceAtLeast(0)
            totalRequests.incrementAndGet()
            totalBytesServed.addAndGet(bytesWritten)
            val bps = if (bytesWritten > 0) (bytesWritten * 1000L) / elapsedMs else 0L
            if (isRemoteClient) {
                recordClientSocketClosed(clientIp, bytesWritten, bps)
            }
            publishLiveCounters(bps)

            val wasMediaStream = rawTarget.startsWith("/stream/") ||
                rawTarget.startsWith("/proxy") ||
                rawTarget.startsWith("/hlsv2/") ||
                isBitTorrentInfoHashRoute(rawTarget.substringBefore('?'))
            // Only schedule idle cleanup after substantial playback bytes (ignore tiny 16-byte range probes)
            if (remaining == 0 && wasMediaStream && bytesWritten > 65_536L) {
                idleCleanupJob?.cancel()
                idleCleanupJob = scope.launch {
                    delay(15_000L)
                    if (activeConnections.get() == 0) {
                        onIdleSessionEnded?.invoke()
                    }
                }
            }

            // Skip cluttering log with favicon requests
            if (!rawTarget.startsWith("/favicon")) {
                scope.launch {
                    repository.recordRequestLog(
                        RequestLogEntity(
                            clientIp = clientIp,
                            method = method,
                            path = rawTarget.take(140),
                            rangeHeader = rangeHeader,
                            statusCode = statusCode,
                            mimeType = responseMime,
                            bytesServed = bytesWritten,
                            latencyMs = elapsedMs,
                            diagnosis = diagnosis,
                            isError = isError
                        )
                    )
                }
            }
        }
    }

    private data class StreamServeResult(
        val statusCode: Int,
        val mimeType: String,
        val bytesSent: Long,
        val diagnosis: String
    )

    private suspend fun serveBridgedMedia(
        output: OutputStream,
        media: BridgedMediaEntity,
        rangeHeader: String?,
        sendBody: Boolean,
        config: CodecFilterConfig
    ): StreamServeResult {
        // 1. Prefer completed transcoded TV-safe MP4 if available!
        val transcodedPath = media.transcodedFilePath
        if (!transcodedPath.isNullOrBlank()) {
            val file = File(transcodedPath)
            if (file.exists() && file.length() > 0) {
                cacheHits.incrementAndGet()
                return serveLocalFileWithRange(
                    output = output,
                    file = file,
                    mimeType = "video/mp4",
                    rangeHeader = rangeHeader,
                    sendBody = sendBody,
                    sourceLabel = if (config.legacyHlsStrictMp4) "Tizen 2.4 Strict MP4" else "Transcoded TV-Safe MP4"
                )
            }
        }

        // 1b. If Dirty Frag is enabled and an active fragmented MP4 exists mid-transcode, serve it progressively!
        if (config.enableDirtyFrag) {
            val dirtyFragFile = diskRangeCache.dirtyFragFileForMedia(media.id)
            if (dirtyFragFile.exists() && dirtyFragFile.length() > 0) {
                cacheHits.incrementAndGet()
                return serveLocalFileWithRange(
                    output = output,
                    file = dirtyFragFile,
                    mimeType = "video/mp4",
                    rangeHeader = rangeHeader,
                    sendBody = sendBody,
                    sourceLabel = "Dirty Frag Progressive fMP4"
                )
            }
        }

        // 2. Serve local SAF / content:// video with proper random-access range support
        if (media.isLocalFile) {
            cacheHits.incrementAndGet()
            val resolvedMime = if (config.legacyHlsStrictMp4) {
                "video/mp4"
            } else {
                CodecInspector.mimeForContainer(media.containerFormat)
            }
            return serveContentUriWithRange(
                output = output,
                uri = media.sourceUri.toUri(),
                mimeType = resolvedMime,
                rangeHeader = rangeHeader,
                sendBody = sendBody
            )
        }

        // 3. Serve remote URL through disk range cache proxy
        return serveRemoteCachedUrl(output, media.sourceUri, rangeHeader, sendBody, config)
    }

    private fun serveLocalFileWithRange(
        output: OutputStream,
        file: File,
        mimeType: String,
        rangeHeader: String?,
        sendBody: Boolean,
        sourceLabel: String
    ): StreamServeResult {
        val total = file.length()
        val parsed = parseByteRange(rangeHeader, total)
        if (parsed == null) {
            writeRangeNotSatisfiable(output, total)
            return StreamServeResult(416, mimeType, 0L, "TV requested invalid byte range ($rangeHeader)")
        }
        val (start, end, isPartial) = parsed
        val length = end - start + 1
        val code = if (isPartial) 206 else 200
        val reason = if (isPartial) "Partial Content" else "OK"

        writeMediaHeaders(output, code, reason, mimeType, length, start, end, total, isPartial)
        if (!sendBody) {
            output.flush()
            return StreamServeResult(code, mimeType, 0L, "HEAD metadata served ($sourceLabel)")
        }

        var sent = 0L
        val rateLimiter = StreamRateLimiter(
            limitMbpsProvider = { downstreamLimitMbps.get() },
            isActiveProvider = { serverSocket != null }
        )
        val activeCapMbps = downstreamLimitMbps.get()
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val chunkBytes = (socPerformanceMonitor.telemetry.value.resolvedStreamChunkKb * 1024)
                .coerceIn(32_768, 262_144)
            val buffer = workloadCoordinator.borrowBuffer(chunkBytes)
            try {
                var remaining = length
                while (remaining > 0) {
                    val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read <= 0) break
                    rateLimiter.acquire(read)
                    output.write(buffer, 0, read)
                    remaining -= read
                    sent += read
                }
            } finally {
                workloadCoordinator.releaseBuffer(buffer)
            }
        }
        output.flush()
        val capSuffix = if (activeCapMbps > 0) " · Cap ${activeCapMbps}M" else ""
        val diag = (if (isPartial) "206 Range OK · $sourceLabel" else "200 Full Stream · $sourceLabel") + capSuffix
        return StreamServeResult(code, mimeType, sent, diag)
    }

    private fun serveContentUriWithRange(
        output: OutputStream,
        uri: Uri,
        mimeType: String,
        rangeHeader: String?,
        sendBody: Boolean
    ): StreamServeResult {
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: run {
                writeSimpleResponse(output, 404, "Not Found", "text/plain", "Local file inaccessible".toByteArray(), sendBody)
                return StreamServeResult(404, "text/plain", 0L, "Local file permission expired or moved")
            }

        afd.use { descriptor ->
            val total = descriptor.length
            if (total <= 0L) {
                writeSimpleResponse(output, 500, "Error", "text/plain", "Unknown file size".toByteArray(), sendBody)
                return StreamServeResult(500, "text/plain", 0L, "Unable to read local file length")
            }
            val parsed = parseByteRange(rangeHeader, total)
            if (parsed == null) {
                writeRangeNotSatisfiable(output, total)
                return StreamServeResult(416, mimeType, 0L, "TV requested out-of-bounds range")
            }
            val (start, end, isPartial) = parsed
            val length = end - start + 1
            val code = if (isPartial) 206 else 200
            val reason = if (isPartial) "Partial Content" else "OK"

            writeMediaHeaders(output, code, reason, mimeType, length, start, end, total, isPartial)
            if (!sendBody) {
                output.flush()
                return StreamServeResult(code, mimeType, 0L, "HEAD metadata served (Local File)")
            }

            var sent = 0L
            val rateLimiter = StreamRateLimiter(
                limitMbpsProvider = { downstreamLimitMbps.get() },
                isActiveProvider = { serverSocket != null }
            )
            val activeCapMbps = downstreamLimitMbps.get()
            FileInputStream(descriptor.fileDescriptor).use { fis ->
                fis.channel.position(descriptor.startOffset + start)
                val chunkBytes = (socPerformanceMonitor.telemetry.value.resolvedStreamChunkKb * 1024)
                    .coerceIn(32_768, 262_144)
                val buffer = workloadCoordinator.borrowBuffer(chunkBytes)
                try {
                    var remaining = length
                    while (remaining > 0) {
                        val read = fis.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read <= 0) break
                        rateLimiter.acquire(read)
                        output.write(buffer, 0, read)
                        remaining -= read
                        sent += read
                    }
                } finally {
                    workloadCoordinator.releaseBuffer(buffer)
                }
            }
            output.flush()
            val capSuffix = if (activeCapMbps > 0) " · Cap ${activeCapMbps}M" else ""
            val diag = (if (isPartial) "206 Range OK · Local Media" else "200 Stream · Local Media") + capSuffix
            return StreamServeResult(code, mimeType, sent, diag)
        }
    }

    private fun serveRemoteCachedUrl(
        output: OutputStream,
        targetUrl: String,
        rangeHeader: String?,
        sendBody: Boolean,
        config: CodecFilterConfig,
        extraHeaders: Map<String, String> = emptyMap()
    ): StreamServeResult {
        val meta = try {
            diskRangeCache.resolveMetadata(targetUrl, config, extraHeaders)
        } catch (e: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway", "text/plain", "Upstream error: ${e.message}".toByteArray(), sendBody)
            return StreamServeResult(502, "text/plain", 0L, "Upstream fetch failed: ${e.message}")
        }

        // If upstream is an HLS playlist or unknown size, fetch & rewrite absolute HTTPS URLs for Tizen 2.4 TLS bypass
        if (meta.contentLength <= 0L || meta.contentType.contains("mpegurl")) {
            val req = diskRangeCache.buildRequest(meta.resolvedUrl, config, extraHeaders)
                .get()
                .build()
            diskRangeCache.httpClient.newCall(req).execute().use { resp ->
                val rawBytes = resp.body?.bytes() ?: ByteArray(0)
                val bodyBytes = if (meta.contentType.contains("mpegurl")) {
                    val rewritten = rewriteHlsPlaylistUrls(
                        playlistText = String(rawBytes, Charsets.UTF_8),
                        playlistUrl = meta.resolvedUrl
                    )
                    rewritten.toByteArray(Charsets.UTF_8)
                } else {
                    rawBytes
                }
                writeSimpleResponse(output, 200, "OK", meta.contentType, bodyBytes, sendBody)
                return StreamServeResult(
                    200,
                    meta.contentType,
                    if (sendBody) bodyBytes.size.toLong() else 0L,
                    "Proxied live/HLS response with TLS-bypass & CORS fix"
                )
            }
        }

        val total = meta.contentLength
        val parsed = parseByteRange(rangeHeader, total)
        if (parsed == null) {
            writeRangeNotSatisfiable(output, total)
            return StreamServeResult(416, meta.contentType, 0L, "Requested byte range outside media bounds")
        }
        val (start, end, isPartial) = parsed
        val length = end - start + 1
        val code = if (isPartial) 206 else 200
        val reason = if (isPartial) "Partial Content" else "OK"

        writeMediaHeaders(output, code, reason, meta.contentType, length, start, end, total, isPartial)
        if (!sendBody) {
            output.flush()
            return StreamServeResult(code, meta.contentType, 0L, "HEAD resolved upstream (${total / (1024 * 1024)} MB)")
        }

        var cursor = start
        var sent = 0L
        var anyCacheHit = false
        var anyCacheMiss = false
        val blockSize = DiskRangeCache.BLOCK_SIZE_BYTES
        val rateLimiter = StreamRateLimiter(
            limitMbpsProvider = { downstreamLimitMbps.get() },
            isActiveProvider = { serverSocket != null }
        )
        val activeCapMbps = downstreamLimitMbps.get()

        while (cursor <= end) {
            val blockIdx = cursor / blockSize
            val offsetInBlock = (cursor % blockSize).toInt()
            val chunkResult = diskRangeCache.fetchAlignedBlock(meta, blockIdx, config, extraHeaders)
            if (chunkResult.fromCache) {
                cacheHits.incrementAndGet()
                anyCacheHit = true
            } else {
                cacheMisses.incrementAndGet()
                anyCacheMiss = true
            }

            if (chunkResult.bytes.isEmpty() || offsetInBlock >= chunkResult.bytes.size) break
            val bytesLeftInRange = (end - cursor + 1).toInt()
            val bytesAvailableInBlock = chunkResult.bytes.size - offsetInBlock
            val toWrite = minOf(bytesLeftInRange, bytesAvailableInBlock)

            val telemetry = socPerformanceMonitor.telemetry.value
            val writeChunk = (telemetry.resolvedStreamChunkKb * 1024).coerceIn(32_768, 262_144)
            var blockPos = offsetInBlock
            var remainingInBlock = toWrite
            while (remainingInBlock > 0) {
                val slice = minOf(remainingInBlock, writeChunk)
                rateLimiter.acquire(slice)
                output.write(chunkResult.bytes, blockPos, slice)
                blockPos += slice
                remainingInBlock -= slice
                cursor += slice
                sent += slice
            }
            output.flush()

            // Read-ahead prefetch next 2 MB block on lower-priority background lane
            if (telemetry.resolvedReadAheadMb >= 4) {
                val prefetchIdx = blockIdx + 1
                scope.launch(workloadCoordinator.backgroundDispatcher) {
                    diskRangeCache.prefetchNextBlockAsync(meta, prefetchIdx, config, extraHeaders)
                }
            }
        }

        val cacheNote = when {
            anyCacheHit && !anyCacheMiss -> "Disk Cache Hit"
            anyCacheHit && anyCacheMiss -> "Hybrid Cache + Upstream"
            else -> "Cached to Disk"
        }
        val capSuffix = if (activeCapMbps > 0) " · Cap ${activeCapMbps}M" else ""
        return StreamServeResult(
            code,
            meta.contentType,
            sent,
            "$code Range OK · $cacheNote$capSuffix"
        )
    }

    private fun serveByteArrayWithRange(
        output: OutputStream,
        data: ByteArray,
        mimeType: String,
        rangeHeader: String?,
        sendBody: Boolean
    ): StreamServeResult {
        val total = data.size.toLong()
        val parsed = parseByteRange(rangeHeader, total)
            ?: run {
                writeRangeNotSatisfiable(output, total)
                return StreamServeResult(416, mimeType, 0L, "416 Range Not Satisfiable")
            }
        val (start, end, isPartial) = parsed
        val len = (end - start + 1).toInt()
        val code = if (isPartial) 206 else 200
        val reason = if (isPartial) "Partial Content" else "OK"
        writeMediaHeaders(output, code, reason, mimeType, len.toLong(), start, end, total, isPartial)
        if (sendBody) {
            output.write(data, start.toInt(), len)
        }
        output.flush()
        return StreamServeResult(
            code,
            mimeType,
            if (sendBody) len.toLong() else 0L,
            if (isPartial) "Self-test 206 Partial Content OK" else "Self-test 200 OK"
        )
    }

    private data class ByteRange(val start: Long, val end: Long, val isPartial: Boolean)

    private fun parseByteRange(rangeHeader: String?, totalLength: Long): ByteRange? {
        if (totalLength <= 0L) return null
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return ByteRange(0L, totalLength - 1, isPartial = false)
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
            end = totalLength - 1
        } else {
            start = startStr.toLongOrNull() ?: return null
            end = if (endStr.isEmpty()) totalLength - 1 else (endStr.toLongOrNull() ?: return null)
        }
        if (start < 0 || start >= totalLength || end < start) return null
        return ByteRange(start, minOf(end, totalLength - 1), isPartial = true)
    }

    private fun writeMediaHeaders(
        output: OutputStream,
        code: Int,
        reason: String,
        mimeType: String,
        contentLength: Long,
        start: Long,
        end: Long,
        totalLength: Long,
        isPartial: Boolean
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $reason\r\n")
        sb.append("Server: StreamBridge/1.0\r\n")
        sb.append("Content-Type: $mimeType\r\n")
        sb.append("Content-Disposition: inline; filename=\"stream.mp4\"\r\n")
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

    private fun writeSimpleResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        mimeType: String,
        body: ByteArray,
        sendBody: Boolean
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $reason\r\n")
        sb.append("Server: StreamBridge/1.0\r\n")
        sb.append("Content-Type: $mimeType\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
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

    private fun writeRangeNotSatisfiable(output: OutputStream, totalLength: Long) {
        val headers = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
            "Content-Range: bytes */$totalLength\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: 0\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun buildStremioSettingsJson(config: CodecFilterConfig): String {
        val dlLimitBytes = if (config.downstreamLimitMbps > 0) {
            config.downstreamLimitMbps.toLong() * 125_000L
        } else {
            0L
        }
        val values = JSONObject().apply {
            put("serverVersion", "4.20.8")
            put("appPath", "")
            put("cacheRoot", "")
            put("cacheSize", config.maxCacheSizeMb.toLong() * 1024L * 1024L)
            put("btMaxConnections", config.p2pMaxConnections)
            put("btHandshakeTimeout", 20000)
            put("btRequestTimeout", 4000)
            put("btDownloadSpeedSoftLimit", dlLimitBytes)
            put("btDownloadSpeedHardLimit", dlLimitBytes)
            put("btMinPeersForStable", 5)
            put("localAddonEnabled", true)
            put("transcodeConcurrency", 1)
            put("transcodeTrackHeadroom", 1)
            put("transcodeMaxBitRate", config.targetVideoBitrateMbps.toLong() * 1_000_000L)
            put("transcodeProfile", config.tvProfile.id)
            put("transcodeHardwareAccel", !config.useSoftwareEncoder)
            put("socTweakMode", config.socTweakMode.id)
            put("dirtyFragEnabled", config.enableDirtyFrag)
            put("legacyHlsStrictMp4", config.legacyHlsStrictMp4)
            put("autoTranscodeOnProbe", config.autoTranscodeOnProbe)
            put("proxyStreamsEnabled", true)
            put("p2pEnabled", config.p2pEnabled)
            put("remoteHttps", "")
        }
        return JSONObject().apply {
            put("values", values)
            put("baseUrl", _stats.value.baseUrl)
        }.toString()
    }

    private fun buildStremioAddonManifest(): String {
        val catalog = JSONObject().apply {
            put("type", "movie")
            put("id", "streambridge_library")
            put("name", "StreamBridge LAN")
        }
        return JSONObject().apply {
            put("id", "com.aistudio.streambridge.addon")
            put("version", "1.0.0")
            put("name", "StreamBridge TV Bridge")
            put("description", "Local LAN cache & hardware codec transcoder for Nuvio and Stremio TV.")
            put("resources", JSONArray(listOf("catalog", "meta", "stream")))
            put("types", JSONArray(listOf("movie")))
            put("idPrefixes", JSONArray(listOf("sb_")))
            put("catalogs", JSONArray().put(catalog))
        }.toString()
    }

    private suspend fun buildStremioMetaJson(mediaId: String): String {
        if (mediaId.startsWith("p2p_")) {
            val hash = mediaId.removePrefix("p2p_")
            val swarm = torrentEngine.swarms.value.firstOrNull { it.infoHash.equals(hash, ignoreCase = true) }
            val meta = JSONObject().apply {
                put("id", "sb_p2p_$hash")
                put("type", "movie")
                put("name", swarm?.displayName ?: "P2P Torrent ${hash.take(8)}")
                put("description", "Active P2P BitTorrent StreamBridge swarm (${swarm?.connectedPeers ?: 0} peers)")
            }
            return JSONObject().put("meta", meta).toString()
        }
        val item = repository.getMediaById(mediaId)
        val meta = JSONObject().apply {
            put("id", "sb_${item?.id ?: mediaId}")
            put("type", "movie")
            put("name", item?.title ?: "StreamBridge Video")
            put(
                "description",
                item?.let {
                    "${it.containerFormat} · ${CodecInspector.friendlyCodecName(it.videoMime)} / ${CodecInspector.friendlyCodecName(it.audioMime)}"
                } ?: "Local LAN bridged video"
            )
        }
        return JSONObject().put("meta", meta).toString()
    }

    private suspend fun buildStremioCatalogJson(): String {
        val items = repository.getAllMediaSnapshot()
        val metas = JSONArray()
        for (swarm in torrentEngine.swarms.value) {
            metas.put(
                JSONObject().apply {
                    put("id", "sb_p2p_${swarm.infoHash}")
                    put("type", "movie")
                    put("name", "[P2P] ${swarm.displayName}")
                    put("description", "Live BitTorrent Stream · ${swarm.connectedPeers} peers · ${swarm.progressPercent}% buffered")
                }
            )
        }
        for (item in items) {
            val badge = if (!item.transcodedFilePath.isNullOrBlank()) "TV-Safe MP4" else item.containerFormat
            metas.put(
                JSONObject().apply {
                    put("id", "sb_${item.id}")
                    put("type", "movie")
                    put("name", item.title)
                    put("description", "$badge · ${CodecInspector.friendlyCodecName(item.videoMime)} / ${CodecInspector.friendlyCodecName(item.audioMime)}")
                }
            )
        }
        return JSONObject().put("metas", metas).toString()
    }

    private suspend fun buildStremioStreamJson(mediaId: String): String {
        val streams = JSONArray()
        val base = _stats.value.baseUrl
        if (mediaId.startsWith("p2p_")) {
            val hash = mediaId.removePrefix("p2p_")
            val swarm = torrentEngine.swarms.value.firstOrNull { it.infoHash.equals(hash, ignoreCase = true) }
            val fileIdx = swarm?.selectedFileIndex ?: 0
            val title = swarm?.displayName ?: "P2P Torrent ${hash.take(8)}"
            streams.put(
                JSONObject().apply {
                    put("name", "StreamBridge P2P")
                    put("title", "$title\nSequential P2P BitTorrent · HTTP 206 LAN Bridge")
                    put("url", "$base/$hash/$fileIdx")
                }
            )
            return JSONObject().put("streams", streams).toString()
        }
        val item = repository.getMediaById(mediaId)
        if (item != null) {
            val isTranscoded = !item.transcodedFilePath.isNullOrBlank()
            streams.put(
                JSONObject().apply {
                    put("name", if (isTranscoded) "StreamBridge TV-Safe MP4" else "StreamBridge Cached Direct")
                    put("title", "${item.title}\n${if (isTranscoded) "H.264 + AAC · Hardware Transcoded" else "${item.containerFormat} · 206 Byte-Range Cache"}")
                    put("url", "$base/stream/${item.id}.mp4")
                }
            )
            streams.put(
                JSONObject().apply {
                    put("name", "StreamBridge HLS")
                    put("title", "${item.title}\nHLS Wrapper for Nuvio / Apple TV / WebOS")
                    put("url", "$base/hls/${item.id}/playlist.m3u8")
                }
            )
        }
        return JSONObject().put("streams", streams).toString()
    }

    private fun buildHlsPlaylist(media: BridgedMediaEntity, config: CodecFilterConfig): String {
        val base = _stats.value.baseUrl
        val durationSec = if (media.durationMs > 0) (media.durationMs / 1000.0) else 3600.0
        val fileLen = media.transcodedFilePath?.let { File(it).takeIf { f -> f.exists() }?.length() }
            ?: media.contentLengthBytes.takeIf { it > 0 }
        return buildString {
            appendLine("#EXTM3U")
            if (config.legacyHlsStrictMp4) {
                // Legacy HLS v3 for 2016 Samsung Tizen 2.4 AVPlay: no BYTERANGE, no MAP, no EXT-X-MEDIA
                appendLine("#EXT-X-VERSION:3")
                appendLine("#EXT-X-TARGETDURATION:${durationSec.toInt().coerceAtLeast(10)}")
                appendLine("#EXT-X-MEDIA-SEQUENCE:0")
                appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
                appendLine("#EXTINF:${String.format(Locale.US, "%.3f", durationSec)},")
                appendLine("$base/stream/${media.id}.mp4")
                appendLine("#EXT-X-ENDLIST")
            } else {
                appendLine("#EXT-X-VERSION:4")
                appendLine("#EXT-X-TARGETDURATION:${durationSec.toInt().coerceAtLeast(10)}")
                appendLine("#EXT-X-MEDIA-SEQUENCE:0")
                appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
                if (fileLen != null && fileLen > 0) {
                    appendLine("#EXT-X-BYTERANGE:$fileLen@0")
                }
                appendLine("#EXTINF:${String.format(Locale.US, "%.3f", durationSec)},")
                appendLine("$base/stream/${media.id}.mp4")
                appendLine("#EXT-X-ENDLIST")
            }
        }
    }

    private fun buildSelfTestHlsPlaylist(config: CodecFilterConfig): String {
        val base = _stats.value.baseUrl
        return buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:${if (config.legacyHlsStrictMp4) 3 else 4}")
            appendLine("#EXT-X-TARGETDURATION:10")
            appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            if (!config.legacyHlsStrictMp4) {
                appendLine("#EXT-X-BYTERANGE:65536@0")
            }
            appendLine("#EXTINF:10.000,")
            appendLine("$base/selftest.bin")
            appendLine("#EXT-X-ENDLIST")
        }
    }

    private suspend fun buildLanWebPanelHtml(config: CodecFilterConfig): String {
        val base = _stats.value.baseUrl
        val items = repository.getAllMediaSnapshot()
        val rows = if (items.isEmpty()) {
            "<p style='color:#94a3b8'>No bridged streams yet. Add a remote URL or local video inside the StreamBridge Android app.</p>"
        } else {
            items.joinToString("") { item ->
                val streamUrl = "$base/stream/${item.id}.mp4"
                val hlsUrl = "$base/hls/${item.id}/playlist.m3u8"
                val statusBadge = if (!item.transcodedFilePath.isNullOrBlank()) "TRANSCODED TV-SAFE MP4" else item.status
                """
                <div style='background:#131822;border:1px solid #232b3b;border-radius:12px;padding:16px;margin-bottom:12px'>
                  <div style='font-weight:700;font-size:16px;color:#f8fafc'>${escapeHtml(item.title)}</div>
                  <div style='font-size:12px;color:#22d3ee;margin:6px 0;font-family:monospace'>$statusBadge · ${item.containerFormat} · ${CodecInspector.friendlyCodecName(item.videoMime)} / ${CodecInspector.friendlyCodecName(item.audioMime)}</div>
                  <div style='display:flex;gap:10px;flex-wrap:wrap;margin-top:10px'>
                    <a href='$streamUrl' style='background:#00e5ff;color:#0b0e14;padding:8px 14px;border-radius:8px;text-decoration:none;font-weight:700;font-size:13px'>Play MP4 Stream</a>
                    <a href='$hlsUrl' style='background:#1e293b;color:#f8fafc;padding:8px 14px;border-radius:8px;text-decoration:none;font-weight:600;font-size:13px;border:1px solid #334155'>HLS .m3u8</a>
                  </div>
                </div>
                """.trimIndent()
            }
        }
        return """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>StreamBridge LAN Control</title>
            </head>
            <body style="background:#0b0e14;color:#e2e8f0;font-family:system-ui,-apple-system,sans-serif;max-width:760px;margin:0 auto;padding:24px">
              <h1 style="color:#00e5ff;margin-bottom:4px">StreamBridge LAN Media Server</h1>
              <p style="color:#94a3b8;margin-top:0">Active TV Profile: <strong>${escapeHtml(config.tvProfile.title)}</strong> · Stremio/Nuvio Addon: <code>$base/manifest.json</code></p>
              <div style="background:#131822;border:1px solid #232b3b;border-radius:12px;padding:16px;margin:18px 0">
                <div style="font-size:13px;color:#fbbf24;font-weight:600;margin-bottom:8px">Instant Proxy Bridge</div>
                <form method="GET" action="/proxy" style="display:flex;gap:8px;flex-wrap:wrap">
                  <input name="url" placeholder="https://example.com/movie.mkv" style="flex:1;min-width:220px;padding:10px;border-radius:8px;border:1px solid #334155;background:#0b0e14;color:#fff" />
                  <button type="submit" style="background:#f59e0b;color:#0b0e14;border:none;border-radius:8px;padding:10px 16px;font-weight:700;cursor:pointer">Stream via Cache Proxy</button>
                </form>
              </div>
              <h2 style="font-size:18px;margin-top:24px">Bridged Media Library</h2>
              $rows
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("US-ASCII")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.US_ASCII)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrNull() ?: return@mapNotNull null
            val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrNull() ?: ""
            k to v
        }.toMap()
    }

    private fun isLoopbackIp(ip: String): Boolean {
        val clean = ip.trim().lowercase(Locale.US)
        return clean.isEmpty() ||
            clean == "unknown" ||
            clean == "localhost" ||
            clean.startsWith("127.") ||
            clean == "::1" ||
            clean == "0:0:0:0:0:0:0:1"
    }

    private fun inferDeviceLabel(userAgent: String?, existingLabel: String?): String {
        val ua = userAgent.orEmpty()
        val inferred = when {
            ua.contains("Tizen", ignoreCase = true) || ua.contains("SMART-TV", ignoreCase = true) || ua.contains("Samsung", ignoreCase = true) -> "Samsung Tizen TV"
            ua.contains("Web0S", ignoreCase = true) || ua.contains("webOS", ignoreCase = true) || ua.contains("LG", ignoreCase = true) -> "LG webOS TV"
            ua.contains("Stremio", ignoreCase = true) -> "Stremio TV"
            ua.contains("Nuvio", ignoreCase = true) -> "Nuvio Client"
            ua.contains("ExoPlayer", ignoreCase = true) || ua.contains("AndroidTV", ignoreCase = true) || ua.contains("Android TV", ignoreCase = true) -> "Android TV"
            ua.contains("VLC", ignoreCase = true) || ua.contains("LibVLC", ignoreCase = true) -> "VLC Player"
            ua.contains("Kodi", ignoreCase = true) -> "Kodi Media Player"
            ua.contains("AppleTV", ignoreCase = true) || ua.contains("AppleCoreMedia", ignoreCase = true) -> "Apple TV"
            ua.contains("Lavf", ignoreCase = true) || ua.contains("mpv", ignoreCase = true) -> "TV Media Player"
            else -> null
        }
        return inferred ?: existingLabel?.takeIf { it != "Smart TV" } ?: "Smart TV"
    }

    private fun inferActivityLabel(path: String): String {
        return when {
            isBitTorrentInfoHashRoute(path) -> {
                when {
                    path.endsWith("/create") -> "Starting P2P"
                    path.endsWith("/stats.json") -> "P2P Connected"
                    else -> "Streaming P2P"
                }
            }
            path.startsWith("/stream/") || path.startsWith("/proxy") || path.startsWith("/hlsv2/") || path.startsWith("/hls/") -> "Streaming Video"
            path == "/settings" || path == "/device-info" || path == "/capabilities" -> "Stremio Connected"
            path == "/manifest.json" || path.startsWith("/catalog/") || path.startsWith("/meta/") -> "Browsing Addon"
            else -> "Connected"
        }
    }

    private fun inferClientAppTag(userAgent: String?, path: String, existingTag: String?): String {
        val ua = userAgent.orEmpty()
        val detected = when {
            ua.contains("Stremio", ignoreCase = true) -> "Stremio"
            ua.contains("Nuvio", ignoreCase = true) -> "Nuvio"
            path == "/settings" || path == "/device-info" || path == "/capabilities" ||
                isBitTorrentInfoHashRoute(path) -> {
                if (existingTag == "Nuvio") "Nuvio" else "Stremio"
            }
            path == "/manifest.json" || path.startsWith("/catalog/") || path.startsWith("/meta/") -> {
                existingTag?.takeIf { it == "Stremio" || it == "Nuvio" } ?: "Stremio / Nuvio"
            }
            ua.contains("Tizen", ignoreCase = true) || ua.contains("Samsung", ignoreCase = true) -> "Tizen TV"
            ua.contains("Web0S", ignoreCase = true) || ua.contains("webOS", ignoreCase = true) -> "webOS TV"
            ua.contains("AppleTV", ignoreCase = true) || ua.contains("AppleCoreMedia", ignoreCase = true) -> "Apple TV"
            ua.contains("ExoPlayer", ignoreCase = true) || ua.contains("AndroidTV", ignoreCase = true) -> "Android TV"
            ua.contains("VLC", ignoreCase = true) -> "VLC"
            ua.contains("Kodi", ignoreCase = true) -> "Kodi"
            else -> null
        }
        return detected ?: existingTag?.takeIf { it != "TV" } ?: "TV"
    }

    private fun recordClientSocketOpened(ip: String) {
        val now = System.currentTimeMillis()
        connectedClientsMap.compute(ip) { _, prev ->
            if (prev == null) {
                ClientSession(
                    ip = ip,
                    deviceLabel = "Smart TV",
                    clientAppTag = "TV",
                    lastActivity = "Connected",
                    lastSeenMs = now,
                    openSockets = 1
                )
            } else {
                prev.copy(
                    lastSeenMs = now,
                    openSockets = prev.openSockets + 1
                )
            }
        }
    }

    private fun recordClientRequest(ip: String, userAgent: String?, path: String) {
        val now = System.currentTimeMillis()
        connectedClientsMap.compute(ip) { _, prev ->
            val label = inferDeviceLabel(userAgent, prev?.deviceLabel)
            val appTag = inferClientAppTag(userAgent, path, prev?.clientAppTag)
            val activity = inferActivityLabel(path)
            ClientSession(
                ip = ip,
                deviceLabel = label,
                clientAppTag = appTag,
                lastActivity = activity,
                lastSeenMs = now,
                openSockets = (prev?.openSockets ?: 1).coerceAtLeast(1),
                currentThroughputBps = prev?.currentThroughputBps ?: 0L,
                totalBytesSent = prev?.totalBytesSent ?: 0L,
                requestCount = (prev?.requestCount ?: 0L) + 1L
            )
        }
    }

    private fun recordClientSocketClosed(ip: String, bytesSent: Long, measuredBps: Long) {
        val now = System.currentTimeMillis()
        connectedClientsMap.computeIfPresent(ip) { _, prev ->
            val nextSockets = (prev.openSockets - 1).coerceAtLeast(0)
            val nextThroughput = when {
                measuredBps > 0L -> measuredBps
                nextSockets > 0 -> prev.currentThroughputBps
                else -> 0L
            }
            prev.copy(
                lastSeenMs = now,
                openSockets = nextSockets,
                currentThroughputBps = nextThroughput,
                totalBytesSent = prev.totalBytesSent + bytesSent.coerceAtLeast(0L)
            )
        }
    }

    private fun pruneExpiredClientsAndPublish() {
        val now = System.currentTimeMillis()
        var removedAny = false
        val iterator = connectedClientsMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.openSockets <= 0 && (now - entry.lastSeenMs) > CLIENT_SESSION_TTL_MS) {
                iterator.remove()
                removedAny = true
            }
        }
        val activeSnapshot = snapshotActiveRemoteClients(now)
        if (removedAny || activeSnapshot.size != _stats.value.connectedClients.size) {
            publishLiveCounters(if (activeConnections.get() > 0) _stats.value.currentThroughputBps else 0L)
        }
    }

    private fun snapshotActiveRemoteClients(now: Long): List<ConnectedTvClient> {
        return connectedClientsMap.values
            .filter { it.openSockets > 0 || (now - it.lastSeenMs) <= CLIENT_SESSION_TTL_MS }
            .sortedByDescending { it.lastSeenMs }
            .map {
                val isRecentBurst = (now - it.lastSeenMs) <= 8_000L
                ConnectedTvClient(
                    ip = it.ip,
                    deviceLabel = it.deviceLabel,
                    clientAppTag = it.clientAppTag,
                    lastActivity = it.lastActivity,
                    lastSeenMs = it.lastSeenMs,
                    isStreamingNow = it.openSockets > 0,
                    currentThroughputBps = if (it.openSockets > 0 || isRecentBurst) it.currentThroughputBps else 0L,
                    totalBytesSent = it.totalBytesSent,
                    requestCount = it.requestCount
                )
            }
    }

    private fun publishLiveCounters(latestBps: Long) {
        val activeClients = snapshotActiveRemoteClients(System.currentTimeMillis())
        _stats.update {
            it.copy(
                activeConnections = activeClients.size,
                connectedClients = activeClients,
                totalRequestsServed = totalRequests.get(),
                totalBytesServed = totalBytesServed.get(),
                cacheHits = cacheHits.get(),
                cacheMisses = cacheMisses.get(),
                currentThroughputBps = latestBps,
                diskCacheBytes = diskRangeCache.getDiskCacheSizeBytes(),
                transcodedBytes = diskRangeCache.getTranscodedSizeBytes(),
                p2pCacheBytes = torrentEngine.getP2pCacheSizeBytes(),
                activeP2pSwarms = torrentEngine.activeSwarmCount
            )
        }
    }

    private data class StremioProxyTarget(
        val targetUrl: String,
        val extraHeaders: Map<String, String>
    )

    /**
     * Parses Stremio's native proxy route:
     * `/proxy/d=<encodedOrigin>[&h=<encodedHeaderName:Value>...]/<restPath>[?<rawQuery>]`
     */
    private fun parseStremioProxyPath(path: String, rawQuery: String): StremioProxyTarget? {
        val afterProxy = path.removePrefix("/proxy/")
        val slashIdx = afterProxy.indexOf('/')
        val controlSegment = if (slashIdx >= 0) afterProxy.substring(0, slashIdx) else afterProxy
        val restPath = if (slashIdx >= 0) afterProxy.substring(slashIdx) else "/"

        var origin: String? = null
        val extraHeaders = mutableMapOf<String, String>()
        for (part in controlSegment.split('&')) {
            val eqIdx = part.indexOf('=')
            if (eqIdx <= 0) continue
            val key = part.substring(0, eqIdx)
            val value = runCatching { URLDecoder.decode(part.substring(eqIdx + 1), "UTF-8") }.getOrNull() ?: continue
            when (key) {
                "d" -> origin = value
                "h" -> {
                    val colon = value.indexOf(':')
                    if (colon > 0) {
                        val hName = value.substring(0, colon).trim()
                        val hVal = value.substring(colon + 1).trim()
                        if (hName.isNotBlank() && hVal.isNotBlank()) {
                            extraHeaders[hName] = hVal
                        }
                    }
                }
            }
        }
        val resolvedOrigin = origin?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } ?: return null
        val fullUrl = buildString {
            append(resolvedOrigin.trimEnd('/'))
            if (!restPath.startsWith('/')) append('/')
            append(restPath)
            if (rawQuery.isNotBlank()) {
                append('?')
                append(rawQuery)
            }
        }
        return StremioProxyTarget(fullUrl, extraHeaders)
    }

    private fun isBitTorrentInfoHashRoute(path: String): Boolean {
        val firstSegment = path.removePrefix("/").substringBefore('/')
        if (firstSegment.length != 40) return false
        return firstSegment.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    private suspend fun buildStremioHlsProbeJson(mediaUrl: String, config: CodecFilterConfig): String {
        val probe = runCatching {
            codecInspector.probeMedia(
                sourceUri = mediaUrl,
                isLocalFile = false,
                config = config,
                customTitle = null
            )
        }.getOrNull()

        val durationSec = if (probe != null && probe.durationMs > 0L) probe.durationMs / 1000.0 else 3600.0
        val streams = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("id", 0)
                    put("track", "video")
                    put("codec", probe?.videoMime?.substringAfter('/') ?: "h264")
                    put("width", probe?.width?.takeIf { it > 0 } ?: 1920)
                    put("height", probe?.height?.takeIf { it > 0 } ?: 1080)
                }
            )
            put(
                JSONObject().apply {
                    put("id", 1)
                    put("track", "audio")
                    put("codec", probe?.audioMime?.substringAfter('/') ?: "aac")
                    put("channels", 2)
                }
            )
        }
        return JSONObject().apply {
            put(
                "format",
                JSONObject().apply {
                    put("name", probe?.containerFormat?.lowercase(Locale.US) ?: "mp4")
                    put("duration", durationSec)
                }
            )
            put("streams", streams)
        }.toString()
    }

    private fun buildRemoteHlsWrapperPlaylist(mediaUrl: String, config: CodecFilterConfig): String {
        val base = _stats.value.baseUrl
        val lower = mediaUrl.substringBefore('?').lowercase(Locale.US)
        if (lower.endsWith(".m3u8")) {
            val fetched = runCatching {
                val req = diskRangeCache.buildRequest(mediaUrl, config).get().build()
                diskRangeCache.httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()
            if (!fetched.isNullOrBlank() && fetched.contains("#EXTM3U")) {
                return rewriteHlsPlaylistUrls(fetched, mediaUrl)
            }
        }
        val streamTarget = if (mediaUrl.startsWith(base, ignoreCase = true)) {
            mediaUrl
        } else {
            buildProxyUrl(base, mediaUrl)
        }
        return buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:${if (config.legacyHlsStrictMp4) 3 else 4}")
            appendLine("#EXT-X-TARGETDURATION:3600")
            appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            appendLine("#EXTINF:3600.000,")
            appendLine(streamTarget)
            appendLine("#EXT-X-ENDLIST")
        }
    }

    /**
     * Rewrites absolute and relative media URLs inside upstream HLS playlists so
     * legacy TVs (Tizen 2.4) fetch every segment over local plain HTTP rather than HTTPS.
     */
    private fun rewriteHlsPlaylistUrls(playlistText: String, playlistUrl: String): String {
        val base = _stats.value.baseUrl
        val originPrefix = runCatching {
            val uri = java.net.URI(playlistUrl)
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            "${uri.scheme}://${uri.host}$portPart"
        }.getOrDefault("")
        val dirPrefix = playlistUrl.substringBefore('?').substringBeforeLast('/') + "/"

        fun resolveUrl(raw: String): String {
            val trimmed = raw.trim()
            return when {
                trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("//") -> "https:$trimmed"
                trimmed.startsWith("/") && originPrefix.isNotEmpty() -> "$originPrefix$trimmed"
                else -> "$dirPrefix$trimmed"
            }
        }

        val uriAttrRegex = Regex("""URI="([^"]+)"""")
        return playlistText.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        uriAttrRegex.replace(line) { match ->
                            val resolved = resolveUrl(match.groupValues[1])
                            """URI="${buildProxyUrl(base, resolved)}""""
                        }
                    } else {
                        line
                    }
                }
                else -> buildProxyUrl(base, resolveUrl(trimmed))
            }
        }
    }

    private fun serveSubtitlesAsVtt(
        output: OutputStream,
        fromUrl: String,
        sendBody: Boolean,
        config: CodecFilterConfig
    ): StreamServeResult {
        return try {
            val req = diskRangeCache.buildRequest(fromUrl, config).get().build()
            diskRangeCache.httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    writeSimpleResponse(output, 502, "Bad Gateway", "text/plain", "Subtitle upstream HTTP ${resp.code}".toByteArray(), sendBody)
                    return StreamServeResult(502, "text/plain", 0L, "Subtitle fetch failed (${resp.code})")
                }
                val rawText = resp.body?.string().orEmpty().removePrefix("\uFEFF")
                val vttText = if (rawText.trimStart().startsWith("WEBVTT")) {
                    rawText
                } else {
                    val converted = rawText
                        .replace("\r\n", "\n")
                        .replace(Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})"""), "$1.$2")
                    "WEBVTT\n\n$converted"
                }
                val bytes = vttText.toByteArray(Charsets.UTF_8)
                writeSimpleResponse(output, 200, "OK", "text/vtt; charset=utf-8", bytes, sendBody)
                StreamServeResult(200, "text/vtt; charset=utf-8", if (sendBody) bytes.size.toLong() else 0L, "Subtitles bridged as WebVTT")
            }
        } catch (e: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway", "text/plain", "Subtitle error: ${e.message}".toByteArray(), sendBody)
            StreamServeResult(502, "text/plain", 0L, "Subtitle proxy failed: ${e.message}")
        }
    }

    companion object {
        private const val CLIENT_SESSION_TTL_MS = 120_000L

        fun buildProxyUrl(baseUrl: String, remoteUrl: String): String {
            val encoded = URLEncoder.encode(remoteUrl, "UTF-8")
            return "$baseUrl/proxy?url=$encoded"
        }
    }
}
