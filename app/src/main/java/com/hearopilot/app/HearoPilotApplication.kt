package com.hearopilot.app

import android.app.Application
import com.hearopilot.app.data.cloud.ApiEndpoints
import com.hearopilot.app.ui.BuildConfig
import java.io.File
import dagger.hilt.android.HiltAndroidApp

/**
 * Application class for Libellula MVP.
 *
 * Initializes Hilt dependency injection.
 */
@HiltAndroidApp
class HearoPilotApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        applyDebugEndpoints()
    }

    /**
     * Debug builds can point the cloud clients at a local test server, by a file called
     * endpoints.txt in the app's external files folder. Release builds ignore it.
     */
    private fun applyDebugEndpoints() {
        if (!BuildConfig.DEBUG) return
        val file = File(getExternalFilesDir(null), "endpoints.txt")
        if (!file.exists()) return
        file.readLines().forEach { line ->
            val value = line.substringAfter('=').trim()
            when (line.substringBefore('=').trim()) {
                "groq" -> ApiEndpoints.groq = value
                "deepseek" -> ApiEndpoints.deepSeek = value
                "openrouter" -> ApiEndpoints.openRouter = value
            }
        }
    }
}