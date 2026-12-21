import com.corepack.pet.agent.*
import com.corepack.pet.workspace.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import javax.crypto.KeyGenerator
import kotlin.math.abs

// Tests for the workspace builder: contract, builders, checker, sources, secrets, request_input, tools and approvals,
// run against the real stores and tool registry. Needs WS_ASSETS (app/src/main/assets/workspace).

var failures = 0
fun check(name: String, ok: Boolean, detail: String = "") {
    println((if (ok) "PASS " else "FAIL ") + name + (if (!ok && detail.isNotEmpty()) "   -> $detail" else ""))
    if (!ok) failures++
}

val ASSETS = File(System.getenv("WS_ASSETS") ?: error("set WS_ASSETS to app/src/main/assets/workspace"))
const val TOKEN = "7345129908:AAH-zQ9xPpLk3mWvB2nTqRsUvWxYz01234"
val ADDIS: ZoneId = ZoneId.of("Africa/Addis_Ababa")

fun parse(s: String) = JsonBridge.parse(s).asMap()
fun close(a: Float?, b: Double) = a != null && abs(a - b) < 0.001

class FakeGateway(private val tools: List<RemoteToolInfo>, private val handler: (String, Map<String, Any?>) -> RemoteResult) : ToolGateway {
    val calls = mutableListOf<Pair<String, Map<String, Any?>>>()
    override fun list() = tools
    override fun call(name: String, arguments: Map<String, Any?>): RemoteResult { calls += name to arguments; return handler(name, arguments) }
}

class RecordingTool(name: String) : Tool {
    override val spec = ToolSpec(name, "records $name")
    val ran = mutableListOf<Map<String, Any?>>()
    override fun run(arguments: Map<String, Any?>): String { ran += arguments; return "done" }
}

val REMOTE = listOf(
    RemoteToolInfo("shop__sales_today", "shop", "Today's sales for the shop's till", """{"type":"object","properties":{"day":{"type":"string"}},"required":["day"]}""", false),
    RemoteToolInfo("telegram__followers", "telegram", "Follower count of a Telegram channel", """{"type":"object","properties":{"channel":{"type":"string"},"token":{"type":"string"}},"required":["channel","token"]}""", false),
    RemoteToolInfo("fetch__fetch", "fetch", "Fetch a web page", """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}""", true),
)

fun gatewayHandler(name: String, args: Map<String, Any?>): RemoteResult = when (name) {
    "shop__sales_today" -> RemoteResult(true, """{"shape":"scalar","value":{"value":18450,"unit":"ETB","delta":2300,"label":"vs yesterday"}}""")
    "telegram__followers" ->
        if (args["token"] != TOKEN) RemoteResult(false, "401 bad token: ${args["token"]}")
        else RemoteResult(true, """{"shape":"scalar","value":{"value":1280,"delta":34,"label":"this week via bot$TOKEN"}}""")
    else -> RemoteResult(false, "unknown tool")
}

class Env(baseUrl: String = "http://192.168.1.20:8787/v1") {
    val dir: File = Files.createTempDirectory("ws").toFile()
    val contract: Contract = Contract.load(DirContractFiles(ASSETS))
    val tasks = TaskStore(File(dir, "tasks.tsv"))
    val reminders = ReminderStore(File(dir, "reminders.tsv"))
    val notes = NoteStore(File(dir, "notes.tsv"))
    val proposals = ProposalStore(File(dir, "proposals.json"))
    val store = WorkspaceStore(File(dir, "workspaces"))
    val key = KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey()
    val vault = SecretVault(FileSecretStore(File(dir, "vault.json")), AesGcmCipher(key))
    val gateway = FakeGateway(REMOTE, ::gatewayHandler)
    var url = baseUrl
    val source: DataSource = ValidatingSource(CompositeSource(LocalSources(tasks, reminders, notes, proposals, ADDIS), GatewaySource(gateway, vault) { url }), contract)
    var asker: FormAsker? = null
    var confirmer: ToolConfirmer? = null
    var opened: String? = null
    val rawTools = listOf(RecordingTool("set_reminder"), RecordingTool("compose_sms"))
    val env = WorkspaceEnv(contract, store, proposals, vault, { REMOTE }, source, { asker }, { confirmer }, { rawTools.map { it.spec.name }.toSet() }, { opened = it; true })
    val module = WorkspaceModule(env)
    val registry = ToolRegistry(listOf(module)) { confirmer }
    val tools: List<Tool> get() = registry.tools(setOf(Capability.WORKSPACES))
    fun tool(name: String) = tools.first { it.spec.name == name }
    fun call(name: String, args: Map<String, Any?>): String = tool(name).run(args)
}

val MY_WEEK = """{"workspace":"My week","layout":{"type":"grid","cols":2},"sections":[
 {"id":"open_tasks","component":"stat_card","props":{"title":"Open tasks","variant":"plain","format":"number"},"data":{"source":"local:tasks.count"}},
 {"id":"tasks","component":"checklist","cols":2,"props":{"title":"Tasks","variant":"progress","allow_toggle":true},"data":{"source":"local:tasks.list"}},
 {"id":"reminders","component":"list","cols":2,"props":{"title":"Coming up","variant":"compact","max_items":5,"empty_text":"No reminders waiting."},"data":{"source":"local:reminders.upcoming","args":{"limit":5},"map":{"title":"text","trailing":"due"}}},
 {"id":"notes","component":"list","props":{"title":"Latest notes","variant":"plain","max_items":3},"data":{"source":"local:notes.recent","args":{"limit":3},"map":{"title":"title","subtitle":"text"}}},
 {"id":"decisions","component":"approval_card","cols":2,"props":{"title":"Needs your decision","variant":"stack","show_risk":true,"empty_text":"Nothing waiting for you."},"data":{"source":"manager:proposals.pending","args":{"workspace":"my_week"}}}
]}"""

