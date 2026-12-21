package com.corepack.pet

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import com.corepack.pet.agent.Capability
import com.corepack.pet.agent.TimeParse
import java.time.ZoneId
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        fun text(t: String, size: Float = 14f): TextView = TextView(this).apply {
            text = t
            textSize = size
            setPadding(0, dp(10), 0, dp(2))
        }

        fun button(t: String, onClick: () -> Unit): Button = Button(this).apply {
            text = t
            setOnClickListener { onClick() }
        }

        val url = EditText(this).apply {
            setSingleLine()
            setText(Prefs.baseUrl(this@MainActivity))
        }
        val token = EditText(this).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Prefs.token(this@MainActivity))
            hint = "invite code (or the token from: corepack gateway token)"
        }
        val ownKey = EditText(this).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Prefs.apiKey(this@MainActivity))
            hint = "optional: your own Gemini or Grok API key"
        }
        val modelName = EditText(this).apply {
            setSingleLine()
            setText(Prefs.model(this@MainActivity))
            hint = "optional: model name for your key"
        }
        var provider = Prefs.provider(this)
        val providerButton = Button(this)
        fun showProvider() {
            providerButton.text = "Engine for your key: " + (if (provider == "xai") "xAI Grok" else "Google Gemini") + " (tap to change)"
        }
        providerButton.setOnClickListener {
            provider = if (provider == "xai") "gemini" else "xai"
            showProvider()
        }
        showProvider()
        status = text(
            if (Prefs.baseUrl(this).startsWith("https://")) {
                "Enter your invite code, then tap Save and test connection."
            } else {
                "Start the gateway on the PC first: corepack gateway start"
            }
        )

        col.addView(text("CorePack Pet", 22f))
        col.addView(status)
        col.addView(text("Gateway URL"))
        col.addView(url)
        col.addView(text("Invite code / token"))
        col.addView(token)
        col.addView(text("Your own API key (optional). Leave it empty to use the shared test key, which has a daily limit. Your key is sent only with your own messages and is never saved on the server."))
        col.addView(ownKey)
        col.addView(providerButton)
        col.addView(modelName)

        col.addView(button("Save and test connection") {
            val u = url.text.toString()
            val t = token.text.toString()
            Prefs.save(this, u, t)
            Prefs.saveEngine(this, provider, ownKey.text.toString(), modelName.text.toString())
            status.text = "Checking..."
            Thread {
                val result = EngineClient.probe(u, t)
                runOnUiThread { status.text = result }
            }.start()
        })
        col.addView(button("1. Allow drawing over other apps") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })
        col.addView(button("2. Start the pet") {
            if (!Settings.canDrawOverlays(this)) {
                status.text = "Allow drawing over other apps first."
            } else {
                startForegroundService(Intent(this, OverlayService::class.java))
                status.text = "Pet started. Drag it anywhere, tap it to chat."
            }
        })
        col.addView(button("Freefall dry-run") { startActivity(android.content.Intent(this, FreefallActivity::class.java)) })
        col.addView(button("Stop the pet") {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
            status.text = "Pet stopped."
        })
        col.addView(button("What the pet may do") {
            val caps = Capability.entries
            val on = PetStores.capabilities(this)
            val labels = caps.map { it.label + ": " + it.blurb }.toTypedArray()
            val checked = BooleanArray(caps.size) { caps[it] in on }
            AlertDialog.Builder(this)
                .setTitle("What the pet may do")
                .setMultiChoiceItems(labels, checked) { _, i, isOn -> PetStores.setCapability(this, caps[i], isOn) }
                .setPositiveButton("Done", null)
                .show()
        })
        col.addView(button("Reminders, tasks and notes") {
            val zone = ZoneId.systemDefault()
            val rem = PetStores.reminders(this).active()
            val tasks = PetStores.tasks(this).list(false)
            val notes = PetStores.notes(this).recent(5)
            val sb = StringBuilder()
            sb.append("Reminders\n")
            sb.append(if (rem.isEmpty()) "  none\n" else rem.joinToString("") { "  " + TimeParse.format(it.dueMs, zone) + " - " + it.text + "\n" })
            sb.append("\nTo-do\n")
            sb.append(if (tasks.isEmpty()) "  none\n" else tasks.joinToString("") { "  [ ] " + it.text + "\n" })
            sb.append("\nRecent notes\n")
            sb.append(if (notes.isEmpty()) "  none\n" else notes.joinToString("") { "  " + it.title + "\n" })
            AlertDialog.Builder(this).setTitle("On this phone").setMessage(sb.toString()).setPositiveButton("Close", null).show()
        })
        col.addView(button("Allow exact reminder times") {
            val alarms = getSystemService(AlarmManager::class.java)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                status.text = "Reminders can already go off at the exact minute."
            } else {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        })
        col.addView(button("What the pet remembers") {
            val facts = PetAgent.facts(this).all()
            val text = if (facts.isEmpty()) "Nothing saved yet." else facts.joinToString("\n") { "- $it" }
            AlertDialog.Builder(this)
                .setTitle("Memory")
                .setMessage(text)
                .setPositiveButton("Close", null)
                .setNegativeButton("Forget everything") { _, _ -> PetAgent.facts(this).clear() }
                .show()
        })
        col.addView(button("Open chat here") {
            startActivity(Intent(this, ChatActivity::class.java))
        })

        setContentView(ScrollView(this).apply { addView(col) })
    }
}
