package com.pedromoviepr.app.data

import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FoundKind { M3U, XTREAM, FILE }

/** Una lista encontrada en un mensaje de Telegram (o en las listas abiertas). */
data class FoundList(
    val key: String,
    val kind: FoundKind,
    val url: String,
    val user: String = "",
    val pass: String = "",
    val channel: String,
    val postId: Long = 0,
    val date: String = "",
    val snippet: String = "",
    /** El mensaje habla de contenido latino (latino, México, Puerto Rico…). */
    val latinoText: Boolean = false,
    /** null = sin probar */
    var ok: Boolean? = null,
    var status: String = "",
    var total: Int = 0,
    var latino: Int = 0,
    var checking: Boolean = false,
    /** Mensajes leídos con la cuenta de Telegram del usuario */
    val chatId: Long = 0,
    val fileId: Int = 0,
    val fileSize: Long = 0,
    var localPath: String = "",
) {
    val fromAccount: Boolean get() = chatId != 0L

    val title: String
        get() = when (kind) {
            FoundKind.FILE -> url
            FoundKind.XTREAM -> "Xtream · " + host()
            FoundKind.M3U -> if (channel == TelegramLists.OPEN) snippet else "M3U · " + host() + " · " + url.substringAfterLast('/').substringBefore('?').take(40)
        }

    fun host(): String = runCatching { java.net.URL(url).host }.getOrDefault(url)

    val isLatino: Boolean get() = latinoText || latino > 0

    fun telegramLink(): String? = if (postId > 0 && !fromAccount) "https://t.me/$channel/$postId" else null

    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("kind", kind.name).put("url", url).put("user", user).put("pass", pass)
        .put("channel", channel).put("postId", postId).put("date", date).put("snippet", snippet)
        .put("latinoText", latinoText).put("ok", ok ?: JSONObject.NULL).put("status", status)
        .put("total", total).put("latino", latino)
        .put("chatId", chatId).put("fileId", fileId).put("fileSize", fileSize).put("localPath", localPath)

    companion object {
        fun fromJson(o: JSONObject) = FoundList(
            key = o.optString("key"),
            kind = runCatching { FoundKind.valueOf(o.optString("kind")) }.getOrDefault(FoundKind.M3U),
            url = o.optString("url"),
            user = o.optString("user"),
            pass = o.optString("pass"),
            channel = o.optString("channel"),
            postId = o.optLong("postId"),
            date = o.optString("date"),
            snippet = o.optString("snippet"),
            latinoText = o.optBoolean("latinoText"),
            ok = if (o.isNull("ok")) null else o.optBoolean("ok"),
            status = o.optString("status"),
            total = o.optInt("total"),
            latino = o.optInt("latino"),
            chatId = o.optLong("chatId"),
            fileId = o.optInt("fileId"),
            fileSize = o.optLong("fileSize"),
            localPath = o.optString("localPath"),
        )
    }
}

/**
 * Busca listas M3U y cuentas Xtream en canales PÚBLICOS de Telegram usando la vista web
 * t.me/s/<canal> (no necesita cuenta ni login).
 */
object TelegramLists {

    const val OPEN = "listas-abiertas"

    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    /** Listas gratuitas y abiertas de iptv-org (canales que se transmiten libres en internet). */
    val openLists: List<Pair<String, String>> = listOf(
        "Todo en español" to "languages/spa.m3u",
        "Puerto Rico" to "countries/pr.m3u",
        "México" to "countries/mx.m3u",
        "República Dominicana" to "countries/do.m3u",
        "Colombia" to "countries/co.m3u",
        "Argentina" to "countries/ar.m3u",
        "Chile" to "countries/cl.m3u",
        "Perú" to "countries/pe.m3u",
        "Venezuela" to "countries/ve.m3u",
        "Ecuador" to "countries/ec.m3u",
        "Guatemala" to "countries/gt.m3u",
        "Honduras" to "countries/hn.m3u",
        "El Salvador" to "countries/sv.m3u",
        "Costa Rica" to "countries/cr.m3u",
        "Panamá" to "countries/pa.m3u",
        "Uruguay" to "countries/uy.m3u",
        "Paraguay" to "countries/py.m3u",
        "Bolivia" to "countries/bo.m3u",
        "Cuba" to "countries/cu.m3u",
        "Nicaragua" to "countries/ni.m3u",
    )

