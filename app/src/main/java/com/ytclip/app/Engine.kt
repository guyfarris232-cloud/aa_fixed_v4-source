package com.ytclip.app

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

object Engine {
    private const val PREFS = "engine"
    private const val KEY_LAST_UPDATE = "last_update_ms"

    /** Re-check yt-dlp at most this often when a job starts. */
    const val STALE_AFTER_MS = 6L * 60 * 60 * 1000

    private val lock = Any()

    @Volatile
    private var ready = false

    /** Loads the bundled yt-dlp and ffmpeg. Does not touch the network. */
    fun init(ctx: Context) {
        if (ready) return
        synchronized(lock) {
            if (ready) return
            val app = ctx.applicationContext
            ClipBus.engine.value = "Preparing engine… (first launch takes a moment)"
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
            } catch (e: Exception) {
                ClipBus.engine.value = "Engine failed to start: ${e.message ?: e.toString()}"
                throw e
            }
        }
    }

    /** Init plus an update check. Used at app launch. */
    fun start(ctx: Context) {
        init(ctx)
        val msg = update(ctx)
        ClipBus.engine.value = if (msg.startsWith("Update failed")) msg else "ready"
    }

    /**
     * Updates yt-dlp from the NIGHTLY channel, saves the time of the check on success,
     * and returns a status line for the UI.
     */
    fun update(ctx: Context): String {
        return try {
            init(ctx)
            val status = synchronized(lock) {
                YoutubeDL.getInstance().updateYoutubeDL(
                    ctx.applicationContext,
                    YoutubeDL.UpdateChannel.NIGHTLY
                )
            }
            markChecked(ctx)
            "yt-dlp update: ${status ?: "already up to date"}"
        } catch (e: Exception) {
            "Update failed: ${e.message ?: e.toString()}"
        }
    }

    /** Called before each job: updates only if the last successful check is older than STALE_AFTER_MS. */
    fun updateIfStale(ctx: Context) {
        val last = prefs(ctx).getLong(KEY_LAST_UPDATE, 0L)
        if (System.currentTimeMillis() - last > STALE_AFTER_MS) {
            val msg = update(ctx)
            ClipBus.engine.value = if (msg.startsWith("Update failed")) msg else "ready"
        }
    }

    fun lastUpdateMs(ctx: Context): Long = prefs(ctx).getLong(KEY_LAST_UPDATE, 0L)

    private fun markChecked(ctx: Context) {
        prefs(ctx).edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
