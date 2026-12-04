package com.pedromoviepr.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Buscadores de torrents integrados (no necesitan add-on):
 * Knaben (reúne 1337x, The Pirate Bay, RARBG, Nyaa, TorrentGalaxy y otros), The Pirate Bay, YTS y EZTV.
 * Si un sitio está caído o cambia, simplemente no aporta resultados.
 */
object TorrentSites {
    private const val TIMEOUT = 10_000

    data class Site(val id: String, val name: String)

    val ALL = listOf(
        Site("cinecalidad", "🇲🇽 Cinecalidad (latino)"),
        Site("mejortorrent", "🇪🇸 MejorTorrent"),
        Site("wolfmax4k", "🇪🇸 Wolfmax4k / WolfTorrent"),
        Site("besttorrents", "🇪🇸 BestTorrents"),
        Site("peerflix", "🇪🇸 Peerflix (DonTorrent, MejorTorrent, Wolfmax4k…)"),
        Site("knaben", "Knaben (1337x, TPB, TorrentGalaxy…)"),
        Site("tpb", "The Pirate Bay"),
        Site("yts", "YTS (películas)"),
        Site("eztv", "EZTV (series)"),
    )

    private fun enabled(id: String) = id !in Store.disabledSites

    /** Páginas en español: Torrentio las tiene integradas como proveedores. */
    private val SPANISH_PROVIDERS = listOf("cinecalidad", "mejortorrent", "wolfmax4k", "besttorrents")

    /**
     * Add-ons que hacen de puente hacia las páginas en español (sus webs cambian de dominio a menudo,
     * los add-ons se mantienen al día). Se consultan junto a los add-ons del usuario.
     */
    fun builtinAddons(): List<String> = buildList {
        val providers = SPANISH_PROVIDERS.filter { enabled(it) }
        if (providers.isNotEmpty()) add("https://torrentio.strem.fun/providers=${providers.joinToString(",")}|language=latino,spanish")
        if (enabled("peerflix")) add("https://peerflix.mov")
    }

    /** Búsqueda de un título concreto (desde el catálogo de TMDB). */
    suspend fun byTitle(
        imdb: String, title: String, originalTitle: String, year: String,
        season: Int?, episode: Int?,
    ): List<TorrentResult> = coroutineScope {
        val tv = season != null && episode != null
        val ep = if (tv) String.format(Locale.US, "S%02dE%02d", season, episode) else ""
        val names = listOf(originalTitle, title).map { clean(it) }.filter { it.isNotBlank() }.distinct()
        val queries = names.map { n -> if (tv) "$n $ep" else "$n $year".trim() }

        val jobs = buildList {
            if (enabled("knaben")) queries.forEach { q -> add(async(Dispatchers.IO) { safe { knaben(q) } }) }
            if (enabled("tpb")) {
                add(async(Dispatchers.IO) { safe { tpb(if (tv) "${names.first()} $ep" else imdb) } })
                if (!tv) add(async(Dispatchers.IO) { safe { tpb(queries.first()) } })
            }
            if (!tv && enabled("yts")) add(async(Dispatchers.IO) { safe { yts(imdb) } })
            if (tv && enabled("eztv")) add(async(Dispatchers.IO) { safe { eztv(imdb, season!!, episode!!) } })
        }
        val all = jobs.awaitAll().flatten()
        // Que de verdad sea ese título (y ese episodio)
        all.filter { r -> matches(r.title, names, year, if (tv) ep else null) }
    }

    /** Búsqueda libre: lo que escribas, en todas las páginas. */
    suspend fun byText(query: String): List<TorrentResult> = coroutineScope {
        val q = query.trim()
        val jobs = buildList {
            if (enabled("knaben")) add(async(Dispatchers.IO) { safe { knaben(q) } })
            if (enabled("tpb")) add(async(Dispatchers.IO) { safe { tpb(q) } })
            if (enabled("yts")) add(async(Dispatchers.IO) { safe { yts(q) } })
        }
        jobs.awaitAll().flatten()
    }

    private inline fun safe(block: () -> List<TorrentResult>): List<TorrentResult> =
        runCatching(block).getOrElse { emptyList() }

    // ------------------------------------------------------------------ sitios

    private fun knaben(query: String): List<TorrentResult> {
        val body = JSONObject()
            .put("search_type", "100%")
            .put("search_field", "title")
            .put("query", query)
            .put("order_by", "seeders")
            .put("order_direction", "desc")
            .put("from", 0)
            .put("size", 100)
            .put("hide_unsafe", true)
            .put("hide_xxx", true)
        val o = JSONObject(post("https://api.knaben.org/v1", body.toString()))
        val hits = o.optJSONArray("hits") ?: return emptyList()
        return (0 until hits.length()).mapNotNull { i ->
            val h = hits.getJSONObject(i)
            val hash = h.optString("hash").lowercase().takeIf { it.length == 40 }
                ?: Regex("btih:([a-fA-F0-9]{40})").find(h.optString("magnetUrl"))?.groupValues?.get(1)?.lowercase()
                ?: return@mapNotNull null
            val name = h.optString("title")
            result(name, hash, h.optInt("seeders"), h.optLong("bytes"), h.optString("tracker").ifEmpty { "Knaben" })
        }
    }

