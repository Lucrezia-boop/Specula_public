package com.lucrezia.specula

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import java.io.File

class RecordService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "specula"
        private const val NOTIF_ID = 41
        @Volatile
        var isRunning = false
            private set
    }

    private var projection: MediaProjection? = null
    private var engine: RecordingEngine? = null
    private var bubble: Bubble? = null
    private val main = Handler(Looper.getMainLooper())
    private var finishing = false

    /**
     * Rotation while recording: the video canvas is fixed (the system
     * letterboxes the rotated screen into it), but the floating bubble's
     * position can end up outside the new screen bounds, taking the stop
     * button with it. Track display changes and pull the bubble back in.
     */
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                main.post { bubble?.clampToScreen() }
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // Fired when the user revokes capture from the status bar,
            // and also when we stop the projection ourselves in teardown.
            main.post {
                if (finishing) return@post
                if (engine?.isRecording == true) stopAndReview() else teardown()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isRunning || intent == null) {
            if (intent == null) stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        createChannel()
        startForeground(
            NOTIF_ID,
            buildNotification("Specula is armed"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (code != Activity.RESULT_OK || data == null) {
            teardown()
            return START_NOT_STICKY
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = try {
            mpm.getMediaProjection(code, data)
        } catch (e: Exception) {
            null
        }
        if (projection == null) {
            teardown()
            return START_NOT_STICKY
        }
        // Must be registered before creating a virtual display (Android 14+).
        projection!!.registerCallback(projectionCallback, main)

        bubble = Bubble(this, object : Bubble.Listener {
            override fun onRecord() = startRecording()
            override fun onPause() {
                engine?.pause()
                bubble?.setState(Bubble.State.PAUSED)
            }

            override fun onResume() {
                engine?.resume()
                bubble?.setState(Bubble.State.RECORDING)
            }

            override fun onStop() {
                if (engine != null) stopAndReview() else teardown()
            }
        })
        bubble?.show()
        getSystemService(android.hardware.display.DisplayManager::class.java)
            .registerDisplayListener(displayListener, main)
        main.postDelayed(timerTick, 500)
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (engine != null) return
        val p = projection ?: return
        val out = File(SpeculaLibrary.tempDir(this), "specula_${System.currentTimeMillis()}.mp4")
        try {
            engine = RecordingEngine(this, p, out).also { it.start() }
            bubble?.setState(Bubble.State.RECORDING)
            updateNotification("Specula is recording")
        } catch (e: Exception) {
            engine = null
            out.delete()
            Toast.makeText(
                this,
                "Recording could not start: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
            teardown()
        }
    }

    private val timerTick = object : Runnable {
        override fun run() {
            engine?.let { bubble?.updateTime(it.recordedUs()) }
            main.postDelayed(this, 500)
        }
    }

    private fun stopAndReview() {
        if (finishing) return
        finishing = true
        bubble?.setState(Bubble.State.FINISHING)
        val e = engine
        if (e == null) {
            teardown()
            return
        }
        e.stop { file ->
            main.post {
                if (file.exists() && file.length() > 0L) {
                    // The visible overlay window grants the background
                    // activity launch; the review screen opens full screen.
                    val i = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra("temp_path", file.absolutePath)
                    }
                    try {
                        startActivity(i)
                    } catch (ex: Exception) {
                    }
                }
                teardown()
            }
        }
    }

    private fun teardown() {
        finishing = true
        main.removeCallbacks(timerTick)
        try {
            getSystemService(android.hardware.display.DisplayManager::class.java)
                .unregisterDisplayListener(displayListener)
        } catch (e: Exception) {
        }
        bubble?.hide()
        bubble = null
        try { projection?.unregisterCallback(projectionCallback) } catch (e: Exception) { }
        try { projection?.stop() } catch (e: Exception) { }
        projection = null
        engine = null
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Specula", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Specula")
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text))
    }
}
