package com.pedromoviepr.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.Catalog
import com.pedromoviepr.app.data.Group
import com.pedromoviepr.app.data.ItemKind
import com.pedromoviepr.app.data.MediaEntry
import com.pedromoviepr.app.data.Repository
import com.pedromoviepr.app.data.SECTION_SERIES
import com.pedromoviepr.app.data.Source
import com.pedromoviepr.app.data.Store
import com.pedromoviepr.app.player.PlayerActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.Normalizer

class BrowseActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, sourceId: String, query: String? = null) {
            ctx.startActivity(Intent(ctx, BrowseActivity::class.java).putExtra("source", sourceId).putExtra("query", query))
        }
    }

    private lateinit var source: Source
    private var catalog: Catalog? = null
    private var section: String = ""
    private var groups: List<Group> = emptyList()
    private var groupIndex = 0
    private var openSeries: MediaEntry? = null
    private var searchJob: Job? = null

    private lateinit var titleText: TextView
    private lateinit var header: TextView
    private lateinit var message: TextView
    private lateinit var loading: ProgressBar
    private lateinit var tabs: LinearLayout
    private lateinit var search: EditText
    private lateinit var recentRow: LinearLayout
    private lateinit var recentScroll: View
    private lateinit var categories: RecyclerView
    private lateinit var grid: RecyclerView
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var mediaAdapter: MediaAdapter
    private lateinit var gridLayout: GridLayoutManager

    /** Columnas según el ancho real de la cuadrícula: todas las tarjetas del mismo tamaño. */
    private fun fitGrid() {
        val w = grid.width - grid.paddingLeft - grid.paddingRight
        if (w <= 0) return
        val d = resources.displayMetrics.density
        val live = mediaAdapter.liveMode
        val target = (if (live) 175 else 135) * d
        val span = (w / target).toInt().coerceIn(2, 8)
        val cardW = w / span
        if (span != gridLayout.spanCount || cardW != mediaAdapter.cardWidth) {
            gridLayout.spanCount = span
            mediaAdapter.cardWidth = cardW
        }
    }

    private fun showItems(list: List<com.pedromoviepr.app.data.MediaEntry>) {
        val live = list.isNotEmpty() && list.count { it.kind == ItemKind.LIVE } * 2 > list.size
        mediaAdapter.liveMode = live
        mediaAdapter.items = list
        grid.post { fitGrid() }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.capFontScale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val s = Store.source(intent.getStringExtra("source"))
        if (s == null) { finish(); return }
        source = s
        setContentView(R.layout.activity_browse)

        titleText = findViewById(R.id.title)
        header = findViewById(R.id.header)
        message = findViewById(R.id.message)
        loading = findViewById(R.id.loading)
        tabs = findViewById(R.id.tabs)
        search = findViewById(R.id.search)
        recentRow = findViewById(R.id.recentRow)
        recentScroll = findViewById(R.id.recentScroll)
        categories = findViewById(R.id.categories)
        grid = findViewById(R.id.grid)

        titleText.text = source.name
        findViewById<View>(R.id.btnBack).setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        findViewById<View>(R.id.btnReload).setOnClickListener { load(force = true) }

        categoryAdapter = CategoryAdapter { selectGroup(it) }
        categories.layoutManager = LinearLayoutManager(this)
        categories.adapter = categoryAdapter

        mediaAdapter = MediaAdapter { pos -> onItemClick(pos) }
        val dm = resources.displayMetrics
        val screenDp = dm.widthPixels / dm.density
        // Categorías: ~24 % de la pantalla (más angosto en teléfono, más ancho en TV)
        categories.layoutParams.width = ((screenDp * 0.24f).coerceIn(120f, 250f) * dm.density).toInt()
        categories.requestLayout()
        gridLayout = GridLayoutManager(this, 4)
        grid.layoutManager = gridLayout
        grid.adapter = mediaAdapter
        grid.setHasFixedSize(true)
        grid.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) fitGrid() }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    delay(300)
                    runSearch(s?.toString().orEmpty())
                }
            }
        })
        search.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                val q = v.text.toString()
                Store.addRecentSearch(q)
                refreshRecent()
                runSearch(q)
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                grid.requestFocus()
                true
            } else false
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    openSeries != null -> closeSeries()
                    search.text.isNotEmpty() -> search.setText("")
                    else -> finish()
                }
            }
        })

        refreshRecent()
        load()
    }

    private fun setLoading(on: Boolean) {
        loading.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun showMessage(text: String?) {
        message.text = text
        message.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun load(force: Boolean = false) {
        setLoading(true)
        showMessage(if (Repository.cached(source.id) == null || force) "Cargando ${source.name}…" else null)
        lifecycleScope.launch {
            runCatching { Repository.load(source, force) }
                .onSuccess { cat ->
                    catalog = cat
                    showMessage(null)
                    buildTabs()
                    val q = intent.getStringExtra("query")
                    if (q != null && section.isEmpty()) {
                        intent.removeExtra("query")
                        section = if (cat.sections.containsKey(SECTION_SERIES)) SECTION_SERIES else ""
                        search.setText(q)
                    }
                    val keep = section.takeIf { cat.sections.containsKey(it) }
                    selectSection(keep ?: cat.sections.keys.first())
                }
                .onFailure { showMessage("No se pudo cargar la fuente.\n${it.message ?: ""}\n\nRevisa el enlace o toca Actualizar.") }
            setLoading(false)
        }
    }

    private fun buildTabs() {
        tabs.removeAllViews()
        val cat = catalog ?: return
        for (name in cat.sections.keys) {
            val count = cat.sections[name]?.sumOf { it.items.size } ?: 0
            val tab = LayoutInflater.from(this).inflate(R.layout.item_tab, tabs, false) as TextView
            tab.text = "$name  $count"
            tab.tag = name
            tab.setOnClickListener { selectSection(name) }
            tabs.addView(tab)
        }
    }

    private fun selectSection(name: String) {
        val cat = catalog ?: return
        section = name
        openSeries = null
        groups = cat.sections[name] ?: emptyList()
        for (i in 0 until tabs.childCount) {
            val t = tabs.getChildAt(i) as TextView
            t.alpha = if (t.tag == name) 1f else 0.55f
        }
        categoryAdapter.items = groups.map { "${it.name}  (${it.items.size})" }
        categories.visibility = View.VISIBLE
        search.hint = "Buscar en $name"
        if (search.text.isNotEmpty()) runSearch(search.text.toString()) else selectGroup(0)
    }

    private fun selectGroup(i: Int) {
        if (groups.isEmpty()) {
            showItems(emptyList())
            header.text = ""
            showMessage("No hay contenido en esta sección")
            return
        }
        openSeries = null
        groupIndex = i.coerceIn(0, groups.size - 1)
        categoryAdapter.selected = groupIndex
        val g = groups[groupIndex]
        header.text = "$section › ${g.name} · ${g.items.size}"
        showMessage(null)
        showItems(g.items)
        grid.scrollToPosition(0)
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    private fun runSearch(raw: String) {
        val q = normalize(raw.trim())
        if (openSeries != null) return
        if (q.length < 2) {
            if (groups.isNotEmpty()) selectGroup(groupIndex)
            return
        }
        val results = groups.asSequence().flatMap { it.items.asSequence() }
            .filter { normalize(it.title).contains(q) }
            .take(600).toList()
        header.text = "Resultados para «${raw.trim()}» en $section · ${results.size}"
        showItems(results)
        showMessage(if (results.isEmpty()) "Sin resultados" else null)
        grid.scrollToPosition(0)
    }

    private fun refreshRecent() {
        recentRow.removeAllViews()
        val recent = Store.recentSearches()
        recentScroll.visibility = if (recent.isEmpty()) View.GONE else View.VISIBLE
        for (q in recent) {
            val b = LayoutInflater.from(this).inflate(R.layout.item_tab, recentRow, false) as TextView
            b.text = "🕘 $q"
            b.textSize = 13f
            b.setOnClickListener {
                search.setText(q)
                search.setSelection(q.length)
                runSearch(q)
            }
            recentRow.addView(b)
        }
    }

    private fun onItemClick(pos: Int) {
        val list = mediaAdapter.items
        if (pos !in list.indices) return
        val item = list[pos]
        if (search.text.isNotBlank()) {
            Store.addRecentSearch(search.text.toString())
            refreshRecent()
        }
        if (item.kind == ItemKind.SERIES) {
            openSeriesItem(item)
        } else {
            PlayerActivity.start(this, list, pos)
        }
    }

    private fun openSeriesItem(series: MediaEntry) {
        setLoading(true)
        lifecycleScope.launch {
            runCatching { Repository.episodes(source, series) }
                .onSuccess { eps ->
                    openSeries = series
                    header.text = "${series.title} · ${eps.size} episodios  (Atrás para volver)"
                    showItems(eps)
                    showMessage(if (eps.isEmpty()) "Esta serie no tiene episodios" else null)
                    grid.scrollToPosition(0)
                    grid.post { grid.getChildAt(0)?.requestFocus() }
                }
                .onFailure { showMessage("No se pudieron cargar los episodios\n${it.message ?: ""}") }
            setLoading(false)
        }
    }

    private fun closeSeries() {
        openSeries = null
        if (search.text.isNotBlank()) runSearch(search.text.toString()) else selectGroup(groupIndex)
    }
}
