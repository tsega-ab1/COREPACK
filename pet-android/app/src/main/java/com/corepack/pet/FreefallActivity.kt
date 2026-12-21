package com.corepack.pet

import android.app.Activity
import android.os.Bundle
import android.widget.Button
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
        val run = Button(this).apply {
            text = "Dry-run (switches away in 1s)"
            setOnClickListener {
                val key = token.text.toString().trim()
                val wanted = task.text.toString().trim()
                if (key.length < 32 || wanted.isEmpty()) {
                    out.text = "Enter the token and a task."
                } else {
                    prefs.edit().putString("token", key).apply()
                    // Leave our own screen so the app behind it is the one read.
                    moveTaskToBack(true)
                    postDelayed({ FreefallClient.run(wanted, key) }, 1000)
                }
            }
        }
        val stop = Button(this).apply { text = "Stop"; setOnClickListener { FreefallClient.stop() } }
        val note = TextView(this).apply { text = "Screen text is sent to your laptop and its AI provider." }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(32, 32, 32, 32)
            listOf(note, token, task, run, stop).forEach { addView(it) }
            addView(ScrollView(context).apply { addView(out) })
        })
        FreefallClient.onLog = { out.text = FreefallClient.log }
    }

    override fun onDestroy() {
        FreefallClient.onLog = null
        super.onDestroy()
    }
}
