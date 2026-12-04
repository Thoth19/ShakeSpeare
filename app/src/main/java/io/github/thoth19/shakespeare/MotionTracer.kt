package io.github.thoth19.shakespeare

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Records motion around a held gesture and turns it into a 2D trace (screen coords, y down).
 *
 * ACCEL: the honest, terrible way. Holding the phone upright with the screen facing you,
 *   linear acceleration (gravity removed) along the device's x/y axes is integrated twice.
 *   That only works if the phone is genuinely still at both ends of the window, so:
 *    - the sensor runs all the time the app is open, and on press we look *back* to the
 *      last moment the phone was still (people start moving before their thumb lands, and
 *      the sensor would otherwise miss the start of the first stroke);
 *    - after release we keep recording until the phone actually stops (or a timeout).
 *   Remaining drift is removed by forcing the velocity to end at zero.
 *   (Undoing wrist twist with the rotation vector was tried and didn't help; the
 *   tilt-compensated values are still logged for analysis.)
 *
 * Besides the trace, each gesture yields a "signal": its trimmed, normalized acceleration
 * (or rotation-rate) sequence. Matching signals against the user's own taught samples works
 * far better than reconstructing a path, because no integration errors pile up.
 *
 * GYRO: the "cheat" way. Treat the phone like a laser pointer aimed out the back camera and
 *   integrate the rotation rate once, over exactly the time the button is held.
 */
