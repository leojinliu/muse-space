package top.niunaijun.blackboxa.view.main

import org.json.JSONArray
import org.json.JSONObject

/** Best-effort notification text only. Payloads and parser failures must never be logged. */
internal object MessagePreview {
    const val MAX_BYTES = 64 * 1024
    private const val MAX_CHARS = 120
    private const val MAX_DEPTH = 32
    private const val MAX_NODES = 2048
    private val fields = listOf("text", "content", "body", "message")
    private val links = Regex("!?\\[([^]\\r\\n]*)\\]\\([^\\r\\n)]*\\)")
    private val fences = Regex("(?m)^\\s{0,3}```[^\\r\\n]*")
    private val prefixes = Regex("(?m)^\\s{0,3}(?:#{1,6}\\s+|>\\s*|[-+*]\\s+|\\d+[.)]\\s+)")
    private val marks = Regex("[*_`~]")
    private val whitespace = Regex("[\\p{Cc}\\p{Cf}\\s]+")

    // Only snippet/title columns are allowed plain text and printable recovery.
    // Message JSON keeps its stricter metadata/wire-boundary rules below.
    fun extractThread(blob: ByteArray?): String? {
        if (blob == null || blob.isEmpty() || blob.size > MAX_BYTES) return null
        return try {
            val variants = MessagePayload.variants(blob).filterNot { it.compressed }
            for (variant in variants) {
                val wire = ProtobufPayload.parse(variant.bytes)
                val text = try { Charsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(variant.bytes)).toString().removePrefix("\uFEFF")
                } catch (_: Exception) { null }
                if (text != null) {
                    val root = MessagePayload.parse(text)
                    if (root != null) {
                        (if (root.value is String) clean(root.value)
                            else findText(root.value, fields + listOf("snippet", "title")))?.let { return it }
                        continue // Valid JSON metadata must not become a printable preview.
                    }
                    if (text.trimStart().firstOrNull() in listOf('{', '[', '"')) continue
                }
                ProtobufPayload.longestText(variant.bytes, wire)?.let { clean(it)?.let { result -> return result } }
                // Thread columns explicitly hold display text. Prefer that text over
                // accidental base64 interpretations of ordinary words or titles.
                if (text != null && text.none { it.isISOControl() && it !in "\t\n\r" } && '\uFFFD' !in text)
                    clean(text)?.let { return it }
                // Valid wire metadata is not a reason to scan through field boundaries.
                if (wire.fields == null) printableScan(variant.bytes)?.let { return it }
            }
            null
        } catch (_: Exception) { null }
          catch (_: LinkageError) { null }
    }

    private fun printableScan(bytes: ByteArray): String? {
        // Invalid UTF-8 and controls delimit runs; never silently join their neighbours.
        val text = String(bytes, Charsets.UTF_8)
        var start = 0
        var longest: String? = null
        fun consider(end: Int) {
            val run = text.substring(start, end)
            if (ProtobufPayload.humanText(run) && run.length > (longest?.length ?: 0)) longest = run
        }
        for (index in text.indices) if (text[index] == '\uFFFD' || text[index].isISOControl()) {
            consider(index)
            start = index + 1
        }
        consider(text.length)
        return longest?.let(::clean)
    }

    fun extract(blob: ByteArray?): String? {
        if (blob == null || blob.isEmpty() || blob.size > MAX_BYTES) return null
        return try {
            val variants = MessagePayload.variants(blob)
            var parsed = false
            for (variant in variants) for (text in MessagePayload.texts(variant.bytes)) {
                val root = MessagePayload.parse(text) ?: continue
                parsed = true
                findText(root.value)?.let { return it }
            }
            // Valid JSON without message fields never exposes metadata. Binary previews
            // use validated wire boundaries; malformed envelopes are not printable runs.
            if (parsed) null else {
                var longest: String? = null
                for (variant in variants.filterNot { it.compressed }) {
                    val wire = ProtobufPayload.parse(variant.bytes)
                    val text = ProtobufPayload.longestText(variant.bytes, wire)
                    if (text != null && text.length > (longest?.length ?: 0)) longest = text
                }
                longest?.let(::clean)
            }
        } catch (_: Exception) { null }
          catch (_: LinkageError) { null }
    }

    private fun findText(root: Any?, fieldNames: List<String> = fields): String? {
        var remaining = MAX_NODES
        fun find(value: Any?, depth: Int, textAllowed: Boolean = false): String? {
            if (depth > MAX_DEPTH || --remaining < 0) return null
            when (value) {
                is String -> if (textAllowed) return clean(value)
                is JSONObject -> {
                    // Prefer explicit text fields over unrelated metadata, regardless of key order.
                    val keys = value.keys().asSequence().take(MAX_NODES).toList()
                    for (field in fieldNames) for (key in keys) if (key.equals(field, ignoreCase = true))
                        find(value.opt(key), depth + 1, true)?.let { return it }
                    for (key in keys) {
                        if (remaining <= 0) break
                        if (fieldNames.none { key.equals(it, ignoreCase = true) })
                            find(value.opt(key), depth + 1)?.let { return it }
                    }
                }
                is JSONArray -> for (index in 0 until minOf(value.length(), MAX_NODES)) {
                    if (remaining <= 0) break
                    find(value.opt(index), depth + 1, textAllowed)?.let { return it }
                }
            }
            return null
        }
        return find(root, 0)
    }

    private fun clean(text: String): String? {
        val plain = whitespace.replace(marks.replace(prefixes.replace(
            links.replace(fences.replace(text, ""), "$1"), ""), ""), " ").trim()
        if (plain.none { it.isLetterOrDigit() }) return null
        val clipped = plain.take(MAX_CHARS)
        // Do not leave half an emoji at the notification boundary.
        return if (clipped.lastOrNull()?.isHighSurrogate() == true) clipped.dropLast(1) else clipped
    }
}
