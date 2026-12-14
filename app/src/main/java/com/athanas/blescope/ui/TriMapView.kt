package com.athanas.blescope.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Простая карта для трилатерации: точки A/B/C, окружности по расстояниям
 * и найденное положение устройства. Координаты — в метрах, A в (0, 0).
 */
class TriMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Node(val label: String, val x: Double, val y: Double, val distance: Double)

    private var nodes: List<Node> = emptyList()
    private var candidates: List<Pair<Double, Double>> = emptyList()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#284858")
        strokeWidth = 1f
    }
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4D7C8F")
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFC857")
        style = Paint.Style.FILL
    }
    private val devicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F7FF")
        textSize = 30f
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A6577")
        strokeWidth = 2f
    }

    fun setData(nodes: List<Node>, candidates: List<Pair<Double, Double>>) {
        this.nodes = nodes
        this.candidates = candidates
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#0A151E"))
        if (nodes.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        var extent = 1.0
        nodes.forEach {
            extent = max(extent, abs(it.x))
            extent = max(extent, abs(it.y))
            extent = max(extent, it.distance)
        }
        candidates.forEach {
            extent = max(extent, abs(it.first))
            extent = max(extent, abs(it.second))
        }
        extent *= 1.12
        val scale = min(w, h) / (2.0 * extent).toFloat()
        val cx = w / 2f
        val cy = h / 2f
        fun px(x: Double) = cx + (x * scale).toFloat()
        fun py(y: Double) = cy - (y * scale).toFloat()

        val step = if (extent > 6) 2 else 1
        var g = -((extent / step).toInt() * step).toDouble()
        while (g <= extent) {
            canvas.drawLine(px(g), 0f, px(g), h, gridPaint)
            canvas.drawLine(0f, py(g), w, py(g), gridPaint)
            g += step
        }
        canvas.drawLine(px(0.0), 0f, px(0.0), h, axisPaint)
        canvas.drawLine(0f, py(0.0), w, py(0.0), axisPaint)

        nodes.forEach { node ->
            val radius = (node.distance * scale).toFloat()
            if (radius > 0f && radius < max(w, h) * 4) {
                canvas.drawCircle(px(node.x), py(node.y), radius, circlePaint)
            }
            canvas.drawCircle(px(node.x), py(node.y), 9f, nodePaint)
            canvas.drawText(node.label, px(node.x) + 12f, py(node.y) - 10f, textPaint)
        }
        candidates.forEachIndexed { index, point ->
            val x = px(point.first)
            val y = py(point.second)
            canvas.drawCircle(x, y, 11f, devicePaint)
            val label = if (candidates.size > 1) "?${index + 1}" else "DEV"
            canvas.drawText(label, x + 14f, y + 26f, textPaint)
        }
    }
}
