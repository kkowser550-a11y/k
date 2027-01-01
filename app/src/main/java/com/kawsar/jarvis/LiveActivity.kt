package com.kawsar.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

// Full-screen live call, also shown above the lock screen.
class LiveActivity : Activity() {
    private lateinit var status: TextView
    private var askedMic = false
    // true while asking for or sharing the screen, which needs Jarvis to stay alive
    private var sharing = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        status = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            maxLines = 6
        }
        val size = (resources.displayMetrics.density * 220).toInt()
        val bar = LinearLayout(this)
        fun button(name: String, action: () -> Unit) = bar.addView(
            Button(this).apply { text = name; setOnClickListener { action() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        button("Screen") { askScreen() }
        button("Camera") { sharing = false; openCamera() }
        button("End") { stopService(Intent(this, LiveService::class.java)); finish() }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF05060A.toInt())
            setPadding(24, 24, 24, 24)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                addView(WakeOrb(context), LinearLayout.LayoutParams(size, size))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(status)
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        })
    }

    override fun onResume() {
        super.onResume()
        LiveService.listener = { text -> runOnUiThread { status.text = text } }
        LiveService.closed = { finish() }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.text = "মাইকের পারমিশন দিন।"
            if (!askedMic) {
                askedMic = true
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            }
        } else if (!LiveService.active) {
            status.text = "যুক্ত হচ্ছে..."
            startForegroundService(Intent(this, LiveService::class.java))
        }
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        if (request == 2 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) openCamera()
    }

    private fun askScreen() {
        sharing = true
        startActivityForResult(
            getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }

    private fun openCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 2)
            return
        }
        startForegroundService(Intent(this, LiveService::class.java).setAction("camera"))
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 1) return
        if (result != RESULT_OK || data == null) { sharing = false; return }
        startForegroundService(Intent(this, LiveService::class.java)
            .setAction("screen").putExtra("data", data))
        moveTaskToBack(true)
    }

    // Background OFF: leaving this screen ends the call.
    override fun onStop() {
        super.onStop()
        if (!WakeService.running && !sharing && !isChangingConfigurations) {
            stopService(Intent(this, LiveService::class.java))
            finish()
        }
    }

    override fun onDestroy() {
        LiveService.listener = null
        LiveService.closed = null
        super.onDestroy()
    }
}
