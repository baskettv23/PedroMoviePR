package com.pedromoviepr.app.ui

import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.HistoryEntry
import com.pedromoviepr.app.data.ItemKind
import com.pedromoviepr.app.data.MediaEntry
import com.pedromoviepr.app.data.Repository
import com.pedromoviepr.app.data.Source
import com.pedromoviepr.app.data.SourceType
import com.pedromoviepr.app.data.Store
import com.pedromoviepr.app.player.PlayerActivity
import com.pedromoviepr.app.web.WebActivity
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var continueLabel: TextView
    private lateinit var continueList: RecyclerView
    private lateinit var emptyText: TextView
    private lateinit var historyAdapter: HistoryAdapter
    private lateinit var sourceAdapter: SourceAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContentView(R.layout.activity_main)

        val logo = findViewById<TextView>(R.id.logo)
        logo.text = SpannableStringBuilder().apply {
            append("Pedro", ForegroundColorSpan(Color.WHITE), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("Movie", ForegroundColorSpan(ContextCompat.getColor(this@MainActivity, R.color.red)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("PR", ForegroundColorSpan(ContextCompat.getColor(this@MainActivity, R.color.blue)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        continueLabel = findViewById(R.id.continueLabel)
        continueList = findViewById(R.id.continueList)
        emptyText = findViewById(R.id.emptyText)

        historyAdapter = HistoryAdapter(::openHistory, ::historyOptions)
        continueList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        continueList.adapter = historyAdapter

        sourceAdapter = SourceAdapter(::openSource, ::sourceOptions)
        findViewById<RecyclerView>(R.id.sourceList).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = sourceAdapter
        }

        findViewById<View>(R.id.btnAdd).setOnClickListener { editSource(null) }
        findViewById<View>(R.id.btnUrl).setOnClickListener { openUrl() }
        findViewById<View>(R.id.btnCatalog).setOnClickListener { CatalogActivity.open(this) }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun openSource(s: Source) {
        if (s.type == SourceType.WEB) WebActivity.open(this, s.url, s.id, s.name)
        else BrowseActivity.open(this, s.id)
    }

    private fun refresh() {
        val history = Store.history()
        historyAdapter.items = history
        val hasHistory = history.isNotEmpty()
        continueLabel.visibility = if (hasHistory) View.VISIBLE else View.GONE
        continueList.visibility = if (hasHistory) View.VISIBLE else View.GONE
        val sources = Store.sources()
        sourceAdapter.items = sources
        emptyText.visibility = if (sources.isEmpty()) View.VISIBLE else View.GONE
    }

    // ---------------- Continuar viendo ----------------

    private fun fmt(ms: Long): String {
        val t = ms / 1000
        return if (t >= 3600) String.format(Locale.US, "%d:%02d:%02d", t / 3600, (t % 3600) / 60, t % 60)
        else String.format(Locale.US, "%d:%02d", t / 60, t % 60)
    }

    private fun openHistory(e: HistoryEntry) {
        val page = e.item.pageUrl
        if (page != null) {
            // Los enlaces de video de las webs caducan: se vuelve a abrir la página y se detecta de nuevo
            if (e.position <= 0) { WebActivity.open(this, page, e.item.sourceId, e.item.group); return }
            MaterialAlertDialogBuilder(this)
                .setTitle(e.item.title)
                .setItems(arrayOf("▶  Reanudar desde ${fmt(e.position)}", "⟲  Reiniciar desde el principio", "✕  Quitar de Continuar viendo")) { _, which ->
                    when (which) {
                        0 -> WebActivity.open(this, page, e.item.sourceId, e.item.group, e.position)
                        1 -> WebActivity.open(this, page, e.item.sourceId, e.item.group, 0L)
                        else -> { Store.removeHistory(e.item.key); refresh() }
                    }
                }
                .show()
            return
        }
        val queue = listOfNotNull(e.item, e.next)
        if (e.item.kind == ItemKind.LIVE || e.position <= 0) {
            PlayerActivity.start(this, queue, 0, 0L)
            return
        }
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels.add("▶  Reanudar desde ${fmt(e.position)}"); actions.add { PlayerActivity.start(this, queue, 0, e.position) }
        labels.add("⟲  Reiniciar desde el principio"); actions.add { PlayerActivity.start(this, queue, 0, 0L) }
        e.next?.let { n ->
            labels.add("⏭  Siguiente: ${n.title}"); actions.add { PlayerActivity.start(this, queue, 1, 0L) }
        }
        val others = otherSources(e.item)
        if (others.isNotEmpty()) {
            labels.add("⇄  Ver en otra fuente…"); actions.add { pickOtherSource(e, others) }
        }
        labels.add("✕  Quitar de Continuar viendo"); actions.add { Store.removeHistory(e.item.key); refresh() }

        MaterialAlertDialogBuilder(this)
            .setTitle(e.item.title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    private fun historyOptions(e: HistoryEntry) {
        MaterialAlertDialogBuilder(this)
            .setTitle(e.item.title)
            .setItems(arrayOf("Quitar de Continuar viendo")) { _, _ ->
                Store.removeHistory(e.item.key); refresh()
            }
            .show()
    }

    /** Busca el mismo título en otras fuentes ya cargadas en esta sesión. */
    private fun otherSources(item: MediaEntry): List<Pair<Source, MediaEntry>> {
        val norm = item.title.lowercase().trim()
        val out = ArrayList<Pair<Source, MediaEntry>>()
        for (s in Store.sources()) {
            if (s.id == item.sourceId) continue
            val cat = Repository.cached(s.id) ?: continue
            val match = cat.sections.values.asSequence().flatten().flatMap { it.items.asSequence() }
                .firstOrNull { it.title.lowercase().trim() == norm && it.url.isNotEmpty() }
            if (match != null) out.add(s to match)
        }
        return out
    }

    private fun pickOtherSource(e: HistoryEntry, others: List<Pair<Source, MediaEntry>>) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Ver en otra fuente")
            .setItems(others.map { it.first.name }.toTypedArray()) { _, which ->
                PlayerActivity.start(this, listOf(others[which].second), 0, e.position)
            }
            .show()
    }

    // ---------------- Fuentes ----------------

    private fun sourceOptions(s: Source) {
        val list = Store.sources()
        val pos = list.indexOfFirst { it.id == s.id }
        val labels = arrayOf(
            if (s.favorite) "Quitar de favoritas" else "Marcar como favorita",
            "Mover arriba",
            "Mover abajo",
            "Editar",
            "Eliminar",
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(s.name)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> Store.upsertSource(s.copy(favorite = !s.favorite))
                    1 -> if (pos > 0) Store.moveSource(s.id, -1)
                    2 -> if (pos < list.size - 1) Store.moveSource(s.id, 1)
                    3 -> { editSource(s); return@setItems }
                    4 -> confirmDelete(s)
                }
                refresh()
            }
            .show()
    }

    private fun confirmDelete(s: Source) {
        MaterialAlertDialogBuilder(this)
            .setTitle("¿Eliminar ${s.name}?")
            .setPositiveButton("Eliminar") { _, _ -> Store.removeSource(s.id); refresh() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun editSource(existing: Source?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_source, null)
        val group = view.findViewById<RadioGroup>(R.id.typeGroup)
        val rbXtream = view.findViewById<RadioButton>(R.id.rbXtream)
        val rbWeb = view.findViewById<RadioButton>(R.id.rbWeb)
        val name = view.findViewById<EditText>(R.id.name)
        val url = view.findViewById<EditText>(R.id.url)
        val user = view.findViewById<EditText>(R.id.user)
        val pass = view.findViewById<EditText>(R.id.pass)
        val searchTpl = view.findViewById<EditText>(R.id.searchTpl)

        fun applyType(id: Int) {
            val xtream = id == R.id.rbXtream
            searchTpl.visibility = if (id == R.id.rbWeb) View.VISIBLE else View.GONE
            user.visibility = if (xtream) View.VISIBLE else View.GONE
            pass.visibility = if (xtream) View.VISIBLE else View.GONE
            url.hint = when (id) {
                R.id.rbXtream -> "Servidor (http://dominio:puerto)"
                R.id.rbWeb -> "Dirección del sitio (https://…)"
                else -> "Enlace de la lista (http://…)"
            }
        }
        group.setOnCheckedChangeListener { _, id -> applyType(id) }

        if (existing != null) {
            if (existing.type == SourceType.XTREAM) rbXtream.isChecked = true
            if (existing.type == SourceType.WEB) rbWeb.isChecked = true
            name.setText(existing.name)
            url.setText(existing.url)
            user.setText(existing.user)
            pass.setText(existing.pass)
            searchTpl.setText(existing.search)
        }
        applyType(group.checkedRadioButtonId)

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Agregar fuente" else "Editar fuente")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                val xtream = rbXtream.isChecked
                val web = rbWeb.isChecked
                var u = url.text.toString().trim()
                if (web && u.isNotEmpty() && !u.startsWith("http")) u = "https://$u"
                if (u.isEmpty() || (xtream && user.text.isBlank())) {
                    Toast.makeText(this, "Falta el enlace o el usuario", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val defaultName = runCatching { android.net.Uri.parse(Repository.xtreamHost(u)).host }.getOrNull() ?: "Mi lista"
                val s = Source(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.text.toString().trim().ifEmpty { defaultName },
                    type = when {
                        xtream -> SourceType.XTREAM
                        web -> SourceType.WEB
                        else -> SourceType.M3U
                    },
                    url = u,
                    user = user.text.toString().trim(),
                    pass = pass.text.toString().trim(),
                    favorite = existing?.favorite ?: false,
                    plays = existing?.plays ?: 0,
                    search = if (web) searchTpl.text.toString().trim() else "",
                )
                Store.upsertSource(s)
                refresh()
                if (existing == null) openSource(s)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun openUrl() {
        val input = EditText(this).apply {
            hint = "https://…/video.m3u8 o .mp4"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val box = LinearLayout(this).apply { setPadding(48, 16, 48, 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Reproducir un enlace")
            .setView(box)
            .setPositiveButton("Reproducir") { _, _ ->
                val u = input.text.toString().trim()
                if (u.isNotEmpty()) {
                    val kind = if (u.contains("m3u8", true) && !u.contains("vod", true)) ItemKind.LIVE else ItemKind.MOVIE
                    PlayerActivity.start(this, listOf(MediaEntry(key = u, title = u.substringAfterLast('/').substringBefore('?').ifEmpty { "Video" }, url = u, kind = kind)), 0)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
