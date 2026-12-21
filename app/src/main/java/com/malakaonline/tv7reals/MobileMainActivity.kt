package com.malakaonline.tv7reals

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch

class MobileMainActivity : AppCompatActivity() {

    private lateinit var mobileHomeScroll: ScrollView
    private lateinit var mobileSearchContainer: LinearLayout
    private lateinit var mobileDetailsScroll: ScrollView
    private lateinit var mobileLoading: ProgressBar

    private lateinit var btnMobileUpdateBadge: Button
    private lateinit var btnMobileQuickRemote: Button
    private lateinit var btnTabHome: Button
    private lateinit var btnTabSearch: Button
    private lateinit var btnTabRemote: Button

    // Home views
    private lateinit var mobileHeroBackdrop: ImageView
    private lateinit var mobileHeroTitle: TextView
    private lateinit var mobileHeroMeta: TextView
    private lateinit var btnMobileHeroOpen: Button
    private lateinit var layoutMobileContinue: LinearLayout
    private lateinit var recyclerMobileContinue: RecyclerView
    private lateinit var recyclerMobileTrending: RecyclerView
    private lateinit var recyclerMobileMovies: RecyclerView
    private lateinit var recyclerMobileTv: RecyclerView

    // Search views
    private lateinit var editMobileSearch: EditText
    private lateinit var progressMobileSearch: ProgressBar
    private lateinit var textMobileSearchHint: TextView
    private lateinit var recyclerMobileSearch: RecyclerView

    // Details views
    private lateinit var mobileDetailsBackdrop: ImageView
    private lateinit var mobileDetailsPoster: ImageView
    private lateinit var mobileDetailsTitle: TextView
    private lateinit var mobileDetailsMeta: TextView
    private lateinit var mobileDetailsGenres: TextView
    private lateinit var mobileDetailsOverview: TextView
    private lateinit var btnMobileDetailsBack: Button
    private lateinit var btnMobilePlayNow: Button
    private lateinit var btnMobileCastToTv: Button
    private lateinit var recyclerMobileServers: RecyclerView
    private lateinit var layoutMobileTvEpisodes: LinearLayout
    private lateinit var recyclerMobileSeasons: RecyclerView
    private lateinit var recyclerMobileEpisodes: RecyclerView
    private lateinit var recyclerMobileCast: RecyclerView

    private var continueAdapter: ContinueWatchingAdapter? = null
    private var trendingAdapter: TrendingCompactAdapter? = null
    private var moviesAdapter: TrendingCompactAdapter? = null
    private var tvAdapter: TrendingCompactAdapter? = null
    private var searchAdapter: MobileSearchAdapter? = null
    private var serverAdapter: ServerAdapter? = null
    private var seasonAdapter: SeasonAdapter? = null
    private var episodeAdapter: EpisodeAdapter? = null
    private var castAdapter: CastAdapter? = null

    private var heroMovie: MovieItem? = null
    private var currentDetailMovie: MovieItem? = null
    private var currentMovieDetail: MovieDetail? = null
    private var selectedServer: StreamServer = ServerConfig.AVAILABLE_SERVERS[0]
    private var selectedSeasonNum: Int = 1
    private var selectedEpisodeNum: Int = 1
    private var latestUpdateInfo: AppUpdateInfo? = null

