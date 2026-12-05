package com.pedromoviepr.app.torrent

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Reproduce torrents mientras se descargan:
 * baja primero el inicio y el final del video, sigue en orden y, si saltas a otro punto,
 * pide con prioridad las piezas de ahí. El video se sirve al player por http://127.0.0.1.
 */
object TorrentEngine {
    private const val TAG = "TorrentEngine"
    private val VIDEO = setOf("mkv", "mp4", "m4v", "avi", "webm", "mov", "ts", "m2ts", "wmv", "flv", "mpg", "mpeg")

    /** Bytes que se piden por delante de lo que está leyendo el player. */
    private const val READ_AHEAD = 24L shl 20
    /** Lo que tiene que estar descargado antes de empezar a reproducir. */
    private const val PREBUFFER = 3L shl 20

    private var session: SessionManager? = null
    private var server: StreamServer? = null
    private lateinit var dir: File
    @Volatile private var saveDir: File? = null

    @Volatile var handle: TorrentHandle? = null; private set
    @Volatile private var info: TorrentInfo? = null
    @Volatile var fileIndex = -1; private set
    @Volatile var fileSize = 0L; private set
    @Volatile private var fileOffset = 0L
    @Volatile private var filePath: File? = null
    @Volatile private var readerPiece = -1
    @Volatile private var currentHash: String? = null

    /** Hay un torrent listo para reproducirse. */
    val active: Boolean get() = handle != null && fileIndex >= 0

    @Synchronized
    private fun ensureSession(ctx: Context): SessionManager {
        session?.let { if (it.isRunning) return it }
        dir = File(ctx.externalCacheDir ?: ctx.cacheDir, "torrents").apply { mkdirs() }
        // Restos de sesiones anteriores
        dir.listFiles()?.forEach { it.deleteRecursively() }
        val sp = SettingsPack()
            .connectionsLimit(200)
            .activeDownloads(2)
            .activeLimit(4)
            .maxPeerlistSize(2000)
            .alertQueueSize(1000)
        sp.setEnableDht(true)
        sp.setInteger(settings_pack.int_types.request_timeout.swigValue(), 10)
        sp.setInteger(settings_pack.int_types.peer_connect_timeout.swigValue(), 5)
        sp.setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
        val s = SessionManager(false)
        s.start(SessionParams(sp))
        session = s
        return s
    }

    private fun hashOf(magnet: String): String {
        val raw = Regex("btih:([a-zA-Z0-9]+)").find(magnet)?.groupValues?.get(1) ?: throw Exception("Magnet no válido")
        return if (raw.length == 32) base32ToHex(raw) else raw.lowercase()
    }

    private fun base32ToHex(s: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = StringBuilder()
        var buffer = 0L
        var bits = 0
        for (c in s.uppercase()) {
            buffer = (buffer shl 5) or alphabet.indexOf(c).toLong()
            bits += 5
            while (bits >= 4) {
                bits -= 4
                out.append("0123456789abcdef"[((buffer shr bits) and 0xF).toInt()])
            }
        }
        return out.toString()
    }

    /**
     * Abre el torrent y espera hasta que se puede reproducir. Devuelve la dirección local del video.
     * [status] recibe textos para mostrar mientras tanto.
     */
    /** Arranca la red de torrents de antemano (DHT) para que el primer video empiece antes. */
    fun warmUp(ctx: Context) {
        val app = ctx.applicationContext
        Thread { runCatching { ensureSession(app) } }.start()
    }

    /** Estado mientras se prepara el torrent, para mostrarlo en pantalla. */
    data class Prep(
        /** 0 = conectando, 1 = leyendo el torrent, 2 = descargando el inicio */
        val stage: Int,
        /** 0–100, o -1 si todavía no se sabe */
        val percent: Int,
        val speed: Long,
        val peers: Int,
        val seeds: Int,
        val doneBytes: Long = 0,
        val needBytes: Long = 0,
        val fileName: String = "",
        val fileSize: Long = 0,
    ) {
        val etaSec: Int get() = if (speed > 0 && needBytes > doneBytes) ((needBytes - doneBytes) / speed).toInt() else -1
    }

