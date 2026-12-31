"""Exercise the production host poller with Android doubles and replay its exact SQL."""
import os
from pathlib import Path
import sqlite3
import subprocess


def run(work, main, compiler, stdlib, annotations, environment, fitter):
    work = work / 'poll'
    work.mkdir()
    sources = {
        'Context.kt': r'''
package android.content
open class Context {
    val applicationContext get() = this
    val prefs = SharedPreferences()
    val manager = android.app.NotificationManager()
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        check(name == "offline_poll_v1" && mode == MODE_PRIVATE); return prefs
    }
    fun getSystemService(name: String): Any? { check(name == NOTIFICATION_SERVICE); return manager }
    companion object { const val MODE_PRIVATE = 0; const val NOTIFICATION_SERVICE = "notification" }
}
class Intent(context: Context, cls: Class<*>)
class SharedPreferences {
    val values = mutableMapOf<String, Long>()
    val strings = mutableMapOf<String, String>()
    var commits = 0
    var succeeds = true
    fun contains(key: String) = values.containsKey(key)
    fun getLong(key: String, fallback: Long) = values[key] ?: fallback
    fun getString(key: String, fallback: String?) = strings[key] ?: fallback
    fun edit() = Editor()
    inner class Editor {
        val pending = mutableMapOf<String, Long>()
        fun putLong(key: String, value: Long): Editor { pending[key] = value; return this }
        fun commit(): Boolean { commits++; values.putAll(pending); return succeeds }
    }
}
''',
        'OS.kt': r'''
package android.os
object Build { object VERSION { var SDK_INT = 35 } }
object SystemClock { var now = 1000L; fun elapsedRealtime() = now }
class Looper { companion object { fun getMainLooper() = Looper() } }
class Handler(looper: Looper) {
    fun post(task: Runnable): Boolean { task.run(); return true }
    fun removeCallbacks(task: Runnable) {}
}
''',
        'Notifications.kt': r'''
package android.app
import android.content.*
class Notification(val title: String?, val text: String?, val channel: String?) {
    class Builder(val context: Context, val channel: String? = null) {
        var title: String? = null; var text: String? = null
        fun setSmallIcon(id: Int) = this
        fun setContentTitle(value: String): Builder { title = value; return this }
        fun setContentText(value: String): Builder { text = value; return this }
        fun setCategory(value: String) = this
        fun setPriority(value: Int) = this
        fun setAutoCancel(value: Boolean) = this
        fun setContentIntent(value: PendingIntent) = this
        fun build() = Notification(title, text, channel)
    }
    companion object { const val CATEGORY_MESSAGE = "msg"; const val PRIORITY_HIGH = 1 }
}
class NotificationChannel(val id: String, var importance: Int = 4)
class NotificationManager {
    var enabled = true
    val channel = NotificationChannel("host")
    val posts = mutableListOf<Pair<String, Notification>>()
    fun areNotificationsEnabled() = enabled
    fun getNotificationChannel(id: String) = channel
    fun notify(tag: String, id: Int, notification: Notification) { check(id == 1); posts.add(tag to notification) }
    companion object { const val IMPORTANCE_NONE = 0 }
}
class PendingIntent {
    companion object {
        const val FLAG_UPDATE_CURRENT = 1; const val FLAG_IMMUTABLE = 2
        fun getActivity(host: Context, code: Int, intent: Intent, flags: Int): PendingIntent {
            check(flags == 3); return PendingIntent()
        }
    }
}
''',
        'R.kt': 'package android\nobject R { object drawable { const val ic_dialog_info = 1 } }',
        'Cursor.kt': r'''
package android.database
class Cursor(val row: List<Long?>) : java.io.Closeable {
    fun moveToFirst() = true
    fun getLong(i: Int): Long = row[i]!!
    fun isNull(i: Int) = row[i] == null
    override fun close() { closed++ }
    companion object { var closed = 0 }
}
fun interface DatabaseErrorHandler { fun onCorruption(db: android.database.sqlite.SQLiteDatabase) }
''',
        'SQLite.kt': r'''
package android.database.sqlite
import android.database.*
class SQLiteDatabaseCorruptException : RuntimeException()
class SQLiteDatabase : java.io.Closeable {
    companion object {
        const val OPEN_READONLY = 1; const val NO_LOCALIZED_COLLATORS = 16
        var snapshot: List<Long?> = listOf(10L, 100L, 0L, 0L, 0L, 0L, 0L)
        var error: Exception? = null
        var readonly = true
        var opens = 0; var closes = 0; var queries = 0
        var bound = listOf<String>()
        var sql = ""
        var corruptions = 0
        fun openDatabase(path: String, factory: Any?, flags: Int, handler: DatabaseErrorHandler): SQLiteDatabase {
            check(flags == OPEN_READONLY or NO_LOCALIZED_COLLATORS && factory == null)
            check(path.endsWith("/databases/hatch_offline_conversation.db"))
            opens++
            val db = SQLiteDatabase()
            if (error is SQLiteDatabaseCorruptException) { corruptions++; handler.onCorruption(db) }
            error?.let { throw it }
            return db
        }
    }
    val isReadOnly get() = readonly
    var queryOnly = false
    fun rawQuery(query: String, args: Array<String>?): Cursor {
        queries++
        return when (query) {
            "PRAGMA busy_timeout=0" -> Cursor(listOf(0L))
            "PRAGMA query_only=ON" -> { queryOnly = true; Cursor(listOf(1L)) }
            "PRAGMA query_only" -> Cursor(listOf(if (queryOnly) 1L else 0L))
            else -> {
                check(queryOnly && args != null && args.size == 2)
                bound = args.toList(); sql = query
                Cursor(snapshot)
            }
        }
    }
    override fun close() { closes++ }
}
''',
        'Core.kt': r'''
package top.niunaijun.blackbox
object BlackBoxCore {
    var isMainProcess = false
    data class User(val id: Int, val name: String? = null)
    var profiles = listOf<User>()
    @Volatile var discovered = 0
    val users get(): List<User> { discovered++; return profiles }
    fun get() = this
}
''',
        'Channel.kt': r'''
package top.niunaijun.blackbox.core.system.notification
object NotificationChannelManager {
    val APP_CHANNEL = android.app.NotificationChannel("host")
    fun get() = this
}
''',
        'Manager.kt': r'''
package top.niunaijun.blackboxa.app
object AppManager { val mRemarkSharedPreferences = android.content.SharedPreferences() }
''',
        'Views.kt': r'''
package top.niunaijun.blackboxa.view.main
object SpaceSessions { var visible = -1; fun isProfileForeground(user: Int) = visible == user }
class MainActivity
''',
        'Tests.kt': r'''
package top.niunaijun.blackboxa.view.main
import android.content.*
import android.database.sqlite.SQLiteDatabase as DB
import java.io.File
import java.nio.file.Files
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.view.main.OfflineMessagePoller as Poll
private object NotificationChecks { const val PRESENCE_CANDIDATE_MAX_BYTES = 60000 }
object OfflinePollTests {
    private const val MAX_REPORT_BYTES = 80 * 1024
    FITTER
    @JvmStatic fun main(args: Array<String>) {
        val prefs = SharedPreferences()
        val counts = Poll.Counters()
        val p1 = Poll.Profile(412, "PRIVATE_PROFILE")
        val p2 = Poll.Profile(987, "OTHER_PRIVATE")
        var tick = 1000L; var wall = 1_800_000_000_000L
        var row = 10L; var timestamp = 100L
        var roles = longArrayOf(0, 0, 0, 1, 0)
        var foreground = false; var foregroundThrows = false
        var blocked = false; var postThrows = false; var readThrows = false
        val posts = mutableListOf<Int>()
        fun monitor() = Poll.Monitor(prefs, counts, { p, baseline ->
            if (readThrows) error("PRIVATE_DB_ERROR")
            if (baseline != null) check(prefs.getLong("profile.${p.id}.rowid", -1) == baseline.rowid)
            Poll.Sample(Poll.Baseline(row, timestamp), roles)
        }, {
            if (foregroundThrows) error("PRIVATE_TRACKER")
            foreground
        }, { p ->
            // Baseline is durable before any outward action.
            check(prefs.getLong("profile.${p.id}.rowid", -1) == row)
            if (postThrows) error("PRIVATE_NOTIFICATION")
            if (!blocked) posts.add(p.id)
            !blocked
        }, { wall }, { tick })
        var monitor = monitor()
        fun advance(ms: Long = 15000) { tick += ms; wall += ms; row++; timestamp++ }
        monitor.poll(p1)
        check(posts.isEmpty() && prefs.values["profile.412.rowid"] == 10L)
        roles = longArrayOf(1, 1, 1, 0, 0); advance(); monitor.poll(p1)
        check(posts.isEmpty())
        roles = longArrayOf(0, 0, 0, 1, 1); advance(); monitor.poll(p1)
        check(posts == listOf(412))
        advance(59999); monitor.poll(p1); check(posts.size == 1)
        advance(1); monitor.poll(p1); check(posts.size == 2)
        monitor.poll(p2); check(posts.size == 2) // Every profile seeds independently.
        advance(1); monitor.poll(p2); check(posts.last() == 987 && posts.size == 3)
        monitor = monitor() // Restart: preferences retain both watermarks and cooldown.
        advance(1); monitor.poll(p1); check(posts.size == 3)
        foreground = true; advance(60000); monitor.poll(p1)
        check(posts.size == 3 && prefs.values["profile.412.rowid"] == row)
        foreground = false; roles = longArrayOf(0, 0, 0, 0, 0); monitor.poll(p1)
        check(posts.size == 3) // Suppressed rows do not become queued alerts.
        roles[4] = 1; foregroundThrows = true; advance(); monitor.poll(p1)
        check(posts.size == 4) // Unknown foreground tracking permits alerts.
        foregroundThrows = false
        // Monotonic debounce survives an in-process wall clock jump.
        wall -= 1_000_000; advance(1); monitor.poll(p1); check(posts.size == 4)
        val saved = prefs.values.toMap()
        readThrows = true; advance(); monitor.poll(p1)
        check(prefs.values == saved)
        readThrows = false; blocked = true; advance(60000); monitor.poll(p1)
        check(posts.size == 4 && prefs.values["profile.412.rowid"] == row)
        blocked = false; postThrows = true; advance(); monitor.poll(p1)
        check(posts.size == 4 && prefs.values["profile.412.rowid"] == row)
        postThrows = false; prefs.succeeds = false; advance(); monitor.poll(p1)
        check(posts.size == 4)
        prefs.succeeds = true; advance(); monitor.poll(p2); check(posts.size == 5)
        row = 1; timestamp = 1; monitor.poll(p1)
        check(posts.size == 5 && prefs.values["profile.412.rowid"] == 1L) // DB reset is baseline-only.
        row = Long.MIN_VALUE; timestamp = Long.MIN_VALUE; monitor.poll(p1) // Empty DB baseline.
        advance(60000); row = 1; timestamp = 100; monitor.poll(p1); check(posts.size == 6)
        val report = counts.report()
        for (part in listOf("offline_poll_v1", "ok=", "fail=2", "notify=6", "reset=2",
                "baseline=2", "foreground=1", "debounce=3", "blocked=1", "notify_fail=1",
                "user=1", "human=1", "system=1", "unknown=")) check(report.contains(part)) { report }
        check(!report.contains("PRIVATE") && !report.contains("412") && !report.contains("987"))
        check(Poll.title("  My remark ", "Name") == "My remark")
        check(Poll.title(" ", " Name ") == "Name" && Poll.title(null, null) == "MuseSpace")
        for (key in listOf("ok", "fail", "new", "notify", "baseline", "reset", "foreground", "debounce",
                "blocked", "notify_fail", "user", "human", "system", "assistant", "unknown")) {
            counts.add(key, Long.MAX_VALUE); counts.add(key)
        }
        val poll = counts.report()
        check(poll.length <= 640 && !poll.contains("=-"))
        val heading = "Presence candidates (1.7.7 budgeted; fixture)\n"
        val presence = heading + "p".repeat(61024 - heading.length)
        val body = "Muse Space diagnostics\n" + "界".repeat(40000) + "\n" + presence + "\nMuse source\n" + "界".repeat(40000)
        val inventory = "g".repeat(16000); val offline = "d".repeat(3000)
        val combined = fitReport(body, utf8Size(inventory) + 2 + utf8Size(offline) + 2 + utf8Size(poll) + 2) +
            "\n\n" + inventory + "\n\n" + offline + "\n\n" + poll
        check(utf8Size(combined) <= MAX_REPORT_BYTES && combined.contains(presence) &&
            combined.contains(inventory) && combined.contains(offline) && combined.endsWith(poll))

        val root = File(args[0], "root").apply { mkdirs() }
        BEnvironment.root = root
        val guest = BEnvironment.getDataDir("com.facebook.aura", 412)
        val db = File(guest, "databases/hatch_offline_conversation.db").apply { parentFile.mkdirs(); writeText("PRIVATE") }
        check(Poll.databaseFile(root, guest) == db)
        Poll.read(db, null)
        check(DB.bound == listOf(Long.MAX_VALUE.toString(), Long.MAX_VALUE.toString()))
        Poll.read(db, Poll.Baseline(10, 100))
        check(DB.bound == listOf("10", "100") && DB.opens == DB.closes && DB.queries == android.database.Cursor.closed)
        File(args[0], "sql.txt").writeText(DB.sql)
        DB.snapshot = List(7) { null }
        val empty = Poll.read(db, null)
        check(empty.baseline == Poll.Baseline(Long.MIN_VALUE, Long.MIN_VALUE) && empty.roles.all { it == 0L })
        DB.readonly = false
        check(runCatching { Poll.read(db, null) }.isFailure)
        DB.readonly = true; DB.error = android.database.sqlite.SQLiteDatabaseCorruptException()
        check(runCatching { Poll.read(db, null) }.isFailure && DB.corruptions == 1 && db.readText() == "PRIVATE")
        DB.error = null
        val outside = File(args[0], "outside").apply { writeText("PRIVATE") }
        val alias = File(args[0], "root-alias")
        Files.createSymbolicLink(alias.toPath(), root.toPath())
        for (sdk in listOf(35, 21)) {
            android.os.Build.VERSION.SDK_INT = sdk
            check(Poll.databaseFile(root, guest) == db)
            check(Poll.databaseFile(alias, File(alias, "data/user/412/com.facebook.aura")) == db)
            check(runCatching { Poll.databaseFile(root, outside) }.isFailure)
            val sidecar = File(db.path + "-wal")
            Files.createSymbolicLink(sidecar.toPath(), outside.toPath())
            check(runCatching { Poll.databaseFile(root, guest) }.isFailure)
            sidecar.delete(); db.delete()
            check(runCatching { Poll.databaseFile(root, guest) }.isFailure && !db.exists())
            Files.createSymbolicLink(db.toPath(), outside.toPath())
            check(runCatching { Poll.databaseFile(root, guest) }.isFailure)
            db.delete(); db.writeText("PRIVATE")
        }
        android.os.Build.VERSION.SDK_INT = 35
        val host = Context()
        Poll.start(host); check(BlackBoxCore.discovered == 0) // Guest/server process guard.
        // Exercise the real notification adapter without starting another scheduler.
        val method = Poll.javaClass.getDeclaredMethod("post", Context::class.java, Poll.Profile::class.java)
        method.isAccessible = true
        AppManager.mRemarkSharedPreferences.strings["Remark412"] = "Remark"
        check(method.invoke(Poll, host, p1) == true)
        check(host.manager.posts.single().let { it.first == "musespace-offline:412" &&
            it.second.title == "Remark" && it.second.text == "New message" && it.second.channel == "host" })
        host.manager.enabled = false; check(method.invoke(Poll, host, p1) == false)
        host.manager.enabled = true; host.manager.channel.importance = 0
        check(method.invoke(Poll, host, p1) == false)
        BlackBoxCore.isMainProcess = true
        Poll.start(host); Poll.start(host)
        val until = System.nanoTime() + 2_000_000_000L
        while (BlackBoxCore.discovered == 0 && System.nanoTime() < until) Thread.sleep(1)
        check(BlackBoxCore.discovered == 1)
        check(Thread.getAllStackTraces().keys.count { it.name == "musespace-offline-poll" } == 1)
        println("PASS 1.7.7 production host poller: baseline/restart, roles, debounce, foreground, failures, paths, notifications and export retention")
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
                    '-no-stdlib', '-no-reflect', '-classpath', os.pathsep.join([stdlib, annotations]),
                    '-d', str(work / 'classes'), str(main / 'OfflineMessagePoller.kt'),
                    str(environment), *files], check=True, timeout=60)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'classes'), stdlib]),
                    'top.niunaijun.blackboxa.view.main.OfflinePollTests', str(work)], check=True, timeout=15)
    replay_sql(work)


def replay_sql(work):
    path = work / 'messages.db'
    writer = sqlite3.connect(path)
    writer.execute('PRAGMA journal_mode=WAL')
    writer.execute('PRAGMA wal_autocheckpoint=0')
    writer.execute('CREATE TABLE offline_messages(timestamp INTEGER, role, content, json, title, snippet)')
    writer.execute("INSERT INTO offline_messages VALUES (100, 'assistant', 'PRIVATE', 'PRIVATE', 'PRIVATE', 'PRIVATE')")
    writer.commit()
    query = (work / 'sql.txt').read_text()
    reader = sqlite3.connect(path.as_uri() + '?mode=ro&immutable=0', uri=True, timeout=0)
    reader.execute('PRAGMA query_only=ON')
    reads = set()
    def authorizer(action, table, column, *rest):
        if action == sqlite3.SQLITE_READ and table == 'offline_messages':
            assert column in ('ROWID', 'timestamp', 'role'), column
            reads.add(column)
        return sqlite3.SQLITE_OK
    reader.set_authorizer(authorizer)
    def poll(row, stamp):
        return reader.execute(query, (str(row), str(stamp))).fetchone()
    assert poll(2**63 - 1, 2**63 - 1) == (1, 100, 0, 0, 0, 0, 0)
    roles = ['USER', 'Human', 'sYsTeM', 'assistant', 'ASSISTANT', 'tool', '', None, 123, b'user']
    for role in roles:
        writer.execute('INSERT INTO offline_messages VALUES (?, ?, ?, ?, ?, ?)',
                       (90, role, 'PRIVATE', 'PRIVATE', 'PRIVATE', 'PRIVATE'))
    writer.commit()
    snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
    assert poll(1, 100) == (11, 100, 1, 1, 1, 2, 5) # New rowids with backdated times, unknown roles.
    assert poll(11, 100) == (11, 100, 0, 0, 0, 0, 0)
    assert reads == {'ROWID', 'timestamp', 'role'}
    assert all(p.read_bytes() == data for p, data in snapshots.items())
    writer.execute("INSERT INTO offline_messages(rowid, timestamp, role) VALUES (0, 101, 'tool')")
    writer.commit()
    assert poll(11, 100) == (11, 101, 0, 0, 0, 0, 1) # Timestamp catches a reused/lower rowid.
    writer.execute("INSERT INTO offline_messages(timestamp, role) VALUES ('PRIVATE_TIMESTAMP', 'user')")
    writer.commit()
    assert poll(11, 101) == (12, 101, 1, 0, 0, 0, 0) # No raw malformed timestamp is returned.
    writer.execute('DELETE FROM offline_messages')
    writer.commit()
    assert poll(12, 101) == (None, None, None, None, None, None, None)
    reader.close(); writer.close()
    print('PASS exact poll SQL: metadata-only authorizer, live WAL, mixed/unknown roles, both watermarks and unchanged DB/WAL bytes')


if __name__ == '__main__':
    import guest_files  # Shared JDK/compiler harness runs both DB suites and this poller.
