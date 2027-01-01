package com.kawsar.jarvis

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout

// Side menu that can be swiped open from anywhere on the chat screen.
@SuppressLint("ViewConstructor")
class Drawer(context: Context, content: View, private val panel: View) : FrameLayout(context) {
    private val wide = minOf(Ui.dp(context, 310), (resources.displayMetrics.widthPixels * 0.84f).toInt())
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val shade = View(context).apply {
        setBackgroundColor(0x99000000.toInt())
        visibility = GONE
        setOnClickListener { close() }
    }
    var isOpen = false
        private set
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startProgress = 0f
    private var progress = 0f
    private var dragging = false

    init {
        addView(content, LayoutParams(-1, -1))
        addView(shade, LayoutParams(-1, -1))
        panel.isClickable = true
        panel.translationX = -wide.toFloat()
        addView(panel, LayoutParams(wide, -1))
    }

    fun open() = settle(true)
    fun close() = settle(false)

    private fun move(p: Float) {
        progress = p
        panel.translationX = -wide * (1f - p)
        shade.alpha = p
        shade.visibility = if (p > 0f) VISIBLE else GONE
    }

    private fun settle(open: Boolean) {
        isOpen = open
        if (open) shade.visibility = VISIBLE
        shade.animate().alpha(if (open) 1f else 0f).setDuration(220).start()
        panel.animate().translationX(if (open) 0f else -wide.toFloat()).setDuration(220)
            .withEndAction {
                progress = if (open) 1f else 0f
                if (!open) shade.visibility = GONE
            }.start()
    }

    private fun begins(e: MotionEvent): Boolean {
        val dx = e.x - downX
        if (Math.abs(dx) < slop * 2 || Math.abs(dx) < Math.abs(e.y - downY) * 1.5f) return false
        if (isOpen == (dx > 0)) return false
        panel.animate().cancel()
        shade.animate().cancel()
        startX = e.x
        startProgress = if (isOpen) 1f else 0f
        dragging = true
        return true
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.x; downY = e.y; dragging = false
        }
        return e.actionMasked == MotionEvent.ACTION_MOVE && begins(e)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false }
            MotionEvent.ACTION_MOVE ->
                if (dragging) move((startProgress + (e.x - startX) / wide).coerceIn(0f, 1f))
                else begins(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                settle(if (startProgress == 0f) progress > 0.25f else progress > 0.75f)
            }
        }
        return true
    }
}
