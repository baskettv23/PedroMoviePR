package com.pedromoviepr.app.player

/** Un subtítulo externo: inicio y fin en milisegundos. */
data class SubCue(val start: Long, val end: Long, val text: String)

/** Lee SRT y WebVTT. Se renderiza a mano para poder adelantar o atrasar libremente. */
object SubtitleParser {
    private val timeRegex = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})""")
    private val tagRegex = Regex("""<[^>]+>|\{\\[^}]*\}""")

    fun parse(content: String): List<SubCue> {
        val text = content.replace("﻿", "").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = text.split(Regex("\n\\s*\n"))
        val out = ArrayList<SubCue>()
        for (block in blocks) {
            val lines = block.lines().filter { it.isNotBlank() }
            val idx = lines.indexOfFirst { it.contains("-->") }
            if (idx < 0) continue
            val parts = lines[idx].split("-->")
            if (parts.size < 2) continue
            val start = time(parts[0]) ?: continue
            val end = time(parts[1]) ?: continue
            val body = lines.drop(idx + 1).joinToString("\n") { it.replace(tagRegex, "").trim() }.trim()
            if (body.isNotEmpty()) out.add(SubCue(start, end, body))
        }
        return out.sortedBy { it.start }
    }

    private fun time(s: String): Long? {
        val m = timeRegex.find(s.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val msRaw = m.groupValues[4]
        val ms = msRaw.padEnd(3, '0').toLong()
        return ((h * 60 + min) * 60 + sec) * 1000 + ms
    }

    /** Busca el subtítulo activo en una lista ordenada (búsqueda binaria). */
    fun at(cues: List<SubCue>, pos: Long): SubCue? {
        var lo = 0
        var hi = cues.size - 1
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].start <= pos) { candidate = mid; lo = mid + 1 } else hi = mid - 1
        }
        // Revisa unos cuantos hacia atrás por si se solapan
        var i = candidate
        while (i >= 0 && i > candidate - 4) {
            val c = cues[i]
            if (pos in c.start..c.end) return c
            i--
        }
        return null
    }
}
