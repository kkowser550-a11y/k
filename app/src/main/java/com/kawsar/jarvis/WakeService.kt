package com.kawsar.jarvis

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlin.concurrent.thread

// Listens offline for the wake word, only while the screen is on.
class WakeService : Service() {
    companion object {
        @Volatile var running = false
        // true while the old voice call is using the microphone
        @Volatile var paused = false
    }

    private var worker: Thread? = null
    @Volatile private var alive = false

    override fun onBind(intent: Intent?): IBinder? = null

    // Cleared from recent apps: switch Background off completely.
    override fun onTaskRemoved(rootIntent: Intent?) {
        running = false
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("wake", "Wake word", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "wake")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("\"ওকে জার্ভিস\" শোনার জন্য প্রস্তুত")
            .build()
        // Android may refuse a microphone service restarted from the background
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 30)
                startForeground(2, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(2, note)
        }.isSuccess
        if (!started) { running = false; stopSelf(); return }

        running = true
        alive = true
        worker = thread { listen() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    @SuppressLint("MissingPermission")
    private fun listen() {
        val detector = runCatching { WakeWord(this) }.getOrElse { stopSelf(); return }
        var recorder: AudioRecord? = null
        val chunk = ShortArray(1280)
        var filled = 0
        fun release() {
            recorder?.let { runCatching { it.stop() }; it.release() }
            recorder = null
            filled = 0
            detector.reset()
        }
        val power = getSystemService(PowerManager::class.java)
        while (alive) {
            // screen off: free the microphone and do nothing
            if (!power.isInteractive) { release(); Thread.sleep(2000); continue }
            if (paused || LiveService.active) { release(); Thread.sleep(500); continue }
            val mic = recorder ?: runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 16000)
                    .also { it.startRecording() }
            }.getOrNull().also { recorder = it }
            if (mic == null) { Thread.sleep(1000); continue }
            val n = mic.read(chunk, filled, chunk.size - filled)
            if (n <= 0) { release(); Thread.sleep(1000); continue }
            filled += n
            if (filled < chunk.size) continue
            filled = 0
            if (runCatching { detector.score(chunk) }.getOrDefault(0f) > 0.5f) {
                release()
                // never react with the screen off
                if (!power.isInteractive) continue
                wake()
                Thread.sleep(4000)
            }
        }
        release()
        detector.close()
    }

    private fun wake() {
        startActivity(Intent(this, LiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onDestroy() {
        alive = false
        running = false
        worker?.join(1500)
        super.onDestroy()
    }
}
