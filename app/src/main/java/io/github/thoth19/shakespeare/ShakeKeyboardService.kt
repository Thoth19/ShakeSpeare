package io.github.thoth19.shakespeare

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * ShakeSpeare as a system keyboard: hold the big pad (or volume-down), shake a letter, let go.
 * Uses the letters taught in the app. Nothing typed here is logged.
 */
class ShakeKeyboardService : InputMethodService() {

    private enum class Caps { OFF, ONCE, LOCK }

    private lateinit var engine: ShakeEngine
    private lateinit var tracer: MotionTracer
    private lateinit var status: TextView
    private lateinit var traceView: StrokeView
    private lateinit var holdButton: Button
    private lateinit var capsButton: Button
    private var gestureActive = false
    private var caps = Caps.OFF

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    override fun onCreate() {
        super.onCreate()
        engine = ShakeEngine(this)
        tracer = MotionTracer(this) { live -> if (::traceView.isInitialized) traceView.points = live }
        tracer.logging = false
    }

    override fun onEvaluateFullscreenMode() = false // never take over the whole screen in landscape

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFE8EAF0.toInt())
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val nav = insets.getInsets(WindowInsets.Type.navigationBars())
            v.setPadding(6.dp + nav.left, 6.dp, 6.dp + nav.right, 6.dp + nav.bottom)
            insets
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        traceView = StrokeView(this).apply { strokeWidthDp = 2.5f }
        top.addView(traceView, LinearLayout.LayoutParams(52.dp, 52.dp))
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF333333.toInt())
            maxLines = 2
            setPadding(8.dp, 0, 0, 0)
        }
        top.addView(status, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
        root.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, 52.dp))

        holdButton = Button(this).apply {
            text = HOLD_TEXT
            textSize = 18f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
        }
        setUpHoldButton(holdButton)
        root.addView(holdButton, LinearLayout.LayoutParams(MATCH_PARENT, 130.dp).apply { topMargin = 4.dp })

        val keys = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        keys.addView(key("🌐") { switchKeyboard() }.apply {
            setOnLongClickListener { getSystemService(InputMethodManager::class.java).showInputMethodPicker(); true }
        }, LinearLayout.LayoutParams(0, 52.dp, 1f))
        capsButton = key("⇧") { cycleCaps() }
        keys.addView(capsButton, LinearLayout.LayoutParams(0, 52.dp, 1f))
        keys.addView(key("space") { commit(" ") }, LinearLayout.LayoutParams(0, 52.dp, 3f))
        keys.addView(key("⌫") { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }, LinearLayout.LayoutParams(0, 52.dp, 1f))
        keys.addView(key("⏎") { enter() }, LinearLayout.LayoutParams(0, 52.dp, 1f))
        root.addView(keys)

        updateCaps()
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        engine.reload() // pick up anything newly taught in the app
        engine.applyTo(tracer)
        tracer.startListening()
        val n = engine.taughtTotal(engine.mode)
        status.text = if (n == 0) "No letters taught yet: guessing from built-in shapes (badly). Teach some in the ShakeSpeare app!"
        else "Hold the pad and shake a letter."
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        tracer.stopListening()
        gestureActive = false
        if (::holdButton.isInitialized) holdButton.text = HOLD_TEXT
    }

    // Volume-down as a hold trigger while the keyboard is showing.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && isInputViewShown) {
            if (event.repeatCount == 0) beginGesture()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && isInputViewShown) {
            endGesture()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ---------------------------------------------------------------- gestures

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

    private fun beginGesture() {
        if (gestureActive || tracer.busy) return
        if (!tracer.start()) {
            status.text = "This phone has no sensor for that mode."
            return
        }
        gestureActive = true
        traceView.points = emptyList()
        holdButton.text = "✍ Shaking… let go when done"
        holdButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun endGesture() {
        if (!gestureActive) return
        gestureActive = false
        holdButton.text = "…"
        tracer.finish { g ->
            holdButton.text = HOLD_TEXT
            traceView.points = g.trace
            // Built-in shapes are a poor guess, so only fall back to them if nothing has been taught.
            when (val o = engine.recognize(g, fallback = engine.taughtTotal(g.mode) == 0)) {
                is ShakeEngine.Outcome.Typed -> {
                    when (o.char) {
                        Templates.BACKSPACE -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                        Templates.SPACE -> commit(" ")
                        else -> {
                            commit(if (caps == Caps.OFF) o.char.lowercase() else o.char.uppercase())
                            if (caps == Caps.ONCE) { caps = Caps.OFF; updateCaps() }
                        }
                    }
                    status.text = "${Templates.label(o.char)}  (${(o.score * 100).toInt()}%${if (o.fromTaught) "" else ", wild guess"})"
                    holdButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
                is ShakeEngine.Outcome.Failed -> {
                    status.text = o.message
                    holdButton.performHapticFeedback(HapticFeedbackConstants.REJECT)
                }
                is ShakeEngine.Outcome.Learned -> Unit
            }
        }
    }

    // ---------------------------------------------------------------- keys

    private fun key(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 16f
        isAllCaps = false
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onClick() }
    }

    private fun commit(text: String) {
        currentInputConnection?.commitText(text, 1)
    }

    private fun enter() {
        val ic = currentInputConnection ?: return
        val opts = currentInputEditorInfo?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        val useAction = (opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
            action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        if (useAction) ic.performEditorAction(action) else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
    }

    private fun cycleCaps() {
        caps = when (caps) { Caps.OFF -> Caps.ONCE; Caps.ONCE -> Caps.LOCK; Caps.LOCK -> Caps.OFF }
        updateCaps()
    }

    private fun updateCaps() {
        capsButton.text = when (caps) { Caps.OFF -> "⇧"; Caps.ONCE -> "⬆"; Caps.LOCK -> "⇪" }
    }

    private fun switchKeyboard() {
        if (!switchToNextInputMethod(false)) {
            getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        }
    }

    companion object {
        private const val HOLD_TEXT = "HOLD & SHAKE a letter\n(or hold volume-down)"
    }
}
