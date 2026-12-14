package com.athanas.blescope.ui

import com.athanas.blescope.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import com.athanas.blescope.ble.Knowledge

/**
 * Полярная карта: кольца дальности и метки устройств.
 * Угол на устройство по одному приёмнику измерить нельзя, поэтому
 * азимут условный (стабильный для адреса), а расстояние — оценка по RSSI.
 * Масштаб меняется щипком, двойной тап сбрасывает на 30 м.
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
        val trend: Double,
        val kind: Knowledge.DeviceKind = Knowledge.DeviceKind.OTHER
    )

    private var blips: List<Blip> = emptyList()
    var showLabels: Boolean = true
    var maxRangeMeters: Double = 30.0
        private set
    var onRangeChanged: ((Double) -> Unit)? = null
    var onBlipTap: ((String) -> Unit)? = null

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
        color = Color.argb(120, 255, 255, 255)
        textSize = 9f * density
    }
    private val bgPaint = Paint().apply { color = Color.rgb(13, 18, 20) }

    private var sweepAngle = 0f
    private var animating = false
    private val hitPoints = ArrayList<Pair<String, PointF>>()

    private val sweepRunnable = object : Runnable {
        override fun run() {
            sweepAngle = (sweepAngle + 4f) % 360f
            invalidate()
            if (animating) postDelayed(this, 40)
        }
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (maxRangeMeters / detector.scaleFactor).coerceIn(5.0, 100.0)
                if (next != maxRangeMeters) {
                    maxRangeMeters = next
                    onRangeChanged?.invoke(next)
                    invalidate()
                }
                return true
            }
        }
    )

    private val tapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                maxRangeMeters = 30.0
                onRangeChanged?.invoke(30.0)
                invalidate()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                var best: String? = null
                var bestDistance = 30f * density
                hitPoints.forEach { (address, point) ->
                    val distance = hypot(e.x - point.x, e.y - point.y)
                    if (distance < bestDistance) {
                        bestDistance = distance
                        best = address
                    }
                }
                best?.let { onBlipTap?.invoke(it) }
                return best != null
            }

            override fun onDown(e: MotionEvent): Boolean = true
        }
    )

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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        tapDetector.onTouchEvent(event)
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        stopSweep()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hitPoints.clear()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - 18f * density
        if (radius <= 0f) return

        val stepMeters = when {
            maxRangeMeters <= 10.0 -> 2.0
            maxRangeMeters <= 30.0 -> 5.0
            maxRangeMeters <= 60.0 -> 10.0
            else -> 20.0
        }
        var ring = stepMeters
        while (ring <= maxRangeMeters + 0.01) {
            val r = (ring / maxRangeMeters).toFloat() * radius
            canvas.drawCircle(cx, cy, r, ringPaint)
            canvas.drawText(
                context.getString(R.string.ui_ring_distance, ring.toInt()),
                cx + r - 18f * density,
                cy - 4f * density,
                ringTextPaint
            )
            ring += stepMeters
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
        canvas.drawText(context.getString(R.string.ui_you), cx + 8f * density, cy + 4f * density, textPaint)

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
            hitPoints += blip.address to PointF(x, y)

            if (showLabels) {
                val arrow = when {
                    blip.trend < -0.4 -> " ↓"
                    blip.trend > 0.4 -> " ↑"
                    else -> ""
                }
                val symbol = when (blip.kind) {
                    Knowledge.DeviceKind.HEADPHONES -> "\uD83C\uDFA7"
                    Knowledge.DeviceKind.SPEAKER -> "\uD83D\uDD0A"
                    Knowledge.DeviceKind.WATCH -> "\u231A"
                    Knowledge.DeviceKind.TRACKER -> "\uD83D\uDCCD"
                    Knowledge.DeviceKind.HID -> "\u2328"
                    Knowledge.DeviceKind.COMPUTER -> "\uD83D\uDCBB"
                    Knowledge.DeviceKind.PHONE -> "\uD83D\uDCF1"
                    else -> "\u2022"
                }
                canvas.drawText(
                    "$symbol ${blip.label.take(13)}$arrow",
                    x + 9f * density,
                    y + 4f * density,
                    textPaint
                )
            }
        }

        canvas.drawText(
            context.getString(R.string.ui_map_range, maxRangeMeters.toInt()),
            10f * density,
            height - 8f * density,
            ringTextPaint
        )
    }
}
