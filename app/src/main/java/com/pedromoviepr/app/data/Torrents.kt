package com.pedromoviepr.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
    val addon: String = "",
    /** 0 = latino, 1 = español de España, 2 = otro idioma (normalmente inglés). */
    val lang: Int = 2,
) {
    val spanish: Boolean get() = lang < 2

    val langFlag: String get() = when (lang) { 0 -> "🇲🇽 Latino"; 1 -> "🇪🇸 Español"; else -> "" }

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

/**
 * Busca torrents en uno o varios add-ons de Stremio (formato /stream/{tipo}/{id}.json: Torrentio, Comet, MediaFusion…).
 * Consulta todos a la vez, no espera a los lentos y guarda los resultados un rato.
 */
object TorrentAddon {

    /** Configuración de Torrentio con las fuentes en español y latino, sin debrid. */
    const val TORRENTIO_ES = "https://torrentio.strem.fun/providers=yts,eztv,1337x,thepiratebay,kickasstorrents,torrentgalaxy," +
        "magnetdl,mejortorrent,wolfmax4k,cinecalidad,besttorrents|language=latino,spanish|qualityfilter=scr,cam,unknown"

    /** Trackers públicos que se añaden al magnet para encontrar peers más rápido. */
    val TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://explodie.org:6969/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://opentracker.i2p.rocks:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://tracker.moeking.me:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
    )

    /** Tiempo máximo por add-on. */
    private const val TIMEOUT = 12_000
    /** Si ya llegó algo bueno, no se espera a los demás más de esto. */
    private const val GRACE = 5_000L
    private const val CACHE_MS = 30 * 60_000L

    private val cache = ConcurrentHashMap<String, Pair<Long, List<TorrentResult>>>()

    /** Acepta el enlace del manifest, con stremio:// o sin él. */
    fun normalize(raw: String): String {
        var u = raw.trim()
        if (u.startsWith("stremio://")) u = "https://" + u.removePrefix("stremio://")
        if (!u.startsWith("http")) u = "https://$u"
        return u.substringBefore("/manifest.json").trimEnd('/')
    }

    /** Hay de dónde buscar: add-ons o buscadores integrados. */
    fun configured() = Store.torrentAddons.isNotEmpty() || TorrentSites.ALL.any { it.id !in Store.disabledSites }

    private fun label(base: String): String {
        val host = runCatching { java.net.URL(base).host }.getOrDefault(base)
        return when {
            "torrentio" in host && "cinecalidad" in base -> "Español"
            "torrentio" in host -> "Torrentio"
            "comet" in host -> "Comet"
            "mediafusion" in host -> "MediaFusion"
            "torrentsdb" in host -> "TorrentsDB"
            "peerflix" in host -> "Peerflix"
            "torrentclaw" in host -> "TorrentClaw"
            else -> host.removePrefix("www.").substringBefore('.')
        }
    }

    suspend fun search(
        imdb: String, season: Int? = null, episode: Int? = null,
        title: String = "", originalTitle: String = "", year: String = "",
    ): List<TorrentResult> = coroutineScope {
        val addons = (Store.torrentAddons.map { normalize(it) } + TorrentSites.builtinAddons()).distinct()
        if (!configured()) throw Exception("Agrega un add-on de torrents en Ajustes")
        val path = if (season != null && episode != null) "series/$imdb:$season:$episode" else "movie/$imdb"
        val key = addons.joinToString("|") + "#" + Store.disabledSites.sorted().joinToString(",") + "#" + path
        cache[key]?.let { (t, list) -> if (System.currentTimeMillis() - t < CACHE_MS && list.isNotEmpty()) return@coroutineScope list }

        val firstHit = java.util.concurrent.atomic.AtomicLong(0)
        val jobs = addons.map { base ->
            async(Dispatchers.IO) {
                runCatching { fetch(base, path) }.also { r ->
                    if (r.getOrNull()?.isNotEmpty() == true) firstHit.compareAndSet(0, System.currentTimeMillis())
                }
            }
        } + if (title.isNotBlank()) listOf(async(Dispatchers.IO) {
            // Páginas de torrents integradas (Knaben, The Pirate Bay, YTS, EZTV)
            runCatching { TorrentSites.byTitle(imdb, title, originalTitle, year, season, episode) }.also { r ->
                if (r.getOrNull()?.isNotEmpty() == true) firstHit.compareAndSet(0, System.currentTimeMillis())
            }
        }) else emptyList()
        // Espera a todos, pero si uno ya trajo resultados no se queda esperando por los lentos.
        val start = System.currentTimeMillis()
        while (jobs.any { !it.isCompleted }) {
            val now = System.currentTimeMillis()
            val hit = firstHit.get()
            if (hit > 0 && now - hit > GRACE) break
            if (now - start > TIMEOUT + 1000) break
            delay(100)
        }
        val done = jobs.filter { it.isCompleted }.map { it.await() }
        jobs.filter { !it.isCompleted }.forEach { it.cancel() }
        val merged = merge(done.mapNotNull { it.getOrNull() }.flatten())
        if (merged.isEmpty()) {
            val err = done.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (err != null && done.all { it.isFailure }) throw Exception("Los add-ons no respondieron (${err.message})")
        } else cache[key] = System.currentTimeMillis() to merged
        merged
    }

    private fun fetch(base: String, path: String): List<TorrentResult> {
        val text = try {
            Net.text("$base/stream/$path.json", headers = mapOf("Accept" to "application/json"), timeoutMs = TIMEOUT)
        } catch (e: Exception) {
            // Torrentio a veces responde 429 si se busca muy seguido: un reintento corto
            if (e.message?.contains("429") == true) {
                Thread.sleep(1200)
                Net.text("$base/stream/$path.json", headers = mapOf("Accept" to "application/json"), timeoutMs = TIMEOUT)
            } else throw e
        }
        val arr = JSONObject(text).optJSONArray("streams") ?: return emptyList()
        val name = label(base)
        return (0 until arr.length()).mapNotNull { runCatching { parse(arr.getJSONObject(it), name) }.getOrNull() }
    }

    /** Une los resultados de todos los add-ons: el mismo torrent sale una vez, con los datos más completos. */
    private fun merge(all: List<TorrentResult>): List<TorrentResult> {
        val out = LinkedHashMap<String, TorrentResult>()
        for (r in all) {
            val k = r.url ?: "${r.infoHash}:${r.fileIdx}"
            val prev = out[k]
            out[k] = if (prev == null) r else prev.copy(
                seeders = maxOf(prev.seeders, r.seeders),
                size = if (prev.size > 0) prev.size else r.size,
                quality = maxOf(prev.quality, r.quality),
                trackers = (prev.trackers + r.trackers).distinct(),
                provider = prev.provider.ifEmpty { r.provider },
                lang = minOf(prev.lang, r.lang),
                fileIdx = if (prev.fileIdx >= 0) prev.fileIdx else r.fileIdx,
            )
        }
        return out.values.toList()
    }

    private val SEEDS = listOf(
        Regex("👤\\s*(\\d+)"), Regex("🌱\\s*(\\d+)"), Regex("⬆️?\\s*(\\d+)"),
        Regex("(?i)seed(?:ers|s)?\\W{0,3}(\\d+)"),
    )
    private val SIZE = Regex("([\\d]+(?:[.,]\\d+)?)\\s*(TB|GB|MB|TiB|GiB|MiB)\\b", RegexOption.IGNORE_CASE)
    private val PROVIDER = Regex("(?:⚙️|🔎|🔍)\\s*([^\\s|]+)")
    private val LATINO = Regex(
        "(?i)🇲🇽|🇦🇷|🇨🇴|🇨🇱|🇵🇪|🇻🇪|\\b(latino|latam|lat|es-?la|es-?mx|spa-?lat|espa[nñ]ol\\s+latino|audio\\s+latino)\\b|cinecalidad"
    )
    private val CASTELLANO = Regex(
        "(?i)🇪🇸|\\b(castellano|spanish|espa[nñ]ol|esp|spa|es-?es|spain)\\b|mejortorrent|wolfmax|besttorrents|dontorrent|divxtotal|grantorrent"
    )

    /** 0 = latino, 1 = español de España, 2 = otro idioma. */
    fun langTier(t: String): Int = when {
        LATINO.containsMatchIn(t) -> 0
        CASTELLANO.containsMatchIn(t) -> 1
        else -> 2
    }

    fun isSpanish(t: String) = langTier(t) < 2

    /** Búsqueda libre por texto en todas las páginas integradas. */
    suspend fun searchText(query: String): List<TorrentResult> = merge(TorrentSites.byText(query))

    private fun parse(s: JSONObject, addon: String): TorrentResult? {
        var hash = s.optString("infoHash").lowercase().takeIf { it.length == 40 }
        val url = s.optString("url").takeIf { it.startsWith("http") }
        // Algunos add-ons mandan el magnet en "url"
        val magnet = s.optString("url").takeIf { it.startsWith("magnet:") }
        if (hash == null && magnet != null) hash = Regex("btih:([a-fA-F0-9]{40})").find(magnet)?.groupValues?.get(1)?.lowercase()
        if (hash == null && url == null) return null
        val name = s.optString("name")
        val title = s.optString("title").ifEmpty { s.optString("description") }
        val hints = s.optJSONObject("behaviorHints")
        val filename = hints?.optString("filename").orEmpty()
        val all = "$name $title $filename"
        val trackers = s.optJSONArray("sources")?.let { a ->
            (0 until a.length()).map { a.getString(it) }.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") }
        } ?: emptyList()
        val size = hints?.optLong("videoSize")?.takeIf { it > 0 } ?: SIZE.find(title)?.let { m ->
            val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
            val mult = when (m.groupValues[2].uppercase().take(1)) { "T" -> 1L shl 40; "G" -> 1L shl 30; else -> 1L shl 20 }
            (n * mult).toLong()
        } ?: 0L
        return TorrentResult(
            title = (filename.ifEmpty { title.lineSequence().firstOrNull()?.trim().orEmpty() }).ifEmpty { name },
            infoHash = hash,
            fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx", -1) else -1,
            url = url,
            trackers = trackers,
            quality = quality(all),
            seeders = SEEDS.firstNotNullOfOrNull { it.find(title)?.groupValues?.get(1)?.toIntOrNull() } ?: 0,
            size = size,
            provider = PROVIDER.find(title)?.groupValues?.get(1) ?: "",
            addon = addon,
            lang = langTier("$all ${PROVIDER.find(title)?.groupValues?.get(1).orEmpty()}"),
        )
    }

    fun quality(t: String): Int {
        val s = t.lowercase()
        return when {
            "2160" in s || "4k" in s || "uhd" in s -> 2160
            "1080" in s -> 1080
            "720" in s -> 720
            "480" in s || "576" in s || "sd" == s.trim() -> 480
            else -> 0
        }
    }

    /**
     * Ordena del mejor al peor para ver al momento:
     * enlaces directos (debrid) → en español → la mejor calidad que no pase de la preferida →
     * con suficientes seeders → tamaño razonable para torrent → más seeders.
     */
    fun ranked(list: List<TorrentResult>): List<TorrentResult> {
        val max = Store.torrentQuality
        val maxTorrentSize = when { max >= 2160 -> 40L shl 30; max >= 1080 -> 12L shl 30; else -> 4L shl 30 }
        return list.sortedWith(
            compareByDescending<TorrentResult> { it.url != null || it.seeders > 0 }
                // Idioma: latino primero, si no hay español, y al final inglés (si tiene con qué arrancar)
                .thenBy { if (it.url != null || it.seeders >= 2) it.lang else 2 }
                .thenByDescending { it.url != null }
                .thenByDescending { it.quality <= max }
                .thenByDescending { it.url != null || it.seeders >= 8 }
                .thenByDescending { it.quality }
                .thenByDescending { it.url != null || it.size in 1..maxTorrentSize }
                .thenByDescending { it.seeders }
        )
    }

    fun best(list: List<TorrentResult>): TorrentResult? = ranked(list).firstOrNull()

    /** Orden para la lista completa. */
    fun sorted(list: List<TorrentResult>): List<TorrentResult> = ranked(list)
}
