package top.niunaijun.blackboxa.view.main

import android.database.Cursor
import org.json.JSONArray
import org.json.JSONObject

/** Structure only. Never invokes preview extraction or serializes a JSON value. */
internal object JsonShapeProbe {
    const val MAX_REPORT_BYTES = 12000
    private const val MAX_DEPTH = 4
    private const val MAX_NODES = 128
    private val roles = listOf("user", "human", "system", "assistant", "unknown")
    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")
    private val opaque = Regex("[0-9]{6,}|[a-fA-F0-9]{16,}|[A-Za-z0-9]{24,}")

    // Latest means insertion order, matching the poller's rowid watermark. Raw roles,
    // timestamps, rowids and payloads outside the byte cap never cross the cursor.
    internal val SQL = """
        SELECT CASE WHEN typeof(role)!='text' THEN 4 ELSE
            CASE lower(role) WHEN 'user' THEN 0 WHEN 'human' THEN 1
            WHEN 'system' THEN 2 WHEN 'assistant' THEN 3 ELSE 4 END END,
            CASE WHEN typeof(json) IN ('blob','text') THEN length(CAST(json AS BLOB)) ELSE 0 END,
            CASE WHEN typeof(json) IN ('blob','text') THEN
                CASE hex(substr(CAST(json AS BLOB),1,1)) WHEN '7B' THEN 0 WHEN '5B' THEN 1
                ELSE CASE WHEN hex(substr(CAST(json AS BLOB),1,1)) BETWEEN '20' AND '7E'
                    OR hex(substr(CAST(json AS BLOB),1,1)) IN ('09','0A','0D') THEN 2 ELSE 3 END END
                ELSE 3 END,
            CASE WHEN typeof(json) IN ('blob','text')
                AND length(CAST(json AS BLOB)) BETWEEN 1 AND ${MessagePayload.MAX_BYTES}
                THEN CAST(json AS BLOB) END
        FROM offline_messages ORDER BY rowid DESC LIMIT 3
    """.trimIndent()

    fun collect(cursor: Cursor, maxBytes: Int, guard: () -> Unit): String {
        val out = StringBuilder()
        var rows = 0
        val rowBudget = (maxBytes - 48) / 3
        while (rows < 3 && cursor.moveToNext()) {
            guard()
            val role = roles.getOrElse(cursor.getLong(0).toInt()) { "unknown" }
            val bytes = cursor.getLong(1)
            val first = listOf("brace", "bracket", "other", "binary").getOrElse(cursor.getLong(2).toInt()) { "binary" }
            val blob = if (cursor.isNull(3)) null else cursor.getBlob(3)
            val prefix = "  sample=${++rows} role=$role bytes=$bytes first=$first "
            out.append(prefix).append(shape(blob, rowBudget - prefix.length, guard))
        }
        return out.append("  samples=").append(rows).append('\n').toString()
    }

    internal fun shape(blob: ByteArray?, maxBytes: Int = 3500, guard: () -> Unit = {}): String {
        if (blob == null || blob.isEmpty() || blob.size > MessagePayload.MAX_BYTES)
            return "top=unavailable paths_omitted=0\n"
        var parsed: MessagePayload.Parsed? = null
        for (variant in MessagePayload.variants(blob)) {
            guard()
            for (text in MessagePayload.texts(variant.bytes)) {
                parsed = MessagePayload.parse(text)
                if (parsed != null) break
            }
            if (parsed != null) break
        }
        if (parsed == null) {
            val variants = MessagePayload.variants(blob).filterNot { it.compressed }
            val wire = variants.firstOrNull { ProtobufPayload.parse(it.bytes, guard).fields != null }?.bytes ?: blob
            return "top=unparsed paths_omitted=0\n" + ProtobufPayload.shape(wire, maxBytes - 32, guard)
        }
        val out = StringBuilder("top=${type(parsed.value)}${bucket(parsed.value)}\n")
        var nodes = 0
        var omitted = false
        fun visit(value: Any?, path: String, depth: Int) {
            guard()
            if (depth > MAX_DEPTH || ++nodes > MAX_NODES) { omitted = true; return }
            val line = "    path=$path type=${type(value)}${bucket(value)}\n"
            if (out.length + line.length + 24 > maxBytes) { omitted = true; return }
            out.append(line)
            if (depth == MAX_DEPTH) {
                if (value is JSONObject && value.keys().hasNext() || value is JSONArray && value.length() > 0)
                    omitted = true
                return
            }
            when (value) {
                is JSONObject -> {
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        if (nodes >= MAX_NODES || out.length + 80 > maxBytes) { omitted = true; break }
                        val key = keys.next()
                        visit(value.opt(key), "$path.${safeKey(key)}", depth + 1)
                    }
                }
                is JSONArray -> for (index in 0 until value.length()) {
                    if (nodes >= MAX_NODES || out.length + 80 > maxBytes) { omitted = true; break }
                    // Wildcard paths disclose structure, never array element values/IDs.
                    visit(value.opt(index), "$path[]", depth + 1)
                }
            }
        }
        // The root is depth zero; keys/array elements at depth four are leaves.
        visit(parsed.value, "$", 0)
        return out.append("  paths_omitted=").append(if (omitted) 1 else 0).append('\n').toString()
    }

    private fun type(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> "object"
        is JSONArray -> "array"
        is String -> "string"
        is Boolean -> "boolean"
        is Number -> "number"
        else -> "unknown"
    }

    private fun bucket(value: Any?): String = if (value !is String) "" else " len=" + when (value.length) {
        0 -> "0"
        in 1..16 -> "1_16"
        in 17..64 -> "17_64"
        in 65..256 -> "65_256"
        in 257..1024 -> "257_1024"
        else -> "gt1024"
    }

    // Keys are schema labels only. Free text, control characters, IDs and opaque
    // long keys are redacted, never escaped into the report as message content.
    private fun safeKey(key: String): String = if (
        identifier.matches(key) && !opaque.containsMatchIn(key)) key else "<redacted>"
}
