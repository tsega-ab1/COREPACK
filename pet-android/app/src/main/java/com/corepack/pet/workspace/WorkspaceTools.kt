package com.corepack.pet.workspace

import com.corepack.pet.agent.Capability
import com.corepack.pet.agent.RemoteToolInfo
import com.corepack.pet.agent.Risk
import com.corepack.pet.agent.Tool
import com.corepack.pet.agent.ToolConfirmer
import com.corepack.pet.agent.ToolModule
import com.corepack.pet.agent.ToolSpec
import org.json.JSONException

/** Everything the workspace tools need, handed in by the app (and by fakes in tests). */
class WorkspaceEnv(
    val contract: Contract,
    val store: WorkspaceStore,
    val proposals: ProposalStore,
    val vault: SecretVault,
    val remoteTools: () -> List<RemoteToolInfo>,
    val source: DataSource,
    val asker: () -> FormAsker?,
    val confirmer: () -> ToolConfirmer?,
    val knownToolNames: () -> Set<String>,
    val opener: (String) -> Boolean,
) {
    fun sources(): Map<String, SourceInfo> = SourceDirectory(contract, remoteTools).all()

    /** The plan the user last approved, saved next to the dashboard it led to. */
    @Volatile var lastPlan: Map<String, Any?>? = null
}

private fun err(msg: String) = "error: $msg"

private fun normalize(args: Map<String, Any?>): Map<String, Any?> = JsonBridge.toPlain(args).asMap()

class WorkspaceCatalogTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec(
        "workspace_catalog",
        "List the dashboard components and data sources you may use to build a workspace. Call this before planning.",
    )

    override fun run(arguments: Map<String, Any?>): String = Catalog.text(env.contract, env.sources().values)
}

class WorkspacePlanTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec(
        "workspace_plan",
        "Show the user a short plan for a workspace and wait for their yes. Nothing is built before they approve.",
        """{"type":"object","properties":{
          "goal":{"type":"string","description":"What the user wants to run or track, in one sentence."},
          "domain":{"type":"string","description":"For example: shop, farm, school club, personal project."},
          "data_needed":{"type":"array","description":"Each piece of data the workspace needs.","items":{"type":"object","properties":{
            "name":{"type":"string"},"why":{"type":"string"},
            "source":{"type":"string","description":"A source id from workspace_catalog, or the word none if no source fits."}},
            "required":["name","why","source"]}},
          "tools_missing":{"type":"array","description":"Things that are needed but have no source, each with a suggestion.","items":{"type":"object","properties":{
            "need":{"type":"string"},"suggestion":{"type":"string"}},"required":["need","suggestion"]}},
          "unknowns":{"type":"array","description":"Facts or secrets you must ask the user for.","items":{"type":"object","properties":{
            "id":{"type":"string"},"question":{"type":"string"},"kind":{"type":"string","enum":["fact","secret","choice"]},
            "secret_name":{"type":"string"},"for_source":{"type":"string"},"options":{"type":"array","items":{"type":"string"}}},
            "required":["id","question","kind"]}},
          "sections":{"type":"array","description":"The dashboard sections you propose.","items":{"type":"object","properties":{
            "id":{"type":"string"},"component":{"type":"string"},"purpose":{"type":"string"}},"required":["id","component","purpose"]}},
          "actions":{"type":"array","description":"Real-world actions you will prepare for approval, never do directly.","items":{"type":"object","properties":{
            "manager":{"type":"string"},"description":{"type":"string"}},"required":["manager","description"]}}
        },"required":["goal","domain","data_needed","sections"]}""",
    )

    override fun run(arguments: Map<String, Any?>): String {
        val a = normalize(arguments)
        val plan = linkedMapOf<String, Any?>(
            "goal" to a["goal"], "domain" to a["domain"],
            "data_needed" to a["data_needed"].asList().map { raw ->
                val d = raw.asMap()
                mapOf("name" to d["name"], "why" to d["why"], "source" to (d["source"] as? String)?.takeUnless { it.isBlank() || it == "none" })
            },
            "tools" to mapOf(
                "use" to a["data_needed"].asList().mapNotNull { (it.asMap()["source"] as? String)?.takeUnless { s -> s.isBlank() || s == "none" } }.distinct(),
                "missing" to a["tools_missing"].asList(),
            ),
            "unknowns" to a["unknowns"].asList(),
            "sections" to a["sections"],
        )
        if (a["actions"] != null) plan["actions"] = a["actions"]

        val problems = SchemaLite.validate(env.contract.planSchema, plan).toMutableList()
        if (problems.isEmpty()) {
            val sources = env.sources()
            for (s in plan["tools"].asMap()["use"].asList()) if (s !in sources) problems += "source '$s' is not in the catalog; use 'none' and list it under tools_missing"
            for (s in plan["sections"].asList()) if (s.asMap()["component"] !in env.contract.components)
                problems += "section '${s.asMap()["id"]}': component '${s.asMap()["component"]}' is not in the catalog"
        }
        if (problems.isNotEmpty()) return err("the plan is not valid. Fix and call workspace_plan again:\n" + problems.take(8).joinToString("\n") { "- $it" })

        val ask = env.confirmer() ?: return err("this needs the user's approval and there is no way to ask right now. Tell them to open the chat and try again.")
        val summary = linkedMapOf<String, Any?>(
            "goal" to plan["goal"],
            "sections" to plan["sections"].asList().joinToString("; ") { "${it.asMap()["id"]}: ${it.asMap()["purpose"]}" },
            "data" to plan["data_needed"].asList().joinToString("; ") { "${it.asMap()["name"]} (${it.asMap()["source"] ?: "no source yet"})" },
        )
        val questions = plan["unknowns"].asList().joinToString("; ") { it.asMap()["question"].toString() }
        if (questions.isNotEmpty()) summary["will ask you"] = questions
        val actions = plan["actions"].asList().joinToString("; ") { "${it.asMap()["manager"]}: ${it.asMap()["description"]}" }
        if (actions.isNotEmpty()) summary["will prepare for your approval"] = actions
        val allowed = try { ask.confirm("Workspaces", "workspace_plan", JsonBridge.stringify(summary)) } catch (e: Exception) { false }
        if (!allowed) return err("the user did not approve this plan. Ask what they would like to change.")
        env.lastPlan = plan
        return "approved. Next: ask for anything missing with request_input, then call workspace_build."
    }
}

class RequestInputTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec(
        "request_input",
        "Ask the user for facts or secrets through a form in the app. Give labels and help text only. " +
            "You never receive a secret's value: you get a name to use as {\"secretRef\": \"name\"}. Never ask for secrets in chat.",
        """{"type":"object","properties":{
          "purpose":{"type":"string","description":"One line shown at the top of the form: why you are asking."},
          "fields":{"type":"array","items":{"type":"object","properties":{
            "id":{"type":"string","description":"lowercase letters, digits and underscores"},
            "label":{"type":"string"},
            "kind":{"type":"string","enum":["text","number","date","choice","secret"]},
            "help":{"type":"string","description":"Where to find it, for example how to create a token."},
            "required":{"type":"boolean"},
            "options":{"type":"array","items":{"type":"string"},"description":"For choice fields, at least two."},
            "secret_name":{"type":"string","description":"For secret fields: the name to store it under."},
            "for_source":{"type":"string","description":"For secret fields: the one source that may use it, for example gateway:server__tool."}},
            "required":["id","label","kind"]}}
        },"required":["purpose","fields"]}""",
    )

    override fun run(arguments: Map<String, Any?>): String = try {
        JsonBridge.stringify(RequestInput.handle(normalize(arguments), env.contract, env.sources().keys, env.asker(), env.vault))
    } catch (e: IllegalArgumentException) {
        err(e.message ?: "invalid form")
    }
}

class WorkspaceBuildTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec(
        "workspace_build",
        "Build and save a workspace from a dashboard written as JSON text. Take the exact format from dashboard_format in workspace_catalog. " +
            "In short: {\"workspace\":\"Name\",\"layout\":{\"type\":\"grid\",\"cols\":2},\"sections\":[{\"id\":\"x\",\"component\":\"list\"," +
            "\"props\":{\"title\":\"..\"},\"data\":{\"source\":\"local:tasks.list\"}}]}. Every source is read once to test it. " +
            "If it lists problems, fix exactly those and call it again.",
        """{"type":"object","properties":{"dashboard_json":{"type":"string","description":"The dashboard as JSON text: workspace, layout, sections."}},"required":["dashboard_json"]}""",
    )

    override fun run(arguments: Map<String, Any?>): String {
        val text = arguments["dashboard_json"] as? String ?: return err("missing 'dashboard_json'")
        if (text.length > MAX_CHARS) return err("the dashboard is too large (over $MAX_CHARS characters). Use fewer sections")
        val dashboard = try {
            JsonBridge.parse(text).asMap().takeIf { it.isNotEmpty() } ?: return err("dashboard_json must be a JSON object")
        } catch (e: JSONException) {
            return err("dashboard_json is not valid JSON: ${e.message?.take(120)}")
        }
        val problems = DashboardChecker.check(dashboard, env.contract, env.sources())
        if (problems.isNotEmpty()) {
            val structural = problems.any { it.code in STRUCTURAL }
            return err("the dashboard has ${problems.size} problem(s). Fix them and call workspace_build again:\n" + DashboardChecker.format(problems) +
                if (structural) "\nA valid dashboard looks like this (use it as the model):\n${DashboardFormat.EXAMPLE}" else "")
        }

        val ui = DashboardEngine(env.contract.registry(), env.source).render(dashboard)
        val report = SelfTest.report(ui, env.contract)
        val id = try { env.store.save(dashboard, env.lastPlan) } catch (e: IllegalStateException) { return err(e.message ?: "could not save") }

        val sb = StringBuilder("built \"${ui.workspace}\" (id: $id) with ${ui.sections.size} section(s). Self-test: ${report["overall"]}.")
        for (s in report["sections"].asList().map { it.asMap() }.filter { it["status"] == "failed" }) {
            val alts = s["alternatives"].asList()
            sb.append("\n- ${s["id"]} failed (${s["code"]}): ${s["reason"]}\n    ways forward: 1) ${alts[0]}  2) ${alts[1]}")
        }
        sb.append("\nTell the user what worked and what did not. They can open it from Workspaces on the Home screen.")
        return sb.toString()
    }

    companion object {
        const val MAX_CHARS = 40_000
        private val STRUCTURAL = setOf("schema", "static_without_inline", "bad_inline")
    }
}

class WorkspaceListTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec("workspace_list", "List the user's saved workspaces.")
    override fun run(arguments: Map<String, Any?>): String {
        val all = env.store.list()
        return if (all.isEmpty()) "no workspaces yet" else all.joinToString("\n") { "${it.id}: ${it.name} (${it.sections} sections)" }
    }
}

class WorkspaceOpenTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec(
        "workspace_open", "Open a saved workspace on the user's screen.",
        """{"type":"object","properties":{"id":{"type":"string","description":"The workspace id from workspace_list."}},"required":["id"]}""",
    )
    override val needsFollowUp = false
    override fun run(arguments: Map<String, Any?>): String {
        val id = arguments["id"] as? String ?: return err("missing 'id'")
        if (env.store.load(id) == null) return err("no workspace with id '$id'")
        return if (env.opener(id)) "opened" else err("could not open it right now; tell the user to open Workspaces on the Home screen")
    }
}

class WorkspaceDeleteTool(private val env: WorkspaceEnv) : Tool {
    override val risk = Risk.ASK        // deleting a workspace is not undone
    override val spec = ToolSpec(
        "workspace_delete", "Delete a saved workspace.",
        """{"type":"object","properties":{"id":{"type":"string","description":"The workspace id from workspace_list."}},"required":["id"]}""",
    )
    override fun run(arguments: Map<String, Any?>): String {
        val id = arguments["id"] as? String ?: return err("missing 'id'")
        return if (env.store.delete(id)) "deleted" else err("no workspace with id '$id'")
    }
}

