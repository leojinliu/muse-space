package top.niunaijun.blackboxa.view.main

import android.app.ApplicationExitInfo
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.ShareLaunch
import top.niunaijun.blackbox.core.system.notification.NotificationChecks
import top.niunaijun.blackboxa.BuildConfig
import top.niunaijun.blackboxa.app.AppManager

@RequiresApi(34)
internal object DiagnosticSync {
    const val TITLE = "Muse Space diagnostics"
    const val FILE = "Muse-Space-diagnostics.txt"
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private const val PERIOD = 15L * 60 * 1000
    private val lock = Any()
    private const val MAX_REPORT_BYTES = 192 * 1024 // Includes the independent 44k attach/upstream probe reservation.

    // 1.5.0: never fail export with too_large because
    // our own diagnostics grew (1.4.9 candidate names
    // pushed a 78 KiB report over the limit and
    // nothing reached Drive). Fit the report to the
    // byte limit instead: the Presence candidates
    // section is preserved whole (it is the current
    // diagnostic target), prefix/suffix keep as much
    // as fits, and the omission is stated in-band so
    // a truncated report never reads as complete.
    private fun utf8Size(text: String) =
        text.toByteArray(Charsets.UTF_8).size

    private fun takeBytes(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (utf8Size(text) <= maxBytes) return text
        var end = minOf(text.length, maxBytes)
        while (end > 0 && utf8Size(text.substring(0, end)) > maxBytes) {
            end = (end * 9) / 10
        }
        val line = text.lastIndexOf('\n', end)
        if (line > end / 2) end = line
        return text.substring(0, end)
    }

    // Preserve complete rows from the current process first. Labels restart
    // between blocks, and the reset filter must run before this reorder.
    private fun recentShortcuts(history: String): String {
        val separator = "Current process\n"
        if (!history.contains(separator)) return history
        val current = history.substringAfter(separator)
        val previous = history.substringBefore(separator).removePrefix("Earlier process\n")
        return buildString {
            var left = 6144
            for ((name, rows) in listOf("Current process" to current, "Earlier process" to previous)) {
                if (rows.isBlank()) continue
                append(name).append('\n')
                for (line in rows.lines().asReversed()) {
                    if (line.isBlank()) continue
                    left -= utf8Size(line) + 1
                    if (left < 0) {
                        append("[older shortcut rows omitted]")
                        return@buildString
                    }
                    append(line).append('\n')
                }
            }
        }.trimEnd()
    }

    private fun fitReport(text: String, reserveBytes: Int = 0): String {
        val maxBytes = MAX_REPORT_BYTES - reserveBytes
        if (utf8Size(text) <= maxBytes) return text
        val marker = "\n[diagnostics truncated to fit export limit" +
            "; lower-priority sections omitted]\n"
        val start = text.indexOf("\nPresence candidates")
        if (start < 0) {
            return takeBytes(text, maxBytes - utf8Size(marker)) +
                marker
        }
        val sectionStart = start + 1
        var sectionEnd = text.length
        for (endMark in listOf("\n\nMuse source", "\nMuse source",
                "\n\nShare ·")) {
            val idx = text.indexOf(endMark, sectionStart)
            if (idx >= 0 && idx < sectionEnd) sectionEnd = idx
        }
        val section = takeBytes(
            text.substring(sectionStart, sectionEnd),
            // Includes cumulative lifecycle sample/dispatch counts at saturation.
            NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES + 1024)
        val prefix = text.substring(0, start)
        val suffix = text.substring(sectionEnd)
        val budget = maxBytes - utf8Size(section) -
            2 * utf8Size(marker) - 2
        // The inventory has its own reservation; retain the report identity too.
        val suffixReserve = minOf(utf8Size(suffix), 16000,
            maxOf(0, budget - minOf(utf8Size(prefix), 8192)))
        val prefixTaken = takeBytes(prefix,
            maxOf(0, budget - suffixReserve))
        val suffixTaken = takeBytes(suffix,
            maxOf(0, budget - utf8Size(prefixTaken)))
        var fitted = prefixTaken + marker + section + "\n" +
            suffixTaken + marker
        while (utf8Size(fitted) > maxBytes &&
                suffixTaken.isNotEmpty()) {
            fitted = takeBytes(fitted, maxBytes)
        }
        return fitted
    }

    enum class Issue(val message: String, val reconnect: Boolean = false) {
        destination("No export file is connected. Set up Auto export again."),
        permission("Write access was lost. Reconnect the original file.", true),
        missing("The provider could not find or open the file. Check that it is still available.", true),
        offline("The file provider is unavailable. Try again when it is online.", true),
        stale("The file still contains different data. Check the selected file and its sync status. No second write was sent.", true),
        unreadable("The provider accepted the write but could not read it back. Cloud delivery is unknown.", true),
        unverified("Write sent without read access. Reconnect the original file to verify future updates.", true),
        unsupported("This provider cannot replace the file. Use Copy or set up a different file."),
        incomplete("The provider failed while saving. The file may be incomplete. Try Copy.", true),
        too_large("The report exceeds the file size limit. Use Copy."),
        wrong_file("This is a different file. Nothing was written. Select the original file.", true),
        scheduler("The background job could not be scheduled. Check Auto export."),
        unexpected("The report could not be prepared. Try Copy.")
    }

