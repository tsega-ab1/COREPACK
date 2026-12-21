package com.corepack.pet

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityService
import com.corepack.pet.agent.ScreenGuard

/** Something the phone can do. Any feature can build one and call PhoneActions.run. */
sealed class PhoneAction {
    data class Open(val app: String) : PhoneAction()
    data class Scroll(val down: Boolean) : PhoneAction()
    object Back : PhoneAction()
    object Home : PhoneAction()

    companion object {
        /** Reads typed words and Freefall's command lines. Null: not supported. */
        fun parse(line: String): PhoneAction? {
            val s = line.trim()
            val low = s.lowercase()
            if (low == "back" || low == "go back" || low == "press alt+left") return Back
            if (low == "home" || low == "go home") return Home
            if (low == "scroll down") return Scroll(true)
            if (low == "scroll up") return Scroll(false)
            // Freefall: scroll X Y DX DY, where a positive DY goes down.
            Regex("scroll -?\\d+ -?\\d+ -?\\d+ (-?\\d+)").matchEntire(low)?.let {
                val dy = it.groupValues[1].toInt()
                return if (dy == 0) null else Scroll(dy > 0)
            }
            return Regex("open\\s+\"?([^\"]+?)\"?", RegexOption.IGNORE_CASE).matchEntire(s)
                ?.let { Open(it.groupValues[1]) }
        }
    }
}

object PhoneActions {
    /** Does one action. Returns null on success, else why not. */
    fun run(action: PhoneAction): String? {
        val service = ScreenService.instance ?: return "turn on the screen eye in Accessibility"
        if (action == PhoneAction.Home) return ok(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
        if (action is PhoneAction.Open) return open(service, action.app)
        // Back and scroll touch the app in front, so blocked apps stay untouched.
        val root = service.targetRoot() ?: return "nothing readable is on screen"
        ScreenGuard.blockedReason(root.packageName?.toString())?.let { return it }
        return when (action) {
            is PhoneAction.Scroll -> {
                val node = scrollable(root) ?: return "nothing here can scroll"
                ok(node.performAction(
                    if (action.down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
            }
            else -> ok(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        }
    }

    private fun ok(done: Boolean) = if (done) null else "Android refused the action"

    private fun open(service: ScreenService, name: String): String? {
        val pm = service.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
        val matches = apps.filter { it.first.equals(name, true) }
            .ifEmpty { apps.filter { it.first.startsWith(name, true) } }
        if (matches.size != 1) return if (matches.isEmpty()) "no app called $name" else "several apps match $name"
        val pkg = matches[0].second
        ScreenGuard.blockedReason(pkg)?.let { return it }
        val launch = pm.getLaunchIntentForPackage(pkg) ?: return "that app cannot be opened"
        service.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return null
    }

    private fun scrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { c -> scrollable(c)?.let { return it } }
        return null
    }
}
