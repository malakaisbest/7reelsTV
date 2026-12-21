package com.malakaonline.tv7reals

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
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

    private val qrScannerLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents?.trim()
        if (!raw.isNullOrEmpty()) {
            handleScannedTvQr(raw)
        }
    }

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
        btnSelectTv.setOnClickListener { launchQrScanner() }
        textConnectedTv.setOnClickListener { showTvSelectorDialog() }
        btnOpenLandscapeApp.setOnClickListener {
            if (!BuildConfig.IS_TV_FLAVOR) {
                finish()
            } else {
                val intent = Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_STAY_IN_LANDSCAPE, true)
                }
                startActivity(intent)
            }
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
                    textConnectedTv.text = "🔒 Paired: ${tv.name} (${tv.host})"
                    textConnectedTv.setTextColor(0xFF34D399.toInt())
                } else if (res.pairRequired) {
                    AppPreferences.clearPairedTv(this@RemoteActivity)
                    selectedTv = null
                    cardNowPlaying.visibility = View.GONE
                    textConnectedTv.text = "📷 TV forgot this phone — Tap Scan QR"
                    textConnectedTv.setTextColor(0xFFF87171.toInt())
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

    private fun launchQrScanner() {
        val options = ScanOptions().apply {
            setCaptureActivity(PortraitCaptureActivity::class.java)
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan the QR code shown on your 7Reels TV")
            setBeepEnabled(true)
            setOrientationLocked(true)
            setBarcodeImageEnabled(false)
        }
        qrScannerLauncher.launch(options)
    }

    private fun handleScannedTvQr(rawQr: String) {
        try {
            val uri = Uri.parse(rawQr)
            val host = uri.host
            val port = if (uri.port > 0) uri.port else TvRemoteServer.DEFAULT_PORT
            val pairToken = uri.getQueryParameter("pair")?.trim().orEmpty()
            if (host.isNullOrBlank() || pairToken.isEmpty()) {
                Toast.makeText(this, "Invalid 7Reels TV QR code", Toast.LENGTH_LONG).show()
                return
            }

            textConnectedTv.text = "🔄 Pairing with $host..."
            textConnectedTv.setTextColor(0xFFFBBF24.toInt())

            // Unpair any previous TV connection first
            val oldTv = selectedTv
            val oldSaved = AppPreferences.getPairedTv(this)
            if (oldTv != null && oldTv.host != host) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    TvDiscoveryManager.unpairFromTv(oldTv, clientId)
                }
            } else if (oldSaved != null && !oldSaved.hostPort.startsWith("$host:")) {
                val pParts = oldSaved.hostPort.split(":")
                val oHost = pParts.getOrNull(0).orEmpty()
                val oPort = pParts.getOrNull(1)?.toIntOrNull() ?: TvRemoteServer.DEFAULT_PORT
                if (oHost.isNotEmpty()) {
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        TvDiscoveryManager.unpairFromTv(TvDevice(oldSaved.name, oHost, oPort, oldSaved.tvId), clientId)
                    }
                }
            }

            lifecycleScope.launch {
                val pinged = TvDiscoveryManager.pingTv(host, port)
                val targetTv = pinged ?: TvDevice("7Reels TV", host, port)
                val res = TvDiscoveryManager.pairWithTv(targetTv, clientId, Build.MODEL, pairToken)
                if (res.ok) {
                    val resolvedId = res.tvId.ifEmpty { targetTv.tvId }
                    val pairedTv = targetTv.copy(tvId = resolvedId)
                    selectedTv = pairedTv
                    AppPreferences.savePairedTv(this@RemoteActivity, resolvedId, pairedTv.name, pairedTv.hostPort)
                    textConnectedTv.text = "🔒 Paired: ${pairedTv.name} (${pairedTv.host})"
                    textConnectedTv.setTextColor(0xFF34D399.toInt())
                    Toast.makeText(this@RemoteActivity, "✅ Paired with ${pairedTv.name}! Auto-connects next time.", Toast.LENGTH_LONG).show()
                    refreshTvStatus()
                } else {
                    textConnectedTv.text = "📷 Pairing failed — Tap Scan QR again"
                    textConnectedTv.setTextColor(0xFFF87171.toInt())
                    Toast.makeText(this@RemoteActivity, res.error.ifEmpty { "QR expired or TV unreachable. Make sure both are on same Wi-Fi." }, Toast.LENGTH_LONG).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not read TV QR code", Toast.LENGTH_LONG).show()
        }
    }

    private fun tryReconnectSavedTv() {
        val paired = AppPreferences.getPairedTv(this)
        if (paired == null) {
            textConnectedTv.text = "📷 Not paired — Tap 'Scan QR' to link TV"
            textConnectedTv.setTextColor(0xFFFBBF24.toInt())
            return
        }
        val parts = paired.hostPort.split(":")
        val host = parts.getOrNull(0) ?: return
        val port = parts.getOrNull(1)?.toIntOrNull() ?: TvRemoteServer.DEFAULT_PORT
        lifecycleScope.launch {
            val tv = TvDiscoveryManager.pingTv(host, port)
            if (tv != null && selectedTv == null) {
                if (tv.tvId.isEmpty() || tv.tvId == paired.tvId) {
                    selectTvDevice(tv)
                }
            }
        }
    }

    private fun startTvDiscovery() {
        discoveryManager = TvDiscoveryManager(this) { list ->
            runOnUiThread {
                discoveredDevices.clear()
                discoveredDevices.addAll(list)
                val paired = AppPreferences.getPairedTv(this)
                if (selectedTv == null && discoveredDevices.isNotEmpty() && paired != null) {
                    // Auto-reconnect if discovered TV matches our saved paired TV
                    lifecycleScope.launch {
                        for (d in discoveredDevices) {
                            val pinged = TvDiscoveryManager.pingTv(d.host, d.port)
                            if (pinged != null && pinged.tvId == paired.tvId) {
                                selectTvDevice(pinged)
                                break
                            }
                        }
                    }
                } else if (selectedTv == null && paired == null && discoveredDevices.isNotEmpty()) {
                    textConnectedTv.text = "📡 Found ${discoveredDevices.first().name} — Tap 📡 TV to pair"
                    textConnectedTv.setTextColor(0xFFFBBF24.toInt())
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
        lifecycleScope.launch {
            val res = TvDiscoveryManager.connectToTv(tv, clientId, Build.MODEL)
            if (res.ok) {
                val resolvedId = res.tvId.ifEmpty { tv.tvId }
                val updatedTv = tv.copy(tvId = resolvedId)
                selectedTv = updatedTv
                if (resolvedId.isNotEmpty()) {
                    AppPreferences.savePairedTv(this@RemoteActivity, resolvedId, updatedTv.name, updatedTv.hostPort)
                }
                textConnectedTv.text = "🔒 Paired: ${updatedTv.name} (${updatedTv.host})"
                textConnectedTv.setTextColor(0xFF34D399.toInt())
                refreshTvStatus()
            } else if (res.pairRequired) {
                AppPreferences.clearPairedTv(this@RemoteActivity)
                selectedTv = null
                cardNowPlaying.visibility = View.GONE
                textConnectedTv.text = "📷 Pairing required — Tap Scan QR"
                textConnectedTv.setTextColor(0xFFFBBF24.toInt())
                Toast.makeText(this@RemoteActivity, "Scan the QR code on your TV to pair", Toast.LENGTH_LONG).show()
                launchQrScanner()
            } else {
                selectedTv = tv
                textConnectedTv.text = "🔒 Locked by ${res.lockedBy.ifEmpty { "another device" }}"
                textConnectedTv.setTextColor(0xFFFBBF24.toInt())
                Toast.makeText(this@RemoteActivity, res.error, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun promptPairingCode(tv: TvDevice) {
        val input = EditText(this).apply {
            hint = "Enter 6-digit code shown on TV"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("🔑 Pair with ${tv.name}")
            .setMessage("Open '📱 Remote' on your TV and enter the 6-digit Pair Code shown below the QR:")
            .setView(input)
            .setPositiveButton("Pair & Save") { _, _ ->
                val code = input.text.toString().trim().replace(" ", "")
                if (code.length < 4) {
                    Toast.makeText(this, "Enter the 6-digit pairing code from TV", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val res = TvDiscoveryManager.pairWithTv(tv, clientId, Build.MODEL, code)
                    if (res.ok) {
                        val resolvedId = res.tvId.ifEmpty { tv.tvId }
                        val pairedTv = tv.copy(tvId = resolvedId)
                        selectedTv = pairedTv
                        AppPreferences.savePairedTv(this@RemoteActivity, resolvedId, pairedTv.name, pairedTv.hostPort)
                        textConnectedTv.text = "🔒 Paired: ${pairedTv.name} (${pairedTv.host})"
                        textConnectedTv.setTextColor(0xFF34D399.toInt())
                        Toast.makeText(this@RemoteActivity, "✅ Paired & saved! Auto-connects next time.", Toast.LENGTH_LONG).show()
                        refreshTvStatus()
                    } else {
                        Toast.makeText(this@RemoteActivity, res.error.ifEmpty { "Invalid pairing code" }, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun forgetPairedTv() {
        val tv = selectedTv
        val saved = AppPreferences.getPairedTv(this)
        AppPreferences.clearPairedTv(this)
        selectedTv = null
        cardNowPlaying.visibility = View.GONE
        textConnectedTv.text = "🔓 TV forgotten — Tap 📡 TV to pair again"
        textConnectedTv.setTextColor(0xFFF87171.toInt())

        if (tv != null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                TvDiscoveryManager.unpairFromTv(tv, clientId)
            }
        } else if (saved != null) {
            val parts = saved.hostPort.split(":")
            val host = parts.getOrNull(0) ?: ""
            val port = parts.getOrNull(1)?.toIntOrNull() ?: TvRemoteServer.DEFAULT_PORT
            if (host.isNotEmpty()) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    TvDiscoveryManager.unpairFromTv(TvDevice(saved.name, host, port, saved.tvId), clientId)
                }
            }
        }
        Toast.makeText(this, "🗑️ TV forgotten. Re-pairing will be required next time.", Toast.LENGTH_LONG).show()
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
        options.add("📷 Scan TV QR Code to Pair")
        val hasPaired = selectedTv != null || AppPreferences.getPairedTv(this) != null
        val forgetIdx = if (hasPaired) options.size else -1
        if (hasPaired) {
            options.add("🗑️ Forget Paired TV")
        }

        AlertDialog.Builder(this)
            .setTitle("7Reels TV Connection")
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> launchQrScanner()
                    forgetIdx -> forgetPairedTv()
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
