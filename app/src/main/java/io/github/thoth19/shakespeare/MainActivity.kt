package io.github.thoth19.shakespeare

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import kotlin.math.roundToInt

/** The trainer / playground: teach letters, test them, and set up the keyboard. */
class MainActivity : Activity() {

    private lateinit var engine: ShakeEngine
    private lateinit var tracer: MotionTracer
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var traceView: StrokeView
    private lateinit var holdButton: Button
    private lateinit var modeButton: Button
    private lateinit var forgetButton: Button
    private lateinit var teachSpinner: Spinner
    private lateinit var teachAdapter: ArrayAdapter<String>

    private val typed = StringBuilder()
    private var gestureActive = false

    /** Spinner entries: null = typing mode, otherwise the character being taught. */
    private val teachChoices: List<Char?> =
        listOf<Char?>(null) + ('A'..'Z').toList() + listOf(Templates.SPACE, Templates.BACKSPACE)

    private val teaching get() = teachChoices[teachSpinner.selectedItemPosition]

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = ShakeEngine(this).apply { logging = true }
        tracer = MotionTracer(this) { live -> traceView.points = live }
        engine.applyTo(tracer)
        setContentView(buildUi())
        updateModeButton()
        updateOutput()
        status.text = hintFor(tracer.mode)
        if (!tracer.hasSensor(MotionTracer.Mode.ACCEL)) status.text = "No linear-acceleration sensor found 😢"
    }

    override fun onResume() {
        super.onResume()
        engine.reload()
        refreshTeachLabels()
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
        teachAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, mutableListOf<String>())
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        teachSpinner = Spinner(this).apply {
            adapter = teachAdapter
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = updateForgetButton()
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            }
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
                override fun onStopTrackingTouch(sb: SeekBar) { engine.deadZone = tracer.deadZone }
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        filterRow.addView(CheckBox(this).apply {
            text = "Start from center"
            textSize = 13f
            isChecked = engine.leadIn
            setOnCheckedChangeListener { _, checked ->
                engine.leadIn = checked
                status.text = if (checked) "Built-in shapes start with a stroke from the center out to the letter's starting point (see Cheat sheet)."
                else "Built-in shapes start right at the letter's starting point (see Cheat sheet)."
            }
        })
        root.addView(filterRow)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(smallButton("Cheat sheet") { showCheatSheet() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(smallButton("Clear") { typed.clear(); updateOutput() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        forgetButton = smallButton("Forget all") { confirmForget() }
        row2.addView(forgetButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(smallButton("⌨ Keyboard") { showKeyboardSetup() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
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

    /** Dropdown labels show how many samples each letter has in the current mode. */
    private fun refreshTeachLabels() {
        val keep = teachSpinner.selectedItemPosition.coerceAtLeast(0)
        teachAdapter.clear()
        teachAdapter.addAll(teachChoices.map { c ->
            if (c == null) "✍ Typing (${engine.taughtTotal(tracer.mode)} taught)"
            else {
                val n = engine.taughtCount(c, tracer.mode)
                "Teach: ${Templates.label(c)}" + if (n > 0) "  ($n)" else ""
            }
        })
        teachSpinner.setSelection(keep)
        updateForgetButton()
    }

    private fun updateForgetButton() {
        val c = teaching
        forgetButton.text = if (c == null) "Forget all" else "Forget ${Templates.label(c).substringBefore(' ')}"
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
        val c = teaching
        val outcome = if (c != null) engine.teach(c, g) else engine.recognize(g, fallback = true)
        when (outcome) {
            is ShakeEngine.Outcome.Learned -> {
                status.text = "Learned ${Templates.label(outcome.char)} (sample #${outcome.count} for this mode). " +
                    "3 samples per letter works well. Switch back to ✍ Typing when done."
                refreshTeachLabels()
                holdButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            }
            is ShakeEngine.Outcome.Typed -> {
                when (outcome.char) {
                    Templates.BACKSPACE -> if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
                    else -> typed.append(outcome.char)
                }
                updateOutput()
                status.text = if (outcome.fromTaught) {
                    "Read: ${Templates.label(outcome.char)} (${pct(outcome.score)}), matched your taught samples."
                } else {
                    val verdict = when {
                        outcome.score > 0.75f -> "Nailed it?"
                        outcome.score > 0.5f -> "Probably."
                        else -> "Wild guess, honestly."
                    }
                    "Read: ${Templates.label(outcome.char)} (${pct(outcome.score)}) from the built-in shapes. $verdict\n" +
                        "Also maybe: " + outcome.runnersUp.joinToString("  ") { "${Templates.label(it.label)} ${pct(it.score)}" }
                }
                holdButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            }
            is ShakeEngine.Outcome.Failed -> {
                status.text = outcome.message
                holdButton.performHapticFeedback(HapticFeedbackConstants.REJECT)
            }
        }
    }

    private fun pct(score: Float) = "${(score * 100).toInt()}%"

    private fun updateOutput() {
        output.text = "$typed▌"
    }

    // ---------------------------------------------------------------- modes & menus

    private fun toggleMode() {
        tracer.mode = if (tracer.mode == MotionTracer.Mode.ACCEL) MotionTracer.Mode.GYRO else MotionTracer.Mode.ACCEL
        engine.mode = tracer.mode
        updateModeButton()
        refreshTeachLabels()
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
                "through the air in the letter's shape. Teach each letter 3 times for best results."
        MotionTracer.Mode.GYRO ->
            "Gyro mode: aim the back camera at a wall like a laser pointer and draw the letter by pointing."
    }

    private fun showKeyboardSetup() {
        AlertDialog.Builder(this)
            .setTitle("Use ShakeSpeare as a keyboard")
            .setMessage(
                "1. Tap \"Open settings\" and turn on ShakeSpeare.\n" +
                    "2. In any text box, tap the keyboard icon in the navigation bar (or \"Switch keyboard\" here) and pick ShakeSpeare.\n\n" +
                    "The keyboard types letters you've taught here (in the current mode). Use 🌐 on it to switch back.\n\n" +
                    "Android will warn that a keyboard can collect what you type. ShakeSpeare has no internet " +
                    "access and the keyboard doesn't log anything."
            )
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            .setNeutralButton("Switch keyboard") { _, _ -> getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showCheatSheet() {
        val grid = GridLayout(this).apply { columnCount = 4 }
        for ((c, pts) in Templates.shapes(engine.leadIn)) {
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
                text = "Built-in shapes, used for letters you haven't taught. Start at the green dot.\n" +
                    "Taught letters can be drawn however you like, as long as you're consistent."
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

    private fun confirmForget() {
        val c = teaching
        val what = if (c == null) "ALL taught samples (every letter, both modes)"
        else "the ${engine.taughtCount(c, tracer.mode)} taught samples of ${Templates.label(c)} in this mode"
        AlertDialog.Builder(this)
            .setMessage("Forget $what?")
            .setPositiveButton("Forget") { _, _ ->
                val n = engine.forget(c, tracer.mode)
                status.text = "Forgot $n sample(s)."
                refreshTeachLabels()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        private const val HOLD_TEXT = "HOLD to draw a letter\n(or hold volume-down)"
    }
}
