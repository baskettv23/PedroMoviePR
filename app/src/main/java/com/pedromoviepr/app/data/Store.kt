package com.pedromoviepr.app.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/** Guardado local: fuentes, continuar viendo, búsquedas y ajustes por título. */
object Store {
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences("pedromoviepr", Context.MODE_PRIVATE)
        }
    }

    // ---------- Fuentes ----------

    fun sources(): List<Source> {
        val list = rawSources()
        // Favoritas primero; dentro de cada bloque se respeta el orden guardado.
        return list.filter { it.favorite } + list.filterNot { it.favorite }
    }

    private fun rawSources(): MutableList<Source> {
        val arr = JSONArray(prefs.getString("sources", "[]"))
        // Los antiguos "sitios web" ya no existen: se ignoran.
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("type") != "WEB" }
            .map { Source.fromJson(it) }.toMutableList()
    }

    private fun saveSources(list: List<Source>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("sources", arr.toString()).apply()
    }

    fun source(id: String?): Source? = rawSources().firstOrNull { it.id == id }

    fun upsertSource(s: Source) {
        val list = rawSources()
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) list[i] = s else list.add(s)
        saveSources(list)
    }

    fun removeSource(id: String) = saveSources(rawSources().filterNot { it.id == id })

    /** Mueve una fuente arriba (-1) o abajo (+1) en el orden visible. */
    fun moveSource(id: String, delta: Int) {
        val visible = sources().toMutableList()
        val i = visible.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j < 0 || j >= visible.size) return
        if (visible[i].favorite != visible[j].favorite) return
        val tmp = visible[i]; visible[i] = visible[j]; visible[j] = tmp
        saveSources(visible)
    }

    fun countPlay(sourceId: String?) {
        val s = source(sourceId) ?: return
        upsertSource(s.copy(plays = s.plays + 1))
    }

    // ---------- Continuar viendo ----------

    fun history(): List<HistoryEntry> {
        val arr = JSONArray(prefs.getString("history", "[]"))
        return (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            // Lo que se vio en los antiguos sitios web ya no se puede reabrir.
            if (o.optJSONObject("item")?.optString("pageUrl").isNullOrEmpty().not()) return@mapNotNull null
            runCatching { HistoryEntry.fromJson(o) }.getOrNull()
        }.sortedByDescending { it.updated }
    }

    private fun saveHistory(list: List<HistoryEntry>) {
        val arr = JSONArray()
        list.sortedByDescending { it.updated }.take(40).forEach { arr.put(it.toJson()) }
        prefs.edit().putString("history", arr.toString()).apply()
    }

    fun putHistory(e: HistoryEntry) {
        saveHistory(history().filterNot { it.item.key == e.item.key } + e)
    }

    fun removeHistory(key: String) = saveHistory(history().filterNot { it.item.key == key })

    fun historyFor(key: String): HistoryEntry? = history().firstOrNull { it.item.key == key }

    // ---------- Búsquedas recientes ----------

    fun recentSearches(): List<String> {
        val arr = JSONArray(prefs.getString("recent", "[]"))
        return (0 until arr.length()).map { arr.getString(it) }
    }

    fun addRecentSearch(q: String) {
        val t = q.trim()
        if (t.length < 2) return
        val list = (listOf(t) + recentSearches().filterNot { it.equals(t, true) }).take(8)
        prefs.edit().putString("recent", JSONArray(list).toString()).apply()
    }

    // ---------- Ajustes del player ----------

    fun subtitleDelay(key: String): Long = prefs.getLong("subdelay_$key", 0L)
    fun setSubtitleDelay(key: String, ms: Long) = prefs.edit().putLong("subdelay_$key", ms).apply()

    var audioLanguage: String?
        get() = prefs.getString("audio_lang", null)
        set(v) = prefs.edit().putString("audio_lang", v).apply()

    var tmdbKey: String
        get() = prefs.getString("tmdb_key", "") ?: ""
        set(v) = prefs.edit().putString("tmdb_key", v.trim()).apply()

    // ---------- Torrents ----------

    /** Add-ons de Stremio que devuelven torrents (Torrentio, Comet…). Se consultan todos a la vez. */
    var torrentAddons: List<String>
        get() {
            val arr = JSONArray(prefs.getString("torrent_addons", null) ?: run {
                // Antes se guardaba uno solo
                val old = prefs.getString("torrent_addon", "") ?: ""
                if (old.isBlank()) "[]" else JSONArray(listOf(old)).toString()
            })
            return (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
        }
        set(v) = prefs.edit().putString("torrent_addons", JSONArray(v.map { it.trim() }.filter { it.isNotEmpty() }.distinct()).toString()).apply()

    /** Buscadores integrados apagados por el usuario. */
    var disabledSites: Set<String>
        get() = prefs.getStringSet("disabled_sites", emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet("disabled_sites", v).apply()

    var lastUpdateCheck: Long
        get() = prefs.getLong("last_update_check", 0)
        set(v) = prefs.edit().putLong("last_update_check", v).apply()

    /** Última versión nueva que ya se avisó (para no repetir el aviso). */
    var updatePrompted: String
        get() = prefs.getString("update_prompted", "") ?: ""
        set(v) = prefs.edit().putString("update_prompted", v).apply()

    /** Calidad máxima al elegir el torrent automáticamente (2160, 1080, 720). */
    var torrentQuality: Int
        get() = prefs.getInt("torrent_quality", 1080)
        set(v) = prefs.edit().putInt("torrent_quality", v).apply()

    /** Cargar solo subtítulos en español de OpenSubtitles cuando el audio no es español. */
    var autoSubtitles: Boolean
        get() = prefs.getBoolean("auto_subs", true)
        set(v) = prefs.edit().putBoolean("auto_subs", v).apply()

    var subtitleLanguage: String
        get() = prefs.getString("sub_lang", "es") ?: "es"
        set(v) = prefs.edit().putString("sub_lang", v).apply()

    // ---------- Buscador de listas en Telegram ----------

    /** Canales públicos de Telegram donde buscar listas (sin @). */
    var telegramChannels: List<String>
        get() {
            val arr = JSONArray(prefs.getString("tg_channels", "[]"))
            return (0 until arr.length()).map { arr.getString(it) }
        }
        set(v) = prefs.edit().putString("tg_channels", JSONArray(v.distinctBy { it.lowercase() }).toString()).apply()

    /** Páginas a leer por canal (≈20 mensajes cada una). */
    var telegramPages: Int
        get() = prefs.getInt("tg_pages", 5)
        set(v) = prefs.edit().putInt("tg_pages", v).apply()

    var telegramOnlyLatino: Boolean
        get() = prefs.getBoolean("tg_only_latino2", false)
        set(v) = prefs.edit().putBoolean("tg_only_latino2", v).apply()

    var tgApiId: Int
        get() = prefs.getInt("tg_api_id", 0)
        set(v) = prefs.edit().putInt("tg_api_id", v).apply()

    var tgApiHash: String
        get() = prefs.getString("tg_api_hash", "") ?: ""
        set(v) = prefs.edit().putString("tg_api_hash", v.trim()).apply()

    var tgLoggedIn: Boolean
        get() = prefs.getBoolean("tg_logged", false)
        set(v) = prefs.edit().putBoolean("tg_logged", v).apply()

    var tgDiscoverWords: String
        get() = prefs.getString("tg_discover", "iptv latino, m3u latino, listas iptv, iptv gratis, xtream codes, iptv puerto rico, iptv mexico") ?: ""
        set(v) = prefs.edit().putString("tg_discover", v).apply()

    var telegramResults: List<FoundList>
        get() {
            val arr = runCatching { JSONArray(prefs.getString("tg_results", "[]")) }.getOrDefault(JSONArray())
            return (0 until arr.length()).mapNotNull { runCatching { FoundList.fromJson(arr.getJSONObject(it)) }.getOrNull() }
        }
        set(v) {
            val arr = JSONArray()
            v.take(400).forEach { arr.put(it.toJson()) }
            prefs.edit().putString("tg_results", arr.toString()).apply()
        }
}
