package com.corepack.pet

import android.accessibilityservice.AccessibilityService as A11y
import android.accessibilityservice.GestureDescription
import android.animation.ValueAnimator
import android.graphics.PathMeasure
import android.graphics.drawable.GradientDrawable
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.corepack.pet.agent.ScreenGuard
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Android hands for Freefall's command lines (click, drag, type, press ...).
 * Any feature can call run(). It blocks, so call it off the main thread.
 * Returns null on success, else why not.
 */
object PhoneActions {
    private val main = Handler(Looper.getMainLooper())
    private val risky = Regex("\\b(send|delete|remove|pay|buy|order|post|publish|submit|confirm|transfer|uninstall)\\b", RegexOption.IGNORE_CASE)
    private var pointer = 0f to 0f
    private var path: MutableList<Pair<Float, Float>>? = null // while the "mouse" is held

    /** scale: size of the image the coordinates refer to, relative to the screen. */
    fun run(line: String, scale: Float = 1f): String? {
        val s = ScreenService.instance ?: return "turn on the screen eye in Accessibility"
        val text = line.trim()
        val word = text.substringBefore(' ').lowercase()
        val verb = when (word) {
            "doubleclick", "double_click", "dblclick" -> "double"
            "rightclick", "right_click" -> "click"
            "mouse_move", "hover" -> "move"
            "key", "hotkey", "keypress" -> "press"
            "sleep" -> "wait"
            "write" -> "type"
            else -> word
        }
        var rest = text.substringAfter(' ', "").trim()
        if (word == "rightclick" || word == "right_click") rest += " right"
        val words = rest.split(Regex("[\\s,]+"))
        val n = words.mapNotNull { it.toFloatOrNull() }
        fun at(i: Int) = n[i] / scale to n[i + 1] / scale

        when (text.lowercase()) {
            "back", "go back" -> return global(s, A11y.GLOBAL_ACTION_BACK)
            "home", "go home" -> return global(s, A11y.GLOBAL_ACTION_HOME)
            "scroll down", "scroll up" -> {
                val m = s.resources.displayMetrics
                val x = m.widthPixels / 2f
                val top = m.heightPixels * 0.3f
                val bottom = m.heightPixels * 0.75f
                val down = text.endsWith("down", true)
                return blocked(s) ?: swipe(s, listOf(x to if (down) bottom else top, x to if (down) top else bottom), 300)
            }
        }
        if (verb == "wait") {
            Thread.sleep((n.firstOrNull() ?: 500f).toLong().coerceIn(0, 10_000))
            return null
        }
        // Notes to the user, not actions: nothing to do on a phone, and they must not count as failures.
        if (verb in setOf("done", "say", "note", "point", "inspect")) return null
        if (verb == "open") return open(s, rest.trim('"', '\''))
        if (verb == "press") return press(s, rest.lowercase())
        blocked(s)?.let { return it }
        return when (verb) {
            "move" -> if (n.size < 2) "move needs X Y" else {
                pointer = at(0); path?.add(pointer); glide(listOf(pointer), 250); Thread.sleep(250); null
            }
            "hold" -> if (words[0] != "mouse") "holding keys is not possible on a phone" else {
                path = mutableListOf(pointer); null
            }
            "release" -> {
                val p = path
                path = null
                if (p == null) null else swipe(s, p, 600)
            }
            "click", "double" -> if (n.size < 2) "$verb needs X Y" else {
                val p = at(0)
                pointer = p
                val long = "right" in words
                val times = if (verb == "double") 2 else n.getOrNull(2)?.toInt() ?: 1
                val label = labelAt(s, p)
                if (risky.containsMatchIn(label) && !approve("Tap \"${label.take(60)}\"?")) "you did not approve it"
                else (1..times.coerceIn(1, 3)).firstNotNullOfOrNull { swipe(s, listOf(p), if (long) 700 else 50) }
            }
            "drag" -> if (n.size < 4) "drag needs X1 Y1 X2 Y2" else swipe(s, listOf(at(0), at(2)), 500)
            // Positive DY means the content moves down, so the finger moves up.
            "scroll" -> if (n.size < 4) "scroll needs X Y DX DY" else {
                val (x, y) = at(0)
                val m = s.resources.displayMetrics
                val endX = (x - n[2] / scale).coerceIn(1f, m.widthPixels - 1f)
                val endY = (y - n[3] / scale).coerceIn(1f, m.heightPixels - 1f)
                swipe(s, listOf(x to y, endX to endY), 300)
            }
            "type" -> type(s, rest.removeSurrounding("\"").removeSurrounding("'"))
            else -> "not supported on a phone: $verb"
        }
    }

    private fun blocked(s: ScreenService): String? {
        val root = s.targetRoot() ?: return "nothing readable is on screen"
        return ScreenGuard.blockedReason(root.packageName?.toString())
    }

