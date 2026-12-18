package com.ytclip.app

import java.util.Locale
import kotlin.math.max

fun hms(t: Long): String {
    val total = max(0L, t)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.ROOT, "%d:%02d", m, s)
    }
}

fun tagOf(t: Long): String {
    val total = max(0L, t)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return String.format(Locale.ROOT, "%dh%02dm%02ds", h, m, s)
}

fun extractUrl(text: String): String? {
    val regex = Regex(
        """https?://(?:www\.|m\.|music\.)?(?:youtube\.com|youtu\.be)/\S+""",
        RegexOption.IGNORE_CASE
    )
    return regex.find(text)?.value
}

/** True for YouTube Music links (music.youtube.com). */
fun isMusicLink(url: String): Boolean =
    url.contains("music.youtube.com", ignoreCase = true)

/**
 * Turns watch, youtu.be, shorts, live, embed and music links into a plain
 * https://www.youtube.com/watch?v=ID link, dropping extra params such as &drli=1.
 * Unknown forms are returned unchanged.
 */
fun normalizeYoutube(url: String): String {
    val id = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{11})""")
        .find(url.trim())?.groupValues?.get(1)
    return if (id != null) "https://www.youtube.com/watch?v=$id" else url.trim()
}
