package com.corepack.pet

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.corepack.pet.agent.ScreenGuard

/**
 * The pet's eye. It lists what is on screen; PhoneActions uses it to go back, go home, scroll and open apps.
 * Android only starts it after the user switches it on in Settings > Accessibility.
 */
class ScreenService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    /** A real picture of the screen (Android 11+), or null. Secure windows, like banking apps, come out black. */
    fun shot(): android.graphics.Bitmap? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        val wait = java.util.concurrent.CountDownLatch(1)
        var bitmap: android.graphics.Bitmap? = null
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, java.util.concurrent.Executors.newSingleThreadExecutor(),
            object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    bitmap = android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    result.hardwareBuffer.close()
                    wait.countDown()
                }
                override fun onFailure(errorCode: Int) { wait.countDown() }
            })
        wait.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return bitmap
    }

    /** The screen as text: the app, then one line per visible text, button or field. */
    fun readScreen(): String {
        val root = targetRoot() ?: return "error: nothing readable is on screen right now"
        // Banking, wallets, password managers and authenticators are never read.
        ScreenGuard.blockedReason(root.packageName?.toString())?.let { return "error: $it" }
        val m = resources.displayMetrics
        val out = StringBuilder("App: ${root.packageName}\nScreen: ${m.widthPixels}x${m.heightPixels}\n")
        val count = intArrayOf(0)
        walk(root, out, count)
        if (count[0] >= MAX_NODES || out.length >= MAX_CHARS) out.append("(cut off: the screen has more)\n")
        return out.toString()
    }

    /** The app under the pet: the top app window that is not our own chat sheet. */
    fun targetRoot(): AccessibilityNodeInfo? {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.sortedByDescending { it.layer }
        for (w in apps) {
            val r = w.root ?: continue
            if (r.packageName?.toString() != packageName) return r
        }
        return rootInActiveWindow
    }

    private fun walk(node: AccessibilityNodeInfo, out: StringBuilder, count: IntArray) {
        if (count[0] >= MAX_NODES || out.length >= MAX_CHARS) return
        if (!node.isVisibleToUser) return
        // Card numbers and one-time codes are hidden before the text leaves this class.
        val text = if (node.isPassword) "(password hidden)" else ScreenGuard.redact(node.text?.toString()?.trim().orEmpty())
        val desc = ScreenGuard.redact(node.contentDescription?.toString()?.trim().orEmpty())
        val hint = if (node.isEditable && text.isEmpty()) node.hintText?.toString()?.trim().orEmpty() else ""
        if (text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() || node.isClickable || node.isEditable || node.isCheckable) {
            count[0]++
            val r = Rect().also { node.getBoundsInScreen(it) }
            val flags = buildList {
                if (node.isClickable) add("tap")
                if (node.isEditable) add("edit")
                if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
                if (node.isScrollable) add("scroll")
                if (node.isSelected) add("selected")
            }
            out.append('[').append(count[0]).append("] ")
                .append(node.className?.toString()?.substringAfterLast('.') ?: "View")
            if (text.isNotEmpty()) out.append(" \"").append(text.take(120)).append('"')
            if (desc.isNotEmpty() && desc != text) out.append(" {").append(desc.take(80)).append('}')
            if (hint.isNotEmpty()) out.append(" hint:").append(hint.take(60))
            if (flags.isNotEmpty()) out.append(" (").append(flags.joinToString(",")).append(')')
            out.append(" @").append(r.centerX()).append(',').append(r.centerY()).append('\n')
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, out, count) }
    }

    companion object {
        @Volatile var instance: ScreenService? = null
        private const val MAX_NODES = 120
        private const val MAX_CHARS = 6000
    }
}
