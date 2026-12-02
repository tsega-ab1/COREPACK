package com.corepack.pet.workspace

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * The workspace code works on plain Kotlin values (Map, List, String, Long, Double, Boolean, null) so it does not
 * depend on org.json. This is the one place that converts to and from org.json, which the app already uses.
 */
object JsonBridge {
    /** Parses a JSON object or array. Throws JSONException for anything else. */
    fun parse(text: String): Any? {
        val t = text.trim()
        return when {
            t.startsWith("{") -> toPlain(JSONObject(t))
            t.startsWith("[") -> toPlain(JSONArray(t))
            else -> throw JSONException("not a JSON object or array")
        }
    }

    fun toPlain(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> LinkedHashMap<String, Any?>().also { m -> v.keys().forEach { k -> m[k] = toPlain(v.get(k)) } }
        is JSONArray -> (0 until v.length()).map { toPlain(v.get(it)) }
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> v.forEach { (k, x) -> m[k.toString()] = toPlain(x) } }
        is List<*> -> v.map { toPlain(it) }
        is Int, is Short, is Byte, is Long -> (v as Number).toLong()
        is BigInteger -> if (v.bitLength() < 63) v.toLong() else v.toDouble()
        is BigDecimal, is Float, is Double -> (v as Number).toDouble()
        else -> v
    }

    fun toJson(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), toJson(x)) } }
        is List<*> -> JSONArray().also { a -> v.forEach { a.put(toJson(it)) } }
        else -> v
    }

    fun stringify(v: Any?, indent: Int = 0): String = when (val j = toJson(v)) {
        is JSONObject -> if (indent > 0) j.toString(indent) else j.toString()
        is JSONArray -> if (indent > 0) j.toString(indent) else j.toString()
        else -> j.toString()
    }
}

@Suppress("UNCHECKED_CAST")
fun Any?.asMap(): Map<String, Any?> = (this as? Map<String, Any?>) ?: emptyMap()

@Suppress("UNCHECKED_CAST")
fun Any?.asList(): List<Any?> = (this as? List<Any?>) ?: emptyList()

fun Any?.asDouble(): Double? = (this as? Number)?.toDouble()
