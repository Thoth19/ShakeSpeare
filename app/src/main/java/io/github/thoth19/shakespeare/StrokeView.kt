package io.github.thoth19.shakespeare

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Draws a stroke scaled to fit, with a green start dot and red end dot. */
class StrokeView(context: Context) : View(context) {

    var points: List<Pt> = emptyList()
        set(value) { field = value; invalidate() }

    var caption: String = ""
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density

    var strokeWidthDp = 4f
        set(value) { field = value; invalidate() }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF1F0F7.toInt() }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF3949AB.toInt()
    }
    private val startPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2E7D32.toInt() }
    private val endPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFC62828.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF333333.toInt()
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = 12f * density
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)

        val captionH = if (caption.isEmpty()) 0f else min(w, h) * 0.18f
        if (caption.isNotEmpty()) {
            textPaint.textSize = captionH * 0.8f
            canvas.drawText(caption, w / 2, h - captionH * 0.25f, textPaint)
        }

        if (points.size < 2) return
        val sw = strokeWidthDp * density
        linePaint.strokeWidth = sw
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val spanX = maxX - minX
        val spanY = maxY - minY
        if (max(spanX, spanY) <= 0f) return

        val pad = min(w, h) * 0.12f + sw
        val availW = w - 2 * pad
        val availH = h - 2 * pad - captionH
        val s = min(
            if (spanX > 0f) availW / spanX else Float.MAX_VALUE,
            if (spanY > 0f) availH / spanY else Float.MAX_VALUE,
        )
        val ox = pad + (availW - spanX * s) / 2 - minX * s
        val oy = pad + (availH - spanY * s) / 2 - minY * s

        path.reset()
        points.forEachIndexed { i, p ->
            val x = ox + p.x * s
            val y = oy + p.y * s
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, linePaint)
        val first = points.first()
        val last = points.last()
        canvas.drawCircle(ox + last.x * s, oy + last.y * s, sw * 1.1f, endPaint)
        canvas.drawCircle(ox + first.x * s, oy + first.y * s, sw * 1.6f, startPaint)
    }
}
