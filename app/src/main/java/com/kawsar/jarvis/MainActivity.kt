package com.kawsar.jarvis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var ai: Ai
    private lateinit var feed: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var drawer: Drawer
    private lateinit var menu: LinearLayout
    private lateinit var callButton: TextView
    private val prefs by lazy { getSharedPreferences("ui", Context.MODE_PRIVATE) }
    private var lastAnswer = ""
    private var photo: Uri? = null
    private var calling = false
    private var busy = false
    private var callLang = "bn-BD"
    private var shownSize = 0f
    private var pending = ""
    // what is waiting for the user to pick a place to save it
    private var exportName = ""
    private var exportText = ""
    private lateinit var sendButton: TextView
    // where the last question starts in the feed, and its retry/edit buttons
    private var lastStart = 0
    private val lastTools = mutableListOf<View>()
    private var editing = false
    private var attached: Pair<String, String>? = null
    private var lastImage: String? = null
    private val fileMark = "\n\n[ফাইল: "
    private val toEnglish = Regex("language\\s*change\\s*english|ল্যাঙ্গুয়েজ\\s*চেঞ্জ\\s*ইংলিশ|ভাষা\\s*(পরিবর্তন|চেঞ্জ)\\s*ইংলিশ", RegexOption.IGNORE_CASE)
    private val toBangla = Regex("language\\s*change\\s*bangla|ল্যাঙ্গুয়েজ\\s*চেঞ্জ\\s*বাংলা|ভাষা\\s*(পরিবর্তন|চেঞ্জ)\\s*বাংলা", RegexOption.IGNORE_CASE)
    private var recognizer: SpeechRecognizer? = null
    private lateinit var voice: TextToSpeech
    private val code = Regex("```[^\\n]*\\n([\\s\\S]*?)```")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        ai = Ai(applicationContext)
        photo = state?.getString("photo")?.let { Uri.parse(it) }
        voice = TextToSpeech(this) { voice.language = Locale("bn", "BD") }
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = runOnUiThread { listen() }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = runOnUiThread { listen() }
        })

        val pad = Ui.dp(this, 12)
        fun icon(label: String, fill: Int = 0, action: () -> Unit) =
            Ui.item(this, label, fill, action).apply { textSize = 18f; gravity = Gravity.CENTER }

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
            addView(icon("☰") { openMenu() })
            addView(Ui.text(context, "Jarvis", 19f).apply { setPadding(pad, 0, 0, 0) },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon("◉ Live") { openLive() }.apply { textSize = 15f })
            addView(icon("✎") { newChat() })
        }

        feed = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll = ScrollView(this).apply { addView(feed) }

        input = EditText(this).apply {
            hint = "Jarvis-কে লিখুন..."
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.DIM)
            textSize = 16f
            maxLines = 5
            background = null
        }
        callButton = icon("🎤") { toggleCall() }
        val composer = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM
            background = Ui.round(context, Ui.CARD, 26)
            setPadding(pad / 2, pad / 3, pad / 2, pad / 3)
            addView(icon("＋") { attach() })
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            addView(callButton)
            sendButton = icon("↑", Ui.ACCENT) { if (busy) stopAnswer() else sendText() }
            addView(sendButton)
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            addView(bar)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(composer, LinearLayout.LayoutParams(-1, -2).apply { setMargins(pad, 0, pad, pad) })
        }

        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val panel = ScrollView(this).apply {
            setBackgroundColor(Ui.PANEL)
            addView(menu)
        }
        drawer = Drawer(this, page, panel)
        setContentView(drawer)
        showChat()
        showSplash(drawer)
        askPermissions()
    }

    private fun openMenu() {
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(input.windowToken, 0)
        buildMenu()
        drawer.open()
    }

    private fun buildMenu() {
        menu.removeAllViews()
        fun entry(label: String, fill: Int = 0, action: () -> Unit) =
            Ui.item(this, label, fill) { drawer.close(); action() }.also { menu.addView(it) }
        menu.addView(Ui.text(this, "Jarvis", 22f).apply { setPadding(Ui.dp(context, 14), 8, 0, 16) })
        entry("✎   নতুন চ্যাট", Ui.CARD) { newChat() }
        entry("◉   Live") { openLive() }
        entry("🎤   Voice call") { toggleCall() }
        entry("📷   ক্যামেরা") { openCamera() }
        entry("🖼   গ্যালারি") { pickImage() }
        entry("▣   স্ক্রিন দেখান") { shareScreen() }
        entry("⧉   শেষ কোড কপি") { copy() }
        entry("⤓   কোড zip সেভ") { askZip(lastAnswer) }
        entry("◐   Background: ${if (WakeService.running) "ON" else "OFF"}") { Background.toggle(this) }
        entry("⚙   সেটিংস") { startActivity(Intent(this, SettingsActivity::class.java)) }

        menu.addView(Ui.text(this, "পুরোনো চ্যাট  (মুছতে চেপে ধরুন)", 12f, Ui.DIM)
            .apply { setPadding(Ui.dp(context, 14), Ui.dp(context, 20), 0, Ui.dp(context, 6)) })
        for (chat in ai.chats()) {
            val row = entry(chat.title.ifBlank { "চ্যাট" }) { openChat(chat.id) }
            row.maxLines = 1
            row.ellipsize = android.text.TextUtils.TruncateAt.END
            row.setOnLongClickListener {
                if (!busy) AlertDialog.Builder(this).setTitle("এই চ্যাট মুছবেন?").setMessage(chat.title)
                    .setPositiveButton("মুছুন") { _, _ -> ai.delete(chat.id); showChat(); buildMenu() }
                    .setNegativeButton("বাতিল", null).show()
                true
            }
        }
    }

    private fun openChat(id: String) {
        if (busy) return toast("উত্তর আসা শেষ হোক।")
        editing = false
        lastImage = null
        ai.switchChat(id)
        showChat()
    }

    // Redraws the current chat, or a welcome screen when it is empty.
    private fun showChat() {
        shownSize = Ui.size(this)
        feed.removeAllViews()
        lastTools.clear()
        lastStart = 0
        lastAnswer = ""
        val entries = ai.entries()
        if (entries.isEmpty()) {
            welcome()
            return
        }
        entries.forEachIndexed { i, entry ->
            val you = entry.substringBefore("\nJarvis: ").removePrefix("User: ").trim()
            val reply = entry.substringAfter("\nJarvis: ", "").trim()
            if (i == entries.lastIndex) lastStart = feed.childCount
            if (you.isNotEmpty()) userBubble(visible(you))
            if (reply.isNotEmpty()) {
                val box = replyBox()
                Ui.render(box, reply, ::saveFile)
                tools(box, you, reply, i == entries.lastIndex)
                lastAnswer = reply
            }
        }
        bottom()
    }

    private fun welcome() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "welcome"
            setPadding(0, Ui.dp(context, 60), 0, 0)
        }
        box.addView(Ui.text(this, "আজ কীভাবে সাহায্য করতে পারি?", 24f).apply { gravity = Gravity.CENTER })
        for (idea in listOf("একটা Telegram bot-এর কোড লিখে দাও", "আজকের কাজের একটা পরিকল্পনা করো",
            "সহজ ভাষায় API কী বোঝাও")) {
            box.addView(Ui.item(this, idea, Ui.CARD) { input.setText(idea); sendText() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@MainActivity, 12) })
        }
        feed.addView(box)
        Ui.appear(box)
    }

    private fun userBubble(text: String): View {
        feed.findViewWithTag<View>("welcome")?.let { feed.removeView(it) }
        val bubble = Ui.text(this, text).apply {
            background = Ui.round(context, Ui.ACCENT, 20)
            setPadding(Ui.dp(context, 14), Ui.dp(context, 10), Ui.dp(context, 14), Ui.dp(context, 10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()
            setTextIsSelectable(true)
        }
        feed.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.END
            topMargin = Ui.dp(this@MainActivity, 14)
        })
        return bubble
    }

    private fun replyBox(): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        feed.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@MainActivity, 14) })
        return box
    }

    private fun bottom() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // App messages (not part of the saved chat).
    private fun show(text: String) {
        feed.findViewWithTag<View>("welcome")?.let { feed.removeView(it) }
        val box = replyBox()
        Ui.render(box, text, ::saveFile)
        Ui.appear(box)
        bottom()
    }

    // Reveals the answer gradually, then formats it.
    private fun reveal(box: LinearLayout, text: String, done: () -> Unit) {
        if (!prefs.getBoolean("animate", true) || text.length > 20000) { Ui.render(box, text, ::saveFile); done(); bottom(); return }
        val view = Ui.text(this, "")
        box.addView(view)
        val step = maxOf(3, text.length / 90)
        var shown = 0
        val tick = object : Runnable {
            override fun run() {
                if (box.parent == null) return
                shown = minOf(text.length, shown + step)
                if (shown < text.length) {
                    view.text = text.substring(0, shown)
                    box.postDelayed(this, 16)
                } else { Ui.render(box, text, ::saveFile); done() }
                bottom()
            }
        }
        box.post(tick)
    }

    // The question without the contents of an attached file.
    private fun visible(question: String) =
        if (!question.contains(fileMark)) question
        else question.substringBefore(fileMark) + "\n📎 " +
            question.substringAfter(fileMark).substringBefore("]")

    // Copy, like, dislike; retry and edit only under the newest answer.
    private fun tools(box: LinearLayout, question: String, reply: String, newest: Boolean) {
        val row = LinearLayout(this)
        fun tool(label: String, action: (TextView) -> Unit): TextView {
            val view = Ui.text(this, label, 15f, Ui.DIM)
            view.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8))
            view.background = Ui.press(this, 0, 10)
            view.setOnClickListener { action(view) }
            row.addView(view)
            return view
        }
        tool("⧉") { Ui.copy(this, reply) }
        if (Ui.files(reply).isNotEmpty()) tool("⤓ zip") { askZip(reply) }
        val key = "vote" + reply.hashCode()
        var up: TextView? = null
        var down: TextView? = null
        fun paint() {
            val vote = prefs.getInt(key, 0)
            up?.alpha = if (vote == 1) 1f else 0.4f
            down?.alpha = if (vote == -1) 1f else 0.4f
        }
        fun vote(value: Int) {
            prefs.edit().putInt(key, if (prefs.getInt(key, 0) == value) 0 else value).apply()
            paint()
        }
        up = tool("👍") { vote(1) }
        down = tool("👎") { vote(-1) }
        paint()
        if (newest && question.isNotEmpty()) {
            lastTools.add(tool("↻ আবার") { ask(question, true, lastImage) })
            lastTools.add(tool("✎ এডিট") {
                if (!busy) {
                    editing = true
                    restore(question)
                    input.setSelection(input.length())
                    input.hint = "প্রশ্ন বদলে পাঠান"
                    input.requestFocus()
                }
            })
        }
        box.addView(row)
    }

    private fun ask(question: String, replace: Boolean, image: String?) {
        if (busy) return toast("আগের উত্তর আসছে...")
        busy = true
        pending = question
        lastImage = image
        sendButton.text = "■"
        lastTools.forEach { it.visibility = View.GONE }
        lastTools.clear()
        if (replace && lastStart < feed.childCount) feed.removeViews(lastStart, feed.childCount - lastStart)
        feed.findViewWithTag<View>("welcome")?.let { feed.removeView(it) }
        lastStart = feed.childCount
        Ui.appear(userBubble(visible(question)))
        val box = replyBox()
        box.addView(TypingDots(this), LinearLayout.LayoutParams(Ui.dp(this, 60), Ui.dp(this, 28)))
        bottom()
        val mine = ai.ticket
        val detailed = prefs.getBoolean("detailed", false)
        thread {
            val reply = runCatching {
                if (image != null) ai.look(question, image, mine, replace)
                else if (question.length > 60000 && question.contains(fileMark))
                    ai.askFiles(question, mine, replace) { part, total ->
                        runOnUiThread { toast("অংশ $part/$total দেখা হচ্ছে...") }
                    }
                else ai.ask(question, mine, replace, detailed)
            }.getOrElse { it.message ?: "Error" }
            runOnUiThread {
                if (mine != ai.ticket) return@runOnUiThread
                busy = false
                sendButton.text = "↑"
                lastAnswer = reply
                val saved = ai.entries().lastOrNull()?.endsWith("\nJarvis: $reply") == true
                box.removeAllViews()
                reveal(box, reply) {
                    if (saved) tools(box, question, reply, true)
                    else box.addView(Ui.item(this, "↻ আবার চেষ্টা করুন", Ui.CARD) {
                        feed.removeViews(lastStart, feed.childCount - lastStart)
                        ask(question, replace, image)
                    })
                }
                if (calling || prefs.getBoolean("speak", false))
                    voice.speak(reply.replace(code, " ").take(3900),
                        TextToSpeech.QUEUE_FLUSH, null, "answer")
            }
        }
    }

    // Drops the answer on its way and puts the question back in the box.
    private fun stopAnswer() {
        ai.cancel()
        busy = false
        sendButton.text = "↑"
        if (calling) endCall()
        showChat()
        restore(pending)
    }

    // Puts a question back in the box, with its file attached again.
    private fun restore(question: String) {
        input.setText(question.substringBefore(fileMark))
        if (question.contains(fileMark)) {
            val rest = question.substringAfter(fileMark)
            if (rest.contains("]\n")) attached = rest.substringBefore("]") to rest.substringAfter("]\n")
        }
    }

    private fun sendText() {
        var question = input.text.toString().trim()
        val file = attached
        if (busy || question.isEmpty() && file == null) return
        if (file != null) {
            question = question.ifEmpty { "এই ফাইলে কী সমস্যা আছে দেখো এবং ঠিক করে দাও।" } + fileMark + file.first + "]\n" + file.second
        }
        val replace = editing
        editing = false
        attached = null
        input.setText("")
        input.hint = "Jarvis-কে লিখুন..."
        ask(question, replace, null)
    }

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 6)
    }

    // Reads at most limit characters; null if it is not a text file.
    private fun readText(stream: java.io.InputStream, limit: Int): Pair<String, Boolean>? {
        val reader = stream.bufferedReader()
        val buffer = CharArray(limit + 1)
        var total = 0
        while (total < buffer.size) {
            val n = reader.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        val text = String(buffer, 0, minOf(total, limit)).replace('\u0001', ' ')
        return if (text.contains('\u0000')) null else text to (total > limit)
    }

    // Whole files only: one that is too big is named, never sent half.
    private fun readZip(uri: Uri): String {
        val out = StringBuilder()
        var left = 600000
        var binary = 0
        val big = mutableListOf<String>()
        java.util.zip.ZipInputStream(contentResolver.openInputStream(uri)!!).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val part = readText(NoClose(zip), 150000)
                if (part == null) { binary++; continue }
                if (part.second || part.first.length > left) { big.add(entry.name); continue }
                left -= part.first.length
                out.append("=== ").append(entry.name).append(" ===\n").append(part.first).append("\n\n")
            }
        }
        if (big.isNotEmpty()) show("বেশি বড় হওয়ায় এই ফাইলগুলো নেওয়া যায়নি:\n" + big.joinToString("\n"))
        if (binary > 0) toast("$binary টি ছবি বা বাইনারি ফাইল বাদ গেছে")
        return out.toString()
    }

    // Stops a reader from closing the whole zip after one entry.
    private class NoClose(stream: java.io.InputStream) : java.io.FilterInputStream(stream) {
        override fun close() {}
    }

    private fun readFile(uri: Uri) {
        val name = contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (it.moveToFirst() && column >= 0) it.getString(column) else null
        } ?: "file"
        val content = if (name.endsWith(".zip", true)) readZip(uri)
        else {
            val part = contentResolver.openInputStream(uri)!!.use { readText(it, 150000) }
                ?: return toast("শুধু টেক্সট, কোড বা zip ফাইল পড়া যায়।")
            if (part.second) return toast("ফাইলটি অনেক বড় (সর্বোচ্চ ১,৫০,০০০ অক্ষর)।")
            part.first
        }
        if (content.isBlank()) return toast("পড়ার মতো কিছু পাওয়া যায়নি।")
        attached = name.replace("]", ")") to content
        input.hint = "📎 $name — প্রশ্ন লিখে পাঠান"
    }

    private fun newChat() {
        if (busy) return toast("উত্তর আসা শেষ হোক।")
        voice.stop()
        ai.newChat()
        editing = false
        attached = null
        input.setText("")
        input.hint = "Jarvis-কে লিখুন..."
        showChat()
    }

    private fun attach() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("📷  ক্যামেরা", "🖼  গ্যালারি", "▣  স্ক্রিন দেখান", "📎  ফাইল")) { _, i ->
                when (i) { 0 -> openCamera(); 1 -> pickImage(); 2 -> shareScreen(); else -> pickFile() }
            }.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawer.isOpen) drawer.close() else super.onBackPressed()
    }

    private fun openLive() {
        if (calling) endCall()
        startActivity(Intent(this, LiveActivity::class.java))
    }

    // Asks for everything once: runtime permissions, then overlay.
    private fun askPermissions() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (android.os.Build.VERSION.SDK_INT >= 33) wanted.add("android.permission.POST_NOTIFICATIONS")
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 9)
        else askSpecial()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        if (request == 9) askSpecial()
    }

    private fun askSpecial() {
        if (!Settings.canDrawOverlays(this)) {
            show("\"অন্য অ্যাপের ওপরে দেখানো\" অনুমতি দিন, তারপর অ্যাপে ফিরে আসুন।")
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"))) }
        }
    }

    // Shows what was said in Live calls in the same chat.
    override fun onResume() {
        super.onResume()
        if (!busy) {
            val before = ai.entries().size
            val live = ai.reload()
            // also redraw after chats were cleared or the text size changed in Settings
            if (live || Ui.size(this) != shownSize || ai.chats().isEmpty() && before > 0) {
                if (ai.chats().isEmpty() && before > 0) ai.newChat()
                lastImage = null
                showChat()
            }
        }
        if (drawer.isOpen) buildMenu()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("photo", photo?.toString())
    }

    private fun showSplash(container: FrameLayout) {
        val splash = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setBackgroundColor(0xFF05060A.toInt())
            scaleX = 0.85f; scaleY = 0.85f
        }
        container.addView(splash, FrameLayout.LayoutParams(-1, -1))
        splash.animate().scaleX(1.05f).scaleY(1.05f).setDuration(250).withEndAction {
            splash.animate().alpha(0f).setDuration(150).withEndAction { container.removeView(splash) }.start()
        }.start()
    }

    private fun toggleCall() {
        if (calling) return endCall()
        callLang = prefs.getString("lang", "bn-BD") ?: "bn-BD"
        voice.language = Locale.forLanguageTag(callLang)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return show("এই ফোনে ভয়েস চেনার সার্ভিস নেই।")
        calling = true
        WakeService.paused = true
        callButton.text = "■"
        listen()
    }

    private fun endCall() {
        calling = false
        WakeService.paused = false
        callButton.text = "🎤"
        recognizer?.destroy()
        recognizer = null
        voice.stop()
    }

    private fun switchCallLanguage(lang: String, locale: Locale, message: String) {
        callLang = lang
        voice.language = locale
        show("Jarvis: $message")
        voice.speak(message, TextToSpeech.QUEUE_FLUSH, null, "answer")
    }

    private fun listen() {
        if (!calling || busy) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val said = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    when {
                        said == null -> listen()
                        toEnglish.containsMatchIn(said) -> switchCallLanguage("en-US", Locale.US, "Switched to English. I will speak English now.")
                        toBangla.containsMatchIn(said) -> switchCallLanguage("bn-BD", Locale("bn", "BD"), "এখন থেকে বাংলায় কথা বলব।")
                        else -> ask(said, false, null)
                    }
                }
                override fun onError(error: Int) {
                    if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) listen()
                    else { show("Voice error $error"); endCall() }
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(level: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(results: Bundle?) {}
                override fun onEvent(type: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, callLang))
        }
    }

    private fun pickImage() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 5)
    }

    private fun openCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        photo = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply { put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg") })
        runCatching {
            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, photo), 2)
        }.onFailure { show("ক্যামেরা খোলা গেল না।") }
    }

    private fun shareScreen() {
        show("অনুমতি দেওয়ার ৬ সেকেন্ডের মধ্যে যে স্ক্রিন দেখাতে চান সেটা খুলুন, পরে এখানে ফিরে আসুন।")
        startActivityForResult(
            getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 3)
    }

    private fun look(bitmap: Bitmap) {
        val question = input.text.toString().trim().ifEmpty { "ছবিতে কী আছে বলো, সমস্যা থাকলে সমাধান দাও।" }
        input.setText("")
        val scale = (1280f / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
        val small = Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        val bytes = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 85, bytes)
        ask(question, false, Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
    }

    private fun copy() {
        val blocks = code.findAll(lastAnswer).joinToString("\n\n") { it.groupValues[1] }
        val text = blocks.ifEmpty { lastAnswer }
        if (text.isEmpty()) return toast("কপি করার কিছু নেই।")
        Ui.copy(this, text)
    }

    private fun create(name: String, type: String, request: Int) {
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(type)
                .putExtra(Intent.EXTRA_TITLE, name), request)
        }.onFailure { toast("ফাইল সেভ করার অ্যাপ পাওয়া যায়নি।") }
    }

    private fun saveFile(name: String, content: String) {
        exportName = name.substringAfterLast('/')
        exportText = content
        create(exportName, "application/octet-stream", 7)
    }

    private fun askZip(reply: String) {
        if (Ui.files(reply).isEmpty()) return toast("এই উত্তরে কোনো কোড নেই।")
        exportText = reply
        create("jarvis-code.zip", "application/zip", 4)
    }

    private fun writeZip(target: Uri) {
        ZipOutputStream(contentResolver.openOutputStream(target)!!).use { zip ->
            for ((name, content) in Ui.files(exportText)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        toast("জিপ ফাইল সেভ হয়েছে।")
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == 2) {
            val uri = photo ?: return
            if (result == RESULT_OK) runCatching {
                look(ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 1280))
                })
            }.onFailure { show("ছবি পড়া গেল না।") }
            else contentResolver.delete(uri, null, null)
        }
        if (result != RESULT_OK || data == null) return
        if (request == 7) data.data?.let { uri ->
            runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(exportText.toByteArray()) } }
                .onSuccess { toast("$exportName সেভ হয়েছে।") }
                .onFailure { toast("ফাইল সেভ হলো না।") }
        }
        if (request == 6) data.data?.let { uri ->
            runCatching { readFile(uri) }.onFailure { toast("ফাইল পড়া গেল না।") }
        }
        if (request == 5) data.data?.let { uri ->
            runCatching {
                look(ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 1280))
                })
            }.onFailure { show("ছবি পড়া গেল না।") }
        }
        if (request == 3) {
            ScreenShot.done = { bitmap ->
                if (bitmap == null) show("স্ক্রিন ধরা যায়নি।") else look(bitmap)
            }
            startForegroundService(Intent(this, ScreenShot::class.java).putExtra("data", data))
        }
        if (request == 4) data.data?.let { uri ->
            runCatching { writeZip(uri) }.onFailure { show("জিপ হলো না: ${it.message}") }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!WakeService.running && calling) endCall()
    }

    override fun onDestroy() {
        endCall()
        voice.shutdown()
        ScreenShot.done = null
        super.onDestroy()
    }
}
