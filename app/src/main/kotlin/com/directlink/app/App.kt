package com.directlink.app

import android.app.Application
import com.yausername.youtubedl_android.YoutubeDL
import io.sentry.Sentry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class App : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Completes when the bundled Python + yt-dlp are unpacked and ready. */
    lateinit var engineReady: Deferred<Result<Unit>>
        private set

    override fun onCreate() {
        super.onCreate()
        // Sentry starts by itself from the manifest (io.sentry.dsn). Empty DSN = off.
        engineReady = appScope.async {
            runCatching { YoutubeDL.init(this@App) }
                .onFailure { Sentry.captureException(it) }
        }
    }
}
