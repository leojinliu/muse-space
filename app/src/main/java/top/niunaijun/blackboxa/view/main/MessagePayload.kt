package top.niunaijun.blackboxa.view.main

import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import org.json.JSONTokener

/** Bounded, transient decoding shared by previews and structural diagnostics. Never logs. */
internal object MessagePayload {
    const val MAX_BYTES = 64 * 1024
    private const val MAX_DECODED_BYTES = 4 * MAX_BYTES
    private const val MAX_VARIANTS = 8
    private const val MAX_TRANSFORMS = 3
    private const val MAX_DEPTH = 32
    private val base64 = Regex("[A-Za-z0-9+/_-]+={0,2}")
    private val scalar = Regex("(?:null|true|false|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")
    data class Parsed(val value: Any?)
    data class Variant(val bytes: ByteArray, val depth: Int,
        var envelope: Boolean = false, var compressed: Boolean = false)

    fun variants(blob: ByteArray): List<Variant> {
        if (blob.isEmpty() || blob.size > MAX_BYTES) return emptyList()
        val result = arrayListOf(Variant(blob, 0))
        var total = blob.size
        var index = 0
        while (index < result.size) {
            val item = result[index++]
            val bytes = item.bytes
            val gzip = bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
            val zlib = bytes.size >= 2 && (bytes[0].toInt() and 0x8f) == 8 &&
                (((bytes[0].toInt() and 255) shl 8) + (bytes[1].toInt() and 255)) % 31 == 0
            // Recognized compressed envelopes never become printable garbage on failure.
            item.envelope = gzip || zlib
            item.compressed = gzip || zlib
            if (item.depth >= MAX_TRANSFORMS) continue
            fun add(decoded: ByteArray?) {
                if (decoded == null || decoded.isEmpty() || decoded.size > MAX_BYTES ||
                    total + decoded.size > MAX_DECODED_BYTES || result.size >= MAX_VARIANTS ||
                    result.any { it.bytes.contentEquals(decoded) }) return
                total += decoded.size
                result.add(Variant(decoded, item.depth + 1))
                item.envelope = true
            }
            if (gzip || zlib) {
                add(try {
                    val input = ByteArrayInputStream(bytes)
                    (if (gzip) GZIPInputStream(input) else InflaterInputStream(input)).use(::readBounded)
                } catch (_: Exception) { null })
            } else for (text in texts(bytes)) {
                val compact = text.filterNot { it == ' ' || it == '\r' || it == '\n' || it == '\t' }
                if (compact.length >= 8 && compact.length % 4 != 1 && base64.matches(compact)) {
                    add(try { Base64.decode(compact,
                        if ('-' in compact || '_' in compact) Base64.URL_SAFE else Base64.DEFAULT) }
                        catch (_: Exception) { null })
                }
            }
        }
        return result
    }

    private fun readBounded(input: InputStream): ByteArray? {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - output.size()))
            if (count < 0) return output.toByteArray()
            output.write(buffer, 0, count)
            if (output.size() > MAX_BYTES) return null
        }
    }

    fun texts(bytes: ByteArray, scanning: Boolean = false): List<String> {
        val result = ArrayList<String>()
        fun decode(charset: Charset) {
            try {
                result.add(charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF"))
            } catch (_: Exception) { }
        }
        decode(Charsets.UTF_8)
        // JSON's ASCII syntax supplies NUL bytes even when its strings are CJK.
        // Avoid interpreting arbitrary binary pairs as plausible CJK preview text.
        if (bytes.size >= 2 && bytes.size % 2 == 0) {
            val littleBom = bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()
            val bigBom = bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()
            val evenZeros = bytes.indices.count { it % 2 == 0 && bytes[it] == 0.toByte() }
            val oddZeros = bytes.indices.count { it % 2 == 1 && bytes[it] == 0.toByte() }
            // Scanning needs stronger evidence than parsing: random binary pairs
            // otherwise look like long CJK runs. A BOM fixes the byte order.
            when {
                littleBom -> decode(Charsets.UTF_16LE)
                bigBom -> decode(Charsets.UTF_16BE)
                !scanning && evenZeros + oddZeros > 0 -> {
                    decode(Charsets.UTF_16LE)
                    decode(Charsets.UTF_16BE)
                }
                scanning && oddZeros >= 2 && oddZeros * 4 >= bytes.size && evenZeros == 0 -> decode(Charsets.UTF_16LE)
                scanning && evenZeros >= 2 && evenZeros * 4 >= bytes.size && oddZeros == 0 -> decode(Charsets.UTF_16BE)
            }
        }
        return result.distinct()
    }

    fun parse(json: String): Parsed? = try {
        val text = json.trim()
        if (text.isEmpty() || (text[0] !in "{[\"" && !scalar.matches(text)) || !boundedDepth(text)) null
        else {
            val parser = JSONTokener(text)
            val root = parser.nextValue()
            if (parser.nextClean() != '\u0000') null else Parsed(root)
        }
    } catch (_: Exception) { null }
      catch (_: LinkageError) { null }

    private fun boundedDepth(json: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in json) {
            if (quoted) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == '"') quoted = false
            } else when (char) {
                '"' -> quoted = true
                '\'', '/' -> return false // No single quotes/comments hiding recursive nesting.
                '{', '[' -> if (++depth > MAX_DEPTH) return false
                '}', ']' -> if (--depth < 0) return false
            }
        }
        return depth == 0 && !quoted
    }
}