    /**
     * [metaTimeoutMs]: cuánto esperar la lista de archivos. [stallMs]: si en ese tiempo no baja nada al preparar,
     * se rinde (para pasar a otro torrent). 0 = sin límite.
     */
    suspend fun open(
        ctx: Context, magnet: String, wantedFile: Int,
        metaTimeoutMs: Int = 90_000, stallMs: Long = 0,
        status: (Prep) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val hash = hashOf(magnet)
        val current = handle
        if (current != null && current.isValid && fileIndex >= 0 && current.infoHash().toHex().equals(hash, true) && (wantedFile < 0 || wantedFile == fileIndex)) {
            return@withContext url()
        }
        stop()
        status(Prep(0, -1, 0, 0, 0))
        val s = ensureSession(ctx)
        val folder = File(dir, hash).apply { mkdirs() }
        saveDir = folder
        currentHash = hash
        s.download(magnet, folder, torrent_flags_t())

        // 1) Metadatos (lista de archivos)
        val sha = Sha1Hash.parseHex(hash)
        var th: TorrentHandle? = null
        var waited = 0
        while (coroutineContext.isActive) {
            th = s.find(sha)
            if (th != null && th.isValid) handle = th
            if (th != null && th.isValid && th.status().hasMetadata()) break
            val st = th?.takeIf { it.isValid }?.status()
            val peers = st?.numPeers() ?: 0
            status(Prep(if (peers > 0) 1 else 0, -1, st?.downloadRate()?.toLong() ?: 0, peers, st?.numSeeds() ?: 0))
            delay(250)
            waited += 250
            if (waited > metaTimeoutMs) throw NoPeersException("No se encontraron peers para este torrent.")
        }
        th ?: throw Exception("No se pudo abrir el torrent")
        val ti = th.torrentFile() ?: throw Exception("El torrent no trae la lista de archivos")
        val fs = ti.files()

        // 2) Archivo de video
        val idx = (0 until fs.numFiles()).let { all ->
            if (wantedFile in all && isVideo(fs.fileName(wantedFile))) wantedFile
            else all.filter { isVideo(fs.fileName(it)) }.maxByOrNull { fs.fileSize(it) }
                ?: all.maxByOrNull { fs.fileSize(it) } ?: 0
        }
        th.prioritizeFiles(Array(fs.numFiles()) { if (it == idx) Priority.DEFAULT else Priority.IGNORE })
        th.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)

        info = ti
        fileSize = fs.fileSize(idx)
        fileOffset = fs.fileOffset(idx)
        filePath = File(fs.filePath(idx, folder.absolutePath))
        fileIndex = idx

        // 3) Solo hace falta el inicio para arrancar. El final (índice del MKV / MP4) se pide justo
        //    detrás con prioridad, y si el player lo necesita antes, lo espera ahí mismo.
        val pieceLen = ti.pieceLength().toLong()
        val first = pieceAt(0)
        val needStart = (first..pieceAt(minOf(PREBUFFER, fileSize - 1))).toList()
        val needEnd = (pieceAt(maxOf(0, fileSize - (1L shl 20)))..pieceAt(fileSize - 1)).toList()
        needStart.forEachIndexed { i, p -> th.setPieceDeadline(p, i * 50) }
        needEnd.forEachIndexed { i, p -> if (p !in needStart) th.setPieceDeadline(p, 400 + i * 50) }
        // Bytes del video que hay que tener (la primera pieza puede empezar antes del archivo)
        val needBytes = minOf(fileSize, (needStart.last() + 1L) * pieceLen - fileOffset)
        val name = filePath?.name ?: ""

