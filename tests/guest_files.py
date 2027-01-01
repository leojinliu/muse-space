"""Run the actual host inventory and export fitter against disposable JVM fixtures.

JDK 21 and cached Kotlin compiler only; no Android build or guest data required.
"""
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory

root = Path(__file__).resolve().parents[1]
main = root / 'app/src/main/java/top/niunaijun/blackboxa/view/main'
source = (main / 'DiagnosticSync.kt').read_text()
fitter = source[source.index('    private fun utf8Size('):source.index('    enum class Issue')]
cache_home = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle'))
if 'GRADLE_USER_HOME' not in os.environ and not cache_home.exists():
    cache_home = Path.home() / 'tools/gradle-cache'
cache = cache_home / 'caches/modules-2/files-2.1'
version = re.search(r'kotlin = "([^"]+)"', (root / 'gradle/libs.versions.toml').read_text())[1]


def jar(group, name, version='*'):
    matches = sorted((cache / group / name).glob(f'{version}/*/{name}-*.jar'))
    assert matches, f'Missing cached {name}; set GRADLE_USER_HOME to the populated Gradle cache'
    return str(matches[-1])


stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', version)
annotations = jar('org.jetbrains', 'annotations')
compiler = os.pathsep.join([
    jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', version), stdlib, annotations,
    jar('org.jetbrains.kotlin', 'kotlin-reflect'),
    jar('org.jetbrains.kotlin', 'kotlin-script-runtime', version),
    jar('org.jetbrains.intellij.deps', 'trove4j'),
])

