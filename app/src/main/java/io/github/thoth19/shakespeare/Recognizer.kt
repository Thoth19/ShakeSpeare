package io.github.thoth19.shakespeare

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A stripped-down "$1 Unistroke Recognizer" (Wobbrock et al.), tweaked for letters:
 *  - scaling is uniform (so "I" stays a line instead of being stretched into a blob),
 *  - only small rotations are tried (an upside-down "M" is a "W", after all),
 *  - stroke direction matters (that's how space and delete differ),
 *  - points are compared with dynamic time warping, so a stroke drawn a bit short or long
 *    (very common with the accelerometer) doesn't throw off everything after it,
 *  - space/delete only count if the trace really is close to a straight line, because messy
 *    traces otherwise love to match a line, and deleting by accident is the worst outcome.
 */
object Recognizer {
    const val N = 64
    private val ANGLES = floatArrayOf(-20f, -10f, 0f, 10f, 20f)

    /**
     * [points]: normalized trace. [signal]/[mode]: for taught samples, the motion fingerprint and
     * the sensor mode it was recorded in (null for built-ins and for samples taught by old versions).
     */
    data class Template(
        val label: Char,
        val points: List<Pt>,
        val userMade: Boolean,
        val signal: List<Pt>? = null,
        val mode: String? = null,
    )

    /** Signal distances below this mean "that's the same gesture as a taught sample". */
    const val SIGNAL_MATCH = 0.17f

    /** Nearest taught sample by motion fingerprint, as (label, distance), or null. */
    fun matchSignal(signal: List<Pt>, taught: List<Template>): Pair<Char, Float>? =
        taught.mapNotNull { t -> t.signal?.let { t.label to dtwDistance(signal, it) } }.minByOrNull { it.second }

    fun resampleTo(pts: List<Pt>, n: Int = N): List<Pt>? =
        if (pts.size < 2 || pathLength(pts) <= 1e-6f) null else resample(pts, n)
    data class Match(val label: Char, val score: Float)

    /** Resample to N points, scale so the larger side is 1, centre on the centroid. */
    fun normalize(raw: List<Pt>): List<Pt>? {
        if (raw.size < 2 || pathLength(raw) <= 1e-6f) return null
        val r = resample(raw, N)
        val minX = r.minOf { it.x }
        val maxX = r.maxOf { it.x }
        val minY = r.minOf { it.y }
        val maxY = r.maxOf { it.y }
        val size = max(maxX - minX, maxY - minY)
        if (size <= 1e-6f) return null
        val cx = r.sumOf { it.x.toDouble() }.toFloat() / r.size
        val cy = r.sumOf { it.y.toDouble() }.toFloat() / r.size
        return r.map { Pt((it.x - cx) / size, (it.y - cy) / size) }
    }

    /** Best score per label, best first. Score is roughly 0..1. */
    fun recognize(raw: List<Pt>, templates: List<Template>): List<Match> {
        val candidate = normalize(raw) ?: return emptyList()
        val rotations = ANGLES.map { rotate(candidate, it) }
        val lineLike = dist(candidate.first(), candidate.last()) / pathLength(candidate) > 0.8f
        val best = HashMap<Char, Float>()
        for (t in templates) {
            if ((t.label == Templates.SPACE || t.label == Templates.BACKSPACE) && !lineLike) continue
            val d = rotations.minOf { dtwDistance(it, t.points) }
            best[t.label] = min(best[t.label] ?: Float.MAX_VALUE, d)
        }
        return best.map { (label, d) -> Match(label, max(0f, 1f - d / 0.5f)) }
            .sortedByDescending { it.score }
    }

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)

    private fun pathLength(pts: List<Pt>): Float {
        var len = 0f
        for (i in 1 until pts.size) len += dist(pts[i - 1], pts[i])
        return len
    }

    private fun resample(pts: List<Pt>, n: Int): List<Pt> {
        val interval = pathLength(pts) / (n - 1)
        val src = pts.toMutableList()
        val out = mutableListOf(src[0])
        var acc = 0f
        var i = 1
        while (i < src.size) {
            val a = src[i - 1]
            val b = src[i]
            val d = dist(a, b)
            if (d > 0f && acc + d >= interval) {
                val t = (interval - acc) / d
                val q = Pt(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
                out.add(q)
                src.add(i, q) // q becomes the start of the next segment
                acc = 0f
            } else {
                acc += d
            }
            i++
        }
        while (out.size < n) out.add(src.last())
        return out.take(n)
    }

    private fun rotate(pts: List<Pt>, deg: Float): List<Pt> {
        if (deg == 0f) return pts
        val r = Math.toRadians(deg.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        return pts.map { Pt(it.x * c - it.y * s, it.x * s + it.y * c) }
    }

    /** Dynamic time warping within a band; scaled to be comparable to a mean point distance. */
    private fun dtwDistance(a: List<Pt>, b: List<Pt>, band: Int = 12): Float {
        val n = a.size
        val m = b.size
        val inf = Float.MAX_VALUE / 4
        var prev = FloatArray(m + 1) { inf }.also { it[0] = 0f }
        var cur = FloatArray(m + 1)
        for (i in 1..n) {
            cur.fill(inf)
            for (j in max(1, i - band)..min(m, i + band)) {
                cur[j] = dist(a[i - 1], b[j - 1]) + min(prev[j], min(cur[j - 1], prev[j - 1]))
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[m] / (n + m)
    }
}
