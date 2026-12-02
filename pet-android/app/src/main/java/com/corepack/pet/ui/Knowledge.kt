package com.corepack.pet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corepack.pet.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Calls the gateway's /knowledge routes with the phone's token. Blocking: use it from Dispatchers.IO. */
class KnowledgeClient(private val baseUrl: () -> String, private val token: () -> String) {
    fun call(method: String, path: String): JSONObject {
        val c = URL(baseUrl().trim().trimEnd('/') + "/knowledge" + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 6_000
            c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer " + token())
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException(failure(code, text))
            return JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    private fun failure(code: Int, text: String): String {
        val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
        return when (code) {
            401 -> "The gateway did not accept the phone's token."
            403 -> "Only the owner's token can manage knowledge."
            404 -> "This gateway has no knowledge routes yet. Update it and restart it."
            else -> msg ?: "The gateway answered $code."
        }
    }
}

private class LayerStat(val chunks: Int, val sources: Int)
private class Check(val status: String, val what: String, val detail: String)
private class Entry(val id: Long, val title: String, val preview: String, val source: String)

private val LAYERS = listOf("core" to "Core", "project" to "Project", "memory" to "Memory", "dynamic" to "Dynamic")

/** Knowledge Center: overview with diagnosis, then one tab per layer to look through and delete entries. */
@Composable
fun KnowledgeScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val client = remember { KnowledgeClient({ Prefs.baseUrl(ctx) }, { Prefs.token(ctx) }) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var version by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    var stats by remember { mutableStateOf<Map<String, LayerStat>>(emptyMap()) }
    var bytes by remember { mutableStateOf(0L) }
    var checks by remember { mutableStateOf<List<Check>>(emptyList()) }
    var byLayer by remember { mutableStateOf<Map<String, List<Entry>>>(emptyMap()) }
    var confirmClear by remember { mutableStateOf(false) }
    val names = listOf("Overview") + LAYERS.map { it.second }

    LaunchedEffect(tab, version, tick) {
        confirmClear = false
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                if (tab == 0) {
                    Pair<JSONObject, JSONObject?>(client.call("GET", "/stats"), client.call("GET", "/diag"))
                } else {
                    Pair<JSONObject, JSONObject?>(client.call("GET", "/${LAYERS[tab - 1].first}?limit=100"), null)
                }
            }
        }
        outcome.onFailure { problem = it.message ?: "Could not reach the gateway." }
        outcome.onSuccess { (first, second) ->
            problem = null
            if (tab == 0) {
                val layers = first.optJSONObject("layers")
                stats = LAYERS.associate { (key, _) ->
                    val o = layers?.optJSONObject(key)
                    key to LayerStat(o?.optInt("chunks", 0) ?: 0, o?.optInt("sources", 0) ?: 0)
                }
                bytes = first.optLong("bytes", 0L)
                val arr = second?.optJSONArray("checks")
                checks = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { Check(it.optString("status"), it.optString("what"), it.optString("detail")) }
                }
            } else {
                val arr = first.optJSONArray("items")
                val parsed = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { Entry(it.optLong("id"), it.optString("title"), it.optString("preview"), it.optString("source")) }
                }
                byLayer = byLayer + (LAYERS[tab - 1].first to parsed)
            }
        }
    }

    fun act(method: String, path: String) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.call(method, path) } }
            r.onFailure { problem = it.message ?: "That did not work." }
            version++
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 21.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassButton("Back", onBack) { BackIcon() }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEachIndexed { i, name ->
                    val shape = RoundedCornerShape(22.dp)
                    val base = Modifier.height(44.dp)
                    Box(
                        (if (i == tab) base.tinted(Tints.Violet, shape) else base.glass(shape))
                            .clickable(onClickLabel = "Show $name", role = Role.Tab) { tab = i }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) { Txt(name, if (i == tab) Tints.Violet.ink else Ink, 13.sp, weight = FontWeight.SemiBold) }
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(21.dp, 8.dp, 21.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            problem?.let { msg ->
                item {
                    Box(Modifier.fillMaxWidth().tinted(Tints.Rose, RoundedCornerShape(30.dp)).padding(21.dp)) {
                        Txt(msg, Tints.Rose.ink, 14.sp)
                    }
                }
            }
            if (tab == 0) {
                items(LAYERS, key = { it.first }) { (key, label) ->
                    val s = stats[key]
                    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(30.dp)).padding(horizontal = 21.dp, vertical = 16.dp)) {
                        Txt(label, Ink, 15.sp, weight = FontWeight.SemiBold)
                        Txt("${s?.chunks ?: 0} chunks from ${s?.sources ?: 0} sources", Muted, 13.sp, Modifier.padding(top = 2.dp))
                    }
                }
                item { Txt("Storage used: ${bytes / 1024} KB", Muted, 13.sp, Modifier.padding(horizontal = 8.dp)) }
                items(checks, key = { it.what }) { c ->
                    val t = when (c.status) {
                        "ok" -> Tints.Mint
                        "fail" -> Tints.Rose
                        else -> Tints.Peach
                    }
                    Column(Modifier.fillMaxWidth().tinted(t, RoundedCornerShape(30.dp)).padding(horizontal = 21.dp, vertical = 14.dp)) {
                        Txt(c.what, t.ink, 15.sp, weight = FontWeight.SemiBold)
                        Txt(c.detail, t.ink.copy(alpha = 0.85f), 13.sp)
                    }
                }
            } else {
                val (key, label) = LAYERS[tab - 1]
                val entries = byLayer[key].orEmpty()
                if (key == "dynamic") {
                    item { Txt("This layer is a cache: entries expire on their own after about a day.", Muted, 13.sp, Modifier.padding(horizontal = 8.dp)) }
                }
                if (entries.isEmpty() && problem == null) item { EmptyCard("Nothing in $label yet.") }
                items(entries, key = { it.id }) { e ->
                    Row(
                        Modifier.fillMaxWidth().glass(RoundedCornerShape(30.dp)).padding(horizontal = 21.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Txt(e.title.ifBlank { e.source.ifBlank { "Untitled" } }, Ink, 15.sp, weight = FontWeight.SemiBold)
                            Txt(e.preview, Muted, 13.sp, Modifier.padding(top = 2.dp), maxLines = 3)
                        }
                        Box(
                            Modifier.height(40.dp).tinted(Tints.Rose, RoundedCornerShape(20.dp))
                                .clickable(onClickLabel = "Delete this entry", role = Role.Button) { act("DELETE", "/item/${e.id}") }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) { Txt("Delete", Tints.Rose.ink, 13.sp, weight = FontWeight.SemiBold) }
                    }
                }
                if (entries.isNotEmpty()) {
                    item {
                        val tint = if (confirmClear) Tints.Rose else Tints.Peach
                        Box(
                            Modifier.fillMaxWidth().height(48.dp).tinted(tint, RoundedCornerShape(24.dp))
                                .clickable(onClickLabel = "Clear the $label layer", role = Role.Button) {
                                    if (confirmClear) {
                                        confirmClear = false
                                        act("DELETE", "/$key")
                                    } else {
                                        confirmClear = true
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Txt(
                                if (confirmClear) "Tap again to delete everything in $label" else "Clear the $label layer",
                                tint.ink, 14.sp, weight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}
