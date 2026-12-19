package com.malakaonline.tv7reals

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch

class RemoteActivity : AppCompatActivity() {

    private lateinit var textConnectedTv: TextView
    private lateinit var btnSelectTv: Button
    private lateinit var btnOpenLandscapeApp: Button
    private lateinit var btnRemoteExit: Button
    private lateinit var editRemoteSearch: EditText
    private lateinit var progressRemoteSearch: ProgressBar
    private lateinit var recyclerRemoteResults: RecyclerView
    private lateinit var textRemoteSearchHint: TextView
    private lateinit var cardNowPlaying: View
    private lateinit var imgNowPlayingPoster: ImageView
    private lateinit var textNowPlayingBadge: TextView
    private lateinit var textNowPlayingTitle: TextView
    private lateinit var textNowPlayingMeta: TextView
    private lateinit var progressNowPlaying: ProgressBar

    private var discoveryManager: TvDiscoveryManager? = null
    private val discoveredDevices = mutableListOf<TvDevice>()
    private var selectedTv: TvDevice? = null
    private lateinit var clientId: String

    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusPollRunnable = object : Runnable {
        override fun run() {
            refreshTvStatus()
            statusHandler.postDelayed(this, 3000L)
        }
    }

    private val debounceHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private var isCollapsingSearch: Boolean = false
    private lateinit var searchAdapter: RemoteSearchAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_remote)
        clientId = AppPreferences.getOrCreateClientId(this)

        textConnectedTv = findViewById(R.id.textConnectedTv)
        btnSelectTv = findViewById(R.id.btnSelectTv)
        btnOpenLandscapeApp = findViewById(R.id.btnOpenLandscapeApp)
        btnRemoteExit = findViewById(R.id.btnRemoteExit)
        editRemoteSearch = findViewById(R.id.editRemoteSearch)
        progressRemoteSearch = findViewById(R.id.progressRemoteSearch)
        recyclerRemoteResults = findViewById(R.id.recyclerRemoteResults)
        textRemoteSearchHint = findViewById(R.id.textRemoteSearchHint)
        cardNowPlaying = findViewById(R.id.cardNowPlaying)
        imgNowPlayingPoster = findViewById(R.id.imgNowPlayingPoster)
        textNowPlayingBadge = findViewById(R.id.textNowPlayingBadge)
        textNowPlayingTitle = findViewById(R.id.textNowPlayingTitle)
        textNowPlayingMeta = findViewById(R.id.textNowPlayingMeta)
        progressNowPlaying = findViewById(R.id.progressNowPlaying)

        btnRemoteExit.setOnClickListener { finish() }
        btnSelectTv.setOnClickListener { showTvSelectorDialog() }
        textConnectedTv.setOnClickListener { showTvSelectorDialog() }
        btnOpenLandscapeApp.setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_STAY_IN_LANDSCAPE, true)
            }
            startActivity(intent)
        }

        recyclerRemoteResults.layoutManager = LinearLayoutManager(this)
        searchAdapter = RemoteSearchAdapter(
            emptyList(),
            onOpenOnTv = { movie -> sendMovieToTv(movie, autoPlay = false) },
            onPlayOnTv = { movie -> sendMovieToTv(movie, autoPlay = true) }
        )
        recyclerRemoteResults.adapter = searchAdapter

        setupSearchInput()
        setupControlButtons()
        tryReconnectSavedTv()
        startTvDiscovery()
    }

    override fun onResume() {
        super.onResume()
        selectedTv?.let { tv ->
            lifecycleScope.launch {
                val res = TvDiscoveryManager.connectToTv(tv, clientId, Build.MODEL)
                if (res.ok) {
                    textConnectedTv.text = "🔒 Linked: ${tv.name} (${tv.host})"
                    textConnectedTv.setTextColor(0xFF34D399.toInt())
                } else {
                    textConnectedTv.text = "🔒 Locked by ${res.lockedBy.ifEmpty { "another device" }}"
                    textConnectedTv.setTextColor(0xFFFBBF24.toInt())
                }
            }
        }
        statusHandler.removeCallbacks(statusPollRunnable)
        statusHandler.post(statusPollRunnable)
    }

    override fun onPause() {
        super.onPause()
        statusHandler.removeCallbacks(statusPollRunnable)
        val tv = selectedTv
        if (tv != null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                TvDiscoveryManager.disconnectFromTv(tv, clientId)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        statusHandler.removeCallbacks(statusPollRunnable)
        searchRunnable?.let { debounceHandler.removeCallbacks(it) }
        discoveryManager?.stopDiscovery()
    }

    private fun setupSearchInput() {
        editRemoteSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (isCollapsingSearch) return
                searchRunnable?.let { debounceHandler.removeCallbacks(it) }
                searchRunnable = Runnable { performSearch() }
                debounceHandler.postDelayed(searchRunnable!!, 320L)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun performSearch() {
        val q = editRemoteSearch.text.toString().trim()
        if (q.length < 2) {
            progressRemoteSearch.visibility = View.GONE
            recyclerRemoteResults.visibility = View.GONE
            textRemoteSearchHint.text = "Type above to search & send straight to your TV"
            textRemoteSearchHint.visibility = View.VISIBLE
            searchAdapter.updateItems(emptyList())
            return
        }

        progressRemoteSearch.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val results = MovieRepository.searchMulti(q)
                progressRemoteSearch.visibility = View.GONE
                if (editRemoteSearch.text.toString().trim() != q) return@launch

                if (results.isEmpty()) {
                    recyclerRemoteResults.visibility = View.GONE
                    textRemoteSearchHint.text = "No results found for \"$q\""
                    textRemoteSearchHint.visibility = View.VISIBLE
                } else {
                    textRemoteSearchHint.visibility = View.GONE
                    searchAdapter.updateItems(results)
                    recyclerRemoteResults.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                progressRemoteSearch.visibility = View.GONE
                textRemoteSearchHint.text = "Search error: ${e.message}"
                textRemoteSearchHint.visibility = View.VISIBLE
            }
        }
    }

    private fun setupControlButtons() {
        val map = mapOf(
            R.id.btnCtrlSeekBack to "seek_back",
            R.id.btnCtrlPlayPause to "play_pause",
            R.id.btnCtrlSeekFwd to "seek_fwd",
            R.id.btnCtrlVolDown to "vol_down",
            R.id.btnCtrlMute to "vol_mute",
            R.id.btnCtrlVolUp to "vol_up",
            R.id.btnCtrlSubtitles to "subtitles",
            R.id.btnCtrlBack to "back",
            R.id.btnCtrlHome to "home",
            R.id.btnDpadUp to "dpad_up",
            R.id.btnDpadDown to "dpad_down",
            R.id.btnDpadLeft to "dpad_left",
            R.id.btnDpadRight to "dpad_right",
            R.id.btnDpadOk to "dpad_ok"
        )
        for ((id, action) in map) {
            findViewById<Button>(id).setOnClickListener {
                sendControlToTv(action)
            }
        }
    }

    private fun tryReconnectSavedTv() {
        val saved = AppPreferences.getLastTvHost(this) ?: return
        val parts = saved.split(":")
        val host = parts.getOrNull(0) ?: return
        val port = parts.getOrNull(1)?.toIntOrNull() ?: TvRemoteServer.DEFAULT_PORT
        lifecycleScope.launch {
            val tv = TvDiscoveryManager.pingTv(host, port)
            if (tv != null && selectedTv == null) {
                selectTvDevice(tv)
            }
        }
    }

    private fun startTvDiscovery() {
        discoveryManager = TvDiscoveryManager(this) { list ->
            runOnUiThread {
                discoveredDevices.clear()
                discoveredDevices.addAll(list)
                if (selectedTv == null && discoveredDevices.isNotEmpty()) {
                    selectTvDevice(discoveredDevices.first())
                }
            }
        }
        discoveryManager?.startDiscovery()
    }

    private fun selectTvDevice(tv: TvDevice) {
        val prevTv = selectedTv
        if (prevTv != null && prevTv.hostPort != tv.hostPort) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                TvDiscoveryManager.disconnectFromTv(prevTv, clientId)
            }
        }
        selectedTv = tv
        AppPreferences.setLastTvHost(this, tv.hostPort)
        lifecycleScope.launch {
            val res = TvDiscoveryManager.connectToTv(tv, clientId, Build.MODEL)
            if (res.ok) {
                textConnectedTv.text = "🔒 Linked: ${tv.name} (${tv.host})"
                textConnectedTv.setTextColor(0xFF34D399.toInt())
                refreshTvStatus()
            } else {
                textConnectedTv.text = "🔒 Locked by ${res.lockedBy.ifEmpty { "another device" }}"
                textConnectedTv.setTextColor(0xFFFBBF24.toInt())
                Toast.makeText(this@RemoteActivity, res.error, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshTvStatus() {
        val tv = selectedTv ?: return
        lifecycleScope.launch {
            val st = TvDiscoveryManager.fetchStatus(tv, clientId)
            if (st != null && st.title.isNotEmpty() && (st.state == "playing" || st.state == "details")) {
                cardNowPlaying.visibility = View.VISIBLE
                textNowPlayingBadge.text = if (st.state == "playing") "▶ NOW PLAYING ON TV" else "📋 VIEWING ON TV"
                val epStr = if (st.mediaType == "tv") " • S${st.season} E${st.episode}" else ""
                textNowPlayingTitle.text = "${st.title}$epStr"
                val timeStr = if (st.state == "playing" && st.positionSeconds > 0L) {
                    val durStr = if (st.durationSeconds > 0L) " / ${formatSec(st.durationSeconds)}" else ""
                    " • ${formatSec(st.positionSeconds)}$durStr"
                } else ""
                textNowPlayingMeta.text = "${st.serverName}$timeStr"
                if (st.state == "playing" && st.durationSeconds > 0L) {
                    val pct = ((st.positionSeconds.toDouble() / st.durationSeconds.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                    progressNowPlaying.progress = pct
                    progressNowPlaying.visibility = View.VISIBLE
                } else {
                    progressNowPlaying.visibility = View.GONE
                }
                if (st.posterUrl.isNotEmpty()) {
                    imgNowPlayingPoster.visibility = View.VISIBLE
                    imgNowPlayingPoster.load(st.posterUrl) { crossfade(true) }
                } else {
                    imgNowPlayingPoster.visibility = View.GONE
                }
            } else if (st != null) {
                cardNowPlaying.visibility = View.GONE
            }
        }
    }

    private fun formatSec(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val rem = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, rem) else String.format("%02d:%02d", m, rem)
    }

    private fun showTvSelectorDialog() {
        val options = mutableListOf<String>()
        for (d in discoveredDevices) {
            options.add("📺 ${d.name} (${d.hostPort})")
        }
        options.add("⌨️ Enter TV IP Address Manually...")

        AlertDialog.Builder(this)
            .setTitle("Select 7Reels TV on Wi-Fi")
            .setItems(options.toTypedArray()) { _, which ->
                if (which < discoveredDevices.size) {
                    selectTvDevice(discoveredDevices[which])
                } else {
                    promptManualTvIp()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptManualTvIp() {
        val input = EditText(this).apply {
            hint = "e.g. 192.168.0.108:8765"
            setText(AppPreferences.getLastTvHost(this@RemoteActivity) ?: "192.168.0.108:8765")
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Connect to TV by IP")
            .setMessage("Enter the IP shown in your TV's QR Remote popup:")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val raw = input.text.toString().trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
                val parts = raw.split(":")
                val host = parts.getOrNull(0)?.trim() ?: ""
                val port = parts.getOrNull(1)?.toIntOrNull() ?: TvRemoteServer.DEFAULT_PORT
                if (host.isEmpty()) return@setPositiveButton
                lifecycleScope.launch {
                    val tv = TvDiscoveryManager.pingTv(host, port)
                    if (tv != null) {
                        selectTvDevice(tv)
                        Toast.makeText(this@RemoteActivity, "Connected to ${tv.name}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@RemoteActivity, "Could not reach 7Reels TV at $host:$port", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun collapseSearchUi(statusMessage: String) {
        isCollapsingSearch = true
        searchRunnable?.let { debounceHandler.removeCallbacks(it) }
        editRemoteSearch.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(editRemoteSearch.windowToken, 0)
        editRemoteSearch.setText("")
        isCollapsingSearch = false
        progressRemoteSearch.visibility = View.GONE
        recyclerRemoteResults.visibility = View.GONE
        searchAdapter.updateItems(emptyList())
        textRemoteSearchHint.text = statusMessage
        textRemoteSearchHint.setTextColor(0xFF34D399.toInt())
        textRemoteSearchHint.visibility = View.VISIBLE
    }

    private fun sendMovieToTv(movie: MovieItem, autoPlay: Boolean) {
        val tv = selectedTv
        if (tv == null) {
            Toast.makeText(this, "No TV connected yet. Tap 📡 TV to connect.", Toast.LENGTH_SHORT).show()
            showTvSelectorDialog()
            return
        }
        lifecycleScope.launch {
            val res = TvDiscoveryManager.sendOpenMovie(tv, clientId, movie, autoPlay)
            if (res.ok) {
                val verb = if (autoPlay) "▶ Playing" else "📺 Opened"
                collapseSearchUi("$verb \"${movie.title}\" on TV — Use controls below")
                Toast.makeText(this@RemoteActivity, "$verb \"${movie.title}\" on TV", Toast.LENGTH_SHORT).show()
                refreshTvStatus()
            } else {
                Toast.makeText(this@RemoteActivity, res.error.ifEmpty { "Failed to send to TV" }, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun sendControlToTv(action: String) {
        val tv = selectedTv
        if (tv == null) {
            Toast.makeText(this, "No TV connected yet. Tap 📡 TV to connect.", Toast.LENGTH_SHORT).show()
            showTvSelectorDialog()
            return
        }
        lifecycleScope.launch {
            val res = TvDiscoveryManager.sendControl(tv, clientId, action)
            if (!res.ok) {
                Toast.makeText(this@RemoteActivity, res.error.ifEmpty { "TV not reachable" }, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private class RemoteSearchAdapter(
        private var items: List<MovieItem>,
        private val onOpenOnTv: (MovieItem) -> Unit,
        private val onPlayOnTv: (MovieItem) -> Unit
    ) : RecyclerView.Adapter<RemoteSearchAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val poster: ImageView = v.findViewById(R.id.imgRemotePoster)
            val title: TextView = v.findViewById(R.id.textRemoteItemTitle)
            val meta: TextView = v.findViewById(R.id.textRemoteItemMeta)
            val btnOpen: Button = v.findViewById(R.id.btnSendOpen)
            val btnPlay: Button = v.findViewById(R.id.btnSendPlay)
        }

        fun updateItems(newItems: List<MovieItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_remote_search, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            val yr = item.releaseDate.split("-").firstOrNull().orEmpty()
            val rating = if (item.voteAverage > 0) "★ ${String.format("%.1f", item.voteAverage)}" else ""
            holder.meta.text = listOf(item.mediaType.uppercase(), yr, rating).filter { it.isNotEmpty() }.joinToString("  •  ")
            holder.poster.load(item.getPosterUrl()) { crossfade(true) }
            holder.btnOpen.setOnClickListener { onOpenOnTv(item) }
            holder.btnPlay.setOnClickListener { onPlayOnTv(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
