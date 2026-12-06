package com.pedromoviepr.app.player

import com.pedromoviepr.app.ui.capFontScale
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import coil.load
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.exoplayer.DefaultLoadControl
import com.pedromoviepr.app.torrent.TorrentEngine
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.DEFAULT_UA
import com.pedromoviepr.app.data.HistoryEntry
import com.pedromoviepr.app.data.ItemKind
import com.pedromoviepr.app.data.MediaEntry
import com.pedromoviepr.app.data.Net
import com.pedromoviepr.app.data.OpenSubtitles
import com.pedromoviepr.app.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        private var pendingQueue: List<MediaEntry> = emptyList()
        private var pendingAlternates: List<MediaEntry> = emptyList()

        /** [alternates]: otros torrents del mismo título por si el primero no arranca. */
        fun start(ctx: Context, items: List<MediaEntry>, index: Int, startPos: Long = -1L, alternates: List<MediaEntry> = emptyList()) {
            pendingQueue = items
            pendingAlternates = alternates
            ctx.startActivity(
                Intent(ctx, PlayerActivity::class.java)
                    .putExtra("index", index)
                    .putExtra("start", startPos)
            )
        }

        private val SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    }

    private lateinit var player: ExoPlayer
    private lateinit var trackSelector: DefaultTrackSelector
    private lateinit var httpFactory: DefaultHttpDataSource.Factory

    private lateinit var playerView: PlayerView
    private lateinit var subtitleView: SubtitleView
    private lateinit var controls: View
    private lateinit var touchLayer: View
    private lateinit var bufferingBox: View
    private lateinit var speedText: TextView
    private lateinit var torrentBox: View
    private lateinit var torrentProgress: android.widget.ProgressBar
    private lateinit var torrentPercent: TextView
    private lateinit var torrentStats: TextView
    private lateinit var torrentHint: TextView
    private lateinit var btnTorrentNext: View
    private val steps = arrayOfNulls<TextView>(3)
    private var prepStarted = 0L
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var liveBadge: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnPrev: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var btnRew: ImageButton
    private lateinit var btnFwd: ImageButton
    private lateinit var seekRow: View
    private lateinit var seek: SeekBar
    private lateinit var timePos: TextView
    private lateinit var timeDur: TextView
    private lateinit var btnLang: TextView
    private lateinit var btnSubs: TextView
    private lateinit var btnSpeed: TextView
    private lateinit var btnQuality: TextView
    private lateinit var btnAspect: TextView
    private lateinit var btnList: TextView
    private lateinit var btnMore: TextView
    private lateinit var osd: TextView

    private var items: MutableList<MediaEntry> = mutableListOf()
    private var index = 0
    private val current: MediaEntry get() = items[index]

    private val handler = Handler(Looper.getMainLooper())
    private val cueToken = Any()
    private val bytes = AtomicLong(0)
    private var lastBytes = 0L
    private var ticks = 0

    private var externalCues: List<SubCue>? = null
    private var shownCue: SubCue? = null
    private var subDelay = 0L
    private var speed = 1f
    private var resizeIdx = 0
    private var userSeeking = false
    private var lastSeekMax = -1
    private var altTried = false
    private var torrentJob: Job? = null
    private var alternates: MutableList<MediaEntry> = mutableListOf()
    private var autoSubsDone = false

    private val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Ajustar",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Estirar",
    )

    // Cuenta los bytes que llegan de la red para mostrar la velocidad de descarga.
    private val counter = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork) bytes.addAndGet(bytesTransferred.toLong())
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSubtitleFrom { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: "" }
    }

    // ------------------------------------------------------------------ ciclo de vida

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.capFontScale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
        bindViews()

        items = pendingQueue.toMutableList()
        alternates = pendingAlternates.toMutableList()
        pendingAlternates = emptyList()
        index = intent.getIntExtra("index", 0)
        val startPos = intent.getLongExtra("start", -1L)
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data != null) {
            items = mutableListOf(
                MediaEntry(key = data.toString(), title = data.lastPathSegment ?: "Video", url = data.toString(), kind = ItemKind.MOVIE)
            )
            index = 0
        }
        if (items.isEmpty()) {
            finish(); return
        }
        index = index.coerceIn(0, items.size - 1)

        buildPlayer()
        setupControls()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (controls.visibility == View.VISIBLE && player.isPlaying) hideControls() else finish()
            }
        })
        play(index, startPos)
    }

    override fun onStart() {
        super.onStart()
        if (::player.isInitialized) {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized) {
            saveProgress()
            player.pause()
        }
        handler.removeCallbacks(tick)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        torrentJob?.cancel()
        if (::player.isInitialized) player.release()
        if (items.any { it.torrent != null }) TorrentEngine.stop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    private fun hideSystemUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).let {
            it.hide(WindowInsetsCompat.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun bindViews() {
        playerView = findViewById(R.id.playerView)
        subtitleView = findViewById(R.id.subtitles)
        controls = findViewById(R.id.controls)
        touchLayer = findViewById(R.id.touchLayer)
        bufferingBox = findViewById(R.id.bufferingBox)
        speedText = findViewById(R.id.speedText)
        torrentBox = findViewById(R.id.torrentBox)
        torrentProgress = findViewById(R.id.torrentProgress)
        torrentPercent = findViewById(R.id.torrentPercent)
        torrentStats = findViewById(R.id.torrentStats)
        torrentHint = findViewById(R.id.torrentHint)
        btnTorrentNext = findViewById(R.id.btnTorrentNext)
        steps[0] = findViewById(R.id.step1)
        steps[1] = findViewById(R.id.step2)
        steps[2] = findViewById(R.id.step3)
        btnTorrentNext.setOnClickListener { if (!tryNextAlternate(-1L, "Cambiando de torrent…")) showOsd("No hay más torrents para probar") }
        findViewById<View>(R.id.btnTorrentCancel).setOnClickListener { finish() }
        titleText = findViewById(R.id.title)
        subtitleText = findViewById(R.id.subtitle)
        liveBadge = findViewById(R.id.liveBadge)
        btnPlay = findViewById(R.id.btnPlay)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnRew = findViewById(R.id.btnRew)
        btnFwd = findViewById(R.id.btnFwd)
        seekRow = findViewById(R.id.seekRow)
        seek = findViewById(R.id.seek)
        timePos = findViewById(R.id.timePos)
        timeDur = findViewById(R.id.timeDur)
        btnLang = findViewById(R.id.btnLang)
        btnSubs = findViewById(R.id.btnSubs)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnQuality = findViewById(R.id.btnQuality)
        btnAspect = findViewById(R.id.btnAspect)
        btnList = findViewById(R.id.btnList)
        btnMore = findViewById(R.id.btnMore)
        osd = findViewById(R.id.osd)

        subtitleView.setStyle(
            CaptionStyleCompat(
                Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null
            )
        )
        subtitleView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.15f)
    }

    // ------------------------------------------------------------------ player

    private fun buildPlayer() {
        httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(60_000)
            .setTransferListener(counter)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        trackSelector = DefaultTrackSelector(this)
        val params = trackSelector.buildUponParameters()
            .setPreferredTextLanguage(Store.subtitleLanguage)
        Store.audioLanguage?.let { params.setPreferredAudioLanguage(it) }
        trackSelector.setParameters(params)

        val renderers = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        // Más colchón de video: menos pausas cuando la red (o el torrent) va a tirones.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setRenderersFactory(renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setTrackSelector(trackSelector)
            .build()

        playerView.player = player
        playerView.subtitleView?.visibility = View.GONE
        player.addListener(listener)
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            bufferingBox.visibility = if (playbackState == Player.STATE_BUFFERING || torrentJob?.isActive == true) View.VISIBLE else View.GONE
            if (playbackState == Player.STATE_READY) altTried = false
            if (playbackState == Player.STATE_ENDED) onEnded()
            updatePlayButton()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayButton()
            if (isPlaying) scheduleHide() else showControls(keepFocus = true)
        }

        override fun onTracksChanged(tracks: Tracks) {
            updateTrackButtons()
            maybeAutoSubtitles(tracks)
        }

        override fun onCues(cueGroup: CueGroup) {
            if (externalCues != null) return
            val cues = cueGroup.cues
            if (subDelay <= 0) {
                subtitleView.setCues(cues)
            } else {
                handler.postAtTime({ if (externalCues == null) subtitleView.setCues(cues) }, cueToken, SystemClock.uptimeMillis() + subDelay)
            }
        }

        override fun onPlayerError(error: PlaybackException) = handleError(error)
    }

    private fun play(i: Int, startPos: Long = -1L) {
        saveProgress()
        index = i
        val item = current

        externalCues = null
        shownCue = null
        handler.removeCallbacksAndMessages(cueToken)
        subtitleView.setCues(emptyList())
        subDelay = Store.subtitleDelay(item.key)

        titleText.text = item.title
        subtitleText.text = item.group
        liveBadge.visibility = if (item.kind == ItemKind.LIVE) View.VISIBLE else View.GONE

        val headers = HashMap<String, String>()
        headers["User-Agent"] = item.userAgent ?: DEFAULT_UA
        item.referer?.let { ref ->
            headers["Referer"] = ref
            runCatching { Uri.parse(ref) }.getOrNull()?.let { u ->
                if (u.scheme != null && u.host != null) headers["Origin"] = "${u.scheme}://${u.host}"
            }
        }
        item.cookie?.let { headers["Cookie"] = it }
        httpFactory.setDefaultRequestProperties(headers)

        var pos = startPos
        if (pos < 0) {
            val h = Store.historyFor(item.key)
            pos = if (item.kind != ItemKind.LIVE && h != null && h.position > 0 && h.progress < 0.95f) h.position else 0L
            if (pos > 0) showOsd("Reanudando desde ${fmt(pos)}")
        }

        autoSubsDone = false
        torrentJob?.cancel()
        val magnet = item.torrent
        if (magnet != null) {
            // Torrent: se descarga mientras se ve y se entrega al player desde el propio teléfono / TV.
            player.stop()
            showTorrentPrep(item)
            torrentJob = lifecycleScope.launch {
                runCatching {
                    val more = alternates.isNotEmpty()
                    TorrentEngine.open(
                        this@PlayerActivity, magnet, item.fileIdx,
                        metaTimeoutMs = if (more) 20_000 else 90_000,
                        stallMs = if (more) 25_000L else 0L,
                    ) { p -> runOnUiThread { updateTorrentPrep(p) } }
                }.onSuccess { local ->
                    torrentBox.visibility = View.GONE
                    bufferingBox.visibility = View.VISIBLE
                    speedText.text = "Abriendo video…"
                    startMedia(item, local, pos, true)
                }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) return@onFailure
                    // Ese torrent no arranca: se prueba el siguiente mejor sin preguntar
                    if (tryNextAlternate(pos, "${e.message} Probando otro…")) return@onFailure
                    torrentBox.visibility = View.GONE
                    bufferingBox.visibility = View.GONE
                    if (isFinishing) return@onFailure
                    MaterialAlertDialogBuilder(this@PlayerActivity)
                        .setTitle("No se pudo abrir el torrent")
                        .setMessage(e.message ?: "Error desconocido")
                        .setPositiveButton("Reintentar") { _, _ -> play(index, pos) }
                        .setNegativeButton("Salir") { _, _ -> finish() }
                        .show()
                }
            }
        } else {
            torrentBox.visibility = View.GONE
            if (items.any { it.torrent != null }) TorrentEngine.stop()
            startMedia(item, item.url, pos, false)
        }
        Store.countPlay(item.sourceId)

        btnPrev.alpha = if (index > 0) 1f else 0.35f
        btnNext.alpha = if (index < items.size - 1) 1f else 0.35f
        btnList.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        lastSeekMax = -1
        showControls(btnPlay)
    }

    /** Pasa al siguiente torrent de la lista (pos = -1: desde donde estaba). */
    private fun tryNextAlternate(pos: Long, msg: String): Boolean {
        if (alternates.isEmpty() || isFinishing) return false
        val item = current
        val next = alternates.removeAt(0)
        items[index] = next.copy(title = item.title, kind = item.kind, logo = item.logo ?: next.logo,
            imdb = item.imdb ?: next.imdb, season = item.season, episode = item.episode)
        showOsd(msg.trim())
        play(index, if (pos < 0) maxOf(0L, player.currentPosition) else pos)
        return true
    }

    private fun showTorrentPrep(item: MediaEntry) {
        hideControls()
        bufferingBox.visibility = View.GONE
        torrentBox.visibility = View.VISIBLE
        prepStarted = System.currentTimeMillis()
        findViewById<TextView>(R.id.torrentTitle).text = item.title
        findViewById<TextView>(R.id.torrentSub).text = listOfNotNull("🧲 Torrent", item.group.ifEmpty { null }).joinToString("  ·  ")
        val poster = findViewById<android.widget.ImageView>(R.id.torrentPoster)
        val backdrop = findViewById<android.widget.ImageView>(R.id.torrentBackdrop)
        if (item.logo != null) {
            poster.visibility = View.VISIBLE
            poster.load(item.logo) { crossfade(true) }
            backdrop.load(item.logo)
        } else {
            poster.visibility = View.GONE
            backdrop.setImageDrawable(null)
        }
        torrentProgress.isIndeterminate = true
        torrentPercent.text = "Conectando…"
        torrentStats.text = if (alternates.isNotEmpty()) "${alternates.size + 1} torrents disponibles" else ""
        torrentHint.visibility = View.GONE
        btnTorrentNext.visibility = if (alternates.isNotEmpty()) View.VISIBLE else View.GONE
        setStep(0)
        (if (alternates.isNotEmpty()) btnTorrentNext else findViewById(R.id.btnTorrentCancel)).requestFocus()
    }

    private fun setStep(stage: Int) {
        steps.forEachIndexed { i, v ->
            v ?: return@forEachIndexed
            v.text = (if (i < stage) "✓  " else "${i + 1}  ") + v.text.toString().substringAfter("  ")
            v.setTextColor(when {
                i < stage -> 0xFF4ADE80.toInt()
                i == stage -> Color.WHITE
                else -> 0x66FFFFFF
            })
        }
    }

    private fun updateTorrentPrep(p: TorrentEngine.Prep) {
        if (torrentBox.visibility != View.VISIBLE) return
        setStep(p.stage)
        val secs = (System.currentTimeMillis() - prepStarted) / 1000
        when (p.stage) {
            0 -> {
                torrentProgress.isIndeterminate = true
                torrentPercent.text = "Conectando con la red…"
                torrentStats.text = "Buscando fuentes · ${secs}s"
            }
            1 -> {
                torrentProgress.isIndeterminate = true
                torrentPercent.text = "Leyendo el torrent…"
                torrentStats.text = "${p.peers} peers · ${p.seeds} seeds · ${secs}s"
            }
            else -> {
                if (torrentProgress.isIndeterminate) torrentProgress.isIndeterminate = false
                torrentProgress.setProgress(p.percent, true)
                torrentPercent.text = "${p.percent}%"
                val eta = p.etaSec
                torrentStats.text = listOfNotNull(
                    TorrentEngine.speed(p.speed),
                    "${p.peers} peers",
                    "${mb(p.doneBytes)} / ${mb(p.needBytes)}",
                    if (eta in 0..3600) "≈ ${if (eta < 60) "${eta}s" else "${eta / 60} min"}" else null,
                ).joinToString("  ·  ")
                if (p.fileName.isNotEmpty()) findViewById<TextView>(R.id.torrentSub).text =
                    listOfNotNull(current.group.ifEmpty { null }, mb(p.fileSize), p.fileName).joinToString("  ·  ")
            }
        }
        // Avisos útiles
        val hint = when {
            p.stage < 2 && secs >= 10 && p.peers == 0 -> "Este torrent casi no tiene fuentes." + if (alternates.isNotEmpty()) " Prueba otro." else ""
            p.stage == 2 && p.speed in 1 until 300_000 && secs >= 15 -> "Va lento (pocas fuentes o internet lento)." + if (alternates.isNotEmpty()) " Puedes probar otro torrent." else ""
            else -> null
        }
        torrentHint.text = hint ?: ""
        torrentHint.visibility = if (hint != null) View.VISIBLE else View.GONE
    }

    private fun mb(b: Long): String = when {
        b >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", b / (1L shl 30).toDouble())
        else -> String.format(Locale.US, "%.1f MB", b / (1L shl 20).toDouble())
    }

    private fun startMedia(item: MediaEntry, url: String, pos: Long, torrent: Boolean) {
        val builder = MediaItem.Builder().setUri(url).setMediaId(item.key)
        val path = url.lowercase().substringBefore('?')
        when {
            torrent -> {} // el player detecta solo si es MKV, MP4, AVI…
            path.contains(".m3u8") || url.contains("m3u8", true) -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            path.endsWith(".mpd") -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        player.setMediaItem(builder.build(), pos)
        player.prepare()
        player.playWhenReady = true
        player.setPlaybackSpeed(speed)
    }

    private fun onEnded() {
        saveProgress()
        if (current.kind != ItemKind.LIVE && index < items.size - 1) {
            showOsd("Siguiente: ${items[index + 1].title}")
            play(index + 1, 0L)
        } else {
            showControls(btnPlay)
        }
    }

    private fun handleError(error: PlaybackException) {
        val item = current
        // Xtream: si el .m3u8 en vivo falla, prueba con .ts
        if (!altTried && item.kind == ItemKind.LIVE && item.url.contains("/live/") && item.url.endsWith(".m3u8")) {
            altTried = true
            items[index] = item.copy(url = item.url.removeSuffix(".m3u8") + ".ts")
            play(index, 0L)
            return
        }
        if (alternates.isNotEmpty() && player.currentPosition < 5_000 && !isFinishing) {
            val next = alternates.removeAt(0)
            items[index] = next.copy(title = item.title, kind = item.kind)
            showOsd("Probando otra fuente (${next.group})…")
            play(index, 0L)
            return
        }
        bufferingBox.visibility = View.GONE
        if (isFinishing) return
        val b = MaterialAlertDialogBuilder(this)
            .setTitle("No se pudo reproducir")
            .setMessage("${item.title}\n\n${error.errorCodeName}\n${error.cause?.message ?: error.message ?: ""}")
            .setPositiveButton("Reintentar") { _, _ -> play(index, player.currentPosition.coerceAtLeast(0)) }
            .setNegativeButton("Salir") { _, _ -> finish() }
        if (index < items.size - 1) b.setNeutralButton("Siguiente") { _, _ -> play(index + 1) }
        b.show()
    }

    private fun saveProgress() {
        if (!::player.isInitialized || items.isEmpty()) return
        val item = current
        val now = System.currentTimeMillis()
        if (item.kind == ItemKind.LIVE) {
            Store.putHistory(HistoryEntry(item, 0, 0, now))
            return
        }
        val dur = player.duration
        val pos = player.currentPosition
        if (dur == C.TIME_UNSET || dur <= 0 || pos < 10_000) return
        val nextEp = items.getOrNull(index + 1)?.takeIf { item.kind == ItemKind.EPISODE && it.kind == ItemKind.EPISODE }
        if (pos.toFloat() / dur > 0.95f) {
            Store.removeHistory(item.key)
            if (nextEp != null) {
                val after = items.getOrNull(index + 2)?.takeIf { it.kind == ItemKind.EPISODE }
                Store.putHistory(HistoryEntry(nextEp, 0, 0, now, after))
            }
        } else {
            Store.putHistory(HistoryEntry(item, pos, dur, now, nextEp))
        }
    }

    // ------------------------------------------------------------------ reloj de la UI

    private val tick = object : Runnable {
        override fun run() {
            ticks++
            externalCues?.let { cues ->
                val c = SubtitleParser.at(cues, player.currentPosition - subDelay)
                if (c !== shownCue) {
                    shownCue = c
                    subtitleView.setCues(if (c == null) emptyList() else listOf(Cue.Builder().setText(c.text).build()))
                }
            }
            if (ticks % 5 == 0) updateProgress()
            if (ticks % 10 == 0) {
                val b = bytes.get()
                speedText.text = if (current.torrent != null && TorrentEngine.active) "Torrent · ${TorrentEngine.statusLine()}"
                else if (current.torrent != null) speedText.text
                else "Cargando · ${formatSpeed(b - lastBytes)}"
                lastBytes = b
            }
            if (ticks % 150 == 0 && player.isPlaying) saveProgress()
            handler.postDelayed(this, 100)
        }
    }

    private fun updateProgress() {
        val dur = player.duration
        val pos = player.currentPosition
        val seekable = dur != C.TIME_UNSET && dur > 0 && player.isCurrentMediaItemSeekable
        seekRow.visibility = if (seekable) View.VISIBLE else View.GONE
        btnRew.visibility = if (seekable) View.VISIBLE else View.GONE
        btnFwd.visibility = if (seekable) View.VISIBLE else View.GONE
        if (!seekable) return
        val max = (dur / 1000).toInt()
        if (max != lastSeekMax) {
            seek.max = max
            seek.keyProgressIncrement = 10
            lastSeekMax = max
        }
        if (!userSeeking) {
            seek.progress = (pos / 1000).toInt()
            timePos.text = fmt(pos)
        }
        seek.secondaryProgress = (player.bufferedPosition / 1000).toInt()
        timeDur.text = fmt(dur)
    }

    // ------------------------------------------------------------------ controles

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        btnPlay.setOnClickListener { togglePlay() }
        btnPrev.setOnClickListener { if (index > 0) play(index - 1) }
        btnNext.setOnClickListener { if (index < items.size - 1) play(index + 1) }
        btnRew.setOnClickListener { seekBy(-10_000) }
        btnFwd.setOnClickListener { seekBy(30_000) }
        btnLang.setOnClickListener { showAudioDialog() }
        btnSubs.setOnClickListener { showSubtitleDialog() }
        btnSpeed.setOnClickListener { showSpeedDialog() }
        btnQuality.setOnClickListener { showQualityDialog() }
        btnAspect.setOnClickListener {
            resizeIdx = (resizeIdx + 1) % resizeModes.size
            playerView.resizeMode = resizeModes[resizeIdx].first
            btnAspect.text = resizeModes[resizeIdx].second
            scheduleHide()
        }
        btnList.setOnClickListener { showListDialog() }
        btnMore.setOnClickListener { showMoreDialog() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                timePos.text = fmt(progress * 1000L)
                if (!userSeeking) player.seekTo(progress * 1000L)
                scheduleHide()
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true; handler.removeCallbacks(hideRunnable) }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                player.seekTo(sb.progress * 1000L)
                scheduleHide()
            }
        })

        // Toque simple: mostrar/ocultar. Doble toque: retroceder/adelantar 10 s.
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (controls.visibility == View.VISIBLE) hideControls() else showControls()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = touchLayer.width
                if (e.x < w / 2f) seekBy(-10_000) else seekBy(10_000)
                return true
            }
        })
        touchLayer.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }
        controls.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }
    }

    private fun togglePlay() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        if (player.isPlaying) player.pause() else player.play()
        showControls(keepFocus = true)
    }

    private fun updatePlayButton() {
        btnPlay.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun seekBy(ms: Long) {
        if (!player.isCurrentMediaItemSeekable) return
        val dur = player.duration
        var target = player.currentPosition + ms
        if (target < 0) target = 0
        if (dur != C.TIME_UNSET && target > dur) target = dur - 1000
        player.seekTo(target)
        showOsd((if (ms > 0) "+" else "−") + "${kotlin.math.abs(ms) / 1000} s   ${fmt(target)}")
        updateProgress()
    }

    private val hideRunnable = Runnable { if (player.isPlaying && !userSeeking) hideControls() }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, 5000)
    }

    private fun showControls(focus: View? = null, keepFocus: Boolean = false) {
        // Mientras se prepara un torrent manda su propia pantalla
        if (::torrentBox.isInitialized && torrentBox.visibility == View.VISIBLE) return
        val wasHidden = controls.visibility != View.VISIBLE
        controls.visibility = View.VISIBLE
        updateProgress()
        if (focus != null) focus.requestFocus()
        else if (wasHidden && !keepFocus) btnPlay.requestFocus()
        else if (currentFocus == null) btnPlay.requestFocus()
        scheduleHide()
    }

    private fun hideControls() {
        controls.visibility = View.GONE
        handler.removeCallbacks(hideRunnable)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::player.isInitialized) return super.dispatchKeyEvent(event)
        if (::torrentBox.isInitialized && torrentBox.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    togglePlay(); return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    if (index < items.size - 1) play(index + 1); return true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    if (index > 0) play(index - 1); return true
                }
            }
            val hidden = controls.visibility != View.VISIBLE
            if (hidden) {
                val live = current.kind == ItemKind.LIVE
                when (code) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        showControls(btnPlay); return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (player.isCurrentMediaItemSeekable) seekBy(-10_000) else showControls(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (player.isCurrentMediaItemSeekable) seekBy(10_000) else showControls(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (live && index > 0) play(index - 1) else showControls(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (live && index < items.size - 1) play(index + 1) else showControls(btnLang); return true
                    }
                    KeyEvent.KEYCODE_MENU -> { showControls(btnLang); return true }
                }
            } else if (code != KeyEvent.KEYCODE_BACK) {
                scheduleHide()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------------ pistas

    private data class TrackOpt(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean)

    private fun trackOptions(type: Int): List<TrackOpt> {
        val out = ArrayList<TrackOpt>()
        for (g in player.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                out.add(TrackOpt(describe(g.getTrackFormat(i), type, out.size + 1), g, i, g.isTrackSelected(i)))
            }
        }
        return out
    }

    private fun selectedFormat(type: Int): Format? {
        for (g in player.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) if (g.isTrackSelected(i)) return g.getTrackFormat(i)
        }
        return null
    }

    private fun langName(code: String?): String? {
        if (code.isNullOrBlank() || code == "und") return null
        val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale("es"))
        if (name.isNullOrBlank() || name == code) return code.uppercase()
        return name.replaceFirstChar { it.uppercase() }
    }

    private fun describe(f: Format, type: Int, n: Int): String = when (type) {
        C.TRACK_TYPE_VIDEO -> buildString {
            append(if (f.height > 0) "${f.height}p" else "Pista $n")
            if (f.bitrate > 0) append(String.format(Locale.US, "  ·  %.1f Mbps", f.bitrate / 1_000_000f))
        }
        C.TRACK_TYPE_AUDIO -> buildString {
            append(langName(f.language) ?: "Audio $n")
            f.label?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
            when (f.channelCount) {
                1 -> append(" · Mono"); 2 -> append(" · Estéreo"); 6 -> append(" · 5.1"); 8 -> append(" · 7.1")
            }
        }
        else -> buildString {
            append(langName(f.language) ?: "Subtítulo $n")
            f.label?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
    }

    private fun shortLang(f: Format?): String {
        val label = f?.label?.lowercase() ?: ""
        if ("dub" in label || "doblad" in label) return "DUB"
        if ("sub" in label && "audio" !in label) return "SUB"
        val l = f?.language?.lowercase()?.substringBefore('-') ?: return "AUD"
        return when (l) {
            "es", "spa" -> "ESP"
            "en", "eng" -> "ENG"
            "pt", "por" -> "POR"
            "fr", "fra", "fre" -> "FRA"
            "it", "ita" -> "ITA"
            "de", "deu", "ger" -> "ALE"
            "ja", "jpn" -> "JAP"
            "hi", "hin" -> "HIN"
            "und", "" -> "AUD"
            else -> l.take(3).uppercase()
        }
    }

    private fun updateTrackButtons() {
        val audio = trackOptions(C.TRACK_TYPE_AUDIO)
        btnLang.text = shortLang(selectedFormat(C.TRACK_TYPE_AUDIO)) + if (audio.size > 1) " ▾" else ""
        val v = selectedFormat(C.TRACK_TYPE_VIDEO)
        val hasOverride = player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_VIDEO }
        btnQuality.text = when {
            !hasOverride -> if (v != null && v.height > 0) "AUTO ${v.height}p" else "AUTO"
            v != null && v.height > 0 -> "${v.height}p"
            else -> "Calidad"
        }
        btnQuality.visibility = if (trackOptions(C.TRACK_TYPE_VIDEO).size > 1) View.VISIBLE else View.GONE
        val hasText = trackOptions(C.TRACK_TYPE_TEXT).isNotEmpty() || externalCues != null
        btnSubs.text = if (externalCues != null || selectedFormat(C.TRACK_TYPE_TEXT) != null) "CC ✓" else if (hasText) "CC" else "CC +"
    }

    private fun selectTrack(type: Int, opt: TrackOpt) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.index))
            .build()
    }

    private fun dialog(title: String) = MaterialAlertDialogBuilder(this).setTitle(title)

    private fun showAudioDialog() {
        val opts = trackOptions(C.TRACK_TYPE_AUDIO)
        if (opts.isEmpty()) { showOsd("Este video no informa pistas de audio"); return }
        val checked = opts.indexOfFirst { it.selected }
        dialog("Idioma del audio")
            .setSingleChoiceItems(opts.map { it.label }.toTypedArray(), checked) { d, which ->
                val o = opts[which]
                selectTrack(C.TRACK_TYPE_AUDIO, o)
                o.group.getTrackFormat(o.index).language?.let { Store.audioLanguage = it }
                d.dismiss()
            }
            .show()
    }

    private fun showQualityDialog() {
        val opts = trackOptions(C.TRACK_TYPE_VIDEO).sortedByDescending { it.group.getTrackFormat(it.index).height }
        val hasOverride = player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_VIDEO }
        val labels = listOf("Automática") + opts.map { it.label }
        val checked = if (!hasOverride) 0 else opts.indexOfFirst { it.selected } + 1
        dialog("Calidad")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                if (which == 0) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                } else {
                    selectTrack(C.TRACK_TYPE_VIDEO, opts[which - 1])
                }
                d.dismiss()
            }
            .show()
    }

    private fun showSpeedDialog() {
        val labels = SPEEDS.map { if (it == 1f) "Normal" else "${fmtSpeed(it)}x" }.toTypedArray()
        val checked = SPEEDS.indexOfFirst { it == speed }
        dialog("Velocidad de reproducción")
            .setSingleChoiceItems(labels, checked) { d, which ->
                speed = SPEEDS[which]
                player.setPlaybackSpeed(speed)
                btnSpeed.text = "${fmtSpeed(speed)}x"
                d.dismiss()
            }
            .show()
    }

    private fun fmtSpeed(s: Float): String =
        if (s % 1f == 0f) s.toInt().toString() else s.toString().trimEnd('0')

    private fun showSubtitleDialog() {
        val opts = trackOptions(C.TRACK_TYPE_TEXT)
        val textDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val anySelected = externalCues != null || (!textDisabled && opts.any { it.selected })
        val labels = ArrayList<String>()
        labels.add((if (!anySelected) "✓  " else "     ") + "Desactivados")
        opts.forEach { labels.add((if (!textDisabled && externalCues == null && it.selected) "✓  " else "     ") + it.label) }
        if (externalCues != null) labels.add("✓  Subtítulo externo cargado")
        val urlIdx = labels.size; labels.add("     Cargar subtítulo desde enlace…")
        val fileIdx = labels.size; labels.add("     Cargar archivo .srt / .vtt…")
        val osIdx = labels.size; labels.add("     🔎 Buscar en OpenSubtitles…")
        val syncIdx = labels.size; labels.add("     Sincronizar  (${fmtDelay(subDelay)})")
        val autoIdx = labels.size; labels.add("     Español automático si el audio no es español: " + if (Store.autoSubtitles) "Sí" else "No")

        dialog("Subtítulos")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which == 0 -> disableSubtitles()
                    which in 1..opts.size -> {
                        externalCues = null
                        subtitleView.setCues(emptyList())
                        selectTrack(C.TRACK_TYPE_TEXT, opts[which - 1])
                        opts[which - 1].group.getTrackFormat(opts[which - 1].index).language?.let { Store.subtitleLanguage = it }
                    }
                    which == urlIdx -> askSubtitleUrl()
                    which == fileIdx -> runCatching { pickSubtitle.launch(arrayOf("*/*")) }
                        .onFailure { showOsd("Este dispositivo no tiene selector de archivos") }
                    which == syncIdx -> showSyncDialog()
                    which == osIdx -> openSubtitles(auto = false)
                    which == autoIdx -> {
                        Store.autoSubtitles = !Store.autoSubtitles
                        showOsd("Subtítulos automáticos: " + if (Store.autoSubtitles) "activados" else "desactivados")
                    }
                }
                updateTrackButtons()
            }
            .show()
    }

    private fun isSpanishLang(l: String?) = l?.lowercase()?.let { it.startsWith("es") || it.startsWith("spa") || it == "spl" } == true

    /** Si el audio está en otro idioma y el video no trae subtítulos en español, se buscan en OpenSubtitles. */
    private fun maybeAutoSubtitles(tracks: Tracks) {
        if (autoSubsDone || !Store.autoSubtitles || externalCues != null) return
        val item = current
        if (item.kind == ItemKind.LIVE) return
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audio.isEmpty()) return
        autoSubsDone = true
        val audioLang = selectedFormat(C.TRACK_TYPE_AUDIO)?.language
        if (audioLang == null || audioLang == "und" || isSpanishLang(audioLang)) return
        val hasSpanishText = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.any { g ->
            (0 until g.length).any { isSpanishLang(g.getTrackFormat(it).language) }
        }
        if (hasSpanishText) return
        openSubtitles(auto = true)
    }

    /** Busca subtítulos en OpenSubtitles. auto = carga el primero en español sin preguntar. */
    private fun openSubtitles(auto: Boolean) {
        val item = current
        if (!auto) showOsd("Buscando subtítulos…")
        lifecycleScope.launch {
            val ref = if (item.imdb != null) Triple(item.imdb, item.season, item.episode)
            else runCatching { OpenSubtitles.resolve(item.title) }.getOrNull()
            if (ref == null) {
                if (!auto) showOsd("No se pudo identificar el título para buscar subtítulos")
                return@launch
            }
            val subs = runCatching { OpenSubtitles.search(ref.first, ref.second, ref.third) }.getOrElse { emptyList() }
            if (current !== item && current.key != item.key) return@launch
            if (subs.isEmpty()) {
                if (!auto) showOsd("OpenSubtitles no tiene subtítulos para este título")
                return@launch
            }
            if (auto) {
                val es = subs.firstOrNull { OpenSubtitles.isSpanish(it.lang) } ?: return@launch
                showOsd("Subtítulos en español de OpenSubtitles")
                loadSubtitleFrom { Net.text(es.url) }
                return@launch
            }
            val shown = subs.take(80)
            dialog("OpenSubtitles")
                .setItems(shown.map { "${it.langLabel}\n${it.name}" }.toTypedArray()) { _, which ->
                    val sub = shown[which]
                    loadSubtitleFrom { Net.text(sub.url) }
                }
                .show()
        }
    }

    private fun disableSubtitles() {
        externalCues = null
        handler.removeCallbacksAndMessages(cueToken)
        subtitleView.setCues(emptyList())
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    private fun askSubtitleUrl() {
        val input = EditText(this).apply {
            hint = "https://…/subtitulo.srt"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val box = LinearLayout(this).apply { setPadding(48, 16, 48, 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }
        dialog("Enlace del subtítulo")
            .setView(box)
            .setPositiveButton("Cargar") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) loadSubtitleFrom { Net.text(url) }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun loadSubtitleFrom(reader: () -> String) {
        showOsd("Sincronizando subtítulos…")
        lifecycleScope.launch {
            val cues = runCatching { withContext(Dispatchers.IO) { SubtitleParser.parse(reader()) } }.getOrElse { emptyList() }
            if (cues.isEmpty()) {
                showOsd("No se pudo leer el subtítulo")
                return@launch
            }
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            handler.removeCallbacksAndMessages(cueToken)
            shownCue = null
            externalCues = cues
            updateTrackButtons()
            showOsd("Subtítulos listos · ${cues.size} líneas")
        }
    }

    private fun fmtDelay(ms: Long): String =
        when {
            ms == 0L -> "sin ajuste"
            ms > 0 -> String.format(Locale.US, "+%.2f s, más tarde", ms / 1000f)
            else -> String.format(Locale.US, "%.2f s, más temprano", ms / 1000f)
        }

    private fun showSyncDialog() {
        val value = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            text = fmtDelay(subDelay)
        }
        val note = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            text = "Se guarda para este título, aunque cambies de servidor o calidad."
        }
        fun apply(newDelay: Long) {
            subDelay = newDelay
            Store.setSubtitleDelay(current.key, newDelay)
            handler.removeCallbacksAndMessages(cueToken)
            shownCue = null
            value.text = fmtDelay(newDelay)
            if (newDelay < 0 && externalCues == null) {
                note.text = "Los subtítulos internos solo se pueden atrasar. Para adelantarlos carga un subtítulo externo."
            }
        }
        fun btn(label: String, delta: Long) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { apply(subDelay + delta) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(btn("−0.5 s", -500))
            addView(btn("−0.1 s", -100))
            addView(btn("+0.1 s", 100))
            addView(btn("+0.5 s", 500))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 24, 32, 8)
            addView(value)
            addView(row)
            addView(note)
        }
        dialog("Sincronizar subtítulos")
            .setView(box)
            .setPositiveButton("Listo", null)
            .setNeutralButton("Restablecer") { _, _ -> apply(0) }
            .show()
    }

    // ------------------------------------------------------------------ lista y más

    private fun showListDialog() {
        val labels = items.mapIndexed { i, it -> "${i + 1}. ${it.title}" }.toTypedArray()
        dialog(current.group.ifEmpty { "Lista" })
            .setSingleChoiceItems(labels, index) { d, which ->
                d.dismiss()
                if (which != index) play(which)
            }
            .show()
    }

    private fun showMoreDialog() {
        val opts = arrayOf("Descargar", "Información del video", "Abrir en otro reproductor")
        dialog("Más opciones")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> download()
                    1 -> showInfo()
                    2 -> runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(current.url), "video/*"))
                    }.onFailure { showOsd("No hay otro reproductor instalado") }
                }
            }
            .show()
    }

    private fun download() {
        val item = current
        val path = item.url.lowercase().substringBefore('?')
        if (item.kind == ItemKind.LIVE || path.contains(".m3u8") || path.endsWith(".mpd") || path.endsWith(".ts")) {
            showOsd("Las transmisiones en vivo o HLS no se pueden descargar")
            return
        }
        val ext = path.substringAfterLast('.', "mp4").take(4).ifEmpty { "mp4" }
        val safe = item.title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(80).ifEmpty { "video" }
        val req = DownloadManager.Request(Uri.parse(item.url))
            .setTitle(item.title)
            .setDescription("PedroMoviePR")
            .addRequestHeader("User-Agent", item.userAgent ?: DEFAULT_UA)
            .apply { item.cookie?.let { addRequestHeader("Cookie", it) } }
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        item.referer?.let { req.addRequestHeader("Referer", it) }
        if (Build.VERSION.SDK_INT >= 29) {
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "PedroMoviePR/$safe.$ext")
        } else {
            req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "$safe.$ext")
        }
        runCatching {
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            Toast.makeText(this, "Descarga iniciada: ${item.title}", Toast.LENGTH_LONG).show()
        }.onFailure { showOsd("No se pudo iniciar la descarga") }
    }

    private fun showInfo() {
        val v = player.videoFormat
        val a = player.audioFormat
        val text = buildString {
            appendLine(current.title)
            appendLine()
            if (v != null) {
                appendLine("Video: ${v.width}x${v.height}  ${v.sampleMimeType ?: ""}")
                if (v.frameRate > 0) appendLine(String.format(Locale.US, "FPS: %.2f", v.frameRate))
                if (v.bitrate > 0) appendLine(String.format(Locale.US, "Bitrate: %.2f Mbps", v.bitrate / 1_000_000f))
            }
            if (a != null) appendLine("Audio: ${a.sampleMimeType ?: ""}  ${a.channelCount} canales  ${langName(a.language) ?: ""}")
            appendLine("Velocidad de descarga: ${speedText.text.toString().substringAfter("· ")}")
            appendLine()
            append(current.url.take(160))
        }
        dialog("Información").setMessage(text).setPositiveButton("Cerrar", null).show()
    }

    // ------------------------------------------------------------------ utilidades

    private val hideOsd = Runnable { osd.visibility = View.GONE }

    private fun showOsd(text: String) {
        osd.text = text
        osd.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsd)
        handler.postDelayed(hideOsd, 2200)
    }

    private fun fmt(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun formatSpeed(bytesPerSecond: Long): String =
        if (bytesPerSecond >= 1_000_000) String.format(Locale.US, "%.1f MB/s", bytesPerSecond / 1_000_000f)
        else "${bytesPerSecond / 1000} KB/s"
}