    private val debounceHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mobile_main)

        bindViews()
        setupAdapters()
        setupListeners()
        loadCatalog()
        checkForUpdates(isManual = false)
    }

    override fun onResume() {
        super.onResume()
        refreshContinueWatching()
    }

    override fun onDestroy() {
        super.onDestroy()
        searchRunnable?.let { debounceHandler.removeCallbacks(it) }
    }

    private fun bindViews() {
        mobileHomeScroll = findViewById(R.id.mobileHomeScroll)
        mobileSearchContainer = findViewById(R.id.mobileSearchContainer)
        mobileDetailsScroll = findViewById(R.id.mobileDetailsScroll)
        mobileLoading = findViewById(R.id.mobileLoading)

        btnMobileUpdateBadge = findViewById(R.id.btnMobileUpdateBadge)
        btnMobileQuickRemote = findViewById(R.id.btnMobileQuickRemote)
        btnTabHome = findViewById(R.id.btnTabHome)
        btnTabSearch = findViewById(R.id.btnTabSearch)
        btnTabRemote = findViewById(R.id.btnTabRemote)

        mobileHeroBackdrop = findViewById(R.id.mobileHeroBackdrop)
        mobileHeroTitle = findViewById(R.id.mobileHeroTitle)
        mobileHeroMeta = findViewById(R.id.mobileHeroMeta)
        btnMobileHeroOpen = findViewById(R.id.btnMobileHeroOpen)
        layoutMobileContinue = findViewById(R.id.layoutMobileContinue)
        recyclerMobileContinue = findViewById(R.id.recyclerMobileContinue)
        recyclerMobileTrending = findViewById(R.id.recyclerMobileTrending)
        recyclerMobileMovies = findViewById(R.id.recyclerMobileMovies)
        recyclerMobileTv = findViewById(R.id.recyclerMobileTv)

        editMobileSearch = findViewById(R.id.editMobileSearch)
        progressMobileSearch = findViewById(R.id.progressMobileSearch)
        textMobileSearchHint = findViewById(R.id.textMobileSearchHint)
        recyclerMobileSearch = findViewById(R.id.recyclerMobileSearch)

        mobileDetailsBackdrop = findViewById(R.id.mobileDetailsBackdrop)
        mobileDetailsPoster = findViewById(R.id.mobileDetailsPoster)
        mobileDetailsTitle = findViewById(R.id.mobileDetailsTitle)
        mobileDetailsMeta = findViewById(R.id.mobileDetailsMeta)
        mobileDetailsGenres = findViewById(R.id.mobileDetailsGenres)
        mobileDetailsOverview = findViewById(R.id.mobileDetailsOverview)
        btnMobileDetailsBack = findViewById(R.id.btnMobileDetailsBack)
        btnMobilePlayNow = findViewById(R.id.btnMobilePlayNow)
        btnMobileCastToTv = findViewById(R.id.btnMobileCastToTv)
        recyclerMobileServers = findViewById(R.id.recyclerMobileServers)
        layoutMobileTvEpisodes = findViewById(R.id.layoutMobileTvEpisodes)
        recyclerMobileSeasons = findViewById(R.id.recyclerMobileSeasons)
        recyclerMobileEpisodes = findViewById(R.id.recyclerMobileEpisodes)
        recyclerMobileCast = findViewById(R.id.recyclerMobileCast)
    }

    private fun setupAdapters() {
        recyclerMobileContinue.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        continueAdapter = ContinueWatchingAdapter(
            emptyList(),
            onItemFocused = {},
            onItemClick = { item -> promptResumeOrStart(item.toMovieItem(), item) }
        )
        recyclerMobileContinue.adapter = continueAdapter

        recyclerMobileTrending.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        trendingAdapter = TrendingCompactAdapter(emptyList(), onItemFocused = {}, onItemClick = { openDetails(it) })
        recyclerMobileTrending.adapter = trendingAdapter

        recyclerMobileMovies.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        moviesAdapter = TrendingCompactAdapter(emptyList(), onItemFocused = {}, onItemClick = { openDetails(it) })
        recyclerMobileMovies.adapter = moviesAdapter

        recyclerMobileTv.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        tvAdapter = TrendingCompactAdapter(emptyList(), onItemFocused = {}, onItemClick = { openDetails(it) })
        recyclerMobileTv.adapter = tvAdapter

        recyclerMobileSearch.layoutManager = LinearLayoutManager(this)
        searchAdapter = MobileSearchAdapter(
            emptyList(),
            onWatch = { openDetails(it) },
            onCastToTv = { castMovieToPairedTv(it, autoPlay = false) }
        )
        recyclerMobileSearch.adapter = searchAdapter

        recyclerMobileServers.layoutManager = GridLayoutManager(this, 3)
        serverAdapter = ServerAdapter(ServerConfig.AVAILABLE_SERVERS) { server ->
            selectedServer = server
            serverAdapter?.setActiveServer(server.id)
        }
        recyclerMobileServers.adapter = serverAdapter

        recyclerMobileSeasons.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        seasonAdapter = SeasonAdapter(emptyList()) { season ->
            selectedSeasonNum = season.seasonNumber
            seasonAdapter?.setActiveSeason(season.seasonNumber)
            currentDetailMovie?.let { loadSeasonEpisodes(it.id, season.seasonNumber) }
        }
        recyclerMobileSeasons.adapter = seasonAdapter

        recyclerMobileEpisodes.layoutManager = LinearLayoutManager(this)
        episodeAdapter = EpisodeAdapter(emptyList()) { ep ->
            selectedEpisodeNum = ep.episodeNumber
            episodeAdapter?.setActiveEpisode(ep.episodeNumber)
            playCurrentSelection()
        }
        recyclerMobileEpisodes.adapter = episodeAdapter

        recyclerMobileCast.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        castAdapter = CastAdapter(emptyList())
        recyclerMobileCast.adapter = castAdapter
    }

    private fun setupListeners() {
        btnMobileQuickRemote.setOnClickListener { startActivity(Intent(this, RemoteActivity::class.java)) }
        btnTabRemote.setOnClickListener { startActivity(Intent(this, RemoteActivity::class.java)) }
        btnMobileUpdateBadge.setOnClickListener { showUpdateDialog(latestUpdateInfo, isManualClick = true) }

        btnTabHome.setOnClickListener { showTab(isSearch = false) }
        btnTabSearch.setOnClickListener { showTab(isSearch = true) }

        btnMobileHeroOpen.setOnClickListener { heroMovie?.let { openDetails(it) } }
        btnMobileDetailsBack.setOnClickListener { closeDetails() }
        btnMobilePlayNow.setOnClickListener { playCurrentSelection() }
        btnMobileCastToTv.setOnClickListener { currentDetailMovie?.let { castMovieToPairedTv(it, autoPlay = false) } }

        editMobileSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchRunnable?.let { debounceHandler.removeCallbacks(it) }
                searchRunnable = Runnable { performSearch() }
                debounceHandler.postDelayed(searchRunnable!!, 320L)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    mobileDetailsScroll.visibility == View.VISIBLE -> closeDetails()
                    mobileSearchContainer.visibility == View.VISIBLE -> showTab(isSearch = false)
                    else -> finish()
                }
            }
        })
    }

    private fun showTab(isSearch: Boolean) {
        mobileDetailsScroll.visibility = View.GONE
        if (isSearch) {
            mobileHomeScroll.visibility = View.GONE
            mobileSearchContainer.visibility = View.VISIBLE
            btnTabSearch.setTextColor(0xFF34D399.toInt())
            btnTabHome.setTextColor(0xFFFFFFFF.toInt())
            editMobileSearch.requestFocus()
        } else {
            mobileSearchContainer.visibility = View.GONE
            mobileHomeScroll.visibility = View.VISIBLE
            btnTabHome.setTextColor(0xFF34D399.toInt())
            btnTabSearch.setTextColor(0xFFFFFFFF.toInt())
        }
    }

    private fun loadCatalog() {
        mobileLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val movies = MovieRepository.getTrendingMovies(pages = 2)
                val tvShows = MovieRepository.getTrendingTv(pages = 2)
                val combined = (movies + tvShows).shuffled()

                heroMovie = movies.firstOrNull() ?: tvShows.firstOrNull()
                heroMovie?.let { h ->
                    mobileHeroTitle.text = h.title
                    val yr = h.releaseDate.split("-").firstOrNull().orEmpty()
                    val rating = if (h.voteAverage > 0) "★ ${String.format("%.1f", h.voteAverage)}  •  " else ""
                    mobileHeroMeta.text = "$rating$yr  •  ${h.mediaType.uppercase()}"
                    mobileHeroBackdrop.load(h.getBackdropUrl()) { crossfade(true) }
                }

                trendingAdapter?.updateItems(combined.take(20))
                moviesAdapter?.updateItems(movies)
                tvAdapter?.updateItems(tvShows)
                refreshContinueWatching()
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                mobileLoading.visibility = View.GONE
            }
        }
    }

    private fun refreshContinueWatching() {
        val history = WatchHistoryManager.getHistory(this)
        if (history.isNotEmpty()) {
            continueAdapter?.updateItems(history)
            layoutMobileContinue.visibility = View.VISIBLE
        } else {
            layoutMobileContinue.visibility = View.GONE
        }
    }

    private fun performSearch() {
        val q = editMobileSearch.text.toString().trim()
        if (q.length < 2) {
            progressMobileSearch.visibility = View.GONE
            recyclerMobileSearch.visibility = View.GONE
            textMobileSearchHint.text = "Type at least 2 letters for instant results"
            textMobileSearchHint.visibility = View.VISIBLE
            searchAdapter?.updateItems(emptyList())
            return
        }
        progressMobileSearch.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val results = MovieRepository.searchMulti(q)
                progressMobileSearch.visibility = View.GONE
                if (editMobileSearch.text.toString().trim() != q) return@launch
                if (results.isEmpty()) {
                    recyclerMobileSearch.visibility = View.GONE
                    textMobileSearchHint.text = "No results for \"$q\""
                    textMobileSearchHint.visibility = View.VISIBLE
                } else {
                    textMobileSearchHint.visibility = View.GONE
                    searchAdapter?.updateItems(results)
                    recyclerMobileSearch.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                progressMobileSearch.visibility = View.GONE
                textMobileSearchHint.text = "Search error: ${e.message}"
                textMobileSearchHint.visibility = View.VISIBLE
            }
        }
    }

    private fun openDetails(item: MovieItem) {
        currentDetailMovie = item
        currentMovieDetail = null
        selectedServer = ServerConfig.AVAILABLE_SERVERS[0]
        serverAdapter?.setActiveServer(selectedServer.id)
        selectedSeasonNum = 1
        selectedEpisodeNum = 1

        mobileDetailsScroll.visibility = View.VISIBLE
        mobileDetailsScroll.scrollTo(0, 0)
        mobileDetailsTitle.text = item.title
        val yr = item.releaseDate.split("-").firstOrNull().orEmpty()
        val rating = if (item.voteAverage > 0) "★ ${String.format("%.1f", item.voteAverage)}  •  " else ""
        mobileDetailsMeta.text = "$rating$yr  •  ${item.mediaType.uppercase()}"
        mobileDetailsGenres.text = ""
        mobileDetailsOverview.text = item.overview.ifEmpty { "High definition stream available on 7Reels." }
        mobileDetailsPoster.load(item.getPosterUrl()) { crossfade(true) }
        mobileDetailsBackdrop.load(item.getBackdropUrl()) { crossfade(true) }
        layoutMobileTvEpisodes.visibility = if (item.mediaType == "tv") View.VISIBLE else View.GONE
        castAdapter?.updateItems(emptyList())

        lifecycleScope.launch {
            try {
                val detail = MovieRepository.getMovieDetails(item.id, item.mediaType)
                if (detail != null) {
                    currentMovieDetail = detail
                    val runtimeStr = detail.getFormattedRuntime().takeIf { it.isNotEmpty() }?.let { "  •  $it" } ?: ""
                    mobileDetailsMeta.text = "$rating$yr  •  ${detail.mediaType.uppercase()}$runtimeStr"
                    if (detail.genres.isNotEmpty()) {
                        mobileDetailsGenres.text = "Genres: " + detail.genres.joinToString(", ")
                    }
                    if (detail.overview.isNotEmpty()) {
                        mobileDetailsOverview.text = detail.overview
                    }
                    castAdapter?.updateItems(detail.cast)
                    if (item.mediaType == "tv") {
                        val validSeasons = detail.seasons.filter { it.seasonNumber > 0 }.ifEmpty { detail.seasons }
                        seasonAdapter?.updateSeasons(validSeasons, selectedSeason = 1)
                        loadSeasonEpisodes(item.id, 1)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun closeDetails() {
        mobileDetailsScroll.visibility = View.GONE
        refreshContinueWatching()
    }

    private fun loadSeasonEpisodes(tvId: Long, seasonNum: Int) {
        lifecycleScope.launch {
            try {
                val eps = MovieRepository.getSeasonEpisodes(tvId, seasonNum)
                if (eps.isNotEmpty()) {
                    episodeAdapter?.updateEpisodes(eps, selectedEpisode = 1)
                    selectedEpisodeNum = eps.first().episodeNumber
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun playCurrentSelection() {
        val movie = currentDetailMovie ?: return
        val history = WatchHistoryManager.getProgress(this, movie.id, movie.mediaType, selectedSeasonNum, selectedEpisodeNum)
        if (history != null && history.positionSeconds > 15L && (history.durationSeconds == 0L || history.positionSeconds < history.durationSeconds - 60L)) {
            promptResumeOrStart(movie, history)
        } else {
            launchLandscapePlayer(movie, selectedSeasonNum, selectedEpisodeNum, resumeAt = 0L)
        }
    }

    private fun promptResumeOrStart(movie: MovieItem, history: WatchHistoryItem) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_resume_prompt, null)
        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        dialogView.findViewById<TextView>(R.id.textResumeTitle).text = history.title
        dialogView.findViewById<TextView>(R.id.textResumeSubtitle).text =
            "You left off at ${history.getFormattedPosition()} (${history.getProgressPercent()}%)."
        dialogView.findViewById<ProgressBar>(R.id.progressResume).progress = history.getProgressPercent()
        val btnResume = dialogView.findViewById<Button>(R.id.btnResumePlay)
        val btnStartOver = dialogView.findViewById<Button>(R.id.btnResumeStartOver)
        btnResume.text = "⏩ Resume at ${history.getFormattedPosition()}"
        btnResume.setOnClickListener {
            dialog.dismiss()
            launchLandscapePlayer(movie, history.season, history.episode, resumeAt = history.positionSeconds)
        }
        btnStartOver.setOnClickListener {
            dialog.dismiss()
            launchLandscapePlayer(movie, history.season, history.episode, resumeAt = 0L)
        }
        dialog.show()
    }

    private fun launchLandscapePlayer(movie: MovieItem, season: Int, episode: Int, resumeAt: Long) {
        val baseUrl = ServerConfig.getStreamUrl(selectedServer.id, movie.id, movie.mediaType, season, episode)
        val sep = if (baseUrl.contains("?")) "&" else "?"
        val finalUrl = if (resumeAt > 0L) "$baseUrl${sep}startAt=$resumeAt&startTime=$resumeAt&t=$resumeAt#t=$resumeAt" else baseUrl
        val dur = currentMovieDetail?.takeIf { it.id == movie.id }?.runtime?.takeIf { it > 0 }?.toLong()?.times(60L) ?: 7200L

        val intent = Intent(this, MobilePlayerActivity::class.java).apply {
            putExtra(MobilePlayerActivity.EXTRA_URL, finalUrl)
            putExtra(MobilePlayerActivity.EXTRA_TMDB_ID, movie.id)
            putExtra(MobilePlayerActivity.EXTRA_MEDIA_TYPE, movie.mediaType)
            putExtra(MobilePlayerActivity.EXTRA_TITLE, movie.title)
            putExtra(MobilePlayerActivity.EXTRA_POSTER, movie.posterPath)
            putExtra(MobilePlayerActivity.EXTRA_BACKDROP, movie.backdropPath)
            putExtra(MobilePlayerActivity.EXTRA_SEASON, season)
            putExtra(MobilePlayerActivity.EXTRA_EPISODE, episode)
            putExtra(MobilePlayerActivity.EXTRA_RESUME_AT, resumeAt)
            putExtra(MobilePlayerActivity.EXTRA_DURATION, dur)
        }
        startActivity(intent)
    }

    private fun castMovieToPairedTv(movie: MovieItem, autoPlay: Boolean) {
        val paired = AppPreferences.getPairedTv(this)
        if (paired == null) {
            Toast.makeText(this, "Pair your TV first in 📱 TV Remote", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, RemoteActivity::class.java))
            return
        }
        val parts = paired.hostPort.split(":")
        val host = parts.getOrNull(0) ?: return
        val port = parts.getOrNull(1)?.toIntOrNull() ?: TvRemoteServer.DEFAULT_PORT
        val clientId = AppPreferences.getOrCreateClientId(this)
        val tv = TvDevice(paired.name, host, port, paired.tvId)
        lifecycleScope.launch {
            val res = TvDiscoveryManager.sendOpenMovie(tv, clientId, movie, autoPlay)
            if (res.ok) {
                Toast.makeText(this@MobileMainActivity, "📺 Sent \"${movie.title}\" to ${paired.name}", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this@MobileMainActivity, RemoteActivity::class.java))
            } else {
                Toast.makeText(this@MobileMainActivity, res.error.ifEmpty { "Could not reach TV" }, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun checkForUpdates(isManual: Boolean) {
        lifecycleScope.launch {
            val update = UpdateManager.checkLatestUpdate(this@MobileMainActivity)
            latestUpdateInfo = update
            if (update != null && update.isNewer) {
                btnMobileUpdateBadge.visibility = View.VISIBLE
                val ignored = AppPreferences.getIgnoredUpdateVersion(this@MobileMainActivity)
                val isIgnored = ignored != null && !UpdateManager.isVersionNewer(update.latestVersion, ignored)
                if (!isIgnored || isManual) {
                    showUpdateDialog(update, isManualClick = isManual)
                }
            } else {
                btnMobileUpdateBadge.visibility = View.GONE
            }
        }
    }

    private fun showUpdateDialog(updateInfo: AppUpdateInfo?, isManualClick: Boolean) {
        if (updateInfo == null || !updateInfo.isNewer) {
            if (isManualClick) Toast.makeText(this, "✓ You're up to date!", Toast.LENGTH_SHORT).show()
            return
        }
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_update_available, null)
        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        val currentVer = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "1.3.0" }
        dialogView.findViewById<TextView>(R.id.textUpdateTitle).text = updateInfo.releaseTitle.ifEmpty { "New Update Available!" }
        dialogView.findViewById<TextView>(R.id.textUpdateVersionInfo).text = "Version v${updateInfo.latestVersion} available (Current: v$currentVer)."
        dialogView.findViewById<TextView>(R.id.textUpdateReleaseNotes).text = updateInfo.releaseNotes
        dialogView.findViewById<Button>(R.id.btnUpdateIgnore).setOnClickListener {
            AppPreferences.setIgnoredUpdateVersion(this, updateInfo.latestVersion)
            dialog.dismiss()
        }
        dialogView.findViewById<Button>(R.id.btnUpdateDownload).setOnClickListener {
            dialog.dismiss()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateInfo.downloadUrl)))
            } catch (_: Exception) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateInfo.htmlUrl)))
            }
        }
        dialog.show()
    }

    private class MobileSearchAdapter(
        private var items: List<MovieItem>,
        private val onWatch: (MovieItem) -> Unit,
        private val onCastToTv: (MovieItem) -> Unit
    ) : RecyclerView.Adapter<MobileSearchAdapter.VH>() {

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
            holder.btnOpen.text = "▶ Watch"
            holder.btnPlay.text = "📺 Send to TV"
            holder.itemView.setOnClickListener { onWatch(item) }
            holder.btnOpen.setOnClickListener { onWatch(item) }
            holder.btnPlay.setOnClickListener { onCastToTv(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
