package com.hearopilot.app.assist

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hearopilot.app.data.assist.MeetCaptions
import com.hearopilot.app.ui.BuildConfig

/**
 * Reads Meet's live captions when the call is on this phone, where Android silences other
 * apps' mics. The user turns this on in Android's accessibility settings. It is limited to the
 * Meet app in res/xml/meet_caption_service.xml.
 *
 * Meet's screen layout is not a public API. This picks the text most likely to be a caption:
 * a view whose id mentions captions, or else the longest read-only text in the lower part of
 * the screen. Debug builds log what they see, to adjust this for a real phone.
 */
class MeetCaptionService : AccessibilityService() {

    private var lastRead = 0L

    override fun onServiceConnected() {
        current = this
        MeetCaptions.setServiceOn(true)
        if (BuildConfig.DEBUG) Log.d(TAG, "Connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnected()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnected()
        super.onDestroy()
    }

    /** When Android rebinds, the old instance can stop after the new one started. Only the newest counts. */
    private fun disconnected() {
        if (current !== this) return
        current = null
        MeetCaptions.setServiceOn(false)
        if (BuildConfig.DEBUG) Log.d(TAG, "Disconnected")
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        if (now - lastRead < READ_EVERY_MILLIS) return
        lastRead = now
        val roots = windows.mapNotNull { it.root }.filter { it.packageName?.toString() in MEET_PACKAGES }
        val caption = roots.firstNotNullOfOrNull { findCaption(it) } ?: return
        MeetCaptions.onCaption(caption)
    }

    private data class Candidate(val text: String, val idMentionsCaption: Boolean)

    private fun findCaption(root: AccessibilityNodeInfo): String? {
        val screen = Rect().also { root.getBoundsInScreen(it) }
        val found = mutableListOf<Candidate>()
        collect(root, screen, found, depth = 0)
        if (BuildConfig.DEBUG && found.isNotEmpty()) {
            Log.d(TAG, "Candidates: " + found.joinToString(" | ") { "${it.idMentionsCaption}:${it.text.take(60)}" })
        }
        val tagged = found.filter { it.idMentionsCaption }
        if (tagged.isNotEmpty()) return tagged.joinToString(" ") { it.text }
        return found.maxByOrNull { it.text.length }?.text
    }

    private fun collect(node: AccessibilityNodeInfo, screen: Rect, out: MutableList<Candidate>, depth: Int) {
        if (depth > MAX_DEPTH) return
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.length >= MIN_CAPTION_CHARS && !node.isEditable && !node.isClickable) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            val id = node.viewIdResourceName.orEmpty()
            val tagged = id.contains("caption", ignoreCase = true)
            if (tagged || bounds.centerY() > screen.top + screen.height() / 3) {
                out += Candidate(text, tagged)
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { collect(it, screen, out, depth + 1) }
        }
    }

    private companion object {
        @Volatile var current: MeetCaptionService? = null
        const val TAG = "MeetCaptionService"
        const val READ_EVERY_MILLIS = 250L
        const val MIN_CAPTION_CHARS = 12
        const val MAX_DEPTH = 40
        val MEET_PACKAGES = setOf("com.google.android.apps.tachyon", "com.google.android.apps.meetings")
    }
}
