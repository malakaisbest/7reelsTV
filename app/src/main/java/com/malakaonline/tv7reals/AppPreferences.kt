package com.malakaonline.tv7reals

import android.content.Context
import android.content.SharedPreferences

object AppPreferences {
    private const val PREFS_NAME = "7reels_prefs"
    private const val KEY_APP_MODE = "app_mode"
    private const val KEY_IGNORED_UPDATE_VERSION = "ignored_update_version"
    private const val KEY_LAST_TV_HOST = "last_tv_host"
    private const val KEY_REMOTE_CLIENT_ID = "remote_client_id"
    private const val KEY_REMOTE_SERVER_ENABLED = "remote_server_enabled"
    private const val KEY_TV_DEVICE_ID = "tv_device_id"
    private const val KEY_PAIRED_CLIENTS_JSON = "paired_clients_json"
    private const val KEY_PAIRED_TV_ID = "paired_tv_id"
    private const val KEY_PAIRED_TV_NAME = "paired_tv_name"
    private const val KEY_PAIRED_TV_HOST = "paired_tv_host"

    const val MODE_WEBVIEW = "webview"
    const val MODE_NATIVE = "native"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getOrCreateTvId(context: Context): String {
        val existing = getPrefs(context).getString(KEY_TV_DEVICE_ID, null)
        if (!existing.isNullOrEmpty()) return existing
        val created = "tv-" + java.util.UUID.randomUUID().toString()
        getPrefs(context).edit().putString(KEY_TV_DEVICE_ID, created).apply()
        return created
    }

    // TV side: paired mobile clients (clientId -> clientName)
    fun getPairedClients(context: Context): Map<String, String> {
        val raw = getPrefs(context).getString(KEY_PAIRED_CLIENTS_JSON, null) ?: return emptyMap()
        return try {
            val obj = org.json.JSONObject(raw)
            val map = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "Mobile Device")
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun isClientPaired(context: Context, clientId: String): Boolean {
        if (clientId.isEmpty()) return false
        return getPairedClients(context).containsKey(clientId)
    }

    fun addPairedClient(context: Context, clientId: String, clientName: String) {
        if (clientId.isEmpty()) return
        val map = getPairedClients(context).toMutableMap()
        map[clientId] = clientName.ifBlank { "Mobile Device" }
        val obj = org.json.JSONObject()
        for ((k, v) in map) obj.put(k, v)
        getPrefs(context).edit().putString(KEY_PAIRED_CLIENTS_JSON, obj.toString()).apply()
    }

    /**
     * Replaces any previously paired mobile device with only this newly paired client.
     */
    fun setSinglePairedClient(context: Context, clientId: String, clientName: String) {
        if (clientId.isEmpty()) return
        val obj = org.json.JSONObject()
        obj.put(clientId, clientName.ifBlank { "Mobile Device" })
        getPrefs(context).edit().putString(KEY_PAIRED_CLIENTS_JSON, obj.toString()).apply()
    }

    fun removePairedClient(context: Context, clientId: String) {
        val map = getPairedClients(context).toMutableMap()
        map.remove(clientId)
        val obj = org.json.JSONObject()
        for ((k, v) in map) obj.put(k, v)
        getPrefs(context).edit().putString(KEY_PAIRED_CLIENTS_JSON, obj.toString()).apply()
    }

    fun clearAllPairedClients(context: Context) {
        getPrefs(context).edit().remove(KEY_PAIRED_CLIENTS_JSON).apply()
    }

    // Mobile side: saved paired TV (tvId, tvName, hostPort)
    data class PairedTvInfo(val tvId: String, val name: String, val hostPort: String)

    fun getPairedTv(context: Context): PairedTvInfo? {
        val prefs = getPrefs(context)
        val id = prefs.getString(KEY_PAIRED_TV_ID, null) ?: return null
        val host = prefs.getString(KEY_PAIRED_TV_HOST, null) ?: return null
        val name = prefs.getString(KEY_PAIRED_TV_NAME, "7Reels TV") ?: "7Reels TV"
        return PairedTvInfo(id, name, host)
    }

    fun savePairedTv(context: Context, tvId: String, name: String, hostPort: String) {
        getPrefs(context).edit()
            .putString(KEY_PAIRED_TV_ID, tvId)
            .putString(KEY_PAIRED_TV_NAME, name)
            .putString(KEY_PAIRED_TV_HOST, hostPort)
            .putString(KEY_LAST_TV_HOST, hostPort)
            .apply()
    }

    fun clearPairedTv(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_PAIRED_TV_ID)
            .remove(KEY_PAIRED_TV_NAME)
            .remove(KEY_PAIRED_TV_HOST)
            .remove(KEY_LAST_TV_HOST)
            .apply()
    }

    fun isRemoteServerEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_REMOTE_SERVER_ENABLED, true)
    }

    fun setRemoteServerEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_REMOTE_SERVER_ENABLED, enabled).apply()
    }

    fun getOrCreateClientId(context: Context): String {
        val existing = getPrefs(context).getString(KEY_REMOTE_CLIENT_ID, null)
        if (!existing.isNullOrEmpty()) return existing
        val created = java.util.UUID.randomUUID().toString()
        getPrefs(context).edit().putString(KEY_REMOTE_CLIENT_ID, created).apply()
        return created
    }

    fun getLastTvHost(context: Context): String? {
        return getPrefs(context).getString(KEY_LAST_TV_HOST, null)
    }

    fun setLastTvHost(context: Context, host: String) {
        getPrefs(context).edit().putString(KEY_LAST_TV_HOST, host).apply()
    }

    fun getIgnoredUpdateVersion(context: Context): String? {
        return getPrefs(context).getString(KEY_IGNORED_UPDATE_VERSION, null)
    }

    fun setIgnoredUpdateVersion(context: Context, version: String) {
        getPrefs(context).edit().putString(KEY_IGNORED_UPDATE_VERSION, version).apply()
    }

    /**
     * Returns null if no mode has been selected yet (first-time launch).
     */
    fun getAppMode(context: Context): String? {
        return getPrefs(context).getString(KEY_APP_MODE, null)
    }

    fun setAppMode(context: Context, mode: String) {
        getPrefs(context).edit().putString(KEY_APP_MODE, mode).apply()
    }

    fun clearAppMode(context: Context) {
        getPrefs(context).edit().remove(KEY_APP_MODE).apply()
    }
}