    private fun global(s: ScreenService, action: Int) =
        if (s.performGlobalAction(action)) null else "Android refused the action"

    private fun swipe(s: ScreenService, points: List<Pair<Float, Float>>, ms: Long): String? {
        val line = Path().apply {
            moveTo(points[0].first, points[0].second)
            points.drop(1).forEach { lineTo(it.first, it.second) }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(line, 0, ms)).build()
        // Show the pointer arriving, then let it follow the finger.
        glide(listOf(points[0]), 300)
        Thread.sleep(350)
        if (points.size > 1) glide(points, ms)
        val wait = CountDownLatch(1)
        var done = false
        val started = s.dispatchGesture(gesture, object : A11y.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { done = true; wait.countDown() }
            override fun onCancelled(g: GestureDescription?) { wait.countDown() }
        }, main)
        if (!started) return "gesture refused (switch the screen eye off and on)"
        wait.await(ms + 2000, TimeUnit.MILLISECONDS)
        Thread.sleep(150)
        return if (done) null else "gesture was cancelled"
    }

    /** Text of everything under a point, to spot buttons like Send or Delete. */
    private fun labelAt(s: ScreenService, p: Pair<Float, Float>): String {
        val out = StringBuilder()
        fun walk(node: Node) {
            val r = Rect().also { node.getBoundsInScreen(it) }
            if (node.isVisibleToUser && r.contains(p.first.toInt(), p.second.toInt())) {
                if (r.height() < s.resources.displayMetrics.heightPixels / 4) {
                    out.append(node.text ?: "").append(' ').append(node.contentDescription ?: "").append(' ')
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it) }
        }
        s.targetRoot()?.let { walk(it) }
        return out.toString().trim()
    }

    private fun field(s: ScreenService): Node? = s.targetRoot()?.findFocus(Node.FOCUS_INPUT)

    private fun current(node: Node) = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()

    private fun setText(node: Node, value: String) = if (node.performAction(Node.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })) null
    else "the field did not accept text"

    /** Freefall writes text like a program string: \\n for a new line, \\" for a quote. */
    private fun unescape(raw: String) = raw.replace("\\n", "\n").replace("\\t", " ").replace("\\\"", "\"").replace("\\\\", "\\")

    private fun type(s: ScreenService, raw: String): String? {
        val value = unescape(raw)
        val node = field(s) ?: return "tap a text field first"
        if (node.isPassword) return "passwords are never typed"
        val enter = value.endsWith("\n")
        val typed = value.trimEnd('\n')
        if (typed.isNotEmpty()) {
            val old = current(node)
            val from = node.textSelectionStart.let { if (it in 0..old.length) it else old.length }
            val to = node.textSelectionEnd.let { if (it in from..old.length) it else from }
            setText(node, old.substring(0, from) + typed + old.substring(to))?.let { return it }
        }
        if (!enter) return null
        Thread.sleep(300)
        return press(s, "enter") // Search boxes just go; anywhere else asks you first.
    }

    private fun press(s: ScreenService, keys: String): String? {
        when (keys) {
            "escape", "esc", "alt+left" -> return global(s, A11y.GLOBAL_ACTION_BACK)
            "super", "meta", "cmd", "win", "home" -> return global(s, A11y.GLOBAL_ACTION_HOME)
            "alt+tab" -> return global(s, A11y.GLOBAL_ACTION_RECENTS)
        }
        blocked(s)?.let { return it }
        val node = field(s) ?: return "no text field is focused for $keys"
        fun act(id: Int) = if (node.performAction(id)) null else "the field refused $keys"
        return when (keys) {
            "enter", "return" -> when {
                android.os.Build.VERSION.SDK_INT < 30 -> "enter needs Android 11"
                !isSearchBox(node) && !approve("Press Enter? It may send or submit.") -> "you did not approve it"
                else -> act(Node.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            "backspace" -> if (node.isPassword) "passwords are never edited" else setText(node, current(node).dropLast(1))
            "ctrl+a" -> if (node.performAction(Node.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(Node.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(Node.ACTION_ARGUMENT_SELECTION_END_INT, current(node).length)
                })) null else "could not select all"
            "ctrl+c" -> act(Node.ACTION_COPY)
            "ctrl+x" -> act(Node.ACTION_CUT)
            "ctrl+v" -> act(Node.ACTION_PASTE)
            else -> "no phone equivalent for $keys"
        }
    }

    private fun isSearchBox(node: Node): Boolean {
        val label = listOf(node.hintText, node.contentDescription, node.viewIdResourceName, node.text, node.className)
            .joinToString(" ").lowercase()
        return listOf("search", "find", "query", "address", "url").any { it in label }
    }

    private fun open(s: ScreenService, name: String): String? {
        val pm = s.packageManager
        val intent = if (Regex("^(https?://|mailto:).*").matches(name)) {
            Intent(Intent.ACTION_VIEW, Uri.parse(name))
        } else {
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
            val found = apps.filter { it.first.equals(name, true) }
                .ifEmpty { apps.filter { it.first.startsWith(name, true) } }
            if (found.size != 1) return if (found.isEmpty()) "no app called $name" else "several apps match $name"
            ScreenGuard.blockedReason(found[0].second)?.let { return it }
            pm.getLaunchIntentForPackage(found[0].second) ?: return "that app cannot be opened"
        }
        val failure = runCatching { s.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.exceptionOrNull()
        Thread.sleep(1500) // Let the app's window appear before the next look at the screen.
        return failure?.message
    }

    // ---- What floats over other apps ----

    private var cursor: View? = null
    private var cursorAt: WindowManager.LayoutParams? = null
    private var motion: ValueAnimator? = null
    private val hideCursor = Runnable { cursor?.let { remove(it) }; cursor = null }

    /** A dot that moves along the points. Touches pass straight through it. */
    private fun glide(points: List<Pair<Float, Float>>, ms: Long) = main.post {
        val s = ScreenService.instance ?: return@post
        val wm = s.getSystemService(A11y.WINDOW_SERVICE) as WindowManager
        val size = (28 * s.resources.displayMetrics.density).toInt()
        main.removeCallbacks(hideCursor)
        motion?.cancel()
        if (cursor == null) {
            val dot = View(s).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(190, 0, 115, 220))
                    setStroke(size / 8, Color.WHITE)
                }
            }
            val params = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = s.resources.displayMetrics.widthPixels / 2
                y = s.resources.displayMetrics.heightPixels / 2
            }
            wm.addView(dot, params)
            cursor = dot
            cursorAt = params
        }
        val dot = cursor ?: return@post
        val params = cursorAt ?: return@post
        val line = Path().apply {
            // A single point means: travel there from where the dot is now.
            if (points.size == 1) moveTo(params.x + size / 2f, params.y + size / 2f)
            else moveTo(points[0].first, points[0].second)
            points.drop(if (points.size == 1) 0 else 1).forEach { lineTo(it.first, it.second) }
        }
        val measure = PathMeasure(line, false)
        val here = FloatArray(2)
        motion = ValueAnimator.ofFloat(0f, measure.length).apply {
            duration = ms
            addUpdateListener {
                if (cursor === dot) {
                    measure.getPosTan(it.animatedValue as Float, here, null)
                    params.x = here[0].toInt() - size / 2
                    params.y = here[1].toInt() - size / 2
                    wm.updateViewLayout(dot, params)
                }
            }
            start()
        }
        main.postDelayed(hideCursor, ms + 4000)
    }

    private var stopView: View? = null

    private fun overlay(view: View, where: Int): Boolean {
        val s = ScreenService.instance ?: return false
        val params = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = where }
        (s.getSystemService(A11y.WINDOW_SERVICE) as WindowManager).addView(view, params)
        return true
    }

    private fun remove(view: View) {
        val s = ScreenService.instance ?: return
        runCatching { (s.getSystemService(A11y.WINDOW_SERVICE) as WindowManager).removeView(view) }
    }

    fun showStop(onStop: () -> Unit) = main.post {
        val s = ScreenService.instance
        if (s != null && stopView == null) {
            val button = Button(s).apply { text = "STOP"; setOnClickListener { onStop() } }
            if (overlay(button, Gravity.BOTTOM or Gravity.START)) stopView = button
        }
    }

    fun hideStop() = main.post { stopView?.let { remove(it) }; stopView = null }

    /** The switch on the Freefall screen. Off means nothing is ever asked. */
    private fun asking() = ScreenService.instance?.getSharedPreferences("freefall", android.content.Context.MODE_PRIVATE)
        ?.getBoolean("ask_risky", true) ?: true

    /** Asks on screen. No answer within 25 seconds means no. */
    fun approve(question: String): Boolean {
        if (!asking()) return true
        val wait = CountDownLatch(1)
        var yes = false
        var box: View? = null
        main.post {
            val s = ScreenService.instance ?: return@post wait.countDown()
            fun button(label: String, value: Boolean) =
                Button(s).apply { text = label; setOnClickListener { yes = value; wait.countDown() } }
            val view = LinearLayout(s).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(48, 48, 48, 48)
                addView(TextView(s).apply { text = question; textSize = 18f; setTextColor(Color.BLACK) })
                addView(button("Approve", true))
                addView(button("Deny", false))
            }
            if (overlay(view, Gravity.CENTER)) box = view
        }
        wait.await(25, TimeUnit.SECONDS)
        main.post { box?.let { remove(it) } }
        Thread.sleep(300)
        return yes
    }
}
