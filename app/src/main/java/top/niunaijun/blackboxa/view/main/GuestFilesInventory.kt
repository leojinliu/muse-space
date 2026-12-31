package top.niunaijun.blackboxa.view.main

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import top.niunaijun.blackbox.core.env.BEnvironment

/** Host-only, on-demand metadata probe. Never opens a guest file or starts a guest. */
internal object GuestFilesInventory {
    const val MAX_REPORT_BYTES = 16000
    private const val MAX_PROFILES = 16
    private const val MAX_USER_ENTRIES = 64
    private const val MAX_ENTRIES = 128
    private const val MAX_FILES = 40
    private const val MAX_DEPTH = 3
    private const val BUDGET_NS = 250_000_000L
    private val tops = listOf("databases", "shared_prefs", "files")

    fun report(): String = try {
        collect(BEnvironment.getVirtualRoot(), { BEnvironment.getDataDir("com.facebook.aura", it) })
    } catch (_: Exception) {
        "guest_files_v1 status=unavailable\n"
    }

    // Injectable root/clock for JVM fixtures. All paths come from host BlackBox storage;
    // no guest Context, preferences, SQLite, streams of file bytes, or durable state.
    internal fun collect(virtualRoot: File, dataDir: (Int) -> File,
            now: Long = System.currentTimeMillis(), tick: () -> Long = System::nanoTime): String {
        val started = tick()
        fun expired() = tick() - started >= BUDGET_NS
        val out = StringBuilder("guest_files_v1 metadata_only=1 storage=ce budget_ms=250" +
            " max_profiles=16 max_entries_per_top=128 max_files_per_top=40 max_depth=3" +
            " cache_counts=dirs_only counts=observed_lower_bounds age=mtime_bucket\n")
        var errors = 0
        var userEntries = 0
        var profileCap = false
        var links = 0
        val profiles = sortedMapOf<Int, Path>()
        // Resolve the trusted host root once, then reject every symlink below it.
        val root = try { virtualRoot.toPath().toRealPath() } catch (_: Exception) {
            return out.append("profiles=0 status=unavailable\n").toString()
        }
        fun directory(path: Path): Boolean {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isSymbolicLink) { links++; return false }
            return attrs.isDirectory && path.toRealPath() == path && path.startsWith(root)
        }
        try {
            val data = root.resolve("data")
            val users = data.resolve("user")
            if (!expired() && directory(data) && directory(users)) {
                Files.newDirectoryStream(users).use { stream ->
                    val iterator = stream.iterator()
                    while (!expired()) {
                        if (userEntries >= MAX_USER_ENTRIES || profiles.size >= MAX_PROFILES) {
                            profileCap = true
                            break
                        }
                        if (!iterator.hasNext()) break
                        val user = iterator.next()
                        userEntries++
                        val name = user.fileName.toString()
                        val id = name.toIntOrNull()?.takeIf { it >= 0 && it.toString() == name } ?: continue
                        try {
                            if (!directory(user)) continue
                            val guest = user.resolve("com.facebook.aura")
                            // Check the authoritative BlackBox mapping, without exporting its absolute path.
                            if (dataDir(id).toPath().toAbsolutePath().normalize().toRealPath() != guest) {
                                links++
                                continue
                            }
                            if (directory(guest)) profiles[id] = guest
                        } catch (_: java.nio.file.NoSuchFileException) {
                            // This virtual user has no Muse data directory.
                        } catch (_: Exception) { errors++ }
                    }
                }
            }
        } catch (_: java.nio.file.NoSuchFileException) {
            // No virtual storage yet. Do not create it just to inventory it.
        } catch (_: Exception) { errors++ }

