"""Synthetic DEX/JVM fixtures for the diagnostic entry probe; no guest code runs."""
import struct


def dex_fixture(with_strings=True):
    entry = 'LX/7Ub;'
    host = 'Lcom/facebook/aura/gateway/HatchGatewayConnection$GatewayConnectionEngineHost;'
    obj = 'Ljava/lang/Object;'
    # Class/name lookalikes, type-only references, late calls and return-only
    # overloads must not change which exact method owners qualify.
    methods = [(entry, '<init>', 'V'), (entry, 'invoke', obj),
               (entry, 'invoke', 'V'), (host, 'A05', 'V'),
               ('LX/Other;', 'invoke', obj), ('LX/Other;', 'A05', 'V'),
               ('Ljava/lang/String;', 'valueOf', obj), ('Lkotlin/Helper;', 'call', 'V'),
               ('LX/Caller;', 'create', 'V'), ('LX/Caller;', 'call', 'V'),
               ('LX/Caller;', 'late', 'V'), ('LX/Caller;', 'typeOnly', 'V'),
               ('Ltop/niunaijun/Host;', 'call', 'V')]
    types = sorted({owner for owner, _, _ in methods} | {'V', 'Z', obj, 'LX/6yp;'})
    literals = ['presence_surface', 'entry_ready', 'token=fixture', 'a@b.example'] if with_strings else []
    strings = sorted(set(types + [name for _, name, _ in methods] + literals +
                         ['L', 'A00', 'A02', 'A03', 'A04', 'A07']))
    si = {s: i for i, s in enumerate(strings)}
    ti = {t: i for i, t in enumerate(types)}
    returns = ['V', obj]
    classes = list(dict.fromkeys(owner for owner, _, _ in methods))
    # The plain fixture has no field/string/event/engine scan triggers: entry
    # method references alone must keep unrelated caller bodies in the walk.
    fields = ['A00', 'A02', 'A03', 'A04', 'A07'] if with_strings else []
    data = bytearray(112)
    data[:8] = b'dex\n035\0'

    def u32(offset, value):
        struct.pack_into('<I', data, offset, value)

    def align():
        data.extend(b'\0' * (-len(data) % 4))

    def table(header, count, width):
        if count == 0:
            return 0
        align()
        offset = len(data)
        data.extend(b'\0' * (count * width))
        u32(header, count)
        u32(header + 4, offset)
        return offset

    def uleb(value):
        result = bytearray()
        while value >= 128:
            result.append((value & 127) | 128)
            value >>= 7
        return result + bytes([value])

    string_table = table(56, len(strings), 4)
    type_table = table(64, len(types), 4)
    proto_table = table(72, len(returns), 12)
    field_table = table(80, len(fields), 8)
    method_table = table(88, len(methods), 8)
    class_table = table(96, len(classes), 32)
    for i, string in enumerate(strings):
        u32(string_table + i * 4, len(data))
        data.extend(uleb(len(string)) + string.encode() + b'\0')
    for i, name in enumerate(types):
        u32(type_table + i * 4, si[name])
    for i, name in enumerate(returns):
        struct.pack_into('<III', data, proto_table + i * 12, si[name[0]], ti[name], 0)
    for i, name in enumerate(fields):
        struct.pack_into('<HHI', data, field_table + i * 8, ti['LX/6yp;'], ti['Z'], si[name])
    for i, (owner, name, result) in enumerate(methods):
        struct.pack_into('<HHI', data, method_table + i * 8, ti[owner], returns.index(result), si[name])

    def invoke(index, opcode=0x71):
        return [opcode, index, 0]

    constants = []
    for i, value in enumerate(literals):
        constants += [0x1a, si[value]] if i % 2 == 0 else [0x1b, si[value], 0]
    entry_code = sum(([0x55, i] for i in range(len(fields))), []) + constants + invoke(6) + invoke(7)
    bodies = {1: entry_code, 2: invoke(7), 3: invoke(6) + invoke(7),
              4: invoke(6), 5: invoke(7), 8: invoke(0, 0x70),
              9: invoke(1, 0x6e) + invoke(2, 0x74),
              10: invoke(6) * 65 + invoke(0, 0x76) + invoke(1, 0x74),
              11: [0x22, ti[entry]], 12: invoke(0, 0x70)}
    code_offsets = {}
    for index, units in bodies.items():
        align()
        code_offsets[index] = len(data)
        units = units + [0x0e]
        data.extend(struct.pack('<HHHHII', 8, 0, 0, 0, 0, len(units)))
        data.extend(struct.pack('<' + 'H' * len(units), *units))
    for i, owner in enumerate(classes):
        defined = [j for j, method in enumerate(methods) if method[0] == owner]
        offset = len(data)
        data.extend(b'\0\0' + uleb(len(defined)) + b'\0')
        previous = 0
        for j in defined:
            data.extend(uleb(j - previous) + uleb(1) + uleb(code_offsets.get(j, 0)))
            previous = j
        struct.pack_into('<IIIIIIII', data, class_table + i * 32,
                         ti[owner], 1, ti[obj], 0, 0xffffffff, 0, offset, 0)
    u32(32, len(data))
    u32(36, 112)
    u32(40, 0x12345678)
    return data


