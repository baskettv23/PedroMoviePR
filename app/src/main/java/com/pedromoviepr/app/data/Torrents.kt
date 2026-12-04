package com.pedromoviepr.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** Un resultado del add-on: un torrent (infoHash) o un enlace directo (si el add-on usa debrid). */
data class TorrentResult(
    val title: String,
    val infoHash: String?,
    val fileIdx: Int,
    val url: String?,
    val trackers: List<String>,
    val quality: Int,
    val seeders: Int,
    val size: Long,
    val provider: String,
) {
    val qualityLabel: String get() = when {
        quality >= 2160 -> "4K"
        quality > 0 -> "${quality}p"
        else -> "SD"
    }

    val sizeLabel: String get() = when {
        size >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", size / (1L shl 30).toDouble())
        size > 0 -> "${size / (1L shl 20)} MB"
        else -> ""
    }

    fun magnet(name: String): String {
        val sb = StringBuilder("magnet:?xt=urn:btih:").append(infoHash)
            .append("&dn=").append(URLEncoder.encode(name, "UTF-8"))
        (trackers + TorrentAddon.TRACKERS).distinct().forEach { sb.append("&tr=").append(URLEncoder.encode(it, "UTF-8")) }
        return sb.toString()
    }
}

/** Busca torrents en un add-on de Stremio (formato /stream/{tipo}/{id}.json, como Torrentio). */
object TorrentAddon {

    /** Trackers públicos que se añaden al magnet para encontrar peers más rápido. */
    val TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://explodie.org:6969/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://open.demonii.com:1337/announce",
    )

    /** Acepta el enlace del manifest, con stremio:// o sin él. */
    fun normalize(raw: String): String {
        var u = raw.trim()
        if (u.startsWith("stremio://")) u = "https://" + u.removePrefix("stremio://")
        if (!u.startsWith("http")) u = "https://$u"
        return u.substringBefore("/manifest.json").trimEnd('/')
    }

    fun configured() = Store.torrentAddon.isNotBlank()

    suspend fun search(imdb: String, season: Int? = null, episode: Int? = null): List<TorrentResult> = withContext(Dispatchers.IO) {
        val base = normalize(Store.torrentAddon)
        val path = if (season != null && episode != null) "series/$imdb:$season:$episode" else "movie/$imdb"
        val o = JSONObject(Net.text("$base/stream/$path.json", headers = mapOf("Accept" to "application/json")))
        val arr = o.optJSONArray("streams") ?: return@withContext emptyList()
        (0 until arr.length()).mapNotNull { parse(arr.getJSONObject(it)) }
    }

    private val SEEDS = Regex("👤\\s*(\\d+)")
    private val SIZE = Regex("💾\\s*([\\d.,]+)\\s*([GM]B)", RegexOption.IGNORE_CASE)
    private val PROVIDER = Regex("⚙️\\s*(\\S+)")

    private fun parse(s: JSONObject): TorrentResult? {
        val hash = s.optString("infoHash").lowercase().takeIf { it.length == 40 }
        val url = s.optString("url").takeIf { it.startsWith("http") }
        if (hash == null && url == null) return null
        val name = s.optString("name")
        val title = s.optString("title").ifEmpty { s.optString("description") }
        val all = "$name $title"
        val trackers = s.optJSONArray("sources")?.let { a ->
            (0 until a.length()).map { a.getString(it) }.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") }
        } ?: emptyList()
        val size = SIZE.find(title)?.let { m ->
            val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
            (n * if (m.groupValues[2].equals("GB", true)) (1L shl 30) else (1L shl 20)).toLong()
        } ?: s.optJSONObject("behaviorHints")?.optLong("videoSize") ?: 0L
        return TorrentResult(
            title = title.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { name },
            infoHash = hash,
            fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1,
            url = url,
            trackers = trackers,
            quality = quality(all),
            seeders = SEEDS.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            size = size,
            provider = PROVIDER.find(title)?.groupValues?.get(1) ?: "",
        )
    }

    private fun quality(t: String): Int {
        val s = t.lowercase()
        return when {
            "2160" in s || "4k" in s || "uhd" in s -> 2160
            "1080" in s -> 1080
            "720" in s -> 720
            "480" in s || "576" in s -> 480
            else -> 0
        }
    }

    /**
     * Elige el mejor para ver al momento: enlaces directos primero, después la mejor calidad
     * que no pase de la preferida y, dentro de ella, el que tenga más seeders.
     */
    fun best(list: List<TorrentResult>): TorrentResult? {
        val max = Store.torrentQuality
        val direct = list.filter { it.url != null }
        val pool = direct.ifEmpty { list.filter { it.infoHash != null && it.seeders > 0 }.ifEmpty { list } }
        val fits = pool.filter { it.quality <= max }.ifEmpty { pool }
        // Pocas fuentes = arranca lento: se prefiere bajar un escalón antes que un torrent con 1–2 seeders.
        val healthy = fits.filter { it.url != null || it.seeders >= 5 }.ifEmpty { fits }
        return healthy.maxWithOrNull(compareBy<TorrentResult> { it.quality }.thenBy { it.seeders })
    }

    /** Orden para la lista: los mejores para ver al momento arriba. */
    fun sorted(list: List<TorrentResult>): List<TorrentResult> {
        val max = Store.torrentQuality
        return list.sortedWith(
            compareByDescending<TorrentResult> { it.url != null }
                .thenByDescending { it.quality <= max }
                .thenByDescending { it.quality }
                .thenByDescending { it.seeders }
        )
    }
}