    private fun tpb(query: String): List<TorrentResult> {
        val url = "https://apibay.org/q.php?q=" + URLEncoder.encode(query, "UTF-8") + "&cat=200"
        val arr = JSONArray(Net.text(url, timeoutMs = TIMEOUT))
        return (0 until arr.length()).mapNotNull { i ->
            val t = arr.getJSONObject(i)
            val hash = t.optString("info_hash").lowercase()
            if (hash.length != 40 || hash.all { it == '0' }) return@mapNotNull null
            result(t.optString("name"), hash, t.optString("seeders").toIntOrNull() ?: 0, t.optString("size").toLongOrNull() ?: 0, "ThePirateBay")
        }
    }

    private val YTS_HOSTS = listOf("https://yts.mx", "https://yts.lt", "https://yts.am")

    private fun yts(query: String): List<TorrentResult> {
        var text: String? = null
        for (host in YTS_HOSTS) {
            text = runCatching {
                Net.text("$host/api/v2/list_movies.json?limit=20&query_term=" + URLEncoder.encode(query, "UTF-8"), timeoutMs = TIMEOUT)
            }.getOrNull()
            if (text != null) break
        }
        val movies = JSONObject(text ?: return emptyList()).optJSONObject("data")?.optJSONArray("movies") ?: return emptyList()
        val out = ArrayList<TorrentResult>()
        for (i in 0 until movies.length()) {
            val m = movies.getJSONObject(i)
            val name = "${m.optString("title_english", m.optString("title"))} (${m.optInt("year")})"
            val ts = m.optJSONArray("torrents") ?: continue
            for (j in 0 until ts.length()) {
                val t = ts.getJSONObject(j)
                val hash = t.optString("hash").lowercase().takeIf { it.length == 40 } ?: continue
                out.add(result("$name ${t.optString("quality")} ${t.optString("type")} YTS", hash, t.optInt("seeds"), t.optLong("size_bytes"), "YTS"))
            }
        }
        return out
    }

    private fun eztv(imdb: String, season: Int, episode: Int): List<TorrentResult> {
        val id = imdb.removePrefix("tt")
        val o = JSONObject(Net.text("https://eztvx.to/api/get-torrents?limit=100&imdb_id=$id", timeoutMs = TIMEOUT))
        val arr = o.optJSONArray("torrents") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val t = arr.getJSONObject(i)
            if (t.optString("season").toIntOrNull() != season || t.optString("episode").toIntOrNull() != episode) return@mapNotNull null
            val hash = t.optString("hash").lowercase().takeIf { it.length == 40 } ?: return@mapNotNull null
            result(t.optString("title", t.optString("filename")), hash, t.optInt("seeds"), t.optString("size_bytes").toLongOrNull() ?: 0, "EZTV")
        }
    }

    // ------------------------------------------------------------------ utilidades

    private fun result(name: String, hash: String, seeders: Int, size: Long, provider: String) = TorrentResult(
        title = name,
        infoHash = hash,
        fileIdx = -1,
        url = null,
        trackers = emptyList(),
        quality = TorrentAddon.quality(name),
        seeders = seeders,
        size = size,
        provider = provider,
        addon = "Web",
        lang = TorrentAddon.langTier("$name $provider"),
    )

    private fun post(url: String, json: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = TIMEOUT
        c.readTimeout = TIMEOUT
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", DEFAULT_UA)
        return try {
            c.outputStream.use { it.write(json.toByteArray()) }
            if (c.responseCode >= 400) throw Exception("HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun clean(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^A-Za-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    private fun norm(s: String) = clean(s).lowercase()

    /** El nombre del torrent tiene que contener el título (y el año o el episodio). */
    private fun matches(torrent: String, names: List<String>, year: String, ep: String?): Boolean {
        val t = " " + norm(torrent.replace('.', ' ').replace('_', ' ')) + " "
        val titleOk = names.any { n -> " ${norm(n)} " in t }
        if (!titleOk) return false
        if (ep != null) {
            val s = ep.substring(1, 3).toInt()
            val e = ep.substring(4, 6).toInt()
            return Regex("(?i)s0?${s}e0?${e}(?!\\d)|\\b${s}x0?${e}\\b").containsMatchIn(t)
        }
        if (year.length == 4) {
            val y = year.toInt()
            val years = Regex("\\b(19|20)\\d{2}\\b").findAll(t).map { it.value.toInt() }.toList()
            if (years.isNotEmpty() && years.none { kotlin.math.abs(it - y) <= 1 }) return false
        }
        return true
    }
}