fixture = r'''
package top.niunaijun.blackboxa.view.main

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import top.niunaijun.blackbox.core.env.BEnvironment

private object NotificationChecks { const val PRESENCE_CANDIDATE_MAX_BYTES = 60000 }
object GuestFilesTests {
    private const val MAX_REPORT_BYTES = 112 * 1024
    FITTER
    @JvmStatic fun main(args: Array<String>) {
        val root = File(args[0], "blackbox")
        val outside = File(args[0], "outside").apply { mkdirs() }
        BEnvironment.root = root
        val now = 1_800_000_000_000L
        fun dir(id: Int) = BEnvironment.getDataDir("com.facebook.aura", id)
        fun put(id: Int, name: String, mtime: Long = now): File {
            val file = File(dir(id), name)
            file.parentFile.mkdirs()
            file.writeText("NEVER_EXPORT_CONTENT token=SECRET_VALUE key=PRIVATE_VALUE")
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(mtime))
            return file
        }
        fun collect(tick: () -> Long = { 0L }) = GuestFilesInventory.collect(root, ::dir, now, tick)
        fun bounded(text: String) {
            check(text.toByteArray(Charsets.UTF_8).size <= GuestFilesInventory.MAX_REPORT_BYTES)
            check(!text.contains(root.absolutePath) && !text.contains(outside.absolutePath))
            for (value in listOf("NEVER_EXPORT_CONTENT", "SECRET_VALUE", "PRIVATE_VALUE", "hidden_cache.db",
                    "private_token", "forged_row", "123456789", "outside_store", "not_a_top")) check(!text.contains(value))
        }
        val ages = listOf("unknown" to 0L, "future" to now + 1, "lt1m" to now - 59_999,
            "1m_1h" to now - 60_000, "1h_1d" to now - 3_600_000,
            "1d_7d" to now - 86_400_000, "ge7d" to now - 604_800_000)
        for ((bucket, time) in ages) put(1, "databases/$bucket.db", time)
        val message = put(1, "databases/messages.db")
        put(1, "databases/messages.db-wal")
        put(1, "databases/messages.db-shm")
        put(1, "shared_prefs/unread.xml")
        put(1, "files/store/unread.bin")
        put(1, "files/a/b/c/d/too_deep.db")
        put(1, "cache/hidden_cache.db")
        put(1, "code_cache/hidden_cache.db")
        put(1, "files/image_cache/hidden_cache.db")
        put(1, "files/private_token.db")
        put(1, "files/line\nforged_row")
        put(1, "files/123456789/account.db")
        put(1, "files/0123456789abcdef0123456789abcdef.db")
        put(1, "other/not_a_top.db")
        put(2, "databases/second.db")
        put(51, "files/third.bin")
        File(outside, "outside_store.db").writeText("outside")
        Files.createSymbolicLink(File(dir(1), "files/linked").toPath(), outside.toPath())
        Files.createSymbolicLink(File(dir(1), "databases/linked.db").toPath(), File(outside, "outside_store.db").toPath())
        val linkedProfile = dir(3)
        linkedProfile.parentFile.mkdirs()
        Files.createSymbolicLink(linkedProfile.toPath(), outside.toPath())
        // A symlink at an ancestor must not let a profile escape the virtual root either.
        Files.createSymbolicLink(File(root, "data/user/4").toPath(), outside.toPath())
        val before = root.walkTopDown().filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
            .associate { it.absolutePath to (it.length() to it.lastModified()) }
        val report = collect()
        bounded(report)
        check(report.startsWith("guest_files_v1 metadata_only=1 storage=ce"))
        check(report.contains("profiles=3") && report.contains("profile=u51"))
        check(!report.contains("profile=u3 ") && !report.contains("profile=u4 "))
        for ((bucket, _) in ages) check(report.contains("age=$bucket\n"))
        check(report.contains("databases/messages.db bytes=${message.length()} age=lt1m"))
        check(report.contains("databases/messages.db-wal ") && report.contains("databases/messages.db-shm "))
        check(report.contains("shared_prefs/unread.xml ") && report.contains("files/store/unread.bin "))
        check(report.contains("cache_dirs_skipped=2") && report.contains("cache_dirs_skipped=1"))
        check(report.contains("names_skipped=4") && report.contains("depth_skipped=1"))
        check(report.contains("links_skipped=2") && report.contains("status=missing"))
        for ((path, state) in before) check(File(path).length() to File(path).lastModified() == state)
        check(GuestFilesInventory.report().contains("guest_files_v1")) // real BlackBox wiring

        // A cache tree's contents do not affect the sampled inventory at all.
        repeat(300) { put(1, "files/image_cache/item$it.db") }
        check(collect() == report)
        var time = 0L
        val timed = collect { time += 25_000_000L; time }
        bounded(timed)
        check(timed.contains("deadline_hit=1"))
        check(collect { Long.MAX_VALUE }.contains("deadline_hit=0")) // elapsed subtraction, no deadline addition overflow

        // Independent entry/file/depth/output caps, and per-profile allocation.
        repeat(180) { put(1, "shared_prefs/noisy$it.xml") }
        repeat(180) { File(dir(2), "files/folder$it").mkdirs() }
        for (id in 5..18) {
            for (top in listOf("databases", "shared_prefs", "files"))
                repeat(42) { put(id, "$top/some_long_but_safe_store_name_$it.db") }
        }
        val capped = collect()
        bounded(capped)
        check(capped.contains("profiles_capped=1") && capped.contains("profiles=16"))
        check(capped.contains("capped=1") && !capped.contains("rows_omitted=-"))
        check(Regex("rows_omitted=[1-9]").containsMatchIn(capped))
        check(capped.lines().count { it.startsWith("profile=u") } == 16)
        check(capped.lines().count { it.startsWith("  top=") } == 48)
        check(Regex("entries=128").containsMatchIn(capped))

        // Export truncation reserves the complete inventory and protected presence section.
        val presence = "Presence candidates (1.9.0 budgeted; fixture)\n" + "p".repeat(60000)
        val text = "Muse Space diagnostics\n" + "界".repeat(40000) + "\n" + presence +
            "\nMuse source\n" + "界".repeat(40000)
        val fitted = fitReport(text, utf8Size(capped) + 2) + "\n\n" + capped
        check(utf8Size(fitted) <= MAX_REPORT_BYTES)
        check(fitted.startsWith("Muse Space diagnostics\n"))
        check(fitted.contains(presence) && fitted.endsWith(capped))
        check(fitted.contains("diagnostics truncated to fit export limit"))
        val old = "2026-12-31T23:59:59Z  F1 S1 root_ended T1"
        val live = "2027-01-01T14:59:00Z  F1 S2 activity_stopped T88"
        val history = "Earlier process\n" + "$old\n".repeat(64) + "Current process\n" +
            "2027-01-01T14:58:00Z  F1 S2 resume_without_request T88 +1800ms\n".repeat(63) + live
        val recent = recentShortcuts(history)
        check(recent.startsWith("Current process\n$live\n"))
        check(recent.contains("Earlier process\n") && recent.contains("[older shortcut rows omitted]"))
        val full = "Muse Space diagnostics\nShortcuts · newest first\n$recent\nRegistration\n" +
            "register\n".repeat(8000) + "\n" + presence + "\nMuse source\n" + "event\n".repeat(12000)
        for (reserve in listOf(0,16000,40000)) {
            val result = fitReport(full,reserve)
            check(utf8Size(result) + reserve <= MAX_REPORT_BYTES)
            check(result.contains(recent) && result.contains(presence))
        }
        println("PASS newest complete shortcut rows, process separation and reserved probes under saturation")
        val small = "Muse Space diagnostics\nsmall"
        check(fitReport(small, utf8Size(capped) + 2) == small)
        val noPresence = fitReport("界".repeat(60000), utf8Size(capped) + 2) + "\n\n" + capped
        check(utf8Size(noPresence) <= MAX_REPORT_BYTES && noPresence.endsWith(capped))
        // Absent storage is not created by a diagnostic report.
        val absent = File(args[0], "absent")
        check(GuestFilesInventory.collect(absent, ::dir).contains("status=unavailable"))
        check(!absent.exists())
        println("PASS 1.8.5 actual Kotlin guest inventory: metadata, profiles, privacy, caches, symlinks, budgets, ages, read-only and export retention")
    }
}
'''.replace('    FITTER', fitter)

with TemporaryDirectory() as directory:
    work = Path(directory)
    tests = work / 'GuestFilesTests.kt'
    tests.write_text(fixture)
    stub = work / 'BEnvironment.kt'
    stub.write_text('''package top.niunaijun.blackbox.core.env
import java.io.File
object BEnvironment {
    lateinit var root: File
    fun getVirtualRoot() = root
    fun getDataDir(pkg: String, id: Int) = File(root, "data/user/$id/$pkg")
}
''')
    subprocess.run(['java', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib', '-no-reflect', '-classpath', os.pathsep.join([stdlib, annotations]),
                    '-d', str(work / 'classes'), str(main / 'GuestFilesInventory.kt'), str(tests), str(stub)],
                   check=True, timeout=60)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'classes'), stdlib]),
                    'top.niunaijun.blackboxa.view.main.GuestFilesTests', str(work)], check=True, timeout=30)
    from offline_database import run
    run(work, main, compiler, stdlib, annotations, stub, fitter)
    from offline_poll import run as run_poll
    run_poll(work, main, compiler, stdlib, annotations, stub, fitter)

    from checkin_probe import run as run_checkin
    run_checkin(work, main, compiler, stdlib, annotations, stub, fitter)
