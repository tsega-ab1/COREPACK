package com.corepack.pet.workspace

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shows a request_input form and waits for the answer. Called on the worker thread, like the tool approval question in
 * ChatActivity. Closing the form, or 3 minutes of silence, counts as cancelled. Secret fields are masked, never
 * autofilled, and the window cannot be screenshotted while one is showing.
 */
object WorkspaceFormDialog {
    fun ask(activity: Activity, spec: Map<String, Any?>): Map<String, String>? {
        val result = AtomicReference<Map<String, String>?>(null)
        val closed = CountDownLatch(1)
        val shown = AtomicReference<AlertDialog?>(null)
        val fields = spec["fields"].asList().map { it.asMap() }
        val hasSecret = fields.any { it["kind"] == "secret" }

        activity.runOnUiThread {
            if (activity.isDestroyed || activity.isFinishing) { closed.countDown(); return@runOnUiThread }
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
            val readers = HashMap<String, () -> String>()

            for (f in fields) {
                val id = f["id"] as String
                column.addView(TextView(activity).apply { text = f["label"] as String; textSize = 15f; setPadding(0, pad / 2, 0, 0) })
                (f["help"] as? String)?.let { column.addView(TextView(activity).apply { text = it; textSize = 12f; alpha = 0.7f }) }
                if (f["kind"] == "secret") column.addView(TextView(activity).apply {
                    text = "Stored encrypted on this phone. Only used by ${f["for_source"]}. The pet never sees it."; textSize = 12f; alpha = 0.7f
                })
                when (f["kind"]) {
                    "choice" -> {
                        val options = f["options"].asList().map { it.toString() }
                        val spinner = Spinner(activity).apply { adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, options) }
                        column.addView(spinner)
                        readers[id] = { spinner.selectedItem?.toString().orEmpty() }
                    }
                    else -> {
                        val edit = EditText(activity).apply {
                            inputType = when (f["kind"]) {
                                "secret" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                                "number" -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                                "date" -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
                                else -> InputType.TYPE_CLASS_TEXT
                            }
                            if (f["kind"] == "secret") importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        }
                        column.addView(edit)
                        readers[id] = { edit.text.toString().trim() }
                    }
                }
            }
            val dialog = AlertDialog.Builder(activity)
                .setTitle(spec["purpose"] as String)
                .setView(ScrollView(activity).apply { addView(column) })
                .setPositiveButton("Save") { _, _ -> result.set(readers.mapValues { it.value() }) }
                .setNegativeButton("Cancel", null)
                .setOnDismissListener { closed.countDown() }
                .create()
            if (hasSecret) dialog.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            shown.set(dialog)
            dialog.show()
        }
        val answered = closed.await(180, TimeUnit.SECONDS)
        if (!answered) activity.runOnUiThread { shown.get()?.dismiss() }
        return if (answered) result.get() else null
    }
}
