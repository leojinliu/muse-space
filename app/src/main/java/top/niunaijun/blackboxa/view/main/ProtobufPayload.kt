package top.niunaijun.blackboxa.view.main

import java.nio.ByteBuffer

/** Bounded wire reader. Retains offsets/structure only; never logs payloads or failures. */
internal object ProtobufPayload {
    const val MAX_DEPTH = 5
    private const val MAX_FIELDS = 2048
    data class Field(val number: Long, val wire: Int, val offset: Int, val length: Int,
        val depth: Int, val children: List<Field>?)
    data class Parsed(val fields: List<Field>?, val limited: Boolean)

    fun parse(bytes: ByteArray, guard: () -> Unit = {}): Parsed {
        if (bytes.isEmpty() || bytes.size > MessagePayload.MAX_BYTES) return Parsed(null, false)
        var remaining = MAX_FIELDS
        var limited = false
        fun message(start: Int, end: Int, depth: Int): List<Field>? {
            var pos = start
            val fields = ArrayList<Field>()
            fun varint(): Long? {
                var value = 0L
                for (index in 0..9) {
                    if (pos >= end) return null
                    val part = bytes[pos++].toInt() and 255
                    if (index == 9 && part > 1) return null
                    value = value or ((part and 127).toLong() shl (index * 7))
                    if (part < 128) return value
                }
                return null
            }
            while (pos < end) {
                guard()
                if (--remaining < 0) { limited = true; return null }
                val tag = varint() ?: return null
                if (tag <= 0 || tag > 0xffffffffL) return null
                val number = tag ushr 3
                if (number == 0L) return null
                val wire = (tag and 7).toInt()
                var offset = pos
                val length: Int
                when (wire) {
                    0 -> { varint() ?: return null; length = pos - offset }
                    1, 5 -> {
                        length = if (wire == 1) 8 else 4
                        if (length > end - pos) return null
                        pos += length
                    }
                    2 -> {
                        val size = varint() ?: return null
                        if (size < 0 || size > (end - pos).toLong()) return null
                        length = size.toInt()
                        offset = pos
                        pos += length
                    }
                    // Deprecated groups and invalid wire types are rejected, never scanned as text.
                    else -> return null
                }
                fields.add(Field(number, wire, offset, length, depth, null))
            }
            // Validate the entire envelope before accepting any child fields or text.
            return fields.map { field ->
                if (field.wire != 2 || field.length == 0) field
                else if (depth >= MAX_DEPTH) { limited = true; field }
                else field.copy(children = message(field.offset, field.offset + field.length, depth + 1))
            }
        }
        val fields = message(0, bytes.size, 0)
        return Parsed(fields, limited)
    }

    fun longestText(bytes: ByteArray, parsed: Parsed): String? {
        var longest: String? = null
        fun visit(fields: List<Field>) {
            for (field in fields) {
                if (field.wire != 2) continue
                if (field.children != null) visit(field.children)
                else {
                    val text = try {
                        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, field.offset, field.length)).toString()
                    } catch (_: Exception) { continue }
                    val normalized = text.trim().replace(Regex("\\s+"), " ")
                    if (humanText(text) && normalized.length > (longest?.length ?: 0)) longest = normalized
                }
            }
        }
        parsed.fields?.let(::visit)
        return longest
    }

    private val urlOnly = Regex("(?i)(?:[a-z][a-z0-9+.-]*://|www\\.)\\S+")
    private val spaces = Regex("\\s+")
    private val identifier = Regex("[\\p{ASCII}&&[\\w@./:+\\-=]]+")
    fun humanText(text: String): Boolean {
        // Check the original field too: trim must not hide boundary wire/control bytes.
        if (text.any { it.isISOControl() && it !in "\t\n\r" }) return false
        val plain = text.trim()
        if (plain.length < 2 || identifier.matches(plain)) return false
        // Match each token once; repeated URL schemes cannot cause nested-regex backtracking.
        if (plain.splitToSequence(spaces).all { urlOnly.matches(it.trim('<', '>', '"', '\'')) }) return false
        var count = 0; var letters = 0; var cjk = 0; var spaces = 0; var punct = 0
        var index = 0
        while (index < plain.length) {
            val point = plain.codePointAt(index)
            val type = Character.getType(point)
            if (point == 0xfffd || type in listOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
                    Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt()) ||
                (Character.isISOControl(point) && point !in listOf(9, 10, 13))) return false
            if (Character.isLetter(point)) letters++
            if (point in 0x3400..0x9fff || point in 0xf900..0xfaff || point in 0x20000..0x323af ||
                point in 0x3040..0x30ff || point in 0xac00..0xd7af) cjk++
            if (Character.isWhitespace(point)) spaces++
            if (type in listOf(Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
                    Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
                    Character.OTHER_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
                    Character.FINAL_QUOTE_PUNCTUATION.toInt())) punct++
            count++
            index += Character.charCount(point)
        }
        // Natural-language signals, not merely printable bytes or a wire-tag fragment like @z.
        return (letters >= 4 || cjk >= 2) && (cjk >= 2 || spaces > 0 || punct > 0) &&
            (cjk + spaces + punct) * 100 >= count * 8 && punct * 2 <= count
    }

    fun shape(bytes: ByteArray, maxBytes: Int, guard: () -> Unit): String {
        if (maxBytes < 80) return "proto_shape_v1 omitted=1\n".take(maxOf(0, maxBytes))
        val parsed = parse(bytes, guard)
        val out = StringBuilder("proto_shape_v1 values=0 parsed=${if (parsed.fields != null) 1 else 0}\n")
        var omitted = parsed.limited
        fun visit(fields: List<Field>) {
            for (field in fields) {
                guard()
                val line = "    depth=${field.depth} field=${field.number} wire=${field.wire} len=${bucket(field.length)}\n"
                if (out.length + line.length + 24 > maxBytes) { omitted = true; continue }
                out.append(line)
                field.children?.let(::visit)
            }
        }
        parsed.fields?.let(::visit)
        return out.append("  fields_omitted=${if (omitted) 1 else 0}\n").toString()
    }

    private fun bucket(length: Int): String = when (length) {
        0 -> "0"
        in 1..16 -> "1_16"
        in 17..64 -> "17_64"
        in 65..256 -> "65_256"
        in 257..1024 -> "257_1024"
        else -> "gt1024"
    }
}
