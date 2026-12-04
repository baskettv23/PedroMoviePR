package com.pedromoviepr.app.web

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.ItemKind
import com.pedromoviepr.app.data.MediaEntry
import com.pedromoviepr.app.data.Store
import com.pedromoviepr.app.player.PlayerActivity
import java.io.ByteArrayInputStream
import java.net.URLEncoder

/**
 * Navegador para sitios de streaming: bloquea anuncios y ventanas emergentes,
 * detecta el video (HLS, DASH o MP4) que pide la página y lo abre en el player nativo
 * con los mismos headers y cookies de la página.
 */
class WebActivity : AppCompatActivity() {

    companion object {
        fun open(
            ctx: Context,
            url: String,
            sourceId: String? = null,
            siteName: String? = null,
            startPos: Long = -1L,
            title: String? = null,
            poster: String? = null,
        ) {
            ctx.startActivity(
                Intent(ctx, WebActivity::class.java)
                    .putExtra("url", url)
                    .putExtra("title", title)
                    .putExtra("poster", poster)
                    .putExtra("source", sourceId)
                    .putExtra("site", siteName)
                    .putExtra("start", startPos)
            )
        }

        private val AD_HOSTS = listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "googletagmanager.com", "googletagservices.com", "adservice.google", "adnxs.com", "adsrvr.org",
            "popads.net", "popcash.net", "propellerads", "propellerclick", "exoclick.com", "exosrv.com",
            "juicyads.com", "trafficjunky", "adsterra", "a-ads.com", "hilltopads", "clickadu", "onclickads",
            "onclkds", "adcash.com", "admaven", "ad-maven", "mgid.com", "taboola.com", "outbrain.com",
            "revcontent.com", "zedo.com", "yllix", "monetag", "richads", "pushame", "pushwhy", "realsrv.com",
            "bidgear", "dolohen", "tsyndicate.com", "acint.net", "adskeeper", "highperformanceformat",
            "profitablegatecpm", "profitablecpmgate", "displayvertising", "whos.amung.us", "histats.com",
            "mc.yandex.ru", "scorecardresearch.com", "amazon-adsystem.com", "criteo.com", "pubmatic.com",
            "rubiconproject.com", "openx.net", "smartadserver.com", "casalemedia.com", "2mdn.net",
            "imasdk.googleapis.com", "fastclick.net", "pagead2", "adform.net", "moatads.com",
        )

        fun isAd(host: String?): Boolean {
            val h = host?.lowercase() ?: return false
            return AD_HOSTS.any { h == it || h.endsWith(".$it") || h.contains(it) }
        }

