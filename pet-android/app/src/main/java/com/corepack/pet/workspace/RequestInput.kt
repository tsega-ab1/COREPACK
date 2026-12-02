package com.corepack.pet.workspace

/** Shows a form in the app and blocks until the user submits or cancels. Returns {field id: typed value}, or null when cancelled. */
fun interface FormAsker {
    fun ask(spec: Map<String, Any?>): Map<String, String>?
}

object RequestInput {
    /**
     * Asks the user for facts and secrets. What comes back for the MODEL: facts as values, secrets only as references.
     * Throws IllegalArgumentException (with a message the model can act on) when the form itself is invalid.
     */
    fun handle(spec: Map<String, Any?>, contract: Contract, knownSources: Set<String>, asker: FormAsker?, vault: SecretVault): Map<String, Any?> {
        val problems = SchemaLite.validate(contract.requestInputSchema, spec).toMutableList()
        val fields = spec["fields"].asList().map { it.asMap() }
        val ids = HashSet<String>()
        for (f in fields) {
            if (!ids.add(f["id"].toString())) problems += "fields: id '${f["id"]}' is used twice"
            val bind = f["for_source"] as? String
            if (f["kind"] == "secret" && bind != null && bind !in knownSources)
                problems += "field '${f["id"]}': for_source '$bind' is not an available source (see workspace_catalog)"
        }
        require(problems.isEmpty()) { "invalid form: " + problems.take(6).joinToString("; ") }

        val ask = asker ?: return mapOf("status" to "no_form", "answers" to emptyList<Any>(), "note" to "there is no way to show a form right now; tell the user to open the chat and try again")
        val answers = ask.ask(spec) ?: return mapOf("status" to "cancelled", "answers" to emptyList<Any>())

        val out = ArrayList<Map<String, Any?>>()
        for (f in fields) {
            val id = f["id"] as String
            val raw = answers[id]
            if (raw.isNullOrEmpty()) { out += mapOf("id" to id, "skipped" to true); continue }
            when (f["kind"]) {
                "secret" -> {
                    val name = f["secret_name"] as String
                    vault.set(name, raw, setOf(f["for_source"] as String))
                    out += mapOf("id" to id, "secretRef" to name, "stored" to true)
                }
                "choice" -> out += if (raw in f["options"].asList().map { it.toString() }) mapOf("id" to id, "value" to raw)
                    else mapOf("id" to id, "skipped" to true, "note" to "answer was not one of the options")
                else -> out += mapOf("id" to id, "value" to raw)
            }
        }
        return mapOf("status" to "answered", "answers" to out)
    }
}
