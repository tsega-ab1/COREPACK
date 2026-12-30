package com.corepack.pet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Client for `freefall serve`. Dry-run shows each step; real mode runs the ones PhoneActions supports. */
object FreefallClient {
    val log = StringBuilder()
    @Volatile var onLog: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient()
    private var socket: WebSocket? = null
    private var seq = 0
    @Volatile private var acting = false
    private var unreadable = 0
    private var onFinish: ((String) -> Unit)? = null
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun now() = SystemClock.elapsedRealtime() / 1000.0

    private fun say(line: String) {
        main.post { log.appendLine(line); onLog?.invoke() }
    }

    private fun hmac(token: String, text: String): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
        return m.doFinal(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun isRunning() = socket != null

    private fun finish(message: String) {
        say(message)
        val callback = onFinish
        onFinish = null
        callback?.invoke(message)
        stop()
    }

    fun stop() {
        main.removeCallbacksAndMessages(TICK)
        socket?.close(1000, "stopped")
        socket = null
        PhoneActions.hideStop()
    }

    fun run(task: String, token: String, real: Boolean, whenFinished: ((String) -> Unit)? = null) {
        stop()
        onFinish = whenFinished
        log.clear()
        seq = 0
        acting = real
        unreadable = 0
        say("Connecting...")
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val request = Request.Builder().url("ws://127.0.0.1:8765/v1/session").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val data = JSONObject()
                    .put("mode", if (real) "drive" else "dry-run")
                    .put("modes", JSONArray().put("dry-run").put("drive"))
                    .put("drive_consent", real)
                    .put("displays", JSONArray().put(JSONObject().put("id", 1)))
                    .put("platform", "android")
                    .put("app_notes", false)
                    .put("owner_nonce", nonce)
                    .put("owner_proof", hmac(token, "freefall owner app\n$nonce"))
                send(webSocket, "session.create", data)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== socket) return
                val event = JSONObject(text)
                val data = event.getJSONObject("data")
                when (val type = event.getString("type")) {
                    "session.created" -> {
                        // The server must prove it holds the token too, before it sees the screen.
                        if (data.optString("owner_proof") != hmac(token, "freefall owner brain\n$nonce")) {
                            say("Stopped: the server did not prove it knows the token.")
                            stop()
                            return
                        }
                        if (!sendFrame(webSocket)) return
                        send(webSocket, "input.text.append", JSONObject().put("text", task))
                        tick(webSocket)
                        if (real) PhoneActions.showStop { say("Stopped by you."); stop() }
                        say(if (real) "Task sent (REAL)." else "Task sent (dry-run).")
                    }
                    "computer.commands" -> worker.execute {
                        val commands = data.getJSONArray("cmds")
                        val results = JSONArray()
                        for (i in 0 until commands.length()) {
                            if (webSocket !== socket) return@execute // Stopped.
                            val c = commands.getJSONObject(i)
                            val line = c.getString("line")
                            val error = if (!real) null else
                                runCatching { PhoneActions.run(line, 0.5f) }.getOrElse { it.toString() }
                            say(if (!real) "Would do: $line" else if (error == null) "Did: $line" else "Could not: $line ($error)")
                            val result = JSONObject().put("cmd_id", c.getString("cmd_id"))
                                .put("ok", error == null).put("at", now())
                            if (error != null) result.put("error", error)
                            results.put(result)
                        }
                        send(webSocket, "computer.command.results", JSONObject().put("results", results))
                    }
                    "confirm.request" -> worker.execute {
                        val summary = data.optString("summary")
                        // "Focused element unknown" is Freefall being careful about every keystroke: routine, never asked.
                        val yes = real && (summary.contains("the focused element is unknown") || PhoneActions.approve("Allow: $summary"))
                        say(if (yes) "Approved." else "Refused.")
                        send(webSocket, "confirm.reply",
                            JSONObject().put("confirm_id", data.getString("confirm_id")).put("approved", yes))
                    }
                    "task.updated" -> {
                        val state = data.optString("state")
                        val notes = data.optJSONArray("notes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                        if (state == "active") say("Working on: ${data.optString("title")}")
                        else finish((if (state == "done") "Finished: " else "Stopped ($state): ") + data.optString("title") + notes.lastOrNull()?.let { " - $it" }.orEmpty())
                    }
                    "error" -> say("Problem: ${data.optString("message")}".take(300))
                    else -> say("$type $data".take(300))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === socket) finish("The connection closed: $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === socket) finish("I could not reach the Freefall brain on your PC (${t.message}). Is it running and the USB cable connected?")
            }
        })
    }

    private fun send(ws: WebSocket, type: String, data: JSONObject) {
        ws.send(JSONObject().put("type", type).put("data", data).toString())
    }

    /** A fresh frame each second, for ten minutes at most. */
    private fun tick(ws: WebSocket, left: Int = 600) {
        main.postAtTime({
            if (ws === socket && left > 0 && sendFrame(ws)) tick(ws, left - 1) else if (ws === socket) stop()
        }, TICK, SystemClock.uptimeMillis() + 1000)
    }

    /** Draws the filtered screen text where it sits. No real pixels leave the phone. */
    private fun sendFrame(ws: WebSocket): Boolean {
        val service = ScreenService.instance
        val screen = service?.readScreen() ?: "error: turn on the screen eye in Accessibility"
        if (screen.startsWith("error:")) {
            if (service == null) { finish("Screen access is off. Turn CorePack Pet on in Accessibility."); return false }
            // An app that is still opening is briefly unreadable. Wait; give up only after 20 seconds.
            if (++unreadable == 1 || unreadable % 5 == 0) say("Waiting: ${screen.removePrefix("error: ")}")
            if (unreadable > 20) { finish("I could not read the screen for 20 seconds, so I stopped. ($screen)"); return false }
            return true
        }
        unreadable = 0
        val size = Regex("Screen: (\\d+)x(\\d+)").find(screen)!!
        val (w, h) = size.destructured
        val scale = 0.5f
        // A real picture only while acting, and never on a screen that shows a password field.
        val photo = if (acting && "(password hidden)" !in screen) service?.shot() else null
        val bitmap = if (photo != null) {
            Bitmap.createScaledBitmap(photo, (w.toInt() * scale).toInt(), (h.toInt() * scale).toInt(), true)
        } else Bitmap.createBitmap((w.toInt() * scale).toInt(), (h.toInt() * scale).toInt(), Bitmap.Config.ARGB_8888)
        if (photo == null) {
            // No picture: draw the filtered screen text where it sits.
            val canvas = Canvas(bitmap).apply { drawColor(Color.WHITE) }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f; color = Color.BLACK }
            for (line in screen.lines()) {
                val at = Regex("^(.*) @(-?\\d+),(-?\\d+)$").find(line) ?: continue
                val (label, x, y) = at.destructured
                canvas.drawText(label, maxOf(0f, x.toInt() * scale - paint.measureText(label) / 2), y.toInt() * scale, paint)
            }
        } else photo.recycle()
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        bitmap.recycle()
        val number = ++seq
        val packet = ByteBuffer.allocate(13 + jpeg.size).put(1).putDouble(now()).putInt(number).put(jpeg).array()
        ws.send(packet.toByteString())
        send(ws, "media.frame.meta", JSONObject().put("seq", number).put("display", 1).put("scale", scale.toDouble()))
        return true
    }

    private val TICK = Any()
}
