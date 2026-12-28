package org.json

// Tests on the computer only get empty shells of Android's org.json, which throw. This stands in for
// the few functions the app uses, so the tests don't need another library. It never ends up in the app.

class JSONException(message: String) : Exception(message)

class JSONObject() {
    internal val values = linkedMapOf<String, Any>()

    fun put(key: String, value: Any?) = apply { if (value == null) values -= key else values[key] = value }
    fun put(key: String, value: Double) = put(key, value as Any)
    fun put(key: String, value: Boolean) = put(key, value as Any)
    fun has(key: String) = key in values
    fun getBoolean(key: String): Boolean = find(key) as? Boolean ?: throw JSONException("$key isn't a boolean")
    private fun find(key: String) = values[key] ?: throw JSONException("No value for $key")
    fun getString(key: String): String = find(key).toString()
    fun getDouble(key: String): Double = (find(key) as? Number)?.toDouble() ?: throw JSONException("$key isn't a number")
    fun getJSONObject(key: String) = find(key) as? JSONObject ?: throw JSONException("$key isn't an object")
    override fun toString() = values.entries.joinToString(",", "{", "}") { "${text(it.key)}:${text(it.value)}" }
}

class JSONArray() {
    internal val values = mutableListOf<Any>()

    constructor(json: String) : this() {
        values.addAll((Parser(json).parse() as? JSONArray ?: throw JSONException("Not an array")).values)
    }

    fun put(value: Any?) = apply { values.add(value!!) }
    fun length() = values.size
    fun getJSONObject(index: Int) = values[index] as? JSONObject ?: throw JSONException("$index isn't an object")
    override fun toString() = values.joinToString(",", "[", "]", transform = ::text)
}

private fun text(value: Any) = if (value !is String) value.toString() else value.map {
    if (it == '"' || it == '\\') "\\$it" else if (it < ' ') "\\u%04x".format(it.code) else "$it"
}.joinToString("", "\"", "\"")

private class Parser(private val json: String) {
    private var at = 0

    fun parse(): Any = value().also { if (peek() != null) wrong() }

    private fun wrong(): Nothing = throw JSONException("Unexpected character at $at of $json")
    private fun peek(): Char? {
        while (json.getOrNull(at)?.isWhitespace() == true) at++
        return json.getOrNull(at)
    }
    private fun skip(expected: Char) = if (peek() == expected) at++ else wrong()

    private fun value(): Any = when (peek()) {
        '{' -> JSONObject().also { result ->
            list('}') {
                val key = string()
                skip(':')
                result.put(key, value())
            }
        }
        '[' -> JSONArray().also { result -> list(']') { result.put(value()) } }
        '"' -> string()
        't', 'f' -> json.startsWith("true", at).also { at += if (it) 4 else 5 }
        else -> Regex("-?[0-9.]+([eE][-+]?[0-9]+)?").matchAt(json, at)?.value
            ?.also { at += it.length }?.toDoubleOrNull() ?: wrong()
    }

    private fun list(end: Char, item: () -> Unit) {
        at++
        if (peek() == end) { at++; return }
        while (true) {
            item()
            if (peek() == end) { at++; return }
            skip(',')
        }
    }

    private fun string(): String = buildString {
        skip('"')
        while (true) {
            when (val c = json.getOrNull(at++) ?: wrong()) {
                '"' -> return@buildString
                '\\' -> when (val escaped = json.getOrNull(at++) ?: wrong()) {
                    'u' -> append(json.substring(at, at + 4).toInt(16).toChar()).also { at += 4 }
                    'n' -> append('\n')
                    else -> append(escaped)
                }
                else -> append(c)
            }
        }
    }
}
