package com.ytclip.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ClipService : Service() {

    companion object {
        const val ACTION_CANCEL = "com.ytclip.app.CANCEL"
        private const val CH = "clip"
        private const val NID = 7
        private const val DONE_NID = 8
        private val TIME_RE = Regex("""time=(\d+):(\d+):(\d+)""")
        private val PI_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    }

    private data class Saved(val uri: Uri, val name: String, val mime: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var cancelled = false

    @Volatile
    private var lastPct = -2

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Clip jobs", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            doCancel()
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }

        val clip = ClipBus.pending
        if (clip == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ClipBus.pending = null

        startForeground(NID, buildNotif("Starting…", -1), 1)
        val wl = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ytclip:job"
        )
        wl.acquire(2 * 60 * 60 * 1000L)
        wakeLock = wl

        worker = scope.launch {
            try {
                runJob(clip)
            } finally {
                try {
                    if (wakeLock?.isHeld == true) wakeLock?.release()
                } catch (_: Exception) {
                }
                worker = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel(CancellationException("Service destroyed"))
        super.onDestroy()
    }

    private fun doCancel() {
        cancelled = true
        val id = ClipBus.processId
        if (id != null) {
            try {
                YoutubeDL.getInstance().destroyProcessById(id)
            } catch (_: Exception) {
            }
        }
    }

    private fun runJob(c: ClipJob) {
        cancelled = false
        lastPct = -2
        ClipBus.state.value = UiState(running = true, progress = 0f, status = "Preparing…")

        val work = File(cacheDir, "job")
        work.deleteRecursively()
        work.mkdirs()

        try {
            Engine.init(this)
            Engine.updateIfStale(this)

            // Manual cookies.txt wins; otherwise use the in-app sign-in, refreshed right now.
            val cookieFile: File? = when {
                c.cookies.isNotBlank() -> {
                    val f = YtSession.cookieFile(this)
                    f.writeText(c.cookies.trim() + "\n")
                    f
                }
                YtSession.isSignedIn(this) -> {
                    setStatus("Refreshing YouTube sign-in…")
                    YtSession.refresh(this)
                }
                else -> null
            }

            setStatus("Contacting YouTube…")

            val pid = "clip-${System.currentTimeMillis()}"
            ClipBus.processId = pid
            val req = buildRequest(c, work, cookieFile)
            val total = if (c.mode == Mode.TRANSCRIPT || c.endSec == null) {
                null
            } else {
                (c.endSec - c.startSec).toDouble()
            }

            YoutubeDL.getInstance().execute(req, pid) { p, eta, line ->
                onProgress(p, eta, line, total)
            }
            ClipBus.processId = null

            setStatus("Saving to Downloads…")
            val endTag = c.endSec?.let { tagOf(it) } ?: "end"
            val tag = "${tagOf(c.startSec)}-$endTag"
            val saved = if (c.mode == Mode.TRANSCRIPT) {
                saveTranscript(c, work, tag)
            } else {
                saveMedia(c, work, tag)
            }

            ClipBus.state.value = ClipBus.state.value.copy(
                running = false,
                progress = 1f,
                status = "Saved ✔",
                error = null,
                resultUri = saved.uri.toString(),
                resultName = saved.name,
                resultMime = saved.mime,
            )
            notifyDone("Saved: ${saved.name}")
        } catch (e: Exception) {
            ClipBus.processId = null
            if (cancelled) {
                ClipBus.state.value = ClipBus.state.value.copy(
                    running = false,
                    progress = 0f,
                    status = "Cancelled",
                    error = null,
                )
            } else {
                ClipBus.state.value = ClipBus.state.value.copy(
                    running = false,
                    progress = 0f,
                    status = "Failed",
                    error = friendly(e),
                )
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun buildRequest(c: ClipJob, work: File, cookieFile: File?): YoutubeDLRequest {
        val r = YoutubeDLRequest(c.url)
        r.addOption("--no-playlist")
        r.addOption("--no-mtime")
        r.addOption("-o", File(work, "%(title).80s.%(ext)s").absolutePath)

        // Let yt-dlp choose player clients itself. Forcing android_vr breaks: that client's
        // version is rejected by YouTube, so it returns no formats.
        val extra = c.extraArgs.trim()

        if (cookieFile != null) {
            r.addOption("--cookies", cookieFile.absolutePath)
        }

        // Without this, yt-dlp cannot fetch the YouTube challenge solver and some formats go missing.
        // Verified in Termux: yt-dlp prints "Solving JS challenges" once this flag is set.
        r.addOption("--remote-components", "ejs:github")

        val wantsSection = c.mode != Mode.TRANSCRIPT && (c.startSec > 0 || c.endSec != null)
        if (wantsSection) {
            val end = c.endSec?.toString() ?: "inf"
            r.addOption("--download-sections", "*${c.startSec}-$end")
        }

        when (c.mode) {
            Mode.TRANSCRIPT -> {
                val lang = c.subLang.trim().ifEmpty { "en" }
                r.addOption("--skip-download")
                r.addOption("--write-subs")
                r.addOption("--write-auto-subs")
                r.addOption("--sub-langs", "$lang.*,$lang")
                r.addOption("--sub-format", "vtt")
            }

            Mode.VIDEO -> {
                val h = c.videoHeight
                val fmt = if (h == 0) {
                    "bv*+ba/b"
                } else {
                    "bv*[height<=$h]+ba/b[height<=$h]/b"
                }
                r.addOption("-f", fmt)
                r.addOption("-S", "vcodec:h264,res,acodec:m4a")
                r.addOption("--merge-output-format", "mp4")
                if (c.exactCut && wantsSection) {
                    r.addOption("--force-keyframes-at-cuts")
                }
            }

            Mode.AUDIO -> {
                r.addOption("-f", "ba[ext=m4a]/ba/b")
                r.addOption("-x")
                r.addOption("--audio-format", c.audioFormat)
                if (c.audioFormat == "mp3") {
                    r.addOption("--audio-quality", c.audioQuality)
                }
                if (c.exactCut && wantsSection) {
                    r.addOption("--force-keyframes-at-cuts")
                }
            }
        }

        // Extra args: "--flag value" pairs stay together; bare "--flag" stays alone.
        if (extra.isNotEmpty()) {
            val tokens = extra.split(Regex("\\s+")).filter { it.isNotEmpty() }
            var i = 0
            while (i < tokens.size) {
                val t = tokens[i]
                if (t.startsWith("-") && i + 1 < tokens.size && !tokens[i + 1].startsWith("-")) {
                    r.addOption(t, tokens[i + 1])
                    i += 2
                } else {
                    r.addOption(t)
                    i += 1
                }
            }
        }

        return r
    }

    private fun onProgress(p: Float, eta: Long, line: String, total: Double?) {
        var pr = if (p >= 0f) p / 100f else -1f
        if (pr < 0f && total != null && total > 0.0) {
            val m = TIME_RE.findAll(line).lastOrNull()
            if (m != null) {
                val sec = m.groupValues[1].toLong() * 3600 + m.groupValues[2].toLong() * 60 + m.groupValues[3].toLong()
                pr = (sec / total).toFloat().coerceIn(0f, 0.99f)
            }
        }

        val clean = line.trim()
        val current = ClipBus.state.value
        val status = if (pr < 0f) {
            current.status
        } else {
            val base = "Working… ${(pr * 100).toInt()}%"
            if (p >= 0f && eta > 0) "$base  ·  ${eta}s left" else base
        }
        val nextLog = if (clean.isNotEmpty()) (current.log + clean.take(200)).takeLast(30) else current.log

        ClipBus.state.value = current.copy(
            progress = if (pr >= 0f) pr else current.progress,
            status = status,
            log = nextLog,
        )

        if (pr >= 0f) {
            val pct = (pr * 100).toInt()
            if (pct != lastPct) {
                lastPct = pct
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NID, buildNotif("Working… $pct%", pct))
            }
        }
    }

    private fun setStatus(text: String) {
        ClipBus.state.value = ClipBus.state.value.copy(status = text)
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NID, buildNotif(text, -1))
    }

    private fun saveMedia(c: ClipJob, work: File, tag: String): Saved {
        val f = work.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("yt-dlp finished but produced no file.")

        val ext = f.extension.lowercase(Locale.ROOT)
        val mime = when (ext) {
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
        val name = "${safe(f.nameWithoutExtension)}_$tag.$ext"
        val uri = copyToDownloads(f, name, mime)
        return Saved(uri, name, mime)
    }

    private fun saveTranscript(c: ClipJob, work: File, tag: String): Saved {
        val lang = c.subLang.trim().ifEmpty { "en" }
        val vtts = work.listFiles()?.filter { it.name.endsWith(".vtt") }.orEmpty()
        if (vtts.isEmpty()) {
            throw IllegalStateException("No captions found for this video in language \"$lang\". Try another language code, or the video has no captions.")
        }
        val pick = vtts.firstOrNull { it.name.endsWith(".$lang.vtt") }
            ?: vtts.minByOrNull { it.name.length }!!

        val text = Vtt.parse(
            src = pick.readText(),
            from = c.startSec.toDouble(),
            to = c.endSec?.toDouble(),
            stamps = c.timestamps,
        )
        if (text.isBlank()) {
            throw IllegalStateException("The captions contain no text between these times.")
        }

        val stem = pick.name.removeSuffix(".vtt").substringBeforeLast('.')
        val out = File(work, "transcript_out.txt")
        out.writeText(text + "\n")
        val name = "${safe(stem)}_$tag.txt"
        val uri = copyToDownloads(out, name, "text/plain")
        return Saved(uri, name, "text/plain")
    }

    private fun safe(name: String): String {
        val cleaned = name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(80)
        return cleaned.ifEmpty { CH }
    }

    @Throws(IOException::class)
    private fun copyToDownloads(file: File, displayName: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/YTClip")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create a file in Downloads.")

        try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open output stream.")
            out.use { o ->
                FileInputStream(file).use { input -> input.copyTo(o) }
            }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }

        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    private fun friendly(e: Exception): String {
        val raw = e.message ?: e.toString()
        val errLine = raw.lineSequence().lastOrNull { it.contains("ERROR", ignoreCase = true) }
            ?: raw.lineSequence().lastOrNull { it.isNotBlank() }
            ?: raw
        val msg = errLine.trim().take(400)
        val low = raw.lowercase(Locale.ROOT)
        return when {
            low.contains("sign in to confirm") || low.contains("not a bot") ->
                "$msg\n\nYouTube wants a signed-in session. Sign in to YouTube (above) and try again, or paste a cookies.txt in Advanced."

            low.contains("failed to extract any player response") ->
                "$msg\n\nyt-dlp is out of date for YouTube. Open Advanced → Update yt-dlp, restart the app, then try again. Signing in to YouTube (above) also helps."

            low.contains("no supported javascript runtime") ||
                low.contains("javascript runtime could be found") ->
                "$msg\n\nThis build has no JavaScript runtime, so YouTube formats may be missing. Send the log to the developer, or try a different link."

            low.contains("requested format is not available") ||
                low.contains("http error 403") ->
                "$msg\n\nTry Advanced → Update yt-dlp, then try again. If it repeats, sign in to YouTube (above)."

            else -> msg
        }
    }

    private fun buildNotif(text: String, pct: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, openIntent, PI_FLAGS)

        val cancelIntent = Intent(this, ClipService::class.java).setAction(ACTION_CANCEL)
        val cancel = PendingIntent.getService(this, 1, cancelIntent, PI_FLAGS)

        val b = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("YT Clip")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat),
                    "Cancel",
                    cancel
                ).build()
            )

        if (pct in 0..100) {
            b.setProgress(100, pct, false)
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    private fun notifyDone(text: String) {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PI_FLAGS)
        val n = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("YT Clip")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(DONE_NID, n)
    }
}
