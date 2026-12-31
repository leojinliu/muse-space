"""Exercise the production passive checkin probe with real XML and strict SQLite doubles."""
import os
import subprocess
import sqlite3


def run(work, main, compiler, stdlib, annotations, environment, fitter):
    work = work / 'checkin'
    work.mkdir()
    sources = {
        'Cursor.kt': r'''
package android.database
class Cursor(val rows: List<List<Any?>>) : java.io.Closeable {
    var at = -1
    fun moveToFirst(): Boolean { at = 0; return rows.isNotEmpty() }
    fun moveToNext(): Boolean { at++; return at < rows.size }
    fun getString(i: Int) = rows[at][i] as String
    fun getLong(i: Int) = rows[at][i] as Long
    fun isNull(i: Int) = rows[at][i] == null
    override fun close() { }
}
fun interface DatabaseErrorHandler { fun onCorruption(db: android.database.sqlite.SQLiteDatabase) }
''',
        'Cancel.kt': r'''
package android.os
class CancellationSignal { @Volatile var isCanceled = false; fun cancel() { isCanceled = true } }
''',
        'SQLite.kt': r'''
package android.database.sqlite
import android.database.*
import android.os.*
open class SQLiteException : RuntimeException("PRIVATE_ERROR_PATH")
class SQLiteDatabaseCorruptException : SQLiteException()
class SQLiteDatabase : java.io.Closeable {
    companion object {
        const val OPEN_READONLY = 1
        const val NO_LOCALIZED_COLLATORS = 16
        var rows = listOf<List<Any?>>()
        var opens = 0
        var selects = 0
        var corrupt = false
        var slow = false
        var damaged = 0
        var queries = mutableListOf<Pair<String, Array<String>?>>()
        fun openDatabase(path: String, factory: Any?, flags: Int, handler: DatabaseErrorHandler): SQLiteDatabase {
            check(flags == OPEN_READONLY or NO_LOCALIZED_COLLATORS && factory == null)
            check(java.io.File(path).exists())
            opens++
            val db = SQLiteDatabase()
            if (corrupt) { damaged++; handler.onCorruption(db); error("must never repair or delete") }
            return db
        }
    }
    val isReadOnly = true
    var queryOnly = false
    fun rawQuery(sql: String, args: Array<String>?, signal: CancellationSignal): Cursor {
        queries.add(sql to args)
        if (sql == "PRAGMA busy_timeout=0") return Cursor(emptyList())
        if (sql == "PRAGMA query_only=ON") { queryOnly = true; return Cursor(emptyList()) }
        if (sql == "PRAGMA query_only") return Cursor(listOf(listOf(if (queryOnly) 1L else 0L)))
        check(queryOnly && sql.startsWith("SELECT ") && sql.endsWith(" LIMIT 257"))
        check(args != null && args.contains("checkin_enabled") && args.contains("android_id"))
        check(args.none { it.contains("token") || it.contains("secret") })
        check(sql.contains("length(CAST(value AS BLOB)) <= 80"))
        while (slow && !signal.isCanceled) Thread.sleep(1)
        if (signal.isCanceled) throw SQLiteException()
        selects++
        if (!sql.contains("FROM \"main\"")) throw SQLiteException()
        return Cursor(rows)
    }
    override fun close() { }
}
''',
        'CheckinTests.kt': r'''
package top.niunaijun.blackboxa.view.main
import java.io.File
import java.nio.file.Files
import android.database.sqlite.SQLiteDatabase
import top.niunaijun.blackbox.core.env.BEnvironment
private object NotificationChecks { const val PRESENCE_CANDIDATE_MAX_BYTES = 60000 }
object CheckinTests {
    const val MAX_REPORT_BYTES = 112 * 1024
    FITTER
    @JvmStatic fun main(args: Array<String>) {
        val root = File(args[0], "blackbox").apply { mkdirs() }
        BEnvironment.root = root
        val now = 1_800_000_000_000L
        fun dir(pkg: String, id: Int) = BEnvironment.getDataDir(pkg, id)
        fun put(pkg: String, id: Int, path: String, value: String): File {
            val file = File(dir(pkg, id), path); file.parentFile.mkdirs(); file.writeText(value); return file
        }
        fun report(tick: () -> Long = { 0L }) = CheckinProbe.collect(root, ::dir, now, tick)
        fun bounded(text: String) {
            check(text.toByteArray().size <= CheckinProbe.MAX_REPORT_BYTES)
            for (secret in listOf("SECRET_PAYLOAD", "SECRET_TOKEN", "PRIVATE_ERROR_PATH", "123abcdef456", "PRIVATE_NAME", root.absolutePath))
                check(!text.contains(secret)) { secret }
        }
        val gms = "com.google.android.gms"
        val gsf = "com.google.android.gsf"
        val prefs = put(gms, 2, "shared_prefs/CheckinService.xml", """<map>
            <boolean name="checkin_enabled" value="false"/>
            <string name="android_id">123abcdef456</string>
            <long name="last_checkin_success_time" value="${now - 120000}"/>
            <long name="last_checkin_attempt_time" value="${(now - 3_600_000) / 1000}"/>
            <string name="security_token">SECRET_TOKEN</string>
            <string name="PRIVATE_NAME">SECRET_PAYLOAD</string></map>""")
        put(gms, 2, "shared_prefs/mcs.xml", """<map><string name="connection_state">connected</string>
            <int name="connection_count" value="7"/><int name="disconnect_count" value="2"/>
            <long name="reconnect_count" value="3"/><int name="heartbeat_count" value="9"/></map>""")
        val db = put(gsf, 2, "databases/gservices.db", "fixture database: PRIVATE_NAME")
        SQLiteDatabase.rows = listOf(listOf("checkin_enabled", "1"), listOf("android_id", "0"), listOf("last_checkin", "0"))
        val before = root.walkTopDown().filter { it.isFile }.associate { it to it.readBytes() }
        val positive = report(); bounded(positive)
        for (part in listOf("source=gms status=ok parsed=2", "rows=11 matched=9 other=2", "checkin_enabled=false", "android_id=present",
                "last_success=lt1h", "last_attempt=lt1d", "mcs_state=connected", "mcs_connect=7", "mcs_disconnect=2",
                "mcs_reconnect=3", "mcs_heartbeat=9", "source=gsf status=ok parsed=1", "checkin_enabled=true", "android_id=missing"))
            check(positive.contains(part)) { part + "\n" + positive }
        check(SQLiteDatabase.opens == 1 && SQLiteDatabase.selects > 0)
        File(args[0], "query.sql").writeText(SQLiteDatabase.queries.first { it.first.startsWith("SELECT ") }.first)
        check(before.all { (file, bytes) -> file.readBytes().contentEquals(bytes) })
        check(CheckinProbe.category("checkin_enabled", "wat", now) == "other")
        check(CheckinProbe.category("android_id", "", now) == "missing")
        check(CheckinProbe.category("android_id", "-1", now) == "invalid")
        check(CheckinProbe.category("last_checkin", (now + 1).toString(), now) == "future")
        check(CheckinProbe.category("last_checkin", Long.MAX_VALUE.toString(), now) == "future")
        check(CheckinProbe.category("last_checkin", "9", now) == "invalid")
        check(CheckinProbe.category("mcs_state", "1", now) == "unknown")
        check(CheckinProbe.category("mcs_connect", "-1", now) == "invalid")
        put(gms, 2, "shared_prefs/gservices.xml", "<map><boolean name=\"checkin_enabled\" value=\"true\"/></map>")
        check(report().contains("checkin_enabled=mixed"))
        // A successful empty source is a control, never evidence of missing ID or false gating.
        prefs.writeText("<map/>")
        File(dir(gms, 2), "shared_prefs/gservices.xml").delete()
        val empty = report(); bounded(empty)
        check(empty.contains("android_id=unobserved"))
        // XML entities are rejected before the parser can resolve a local/remote resource.
        prefs.writeText("<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///PRIVATE_NAME'>]><map><string name='android_id'>&x;</string></map>")
        val xxe = report(); bounded(xxe); check(xxe.contains("errors=1"))
        prefs.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
        check(report().contains("errors=1"))
        prefs.writeText("<map/>" + " ".repeat(131072))
        check(report().contains("capped=1"))
        // Never follow package, file or WAL links, or run a destructive corruption callback.
        val outside = File(args[0], "outside").apply { writeText("SECRET_PAYLOAD") }
        val wal = File(db.path + "-wal")
        Files.createSymbolicLink(wal.toPath(), outside.toPath())
        val opens = SQLiteDatabase.opens
        check(report().contains("errors=1")); check(SQLiteDatabase.opens == opens)
        wal.delete()
        SQLiteDatabase.corrupt = true
        check(report().contains("errors=1") && db.exists() && SQLiteDatabase.damaged == 1)
        SQLiteDatabase.corrupt = false
        SQLiteDatabase.slow = true
        val timed = report(); bounded(timed); check(timed.contains("deadline_hit=1"))
        SQLiteDatabase.slow = false
        val mismatch = CheckinProbe.collect(root, { _, _ -> outside }, now, { 0L })
        bounded(mismatch); check(mismatch.contains("status=unavailable"))
        var elapsed = 0L
        bounded(report { elapsed += 100_000_000L; elapsed }.also { check(it.contains("deadline_hit=1")) })
        for (id in 3..20) put(gms, id, "shared_prefs/checkin.xml", "<map/>")
        val capped = report(); bounded(capped); check(capped.contains("profiles=8") && capped.contains("capped=1"))
        val presence = "Presence candidates\n" + "p".repeat(60000)
        val other = "g".repeat(16000) + "d".repeat(15000) + "o".repeat(2000)
        val full = fitReport("Muse Space diagnostics\n" + "界".repeat(40000) + "\n" + presence + "\nMuse source\n" + "z".repeat(50000),
            utf8Size(other) + CheckinProbe.MAX_REPORT_BYTES + 4) + "\n\n" + other + "\n\n" + capped
        check(utf8Size(full) <= MAX_REPORT_BYTES && full.contains(presence) && full.endsWith(capped))
        println("PASS 1.8.4 production checkin: positive controls, categories, timestamps, MCS, empty/corrupt inputs, XML privacy, symlinks, deadlines, read-only and export budgets")
    }
}
'''.replace('    FITTER', fitter),
    }
    for name, source in sources.items():
        (work / name).write_text(source)
    subprocess.run(['java', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib', '-no-reflect', '-classpath', os.pathsep.join([stdlib, annotations]),
                    '-d', str(work / 'classes'), str(main / 'CheckinProbe.kt'), str(environment),
                    *map(str, work.glob('*.kt'))], check=True, timeout=60)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'classes'), stdlib]),
                    'top.niunaijun.blackboxa.view.main.CheckinTests', str(work)], check=True, timeout=30)

    # Replay the exact SQL captured from production Kotlin against a live WAL database.
    sql = (work / 'query.sql').read_text()
    database = work / 'gservices.db'
    writer = sqlite3.connect(database)
    writer.execute('PRAGMA journal_mode=WAL')
    writer.execute('CREATE TABLE main (name TEXT, value)')
    writer.executemany('INSERT INTO main VALUES (?, ?)', [
        ('checkin_enabled', 'true'), ('android_id', 12345), ('last_checkin', 'x' * 100000),
        ('security_token', 'NEVER_READ_TOKEN'), ('private_payload', 'NEVER_READ_MESSAGE'),
        ('LastCheckinMs', '1800000000000')])
    writer.commit()
    before = {p: p.read_bytes() for p in (database, database.with_name(database.name + '-wal'))}
    reader = sqlite3.connect(f'file:{database}?mode=ro', uri=True)
    reader.execute('PRAGMA query_only=ON')
    params = ['checkin_enabled', 'android_id', 'last_checkin', 'lastcheckinms']
    params += ['unused'] * (sql.count('?') - len(params))
    rows = reader.execute(sql, params).fetchall()
    assert rows == [('checkin_enabled', 'true'), ('android_id', '12345'), ('last_checkin', None), ('LastCheckinMs', '1800000000000')]
    assert all(p.read_bytes() == data for p, data in before.items())
    reader.close(); writer.close()
    print('PASS exact production checkin SQL: key allowlist, case aliases, bounded values, live WAL and unchanged DB/WAL bytes')
