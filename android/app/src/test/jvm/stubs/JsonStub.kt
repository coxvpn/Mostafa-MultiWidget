// A small but real JSON parser standing in for org.json, so parser tests
// exercise the app's actual parsing code on a plain JVM.
package org.json

class JSONException(message: String) : Exception(message)

private class Parser(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        val value = value()
        ws()
        if (pos != text.length) throw JSONException("trailing characters")
        return value
    }

    private fun ws() { while (pos < text.length && text[pos].isWhitespace()) pos++ }

    private fun value(): Any? {
        ws()
        if (pos >= text.length) throw JSONException("unexpected end")
        return when (text[pos]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> number()
        }
    }

    private fun literal(word: String, result: Any?): Any? {
        if (!text.startsWith(word, pos)) throw JSONException("bad literal")
        pos += word.length
        return result
    }

    private fun obj(): JSONObject {
        val map = LinkedHashMap<String, Any?>()
        pos++ // {
        ws()
        if (pos < text.length && text[pos] == '}') { pos++; return JSONObject(map) }
        while (true) {
            ws()
            val key = string()
            ws()
            if (pos >= text.length || text[pos] != ':') throw JSONException("expected :")
            pos++
            map[key] = value()
            ws()
            if (pos >= text.length) throw JSONException("unterminated object")
            when (text[pos]) {
                ',' -> pos++
                '}' -> { pos++; return JSONObject(map) }
                else -> throw JSONException("expected , or }")
            }
        }
    }

    private fun arr(): JSONArray {
        val list = ArrayList<Any?>()
        pos++ // [
        ws()
        if (pos < text.length && text[pos] == ']') { pos++; return JSONArray(list) }
        while (true) {
            list.add(value())
            ws()
            if (pos >= text.length) throw JSONException("unterminated array")
            when (text[pos]) {
                ',' -> pos++
                ']' -> { pos++; return JSONArray(list) }
                else -> throw JSONException("expected , or ]")
            }
        }
    }

    private fun string(): String {
        if (text[pos] != '"') throw JSONException("expected string")
        pos++
        val sb = StringBuilder()
        while (pos < text.length) {
            val c = text[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= text.length) break
                    when (val e = text[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) throw JSONException("bad \\u")
                            sb.append(text.substring(pos, pos + 4).toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw JSONException("bad escape $e")
                    }
                }
                else -> sb.append(c)
            }
        }
        throw JSONException("unterminated string")
    }

    private fun number(): Double {
        val start = pos
        while (pos < text.length && text[pos] in "-+0123456789.eE") pos++
        if (start == pos) throw JSONException("bad value")
        return text.substring(start, pos).toDoubleOrNull() ?: throw JSONException("bad number")
    }
}

class JSONObject internal constructor(private val map: Map<String, Any?>) {
    constructor(text: String) : this((Parser(text).parse() as? JSONObject)?.map ?: throw JSONException("not an object"))

    fun has(key: String) = map.containsKey(key)
    fun keys(): MutableIterator<String> = map.keys.toMutableList().iterator()
    fun optBoolean(key: String, def: Boolean = false) = map[key] as? Boolean ?: def
    fun optString(key: String, def: String = ""): String = when (val v = map[key]) {
        null -> def
        is String -> v
        is Double -> if (v == Math.floor(v)) v.toLong().toString() else v.toString()
        else -> v.toString()
    }
    fun optDouble(key: String, def: Double = Double.NaN): Double = (map[key] as? Number)?.toDouble() ?: def
    fun optLong(key: String, def: Long = 0L): Long = (map[key] as? Number)?.toLong() ?: def
    fun optJSONObject(key: String): JSONObject? = map[key] as? JSONObject
    fun optJSONArray(key: String): JSONArray? = map[key] as? JSONArray
    fun getJSONObject(key: String): JSONObject = optJSONObject(key) ?: throw JSONException("no object $key")
    fun getJSONArray(key: String): JSONArray = optJSONArray(key) ?: throw JSONException("no array $key")
    fun getDouble(key: String): Double = (map[key] as? Number)?.toDouble() ?: throw JSONException("no number $key")
    fun getInt(key: String): Int = (map[key] as? Number)?.toInt() ?: throw JSONException("no int $key")
}

class JSONArray internal constructor(private val list: List<Any?>) {
    constructor(text: String) : this(((Parser(text).parse() as? JSONArray)?.list) ?: throw JSONException("not an array"))
    fun getJSONObject(index: Int): JSONObject = optJSONObject(index) ?: throw JSONException("no object $index")
    fun length() = list.size
    fun isNull(index: Int) = list.getOrNull(index) == null
    fun optJSONObject(index: Int): JSONObject? = list.getOrNull(index) as? JSONObject
    fun optString(index: Int, def: String = ""): String = list.getOrNull(index) as? String ?: def
    fun optInt(index: Int, def: Int = 0): Int = (list.getOrNull(index) as? Number)?.toInt() ?: def
    fun getString(index: Int): String = list.getOrNull(index) as? String ?: throw JSONException("no string $index")
    fun getDouble(index: Int): Double = (list.getOrNull(index) as? Number)?.toDouble() ?: throw JSONException("no number $index")
    fun getInt(index: Int): Int = (list.getOrNull(index) as? Number)?.toInt() ?: throw JSONException("no int $index")
}
