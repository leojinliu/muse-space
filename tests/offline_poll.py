"""Exercise the production host poller with Android doubles and replay its exact SQL."""
import os
import json
from pathlib import Path
import sqlite3
import subprocess
from message_payload_fixtures import JSON_STUB, BASE64_STUB


def run(work, main, compiler, stdlib, annotations, environment, fitter):
    work = work / 'poll'
    work.mkdir()
    # Android provides org.json in production. Exercise parsing with a real JSON
    # implementation through the small platform API double below, using the cache.
    from guest_files import jar
    gson = jar('com.google.code.gson', 'gson', '2.8.1')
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
class Intent(context: Context, val cls: Class<*>) {
    var action: String? = null
    val extras = mutableMapOf<String, Any>()
    fun setAction(value: String): Intent { action = value; return this }
    fun putExtra(key: String, value: Any): Intent { extras[key] = value; return this }
    companion object { const val ACTION_MAIN = "android.intent.action.MAIN" }
}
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
class Notification(val title: String?, val text: String?, val channel: String?,
        val autoCancel: Boolean, val contentIntent: PendingIntent?) {
    class Builder(val context: Context, val channel: String? = null) {
        var title: String? = null; var text: String? = null
        var autoCancel = false; var contentIntent: PendingIntent? = null
        fun setSmallIcon(id: Int) = this
        fun setContentTitle(value: String): Builder { title = value; return this }
        fun setContentText(value: String): Builder { text = value; return this }
        fun setCategory(value: String) = this
        fun setPriority(value: Int) = this
        fun setAutoCancel(value: Boolean): Builder { autoCancel = value; return this }
        fun setContentIntent(value: PendingIntent): Builder { contentIntent = value; return this }
        fun build() = Notification(title, text, channel, autoCancel, contentIntent)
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
class PendingIntent(var intent: Intent) {
    companion object {
        val tokens = mutableMapOf<Triple<Int, Class<*>, String?>, PendingIntent>()
        const val FLAG_UPDATE_CURRENT = 1; const val FLAG_IMMUTABLE = 2
        fun getActivity(host: Context, code: Int, intent: Intent, flags: Int): PendingIntent {
            check(flags == 3)
            // Android ignores extras when matching PendingIntents.
            return tokens.getOrPut(Triple(code, intent.cls, intent.action)) { PendingIntent(intent) }
                .also { it.intent = intent }
        }
    }
}
''',
        'R.kt': 'package android\nobject R { object drawable { const val ic_dialog_info = 1 } }',
        'Cursor.kt': r'''
package android.database
class Cursor(val row: List<Any?>, val present: Boolean = true) : java.io.Closeable {
    fun moveToFirst() = present
    fun getLong(i: Int): Long = row[i] as Long
    fun getBlob(i: Int): ByteArray { blobReads++; return row[i] as ByteArray }
    fun isNull(i: Int) = row[i] == null
    override fun close() { closed++ }
    companion object { var closed = 0; var blobReads = 0 }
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
        var snapshot: List<Long?> = listOf(10L, 100L, 0L, 0L, 0L, 0L, 0L, null)
        var session: Any? = null; var sessionError = false; var sessionSql = ""; var sessionBound = listOf<String>()
        var payload: Any? = null; var present = true; var previewError = false
        var snippet: ByteArray? = null; var title: ByteArray? = null
        var threadMissing = false; var snippetMissing = false; var titleMissing = false
        var threadReads = 0; var threadBound = listOf<String>()
        var snippetSql = ""; var titleSql = ""
        var previewReads = 0; var previewBound = listOf<String>(); var previewSql = ""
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
        if (query.contains("FROM offline_threads")) {
            check(queryOnly && args != null && args.size == 1)
            threadReads++; threadBound = args.toList()
            val isSnippet = query.contains("typeof(snippet)")
            if (isSnippet) snippetSql = query else titleSql = query
            if (threadMissing || (if (isSnippet) snippetMissing else titleMissing)) error("PRIVATE_THREAD_ERROR")
            queries++
            return Cursor(listOf(if (isSnippet) snippet else title), present)
        }
        if (query.contains("SELECT CASE WHEN typeof(session_id)")) {
            check(queryOnly && args != null && args.size == 1)
            sessionSql = query; sessionBound = args.toList()
            if (sessionError) error("PRIVATE_SESSION_ERROR")
            queries++
            return Cursor(listOf(session), present)
        }
        if (query.contains("SELECT CASE WHEN typeof(json)")) {
            check(queryOnly && args != null && args.size == 1)
            previewReads++; previewBound = args.toList(); previewSql = query
            if (previewError) error("PRIVATE_PREVIEW_ERROR")
            queries++
            return Cursor(listOf(payload), present)
        }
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
object NotificationChecks {
    var extra: String? = null
    fun sessionLinkExtra(host: android.content.Context) = extra
}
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
class ShortcutActivity
''',
        'Json.kt': JSON_STUB,
        'Base64.kt': BASE64_STUB,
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
    private const val MAX_REPORT_BYTES = 112 * 1024
    FITTER
    @JvmStatic fun main(args: Array<String>) {
        val prefs = SharedPreferences()
        val counts = Poll.Counters()
        val p1 = Poll.Profile(412, "PRIVATE_PROFILE")
        val p2 = Poll.Profile(987, "OTHER_PRIVATE")
        var tick = 1000L; var wall = 1_800_000_000_000L
        var row = 10L; var timestamp = 100L
        var roles = longArrayOf(0, 0, 0, 1, 0)
        var preview: String? = "PRIVATE_PREVIEW"
        var foreground = false; var foregroundThrows = false
        var blocked = false; var postThrows = false; var readThrows = false
        val posts = mutableListOf<Int>()
        fun monitor() = Poll.Monitor(prefs, counts, { p, baseline ->
            if (readThrows) error("PRIVATE_DB_ERROR")
            if (baseline != null) check(prefs.getLong("profile.${p.id}.rowid", -1) == baseline.rowid)
            Poll.Sample(Poll.Baseline(row, timestamp), roles, preview, "PRIVATE_SESSION")
        }, {
            if (foregroundThrows) error("PRIVATE_TRACKER")
            foreground
        }, { p, sample ->
            check(sample.preview == preview && sample.sessionId == "PRIVATE_SESSION")
            // Baseline is durable before any outward action.
            check(prefs.getLong("profile.${p.id}.rowid", -1) == row)
            if (postThrows) error("PRIVATE_NOTIFICATION")
            if (!blocked) posts.add(p.id)
            !blocked
        })
        var monitor = monitor()
        fun advance(ms: Long = 10000) { tick += ms; wall += ms; row++; timestamp++ }
        monitor.poll(p1)
        check(posts.isEmpty() && prefs.values["profile.412.rowid"] == 10L)
        roles = longArrayOf(1, 1, 1, 0, 0); advance(); monitor.poll(p1)
        check(posts.isEmpty())
        roles = longArrayOf(0, 0, 0, 1, 1); advance(); monitor.poll(p1)
        check(posts == listOf(412))
        advance(1); monitor.poll(p1); check(posts.size == 2) // No debounce, even within 60s.
        advance(1); monitor.poll(p1); check(posts.size == 3)
        monitor.poll(p2); check(posts.size == 3) // Every profile seeds independently.
        advance(1); monitor.poll(p2); check(posts.last() == 987 && posts.size == 4)
        prefs.values["profile.412.notify_ms"] = wall // Old release cooldown is ignored.
        monitor = monitor()
        advance(1); monitor.poll(p1); check(posts.size == 5)
        foreground = true; advance(); monitor.poll(p1)
        check(posts.size == 5 && prefs.values["profile.412.rowid"] == row)
        foreground = false; roles = longArrayOf(0, 0, 0, 0, 0); monitor.poll(p1)
        check(posts.size == 5) // Suppressed rows do not become queued alerts.
        roles[4] = 1; foregroundThrows = true; advance(); monitor.poll(p1)
        check(posts.size == 6) // Unknown foreground tracking permits alerts.
        foregroundThrows = false
        wall -= 1_000_000; advance(1); monitor.poll(p1); check(posts.size == 7)
        val saved = prefs.values.toMap()
        readThrows = true; advance(); monitor.poll(p1)
        check(prefs.values == saved)
        readThrows = false; blocked = true; advance(); monitor.poll(p1)
        check(posts.size == 7 && prefs.values["profile.412.rowid"] == row)
        blocked = false; postThrows = true; advance(); monitor.poll(p1)
        check(posts.size == 7 && prefs.values["profile.412.rowid"] == row)
        postThrows = false; prefs.succeeds = false; advance(); monitor.poll(p1)
        check(posts.size == 7)
        prefs.succeeds = true; preview = null; advance(); monitor.poll(p2); check(posts.size == 8)
        row = 1; timestamp = 1; monitor.poll(p1)
        check(posts.size == 8 && prefs.values["profile.412.rowid"] == 1L)
        row = Long.MIN_VALUE; timestamp = Long.MIN_VALUE; monitor.poll(p1)
        advance(); row = 1; timestamp = 100; monitor.poll(p1); check(posts.size == 9)
        val report = counts.report()
        for (part in listOf("offline_poll_v1", "ok=", "fail=2", "notify=9", "reset=2",
                "baseline=2", "foreground=1", "foreground_unknown=1", "blocked=1", "notify_fail=1",
                "preview_ok=9", "preview_fallback=2", "tap_target=probed_extra_or_profile",
                "interval_s=10 debounce_s=0", "preview_source=snippet count=0", "preview_source=title count=0",
                "preview_source=message count=9", "preview_source=fallback count=2",
                "user=1", "human=1", "system=1", "unknown=")) check(report.contains(part)) { report }
        check(!report.contains("PRIVATE") && !report.contains("412") && !report.contains("987"))
        check(Poll.title("  My remark ", "Name") == "My remark")
        check(Poll.title(" ", " Name ") == "Name" && Poll.title(null, null) == "MuseSpace")
        for (key in listOf("ok", "fail", "new", "notify", "baseline", "reset", "foreground", "foreground_unknown", "tap_session", "tap_profile",
                "blocked", "notify_fail", "preview_ok", "preview_fallback",
                "user", "human", "system", "assistant", "unknown")) {
            counts.add(key, Long.MAX_VALUE); counts.add(key)
        }
        val poll = counts.report()
        check(poll.length <= 1024 && !poll.contains("=-"))
        val heading = "Presence candidates (1.8.3 budgeted; fixture)\n"
        val presence = heading + "p".repeat(61024 - heading.length)
        val body = "Muse Space diagnostics\n" + "界".repeat(40000) + "\n" + presence + "\nMuse source\n" + "界".repeat(40000)
        val inventory = "g".repeat(16000); val offline = "d".repeat(15000)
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
        check(DB.previewReads == 0)
        DB.snapshot = listOf(11L, 101L, 0L, 0L, 0L, 1L, 0L, 11L)
        DB.payload = """{"body":"Private preview text"}""".toByteArray()
        DB.session = "PRIVATE_SESSION".toByteArray()
        val fresh = Poll.read(db, Poll.Baseline(10, 100))
        check(fresh.preview == "Private preview text" && DB.previewBound == listOf("11"))
        check(fresh.sessionId == "PRIVATE_SESSION" && DB.sessionBound == listOf("11"))
        File(args[0], "preview-sql.txt").writeText(DB.previewSql)
        File(args[0], "session-sql.txt").writeText(DB.sessionSql)
        File(args[0], "snippet-sql.txt").writeText(DB.snippetSql)
        File(args[0], "title-sql.txt").writeText(DB.titleSql)
        check(fresh.previewSource == Poll.PreviewSource.message)
        val sourceCounts = Poll.Counters()
        val sourcePrefs = SharedPreferences()
        var selected = fresh
        val sourceMonitor = Poll.Monitor(sourcePrefs, sourceCounts, { _, _ -> selected }, { false }, { _, _ -> true })
        sourceMonitor.poll(p1)
        fun source(expected: Poll.PreviewSource, expectedText: String?) {
            selected = Poll.read(db, Poll.Baseline(10, 100))
            check(selected.preview == expectedText && selected.previewSource == expected) { selected.previewSource }
            check(selected.sessionId == "PRIVATE_SESSION" && DB.threadBound == listOf("PRIVATE_SESSION"))
            tick += 60000; wall += 60000
            sourceMonitor.poll(p1)
        }
        DB.snippet = "Thread snippet reply".toByteArray(); DB.title = "Thread title".toByteArray()
        val messageReads = DB.previewReads
        source(Poll.PreviewSource.snippet, "Thread snippet reply")
        check(DB.previewReads == messageReads)
        DB.snippet = byteArrayOf(0, 1, 2)
        source(Poll.PreviewSource.title, "Thread title")
        DB.snippetMissing = true
        source(Poll.PreviewSource.title, "Thread title")
        DB.snippetMissing = false; DB.titleMissing = true
        source(Poll.PreviewSource.message, "Private preview text")
        DB.titleMissing = false; DB.threadMissing = true
        source(Poll.PreviewSource.message, "Private preview text")
        DB.threadMissing = false; DB.snippet = null; DB.title = null; DB.payload = null
        source(Poll.PreviewSource.fallback, null)
        val sourcesReport = sourceCounts.report()
        for (part in listOf("preview_source=snippet count=1", "preview_source=title count=2",
                "preview_source=message count=2", "preview_source=fallback count=1")) check(sourcesReport.contains(part))
        check(!sourcesReport.contains("Thread") && !sourcesReport.contains("PRIVATE"))
        DB.payload = """{"body":"Private preview text"}""".toByteArray()
        for (invalid in listOf(null, byteArrayOf(0xff.toByte()), "bad\nvalue".toByteArray(), ByteArray(513))) {
            DB.session = invalid
            val beforeThread = DB.threadReads
            check(Poll.read(db, Poll.Baseline(10, 100)).let { it.sessionId == null && it.preview == fresh.preview })
            check(DB.threadReads == beforeThread)
        }
        DB.sessionError = true
        check(Poll.read(db, Poll.Baseline(10, 100)).preview == fresh.preview)
        DB.sessionError = false
        for (bad in listOf(null, byteArrayOf(0xc3.toByte(), 0x28), "{broken".toByteArray(),
                ByteArray(MessagePreview.MAX_BYTES + 1))) {
            DB.payload = bad
            check(Poll.read(db, Poll.Baseline(10, 100)).let {
                it.preview == null && it.candidates == 1L && it.baseline.rowid == 11L })
        }
        DB.previewError = true
        check(Poll.read(db, Poll.Baseline(10, 100)).candidates == 1L)
        DB.previewError = false; DB.present = false
        check(Poll.read(db, Poll.Baseline(10, 100)).preview == null)
        DB.present = true
        val previewReads = DB.previewReads
        val threadReads = DB.threadReads
        Poll.read(db, null); Poll.read(db, Poll.Baseline(20, 100))
        check(DB.previewReads == previewReads && DB.threadReads == threadReads) // Baseline/reset never reads history.
        DB.snapshot = List(8) { null }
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
        val method = Poll.javaClass.getDeclaredMethod("post", Context::class.java, Poll.Profile::class.java, String::class.java, String::class.java)
        method.isAccessible = true
        AppManager.mRemarkSharedPreferences.strings["Remark412"] = "Remark"
        check(method.invoke(Poll, host, p1, "garbled_123", "SESSION_ONE") == true)
        check("session_id" !in host.manager.posts.last().second.contentIntent!!.intent.extras)
        check(host.manager.posts.last().second.text == "New message")
        host.manager.posts.clear()
        top.niunaijun.blackbox.core.system.notification.NotificationChecks.extra = "conversation_id"
        check(method.invoke(Poll, host, p1, null, "SESSION_ONE") == true)
        check(host.manager.posts.single().let { it.first == "musespace-offline:412" &&
            it.second.title == "Remark" && it.second.text == "New message" && it.second.channel == "host" })
        val firstTap = host.manager.posts.single().second.contentIntent!!
        check(host.manager.posts.single().second.autoCancel)
        check(method.invoke(Poll, host, p2, "A new reply", "SESSION_TWO") == true)
        val second = host.manager.posts.last().second
        check(second.text == "A new reply" && second.autoCancel)
        val secondTap = second.contentIntent!!
        check(firstTap !== secondTap)
        for ((tap, profile) in listOf(firstTap to p1, secondTap to p2)) {
            check(tap.intent.cls == ShortcutActivity::class.java && tap.intent.action == Intent.ACTION_MAIN)
            check(tap.intent.extras == mapOf("pkg" to "com.facebook.aura", "userId" to profile.id,
                "session_extra_key" to "conversation_id",
                "session_id" to if (profile.id == p1.id) "SESSION_ONE" else "SESSION_TWO"))
        }
        check(method.invoke(Poll, host, p1, "Replacement", "SESSION_REPLACED") == true)
        check(host.manager.posts.last().second.contentIntent === firstTap && secondTap.intent.extras["userId"] == p2.id)
        check(firstTap.intent.extras["session_id"] == "SESSION_REPLACED")
        check(secondTap.intent.extras["session_id"] == "SESSION_TWO")
        check(method.invoke(Poll, host, p1, "No session", null) == true)
        check("session_id" !in firstTap.intent.extras)
        check(!Poll.report().contains("SESSION") && Poll.report().contains("tap_target=probed_extra_or_profile"))
        host.manager.enabled = false; check(method.invoke(Poll, host, p1, null, "SESSION_ONE") == false)
        host.manager.enabled = true; host.manager.channel.importance = 0
        check(method.invoke(Poll, host, p1, null, "SESSION_ONE") == false)
        testPreviews()
        BlackBoxCore.isMainProcess = true
        Poll.start(host); Poll.start(host)
        val until = System.nanoTime() + 2_000_000_000L
        while (BlackBoxCore.discovered == 0 && System.nanoTime() < until) Thread.sleep(1)
        check(BlackBoxCore.discovered == 1)
        check(Thread.getAllStackTraces().keys.count { it.name == "musespace-offline-poll" } == 1)
        println("PASS 1.8.3 production host poller: baseline/restart, roles, no debounce, exact foreground, failures, paths, previews, profile taps and export retention")
    }

    private fun testPreviews() {
        fun preview(json: String) = MessagePreview.extract(json.toByteArray())
        fun gzip(bytes: ByteArray): ByteArray = java.io.ByteArrayOutputStream().also { output ->
            java.util.zip.GZIPOutputStream(output).use { it.write(bytes) }
        }.toByteArray()
        fun zlib(bytes: ByteArray): ByteArray = java.io.ByteArrayOutputStream().also { output ->
            java.util.zip.DeflaterOutputStream(output).use { it.write(bytes) }
        }.toByteArray()
        fun base64(bytes: ByteArray) = java.util.Base64.getEncoder().encode(bytes)
        val json = """{"message":{"text":"Encoded 你好 👋 reply"}}"""
        for (encoding in listOf(Charsets.UTF_8, Charsets.UTF_16, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val bytes = json.toByteArray(encoding)
            for (encoded in listOf(bytes, gzip(bytes), zlib(bytes), base64(bytes),
                    base64(gzip(bytes)), zlib(base64(bytes)), base64(zlib(base64(bytes)))))
                check(MessagePreview.extract(encoded) == "Encoded 你好 👋 reply")
        }
        check(MessagePreview.extract(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            json.toByteArray()) == "Encoded 你好 👋 reply")
        check(MessagePreview.extract(java.util.Base64.getUrlEncoder().withoutPadding()
            .encode(json.toByteArray())) == "Encoded 你好 👋 reply")
        check(preview("not json") == null)
        check(preview("Hello world") == null) // Arbitrary printable bytes are no longer preview candidates.
        for (encoding in listOf(Charsets.UTF_16, Charsets.UTF_16LE, Charsets.UTF_16BE))
            check(MessagePreview.extract("Raw Unicode 你好 reply".toByteArray(encoding)) == null)
        fun varint(value: Int): ByteArray {
            var n = value
            val out = java.io.ByteArrayOutputStream()
            while (n >= 128) { out.write((n and 127) or 128); n = n ushr 7 }
            out.write(n); return out.toByteArray()
        }
        fun field(number: Int, bytes: ByteArray) = varint((number shl 3) or 2) + varint(bytes.size) + bytes
        fun text(number: Int, value: String) = field(number, value.toByteArray())
        val longer = "Longer printable 你好 reply"
        val wire = text(1, "@z") + text(2, "550e8400-e29b-41d4-a716-446655440000") +
            field(3, text(4, "https://example.test/" + "private".repeat(30)) + text(5, longer)) +
            text(6, "short text") + byteArrayOf(8, 127, 17) + ByteArray(8) + byteArrayOf(29) + ByteArray(4)
        for (bytes in listOf(wire, gzip(wire), zlib(wire), base64(wire)))
            check(MessagePreview.extract(bytes) == longer)
        // Thread fields recover plain UTF-8, JSON strings/objects, wire fields and printable runs.
        fun thread(value: String) = MessagePreview.extractThread(value.toByteArray())
        check(thread("Hello") == null && thread("Planning") == null)
        check(thread("Raw Unicode 你好 reply") == "Raw Unicode 你好 reply")
        check(thread("test-title") == null)
        check(thread("a".repeat(200)) == null)
        check(thread("""{"message":{"text":"Thread reply"}}""") == "Thread reply")
        check(thread("\"Thread title\"") == "Thread title")
        check(thread("""{"id":"PRIVATE_METADATA"}""") == null)
        check(thread("{broken human text") == null)
        check(thread("""{"title":"Conversation title"}""") == "Conversation title")
        check(thread("""{"snippet":"Thread snippet"}""") == "Thread snippet")
        check(thread("42") == null && thread("null") == null)
        check(MessagePreview.extractThread(wire) == longer)
        val exactly32 = "A human preview with 32 letters!"
        check(exactly32.length == 32)
        check(MessagePreview.extractThread(text(1, exactly32)) == exactly32)
        check(MessagePreview.extractThread(byteArrayOf(0xff.toByte(), 0) + "A printable thread reply".toByteArray() +
            byteArrayOf(0, 0xff.toByte())) == null)
        check(MessagePreview.extractThread(byteArrayOf(0, 1) + "只有中文".toByteArray()) == null)
        check(MessagePreview.extractThread(byteArrayOf(0, 1) + "token-123_456".toByteArray()) == null)
        check(thread("界".repeat(119) + "😀more") == "界".repeat(119))
        check(thread("界".repeat(200)) == "界".repeat(120))
        check(MessagePreview.extractThread(ByteArray(MessagePreview.MAX_BYTES + 1) { 65 }) == null)
        check(MessagePreview.extractThread(byteArrayOf(0x1f, 0x8b.toByte(), 0)) == null)
        check(MessagePreview.extractThread(gzip("Thread compressed reply".toByteArray())) == "Thread compressed reply")
        check(MessagePreview.extract(text(1, "只有中文")) == null)
        check(MessagePreview.extract(text(1, "好的")) == null)
        check(MessagePreview.extract(text(1, "word ".repeat(100)))?.length == 120)
        check(MessagePreview.extract(text(1, "界".repeat(119) + "😀more")) == "界".repeat(119))
        check(MessagePreview.extract(field(1, byteArrayOf(0xff.toByte())) + text(2, longer)) == longer)
        for (metadata in listOf("@z", "opaque_identifier", "12345678901234", "mailto:abc@example.test",
                "https://example.test/a", "www.example.test/private", "<https://example.test/a>",
                "https://example.test/a https://example.test/b", "token-123_456", "ab-cd-ef", "\u0000Human text\u0000"))
            check(MessagePreview.extract(text(1, metadata)) == null) { metadata }
        for (bad in listOf(wire + byteArrayOf(0), wire.copyOf(wire.size - 1), byteArrayOf(0x12, 100, 65),
                byteArrayOf(10, 1, 0xff.toByte()), byteArrayOf(0), ByteArray(11) { 0x80.toByte() },
                byteArrayOf(10) + ByteArray(10) { 0xff.toByte() }, byteArrayOf(15),
                byteArrayOf(0, 1) + "只有中文".toByteArray(), byteArrayOf(0) + "word ".repeat(100).toByteArray()))
            check(MessagePreview.extract(bad) == null)
        var nested = text(20, "Deep message with human text")
        repeat(5) { nested = field(18, nested) }
        check(MessagePreview.extract(nested) == "Deep message with human text")
        check(MessagePreview.extract(field(18, nested)) == null)
        val sameShape = text(1, "PRIVATE_ONE") + byteArrayOf(16, 42)
        val changedValues = text(1, "PRIVATE_TWO") + byteArrayOf(16, 90)
        check(ProtobufPayload.shape(sameShape, 1000, {}) == ProtobufPayload.shape(changedValues, 1000, {}))
        val shape = ProtobufPayload.shape(wire, 1000, {})
        check(shape.contains("proto_shape_v1 values=0 parsed=1") && shape.contains("field=3 wire=2"))
        check(!shape.contains("printable") && !shape.contains("example") && !shape.contains("8400"))
        val many = (1..3000).fold(java.io.ByteArrayOutputStream()) { out, _ -> out.apply { write(text(1, "Human text")) } }.toByteArray()
        check(ProtobufPayload.parse(many).limited && MessagePreview.extract(many) == null)
        val capped = ProtobufPayload.shape(wire, 160, {})
        check(capped.length <= 160 && capped.contains("fields_omitted=1"))
        check(runCatching { ProtobufPayload.shape(wire, 1000) { error("cancel") } }.isFailure)
        for (bytes in listOf(gzip(ByteArray(MessagePreview.MAX_BYTES + 1) { 65 }),
                zlib(ByteArray(MessagePreview.MAX_BYTES + 1) { 65 }), byteArrayOf(0x1f, 0x8b.toByte(), 0)))
            check(MessagePreview.extract(bytes) == null)
        check(MessagePreview.extract(base64(base64(base64(base64(json.toByteArray()))))) == null)
        check(preview("""{"text":"Hello world link"}""") == "Hello world link")
        check(preview("""{"envelope":[{"message":{"content":[{"text":"# Heading\n> Reply\n- item"}]}}]}""") == null)
        check(preview("""{"id":"PRIVATE_ID","data":{"BODY":"nested"}}""") == null)
        check(preview("""{"text":" ","content":["First", "Second"]}""") == null)
        check(preview("""{"id":"PRIVATE_ID","other":"PRIVATE_METADATA","text":42,"body":true}""") == null)
        check(preview("""{"content":{"id":"PRIVATE_ID"},"message":"Usable"}""") == null)
        check(preview("""{"text":"```kotlin\nval answer = 42\n```"}""") == null)
        check(preview("""{"text":"line\n\t\u0000next"}""") == null)
        check(preview("""[{"wrapper":{"text":"你好，世界 👋"}}]""") == null)
        check(preview("""{"text":"escaped \"quote\" \\ path { literal }"}""") == "escaped \"quote\" \\ path { literal }")
        for (bad in listOf("", "{broken", "[]", "null", "42", "\"raw string\"",
                "/*comment*/{}",
                """{"text":"***   ```"}""", "[".repeat(33) + "]".repeat(33))) check(preview(bad) == null)
        for (bad in listOf("abc def", "garbled_12345678", "A human text\uFFFD", "A human\u0000text",
                "Human text\nwith controls", "abcdefgh#$%^&*()!", "Ã¤Â½Â Ã¥Â¥Â½", "English\u202E hidden", "Hello ÃÂ world")) {
            check(thread(bad) == null) { "unsafe thread accepted" }
            check(MessagePreview.clean(bad) == null) { "unsafe display accepted" }
        }
        check(thread("这是一个可以显示的正常消息") == "这是一个可以显示的正常消息")
        check(thread("Hello there") == "Hello there")
        check(MessagePreview.extract(null) == null)
        val long = """{"text":"${"a".repeat(119)}😀more"}"""
        check(preview(long) == null)
        check(preview("""{"text":"${"界".repeat(200)}"}""") == "界".repeat(120))
        val exact = """{"text":"${"human ".repeat((MessagePreview.MAX_BYTES - 11) / 6)}${" ".repeat((MessagePreview.MAX_BYTES - 11) % 6)}"}"""
        check(exact.toByteArray().size == MessagePreview.MAX_BYTES && preview(exact) == "human ".repeat(20))
        check(preview(exact + " ") == null)
        check(preview("[" + "{},".repeat(2100) + """{"text":"too late"}]""") == null)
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
                    '-d', str(work / 'classes'), str(main / 'OfflineMessagePoller.kt'),
                    str(main / 'MessagePreview.kt'), str(main / 'MessagePayload.kt'), str(main / 'ProtobufPayload.kt'), str(main.parent.parent / 'util/AppShortcutIntent.kt'),
                    str(environment), *files], check=True, timeout=60)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'classes'), stdlib, gson]),
                    'top.niunaijun.blackboxa.view.main.OfflinePollTests', str(work)], check=True, timeout=15)
    replay_sql(work)


def replay_sql(work):
    path = work / 'messages.db'
    writer = sqlite3.connect(path)
    writer.execute('PRAGMA journal_mode=WAL')
    writer.execute('PRAGMA wal_autocheckpoint=0')
    writer.execute('CREATE TABLE offline_messages(timestamp INTEGER, role, content, json, title, snippet, session_id)')
    writer.execute("INSERT INTO offline_messages VALUES (100, 'assistant', 'PRIVATE', 'PRIVATE', 'PRIVATE', 'PRIVATE', 'PRIVATE_SESSION')")
    writer.commit()
    query = (work / 'sql.txt').read_text()
    preview_query = (work / 'preview-sql.txt').read_text()
    session_query = (work / 'session-sql.txt').read_text()
    thread_queries = {field: (work / f'{field}-sql.txt').read_text() for field in ('snippet', 'title')}
    writer.execute('CREATE TABLE offline_threads(session_id, snippet, title)')
    writer.executemany('INSERT INTO offline_threads VALUES (?, ?, ?)', [
        ('PRIVATE_SESSION', b'Older matching snippet', b'Older matching title'),
        ('PRIVATE_SESSION', b'Matching snippet', b'Matching title'),
        ('UNRELATED', b'Wrong snippet', b'Wrong title'),
        ("quote' OR 1=1 --", b'Bound safely', b'Bound title'),
        (123, b'Integer session', b'Integer title'),
        ('00123', b'Leading zeros', b'Leading title'),
        (b'PRIVATE_SESSION', b'Wrong blob session', b'Wrong blob title')])
    writer.commit()
    reader = sqlite3.connect(path.as_uri() + '?mode=ro&immutable=0', uri=True, timeout=0)
    reader.execute('PRAGMA query_only=ON')
    reads = set()
    def authorizer(action, table, column, *rest):
        if action == sqlite3.SQLITE_READ and table == 'offline_messages':
            assert column in ('ROWID', 'timestamp', 'role', 'json', 'session_id'), column
            reads.add(column)
        if action == sqlite3.SQLITE_READ and table == 'offline_threads':
            assert column in ('ROWID', 'session_id', 'snippet', 'title'), column
        return sqlite3.SQLITE_OK
    reader.set_authorizer(authorizer)
    def poll(row, stamp):
        return reader.execute(query, (str(row), str(stamp))).fetchone()
    assert poll(2**63 - 1, 2**63 - 1) == (1, 100, 0, 0, 0, 0, 0, None)
    roles = ['USER', 'Human', 'sYsTeM', 'assistant', 'ASSISTANT', 'tool', '', None, 123, b'user']
    for role in roles:
        writer.execute('INSERT INTO offline_messages VALUES (?, ?, ?, ?, ?, ?, ?)',
                       (90, role, 'PRIVATE', 'PRIVATE', 'PRIVATE', 'PRIVATE', 'PRIVATE_SESSION'))
    writer.commit()
    snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
    assert poll(1, 100) == (11, 100, 1, 1, 1, 2, 5, 11) # New rowids with backdated times, unknown roles.
    assert poll(11, 100) == (11, 100, 0, 0, 0, 0, 0, None)
    assert reads == {'ROWID', 'timestamp', 'role'}
    assert all(p.read_bytes() == data for p, data in snapshots.items())
    writer.execute("INSERT INTO offline_messages(rowid, timestamp, role) VALUES (0, 101, 'tool')")
    writer.commit()
    assert poll(11, 100) == (11, 101, 0, 0, 0, 0, 1, 0) # Timestamp catches a reused/lower rowid.
    writer.execute("INSERT INTO offline_messages(timestamp, role) VALUES ('PRIVATE_TIMESTAMP', 'user')")
    writer.commit()
    assert poll(11, 101) == (12, 101, 1, 0, 0, 0, 0, None) # No raw malformed timestamp is returned.
    # Fetch only the newest eligible row, not a subsequent user row or older usable text.
    payload = json.dumps({'message': {'text': 'PRIVATE_NEWEST'}}).encode()
    writer.execute("UPDATE offline_messages SET json=? WHERE rowid=11", (payload,))
    writer.commit()
    sample = poll(1, 100)
    assert sample[7] == 11
    assert reader.execute(preview_query, (str(sample[7]),)).fetchone() == (payload,)
    assert reads == {'ROWID', 'timestamp', 'role', 'json'}
    for value, expected in [(b'x' * 65536, b'x' * 65536), (b'x' * 65537, None),
                            ('界' * 21846, None), (b'', None), (None, None),
                            (42, None), ('{"text":"plain text JSON"}', b'{"text":"plain text JSON"}')]:
        writer.execute('UPDATE offline_messages SET json=? WHERE rowid=11', (value,))
        writer.commit()
        snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
        assert reader.execute(preview_query, ('11',)).fetchone() == (expected,)
        assert all(p.read_bytes() == data for p, data in snapshots.items())
    # New arrivals cannot replace the exact row selected by the metadata snapshot.
    writer.execute("INSERT INTO offline_messages(timestamp, role, json) VALUES (102, 'assistant', ?)",
                   (b'{"text":"LATER_ARRIVAL"}',))
    writer.commit()
    assert reader.execute(preview_query, (str(sample[7]),)).fetchone() == (b'{"text":"plain text JSON"}',)
    assert poll(12, 101)[7] == 13
    assert reader.execute(session_query, (str(sample[7]),)).fetchone() == (b'PRIVATE_SESSION',)
    for value, expected in [(None, None), ('s' * 512, b's' * 512), ('s' * 513, None), (123, b'123'),
                            (b'raw', None), ('界' * 171, None), ('', None)]:
        writer.execute('UPDATE offline_messages SET session_id=? WHERE rowid=11', (value,))
        writer.commit()
        snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
        assert reader.execute(session_query, ('11',)).fetchone() == (expected,)
        assert all(p.read_bytes() == data for p, data in snapshots.items())
    # Missing JSON columns fail only the optional lookup; numeric polling still works.
    missing = sqlite3.connect(':memory:')
    missing.execute('CREATE TABLE offline_messages(timestamp INTEGER, role)')
    missing.execute("INSERT INTO offline_messages VALUES (1, 'assistant')")
    assert missing.execute(query, ('0', '0')).fetchone() == (1, 1, 0, 0, 0, 1, 0, 1)
    try:
        missing.execute(preview_query, ('1',))
        raise AssertionError('missing json should fail the optional lookup')
    except sqlite3.OperationalError:
        pass
    try:
        missing.execute(session_query, ('1',))
        raise AssertionError('missing session_id should fail only the optional lookup')
    except sqlite3.OperationalError:
        pass
    missing.close()
    writer.execute('DELETE FROM offline_messages')
    writer.commit()
    assert poll(12, 101) == (None, None, None, None, None, None, None, None)
    for field, sql in thread_queries.items():
        assert reader.execute(sql, ('PRIVATE_SESSION',)).fetchone() == (f'Matching {field}'.encode(),)
        assert reader.execute(sql, ('MISSING',)).fetchone() is None
        assert reader.execute(sql, ('123',)).fetchone() == (b'Integer session' if field == 'snippet' else b'Integer title',)
        assert reader.execute(sql, ('00123',)).fetchone() == (b'Leading zeros' if field == 'snippet' else b'Leading title',)
        assert reader.execute(sql, ("quote' OR 1=1 --",)).fetchone() == (b'Bound safely' if field == 'snippet' else b'Bound title',)
        for value in [None, 42, b'', b'x' * 65537, b'x' * 65536, '你好']:
            writer.execute(f'UPDATE offline_threads SET {field}=? WHERE rowid=2', (value,))
            writer.commit()
            expected = value.encode() if isinstance(value, str) else value
            if not isinstance(expected, bytes) or not 1 <= len(expected) <= 65536:
                expected = None
            assert reader.execute(sql, ('PRIVATE_SESSION',)).fetchone() == (expected,)
    snapshots = {p: p.read_bytes() for p in (path, Path(str(path) + '-wal'))}
    for sql in thread_queries.values():
        reader.execute(sql, ('PRIVATE_SESSION',)).fetchall()
    assert all(p.read_bytes() == data for p, data in snapshots.items())
    reader.close(); writer.close()
    print('PASS exact poll/preview SQL: bounded BLOB, newest candidate, live WAL, mixed/unknown roles, both watermarks and unchanged DB/WAL bytes')


if __name__ == '__main__':
    import guest_files  # Shared JDK/compiler harness runs both DB suites and this poller.
