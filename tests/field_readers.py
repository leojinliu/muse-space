"""Run the real Kotlin field-reader and presence-entry probes with cached compiler jars.

JDK 21 on PATH; GRADLE_USER_HOME points to the populated project Gradle cache.
No Android build, downloads or APK are needed; JVM outputs are temporary.
"""
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from presence_entry_fixture import prepare

root = Path(__file__).resolve().parents[1]
source = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/BlackBoxLoader.kt').read_text()
helpers = 'private class FieldReadScan {' + source.split('private class FieldReadScan {', 1)[1].split(
    'private fun describeCallerXrefs(', 1)[0]
collector = 'if (fieldsRead != 0' + source.split('if (fieldsRead != 0', 1)[1].split(
    'if (callsStateConstructor)', 1)[0]
constants = '\n'.join(re.search(r'private val ' + name + r'\s*=\s*"[^"]+"', source)[0]
                      for name in ('engineDumpClass', 'lifecycleStateClass'))
fixture = r'''
    private class CallerXrefScan(val fieldReads: FieldReadScan)
    private fun collect(scan: FieldReadScan, classDesc: String, signature: String, fieldsRead: Int) {
        val callerXrefs = CallerXrefScan(scan)
        val methodIdx = 0
        fun methodSignature(index: Int): String { check(index == 0); return signature }
        COLLECTOR
    }
    @JvmStatic fun main(args: Array<String>) {
        val state = lifecycleStateClass
        val engine = engineDumpClass
        val gateway = "Lcom/facebook/aura/gateway/HatchGatewayConnection;"
        for (name in listOf("<init>", "equals", "hashCode", "toString", "copy", "copy\$default",
                            "component1", "component8", "component12")) {
            check(isBoilerplateFieldReader(state, name))
            check(!isBoilerplateFieldReader("LX/Other;", name))
        }
        check(isBoilerplateFieldReader(engine, "<init>"))
        for (name in listOf("A00", "component", "component0", "component1extra", "copySomething"))
            check(!isBoilerplateFieldReader(state, name))
        check(!isBoilerplateFieldReader(engine, "equals"))
        check(shortFieldReader(engine + ".A05(LX/6yp;Z)V") == "ConnectionEngine.A05(6yp,Z):V")
        check(shortFieldReader(state + ".A00()LX/6yp;") == "6yp.A00():6yp")
        check(shortFieldReader("LX/Outer\$Inner;.read([[Z[Ljava/lang/String;I)[[LX/6yp;") ==
            "Outer\$Inner.read(Z[][],String[],I):6yp[][]")
        check(shortFieldReader("LX/T;.read(ZBSCIJFD)V") == "T.read(Z,B,S,C,I,J,F,D):V")
        check(shortFieldReader("LX/读者;.read(LX/类型;)Z") == "读者.read(类型):Z")

        // 52 field-reader pairs: 40 boilerplate plus 12 useful readers.
        val filtered = FieldReadScan()
        for (name in listOf("equals", "hashCode", "toString", "copy"))
            collect(filtered, state, name + "()V", 255)
        collect(filtered, engine, "<init>(LX/6yp;)V", 255)
        collect(filtered, state, "A00()LX/6yp;", 255)
        collect(filtered, engine, "A05(LX/6yp;)V", 15)
        // Also exclude state constructors/components and the host's own DEX.
        collect(filtered, state, "<init>(ZZZZZZZZ)V", 255)
        collect(filtered, state, "component1()Z", 1)
        collect(filtered, "Ltop/niunaijun/Host;", "read()V", 255)
        val filteredReport = describeFieldReads(filtered, true)
        check(filteredReport.startsWith("field_reads_6yp_v2 hits=12 dropped=0 deadline_hit=1\n"))
        check(filteredReport.lines().count { it.startsWith("  read ") } == 12)
        check(listOf("<init>", "equals", "hashCode", "toString", "copy", "component").none {
            filteredReport.contains(it)
        })

        // All 52 useful readers survive; fields are contiguous and gateway
        // priorities win within each field regardless of discovery order.
        val all = FieldReadScan()
        repeat(20) { collect(all, "LX/Reader$it;", "read(Z)V", 1 shl (it % 8)) }
        collect(all, state, "A00()LX/6yp;", 255)
        collect(all, gateway, "A03(LX/6yp;)V", 255)
        collect(all, engine, "A06(LX/6yp;Z)Z", 255)
        collect(all, engine, "A05(LX/6yp;Z)V", 255)
        collect(all, engine, "A05(LX/6yp;Z)V", 255) // duplicates across DEX sources
        val report = describeFieldReads(all, false)
        check(report.startsWith("field_reads_6yp_v2 hits=52 dropped=0 deadline_hit=0\n"))
        check(report.lines().count { it.startsWith("  read ") } == 52)
        check(report.endsWith("field_reads reader_lines_omitted=0\n"))
        var field = -1
        for (line in report.lines()) {
            if (line.startsWith("field A0")) {
                field++
                check(line.startsWith("field A0$field "))
            } else if (line.startsWith("  read ")) check(line.startsWith("  read A0$field "))
        }
        check(field == 7)
        for (i in 0..7) {
            val rows = report.lines().filter { it.startsWith("  read A0$i ") }
            check(rows[0].contains("ConnectionEngine.A05("))
            check(rows[1].contains("ConnectionEngine.A06("))
            check(rows[2].contains("HatchGatewayConnection.A03("))
            check(rows[3].contains("6yp.A00("))
        }

        // The former 4k cutoff cannot hide rows, even at every collection cap.
        val full = FieldReadScan()
        repeat(60) { collect(full, "LX/Reader$it;", "read([Ljava/lang/String;Z)V", 255) }
        val fullReport = describeFieldReads(full, false)
        check(fullReport.toByteArray(Charsets.UTF_8).size > 4000)
        check(fullReport.lines().count { it.startsWith("  read ") } == 480)
        check(fullReport.endsWith("field_reads reader_lines_omitted=0\n"))
        collect(full, "LX/Extra;", "read()V", 1)
        collect(full, engine, "A05(LX/6yp;)V", 1)
        check(full.readers[0].size == 60 && full.dropped[0] == 2L)
        check(describeFieldReads(full, false).contains("  read A00 ConnectionEngine.A05(6yp):V"))

        // Full DEX identity keeps different owners/prototypes even if their
        // abbreviated display is identical, including return-only overloads.
        val overloads = FieldReadScan()
        for (owner in listOf("La/Reader;", "Lb/Reader;"))
            for (proto in listOf("(La/Type;)Z", "(Lb/Type;)Z", "(La/Type;)V"))
                collect(overloads, owner, "read$proto", 1)
        check(describeFieldReads(overloads, false).lines().count { it.startsWith("  read ") } == 6)
        println("PASS 1.7.1 actual Kotlin filtering, compact prototypes, all 52/480 readers, grouping, priority and deduplication")
    }
'''.replace('COLLECTOR', collector)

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
with TemporaryDirectory() as work:
    work = Path(work)
    test = work / 'FieldReaderTests.kt'
    test.write_text('object FieldReaderTests {\n' + constants + '\n' + helpers + fixture + '\n}')
    entry_sources, dexes = prepare(source, work)
    # Compile the accumulated historical probes plus the full 1.9.14 reference
    # parser/fixtures; the 120s limit was too short for this offline compiler.
    subprocess.run(['java', '-XX:ActiveProcessorCount=2', '-Xmx1024m', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib', '-no-reflect', '-classpath', os.pathsep.join([stdlib, annotations]),
                    '-d', str(work / 'classes'), str(test), *map(str, entry_sources)], check=True, timeout=300)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'classes'), stdlib]),
                    'FieldReaderTests'], check=True, timeout=20)
    subprocess.run(['java', '-cp', os.pathsep.join([str(work / 'classes'), stdlib]),
                    'PresenceEntryTests', *map(str, dexes)], check=True, timeout=20)
