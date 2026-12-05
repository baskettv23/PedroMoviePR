package com.pedromoviepr.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

const val SECTION_LIVE = "TV en vivo"
const val SECTION_MOVIES = "Películas"
const val SECTION_SERIES = "Series"

object Net {
    fun open(url: String, ua: String = DEFAULT_UA, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 30000): HttpURLConnection {
        var current = url
        repeat(5) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.connectTimeout = minOf(15000, timeoutMs)
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", ua)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw Exception("Redirección sin destino")
                current = URL(URL(current), loc).toString()
                c.disconnect()
            } else if (code >= 400) {
                c.disconnect()
                throw Exception("El servidor respondió $code")
            } else {
                return c
            }
        }
        throw Exception("Demasiadas redirecciones")
    }

    fun text(url: String, ua: String = DEFAULT_UA, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 30000): String {
        val c = open(url, ua, headers, timeoutMs)
        return try {
            c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}

object Repository {
    private val cache = HashMap<String, Catalog>()

    fun cached(sourceId: String): Catalog? = cache[sourceId]

    suspend fun load(source: Source, force: Boolean = false): Catalog = withContext(Dispatchers.IO) {
        if (!force) cache[source.id]?.let { return@withContext it }
        val catalog = when (source.type) {
            SourceType.M3U -> loadM3u(source)
            SourceType.XTREAM -> loadXtream(source)
        }
        cache[source.id] = catalog
        catalog
    }

    // ---------------- M3U ----------------

    private val attrRegex = Regex("""([\w-]+)="([^"]*)"""")

    private fun loadM3u(source: Source): Catalog {
        // Listas bajadas de Telegram quedan guardadas como archivo dentro de la app
        val local = source.url.startsWith("/") || source.url.startsWith("file:")
        val conn = if (local) null else Net.open(source.url)
        val items = ArrayList<MediaEntry>()
        try {
            val input = conn?.inputStream ?: java.io.File(source.url.removePrefix("file://")).inputStream()
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                var title: String? = null
                var logo: String? = null
                var group = ""
                var ua: String? = null
                var referer: String? = null
                while (true) {
                    val raw = reader.readLine() ?: break
                    val line = raw.trim()
                    if (line.isEmpty()) continue
                    when {
                        line.startsWith("#EXTINF", true) -> {
                            val attrs = attrRegex.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                            val comma = line.lastIndexOf(',')
                            title = if (comma >= 0) line.substring(comma + 1).trim() else null
                            if (title.isNullOrEmpty()) title = attrs["tvg-name"]
                            logo = attrs["tvg-logo"]?.ifEmpty { null }
                            group = attrs["group-title"] ?: ""
                        }
                        line.startsWith("#EXTGRP:", true) -> group = line.substringAfter(':').trim()
                        line.startsWith("#EXTVLCOPT:http-user-agent=", true) -> ua = line.substringAfter('=').trim()
                        line.startsWith("#EXTVLCOPT:http-referrer=", true) -> referer = line.substringAfter('=').trim()
                        line.startsWith("#") -> Unit
                        else -> {
                            var url = line
                            // Formato url|User-Agent=...&Referer=...
                            if (url.contains('|')) {
                                val extra = url.substringAfter('|')
                                url = url.substringBefore('|')
                                extra.split('&').forEach { kv ->
                                    val k = kv.substringBefore('=').lowercase()
                                    val v = kv.substringAfter('=', "")
                                    if (k == "user-agent") ua = v
                                    if (k == "referer" || k == "referrer") referer = v
                                }
                            }
                            val name = title ?: url.substringAfterLast('/')
                            items.add(
                                MediaEntry(
                                    key = "${source.id}|$url",
                                    title = name,
                                    url = url,
                                    logo = logo,
                                    group = group.ifEmpty { "Sin grupo" },
                                    kind = guessKind(url, group),
                                    userAgent = ua,
                                    referer = referer,
                                    sourceId = source.id,
                                )
                            )
                            title = null; logo = null; group = ""; ua = null; referer = null
                        }
                    }
                }
            }
        } finally {
            conn?.disconnect()
        }
        if (items.isEmpty()) throw Exception("La lista está vacía o no es M3U")

        val sections = LinkedHashMap<String, List<Group>>()
        fun add(section: String, kinds: Set<ItemKind>) {
            val groups = items.filter { it.kind in kinds }
                .groupBy { it.group }
                .map { Group(it.key, it.value) }
            if (groups.isNotEmpty()) sections[section] = groups
        }
        add(SECTION_LIVE, setOf(ItemKind.LIVE))
        add(SECTION_MOVIES, setOf(ItemKind.MOVIE))
        add(SECTION_SERIES, setOf(ItemKind.EPISODE))
        return Catalog(sections)
    }

    private fun guessKind(url: String, group: String): ItemKind {
        val u = url.lowercase()
        val g = group.lowercase()
        return when {
            "/series/" in u || "serie" in g -> ItemKind.EPISODE
            "/movie/" in u || "/movies/" in u || "pelicula" in g || "película" in g || "movie" in g || "vod" in g -> ItemKind.MOVIE
            u.substringBefore('?').let { it.endsWith(".mp4") || it.endsWith(".mkv") || it.endsWith(".avi") } -> ItemKind.MOVIE
            else -> ItemKind.LIVE
        }
    }

    // ---------------- Xtream Codes ----------------

    fun xtreamHost(raw: String): String {
        var h = raw.trim().trimEnd('/')
        if (!h.startsWith("http://") && !h.startsWith("https://")) h = "http://$h"
        h = h.removeSuffix("/player_api.php").removeSuffix("/get.php")
        return h
    }

    private fun api(s: Source, action: String, extra: String = ""): String {
        val u = URLEncoder.encode(s.user, "UTF-8")
        val p = URLEncoder.encode(s.pass, "UTF-8")
        return "${xtreamHost(s.url)}/player_api.php?username=$u&password=$p&action=$action$extra"
    }

    private fun jsonArray(text: String): JSONArray =
        runCatching { JSONArray(text) }.getOrElse { JSONArray() }

    private fun categories(s: Source, action: String): Map<String, String> {
        val arr = jsonArray(Net.text(api(s, action)))
        val map = LinkedHashMap<String, String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            map[o.optString("category_id")] = o.optString("category_name")
        }
        return map
    }

    private fun loadXtream(s: Source): Catalog {
        // Comprueba credenciales
        val auth = runCatching { JSONObject(Net.text("${xtreamHost(s.url)}/player_api.php?username=${URLEncoder.encode(s.user, "UTF-8")}&password=${URLEncoder.encode(s.pass, "UTF-8")}")) }
            .getOrElse { throw Exception("No se pudo conectar al servidor Xtream") }
        val info = auth.optJSONObject("user_info")
        if (info != null && info.optInt("auth", 1) == 0) throw Exception("Usuario o contraseña incorrectos")

        val host = xtreamHost(s.url)
        val u = s.user
        val p = s.pass
        val sections = LinkedHashMap<String, List<Group>>()

        fun build(
            cats: Map<String, String>,
            streamAction: String,
            mapper: (JSONObject) -> MediaEntry,
        ): List<Group> {
            val arr = jsonArray(Net.text(api(s, streamAction)))
            val all = ArrayList<MediaEntry>(arr.length())
            for (i in 0 until arr.length()) all.add(mapper(arr.getJSONObject(i)))
            val byCat = all.groupBy { it.group }
            val ordered = ArrayList<Group>()
            cats.values.distinct().forEach { name -> byCat[name]?.let { ordered.add(Group(name, it)) } }
            byCat.filterKeys { it !in cats.values }.forEach { ordered.add(Group(it.key, it.value)) }
            return ordered
        }

        val liveCats = categories(s, "get_live_categories")
        val live = build(liveCats, "get_live_streams") { o ->
            val id = o.optString("stream_id")
            MediaEntry(
                key = "${s.id}|live|$id",
                title = o.optString("name"),
                url = "$host/live/$u/$p/$id.m3u8",
                logo = o.optString("stream_icon").ifEmpty { null },
                group = liveCats[o.optString("category_id")] ?: "Otros",
                kind = ItemKind.LIVE,
                sourceId = s.id,
            )
        }
        if (live.isNotEmpty()) sections[SECTION_LIVE] = live

        val vodCats = categories(s, "get_vod_categories")
        val vod = build(vodCats, "get_vod_streams") { o ->
            val id = o.optString("stream_id")
            val ext = o.optString("container_extension").ifEmpty { "mp4" }
            MediaEntry(
                key = "${s.id}|movie|$id",
                title = o.optString("name"),
                url = "$host/movie/$u/$p/$id.$ext",
                logo = o.optString("stream_icon").ifEmpty { null },
                group = vodCats[o.optString("category_id")] ?: "Otros",
                kind = ItemKind.MOVIE,
                sourceId = s.id,
            )
        }
        if (vod.isNotEmpty()) sections[SECTION_MOVIES] = vod

        val serCats = categories(s, "get_series_categories")
        val series = build(serCats, "get_series") { o ->
            val id = o.optString("series_id")
            MediaEntry(
                key = "${s.id}|series|$id",
                title = o.optString("name"),
                url = "",
                logo = o.optString("cover").ifEmpty { null },
                group = serCats[o.optString("category_id")] ?: "Otros",
                kind = ItemKind.SERIES,
                seriesId = id,
                sourceId = s.id,
            )
        }
        if (series.isNotEmpty()) sections[SECTION_SERIES] = series
        if (sections.isEmpty()) throw Exception("El servidor no devolvió contenido")
        return Catalog(sections)
    }

    /** Episodios de una serie Xtream, ordenados por temporada y número. */
    suspend fun episodes(source: Source, series: MediaEntry): List<MediaEntry> = withContext(Dispatchers.IO) {
        val host = xtreamHost(source.url)
        val o = JSONObject(Net.text(api(source, "get_series_info", "&series_id=${series.seriesId}")))
        val eps = o.optJSONObject("episodes") ?: return@withContext emptyList()
        val out = ArrayList<MediaEntry>()
        val seasons = eps.keys().asSequence().toList().sortedBy { it.toIntOrNull() ?: 0 }
        for (season in seasons) {
            val arr = eps.optJSONArray(season) ?: continue
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val id = e.optString("id")
                val ext = e.optString("container_extension").ifEmpty { "mp4" }
                val num = e.optString("episode_num")
                val epTitle = e.optString("title").ifEmpty { "Episodio $num" }
                val img = e.optJSONObject("info")?.optString("movie_image")?.ifEmpty { null }
                out.add(
                    MediaEntry(
                        key = "${source.id}|episode|$id",
                        title = "T$season E$num · ${epTitle.removePrefix(series.title).trim(' ', '-', '|')}".trimEnd(' ', '·'),
                        url = "$host/series/${source.user}/${source.pass}/$id.$ext",
                        logo = img ?: series.logo,
                        group = series.title,
                        kind = ItemKind.EPISODE,
                        sourceId = source.id,
                    )
                )
            }
        }
        out
    }
}
