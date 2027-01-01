package com.kawsar.jarvis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator

// Red pulsing circle shown in the middle of the screen while Jarvis is live.
class WakeOrb(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val base = minOf(width, height) / 2f
        paint.color = 0xFFE53935.toInt()
        for (ring in 0..2) {
            val t = (phase + ring / 3f) % 1f
            paint.alpha = (180 * (1f - t)).toInt()
            canvas.drawCircle(cx, cy, base * (0.4f + 0.6f * t), paint)
        }
        paint.alpha = 255
        canvas.drawCircle(cx, cy, base * 0.4f, paint)
    }
}
