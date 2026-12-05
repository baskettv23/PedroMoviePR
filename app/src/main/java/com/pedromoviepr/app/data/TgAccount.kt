package com.pedromoviepr.app.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sesión de la cuenta de Telegram del usuario (TDLib). Permite buscar listas en TODOS sus
 * chats, grupos y canales (también privados) y bajar los archivos .m3u adjuntos.
 */
object TgAccount {

    sealed class State {
        object NoKeys : State()
        object Off : State()
        object Starting : State()
        object WaitPhone : State()
        data class WaitCode(val where: String) : State()
        data class WaitPassword(val hint: String) : State()
        object Ready : State()
        data class Error(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state

    @Volatile private var client: Client? = null
    private lateinit var appCtx: Context
    private val chatTitles = HashMap<Long, String>()

    fun isReady() = _state.value is State.Ready

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        if (client == null) _state.value = if (Store.tgApiId == 0 || Store.tgApiHash.isBlank()) State.NoKeys else State.Off
    }

    /** Arranca TDLib. Si ya había sesión iniciada, queda listo sin pedir nada. */
    fun start() {
        if (client != null) return
        if (Store.tgApiId == 0 || Store.tgApiHash.isBlank()) { _state.value = State.NoKeys; return }
        _state.value = State.Starting
        runCatching {
            Client.execute(TdApi.SetLogVerbosityLevel(1))
            client = Client.create({ obj -> onUpdate(obj) }, null, null)
        }.onFailure { _state.value = State.Error("No se pudo iniciar Telegram: ${it.message}") }
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateAuthorizationState) onAuth(obj.authorizationState)
    }

    private fun onAuth(st: TdApi.AuthorizationState) {
        when (st) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val dir = appCtx.filesDir.absolutePath + "/tdlib"
                client?.send(
                    TdApi.SetTdlibParameters(
                        false, dir, "$dir/files", null,
                        true, true, true, false,
                        Store.tgApiId, Store.tgApiHash,
                        "es", Build.MANUFACTURER + " " + Build.MODEL, "Android " + Build.VERSION.RELEASE, "PedroMoviePR",
                    )
                ) { r -> if (r is TdApi.Error) _state.value = State.Error("Telegram: ${r.message} (revisa tu api_id y api_hash)") }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> _state.value = State.WaitPhone
            is TdApi.AuthorizationStateWaitCode -> {
                val where = when (st.codeInfo?.type) {
                    is TdApi.AuthenticationCodeTypeTelegramMessage -> "en la app de Telegram (chat «Telegram»)"
                    is TdApi.AuthenticationCodeTypeSms -> "por SMS"
                    is TdApi.AuthenticationCodeTypeCall -> "por llamada"
                    else -> "en Telegram o por SMS"
                }
                _state.value = State.WaitCode(where)
            }
            is TdApi.AuthorizationStateWaitPassword -> _state.value = State.WaitPassword(st.passwordHint ?: "")
            is TdApi.AuthorizationStateReady -> _state.value = State.Ready
            is TdApi.AuthorizationStateWaitRegistration -> _state.value = State.Error("Ese número no tiene cuenta de Telegram.")
            is TdApi.AuthorizationStateWaitEmailAddress, is TdApi.AuthorizationStateWaitEmailCode ->
                _state.value = State.Error("Telegram pide verificar un correo. Entra primero desde la app oficial de Telegram y vuelve a intentar.")
            is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosing -> _state.value = State.Starting
            is TdApi.AuthorizationStateClosed -> {
                client = null
                _state.value = State.Off
            }
            else -> Unit
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun <T : TdApi.Object> send(fn: TdApi.Function<T>): T = suspendCancellableCoroutine { cont ->
        val c = client ?: run { cont.resumeWithException(Exception("Telegram no está conectado")); return@suspendCancellableCoroutine }
        c.send(fn) { r ->
            if (!cont.isActive) return@send
            if (r is TdApi.Error) cont.resumeWithException(Exception(tdError(r)))
            else cont.resume(r as T)
        }
    }

    private fun tdError(e: TdApi.Error): String = when {
        e.message.contains("PHONE_NUMBER_INVALID") -> "Número inválido. Escríbelo con el código del país, por ejemplo +17875551234"
        e.message.contains("PHONE_CODE_INVALID") -> "El código no es correcto"
        e.message.contains("PHONE_CODE_EXPIRED") -> "El código venció, pide otro"
        e.message.contains("PASSWORD_HASH_INVALID") -> "La contraseña no es correcta"
        e.message.contains("API_ID_INVALID") -> "El api_id / api_hash no es válido"
        e.message.startsWith("Too Many Requests") || e.message.contains("FLOOD_WAIT") -> "Telegram pide esperar un rato antes de seguir (${e.message.substringAfterLast(' ')} s)"
        else -> e.message
    }

    suspend fun sendPhone(phone: String) { send(TdApi.SetAuthenticationPhoneNumber(phone.replace(" ", "").replace("-", ""), null)) }
    suspend fun sendCode(code: String) { send(TdApi.CheckAuthenticationCode(code.trim())) }
    suspend fun sendPassword(pass: String) { send(TdApi.CheckAuthenticationPassword(pass)) }

    suspend fun logout() {
        runCatching { send(TdApi.LogOut()) }
        chatTitles.clear()
    }

    /** Cambia las claves: cierra la sesión actual para usar las nuevas. */
    fun reset() {
        client?.send(TdApi.Close()) {}
        client = null
        _state.value = if (Store.tgApiId == 0) State.NoKeys else State.Off
    }

    // ---------------- Búsqueda ----------------

    private val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US)

    private suspend fun chatTitle(chatId: Long): String {
        chatTitles[chatId]?.let { return it }
        val t = runCatching { send(TdApi.GetChat(chatId)).title }.getOrDefault("Chat")
        chatTitles[chatId] = t
        return t
    }