        var lastBytes = -1L
        var lastChange = System.currentTimeMillis()
        while (coroutineContext.isActive) {
            if (needStart.all { th.havePiece(it) }) break
            val st = th.status()
            val got = runCatching { th.fileProgress()[idx] }.getOrDefault(st.totalWantedDone())
            if (got != lastBytes) { lastBytes = got; lastChange = System.currentTimeMillis() }
            if (stallMs > 0 && System.currentTimeMillis() - lastChange > stallMs)
                throw NoPeersException("Este torrent no está bajando.")
            val done = minOf(got, needBytes)
            val pct = if (needBytes > 0) (done * 100 / needBytes).toInt().coerceIn(0, 99) else 0
            status(Prep(2, pct, st.downloadPayloadRate().toLong(), st.numPeers(), st.numSeeds(), done, needBytes, name, fileSize))
            delay(200)
        }
        url()
    }

    private fun url(): String {
        val srv = server?.takeIf { it.alive } ?: StreamServer().also { it.start(); server = it }
        val name = filePath?.name ?: "video"
        return "http://127.0.0.1:${srv.port}/$fileIndex/${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}"
    }

    private fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in VIDEO

    private fun pieceAt(pos: Long): Int {
        val ti = info ?: return 0
        return ti.mapFile(fileIndex, pos.coerceIn(0, maxOf(0, fileSize - 1)), 1).piece()
    }

    fun mimeType(): String = when (filePath?.extension?.lowercase()) {
        "mp4", "m4v", "mov" -> "video/mp4"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "ts", "m2ts" -> "video/mp2t"
        "mkv" -> "video/x-matroska"
        else -> "application/octet-stream"
    }

    /**
     * Espera a que esté la pieza de [pos] y devuelve cuántos bytes se pueden leer seguidos desde ahí.
     * Mientras tanto pide con prioridad las piezas siguientes.
     */
    fun waitFor(pos: Long, isOpen: () -> Boolean): Long {
        val th = handle ?: return -1
        val ti = info ?: return -1
        val piece = pieceAt(pos)
        if (piece != readerPiece) {
            // Si el player saltó a otro punto, se olvidan las prioridades viejas.
            if (readerPiece < 0 || piece < readerPiece || piece > readerPiece + 8) runCatching { th.clearPieceDeadlines() }
            readerPiece = piece
            val last = pieceAt(minOf(fileSize - 1, pos + READ_AHEAD))
            var d = 0
            for (p in piece..last) if (!th.havePiece(p)) th.setPieceDeadline(p, (d++) * 150)
        }
        while (!th.havePiece(piece)) {
            if (!isOpen() || handle !== th) return -1
            Thread.sleep(50)
        }
        // Bytes del archivo que caen dentro de esta pieza y las siguientes que ya están
        var p = piece
        while (p + 1 < ti.numPieces() && th.havePiece(p + 1) && p - piece < 64) p++
        val pieceLen = ti.pieceLength().toLong()
        val endAbs = (p + 1L) * pieceLen
        val end = minOf(fileSize, endAbs - fileOffset)
        return end - pos
    }

    fun file(): File? = filePath

    fun statusLine(): String {
        val th = handle ?: return ""
        return runCatching {
            val st = th.status()
            val pct = if (fileSize > 0) (st.totalWantedDone() * 100 / fileSize) else 0
            "${speed(st.downloadPayloadRate().toLong())} · ${st.numPeers()} peers · $pct%"
        }.getOrDefault("")
    }

    fun speed(b: Long): String = when {
        b >= 1_000_000 -> String.format(Locale.US, "%.1f MB/s", b / 1_000_000.0)
        else -> "${b / 1000} KB/s"
    }

    /** Detiene la descarga y borra lo descargado para no llenar el almacenamiento. */
    @Synchronized
    fun stop() {
        val s = session
        val th = handle ?: currentHash?.let { h -> runCatching { s?.find(Sha1Hash.parseHex(h)) }.getOrNull() }
        handle = null
        currentHash = null
        info = null
        fileSize = 0
        fileIndex = -1
        readerPiece = -1
        filePath = null
        val folder = saveDir
        saveDir = null
        if (th != null && s != null) runCatching { s.remove(th, SessionHandle.DELETE_FILES) }.onFailure { Log.w(TAG, it) }
        if (folder != null) Thread { runCatching { Thread.sleep(2000); if (saveDir != folder) folder.deleteRecursively() } }.start()
    }
}

class NoPeersException(msg: String) : Exception(msg)
