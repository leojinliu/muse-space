package top.niunaijun.blackboxa.view.main

import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.*
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import top.niunaijun.blackbox.core.env.BEnvironment

/** Host-only schema/structure diagnostics plus bounded raw magic; no decoded message values. */
internal object OfflineDatabaseProbe {
    private const val SCHEMA_REPORT_BYTES = 3000
    const val MAX_REPORT_BYTES = SCHEMA_REPORT_BYTES + JsonShapeProbe.MAX_REPORT_BYTES
    private const val MAX_PROFILES = 16
    private const val MAX_USER_ENTRIES = 64
    private const val MAX_TABLES = 8
    private const val MAX_COLUMNS = 32
    private const val MAX_QUERIES = 96
    private const val BUDGET_NS = 1_000_000_000L
    private const val PROFILE_MS = 100L
    private const val DATABASE = "hatch_offline_conversation.db"
    private val running = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "musespace-offline-db").apply { isDaemon = true }
    }
    private val timer = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "musespace-offline-db-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    fun report(): String {
        if (!running.compareAndSet(false, true)) return "offline_db_v1 status=busy\n"
        val stop = AtomicBoolean(false)
        val future = try {
            worker.submit<String> {
                try {
                    collect(BEnvironment.getVirtualRoot(), { BEnvironment.getDataDir("com.facebook.aura", it) },
                        stopped = { stop.get() })
                } finally { running.set(false) }
            }
        } catch (_: Exception) {
            running.set(false)
            return "offline_db_v1 status=unavailable\n"
        }
        return try { future.get(1500L, TimeUnit.MILLISECONDS) }
        catch (_: TimeoutException) {
            // Framework open has no CancellationSignal. One in-flight worker only;
            // even a slow native open cannot queue work or block the export caller.
            stop.set(true)
            "offline_db_v1 status=budget deadline_hit=1\n"
        } catch (_: InterruptedException) {
            stop.set(true)
            Thread.currentThread().interrupt()
            "offline_db_v1 status=cancelled\n"
        } catch (_: Exception) {
            stop.set(true)
            "offline_db_v1 status=unavailable\n"
        }
    }

    internal fun collect(virtualRoot: File, dataDir: (Int) -> File,
            now: Long = System.currentTimeMillis(), tick: () -> Long = System::nanoTime,
            stopped: () -> Boolean = { false }): String {
        val started = tick()
        fun expired() = stopped() || tick() - started >= BUDGET_NS
        val out = StringBuilder("offline_db_v1 schema_counts_age_only=1 read_only=1 immutable=0 query_only=1" +
            " budget_ms=1000 profile_ms=100 max_tables=8 max_columns=32 max_queries=96" +
            " profile_labels=report_local counts=per_query age=epoch_s_ms_us_ns_bucket\n")
        val shapes = StringBuilder("json_shape_v1 structure_only=1 values=0 text=0 latest=3 order=rowid_desc" +
            " max_depth=4 max_blob_bytes=65536 profile_labels=report_local keys=identifier_only\n")
        val heads = StringBuilder("head_bytes_v1 magic_only=1 text=0 latest=1 order=rowid_desc max_bytes=16" +
            " metrics=head16 entropy=shannon_bits_low_lt2_medium_lt3.5_high printable=ascii_20_7e profile_labels=report_local\n")
        val profiles = sortedMapOf<Int, Path>()
        var entries = 0
        var skipped = 0
        var capped = false
        var discovery = "ok"
        val root = try { virtualRoot.toPath().toRealPath() } catch (e: Exception) {
            return out.append("offline_db_v1 status=").append(category(e)).append('\n')
                .append(shapes).append("json_shape_v1 status=").append(category(e)).append('\n').toString()
        }
        fun checked(path: Path, directory: Boolean) {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isSymbolicLink || path.toRealPath() != path || !path.startsWith(root) ||
                (if (directory) !attrs.isDirectory else !attrs.isRegularFile)) throw UnsafePath()
        }
        try {
            val data = root.resolve("data")
            val users = data.resolve("user")
            checked(data, true)
            checked(users, true)
            Files.newDirectoryStream(users).use { stream ->
                val iterator = stream.iterator()
                while (!expired()) {
                    if (entries >= MAX_USER_ENTRIES || profiles.size >= MAX_PROFILES) { capped = true; break }
                    if (!iterator.hasNext()) break
                    val user = iterator.next()
                    entries++
                    val name = user.fileName.toString()
                    val id = name.toIntOrNull()?.takeIf { it >= 0 && it.toString() == name } ?: continue
                    try {
                        checked(user, true)
                        val guest = user.resolve("com.facebook.aura")
                        checked(guest, true)
                        if (dataDir(id).toPath().toAbsolutePath().normalize().toRealPath() != guest) throw UnsafePath()
                        profiles[id] = guest
                    } catch (_: java.nio.file.NoSuchFileException) {
                        // This host profile has no guest storage; never create it.
                    } catch (_: Exception) { skipped++ }
                }
            }
        } catch (e: Exception) { discovery = category(e) }

        // Equal shares reserve a status for every profile without exporting storage/user IDs.
        val share = (SCHEMA_REPORT_BYTES - 512) / maxOf(1, profiles.size)
        val shapeShare = (JsonShapeProbe.MAX_REPORT_BYTES - 512) / maxOf(1, profiles.size)
        for ((index, guest) in profiles.values.withIndex()) {
            val section = StringBuilder()
            var status = "ok"
            var queries = 0
            var omitted = false
            var shapeStatus = "unavailable"
            var shape = ""
            val headers = linkedMapOf<String, String>()
            val signal = CancellationSignal()
            val alarm = timer.schedule({ signal.cancel() }, PROFILE_MS, TimeUnit.MILLISECONDS)
            fun guard() {
                if (expired() || signal.isCanceled) throw Budget()
            }
            fun line(value: String) {
                // Only ASCII schema labels and fixed categories reach this buffer.
                if (section.length + value.length > share - 96) { omitted = true; throw Budget() }
                section.append(value)
            }
            try {
                guard()
                checked(guest.parent, true)
                checked(guest, true)
                val databases = guest.resolve("databases")
                checked(databases, true)
                val file = databases.resolve(DATABASE)
                checked(file, false)
                // SQLite may consult these siblings. Never follow a substituted sidecar.
                for (suffix in listOf("-wal", "-shm", "-journal")) {
                    val sidecar = databases.resolve(DATABASE + suffix)
                    try { checked(sidecar, false) } catch (_: java.nio.file.NoSuchFileException) { }
                }
                guard()
                // Plain filesystem path: immutable=0 (SQLite default), with normal
                // locking and WAL visibility. Android does not promise URI parsing.
                // Disable localized collators and the default destructive corruption handler.
                SQLiteDatabase.openDatabase(file.toString(), null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    DatabaseErrorHandler { throw SQLiteDatabaseCorruptException() }).use { db ->
                    guard()
                    if (!db.isReadOnly) throw UnsafePath()
                    fun <T> query(sql: String, read: (Cursor) -> T): T {
                        guard()
                        if (queries >= MAX_QUERIES) throw Budget()
                        queries++
                        return db.rawQuery(sql, null, signal).use { cursor ->
                            guard()
                            read(cursor)
                        }
                    }
                    // Connection-local settings only; no journal-mode changes or checkpoint.
                    query("PRAGMA busy_timeout=0") { it.moveToFirst() }
                    query("PRAGMA query_only=ON") { it.moveToFirst() }
                    query("PRAGMA query_only") { if (!it.moveToFirst() || it.getLong(0) != 1L) throw UnsafePath() }
                    // Each column is independent: missing snippet/title never hides json magic.
                    for ((column, sql) in HeadBytesProbe.queries) {
                        headers[column] = try { query(sql, HeadBytesProbe::collect) }
                            catch (e: Exception) { "status=${category(e)}" }
                    }
                    try {
                        shape = query(JsonShapeProbe.SQL) {
                            JsonShapeProbe.collect(it, shapeShare - HeadBytesProbe.PROFILE_REPORT_BYTES - 96, ::guard)
                        }
                        shapeStatus = "ok"
                    } catch (e: Exception) { shapeStatus = category(e) }
                    val tables = query("SELECT name FROM sqlite_master WHERE type='table' LIMIT 9") { cursor ->
                        val names = ArrayList<String>()
                        while (cursor.moveToNext()) { guard(); names.add(cursor.getString(0)) }
                        names
                    }
                    if (tables.size > MAX_TABLES) omitted = true
                    for (table in tables.take(MAX_TABLES)) {
                        guard()
                        if (!safeName(table)) { omitted = true; continue }
                        line("  table=$table\n")
                        val columns = query("PRAGMA table_info(${quote(table)})") { cursor ->
                            val names = ArrayList<Pair<String, String>>()
                            while (cursor.moveToNext()) {
                                guard()
                                if (names.size >= MAX_COLUMNS) { omitted = true; break }
                                // Never read cid, default expressions, keys or any row content.
                                names.add(cursor.getString(1) to cursor.getString(2).orEmpty())
                            }
                            names
                        }
                        query("SELECT COUNT(*) FROM ${quote(table)}") { cursor ->
                            if (cursor.moveToFirst()) line("    rows=${cursor.getLong(0)}\n")
                        }
                        for ((name, type) in columns) {
                            guard()
                            if (!safeName(name) || !safeType(type)) { omitted = true; continue }
                            line("    column=$name type=${type.ifEmpty { "undeclared" }}\n")
                            if (type.uppercase(Locale.ROOT).contains("INT") && timeName(name)) {
                                // SQLite affinity permits text in INTEGER columns. Filter inside
                                // SQL so even a malformed text/blob maximum never reaches the host.
                                val col = quote(name)
                                query("SELECT MAX(CASE WHEN typeof($col)='integer' THEN $col ELSE NULL END) FROM ${quote(table)}") { cursor ->
                                    val bucket = if (!cursor.moveToFirst() || cursor.isNull(0)) "unknown"
                                        else age(now, cursor.getLong(0))
                                    line("      max_age=$bucket\n")
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                status = category(e)
                if (shapeStatus == "unavailable") shapeStatus = status
            }
            finally { alarm.cancel(false) }
            out.append("profile=p").append(index + 1).append(" status=").append(status)
                .append(" queries=").append(queries).append(" omitted=").append(if (omitted) 1 else 0).append('\n')
            out.append(section)
            shapes.append("json_shape_v1 profile=p").append(index + 1).append(" status=")
                .append(shapeStatus).append('\n').append(shape)
            for ((column, _) in HeadBytesProbe.queries) heads.append("head_bytes_v1 profile=p")
                .append(index + 1).append(" blob=").append(column).append(' ')
                .append(headers[column] ?: "status=$status").append('\n')
        }
        out.append("offline_db_v1 profiles=").append(profiles.size).append(" discovery=").append(discovery)
            .append(" skipped=").append(skipped).append(" profiles_capped=").append(if (capped) 1 else 0)
            .append(" deadline_hit=").append(if (expired()) 1 else 0).append('\n')
        return out.append(shapes).append(heads).toString()
    }

    private class Budget : Exception()
    private class UnsafePath : Exception()
    private fun category(e: Exception): String = when (e) {
        is Budget, is OperationCanceledException -> "budget"
        is SQLiteDatabaseLockedException, is SQLiteTableLockedException -> "locked"
        is SQLiteDatabaseCorruptException -> "corrupt"
        is java.nio.file.NoSuchFileException -> "missing"
        is UnsafePath -> "unsafe"
        is SecurityException, is java.nio.file.AccessDeniedException, is SQLiteAccessPermException -> "access"
        is SQLiteCantOpenDatabaseException -> "open"
        is SQLiteDiskIOException, is java.io.IOException -> "io"
        is SQLiteException -> "sqlite"
        else -> "unavailable"
    }

    private fun quote(name: String) = "\"" + name.replace("\"", "\"\"") + "\""
    private fun safeName(name: String) = name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) &&
        !Regex("[0-9]{6,}|[a-fA-F0-9]{16,}|[A-Za-z0-9]{24,}").containsMatchIn(name)
    private fun safeType(type: String) = type.matches(Regex("[A-Za-z0-9_ (),]{0,48}")) &&
        !Regex("[0-9]{6,}|[A-Za-z0-9]{24,}").containsMatchIn(type)

    private fun timeName(name: String): Boolean {
        val words = name.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase(Locale.ROOT).split('_')
        if (words.any { it == "id" || it == "ids" }) return false
        return words.any { it in listOf("time", "timestamp", "created", "updated", "read", "unread", "ctime", "mtime") }
    }

    private fun age(now: Long, value: Long): String {
        // Infer epoch units only in 2000..2100. Flags, unread counts, durations,
        // zero/negative/overflow values remain unknown; never export a raw MAX.
        val millis = when (value) {
            in 946_684_800L..4_102_444_800L -> value * 1000
            in 946_684_800_000L..4_102_444_800_000L -> value
            in 946_684_800_000_000L..4_102_444_800_000_000L -> value / 1000
            in 946_684_800_000_000_000L..4_102_444_800_000_000_000L -> value / 1_000_000
            else -> return "unknown"
        }
        return when {
            millis > now -> "future"
            now - millis < 60_000 -> "lt1m"
            now - millis < 3_600_000 -> "1m_1h"
            now - millis < 86_400_000 -> "1h_1d"
            now - millis < 604_800_000 -> "1d_7d"
            else -> "ge7d"
        }
    }
}
