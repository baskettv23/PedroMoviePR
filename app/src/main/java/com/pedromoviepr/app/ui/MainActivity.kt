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
import com.pedromoviepr.app.data.Updater
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.pedromoviepr.app.player.PlayerActivity
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var continueLabel: TextView
    private lateinit var continueList: RecyclerView
    private lateinit var emptyText: TextView
    private lateinit var historyAdapter: HistoryAdapter
    private lateinit var sourceAdapter: SourceAdapter

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.capFontScale())
    }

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
        // Sombra de color detrás del logo
        logo.setShadowLayer(18f, 0f, 0f, 0x66E4002B)
        findViewById<TextView>(R.id.greeting).text = greeting()
        versionChip = findViewById(R.id.versionChip)
        versionChip.setOnClickListener { checkUpdate(manual = true) }
        showVersion(null)
        buildTiles()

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

        // Busca actualizaciones sola cada 6 horas
        if (System.currentTimeMillis() - Store.lastUpdateCheck > 6 * 3600_000L) checkUpdate(manual = false)
    }

    // ---------------- Inicio ----------------

    private lateinit var versionChip: TextView
    private var updateTile: Tile? = null
    private var available: Updater.Release? = null

    private class Tile(val view: View, val title: TextView, val sub: TextView)

    private fun greeting(): SpannableStringBuilder {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val (text, color) = when (h) {
            in 5..11 -> "☀️ Buenos días" to 0xFFFFC857.toInt()
            in 12..18 -> "🌤 Buenas tardes" to 0xFFFF8A3D.toInt()
            else -> "🌙 Buenas noches" to 0xFFB794FF.toInt()
        }
        return SpannableStringBuilder().apply {
            append(text, ForegroundColorSpan(color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(" · ¿qué vamos a ver hoy?", ForegroundColorSpan(Color.WHITE), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Tarjetas de colores de la parte de arriba. */
    private fun buildTiles() {
        val box = findViewById<LinearLayout>(R.id.tiles)
        box.removeAllViews()
        fun tile(emoji: String, title: String, sub: String, color: Int, onClick: () -> Unit): Tile {
            val bg = android.graphics.drawable.StateListDrawable().apply {
                val r = dp(16).toFloat()
                fun shape(fill: Int, stroke: Int, w: Int) = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    intArrayOf(fill, ContextCompat.getColor(this@MainActivity, R.color.surface)),
                ).apply { cornerRadius = r; setStroke(w, stroke) }
                val tint = (color and 0x00FFFFFF) or 0x40000000
                val tintFocus = (color and 0x00FFFFFF) or 0x80000000.toInt()
                addState(intArrayOf(android.R.attr.state_focused), shape(tintFocus, color, dp(3)))
                addState(intArrayOf(android.R.attr.state_pressed), shape(tintFocus, color, dp(2)))
                addState(intArrayOf(), shape(tint, (color and 0x00FFFFFF) or 0x55000000, dp(1)))
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg
                isFocusable = true
                isClickable = true
                setPadding(dp(16), dp(14), dp(16), dp(14))
                setOnClickListener { onClick() }
                setOnFocusChangeListener { v, f -> v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(140).start() }
            }
            card.addView(TextView(this).apply { text = emoji; textSize = 28f })
            val t = TextView(this).apply {
                text = title
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(color)
                setPadding(0, dp(6), 0, 0)
            }
            val st = TextView(this).apply {
                text = sub
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_dim))
            }
            card.addView(t)
            card.addView(st)
            box.addView(card, LinearLayout.LayoutParams(dp(176), dp(132)).apply { marginEnd = dp(12) })
            return Tile(card, t, st)
        }
        val first = tile("🎬", "Películas y series", "Catálogo y torrents", 0xFFFF4D6D.toInt()) { CatalogActivity.open(this) }
        tile("🔎", "Buscar", "En todas las páginas", 0xFF4FD1FF.toInt()) { CatalogActivity.open(this, focusSearch = true) }
        tile("📡", "Telegram", "Buscar listas latinas", 0xFF2AABEE.toInt()) { TelegramActivity.open(this) }
        tile("🔗", "Enlace o magnet", "Reproducir directo", 0xFF4ADE80.toInt()) { openUrl() }
        tile("➕", "Agregar fuente", "Lista M3U o Xtream", 0xFFFFC857.toInt()) { editSource(null) }
        updateTile = tile("⬆️", "Actualizar", "Buscar versión nueva", 0xFFB794FF.toInt()) { checkUpdate(manual = true) }
        first.view.post { first.view.requestFocus() }
    }

    private fun showVersion(newer: Updater.Release?) {
        val cur = Updater.currentVersion(this)
        versionChip.text = if (newer != null) "⬆ Nueva v${newer.version}" else "v$cur"
        versionChip.setTextColor(if (newer != null) 0xFF4ADE80.toInt() else ContextCompat.getColor(this, R.color.text_dim))
        updateTile?.let {
            it.sub.text = if (newer != null) "¡Nueva v${newer.version} lista!" else "Tienes la v$cur"
            it.sub.setTextColor(if (newer != null) 0xFF4ADE80.toInt() else ContextCompat.getColor(this, R.color.text_dim))
        }
    }

    private fun checkUpdate(manual: Boolean) {
        available?.let { if (manual) { askUpdate(it); return } }
        if (manual) {
            updateTile?.sub?.text = "Buscando…"
            Toast.makeText(this, "Buscando actualizaciones…", Toast.LENGTH_SHORT).show()
        }
        lifecycleScope.launch {
            val rel = runCatching { Updater.check(this@MainActivity) }
            val r = rel.getOrNull()
            available = r
            showVersion(r)
            when {
                rel.isFailure && manual -> Toast.makeText(this@MainActivity, "No se pudo buscar: ${rel.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                r == null && manual -> Toast.makeText(this@MainActivity, "Ya tienes la última versión 👍", Toast.LENGTH_SHORT).show()
                r != null && (manual || Store.updatePrompted != r.version) -> {
                    Store.updatePrompted = r.version
                    askUpdate(r)
                }
            }
        }
    }

    private fun askUpdate(r: Updater.Release) {
        val notes = r.notes.lines().filter { it.isNotBlank() && !it.startsWith("Co-Authored-By") && !it.startsWith("Claude-Session") }.take(12).joinToString("\n").ifEmpty { "Mejoras y arreglos." }
        MaterialAlertDialogBuilder(this)
            .setTitle("Nueva versión ${r.version}")
            .setMessage("Tienes la ${Updater.currentVersion(this)}.\n\n$notes")
            .setPositiveButton("Actualizar ahora") { _, _ -> downloadUpdate(r) }
            .setNegativeButton("Más tarde", null)
            .show()
    }

    private fun downloadUpdate(r: Updater.Release) {
        if (!Updater.canInstall(this)) {
            Toast.makeText(this, "Permite «Instalar apps desconocidas» para PedroMoviePR y vuelve a tocar Actualizar", Toast.LENGTH_LONG).show()
            return
        }
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val label = TextView(this).apply { setTextColor(Color.WHITE); text = "Descargando… 0%"; setPadding(0, dp(8), 0, 0) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(label)
        }
        val dialog = MaterialAlertDialogBuilder(this).setTitle("Actualizando a ${r.version}").setView(box).setCancelable(false).show()
        lifecycleScope.launch {
            runCatching {
                Updater.download(this@MainActivity, r) { p -> bar.progress = p; label.text = "Descargando… $p%" }
            }.onSuccess { apk ->
                dialog.dismiss()
                Updater.install(this@MainActivity, apk)
            }.onFailure {
                dialog.dismiss()
                Toast.makeText(this@MainActivity, "No se pudo descargar: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun openSource(s: Source) {
        BrowseActivity.open(this, s.id)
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
        val name = view.findViewById<EditText>(R.id.name)
        val url = view.findViewById<EditText>(R.id.url)
        val user = view.findViewById<EditText>(R.id.user)
        val pass = view.findViewById<EditText>(R.id.pass)

        fun applyType(id: Int) {
            val xtream = id == R.id.rbXtream
            user.visibility = if (xtream) View.VISIBLE else View.GONE
            pass.visibility = if (xtream) View.VISIBLE else View.GONE
            url.hint = when (id) {
                R.id.rbXtream -> "Servidor (http://dominio:puerto)"
                else -> "Enlace de la lista (http://…)"
            }
        }
        group.setOnCheckedChangeListener { _, id -> applyType(id) }

        if (existing != null) {
            if (existing.type == SourceType.XTREAM) rbXtream.isChecked = true
            name.setText(existing.name)
            url.setText(existing.url)
            user.setText(existing.user)
            pass.setText(existing.pass)
        }
        applyType(group.checkedRadioButtonId)

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Agregar fuente" else "Editar fuente")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                val xtream = rbXtream.isChecked
                val u = url.text.toString().trim()
                if (u.isEmpty() || (xtream && user.text.isBlank())) {
                    Toast.makeText(this, "Falta el enlace o el usuario", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val defaultName = runCatching { android.net.Uri.parse(Repository.xtreamHost(u)).host }.getOrNull() ?: "Mi lista"
                val s = Source(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.text.toString().trim().ifEmpty { defaultName },
                    type = if (xtream) SourceType.XTREAM else SourceType.M3U,
                    url = u,
                    user = user.text.toString().trim(),
                    pass = pass.text.toString().trim(),
                    favorite = existing?.favorite ?: false,
                    plays = existing?.plays ?: 0,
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
            hint = "https://…/video.m3u8, .mp4 o magnet:?…"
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
                if (u.startsWith("magnet:", true)) {
                    val name = Regex("[?&]dn=([^&]+)").find(u)?.groupValues?.get(1)
                        ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() } ?: "Torrent"
                    val hash = Regex("btih:([a-zA-Z0-9]+)").find(u)?.groupValues?.get(1)?.lowercase() ?: u
                    PlayerActivity.start(this, listOf(MediaEntry(key = "bt:$hash:-1", title = name, url = "", kind = ItemKind.MOVIE, torrent = u)), 0)
                } else if (u.isNotEmpty()) {
                    val kind = if (u.contains("m3u8", true) && !u.contains("vod", true)) ItemKind.LIVE else ItemKind.MOVIE
                    PlayerActivity.start(this, listOf(MediaEntry(key = u, title = u.substringAfterLast('/').substringBefore('?').ifEmpty { "Video" }, url = u, kind = kind)), 0)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
