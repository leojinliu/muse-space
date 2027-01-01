"""Compile the production probe with strict Android doubles, then replay its SQL on SQLite."""
import os
from pathlib import Path
import sqlite3
import subprocess
from message_payload_fixtures import JSON_STUB, BASE64_STUB


def run(work, main, compiler, stdlib, annotations, environment, fitter):
    from guest_files import jar
    gson = jar('com.google.code.gson', 'gson', '2.8.1')
    sources = {
        'Json.kt': JSON_STUB,
        'Base64.kt': BASE64_STUB,
        'Cursor.kt': r'''
package android.database
class Cursor(val rows: List<List<Any?>>) : java.io.Closeable {
    var position = -1
    fun moveToFirst(): Boolean { position = 0; return rows.isNotEmpty() }
    fun moveToNext(): Boolean { position++; return position < rows.size }
    fun getString(i: Int): String = rows[position][i] as String
    fun getLong(i: Int): Long = rows[position][i] as Long
    fun getBlob(i: Int): ByteArray = rows[position][i] as ByteArray
    fun isNull(i: Int) = rows[position][i] == null
    override fun close() { SQLiteCounters.closed++ }
}
object SQLiteCounters { var closed = 0 }
fun interface DatabaseErrorHandler { fun onCorruption(db: android.database.sqlite.SQLiteDatabase) }
''',
        'Cancellation.kt': r'''
package android.os
class OperationCanceledException : RuntimeException()
class CancellationSignal {
    @Volatile var isCanceled = false
    fun cancel() { isCanceled = true }
}
''',
        'SQLite.kt': r'''
package android.database.sqlite
import android.database.*
import android.os.*
open class SQLiteException : RuntimeException("PRIVATE_ERROR_PATH_AND_CONTENT")
class SQLiteDatabaseLockedException : SQLiteException()
class SQLiteTableLockedException : SQLiteException()
class SQLiteDatabaseCorruptException : SQLiteException()
class SQLiteAccessPermException : SQLiteException()
class SQLiteCantOpenDatabaseException : SQLiteException()
class SQLiteDiskIOException : SQLiteException()
class SQLiteDatabase : java.io.Closeable {
    data class Column(val name: String, val type: String, val max: Any? = null)
    data class Table(val name: String, val columns: List<Column>, val count: Long = 3)
    companion object {
        const val OPEN_READONLY = 1
        const val NO_LOCALIZED_COLLATORS = 16
        var tables = listOf<Table>()
        var shapeRows = listOf<List<Any?>>()
        var shapeFailure = false
        val headers = mutableMapOf<String, ByteArray?>()
        val headerMissing = mutableSetOf<String>()
        val queries = ArrayList<String>()
        val paths = ArrayList<String>()
        var opens = 0
        var closes = 0
        var readonly = true
        var failure: Exception? = null
        var slowQuery = false
        @Volatile var slowOpen = false
        var corruptionCallbacks = 0
        fun openDatabase(path: String, factory: Any?, flags: Int, handler: DatabaseErrorHandler): SQLiteDatabase {
            check(flags == OPEN_READONLY or NO_LOCALIZED_COLLATORS && factory == null)
            check(path.endsWith("/databases/hatch_offline_conversation.db"))
            opens++; paths.add(path)
            if (slowOpen) Thread.sleep(2000)
            val db = SQLiteDatabase()
            if (failure is SQLiteDatabaseCorruptException) {
                corruptionCallbacks++
                handler.onCorruption(db)
                error("Corruption handler must abort, never retry/delete")
            }
            failure?.let { throw it }
            return db
        }
    }
    val isReadOnly get() = readonly
    private var queryOnly = false
    fun rawQuery(sql: String, args: Array<String>?, signal: CancellationSignal): Cursor {
        check(args == null)
        while (slowQuery && !signal.isCanceled) Thread.sleep(1)
        if (signal.isCanceled) throw OperationCanceledException()
        queries.add(sql)
        fun scalar(value: Any?) = Cursor(listOf(listOf(value)))
        if (sql == "PRAGMA busy_timeout=0") return scalar(0L)
        if (sql == "PRAGMA query_only=ON") { queryOnly = true; return Cursor(emptyList()) }
        if (sql == "PRAGMA query_only") return scalar(if (queryOnly) 1L else 0L)
        check(queryOnly)
        if (sql == "SELECT name FROM sqlite_master WHERE type='table' LIMIT 9")
            return Cursor(tables.take(9).map { listOf(it.name) })
        if (sql.contains("ORDER BY rowid DESC LIMIT 1")) {
            val column = listOf("json", "snippet", "title").single { sql.contains("typeof($it)") }
            if (column in headerMissing) throw SQLiteException()
            return scalar(headers[column])
        }
        if (sql.contains("FROM offline_messages ORDER BY rowid DESC LIMIT 3")) {
            if (shapeFailure) throw SQLiteException()
            return Cursor(shapeRows.take(3))
        }
        val quoted = Regex("\"([^\"]+)\"").findAll(sql).map { it.groupValues[1] }.toList()
        if (sql.startsWith("PRAGMA table_info(")) {
            val table = tables.first { it.name == quoted.single() }
            // cid/default/pk sentinels would fail casts if the probe ever reads them.
            return Cursor(table.columns.map { listOf(Any(), it.name, it.type, Any(), Any(), Any()) })
        }
        if (sql.startsWith("SELECT COUNT(*) FROM "))
            return scalar(tables.first { it.name == quoted.single() }.count)
        if (sql.startsWith("SELECT MAX(CASE WHEN typeof(")) {
            check(sql.contains("='integer' THEN") && quoted.size == 3 && quoted[0] == quoted[1])
            val value = tables.first { it.name == quoted[2] }.columns.first { it.name == quoted[0] }.max
            return scalar(value as? Long) // SQL must filter text/float/blob, not coerce them.
        }
        error("Unexpected SQL")
    }
    override fun close() { closes++ }
}
''',
        'OfflineDatabaseTests.kt': r'''
package top.niunaijun.blackboxa.view.main
import android.database.sqlite.*
import android.database.sqlite.SQLiteDatabase as DB
import java.io.File
import java.nio.file.Files
import top.niunaijun.blackbox.core.env.BEnvironment
private object NotificationChecks { const val PRESENCE_CANDIDATE_MAX_BYTES = 60000 }
object OfflineDatabaseTests {
    private const val MAX_REPORT_BYTES = 112 * 1024
    FITTER
    @JvmStatic fun main(args: Array<String>) {
        val root = File(args[0], "offline-root").apply { mkdirs() }
        BEnvironment.root = root
        fun dir(id: Int) = BEnvironment.getDataDir("com.facebook.aura", id)
        fun put(id: Int): File = File(dir(id), "databases/hatch_offline_conversation.db").apply {
            parentFile.mkdirs(); writeText("PRIVATE_ROW_CONTENT")
        }
        val file = put(87091)
        val now = 1_800_000_000_000L
        fun collect(tick: () -> Long = { 0L }) = OfflineDatabaseProbe.collect(root, ::dir, now, tick)
        fun bounded(text: String) {
            check(text.toByteArray().size <= OfflineDatabaseProbe.MAX_REPORT_BYTES)
            for (value in listOf("87091", "PRIVATE", root.absolutePath, "1800000", "9466848"))
                check(!text.contains(value)) { text }
        }
        DB.tables = listOf(DB.Table("messages", listOf(
            DB.Column("thread_id", "INTEGER", 999999999999L),
            DB.Column("body", "TEXT", "PRIVATE_BODY"),
            DB.Column("created_at", "INTEGER", now - 59_999),
            DB.Column("updated_at", "BIGINT", (now - 60_000) / 1000),
            DB.Column("read_time", "INT", (now - 3_600_000) * 1000),
            DB.Column("unread_time", "INT8", (now - 86_400_000) * 1_000_000),
            DB.Column("lastTimestamp", "INTEGER", now - 604_800_000),
            DB.Column("created_future", "INTEGER", now + 1),
            DB.Column("unread_count", "INTEGER", 1L),
            DB.Column("created_text", "INTEGER", "PRIVATE_TEXT_MAX"),
            DB.Column("updated_null", "INTEGER"),
            DB.Column("read_real", "INTEGER", 1.5),
            DB.Column("read_blob", "INTEGER", byteArrayOf(1, 2)),
            DB.Column("created_id", "INTEGER", now),
            DB.Column("updated_string", "TEXT", "PRIVATE_TIMESTAMP")
        )), DB.Table("empty", emptyList(), 0))
        val healthy = collect()
        bounded(healthy)
        check(healthy.contains("profile=p1 status=ok")) { healthy }
        check(healthy.contains("table=messages") && healthy.contains("rows=3"))
        check(healthy.contains("table=empty") && healthy.contains("rows=0"))
        for (age in listOf("lt1m", "1m_1h", "1h_1d", "1d_7d", "ge7d", "future", "unknown"))
            check(healthy.contains("max_age=$age")) { healthy }
        check(healthy.contains("column=body type=TEXT"))
        check(DB.queries.none { it.startsWith("SELECT MAX") &&
            listOf("thread_id", "created_id", "updated_string").any(it::contains) })
        File(args[0], "offline-queries.txt").writeText(DB.queries.joinToString("\n-- query --\n"))
        check(DB.opens == DB.closes && android.database.SQLiteCounters.closed == DB.queries.size)
        check(file.readText() == "PRIVATE_ROW_CONTENT")

        // Header diagnostics inspect only 16 raw bytes and never decode payload text.
        val magic = ByteArray(16) { it.toByte() }
        DB.headers["json"] = magic + "PRIVATE_MESSAGE_TAIL".toByteArray()
        DB.headers["snippet"] = "AAAAAAAAAAAAAAAA_PRIVATE_SNIPPET".toByteArray()
        DB.headers["title"] = "0123456789ABCDEF_PRIVATE_TITLE".toByteArray()
        val headerReport = collect(); bounded(headerReport)
        check(headerReport.contains("head_bytes_v1 magic_only=1 text=0"))
        check(headerReport.contains("blob=json head=000102030405060708090a0b0c0d0e0f entropy=high printable_ratio=0%"))
        check(headerReport.contains("blob=snippet head=41414141414141414141414141414141 entropy=low printable_ratio=100%"))
        check(headerReport.contains("blob=title head=30313233343536373839414243444546 entropy=high printable_ratio=100%"))
        check(HeadBytesProbe.describe(byteArrayOf(65, 0, 66, -1)) == "head=410042ff entropy=medium printable_ratio=50%")
        check(HeadBytesProbe.describe(ByteArray(0)) == "status=empty")
        check(HeadBytesProbe.describe(magic) == HeadBytesProbe.describe(magic + "Different private tail".toByteArray()))
        val headerLines = headerReport.lines().filter { it.startsWith("head_bytes_v1 profile=") }
        check(headerLines.size == 3 && headerLines.sumOf { it.length + 1 } <= HeadBytesProbe.PROFILE_REPORT_BYTES)
        DB.headerMissing.add("snippet")
        val partialHeaders = collect(); bounded(partialHeaders)
        check(partialHeaders.contains("blob=snippet status=sqlite"))
        check(partialHeaders.contains("blob=json head=") && partialHeaders.contains("blob=title head="))
        DB.headerMissing.clear()

        // Three newest rows, report-local profile label, fixed role categories;
        // every value type and malformed/oversized payload remains content-free.
        val payload = """{"text":"PRIVATE_MESSAGE","count":987654321,"flag":true,"nothing":null,"items":[{"body":"PRIVATE_NESTED"}],"a":{"b":{"c":{"d":{"secret":"PRIVATE_DEEP"}}}},"PRIVATE KEY\nforged":"PRIVATE_VALUE","account_123456789":"PRIVATE_ID"}""".toByteArray()
        DB.shapeRows = listOf(
            listOf(3L, payload.size.toLong(), 0L, payload),
            listOf(4L, 14L, 3L, byteArrayOf(0, 1, 0xff.toByte())),
            listOf(0L, 1000000L, 2L, null),
            listOf(1L, 123L, 1L, "PRIVATE_FOURTH".toByteArray()))
        val shaped = collect(); bounded(shaped)
        check(shaped.contains("json_shape_v1 profile=p1 status=ok")) { shaped }
        check(shaped.contains("sample=1 role=assistant bytes=${payload.size} first=brace top=object"))
        check(shaped.contains("sample=2 role=unknown bytes=14 first=binary top=unparsed"))
        check(shaped.contains("sample=3 role=user bytes=1000000 first=other top=unavailable"))
        check(shaped.contains("samples=3") && !shaped.contains("sample=4"))
        for (field in listOf("path=$.text type=string len=1_16", "path=$.count type=number",
                "path=$.flag type=boolean", "path=$.nothing type=null", "path=$.items[] type=object",
                "path=$.items[].body type=string", "path=$.a.b.c type=object", "path=$.a.b.c.d type=object",
                "path=$.<redacted> type=string", "paths_omitted=1")) check(shaped.contains(field)) { shaped }
        check(!shaped.contains("987654321") && !shaped.contains("secret") && !shaped.contains("123456789"))
        check(JsonShapeProbe.shape("""{"text":"SECRET_ONE","count":123456,"flag":true}""".toByteArray()) ==
            JsonShapeProbe.shape("""{"text":"SECRET_TWO","count":999999,"flag":false}""".toByteArray()))
        for ((json, type) in listOf("[]" to "array", "null" to "null", "false" to "boolean",
                "987654321" to "number", "\"PRIVATE_STRING\"" to "string")) {
            val shape = JsonShapeProbe.shape(json.toByteArray())
            check(shape.contains("top=$type") && !shape.contains("PRIVATE") && !shape.contains("987654321"))
        }
        for ((length, bucket) in listOf(0 to "0", 1 to "1_16", 16 to "1_16", 17 to "17_64",
                64 to "17_64", 65 to "65_256", 256 to "65_256", 257 to "257_1024",
                1024 to "257_1024", 1025 to "gt1024")) {
            val shape = JsonShapeProbe.shape(("\"" + "界".repeat(length) + "\"").toByteArray())
            check(shape.contains("top=string len=$bucket") && !shape.contains("界"))
        }
        val wide = ("{" + (1..500).joinToString(",") { "\"field_$it\":\"PRIVATE_VALUE\"" } + "}").toByteArray()
        check(JsonShapeProbe.shape(wide, 600).let { it.length <= 600 && it.contains("paths_omitted=1") && !it.contains("PRIVATE") })
        check(JsonShapeProbe.shape("[".repeat(33).plus("]".repeat(33)).toByteArray()).contains("top=unparsed"))
        val encoded = java.io.ByteArrayOutputStream().also { output ->
            java.util.zip.GZIPOutputStream(output).use { it.write(payload) }
        }.toByteArray()
        check(JsonShapeProbe.shape(java.util.Base64.getEncoder().encode(encoded)).let {
            it.contains("top=object") && it.contains("path=$.text") && !it.contains("PRIVATE") })
        check(runCatching { JsonShapeProbe.shape(payload) { throw android.os.OperationCanceledException() } }.isFailure)
        val wire = byteArrayOf(10, 13) + "PRIVATE_PROTO".toByteArray() + byteArrayOf(16, 42)
        val jsonRows = DB.shapeRows
        DB.shapeRows = listOf(listOf(3L, wire.size.toLong(), 3L, wire))
        val wireReport = collect(); bounded(wireReport)
        check(wireReport.contains("proto_shape_v1 values=0 parsed=1"))
        check(wireReport.contains("field=1 wire=2 len=1_16") && wireReport.contains("field=2 wire=0 len=1_16"))
        check(!wireReport.contains("PRIVATE_PROTO") && !wireReport.contains("value=42"))
        val wrappedWire = java.io.ByteArrayOutputStream().also { output ->
            java.util.zip.GZIPOutputStream(output).use { it.write(wire) }
        }.toByteArray()
        check(JsonShapeProbe.shape(wrappedWire).contains("proto_shape_v1 values=0 parsed=1"))
        DB.shapeRows = jsonRows
        DB.shapeFailure = true
        val missingJson = collect(); bounded(missingJson)
        check(missingJson.contains("json_shape_v1 profile=p1 status=sqlite") && missingJson.contains("table=messages"))
        DB.shapeFailure = false

        for ((failure, category) in listOf(
                SQLiteDatabaseLockedException() to "locked", SQLiteTableLockedException() to "locked",
                SQLiteDatabaseCorruptException() to "corrupt", SQLiteAccessPermException() to "access",
                SQLiteCantOpenDatabaseException() to "open", SQLiteDiskIOException() to "io",
                SQLiteException() to "sqlite", SecurityException("PRIVATE") to "access")) {
            DB.failure = failure
            val report = collect(); bounded(report)
            check(report.contains("status=$category")) { report }
        }
        check(DB.corruptionCallbacks == 1 && file.exists())
        DB.failure = null
        DB.readonly = false
        check(collect().contains("status=unsafe"))
        DB.readonly = true
        DB.slowQuery = true
        val start = System.nanoTime()
        check(collect().contains("status=budget"))
        check(System.nanoTime() - start < 1_000_000_000L)
        DB.slowQuery = false
        var ticks = 0L
        check(collect { ticks += 1_000_000_000L; ticks }.contains("deadline_hit=1"))
        check(collect { Long.MAX_VALUE }.contains("deadline_hit=0"))
        check(OfflineDatabaseProbe.collect(root, ::dir, stopped = { true }).contains("deadline_hit=1"))

        val outside = File(args[0], "outside.db").apply { writeText("PRIVATE") }
        val sidecar = File(file.path + "-wal")
        Files.createSymbolicLink(sidecar.toPath(), outside.toPath())
        val opens = DB.opens
        check(collect().contains("status=unsafe") && DB.opens == opens)
        sidecar.delete()
        file.delete()
        check(collect().contains("status=missing"))
        check(!file.exists())
        Files.createSymbolicLink(file.toPath(), outside.toPath())
        check(collect().contains("status=unsafe"))
        file.delete(); put(87091)
        check(OfflineDatabaseProbe.collect(root, { outside }).contains("skipped=1"))

        // Schema injection/opaque identifiers and oversized schema are bounded.
        DB.tables = listOf(DB.Table("PRIVATE\nforged", emptyList()), DB.Table("messages", listOf(
            DB.Column("PRIVATE\nforged", "TEXT"), DB.Column("okay", "PRIVATE\nforged"),
            DB.Column("account_123456789", "INTEGER"), DB.Column("normal", "INTEGER"))))
        val filtered = collect(); bounded(filtered)
        check(filtered.contains("omitted=1") && filtered.contains("column=normal type=INTEGER"))
        DB.tables = (1..12).map { DB.Table("table_$it", emptyList()) }
        check(collect().lines().count { it.startsWith("  table=") } == 8)
        DB.tables = listOf(DB.Table("messages", (1..40).map { DB.Column("col_$it", "INT") }))
        val columns = collect(); bounded(columns)
        check(columns.lines().count { it.contains("column=") } == 32 && columns.contains("omitted=1"))
        for (id in 1..20) put(id)
        val capped = collect(); bounded(capped)
        check(capped.contains("profiles_capped=1") && capped.contains("profiles=16"))
        check(capped.lines().count { it.startsWith("profile=p") } == 16)
        check(capped.lines().count { it.startsWith("json_shape_v1 profile=p") } == 16)
        check(capped.lines().count { it.contains("samples=3") } == 16)
        check(capped.lines().count { it.startsWith("head_bytes_v1 profile=") } == 48)

        // Preserve presence, inventory, DB probe and identity even at all byte caps.
        val presence = "Presence candidates (1.8.6 budgeted; fixture)\n" + "p".repeat(60000)
        val body = "Muse Space diagnostics\n" + "界".repeat(40000) + "\n" + presence +
            "\nMuse source\n" + "界".repeat(40000)
        val inventory = "guest_files_v1\n" + "g".repeat(15985)
        val offline = "offline_db_v1\n" + "d".repeat(2986) + "j".repeat(JsonShapeProbe.MAX_REPORT_BYTES)
        val combined = fitReport(body, utf8Size(inventory) + 2 + utf8Size(offline) + 2) +
            "\n\n" + inventory + "\n\n" + offline
        check(utf8Size(combined) <= MAX_REPORT_BYTES)
        check(combined.startsWith("Muse Space diagnostics\n"))
        check(combined.contains(presence) && combined.contains(inventory) && combined.endsWith(offline))
        val absent = File(args[0], "absent-offline")
        check(OfflineDatabaseProbe.collect(absent, ::dir).contains("status=missing") && !absent.exists())

        // Native open cannot accept a cancellation signal: deadline returns, and
        // a concurrent report cannot enqueue another native open behind it.
        DB.slowOpen = true
        check(OfflineDatabaseProbe.report().contains("status=budget"))
        check(OfflineDatabaseProbe.report().contains("status=busy"))
        DB.slowOpen = false
        Thread.sleep(650)
        println("PASS 1.8.5 production Kotlin offline DB: privacy, buckets, caps, cancellation, errors, paths and export retention")
    }
}
'''.replace('    FITTER', fitter),
    }
    files = []
    for name, source in sources.items():
        path = work / name
        path.write_text(source)
        files.append(str(path))
    subprocess.run(['java', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib', '-no-reflect', '-classpath', os.pathsep.join([stdlib, annotations, gson]),
                    '-d', str(work / 'offline-classes'), str(main / 'OfflineDatabaseProbe.kt'),
                    str(main / 'JsonShapeProbe.kt'), str(main / 'HeadBytesProbe.kt'), str(main / 'MessagePayload.kt'), str(main / 'ProtobufPayload.kt'),
                    str(environment), *files], check=True, timeout=60)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'offline-classes'), stdlib, gson]),
                    'top.niunaijun.blackboxa.view.main.OfflineDatabaseTests', str(work)],
                   check=True, timeout=15)
    replay_sql(work)


