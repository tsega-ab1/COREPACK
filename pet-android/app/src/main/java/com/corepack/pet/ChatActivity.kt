package com.corepack.pet

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.corepack.pet.agent.ToolConfirmText
import com.corepack.pet.workspace.FormAsker
import com.corepack.pet.workspace.WorkspaceFormDialog
import com.corepack.pet.workspace.WorkspaceHub
import com.corepack.pet.agent.ToolConfirmer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.Calendar

/**
 * A bottom-sheet style chat that opens over whatever app is underneath.
 *
 * The message list ([ChatStore]) is updated on the worker thread, so a reply keeps being recorded
 * even if the sheet is dismissed mid-answer. Views are only touched on the UI thread.
 */
class ChatActivity : Activity() {
    companion object {
        @Volatile
        var visible = false

        const val EXTRA_INITIAL_PROMPT = "com.corepack.pet.extra.INITIAL_PROMPT"
        private const val MAX_CONTEXT = 6000
        private val QUICK_ACTIONS = listOf(
            "Summarize" to "Summarize this in two or three sentences:",
            "Translate" to "Translate this to English:",
            "Explain" to "Explain this simply:",
            "Save as note" to "Save this as a note with a short title:",
            "Draft reply" to "Draft a short, polite reply to this message:",
        )
    }

    private lateinit var title: TextView
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var input: EditText
    private lateinit var action: Button

    private val views = HashMap<ChatStore.Msg, TextView>()
    private var activeConversationId: String = ""
    @Volatile
    private var turnConversationId: String = ""

    /** Text shared into the pet (Share, or "Ask pet" on selected text), waiting to be used. */
    private var contextText: String? = null
    private lateinit var contextBar: LinearLayout
    private lateinit var contextSnippet: TextView

    @Volatile
    private var live: ChatStore.Msg? = null

