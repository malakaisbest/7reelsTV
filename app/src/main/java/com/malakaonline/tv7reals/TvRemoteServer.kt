package com.malakaonline.tv7reals

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

interface TvRemoteListener {
    fun onRemoteOpenMovie(movie: MovieItem, autoPlay: Boolean)
    fun onRemoteControlAction(action: String)
    fun onRemoteStatusRequest(): JSONObject
    fun onRemoteClientPaired(clientName: String, clientId: String)
}

class TvRemoteServer(
    private val context: Context,
    private val listener: TvRemoteListener
) {
    companion object {
        private const val TAG = "7ReelsRemoteServer"
        const val SERVICE_TYPE = "_7reels._tcp."
        const val DEFAULT_PORT = 8765

        fun getLocalIpAddress(): String? {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                var fallbackIp: String? = null
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val addrs = intf.inetAddresses
                    for (addr in addrs) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            val ip = addr.hostAddress ?: continue
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                                return ip
                            }
                            if (fallbackIp == null) fallbackIp = ip
                        }
                    }
                }
                return fallbackIp
            } catch (e: Exception) {
                e.printStackTrace()
                return null
            }
        }
    }

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    @Volatile
    private var isRunning = false
    var activePort: Int = DEFAULT_PORT
        private set

    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    // Exclusive single-client session lock (auto-expires after 15s of inactivity)
    private val lockSync = Any()
    private var lockedClientId: String? = null
    private var lockedClientName: String? = null
    private var lastLockHeartbeatMs: Long = 0L
    private val lockTimeoutMs: Long = 15000L

    private val tvId: String = AppPreferences.getOrCreateTvId(context)
    private val tokenRotationMs: Long = 60_000L
    private val tokenGraceMs: Long = 5_000L
    @Volatile
    private var previousPairingToken: String = ""
    @Volatile
    private var tokenGeneratedAtMs: Long = System.currentTimeMillis()
    @Volatile
    var pairingCode: String = generatePairingCode()
        private set

    private fun generatePairingCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..10).map { chars.random() }.joinToString("")
    }

    fun getSecondsUntilQrRefresh(): Int {
        synchronized(lockSync) {
            rotateTokenIfExpiredLocked()
            val elapsed = System.currentTimeMillis() - tokenGeneratedAtMs
            return ((tokenRotationMs - elapsed) / 1000L).toInt().coerceIn(0, 60)
        }
    }

    private fun rotateTokenIfExpiredLocked() {
        val now = System.currentTimeMillis()
        if (now - tokenGeneratedAtMs >= tokenRotationMs) {
            previousPairingToken = pairingCode
            pairingCode = generatePairingCode()
            tokenGeneratedAtMs = now
        }
    }

    private fun isValidPairingToken(code: String): Boolean {
        if (code.isEmpty()) return false
        synchronized(lockSync) {
            rotateTokenIfExpiredLocked()
            if (code == pairingCode) return true
            val sinceRotation = System.currentTimeMillis() - tokenGeneratedAtMs
            if (previousPairingToken.isNotEmpty() && code == previousPairingToken && sinceRotation <= tokenGraceMs) {
                return true
            }
            return false
        }
    }

    fun getQrRemoteUrl(): String? {
        val base = getRemoteUrl() ?: return null
        val token = synchronized(lockSync) {
            rotateTokenIfExpiredLocked()
            pairingCode
        }
        return "$base/?pair=$token"
    }

    fun forgetAllPairedDevices() {
        AppPreferences.clearAllPairedClients(context)
        clearAllLocks()
        synchronized(lockSync) {
            previousPairingToken = ""
            pairingCode = generatePairingCode()
            tokenGeneratedAtMs = System.currentTimeMillis()
        }
    }

    private fun expireStaleLockLocked() {
        if (lockedClientId != null && (System.currentTimeMillis() - lastLockHeartbeatMs) > lockTimeoutMs) {
            Log.d(TAG, "Session lock expired for $lockedClientName")
            lockedClientId = null
            lockedClientName = null
        }
    }

    private fun tryAcquireOrValidateLock(clientId: String, clientName: String? = null): Pair<Boolean, String?> {
        synchronized(lockSync) {
            expireStaleLockLocked()
            if (clientId.isEmpty()) return Pair(false, lockedClientName ?: "Another device")
            if (lockedClientId == null || lockedClientId == clientId) {
                lockedClientId = clientId
                if (!clientName.isNullOrBlank()) {
                    lockedClientName = clientName
                } else if (lockedClientName.isNullOrBlank()) {
                    lockedClientName = "Mobile Device"
                }
                lastLockHeartbeatMs = System.currentTimeMillis()
                return Pair(true, lockedClientName)
            }
            return Pair(false, lockedClientName ?: "Another device")
        }
    }

    private fun releaseLock(clientId: String) {
        synchronized(lockSync) {
            if (lockedClientId == clientId) {
                Log.d(TAG, "Session lock released by $lockedClientName")
                lockedClientId = null
                lockedClientName = null
                lastLockHeartbeatMs = 0L
            }
        }
    }

    private fun touchHeartbeatIfOwner(clientId: String) {
        synchronized(lockSync) {
            expireStaleLockLocked()
            if (clientId.isNotEmpty() && lockedClientId == clientId) {
                lastLockHeartbeatMs = System.currentTimeMillis()
            }
        }
    }

    fun getLockedClientName(): String? {
        synchronized(lockSync) {
            expireStaleLockLocked()
            return lockedClientName
        }
    }

    fun clearAllLocks() {
        synchronized(lockSync) {
            lockedClientId = null
            lockedClientName = null
            lastLockHeartbeatMs = 0L
        }
    }

    fun getRemoteUrl(): String? {
        val ip = getLocalIpAddress() ?: return null
        return "http://$ip:$activePort"
    }

    fun start() {
        if (isRunning) return
        isRunning = true

        executor.execute {
            try {
                var boundSocket: ServerSocket? = null
                for (p in DEFAULT_PORT..(DEFAULT_PORT + 5)) {
                    try {
                        boundSocket = ServerSocket(p)
                        activePort = p
                        break
                    } catch (_: Exception) {
                    }
                }
                if (boundSocket == null) {
                    Log.e(TAG, "Failed to bind TvRemoteServer socket")
                    isRunning = false
                    return@execute
                }
                serverSocket = boundSocket
                Log.d(TAG, "TvRemoteServer listening on port $activePort (${getRemoteUrl()})")
                registerNsdService(activePort)

                while (isRunning) {
                    val client = try {
                        boundSocket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    executor.execute { handleClient(client) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Server error: ${e.message}")
            }
        }
    }

    fun stop() {
        isRunning = false
        unregisterNsdService()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun registerNsdService(port: Int) {
        try {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = manager
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "7Reels TV (${Build.MODEL})"
                serviceType = SERVICE_TYPE
                setPort(port)
            }
            val regListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    Log.d(TAG, "NSD registered: ${info.serviceName} on port $port")
                }
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.e(TAG, "NSD registration failed: $errorCode")
                }
                override fun onServiceUnregistered(info: NsdServiceInfo) {
                    Log.d(TAG, "NSD unregistered: ${info.serviceName}")
                }
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            }
            registrationListener = regListener
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register NSD: ${e.message}")
        }
    }

    private fun unregisterNsdService() {
        try {
            val listener = registrationListener
            if (listener != null) {
                nsdManager?.unregisterService(listener)
            }
        } catch (_: Exception) {
        }
        registrationListener = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 10000
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()

                val headerBytes = ByteArrayOutputStream()
                var prev3 = 0
                var prev2 = 0
                var prev1 = 0
                var cur: Int
                while (input.read().also { cur = it } != -1) {
                    headerBytes.write(cur)
                    if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && cur == '\n'.code) {
                        break
                    }
                    prev3 = prev2
                    prev2 = prev1
                    prev1 = cur
                    if (headerBytes.size() > 16384) return
                }

                val headerText = headerBytes.toString("UTF-8")
                if (headerText.isEmpty()) return

                val lines = headerText.split("\r\n")
                val requestLine = lines.firstOrNull() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                val method = parts[0].uppercase()
                val rawPath = parts[1]

                var contentLength = 0
                var headerClientId = ""
                for (line in lines.drop(1)) {
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val key = line.substring(0, idx).trim().lowercase()
                        val value = line.substring(idx + 1).trim()
                        if (key == "content-length") {
                            contentLength = value.toIntOrNull() ?: 0
                        } else if (key == "x-client-id") {
                            headerClientId = value
                        }
                    }
                }

                val body = if (contentLength > 0 && contentLength < 1048576) {
                    val buf = ByteArray(contentLength)
                    var totalRead = 0
                    while (totalRead < contentLength) {
                        val r = input.read(buf, totalRead, contentLength - totalRead)
                        if (r <= 0) break
                        totalRead += r
                    }
                    String(buf, 0, totalRead, Charsets.UTF_8)
                } else ""

                if (method == "OPTIONS") {
                    sendResponse(output, 200, "text/plain", "")
                    return
                }

                val pathOnly = rawPath.substringBefore('?')
                val queryStr = rawPath.substringAfter('?', "")

                when {
                    method == "GET" && (pathOnly == "/" || pathOnly == "/index.html") -> {
                        sendResponse(output, 200, "text/html; charset=utf-8", buildWebRemoteHtml())
                    }
                    method == "GET" && pathOnly == "/api/ping" -> {
                        val ver = try {
                            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.3.0"
                        } catch (_: Exception) { "1.3.0" }
                        val json = JSONObject().apply {
                            put("app", "7ReelsTV")
                            put("tvId", tvId)
                            put("device", Build.MODEL)
                            put("version", ver)
                            put("port", activePort)
                        }
                        sendResponse(output, 200, "application/json; charset=utf-8", json.toString())
                    }
                    method == "GET" && pathOnly == "/api/status" -> {
                        val isPaired = AppPreferences.isClientPaired(context, headerClientId)
                        if (isPaired) {
                            touchHeartbeatIfOwner(headerClientId)
                        }
                        val statusJson = listener.onRemoteStatusRequest()
                        synchronized(lockSync) {
                            expireStaleLockLocked()
                            statusJson.put("tvId", tvId)
                            statusJson.put("paired", isPaired)
                            statusJson.put("locked", lockedClientId != null)
                            statusJson.put("lockedBy", lockedClientName ?: "")
                            statusJson.put("isOwner", isPaired && headerClientId.isNotEmpty() && lockedClientId == headerClientId)
                        }
                        sendResponse(output, 200, "application/json; charset=utf-8", statusJson.toString())
                    }
                    method == "POST" && pathOnly == "/api/pair" -> {
                        val obj = if (body.isNotEmpty()) JSONObject(body) else JSONObject()
                        val cid = obj.optString("clientId", headerClientId).trim()
                        val cname = obj.optString("clientName", "Mobile Remote").trim()
                        val code = obj.optString("pairingCode", "").trim().replace(" ", "")
                        if (cid.isEmpty()) {
                            sendResponse(output, 400, "application/json; charset=utf-8", """{"ok":false,"error":"Missing clientId"}""")
                            return
                        }
                        if (!isValidPairingToken(code)) {
                            sendResponse(output, 403, "application/json; charset=utf-8", """{"ok":false,"error":"QR code expired or invalid. Please scan the latest QR on TV."}""")
                            return
                        }
                        // Replace any previous paired phone connection with this newly paired device
                        clearAllLocks()
                        AppPreferences.setSinglePairedClient(context, cid, cname)
                        // Rotate token immediately after successful pairing
                        synchronized(lockSync) {
                            previousPairingToken = ""
                            pairingCode = generatePairingCode()
                            tokenGeneratedAtMs = System.currentTimeMillis()
                        }
                        val (ok, ownerName) = tryAcquireOrValidateLock(cid, cname)
                        if (ok) {
                            listener.onRemoteClientPaired(ownerName ?: cname, cid)
                            val resp = JSONObject().apply {
                                put("ok", true)
                                put("tvId", tvId)
                                put("tvName", "7Reels TV (${Build.MODEL})")
                                put("lockedBy", ownerName ?: cname)
                            }
                            sendResponse(output, 200, "application/json; charset=utf-8", resp.toString())
                        } else {
                            val resp = JSONObject().apply {
                                put("ok", false)
                                put("tvId", tvId)
                                put("error", "Paired, but TV is currently locked by $ownerName")
                                put("lockedBy", ownerName ?: "Another device")
                            }
                            sendResponse(output, 423, "application/json; charset=utf-8", resp.toString())
                        }
                    }
                    method == "POST" && pathOnly == "/api/unpair" -> {
                        val obj = if (body.isNotEmpty()) JSONObject(body) else JSONObject()
                        val cid = obj.optString("clientId", headerClientId).trim()
                        if (cid.isNotEmpty()) {
                            AppPreferences.removePairedClient(context, cid)
                            releaseLock(cid)
                        }
                        sendResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""")
                    }
                    method == "POST" && pathOnly == "/api/connect" -> {
                        val obj = if (body.isNotEmpty()) JSONObject(body) else JSONObject()
                        val cid = obj.optString("clientId", headerClientId).trim()
                        val cname = obj.optString("clientName", "Mobile Remote").trim()
                        if (!AppPreferences.isClientPaired(context, cid)) {
                            val resp = JSONObject().apply {
                                put("ok", false)
                                put("pairRequired", true)
                                put("tvId", tvId)
                                put("error", "Pairing required. Scan QR or enter TV pairing code.")
                            }
                            sendResponse(output, 401, "application/json; charset=utf-8", resp.toString())
                            return
                        }
                        val (ok, ownerName) = tryAcquireOrValidateLock(cid, cname)
                        if (ok) {
                            listener.onRemoteClientPaired(ownerName ?: cname, cid)
                            val resp = JSONObject().apply {
                                put("ok", true)
                                put("tvId", tvId)
                                put("lockedBy", ownerName ?: cname)
                            }
                            sendResponse(output, 200, "application/json; charset=utf-8", resp.toString())
                        } else {
                            val resp = JSONObject().apply {
                                put("ok", false)
                                put("tvId", tvId)
                                put("error", "TV is currently locked by $ownerName")
                                put("lockedBy", ownerName ?: "Another device")
                            }
                            sendResponse(output, 423, "application/json; charset=utf-8", resp.toString())
                        }
                    }
                    method == "POST" && pathOnly == "/api/disconnect" -> {
                        val obj = if (body.isNotEmpty()) JSONObject(body) else JSONObject()
                        val cid = obj.optString("clientId", headerClientId).trim()
                        releaseLock(cid)
                        sendResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""")
                    }
                    method == "GET" && pathOnly == "/api/search" -> {
                        val qParam = queryStr.split("&")
                            .mapNotNull { kv ->
                                val kvParts = kv.split("=", limit = 2)
                                if (kvParts.size == 2 && kvParts[0] == "q") {
                                    URLDecoder.decode(kvParts[1], "UTF-8")
                                } else null
                            }
                            .firstOrNull() ?: ""
                        val items = if (qParam.trim().length >= 2) {
                            runBlocking { MovieRepository.searchMulti(qParam.trim()) }
                        } else emptyList()

                        val arr = JSONArray()
                        for (m in items) {
                            arr.put(JSONObject().apply {
                                put("id", m.id)
                                put("title", m.title)
                                put("overview", m.overview)
                                put("posterPath", m.posterPath ?: "")
                                put("backdropPath", m.backdropPath ?: "")
                                put("posterUrl", m.getPosterUrl())
                                put("voteAverage", m.voteAverage)
                                put("releaseDate", m.releaseDate)
                                put("mediaType", m.mediaType)
                            })
                        }
                        sendResponse(output, 200, "application/json; charset=utf-8", arr.toString())
                    }
                    method == "POST" && pathOnly == "/api/open" -> {
                        val obj = JSONObject(body)
                        val cid = obj.optString("clientId", headerClientId).trim()
                        if (!AppPreferences.isClientPaired(context, cid)) {
                            sendResponse(output, 401, "application/json; charset=utf-8", """{"ok":false,"pairRequired":true,"error":"Pairing required"}""")
                            return
                        }
                        val (ok, ownerName) = tryAcquireOrValidateLock(cid)
                        if (!ok) {
                            val resp = JSONObject().apply {
                                put("ok", false)
                                put("error", "TV is locked by $ownerName")
                                put("lockedBy", ownerName ?: "Another device")
                            }
                            sendResponse(output, 423, "application/json; charset=utf-8", resp.toString())
                            return
                        }
                        val movie = MovieItem(
                            id = obj.optLong("id"),
                            title = obj.optString("title"),
                            overview = obj.optString("overview"),
                            posterPath = obj.optString("posterPath").takeIf { it.isNotEmpty() },
                            backdropPath = obj.optString("backdropPath").takeIf { it.isNotEmpty() },
                            voteAverage = obj.optDouble("voteAverage", 0.0),
                            releaseDate = obj.optString("releaseDate"),
                            mediaType = obj.optString("mediaType", "movie")
                        )
                        val autoPlay = obj.optBoolean("autoPlay", false)
                        if (movie.id > 0L) {
                            listener.onRemoteOpenMovie(movie, autoPlay)
                            sendResponse(output, 200, "application/json", """{"ok":true}""")
                        } else {
                            sendResponse(output, 400, "application/json", """{"ok":false,"error":"Invalid movie id"}""")
                        }
                    }
                    method == "POST" && pathOnly == "/api/control" -> {
                        val obj = JSONObject(body)
                        val cid = obj.optString("clientId", headerClientId).trim()
                        if (!AppPreferences.isClientPaired(context, cid)) {
                            sendResponse(output, 401, "application/json; charset=utf-8", """{"ok":false,"pairRequired":true,"error":"Pairing required"}""")
                            return
                        }
                        val (ok, ownerName) = tryAcquireOrValidateLock(cid)
                        if (!ok) {
                            val resp = JSONObject().apply {
                                put("ok", false)
                                put("error", "TV is locked by $ownerName")
                                put("lockedBy", ownerName ?: "Another device")
                            }
                            sendResponse(output, 423, "application/json; charset=utf-8", resp.toString())
                            return
                        }
                        val action = obj.optString("action", "")
                        if (action.isNotEmpty()) {
                            listener.onRemoteControlAction(action)
                            sendResponse(output, 200, "application/json", """{"ok":true}""")
                        } else {
                            sendResponse(output, 400, "application/json", """{"ok":false,"error":"Missing action"}""")
                        }
                    }
                    else -> {
                        sendResponse(output, 404, "text/plain", "Not Found")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Client error: ${e.message}")
            }
        }
    }

    private fun sendResponse(output: OutputStream, status: Int, contentType: String, body: String) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            423 -> "Locked"
            else -> "Error"
        }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = StringBuilder()
            .append("HTTP/1.1 $status $statusText\r\n")
            .append("Content-Type: $contentType\r\n")
            .append("Content-Length: ${bodyBytes.size}\r\n")
            .append("Access-Control-Allow-Origin: *\r\n")
            .append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            .append("Access-Control-Allow-Headers: Content-Type, X-Client-Id\r\n")
            .append("Connection: close\r\n\r\n")
            .toString()
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }

    private fun buildWebRemoteHtml(): String {
        return """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
<title>7Reels TV Remote</title>
<style>
  :root {
    --bg: #070B12;
    --card: #111827;
    --card-border: #1F2937;
    --emerald: #10B981;
    --emerald-dark: #059669;
    --text: #F9FAFB;
    --muted: #9CA3AF;
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body {
    margin: 0;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    background: var(--bg);
    color: var(--text);
    padding: 16px 14px 90px;
    max-width: 520px;
    margin: 0 auto;
  }
  .header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 14px;
  }
  .brand { font-size: 20px; font-weight: 800; color: var(--emerald); letter-spacing: 0.5px; }
  .pill {
    font-size: 11px; font-weight: 700; padding: 4px 10px;
    border-radius: 999px; background: rgba(16,185,129,0.16);
    color: #34D399; border: 1px solid rgba(16,185,129,0.35);
  }
  .search-box {
    display: flex; gap: 8px; margin-bottom: 12px;
  }
  input[type="search"] {
    flex: 1; height: 46px; border-radius: 12px;
    border: 1.5px solid #374151; background: var(--card);
    color: var(--text); font-size: 15px; padding: 0 14px; outline: none;
  }
  input[type="search"]:focus { border-color: var(--emerald); }
  .results {
    display: flex; flex-direction: column; gap: 10px;
    margin-bottom: 18px; max-height: 46vh; overflow-y: auto;
  }
  .item {
    display: flex; gap: 12px; background: var(--card);
    border: 1px solid var(--card-border); border-radius: 12px;
    padding: 10px; align-items: center;
  }
  .poster {
    width: 52px; height: 76px; border-radius: 8px;
    object-fit: cover; background: #1F2937; flex-shrink: 0;
  }
  .info { flex: 1; min-width: 0; }
  .title { font-size: 14px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .meta { font-size: 12px; color: var(--muted); margin-top: 3px; }
  .actions { display: flex; gap: 6px; margin-top: 8px; }
  .btn-sm {
    border: none; border-radius: 8px; padding: 7px 12px;
    font-size: 12px; font-weight: 700; cursor: pointer;
  }
  .btn-open { background: #1F2937; color: #E5E7EB; }
  .btn-play { background: var(--emerald); color: #052E16; }
  .section-title {
    font-size: 12px; font-weight: 700; text-transform: uppercase;
    letter-spacing: 0.8px; color: var(--muted); margin: 14px 0 10px;
  }
  .panel {
    background: var(--card); border: 1px solid var(--card-border);
    border-radius: 16px; padding: 14px;
  }
  .row { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-bottom: 10px; }
  .row:last-child { margin-bottom: 0; }
  .rbtn {
    height: 48px; border-radius: 12px; border: 1px solid #374151;
    background: #1F2937; color: var(--text); font-size: 14px;
    font-weight: 700; cursor: pointer; display: flex;
    align-items: center; justify-content: center; gap: 4px;
  }
  .rbtn:active { transform: scale(0.96); background: var(--emerald-dark); }
  .rbtn.primary { background: var(--emerald); color: #052E16; border-color: var(--emerald); }
  .dpad {
    display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px;
    margin-top: 12px;
  }
  .dpad .empty { visibility: hidden; }
  .toast {
    position: fixed; bottom: 20px; left: 50%; transform: translateX(-50%);
    background: #10B981; color: #052E16; font-weight: 700; font-size: 13px;
    padding: 10px 18px; border-radius: 999px; opacity: 0;
    transition: opacity 0.2s; pointer-events: none; z-index: 99;
  }
  .toast.show { opacity: 1; }
  .hint { font-size: 12px; color: var(--muted); text-align: center; padding: 8px 0; }
</style>
</head>
<body>
  <div class="header">
    <div class="brand">7REELS REMOTE</div>
    <div style="display:flex; gap:6px; align-items:center;">
      <div class="pill">● Connecting...</div>
      <button class="btn-sm btn-open" onclick="forgetTv()" style="padding:4px 8px; font-size:11px;">Forget</button>
    </div>
  </div>

  <div class="search-box">
    <input id="q" type="search" placeholder="Search movies or TV series..." autocomplete="off" />
  </div>
  <div id="results" class="results">
    <div class="hint">Type a title above to search &amp; send straight to TV</div>
  </div>

  <div id="nowPlaying" class="panel" style="display:none; margin-bottom:14px; border-color:rgba(16,185,129,0.4);">
    <div style="display:flex; gap:12px; align-items:center;">
      <img id="npPoster" class="poster" src="" alt="" style="width:46px; height:66px;" />
      <div class="info">
        <div id="npState" style="font-size:10px; font-weight:800; color:#34D399; letter-spacing:0.6px;">▶ NOW PLAYING ON TV</div>
        <div id="npTitle" class="title" style="margin-top:2px;"></div>
        <div id="npMeta" class="meta"></div>
      </div>
    </div>
  </div>

  <div class="section-title">Playback &amp; Volume</div>
  <div class="panel">
    <div class="row">
      <button class="rbtn" onclick="ctrl('seek_back')">⏪ -10s</button>
      <button class="rbtn primary" onclick="ctrl('play_pause')">⏯ Play/Pause</button>
      <button class="rbtn" onclick="ctrl('seek_fwd')">+10s ⏩</button>
    </div>
    <div class="row">
      <button class="rbtn" onclick="ctrl('vol_down')">🔉 Vol -</button>
      <button class="rbtn" onclick="ctrl('vol_mute')">🔇 Mute</button>
      <button class="rbtn" onclick="ctrl('vol_up')">🔊 Vol +</button>
    </div>
    <div class="row">
      <button class="rbtn" onclick="ctrl('subtitles')">💬 CC / Sub</button>
      <button class="rbtn" onclick="ctrl('back')">⬅️ Back</button>
      <button class="rbtn" onclick="ctrl('home')">🏠 Home</button>
    </div>
  </div>

  <div class="section-title">TV Navigation Pad</div>
  <div class="panel">
    <div class="dpad">
      <div class="empty"></div>
      <button class="rbtn" onclick="ctrl('dpad_up')">▲</button>
      <div class="empty"></div>
      <button class="rbtn" onclick="ctrl('dpad_left')">◄</button>
      <button class="rbtn primary" onclick="ctrl('dpad_ok')">OK</button>
      <button class="rbtn" onclick="ctrl('dpad_right')">►</button>
      <div class="empty"></div>
      <button class="rbtn" onclick="ctrl('dpad_down')">▼</button>
      <div class="empty"></div>
    </div>
  </div>

  <div id="toast" class="toast">Sent to TV</div>

<script>
  const qEl = document.getElementById('q');
  const resEl = document.getElementById('results');
  const toastEl = document.getElementById('toast');
  const pillEl = document.querySelector('.pill');
  const clientId = localStorage.getItem('7reels_cid') || ('web-' + Math.random().toString(36).slice(2, 10));
  localStorage.setItem('7reels_cid', clientId);
  let timer = null;
  let lastItems = [];

  async function claimLock() {
    try {
      const params = new URLSearchParams(window.location.search);
      const pairCode = params.get('pair');
      if (pairCode) {
        const pr = await fetch('/api/pair', {
          method: 'POST',
          headers: {'Content-Type': 'application/json', 'X-Client-Id': clientId},
          body: JSON.stringify({ clientId, clientName: 'Web Remote', pairingCode: pairCode })
        });
        if (pr.ok) {
          history.replaceState(null, '', '/');
          pillEl.textContent = '🔒 TV Paired';
          pillEl.style.color = '#34D399';
          showToast('Paired & saved! No QR needed next time.');
          return;
        }
      }
      const r = await fetch('/api/connect', {
        method: 'POST',
        headers: {'Content-Type': 'application/json', 'X-Client-Id': clientId},
        body: JSON.stringify({ clientId, clientName: 'Web Remote' })
      });
      if (r.status === 401) {
        pillEl.textContent = '🔑 Scan TV QR to Pair';
        pillEl.style.color = '#F87171';
        showToast('Scan QR code on TV to pair this browser');
      } else if (r.status === 423) {
        const d = await r.json();
        pillEl.textContent = '🔒 Locked by ' + (d.lockedBy || 'another phone');
        pillEl.style.color = '#FBBF24';
        showToast('TV is locked by ' + (d.lockedBy || 'another device'));
      } else if (r.ok) {
        pillEl.textContent = '🔒 TV Linked';
        pillEl.style.color = '#34D399';
      }
    } catch (e) {}
  }

  async function forgetTv() {
    try {
      await fetch('/api/unpair', {
        method: 'POST',
        headers: {'Content-Type': 'application/json', 'X-Client-Id': clientId},
        body: JSON.stringify({ clientId })
      });
    } catch (e) {}
    localStorage.removeItem('7reels_cid');
    pillEl.textContent = '🔓 Forgotten — Re-scan QR';
    pillEl.style.color = '#F87171';
    showToast('TV forgotten. Scan QR again to reconnect.');
  }
  claimLock();
  window.addEventListener('pagehide', () => {
    navigator.sendBeacon('/api/disconnect', JSON.stringify({ clientId }));
  });

  function showToast(msg) {
    toastEl.textContent = msg;
    toastEl.classList.add('show');
    setTimeout(() => toastEl.classList.remove('show'), 1600);
  }

  qEl.addEventListener('input', () => {
    clearTimeout(timer);
    const val = qEl.value.trim();
    if (val.length < 2) {
      resEl.innerHTML = '<div class="hint">Type a title above to search &amp; send straight to TV</div>';
      return;
    }
    resEl.innerHTML = '<div class="hint">Searching...</div>';
    timer = setTimeout(async () => {
      try {
        const r = await fetch('/api/search?q=' + encodeURIComponent(val));
        const items = await r.json();
        lastItems = items;
        if (!items.length) {
          resEl.innerHTML = '<div class="hint">No results found</div>';
          return;
        }
        resEl.innerHTML = items.map((m, idx) => {
          const yr = (m.releaseDate || '').split('-')[0] || '';
          const rating = m.voteAverage > 0 ? '★ ' + m.voteAverage.toFixed(1) : '';
          const type = (m.mediaType || 'movie').toUpperCase();
          return '<div class="item">' +
            '<img class="poster" src="' + (m.posterUrl || '') + '" alt="" />' +
            '<div class="info">' +
              '<div class="title">' + escapeHtml(m.title) + '</div>' +
              '<div class="meta">' + [type, yr, rating].filter(Boolean).join(' • ') + '</div>' +
              '<div class="actions">' +
                '<button class="btn-sm btn-open" onclick="openMovie(' + idx + ', false)">📺 Open on TV</button>' +
                '<button class="btn-sm btn-play" onclick="openMovie(' + idx + ', true)">▶ Play Now</button>' +
              '</div>' +
            '</div>' +
          '</div>';
        }).join('');
      } catch (e) {
        resEl.innerHTML = '<div class="hint">Error searching</div>';
      }
    }, 320);
  });

  function escapeHtml(s) {
    return String(s || '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  }

  async function openMovie(idx, autoPlay) {
    const m = lastItems[idx];
    if (!m) return;
    try {
      const r = await fetch('/api/open', {
        method: 'POST',
        headers: {'Content-Type': 'application/json', 'X-Client-Id': clientId},
        body: JSON.stringify({ ...m, autoPlay, clientId })
      });
      if (r.status === 423) {
        const d = await r.json();
        showToast('🔒 ' + (d.error || 'TV is locked by another device'));
        return;
      }
      qEl.blur();
      qEl.value = '';
      resEl.innerHTML = '<div class="hint" style="color:#34D399">' + (autoPlay ? '▶ Playing ' : '📺 Opened ') + escapeHtml(m.title) + ' on TV — Use controls below</div>';
      showToast((autoPlay ? '▶ Playing ' : '📺 Opened ') + m.title + ' on TV');
    } catch (e) {
      showToast('Failed to reach TV');
    }
  }

  async function ctrl(action) {
    try {
      const r = await fetch('/api/control', {
        method: 'POST',
        headers: {'Content-Type': 'application/json', 'X-Client-Id': clientId},
        body: JSON.stringify({ action, clientId })
      });
      if (r.status === 423) {
        const d = await r.json();
        showToast('🔒 ' + (d.error || 'TV is locked by another device'));
        return;
      }
      showToast('Sent: ' + action.replace('_', ' '));
      setTimeout(pollStatus, 600);
    } catch (e) {
      showToast('Failed to reach TV');
    }
  }

  function fmtTime(s) {
    s = Math.max(0, Math.floor(s || 0));
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
    const pad = n => String(n).padStart(2, '0');
    return h > 0 ? h + ':' + pad(m) + ':' + pad(sec) : pad(m) + ':' + pad(sec);
  }

  async function pollStatus() {
    try {
      const r = await fetch('/api/status', { headers: { 'X-Client-Id': clientId } });
      const st = await r.json();
      const box = document.getElementById('nowPlaying');
      if (st && st.title && (st.state === 'playing' || st.state === 'details')) {
        box.style.display = 'block';
        document.getElementById('npState').textContent = st.state === 'playing' ? '▶ NOW PLAYING ON TV' : '📋 VIEWING ON TV';
        const ep = st.mediaType === 'tv' ? ' (S' + st.season + ' E' + st.episode + ')' : '';
        document.getElementById('npTitle').textContent = st.title + ep;
        const timeStr = st.state === 'playing' && st.positionSeconds > 0 ? ' • ' + fmtTime(st.positionSeconds) : '';
        document.getElementById('npMeta').textContent = (st.serverName || '') + timeStr;
        const img = document.getElementById('npPoster');
        if (st.posterUrl) { img.src = st.posterUrl; img.style.display = 'block'; } else { img.style.display = 'none'; }
      } else {
        box.style.display = 'none';
      }
    } catch (e) {}
  }
  pollStatus();
  setInterval(pollStatus, 4000);
</script>
</body>
</html>
        """.trimIndent()
    }
}
