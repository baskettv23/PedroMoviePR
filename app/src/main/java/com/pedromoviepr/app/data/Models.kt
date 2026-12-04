package com.pedromoviepr.app.data

import org.json.JSONObject

enum class SourceType { M3U, XTREAM }

enum class ItemKind { LIVE, MOVIE, SERIES, EPISODE }

data class Source(
    val id: String,
    val name: String,
    val type: SourceType,
    val url: String,
    val user: String = "",
    val pass: String = "",
    val favorite: Boolean = false,
    val plays: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type.name).put("url", url)
        .put("user", user).put("pass", pass).put("favorite", favorite).put("plays", plays)

    companion object {
        fun fromJson(o: JSONObject) = Source(
            id = o.getString("id"),
            name = o.optString("name"),
            type = runCatching { SourceType.valueOf(o.optString("type")) }.getOrDefault(SourceType.M3U),
            url = o.optString("url"),
            user = o.optString("user"),
            pass = o.optString("pass"),
            favorite = o.optBoolean("favorite"),
            plays = o.optInt("plays"),
        )
    }
}

data class MediaEntry(
    val key: String,
    val title: String,
    val url: String,
    val logo: String? = null,
    val group: String = "",
    val kind: ItemKind = ItemKind.LIVE,
    val seriesId: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val sourceId: String? = null,
    val cookie: String? = null,
    /** Enlace magnet: el player lo descarga y lo reproduce mientras baja. */
    val torrent: String? = null,
    /** Archivo dentro del torrent (-1 = el video más grande). */
    val fileIdx: Int = -1,
    /** Código IMDb y episodio: sirven para buscar subtítulos en OpenSubtitles. */
    val imdb: String? = null,
    val season: Int = 0,
    val episode: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("cookie", cookie ?: "").put("torrent", torrent ?: "").put("fileIdx", fileIdx)
        .put("imdb", imdb ?: "").put("season", season).put("episode", episode)
        .put("key", key).put("title", title).put("url", url).put("logo", logo ?: "")
        .put("group", group).put("kind", kind.name).put("seriesId", seriesId ?: "")
        .put("ua", userAgent ?: "").put("referer", referer ?: "").put("sourceId", sourceId ?: "")

    companion object {
        fun fromJson(o: JSONObject) = MediaEntry(
            key = o.optString("key"),
            title = o.optString("title"),
            url = o.optString("url"),
            logo = o.optString("logo").ifEmpty { null },
            group = o.optString("group"),
            kind = runCatching { ItemKind.valueOf(o.optString("kind")) }.getOrDefault(ItemKind.LIVE),
            seriesId = o.optString("seriesId").ifEmpty { null },
            userAgent = o.optString("ua").ifEmpty { null },
            referer = o.optString("referer").ifEmpty { null },
            sourceId = o.optString("sourceId").ifEmpty { null },
            cookie = o.optString("cookie").ifEmpty { null },
            torrent = o.optString("torrent").ifEmpty { null },
            fileIdx = o.optInt("fileIdx", -1),
            imdb = o.optString("imdb").ifEmpty { null },
            season = o.optInt("season"),
            episode = o.optInt("episode"),
        )
    }
}

data class HistoryEntry(
    val item: MediaEntry,
    val position: Long,
    val duration: Long,
    val updated: Long,
    val next: MediaEntry? = null,
) {
    val progress: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f

    fun toJson(): JSONObject = JSONObject()
        .put("item", item.toJson()).put("position", position).put("duration", duration)
        .put("updated", updated).apply { next?.let { put("next", it.toJson()) } }

    companion object {
        fun fromJson(o: JSONObject) = HistoryEntry(
            item = MediaEntry.fromJson(o.getJSONObject("item")),
            position = o.optLong("position"),
            duration = o.optLong("duration"),
            updated = o.optLong("updated"),
            next = o.optJSONObject("next")?.let { MediaEntry.fromJson(it) },
        )
    }
}

data class Group(val name: String, val items: List<MediaEntry>)

/** Catálogo de una fuente: secciones (TV en vivo, Películas, Series) con sus grupos. */
data class Catalog(val sections: LinkedHashMap<String, List<Group>>)
