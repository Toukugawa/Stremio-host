package com.example.server

import com.example.data.model.SelfTestCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class ServerSelfTester {

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun runFullSuite(
        isServerRunning: Boolean,
        lanIp: String,
        port: Int,
        legacyHlsStrictMp4: Boolean = true
    ): List<SelfTestCheck> =
        withContext(Dispatchers.IO) {
            val checks = mutableListOf<SelfTestCheck>()

            // 1. LAN IP Check
            val hasLanIp = lanIp != "127.0.0.1" && !lanIp.startsWith("169.254.")
            checks.add(
                SelfTestCheck(
                    id = "lan_ip",
                    title = "Wi-Fi / LAN Reachability (Plain HTTP TLS-Bypass)",
                    passed = hasLanIp,
                    detail = if (hasLanIp) "Bound on LAN IP http://$lanIp:$port (bypasses Tizen 2.4 expired TLS certs)" else "Only loopback (127.0.0.1) detected",
                    fixHint = if (hasLanIp) null else "Connect this device and your TV to the exact same Wi-Fi router (disable AP isolation)."
                )
            )

            if (!isServerRunning) {
                checks.add(
                    SelfTestCheck(
                        id = "server_running",
                        title = "HTTP Media Server Socket",
                        passed = false,
                        detail = "Bridge server is currently stopped.",
                        fixHint = "Tap 'Start Bridge Server' on the Server tab first, then re-run diagnostics."
                    )
                )
                return@withContext checks
            }

            val base = "http://127.0.0.1:$port"

            // 2. CORS OPTIONS preflight check
            checks.add(
                runCatching {
                    val req = Request.Builder().url("$base/selftest.bin").method("OPTIONS", null).build()
                    client.newCall(req).execute().use { resp ->
                        val cors = resp.header("Access-Control-Allow-Origin")
                        val expose = resp.header("Access-Control-Expose-Headers").orEmpty()
                        val ok = (resp.code == 204 || resp.code == 200) && cors == "*" && expose.contains("Content-Range")
                        SelfTestCheck(
                            id = "cors_preflight",
                            title = "CORS Preflight (Tizen 2.4 / WebOS / Web)",
                            passed = ok,
                            detail = if (ok) "HTTP ${resp.code} · Allow-Origin: * · Exposes Content-Range" else "Missing CORS headers (${resp.code})",
                            fixHint = if (ok) null else "Restart the server to rebind CORS handlers."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("cors_preflight", "CORS Preflight", false, it.message ?: "Request failed")
                }
            )

            // 3. Tizen 2.4 Strict MP4 HEAD & Inline Disposition Check
            checks.add(
                runCatching {
                    val req = Request.Builder().url("$base/selftest.bin").head().build()
                    client.newCall(req).execute().use { resp ->
                        val acceptRanges = resp.header("Accept-Ranges")
                        val mime = resp.header("Content-Type").orEmpty()
                        val disposition = resp.header("Content-Disposition").orEmpty()
                        val cacheCtrl = resp.header("Cache-Control").orEmpty()
                        val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                        val ok = resp.code == 200 &&
                            acceptRanges == "bytes" &&
                            mime == "video/mp4" &&
                            disposition.startsWith("inline") &&
                            cacheCtrl.contains("no-transform") &&
                            len == 65_536L
                        SelfTestCheck(
                            id = "tizen_strict_mp4",
                            title = "Tizen 2.4 Strict MP4 Headers & MIME",
                            passed = ok,
                            detail = "HTTP ${resp.code} · $mime · inline · Accept-Ranges: $acceptRanges · $len bytes",
                            fixHint = if (ok) null else "Enable Strict Tizen 2.4 / Legacy HLS v3 mode on the Transcode tab."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("tizen_strict_mp4", "Tizen 2.4 Strict MP4 Headers", false, it.message ?: "HEAD failed")
                }
            )

            // 4. RFC 7233 Byte-Range 206 Partial Content Check
            checks.add(
                runCatching {
                    val req = Request.Builder()
                        .url("$base/selftest.bin")
                        .header("Range", "bytes=0-1023")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val contentRange = resp.header("Content-Range").orEmpty()
                        val bodyLen = resp.body?.bytes()?.size ?: 0
                        val ok = resp.code == 206 && contentRange == "bytes 0-1023/65536" && bodyLen == 1024
                        SelfTestCheck(
                            id = "range_206",
                            title = "HTTP 206 Partial Content Seeking",
                            passed = ok,
                            detail = "HTTP ${resp.code} · $contentRange · Received $bodyLen/1024 bytes",
                            fixHint = if (ok) null else "Broken 206 responses cause Samsung AVPlay to abort playback immediately."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("range_206", "HTTP 206 Partial Content", false, it.message ?: "Range test failed")
                }
            )

            // 5. Legacy HLS v3 Manifest Compliance (Tizen 2.4 AVPlay)
            checks.add(
                runCatching {
                    val req = Request.Builder().url("$base/selftest.m3u8").get().build()
                    client.newCall(req).execute().use { resp ->
                        val mime = resp.header("Content-Type").orEmpty()
                        val body = resp.body?.string().orEmpty()
                        val isM3u8 = body.contains("#EXTM3U") && mime.contains("mpegurl")
                        val isLegacyV3 = body.contains("#EXT-X-VERSION:3") &&
                            !body.contains("#EXT-X-BYTERANGE") &&
                            !body.contains("#EXT-X-MAP") &&
                            !body.contains("#EXT-X-MEDIA")
                        val ok = resp.code == 200 && isM3u8 && (!legacyHlsStrictMp4 || isLegacyV3)
                        val detail = if (isLegacyV3) {
                            "HLS v3 clean VOD manifest · No BYTERANGE/MAP/EXT-X-MEDIA tags"
                        } else {
                            "HLS v4 manifest active (switch on Legacy HLS v3 for 2016 Tizen 2.4)"
                        }
                        SelfTestCheck(
                            id = "tizen_legacy_hls",
                            title = "Tizen 2.4 Legacy HLS v3 Manifest",
                            passed = ok,
                            detail = detail,
                            fixHint = if (ok) null else "Enable 'Strict Tizen 2.4 Mode (Legacy HLS v3)' under Transcode rules."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("tizen_legacy_hls", "Tizen 2.4 Legacy HLS v3", false, it.message ?: "HLS check failed")
                }
            )

            // 6. Stremio / Nuvio Server Settings Handshake
            checks.add(
                runCatching {
                    val req = Request.Builder().url("$base/settings").get().build()
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        val ok = resp.code == 200 && body.contains("serverVersion") && body.contains("transcodeProfile")
                        SelfTestCheck(
                            id = "stremio_handshake",
                            title = "Stremio / Nuvio Server Handshake",
                            passed = ok,
                            detail = if (ok) "GET /settings returned valid streaming server descriptor" else "Unexpected response (${resp.code})",
                            fixHint = if (ok) null else "Ensure port $port is not blocked by another app."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("stremio_handshake", "Stremio / Nuvio Handshake", false, it.message ?: "Failed")
                }
            )

            // 7. Built-in Stremio / Nuvio Addon Manifest
            checks.add(
                runCatching {
                    val req = Request.Builder().url("$base/manifest.json").get().build()
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        val ok = resp.code == 200 && body.contains("streambridge_library")
                        SelfTestCheck(
                            id = "addon_manifest",
                            title = "Built-in Stremio / Nuvio Addon",
                            passed = ok,
                            detail = if (ok) "Addon manifest ready at http://$lanIp:$port/manifest.json" else "Manifest invalid (${resp.code})"
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("addon_manifest", "Built-in Addon", false, it.message ?: "Failed")
                }
            )

            // 8. Stremio Native Proxy (/proxy/d=...) & Device Hardware Info
            checks.add(
                runCatching {
                    val devReq = Request.Builder().url("$base/device-info").get().build()
                    val deviceInfoOk = client.newCall(devReq).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        resp.code == 200 && body.contains("availableHardwareAccelerations")
                    }
                    val encodedOrigin = java.net.URLEncoder.encode("http://127.0.0.1:$port", "UTF-8")
                    val proxyReq = Request.Builder()
                        .url("$base/proxy/d=$encodedOrigin/selftest.bin")
                        .header("Range", "bytes=0-15")
                        .get()
                        .build()
                    client.newCall(proxyReq).execute().use { resp ->
                        val bodyLen = resp.body?.bytes()?.size ?: 0
                        val proxyOk = resp.code == 206 && bodyLen == 16
                        val ok = deviceInfoOk && proxyOk
                        SelfTestCheck(
                            id = "stremio_native_proxy",
                            title = "Stremio Native Proxy & Device Info",
                            passed = ok,
                            detail = if (ok) {
                                "GET /proxy/d=… -> HTTP ${resp.code} ($bodyLen/16 B) · /device-info OK"
                            } else {
                                "device-info=$deviceInfoOk · proxy HTTP ${resp.code} ($bodyLen bytes)"
                            },
                            fixHint = if (ok) null else "Restart the server to enable Stremio TV Debrid/HTTP proxy routing."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("stremio_native_proxy", "Stremio Native Proxy", false, it.message ?: "Proxy test failed")
                }
            )

            // 9. Built-in P2P BitTorrent Streaming Engine Check
            checks.add(
                runCatching {
                    val capReq = Request.Builder().url("$base/capabilities").get().build()
                    val capOk = client.newCall(capReq).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        resp.code == 200 && body.contains("\"torrent\":true") && body.contains("\"p2p\":true")
                    }
                    val probeHash = "0000000000000000000000000000000000000000"
                    val statsReq = Request.Builder().url("$base/$probeHash/stats.json").get().build()
                    client.newCall(statsReq).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        val routeOk = resp.code == 200 && body.contains("downloadSpeed") && body.contains("streamProgress")
                        val ok = capOk && routeOk
                        SelfTestCheck(
                            id = "p2p_torrent_engine",
                            title = "Built-in P2P BitTorrent Streaming",
                            passed = ok,
                            detail = if (ok) {
                                "GET /capabilities (p2p=true) · /<infoHash>/stats.json OK"
                            } else {
                                "capabilities=$capOk · stats route HTTP ${resp.code}"
                            },
                            fixHint = if (ok) null else "Enable 'Built-in P2P Torrent Client' in Settings -> P2P BitTorrent Streaming Engine."
                        )
                    }
                }.getOrElse {
                    SelfTestCheck("p2p_torrent_engine", "Built-in P2P Torrent Engine", false, it.message ?: "P2P test failed")
                }
            )

            checks
        }
}
