package dev.pulse.kmp.agent

/**
 * Minimal hand-written JSON for agent replies; no new dependency for a
 * debug-only surface. Escaping follows RFC 8259 string rules.
 */
object AgentJson {

    /** Pre-built JSON fragment embedded verbatim (nested objects). */
    class Raw(val json: String)

    fun obj(vararg pairs: Pair<String, Any?>): String {
        val builder = StringBuilder("{")
        pairs.forEachIndexed { index, (key, value) ->
            if (index > 0) builder.append(',')
            builder.append(quote(key)).append(':').append(valueJson(value))
        }
        return builder.append('}').toString()
    }

    fun valueJson(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean -> value.toString()
        is Int, is Long, is Short, is Byte -> value.toString()
        is Float -> if (value.isFinite()) value.toString() else "null"
        is Double -> if (value.isFinite()) value.toString() else "null"
        is Raw -> value.json
        is Iterable<*> -> value.joinToString(prefix = "[", postfix = "]") { valueJson(it) }
        else -> quote(value.toString())
    }

    fun quote(text: String): String {
        val builder = StringBuilder(text.length + 2).append('"')
        for (char in text) {
            when (char) {
                '"' -> builder.append("\\\"")
                '\\' -> builder.append("\\\\")
                '\b' -> builder.append("\\b")
                '\u000C' -> builder.append("\\f")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> if (char < ' ') {
                    builder.append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    builder.append(char)
                }
            }
        }
        return builder.append('"').toString()
    }
}