/** A "manager" prepares an action. It only drafts: nothing runs until the user approves it on the dashboard. */
class ProposeActionTool(private val env: WorkspaceEnv) : Tool {
    override val spec = ToolSpec(
        "workspace_propose_action",
        "Prepare a real-world action (send a message, set a reminder, call an online tool) for the user to approve on a workspace's approval card. " +
            "This only drafts it. Use it for anything with side effects instead of doing it yourself.",
        """{"type":"object","properties":{
          "workspace":{"type":"string","description":"The workspace id the card belongs to."},
          "manager":{"type":"string","description":"Which specialist prepared it, for example Business or Social media."},
          "title":{"type":"string"},"body":{"type":"string","description":"Why, in one or two sentences."},
          "risk":{"type":"string","enum":["low","medium","high"],"description":"high for payments or anything hard to undo."},
          "tool":{"type":"string","description":"The exact tool name to run when approved."},
          "summary":{"type":"string","description":"What approving will do, in plain words."},
          "args_json":{"type":"string","description":"The tool's arguments as JSON text."}},
          "required":["workspace","manager","title","body","tool","summary"]}""",
    )

    override fun run(arguments: Map<String, Any?>): String {
        fun s(k: String) = (arguments[k] as? String)?.trim().orEmpty()
        val ws = s("workspace"); val tool = s("tool")
        if (ws.isEmpty() || env.store.load(ws) == null) return err("no workspace with id '$ws'. Use workspace_list")
        if (tool.startsWith("workspace_") || tool == "request_input") return err("'$tool' cannot be used as an approved action")
        val known = env.knownToolNames()
        if (tool !in known) return err("no tool named '$tool' is available right now. Available: ${known.filterNot { it.startsWith("workspace_") }.sorted().take(30).joinToString(", ")}")
        val args = try {
            val raw = s("args_json")
            if (raw.isEmpty()) emptyMap() else JsonBridge.parse(raw).asMap()
        } catch (e: JSONException) {
            return err("args_json is not valid JSON")
        }
        val risk = s("risk").takeIf { it in setOf("low", "medium", "high") }
        for (k in listOf("manager", "title", "body", "summary")) if (s(k).isEmpty()) return err("missing '$k'")
        val p = env.proposals.add(ws, s("manager"), s("title"), s("body"), risk, tool, s("summary"), args)
            ?: return err("too many proposals are waiting. Ask the user to approve or reject some first")
        return "queued as ${p.id}. It waits for the user's approval on the \"$ws\" workspace; nothing has been done yet."
    }
}

class WorkspaceModule(private val env: WorkspaceEnv) : ToolModule {
    override val capability: Capability? = Capability.WORKSPACES

    override val promptHint: String =
        "- Workspaces (dashboards the user keeps): when the user wants to run or track something (a shop, a farm, a club, a personal project), " +
            "build one. First workspace_catalog (the components, data sources, and the exact dashboard format with an example: copy its structure), " +
            "then workspace_plan and wait for their yes, then request_input only if something is really missing, then workspace_build with the " +
            "dashboard as JSON text. You only get a few steps, so keep the dashboard small and correct the first time. If workspace_build lists " +
            "problems, fix exactly those and call it again. Then say plainly what worked and what failed.\n" +
            "  Never ask for a password, key or token in chat: secrets go only through request_input and come back as a name, which you write " +
            "as {\"secretRef\": \"name\"}. Anything that changes the real world (sending, posting, ordering, paying) is never done directly: " +
            "prepare it with workspace_propose_action and the user approves it on the dashboard. workspace_list, workspace_open and " +
            "workspace_delete manage saved workspaces.\n"

    override fun tools(): List<Tool> = listOf(
        WorkspaceCatalogTool(env), WorkspacePlanTool(env), RequestInputTool(env), WorkspaceBuildTool(env),
        ProposeActionTool(env), WorkspaceListTool(env), WorkspaceOpenTool(env), WorkspaceDeleteTool(env),
    )
}

/** Runs an approved proposal's action through the app's own tools. The user has just approved it on its card, so no second question. */
class ToolActionExecutor(private val rawTools: () -> List<Tool>) : ActionExecutor {
    override fun execute(proposalId: String, tool: String, args: Map<String, Any?>) {
        val t = rawTools().firstOrNull { it.spec.name == tool } ?: throw java.io.IOException("the tool '$tool' is not available right now")
        val out = t.run(args)
        if (out.startsWith("error")) throw java.io.IOException(out.removePrefix("error:").trim().take(200))
    }
}