    @Volatile
    private var lastToolNote: ChatStore.Msg? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun ui(block: () -> Unit) = runOnUiThread { if (!isDestroyed) block() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ChatStore.attach(java.io.File(filesDir, "chat.json"))
        activeConversationId = ChatStore.activeId()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        title = TextView(this).apply {
            text = ChatStore.activeInfo().title
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(0xFF26215C.toInt())
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Button(this).apply {
            text = "☰"
            isAllCaps = false
            contentDescription = "Chat history"
            setOnClickListener { openHistory() }
        })
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            text = "+ New"
            isAllCaps = false
            setOnClickListener { startNewConversation() }
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(list) }
        input = EditText(this).apply {
            hint = "Say something"
            maxLines = 4
            setTextColor(0xFF2C2C2A.toInt())
            setHintTextColor(0xFF888780.toInt())
        }
        action = Button(this).apply {
            text = if (PetAgent.busy) "Stop" else "Send"
            setOnClickListener { onAction() }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(action)
        }
        contextBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, dp(4))
        }
        contextSnippet = TextView(this).apply {
            textSize = 12f
            maxLines = 3
            setTextColor(0xFF5F5E5A.toInt())
            setTypeface(typeface, Typeface.ITALIC)
        }
        contextBar.addView(contextSnippet)
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, prompt) in QUICK_ACTIONS) {
            chips.addView(Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12f
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener { useContext(label, prompt) }
            })
        }
        chips.addView(Button(this).apply {
            text = "x"
            isAllCaps = false
            textSize = 12f
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { clearContext() }
        })
        contextBar.addView(HorizontalScrollView(this).apply { addView(chips) })

        root.addView(header)
        root.addView(contextBar)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(row)
        setContentView(root)

        window.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.65f).toInt()
        )
        window.setGravity(Gravity.BOTTOM)

        for (m in ChatStore.snapshot(activeConversationId)) render(m)
        updateHeaderTitle()
        handleIncoming(intent)
    }

    private fun updateHeaderTitle(thinking: Boolean = false) {
        val currentTitle = ChatStore.title(activeConversationId) ?: "Chat"
        title.text = if (thinking) "$currentTitle · thinking…" else currentTitle
    }

    private fun refreshConversation() {
        activeConversationId = ChatStore.activeId()
        views.clear()
        list.removeAllViews()
        for (message in ChatStore.snapshot(activeConversationId)) render(message)
        updateHeaderTitle()
    }

    private fun startNewConversation() {
        if (PetAgent.busy) {
            Toast.makeText(this, "Finish or stop the current reply before starting another chat.", Toast.LENGTH_SHORT).show()
            return
        }
        activeConversationId = ChatStore.createNew()
        clearContext()
        refreshConversation()
        input.requestFocus()
    }

    private fun selectConversation(id: String) {
        if (PetAgent.busy) {
            Toast.makeText(this, "Finish or stop the current reply before switching chats.", Toast.LENGTH_SHORT).show()
            return
        }
        if (ChatStore.switchTo(id)) {
            activeConversationId = id
            clearContext()
            refreshConversation()
        }
    }

    private fun openHistory() {
        if (PetAgent.busy) {
            Toast.makeText(this, "Stop the current reply before managing chats.", Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            setBackgroundColor(Color.WHITE)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = "Your chats"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF26215C.toInt())
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(Button(this).apply {
            text = "+ New chat"
            isAllCaps = false
            setOnClickListener {
                dialog.dismiss()
                startNewConversation()
            }
        })
        val search = EditText(this).apply {
            hint = "Search chats and messages"
            setSingleLine(true)
            setTextColor(0xFF2C2C2A.toInt())
            setHintTextColor(0xFF888780.toInt())
        }
        val historyList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val historyScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(historyList)
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        footer.addView(Button(this).apply {
            text = "Delete all chats"
            isAllCaps = false
            setOnClickListener {
                AlertDialog.Builder(this@ChatActivity)
                    .setTitle("Delete all chats?")
                    .setMessage("This permanently removes all conversations stored on this phone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete all") { _, _ ->
                        val removed = ChatStore.deleteAll()
                        PetAgent.forgetAllConversations(removed)
                        refreshConversation()
                        dialog.dismiss()
                    }
                    .show()
            }
        })
        panel.addView(top)
        panel.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
            bottomMargin = dp(8)
        })
        panel.addView(historyScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        panel.addView(footer)

        fun section(label: String) {
            historyList.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFF77746F.toInt())
                setPadding(dp(4), dp(12), dp(4), dp(5))
            })
        }

        lateinit var renderHistory: (String) -> Unit

        fun showRename(item: ChatStore.ConversationInfo) {
            val field = EditText(this).apply {
                setSingleLine(true)
                setText(item.title)
                selectAll()
            }
            AlertDialog.Builder(this)
                .setTitle("Rename chat")
                .setView(field)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    if (!ChatStore.rename(item.id, field.text.toString())) {
                        Toast.makeText(this, "Enter a chat title.", Toast.LENGTH_SHORT).show()
                    }
                    updateHeaderTitle()
                    renderHistory(search.text.toString())
                }
                .show()
        }

        fun showDelete(item: ChatStore.ConversationInfo) {
            AlertDialog.Builder(this)
                .setTitle("Delete chat?")
                .setMessage("Delete ‘${item.title}’? This cannot be undone.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    PetAgent.forgetConversation(item.id)
                    ChatStore.delete(item.id)
                    refreshConversation()
                    renderHistory(search.text.toString())
                }
                .show()
        }

        renderHistory = { query ->
            historyList.removeAllViews()
            val items = ChatStore.conversations(query)
            if (items.isEmpty()) {
                historyList.addView(TextView(this).apply {
                    text = if (query.isBlank()) "No conversations yet. Start a new chat." else "No chats match ‘$query’."
                    textSize = 14f
                    setTextColor(0xFF77746F.toInt())
                    setPadding(dp(8), dp(22), dp(8), dp(22))
                })
            } else {
                var previousSection = ""
                for (item in items) {
                    val label = historySection(item.updatedAt)
                    if (label != previousSection) {
                        section(label)
                        previousSection = label
                    }
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(10), dp(8), dp(4), dp(8))
                        val bg = GradientDrawable()
                        bg.cornerRadius = dp(12).toFloat()
                        bg.setColor(if (item.id == activeConversationId) 0xFFECEBFA.toInt() else 0xFFF7F6F2.toInt())
                        background = bg
                        isClickable = true
                        isFocusable = true
                    }
                    val textColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    textColumn.addView(TextView(this).apply {
                        text = item.title
                        textSize = 14f
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(0xFF26215C.toInt())
                    })
                    if (item.preview.isNotBlank()) textColumn.addView(TextView(this).apply {
                        text = item.preview
                        textSize = 12f
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(0xFF77746F.toInt())
                    })
                    row.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val more = Button(this).apply {
                        text = "⋮"
                        isAllCaps = false
                        minWidth = dp(40)
                        setPadding(0, 0, 0, 0)
                        setOnClickListener { anchor ->
                            PopupMenu(this@ChatActivity, anchor).apply {
                                menu.add("Rename").setOnMenuItemClickListener {
                                    showRename(item)
                                    true
                                }
                                menu.add("Delete").setOnMenuItemClickListener {
                                    showDelete(item)
                                    true
                                }
                            }.show()
                        }
                    }
                    row.addView(more)
                    row.setOnClickListener {
                        dialog.dismiss()
                        selectConversation(item.id)
                    }
                    historyList.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(5)
                    })
                }
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderHistory(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        renderHistory("")
        dialog.setContentView(panel)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.82f).toInt())
    }

    private fun historySection(timestamp: Long): String {
        val now = Calendar.getInstance()
        fun startOfDay(calendar: Calendar): Calendar = (calendar.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val today = startOfDay(now).timeInMillis
        val yesterday = startOfDay(now).apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
        val weekAgo = startOfDay(now).apply { add(Calendar.DAY_OF_YEAR, -7) }.timeInMillis
        return when {
            timestamp >= today -> "Today"
            timestamp >= yesterday -> "Yesterday"
            timestamp >= weekAgo -> "Previous 7 days"
            else -> "Older"
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    /** Text arriving from another app: Share to the pet, or "Ask pet" in the selection menu. */
    private fun handleIncoming(i: Intent?) {
        val initialPrompt = i?.getStringExtra(EXTRA_INITIAL_PROMPT)?.trim()
        if (!initialPrompt.isNullOrEmpty()) {
            i.removeExtra(EXTRA_INITIAL_PROMPT)
            if (ChatStore.snapshot(activeConversationId).isNotEmpty()) {
                activeConversationId = ChatStore.createNew()
                refreshConversation()
            }
            input.setText(initialPrompt.take(MAX_CONTEXT))
            input.setSelection(input.text.length)
            input.requestFocus()
            return
        }

        val shared = when (i?.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }?.trim()?.take(MAX_CONTEXT)
        if (shared.isNullOrEmpty()) return
        contextText = shared
        contextSnippet.text = "Selected: " + shared.replace('\n', ' ').take(160) + if (shared.length > 160) "..." else ""
        contextBar.visibility = View.VISIBLE
    }

    private fun clearContext() {
        contextText = null
        contextBar.visibility = View.GONE
    }

    private fun useContext(label: String, prompt: String) {
        val ctx = contextText ?: return
        val shown = label + ": " + ctx.replace('\n', ' ').take(80) + if (ctx.length > 80) "..." else ""
        submit(shown, prompt + "\n\n" + ctx)
    }

    /**
     * Asks before a tool that is not read-only runs on the PC. It is called on the worker thread and waits for your
     * answer. No answer (the sheet closed, or 90 seconds) counts as no.
     */
    private val confirmer = ToolConfirmer { server, tool, arguments ->
        val allowed = AtomicBoolean(false)
        val closed = CountDownLatch(1)
        val shown = AtomicReference<AlertDialog?>(null)
        runOnUiThread {
            if (isDestroyed || isFinishing) {
                closed.countDown()
            } else {
                shown.set(
                    AlertDialog.Builder(this)
                        .setTitle(ToolConfirmText.title(tool))
                        .setMessage(ToolConfirmText.body(server, tool, arguments))
                        .setPositiveButton("Allow once") { _, _ -> allowed.set(true) }
                        .setNegativeButton("Don't allow", null)
                        .setOnDismissListener { closed.countDown() }
                        .show()
                )
            }
        }
        val answered = closed.await(90, TimeUnit.SECONDS)
        if (!answered) runOnUiThread { shown.get()?.dismiss() }
        answered && allowed.get()
    }

    /** request_input's form. Called on the worker thread; waits for the answer, like the approval question above. */
    private val formAsker = FormAsker { spec -> WorkspaceFormDialog.ask(this, spec) }

    override fun onStart() {
        super.onStart()
        visible = true
        PetAgent.toolConfirmer = confirmer
        WorkspaceHub.asker = formAsker
    }

    override fun onResume() {
        super.onResume()
        if (::action.isInitialized) action.text = if (PetAgent.busy) "Stop" else "Send"
        if (::title.isInitialized) updateHeaderTitle()
    }

    override fun onStop() {
        visible = false
        if (PetAgent.toolConfirmer === confirmer) PetAgent.toolConfirmer = null
        if (WorkspaceHub.asker === formAsker) WorkspaceHub.asker = null
        super.onStop()
    }

    /** UI thread only: show or update the bubble for [m]. */
    private fun render(m: ChatStore.Msg) {
        val existing = views[m]
        if (existing != null) {
            existing.text = m.text
        } else {
            views[m] = addBubble(m)
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** UI thread only. */
    private fun unrender(m: ChatStore.Msg) {
        views.remove(m)?.let { list.removeView(it) }
    }

    private fun addBubble(m: ChatStore.Msg): TextView {
        val isNote = m.role == "tool"
        val tv = TextView(this).apply {
            text = m.text
            if (isNote) {
                textSize = 12f
                setTextColor(0xFF888780.toInt())
                setTypeface(typeface, Typeface.ITALIC)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            } else {
                textSize = 15f
                setPadding(dp(12), dp(8), dp(12), dp(8))
                val bg = GradientDrawable()
                bg.cornerRadius = dp(14).toFloat()
                when (m.role) {
                    "user" -> {
                        bg.setColor(0xFFCECBF6.toInt())
                        setTextColor(0xFF26215C.toInt())
                    }
                    "error" -> {
                        bg.setColor(0xFFFCEBEB.toInt())
                        setTextColor(0xFF791F1F.toInt())
                    }
                    else -> {
                        bg.setColor(0xFFF1EFE8.toInt())
                        setTextColor(0xFF2C2C2A.toInt())
                    }
                }
                background = bg
            }
            maxWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(if (isNote) 2 else 6)
        lp.gravity = if (m.role == "user") Gravity.END else Gravity.START
        list.addView(tv, lp)
        return tv
    }

    private fun onAction() {
        if (PetAgent.busy) {
            PetAgent.cancel()
            return
        }
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        val ctx = contextText
        if (ctx != null) submit("$text  (with the selected text)", text + "\n\n---\n" + ctx) else submit(text, text)
    }

    /** [shown] is what the chat displays; [sent] is what the model receives. */
    private fun submit(shown: String, sent: String) {
        clearContext()
        activeConversationId = ChatStore.activeId()
        turnConversationId = activeConversationId
        val conversationId = turnConversationId
        render(ChatStore.add(conversationId, "user", shown))
        ChatStore.save()
        live = null
        action.text = "Stop"
        updateHeaderTitle(thinking = true)
        PetBus.set(Phase.THINKING)
        PetAgent.send(this, sent, agentListener, conversationId)
    }

    private fun finishTurn() {
        ui {
            action.text = "Send"
            updateHeaderTitle()
        }
    }

    // Callbacks arrive on the worker thread.
    private val agentListener = object : PetAgent.UiListener {
        override fun onTool(name: String) {
            val current = live
            live = null
            if (current != null && current.text.isEmpty()) {
                ChatStore.remove(turnConversationId, current)
                ui { unrender(current) }
            }
            val note = ChatStore.add(turnConversationId, "tool", "used $name")
            lastToolNote = note
            ui {
                title.text = "${ChatStore.title(turnConversationId) ?: "Chat"} · using $name…"
                render(note)
            }
        }

        override fun onToolResult(name: String, ok: Boolean, note: String) {
            val line = lastToolNote ?: return
            val result = if (ok) "worked" else if (note.isEmpty()) "failed" else "failed: $note"
            line.text = "used $name - $result"
            ui { render(line) }
        }

        override fun onToken(text: String) {
            val m = live ?: ChatStore.add(turnConversationId, "assistant", "").also { live = it }
            m.text = m.text + text
            ui {
                updateHeaderTitle()
                render(m)
            }
        }

        override fun onDone(text: String) {
            if (live == null && text.isNotEmpty()) {
                val m = ChatStore.add(turnConversationId, "assistant", text)
                ui { render(m) }
            }
            live = null
            finishTurn()
        }

        override fun onError(message: String, unreachable: Boolean) {
            val current = live
            live = null
            if (current != null && current.text.isEmpty()) {
                ChatStore.remove(turnConversationId, current)
                ui { unrender(current) }
            }
            val err = ChatStore.add(turnConversationId, "error", message)
            ui { render(err) }
            finishTurn()
        }
    }
}
