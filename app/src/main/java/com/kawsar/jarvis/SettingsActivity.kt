package com.kawsar.jarvis

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView

class SettingsActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("ui", Context.MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = Ui.BG
    }

    // Rebuilt on every return so the shown states stay correct.
    override fun onResume() {
        super.onResume()
        build()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        build()
    }

    private fun build() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 32))
        }
        fun gap() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@SettingsActivity, 8) }
        fun title(name: String) = page.addView(Ui.text(this, name, 13f, Ui.ACCENT), gap().apply {
            topMargin = Ui.dp(this@SettingsActivity, 24)
        })
        fun row(label: String, action: () -> Unit) =
            page.addView(Ui.item(this, label, Ui.CARD, action), gap())
        fun info(value: String) = page.addView(Ui.text(this, value, 14f, Ui.DIM), gap())

        page.addView(Ui.item(this, "←  সেটিংস") { finish() }.apply { textSize = 20f })

        title("ব্যাকগ্রাউন্ড")
        row("Background: ${if (WakeService.running) "ON" else "OFF"}") {
            Background.toggle(this)
            build()
        }
        info("ON থাকলে স্ক্রিন জ্বালানো অবস্থায় \"ওকে জার্ভিস\" শোনে। স্ক্রিন বন্ধ হলে মাইক বন্ধ থাকে।")

        title("চ্যাট ও ভয়েস")
        val size = Ui.size(this)
        val sizeName = if (size < 16f) "ছোট" else if (size > 16f) "বড়" else "মাঝারি"
        row("লেখার আকার: $sizeName") {
            prefs.edit().putFloat("size", if (size < 16f) 16f else if (size > 16f) 14f else 19f).apply()
            build()
        }
        val lang = prefs.getString("lang", "bn-BD")
        row("ভয়েস কলের ভাষা: ${if (lang == "bn-BD") "বাংলা" else "English"}") {
            prefs.edit().putString("lang", if (lang == "bn-BD") "en-US" else "bn-BD").apply()
            build()
        }
        val speak = prefs.getBoolean("speak", false)
        row("লেখা প্রশ্নের উত্তর পড়ে শোনাবে: ${if (speak) "ON" else "OFF"}") {
            prefs.edit().putBoolean("speak", !speak).apply()
            build()
        }
        val animate = prefs.getBoolean("animate", true)
        row("টাইপিং অ্যানিমেশন: ${if (animate) "ON" else "OFF"}") {
            prefs.edit().putBoolean("animate", !animate).apply()
            build()
        }

        val detailed = prefs.getBoolean("detailed", false)
        row("উত্তরের ধরন: ${if (detailed) "যাচাই করা (ধীর)" else "দ্রুত"}") {
            prefs.edit().putBoolean("detailed", !detailed).apply()
            build()
        }

        title("অনুমতি")
        val app = Uri.parse("package:$packageName")
        row("মাইক, ক্যামেরা, নোটিফিকেশন") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
        }
        row("অন্য অ্যাপের ওপরে দেখানো: ${if (Settings.canDrawOverlays(this)) "দেওয়া আছে" else "দেওয়া নেই"}") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app))
        }

        title("ডেটা")
        row("সব চ্যাট মুছে ফেলুন") {
            AlertDialog.Builder(this).setTitle("সব চ্যাট মুছবেন?")
                .setMessage("এটি আর ফিরিয়ে আনা যাবে না।")
                .setPositiveButton("মুছুন") { _, _ ->
                    val memory = Memory(this)
                    memory.list().forEach { memory.delete(it.id) }
                }
                .setNegativeButton("বাতিল", null).show()
        }

        title("সব ফিচার")
        info("• চ্যাট: বাংলা ও ইংরেজিতে প্রশ্ন, কোড লেখা, কোড কপি ও zip সেভ\n" +
            "• ছবি: ক্যামেরা, গ্যালারি বা স্ক্রিনশট দেখে উত্তর\n" +
            "• Voice call: মুখে বলে প্রশ্ন, মুখে উত্তর\n" +
            "• Live: সরাসরি কথা, স্ক্রিন বা ক্যামেরা দেখানো, অ্যাপ খোলা\n" +
            "• পুরোনো চ্যাট: পাশ থেকে টেনে খুলুন, মুছতে চেপে ধরুন")

        title("অ্যাপের তথ্য")
        val ai = Ai(applicationContext)
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val models = runCatching { assets.open("models.txt").bufferedReader().readText().trim() }.getOrDefault("")
        info("Jarvis $version\nতৈরি: Kawsar Khan\n\nমডেল:\n$models\n\n" +
            "Gemini key: ${ai.geminiKeys.size}টি, Groq key: ${ai.groqKeys.size}টি")

        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(page) })
    }
}
