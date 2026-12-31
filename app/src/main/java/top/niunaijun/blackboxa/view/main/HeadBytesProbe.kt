package top.niunaijun.blackboxa.view.main

import android.database.Cursor
import kotlin.math.ln

/** Raw magic only: at most 16 bytes, hex encoded. Never decodes or prints payload text. */
internal object HeadBytesProbe {
    const val PROFILE_REPORT_BYTES = 384
    private const val HEAD_BYTES = 16
    private const val HEX = "0123456789abcdef"
    val queries = listOf("json" to "offline_messages", "snippet" to "offline_threads", "title" to "offline_threads")
        .map { (column, table) -> column to """
            SELECT CASE WHEN typeof($column) IN ('blob','text')
                THEN substr(CAST($column AS BLOB),1,16) END
            FROM $table ORDER BY rowid DESC LIMIT 1
        """.trimIndent() }

    fun collect(cursor: Cursor): String =
        if (!cursor.moveToFirst() || cursor.isNull(0)) "status=unavailable"
        else describe(cursor.getBlob(0))

    internal fun describe(bytes: ByteArray): String {
        val head = bytes.take(HEAD_BYTES)
        if (head.isEmpty()) return "status=empty"
        val counts = IntArray(256)
        val hex = StringBuilder(HEAD_BYTES * 2)
        var printable = 0
        for (byte in head) {
            val value = byte.toInt() and 255
            counts[value]++
            hex.append(HEX[value ushr 4]).append(HEX[value and 15])
            if (value in 32..126) printable++
        }
        var entropy = 0.0
        for (count in counts) if (count > 0) {
            val probability = count.toDouble() / head.size
            entropy -= probability * ln(probability) / ln(2.0)
        }
        val bucket = when { entropy < 2.0 -> "low"; entropy < 3.5 -> "medium"; else -> "high" }
        return "head=$hex entropy=$bucket printable_ratio=${printable * 100 / head.size}%"
    }
}
