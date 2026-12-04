package com.example.shakespeare

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private lateinit var tracer: MotionTracer
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var traceView: StrokeView
    private lateinit var holdButton: Button
    private lateinit var modeButton: Button
    private lateinit var teachSpinner: Spinner

    private val typed = StringBuilder()
    private val userTemplates = mutableListOf<Recognizer.Template>()
    private var gestureActive = false
    private var leadIn = true
    private val prefs by lazy { getSharedPreferences("shakespeare", MODE_PRIVATE) }

    /** Spinner entries: null = typing mode, otherwise the character being taught. */
    private val teachChoices: List<Char?> =
        listOf<Char?>(null) + ('A'..'Z').toList() + listOf(Templates.SPACE, Templates.BACKSPACE)

    private val failQuips = listOf(
        "Was that a letter or an interpretive dance?",
        "The phone is confused. So is everyone watching.",
        "Nothing detected. Shake with more conviction.",
        "Too subtle. This is not the time for subtlety.",
    )

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tracer = MotionTracer(this) { live -> traceView.points = live }
        tracer.mode = runCatching { MotionTracer.Mode.valueOf(prefs.getString("mode", "ACCEL")!!) }
            .getOrDefault(MotionTracer.Mode.ACCEL)
        tracer.deadZone = prefs.getFloat("deadZone", 0.6f).toDouble()
        leadIn = prefs.getBoolean("leadIn", true)
        loadUserTemplates()
        setContentView(buildUi())
        updateModeButton()
        updateOutput()
        status.text = hintFor(tracer.mode)
        if (!tracer.hasSensor(MotionTracer.Mode.ACCEL)) status.text = "No linear-acceleration sensor found 😢"
    }

    override fun onResume() {
        super.onResume()
        tracer.startListening()
    }

    override fun onPause() {
        super.onPause()
        tracer.stopListening()
        gestureActive = false
        holdButton.text = HOLD_TEXT
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(16.dp + b.left, 12.dp + b.top, 16.dp + b.right, 12.dp + b.bottom)
            insets
        }

        root.addView(TextView(this).apply {
            text = "🎭 ShakeSpeare"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF222222.toInt())
        })

        output = TextView(this).apply {
            textSize = 28f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFF111111.toInt())
            minLines = 2
            maxLines = 4
            setPadding(12.dp, 8.dp, 12.dp, 8.dp)
            background = GradientDrawable().apply {
                cornerRadius = 12.dp.toFloat()
                setColor(0xFFFFF8E1.toInt())
                setStroke(1.dp, 0xFFE0C97A.toInt())
            }
        }
        root.addView(output, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8.dp })

        status = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFF444444.toInt())
            minLines = 3
        }
        root.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8.dp })

        traceView = StrokeView(this)
        root.addView(traceView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = 8.dp })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        modeButton = smallButton("") { toggleMode() }
        row1.addView(modeButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        teachSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                teachChoices.map { if (it == null) "✍ Typing" else "Teach: ${Templates.label(it)}" },
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        row1.addView(teachSpinner, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(row1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8.dp })

        // Jitter filter: how hard you have to move before the accelerometer counts it (0.0–3.0 m/s²).
        val filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val filterLabel = TextView(this).apply { textSize = 13f; setTextColor(0xFF444444.toInt()) }
        fun showFilter() { filterLabel.text = "Jitter filter: %.1f".format(tracer.deadZone) }
        showFilter()
        filterRow.addView(filterLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        filterRow.addView(SeekBar(this).apply {
            max = 30
            progress = (tracer.deadZone * 10).roundToInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                    tracer.deadZone = value / 10.0
                    showFilter()
                }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putFloat("deadZone", tracer.deadZone.toFloat()).apply()
                }
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        filterRow.addView(CheckBox(this).apply {
            text = "Start from center"
            textSize = 13f
            isChecked = leadIn
            setOnCheckedChangeListener { _, checked ->
                leadIn = checked
                prefs.edit().putBoolean("leadIn", checked).apply()
                status.text = if (checked) "Start each letter with a stroke from the center out to the letter's starting point (see Cheat sheet)."
                else "Start each letter right at its starting point (see Cheat sheet)."
            }
        })
        root.addView(filterRow)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(smallButton("Cheat sheet") { showCheatSheet() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(smallButton("Copy") { copyText() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(smallButton("Clear") { typed.clear(); updateOutput() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(smallButton("Forget taught") { confirmForget() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(row2)

        holdButton = Button(this).apply {
            text = HOLD_TEXT
            textSize = 20f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
        }
        setUpHoldButton(holdButton)
        root.addView(holdButton, LinearLayout.LayoutParams(MATCH_PARENT, 120.dp).apply { topMargin = 8.dp })

        return root
    }

    private fun smallButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setUpHoldButton(b: Button) {
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; beginGesture() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; endGesture() }
            }
            true
        }
    }

    // Volume-down works as a hold trigger too, which keeps your thumb off the screen.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.repeatCount == 0) beginGesture()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            endGesture()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ---------------------------------------------------------------- gestures

    private fun beginGesture() {
        if (gestureActive || tracer.busy) return
        if (!tracer.start()) {
            status.text = "This phone has no sensor for that mode."
            return
        }
        gestureActive = true
        traceView.points = emptyList()
        holdButton.text = "✍ Drawing… let go when done"
        holdButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun endGesture() {
        if (!gestureActive) return
        gestureActive = false
        holdButton.text = "…"
        tracer.finish { g ->
            holdButton.text = HOLD_TEXT
            traceView.points = g.trace
            handleGesture(g)
        }
    }

    private fun handleGesture(g: MotionTracer.Gesture) {
        val trace = g.trace
        val teaching = teachChoices[teachSpinner.selectedItemPosition]
        if (teaching != null) {
            val norm = Recognizer.normalize(trace) ?: return fail("Too tiny to learn from. Bigger!")
            if (g.signal == null) return fail("Too gentle to learn from. Bigger!")
            userTemplates += Recognizer.Template(teaching, norm, userMade = true, signal = g.signal, mode = g.mode.name)
            saveUserTemplates()
            val count = userTemplates.count { it.label == teaching && it.mode == g.mode.name }
            status.text = "Learned ${Templates.label(teaching)} (sample #$count for this mode). " +
                "3 samples per letter works well. Switch back to ✍ Typing when done."
            holdButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            return
        }

        // 1. Your own taught samples, matched by motion fingerprint (by far the most reliable).
        val taught = userTemplates.filter { it.signal != null && it.mode == g.mode.name }
        val sig = g.signal?.let { Recognizer.matchSignal(it, taught) }
        android.util.Log.d("ShakeRaw", "SIGNAL ${sig?.let { "${it.first}=%.3f".format(it.second) } ?: "-"}")
        if (sig != null && sig.second < Recognizer.SIGNAL_MATCH) {
            type(sig.first)
            val score = 1f - sig.second / (2 * Recognizer.SIGNAL_MATCH)
            status.text = "Read: ${Templates.label(sig.first)} (${pct(score)}), matched your taught samples."
            holdButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            return
        }

        // 2. Otherwise fall back to comparing the reconstructed path with the built-in shapes.
        val matches = Recognizer.recognize(trace, Templates.builtIn(leadIn) + userTemplates)
        if (matches.isEmpty()) return fail(failQuips.random())
        val best = matches[0]
        android.util.Log.d("ShakeRaw", "GUESS ${matches.take(5).joinToString { "${it.label}=${pct(it.score)}" }}")
        type(best.label)

        val runnersUp = matches.drop(1).take(3).joinToString("  ") { "${Templates.label(it.label)} ${pct(it.score)}" }
        val verdict = when {
            best.score > 0.75f -> "Nailed it."
            best.score > 0.5f -> "Probably."
            best.score > 0.3f -> "Squinting…"
            else -> "Wild guess, honestly."
        }
        status.text = "Read: ${Templates.label(best.label)} (${pct(best.score)}). $verdict\nAlso maybe: $runnersUp"
        holdButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    private fun type(c: Char) {
        when (c) {
            Templates.BACKSPACE -> if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
            else -> typed.append(c)
        }
        updateOutput()
    }

    private fun fail(message: String) {
        status.text = message
        holdButton.performHapticFeedback(HapticFeedbackConstants.REJECT)
    }

    private fun pct(score: Float) = "${(score * 100).toInt()}%"

    private fun updateOutput() {
        output.text = "$typed▌"
    }

    // ---------------------------------------------------------------- modes & menus

    private fun toggleMode() {
        tracer.mode = if (tracer.mode == MotionTracer.Mode.ACCEL) MotionTracer.Mode.GYRO else MotionTracer.Mode.ACCEL
        prefs.edit().putString("mode", tracer.mode.name).apply()
        updateModeButton()
        status.text = hintFor(tracer.mode)
    }

    private fun updateModeButton() {
        modeButton.text = when (tracer.mode) {
            MotionTracer.Mode.ACCEL -> "Mode: Accelerometer"
            MotionTracer.Mode.GYRO -> "Mode: Gyro (cheat)"
        }
    }

    private fun hintFor(mode: MotionTracer.Mode) = when (mode) {
        MotionTracer.Mode.ACCEL ->
            "Accelerometer mode: hold the phone upright, screen facing you, and move the WHOLE phone " +
                "through the air in the letter's shape without tilting it. Big, brisk strokes."
        MotionTracer.Mode.GYRO ->
            "Gyro mode: aim the back camera at a wall like a laser pointer and draw the letter by pointing."
    }

    private fun showCheatSheet() {
        val grid = GridLayout(this).apply { columnCount = 4 }
        for ((c, pts) in Templates.shapes(leadIn)) {
            val sv = StrokeView(this).apply {
                points = pts
                caption = Templates.label(c)
                strokeWidthDp = 3f
            }
            grid.addView(sv, GridLayout.LayoutParams().apply {
                width = 70.dp
                height = 84.dp
                setMargins(3.dp, 3.dp, 3.dp, 3.dp)
            })
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 8.dp, 16.dp, 8.dp)
            addView(TextView(this@MainActivity).apply {
                text = "Start at the green dot and draw in one stroke. Direction matters!\n" +
                    "If a letter never works, use Teach mode to record your own version."
                setPadding(0, 0, 0, 8.dp)
            })
            addView(grid)
        }
        AlertDialog.Builder(this)
            .setTitle("How to shake each letter")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Got it", null)
            .show()
    }

    private fun copyText() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("ShakeSpeare", typed.toString()))
        Toast.makeText(this, "Copied your masterpiece", Toast.LENGTH_SHORT).show()
    }

    private fun confirmForget() {
        AlertDialog.Builder(this)
            .setMessage("Forget all ${userTemplates.size} taught samples?")
            .setPositiveButton("Forget") { _, _ ->
                userTemplates.clear()
                saveUserTemplates()
                status.text = "Forgot everything you taught me."
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- persistence

    private fun saveUserTemplates() {
        val arr = JSONArray()
        for (t in userTemplates) {
            val pts = JSONArray()
            for (p in t.points) { pts.put(p.x.toDouble()); pts.put(p.y.toDouble()) }
            val o = JSONObject().put("l", t.label.toString()).put("p", pts)
            t.signal?.let { sig ->
                val sa = JSONArray()
                for (p in sig) { sa.put(p.x.toDouble()); sa.put(p.y.toDouble()) }
                o.put("s", sa).put("m", t.mode)
            }
            arr.put(o)
        }
        prefs.edit().putString("taught", arr.toString()).apply()
    }

    private fun loadUserTemplates() {
        val json = prefs.getString("taught", null) ?: return
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pts = readPts(o.getJSONArray("p"))
                val sig = o.optJSONArray("s")?.let { readPts(it) }
                userTemplates += Recognizer.Template(
                    o.getString("l")[0], pts, userMade = true, signal = sig, mode = o.optString("m").ifEmpty { null },
                )
            }
        }
    }

    private fun readPts(a: JSONArray) =
        (0 until a.length() / 2).map { Pt(a.getDouble(2 * it).toFloat(), a.getDouble(2 * it + 1).toFloat()) }

    companion object {
        private const val HOLD_TEXT = "HOLD to draw a letter\n(or hold volume-down)"
    }
}
