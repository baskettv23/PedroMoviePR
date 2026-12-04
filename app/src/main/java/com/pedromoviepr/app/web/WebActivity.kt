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
import org.json.JSONObject
import org.json.JSONTokener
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
            auto: Boolean = false,
            year: String? = null,
            isTv: Boolean = false,
        ) {
            ctx.startActivity(
                Intent(ctx, WebActivity::class.java)
                    .putExtra("url", url)
                    .putExtra("auto", auto)
                    .putExtra("year", year)
                    .putExtra("isTv", isTv)
                    .putExtra("title", title)
                    .putExtra("poster", poster)
                    .putExtra("source", sourceId)
                    .putExtra("site", siteName)
                    .putExtra("start", startPos)
            )
        }

        private const val FIND_JS = """(function(title, year){
  function norm(s){return (s||'').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g,'').replace(/[^a-z0-9]+/g,' ').trim();}
  var t=norm(title); if(!t) return JSON.stringify({});
  var tw=t.split(' ').filter(function(w){return w.length>0;});
  var host=location.hostname.replace(/^www\./,'');
  var best=null, bestScore=0;
  var bad=/[?&]s=|\/search|\/buscar|\/page\/|\/genre|\/genero|\/category|\/categoria|\/tag\/|\/year\/|\/ano\/|login|registro|register|#/i;
  var as=document.querySelectorAll('a[href]');
  for(var i=0;i<as.length;i++){
    var a=as[i], href=a.href; if(!href||href.indexOf('http')!==0||bad.test(href)) continue;
    var u; try{u=new URL(href);}catch(e){continue;}
    if(u.hostname.replace(/^www\./,'')!==host||u.pathname.length<3) continue;
    var img=a.querySelector('img');
    var text=norm((a.getAttribute('title')||'')+' '+(a.innerText||'')+' '+(img?(img.getAttribute('alt')||img.getAttribute('title')||''):''));
    var slug=norm(decodeURIComponent(u.pathname));
    var hay=text+' '+slug;
    var hit=0; for(var j=0;j<tw.length;j++){ if((' '+hay+' ').indexOf(' '+tw[j]+' ')>=0) hit++; }
    var sc=hit/tw.length;
    if(text===t) sc+=1.2; else if(text.indexOf(t)>=0) sc+=0.8;
    if(slug.indexOf(t.replace(/ /g,' '))>=0) sc+=0.6;
    if(year && (hay.indexOf(year)>=0)) sc+=0.5;
    if(img) sc+=0.1;
    if(sc>bestScore){bestScore=sc;best=href;}
  }
  return JSON.stringify({url:best, score:bestScore});
})"""

        private const val PLAY_JS = """(function(){
  var vs=document.querySelectorAll('video');
  for(var i=0;i<vs.length;i++){ try{ vs[i].play(); }catch(e){} }
  var big=null, area=0;
  var els=document.querySelectorAll('iframe,video,embed,object');
  for(var i=0;i<els.length;i++){ var r=els[i].getBoundingClientRect(); var a=r.width*r.height; if(r.width>160&&r.height>90&&a>area){area=a;big=els[i];} }
  if(!big){
    var words=/(reproducir|ver online|ver pel|play|opci[oó]n ?1|servidor|server|latino|castellano|subtitulad)/i;
    var cs=document.querySelectorAll('a,button,li,span,div[role=button],div[class*=play],div[class*=server],div[class*=option]');
    for(var i=0;i<cs.length;i++){ var c=cs[i]; var tx=(c.innerText||'').trim(); var cl=(c.className||'')+' '+(c.id||'');
      if((tx.length>0&&tx.length<40&&words.test(tx))||/play|server|option|opcion/i.test(cl)){ var r=c.getBoundingClientRect(); if(r.width>20&&r.height>15){ try{c.click();}catch(e){} big=c; break; } } }
  }
  if(!big) return JSON.stringify({});
  try{ big.scrollIntoView({block:'center'}); }catch(e){}
  var r=big.getBoundingClientRect();
  return JSON.stringify({x:r.left+r.width/2, y:r.top+r.height/2, w:window.innerWidth});
})()"""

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
    private var autoYear: String? = null
    private var autoTv = false
    private var autoTries = 0
    private lateinit var autoStatus: TextView

    /** Modo automático: buscar → abrir resultado → darle play. */
    private enum class Auto { OFF, SEARCH, OPEN, PLAY }
    private var auto = Auto.OFF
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
        autoStatus = findViewById(R.id.autoStatus)

        sourceId = intent.getStringExtra("source")
        siteName = intent.getStringExtra("site")
        startPos = intent.getLongExtra("start", -1L)
        knownTitle = intent.getStringExtra("title")
        knownPoster = intent.getStringExtra("poster")
        autoYear = intent.getStringExtra("year")
        autoTv = intent.getBooleanExtra("isTv", false)
        if (intent.getBooleanExtra("auto", false) && knownTitle != null) {
            auto = Auto.SEARCH
            setStatus("Buscando «$knownTitle»…")
            handler.postDelayed(autoTimeout, 35_000)
        }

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
        if (auto != Auto.OFF) { stopAuto("Modo automático cancelado"); return }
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
            // En modo automático los toques no pueden sacarnos del sitio
            if (auto == Auto.PLAY && request.isForMainFrame &&
                baseDomain(Uri.parse(view.url ?: "").host ?: "") != baseDomain(uri.host ?: "")
            ) return true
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
            when (auto) {
                Auto.SEARCH -> {
                    auto = Auto.OPEN
                    autoTries = 0
                    handler.removeCallbacks(findResult)
                    handler.postDelayed(findResult, 1200)
                }
                Auto.PLAY -> {
                    handler.removeCallbacks(tryPlay)
                    autoTries = 0
                    handler.postDelayed(tryPlay, 1800)
                }
                else -> Unit
            }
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
            handler.postDelayed(autoLaunch, if (auto == Auto.PLAY) 700L else 1500L)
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
        stopAuto(null)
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

    // ------------------------------------------------------------------ modo automático

    private fun setStatus(text: String?) {
        autoStatus.text = text
        autoStatus.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun stopAuto(message: String?) {
        auto = Auto.OFF
        handler.removeCallbacks(findResult)
        handler.removeCallbacks(tryPlay)
        handler.removeCallbacks(autoTimeout)
        if (message == null) setStatus(null) else {
            setStatus(message)
            handler.postDelayed({ if (auto == Auto.OFF) setStatus(null) }, 6000)
        }
    }

    private val autoTimeout: Runnable = Runnable {
        if (auto != Auto.OFF) stopAuto("No pude abrirla solo. Elige el video en la página.")
    }

    private fun jsResult(raw: String?): JSONObject? = runCatching {
        val v = JSONTokener(raw ?: "null").nextValue()
        if (v is String) JSONObject(v) else null
    }.getOrNull()

    /** Busca en la página de resultados el enlace que mejor coincide con el título. */
    private val findResult: Runnable = object : Runnable {
        override fun run() {
            if (auto != Auto.OPEN) return
            val js = FIND_JS + "(" + JSONObject.quote(knownTitle ?: "") + "," + JSONObject.quote(autoYear ?: "") + ")"
            webView.evaluateJavascript(js) { raw ->
                if (auto != Auto.OPEN) return@evaluateJavascript
                val o = jsResult(raw)
                val url = o?.optString("url")?.takeIf { it.startsWith("http") }
                val score = o?.optDouble("score", 0.0) ?: 0.0
                if (url != null && score >= 0.99) {
                    if (autoTv) {
                        stopAuto("Escoge la temporada y el episodio")
                    } else {
                        auto = Auto.PLAY
                        setStatus("Abriendo «$knownTitle»…")
                    }
                    webView.loadUrl(url)
                } else if (++autoTries < 4) {
                    handler.postDelayed(this, 1500) // resultados que cargan con JavaScript
                } else {
                    stopAuto("No la encontré en este sitio. Revisa los resultados.")
                }
            }
        }
    }

    /** Intenta arrancar el reproductor de la página: play() y un toque real en el iframe o video. */
    private val tryPlay: Runnable = object : Runnable {
        override fun run() {
            if (auto != Auto.PLAY) return
            autoTries++
            setStatus("Iniciando el video… ($autoTries)")
            webView.evaluateJavascript(PLAY_JS) { raw ->
                if (auto != Auto.PLAY) return@evaluateJavascript
                val o = jsResult(raw)
                if (o != null && o.has("x")) {
                    val scale = webView.width / o.optDouble("w", webView.width.toDouble()).coerceAtLeast(1.0)
                    val x = (o.optDouble("x") * scale).toFloat()
                    val y = (o.optDouble("y") * scale).toFloat()
                    handler.postDelayed({ if (auto == Auto.PLAY) tapWeb(x, y) }, 400)
                }
                if (autoTries < 7) handler.postDelayed(this, 3500)
            }
        }
    }

    private fun tapWeb(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        webView.dispatchTouchEvent(down)
        down.recycle()
        val up = MotionEvent.obtain(t, t + 70, MotionEvent.ACTION_UP, x, y, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        webView.dispatchTouchEvent(up)
        up.recycle()
    }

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
