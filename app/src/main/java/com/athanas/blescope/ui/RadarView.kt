package com.athanas.blescope.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Полярная карта: кольца дальности и метки устройств.
 * Угол на устройство по одному приёмнику измерить нельзя, поэтому
 * азимут условный (стабильный для адреса), а расстояние — оценка по RSSI.
 */
class RadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Blip(
        val address: String,
        val label: String,
        val distanceM: Double,
        val trend: Double
    )

    private var blips: List<Blip> = emptyList()
    var showLabels: Boolean = true
    var maxRangeMeters: Double = 30.0

    private val density = resources.displayMetrics.density

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(46, 255, 255, 255)
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1f * density
        color = Color.argb(30, 255, 255, 255)
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        color = Color.argb(140, 0, 200, 210)
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 0, 200, 210)
    }
    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255)
        textSize = 11f * density
    }
    private val ringTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        textSize = 9f * density
    }

    private var sweepAngle = 0f
    private var animating = false

    private val sweepRunnable = object : Runnable {
        override fun run() {
            sweepAngle = (sweepAngle + 4f) % 360f
            invalidate()
            if (animating) postDelayed(this, 40)
        }
    }

    fun submit(newBlips: List<Blip>) {
        blips = newBlips
        invalidate()
    }

    fun startSweep() {
        if (animating) return
        animating = true
        post(sweepRunnable)
    }

    fun stopSweep() {
        animating = false
        removeCallbacks(sweepRunnable)
    }

    override fun onDetachedFromWindow() {
        stopSweep()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - 18f * density
        if (radius <= 0f) return

        val rings = listOf(5.0, 10.0, 20.0, 30.0)
        rings.forEach { meters ->
            val r = (meters / maxRangeMeters).toFloat() * radius
            canvas.drawCircle(cx, cy, r, ringPaint)
            canvas.drawText(
                "${meters.toInt()} м",
                cx + r - 16f * density,
                cy - 4f * density,
                ringTextPaint
            )
        }
        canvas.drawLine(cx - radius, cy, cx + radius, cy, axisPaint)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, axisPaint)

        if (animating) {
            val rad = Math.toRadians(sweepAngle.toDouble())
            canvas.drawLine(
                cx, cy,
                cx + (radius * cos(rad)).toFloat(),
                cy + (radius * sin(rad)).toFloat(),
                sweepPaint
            )
        }

        canvas.drawCircle(cx, cy, 5f * density, centerPaint)
        textPaint.color = Color.argb(220, 255, 255, 255)
        canvas.drawText("вы", cx + 8f * density, cy + 4f * density, textPaint)

        blips.forEach { blip ->
            val distance = blip.distanceM.coerceIn(0.0, maxRangeMeters)
            val r = (distance / maxRangeMeters).toFloat() * radius
            val angle = ((blip.address.hashCode() and 0x7fffffff) % 360).toFloat()
            val rad = Math.toRadians(angle.toDouble())
            val x = cx + (r * cos(rad)).toFloat()
            val y = cy + (r * sin(rad)).toFloat()

            val color = when {
                distance <= 3.0 -> Color.rgb(46, 125, 50)
                distance <= 10.0 -> Color.rgb(239, 108, 0)
                else -> Color.rgb(198, 40, 40)
            }
            blipPaint.color = color
            canvas.drawCircle(x, y, 6f * density, blipPaint)

            if (showLabels) {
                val arrow = when {
                    blip.trend < -0.4 -> " ↓"
                    blip.trend > 0.4 -> " ↑"
                    else -> ""
                }
                val label = "${blip.label.take(14)}$arrow"
                canvas.drawText(label, x + 9f * density, y + 4f * density, textPaint)
            }
        }
    }
}
