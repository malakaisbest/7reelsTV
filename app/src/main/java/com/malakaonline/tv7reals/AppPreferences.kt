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

    const val MODE_WEBVIEW = "webview"
    const val MODE_NATIVE = "native"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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
