package com.malakaonline.tv7reals

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val latestVersion: String,       // e.g. "1.1.0"
    val releaseTitle: String,        // e.g. "7Reels TV v1.1.0"
    val releaseNotes: String,        // Changelog / body markdown
    val downloadUrl: String,         // Direct APK link
    val htmlUrl: String,             // GitHub release page
    val isNewer: Boolean             // Whether latestVersion > currentVersion
)

object UpdateManager {
    private const val GITHUB_RELEASES_URL = "https://api.github.com/repos/malakaisbest/7reelsTV/releases/latest"

    suspend fun checkLatestUpdate(context: Context): AppUpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val url = URL(GITHUB_RELEASES_URL)
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Accept", "application/vnd.github.v3+json")
            conn.setRequestProperty("User-Agent", "7ReelsTV-AndroidApp")
            if (conn.responseCode != 200) return@withContext null

            val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(jsonStr)

            val rawTag = json.optString("tag_name", "").trim()
            val tagName = rawTag.removePrefix("v").removePrefix("V").trim()
            val releaseTitle = json.optString("name", "7Reels TV v$tagName")
            val body = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "https://github.com/malakaisbest/7reelsTV/releases")

            // Find matching APK in assets (7ReelsTV-*.apk for TV flavor, 7ReelsMobile-*.apk for Mobile flavor)
            var apkUrl = ""
            var fallbackApkUrl = ""
            val expectedPrefix = BuildConfig.APK_PREFIX
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name", "")
                    val dlUrl = asset.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        if (fallbackApkUrl.isEmpty()) fallbackApkUrl = dlUrl
                        if (name.startsWith(expectedPrefix, ignoreCase = true)) {
                            apkUrl = dlUrl
                            break
                        }
                    }
                }
            }
            if (apkUrl.isEmpty()) {
                apkUrl = fallbackApkUrl.ifEmpty { htmlUrl }
            }

            val currentVer = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
            val isNewer = isVersionNewer(tagName, currentVer)

            AppUpdateInfo(
                latestVersion = tagName,
                releaseTitle = releaseTitle,
                releaseNotes = if (body.isNotEmpty()) body else "Performance improvements and bug fixes.",
                downloadUrl = apkUrl,
                htmlUrl = htmlUrl,
                isNewer = isNewer
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun isVersionNewer(remote: String, current: String): Boolean {
        if (remote.isEmpty() || current.isEmpty()) return false
        val rParts = remote.removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        val cParts = current.removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }

        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
