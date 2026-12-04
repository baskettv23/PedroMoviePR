package com.pedromoviepr.app.torrent

import java.io.BufferedOutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/** Servidor HTTP mínimo en 127.0.0.1 que entrega el video del torrent con soporte de Range (para adelantar). */
class StreamServer {
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    @Volatile var alive = true; private set

    fun start() {
        Thread({
            while (alive) {
                val c = try { socket.accept() } catch (e: Exception) { break }
                Thread({ handle(c) }, "torrent-http").apply { isDaemon = true }.start()
            }
            alive = false
        }, "torrent-server").apply { isDaemon = true }.start()
    }

    private fun handle(c: Socket) {
        c.use { s ->
            runCatching {
                s.soTimeout = 60_000
                val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val request = input.readLine() ?: return
                var range: String? = null
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
                }
                val method = request.substringBefore(' ')
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val size = TorrentEngine.fileSize
                if (!TorrentEngine.active || size <= 0) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush(); return
                }

                var start = 0L
                var end = size - 1
                range?.removePrefix("bytes=")?.split(',')?.firstOrNull()?.let { r ->
                    val a = r.substringBefore('-').trim()
                    val b = r.substringAfter('-', "").trim()
                    if (a.isEmpty() && b.isNotEmpty()) start = maxOf(0, size - b.toLong())
                    else {
                        start = a.toLongOrNull() ?: 0L
                        if (b.isNotEmpty()) end = minOf(size - 1, b.toLong())
                    }
                }
                if (start >= size) {
                    out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush(); return
                }
                val length = end - start + 1
                val head = StringBuilder()
                    .append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                    .append("Content-Type: ${TorrentEngine.mimeType()}\r\n")
                    .append("Accept-Ranges: bytes\r\n")
                    .append("Content-Length: $length\r\n")
                    .apply { if (range != null) append("Content-Range: bytes $start-$end/$size\r\n") }
                    .append("Connection: close\r\n\r\n")
                out.write(head.toString().toByteArray())
                if (method == "HEAD") { out.flush(); return }

                val buf = ByteArray(64 * 1024)
                var pos = start
                var raf: RandomAccessFile? = null
                try {
                    while (pos <= end) {
                        val ready = TorrentEngine.waitFor(pos) { !s.isClosed && alive }
                        if (ready <= 0) break
                        if (raf == null) {
                            val f = TorrentEngine.file() ?: break
                            raf = RandomAccessFile(f, "r")
                        }
                        var left = minOf(ready, end - pos + 1)
                        raf.seek(pos)
                        while (left > 0) {
                            val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n <= 0) { Thread.sleep(100); break }
                            out.write(buf, 0, n)
                            pos += n
                            left -= n
                        }
                        out.flush()
                    }
                } finally {
                    raf?.close()
                }
            }.onFailure { if (it !is SocketException) it.printStackTrace() }
        }
    }

    fun close() {
        alive = false
        runCatching { socket.close() }
    }
}
