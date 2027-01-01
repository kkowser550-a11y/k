package com.kawsar.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

// The single on/off switch for listening in the background.
object Background {
    fun toggle(activity: Activity) {
        val service = Intent(activity, WakeService::class.java)
        if (WakeService.running) {
            activity.stopService(service)
            WakeService.running = false
            return
        }
        if (!Settings.canDrawOverlays(activity)) {
            toast(activity, "অন্য অ্যাপের ওপরে দেখানোর অনুমতি দিন, তারপর আবার চাপুন।")
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${activity.packageName}")))
            return
        }
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        activity.startForegroundService(service)
        WakeService.running = true
        toast(activity, "Background চালু। \"ওকে জার্ভিস\" বললে সাড়া দেবে।")
    }

    private fun toast(activity: Activity, text: String) =
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