        // Reserve each discovered profile's summaries before listing any paths so a
        // large first profile cannot consume every later profile's output allowance.
        val profileBytes = (MAX_REPORT_BYTES - 1024) / maxOf(1, profiles.size)
        for ((id, guest) in profiles) {
            var cacheDirs = 0
            var rootEntries = 0
            var rootCap = false
            var rootErrors = 0
            try {
                if (!expired() && directory(guest)) Files.newDirectoryStream(guest).use { stream ->
                    val iterator = stream.iterator()
                    while (!expired()) {
                        if (rootEntries >= MAX_ENTRIES) { rootCap = true; break }
                        if (!iterator.hasNext()) break
                        val entry = iterator.next()
                        rootEntries++
                        // Only count cache directories themselves; never list their children.
                        if (isCache(entry.fileName.toString()) &&
                                Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory) cacheDirs++
                    }
                }
            } catch (_: Exception) { rootErrors++ }
            out.append("profile=u").append(id).append(" cache_dirs_skipped=").append(cacheDirs)
                .append(" root_entries=").append(rootEntries).append(" root_cap=").append(bit(rootCap))
                .append(" errors=").append(rootErrors).append('\n')
            for (top in tops) {
                val scope = Scope(guest, top, (profileBytes - 192) / tops.size, now, ::expired)
                scope.scan()
                out.append(scope.text())
            }
        }
        out.append("guest_files_v1 profiles=").append(profiles.size)
            .append(" user_entries=").append(userEntries).append(" profiles_capped=").append(bit(profileCap))
            .append(" links_skipped=").append(links).append(" errors=").append(errors)
            .append(" deadline_hit=").append(bit(expired())).append('\n')
        return out.toString()
    }

    private class Scope(val guest: Path, val top: String, val bytes: Int,
            val now: Long, val expired: () -> Boolean) {
        val rows = ArrayList<String>()
        var rowBytes = 0
        var entries = 0
        var files = 0
        var omitted = 0
        var caches = 0
        var links = 0
        var names = 0
        var depth = 0
        var other = 0
        var errors = 0
        var cap = false
        var status = "ok"

        fun scan() {
            if (expired()) { status = "budget"; return }
            try { walk(guest.resolve(top), top, 0) }
            catch (_: java.nio.file.NoSuchFileException) { status = "missing" }
            catch (_: Exception) { errors++; status = "unavailable" }
        }

        fun walk(path: Path, relative: String, level: Int) {
            if (expired()) return
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isSymbolicLink || path.toRealPath() != path) { links++; return }
            if (attrs.isDirectory) {
                if (isCache(path.fileName.toString())) { caches++; return }
                if (level > MAX_DEPTH) { depth++; return }
                Files.newDirectoryStream(path).use { stream ->
                    val iterator = stream.iterator()
                    while (!expired()) {
                        if (entries >= MAX_ENTRIES || files >= MAX_FILES) { cap = true; break }
                        if (!iterator.hasNext()) break
                        val entry = iterator.next()
                        entries++
                        val name = entry.fileName.toString()
                        // Unsafe/identifier-like names are counts only, including whole subtrees.
                        if (!safeName(name)) { names++; continue }
                        try { walk(entry, "$relative/$name", level + 1) }
                        catch (_: Exception) { errors++ }
                    }
                }
            } else if (attrs.isRegularFile && level > 0) {
                files++
                val row = "  $relative bytes=${attrs.size()} age=${age(now, attrs.lastModifiedTime().toMillis())}\n"
                // ASCII-only paths make byte accounting exact; leave room for every summary.
                if (rowBytes + row.length <= bytes - 256) { rows.add(row); rowBytes += row.length }
                else omitted++
            } else { other++ }
        }

        fun text(): String = buildString {
            append("  top=$top status=$status entries=$entries files=$files rows=${rows.size}")
            append(" rows_omitted=$omitted cache_dirs_skipped=$caches links_skipped=$links")
            append(" names_skipped=$names depth_skipped=$depth other_skipped=$other errors=$errors")
            append(" capped=${bit(cap)} deadline_hit=${bit(expired())}\n")
            // Sort only the bounded sample; counts are lower bounds whenever traversal was skipped.
            rows.sorted().forEach { append(it) }
        }
    }

    private fun isCache(name: String) = name.lowercase(Locale.ROOT).contains("cache")

    private fun safeName(name: String): Boolean {
        if (!name.matches(Regex("[A-Za-z0-9._-]{1,80}")) || name == "." || name == "..") return false
        val lower = name.lowercase(Locale.ROOT)
        if (listOf("token", "secret", "credential", "password", "cookie", "session", "auth", "key")
                .any { lower.contains(it) }) return false
        // Suppress account IDs, UUIDs, hashes and opaque filename payloads, not just controls/URIs.
        return !Regex("[0-9]{6,}|[a-fA-F0-9]{16,}|[A-Za-z0-9]{24,}").containsMatchIn(name) &&
            name.count { it.isDigit() } < 12
    }

    private fun age(now: Long, mtime: Long): String = when {
        mtime <= 0 -> "unknown"
        mtime > now -> "future"
        now - mtime < 60_000 -> "lt1m"
        now - mtime < 3_600_000 -> "1m_1h"
        now - mtime < 86_400_000 -> "1h_1d"
        now - mtime < 604_800_000 -> "1d_7d"
        else -> "ge7d"
    }

    private fun bit(value: Boolean) = if (value) 1 else 0
}