    private fun textOf(c: TdApi.MessageContent?): TdApi.FormattedText? = when (c) {
        is TdApi.MessageText -> c.text
        is TdApi.MessageDocument -> c.caption
        is TdApi.MessagePhoto -> c.caption
        is TdApi.MessageVideo -> c.caption
        is TdApi.MessageAnimation -> c.caption
        else -> null
    }

    private suspend fun convert(m: TdApi.Message): List<FoundList> {
        val ft = textOf(m.content)
        val text = ft?.text ?: ""
        val links = ArrayList<String>()
        ft?.entities?.forEach { e ->
            when (val t = e.type) {
                is TdApi.TextEntityTypeTextUrl -> links.add(t.url)
                is TdApi.TextEntityTypeUrl -> runCatching { links.add(text.substring(e.offset, e.offset + e.length)) }
                else -> Unit
            }
        }
        (m.content as? TdApi.MessageText)?.linkPreview?.url?.let { links.add(it) }
        val docs = (m.content as? TdApi.MessageDocument)?.document?.let { d ->
            listOf(TelegramLists.Doc(d.fileName ?: "lista.m3u", d.document.id, d.document.size,
                if (d.document.local?.isDownloadingCompleted == true) d.document.local.path else ""))
        } ?: emptyList()
        if (text.isBlank() && docs.isEmpty()) return emptyList()
        val date = dateFmt.format(Date(m.date * 1000L))
        return TelegramLists.fromMessage(text, links, docs, chatTitle(m.chatId), m.id, date, chatId = m.chatId)
    }

    /**
     * Busca en todos los chats de la cuenta: enlaces M3U, Xtream y archivos .m3u.
     * [perQuery] = máximo de mensajes por palabra buscada.
     */
    suspend fun searchMine(perQuery: Int, onProgress: (String) -> Unit): List<FoundList> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, FoundList>()
        val textQueries = listOf("m3u", "get.php", "player_api", "xtream", "iptv", "lista", "m3u8")
        val docQueries = listOf("m3u", "lista", "iptv")
        suspend fun run(q: String, filter: TdApi.SearchMessagesFilter?) {
            var offset = ""
            var count = 0
            while (count < perQuery) {
                val r = send(TdApi.SearchMessages(null, q, offset, 100, filter, null, 0, 0))
                for (m in r.messages) convert(m).forEach { out.putIfAbsent(it.key, it) }
                count += r.messages.size
                onProgress("Buscando «$q»${if (filter != null) " (archivos)" else ""}… ${out.size} listas")
                if (r.nextOffset.isNullOrEmpty() || r.messages.isEmpty()) break
                offset = r.nextOffset
            }
        }
        for (q in textQueries) runCatching { run(q, null) }.onFailure { if (out.isEmpty() && q == textQueries.first()) throw it }
        for (q in docQueries) runCatching { run(q, TdApi.SearchMessagesFilterDocument()) }
        out.values.toList()
    }

    /**
     * Busca canales PÚBLICOS nuevos en todo Telegram por palabras (iptv latino, m3u…) y lee sus
     * mensajes con listas, aunque no estés unido.
     */
    suspend fun discover(words: List<String>, maxChannels: Int, onProgress: (String) -> Unit): Pair<List<FoundList>, List<String>> = withContext(Dispatchers.IO) {
        val chats = LinkedHashSet<Long>()
        for (w in words) {
            runCatching { send(TdApi.SearchPublicChats(w, null)).chatIds.forEach { chats.add(it) } }
            runCatching { send(TdApi.SearchChatsOnServer(w, null, 50)).chatIds.forEach { chats.add(it) } }
            onProgress("Buscando canales «$w»… ${chats.size}")
        }
        val out = LinkedHashMap<String, FoundList>()
        val names = ArrayList<String>()
        var i = 0
        for (id in chats.take(maxChannels)) {
            i++
            val chat = runCatching { send(TdApi.GetChat(id)) }.getOrNull() ?: continue
            chatTitles[id] = chat.title
            (chat.type as? TdApi.ChatTypeSupergroup)?.let { sg ->
                runCatching { send(TdApi.GetSupergroup(sg.supergroupId)).usernames?.activeUsernames?.firstOrNull() }
                    .getOrNull()?.let { names.add(it) }
            }
            onProgress("Leyendo canal $i/${minOf(chats.size, maxChannels)}: ${chat.title} · ${out.size} listas")
            for (q in listOf("m3u", "get.php", "http")) {
                val r = runCatching { send(TdApi.SearchChatMessages(id, null, q, null, 0, 0, 100, null)) }.getOrNull() ?: continue
                for (m in r.messages) convert(m).forEach { out.putIfAbsent(it.key, it) }
            }
            runCatching { send(TdApi.SearchChatMessages(id, null, "", null, 0, 0, 50, TdApi.SearchMessagesFilterDocument())) }
                .getOrNull()?.messages?.forEach { m -> convert(m).forEach { out.putIfAbsent(it.key, it) } }
        }
        out.values.toList() to names
    }

    /** Baja un archivo de Telegram y devuelve la ruta local. */
    suspend fun download(fileId: Int): String = withContext(Dispatchers.IO) {
        val f = send(TdApi.DownloadFile(fileId, 32, 0, 0, true))
        val p = f.local?.path
        if (p.isNullOrEmpty() || f.local?.isDownloadingCompleted != true) throw Exception("No se pudo bajar el archivo")
        p
    }

    suspend fun messageLink(chatId: Long, msgId: Long): String? =
        runCatching { send(TdApi.GetMessageLink(chatId, msgId, 0, 0, null, false, false)).link }.getOrNull()
}