    fun openFound(): List<FoundList> = openLists.map { (name, path) ->
        val url = "https://iptv-org.github.io/iptv/$path"
        FoundList(key = url, kind = FoundKind.M3U, url = url, channel = OPEN, snippet = "🌎 $name (abierta)", latinoText = true)
    }

    // ---------------- Canales ----------------

    sealed class ChannelInput {
        data class Ok(val name: String) : ChannelInput()
        data class Problem(val message: String) : ChannelInput()
    }

    private const val HOW = "Para encontrarlo: en Telegram abre el canal, toca su nombre arriba y busca «Enlace» (t.me/…) o «Nombre de usuario» (@…). Copia eso y pégalo aquí."

    /** Revisa lo que escribió el usuario y explica qué pasa si no es un canal público. */
    fun parseChannelInput(raw: String): ChannelInput {
        val s = raw.trim()
        val l = s.lowercase()
        if (l.contains("t.me/+") || l.contains("joinchat") || l.contains("t.me/c/")) {
            return ChannelInput.Problem("Ese enlace es de un canal o grupo PRIVADO (invitación). Telegram no deja leerlo sin cuenta.\n\nSolo funcionan canales públicos con enlace tipo t.me/nombre.")
        }
        val looksLikeLink = l.startsWith("@") || l.contains("t.me/") || l.contains("telegram.me/")
        if (!looksLikeLink && s.contains(' ')) {
            return ChannelInput.Problem("«$s» parece el nombre que se ve del canal, no su usuario.\n\n$HOW")
        }
        val name = normChannel(s) ?: return ChannelInput.Problem("«$s» no es un usuario de canal válido.\n\n$HOW")
        return ChannelInput.Ok(name)
    }

    /** Acepta @canal, canal, t.me/canal, https://t.me/s/canal/123 … y devuelve "canal". */
    fun normChannel(raw: String): String? {
        var s = raw.trim()
        s = s.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        s = s.removePrefix("t.me/").removePrefix("telegram.me/").removePrefix("s/")
        s = s.removePrefix("@").substringBefore('/').substringBefore('?')
        return if (Regex("[A-Za-z][A-Za-z0-9_]{3,}").matches(s)) s else null
    }

    // ---------------- Latino ----------------

    private val latinoWords = setOf(
        "latino", "latina", "latinos", "latinas", "latam", "latinoamerica", "hispano", "hispana",
        "espanol", "spanish", "castellano", "mexico", "mexicano", "mexicanos", "mx", "puerto", "boricua",
        "argentina", "colombia", "chile", "peru", "venezuela", "dominicana", "dominicano", "ecuador",
        "guatemala", "honduras", "salvador", "nicaragua", "panama", "uruguay", "paraguay", "bolivia", "cuba",
        "univision", "telemundo", "televisa", "azteca", "unimas", "galavision", "wapa", "telemicro",
        "telefe", "caracol", "rcn", "telesur", "estrellatv", "tudn", "espn2la",
    )

    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    fun hasLatino(text: String): Boolean {
        val n = normalize(text)
        if (n.contains("puerto rico") || n.contains("costa rica") || n.contains("en espanol")) return true
        return n.split(Regex("[^a-z0-9]+")).any { it in latinoWords }
    }

    // ---------------- Escaneo ----------------

