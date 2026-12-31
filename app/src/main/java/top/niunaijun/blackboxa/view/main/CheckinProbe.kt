package top.niunaijun.blackboxa.view.main

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.CancellationSignal
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import top.niunaijun.blackbox.core.env.BEnvironment

/** Passive host reads of guest GMS/GSF storage. Never calls a guest provider or service. */
internal object CheckinProbe {
    const val MAX_REPORT_BYTES = 8000
    private const val MAX_PROFILES = 8
    private const val MAX_FILES = 12
    private const val MAX_FILE_BYTES = 131072
    private const val MAX_ROWS = 256
    private val running = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "musespace-checkin-probe").apply { isDaemon = true } }
    private val timer = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "musespace-checkin-deadline").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }

    fun report(): String {
        if (!running.compareAndSet(false, true)) return "checkin_probe_v2 status=busy\n"
        val stop = AtomicBoolean(false)
        val future = try { worker.submit<String> {
            try { collect(BEnvironment.getVirtualRoot(), { pkg, id -> BEnvironment.getDataDir(pkg, id) }, stopped = { stop.get() }) }
            finally { running.set(false) }
        } } catch (_: Exception) { running.set(false); return "checkin_probe_v2 status=unavailable\n" }
        return try { future.get(1500, TimeUnit.MILLISECONDS) }
        catch (_: InterruptedException) { stop.set(true); Thread.currentThread().interrupt(); "checkin_probe_v2 status=cancelled\n" }
        catch (_: Exception) { stop.set(true); "checkin_probe_v2 status=budget_or_unavailable\n" }
    }

    private val aliases = linkedMapOf(
        "checkin_enabled" to "checkin_enabled", "checkinenabled" to "checkin_enabled", "android_id" to "android_id", "androidid" to "android_id",
        "last_checkin" to "last_checkin", "last_checkin_time" to "last_checkin", "lastcheckintime" to "last_checkin",
        "lastcheckinms" to "last_checkin", "lastcheckinmsec" to "last_checkin", "last_checkin_time_ms" to "last_checkin",
        "lastcheckinsuccesstime" to "last_success", "lastcheckinsuccessms" to "last_success",
        "last_checkin_success_time" to "last_success", "last_successful_checkin" to "last_success",
        "lastcheckinattempttime" to "last_attempt", "lastcheckinattemptms" to "last_attempt",
        "last_checkin_attempt_time" to "last_attempt", "last_checkin_attempt" to "last_attempt",
        "mcs_connection_state" to "mcs_state", "connection_state" to "mcs_state",
        "mcs_connected" to "mcs_state", "connected" to "mcs_state",
        "connection_count" to "mcs_connect", "connect_count" to "mcs_connect",
        "disconnect_count" to "mcs_disconnect", "reconnect_count" to "mcs_reconnect",
        "heartbeat_count" to "mcs_heartbeat")
    private val fields = aliases.values.distinct()
    internal fun category(field: String, value: String?, now: Long): String {
        if (value == null) return "null"
        if (value.length > 80) return "invalid"
        val text = value.trim().lowercase(Locale.ROOT)
        return when (field) {
            "checkin_enabled" -> when (text) { "1", "true", "yes", "on" -> "true"; "0", "false", "no", "off" -> "false"; "" -> "empty"; else -> "other" }
            "android_id" -> when { text.isEmpty() -> "missing"; text.matches(Regex("0+")) -> "missing"
                text.matches(Regex("[0-9a-f]{1,32}")) -> "present"; else -> "invalid" }
            "last_checkin", "last_success", "last_attempt" -> {
                val number = text.toLongOrNull() ?: return "invalid"
                if (number <= 0) return "unset"
                // Epoch seconds/milliseconds only; never report raw timestamps.
                val millis = if (number < 100_000_000_000L) number * 1000 else number
                if (millis < 946_684_800_000L) "invalid" else if (millis > now) "future"
                else when (now - millis) { in 0..59_999 -> "lt1m"; in 60_000..3_599_999 -> "lt1h"
                    in 3_600_000..86_399_999 -> "lt1d"; in 86_400_000..604_799_999 -> "lt7d"; else -> "ge7d" }
            }
            "mcs_state" -> when (text) { "true", "connected" -> "connected"; "false", "disconnected" -> "disconnected"
                "connecting" -> "connecting"; "idle" -> "idle"; else -> "unknown" }
            else -> text.toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toString() ?: "invalid"
        }
    }

    private class Observation(private val now: Long) {
        val values = linkedMapOf<String, String>()
        var rows = 0
        var matched = 0
        var other = 0
        var parsed = 0
        var opened = 0
        var schemaMiss = 0
        var errors = 0
        var capped = 0
        fun accept(key: String, value: String?, mcs: Boolean) {
            rows++
            val field = aliases[key.lowercase(Locale.ROOT)]
            if (field == null || field.startsWith("mcs_") && !mcs) { other++; return }
            matched++
            val next = category(field, value, now)
            val previous = values[field]
            values[field] = if (previous == null || previous == next) next else "mixed"
        }
        fun report(): String = " parsed=$parsed rows=$rows matched=$matched other=$other errors=$errors capped=$capped" +
            " opened=$opened schema_miss=$schemaMiss\n" +
            fields.joinToString(" ", "  ", "\n") { "$it=${values[it] ?: "unobserved"}" }
    }

    internal fun collect(virtualRoot: File, dataDir: (String, Int) -> File,
            now: Long = System.currentTimeMillis(), tick: () -> Long = System::nanoTime,
            stopped: () -> Boolean = { false }): String {
        val started = tick()
        fun guard() { if (stopped() || tick() - started >= 1_000_000_000L) throw Budget() }
        val out = StringBuilder("checkin_probe_v2 read_only=1 values=categories_only tokens=0 content=0" +
            " profile_labels=report_local budget_ms=1000 max_profiles=8 max_files=12 max_rows=256\n" +
            "checkin_control parsed/rows prove readable sources; unobserved is not false; mixed is conflicting evidence\n" +
            "mcs_control state=persisted_observation counters=persisted_not_live zero_is_not_disconnected\n")
        var profiles = 0
        var skipped = 0
        var deadline = false
        var capped = false
        val root = try { virtualRoot.toPath().toRealPath() } catch (_: Exception) { return out.append("checkin_probe_v2 status=missing_root\n").toString() }
        fun checked(path: Path, directory: Boolean) {
            guard()
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!path.startsWith(root) || attrs.isSymbolicLink || path.toRealPath() != path ||
                if (directory) !attrs.isDirectory else !attrs.isRegularFile) throw UnsafePath()
        }
        try {
            val data = root.resolve("data"); checked(data, true)
            val users = data.resolve("user"); checked(users, true)
            val ids = sortedSetOf<Int>()
            Files.newDirectoryStream(users).use { entries ->
                val iterator = entries.iterator()
                var visited = 0
                while (iterator.hasNext()) {
                    guard()
                    if (visited++ >= 64 || ids.size >= MAX_PROFILES) { capped = true; break }
                    val user = iterator.next()
                    val name = user.fileName.toString()
                    val id = name.toIntOrNull()?.takeIf { it >= 0 && it.toString() == name } ?: continue
                    try { checked(user, true); ids.add(id) } catch (_: UnsafePath) { skipped++ }
                }
            }
            for (id in ids) {
                guard(); profiles++
                for ((pkg, label) in listOf("com.google.android.gms" to "gms", "com.google.android.gsf" to "gsf")) {
                    val obs = Observation(now)
                    var status = "ok"
                    try {
                        val user = users.resolve(id.toString()); checked(user, true)
                        val guest = user.resolve(pkg); checked(guest, true)
                        if (dataDir(pkg, id).toPath().toAbsolutePath().normalize() != guest) throw UnsafePath()
                        for (top in listOf("shared_prefs", "databases")) {
                            val folder = guest.resolve(top)
                            try {
                                checked(folder, true)
                                Files.newDirectoryStream(folder).use { entries ->
                                    var visited = 0
                                    var selected = 0
                                    val iterator = entries.iterator()
                                    while (iterator.hasNext()) {
                                        guard()
                                        if (visited++ >= 128) { obs.capped++; break }
                                        val file = iterator.next()
                                        val name = file.fileName.toString().lowercase(Locale.ROOT)
                                        if (listOf("checkin", "gservices", "mcs", "gcm").none { it in name }) continue
                                        if (top == "shared_prefs" && !name.endsWith(".xml") ||
                                            top == "databases" && listOf("-wal", "-shm", "-journal").any { name.endsWith(it) }) continue
                                        if (selected++ >= MAX_FILES) { obs.capped++; break }
                                        try {
                                            checked(file, false)
                                            val mcs = "mcs" in name || "gcm" in name
                                            if (top == "shared_prefs") readPreferences(file, obs, mcs, ::guard)
                                            else {
                                                for (suffix in listOf("-wal", "-shm", "-journal")) {
                                                    val sidecar = folder.resolve(file.fileName.toString() + suffix)
                                                    try { checked(sidecar, false) } catch (_: java.nio.file.NoSuchFileException) { }
                                                }
                                                readDatabase(file, obs, mcs, ::guard)
                                            }
                                        } catch (e: Budget) { throw e } catch (_: Exception) { obs.errors++ }
                                    }
                                }
                            } catch (_: java.nio.file.NoSuchFileException) { } // Never create guest storage.
                        }
                    } catch (e: Budget) { status = "budget"; deadline = true }
                    catch (_: java.nio.file.NoSuchFileException) { status = "missing" }
                    catch (_: Exception) { status = "unavailable"; obs.errors++ }
                    out.append("checkin_profile=P$profiles source=$label status=$status").append(obs.report())
                    if (deadline) throw Budget()
                }
            }
        } catch (_: Budget) { deadline = true } catch (_: Exception) { skipped++ }
        return out.append("checkin_probe_v2 profiles=$profiles skipped=$skipped capped=${if (capped) 1 else 0}")
            .append(" deadline_hit=${if (deadline) 1 else 0}\n").toString()
    }

    private fun readPreferences(file: Path, obs: Observation, mcs: Boolean, guard: () -> Unit) {
        if (Files.size(file) > MAX_FILE_BYTES) { obs.capped++; return }
        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (buffer.size() <= MAX_FILE_BYTES) {
                guard(); val count = input.read(chunk); if (count < 0) break
                buffer.write(chunk, 0, count)
            }
            buffer.toByteArray()
        }
        if (bytes.size > MAX_FILE_BYTES) { obs.capped++; return }
        val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        // Reject DTDs/entities/CDATA before parsing, including non-UTF8 encodings.
        require(!text.contains("<!") && !text.contains('\u0000'))
        var key: String? = null
        var scalar: String? = null
        var depth = 0
        var rows = 0
        val value = StringBuilder()
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, name: String?, attrs: Attributes) {
                guard(); depth++; require(depth <= 3)
                if (depth == 1) require(name == "map")
                if (depth == 2 && name in setOf("string", "long", "int", "boolean", "float")) {
                    if (++rows > MAX_ROWS) throw Budget()
                    key = attrs.getValue("name")?.takeIf { it.length <= 80 }
                    scalar = if (key?.lowercase(Locale.ROOT) in aliases) attrs.getValue("value")?.takeIf { it.length <= 80 } else null
                    value.setLength(0)
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                guard()
                if (key?.lowercase(Locale.ROOT) in aliases && value.length < 81) value.append(ch, start, minOf(length, 81 - value.length))
            }
            override fun endElement(uri: String?, local: String?, name: String?) {
                if (depth == 2) {
                    key?.let { obs.accept(it, scalar ?: value.toString(), mcs) }; key = null; scalar = null
                }
                depth--
            }
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw IllegalArgumentException()
            override fun error(e: org.xml.sax.SAXParseException) { throw e }
            override fun fatalError(e: org.xml.sax.SAXParseException) { throw e }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(java.io.StringReader(text)), handler)
        obs.parsed++
    }

    private fun readDatabase(file: Path, obs: Observation, mcs: Boolean, guard: () -> Unit) {
        val signal = CancellationSignal()
        val alarm = timer.schedule({ signal.cancel() }, 100, TimeUnit.MILLISECONDS)
        try {
            SQLiteDatabase.openDatabase(file.toString(), null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                DatabaseErrorHandler { throw SQLiteDatabaseCorruptException() }).use { db ->
                guard(); require(db.isReadOnly); obs.opened++
                val parsedBefore = obs.parsed
                db.rawQuery("PRAGMA busy_timeout=0", null, signal).use { it.moveToFirst() }
                db.rawQuery("PRAGMA query_only=ON", null, signal).use { it.moveToFirst() }
                db.rawQuery("PRAGMA query_only", null, signal).use { require(it.moveToFirst() && it.getLong(0) == 1L) }
                // Fixed schema candidates only; never interpolate guest identifiers into SQL.
                for (table in listOf("main", "gservices", "checkin", "settings")) {
                    guard()
                    for (keyColumn in listOf("name", "key")) {
                        guard()
                        try {
                            val keys = aliases.keys.toTypedArray()
                            val sql = "SELECT $keyColumn, CASE WHEN length(CAST(value AS BLOB)) <= 80 THEN CAST(value AS TEXT) ELSE NULL END" +
                                " FROM \"$table\" WHERE LOWER($keyColumn) IN (${keys.joinToString(",") { "?" }}) LIMIT 257"
                            db.rawQuery(sql, keys, signal).use { cursor ->
                                var count = 0
                                while (cursor.moveToNext()) {
                                    guard()
                                    if (count++ >= MAX_ROWS) { obs.capped++; break }
                                    obs.accept(cursor.getString(0), if (cursor.isNull(1)) null else cursor.getString(1), mcs)
                                }
                            }
                            obs.parsed++
                            break
                        } catch (e: Budget) { throw e }
                        catch (_: android.database.sqlite.SQLiteException) { if (signal.isCanceled) throw Budget() }
                    }
                }
                if (obs.parsed == parsedBefore) obs.schemaMiss++
            }
        } finally { alarm.cancel(false) }
    }
    private class Budget : RuntimeException()
    private class UnsafePath : RuntimeException()
}
