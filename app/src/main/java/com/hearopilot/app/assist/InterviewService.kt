package com.hearopilot.app.assist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.hearopilot.app.data.assist.SystemAudio
import com.hearopilot.app.data.service.WakeLockManager
import com.hearopilot.app.domain.assist.AnswerSections
import com.hearopilot.app.domain.assist.InteractionMode
import com.hearopilot.app.domain.assist.InterviewState
import com.hearopilot.app.ui.MainActivity
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.assist.InterviewActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps Interview mode running with the phone locked. Its notification is visible on the lock
 * screen, shows the latest answer and has the Answer, Done and End buttons, so none of them
 * need an unlock. A headset button does the same as Answer and Done.
 */
@AndroidEntryPoint
class InterviewService : Service() {

    @Inject lateinit var controller: InterviewController
    @Inject lateinit var wakeLockManager: WakeLockManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private var mediaSession: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_ANSWER -> controller.tapAnswer()
            ACTION_DONE -> controller.tapDone()
            ACTION_END -> finishSession()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        createChannel()
        val notification = build(controller.state.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val phoneAudio = if (SystemAudio.hasConsent) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or phoneAudio)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        SystemAudio.activate(this)
        wakeLockManager.acquireWakeLock()
        startMediaSession()
        if (observing) return
        observing = true
        serviceScope.launch { controller.start() }
        observeState()
    }

    @OptIn(FlowPreview::class)
    private fun observeState() {
        val manager = getSystemService(NotificationManager::class.java)
        serviceScope.launch {
            // The system limits how often a notification can change
            controller.state.sample(UPDATE_MILLIS).collect { state ->
                if (controller.isRunning) manager.notify(NOTIFICATION_ID, build(state))
            }
        }
    }

    private fun finishSession() {
        serviceScope.launch {
            val id = controller.end()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            if (id != null) {
                startActivity(
                    Intent(this@InterviewService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(MainActivity.EXTRA_OPEN_ROUTE, "interview_session/$id")
                )
            }
        }
    }

    private fun build(state: InterviewState): Notification {
        val speaking = state.interaction == InteractionMode.ANSWER
        val status = getString(if (speaking) R.string.interview_you_speaking else R.string.interview_listening)
        val latest = state.turns.lastOrNull()
        val short = latest?.let { AnswerSections.split(it.answer).firstOrNull()?.body }.orEmpty()
        val text = latest?.error ?: short.ifEmpty { state.notice.orEmpty() }

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, InterviewActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(latest?.question?.take(TITLE_CHARS) ?: status)
            .setContentText(text.ifEmpty { status })
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.ifEmpty { status }))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        if (speaking) {
            builder.addAction(0, getString(R.string.interview_done_button), action(ACTION_DONE))
        } else {
            builder.addAction(0, getString(R.string.interview_answer_button), action(ACTION_ANSWER))
        }
        builder.addAction(0, getString(R.string.notification_solve_screen), screenAction())
        builder.addAction(0, getString(R.string.interview_end), action(ACTION_END))
        return builder.build()
    }

    private fun action(name: String): PendingIntent = PendingIntent.getService(
        this, name.hashCode(), Intent(this, InterviewService::class.java).setAction(name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun screenAction(): PendingIntent = PendingIntent.getActivity(
        this, 1, ScreenCaptureActivity.intent(this, delayMillis = ScreenCaptureActivity.SHORT_DELAY_MILLIS),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.notification_channel_interview_name), NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.notification_channel_interview_description)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun startMediaSession() {
        if (mediaSession != null) return
        mediaSession = MediaSession(this, "interview").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = IntentCompat.getParcelableExtra(mediaButtonIntent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    if (event?.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggleAnswer()
                    return true
                }
            })
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build()
            )
            isActive = true
        }
    }

    private fun toggleAnswer() {
        if (controller.state.value.interaction == InteractionMode.ANSWER) controller.tapDone() else controller.tapAnswer()
    }

    override fun onDestroy() {
        super.onDestroy()
        wakeLockManager.releaseWakeLock()
        SystemAudio.release()
        mediaSession?.release()
        mediaSession = null
        serviceScope.cancel()
    }

    companion object {
        private const val CHANNEL_ID = "interview_channel"
        private const val NOTIFICATION_ID = 1101
        private const val UPDATE_MILLIS = 400L
        private const val TITLE_CHARS = 80
        const val ACTION_START = "com.hearopilot.app.action.INTERVIEW_START"
        const val ACTION_ANSWER = "com.hearopilot.app.action.INTERVIEW_ANSWER"
        const val ACTION_DONE = "com.hearopilot.app.action.INTERVIEW_DONE"
        const val ACTION_END = "com.hearopilot.app.action.INTERVIEW_END"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, InterviewService::class.java).setAction(ACTION_START))
        }

        fun end(context: Context) {
            context.startService(Intent(context, InterviewService::class.java).setAction(ACTION_END))
        }
    }
}
