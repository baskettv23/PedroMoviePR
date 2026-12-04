package com.pedromoviepr.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
import com.pedromoviepr.app.data.Source
import com.pedromoviepr.app.data.SourceType
import com.pedromoviepr.app.data.Store
import com.pedromoviepr.app.data.Tmdb
import com.pedromoviepr.app.data.TmdbItem
import com.pedromoviepr.app.player.PlayerActivity
import com.pedromoviepr.app.web.WebActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/** Catálogo de TMDB. Al elegir un título se busca en los sitios web o en las listas del usuario. */
class CatalogActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, CatalogActivity::class.java))

        fun searchUrl(s: Source, query: String): String {
            val enc = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
            val tpl = s.search.ifBlank {
                val u = Uri.parse(s.url)
                "${u.scheme ?: "https"}://${u.host}/?s={q}"
            }
            return if (tpl.contains("{q}")) tpl.replace("{q}", enc) else tpl + enc
        }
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
        findViewById<View>(R.id.btnKey).setOnClickListener { askKey() }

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

    // ------------------------------------------------------------------ detalle y búsqueda

    /** Toque: busca y reproduce en el sitio web principal (favorito o primero de la lista). */
    private fun playDirect(item: TmdbItem) {
        val site = Store.sources().firstOrNull { it.type == SourceType.WEB }
        if (site == null) { showDetail(item); return }
        openAuto(site, item)
    }

    private fun openAuto(s: Source, item: TmdbItem) {
        WebActivity.open(
            this, searchUrl(s, item.title), s.id, s.name,
            title = item.title, poster = item.poster, auto = true, year = item.year, isTv = item.isTv,
        )
    }

    private fun showDetail(item: TmdbItem) {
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
        val webSources = Store.sources().filter { it.type == SourceType.WEB }
        for (s in webSources) {
            addSiteButton(sites, (if (item.isTv) "🌐  " else "▶  ") + s.name) {
                dialog.dismiss()
                openAuto(s, item)
            }
        }
        if (Store.sources().any { it.type != SourceType.WEB }) {
            addSiteButton(sites, "📋  Mis listas M3U / Xtream") {
                dialog.dismiss()
                searchLists(item)
            }
        }
        if (webSources.isEmpty()) {
            sites.addView(TextView(this).apply {
                text = "Agrega un sitio web en «+ Fuente» para buscar ahí."
                setTextColor(Color.LTGRAY)
                textSize = 13f
            })
        }
        dialog.show()
        sites.getChildAt(0)?.requestFocus()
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
            for (s in Store.sources().filter { it.type != SourceType.WEB }) {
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
