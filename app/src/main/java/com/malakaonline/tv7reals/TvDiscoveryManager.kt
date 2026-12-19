package com.malakaonline.tv7reals

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class TvDevice(
    val name: String,
    val host: String,
    val port: Int,
    val tvId: String = ""
) {
    val baseUrl: String get() = "http://$host:$port"
    val hostPort: String get() = "$host:$port"
}

data class TvConnectResult(
    val ok: Boolean,
    val tvId: String = "",
    val lockedBy: String = "",
    val pairRequired: Boolean = false,
    val error: String = ""
)

data class TvPlaybackStatus(
    val state: String, // "playing", "details", "browse"
    val title: String,
    val mediaType: String,
    val season: Int,
    val episode: Int,
    val posterUrl: String,
    val serverName: String,
    val positionSeconds: Long,
    val durationSeconds: Long
)

class TvDiscoveryManager(
    private val context: Context,
    private val onDevicesChanged: (List<TvDevice>) -> Unit
) {
    companion object {
        private const val TAG = "7ReelsTvDiscovery"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val client = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        suspend fun pingTv(host: String, port: Int): TvDevice? = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("http://$host:$port/api/ping")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body?.string() ?: return@withContext null
                    val obj = JSONObject(body)
                    if (obj.optString("app") != "7ReelsTV") return@withContext null
                    val devName = obj.optString("device", "7Reels TV")
                    val tvId = obj.optString("tvId", "")
                    TvDevice("7Reels TV ($devName)", host, port, tvId)
                }
            } catch (_: Exception) {
                null
            }
        }

        suspend fun pairWithTv(tv: TvDevice, clientId: String, clientName: String, pairingCode: String): TvConnectResult = withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("clientId", clientId)
                    put("clientName", clientName)
                    put("pairingCode", pairingCode.trim())
                }.toString()
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/pair")
                    .header("X-Client-Id", clientId)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: "{}"
                    val obj = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                    if (resp.isSuccessful) {
                        TvConnectResult(
                            ok = true,
                            tvId = obj.optString("tvId", tv.tvId),
                            lockedBy = obj.optString("lockedBy", clientName)
                        )
                    } else {
                        TvConnectResult(
                            ok = false,
                            tvId = obj.optString("tvId", tv.tvId),
                            lockedBy = obj.optString("lockedBy", ""),
                            error = obj.optString("error", "Pairing failed (${resp.code})")
                        )
                    }
                }
            } catch (e: Exception) {
                TvConnectResult(ok = false, error = e.message ?: "TV unreachable")
            }
        }

        suspend fun unpairFromTv(tv: TvDevice, clientId: String) = withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply { put("clientId", clientId) }.toString()
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/unpair")
                    .header("X-Client-Id", clientId)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(req).execute().use { }
            } catch (_: Exception) {
            }
        }

        suspend fun connectToTv(tv: TvDevice, clientId: String, clientName: String): TvConnectResult = withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("clientId", clientId)
                    put("clientName", clientName)
                }.toString()
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/connect")
                    .header("X-Client-Id", clientId)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: "{}"
                    val obj = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                    when {
                        resp.isSuccessful -> TvConnectResult(
                            ok = true,
                            tvId = obj.optString("tvId", tv.tvId),
                            lockedBy = obj.optString("lockedBy", clientName)
                        )
                        resp.code == 401 -> TvConnectResult(
                            ok = false,
                            tvId = obj.optString("tvId", tv.tvId),
                            pairRequired = true,
                            error = obj.optString("error", "Pairing required")
                        )
                        resp.code == 423 -> TvConnectResult(
                            ok = false,
                            tvId = obj.optString("tvId", tv.tvId),
                            lockedBy = obj.optString("lockedBy", "Another device"),
                            error = obj.optString("error", "TV is locked by another device")
                        )
                        else -> TvConnectResult(ok = false, error = "Connection failed (${resp.code})")
                    }
                }
            } catch (e: Exception) {
                TvConnectResult(ok = false, error = e.message ?: "Unreachable")
            }
        }

        suspend fun disconnectFromTv(tv: TvDevice, clientId: String) = withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply { put("clientId", clientId) }.toString()
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/disconnect")
                    .header("X-Client-Id", clientId)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(req).execute().use { }
            } catch (_: Exception) {
            }
        }

        suspend fun sendOpenMovie(tv: TvDevice, clientId: String, movie: MovieItem, autoPlay: Boolean): TvConnectResult = withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("id", movie.id)
                    put("title", movie.title)
                    put("overview", movie.overview)
                    put("posterPath", movie.posterPath ?: "")
                    put("backdropPath", movie.backdropPath ?: "")
                    put("voteAverage", movie.voteAverage)
                    put("releaseDate", movie.releaseDate)
                    put("mediaType", movie.mediaType)
                    put("autoPlay", autoPlay)
                    put("clientId", clientId)
                }.toString()
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/open")
                    .header("X-Client-Id", clientId)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) TvConnectResult(ok = true)
                    else {
                        val obj = try { JSONObject(resp.body?.string() ?: "{}") } catch (_: Exception) { JSONObject() }
                        TvConnectResult(
                            ok = false,
                            lockedBy = obj.optString("lockedBy", ""),
                            pairRequired = resp.code == 401,
                            error = obj.optString("error", "Failed (${resp.code})")
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "sendOpenMovie error: ${e.message}")
                TvConnectResult(ok = false, error = "TV not reachable")
            }
        }

        suspend fun sendControl(tv: TvDevice, clientId: String, action: String): TvConnectResult = withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("action", action)
                    put("clientId", clientId)
                }.toString()
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/control")
                    .header("X-Client-Id", clientId)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) TvConnectResult(ok = true)
                    else {
                        val obj = try { JSONObject(resp.body?.string() ?: "{}") } catch (_: Exception) { JSONObject() }
                        TvConnectResult(
                            ok = false,
                            lockedBy = obj.optString("lockedBy", ""),
                            pairRequired = resp.code == 401,
                            error = obj.optString("error", "Failed (${resp.code})")
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "sendControl error: ${e.message}")
                TvConnectResult(ok = false, error = "TV not reachable")
            }
        }

        suspend fun fetchStatus(tv: TvDevice, clientId: String): TvPlaybackStatus? = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("${tv.baseUrl}/api/status")
                    .header("X-Client-Id", clientId)
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body?.string() ?: return@withContext null
                    val obj = JSONObject(body)
                    TvPlaybackStatus(
                        state = obj.optString("state", "browse"),
                        title = obj.optString("title", ""),
                        mediaType = obj.optString("mediaType", "movie"),
                        season = obj.optInt("season", 1),
                        episode = obj.optInt("episode", 1),
                        posterUrl = obj.optString("posterUrl", ""),
                        serverName = obj.optString("serverName", ""),
                        positionSeconds = obj.optLong("positionSeconds", 0L),
                        durationSeconds = obj.optLong("durationSeconds", 0L)
                    )
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val discovered = linkedMapOf<String, TvDevice>()
    private val myLocalIp: String? = TvRemoteServer.getLocalIpAddress()

    fun startDiscovery() {
        stopDiscovery()
        try {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = manager
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    Log.d(TAG, "NSD discovery started for $regType")
                }

                override fun onServiceFound(service: NsdServiceInfo) {
                    if (!service.serviceType.contains("_7reels")) return
                    try {
                        @Suppress("DEPRECATION")
                        manager.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                Log.w(TAG, "Resolve failed ($errorCode) for ${info.serviceName}")
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                val host = info.host?.hostAddress ?: return
                                // Skip self so phone doesn't connect to itself
                                if (host == myLocalIp) return
                                val dev = TvDevice(info.serviceName, host, info.port)
                                synchronized(discovered) {
                                    discovered[dev.hostPort] = dev
                                    onDevicesChanged(discovered.values.toList())
                                }
                            }
                        })
                    } catch (e: Exception) {
                        Log.e(TAG, "resolveService error: ${e.message}")
                    }
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    synchronized(discovered) {
                        val toRemove = discovered.values.firstOrNull { it.name == service.serviceName }
                        if (toRemove != null) {
                            discovered.remove(toRemove.hostPort)
                            onDevicesChanged(discovered.values.toList())
                        }
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stopDiscovery()
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            discoveryListener = listener
            manager.discoverServices(TvRemoteServer.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.e(TAG, "startDiscovery error: ${e.message}")
        }
    }

    fun stopDiscovery() {
        try {
            val listener = discoveryListener
            if (listener != null) {
                nsdManager?.stopServiceDiscovery(listener)
            }
        } catch (_: Exception) {
        }
        discoveryListener = null
    }
}
