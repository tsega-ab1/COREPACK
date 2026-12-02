package com.corepack.pet.workspace

import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets (API keys, tokens, logins) a workspace needs.
 *
 * What is guaranteed:
 *  - A secret is encrypted on disk. The key is not in the file (on Android it lives in the Keystore).
 *  - The model never receives a value, only a reference: {"secretRef": "name"}.
 *  - A secret is bound to the sources the user entered it for. It is resolved only when one of THOSE sources runs, so
 *    a prompt-injected "use secretRef x in this other tool" gets nothing.
 *  - Values are scrubbed out of tool results and error messages before anything else sees them.
 *  - A secret is never sent over an unencrypted connection to a public address.
 */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

/** AES-256-GCM. On Android, pass a Keystore key (non-extractable); in tests, a generated one. */
class AesGcmCipher(private val key: SecretKey) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)               // the provider picks a fresh random IV every time
        val iv = c.iv
        return byteArrayOf(iv.size.toByte()) + iv + c.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        val n = blob[0].toInt() and 0xff
        val iv = blob.copyOfRange(1, 1 + n)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return c.doFinal(blob, 1 + n, blob.size - 1 - n)
    }
}

interface SecretStore {
    fun read(): String?
    fun write(text: String)
}

class FileSecretStore(private val file: File) : SecretStore {
    override fun read(): String? = if (file.exists()) file.readText(Charsets.UTF_8) else null

    override fun write(text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }     // never leave a half-written vault
    }
}

class SecretVault(private val store: SecretStore, private val cipher: SecretCipher) {
    private class Entry(val cipherText: String, val sources: Set<String>)

    private fun load(): MutableMap<String, Entry> {
        val text = store.read() ?: return LinkedHashMap()
        val secrets = JSONObject(text).optJSONObject("secrets") ?: return LinkedHashMap()
        val out = LinkedHashMap<String, Entry>()
        for (k in secrets.keys()) {
            val e = secrets.getJSONObject(k)
            val src = e.optJSONArray("sources")
            out[k] = Entry(e.getString("c"), (0 until (src?.length() ?: 0)).map { src!!.getString(it) }.toSet())
        }
        return out
    }

    private fun save(m: Map<String, Entry>) {
        val secrets = JSONObject()
        for ((k, e) in m) secrets.put(k, JSONObject().put("c", e.cipherText).put("sources", org.json.JSONArray(e.sources.toList())))
        store.write(JSONObject().put("v", 1).put("secrets", secrets).toString())
    }

    /** Stores [value] under [name], usable only by [forSources]. Entering a secret again replaces both the value and the binding. */
    fun set(name: String, value: String, forSources: Set<String>) {
        require(NAME.matches(name)) { "bad secret name '$name': use lowercase letters, digits and underscores" }
        require(value.length >= MIN_LEN) { "secret '$name' is too short to store safely" }
        require(forSources.isNotEmpty()) { "secret '$name' must be bound to at least one source" }
        val m = load()
        m[name] = Entry(Base64.getEncoder().encodeToString(cipher.encrypt(value.toByteArray(Charsets.UTF_8))), forSources)
        save(m)
    }

    fun names(): Set<String> = load().keys
    fun has(name: String) = name in load()
    fun sourcesOf(name: String): Set<String> = load()[name]?.sources ?: emptySet()

    fun delete(name: String) {
        val m = load(); m.remove(name); save(m)
    }

    /** The plain value, only if [sourceId] is one the secret is bound to. Callers: [SecretArgs] and nothing else. */
    internal fun resolveFor(name: String, sourceId: String): String {
        val e = load()[name] ?: throw MissingSecret(name, "secret '$name' has not been provided yet")
        if (sourceId !in e.sources) throw MissingSecret(name, "secret '$name' was not entered for $sourceId")
        return try {
            String(cipher.decrypt(Base64.getDecoder().decode(e.cipherText)), Charsets.UTF_8)
        } catch (ex: Exception) {
            throw MissingSecret(name, "secret '$name' cannot be read (wrong key or damaged file); enter it again")
        }
    }

    internal fun allValues(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((name, e) in load()) {
            try { out[name] = String(cipher.decrypt(Base64.getDecoder().decode(e.cipherText)), Charsets.UTF_8) } catch (_: Exception) { }
        }
        return out
    }

    companion object {
        val NAME = Regex("^[a-z][a-z0-9_]{0,40}$")
        const val MIN_LEN = 4
    }
}

object SecretArgs {
    /** Replaces every {"secretRef": name} (at any depth) with the real value, if [sourceId] may use it. Returns (args, names used). */
    fun resolve(args: Map<String, Any?>, vault: SecretVault, sourceId: String): Pair<Map<String, Any?>, List<String>> {
        val used = ArrayList<String>()
        fun walk(x: Any?): Any? = when {
            x is Map<*, *> && x.keys == setOf("secretRef") -> { val n = x["secretRef"].toString(); used += n; vault.resolveFor(n, sourceId) }
            x is Map<*, *> -> x.entries.associate { it.key.toString() to walk(it.value) }
            x is List<*> -> x.map { walk(it) }
            else -> x
        }
        @Suppress("UNCHECKED_CAST")
        return (walk(args) as Map<String, Any?>) to used
    }

    fun containsRef(x: Any?): Boolean = when (x) {
        is Map<*, *> -> x.keys == setOf("secretRef") || x.values.any { containsRef(it) }
        is List<*> -> x.any { containsRef(it) }
        else -> false
    }

    /** Replaces any stored secret value found in [obj] (text, map or list) with [secret:name]. Raw and URL-encoded forms. */
    fun scrub(obj: Any?, vault: SecretVault): Any? {
        val forms = ArrayList<Pair<String, String>>()
        for ((name, v) in vault.allValues()) {
            setOf(v, URLEncoder.encode(v, "UTF-8"), URLEncoder.encode(v, "UTF-8").replace("+", "%20")).forEach { forms += it to name }
        }
        forms.sortByDescending { it.first.length }       // longest first so overlaps cannot leak a tail
        fun walk(x: Any?): Any? = when (x) {
            is String -> forms.fold(x) { acc, (form, name) -> acc.replace(form, "[secret:$name]") }
            is Map<*, *> -> x.entries.associate { (walk(it.key) as String) to walk(it.value) }
            is List<*> -> x.map { walk(it) }
            else -> x
        }
        return walk(obj)
    }

    fun scrubText(text: String, vault: SecretVault): String = scrub(text, vault) as String
}

/** Secrets travel with a call only over https, or over a local network the phone and PC share. */
object TransportGuard {
    fun allowsSecrets(baseUrl: String): Boolean {
        val u = try { URI(baseUrl.trim()) } catch (_: Exception) { return false }
        val host = u.host?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
        return when (u.scheme?.lowercase()) {
            "https" -> true
            "http" -> host == "localhost" || host == "::1" || isPrivateV4(host)
            else -> false
        }
    }

    private fun isPrivateV4(h: String): Boolean {
        val p = h.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return p[0] == 127 || p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 169 && p[1] == 254)
    }

    fun host(baseUrl: String): String = try { URI(baseUrl.trim()).host ?: baseUrl } catch (_: Exception) { baseUrl }
}