def replay_sql(work):
    """Real SQLite including a live uncheckpointed WAL, dynamic types and exclusive lock."""
    path = work / 'actual.db'
    writer = sqlite3.connect(path)
    writer.execute('PRAGMA journal_mode=WAL')
    writer.execute('PRAGMA wal_autocheckpoint=0')
    now = 1_800_000_000_000
    writer.execute('''CREATE TABLE messages(thread_id INTEGER, body TEXT, created_at INTEGER,
        updated_at BIGINT, read_time INT, unread_time INT8, lastTimestamp INTEGER,
        created_future INTEGER, unread_count INTEGER, created_text INTEGER, updated_null INTEGER,
        read_real INTEGER, read_blob INTEGER, created_id INTEGER, updated_string TEXT)''')
    writer.execute('CREATE TABLE empty(no_content TEXT)')
    writer.execute('CREATE TABLE offline_messages(role, json)')
    writer.execute('CREATE TABLE offline_threads(snippet, title)')
    values = (999999999999, 'PRIVATE_BODY', now - 59999, (now - 60000) // 1000,
              (now - 3600000) * 1000, (now - 86400000) * 1000000, now - 604800000,
              now + 1, 1, 'PRIVATE_TEXT_MAX', None, 1.5, b'PRIVATE_BLOB', now, 'PRIVATE_TIMESTAMP')
    writer.executemany('INSERT INTO messages VALUES (' + ','.join('?' * len(values)) + ')', [values] * 3)
    writer.commit()
    snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
    queries = (work / 'offline-queries.txt').read_text().split('\n-- query --\n')
    reader = sqlite3.connect(path.as_uri() + '?mode=ro&immutable=0', uri=True)
    for sql in queries:
        rows = reader.execute(sql).fetchall()
        if sql.startswith('SELECT COUNT(*) FROM "messages"'):
            assert rows == [(3,)]  # Rows exist only in the live WAL.
        if sql.startswith('SELECT MAX'):
            assert len(rows) == 1 and (rows[0][0] is None or type(rows[0][0]) is int)
            assert 'PRIVATE' not in str(rows)
    assert reader.execute('PRAGMA query_only').fetchone() == (1,)
    try:
        reader.execute('DELETE FROM messages')
        raise AssertionError('Read-only probe connection accepted a write')
    except sqlite3.OperationalError:
        pass
    reader.close()
    assert all(p.read_bytes() == data for p, data in snapshots.items())
    shape_sql, = [q for q in queries if 'FROM offline_messages ORDER BY rowid DESC LIMIT 3' in q]
    # Replay the exact production SQL, including byte limits before CursorWindow.
    cases = [('USER', b'{"text":"PRIVATE_OLD"}'), ('assistant', b'[1]'),
             ('PRIVATE_ROLE', b'\x00\xff'), (sqlite3.Binary(b'PRIVATE_ROLE'), b'x' * 65537)]
    writer.executemany('INSERT INTO offline_messages(role,json) VALUES (?,?)', cases)
    writer.commit()
    snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
    reader = sqlite3.connect(path.as_uri() + '?mode=ro&immutable=0', uri=True)
    assert reader.execute(shape_sql).fetchall() == [
        (4, 65537, 2, None), (4, 2, 3, b'\x00\xff'), (3, 3, 1, b'[1]')]
    reader.close()
    assert all(p.read_bytes() == data for p, data in snapshots.items())
    for role, category in [('user', 0), ('HUMAN', 1), ('system', 2), ('Assistant', 3),
                           (None, 4), (42, 4), ('unrecognized', 4)]:
        for value, size, first, blob in [('{"text":"界"}', 14, 0, '{"text":"界"}'.encode()),
                                        (None, 0, 3, None), (123, 0, 3, None),
                                        (b'', 0, 3, None), (b'[]', 2, 1, b'[]'),
                                        (b'a' * 65536, 65536, 2, b'a' * 65536)]:
            writer.execute('INSERT INTO offline_messages(role,json) VALUES (?,?)', (role, value))
            assert writer.execute(shape_sql).fetchone() == (category, size, first, blob)
    # Replay the exact three header queries: newest row, no tail, no expansion.
    head_queries = [q for q in queries if 'ORDER BY rowid DESC LIMIT 1' in q]
    assert len(head_queries) == 3
    writer.execute('INSERT INTO offline_threads VALUES (?,?)', (b'Old snippet', b'Old title'))
    for value, expected in [(None, None), (123, None), (b'', None),
                            (b'0123456789abcdefPRIVATE_TAIL', b'0123456789abcdef'),
                            ('你好世界额外文字', '你好世界额外文字'.encode()[:16]),
                            (b'z' * 1000000, b'z' * 16)]:
        writer.execute('INSERT INTO offline_messages(json) VALUES (?)', (value,))
        writer.execute('INSERT INTO offline_threads VALUES (?,?)', (value, value))
        for sql in head_queries:
            assert writer.execute(sql).fetchall() == [(expected,)], (sql, type(value).__name__)
    writer.close()
    locked = work / 'locked.db'
    writer = sqlite3.connect(locked)
    writer.execute('CREATE TABLE messages(created_at INTEGER)')
    writer.commit()
    writer.execute('BEGIN EXCLUSIVE')
    reader = sqlite3.connect(locked.as_uri() + '?mode=ro&immutable=0', uri=True, timeout=0)
    try:
        reader.execute(queries[3]).fetchall()
        raise AssertionError('Expected SQLITE_BUSY')
    except sqlite3.OperationalError as e:
        assert e.sqlite_errorcode == sqlite3.SQLITE_BUSY
    reader.close()
    writer.rollback()
    writer.close()
    corrupt = work / 'corrupt.db'
    corrupt.write_bytes(b'NOT_A_DATABASE_PRIVATE_CONTENT')
    reader = sqlite3.connect(corrupt.as_uri() + '?mode=ro&immutable=0', uri=True)
    try:
        reader.execute(queries[3]).fetchall()
        raise AssertionError('Expected SQLITE_NOTADB')
    except sqlite3.DatabaseError as e:
        assert e.sqlite_errorcode == sqlite3.SQLITE_NOTADB
    reader.close()
    assert corrupt.read_bytes() == b'NOT_A_DATABASE_PRIVATE_CONTENT'
    print('PASS production SQL on real SQLite: live WAL, integer-only MAX, query_only, locked/corrupt and unchanged DB/WAL bytes')


if __name__ == '__main__':
    import guest_files  # Run the shared JVM harness when invoked directly as well.