        /** Puntuación del enlace como video: 0 = no es video. */
        fun mediaScore(url: String): Int {
            val u = url.lowercase()
            val path = u.substringBefore('?')
            if (path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".aac") || path.endsWith(".vtt") ||
                path.endsWith(".jpg") || path.endsWith(".png") || path.endsWith(".js") || path.endsWith(".css")
            ) return 0
            return when {
                ".m3u8" in u -> if ("master" in u || "playlist" in u || "index" in u) 5 else 4
                ".mpd" in path -> 4
                path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm") -> if ("ad" in path.substringAfterLast('/')) 1 else 2
                else -> 0
            }
        }
    }

    private data class Detected(
        val url: String,
        val referer: String?,
        val score: Int,
        val order: Int,
    )

    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var urlBar: EditText
    private lateinit var btnVideos: TextView
    private lateinit var btnCursor: TextView
    private lateinit var banner: View
    private lateinit var bannerText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cursor: ImageView

    private val handler = Handler(Looper.getMainLooper())
    private val detected = LinkedHashMap<String, Detected>()
    private var autoLaunched = false
    private var lastPage: String? = null
    private var resumed = false
    private var startPos = -1L
    private var sourceId: String? = null
    private var siteName: String? = null
    private var userAgent: String = ""
    private var knownTitle: String? = null
    private var knownPoster: String? = null

    private var cursorMode = false
    private var cx = 0f
    private var cy = 0f

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContentView(R.layout.activity_web)

        root = findViewById(R.id.root)
        webView = findViewById(R.id.webView)
        urlBar = findViewById(R.id.urlBar)
        btnVideos = findViewById(R.id.btnVideos)
        btnCursor = findViewById(R.id.btnCursor)
        banner = findViewById(R.id.banner)
        bannerText = findViewById(R.id.bannerText)
        progress = findViewById(R.id.pageProgress)
        cursor = findViewById(R.id.cursor)

        sourceId = intent.getStringExtra("source")
        siteName = intent.getStringExtra("site")
        startPos = intent.getLongExtra("start", -1L)
        knownTitle = intent.getStringExtra("title")
        knownPoster = intent.getStringExtra("poster")

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            // Sin la marca "wv" muchos sitios tratan la app como Chrome normal
            userAgentString = userAgentString.replace("; wv", "")
            userAgent = userAgentString
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = client
        webView.webChromeClient = chrome

        findViewById<View>(R.id.btnBack).setOnClickListener { goBack() }
        btnVideos.setOnClickListener { showDetected() }
        btnCursor.setOnClickListener { setCursorMode(!cursorMode) }
        findViewById<View>(R.id.btnPlayDetected).setOnClickListener { best()?.let { launch(it) } }
        urlBar.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                navigate(urlBar.text.toString())
                true
            } else false
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        root.post {
            cx = root.width / 2f
            cy = root.height / 2f
            setCursorMode(isTv())
        }

        val start = intent.getStringExtra("url").orEmpty()
        if (start.isNotEmpty()) navigate(start) else urlBar.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        webView.onResume()
        webView.resumeTimers()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        webView.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }

    private fun isTv(): Boolean {
        val ui = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    private fun navigate(raw: String) {
        val t = raw.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains('.') && !t.contains(' ') -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + URLEncoder.encode(t, "UTF-8")
        }
        hideKeyboard()
        webView.loadUrl(url)
        webView.requestFocus()
    }

    private fun goBack() {
        when {
            urlBar.hasFocus() -> { hideKeyboard(); webView.requestFocus() }
            webView.canGoBack() -> webView.goBack()
            else -> finish()
        }
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBar.windowToken, 0)
        urlBar.clearFocus()
    }

    // ------------------------------------------------------------------ WebView

    private val emptyResponse: WebResourceResponse
        get() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private val client = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (isAd(request.url.host)) return emptyResponse
            val score = mediaScore(url)
            if (score > 0) {
                val referer = request.requestHeaders["Referer"] ?: request.requestHeaders["referer"]
                handler.post { onDetected(url, referer, score) }
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return true // intent:, market:, etc.
            if (isAd(uri.host)) return true
            if (mediaScore(uri.toString()) > 0) {
                onDetected(uri.toString(), view.url, mediaScore(uri.toString()))
                return true
            }
            // Redirecciones a otro dominio sin que el usuario toque nada = anuncio
            val currentHost = Uri.parse(view.url ?: "").host
            if (request.isForMainFrame && !request.hasGesture() && currentHost != null &&
                baseDomain(currentHost) != baseDomain(uri.host ?: "") && view.progress == 100
            ) return true
            return false
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (!urlBar.hasFocus()) urlBar.setText(url)
            val page = url.substringBefore('#')
            if (page != lastPage) {
                lastPage = page
                detected.clear()
                autoLaunched = false
                handler.removeCallbacks(autoLaunch)
                updateDetectedUi()
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!urlBar.hasFocus()) urlBar.setText(url)
        }
    }

    private val chrome = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.progress = newProgress
            progress.visibility = if (newProgress >= 100) View.INVISIBLE else View.VISIBLE
        }

        // Bloquea ventanas emergentes
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean = false
    }

    private fun baseDomain(host: String): String {
        val parts = host.lowercase().removePrefix("www.").split('.')
        return if (parts.size >= 2) parts.takeLast(2).joinToString(".") else host
    }

    // ------------------------------------------------------------------ detección

    private fun onDetected(url: String, referer: String?, score: Int) {
        if (detected.containsKey(url)) return
        detected[url] = Detected(url, referer, score, detected.size)
        updateDetectedUi()
        if (!autoLaunched && resumed) {
            handler.removeCallbacks(autoLaunch)
            handler.postDelayed(autoLaunch, 1500)
        }
    }

    private val autoLaunch = Runnable {
        if (autoLaunched || !resumed) return@Runnable
        best()?.takeIf { it.score >= 2 }?.let { launch(it) }
    }

    private fun best(): Detected? =
        detected.values.sortedWith(compareByDescending<Detected> { it.score }.thenBy { it.order }).firstOrNull()

    private fun updateDetectedUi() {
        btnVideos.text = "Videos ${detected.size}"
        val b = best()
        if (b == null) {
            banner.visibility = View.GONE
        } else {
            banner.visibility = View.VISIBLE
            bannerText.text = "Video detectado · ${typeOf(b.url)}"
        }
    }

    private fun typeOf(url: String): String {
        val u = url.lowercase()
        return when {
            ".m3u8" in u -> "HLS"
            ".mpd" in u -> "DASH"
            else -> u.substringBefore('?').substringAfterLast('.').uppercase().take(4)
        }
    }

    private fun showDetected() {
        if (detected.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Sin videos todavía")
                .setMessage("Abre una película o canal y dale play en la página. PedroMoviePR detecta el video y lo abre en su reproductor.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val list = detected.values.sortedWith(compareByDescending<Detected> { it.score }.thenBy { it.order })
        val labels = list.map { d ->
            val u = Uri.parse(d.url)
            "${typeOf(d.url)} · ${u.host}\n…${(u.path ?: "").takeLast(48)}"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Videos detectados")
            .setItems(labels) { _, which -> launch(list[which]) }
            .show()
    }

    private fun launch(d: Detected) {
        autoLaunched = true
        handler.removeCallbacks(autoLaunch)
        webView.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(v){try{v.pause()}catch(e){}})", null)
        val page = webView.url ?: d.referer ?: d.url
        val pageKey = page.substringBefore('#')
        val pageTitle = webView.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }
        // Si la página es del título buscado en TMDB, se usa su nombre y póster
        val tmdb = knownTitle?.takeIf { t -> pageTitle == null || simple(pageTitle).contains(simple(t)) }
        val title = tmdb ?: pageTitle ?: Uri.parse(page).host ?: "Video"
        val poster = if (tmdb != null) knownPoster else null
        val entry = MediaEntry(
            key = "web|$pageKey",
            title = title,
            url = d.url,
            logo = poster,
            group = siteName ?: (Uri.parse(page).host ?: ""),
            kind = ItemKind.MOVIE,
            userAgent = userAgent,
            referer = d.referer ?: page,
            sourceId = sourceId,
            cookie = CookieManager.getInstance().getCookie(d.url),
            pageUrl = page,
        )
        val pos = startPos
        startPos = -1L
        PlayerActivity.start(this, listOf(entry), 0, pos)
    }

    private fun simple(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]"), "")

    // ------------------------------------------------------------------ cursor para el control del TV

    private fun setCursorMode(on: Boolean) {
        cursorMode = on
        cursor.visibility = if (on) View.VISIBLE else View.GONE
        btnCursor.alpha = if (on) 1f else 0.55f
        placeCursor()
    }

    private fun placeCursor() {
        cursor.translationX = cx
        cursor.translationY = cy
    }

    private fun moveCursor(code: Int, repeat: Int) {
        val d = resources.displayMetrics.density
        val step = 9f * d * (1f + minOf(repeat, 14) * 0.45f)
        var dx = 0f
        var dy = 0f
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> dx = -step
            KeyEvent.KEYCODE_DPAD_RIGHT -> dx = step
            KeyEvent.KEYCODE_DPAD_UP -> dy = -step
            KeyEvent.KEYCODE_DPAD_DOWN -> dy = step
        }
        val maxX = (root.width - 4).toFloat()
        val maxY = (root.height - 4).toFloat()
        val webTop = (webView.parent as View).top + webView.top.toFloat()
        val scrollPx = (step * 2.5f / d).toInt()
        var nx = (cx + dx).coerceIn(0f, maxX)
        var ny = (cy + dy).coerceIn(0f, maxY)
        // En los bordes se desplaza la página en vez del cursor
        if (dy > 0 && cy >= maxY - 1) {
            webView.evaluateJavascript("window.scrollBy(0,$scrollPx)", null)
        }
        if (dy < 0 && cy >= webTop && ny < webTop && webView.scrollY > 0) {
            ny = webTop
            webView.evaluateJavascript("window.scrollBy(0,-$scrollPx)", null)
        }
        cx = nx
        cy = ny
        placeCursor()
    }

    private fun clickAtCursor() {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(down)
        down.recycle()
        val up = MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, cx, cy, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(up)
        up.recycle()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (cursorMode && !urlBar.hasFocus()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) moveCursor(event.keyCode, event.repeatCount)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) clickAtCursor()
                    return true
                }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            showDetected(); return true
        }
        return super.dispatchKeyEvent(event)
    }
}