    private val postRe = Regex("""data-post="([^"/]+)/(\d+)"""")
    private val textRe = Regex("""<div class="tgme_widget_message_text[^"]*"[^>]*>(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
    private val docRe = Regex("""tgme_widget_message_document_title[^>]*>(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
    private val hrefRe = Regex("""href="([^"]+)"""")
    private val timeRe = Regex("""<time datetime="([^"]+)"""")
    private val urlRe = Regex("""https?://[^\s<>"'`|\\^{}\[\]]+""")

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

    /**
     * Lee hasta [pages] páginas (≈20 mensajes cada una) del canal, de lo más nuevo a lo más viejo.
     */
    class ScanResult(val lists: List<FoundList>, val messages: Int, val links: Int)

    suspend fun scan(channel: String, pages: Int, onProgress: (Int) -> Unit = {}): ScanResult = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, FoundList>()
        var messages = 0
        var links = 0
        var before: Long? = null
        for (p in 0 until pages) {
            val url = "https://t.me/s/$channel" + (before?.let { "?before=$it" } ?: "")
            val html = Net.text(url, ua = DESKTOP_UA, timeoutMs = 20000)
            if (p == 0 && !html.contains("tgme_widget_message")) {
                throw Exception(when {
                    html.contains("tgme_channel_info") || html.contains("tgme_header_title") -> "el canal no tiene mensajes públicos todavía"
                    html.contains("tgme_page_title") -> "es un grupo, bot, usuario o canal sin vista pública (revisa que sea el @usuario de un canal)"
                    else -> "ese usuario no existe en Telegram (revisa que sea el @usuario y no el nombre visible)"
                })
            }
            val (found, minId) = parse(html, channel)
            messages += html.split("class=\"tgme_widget_message_wrap").size - 1
            links += Regex("""<a href="https?://(?!t\.me/)""").findAll(html).count()
            found.forEach { out.putIfAbsent(it.key, it) }
            onProgress(p + 1)
            if (minId == null || minId <= 1 || minId == before) break
            before = minId
        }
        ScanResult(out.values.toList(), messages, links)
    }

    private val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US)

    fun parse(html: String, channel: String): Pair<List<FoundList>, Long?> {
        val out = ArrayList<FoundList>()
        var minId: Long? = null
        val blocks = html.split("class=\"tgme_widget_message_wrap").drop(1)
        for (b in blocks) {
            val pm = postRe.find(b) ?: continue
            val id = pm.groupValues[2].toLongOrNull() ?: continue
            if (minId == null || id < minId) minId = id
            val rawText = textRe.find(b)?.groupValues?.get(1) ?: ""
            val text = HtmlCompat.fromHtml(rawText.replace(Regex("<br\\s*/?>"), "\n"), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
            val date = timeRe.find(b)?.groupValues?.get(1)?.let { iso ->
                runCatching { dateFmt.format(Date(java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli())) }.getOrDefault("")
            } ?: ""
            val docs = docRe.findAll(b).map { HtmlCompat.fromHtml(it.groupValues[1], HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim() }.toList()
            val urls = LinkedHashSet<String>()
            hrefRe.findAll(rawText).forEach { urls.add(unescape(it.groupValues[1])) }
            fromMessage(text, urls, docs.map { Doc(it) }, channel, id, date).forEach { f -> if (out.none { it.key == f.key }) out.add(f) }
        }
        return out to minId
    }

    /** Archivo adjunto a un mensaje. */
    class Doc(val name: String, val fileId: Int = 0, val size: Long = 0, val localPath: String = "")

    /** Saca listas, cuentas Xtream y archivos .m3u de un mensaje (web o de la cuenta). */
    fun fromMessage(text: String, links: Collection<String>, docs: List<Doc>, channel: String, id: Long, date: String, chatId: Long = 0): List<FoundList> {
        val out = ArrayList<FoundList>()
        val latino = hasLatino(text) || docs.any { hasLatino(it.name) }
        val snippet = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("http") }.joinToString(" · ").take(160)
        val urls = LinkedHashSet<String>(links)
        urlRe.findAll(text).forEach { urls.add(it.value) }
        fun add(f: FoundList) { if (out.none { it.key == f.key }) out.add(f) }
        for (raw in urls) {
            val u = raw.trimEnd('.', ',', ';', ':', ')', '!', '*')
            classify(u, text)?.let { (kind, user, pass, clean) ->
                val key = if (kind == FoundKind.XTREAM) "xt:${Repository.xtreamHost(clean).lowercase()}|$user" else clean
                add(FoundList(key, kind, clean, user, pass, channel, id, date, snippet, latino, chatId = chatId))
            }
        }
        // Cuentas escritas como texto: "Host: http://… Usuario: … Clave: …"
        textAccount(text)?.let { (host, user, pass) ->
            add(FoundList("xt:${host.lowercase()}|$user", FoundKind.XTREAM, host, user, pass, channel, id, date, snippet, latino, chatId = chatId))
        }
        // Archivos .m3u adjuntos
        docs.filter { it.name.lowercase().let { n -> n.endsWith(".m3u") || n.endsWith(".m3u8") || n.endsWith(".txt") && n.contains("m3u") } }
            .forEach { d ->
                add(FoundList("file:${if (chatId != 0L) chatId else channel}/$id/${d.name}", FoundKind.FILE, d.name, channel = channel, postId = id, date = date,
                    snippet = snippet, latinoText = latino, chatId = chatId, fileId = d.fileId, fileSize = d.size, localPath = d.localPath))
            }
        return out
    }

    private data class Cls(val kind: FoundKind, val user: String, val pass: String, val url: String)

    private fun query(u: String, name: String): String? =
        Regex("[?&]$name=([^&#]+)", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }

    private fun classify(u: String, text: String): Cls? {
        val l = u.lowercase()
        if (l.contains("t.me/") || l.contains("telegram.")) return null
        // Xtream: get.php / player_api.php con usuario y clave
        if ((l.contains("get.php") || l.contains("player_api.php")) && l.contains("username=") && l.contains("password=")) {
            val user = query(u, "username") ?: return null
            val pass = query(u, "password") ?: return null
            return Cls(FoundKind.XTREAM, user, pass, Repository.xtreamHost(u.substringBefore('?')))
        }
        val path = l.substringBefore('?').substringBefore('#')
        val isList = path.endsWith(".m3u") || l.contains("type=m3u") || l.contains("m3u_plus") ||
            path.endsWith("/playlist.m3u8") || path.endsWith("/lista.m3u8") ||
            ((l.contains("pastebin.com/raw") || l.contains("/raw/") || l.contains("raw.githubusercontent")) && normalize(text).contains("m3u"))
        if (isList || path.endsWith(".m3u8")) return Cls(FoundKind.M3U, "", "", u)
        // Cualquier enlace de un mensaje que hable de listas / IPTV: se prueba después
        val nt = normalize(text)
        val talksLists = listOf("m3u", "lista", "iptv", "xtream", "playlist", "canales", "url").any { nt.contains(it) }
        val skip = listOf("youtube.", "youtu.be", "instagram.", "facebook.", "fb.me", "twitter.", "x.com/", "wa.me", "whatsapp.",
            "play.google", "apps.apple", "tiktok.", "paypal.", "cash.app", "discord.", ".apk", ".jpg", ".png", ".mp4", "mediafire.", "mega.nz")
        if (talksLists && skip.none { l.contains(it) }) return Cls(FoundKind.M3U, "", "", u)
        return null
    }

    private fun textAccount(text: String): Triple<String, String, String>? {
        val host = Regex("""(?i)(host|url|server|servidor|portal|dns)\s*[:➤=\-»>]*\s*(https?://[^\s]+)""").find(text)?.groupValues?.get(2) ?: return null
        val user = Regex("""(?i)(username|usuario|user|usr)\s*[:➤=\-»>]+\s*([^\s]+)""").find(text)?.groupValues?.get(2) ?: return null
        val pass = Regex("""(?i)(password|contrase[ñn]a|clave|pass|pwd)\s*[:➤=\-»>]+\s*([^\s]+)""").find(text)?.groupValues?.get(2) ?: return null
        if (host.contains("username=", true)) return null
        return Triple(Repository.xtreamHost(host.trimEnd('.', ',')), user, pass)
    }

    // ---------------- Probar ----------------

    /** Descarga la lista (o consulta la cuenta) y cuenta canales y cuántos son latinos. */
    suspend fun check(f: FoundList) = withContext(Dispatchers.IO) {
        runCatching {
            when (f.kind) {
                FoundKind.M3U -> checkM3u(f)
                FoundKind.XTREAM -> checkXtream(f)
                FoundKind.FILE -> {
                    if (f.fileId != 0 && TgAccount.isReady()) {
                        if (f.localPath.isEmpty() || !java.io.File(f.localPath).exists()) f.localPath = TgAccount.download(f.fileId)
                        checkM3u(f)
                    } else { f.ok = null; f.status = "📎 Archivo: ábrelo en Telegram (o conecta tu cuenta)" }
                    Unit
                }
            }
        }.onFailure {
            f.ok = false
            f.status = "❌ No responde (${it.message ?: "error"})"
        }
    }

    private fun checkM3u(f: FoundList) {
        val local = f.localPath.isNotEmpty()
        val c = if (local) null else Net.open(f.url, timeoutMs = 20000)
        var total = 0
        var latino = 0
        var first: String? = null
        var hls = false
        try {
            BufferedReader(InputStreamReader(c?.inputStream ?: java.io.File(f.localPath).inputStream(), Charsets.UTF_8)).use { r ->
                var n = 0
                while (n < 60000) {
                    val line = r.readLine() ?: break
                    n++
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    if (first == null) first = t
                    if (t.startsWith("#EXT-X-")) { hls = true; break }
                    if (t.startsWith("#EXTINF", true)) {
                        total++
                        if (hasLatino(t)) latino++
                    }
                }
            }
        } finally {
            c?.disconnect()
        }
        if (hls) {
            f.ok = true; f.total = 1; f.status = "✅ Es un solo canal/stream (se puede agregar y ver)"; return
        }
        if (first?.startsWith("#EXTM3U", true) != true && total == 0) {
            f.ok = false; f.status = "❌ No es una lista M3U"; return
        }
        f.total = total; f.latino = latino
        f.ok = total > 0
        f.status = if (total > 0) "✅ Funciona · $total canales · $latino latinos" else "❌ Lista vacía"
    }

    private fun checkXtream(f: FoundList) {
        val u = URLEncoder.encode(f.user, "UTF-8")
        val p = URLEncoder.encode(f.pass, "UTF-8")
        val host = Repository.xtreamHost(f.url)
        val info = JSONObject(Net.text("$host/player_api.php?username=$u&password=$p", timeoutMs = 15000))
        val ui = info.optJSONObject("user_info")
        val auth = ui?.optString("auth") == "1"
        if (ui == null || !auth) { f.ok = false; f.status = "❌ Cuenta inválida o vencida"; return }
        val st = ui.optString("status")
        val exp = ui.optString("exp_date").toLongOrNull()?.let { dateFmt.format(Date(it * 1000)) }
        if (!st.equals("Active", true)) { f.ok = false; f.status = "❌ Cuenta $st"; return }
        val cats = runCatching {
            val arr = org.json.JSONArray(Net.text("$host/player_api.php?username=$u&password=$p&action=get_live_categories", timeoutMs = 15000))
            (0 until arr.length()).map { arr.getJSONObject(it).optString("category_name") }
        }.getOrDefault(emptyList())
        f.total = cats.size
        f.latino = cats.count { hasLatino(it) }
        f.ok = true
        f.status = "✅ Activa" + (exp?.let { " · vence $it" } ?: "") + " · ${cats.size} categorías · ${f.latino} latinas"
    }

    /** Convierte el resultado en una fuente de «Mis fuentes». */
    fun toSource(f: FoundList): Source {
        val existing = Store.sources().firstOrNull {
            if (f.kind == FoundKind.XTREAM) it.type == SourceType.XTREAM && Repository.xtreamHost(it.url).equals(Repository.xtreamHost(f.url), true) && it.user == f.user
            else it.type == SourceType.M3U && (it.url == f.url || (f.localPath.isNotEmpty() && it.url == f.localPath))
        }
        if (existing != null) return existing
        val name = when {
            f.channel == OPEN -> f.snippet.removePrefix("🌎 ")
            f.kind == FoundKind.FILE -> "TG ${f.channel} · ${f.url}"
            f.fromAccount -> "TG ${f.channel} · ${f.host()}"
            else -> "TG @${f.channel} · ${f.host()}"
        }
        val s = Source(
            id = java.util.UUID.randomUUID().toString(),
            name = name,
            type = if (f.kind == FoundKind.XTREAM) SourceType.XTREAM else SourceType.M3U,
            url = if (f.kind == FoundKind.FILE) f.localPath else f.url, user = f.user, pass = f.pass,
        )
        Store.upsertSource(s)
        return s
    }
}
