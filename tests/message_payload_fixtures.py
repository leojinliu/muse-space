"""JVM doubles for Android JSON/base64; JSON parsing uses the cached Gson implementation."""

JSON_STUB = r'''
package org.json
import com.google.gson.*
import com.google.gson.internal.Streams
import com.google.gson.stream.*
import java.io.StringReader
private fun wrap(value: JsonElement?): Any? = when {
    value == null || value.isJsonNull -> null
    value.isJsonObject -> JSONObject(value.asJsonObject)
    value.isJsonArray -> JSONArray(value.asJsonArray)
    value.asJsonPrimitive.isString -> value.asString
    value.asJsonPrimitive.isBoolean -> value.asBoolean
    else -> value.asNumber
}
class JSONObject(private val value: JsonObject) {
    companion object { val NULL = Any() }
    fun keys(): Iterator<String> = value.entrySet().map { it.key }.iterator()
    fun opt(key: String): Any? = wrap(value.get(key))
}
class JSONArray(private val value: JsonArray) {
    fun length() = value.size()
    fun opt(index: Int): Any? = wrap(value.get(index))
}
class JSONTokener(text: String) {
    private val reader = JsonReader(StringReader(text)).apply { isLenient = false }
    fun nextValue(): Any? = wrap(Streams.parse(reader))
    fun nextClean(): Char = if (reader.peek() == JsonToken.END_DOCUMENT) '\u0000' else 'x'
}
'''

BASE64_STUB = r'''package android.util
object Base64 {
    const val DEFAULT = 0
    const val URL_SAFE = 8
    fun decode(text: String, flags: Int): ByteArray =
        (if (flags == URL_SAFE) java.util.Base64.getUrlDecoder() else java.util.Base64.getDecoder()).decode(text)
}
'''
