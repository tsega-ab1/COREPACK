package com.corepack.pet

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.Toast
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class FreefallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("freefall", MODE_PRIVATE)
        val token = EditText(this).apply { hint = "Pairing token"; setText(prefs.getString("token", "")) }
        val task = EditText(this).apply { hint = "Task" }
        val out = TextView(this).apply { setTextIsSelectable(true); text = FreefallClient.log }
        val real = CheckBox(this).apply { text = "Run for real (off: only show the steps)" }
        val ask = CheckBox(this).apply {
            text = "Ask before send, delete, pay or other risky steps"
            isChecked = prefs.getBoolean("ask_risky", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("ask_risky", on).apply() }
        }
        val run = Button(this).apply {
            text = "Send to Freefall"
            setOnClickListener {
                val key = token.text.toString().trim()
                val wanted = task.text.toString().trim()
                if (key.length < 32 || wanted.isEmpty()) {
                    out.text = "Enter the token and a task."
                } else {
                    prefs.edit().putString("token", key).apply()
                    // Leave our own screen so the app behind it is the one read.
                    moveTaskToBack(true)
                    postDelayed({ FreefallClient.run(wanted, key, real.isChecked) }, 1000)
                }
            }
        }
        val stop = Button(this).apply { text = "Stop"; setOnClickListener { FreefallClient.stop() } }
        val local = Button(this).apply {
            text = "Do it now (no Freefall)"
            setOnClickListener {
                val line = task.text.toString().trim()
                moveTaskToBack(true)
                postDelayed({
                    Thread {
                        val error = PhoneActions.run(line)
                        runOnUiThread { Toast.makeText(applicationContext, error ?: "Done", Toast.LENGTH_LONG).show() }
                    }.start()
                }, 1000)
            }
        }
        val note = TextView(this).apply { text = "Screen text is sent to your laptop and its AI provider." }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(32, 32, 32, 32)
            listOf(note, token, task, real, ask, run, local, stop).forEach { addView(it) }
            addView(ScrollView(context).apply { addView(out) })
        })
        FreefallClient.onLog = { out.text = FreefallClient.log }
    }

    override fun onDestroy() {
        FreefallClient.onLog = null
        super.onDestroy()
    }
}