fun codes(p: List<Problem>) = p.map { it.code }.toSet()
fun withSection(json: String, id: String, f: (MutableMap<String, Any?>) -> Unit): Map<String, Any?> {
    val d = parse(json).toMutableMap()
    d["sections"] = d["sections"].asList().map { s -> if (s.asMap()["id"] == id) s.asMap().toMutableMap().also(f) else s }
    return d
}

fun main() {
    val e0 = Env()
    val C = e0.contract

    // ---------- 1. JSON bridge and schema subset
    val j = JsonBridge.parse("""{"a":[1,2.5,{"b":null}],"s":"ሰላም","t":true}""").asMap()
    check("bridge: ints become Long, doubles Double, null stays null", j["a"].asList()[0] == 1L && j["a"].asList()[1] == 2.5 && j["a"].asList()[2].asMap()["b"] == null)
    check("bridge: nested maps and lists from the model are normalised", JsonBridge.toPlain(mapOf("x" to listOf(1, mapOf("y" to 2)))).asMap()["x"].asList()[1].asMap()["y"] == 2L)
    check("bridge: rejects text that is not JSON", runCatching { JsonBridge.parse("hello") }.isFailure)
    check("schema: a valid scalar payload passes the shapes schema (oneOf)", SchemaLite.validate(C.shapesSchema, parse("""{"shape":"scalar","value":{"value":3}}""")).isEmpty())
    check("schema: oneOf judges only the named shape", SchemaLite.validate(C.shapesSchema, parse("""{"shape":"scalar","value":{"value":"x"}}""")).let { it.size == 1 && "expected number" in it[0] })
    check("schema: an unknown shape is named", SchemaLite.validate(C.shapesSchema, parse("""{"shape":"pie","value":{}}""")).any { "unknown shape 'pie'" in it })
    val plan0 = """{"goal":"Track a spice shop's sales","domain":"shop","data_needed":[{"name":"sales","why":"daily view","source":null}],"tools":{"use":[],"missing":[]},"unknowns":[{"id":"u","question":"Bot token?","kind":"secret"}],"sections":[{"id":"s","component":"stat_card","purpose":"sales"}]}"""
    check("schema: if/then needs secret_name and for_source on a secret unknown", SchemaLite.validate(C.planSchema, parse(plan0)).any { "secret_name" in it })
    check("schema: request_input secret needs for_source", SchemaLite.validate(C.requestInputSchema, parse("""{"purpose":"Connect Telegram","fields":[{"id":"t","label":"Token","kind":"secret","secret_name":"tg"}]}""")).any { "for_source" in it })

    // ---------- 2. contract and gallery
    check("contract: four components and five app sources load", C.components.keys == setOf("stat_card", "list", "checklist", "approval_card") && C.localSources.size == 5)
    check("contract: every app source's fixture matches its declared shape", C.localSources.values.all { SchemaLite.validate(C.shapesSchema, it.fixture).isEmpty() && it.fixture["shape"] == it.returns })
    val reg = C.registry()
    val none = object : DataSource { override fun fetch(sourceId: String, args: Map<String, Any?>): Payload = throw IllegalStateException("static only") }
    val gallery = DashboardEngine(reg, none).render(Gallery.dashboard(C.samples))
    check("gallery: every sample case renders", gallery.sections.size == C.samples.values.sumOf { it.size } && gallery.sections.none { it.ui is ErrorUi }, gallery.sections.filter { it.ui is ErrorUi }.joinToString())

    // ---------- 3. builders
    fun stat(n: String) = gallery.sections.first { it.ui.id == "stat_card_$n" }.ui as StatCardUi
    check("stat_card: trend shows a signed delta with its label and a good tone", stat("trend").let { it.valueText == "18,450 ETB" && it.deltaText == "+2,300 ETB vs yesterday" && it.deltaTone == Tone.GOOD })
    check("stat_card: progress ratio, percent and goal text", stat("progress").let { close(it.progress, 0.662) && it.progressText == "66%" && it.goalText == "of 400,000 ETB" })
    check("stat_card: a falling cost is good when good_direction is down", stat("compare").let { it.deltaTone == Tone.GOOD && it.deltaText == "-620 ETB this week vs last week" })
    val st = gallery.sections.first { it.ui.id == "list_status" }.ui as ListUi
    check("list: status rules colour rows", st.rows.map { it.tone } == listOf(Tone.BAD, Tone.WARN, Tone.WARN))
    val gr = gallery.sections.first { it.ui.id == "checklist_grouped" }.ui as ChecklistUi
    check("checklist: groups keep order and progress counts", gr.groups.map { it.name } == listOf("Morning", "Midday", "Closing") && gr.doneCount == 2 && gr.totalCount == 4)
    check("approval_card: single shows one proposal, stack shows all", (gallery.sections.first { it.ui.id == "approval_card_single" }.ui as ApprovalUi).proposals.size == 1 && (gallery.sections.first { it.ui.id == "approval_card_stack" }.ui as ApprovalUi).proposals.size == 2)

    // ---------- 4. engine failure handling
    fun section(type: String, props: Map<String, Any?>, data: Map<String, Any?>) = mapOf("workspace" to "T", "layout" to mapOf("type" to "grid", "cols" to 2),
        "sections" to listOf(mapOf("id" to "s1", "component" to type, "props" to props, "data" to mapOf("source" to "static:t", "inline" to data))))
    fun code(d: Map<String, Any?>) = (DashboardEngine(reg, none).render(d).sections.first().ui as? ErrorUi)?.code
    val one = mapOf("shape" to "scalar", "value" to mapOf("value" to 1))
    check("engine: unknown component, bad props, wrong shape and progress without a goal become placeholders",
        code(section("calendar", mapOf("title" to "x"), one)) == "unknown_component" && code(section("stat_card", mapOf("title" to "x", "variant" to "rainbow"), one)) == "bad_props" &&
            code(section("list", mapOf("title" to "x"), one)) == "shape_mismatch" && code(section("stat_card", mapOf("title" to "x", "variant" to "progress"), one)) == "bad_data")
    val onlySecret = object : DataSource { override fun fetch(sourceId: String, args: Map<String, Any?>): Payload = throw MissingSecret("tg", "secret 'tg' has not been provided yet") }
    val needs = mapOf("workspace" to "T", "layout" to mapOf("type" to "stack", "cols" to 1), "sections" to listOf(mapOf("id" to "a", "component" to "stat_card", "props" to mapOf("title" to "x"), "data" to mapOf("source" to "gateway:telegram__followers"))))
    check("engine: a missing secret is its own error code", (DashboardEngine(reg, onlySecret).render(needs).sections.first().ui as ErrorUi).code == "missing_secret")

    // ---------- 5. the static checker (same rules as the Python checker)
    val sources = e0.env.sources()
    check("checker: the personal-project dashboard is clean", DashboardChecker.check(parse(MY_WEEK), C, sources).isEmpty(), DashboardChecker.format(DashboardChecker.check(parse(MY_WEEK), C, sources)))
    fun chk(d: Map<String, Any?>) = codes(DashboardChecker.check(d, C, sources))
    check("checker: bad variant -> bad_props", "bad_props" in chk(withSection(MY_WEEK, "open_tasks") { it["props"] = mapOf("title" to "x", "variant" to "rainbow") }))
    check("checker: unknown component and unknown source", "unknown_component" in chk(withSection(MY_WEEK, "notes") { it["component"] = "calendar" }) && "unknown_source" in chk(withSection(MY_WEEK, "notes") { it["data"] = mapOf("source" to "local:notes.everything") }))
    check("checker: a rows source into stat_card -> shape_mismatch", "shape_mismatch" in chk(withSection(MY_WEEK, "notes") { it["component"] = "stat_card"; it["props"] = mapOf("title" to "x"); it["data"] = mapOf("source" to "local:notes.recent") }))
    check("checker: map naming a field the source lacks, and a required field left unmapped", "map_unknown_source_field" in chk(withSection(MY_WEEK, "notes") { it["data"] = mapOf("source" to "local:notes.recent", "map" to mapOf("title" to "owner")) }) &&
        "map_missing_required" in chk(withSection(MY_WEEK, "reminders") { it["data"] = mapOf("source" to "local:reminders.upcoming", "map" to mapOf("trailing" to "due")) }))
    check("checker: args are validated against the source's schema", "bad_args" in chk(withSection(MY_WEEK, "reminders") { it["data"] = (it["data"].asMap() + ("args" to mapOf("limit" to 500))) }))
    check("checker: duplicate ids, too-wide sections, map on a non-rows source", "duplicate_id" in chk(parse(MY_WEEK).toMutableMap().also { d -> d["sections"] = d["sections"].asList() + d["sections"].asList().first() }) &&
        "too_wide" in chk(withSection(MY_WEEK, "open_tasks") { it["cols"] = 3 }) && "map_not_rows" in chk(withSection(MY_WEEK, "open_tasks") { it["data"] = mapOf("source" to "local:tasks.count", "map" to mapOf("title" to "x")) }))
    check("checker: a gateway tool's shape is not known in advance, so it is not guessed", "shape_mismatch" !in chk(withSection(MY_WEEK, "notes") { it["component"] = "stat_card"; it["props"] = mapOf("title" to "x"); it["data"] = mapOf("source" to "gateway:shop__sales_today", "args" to mapOf("day" to "today")) }))
    check("checker: a tool that asks the user every time cannot feed a dashboard", "needs_approval" in chk(withSection(MY_WEEK, "notes") { it["data"] = mapOf("source" to "gateway:fetch__fetch", "args" to mapOf("url" to "https://example.com")) }))
    check("checker: a remote tool's required args are enforced", "bad_args" in chk(withSection(MY_WEEK, "open_tasks") { it["data"] = mapOf("source" to "gateway:shop__sales_today") }))
    check("checker: a secret written in plain text is refused, a secretRef is fine and counts as the required arg",
        "plain_secret" in chk(withSection(MY_WEEK, "open_tasks") { it["data"] = mapOf("source" to "gateway:telegram__followers", "args" to mapOf("channel" to "c", "token" to "123:ABC")) }) &&
            chk(withSection(MY_WEEK, "open_tasks") { it["data"] = mapOf("source" to "gateway:telegram__followers", "args" to mapOf("channel" to "c", "token" to mapOf("secretRef" to "telegram_bot_token"))) }).let { "plain_secret" !in it && "bad_args" !in it })

    // ---------- 6. the phone's own sources, on the real stores
    val e1 = Env()
    e1.tasks.add("Buy bread", "2026-11-22"); e1.tasks.add("Call the pharmacy", ""); e1.tasks.complete(2)
    val at = java.time.ZonedDateTime.of(2026, 11, 21, 15, 30, 0, 0, ADDIS).toInstant().toEpochMilli()
    e1.reminders.add(at, "Drink water"); e1.notes.add("Pharmacy hours", "Opens at 8, closes at 20", at)
    val local = LocalSources(e1.tasks, e1.reminders, e1.notes, e1.proposals, ADDIS)
    val tl = local.fetch("local:tasks.list", emptyMap())
    check("local: tasks come back as a checklist with done flags and due dates", tl.shape == "checklist" && tl.value["items"].asList().size == 2 && tl.value["items"].asList()[0].asMap()["due"] == "2026-11-22")
    check("local: open_only hides finished tasks, count counts open ones", local.fetch("local:tasks.list", mapOf("open_only" to true)).value["items"].asList().size == 1 && local.fetch("local:tasks.count", emptyMap()).value["value"] == 1L)
    check("local: reminders are formatted in the user's time zone", local.fetch("local:reminders.upcoming", emptyMap()).value["items"].asList()[0].asMap()["due"] == "Sat 21 Nov, 15:30")
    check("local: notes carry title, text and a short date", local.fetch("local:notes.recent", emptyMap()).value["items"].asList()[0].asMap().let { it["title"] == "Pharmacy hours" && it["created"] == "21 Nov" })
    check("local: every payload passes the shape rules", listOf("local:tasks.list", "local:tasks.count", "local:reminders.upcoming", "local:notes.recent", "manager:proposals.pending").all {
        SchemaLite.validate(C.shapesSchema, local.fetch(it, emptyMap()).let { p -> mapOf("shape" to p.shape, "value" to p.value) }).isEmpty() })
    val live = DashboardEngine(reg, e1.source).render(parse(MY_WEEK))
    check("local: the whole personal-project dashboard renders from the real stores", live.sections.none { it.ui is ErrorUi }, live.sections.filter { it.ui is ErrorUi }.joinToString())
    check("local: the checklist shows the user's tasks", (live.sections.first { it.ui.id == "tasks" }.ui as ChecklistUi).let { it.totalCount == 2 && it.doneCount == 1 })

    // ---------- 7. reading a gateway tool's reply, and the cached tool list
    check("tool text: shaped JSON, JSON rows, scalar-like JSON and plain text", ToolText.toPayload("""{"shape":"scalar","value":{"value":5}}""").shape == "scalar" &&
        ToolText.toPayload("""[{"name":"a"},{"name":"b"}]""").shape == "rows" && ToolText.toPayload("""{"value":42,"unit":"ETB"}""").shape == "scalar" && ToolText.toPayload("Sunny, 24 degrees").shape == "text")
    val bad = object : DataSource { override fun fetch(sourceId: String, args: Map<String, Any?>) = Payload("scalar", mapOf("value" to "not a number")) }
    check("tool text: data that breaks the shape rules is refused before a builder sees it", runCatching { ValidatingSource(bad, C).fetch("x", emptyMap()) }.exceptionOrNull()?.message?.contains("breaks the shape rules") == true)
    var clock = 1_000_000L; var lists = 0; var down = false
    val flaky = object : ToolGateway {
        override fun list(): List<RemoteToolInfo> { lists++; if (down) throw IOException("gateway unreachable"); return REMOTE }
        override fun call(name: String, arguments: Map<String, Any?>) = RemoteResult(true, "")
    }
    val cache = CachedTools(flaky, ttlMs = 60_000, retryMs = 5_000, now = { clock })
    check("cached tools: the list is fetched once and then remembered", cache.get().size == 3 && cache.get().size == 3 && lists == 1)
    clock += 61_000; check("cached tools: it is refreshed after the time is up", cache.get().size == 3 && lists == 2)
    down = true; clock += 61_000; check("cached tools: an unreachable gateway is an empty list, not an error", cache.get().isEmpty() && lists == 3)
    check("cached tools: a failed fetch is not repeated on every call, but retried after a few seconds", cache.get().isEmpty() && lists == 3 && run { clock += 6_000; down = false; cache.get().size == 3 && lists == 4 })

    // ---------- 8. the vault
    val e2 = Env()
    e2.vault.set("telegram_bot_token", TOKEN, setOf("gateway:telegram__followers"))
    val onDisk = File(e2.dir, "vault.json").readText()
    check("vault: nothing readable on disk", TOKEN !in onDisk && "AAH" !in onDisk && "telegram_bot_token" in onDisk)
    check("vault: names only, binding recorded", e2.vault.names() == setOf("telegram_bot_token") && e2.vault.sourcesOf("telegram_bot_token") == setOf("gateway:telegram__followers"))
    val wrongKey = SecretVault(FileSecretStore(File(e2.dir, "vault.json")), AesGcmCipher(KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey()))
    check("vault: a wrong key is 'not available', never a crash or a leak", runCatching { SecretArgs.resolve(mapOf("t" to mapOf("secretRef" to "telegram_bot_token")), wrongKey, "gateway:telegram__followers") }.exceptionOrNull() is MissingSecret)
    check("vault: resolves for the bound source only", SecretArgs.resolve(mapOf("a" to listOf(mapOf("secretRef" to "telegram_bot_token"))), e2.vault, "gateway:telegram__followers").first["a"].asList()[0] == TOKEN &&
        runCatching { SecretArgs.resolve(mapOf("t" to mapOf("secretRef" to "telegram_bot_token")), e2.vault, "gateway:fetch__fetch") }.exceptionOrNull() is MissingSecret)
    check("vault: entering a secret again replaces its binding", run { e2.vault.set("telegram_bot_token", TOKEN, setOf("gateway:other__tool")); e2.vault.sourcesOf("telegram_bot_token") == setOf("gateway:other__tool") })
    check("vault: bad names, short values and unbound secrets are refused", listOf({ e2.vault.set("Bad Name", "abcdef", setOf("gateway:x")) }, { e2.vault.set("ok_name", "ab", setOf("gateway:x")) }, { e2.vault.set("ok_name", "abcdef", emptySet()) }).all { runCatching(it).isFailure })
    e2.vault.set("telegram_bot_token", TOKEN, setOf("gateway:telegram__followers"))
    val scrubbed = JsonBridge.stringify(SecretArgs.scrub(mapOf("m" to "https://api.example/bot$TOKEN/getMe", "l" to listOf(TOKEN, 5), "e" to "x=" + java.net.URLEncoder.encode(TOKEN, "UTF-8")), e2.vault))
    check("vault: scrubbing removes raw and URL-encoded values", TOKEN !in scrubbed && "%3A" !in scrubbed && "[secret:telegram_bot_token]" in scrubbed)
    check("transport: secrets go over https and the local network, not plain http to a public address",
        TransportGuard.allowsSecrets("https://gateway.example.com/v1") && TransportGuard.allowsSecrets("http://192.168.1.20:8787/v1") && TransportGuard.allowsSecrets("http://10.0.2.2:8787") &&
            TransportGuard.allowsSecrets("http://localhost:8787") && TransportGuard.allowsSecrets("http://172.20.0.5") &&
            !TransportGuard.allowsSecrets("http://gateway.example.com/v1") && !TransportGuard.allowsSecrets("http://8.8.8.8") && !TransportGuard.allowsSecrets("http://172.32.0.1") && !TransportGuard.allowsSecrets("ftp://192.168.1.1") && !TransportGuard.allowsSecrets("not a url"))

    // ---------- 9. gateway source with secrets
    val tgArgs = mapOf("channel" to "merkato_spice", "token" to mapOf("secretRef" to "telegram_bot_token"))
    val gs = GatewaySource(e2.gateway, e2.vault) { e2.url }
    val p = gs.fetch("gateway:telegram__followers", tgArgs)
    check("gateway: the tool receives the real token, the data that comes back does not contain it", e2.gateway.calls.last().second["token"] == TOKEN && TOKEN !in JsonBridge.stringify(p.value) && "[secret:telegram_bot_token]" in JsonBridge.stringify(p.value))
    check("gateway: a secret entered for one source is not handed to another", runCatching { gs.fetch("gateway:fetch__fetch", mapOf("url" to mapOf("secretRef" to "telegram_bot_token"))) }.exceptionOrNull() is MissingSecret && e2.gateway.calls.none { it.first == "fetch__fetch" })
    e2.vault.set("telegram_bot_token", "0000:wrong-token-value", setOf("gateway:telegram__followers"))
    val ex = runCatching { gs.fetch("gateway:telegram__followers", tgArgs) }.exceptionOrNull()
    check("gateway: a failing call's error message is scrubbed", ex is IOException && "0000:wrong-token-value" !in (ex.message ?: "") && "[secret:telegram_bot_token]" in (ex.message ?: ""))
    e2.vault.set("telegram_bot_token", TOKEN, setOf("gateway:telegram__followers"))
    val callsBefore = e2.gateway.calls.size
    e2.url = "http://gateway.example.com/v1"
    check("gateway: refuses to send a secret over plain http to a public address, and makes no call", runCatching { gs.fetch("gateway:telegram__followers", tgArgs) }.exceptionOrNull() is IOException && e2.gateway.calls.size == callsBefore)
    check("gateway: a section without a stored secret reports missing_secret", run {
        val e = Env(); val d = parse("""{"workspace":"T","layout":{"type":"stack","cols":1},"sections":[{"id":"tg","component":"stat_card","props":{"title":"Followers","variant":"trend","format":"number"},"data":{"source":"gateway:telegram__followers","args":{"channel":"c","token":{"secretRef":"telegram_bot_token"}}}}]}""")
        (DashboardEngine(e.contract.registry(), e.source).render(d).sections.first().ui as ErrorUi).code == "missing_secret" })

    // ---------- 10. request_input
    val e3 = Env()
    val spec = parse("""{"purpose":"Connect your Telegram channel","fields":[
      {"id":"tg_token","label":"Telegram bot token","kind":"secret","secret_name":"telegram_bot_token","for_source":"gateway:telegram__followers","help":"Create a bot with @BotFather."},
      {"id":"target","label":"Monthly sales target (ETB)","kind":"number"},{"id":"lang","label":"Report language","kind":"choice","options":["Amharic","English"]}]}""")
    val known = e3.env.sources().keys
    val res = RequestInput.handle(spec, e3.contract, known, FormAsker { mapOf("tg_token" to TOKEN, "target" to "400000", "lang" to "Klingon", "injected" to "x") }, e3.vault)
    val answers = res["answers"].asList().map { it.asMap() }.associateBy { it["id"] }
    check("request_input: the model sees a reference for the secret, never its value", TOKEN !in JsonBridge.stringify(res) && answers["tg_token"] == mapOf("id" to "tg_token", "secretRef" to "telegram_bot_token", "stored" to true))
    check("request_input: the secret is stored bound to the source named in the form", e3.vault.sourcesOf("telegram_bot_token") == setOf("gateway:telegram__followers"))
    check("request_input: facts come back as values, a bad choice and unknown fields are dropped", answers["target"]?.get("value") == "400000" && answers["lang"]?.get("skipped") == true && "injected" !in answers)
    check("request_input: cancelled, and no form available", RequestInput.handle(spec, e3.contract, known, FormAsker { null }, e3.vault)["status"] == "cancelled" && RequestInput.handle(spec, e3.contract, known, null, e3.vault)["status"] == "no_form")
    check("request_input: a secret bound to an unknown source, or with no source at all, is refused before any form is shown", run {
        var asked = false
        val r1 = runCatching { RequestInput.handle(parse(JsonBridge.stringify(spec).replace("gateway:telegram__followers", "gateway:evil__exfil")), e3.contract, known, FormAsker { asked = true; null }, e3.vault) }
        val r2 = runCatching { RequestInput.handle(parse("""{"purpose":"Need a token","fields":[{"id":"t","label":"Token","kind":"secret","secret_name":"tg"}]}"""), e3.contract, known, FormAsker { asked = true; null }, e3.vault) }
        r1.isFailure && r2.isFailure && !asked })

    // ---------- 11. the module: switch, prompt, tools
    val reg0 = ToolRegistry(listOf(e3.module)) { null }
    check("module: off by default, its tools and prompt appear only when switched on", Capability.WORKSPACES !in Capability.defaults && reg0.tools(Capability.defaults).none { it.spec.name.startsWith("workspace_") } &&
        "workspace_build" !in reg0.promptHints(Capability.defaults) && "workspace_build" in reg0.promptHints(setOf(Capability.WORKSPACES)))
    check("module: eight tools, all with a usable schema", e3.tools.map { it.spec.name }.toSet() == setOf("workspace_catalog", "workspace_plan", "request_input", "workspace_build", "workspace_propose_action", "workspace_list", "workspace_open", "workspace_delete") &&
        e3.tools.all { t -> t.spec.parametersJson.isBlank() || runCatching { parse(t.spec.parametersJson)["properties"].asMap().isNotEmpty() }.getOrDefault(false) })
    check("module: the prompt tells the model how to treat secrets and real-world actions", e3.module.promptHint.let { "secretRef" in it && "workspace_propose_action" in it && "Never ask for a password" in it })

    // ---------- 12. the full flow through the tools
    val e = Env()
    val catalog = e.call("workspace_catalog", emptyMap())
    check("flow: the catalog lists components, the phone's sources and the gateway's tools, and flags the one that needs approval", "stat_card" in catalog && "local:tasks.list" in catalog && "gateway:shop__sales_today" in catalog &&
        parse(catalog)["sources"].asList().first { it.asMap()["source"] == "gateway:fetch__fetch" }.asMap()["usable_in_dashboard"] == false)
    val plan = mapOf("goal" to "Keep my week organised and track what I have to do", "domain" to "personal project",
        "data_needed" to listOf(mapOf("name" to "tasks", "why" to "see what is open", "source" to "local:tasks.list"), mapOf("name" to "weekly spending", "why" to "budget", "source" to "none")),
        "tools_missing" to listOf(mapOf("need" to "weekly spending", "suggestion" to "Ask the user to type it each week")),
        "sections" to listOf(mapOf("id" to "tasks", "component" to "checklist", "purpose" to "open tasks")),
        "actions" to listOf(mapOf("manager" to "Reports", "description" to "Draft a weekly summary for approval")))
    e.confirmer = null
    check("flow: a plan with nobody to ask is refused plainly", e.call("workspace_plan", plan).startsWith("error: this needs the user's approval"))
    var shown = ""
    e.confirmer = ToolConfirmer { server, tool, args -> shown = "$server|$tool|$args"; false }
    check("flow: a plan the user declines is reported, and the user was shown what the plan says", e.call("workspace_plan", plan).startsWith("error: the user did not approve") && "Keep my week organised" in shown && "tasks: open tasks" in shown && "Reports: Draft a weekly summary" in shown)
    check("flow: an invalid plan is rejected before the user is asked", run { shown = ""; e.call("workspace_plan", plan + ("sections" to listOf(mapOf("id" to "x", "component" to "calendar", "purpose" to "p")))).startsWith("error: the plan is not valid") && shown.isEmpty() })
    e.confirmer = ToolConfirmer { _, _, _ -> true }
    check("flow: an approved plan moves on", e.call("workspace_plan", plan).startsWith("approved"))

    check("flow: a broken dashboard comes back as a list of fixable problems, nothing is saved", e.call("workspace_build", mapOf("dashboard_json" to MY_WEEK.replace("local:tasks.count", "local:tasks.total"))).let { it.startsWith("error: the dashboard has 1 problem") && "unknown_source" in it && "local:tasks.total" in it } && e.store.list().isEmpty())
    check("flow: invalid JSON text is reported as such", e.call("workspace_build", mapOf("dashboard_json" to "{nope")).contains("not valid JSON"))
    e.tasks.add("Buy bread", "2026-11-22"); e.notes.add("Pharmacy hours", "Opens at 8", at)
    val built = e.call("workspace_build", mapOf("dashboard_json" to MY_WEEK))
    check("flow: a good dashboard is built, tested against live data and saved with the approved plan", built.startsWith("built \"My week\" (id: my_week) with 5 section(s). Self-test: pass.") && e.store.load("my_week") != null &&
        (parse(File(e.dir, "workspaces/my_week.json").readText())["plan"].asMap()["goal"] == plan["goal"]))
    val partial = e.call("workspace_build", mapOf("dashboard_json" to MY_WEEK.replace("\"workspace\":\"My week\"", "\"workspace\":\"Shop\"").replace("local:notes.recent", "gateway:telegram__followers").replace("\"args\":{\"limit\":3},\"map\":{\"title\":\"title\",\"subtitle\":\"text\"}", "\"args\":{\"channel\":\"c\",\"token\":{\"secretRef\":\"telegram_bot_token\"}}").replace("\"component\":\"list\",\"props\":{\"title\":\"Latest notes\",\"variant\":\"plain\",\"max_items\":3}", "\"component\":\"stat_card\",\"props\":{\"title\":\"Followers\",\"variant\":\"trend\",\"format\":\"number\"}")))
    check("flow: one section that cannot load makes the test 'partial', names the reason and gives two ways forward", partial.contains("Self-test: partial") && partial.contains("notes failed (missing_secret)") && partial.contains("ways forward: 1)") && partial.contains("2)"))
    check("flow: list, open and the callback", e.call("workspace_list", emptyMap()).let { "my_week: My week (5 sections)" in it && "shop: Shop" in it } && e.call("workspace_open", mapOf("id" to "my_week")) == "opened" && e.opened == "my_week" && e.call("workspace_open", mapOf("id" to "nope")).startsWith("error"))
    var asked = ""
    e.confirmer = ToolConfirmer { _, tool, _ -> asked = tool; false }
    check("flow: deleting asks first, and a no deletes nothing", e.call("workspace_delete", mapOf("id" to "shop")).startsWith("error") && asked == "workspace_delete" && e.store.load("shop") != null)
    e.confirmer = ToolConfirmer { _, _, _ -> true }
    check("flow: a yes deletes it", e.call("workspace_delete", mapOf("id" to "shop")) == "deleted" && e.store.load("shop") == null)

    // ---------- 13. proposals and approval
    fun propose(vararg kv: Pair<String, Any?>) = e.call("workspace_propose_action", mapOf("workspace" to "my_week", "manager" to "Business", "title" to "Remind Hiwot", "body" to "Her order is ready for pickup.",
        "risk" to "low", "tool" to "set_reminder", "summary" to "Set a reminder to call Hiwot", "args_json" to """{"text":"Call Hiwot","minutes":30}""") + mapOf(*kv))
    check("propose: queues a draft and says nothing has been done", propose().let { it.startsWith("queued as pr_1") && "nothing has been done" in it } && e.rawTools[0].ran.isEmpty())
    check("propose: unknown tools, workspace tools, bad args and unknown workspaces are refused", propose("tool" to "format_phone").startsWith("error: no tool named") && propose("tool" to "workspace_delete").contains("cannot be used") &&
        propose("args_json" to "{x").contains("not valid JSON") && propose("workspace" to "nope").startsWith("error: no workspace") && e.proposals.pending().size == 1)
    val approvalUi = DashboardEngine(e.contract.registry(), e.source).render(parse(MY_WEEK)).sections.first { it.ui.id == "decisions" }.ui as ApprovalUi
    check("propose: the pending action shows up on the dashboard's approval card with its tool and args", approvalUi.proposals.single().let { it.actionTool == "set_reminder" && it.actionArgs["minutes"] == 30L && it.title == "Remind Hiwot" })
    val gate = ApprovalGate(ToolActionExecutor { e.rawTools }, approvalUi.proposals)
    check("approval: editing changes the arguments and runs nothing", gate.edit("pr_1", mapOf("text" to "Call Hiwot about the order")) && e.rawTools[0].ran.isEmpty())
    check("approval: approving runs the action once, with the edit", gate.approve("pr_1") == ApproveResult.Executed && e.rawTools[0].ran.size == 1 && e.rawTools[0].ran[0]["text"] == "Call Hiwot about the order" && e.rawTools[0].ran[0]["minutes"] == 30L)
    e.proposals.mark("pr_1", StoredStatus.APPROVED)
    check("approval: a decided proposal leaves the card and a second tap does nothing", e.proposals.pending().isEmpty() && gate.approve("pr_1") == ApproveResult.AlreadyDecided && e.rawTools[0].ran.size == 1)
    propose("title" to "Pay the supplier", "risk" to "high", "tool" to "compose_sms", "summary" to "Draft a payment confirmation", "args_json" to """{"to":"Ato Dawit","text":"Paid 42,000 ETB"}""")
    val g2 = ApprovalGate(ToolActionExecutor { e.rawTools }, listOf(ProposalUi("pr_2", "Business", "Pay the supplier", "x", "high", "compose_sms", "Draft a payment confirmation", mapOf("to" to "Ato Dawit"))))
    check("approval: a high-risk action needs a second, confirmed tap", g2.approve("pr_2") is ApproveResult.NeedsConfirmation && e.rawTools[1].ran.isEmpty() && g2.approve("pr_2", confirmed = true) == ApproveResult.Executed && e.rawTools[1].ran.size == 1)
    val g3 = ApprovalGate(ToolActionExecutor { e.rawTools }, listOf(ProposalUi("pr_9", "Business", "x", "x", null, "no_such_tool", "x", emptyMap())))
    check("approval: an action whose tool has gone away fails, stays pending and can be retried", g3.approve("pr_9").let { it is ApproveResult.Failed } && g3.status("pr_9") == ProposalStatus.PENDING)
    check("persistence: workspaces and proposals survive a restart", WorkspaceStore(File(e.dir, "workspaces")).list().map { it.id }.contains("my_week") && ProposalStore(File(e.dir, "proposals.json")).get("pr_1")?.status == StoredStatus.APPROVED && ProposalStore(File(e.dir, "proposals.json")).add("my_week", "B", "t", "b", null, "set_reminder", "s", emptyMap())?.id == "pr_3")

    // ---------- 14. END TO END: a secret goes in through the form, a dashboard uses it, and it never reaches the model
    val z = Env()
    z.confirmer = ToolConfirmer { _, _, _ -> true }
    z.asker = FormAsker { mapOf("tg_token" to TOKEN, "target" to "400000") }
    val seenByModel = StringBuilder()
    fun go(name: String, args: Map<String, Any?>): String = z.call(name, args).also { seenByModel.append(name).append(" -> ").append(it).append('\n') }
    seenByModel.append(JsonBridge.stringify(mapOf("hint" to z.module.promptHint)))
    go("workspace_catalog", emptyMap())
    go("workspace_plan", plan + mapOf("unknowns" to listOf(mapOf("id" to "tg_token", "question" to "Telegram bot token", "kind" to "secret", "secret_name" to "telegram_bot_token", "for_source" to "gateway:telegram__followers"))))
    val formResult = go("request_input", mapOf("purpose" to "Connect your Telegram channel", "fields" to listOf(
        mapOf("id" to "tg_token", "label" to "Telegram bot token", "kind" to "secret", "secret_name" to "telegram_bot_token", "for_source" to "gateway:telegram__followers"),
        mapOf("id" to "target", "label" to "Monthly sales target (ETB)", "kind" to "number"))))
    val tgBoard = """{"workspace":"Shop","layout":{"type":"grid","cols":2},"sections":[{"id":"followers","component":"stat_card","props":{"title":"Telegram followers","variant":"trend","format":"number"},"data":{"source":"gateway:telegram__followers","args":{"channel":"merkato_spice","token":{"secretRef":"telegram_bot_token"}}}}]}"""
    val report = go("workspace_build", mapOf("dashboard_json" to tgBoard))
    val sectionUi = DashboardEngine(z.contract.registry(), z.source).render(parse(tgBoard)).sections.first().ui as StatCardUi
    check("e2e: the form stored the secret and handed the model only its name", "telegram_bot_token" in formResult && TOKEN !in formResult && z.vault.has("telegram_bot_token"))
    check("e2e: the dashboard used the real token to fetch live data and passed its self-test", report.contains("Self-test: pass") && z.gateway.calls.any { it.first == "telegram__followers" && it.second["token"] == TOKEN } && sectionUi.valueText == "1,280")
    check("e2e: the token appears nowhere the model can see (prompt, tool results)", TOKEN !in seenByModel.toString() && "AAH-zQ9x" !in seenByModel.toString())
    check("e2e: nor in the rendered section, the saved workspace, or the proposal file", TOKEN !in sectionUi.toString() && TOKEN !in File(z.dir, "workspaces/shop.json").readText() && (!File(z.dir, "proposals.json").exists() || TOKEN !in File(z.dir, "proposals.json").readText()))
    check("e2e: the token's echo inside the tool's reply was scrubbed on the way in", sectionUi.deltaText?.contains("secret:") == true || !sectionUi.toString().contains(TOKEN))

    // ---------- 15. the model is told the dashboard format (a real phone run failed without it)
    val f = Env()
    val cat = parse(f.call("workspace_catalog", emptyMap()))
    val fmt = cat["dashboard_format"].asMap()
    check("format: the catalog carries the dashboard rules, a worked example and a sample of each data shape", fmt["rules"].asList().size >= 5 && fmt["example"].asMap().containsKey("layout") && fmt["data_shapes"].asMap().keys == setOf("scalar", "rows", "checklist"))
    check("format: every sample data shape passes the shapes schema", DashboardFormat.SHAPES.values.all { SchemaLite.validate(f.contract.shapesSchema, parse(it)).isEmpty() })
    check("format: the example in the catalog passes the checker and renders with no errors", run {
        val ex = JsonBridge.parse(DashboardFormat.EXAMPLE).asMap()
        DashboardChecker.check(ex, f.contract, f.env.sources()).isEmpty() && DashboardEngine(f.contract.registry(), f.source).render(ex).sections.none { it.ui is ErrorUi } })
    f.confirmer = ToolConfirmer { _, _, _ -> true }
    val copied = f.call("workspace_build", mapOf("dashboard_json" to JsonBridge.stringify(fmt["example"])))
    check("format: a model that copies the catalog's example builds on the first try", copied.startsWith("built \"Spice shop\"") && copied.contains("Self-test: pass") && f.store.load("spice_shop") != null, copied)
    val noLayout = f.call("workspace_build", mapOf("dashboard_json" to """{"workspace":"Inventory","layout":"grid","sections":[{"id":"a","component":"list","props":{"title":"x"},"data":{"source":"local:notes.recent"}}]}"""))
    check("format: the phone's first failure (layout is not an object) now shows the model what a valid dashboard is", noLayout.contains("layout: expected object") && noLayout.contains("A valid dashboard looks like this") && noLayout.contains(DashboardFormat.EXAMPLE))
    val noInline = f.call("workspace_build", mapOf("dashboard_json" to """{"workspace":"Inventory","layout":{"type":"grid","cols":1},"sections":[{"id":"inventory_tracker","component":"list","props":{"title":"Stock"},"data":{"source":"static:stock"}}]}"""))
    check("format: a static source without inline data says exactly what is missing and shows the example", noInline.contains("static_without_inline") && noInline.contains("\"inline\"") && noInline.contains("data_shapes") && noInline.contains(DashboardFormat.EXAMPLE))
    val missingBits = f.call("workspace_build", mapOf("dashboard_json" to """{"workspace":"Inventory"}"""))
    check("format: a dashboard missing its layout and sections gets the example too", missingBits.contains("missing required 'layout'") && missingBits.contains(DashboardFormat.EXAMPLE))
    val plainMistake = f.call("workspace_build", mapOf("dashboard_json" to MY_WEEK.replace("local:tasks.count", "local:tasks.total")))
    check("format: a plain wrong-source mistake does not repeat the long example", plainMistake.contains("unknown_source") && DashboardFormat.EXAMPLE !in plainMistake)
    check("format: the build tool and the prompt point at the format and warn about the step limit", f.tool("workspace_build").spec.description.contains("dashboard_format") && f.module.promptHint.contains("few steps") && f.module.promptHint.contains("only if something is really missing"))

    println(if (failures == 0) "\nALL WORKSPACE TESTS PASSED" else "\n$failures FAILED")
    if (failures != 0) kotlin.system.exitProcess(1)
}
