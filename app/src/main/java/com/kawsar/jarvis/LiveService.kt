package com.kawsar.jarvis

import android.annotation.SuppressLint
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.hardware.camera2.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import okhttp3.*
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// Gemini Live session: microphone + screen or camera in, voice out.
class LiveService : Service() {
    companion object {
        @Volatile var active = false
        @Volatile var listener: ((String) -> Unit)? = null
        @Volatile var closed: (() -> Unit)? = null
        private var keyIndex = 0
    }

    private val main = Handler(Looper.getMainLooper())
    // ends the session as soon as the screen turns off
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = stopSelf()
    }
    private val videoThread = HandlerThread("video")
    private lateinit var video: Handler
    private val player = Executors.newSingleThreadExecutor()
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var alive = false
    private var failures = 0

    private var record: AudioRecord? = null
    private var echo: AcousticEchoCanceler? = null
    private var track: AudioTrack? = null

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var camera: CameraDevice? = null
    @Volatile private var frame: String? = null
    private var lastFrame = 0L
    private val screenLock = Any()
    private var screen: Bitmap? = null
    private var screenWidth = 0
    private var screenChanged = false
    // raised when Jarvis is interrupted, so queued speech is dropped
    @Volatile private var speech = 0
    @Volatile private var lastTalk = 0L
    private var connectedAt = 0L

    private val heard = StringBuilder()
    private val said = StringBuilder()

    private fun lines(file: String) = assets.open(file).bufferedReader().readLines()
        .map { it.trim().removePrefix("..").removeSuffix("..").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("YOUR_") }

    private val keys by lazy { lines("gemini_keys.txt") }
    private val model by lazy {
        lines("models.txt").firstOrNull { it.startsWith("live=") }?.substringAfter("=") ?: "gemini-4-live"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Cleared from recent apps: end the call.
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        videoThread.start()
        video = Handler(videoThread.looper)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("live", "Jarvis Live", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "stop") { stopSelf(); return START_NOT_STICKY }
        foreground(intent.action)
        if (!alive) {
            alive = true
            active = true
            lastTalk = System.currentTimeMillis()
            if (keys.isEmpty()) {
                tell("gemini_keys.txt ফাইলে কোনো key নেই।")
                main.postDelayed({ stopSelf() }, 5000)
            }
            else {
                connect()
                // give the wake word service time to free the microphone
                main.postDelayed({ startAudio() }, 700)
                main.post(sendFrames)
            }
        }
        when (intent.action) {
            "screen" -> intent.getParcelableExtra<Intent>("data")?.let { startScreen(it) }
            "camera" -> startCamera()
        }
        return START_NOT_STICKY
    }

    private fun foreground(action: String?) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, LiveActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, LiveService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "live")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis Live চলছে")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "বন্ধ করো", stop).build())
            .build()
        var type = 0
        if (Build.VERSION.SDK_INT >= 30) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (action == "camera") type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (action == "screen" || projection != null)
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (type != 0) startForeground(3, note, type) else startForeground(3, note)
    }

    private fun tell(text: String) { listener?.invoke(text) }

    private fun connect() {
        if (!alive) return
        ready = false
        val key = keys[keyIndex % keys.size]
        val request = Request.Builder()
            .url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage." +
                "v1beta.GenerativeService.BidiGenerateContent?key=$key")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) { ws.send(setup().toString()) }
            override fun onMessage(ws: WebSocket, text: String) = handle(ws, text)
            override fun onMessage(ws: WebSocket, bytes: ByteString) = handle(ws, bytes.utf8())
            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
                lost(ws, "$code $reason")
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) =
                lost(ws, response?.code?.toString() ?: t.message.orEmpty())
        })
    }

    // Reconnects; if the key never got a working session, moves to the next key.
    private fun lost(ws: WebSocket, why: String) {
        main.post {
            if (!alive || ws !== socket) return@post
            socket = null
            // a session that dies quickly counts against the key
            if (!ready || System.currentTimeMillis() - connectedAt < 15000) { keyIndex++; failures++ }
            else failures = 0
            ready = false
            if (failures >= keys.size) {
                android.widget.Toast.makeText(this, "Jarvis Live সংযোগ হলো না: $why",
                    android.widget.Toast.LENGTH_LONG).show()
                stopSelf()
            } else {
                tell("আবার যুক্ত হচ্ছে...")
                main.postDelayed({ connect() }, 1000)
            }
        }
    }

    private fun setup(): JSONObject {
        val rules = "You are Jarvis, the general personal assistant of Kawsar Khan. " +
            "Speak Bangla by default; use English only if he speaks fully in English. " +
            "Keep spoken answers short and clear. When you receive images of his screen or camera, " +
            "look carefully and tell him exactly where to tap or what is wrong, using the words and " +
            "positions you see. If you cannot see it clearly, say so. " +
            "When he asks to open an app, call open_app with the app's English name. " +
            "You can open apps but cannot tap or type inside them. " +
            "Never read out passwords, API keys or other secrets."
        val past = runCatching { Memory(this).last().joinToString("\n").takeLast(4000) }.getOrDefault("")
        val system = if (past.isEmpty()) rules else "$rules\n\nEarlier chat:\n$past"
        val openApp = JSONObject()
            .put("name", "open_app")
            .put("description", "Open an installed app on the phone")
            .put("behavior", "NON_BLOCKING")
            .put("parameters", JSONObject().put("type", "OBJECT")
                .put("properties", JSONObject().put("name", JSONObject().put("type", "STRING")))
                .put("required", JSONArray().put("name")))
        return JSONObject().put("setup", JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("tools", JSONArray().put(JSONObject()
                .put("functionDeclarations", JSONArray().put(openApp))))
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject()))
    }

    private fun handle(ws: WebSocket, text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (json.has("setupComplete")) {
            ready = true
            connectedAt = System.currentTimeMillis()
            tell("বলুন, শুনছি।")
        }
        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            val replies = JSONArray()
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val result = openApp(call.optJSONObject("args")?.optString("name").orEmpty())
                replies.put(JSONObject().put("id", call.optString("id"))
                    .put("name", call.optString("name"))
                    .put("response", JSONObject().put("result", result)))
            }
            ws.send(JSONObject().put("toolResponse",
                JSONObject().put("functionResponses", replies)).toString())
        }
        val content = json.optJSONObject("serverContent") ?: return
        if (content.optBoolean("interrupted")) {
            speech++
            runCatching { player.execute { runCatching { track?.pause(); track?.flush(); track?.play() } } }
        }
        content.optJSONObject("inputTranscription")?.let {
            lastTalk = System.currentTimeMillis()
            synchronized(heard) { heard.append(it.optString("text")) }
        }
        content.optJSONObject("outputTranscription")?.let {
            lastTalk = System.currentTimeMillis()
            synchronized(heard) {
                said.append(it.optString("text"))
                tell(said.toString().takeLast(300))
            }
        }
        content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val data = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data") ?: continue
                val pcm = Base64.decode(data, Base64.DEFAULT)
                val turn = speech
                lastTalk = System.currentTimeMillis()
                runCatching { player.execute {
                    if (turn == speech) runCatching { track?.write(pcm, 0, pcm.size) }
                } }
            }
        }
        if (content.optBoolean("turnComplete")) saveTurn()
    }

    // Live talk goes into the same chat history as typed messages.
    private fun saveTurn() = synchronized(heard) {
        if (heard.isEmpty() && said.isEmpty()) return@synchronized
        val you = heard.toString().trim()
        runCatching { Memory(this).save("User: $you\nJarvis: ${said.toString().trim()}", you.ifEmpty { "Live" }) }
        heard.clear()
        said.clear()
    }

    private fun openApp(name: String): String {
        val wanted = name.lowercase().replace(" ", "")
        if (wanted.isEmpty()) return "No app name"
        val apps = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(packageManager).toString().lowercase().replace(" ", "") to it.activityInfo.packageName }
        val found = apps.firstOrNull { it.first == wanted }
            ?: apps.firstOrNull { it.first.startsWith(wanted) }
            ?: apps.firstOrNull { it.first.contains(wanted) }
            ?: return "App not found: $name"
        if (!android.provider.Settings.canDrawOverlays(this))
            return "Cannot open apps until the display-over-other-apps permission is allowed"
        val intent = packageManager.getLaunchIntentForPackage(found.second) ?: return "Cannot open $name"
        return runCatching {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
            if (locked) "The phone is locked. Ask him to unlock it to see the app." else "Opened $name"
        }.getOrDefault("Cannot open $name")
    }

    @SuppressLint("MissingPermission")
    private fun startAudio() {
        if (!alive) return
        runCatching {
            val audio = getSystemService(AudioManager::class.java)
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = true
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(24000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(48000)
                .build().also { it.play() }
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 16000)
            if (AcousticEchoCanceler.isAvailable())
                echo = AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true }
            mic.startRecording()
            record = mic
            thread {
                val buffer = ByteArray(3200)
                while (alive) {
                    val n = runCatching { mic.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                    if (n <= 0) break
                    if (ready) send("audio", Base64.encodeToString(buffer, 0, n, Base64.NO_WRAP),
                        "audio/pcm;rate=16000")
                }
            }
        }.onFailure { tell("মাইক চালু হলো না: ${it.message}") }
    }

    private fun send(kind: String, data: String, mime: String) {
        socket?.send(JSONObject().put("realtimeInput", JSONObject()
            .put(kind, JSONObject().put("data", data).put("mimeType", mime))).toString())
    }

    // One picture per second while screen or camera is on.
    private val sendFrames = object : Runnable {
        override fun run() {
            if (!alive) return
            video.post {
                encodeScreen()
                val picture = frame
                if (ready && picture != null) send("video", picture, "image/jpeg")
            }
            // close a quiet session (for example a false wake) after 2 minutes
            val sharing = projection != null || camera != null
            if (!sharing && System.currentTimeMillis() - lastTalk > 120000) stopSelf()
            else main.postDelayed(this, 1000)
        }
    }

    private fun encodeScreen() = synchronized(screenLock) {
        val full = screen
        if (full != null && screenChanged) {
            screenChanged = false
            runCatching {
                val out = ByteArrayOutputStream()
                Bitmap.createBitmap(full, 0, 0, screenWidth, full.height)
                    .compress(Bitmap.CompressFormat.JPEG, 75, out)
                frame = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
        }
    }

    private fun stopVideo() {
        display?.release(); display = null
        projection?.let { projection = null; it.stop() }
        camera?.close(); camera = null
        reader?.setOnImageAvailableListener(null, null)
        reader?.close(); reader = null
        synchronized(screenLock) { screen = null; screenChanged = false; frame = null }
    }

    private fun startScreen(data: Intent) {
        stopVideo()
        runCatching {
            val p = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, data) ?: error("no projection")
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { if (projection === p) stopVideo() }
            }, main)
            projection = p
            val size = resources.displayMetrics
            val scale = (1280f / maxOf(size.widthPixels, size.heightPixels)).coerceAtMost(1f)
            val w = (size.widthPixels * scale).toInt()
            val h = (size.heightPixels * scale).toInt()
            val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader = r
            r.setOnImageAvailableListener({
                runCatching {
                    it.acquireLatestImage()?.use { image ->
                        // keep every frame so the last one after a change is never lost
                        synchronized(screenLock) {
                            val plane = image.planes[0]
                            val wide = plane.rowStride / plane.pixelStride
                            val full = screen?.takeIf { b -> b.width == wide && b.height == h }
                                ?: Bitmap.createBitmap(wide, h, Bitmap.Config.ARGB_8888)
                            plane.buffer.rewind()
                            full.copyPixelsFromBuffer(plane.buffer)
                            screen = full
                            screenWidth = w
                            screenChanged = true
                        }
                    }
                }
            }, video)
            display = p.createVirtualDisplay("jarvis-live", w, h, size.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, video)
        }.onFailure { tell("স্ক্রিন শেয়ার হলো না: ${it.message}") }
    }

    @SuppressLint("MissingPermission")
    private fun startCamera() {
        stopVideo()
        runCatching {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.first()
            val info = manager.getCameraCharacteristics(id)
            val size = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
                .getOutputSizes(ImageFormat.JPEG)
                .filter { it.width <= 1280 }.maxByOrNull { it.width * it.height }!!
            val r = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
            reader = r
            r.setOnImageAvailableListener({
                runCatching {
                    it.acquireLatestImage()?.use { image ->
                        val now = System.currentTimeMillis()
                        if (now - lastFrame < 800) return@use
                        lastFrame = now
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining()).also { b -> buffer.get(b) }
                        frame = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    }
                }
            }, video)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (!alive || reader !== r) { device.close(); return }
                    camera = device
                    runCatching {
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(r.surface)
                            set(CaptureRequest.JPEG_ORIENTATION,
                                info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
                        }.build()
                        @Suppress("DEPRECATION")
                        device.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                runCatching { session.setRepeatingRequest(request, null, video) }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = tell("ক্যামেরা চালু হলো না।")
                        }, video)
                    }.onFailure { tell("ক্যামেরা চালু হলো না।") }
                }
                override fun onDisconnected(device: CameraDevice) = device.close()
                override fun onError(device: CameraDevice, error: Int) { device.close(); tell("ক্যামেরা error $error") }
            }, video)
        }.onFailure { tell("ক্যামেরা চালু হলো না: ${it.message}") }
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        alive = false
        ready = false
        speech++
        main.removeCallbacksAndMessages(null)
        saveTurn()
        socket?.close(1000, null)
        record?.let { runCatching { it.stop() }; it.release() }
        echo?.release()
        stopVideo()
        player.execute { runCatching { track?.release() } }
        player.shutdown()
        videoThread.quitSafely()
        getSystemService(AudioManager::class.java).mode = AudioManager.MODE_NORMAL
        active = false
        closed?.invoke()
        super.onDestroy()
    }
}
