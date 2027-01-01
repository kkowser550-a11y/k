package com.kawsar.jarvis

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper

// Takes one picture of the screen, 6 seconds after permission is given.
class ScreenShot : Service() {
    companion object { var done: ((Bitmap?) -> Unit)? = null }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("screen", "Screen", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "screen")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Jarvis is looking at the screen").build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val handler = Handler(Looper.getMainLooper())
        val projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(Activity.RESULT_OK, data)
        if (projection == null) { stopSelf(); return START_NOT_STICKY }
        projection.registerCallback(object : MediaProjection.Callback() {}, handler)

        val size = resources.displayMetrics
        val reader = ImageReader.newInstance(size.widthPixels, size.heightPixels, PixelFormat.RGBA_8888, 3)
        var latest: Image? = null
        reader.setOnImageAvailableListener({
            it.acquireLatestImage()?.let { image -> latest?.close(); latest = image }
        }, handler)
        val display = projection.createVirtualDisplay("jarvis", size.widthPixels, size.heightPixels,
            size.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)

        handler.postDelayed({
            val bitmap = latest?.let { image ->
                val plane = image.planes[0]
                val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, image.height,
                    Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                image.close()
                Bitmap.createBitmap(full, 0, 0, size.widthPixels.coerceAtMost(full.width), full.height)
            }
            display?.release()
            reader.close()
            projection.stop()
            done?.invoke(bitmap)
            stopSelf()
        }, 6000)
        return START_NOT_STICKY
    }
}
