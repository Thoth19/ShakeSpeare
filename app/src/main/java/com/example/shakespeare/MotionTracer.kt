package com.example.shakespeare

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Records motion while a gesture is held and turns it into a 2D trace (screen coords, y down).
 *
 * ACCEL: the honest, terrible way. Holding the phone upright with the screen facing you,
 *   linear acceleration (gravity removed) along the device's x/y axes is integrated twice.
 *   Double integration drifts wildly, so we assume the phone is at rest at the start and end
 *   of the gesture and remove the linear drift from velocity before integrating to position.
 *
 * GYRO: the "cheat" way. Treat the phone like a laser pointer aimed out the back camera and
 *   integrate the rotation rate once. Much better, much less funny.
 */
class MotionTracer(
    context: Context,
    private val onLiveTrace: (List<Pt>) -> Unit,
) : SensorEventListener {

    enum class Mode { ACCEL, GYRO }

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    var mode = Mode.ACCEL

    // Each sample: time (s, relative to first sample), value along device x, value along device y.
    private val t = ArrayList<Double>()
    private val sx = ArrayList<Double>()
    private val sy = ArrayList<Double>()
    private var t0 = 0L
    private var recording = false

    fun hasSensor(m: Mode) = sensorFor(m) != null

    private fun sensorFor(m: Mode): Sensor? = sensorManager.getDefaultSensor(
        when (m) {
            Mode.ACCEL -> Sensor.TYPE_LINEAR_ACCELERATION
            Mode.GYRO -> Sensor.TYPE_GYROSCOPE
        }
    )

    fun start(): Boolean {
        val sensor = sensorFor(mode) ?: return false
        t.clear(); sx.clear(); sy.clear()
        t0 = 0L
        recording = true
        // Callbacks arrive on the main thread, the same one that calls stop(), so no locking needed.
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        return true
    }

    fun stop(): List<Pt> {
        if (!recording) return emptyList()
        sensorManager.unregisterListener(this)
        recording = false
        return trace()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!recording) return
        if (t0 == 0L) t0 = event.timestamp
        t.add((event.timestamp - t0) * 1e-9)
        sx.add(event.values[0].toDouble())
        sy.add(event.values[1].toDouble())
        if (t.size % 4 == 0) onLiveTrace(trace())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun trace(): List<Pt> = when (mode) {
        Mode.ACCEL -> integrateAccel()
        Mode.GYRO -> integrateGyro()
    }

    /** Accelerations below this (m/s²) are treated as hand jitter and ignored. */
    var deadZone = 0.6

    private fun integrateAccel(): List<Pt> {
        if (t.size < 3) return emptyList()

        // 1. Low-pass (exponential moving average, ~50 ms) to smooth out tiny vibrations.
        val tau = 0.05
        val fx = DoubleArray(t.size)
        val fy = DoubleArray(t.size)
        fx[0] = sx[0]; fy[0] = sy[0]
        for (i in 1 until t.size) {
            val dt = t[i] - t[i - 1]
            val alpha = dt / (tau + dt)
            fx[i] = fx[i - 1] + alpha * (sx[i] - fx[i - 1])
            fy[i] = fy[i - 1] + alpha * (sy[i] - fy[i - 1])
        }

        // 2. Soft dead zone: shrink every reading by deadZone, so gentle wobbles become zero
        //    but there's no sudden jump at the threshold.
        val ax = DoubleArray(t.size)
        val ay = DoubleArray(t.size)
        var first = -1
        var last = -1
        for (i in t.indices) {
            val m = hypot(fx[i], fy[i])
            if (m > deadZone) {
                val k = (m - deadZone) / m
                ax[i] = fx[i] * k
                ay[i] = fy[i] * k
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0) return emptyList() // never moved hard enough

        // 3. Trim the still bits at the start and end (thumb press / release), keeping a small margin.
        val from = max(0, first - 2)
        val to = min(t.size - 1, last + 2)
        val n = to - from + 1
        if (n < 3) return emptyList()
        val tt = DoubleArray(n) { t[from + it] }
        val total = tt[n - 1] - tt[0]
        if (total <= 0.0) return emptyList()

        // Acceleration -> velocity (trapezoid rule).
        val vx = DoubleArray(n)
        val vy = DoubleArray(n)
        for (i in 1 until n) {
            val dt = tt[i] - tt[i - 1]
            vx[i] = vx[i - 1] + 0.5 * (ax[from + i] + ax[from + i - 1]) * dt
            vy[i] = vy[i - 1] + 0.5 * (ay[from + i] + ay[from + i - 1]) * dt
        }
        // The phone should be still when you let go, so whatever velocity is left is drift.
        // Remove it linearly over the gesture.
        val endVx = vx[n - 1]
        val endVy = vy[n - 1]
        for (i in 0 until n) {
            val f = (tt[i] - tt[0]) / total
            vx[i] -= endVx * f
            vy[i] -= endVy * f
        }
        // Velocity -> position.
        var px = 0.0
        var py = 0.0
        val out = ArrayList<Pt>(n)
        out.add(Pt(0f, 0f))
        for (i in 1 until n) {
            val dt = tt[i] - tt[i - 1]
            px += 0.5 * (vx[i] + vx[i - 1]) * dt
            py += 0.5 * (vy[i] + vy[i - 1]) * dt
            out.add(Pt(px.toFloat(), (-py).toFloat())) // device y is up; screen y is down
        }
        return out
    }

    private fun integrateGyro(): List<Pt> {
        val n = t.size
        if (n < 2) return emptyList()
        // Aiming out of the back of the phone (-z): turning about device y moves the dot
        // left/right, tilting about device x moves it up/down.
        var x = 0.0
        var y = 0.0
        val out = ArrayList<Pt>(n)
        out.add(Pt(0f, 0f))
        for (i in 1 until n) {
            val dt = t[i] - t[i - 1]
            x -= 0.5 * (sy[i] + sy[i - 1]) * dt
            y -= 0.5 * (sx[i] + sx[i - 1]) * dt
            out.add(Pt(x.toFloat(), y.toFloat()))
        }
        return out
    }
}
