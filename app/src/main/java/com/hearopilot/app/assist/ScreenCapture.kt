package com.hearopilot.app.assist

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.hearopilot.app.ui.MainActivity
import com.hearopilot.app.ui.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Asks Android for permission to capture the screen, then hands over to [ScreenCaptureService].
 * Android asks every time; an app cannot skip this dialog.
 */
class ScreenCaptureActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CAPTURE && resultCode == RESULT_OK && data != null) {
            val delayMillis = intent.getLongExtra(EXTRA_DELAY, SHORT_DELAY_MILLIS)
            if (delayMillis > SHORT_DELAY_MILLIS) {
                Toast.makeText(this, R.string.snap_screen_note, Toast.LENGTH_LONG).show()
            }
            startForegroundService(
                Intent(this, ScreenCaptureService::class.java)
                    .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    .putExtra(ScreenCaptureService.EXTRA_DATA, data)
                    .putExtra(EXTRA_DELAY, delayMillis)
            )
        }
        finish()
    }

    companion object {
        private const val REQUEST_CAPTURE = 1
        const val EXTRA_DELAY = "delay_millis"
        const val SHORT_DELAY_MILLIS = 700L
        const val SWITCH_DELAY_MILLIS = 4_000L

        fun intent(context: Context, delayMillis: Long): Intent =
            Intent(context, ScreenCaptureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_DELAY, delayMillis)
    }
}

/**
 * Grabs one frame of the screen, as the desktop's screenshot does, then stops. During an
 * interview the image goes to the running session; otherwise it opens as a new chat.
 */
@AndroidEntryPoint
class ScreenCaptureService : Service() {

    @Inject lateinit var controller: InterviewController
    @Inject lateinit var chats: ChatRunner

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val delayMillis = intent?.getLongExtra(ScreenCaptureActivity.EXTRA_DELAY, 0L) ?: 0L
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        val active = manager.getMediaProjection(resultCode, data)
        projection = active
        active.registerCallback(object : MediaProjection.Callback() {}, Handler(Looper.getMainLooper()))
        scope.launch {
            // Lets the permission dialog close so it is not in the picture
            delay(delayMillis)
            capture(active)
        }
        return START_NOT_STICKY
    }

    private fun capture(active: MediaProjection) {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        display = active.createVirtualDisplay(
            "screen-capture", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, null
        )
        imageReader.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            source.setOnImageAvailableListener(null, null)
            val bitmap = runCatching { image.toBitmap(width, height) }
            image.close()
            bitmap.onSuccess { deliver(it) }.onFailure {
                Log.e(TAG, "Screen capture failed", it)
                finish()
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun Image.toBitmap(width: Int, height: Int): Bitmap {
        val plane = planes[0]
        val padded = plane.rowStride / plane.pixelStride
        val full = Bitmap.createBitmap(padded, height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(plane.buffer)
        return if (padded == width) full else Bitmap.createBitmap(full, 0, 0, width, height).also { full.recycle() }
    }

    private fun deliver(bitmap: Bitmap) {
        scope.launch {
            val stored = ImagePrep.fromScreen(this@ScreenCaptureService, bitmap)
            bitmap.recycle()
            if (controller.isRunning) {
                controller.askImage(stored, instruction = "", fromCamera = false)
            } else {
                val threadId = chats.startImageChat(stored, instruction = "", fromCamera = false)
                startActivity(
                    Intent(this@ScreenCaptureService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(MainActivity.EXTRA_OPEN_ROUTE, "chat/$threadId")
                )
            }
            finish()
        }
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startInForeground() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.capture_channel_name), NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(R.string.capture_notification_title))
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        display?.release()
        reader?.close()
        projection?.stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "ScreenCapture"
        private const val CHANNEL_ID = "screen_capture_channel"
        private const val NOTIFICATION_ID = 1102
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
    }
}
