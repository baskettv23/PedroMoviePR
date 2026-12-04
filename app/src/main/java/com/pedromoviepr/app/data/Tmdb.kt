package com.pedromoviepr.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

data class TmdbItem(
    val id: Int,
    val isTv: Boolean,
    val title: String,
    val originalTitle: String,
    val year: String,
    val overview: String,
    val rating: Double,
    val poster: String?,
    val backdrop: String?,
)

/** Cliente de TMDB. Acepta la clave API (v3) o el token de lectura (v4). */
object Tmdb {
    private const val BASE = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/"
    private const val LANG = "es-MX"

    /** Listas por pestaña: nombre visible → endpoint. */
    val MOVIE_LISTS = linkedMapOf(
        "Tendencias" to "trending/movie/week",
        "Populares" to "movie/popular",
        "En cines" to "movie/now_playing",
        "Mejor valoradas" to "movie/top_rated",
        "Próximamente" to "movie/upcoming",
    )
    val TV_LISTS = linkedMapOf(
        "Tendencias" to "trending/tv/week",
        "Populares" to "tv/popular",
        "En emisión" to "tv/on_the_air",
        "Mejor valoradas" to "tv/top_rated",
    )

    fun hasKey() = Store.tmdbKey.isNotBlank()

    private fun get(path: String, params: String = ""): JSONObject {
        val key = Store.tmdbKey
        if (key.isBlank()) throw Exception("Falta la clave de TMDB")
        val bearer = key.length > 40
        val sep = if (path.contains('?')) "&" else "?"
        var url = "$BASE/$path${sep}language=$LANG$params"
        val headers = HashMap<String, String>()
        headers["Accept"] = "application/json"
        if (bearer) headers["Authorization"] = "Bearer $key" else url += "&api_key=$key"
        val text = try {
            Net.text(url, headers = headers)
        } catch (e: Exception) {
            if (e.message?.contains("401") == true) throw Exception("La clave de TMDB no es válida")
            throw e
        }
        return JSONObject(text)
    }

    private fun parse(o: JSONObject, forceTv: Boolean?): TmdbItem? {
        val type = o.optString("media_type")
        if (type == "person") return null
        val tv = forceTv ?: (type == "tv")
        val title = o.optString(if (tv) "name" else "title").ifEmpty { o.optString("title", o.optString("name")) }
        if (title.isBlank()) return null
        val date = o.optString(if (tv) "first_air_date" else "release_date")
        return TmdbItem(
            id = o.optInt("id"),
            isTv = tv,
            title = title,
            originalTitle = o.optString(if (tv) "original_name" else "original_title").ifEmpty { title },
            year = date.take(4),
            overview = o.optString("overview"),
            rating = o.optDouble("vote_average", 0.0),
            poster = o.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMG + "w342" + it },
            backdrop = o.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { IMG + "w780" + it },
        )
    }

    private fun list(o: JSONObject, forceTv: Boolean?): List<TmdbItem> {
        val arr = o.optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { parse(arr.getJSONObject(it), forceTv) }
    }

    suspend fun browse(endpoint: String, tv: Boolean, page: Int): List<TmdbItem> = withContext(Dispatchers.IO) {
        list(get(endpoint, "&page=$page&region=US"), tv)
    }

    suspend fun search(query: String, page: Int): List<TmdbItem> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        list(get("search/multi", "&query=$q&page=$page&include_adult=false"), null)
    }

    /** Código IMDb (tt…) del título: los add-ons de torrents buscan con él. */
    private val imdbCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun imdbId(item: TmdbItem): String = withContext(Dispatchers.IO) {
        val key = "${if (item.isTv) "tv" else "movie"}/${item.id}"
        imdbCache[key]?.let { return@withContext it }
        val o = get("$key/external_ids")
        val id = o.optString("imdb_id").takeIf { it.startsWith("tt") }
            ?: throw Exception("TMDB no tiene el código IMDb de «${item.title}»")
        imdbCache[key] = id
        id
    }

    data class Season(val number: Int, val name: String, val episodes: Int)
    data class Episode(val number: Int, val name: String)

    suspend fun seasons(tvId: Int): List<Season> = withContext(Dispatchers.IO) {
        val arr = get("tv/$tvId").optJSONArray("seasons") ?: return@withContext emptyList()
        (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Season(it.optInt("season_number"), it.optString("name"), it.optInt("episode_count")) }
            .filter { it.number > 0 && it.episodes > 0 }
    }

    suspend fun episodes(tvId: Int, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        val arr = get("tv/$tvId/season/$season").optJSONArray("episodes") ?: return@withContext emptyList()
        (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Episode(it.optInt("episode_number"), it.optString("name")) }
    }
}