def prepare(source, work):
    def section(start, end):
        return start + source.split(start, 1)[1].split(end, 1)[0]

    # Compile the actual parser, formatters, metadata description and helpers,
    # excluding only Android source-file acquisition and guest invocation paths.
    helpers = section('    private data class XrefCandidate(', '    private fun sourceSizeBucket(')
    helpers += section('    private fun isDiagnosticString(', '    private fun describePresenceCandidate(')
    fixture = r'''
    @JvmStatic fun main(args: Array<String>) {
        for (path in args) {
            val dumps = LinkedHashMap<String, GatewayMethodDump>()
            val callers = CallerXrefScan()
            val xrefs = ArrayList<XrefCandidate>()
            val bytes = java.io.File(path).readBytes()
            repeat(2) { // split/raw duplicates keep full canonical identities
                val metadata = DexSourceMetadata()
                val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), xrefs, dumps, callers, metadata)
                check(!result.second && metadata.skippedEntries == 0L)
            }
            val invoke = presenceDumpClass + "." + "invoke()Ljava/lang/Object;"
            check(dumps.keys == setOf(invoke, presenceDumpClass + "." + "invoke()V", hostDumpClass + ".A05()V"))
            check(dumps.getValue(invoke).invokes == listOf(
                "Ljava/lang/String;.valueOf()Ljava/lang/Object;", "Lkotlin/Helper;.call()V"))
            check(dumps.getValue(hostDumpClass + ".A05()V").invokes == dumps.getValue(invoke).invokes)
            if (path.endsWith("strings.dex")) {
                check(dumps.getValue(invoke).strings == listOf("presence_surface", "entry_ready"))
                check(xrefs.any { it.className == "X.7Ub" && it.target == "presence_surface" })
            } else {
                check(dumps.values.all { it.strings.isEmpty() })
                check(xrefs.isEmpty())
            }
            check(callers.presenceCallers.keys == setOf(
                "LX/Caller;.create()V", "LX/Caller;.call()V", "LX/Caller;.late()V"))
            check(callers.presenceCallers.getValue("LX/Caller;.create()V").targets ==
                listOf(presenceDumpClass + ".<init>()V"))
            check(callers.presenceCallers.getValue("LX/Caller;.call()V").targets.size == 2)
            check(callers.presenceCallers.getValue("LX/Caller;.late()V").targets ==
                listOf(presenceDumpClass + ".<init>()V", invoke))
            for (field in 0..7) check((invoke in callers.fieldReads.readers[field]) ==
                (path.endsWith("strings.dex") && field in setOf(0, 2, 3, 4, 7)))
            val report = describeGatewayMethods(dumps, false)
            check(report.startsWith("method_dump presence_entry_v1 targets=2 found=3 deadline_hit=0\n"))
            check(report.contains("dump 7Ub.invoke():Object"))
            check(report.contains("dump 7Ub.invoke():V"))
            check(report.contains("dump HatchGatewayConnection\$GatewayConnectionEngineHost.A05():V"))
            check(report.contains("  invoke String.valueOf():Object\n"))
            check(report.contains("  invoke Helper.call():V\n"))
            check(!report.contains("token=fixture") && !report.contains("a@b.example"))
            val callerReport = describeCallerXrefs(callers, false)
            check(callerReport.contains("caller_xref presence_entry_v1 hits=3 dropped=0"))
            check(callerReport.contains("Caller.late():V"))
            check(callerReport.contains("calls 7Ub.<init>():V"))
            check(callerReport.contains("calls 7Ub.invoke():Object"))
            check(!callerReport.contains("Caller.typeOnly") && !callerReport.contains("Host.call"))

            // Existing 9k/8k UTF-8 caps hold with all selectors, huge signatures,
            // multibyte strings, overloads, sentinels and caller omission tails.
            val noisy = GatewayMethodDump(1,
                List(60) { "LX/" + "Long".repeat(40) + ";.call()V" } + "invoke_truncated",
                List(60) { "界".repeat(26) }, 1)
            for (key in dumps.keys.toList()) dumps[key] = noisy
            for (key in gatewayDumpSignatures.keys) dumps[gatewayDumpClass + "." + key] = noisy
            for (name in engineDumpNames) dumps[engineDumpClass + "." + name + "()V"] = noisy
            dumps[engineA0ATarget] = noisy
            dumps[managerDumpClass + ".A00()V"] = noisy
            dumps[gatewayDumpClass + ".A03()V"] = noisy
            val full = describeGatewayMethods(dumps, true)
            check(full.toByteArray(Charsets.UTF_8).size <= 9000)
            check(full.contains("method_dump lines omitted="))
            repeat(60) {
                val key = "LX/Reader$it;.call()V"
                callers.presenceCallers[key] = PresenceEntryCaller(1, List(20) { invoke }, 1)
                val old = CallerXref(1, listOf("LifecycleChanged"), noisy.invokes.take(20), 1)
                callers.callers[key] = old
                callers.engineCallers[key] = old
                callers.stateCallers[key] = old
            }
            val fullCallers = describeCallerXrefs(callers, true)
            check(fullCallers.toByteArray(Charsets.UTF_8).size <= 8000)
            check(!fullCallers.contains("presence_entry callers_omitted=0 "))
            check(fullCallers.contains("target_lines_omitted="))
            // Even saturated caller storage cannot stop the DEX walk.
            val capped = CallerXrefScan()
            repeat(60) { capped.presenceCallers["LX/Reader$it;.call()V"] = PresenceEntryCaller(1, emptyList(), 0) }
            val metadata = DexSourceMetadata()
            parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), capped, metadata)
            check(capped.presenceCallers.size == 60 && capped.presenceDropped == 3L)
        }
        // Loading metadata must not initialize a guest. This fixture's static
        // initializer and methods throw if any probe accidentally invokes them.
        val description = describeXrefClasses(PresenceEntryTests::class.java.classLoader, emptyList(), null, 20000)
        check(description.contains("class X.7Ub super=Object"))
        check(description.contains("field A00:String static=false"))
        check(description.contains("method invoke(String[])String static=false"))
        check(description.contains("ctor () access="))
        check(description.toByteArray(Charsets.UTF_8).size <= 20000)
        val missing = describeGatewayMethods(emptyMap(), true)
        check(missing.startsWith("method_dump presence_entry_v1 targets=2 found=0 deadline_hit=1"))
        println("PASS 1.7.3 actual Kotlin DEX entry/host dumps, filtered consts, exact/late callers, field reads, caps, compact metadata and no initialization")
    }
'''
    test = work / 'PresenceEntryTests.kt'
    test.write_text('object PresenceEntryTests {\n' + helpers + fixture + '\n}')
    guest = work / 'GuestMetadata.kt'
    guest.write_text('''package X
class `7Ub` {
    @JvmField var A00: String? = null
    fun invoke(input: Array<String>): String = error("guest invocation")
    companion object { init { error("guest initialization") } }
}
''')
    dexes = [work / 'strings.dex', work / 'plain.dex']
    for path, with_strings in zip(dexes, [True, False]):
        path.write_bytes(dex_fixture(with_strings))
    return [test, guest], dexes
