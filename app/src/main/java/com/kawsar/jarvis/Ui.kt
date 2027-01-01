package com.kawsar.jarvis

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// Shared colours, shapes and message rendering.
object Ui {
    val BG = 0xFF0B0F14.toInt()
    val PANEL = 0xFF121821.toInt()
    val CARD = 0xFF1B2330.toInt()
    val TEXT = 0xFFE8EDF4.toInt()
    val DIM = 0xFF8B97A8.toInt()
    val ACCENT = 0xFF3B82F6.toInt()
    private val code = Regex("```([^\\n]*)\\n([\\s\\S]*?)```")

    fun dp(c: Context, v: Int) = (c.resources.displayMetrics.density * v).toInt()

    fun size(c: Context) = c.getSharedPreferences("ui", Context.MODE_PRIVATE).getFloat("size", 16f)

    fun round(c: Context, color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(c, radius).toFloat()
    }

    fun press(c: Context, color: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(0x33FFFFFF), round(c, color, radius), round(c, -1, radius))

    fun text(c: Context, value: CharSequence, sp: Float = size(c), color: Int = TEXT) =
        TextView(c).apply {
            text = value
            textSize = sp
            setTextColor(color)
        }

    // A tappable row or pill.
    fun item(c: Context, label: String, fill: Int = 0, action: () -> Unit) =
        text(c, label, 15f).apply {
            setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
            background = press(c, fill, 14)
            isClickable = true
            setOnClickListener { action() }
        }

    fun appear(v: View) {
        v.alpha = 0f
        v.translationY = dp(v.context, 16).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(250).start()
    }

    fun copy(c: Context, value: String) {
        c.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Jarvis", value))
        Toast.makeText(c, "কপি হয়েছে", Toast.LENGTH_SHORT).show()
    }

    // Headings, bullets, **bold** and `inline code`.
    private fun styled(source: String): CharSequence {
        val out = SpannableStringBuilder()
        val mark = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")
        source.lines().forEachIndexed { i, raw ->
            if (i > 0) out.append("\n")
            val heading = raw.startsWith("#")
            var line = if (heading) raw.trimStart('#', ' ') else raw
            if (line.startsWith("- ") || line.startsWith("* ")) line = "•  " + line.drop(2)
            val start = out.length
            var from = 0
            for (m in mark.findAll(line)) {
                out.append(line.substring(from, m.range.first))
                val bold = m.groups[1] != null
                val at = out.length
                out.append(if (bold) m.groupValues[1] else m.groupValues[2])
                out.setSpan(if (bold) StyleSpan(Typeface.BOLD) else TypefaceSpan("monospace"),
                    at, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                from = m.range.last + 1
            }
            out.append(line.substring(from))
            if (heading) {
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(RelativeSizeSpan(1.18f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return out
    }

    // Code blocks of an answer with unique file names, from the "FILE:" line before each.
    fun files(message: String): List<Pair<String, String>> {
        val used = mutableSetOf<String>()
        val types = mapOf("kotlin" to "kt", "python" to "py", "javascript" to "js", "html" to "html",
            "css" to "css", "java" to "java", "json" to "json", "xml" to "xml", "lua" to "lua", "bash" to "sh")
        return code.findAll(message).mapIndexed { i, match ->
            val before = message.substring(0, match.range.first).trimEnd().substringAfterLast("\n")
            var name = if ("FILE:" in before) before.substringAfter("FILE:").trim(' ', '`', '*') else ""
            name = name.replace('\\', '/').split("/")
                .filter { it.isNotBlank() && it != "." && it != ".." }.joinToString("/")
            val ext = types[match.groupValues[1].trim().lowercase()] ?: "txt"
            if (name.isEmpty() || name in used) name = "code${i + 1}.$ext"
            used.add(name)
            name to match.groupValues[2]
        }.toList()
    }

    // Fills a message box with text and code cards.
    fun render(box: LinearLayout, message: String, save: (String, String) -> Unit) {
        val c = box.context
        box.removeAllViews()
        fun plain(part: String) {
            if (part.isBlank()) return
            box.addView(text(c, styled(part.trim())).apply {
                setTextIsSelectable(true)
                setLineSpacing(0f, 1.2f)
            })
        }
        var from = 0
        val named = files(message)
        var index = 0
        for (m in code.findAll(message)) {
            val file = named[index++]
            plain(message.substring(from, m.range.first))
            val source = m.groupValues[2].trimEnd()
            val card = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                background = round(c, 0xFF05080C.toInt(), 12)
                setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 12))
            }
            card.addView(item(c, "${m.groupValues[1].ifBlank { "code" }}   •   ⧉ কপি") { copy(c, source) }
                .apply { setTextColor(DIM); setPadding(0, dp(c, 6), 0, dp(c, 8)) })
            card.addView(item(c, "⤓ ফাইল সেভ: ${file.first}") { save(file.first, file.second) }
                .apply { setTextColor(ACCENT); setPadding(0, 0, 0, dp(c, 10)) })
            card.addView(text(c, source, size(c) - 3).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(c, 8); bottomMargin = dp(c, 8)
            })
            from = m.range.last + 1
        }
        plain(message.substring(from))
    }
}

// Three pulsing dots while an answer is on the way.
class TypingDots(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM }
    private var phase = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 900
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val r = Ui.dp(context, 4).toFloat()
        for (i in 0..2) {
            val t = (phase - i * 0.18f + 1f) % 1f
            paint.alpha = (80 + 175 * maxOf(0f, 1f - Math.abs(t - 0.3f) * 3f)).toInt()
            canvas.drawCircle(r * 2 + i * r * 4, height / 2f, r, paint)
        }
    }
}
