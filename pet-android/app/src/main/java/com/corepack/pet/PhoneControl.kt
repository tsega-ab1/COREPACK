package com.corepack.pet

import com.corepack.pet.agent.Capability
import com.corepack.pet.agent.Requirement
import com.corepack.pet.agent.Risk
import com.corepack.pet.agent.Tool
import com.corepack.pet.agent.ToolModule
import com.corepack.pet.agent.ToolSpec

/** Lets the pet run a whole job by operating the phone through the Freefall brain. */
class DoOnPhoneTool : Tool {
    override val risk: Risk = Risk.ASK // the user sees the task and agrees before anything moves
    override val spec = ToolSpec(
        "do_on_phone",
        "Do a job on this phone by operating it like a person: open apps, search, tap, type, scroll. " +
            "Use it when the user asks you to do something inside an app, for example play a song on YouTube. " +
            "Give the job as one plain instruction. It runs on its own and reports back when finished.",
        """{"type":"object","properties":{"task":{"type":"string","description":"What to do, in plain words, naming the app."}},"required":["task"]}""",
    )

    override fun run(arguments: Map<String, Any?>): String {
        val task = (arguments["task"] as? String)?.trim().orEmpty()
        if (task.isEmpty()) return "error: missing 'task'"
        val service = ScreenService.instance ?: return "error: screen access is off. Ask the user to turn on CorePack Pet in Settings > Accessibility."
        val token = service.getSharedPreferences("freefall", android.content.Context.MODE_PRIVATE).getString("token", "").orEmpty()
        if (token.length < 32) return "error: the Freefall pairing token is not set. Ask the user to open Freefall on the Connection screen and enter it once."
        if (FreefallClient.isRunning()) return "error: a phone job is already running"
        // Get out of the way first, so the app behind the chat is the one that gets read.
        PhoneActions.run("home")
        Thread.sleep(1000)
        FreefallClient.run(task, token, real = true) { result -> PetEvents.say(result, urgent = true) }
        return "started. It runs on its own and the pet will say when it is finished. Tell the user it has started."
    }
}

class PhoneControlModule : ToolModule {
    override val capability: Capability? = Capability.PHONE_CONTROL
    override val requirements: List<Requirement> = listOf(Requirement.ACCESSIBILITY)
    override val promptHint: String =
        "- do_on_phone does a job inside apps by operating the phone itself. Use it for requests like \"open Chris Brown music on YouTube\". " +
            "Use open_app or the other direct tools instead when they are enough. Never use it for banking or passwords.\n"

    override fun tools(): List<Tool> = listOf(DoOnPhoneTool())
}
