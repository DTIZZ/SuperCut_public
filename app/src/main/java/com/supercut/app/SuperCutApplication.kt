package com.supercut.app

import android.app.Application
import android.content.IntentSender
import com.supercut.app.export.ConsentGate
import com.supercut.app.export.VideoExportManager
import kotlin.concurrent.thread

class SuperCutApplication : Application() {

    /**
     * App-wide route for the system "allow SuperCut to modify this video?" prompt. It lives
     * here, not in an Activity, so an export keeps working across Activity recreation.
     */
    val writeConsent = ConsentGate<IntentSender>()

    override fun onCreate() {
        super.onCreate()
        // A new process can't have an export running yet, so any temp export is left over.
        val cacheDir = cacheDir
        thread(name = "supercut-temp-cleanup", isDaemon = true) {
            runCatching { VideoExportManager.deleteStaleTempFiles(cacheDir) }
        }
    }
}
