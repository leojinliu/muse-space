package top.niunaijun.blackboxa.view.main

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.core.system.notification.NotificationChannelManager
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.util.AppShortcutIntent

/** Passive host-process polling. No guest startup, service, wake lock or database writes. */
internal object OfflineMessagePoller {
    private const val PREFS = "offline_poll_v1"
    private const val DATABASE = "hatch_offline_conversation.db"
    internal const val DEBOUNCE_MS = 60_000L
    private val started = AtomicBoolean(false)
    private val diagnostics = Counters()

    fun start(context: Context) {
        if (!BlackBoxCore.get().isMainProcess || !started.compareAndSet(false, true)) return
        val host = context.applicationContext
        val worker = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "musespace-offline-poll").apply { isDaemon = true }
        }
        try {
            // All preferences, discovery, SQLite and notification work stays on this worker.
            var monitor: Monitor? = null
            worker.scheduleWithFixedDelay({
                try {
                    val current = monitor ?: Monitor(host.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                        diagnostics, { profile, baseline ->
                            read(databaseFile(BEnvironment.getVirtualRoot(),
                                BEnvironment.getDataDir("com.facebook.aura", profile.id)), baseline)
                        }, ::foreground, { profile, sample -> post(host, profile, sample.preview, sample.sessionId) }).also { monitor = it }
                    for (user in BlackBoxCore.get().users.distinctBy { it.id }) {
                        if (user.id >= 0) current.poll(Profile(user.id, user.name))
                    }
                } catch (_: Exception) { diagnostics.add("fail") }
                  catch (_: LinkageError) { diagnostics.add("fail") }
            }, 0L, 15L, TimeUnit.SECONDS)
        } catch (_: Exception) {
            worker.shutdownNow()
            started.set(false)
            diagnostics.add("fail")
        }
    }

    // SpaceSessions belongs to the main looper. Read only its existing live tracking;
    // no tracker, timeout or dead root is evidence of foreground visibility.
    private fun foreground(profile: Profile): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val task = FutureTask { SpaceSessions.isProfileForeground(profile.id) }
        val main = Handler(Looper.getMainLooper())
        return try {
            if (!main.post(task)) false else task.get(250L, TimeUnit.MILLISECONDS)
        } catch (_: Exception) { false }
        finally { task.cancel(false); main.removeCallbacks(task) }
    }

    internal fun title(remark: String?, name: String?): String =
        remark?.trim()?.takeIf { it.isNotEmpty() }
            ?: name?.trim()?.takeIf { it.isNotEmpty() } ?: "MuseSpace"

    private fun post(host: Context, profile: Profile, preview: String?, sessionId: String?): Boolean {
        val manager = host.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        if (Build.VERSION.SDK_INT >= 24 && !manager.areNotificationsEnabled()) return false
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannelManager.get() // Registers the existing high-importance host channel.
            val channel = NotificationChannelManager.APP_CHANNEL ?: return false
            if (manager.getNotificationChannel(channel.id)?.importance == NotificationManager.IMPORTANCE_NONE)
                return false
            Notification.Builder(host, channel.id)
        } else Notification.Builder(host).setPriority(Notification.PRIORITY_HIGH)
        val label = title(AppManager.mRemarkSharedPreferences.getString("Remark${profile.id}", null), profile.name)
        val open = PendingIntent.getActivity(host, profile.id,
            AppShortcutIntent.create(host, "com.facebook.aura", profile.id).apply {
                // No established guest session route exists in the shortcut/intent code.
                // Carry the bounded session ID as host metadata without guessing guest extras.
                sessionId?.let { putExtra("session_id", it) }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(label)
            .setContentText(preview ?: "New message")
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        // Disjoint from guest routing, one replaceable notification per host profile.
        manager.notify("musespace-offline:${profile.id}", 1, notification)
        return true
    }

    internal data class Profile(val id: Int, val name: String? = null)
    internal data class Baseline(val rowid: Long, val timestamp: Long)
    internal enum class PreviewSource { snippet, title, message, fallback }
    internal data class Sample(val baseline: Baseline, val roles: LongArray, val preview: String? = null,
        val sessionId: String? = null,
        val previewSource: PreviewSource = if (preview == null) PreviewSource.fallback else PreviewSource.message) {
        val candidates: Long get() = roles[3] + roles[4]
    }

    internal class Counters {
        private val sources = PreviewSource.values().associateWith { 0L }.toMutableMap()
        private val counts = linkedMapOf("ok" to 0L, "fail" to 0L, "new" to 0L, "notify" to 0L,
            "baseline" to 0L, "reset" to 0L, "foreground" to 0L, "debounce" to 0L,
            "blocked" to 0L, "notify_fail" to 0L,
            "preview_ok" to 0L, "preview_fallback" to 0L,
            "user" to 0L, "human" to 0L, "system" to 0L, "assistant" to 0L, "unknown" to 0L)
        @Synchronized fun add(key: String, amount: Long = 1L) {
            val old = counts.getValue(key)
            counts[key] = old + minOf(maxOf(0L, amount), Long.MAX_VALUE - old)
        }
        @Synchronized fun preview(source: PreviewSource) {
            sources[source] = minOf(sources.getValue(source), Long.MAX_VALUE - 1) + 1
        }
        @Synchronized fun report(): String =
            "offline_poll_v1 process_lifetime=1 interval_s=15 debounce_s=60 read_only=1 tap_target=profile_only\n" +
                "poll " + counts.entries.take(12).joinToString(" ") { "${it.key}=${it.value}" } +
                "\nroles_new " + counts.entries.drop(12).joinToString(" ") { "${it.key}=${it.value}" } + "\n" +
                sources.entries.joinToString("") { "preview_source=${it.key} count=${it.value}\n" }
    }

    fun report(): String = diagnostics.report()

    internal class Monitor(private val prefs: SharedPreferences, private val counters: Counters,
            private val read: (Profile, Baseline?) -> Sample,
            private val foreground: (Profile) -> Boolean,
            private val post: (Profile, Sample) -> Boolean,
            private val wall: () -> Long = System::currentTimeMillis,
            private val elapsed: () -> Long = SystemClock::elapsedRealtime) {
        private val lastElapsed = mutableMapOf<Int, Long>()

        fun poll(profile: Profile) {
            try { collect(profile) }
            catch (_: Exception) { counters.add("fail") }
            catch (_: LinkageError) { counters.add("fail") }
        }

        private fun collect(profile: Profile) {
            val key = "profile.${profile.id}."
            val previous = if (prefs.contains(key + "rowid") && prefs.contains(key + "timestamp"))
                Baseline(prefs.getLong(key + "rowid", Long.MIN_VALUE),
                    prefs.getLong(key + "timestamp", Long.MIN_VALUE)) else null
            val sample = read(profile, previous)
            // A shrinking rowid maximum suggests replacement/truncation. Seed it silently
            // instead of treating the remaining history as a new batch.
            val reset = previous != null && sample.baseline.rowid < previous.rowid
            val next = if (previous == null || reset) sample.baseline else Baseline(
                maxOf(previous.rowid, sample.baseline.rowid), maxOf(previous.timestamp, sample.baseline.timestamp))
            // Persist before any suppression/notification. A failed or partial read never moves it.
            // Commit failure also suppresses this alert; a crash cannot replay a successful baseline.
            check(prefs.edit().putLong(key + "rowid", next.rowid)
                .putLong(key + "timestamp", next.timestamp).commit())
            counters.add("ok")
            if (previous == null || reset) {
                counters.add(if (reset) "reset" else "baseline")
                return
            }
            for ((index, category) in listOf("user", "human", "system", "assistant", "unknown").withIndex())
                counters.add(category, sample.roles[index])
            counters.add("new", sample.candidates)
            if (sample.candidates == 0L) return
            if (try { foreground(profile) } catch (_: Exception) { false } catch (_: LinkageError) { false }) {
                counters.add("foreground")
                return
            }
            val now = wall()
            val tick = elapsed()
            val last = lastElapsed[profile.id]
            val cooling = if (last != null) tick - last in 0L until DEBOUNCE_MS
                else prefs.contains(key + "notify_ms") &&
                    now - prefs.getLong(key + "notify_ms", 0L) in 0L until DEBOUNCE_MS
            if (cooling) { counters.add("debounce"); return }
            counters.add(if (sample.preview != null) "preview_ok" else "preview_fallback")
            counters.preview(if (sample.preview == null) PreviewSource.fallback else sample.previewSource)
            try {
                if (!post(profile, sample)) { counters.add("blocked"); return }
                lastElapsed[profile.id] = tick
                counters.add("notify") // Accepted by NotificationManager; not proof of delivery.
                if (!prefs.edit().putLong(key + "notify_ms", now).commit()) counters.add("notify_fail")
            } catch (_: Exception) { counters.add("notify_fail") }
              catch (_: LinkageError) { counters.add("notify_fail") }
        }
    }

    internal fun databaseFile(virtualRoot: File, dataDir: File): File {
        if (Build.VERSION.SDK_INT < 26) return legacyDatabaseFile(virtualRoot, dataDir)
        val configuredRoot = virtualRoot.toPath().toAbsolutePath().normalize()
        val configuredGuest = dataDir.toPath().toAbsolutePath().normalize()
        check(configuredGuest.startsWith(configuredRoot))
        // Android may alias the trusted host root (/data/data versus /data/user/0).
        // Resolve that root once, then reject symlinks in every guest-owned component.
        val root = configuredRoot.toRealPath()
        val guest = root.resolve(configuredRoot.relativize(configuredGuest))
        var path = root
        for (part in root.relativize(guest)) {
            path = path.resolve(part)
            checked(root, path, true)
        }
        val databases = guest.resolve("databases")
        checked(root, databases, true)
        val file = databases.resolve(DATABASE)
        checked(root, file, false)
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            try { checked(root, databases.resolve(DATABASE + suffix), false) }
            catch (_: java.nio.file.NoSuchFileException) { }
        }
        return file.toFile()
    }

    private fun legacyDatabaseFile(virtualRoot: File, dataDir: File): File {
        val root = virtualRoot.canonicalFile
        val prefix = virtualRoot.absoluteFile.path + File.separator
        check(dataDir.absoluteFile.path.startsWith(prefix))
        val guest = File(root, dataDir.absoluteFile.path.removePrefix(prefix))
        fun checked(file: File, directory: Boolean) {
            check(file.canonicalFile == file && file.path.startsWith(root.path + File.separator) &&
                if (directory) file.isDirectory else file.isFile)
        }
        checked(guest, true)
        val databases = File(guest, "databases")
        checked(databases, true)
        val file = File(databases, DATABASE)
        checked(file, false)
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val sidecar = File(databases, DATABASE + suffix)
            check(sidecar.canonicalFile == sidecar)
            if (sidecar.exists()) checked(sidecar, false)
        }
        return file
    }

    private fun checked(root: Path, path: Path, directory: Boolean) {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(!attrs.isSymbolicLink && path.toRealPath() == path && path.startsWith(root) &&
            if (directory) attrs.isDirectory else attrs.isRegularFile)
    }

    // Maxima, counts and the newest candidate rowid share a snapshot, including live WAL rows.
    // NULL/non-text/unrecognized roles are candidates. Role strings never cross the cursor.
    // The optional preview lookup is restricted to that rowid, never a later arrival.
    // Either watermark may advance (backdated inserts or reused rowids); timestamp edits
    // can also look fresh because these two watermarks do not identify individual inserts.
    internal val SQL = """
        WITH metadata AS (
            SELECT m.rowid AS rid,
                CASE WHEN typeof(m.timestamp)='integer' THEN m.timestamp END AS stamp,
                CASE WHEN typeof(m.role)!='text' THEN 4 ELSE
                    CASE lower(m.role) WHEN 'user' THEN 0 WHEN 'human' THEN 1
                    WHEN 'system' THEN 2 WHEN 'assistant' THEN 3 ELSE 4 END END AS kind
            FROM offline_messages AS m
        ), delta AS (
            SELECT rid, stamp, kind, (rid > CAST(? AS INTEGER) OR stamp > CAST(? AS INTEGER)) AS fresh FROM metadata
        )
        SELECT MAX(rid), MAX(stamp),
            SUM(CASE WHEN fresh AND kind=0 THEN 1 ELSE 0 END),
            SUM(CASE WHEN fresh AND kind=1 THEN 1 ELSE 0 END),
            SUM(CASE WHEN fresh AND kind=2 THEN 1 ELSE 0 END),
            SUM(CASE WHEN fresh AND kind=3 THEN 1 ELSE 0 END),
            SUM(CASE WHEN fresh AND kind=4 THEN 1 ELSE 0 END),
            MAX(CASE WHEN fresh AND kind IN (3,4) THEN rid END)
        FROM delta
    """.trimIndent()

    // Bound bytes inside SQLite, before CursorWindow/getBlob allocates the payload.
    // Oversized, absent or non-textual payloads produce the generic notification.
    internal val PREVIEW_SQL = """
        SELECT CASE WHEN typeof(json) IN ('blob','text')
            AND length(CAST(json AS BLOB)) BETWEEN 1 AND ${MessagePreview.MAX_BYTES}
            THEN CAST(json AS BLOB) END
        FROM offline_messages WHERE rowid = CAST(? AS INTEGER) LIMIT 1
    """.trimIndent()

    // Session IDs are transient tap metadata, never persisted or exported. A separate
    // optional query preserves previews on old schemas without a session_id column.
    internal val SESSION_SQL = """
        SELECT CASE WHEN typeof(session_id) IN ('text','integer')
            AND length(CAST(session_id AS BLOB)) BETWEEN 1 AND 512
            THEN CAST(session_id AS BLOB) END
        FROM offline_messages WHERE rowid = CAST(? AS INTEGER) LIMIT 1
    """.trimIndent()

    // Separate optional lookups allow either column to be absent on older schemas.
    // Bind the selected message's session, never the newest unrelated thread.
    internal fun threadSql(source: PreviewSource): String {
        require(source == PreviewSource.snippet || source == PreviewSource.title)
        val column = source.name
        return """
            SELECT CASE WHEN typeof($column) IN ('blob','text')
                AND length(CAST($column AS BLOB)) BETWEEN 1 AND ${MessagePreview.MAX_BYTES}
                THEN CAST($column AS BLOB) END
            FROM offline_threads WHERE typeof(session_id) IN ('text','integer')
                AND CAST(session_id AS TEXT) = ? ORDER BY rowid DESC LIMIT 1
        """.trimIndent()
    }

    private fun readThreadPreview(db: SQLiteDatabase, sessionId: String, source: PreviewSource): String? = try {
        db.rawQuery(threadSql(source), arrayOf(sessionId)).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) null else MessagePreview.extractThread(cursor.getBlob(0))
        }
    } catch (_: Exception) { null }
      catch (_: LinkageError) { null }

    private fun readSession(db: SQLiteDatabase, rowid: Long): String? = try {
        db.rawQuery(SESSION_SQL, arrayOf(rowid.toString())).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) null else {
                val bytes = cursor.getBlob(0)
                if (bytes.size !in 1..512) null else Charsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                    .takeIf { it.isNotBlank() && it.none { char -> char.isISOControl() } }
            }
        }
    } catch (_: Exception) { null }
      catch (_: LinkageError) { null }

    private fun readPreview(db: SQLiteDatabase, rowid: Long): String? = try {
        db.rawQuery(PREVIEW_SQL, arrayOf(rowid.toString())).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) null else MessagePreview.extract(cursor.getBlob(0))
        }
    } catch (_: Exception) { null }
      catch (_: LinkageError) { null }

    internal fun read(file: File, previous: Baseline?): Sample =
        SQLiteDatabase.openDatabase(file.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            DatabaseErrorHandler { throw SQLiteDatabaseCorruptException() }).use { db ->
            check(db.isReadOnly)
            // Connection-local only. Default immutable=0 keeps normal locking and WAL visibility.
            db.rawQuery("PRAGMA busy_timeout=0", null).use { it.moveToFirst() }
            db.rawQuery("PRAGMA query_only=ON", null).use { it.moveToFirst() }
            db.rawQuery("PRAGMA query_only", null).use { check(it.moveToFirst() && it.getLong(0) == 1L) }
            val args = arrayOf((previous?.rowid ?: Long.MAX_VALUE).toString(),
                (previous?.timestamp ?: Long.MAX_VALUE).toString())
            var newest: Long? = null
            val sample = db.rawQuery(SQL, args).use { cursor ->
                check(cursor.moveToFirst())
                if (!cursor.isNull(7)) newest = cursor.getLong(7)
                Sample(Baseline(if (cursor.isNull(0)) Long.MIN_VALUE else cursor.getLong(0),
                    if (cursor.isNull(1)) Long.MIN_VALUE else cursor.getLong(1)),
                    LongArray(5) { if (cursor.isNull(it + 2)) 0L else cursor.getLong(it + 2) })
            }
            // Seeding/resetting a baseline stays silent and never reads historical content.
            if (previous != null && sample.baseline.rowid >= previous.rowid && sample.candidates > 0L && newest != null) {
                val rowid = newest!!
                val sessionId = readSession(db, rowid)
                if (sessionId != null) for (source in listOf(PreviewSource.snippet, PreviewSource.title)) {
                    val preview = readThreadPreview(db, sessionId, source) ?: continue
                    return@use sample.copy(preview = preview, sessionId = sessionId, previewSource = source)
                }
                val preview = readPreview(db, rowid)
                sample.copy(preview = preview, sessionId = sessionId,
                    previewSource = if (preview == null) PreviewSource.fallback else PreviewSource.message)
            } else sample
        }
}
