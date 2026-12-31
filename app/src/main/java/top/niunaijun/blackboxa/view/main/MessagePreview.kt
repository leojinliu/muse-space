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
            // A valid JSON document without message fields must not expose metadata.
            if (parsed) null else {
                printable(variants.filterNot { it.envelope })
                    ?: printable(variants.filter { it.envelope && !it.compressed })
            }
        } catch (_: Exception) { null }
          catch (_: LinkageError) { null }
    }

    private fun findText(root: Any?): String? {
        var remaining = MAX_NODES
        fun find(value: Any?, depth: Int, textAllowed: Boolean = false): String? {
            if (depth > MAX_DEPTH || --remaining < 0) return null
            when (value) {
                is String -> if (textAllowed) return clean(value)
                is JSONObject -> {
                    // Prefer explicit text fields over unrelated metadata, regardless of key order.
                    val keys = value.keys().asSequence().take(MAX_NODES).toList()
                    for (field in fields) for (key in keys) if (key.equals(field, ignoreCase = true))
                        find(value.opt(key), depth + 1, true)?.let { return it }
                    for (key in keys) {
                        if (remaining <= 0) break
                        if (fields.none { key.equals(it, ignoreCase = true) })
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

    private fun printable(variants: List<MessagePayload.Variant>): String? {
        var longest: String? = null
        for (variant in variants) {
            // Replacement characters delimit malformed UTF-8; wire tags/control bytes
            // delimit protobuf-ish strings. No field IDs or protocol reconstruction.
            val bytes = variant.bytes
            val texts = MessagePayload.texts(bytes, scanning = true) + String(bytes, Charsets.UTF_8)
            for (text in texts.distinct()) {
                var start = 0
                var index = 0
                var qualified = false
                fun finish(end: Int) {
                    val run = text.substring(start, end).trim()
                    if (qualified && run.any { it.isLetterOrDigit() } && run.length > (longest?.length ?: 0))
                        longest = run
                    qualified = false
                }
                while (index < text.length) {
                    val point = text.codePointAt(index)
                    val size = Character.charCount(point)
                    val type = Character.getType(point)
                    if (point == 0xfffd || type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() ||
                            type == Character.SURROGATE.toInt() || type == Character.PRIVATE_USE.toInt() ||
                            type == Character.UNASSIGNED.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
                            type == Character.PARAGRAPH_SEPARATOR.toInt()) {
                        finish(index)
                        start = index + size
                    } else if (point == 32 || point in 0x3400..0x9fff || point in 0xf900..0xfaff ||
                            point in 0x20000..0x323af || point in 0x3040..0x30ff || point in 0xac00..0xd7af) {
                        qualified = true
                    }
                    index += size
                }
                finish(text.length)
            }
        }
        return longest?.let(::clean)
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