    private class ExportFailure(val issue: Issue) : Exception()
    private fun failed(ctx: Context) = File(ctx.noBackupFilesDir,"diagnostics-write-failed")
    private fun lastIssue(ctx: Context): Issue? = runCatching {
        val f = failed(ctx)
        if (!f.exists()) return null
        if (f.length() !in 1L..32L) return Issue.unexpected
        Issue.valueOf(f.readText())
    }.getOrNull()

    private fun marker(ctx: Context) = File(ctx.noBackupFilesDir,"diagnostics-last-write")
    private fun stamp(time: Long) = if (time > 0L) java.time.Instant.ofEpochMilli(time).toString() else "unknown"
    // Cross-process event journals are owned by their writers. A durable
    // cutoff also excludes older queued events flushed after the reset.
    private fun cutoff(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir,"diagnostics-since"))
    private fun since(ctx: Context): Long = try {
        cutoff(ctx).openRead().use { input ->
            java.io.DataInputStream(input).readLong().also { require(it > 0 && input.read() == -1) }
        }
    } catch (_: java.io.FileNotFoundException) { 0L }

    fun clearHistory(ctx: Context) = synchronized(lock) {
        val file = cutoff(ctx)
        val time = System.currentTimeMillis()
        val out = file.startWrite()
        try {
            java.io.DataOutputStream(out).writeLong(time)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(since(ctx) == time)
    }

    private fun afterReset(text: String, time: Long): String {
        if (time == 0L) return text
        return text.lineSequence().filter { line ->
            val value = if (line.startsWith("Last ") && line.contains("(any profile) "))
                line.substringAfter("(any profile) ") else line.substringBefore(' ')
            if (value.length < 11 || value[10] != 'T' || !value.first().isDigit()) true
            else runCatching { java.time.Instant.parse(value).toEpochMilli() > time }.getOrDefault(false)
        }.joinToString("\n").trimEnd()
    }

    // Host-only, on the existing export worker. A guest slot can be reused
    // by Muse or Play services. Never infer an F/S/P label from its number.
    // No PID, process name, description, trace, payload or raw status.
    @Suppress("DEPRECATION")
    private val exitTag = Regex(
        "MS15/([0-9]|[1-4][0-9])/(muse_main|muse_child|gms_main|gms_persistent|gms_unstable|gms_child|play_store|gsf|other_guest)/" +
            "([0-9a-f]{6})/(J[0-9a-f]{16}P[1-9][0-9]{0,5})/([0-9]{1,13})")
    private val linkedRow = Regex(
        """(\S{20,30})  (F[1-9][0-9]? S[1-9][0-9]?) (death_visible|death_background|death_restoring|death_loading|death_unknown|death_home_hint|death_destination_unknown|root_binder_died|guest_died|activity_resumed|activity_restored|activity_created|activity_stopped|activity_lost|back_parked|back_yielded|root_ended|page_check|home_visible_hint)(?: T[1-9][0-9]{0,5}(?: [+][0-9]{1,6}ms)?)? (J[0-9a-f]{16}P[1-9][0-9]{0,5})""")

    // Join only by a process lifetime, never by wall time or an ordinal alone.
    // Keep host epochs separate even if the guest survived a host restart.
    private fun window(history: String, link: String, at: Long, cutoff: Long): String {
        var block = ""
        val nearby = mutableListOf<Pair<Long,String>>()
        for (line in history.lineSequence()) {
            if (line == "Current process") { block = "cur"; continue }
            if (line == "Earlier process") { block = "prev"; continue }
            if (block.isEmpty() || line.length > 160 || !line.endsWith(link)) continue
            val (time, icon, event, key) = linkedRow.matchEntire(line)?.destructured ?: continue
            if (key != link) continue
            val t = runCatching { java.time.Instant.parse(time).toEpochMilli() }.getOrNull() ?: continue
            if (t <= cutoff || t !in (at-30000)..(at+30000)) continue
            nearby.add(t-at to "$block/${icon.replace(' ','/')}/$event")
        }
        if (nearby.isEmpty()) return " space30=unknown"
        val selected = nearby.sortedWith(compareBy<Pair<Long,String>>(
            { if ("/death_" in it.second) 0 else 1 }, { kotlin.math.abs(it.first) }
        )).take(6).sortedBy { it.first }
        return " space30=" + selected.joinToString(",") { "${it.second}@${it.first}ms" } +
            if (selected.size < nearby.size) ",more" else ""
    }

    // No free-form description or trace leaves this classifier. A missing
    // description is common on OEM builds. Never infer a timeout from duration.
    private fun anrKind(row: ApplicationExitInfo): String = runCatching {
        val description = row.description?.take(256)?.trimStart()?.lowercase(java.util.Locale.ROOT)
            ?.removePrefix("anr in ")?.removePrefix("anr: ") ?: return@runCatching "unknown"
        val text = description.substringAfter("\nreason: ").removePrefix("reason: ")
        when {
            text.startsWith("input dispatching timed out") -> "input"
            text.startsWith("executing service ") || text.startsWith("timeout executing service ") -> "service"
            text.startsWith("broadcast of intent") || text.startsWith("broadcast timeout") -> "broadcast"
            text.startsWith("contentprovider not responding") || text.startsWith("content provider not responding") -> "provider"
            text.startsWith("no response to onstartjob") || text.startsWith("no response to onstopjob") -> "job"
            else -> "unknown"
        }
    }.getOrDefault("unknown")

    private fun owner(row: ApplicationExitInfo, slot: String, updated: Long,
                      since: Long, shortcuts: String): String = runCatching {
        val raw = row.processStateSummary ?: return@runCatching " owner=unknown"
        require(raw.size in 1..128 && raw.all { it.toInt() in 33..126 })
        val (index, role, profile, link, start) =
            requireNotNull(exitTag.matchEntire(String(raw, Charsets.US_ASCII))).destructured
        require(index == slot && start.toLong() in updated..row.timestamp)
        require(row.realUid == android.os.Process.myUid())
        " owner=$role profile=$profile $link" +
            if (role == "muse_main") window(shortcuts,link,row.timestamp,maxOf(updated,since)) else ""
    }.getOrDefault(" owner=unknown")

    // Android may omit the trace or include unrelated processes. Only a
    // validated GMS main exit may reach here. A sample is not a timeout reason.
    private val samples = ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS, ArrayBlockingQueue(1)) { task ->
        Thread(task, "ExitSample").apply { isDaemon = true }
    }

    private fun sampleMain(row: ApplicationExitInfo): String {
        val pid = row.pid
        if (pid <= 0) return "unavailable"
        val input = row.traceInputStream ?: return "unavailable"
        val bytes = ByteArray(64 * 1024)
        try {
            var length = 0
            input.use {
                while (length < bytes.size && !Thread.currentThread().isInterrupted) {
                    val n = it.read(bytes, length, bytes.size - length)
                    if (n <= 0) break
                    length += n
                }
            }
            var section = false
            var command = false
            var main = false
            var wait = "unknown"
            var path = "other"
            // Do not interpret a truncated final line, thread names, free-form
            // subject, lock owner, stack arguments or exception messages.
            val text = String(bytes, 0, length, Charsets.UTF_8)
            for (raw in text.take(text.lastIndexOf('\n').coerceAtLeast(0)).lineSequence()) {
                val line = raw.trim()
                if (line.startsWith("----- pid ") || line.startsWith("----- end ")) {
                    if (main) break
                    section = line.startsWith("----- pid $pid at ")
                    command = false
                } else if (section && line.startsWith("Cmd line: ")) {
                    command = line == "Cmd line: " + row.processName || line == "Cmd line: com.google.android.gms"
                } else if (section && command && line.startsWith('"')) {
                    if (main) break
                    main = line.startsWith("\"main\" ") && Regex("""\btid=1\b""").containsMatchIn(line)
                } else if (main) {
                    if (line.isEmpty()) break
                    if (wait == "unknown") wait = when {
                        line.startsWith("- waiting to lock ") || line.startsWith("- waiting to re-lock ") -> "monitor"
                        line.startsWith("at android.os.BinderProxy.transact") -> "binder"
                        line.startsWith("at android.os.MessageQueue.nativePollOnce(") -> "poll"
                        line.startsWith("at java.lang.Object.wait(") -> "object_wait"
                        else -> wait
                    }
                    if (path == "other") path = when {
                        line.startsWith("at android.app.ActivityThread.handleReceiver(") ||
                            line.startsWith("at android.app.LoadedApk" + '$' + "ReceiverDispatcher") ||
                            line.startsWith("at top.niunaijun.blackbox.app.BActivityThread.scheduleReceiver") ||
                            line.startsWith("at top.niunaijun.blackbox.app.BActivityThread.lambda\$scheduleReceiver\$") -> "receiver"
                        line.startsWith("at android.app.ActivityThread.handleCreateService(") ||
                            line.startsWith("at android.app.ActivityThread.handleServiceArgs(") ||
                            line.startsWith("at android.app.ActivityThread.handleBindService(") -> "service"
                        line.startsWith("at android.app.ActivityThread.handleBindApplication(") ||
                            line.startsWith("at top.niunaijun.blackbox.app.BActivityThread.handleBindApplication(") -> "bind_app"
                        line.startsWith("at android.content.ContentResolver.") -> "provider"
                        else -> path
                    }
                }
            }
            return if (main) wait + " main_path=" + path else "unavailable"
        } finally {
            bytes.fill(0)
        }
    }

    // One handoff slot covers the gap between completing a Future and the
    // worker becoming idle. Even a stuck system trace descriptor
    // cannot tie up the exporter or spawn more workers on the next export.
    private fun boundedSample(row: ApplicationExitInfo, deadline: Long): String {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) return "skipped"
        return runCatching {
            val task = samples.submit<String> { sampleMain(row) }
            try {
                task.get(remaining, TimeUnit.NANOSECONDS)
            } finally {
                if (task.cancel(true)) samples.purge()
            }
        }.getOrDefault("unavailable")
    }

    private fun processExits(ctx: Context, since: Long, shortcuts: String): String = runCatching {
        val pkg = ctx.packageName
        val updated = ctx.packageManager.getPackageInfo(pkg, 0).lastUpdateTime
        val now = System.currentTimeMillis()
        require(updated in 1L..now)
        val am = requireNotNull(ctx.getSystemService(android.app.ActivityManager::class.java))
        val guest = Regex(Regex.escape(pkg) + ":p[0-9]+")
        var budget = 8
        var deadline = 0L
        val rows = am.getHistoricalProcessExitReasons(pkg, 0, 64).sortedByDescending { it.timestamp }.mapNotNull { row ->
            val at = row.timestamp
            if (at <= maxOf(updated, since) || at > now) return@mapNotNull null
            val name = row.processName ?: return@mapNotNull null
            val role = when (name) {
                pkg -> "host"
                "$pkg:black" -> "host_service"
                else -> if (guest.matches(name)) "guest_slot" else return@mapNotNull null
            }
            val reason = when (row.reason) {
                ApplicationExitInfo.REASON_CRASH -> "exit_crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "exit_native"
                ApplicationExitInfo.REASON_ANR -> "exit_anr"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "exit_memory"
                ApplicationExitInfo.REASON_SIGNALED -> when (row.status) {
                    6 -> "exit_signal_abort"
                    9 -> "exit_signal_kill"
                    11 -> "exit_signal_segv"
                    else -> "exit_signal"
                }
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "exit_user"
                ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
                ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "exit_dependency"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "exit_init"
                ApplicationExitInfo.REASON_FREEZER -> "exit_freezer"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "exit_resource"
                ApplicationExitInfo.REASON_UNKNOWN -> "exit_unknown"
                else -> "exit_other"
            }
            val important = role != "guest_slot" || reason in listOf("exit_crash", "exit_native", "exit_anr")
            val identity = if (role == "guest_slot" && (important || reason == "exit_memory" ||
                reason.startsWith("exit_signal") || reason == "exit_dependency"))
                owner(row,name.substringAfterLast(":p"),updated,since,shortcuts) else ""
            val kind = if (reason == "exit_anr") " anr=" + anrKind(row) else ""
            val importance = if (important) runCatching {
                " state=" + when (row.importance) {
                    in 1..100 -> "foreground"
                    in 101..200 -> "visible"
                    in 201..399 -> "background"
                    in 400..999 -> "cached"
                    else -> "unknown"
                }
            }.getOrDefault(" state=unknown") else ""
            val sample = if (reason == "exit_anr" && identity.startsWith(" owner=gms_main ") && budget-- > 0) {
                if (deadline == 0L) deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300)
                " main_sample=" + boundedSample(row, deadline)
            } else ""
            Triple(at, important, "${stamp(at)}  $role $reason$identity$kind$importance$sample")
        }.sortedByDescending { it.first }
        // Reserve room for failures even after a burst of routine slot exits.
        val latest = rows.sortedByDescending { it.second }.take(16).sortedByDescending { it.first }
        if (latest.isEmpty()) "No matching exit records"
        else latest.joinToString("\n") { it.third } + if (rows.size > latest.size) "\n[exit list shortened]" else ""
    }.getOrDefault("Exit history unavailable")

    fun report(ctx: Context): String = synchronized(lock) { report(ctx,"preview") }
    private fun report(ctx: Context, reason: String): String {
        fun flag(check: () -> Boolean) = runCatching { if (check()) "on" else "off" }.getOrDefault("unknown")
        val enabled = flag { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }
        val daemon = flag { AppManager.mBlackBoxLoader.daemonEnable() }
        // Host settings at export time only. Do not infer delivery or the
        // state of a particular profile at the time a reply was expected.
        val restricted = flag { requireNotNull(ctx.getSystemService(android.app.ActivityManager::class.java)).isBackgroundRestricted }
        val idle = flag { requireNotNull(ctx.getSystemService(android.os.PowerManager::class.java)).isDeviceIdleMode }
        val power = flag { requireNotNull(ctx.getSystemService(android.os.PowerManager::class.java)).isPowerSaveMode }
        val interactive = flag { requireNotNull(ctx.getSystemService(android.os.PowerManager::class.java)).isInteractive }
        val exempt = flag { requireNotNull(ctx.getSystemService(android.os.PowerManager::class.java)).isIgnoringBatteryOptimizations(ctx.packageName) }
        val battery = runCatching {
            val intent = requireNotNull(ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)))
            val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val percent = if (level >= 0 && scale > 0) "${level * 100 / scale}%" else "unknown"
            val charging = when (status) {
                android.os.BatteryManager.BATTERY_STATUS_CHARGING, android.os.BatteryManager.BATTERY_STATUS_FULL -> "on"
                android.os.BatteryManager.BATTERY_STATUS_DISCHARGING, android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "off"
                else -> "unknown"
            }
            "$percent · charging $charging"
        }.getOrDefault("unknown · charging unknown")
        val data = runCatching {
            val cm = requireNotNull(ctx.getSystemService(android.net.ConnectivityManager::class.java))
            when (cm.restrictBackgroundStatus) {
                android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "restricted"
                android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "exempt"
                android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED -> "off"
                else -> "unknown"
            }
        }.getOrDefault("unknown")
        val time = since(ctx)
        val reset = if (time == 0L) "" else "Events since ${stamp(time)}\n"
        val problem = if (reason == "preview") lastIssue(ctx)?.let {
            "Last export error ${it.name} ${stamp(failed(ctx).lastModified())}\n"
        }.orEmpty() else ""
        val shortcuts = runCatching { afterReset(SpaceSessions.reportForHelp(),time) }.getOrDefault("Unavailable")
        val share = runCatching { afterReset(ShareLaunch.diagnostics(ctx),time) }.getOrDefault("")
        val notifications = runCatching { afterReset(NotificationChecks.diagnostics(ctx),time) }.getOrDefault("Unavailable")
        val registration = runCatching { NotificationChecks.Registration.report(ctx,time) }.getOrDefault("Unavailable")
        // Fresh host metadata/JSON structure only, with a separate reservation so export fitting
        // cannot discard the probe or consume the protected presence section.
        val guestFiles = GuestFilesInventory.report()
        val offlineDb = OfflineDatabaseProbe.report()
        val offlinePoll = OfflineMessagePoller.report()
        val checkin = CheckinProbe.report() + NotificationChecks.checkinProbeCounters(ctx)
        val body = fitReport("$TITLE · ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "Android API ${android.os.Build.VERSION.SDK_INT} · UTC · $reason\n" +
            "Generated ${stamp(System.currentTimeMillis())}\n" +
            reset + "Destination ${destination(target(ctx))}\n" +
            "Previous file write ${stamp(marker(ctx).lastModified())}\n" +
            "Previous local check ${if (verified(ctx).exists()) "matched" else "unverified"} · cloud delivery unknown\n$problem\n" +
            "Android exit history · since update/reset · bounded · guest_slot may include GMS\n" +
            "exit_link_v1915 J service epoch + P process · space30 ±30s relative to exit · hints only\n" +
            processExits(ctx, time, shortcuts) + "\n\n" +
            "Shortcuts · newest first · F profile · S icon · T attempt · reset per process\n" +
            "Labels follow first use, not desktop order. Idle row and visible Home are hints only.\n" +
            recentShortcuts(shortcuts) + "\n\n" +
            "Registration · per profile\n$registration\n\n" +
            "Notifications · newest first\nP process · N request · labels reset on service restart\nSystem $enabled · Daemon setting $daemon\n" +
            "Host at export · background restricted $restricted · device idle $idle · power save mode $power · interactive $interactive · battery $battery · battery optimization exempt $exempt · data saver $data\n$notifications" +
            (if (share.isEmpty()) "" else "\n\nShare · oldest first · P process · A attempt\n$share"),
            utf8Size(guestFiles) + 2 + utf8Size(offlineDb) + 2 + utf8Size(offlinePoll) + 2 + utf8Size(checkin) + 2)
        return body + "\n\n" + guestFiles + "\n\n" + offlineDb + "\n\n" + offlinePoll + "\n\n" + checkin
    }

    // The selected URI stays in no-backup storage. Neither URI nor credentials
    // are part of a diagnostic report, a scheduled job or a log message.
    private fun pointer(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir,"diagnostics-destination"))
    private fun target(ctx: Context): Uri? = runCatching {
        val f = pointer(ctx)
        f.openRead().use { input ->
            val value = java.io.DataInputStream(input).readUTF()
            require(input.read() == -1)
            // A temporarily unavailable provider must not appear as opt-out.
            // This private pointer is created only after the picker, document
            // validation and a successful write. Recheck the grant before use.
            Uri.parse(value).takeIf { it.scheme == "content" }
        }
    }.getOrNull()
    private fun granted(ctx: Context, uri: Uri) =
        ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
    private fun readable(ctx: Context, uri: Uri) =
        ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    private fun ownsRead(ctx: Context) = File(ctx.noBackupFilesDir,"diagnostics-own-read")
    // Only from a system picker result for this exact document. Never persist
    // an unrelated URI, silently request more access on upgrade or release a
    // pre-existing read permission owned by a different feature.
    private fun connect(ctx: Context, uri: Uri) {
        ctx.contentResolver.takePersistableUriPermission(uri,WRITE)
        if (!granted(ctx,uri)) throw ExportFailure(Issue.permission)
        if (!readable(ctx,uri)) {
            val marker = ownsRead(ctx)
            runCatching {
                marker.writeText("1")
                ctx.contentResolver.takePersistableUriPermission(uri,READ)
            }.onFailure { marker.delete() }
        }
    }
    private fun disconnect(ctx: Context, uri: Uri) {
        val marker = ownsRead(ctx)
        val mask = (if (granted(ctx,uri)) WRITE else 0) or
            (if (marker.exists() && readable(ctx,uri)) READ else 0)
        if (mask != 0) ctx.contentResolver.releasePersistableUriPermission(uri,mask)
        marker.delete()
    }

    private fun scheduler(ctx: Context) =
        requireNotNull(ctx.getSystemService(JobScheduler::class.java)).forNamespace("muse-diagnostics")
    fun enabled(ctx: Context) = target(ctx) != null

    @Volatile private var latestDelivery: List<String>? = null
    private fun deliveryFile(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "diagnostics-delivery"))
    private fun delivery(ctx: Context): List<String>? = latestDelivery ?: runCatching {
        deliveryFile(ctx).openRead().use { input ->
            val row = java.io.DataInputStream(input).readUTF().split(',')
            require(row.size in 4..5 && input.read() == -1)
            NasDiagnostics.Category.valueOf(row[0])
            require(row[1] in listOf("Drive", "device", "provider", "unset"))
            require(row[2] in listOf("not_attempted", "checked", "unverified") || Issue.values().any { it.name == row[2] })
            require(row[3] in listOf("0", "1"))
            require(row.getOrNull(4).isNullOrEmpty() || row[4].toIntOrNull() != null)
            row
        }
    }.getOrNull()

    private fun recordDelivery(ctx: Context, nas: NasDiagnostics.Result, uri: Uri?, result: String, retained: Boolean) {
        // Fixed categories and HTTP status only; no URL, credentials, provider text or exception message.
        val row = listOf(nas.category.name, destination(uri), result, if (retained) "1" else "0",
            nas.httpStatus?.toString() ?: "")
        latestDelivery = row // UI stays accurate even if persisting status fails.
        runCatching {
            val file = deliveryFile(ctx)
            val out = file.startWrite()
            try {
                java.io.DataOutputStream(out).writeUTF(row.joinToString(","))
                file.finishWrite(out)
            } catch (e: Exception) { file.failWrite(out); throw e }
        }
    }

    fun deliveryMessage(ctx: Context): String {
        val row = delivery(ctx) ?: return "尚无上传结果"
        val local = if (row[3] == "1") " · 诊断副本已保留在本机" else ""
        val httpStatus = row.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
        return if (row[0] == "success") "NAS：上传成功（服务器已接受）$local"
        else "NAS：${row[0]}$httpStatus → ${if (row[1] == "unset") "Drive" else row[1]}：" + when (row[2]) {
            "checked" -> "本机文件核对成功，云端同步未确认"
            "unverified" -> "已写入，未核对"
            "destination" -> "未连接文件，请设置 Auto export / Drive 回退文件"
            else -> row[2]
        } + local
    }
    // Classify the SAF destination without exporting the authority, path or document ID.
    private fun destination(uri: Uri?) = when (uri?.authority) {
        "com.google.android.apps.docs.storage", "com.google.android.apps.docs.storage.legacy" -> "Drive"
        "com.android.providers.downloads.documents", "com.android.externalstorage.documents",
        "com.android.providers.media.documents" -> "device"
        null -> "unset"
        else -> "provider"
    }

    fun checkedMessage(ctx: Context) = if (delivery(ctx) != null) deliveryMessage(ctx) else when (destination(target(ctx))) {
        "device" -> "Local file updated. Drive needs a separate sync."
        "Drive" -> "Drive file checked on this device. Upload not confirmed."
        else -> "File checked on this device. Cloud delivery unknown."
    }

    fun status(ctx: Context): String = runCatching {
        val last = delivery(ctx)?.let { deliveryMessage(ctx) + "\n" } ?: ""
        val preferred = if (NasDiagnostics.configured(ctx)) "NAS 优先 · " else "NAS 未配置 · "
        val uri = target(ctx) ?: return last + preferred + "Auto export off"
        if ((!granted(ctx,uri) && !NasDiagnostics.configured(ctx)) || scheduler(ctx).getPendingJob(1) == null) return last + preferred + "Auto export needs setup"
        last + preferred + (lastIssue(ctx)?.message ?: if (readable(ctx,uri) && verified(ctx).exists())
            "Auto export on · " + checkedMessage(ctx)
        else "Auto export on · file not verified. Reconnect to check updates.")
    }.getOrDefault("Export status unavailable")

    private fun verified(ctx: Context) = File(ctx.noBackupFilesDir,"diagnostics-verified")
    fun confirmation(ctx: Context): Issue? =
        if (delivery(ctx)?.get(0) == "success" || verified(ctx).exists()) null else Issue.unverified

    // Open a fresh descriptor after close. Compare the exact UTF-8 stream and
    // EOF, including when replacing a longer report. No provider data is logged.
    private fun verify(ctx: Context, uri: Uri, expected: ByteArray, cancelled: () -> Boolean) {
        var mismatch = false
        for (delay in longArrayOf(0L,300L,900L)) {
            if (cancelled()) throw ExportFailure(Issue.destination)
            if (delay > 0) Thread.sleep(delay)
            if (cancelled()) throw ExportFailure(Issue.destination)
            try {
                val input = ctx.contentResolver.openInputStream(uri) ?: continue
                val same = input.buffered().use { stream ->
                    for (b in expected) if (stream.read() != (b.toInt() and 255)) return@use false
                    stream.read() == -1
                }
                if (same) return
                mismatch = true
            } catch (_: java.io.IOException) {
                // Some providers make the closed file visible asynchronously.
            } catch (_: SecurityException) { break }
              catch (_: RuntimeException) { break }
        }
        throw ExportFailure(if (mismatch) Issue.stale else Issue.unreadable)
    }

    private fun write(ctx: Context, uri: Uri, reason: String, cancelled: () -> Boolean = { false },
        bytes: ByteArray = report(ctx,reason).toByteArray(Charsets.UTF_8)) {
        if (!granted(ctx,uri)) throw ExportFailure(Issue.permission)
        val canRead = readable(ctx,uri)
        // fitReport bounds the report; this stays as a guard.
        if (bytes.size !in 1..MAX_REPORT_BYTES) throw ExportFailure(Issue.too_large)
        // Drive can expose a locally cached, seekable descriptor. Request a
        // truncating upload stream first, then verify through a separate read.
        // Only negotiate modes before a stream has been returned.
        fun open(mode: String, fallback: Boolean): java.io.OutputStream? = try {
            if (cancelled()) throw ExportFailure(Issue.destination)
            ctx.contentResolver.openOutputStream(uri,mode)
        } catch (_: java.io.FileNotFoundException) {
            if (fallback) null else throw ExportFailure(Issue.missing)
        } catch (_: java.io.IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            if (fallback) null else throw ExportFailure(Issue.unsupported)
        } catch (_: IllegalArgumentException) {
            if (fallback) null else throw ExportFailure(Issue.unsupported)
        }
        verified(ctx).delete()
        val drive = destination(uri) == "Drive"
        val stream = open(if (!canRead || drive) "wt" else "rwt",true) ?: run {
            if (!granted(ctx,uri)) throw ExportFailure(Issue.permission)
            open(if (canRead && drive) "rwt" else "wt",false) ?: throw ExportFailure(Issue.offline)
        }
        try {
            stream.use { it.write(bytes); it.flush() }
        } catch (e: SecurityException) { throw e }
        catch (_: Exception) { throw ExportFailure(Issue.incomplete) }
        if (canRead) {
            if (drive && !cancelled()) {
                // A provider can decline refresh. Neither its response nor a
                // successful local comparison is an acknowledgement from Drive.
                runCatching { ctx.contentResolver.refresh(uri,null,null) }
            }
            verify(ctx,uri,bytes,cancelled)
            verified(ctx).writeText("1")
        }
        marker(ctx).outputStream().use { it.write(1) }
    }

    private fun schedule(ctx: Context) {
        val job = JobInfo.Builder(1,ComponentName(ctx,DiagnosticJob::class.java))
            .setPeriodic(PERIOD).setPersisted(true).build()
        if (scheduler(ctx).schedule(job) != JobScheduler.RESULT_SUCCESS) throw ExportFailure(Issue.scheduler)
    }

    fun enable(ctx: Context, uri: Uri) = synchronized(lock) {
        require(uri.scheme == "content" && DocumentsContract.isDocumentUri(ctx,uri))
        require(target(ctx) == null && !granted(ctx,uri))
        ownsRead(ctx).delete()
        try {
            connect(ctx,uri)
            marker(ctx).delete()
            deliveryFile(ctx).delete()
            latestDelivery = null
            val file = pointer(ctx)
            val stream = file.startWrite()
            try {
                java.io.DataOutputStream(stream).writeUTF(uri.toString())
                file.finishWrite(stream)
            } catch (e: Exception) { file.failWrite(stream); throw e }
            refresh(ctx,"setup",{ false })?.let { throw ExportFailure(it) }
            schedule(ctx)
            failed(ctx).delete()
            Unit
        } catch (e: Exception) {
            marker(ctx).delete()
            pointer(ctx).delete()
            verified(ctx).delete()
            runCatching { disconnect(ctx,uri) }
            throw e
        }
    }

    fun disable(ctx: Context) = synchronized(lock) {
        val uri = target(ctx)
        pointer(ctx).delete()
        check(target(ctx) == null)
        marker(ctx).delete()
        failed(ctx).delete()
        scheduler(ctx).cancel(1)
        verified(ctx).delete()
        if (uri != null) disconnect(ctx,uri)
    }

    // Repair only an existing opt-in. Reopening the host does not postpone
    // an intact periodic job. Throttle failures even across process restarts.
    fun maintain(ctx: Context) {
        runCatching {
            synchronized(lock) {
                val uri = target(ctx) ?: return
                if (!granted(ctx,uri) && !NasDiagnostics.configured(ctx)) return
                if (scheduler(ctx).getPendingJob(1) == null) schedule(ctx)
                val last = maxOf(marker(ctx).lastModified(),failed(ctx).lastModified())
                if (System.currentTimeMillis() - last !in 0 until PERIOD) {
                    refresh(ctx,"catch-up",{ false })
                }
            }
        }.onFailure { runCatching { failed(ctx).writeText(Issue.scheduler.name) } }
    }

    fun update(ctx: Context, cancelled: () -> Boolean) = refresh(ctx,"scheduled",cancelled) == null
    fun updateNow(ctx: Context) = manual(ctx) == null
    fun manual(ctx: Context): Issue? = refresh(ctx,"manual",{ false })

    // The picker may return an unrelated user document. Never publish diagnostics
    // there or persist its grant. Reconnect only the already selected destination.
    fun reconnect(ctx: Context, chosen: Uri): Issue? = refresh(ctx,"manual",{ false },chosen)

    private fun refresh(ctx: Context, reason: String, cancelled: () -> Boolean, chosen: Uri? = null): Issue? =
        synchronized(lock) {
            if (cancelled()) return@synchronized Issue.destination
            val uri = target(ctx)
            if (uri == null && (chosen != null || reason == "scheduled")) return@synchronized Issue.destination
            if (chosen != null && chosen != uri) return@synchronized Issue.wrong_file
            // Android can run a newly registered periodic job immediately.
            // A successful setup, manual or catch-up write already covers it.
            if (reason == "scheduled" && !failed(ctx).exists() &&
                System.currentTimeMillis() - marker(ctx).lastModified() in 0L until 60000L &&
                (delivery(ctx)?.get(0) == "success" || uri != null &&
                runCatching { granted(ctx,uri) }.getOrDefault(false))) return@synchronized null
            var nas = NasDiagnostics.Result(NasDiagnostics.Category.unexpected)
            var pending: File? = null
            val problem = try {
                if (chosen != null) {
                    connect(ctx,requireNotNull(uri))
                    if (scheduler(ctx).getPendingJob(1) == null) schedule(ctx)
                }
                val bytes = report(ctx,reason).toByteArray(Charsets.UTF_8)
                if (bytes.size !in 1..MAX_REPORT_BYTES) throw ExportFailure(Issue.too_large)
                // Persist the exact snapshot before either delivery attempt. Each failed
                // export has its own file; later exports cannot overwrite an undelivered log.
                val directory = File(ctx.noBackupFilesDir, "diagnostics-pending")
                check(directory.isDirectory || directory.mkdirs())
                val snapshot = File(directory, "diag-${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}.txt")
                val atomic = AtomicFile(snapshot)
                val stream = atomic.startWrite()
                try { stream.write(bytes); atomic.finishWrite(stream) }
                catch (e: Exception) { atomic.failWrite(stream); throw e }
                pending = snapshot
                nas = NasDiagnostics.upload(ctx, bytes, snapshot.name, cancelled)
                if (nas.category == NasDiagnostics.Category.success) {
                    marker(ctx).outputStream().use { it.write(1) }
                    failed(ctx).delete()
                    snapshot.delete()
                    recordDelivery(ctx, nas, uri, "not_attempted", snapshot.exists())
                    return@synchronized null
                }
                if (cancelled()) throw ExportFailure(Issue.destination)
                if (uri == null) throw ExportFailure(Issue.destination)
                write(ctx,uri,reason,cancelled,bytes)
                failed(ctx).delete()
                if (verified(ctx).exists()) snapshot.delete()
                recordDelivery(ctx, nas, uri, if (verified(ctx).exists()) "checked" else "unverified", snapshot.exists())
                return@synchronized null
            } catch (e: ExportFailure) { e.issue }
            catch (_: SecurityException) { Issue.permission }
            catch (_: Exception) { Issue.unexpected }
            if (!cancelled()) {
                runCatching { failed(ctx).writeText(problem.name) }
                recordDelivery(ctx, nas, uri, problem.name, pending?.exists() == true)
            }
            problem
        }
}

@RequiresApi(34)
class DiagnosticJob : JobService() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var active: JobParameters? = null
    override fun onStartJob(params: JobParameters): Boolean {
        active = params
        worker.execute {
            try { DiagnosticSync.update(applicationContext) { active !== params } }
            finally {
                mainExecutor.execute {
                    if (active === params) {
                        active = null
                        jobFinished(params,false)
                    }
                }
            }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        if (active !== params) return false
        active = null
        return true
    }
    override fun onDestroy() {
        active = null
        worker.shutdown()
        super.onDestroy()
    }
}
