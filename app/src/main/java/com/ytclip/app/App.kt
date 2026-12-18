package com.ytclip.app

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Every app launch: load yt-dlp and check for a newer nightly build.
        Thread {
            try {
                Engine.start(this)
            } catch (_: Exception) {
                // Engine state is surfaced through ClipBus.engine.
            }
        }.start()
    }
}
