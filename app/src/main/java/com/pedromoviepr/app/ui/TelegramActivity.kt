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
import com.pedromoviepr.app.data.TgAccount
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
    private lateinit var accountBtn: TextView
    private lateinit var mineBtn: TextView
    private lateinit var discoverBtn: TextView
    /** El usuario está iniciando sesión: mostrar el siguiente paso solo. */
    private var loginFlow = false
    private var job: Job? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val dim get() = ContextCompat.getColor(this, R.color.text_dim)
    private val surface get() = ContextCompat.getColor(this, R.color.surface)

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.capFontScale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        TgAccount.init(this)
        Store.telegramResults.forEach { results[it.key] = it }
        setContentView(buildUi())
        renderChips()
        render()
        if (Store.telegramChannels.isEmpty() && results.isEmpty()) {
            status.text = "Conecta tu Telegram para buscar en tus chats y canales, o agrega un canal público."
        }
        // Si ya habías iniciado sesión, se conecta sola
        if (Store.tgApiId != 0 && Store.tgLoggedIn) TgAccount.start()
        lifecycleScope.launch { TgAccount.state.collect { onAccountState(it) } }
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

        // Mi cuenta de Telegram
        val accRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        accountBtn = button("👤 Conectar mi Telegram", CYAN) { accountClick() }
        accRow.addView(accountBtn, lp())
        mineBtn = button("🔍 Buscar en mi Telegram", GREEN) { searchMine() }
        accRow.addView(mineBtn, lp())
        discoverBtn = button("🛰 Descubrir canales", YELLOW) { discover() }
        accRow.addView(discoverBtn, lp())
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(4), 0, dp(4))
            addView(accRow)
        }, lp(-1, end = 0, top = 10))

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

    // ---------------- Mi cuenta ----------------

    private fun onAccountState(st: TgAccount.State) {
        val ready = st is TgAccount.State.Ready
        accountBtn.text = when (st) {
            is TgAccount.State.Ready -> "👤 Mi Telegram ✅"
            is TgAccount.State.Starting -> "👤 Conectando…"
            is TgAccount.State.WaitPhone, is TgAccount.State.WaitCode, is TgAccount.State.WaitPassword -> "👤 Terminar de entrar"
            is TgAccount.State.Error -> "👤 Error · reintentar"
            else -> "👤 Conectar mi Telegram"
        }
        mineBtn.alpha = if (ready) 1f else 0.5f
        discoverBtn.alpha = if (ready) 1f else 0.5f
        if (ready) {
            Store.tgLoggedIn = true
            if (loginFlow) { loginFlow = false; status.text = "✅ Conectado. Toca «Buscar en mi Telegram» o «Descubrir canales»."; searchMine() }
        }
        if (st is TgAccount.State.Error) { status.text = "⚠ ${st.message}"; if (loginFlow) { loginFlow = false; explain(st.message) } }
        if (loginFlow) when (st) {
            is TgAccount.State.WaitPhone -> askPhone()
            is TgAccount.State.WaitCode -> askCode(st.where)
            is TgAccount.State.WaitPassword -> askPassword(st.hint)
            else -> Unit
        }
    }

    private fun accountClick() {
        when (val st = TgAccount.state.value) {
            is TgAccount.State.NoKeys -> askKeys()
            is TgAccount.State.Off, is TgAccount.State.Error -> { loginFlow = true; TgAccount.start() }
            is TgAccount.State.Starting -> { loginFlow = true; Toast.makeText(this, "Conectando…", Toast.LENGTH_SHORT).show() }
            is TgAccount.State.WaitPhone -> askPhone()
            is TgAccount.State.WaitCode -> askCode(st.where)
            is TgAccount.State.WaitPassword -> askPassword(st.hint)
            is TgAccount.State.Ready -> MaterialAlertDialogBuilder(this)
                .setTitle("Mi Telegram")
                .setItems(arrayOf("🔍 Buscar en mis chats y canales", "🛰 Descubrir canales nuevos", "🔑 Cambiar api_id / api_hash", "🚪 Cerrar sesión")) { _, w ->
                    when (w) {
                        0 -> searchMine()
                        1 -> discover()
                        2 -> askKeys()
                        3 -> lifecycleScope.launch { TgAccount.logout(); Store.tgLoggedIn = false; Toast.makeText(this@TelegramActivity, "Sesión cerrada", Toast.LENGTH_SHORT).show() }
                    }
                }.show()
        }
    }

    private fun field(hint: String, type: Int, value: String = ""): EditText = EditText(this).apply {
        this.hint = hint
        inputType = type
        setText(value)
        setTextColor(Color.WHITE)
        setHintTextColor(Color.GRAY)
    }

    private fun box(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(8), dp(22), 0)
        views.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun askKeys() {
        val info = TextView(this).apply {
            textSize = 13f
            setTextColor(dim)
            text = "Telegram pide unas claves gratis para que una app pueda entrar con tu cuenta (se sacan una sola vez):\n\n" +
                "1. Abre my.telegram.org en el navegador y entra con tu número (el código te llega a Telegram).\n" +
                "2. Toca «API development tools».\n" +
                "3. Llena App title (ej. PedroMoviePR) y Short name (ej. pedromovie), plataforma Android, y toca Create.\n" +
                "4. Copia «App api_id» y «App api_hash» aquí abajo."
        }
        val id = field("api_id (solo números)", InputType.TYPE_CLASS_NUMBER, if (Store.tgApiId != 0) Store.tgApiId.toString() else "")
        val hash = field("api_hash", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, Store.tgApiHash)
        MaterialAlertDialogBuilder(this)
            .setTitle("Conectar mi Telegram")
            .setView(box(info, id, hash))
            .setPositiveButton("Guardar y entrar") { _, _ ->
                val i = id.text.toString().trim().toIntOrNull() ?: 0
                val h = hash.text.toString().trim()
                if (i == 0 || h.length < 20) { explain("Falta el api_id o el api_hash. Cópialos de my.telegram.org → API development tools."); return@setPositiveButton }
                val changed = i != Store.tgApiId || h != Store.tgApiHash
                Store.tgApiId = i; Store.tgApiHash = h
                if (changed) TgAccount.reset()
                loginFlow = true
                TgAccount.start()
            }
            .setNeutralButton("Abrir my.telegram.org") { _, _ -> openLink("https://my.telegram.org/apps") }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun askPhone() {
        val phone = field("+1 787 555 1234", InputType.TYPE_CLASS_PHONE)
        val info = TextView(this).apply { textSize = 13f; setTextColor(dim); text = "Tu número de Telegram con el código del país (Puerto Rico: +1)." }
        MaterialAlertDialogBuilder(this)
            .setTitle("Tu número")
            .setView(box(info, phone))
            .setCancelable(false)
            .setPositiveButton("Enviar código") { _, _ ->
                var p = phone.text.toString().trim()
                if (p.isEmpty()) return@setPositiveButton
                if (!p.startsWith("+")) p = if (p.filter { it.isDigit() }.length == 10) "+1$p" else "+$p"
                authStep { TgAccount.sendPhone(p) }
            }
            .setNegativeButton("Cancelar") { _, _ -> loginFlow = false }
            .show()
    }

    private fun askCode(where: String) {
        val code = field("Código", InputType.TYPE_CLASS_NUMBER)
        val info = TextView(this).apply { textSize = 13f; setTextColor(dim); text = "Te llegó un código $where. Escríbelo aquí." }
        MaterialAlertDialogBuilder(this)
            .setTitle("Código de Telegram")
            .setView(box(info, code))
            .setCancelable(false)
            .setPositiveButton("Entrar") { _, _ -> authStep { TgAccount.sendCode(code.text.toString()) } }
            .setNegativeButton("Cancelar") { _, _ -> loginFlow = false }
            .show()
    }

    private fun askPassword(hint: String) {
        val pass = field("Contraseña", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val info = TextView(this).apply {
            textSize = 13f; setTextColor(dim)
            text = "Tu cuenta tiene verificación en dos pasos. Escribe tu contraseña de Telegram." + (if (hint.isNotBlank()) "\nPista: $hint" else "")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Contraseña")
            .setView(box(info, pass))
            .setCancelable(false)
            .setPositiveButton("Entrar") { _, _ -> authStep { TgAccount.sendPassword(pass.text.toString()) } }
            .setNegativeButton("Cancelar") { _, _ -> loginFlow = false }
            .show()
    }

    /** Envía un paso del login; si falla, lo explica y vuelve a pedir lo mismo. */
    private fun authStep(block: suspend () -> Unit) {
        loginFlow = true
        lifecycleScope.launch {
            busy(true, "Conectando con Telegram…")
            runCatching { block() }
                .onSuccess { busy(false) }
                .onFailure {
                    busy(false, "⚠ ${it.message}")
                    Toast.makeText(this@TelegramActivity, it.message, Toast.LENGTH_LONG).show()
                    onAccountState(TgAccount.state.value)
                }
        }
    }

    private fun needAccount(): Boolean {
        if (TgAccount.isReady()) return false
        MaterialAlertDialogBuilder(this)
            .setTitle("Conecta tu Telegram")
            .setMessage("Para buscar en tus chats, grupos y canales (también los privados) la app tiene que entrar con tu cuenta de Telegram.")
            .setPositiveButton("Conectar") { _, _ -> accountClick() }
            .setNegativeButton("Ahora no", null)
            .show()
        return true
    }

    private fun addResults(found: List<FoundList>): List<FoundList> {
        val news = found.filter { !results.containsKey(it.key) }
        news.forEach { results[it.key] = it }
        render()
        Store.telegramResults = results.values.toList()
        return news
    }

    private fun searchMine() {
        if (needAccount()) return
        job?.cancel()
        job = lifecycleScope.launch {
            busy(true, "Buscando en tus chats y canales…")
            runCatching { TgAccount.searchMine(Store.telegramPages * 40) { msg -> runOnUiThread { status.text = msg } } }
                .onSuccess { found ->
                    val news = addResults(found)
                    busy(false, "Listo: ${found.size} listas en tu Telegram (${news.size} nuevas). Probándolas…")
                    check(news.filter { it.kind != FoundKind.FILE || it.fileId != 0 })
                }
                .onFailure { busy(false, "⚠ ${it.message}") }
        }
    }

    private fun discover() {
        if (needAccount()) return
        val input = field("Palabras", InputType.TYPE_CLASS_TEXT, Store.tgDiscoverWords)
        val info = TextView(this).apply { textSize = 13f; setTextColor(dim); text = "Busca canales públicos en todo Telegram con estas palabras (separadas por coma) y lee sus listas, sin unirte." }
        MaterialAlertDialogBuilder(this)
            .setTitle("🛰 Descubrir canales")
            .setView(box(info, input))
            .setPositiveButton("Buscar") { _, _ ->
                Store.tgDiscoverWords = input.text.toString()
                val words = Store.tgDiscoverWords.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (words.isEmpty()) return@setPositiveButton
                job?.cancel()
                job = lifecycleScope.launch {
                    busy(true, "Buscando canales…")
                    runCatching { TgAccount.discover(words, 25) { msg -> runOnUiThread { status.text = msg } } }
                        .onSuccess { (found, names) ->
                            if (names.isNotEmpty()) { Store.telegramChannels = Store.telegramChannels + names; renderChips() }
                            val news = addResults(found)
                            busy(false, "Listo: ${names.size} canales públicos, ${found.size} listas (${news.size} nuevas). Probándolas…")
                            check(news.filter { it.kind != FoundKind.FILE || it.fileId != 0 })
                        }
                        .onFailure { busy(false, "⚠ ${it.message}") }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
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
            check(news.filter { it.kind != FoundKind.FILE || (it.fileId != 0 && TgAccount.isReady()) })
        }
    }

    private fun addOpenLists() {
        TelegramLists.openFound().forEach { results.putIfAbsent(it.key, it) }
        filterInput.setText("abierta")
        render()
        check(results.values.filter { it.channel == TelegramLists.OPEN && it.ok == null })
    }

    private fun checkAll() = check(results.values.filter { (it.kind != FoundKind.FILE || (it.fileId != 0 && TgAccount.isReady())) && (!Store.telegramOnlyLatino || it.isLatino) })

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
        if (f.kind == FoundKind.FILE && f.fileId != 0) {
            labels += "⬇  Bajar, agregar a Mis fuentes y abrir"; acts += { downloadAndOpen(f) }
        }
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
        if (f.fromAccount && f.postId != 0L) {
            labels += "📲  Ver el mensaje en Telegram"; acts += {
                lifecycleScope.launch {
                    val link = TgAccount.messageLink(f.chatId, f.postId)
                    if (link != null) openLink(link) else Toast.makeText(this@TelegramActivity, "Ese chat no tiene enlace (ábrelo en Telegram: ${f.channel})", Toast.LENGTH_LONG).show()
                }
            }
        }
        labels += "✕  Quitar de los resultados"; acts += { results.remove(f.key); render() }
        MaterialAlertDialogBuilder(this)
            .setTitle(f.title)
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .show()
    }

    private fun downloadAndOpen(f: FoundList) {
        if (needAccount()) return
        lifecycleScope.launch {
            busy(true, "Bajando ${f.url}…")
            runCatching {
                if (f.localPath.isEmpty() || !java.io.File(f.localPath).exists()) f.localPath = TgAccount.download(f.fileId)
            }.onSuccess {
                busy(false, "Archivo bajado.")
                val s = TelegramLists.toSource(f)
                BrowseActivity.open(this@TelegramActivity, s.id)
            }.onFailure { busy(false, "⚠ No se pudo bajar: ${it.message}") }
        }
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
                (if (f.fromAccount) "💬 ${f.channel}" else "@${f.channel}") + (if (f.date.isNotEmpty()) " · ${f.date}" else "") + (if (f.latinoText) " · 🇵🇷 latino" else "")
            h.snippet.text = f.snippet
            h.snippet.visibility = if (f.snippet.isBlank() || f.channel == TelegramLists.OPEN) View.GONE else View.VISIBLE
            h.state.text = when {
                f.status.isNotEmpty() -> f.status
                f.kind == FoundKind.FILE && f.fileId != 0 -> "📎 Archivo .m3u · toca para bajarlo y verlo"
                f.kind == FoundKind.FILE -> "📎 Archivo adjunto: ábrelo en Telegram o conecta tu cuenta"
                else -> "Sin probar · toca para opciones"
            }
            h.state.setTextColor(color)
            h.card.setOnClickListener { options(f) }
            h.card.setOnFocusChangeListener { v, has -> v.animate().scaleX(if (has) 1.02f else 1f).scaleY(if (has) 1.02f else 1f).setDuration(120).start() }
        }
    }
}