class MotionTracer(
    context: Context,
    private val onLiveTrace: (List<Pt>) -> Unit,
) : SensorEventListener {

    enum class Mode { ACCEL, GYRO }

    class Gesture(val trace: List<Pt>, val signal: List<Pt>?, val mode: Mode)
    private enum class State { IDLE, RECORDING, FINISHING }

    /** x/y are in device axes; world/rot (accel mode, when orientation is known) allow undoing tilt. */
    private class Sample(val t: Long, val x: Double, val y: Double, val world: DoubleArray?, val rot: FloatArray?)

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    var mode = Mode.ACCEL
        set(value) {
            field = value
            if (listening) { stopListening(); startListening() }
        }

    /** Dump raw samples to logcat for analysis (the trainer only; never the keyboard). */
    var logging = true

    /** Accelerations below this (m/s²) are treated as hand jitter. */
    var deadZone = 1.0

    // All callbacks arrive on the main thread, the same one that calls our methods: no locking.
    private val samples = ArrayList<Sample>()
    private var listening = false
    private var state = State.IDLE
    private var pressNs = 0L
    private var releaseNs = 0L
    private var onDone: ((Gesture) -> Unit)? = null
    private var latestRot: FloatArray? = null

    val busy get() = state != State.IDLE

    fun hasSensor(m: Mode) = sensorFor(m) != null

    private fun sensorFor(m: Mode): Sensor? = sensorManager.getDefaultSensor(
        when (m) {
            Mode.ACCEL -> Sensor.TYPE_LINEAR_ACCELERATION
            Mode.GYRO -> Sensor.TYPE_GYROSCOPE
        }
    )

    /** Call from onResume: keeps a short rolling history so we can look back on press. */
    fun startListening() {
        if (listening) return
        val sensor = sensorFor(mode) ?: return
        samples.clear()
        latestRot = null
        listening = true
        sensorManager.registerListener(this, sensor, SAMPLE_PERIOD_US)
        if (mode == Mode.ACCEL) {
            sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let {
                sensorManager.registerListener(this, it, SAMPLE_PERIOD_US)
            }
        }
    }

    /** Call from onPause. Abandons any gesture in progress. */
    fun stopListening() {
        if (!listening) return
        sensorManager.unregisterListener(this)
        listening = false
        handler.removeCallbacksAndMessages(null)
        state = State.IDLE
        onDone = null
    }

    fun start(): Boolean {
        if (sensorFor(mode) == null || state != State.IDLE) return false
        startListening()
        pressNs = SystemClock.elapsedRealtimeNanos()
        state = State.RECORDING
        return true
    }

    /** Ends the gesture; [done] gets the trace once the phone has settled (accel) or right away (gyro). */
    fun finish(done: (Gesture) -> Unit) {
        if (state != State.RECORDING) return
        releaseNs = SystemClock.elapsedRealtimeNanos()
        onDone = done
        state = State.FINISHING
        if (mode == Mode.GYRO) finalizeGesture()
        else handler.postDelayed({ if (state == State.FINISHING) finalizeGesture() }, MAX_POST_ROLL_MS + 100)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR) {
            val r = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(r, event.values)
            latestRot = r
            return
        }
        val x = event.values[0].toDouble()
        val y = event.values[1].toDouble()
        val r = if (mode == Mode.ACCEL) latestRot else null
        val world = r?.let {
            val z = event.values[2].toDouble()
            DoubleArray(3) { j -> it[j * 3] * x + it[j * 3 + 1] * y + it[j * 3 + 2] * z }
        }
        samples.add(Sample(event.timestamp, x, y, world, r))
        when (state) {
            State.IDLE -> {
                // Keep only the last second of history.
                val cutoff = event.timestamp - 1_000_000_000L
                var drop = 0
                while (drop < samples.size && samples[drop].t < cutoff) drop++
                if (drop > 0) samples.subList(0, drop).clear()
            }
            State.RECORDING -> if (samples.size % 4 == 0) onLiveTrace(trace(window()))
            State.FINISHING -> {
                val sinceRelease = (event.timestamp - releaseNs) / 1e9
                if (sinceRelease * 1000 >= MAX_POST_ROLL_MS || (sinceRelease >= 0 && settled())) finalizeGesture()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun finalizeGesture() {
        handler.removeCallbacksAndMessages(null)
        val w = window()
        if (logging) logRaw(w)
        val result = Gesture(trace(w), signal(w), mode)
        val cb = onDone
        onDone = null
        state = State.IDLE
        cb?.invoke(result)
    }

    private fun stillThreshold() = max(0.4, deadZone)
    private fun isStill(s: Sample) = hypot(s.x, s.y) < stillThreshold()

    /** True if the last STILL_S seconds of samples were all still. */
    private fun settled(): Boolean {
        val last = samples.lastOrNull() ?: return false
        var i = samples.size - 1
        while (i >= 0 && last.t - samples[i].t < STILL_S * 1e9) {
            if (!isStill(samples[i])) return false
            i--
        }
        return i >= 0 // we had enough history to cover the whole still period
    }

    /** The samples belonging to the current gesture. */
    private fun window(): List<Sample> {
        if (samples.isEmpty()) return emptyList()
        var pressIdx = samples.indexOfFirst { it.t >= pressNs }
        if (pressIdx < 0) pressIdx = samples.size - 1
        val endIdx = if (mode == Mode.GYRO && state == State.FINISHING) {
            samples.indexOfLast { it.t <= releaseNs }.coerceAtLeast(pressIdx)
        } else samples.size - 1
        if (mode == Mode.GYRO) return samples.subList(pressIdx, endIdx + 1)

        // Walk back from the press to the most recent still stretch; the motion starts after it.
        var startIdx = -1
        var runEnd = -1
        var i = pressIdx
        while (i >= 0) {
            if (pressNs - samples[i].t > MAX_PRE_ROLL_S * 1e9) break
            if (isStill(samples[i])) {
                if (runEnd < 0) runEnd = i
                if ((samples[runEnd].t - samples[i].t) / 1e9 >= STILL_S) { startIdx = runEnd; break }
            } else {
                runEnd = -1
            }
            i--
        }
        if (startIdx < 0) startIdx = max(0, i + 1)
        return samples.subList(startIdx, endIdx + 1)
    }

    private fun trace(w: List<Sample>): List<Pt> = when (mode) {
        Mode.ACCEL -> integrateAccel(w)
        Mode.GYRO -> integrateGyro(w)
    }

    /**
     * Acceleration along the x/y axes the phone had at the start of the window (undoing any
     * twisting during the gesture). Falls back to raw device axes if orientation is unknown.
     */
    private fun planar(w: List<Sample>): Pair<DoubleArray, DoubleArray> {
        val r0 = w.firstOrNull { it.rot != null }?.rot
        val px = DoubleArray(w.size)
        val py = DoubleArray(w.size)
        for ((i, s) in w.withIndex()) {
            val g = s.world
            if (r0 == null || g == null) { px[i] = s.x; py[i] = s.y; continue }
            // device0 = R0ᵀ · world
            px[i] = r0[0] * g[0] + r0[3] * g[1] + r0[6] * g[2]
            py[i] = r0[1] * g[0] + r0[4] * g[1] + r0[7] * g[2]
        }
        return px to py
    }

    /** Largest angle (degrees) the phone turned away from its starting orientation. */
    private fun maxTwistDeg(w: List<Sample>): Double {
        val r0 = w.firstOrNull { it.rot != null }?.rot ?: return -1.0
        var worst = 0.0
        for (s in w) {
            val r = s.rot ?: continue
            var tr = 0.0 // trace(R0ᵀ R)
            for (k in 0 until 9) tr += r0[k] * r[k]
            worst = max(worst, Math.toDegrees(kotlin.math.acos(((tr - 1) / 2).coerceIn(-1.0, 1.0))))
        }
        return worst
    }

    /** Device-axis x/y smoothed with an exponential moving average (~30 ms). */
    private fun lowPassed(w: List<Sample>): Pair<DoubleArray, DoubleArray> {
        val tau = 0.03
        val fx = DoubleArray(w.size)
        val fy = DoubleArray(w.size)
        if (w.isEmpty()) return fx to fy
        fx[0] = w[0].x; fy[0] = w[0].y
        for (i in 1 until w.size) {
            val dt = (w[i].t - w[i - 1].t) / 1e9
            val alpha = dt / (tau + dt)
            fx[i] = fx[i - 1] + alpha * (w[i].x - fx[i - 1])
            fy[i] = fy[i - 1] + alpha * (w[i].y - fy[i - 1])
        }
        return fx to fy
    }

    /** The gesture's motion fingerprint: sensor x/y over the active part, resampled and scaled to ±1. */
    private fun signal(w: List<Sample>): List<Pt>? {
        if (w.size < 3) return null
        val (fx, fy) = if (mode == Mode.ACCEL) lowPassed(w)
        else DoubleArray(w.size) { w[it].x } to DoubleArray(w.size) { w[it].y }
        val mags = DoubleArray(w.size) { hypot(fx[it], fy[it]) }
        val floor = if (mode == Mode.ACCEL) deadZone else 0.3
        val peak = mags.max()
        if (peak < floor) return null
        val thr = max(floor, 0.25 * peak)
        val from = mags.indexOfFirst { it > thr }
        val to = mags.indexOfLast { it > thr }
        if (to - from < 2) return null
        val r = Recognizer.resampleTo((from..to).map { Pt(fx[it].toFloat(), fy[it].toFloat()) }) ?: return null
        val s = r.maxOf { max(kotlin.math.abs(it.x), kotlin.math.abs(it.y)) }
        if (s <= 0f) return null
        return r.map { Pt(it.x / s, it.y / s) }
    }

    private fun integrateAccel(w: List<Sample>): List<Pt> {
        if (w.size < 3) return emptyList()
        val t = DoubleArray(w.size) { (w[it].t - w[0].t) / 1e9 }
        // 1. Low-pass to smooth out tiny vibrations.
        val (fx, fy) = lowPassed(w)

        // 2. Find the real strokes, relative to how hard *this* gesture moved: anything above a
        //    quarter of the peak counts, then widen to the quiet dip just before/after (≤0.25 s).
        //    That cuts thumb-press jiggle off the ends without losing gentle stroke onsets.
        val mags = DoubleArray(t.size) { hypot(fx[it], fy[it]) }
        val peak = mags.max()
        if (peak < deadZone) return emptyList() // never moved hard enough
        val thr = max(deadZone, 0.25 * peak)
        var from = mags.indexOfFirst { it > thr }
        var to = mags.indexOfLast { it > thr }
        val f0 = from
        while (from > 0 && mags[from - 1] < mags[from] && t[f0] - t[from - 1] <= 0.25) from--
        val l0 = to
        while (to < t.size - 1 && mags[to + 1] < mags[to] && t[to + 1] - t[l0] <= 0.25) to++

        // 3. Dead zone: readings weaker than deadZone become zero; stronger ones are left alone.
        for (i in t.indices) if (mags[i] < deadZone) { fx[i] = 0.0; fy[i] = 0.0 }

        val n = to - from + 1
        if (n < 3) return emptyList()
        val total = t[to] - t[from]
        if (total <= 0.0) return emptyList()

        // Acceleration -> velocity (trapezoid rule).
        val vx = DoubleArray(n)
        val vy = DoubleArray(n)
        for (k in 1 until n) {
            val i = from + k
            val dt = t[i] - t[i - 1]
            vx[k] = vx[k - 1] + 0.5 * (fx[i] + fx[i - 1]) * dt
            vy[k] = vy[k - 1] + 0.5 * (fy[i] + fy[i - 1]) * dt
        }
        // The phone is still at both ends of the window, so leftover velocity is drift.
        val endVx = vx[n - 1]
        val endVy = vy[n - 1]
        for (k in 0 until n) {
            val f = (t[from + k] - t[from]) / total
            vx[k] -= endVx * f
            vy[k] -= endVy * f
        }
        // Velocity -> position.
        var px = 0.0
        var py = 0.0
        val out = ArrayList<Pt>(n)
        out.add(Pt(0f, 0f))
        for (k in 1 until n) {
            val dt = t[from + k] - t[from + k - 1]
            px += 0.5 * (vx[k] + vx[k - 1]) * dt
            py += 0.5 * (vy[k] + vy[k - 1]) * dt
            out.add(Pt(px.toFloat(), (-py).toFloat())) // device y is up; screen y is down
        }
        return out
    }

    private fun integrateGyro(w: List<Sample>): List<Pt> {
        if (w.size < 2) return emptyList()
        // Aiming out of the back of the phone (-z): turning about device y moves the dot
        // left/right, tilting about device x moves it up/down.
        var x = 0.0
        var y = 0.0
        val out = ArrayList<Pt>(w.size)
        out.add(Pt(0f, 0f))
        for (i in 1 until w.size) {
            val dt = (w[i].t - w[i - 1].t) / 1e9
            x -= 0.5 * (w[i].y + w[i - 1].y) * dt
            y -= 0.5 * (w[i].x + w[i - 1].x) * dt
            out.add(Pt(x.toFloat(), y.toFloat()))
        }
        return out
    }

    /** Dumps the gesture's raw samples to logcat (tag ShakeRaw) for off-device analysis. */
    private fun logRaw(w: List<Sample>) {
        if (w.isEmpty()) return
        val t0 = w[0].t
        val (cx, cy) = if (mode == Mode.ACCEL) planar(w) else DoubleArray(w.size) { w[it].x } to DoubleArray(w.size) { w[it].y }
        val sb = StringBuilder("RAW ").append(mode.name).append(' ')
        sb.append("press=%.4f,release=%.4f,twist=%.1f,dead=%.1f ".format(
            Locale.US, (pressNs - t0) / 1e9, (releaseNs - t0) / 1e9, maxTwistDeg(w), deadZone))
        for ((i, s) in w.withIndex()) {
            sb.append("%.4f,%.3f,%.3f,%.3f,%.3f;".format(Locale.US, (s.t - t0) / 1e9, s.x, s.y, cx[i], cy[i]))
        }
        sb.chunked(3000).forEachIndexed { i, part -> Log.d("ShakeRaw", "$i|$part") }
        Log.d("ShakeRaw", "END")
    }

    companion object {
        private const val SAMPLE_PERIOD_US = 10_000 // 100 Hz
        private const val STILL_S = 0.08            // how long "still" must last to count
        private const val MAX_PRE_ROLL_S = 0.6      // how far before the press we may look back
        private const val MAX_POST_ROLL_MS = 700L   // how long after release we wait to settle
    }
}
