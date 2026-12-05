package com.pedromoviepr.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Busca versiones nuevas en GitHub Releases, las descarga e instala. */
object Updater {
    private const val API = "https://api.github.com/repos/baskettv23/PedroMoviePR/releases/latest"

    data class Release(val version: String, val notes: String, val apkUrl: String, val size: Long)

    fun currentVersion(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    /** Devuelve la versión nueva, o null si ya tienes la última. */
    suspend fun check(ctx: Context): Release? = withContext(Dispatchers.IO) {
        val o = JSONObject(Net.text(API, headers = mapOf("Accept" to "application/vnd.github+json"), timeoutMs = 15_000))
        val tag = o.optString("tag_name").removePrefix("v")
        val assets = o.optJSONArray("assets") ?: return@withContext null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk", true) } ?: return@withContext null
        Store.lastUpdateCheck = System.currentTimeMillis()
        if (!isNewer(tag, currentVersion(ctx))) return@withContext null
        Release(tag, o.optString("body").trim(), apk.optString("browser_download_url"), apk.optLong("size"))
    }

    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Descarga el APK. [progress] recibe de 0 a 100. */
    suspend fun download(ctx: Context, rel: Release, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.externalCacheDir ?: ctx.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "PedroMoviePR-${rel.version}.apk")
        var url = rel.apkUrl
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", DEFAULT_UA)
            val code = c.responseCode
            if (code in 300..399 && hops++ < 5) {
                url = c.getHeaderField("Location") ?: break
                c.disconnect()
                continue
            }
            if (code >= 400) throw Exception("No se pudo descargar (HTTP $code)")
            break
        }
        val total = c.contentLengthLong.takeIf { it > 0 } ?: rel.size
        c.inputStream.use { input ->
            out.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    done += n
                    val p = if (total > 0) (done * 100 / total).toInt() else 0
                    if (p != last) { last = p; withContext(Dispatchers.Main) { progress(p) } }
                }
            }
        }
        c.disconnect()
        out
    }

    /** true si ya se puede instalar; si no, abre el permiso de "instalar apps desconocidas". */
    fun canInstall(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        if (ctx.packageManager.canRequestPackageInstalls()) return true
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return false
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
