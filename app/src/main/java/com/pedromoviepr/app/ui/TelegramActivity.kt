package com.pedromoviepr.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.FoundKind
import com.pedromoviepr.app.data.FoundList
import com.pedromoviepr.app.data.Store
import com.pedromoviepr.app.data.TelegramLists
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Busca listas M3U latinas en canales públicos de Telegram, las prueba y las agrega a «Mis fuentes». */
class TelegramActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, TelegramActivity::class.java))
        private const val CYAN = 0xFF2AABEE.toInt()   // azul Telegram
        private const val GREEN = 0xFF4ADE80.toInt()
        private const val YELLOW = 0xFFFFC857.toInt()
        private const val PINK = 0xFFFF4D6D.toInt()
        private const val PURPLE = 0xFFB794FF.toInt()
    }

    private val results = LinkedHashMap<String, FoundList>()
    private lateinit var chipsBox: LinearLayout
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var latinoBtn: TextView
    private lateinit var pagesBtn: TextView
    private lateinit var filterInput: EditText
    private lateinit var empty: TextView
    private val adapter = ResultAdapter()
    private var job: Job? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val dim get() = ContextCompat.getColor(this, R.color.text_dim)
    private val surface get() = ContextCompat.getColor(this, R.color.surface)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Store.telegramResults.forEach { results[it.key] = it }
        setContentView(buildUi())
        renderChips()
        render()
        if (Store.telegramChannels.isEmpty() && results.isEmpty()) {
            status.text = "Agrega un canal público de Telegram (por ejemplo @nombredelcanal) y toca «Buscar»."
        }
    }

    override fun onPause() {
        super.onPause()
        Store.telegramResults = results.values.toList()
    }

    // ---------------- Interfaz ----------------

    private fun bg(color: Int, radius: Int = 14): StateListDrawable = StateListDrawable().apply {
        fun shape(fill: Int, stroke: Int, w: Int) = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat(); setColor(fill); setStroke(w, stroke)
        }
        val focus = (color and 0x00FFFFFF) or 0x55000000
        addState(intArrayOf(android.R.attr.state_focused), shape(focus, color, dp(3)))
        addState(intArrayOf(android.R.attr.state_pressed), shape(focus, color, dp(2)))
        addState(intArrayOf(), shape(surface, (color and 0x00FFFFFF) or 0x55000000, dp(1)))
    }

    private fun button(text: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color)
        gravity = Gravity.CENTER
        background = bg(color, 22)
        isFocusable = true
        isClickable = true
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { onClick() }
    }

    private fun lp(w: Int = -2, h: Int = -2, end: Int = 8, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { marginEnd = dp(end); topMargin = dp(top) }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@TelegramActivity, R.color.bg))
            setPadding(dp(18), dp(16), dp(18), 0)
        }
        root.addView(TextView(this).apply {
            text = "📡 Listas en Telegram"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(CYAN)
        })
        root.addView(TextView(this).apply {
            text = "Busca enlaces M3U y cuentas Xtream en canales públicos, los prueba y te dice cuántos canales latinos tienen."
            textSize = 13f
            setTextColor(dim)
        })

        // Agregar canal
        val addRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(this).apply {
            hint = "@usuario o t.me/usuario del canal"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        fun addChannel() {
            val raw = input.text.toString().trim()
            if (raw.isEmpty()) return
            // Varios canales se separan con coma o salto de línea; un espacio suele ser el NOMBRE visible del canal.
            val parts = raw.split(Regex("[,;\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
            val names = ArrayList<String>()
            for (part in parts) {
                when (val r = TelegramLists.parseChannelInput(part)) {
                    is TelegramLists.ChannelInput.Ok -> names.add(r.name)
                    is TelegramLists.ChannelInput.Problem -> { explain(r.message); return }
                }
            }
            Store.telegramChannels = Store.telegramChannels + names
            input.setText("")
            renderChips()
            scan(names)
        }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { addChannel(); true } else false }
        addRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        addRow.addView(button("➕ Agregar", CYAN) { addChannel() }, lp(end = 0))
        root.addView(addRow, lp(-1, end = 0, top = 12))

        // Canales guardados
        chipsBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsBox)
        }, lp(-1, end = 0, top = 10))

        // Acciones
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("🔍 Buscar en todos", GREEN) { scan(Store.telegramChannels) }, lp())
        actions.addView(button("🌎 Listas abiertas", YELLOW) { addOpenLists() }, lp())
        actions.addView(button("✅ Probar todas", PURPLE) { checkAll() }, lp())
        latinoBtn = button("", PINK) {
            Store.telegramOnlyLatino = !Store.telegramOnlyLatino; render()
        }
        actions.addView(latinoBtn, lp())
        pagesBtn = button("", CYAN) { pickPages() }
        actions.addView(pagesBtn, lp())
        actions.addView(button("🗑 Limpiar", dim) { results.clear(); render() }, lp())
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
            addView(actions)
        }, lp(-1, end = 0, top = 8))

        // Filtro
        filterInput = EditText(this).apply {
            hint = "Filtrar resultados (deportes, México, 4K…)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            isSingleLine = true
            setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = render()
            })
        }
        root.addView(filterInput, lp(-1, end = 0, top = 6))

        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        progress = ProgressBar(this).apply { visibility = View.GONE }
        statusRow.addView(progress, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(8) })
        status = TextView(this).apply { textSize = 13f; setTextColor(dim) }
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(statusRow, lp(-1, end = 0, top = 8))

        empty = TextView(this).apply {
            textSize = 15f
            setTextColor(dim)
            gravity = Gravity.CENTER
            setPadding(0, dp(30), 0, 0)
        }
        root.addView(empty, lp(-1, end = 0))

        root.addView(RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TelegramActivity)
            adapter = this@TelegramActivity.adapter
            clipToPadding = false
            setPadding(0, dp(6), 0, dp(24))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun renderChips() {
        chipsBox.removeAllViews()
        val chans = Store.telegramChannels
        if (chans.isEmpty()) {
            chipsBox.addView(TextView(this).apply { text = "Sin canales todavía"; setTextColor(dim); textSize = 13f })
            return
        }
        chans.forEach { ch ->
            chipsBox.addView(button("@$ch", CYAN) { channelOptions(ch) }.apply { textSize = 13f; setPadding(dp(12), dp(6), dp(12), dp(6)) }, lp())
        }
    }

    private fun channelOptions(ch: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("@$ch")
            .setItems(arrayOf("🔍 Buscar solo en este canal", "📲 Abrir en Telegram", "✕ Quitar canal")) { _, w ->
                when (w) {
                    0 -> scan(listOf(ch))
                    1 -> openLink("https://t.me/$ch")
                    2 -> { Store.telegramChannels = Store.telegramChannels.filterNot { it == ch }; renderChips() }
                }
            }.show()
    }

    private fun explain(msg: String) {
        MaterialAlertDialogBuilder(this).setTitle("No se puede agregar").setMessage(msg).setPositiveButton("Entendido", null).show()
    }

    private fun pickPages() {
        val opts = intArrayOf(2, 5, 15, 30)
        MaterialAlertDialogBuilder(this)
            .setTitle("¿Cuántos mensajes leer por canal?")
            .setItems(opts.map { "≈ ${it * 20} mensajes" }.toTypedArray()) { _, w -> Store.telegramPages = opts[w]; render() }
            .show()
    }

    private fun visible(): List<FoundList> {
        val q = TelegramLists.normalize(filterInput.text.toString().trim())
        return results.values
            .filter { !Store.telegramOnlyLatino || it.isLatino }
            .filter { q.isEmpty() || TelegramLists.normalize(it.title + " " + it.snippet + " " + it.channel + " " + it.url).contains(q) }
            .sortedWith(compareByDescending<FoundList> { it.ok == true }
                .thenByDescending { it.latino }
                .thenByDescending { it.isLatino }
                .thenBy { it.ok == false }
                .thenByDescending { it.postId })
    }

    private fun render() {
        latinoBtn.text = if (Store.telegramOnlyLatino) "🇵🇷 Solo latinas" else "🌐 Todas"
        pagesBtn.text = "📜 ≈${Store.telegramPages * 20} msj"
        val list = visible()
        adapter.items = list
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            results.isEmpty() -> "Todavía no hay resultados.\nAgrega canales y toca «Buscar en todos», o mira las «Listas abiertas»."
            else -> "No hay resultados con este filtro.\nPrueba «🌐 Todas»."
        }
    }

    private fun busy(on: Boolean, text: String? = null) {
        progress.visibility = if (on) View.VISIBLE else View.GONE
        text?.let { status.text = it }
    }

    // ---------------- Buscar ----------------

    private fun scan(channels: List<String>) {
        if (channels.isEmpty()) {
            Toast.makeText(this, "Primero agrega un canal público de Telegram", Toast.LENGTH_LONG).show()
            return
        }
        job?.cancel()
        val pages = Store.telegramPages
        job = lifecycleScope.launch {
            busy(true, "Buscando en ${channels.size} canal(es)…")
            val sem = Semaphore(3)
            val errors = ArrayList<String>()
            val report = ArrayList<String>()
            var done = 0
            val news = ArrayList<FoundList>()
            channels.map { ch ->
                async {
                    sem.withPermit {
                        runCatching { TelegramLists.scan(ch, pages) }
                            .onSuccess { r ->
                                r.lists.forEach { f -> if (!results.containsKey(f.key)) { results[f.key] = f; news.add(f) } }
                                report.add("@$ch: leí ${r.messages} mensajes, ${r.links} enlaces, ${r.lists.size} listas")
                            }
                            .onFailure { errors.add("@$ch: ${it.message}") }
                        done++
                        status.text = "Leyendo canales… $done/${channels.size} · ${news.size} listas nuevas"
                        render()
                    }
                }
            }.awaitAll()
            val msg = StringBuilder("Listo: ${news.size} listas nuevas (${results.size} en total).")
            report.forEach { msg.append("\n• ").append(it) }
            if (errors.isNotEmpty()) msg.append("\n⚠ ").append(errors.joinToString("\n⚠ "))
            val hidden = results.size - visible().size
            if (hidden > 0) msg.append("\n($hidden ocultas por el filtro; toca «🌐 Todas» o borra el texto del filtro)")
            busy(false, msg.toString())
            Store.telegramResults = results.values.toList()
            // Prueba sola lo nuevo para saber qué funciona
            check(news.filter { it.kind != FoundKind.FILE })
        }
    }

    private fun addOpenLists() {
        TelegramLists.openFound().forEach { results.putIfAbsent(it.key, it) }
        filterInput.setText("abierta")
        render()
        check(results.values.filter { it.channel == TelegramLists.OPEN && it.ok == null })
    }

    private fun checkAll() = check(results.values.filter { it.kind != FoundKind.FILE && (!Store.telegramOnlyLatino || it.isLatino) })

    private fun check(list: List<FoundList>) {
        if (list.isEmpty()) return
        lifecycleScope.launch {
            busy(true, "Probando ${list.size} listas…")
            val sem = Semaphore(6)
            var done = 0
            list.forEach { it.checking = true; it.status = "⏳ Probando…" }
            render()
            list.map { f ->
                async {
                    sem.withPermit {
                        TelegramLists.check(f)
                        f.checking = false
                        done++
                        status.text = "Probando… $done/${list.size}"
                        adapter.refresh(f)
                    }
                }
            }.awaitAll()
            val ok = list.count { it.ok == true }
            busy(false, "Probadas ${list.size}: $ok funcionan.")
            render()
            Store.telegramResults = results.values.toList()
        }
    }

    // ---------------- Acciones ----------------

    private fun openLink(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "No hay app para abrir $url", Toast.LENGTH_LONG).show() }
    }

    private fun copy(text: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("lista", text))
        Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show()
    }

    private fun options(f: FoundList) {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (f.kind != FoundKind.FILE) {
            labels += "▶  Agregar a Mis fuentes y abrir"; acts += {
                val s = TelegramLists.toSource(f); BrowseActivity.open(this, s.id)
            }
            labels += "➕  Solo agregar a Mis fuentes"; acts += {
                TelegramLists.toSource(f); Toast.makeText(this, "Agregada a Mis fuentes", Toast.LENGTH_SHORT).show()
            }
            labels += "✅  Probar otra vez"; acts += { check(listOf(f)) }
            labels += "📋  Copiar enlace"; acts += {
                copy(if (f.kind == FoundKind.XTREAM) "${f.url}/get.php?username=${f.user}&password=${f.pass}&type=m3u_plus" else f.url)
            }
        }
        f.telegramLink()?.let { link -> labels += "📲  Ver el mensaje en Telegram"; acts += { openLink(link) } }
        labels += "✕  Quitar de los resultados"; acts += { results.remove(f.key); render() }
        MaterialAlertDialogBuilder(this)
            .setTitle(f.title)
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .show()
    }

    // ---------------- Lista de resultados ----------------

    private class Holder(val card: LinearLayout, val title: TextView, val meta: TextView, val snippet: TextView, val state: TextView) : RecyclerView.ViewHolder(card)

    private inner class ResultAdapter : RecyclerView.Adapter<Holder>() {
        var items: List<FoundList> = emptyList()
            @SuppressLint("NotifyDataSetChanged")
            set(v) { field = v; notifyDataSetChanged() }

        fun refresh(f: FoundList) {
            val i = items.indexOf(f)
            if (i >= 0) notifyItemChanged(i)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isClickable = true
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            }
            val title = TextView(parent.context).apply { textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE); maxLines = 2 }
            val meta = TextView(parent.context).apply { textSize = 12f; setTextColor(CYAN) }
            val snippet = TextView(parent.context).apply { textSize = 12f; setTextColor(dim); maxLines = 2 }
            val state = TextView(parent.context).apply { textSize = 13f; setTypeface(typeface, Typeface.BOLD) }
            card.addView(title); card.addView(meta); card.addView(snippet); card.addView(state)
            return Holder(card, title, meta, snippet, state)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val f = items[position]
            val color = when {
                f.ok == true && f.latino > 0 -> GREEN
                f.ok == true -> CYAN
                f.ok == false -> PINK
                f.kind == FoundKind.FILE -> YELLOW
                else -> PURPLE
            }
            h.card.background = bg(color)
            h.title.text = (if (f.kind == FoundKind.FILE) "📎 " else if (f.kind == FoundKind.XTREAM) "🔑 " else "📺 ") + f.title
            h.meta.text = if (f.channel == TelegramLists.OPEN) "iptv-org · canales gratuitos" else
                "@${f.channel}" + (if (f.date.isNotEmpty()) " · ${f.date}" else "") + (if (f.latinoText) " · 🇵🇷 latino" else "")
            h.snippet.text = f.snippet
            h.snippet.visibility = if (f.snippet.isBlank() || f.channel == TelegramLists.OPEN) View.GONE else View.VISIBLE
            h.state.text = when {
                f.kind == FoundKind.FILE -> "📎 Archivo adjunto: ábrelo en Telegram para descargarlo"
                f.status.isNotEmpty() -> f.status
                else -> "Sin probar · toca para opciones"
            }
            h.state.setTextColor(color)
            h.card.setOnClickListener { options(f) }
            h.card.setOnFocusChangeListener { v, has -> v.animate().scaleX(if (has) 1.02f else 1f).scaleY(if (has) 1.02f else 1f).setDuration(120).start() }
        }
    }
}
