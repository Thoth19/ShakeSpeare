package io.github.thoth19.shakespeare

import kotlin.math.cos
import kotlin.math.sin

data class Pt(val x: Float, val y: Float)

/**
 * Built-in single-stroke letter shapes (loosely Graffiti-inspired), in a 0..100 box
 * with y pointing DOWN (screen coordinates). Stroke direction matters: the cheat sheet
 * in the app shows where each one starts.
 */
object Templates {
    const val SPACE = ' '
    const val BACKSPACE = '\b'

    fun label(c: Char): String = when (c) {
        SPACE -> "␣ space"
        BACKSPACE -> "⌫ delete"
        else -> c.toString()
    }

    private fun line(vararg c: Float): List<Pt> = c.toList().chunked(2).map { Pt(it[0], it[1]) }

    /** Elliptical arc; angles in degrees, y-down, so increasing angle = clockwise on screen. */
    private fun arc(
        cx: Float, cy: Float, rx: Float, ry: Float,
        fromDeg: Float, toDeg: Float, steps: Int = 24,
    ): List<Pt> = (0..steps).map { i ->
        val a = Math.toRadians((fromDeg + (toDeg - fromDeg) * i / steps).toDouble())
        Pt((cx + rx * cos(a)).toFloat(), (cy + ry * sin(a)).toFloat())
    }

    private fun path(vararg parts: List<Pt>): List<Pt> = parts.flatMap { it }

    val raw: Map<Char, List<Pt>> = linkedMapOf(
        'A' to line(0f, 100f, 50f, 0f, 100f, 100f),
        'B' to path(line(0f, 100f, 0f, 0f), arc(0f, 25f, 60f, 25f, -90f, 90f), arc(0f, 75f, 70f, 25f, -90f, 90f)),
        'C' to arc(50f, 50f, 50f, 50f, -45f, -315f),
        'D' to path(line(0f, 100f, 0f, 0f), arc(0f, 50f, 80f, 50f, -90f, 90f)),
        'E' to path(arc(50f, 25f, 45f, 25f, -30f, -270f), arc(50f, 75f, 50f, 25f, -90f, -330f)),
        'F' to line(100f, 0f, 0f, 0f, 0f, 100f),
        'G' to path(arc(50f, 50f, 50f, 50f, -45f, -315f), line(85f, 85f, 90f, 55f, 55f, 55f)),
        'H' to path(line(0f, 0f, 0f, 100f, 0f, 60f), arc(50f, 60f, 50f, 45f, 180f, 360f), line(100f, 60f, 100f, 100f)),
        'I' to line(50f, 0f, 50f, 100f),
        'J' to path(line(100f, 0f, 100f, 65f), arc(65f, 65f, 35f, 35f, 0f, 180f)),
        'K' to line(100f, 0f, 0f, 55f, 100f, 100f),
        'L' to line(0f, 0f, 0f, 100f, 70f, 100f),
        'M' to line(0f, 100f, 0f, 0f, 50f, 60f, 100f, 0f, 100f, 100f),
        'N' to line(0f, 100f, 0f, 0f, 100f, 100f, 100f, 0f),
        'O' to arc(50f, 50f, 50f, 50f, -90f, -450f, 32),
        'P' to path(line(0f, 100f, 0f, 0f), arc(0f, 25f, 60f, 25f, -90f, 90f)),
        'Q' to path(arc(50f, 50f, 50f, 50f, 45f, -315f, 32), line(85f, 85f, 115f, 115f)),
        'R' to path(line(0f, 100f, 0f, 0f), arc(0f, 25f, 60f, 25f, -90f, 90f), line(0f, 50f, 70f, 100f)),
        'S' to path(arc(50f, 25f, 45f, 25f, -30f, -270f), arc(50f, 75f, 45f, 25f, -90f, 150f)),
        'T' to line(0f, 0f, 100f, 0f, 50f, 0f, 50f, 100f),
        'U' to path(line(0f, 0f, 0f, 50f), arc(50f, 50f, 50f, 50f, 180f, 0f), line(100f, 50f, 100f, 0f)),
        'V' to line(0f, 0f, 50f, 100f, 100f, 0f),
        'W' to line(0f, 0f, 25f, 100f, 50f, 35f, 75f, 100f, 100f, 0f),
        'X' to line(0f, 0f, 100f, 100f, 0f, 100f, 100f, 0f),
        'Y' to line(0f, 0f, 50f, 50f, 100f, 0f, 25f, 100f),
        'Z' to line(0f, 0f, 100f, 0f, 0f, 100f, 100f, 100f),
        SPACE to line(0f, 50f, 100f, 50f),
        BACKSPACE to line(100f, 50f, 0f, 50f),
    )

    /**
     * The "start from the centre" style: each letter begins with a stroke from the middle of
     * the letter out to its usual starting point (e.g. L = up, then down, then right).
     * Space and delete stay plain swipes.
     */
    private fun withLeadIn(c: Char, pts: List<Pt>): List<Pt> {
        if (c == SPACE || c == BACKSPACE) return pts
        val cx = (pts.minOf { it.x } + pts.maxOf { it.x }) / 2
        val cy = (pts.minOf { it.y } + pts.maxOf { it.y }) / 2
        val s = pts.first()
        return if (kotlin.math.hypot(s.x - cx, s.y - cy) < 15f) pts else listOf(Pt(cx, cy)) + pts
    }

    private val rawLeadIn: Map<Char, List<Pt>> = raw.mapValues { (c, pts) -> withLeadIn(c, pts) }

    fun shapes(leadIn: Boolean): Map<Char, List<Pt>> = if (leadIn) rawLeadIn else raw

    private val builtInPlain = raw.toTemplates()
    private val builtInLeadIn = rawLeadIn.toTemplates()

    fun builtIn(leadIn: Boolean): List<Recognizer.Template> = if (leadIn) builtInLeadIn else builtInPlain

    private fun Map<Char, List<Pt>>.toTemplates() = map { (c, pts) ->
        Recognizer.Template(c, Recognizer.normalize(pts)!!, userMade = false)
    }
}
