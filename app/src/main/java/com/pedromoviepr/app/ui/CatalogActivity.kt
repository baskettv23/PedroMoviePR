package com.pedromoviepr.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.ItemKind
import com.pedromoviepr.app.data.MediaEntry
import com.pedromoviepr.app.data.Repository
import com.pedromoviepr.app.data.Store
import com.pedromoviepr.app.data.Tmdb
import com.pedromoviepr.app.data.TorrentAddon
import com.pedromoviepr.app.data.TorrentResult
import com.pedromoviepr.app.data.TorrentSites
import com.pedromoviepr.app.data.TmdbItem
import com.pedromoviepr.app.player.PlayerActivity
import com.pedromoviepr.app.torrent.TorrentEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.util.Locale

/** Catálogo de TMDB. Al elegir un título se busca en los sitios web o en las listas del usuario. */
class CatalogActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, focusSearch: Boolean = false) =
            ctx.startActivity(Intent(ctx, CatalogActivity::class.java).putExtra("focus_search", focusSearch))
    }

    private lateinit var grid: RecyclerView
    private lateinit var message: TextView
    private lateinit var loading: ProgressBar
    private lateinit var search: EditText
    private lateinit var typeTabs: LinearLayout
    private lateinit var listTabs: LinearLayout
    private val adapter = PosterAdapter({ playDirect(it) }, { showDetail(it) })

    private var tv = false
    private var listName = "Tendencias"
    private var query: String? = null
    private var page = 1
    private var endReached = false
    private var job: Job? = null
    private val imdbOf = HashMap<Pair<Boolean, Int>, String>()

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.capFontScale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContentView(R.layout.activity_catalog)

        grid = findViewById(R.id.grid)
        message = findViewById(R.id.message)
        loading = findViewById(R.id.loading)
        search = findViewById(R.id.search)
        typeTabs = findViewById(R.id.typeTabs)
        listTabs = findViewById(R.id.listTabs)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnKey).setOnClickListener { settings() }

        val dm = resources.displayMetrics
        val span = ((dm.widthPixels / dm.density - 28) / 140).toInt().coerceIn(3, 9)
        val lm = GridLayoutManager(this, span)
        grid.layoutManager = lm
        grid.adapter = adapter
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (job?.isActive != true && !endReached && lm.findLastVisibleItemPosition() >= adapter.itemCount - span * 2) {
                    loadPage(page + 1)
                }
            }
        })

        search.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                val q = v.text.toString().trim()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                if (q.length >= 2) {
                    Store.addRecentSearch(q)
                    query = q
                    updateTabs()
                    loadPage(1)
                    grid.requestFocus()
                }
                true
            } else false
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (query != null) {
                    query = null
                    search.setText("")
                    updateTabs()
                    loadPage(1)
                } else finish()
            }
        })

        updateTabs()
        if (Tmdb.hasKey()) loadPage(1) else askKey()
        TorrentEngine.warmUp(this)
        if (intent.getBooleanExtra("focus_search", false)) search.post {
            search.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun tab(parent: LinearLayout, label: String, active: Boolean, onClick: () -> Unit) {
        val t = LayoutInflater.from(this).inflate(R.layout.item_tab, parent, false) as TextView
        t.text = label
        t.alpha = if (active) 1f else 0.55f
        t.setOnClickListener { onClick() }
        parent.addView(t)
    }

    private fun updateTabs() {
        typeTabs.removeAllViews()
        listTabs.removeAllViews()
        if (query != null) {
            tab(typeTabs, "Resultados: ${query}", true) {}
            tab(typeTabs, "🧲 Buscar «${query}» en todas las páginas", false) { searchAllSites(query!!) }
            tab(typeTabs, "✕ Limpiar", false) { onBackPressedDispatcher.onBackPressed() }
            return
        }
        tab(typeTabs, "🎬 Películas", !tv) { if (tv) { tv = false; listName = "Tendencias"; updateTabs(); loadPage(1) } }
        tab(typeTabs, "📺 Series", tv) { if (!tv) { tv = true; listName = "Tendencias"; updateTabs(); loadPage(1) } }
        val lists = if (tv) Tmdb.TV_LISTS else Tmdb.MOVIE_LISTS
        for (name in lists.keys) {
            tab(listTabs, name, name == listName) { listName = name; updateTabs(); loadPage(1) }
        }
    }

    private fun loadPage(p: Int) {
        if (!Tmdb.hasKey()) {
            showMessage("Agrega tu clave de TMDB para ver el catálogo.")
            return
        }
        job?.cancel()
        if (p == 1) {
            adapter.items = emptyList()
            endReached = false
        }
        loading.visibility = View.VISIBLE
        val q = query
        job = lifecycleScope.launch {
            runCatching {
                if (q != null) Tmdb.search(q, p)
                else Tmdb.browse((if (tv) Tmdb.TV_LISTS else Tmdb.MOVIE_LISTS)[listName] ?: "trending/movie/week", tv, p)
            }.onSuccess { list ->
                page = p
                if (list.isEmpty()) endReached = true
                val merged = if (p == 1) list else adapter.items + list.filter { n -> adapter.items.none { it.id == n.id && it.isTv == n.isTv } }
                adapter.items = merged
                showMessage(if (merged.isEmpty()) "Sin resultados" else null)
                if (p == 1) grid.scrollToPosition(0)
            }.onFailure {
                if (p == 1) showMessage("No se pudo cargar TMDB.\n${it.message ?: ""}")
            }
            loading.visibility = View.GONE
        }
    }

    private fun showMessage(text: String?) {
        message.text = text
        message.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun askKey() {
        val input = EditText(this).apply {
            hint = "Clave API o token de lectura"
            setText(Store.tmdbKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val info = TextView(this).apply {
            text = "Es gratis: crea una cuenta en themoviedb.org → Configuración → API y copia la «Clave de la API»."
            setTextColor(Color.LTGRAY)
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(info)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Clave de TMDB")
            .setView(box)
            .setPositiveButton("Guardar") { _, _ ->
                Store.tmdbKey = input.text.toString()
                loadPage(1)
            }
            .setNegativeButton("Cancelar") { _, _ -> if (!Tmdb.hasKey()) showMessage("Agrega tu clave de TMDB para ver el catálogo.") }
            .show()
    }

    // ------------------------------------------------------------------ ajustes

    private fun settings() {
        val q = Store.torrentQuality
        val labels = arrayOf(
            "🔑  Clave de TMDB",
            "🧲  Add-ons de torrents" + if (TorrentAddon.configured()) "  (${Store.torrentAddons.size})" else "  (sin configurar)",
            "🎞  Calidad automática: " + if (q >= 2160) "4K" else "${q}p",
            "🌐  Páginas de torrents integradas",
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Ajustes")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> askKey()
                    1 -> askAddon(null)
                    2 -> askQuality()
                    else -> askSites()
                }
            }
            .show()
    }

    private fun askAddon(then: (() -> Unit)?) {
        val input = EditText(this).apply {
            hint = "https://…/manifest.json\n(uno por línea)"
            setText(Store.torrentAddons.joinToString("\n"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 6
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val info = TextView(this).apply {
            text = "Pega los enlaces de tus add-ons de torrents de Stremio (Torrentio, Comet, MediaFusion…), uno por línea. " +
                "La app busca en todos a la vez y elige el mejor torrent."
            setTextColor(Color.LTGRAY)
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(info)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        fun save(extra: String?) {
            val lines = input.text.toString().split('\n', ' ', ',').map { it.trim() }.filter { it.length > 8 } + listOfNotNull(extra)
            Store.torrentAddons = lines.map { TorrentAddon.normalize(it) }
            if (Store.torrentAddons.isNotEmpty()) then?.invoke()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Add-ons de torrents")
            .setView(box)
            .setPositiveButton("Guardar") { _, _ -> save(null) }
            .setNeutralButton("+ Torrentio español") { _, _ ->
                save(TorrentAddon.TORRENTIO_ES)
                Toast.makeText(this, "Torrentio en español agregado", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun askSites() {
        val sites = TorrentSites.ALL
        val off = Store.disabledSites.toMutableSet()
        val checked = BooleanArray(sites.size) { sites[it].id !in off }
        MaterialAlertDialogBuilder(this)
            .setTitle("Buscar también en")
            .setMultiChoiceItems(sites.map { it.name }.toTypedArray(), checked) { _, i, on ->
                if (on) off.remove(sites[i].id) else off.add(sites[i].id)
            }
            .setPositiveButton("Guardar") { _, _ -> Store.disabledSites = off }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun askQuality() {
        val values = intArrayOf(2160, 1080, 720)
        val labels = arrayOf("4K (necesita internet rápido)", "1080p (recomendado)", "720p (arranca más rápido)")
        MaterialAlertDialogBuilder(this)
            .setTitle("Calidad al reproducir directo")
            .setSingleChoiceItems(labels, values.indexOf(Store.torrentQuality).coerceAtLeast(1)) { d, which ->
                Store.torrentQuality = values[which]
                d.dismiss()
            }
            .show()
    }

    // ------------------------------------------------------------------ detalle y torrents

    /** Toque: busca el mejor torrent y lo reproduce directo. En series primero se elige el episodio. */
    private fun playDirect(item: TmdbItem) {
        if (item.isTv) pickEpisode(item) { s, e, name -> findTorrents(item, s, e, name, auto = true) }
        else findTorrents(item, null, null, null, auto = true)
    }

    private fun showDetail(item: TmdbItem) {
        prefetch(item)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_detail, null)
        view.findViewById<ImageView>(R.id.backdrop).load(item.backdrop ?: item.poster)
        view.findViewById<TextView>(R.id.title).text = item.title
        val meta = listOfNotNull(
            if (item.isTv) "Serie" else "Película",
            item.year.ifEmpty { null },
            if (item.rating > 0) String.format(Locale.US, "★ %.1f", item.rating) else null,
            item.originalTitle.takeIf { !it.equals(item.title, true) },
        ).joinToString("  ·  ")
        view.findViewById<TextView>(R.id.meta).text = meta
        view.findViewById<TextView>(R.id.overview).text = item.overview.ifEmpty { "Sin sinopsis." }

        val dialog = MaterialAlertDialogBuilder(this).setView(view).setNegativeButton("Cerrar", null).create()
        val sites = view.findViewById<LinearLayout>(R.id.sites)
        if (item.isTv) {
            addSiteButton(sites, "▶  Elegir episodio y reproducir") {
                dialog.dismiss()
                pickEpisode(item) { s, e, name -> findTorrents(item, s, e, name, auto = true) }
            }
            addSiteButton(sites, "🧲  Elegir episodio y ver torrents") {
                dialog.dismiss()
                pickEpisode(item) { s, e, name -> findTorrents(item, s, e, name, auto = false) }
            }
        } else {
            addSiteButton(sites, "▶  Reproducir (mejor torrent)") {
                dialog.dismiss()
                findTorrents(item, null, null, null, auto = true)
            }
            addSiteButton(sites, "🧲  Ver todos los torrents") {
                dialog.dismiss()
                findTorrents(item, null, null, null, auto = false)
            }
        }
        if (Store.sources().isNotEmpty()) {
            addSiteButton(sites, "📋  Mis listas M3U / Xtream") {
                dialog.dismiss()
                searchLists(item)
            }
        }
        dialog.show()
        sites.getChildAt(0)?.requestFocus()
    }

    /** Temporada → episodio. */
    private fun prefetch(item: TmdbItem) {
        if (Tmdb.hasKey()) lifecycleScope.launch { runCatching { Tmdb.imdbId(item) } }
    }

    private fun pickEpisode(item: TmdbItem, onPick: (Int, Int, String) -> Unit) {
        prefetch(item)
        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            val seasons = runCatching { Tmdb.seasons(item.id) }.getOrElse { emptyList() }
            loading.visibility = View.GONE
            if (seasons.isEmpty()) {
                Toast.makeText(this@CatalogActivity, "No se encontraron temporadas", Toast.LENGTH_LONG).show()
                return@launch
            }
            MaterialAlertDialogBuilder(this@CatalogActivity)
                .setTitle(item.title)
                .setItems(seasons.map { "${it.name}  ·  ${it.episodes} episodios" }.toTypedArray()) { _, which ->
                    val season = seasons[which]
                    loading.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        val eps = runCatching { Tmdb.episodes(item.id, season.number) }.getOrElse { emptyList() }
                            .ifEmpty { (1..season.episodes).map { Tmdb.Episode(it, "") } }
                        loading.visibility = View.GONE
                        MaterialAlertDialogBuilder(this@CatalogActivity)
                            .setTitle("${item.title} · ${season.name}")
                            .setItems(eps.map { e -> "${e.number}. ${e.name.ifEmpty { "Episodio ${e.number}" }}" }.toTypedArray()) { _, i ->
                                onPick(season.number, eps[i].number, eps[i].name)
                            }
                            .show()
                    }
                }
                .show()
        }
    }

    /** Busca los torrents del título en el add-on. auto = elige el mejor y lo reproduce. */
    private fun findTorrents(item: TmdbItem, season: Int?, episode: Int?, epName: String?, auto: Boolean) {
        if (!TorrentAddon.configured()) {
            askAddon { findTorrents(item, season, episode, epName, auto) }
            return
        }
        val label = if (season != null) "T$season E$episode" else item.title
        loading.visibility = View.VISIBLE
        Toast.makeText(this, "Buscando torrents de «$label»…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = runCatching {
                val imdb = Tmdb.imdbId(item)
                imdbOf[item.isTv to item.id] = imdb
                TorrentAddon.search(imdb, season, episode, item.title, item.originalTitle, item.year)
            }
            loading.visibility = View.GONE
            val list = result.getOrElse {
                MaterialAlertDialogBuilder(this@CatalogActivity)
                    .setTitle("No se pudo buscar")
                    .setMessage(it.message ?: "Error")
                    .setPositiveButton("Cambiar add-on") { _, _ -> askAddon(null) }
                    .setNegativeButton("Cerrar", null)
                    .show()
                return@launch
            }
            if (list.isEmpty()) {
                Toast.makeText(this@CatalogActivity, "No hay torrents para «$label»", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (auto) {
                val ranked = TorrentAddon.ranked(list)
                val best = ranked.first()
                Toast.makeText(
                    this@CatalogActivity,
                    "▶ ${best.qualityLabel}${if (best.spanish) " · " + best.langFlag else " · Inglés"} · " + if (best.url != null) "⚡ directo" else "👤 ${best.seeders}",
                    Toast.LENGTH_SHORT,
                ).show()
                playTorrent(item, season, episode, epName, best, ranked.drop(1).filter { it.url != null || it.seeders > 0 }.take(4))
                return@launch
            }
            val sorted = TorrentAddon.sorted(list).take(80)
            val labels = sorted.map { t ->
                val top = listOfNotNull(
                    t.qualityLabel,
                    t.sizeLabel.ifEmpty { null },
                    if (t.url != null) "⚡ directo" else "👤 ${t.seeders}",
                    t.langFlag.ifEmpty { null },
                    listOf(t.addon, t.provider).filter { it.isNotEmpty() }.distinct().joinToString(" ").ifEmpty { null },
                ).joinToString("  ·  ")
                "$top\n${t.title}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(this@CatalogActivity)
                .setTitle("Torrents · $label")
                .setItems(labels) { _, which -> playTorrent(item, season, episode, epName, sorted[which], sorted.drop(which + 1).filter { it.url != null || it.seeders > 0 }.take(3)) }
                .show()
        }
    }

    /** Busca lo escrito, tal cual, en todas las páginas de torrents y en los add-ons no hace falta. */
    private fun searchAllSites(q: String) {
        loading.visibility = View.VISIBLE
        Toast.makeText(this, "Buscando «$q» en todas las páginas…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val list = runCatching { TorrentAddon.searchText(q) }.getOrElse { emptyList() }
            loading.visibility = View.GONE
            if (list.isEmpty()) {
                Toast.makeText(this@CatalogActivity, "No se encontraron torrents de «$q»", Toast.LENGTH_LONG).show()
                return@launch
            }
            val sorted = TorrentAddon.sorted(list).take(100)
            val labels = sorted.map { t ->
                val top = listOfNotNull(
                    t.qualityLabel,
                    t.sizeLabel.ifEmpty { null },
                    "👤 ${t.seeders}",
                    t.langFlag.ifEmpty { null },
                    t.provider.ifEmpty { null },
                ).joinToString("  ·  ")
                "$top\n${t.title}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(this@CatalogActivity)
                .setTitle("Torrents · $q")
                .setItems(labels) { _, which ->
                    val t = sorted[which]
                    val entry = MediaEntry(
                        key = "bt:${t.infoHash}:-1",
                        title = t.title,
                        url = "",
                        group = "${t.qualityLabel}${if (t.sizeLabel.isNotEmpty()) " · " + t.sizeLabel else ""}",
                        kind = ItemKind.MOVIE,
                        torrent = t.magnet(t.title),
                    )
                    PlayerActivity.start(this@CatalogActivity, listOf(entry), 0)
                }
                .show()
        }
    }

    private fun playTorrent(
        item: TmdbItem, season: Int?, episode: Int?, epName: String?,
        t: TorrentResult, others: List<TorrentResult> = emptyList(),
    ) {
        val imdb = imdbOf[item.isTv to item.id]
        val tv = season != null && episode != null
        val title = if (tv) "${item.title} · T$season E$episode" + (epName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") else item.title
        fun entry(r: TorrentResult) = MediaEntry(
            key = r.url ?: "bt:${r.infoHash}:${r.fileIdx}",
            title = title,
            url = r.url ?: "",
            logo = item.poster,
            group = "${r.qualityLabel}${if (r.sizeLabel.isNotEmpty()) " · " + r.sizeLabel else ""}",
            kind = if (tv) ItemKind.EPISODE else ItemKind.MOVIE,
            torrent = if (r.url == null) r.magnet(title) else null,
            fileIdx = r.fileIdx,
            imdb = imdb,
            season = season ?: 0,
            episode = episode ?: 0,
        )
        PlayerActivity.start(this, listOf(entry(t)), 0, alternates = others.map { entry(it) })
    }

    private fun addSiteButton(parent: LinearLayout, label: String, onClick: () -> Unit) {
        val b = LayoutInflater.from(this).inflate(R.layout.item_tab, parent, false) as TextView
        b.text = label
        (b.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = (8 * resources.displayMetrics.density).toInt()
        b.setOnClickListener { onClick() }
        parent.addView(b)
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    /** Busca el título en las listas M3U/Xtream (las carga si hace falta). */
    private fun searchLists(item: TmdbItem) {
        val names = setOf(normalize(item.title), normalize(item.originalTitle)).filter { it.length >= 2 }
        loading.visibility = View.VISIBLE
        Toast.makeText(this, "Buscando «${item.title}» en tus listas…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val found = ArrayList<MediaEntry>()
            for (s in Store.sources()) {
                val cat = runCatching { Repository.load(s) }.getOrNull() ?: continue
                cat.sections.values.flatten().forEach { g ->
                    g.items.forEach { e ->
                        if (e.kind != ItemKind.LIVE) {
                            val t = normalize(e.title)
                            if (names.any { n -> t == n || t.startsWith("$n ") || t.contains(" $n ") || t.endsWith(" $n") }) found.add(e)
                        }
                    }
                }
            }
            loading.visibility = View.GONE
            if (found.isEmpty()) {
                Toast.makeText(this@CatalogActivity, "No está en tus listas", Toast.LENGTH_LONG).show()
                return@launch
            }
            val labels = found.take(60).map { e ->
                val src = Store.source(e.sourceId)?.name ?: ""
                "${e.title}\n$src · ${e.group}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(this@CatalogActivity)
                .setTitle("Encontrado en tus listas")
                .setItems(labels) { _, which ->
                    val e = found[which]
                    if (e.kind == ItemKind.SERIES) {
                        Store.source(e.sourceId)?.let { BrowseActivity.open(this@CatalogActivity, it.id, e.title) }
                    } else {
                        PlayerActivity.start(this@CatalogActivity, listOf(e.copy(logo = e.logo ?: item.poster)), 0)
                    }
                }
                .show()
        }
    }
}

class PosterAdapter(
    private val onClick: (TmdbItem) -> Unit,
    private val onLong: (TmdbItem) -> Unit,
) : RecyclerView.Adapter<CardHolder>() {
    var items: List<TmdbItem> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        CardHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: CardHolder, position: Int) {
        val it = items[position]
        h.box.layoutParams.height = (180 * h.itemView.resources.displayMetrics.density).toInt()
        h.box.requestLayout()
        h.image.scaleType = ImageView.ScaleType.CENTER_CROP
        if (it.poster != null) h.image.load(it.poster) { crossfade(true); placeholder(R.drawable.ic_movie); error(R.drawable.ic_movie) }
        else h.image.setImageResource(R.drawable.ic_movie)
        h.title.text = it.title
        h.sub.visibility = View.VISIBLE
        h.sub.text = listOfNotNull(
            it.year.ifEmpty { null },
            if (it.rating > 0) String.format(Locale.US, "★ %.1f", it.rating) else null,
            if (it.isTv) "Serie" else null,
        ).joinToString(" · ")
        h.progress.visibility = View.GONE
        h.itemView.setOnClickListener { _ -> onClick(items[h.bindingAdapterPosition]) }
        h.itemView.setOnLongClickListener { _ -> onLong(items[h.bindingAdapterPosition]); true }
    }
}
