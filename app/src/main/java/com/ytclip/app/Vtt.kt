package com.ytclip.app

object Vtt {
    private val TS = Regex("""^(?:(\d+):)?(\d{1,2}):(\d{2})\.(\d{3})\s*-->""")
    private val TAGS = Regex("<[^>]+>")

    private fun decode(s: String): String {
        return s
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
    }

    fun parse(src: String, from: Double, to: Double?, stamps: Boolean): String {
        val lines = src.lines().map { it.trim() }
        val items = mutableListOf<Pair<Double, String>>()
        var keep = false
        var cur = 0.0
        var prev = ""

        for (i in lines.indices) {
            val line = lines[i]
            val m = TS.find(line)
            if (m != null) {
                val h = m.groupValues[1].toLongOrNull() ?: 0L
                val min = m.groupValues[2].toLong()
                val sec = m.groupValues[3].toLong()
                val ms = m.groupValues[4].toLong()
                cur = h * 3600.0 + min * 60.0 + sec + ms / 1000.0
                keep = cur >= from && (to == null || cur < to)
            } else if (keep) {
                if (line.isEmpty()) continue
                if (line.startsWith("WEBVTT")) continue
                if (line.startsWith("Kind:")) continue
                if (line.startsWith("Language:")) continue
                if (line.startsWith("NOTE")) continue
                val isNumericCueId = line.all { it.isDigit() }
                val nextIsTimestamp = i + 1 < lines.size && TS.containsMatchIn(lines[i + 1])
                if (isNumericCueId && nextIsTimestamp) continue

                val text = decode(TAGS.replace(line, "")).trim()
                if (text.isNotEmpty() && text != prev) {
                    items += cur to text
                    prev = text
                }
            }
        }

        return if (stamps) {
            items.joinToString("\n") { (time, text) -> "[${hms(time.toLong())}] $text" }
        } else {
            items.joinToString(" ") { it.second }
        }
    }
}
