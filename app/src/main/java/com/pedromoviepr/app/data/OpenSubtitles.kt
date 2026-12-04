package com.pedromoviepr.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Subtítulos de OpenSubtitles a través del add-on oficial de Stremio (no necesita cuenta ni clave). */
object OpenSubtitles {
    private const val BASE = "https://opensubtitles-v3.strem.io/subtitles"

    data class Sub(val url: String, val lang: String, val name: String) {
        val langLabel: String get() = LANGS[lang] ?: lang.uppercase()
    }

    private val LANGS = mapOf(
        "spa" to "🇪🇸 Español", "spl" to "🇲🇽 Español latino", "scc" to "Español", "eng" to "🇺🇸 Inglés",
        "por" to "🇵🇹 Portugués", "pob" to "🇧🇷 Portugués (BR)", "fre" to "🇫🇷 Francés", "fra" to "🇫🇷 Francés",
        "ita" to "🇮🇹 Italiano", "ger" to "🇩🇪 Alemán", "deu" to "🇩🇪 Alemán",
    )

    fun isSpanish(lang: String) = lang in setOf("spa", "spl", "scc", "es", "esp")

    private val cache = HashMap<String, List<Sub>>()

    suspend fun search(imdb: String, season: Int, episode: Int): List<Sub> = withContext(Dispatchers.IO) {
        val path = if (season > 0 && episode > 0) "series/$imdb:$season:$episode" else "movie/$imdb"
        cache[path]?.let { return@withContext it }
        val arr = JSONObject(Net.text("$BASE/$path.json", timeoutMs = 15_000)).optJSONArray("subtitles")
            ?: return@withContext emptyList()
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("url").startsWith("http") }
            .map { Sub(it.optString("url"), it.optString("lang"), it.optString("subtitleFileName").ifEmpty { it.optString("movieReleaseName") }) }
        // Español primero (latino antes), después inglés, después el resto
        val sorted = list.sortedBy {
            when {
                it.lang == "spl" -> 0
                isSpanish(it.lang) -> 1
                it.lang == "eng" -> 2
                else -> 3
            }
        }
        cache[path] = sorted
        sorted
    }

    /**
     * Busca el código IMDb de algo que no vino del catálogo (listas M3U, magnets) por su nombre,
     * y saca la temporada/episodio del título si los tiene (S01E02, 1x02).
     */
    suspend fun resolve(title: String): Triple<String, Int, Int>? {
        if (!Tmdb.hasKey()) return null
        val ep = Regex("(?i)s(\\d{1,2})\\s*e(\\d{1,3})|\\b(\\d{1,2})x(\\d{2})\\b").find(title)
        val season = ep?.let { (it.groupValues[1].ifEmpty { it.groupValues[3] }).toIntOrNull() } ?: 0
        val episode = ep?.let { (it.groupValues[2].ifEmpty { it.groupValues[4] }).toIntOrNull() } ?: 0
        val clean = title
            .replace(Regex("(?i)\\b(s\\d{1,2}\\s*e\\d{1,3}|\\d{1,2}x\\d{2}|\\d{3,4}p|4k|uhd|web-?dl|webrip|bluray|brrip|hdrip|x26[45]|hevc|h26[45]|latino|castellano|spanish|dual|multi)\\b.*"), "")
            .replace(Regex("[._\\[\\]()-]+"), " ")
            .replace(Regex("\\b(19|20)\\d{2}\\b.*"), "")
            .trim()
        if (clean.length < 2) return null
        val found = runCatching { Tmdb.search(clean, 1) }.getOrNull()?.firstOrNull { (season > 0) == it.isTv }
            ?: runCatching { Tmdb.search(clean, 1) }.getOrNull()?.firstOrNull()
            ?: return null
        val imdb = runCatching { Tmdb.imdbId(found) }.getOrNull() ?: return null
        return Triple(imdb, season, episode)
    }
}
