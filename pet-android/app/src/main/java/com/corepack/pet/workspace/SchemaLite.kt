package com.corepack.pet.workspace

/**
 * The subset of JSON Schema the workspace contract uses: type, enum, const, required, properties,
 * additionalProperties:false, minLength, maxLength, pattern, minimum, maximum, items, minItems, maxItems,
 * allOf, oneOf, and if/then. Anything else is ignored, never guessed.
 */
object SchemaLite {
    fun validate(schema: Map<String, Any?>, value: Any?): List<String> {
        val errs = mutableListOf<String>()
        check(schema, value, "", errs)
        return errs
    }

    private fun at(path: String) = if (path.isEmpty()) "(root)" else path

    private fun typeOk(t: String, v: Any?) = when (t) {
        "string" -> v is String
        "boolean" -> v is Boolean
        "null" -> v == null
        "number" -> v is Number
        "integer" -> v is Long || v is Int || (v is Double && v == Math.floor(v))
        "object" -> v is Map<*, *>
        "array" -> v is List<*>
        else -> true
    }

    private fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

    private fun check(s: Map<String, Any?>, v: Any?, path: String, errs: MutableList<String>) {
        s["type"]?.let { t ->
            val types = if (t is List<*>) t.map { it.toString() } else listOf(t.toString())
            if (types.none { typeOk(it, v) }) {
                errs += "${at(path)}: expected ${types.joinToString(" or ")}"
                return
            }
        }
        if (s.containsKey("const") && !same(s["const"], v)) errs += "${at(path)}: must be ${s["const"]}"
        (s["enum"] as? List<*>)?.let { allowed ->
            if (allowed.none { same(it, v) }) errs += "${at(path)}: '$v' is not one of $allowed"
        }
        s["allOf"].asList().forEach { check(it.asMap(), v, path, errs) }
        (s["oneOf"] as? List<*>)?.let { branches -> checkOneOf(branches.map { it.asMap() }, v, path, errs) }
        (s["if"] as? Map<*, *>)?.let { cond ->
            if (validate(cond.asMap(), v).isEmpty()) (s["then"] as? Map<*, *>)?.let { check(it.asMap(), v, path, errs) }
        }
        when (v) {
            is String -> {
                s["maxLength"].asDouble()?.let { if (v.length > it) errs += "${at(path)}: longer than ${it.toInt()} characters" }
                s["minLength"].asDouble()?.let { if (v.length < it) errs += "${at(path)}: shorter than ${it.toInt()} characters" }
                (s["pattern"] as? String)?.let { if (!Regex(it).containsMatchIn(v)) errs += "${at(path)}: does not match $it" }
            }
            is Number -> {
                s["minimum"].asDouble()?.let { if (v.toDouble() < it) errs += "${at(path)}: below minimum $it" }
                s["maximum"].asDouble()?.let { if (v.toDouble() > it) errs += "${at(path)}: above maximum $it" }
            }
            is Map<*, *> -> {
                val m = v.asMap()
                s["required"].asList().forEach { r -> if (!m.containsKey(r)) errs += "${at(path)}: missing required '$r'" }
                val props = s["properties"].asMap()
                for ((k, sub) in props) if (m.containsKey(k)) check(sub.asMap(), m[k], if (path.isEmpty()) k else "$path.$k", errs)
                if (s["additionalProperties"] == false) m.keys.filter { it !in props }.forEach { errs += "${at(path)}: unknown property '$it'" }
            }
            is List<*> -> {
                s["minItems"].asDouble()?.let { if (v.size < it) errs += "${at(path)}: fewer than ${it.toInt()} items" }
                s["maxItems"].asDouble()?.let { if (v.size > it) errs += "${at(path)}: more than ${it.toInt()} items" }
                (s["items"] as? Map<*, *>)?.let { item -> v.forEachIndexed { i, x -> check(item.asMap(), x, "$path[$i]", errs) } }
            }
        }
    }

    /** Exactly one branch must match. When the value names its branch with a const property (like `shape`), only that branch is judged, so the errors are about the right thing. */
    private fun checkOneOf(branches: List<Map<String, Any?>>, v: Any?, path: String, errs: MutableList<String>) {
        if (v is Map<*, *>) {
            val named = branches.filter { b ->
                b["properties"].asMap().any { (k, sub) -> sub.asMap().containsKey("const") && same(sub.asMap()["const"], v[k]) }
            }
            if (named.size == 1) { check(named[0], v, path, errs); return }
            if (named.isEmpty() && v.containsKey("shape")) {
                errs += "${at(path)}: unknown shape '${v["shape"]}'"
                return
            }
        }
        val matching = branches.count { validate(it, v).isEmpty() }
        if (matching != 1) errs += "${at(path)}: matches $matching of the allowed forms, needs exactly one"
    }
}
