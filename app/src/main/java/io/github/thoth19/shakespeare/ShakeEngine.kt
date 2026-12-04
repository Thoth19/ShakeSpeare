package io.github.thoth19.shakespeare

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings, taught samples and recognition, shared by the trainer app and the keyboard.
 * Both read and write the same SharedPreferences, so call [reload] when coming to the foreground.
 */
class ShakeEngine(private val context: Context) {

    sealed class Outcome {
        class Typed(val char: Char, val score: Float, val fromTaught: Boolean, val runnersUp: List<Recognizer.Match>) : Outcome()
        class Learned(val char: Char, val count: Int) : Outcome()
        class Failed(val message: String) : Outcome()
    }

    private val prefs = context.getSharedPreferences("shakespeare", Context.MODE_PRIVATE)
    private val userTemplates = mutableListOf<Recognizer.Template>()

    /** Debug logging of recognition results (the trainer only; the keyboard never logs what you type). */
    var logging = false

    var mode: MotionTracer.Mode
        get() = runCatching { MotionTracer.Mode.valueOf(prefs.getString("mode", "ACCEL")!!) }
            .getOrDefault(MotionTracer.Mode.ACCEL)
        set(value) = prefs.edit().putString("mode", value.name).apply()

    var deadZone: Double
        get() = prefs.getFloat("deadZone", 1.0f).toDouble()
        set(value) = prefs.edit().putFloat("deadZone", value.toFloat()).apply()

    var leadIn: Boolean
        get() = prefs.getBoolean("leadIn", true)
        set(value) = prefs.edit().putBoolean("leadIn", value).apply()

    init { reload() }

    fun applyTo(tracer: MotionTracer) {
        tracer.mode = mode
        tracer.deadZone = deadZone
    }

    fun taughtCount(label: Char, mode: MotionTracer.Mode) =
        userTemplates.count { it.label == label && it.mode == mode.name && it.signal != null }

    fun taughtTotal(mode: MotionTracer.Mode) = userTemplates.count { it.mode == mode.name && it.signal != null }

    fun teach(label: Char, g: MotionTracer.Gesture): Outcome {
        val norm = Recognizer.normalize(g.trace) ?: return Outcome.Failed("Too tiny to learn from. Bigger!")
        val sig = g.signal ?: return Outcome.Failed("Too gentle to learn from. Bigger!")
        userTemplates += Recognizer.Template(label, norm, userMade = true, signal = sig, mode = g.mode.name)
        save()
        return Outcome.Learned(label, taughtCount(label, g.mode))
    }

    /**
     * Taught samples are matched first, by motion fingerprint. If none is close enough and
     * [fallback] is set, the reconstructed path is compared with the built-in letter shapes.
     */
    fun recognize(g: MotionTracer.Gesture, fallback: Boolean): Outcome {
        val taught = userTemplates.filter { it.signal != null && it.mode == g.mode.name }
        val sig = g.signal?.let { Recognizer.matchSignal(it, taught) }
        if (logging) Log.d("ShakeRaw", "SIGNAL ${sig?.let { "${it.first}=%.3f".format(it.second) } ?: "-"}")
        if (sig != null && sig.second < Recognizer.SIGNAL_MATCH) {
            return Outcome.Typed(sig.first, 1f - sig.second / (2 * Recognizer.SIGNAL_MATCH), true, emptyList())
        }
        if (!fallback) return Outcome.Failed("Not sure what that was. Try again, or teach it in the app.")

        val matches = Recognizer.recognize(g.trace, Templates.builtIn(leadIn) + userTemplates)
        if (logging) Log.d("ShakeRaw", "GUESS ${matches.take(5).joinToString { "${it.label}=${it.score}" }}")
        val best = matches.firstOrNull() ?: return Outcome.Failed(FAIL_QUIPS.random())
        return Outcome.Typed(best.label, best.score, false, matches.drop(1).take(3))
    }

    /** Forgets samples for one letter in one mode, or everything if [label] is null. Returns how many. */
    fun forget(label: Char?, mode: MotionTracer.Mode): Int {
        val before = userTemplates.size
        if (label == null) userTemplates.clear()
        else userTemplates.removeAll { it.label == label && it.mode == mode.name }
        save()
        return before - userTemplates.size
    }

    fun reload() {
        userTemplates.clear()
        // First run: start from the bundled samples (the author's own shaking) until you teach your own.
        val json = prefs.getString("taught", null)
            ?: runCatching { context.assets.open(DEFAULT_TAUGHT).bufferedReader().use { it.readText() } }.getOrNull()
            ?: return
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                userTemplates += Recognizer.Template(
                    o.getString("l")[0],
                    readPts(o.getJSONArray("p")),
                    userMade = true,
                    signal = o.optJSONArray("s")?.let { readPts(it) },
                    mode = o.optString("m").ifEmpty { null },
                )
            }
        }
    }

    private fun save() {
        val arr = JSONArray()
        for (t in userTemplates) {
            val o = JSONObject().put("l", t.label.toString()).put("p", writePts(t.points))
            t.signal?.let { o.put("s", writePts(it)).put("m", t.mode) }
            arr.put(o)
        }
        prefs.edit().putString("taught", arr.toString()).apply()
    }

    private fun writePts(pts: List<Pt>) = JSONArray().also { a ->
        for (p in pts) { a.put(p.x.toDouble()); a.put(p.y.toDouble()) }
    }

    private fun readPts(a: JSONArray) =
        (0 until a.length() / 2).map { Pt(a.getDouble(2 * it).toFloat(), a.getDouble(2 * it + 1).toFloat()) }

    companion object {
        private const val DEFAULT_TAUGHT = "default_taught.json"
        val FAIL_QUIPS = listOf(
            "Was that a letter or an interpretive dance?",
            "The phone is confused. So is everyone watching.",
            "Nothing detected. Shake with more conviction.",
            "Too subtle. This is not the time for subtlety.",
        )
    }
}
