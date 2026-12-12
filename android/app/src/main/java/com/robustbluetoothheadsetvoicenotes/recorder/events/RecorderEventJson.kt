package com.robustbluetoothheadsetvoicenotes.recorder.events

/**
 * Minimal single-line JSON codec for [RecorderEvent] (JSONL persistence).
 *
 * Hand-rolled on purpose: `org.json` is a stub on the JVM unit-test classpath and no
 * JSON dependency may be added. Output is pure ASCII: every char outside printable
 * ASCII is written as a `\uXXXX` escape (surrogate pairs round-trip as two escapes),
 * so the file is encoding-independent and a device name can never break a line.
 */
internal object RecorderEventJson {

    fun encode(e: RecorderEvent): String {
        val sb = StringBuilder(256)
        sb.append('{')
        field(sb, "id", e.id, first = true)
        number(sb, "timeMs", e.timeMs)
        number(sb, "uptimeMs", e.uptimeMs)
        field(sb, "type", e.type.name)
        field(sb, "severity", e.severity.name)
        field(sb, "reason", e.reason)
        field(sb, "message", e.message)
        field(sb, "sessionId", e.sessionId)
        field(sb, "phaseBefore", e.phaseBefore)
        field(sb, "phaseAfter", e.phaseAfter)
        field(sb, "requestedStableId", e.requestedStableId)
        field(sb, "requestedName", e.requestedName)
        field(sb, "communicationStableId", e.communicationStableId)
        field(sb, "recorderRoutedStableId", e.recorderRoutedStableId)
        field(sb, "deviceStableId", e.deviceStableId)
        field(sb, "deviceName", e.deviceName)
        field(sb, "deviceKind", e.deviceKind)
        sb.append(",\"extra\":{")
        var firstExtra = true
        for ((key, value) in e.extra) {
            if (!firstExtra) sb.append(',')
            firstExtra = false
            quote(sb, key)
            sb.append(':')
            quote(sb, value)
        }
        sb.append("}}")
        return sb.toString()
    }

    /** Returns null for blank, malformed or structurally invalid input; never throws. */
    fun decode(line: String): RecorderEvent? = try {
        val root = Parser(line).parseDocument() as? Map<*, *>
        if (root == null) null else fromMap(root)
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun fromMap(m: Map<*, *>): RecorderEvent? {
        val type = (m["type"] as? String)?.let { name -> EventType.values().firstOrNull { it.name == name } }
            ?: return null
        val severity = (m["severity"] as? String)
            ?.let { name -> EventSeverity.values().firstOrNull { it.name == name } }
            ?: EventSeverity.INFO
        val timeMs = (m["timeMs"] as? Number)?.toLong() ?: return null
        val reason = m["reason"] as? String ?: return null
        val extra = LinkedHashMap<String, String>()
        (m["extra"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k is String && v is String) extra[k] = v
        }
        return RecorderEvent(
            id = m["id"] as? String ?: "",
            timeMs = timeMs,
            uptimeMs = (m["uptimeMs"] as? Number)?.toLong() ?: 0L,
            type = type,
            severity = severity,
            reason = reason,
            message = m["message"] as? String ?: "",
            sessionId = m["sessionId"] as? String,
            phaseBefore = m["phaseBefore"] as? String,
            phaseAfter = m["phaseAfter"] as? String,
            requestedStableId = m["requestedStableId"] as? String,
            requestedName = m["requestedName"] as? String,
            communicationStableId = m["communicationStableId"] as? String,
            recorderRoutedStableId = m["recorderRoutedStableId"] as? String,
            deviceStableId = m["deviceStableId"] as? String,
            deviceName = m["deviceName"] as? String,
            deviceKind = m["deviceKind"] as? String,
            extra = extra,
        )
    }

    private fun field(sb: StringBuilder, key: String, value: String?, first: Boolean = false) {
        if (!first) sb.append(',')
        quote(sb, key)
        sb.append(':')
        if (value == null) sb.append("null") else quote(sb, value)
    }

    private fun number(sb: StringBuilder, key: String, value: Long) {
        sb.append(',')
        quote(sb, key)
        sb.append(':').append(value)
    }

    /** Appends [s] as a JSON string literal (ASCII only). */
    fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code > 0x7E -> {
                    sb.append("\\u")
                    val hex = Integer.toHexString(c.code)
                    for (i in hex.length until 4) sb.append('0')
                    sb.append(hex)
                }
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    /** Recursive-descent parser for the JSON subset above plus arrays; throws [IllegalArgumentException]. */
    private class Parser(private val s: String) {
        private var i = 0

        fun parseDocument(): Any? {
            val v = value(0)
            skipWs()
            if (i != s.length) fail("trailing characters")
            return v
        }

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("$msg at $i")

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nesting too deep")
            skipWs()
            if (i >= s.length) fail("unexpected end")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> num()
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("bad literal")
            i += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return map
            }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') fail("expected key")
                val key = str()
                skipWs()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                map[key] = value(depth + 1)
                skipWs()
                if (i >= s.length) fail("unterminated object")
                when (s[i++]) {
                    ',' -> Unit
                    '}' -> return map
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return list
            }
            while (true) {
                list.add(value(depth + 1))
                skipWs()
                if (i >= s.length) fail("unterminated array")
                when (s[i++]) {
                    ',' -> Unit
                    ']' -> return list
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) fail("bad escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (i + 4 > s.length) fail("bad unicode escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail("bad unicode escape")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> fail("unknown escape '$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Number {
            val start = i
            while (i < s.length && s[i] in "+-0123456789.eE") i++
            if (start == i) fail("unexpected character")
            val token = s.substring(start, i)
            return token.toLongOrNull() ?: token.toDoubleOrNull() ?: fail("bad number")
        }

        private companion object {
            const val MAX_DEPTH = 16
        }
    }
}
