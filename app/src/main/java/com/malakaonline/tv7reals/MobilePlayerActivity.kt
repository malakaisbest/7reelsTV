package com.malakaonline.tv7reals

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MobilePlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TMDB_ID = "extra_tmdb_id"
        const val EXTRA_MEDIA_TYPE = "extra_media_type"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_POSTER = "extra_poster"
        const val EXTRA_BACKDROP = "extra_backdrop"
        const val EXTRA_SEASON = "extra_season"
        const val EXTRA_EPISODE = "extra_episode"
        const val EXTRA_RESUME_AT = "extra_resume_at"
        const val EXTRA_DURATION = "extra_duration"
    }

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var customViewContainer: FrameLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var tmdbId: Long = 0L
    private var mediaType: String = "movie"
    private var title: String = ""
    private var posterPath: String? = null
    private var backdropPath: String? = null
    private var season: Int = 1
    private var episode: Int = 1
    private var currentPosition: Long = 0L
    private var estimatedDuration: Long = 7200L
    private var startWallTime: Long = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val progressRunnable = object : Runnable {
        override fun run() {
            val elapsed = ((System.currentTimeMillis() - startWallTime) / 1000L).coerceAtLeast(0L)
            saveProgress(currentPosition + elapsed, estimatedDuration)
            handler.postDelayed(this, 5000L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
        }
        webView = WebView(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        customViewContainer = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootContainer.addView(webView)
        rootContainer.addView(customViewContainer)
        setContentView(rootContainer)

        val streamUrl = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        tmdbId = intent.getLongExtra(EXTRA_TMDB_ID, 0L)
        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: "movie"
        title = intent.getStringExtra(EXTRA_TITLE) ?: ""
        posterPath = intent.getStringExtra(EXTRA_POSTER)
        backdropPath = intent.getStringExtra(EXTRA_BACKDROP)
        season = intent.getIntExtra(EXTRA_SEASON, 1)
        episode = intent.getIntExtra(EXTRA_EPISODE, 1)
        currentPosition = intent.getLongExtra(EXTRA_RESUME_AT, 0L)
        estimatedDuration = intent.getLongExtra(EXTRA_DURATION, 7200L)
        startWallTime = System.currentTimeMillis()

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun saveWatchProgress(cur: Double, dur: Double) {
                runOnUiThread {
                    saveProgress(cur.toLong(), dur.toLong())
                }
            }
        }, "AndroidApp")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    onHideCustomView()
                    return
                }
                customView = view
                customViewCallback = callback
                webView.visibility = View.GONE
                customViewContainer.visibility = View.VISIBLE
                customViewContainer.addView(view)
                hideSystemBars()
            }

            override fun onHideCustomView() {
                if (customView == null) return
                customViewContainer.removeView(customView)
                customViewContainer.visibility = View.GONE
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                webView.visibility = View.VISIBLE
                hideSystemBars()
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean = false
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                return !AdBlocker.isNavigationAllowed(uri)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                if (AdBlocker.isAdOrTracker(uri)) return AdBlocker.createEmptyResponse()
                return super.shouldInterceptRequest(view, request)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    webView.webChromeClient?.onHideCustomView()
                } else {
                    finish()
                }
            }
        })

        webView.loadUrl(streamUrl)
        handler.postDelayed(progressRunnable, 5000L)
    }

    private fun saveProgress(cur: Long, dur: Long) {
        if (tmdbId <= 0L || cur <= 5L) return
        currentPosition = cur
        startWallTime = System.currentTimeMillis()
        if (dur > 0L) estimatedDuration = dur
        val item = WatchHistoryItem(
            tmdbId = tmdbId,
            mediaType = mediaType,
            title = title,
            posterPath = posterPath,
            backdropPath = backdropPath,
            season = season,
            episode = episode,
            episodeTitle = null,
            positionSeconds = cur,
            durationSeconds = if (dur > 0L) dur else estimatedDuration,
            lastWatchedTimestamp = System.currentTimeMillis()
        )
        WatchHistoryManager.saveProgress(this, item)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(progressRunnable)
        val elapsed = ((System.currentTimeMillis() - startWallTime) / 1000L).coerceAtLeast(0L)
        saveProgress(currentPosition + elapsed, estimatedDuration)
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        webView.onResume()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(progressRunnable)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.destroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
}
