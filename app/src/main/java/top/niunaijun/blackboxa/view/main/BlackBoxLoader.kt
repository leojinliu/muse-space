package top.niunaijun.blackboxa.view.main

import top.niunaijun.blackbox.core.system.notification.NotificationChecks
import android.app.Application
import android.content.Context
import android.util.Log
import java.io.File
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.app.configuration.ClientConfiguration
import top.niunaijun.blackboxa.app.App
import top.niunaijun.blackboxa.biz.cache.AppSharedPreferenceDelegate

class BlackBoxLoader {

    private var mHideRoot by AppSharedPreferenceDelegate(App.getContext(), false)
    private var mDaemonEnable by AppSharedPreferenceDelegate(App.getContext(), true)
    private var mShowShortcutPermissionDialog by AppSharedPreferenceDelegate(App.getContext(), true)
    private var mDisableFlagSecure by AppSharedPreferenceDelegate(App.getContext(), false)
    // 1.4.7: Muse background presence A/B, default on.
    private var mPresenceEnable by AppSharedPreferenceDelegate(App.getContext(), true)

    fun hideRoot(): Boolean = mHideRoot
    fun invalidHideRoot(hideRoot: Boolean) { mHideRoot = hideRoot }

    fun disableFlagSecure(): Boolean = mDisableFlagSecure
    fun invalidDisableFlagSecure(disable: Boolean) { mDisableFlagSecure = disable }

    fun daemonEnable(): Boolean = mDaemonEnable
    fun invalidDaemonEnable(enable: Boolean) { mDaemonEnable = enable }

    fun presenceEnable(): Boolean = mPresenceEnable
    fun invalidPresenceEnable(enable: Boolean) { mPresenceEnable = enable }

    fun showShortcutPermissionDialog(): Boolean = mShowShortcutPermissionDialog
    fun invalidShortcutPermissionDialog(show: Boolean) { mShowShortcutPermissionDialog = show }

    fun getBlackBoxCore(): BlackBoxCore = BlackBoxCore.get()

    fun addLifecycleCallback() {
        try {
            BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                override fun beforeCreateApplication(
                    packageName: String?,
                    processName: String?,
                    context: Context?,
                    userId: Int
                ) = Unit

                override fun beforeApplicationOnCreate(
                    packageName: String?,
                    processName: String?,
                    application: Application?,
                    userId: Int
                ) {
                    // 1.9.6: diagnostics start after onCreate; no legacy presence tries.
                }

                override fun afterApplicationOnCreate(
                    packageName: String?,
                    processName: String?,
                    application: Application?,
                    userId: Int
                ) {
                    if (packageName == MUSE_PKG && processName == MUSE_PKG && application != null) {
                        NotificationChecks.client(NotificationChecks.Client.guest_lifecycle)
                    }
                    startMuseLifecycleProbe(packageName, processName, application)
                    startPushOriginProbe(packageName, processName, application)
                }

                override fun onStoragePermissionNeeded(packageName: String?, userId: Int): Boolean = false
            })
        } catch (e: Exception) {
            Log.e(TAG, "Error adding lifecycle callback: ${e.message}")
        }
    }

    // 1.6.8: sample regardless of the presence A/B; only dispatch when enabled.
    // 1.7.2: sample every 5s after startup; dispatch follows the presence toggle.
    // One daemon worker per guest process; fixed delay prevents catch-up bursts.
    private fun startMuseLifecycleProbe(
        packageName: String?, processName: String?,
        application: Application?
    ) {
        var worker: java.util.concurrent.ScheduledExecutorService? = null
        try {
            if (packageName != MUSE_PKG || processName != MUSE_PKG || application == null) return
            if (!lifecycleProbeStarted.compareAndSet(false, true)) return
            val loader = application.classLoader
            worker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "musespace-lifecycle-probe").apply { isDaemon = true }
            }
            worker.scheduleWithFixedDelay({ sampleMuseLifecycleState(loader) },
                0L, 5L, java.util.concurrent.TimeUnit.SECONDS)
        } catch (t: Throwable) {
            try { worker?.shutdownNow() } catch (ignored: Throwable) { }
            lifecycleProbeStarted.set(false)
        }
    }

    private fun sampleMuseLifecycleState(loader: ClassLoader) {
        var pattern = -1
        var reason = -1
        var dispatchReason = -3 // no sample, so no dispatch attempted
        try {
            val sample = readMuseLifecycleState(loader)
            pattern = sample.pattern // Keep the observed state even if dispatch fails.
            dispatchReason = dispatchMuseLifecycleState(loader, sample)
        } catch (t: Throwable) {
            reason = when (t) {
                is MuseLifecycleReadFailure -> t.reason
                is ClassNotFoundException, is NoClassDefFoundError -> 0 // cnf
                is NoSuchMethodException -> 1 // no_method (including signature drift)
                is IllegalAccessException, is SecurityException -> 4 // access
                is java.lang.reflect.InvocationTargetException -> 5 // invoke
                else -> 6 // other, including missing/non-boolean fields
            }
        }
        try {
            NotificationChecks.recordMuseLifecycleState(pattern, reason, dispatchReason)
        } catch (ignored: Throwable) { }
    }

    private data class MuseLifecycleSample(
        val connection: Class<*>, val stateClass: Class<*>, val conn: Any, val pattern: Int
    )
    private class MuseLifecycleReadFailure(val reason: Int) : Exception()

    // Only exact static accessors; bits run left to right A00..A07.
    // No instance search, guest field writes or guest toString().
    private fun readMuseLifecycleState(loader: ClassLoader): MuseLifecycleSample {
        val manager = loader.loadClass("com.facebook.aura.gateway.service.HatchGatewayServiceManager")
        val connection = loader.loadClass("com.facebook.aura.gateway.HatchGatewayConnection")
        val stateClass = loader.loadClass(listOf("X", "6yp").joinToString(".")) // split: lint misparses the literal
        val getConnection = manager.getDeclaredMethod("A00")
        val getState = connection.getDeclaredMethod("A03", connection)
        if (!java.lang.reflect.Modifier.isStatic(getConnection.modifiers) ||
            getConnection.returnType != connection ||
            !java.lang.reflect.Modifier.isStatic(getState.modifiers) ||
            getState.returnType != stateClass) throw NoSuchMethodException()
        getConnection.isAccessible = true
        getState.isAccessible = true
        val conn = getConnection.invoke(null) ?: throw MuseLifecycleReadFailure(2) // null_conn
        val state = getState.invoke(null, conn) ?: throw MuseLifecycleReadFailure(3) // null_state
        var pattern = 0
        for (name in arrayOf("A00", "A01", "A02", "A03", "A04", "A05", "A06", "A07")) {
            val field = stateClass.getDeclaredField(name)
            if (field.type != Boolean::class.javaPrimitiveType ||
                java.lang.reflect.Modifier.isStatic(field.modifiers)) throw IllegalArgumentException()
            field.isAccessible = true
            pattern = (pattern shl 1) or (if (field.getBoolean(state)) 1 else 0)
        }
        return MuseLifecycleSample(connection, stateClass, conn, pattern)
    }

    // -2 toggle off, -1 dispatched; failures: 0 cnf, 1 no_method/signature,
    // 2 null_engine, 3 access, 4 invoke (including constructors), 5 other.
    private fun dispatchMuseLifecycleState(loader: ClassLoader, sample: MuseLifecycleSample): Int {
        try {
            if (!mPresenceEnable) return -2
            val engineClass = loader.loadClass("com.facebook.aura.gateway.connection.ConnectionEngine")
            val eventBase = loader.loadClass(listOf("X", "0ve").joinToString("."))
            val eventClass = loader.loadClass(
                "com.facebook.aura.gateway.connection.ConnectionEvent\$LifecycleChanged")
            val getEngine = sample.connection.getDeclaredMethod("A02", sample.connection)
            val dispatch = engineClass.getDeclaredMethod("A06", engineClass, eventBase)
            val stateConstructor = sample.stateClass.getDeclaredConstructor(
                *Array(8) { Boolean::class.javaPrimitiveType!! })
            val eventConstructor = eventClass.getDeclaredConstructor(sample.stateClass)
            // Exact lookups above check parameter types, including both constructors.
            // Validate the remaining signature and event compatibility before invoking.
            if (!java.lang.reflect.Modifier.isStatic(getEngine.modifiers) ||
                getEngine.returnType != engineClass ||
                !java.lang.reflect.Modifier.isStatic(dispatch.modifiers) ||
                dispatch.returnType != Void.TYPE ||
                !eventBase.isAssignableFrom(eventClass)) throw NoSuchMethodException()
            getEngine.isAccessible = true
            dispatch.isAccessible = true
            stateConstructor.isAccessible = true
            eventConstructor.isAccessible = true
            val engine = getEngine.invoke(null, sample.conn) ?: return 2 // null_engine
            val flags = Array<Any>(8) { index -> (sample.pattern and (1 shl (7 - index))) != 0 }
            // 1.6.9: A00 is visible/active; preserve A02..A07 and the sampled object.
            flags[0] = true
            flags[1] = false
            val state = stateConstructor.newInstance(*flags)
            val event = eventConstructor.newInstance(state)
            dispatch.invoke(null, engine, event)
            return -1
        } catch (t: Throwable) {
            return when (t) {
                is ClassNotFoundException, is NoClassDefFoundError -> 0
                is NoSuchMethodException -> 1
                is IllegalAccessException, is SecurityException -> 3
                is java.lang.reflect.InvocationTargetException -> 4
                else -> 5
            }
        }
    }

    // 1.9.8: one read-only DEX scan, independent of the unchanged 5s dispatcher.
    // Only loader metadata is read; no guest class is loaded or invoked.
    private fun startPushOriginProbe(packageName: String?, processName: String?, application: Application?) {
        if (packageName != MUSE_PKG || processName != MUSE_PKG || application == null) return
        if (!pushOriginProbeStarted.compareAndSet(false, true)) return
        try {
            Thread({
                try {
                    val sources = ArrayList<DexScanSource>()
                    val info = application.applicationInfo
                    info.sourceDir?.let { sources.add(DexScanSource(it, DexSourceKind.sourceDir)) }
                    info.splitSourceDirs?.forEach { sources.add(DexScanSource(it, DexSourceKind.split)) }
                    sources.addAll(pushOriginDexSources(application.classLoader))
                    val (metadata, origin, _) = scanDexMethods(sources, ArrayList(), LinkedHashMap())
                    NotificationChecks.recordPresenceCandidates(origin + metadata)
                } catch (ignored: Throwable) {
                    NotificationChecks.recordPresenceCandidates(
                        "method_dump push_origin_v1 found=0 targets=1 read_only=1 values=0 content=0 guest_invocation=0 scan_complete=0\n" +
                            PUSH_ORIGIN_SCAN_MODE + "method_scan source_failure kind=sourceDir category=other\n" +
                            PushReferenceScan().apply { errors = 1; inventoryComplete = false }.report())
                }
            }, "musespace-push-origin-probe").apply { isDaemon = true }.start()
        } catch (ignored: Throwable) {
            pushOriginProbeStarted.set(false)
        }
    }

    private fun pushOriginDexSources(loader: ClassLoader): List<DexScanSource> {
        val sources = ArrayList<DexScanSource>()
        var current: ClassLoader? = loader
        while (current != null) {
            try {
                val pathList = findField(current.javaClass, "pathList")?.let {
                    it.isAccessible = true; it.get(current)
                }
                val elements = pathList?.let { path ->
                    findField(path.javaClass, "dexElements")?.let {
                        it.isAccessible = true; it.get(path) as? Array<*>
                    }
                }
                for (element in elements.orEmpty()) {
                    if (element == null) continue
                    val dex = findField(element.javaClass, "dexFile")?.let {
                        it.isAccessible = true; it.get(element) as? dalvik.system.DexFile
                    }
                    dex?.name?.let { sources.add(DexScanSource(it, DexSourceKind.dexfile)) }
                }
            } catch (ignored: Throwable) { }
            current = current.parent
        }
        return sources
    }

    // Historical helpers below are dormant in production since 1.9.6.
    // 1.4.7: restore the pre-1.3.28 presence mark as an
    // A/B. 1.1.0 notifications likely rode the Muse long
    // connection this keeps alive, not FCM (which has
    // never completed checkin in guest GMS). Default on,
    // Settings toggle off for the B side; reflection
    // outcome counted, never the surface name beyond the
    // fixed owner constant. May affect Muse online
    // presence/battery -- that is what the toggle is for.
    // 1.4.8: the exact 1.0.9-era reflection
    // (markPresenceSurfaceVisible) failed 0/21
    // on device (applied/failed), so stop assuming the
    // class/method/signature survived Muse updates.
    // Try, in order: (1) the original class with a
    // flexible method/instance search (any declared or
    // inherited mark*Presence*Visible*(owner, boolean),
    // INSTANCE field or static); (2) a bounded scan of
    // the guest classloader's dex entries for class
    // names under aura + lifecycle/presence -- candidates
    // come from the guest dex itself, not guesses -- and
    // the same flexible search on each. Failure reason
    // category counted (cnf/no_method/no_instance/
    // access/invoke/other + scan candidate count);
    // class/method names never recorded.
    private val presenceAppliedUsers =
        java.util.Collections.synchronizedSet(HashSet<Int>())
    @Volatile private var presenceScanDone = false

    private fun enableMuseBackgroundPresence(
        packageName: String?,
        processName: String?,
        application: Application?,
        userId: Int,
        allowScan: Boolean
    ) {
        if (packageName != MUSE_PKG || processName != MUSE_PKG || application == null) {
            return
        }
        if (!mPresenceEnable) {
            NotificationChecks.probePresence(2)
            return
        }
        if (presenceAppliedUsers.contains(userId)) return
        val loader = application.classLoader
        var reason = 5 // other
        try {
            val clazz = try {
                loader.loadClass(PRESENCE_CLASS)
            } catch (t: Throwable) {
                reason = if (t is ClassNotFoundException ||
                    t is NoClassDefFoundError) 0 else 5
                null
            }
            if (clazz != null) {
                reason = tryPresenceOn(clazz)
                if (reason == -1) {
                    presenceAppliedUsers.add(userId)
                    NotificationChecks.probePresence(0)
                    Log.i(TAG, "Enabled background presence surface for Muse in Space $userId")
                    return
                }
            }
            // Original class missing or unusable: scan the
            // guest dex for aura lifecycle/presence classes.
            // 1.5.1: the 1.5.0 report had only 6 candidates
            // against 24 in 1.4.8 -- the 200k-entry/3s
            // budget truncated the scan on the main thread
            // and nothing recorded the truncation, then a
            // later low-count report overwrote the fuller
            // one. Scan on a background thread with no
            // entry budget (60s deadline), record coverage
            // stats in the report header, and keep the
            // report with the most candidates (retention
            // in NotificationChecks).
            if (!allowScan || presenceScanDone) {
                NotificationChecks.probePresence(1)
                NotificationChecks.probePresenceFail(reason)
                return
            }
            presenceScanDone = true
            val scanReason = reason
            val thread = Thread({
                scanPresenceAsync(loader, userId, scanReason, application)
            }, "musespace-presence-scan")
            thread.isDaemon = true
            thread.start()
            return
        } catch (t: Throwable) {
            // reason already classified where possible
        }
        NotificationChecks.probePresence(1)
        NotificationChecks.probePresenceFail(reason)
        Log.w(TAG, "Could not enable Muse background presence in Space $userId reason=$reason")
    }

    private fun scanPresenceAsync(
        loader: ClassLoader, userId: Int, initialReason: Int,
        application: Application
    ) {
        var reason = initialReason
        try {
            val scan = scanPresenceCandidates(loader)
            val candidates = scan.names
            NotificationChecks.probePresenceScan(candidates.size)
            // 1.4.9: record candidate class/method names
            // to diagnostics before trying, so the report
            // exists even if a try succeeds. 1.4.8 found
            // 24 candidates, none matched the flexible
            // pattern, and names were never recorded --
            // the current entry cannot be identified
            // without them. Names/signatures only, no
            // field values, no invocation from the
            // recorder. Record-only build: no blind call
            // to a semantically unclear method.
            val loaded = ArrayList<Pair<String, Class<*>?>>()
            val loadFail = HashMap<String, String>()
            for (name in candidates) {
                if (name == PRESENCE_CLASS) continue
                try {
                    loaded.add(name to loader.loadClass(name))
                } catch (t: Throwable) {
                    loaded.add(name to null)
                    loadFail[name] = when (t) {
                        is ClassNotFoundException -> "cnf"
                        is NoClassDefFoundError -> "ncdf"
                        is LinkageError -> "linkage"
                        else -> "other"
                    }
                }
            }
            // 1.5.2: widen beyond class names -- parse
            // dex method tables for Presence method names
            // and their defining classes. The aura
            // lifecycle/presence class list is complete
            // (6 unique; 24 was duplicate counting) and
            // holds no entry, so the entry class name
            // either lacks those words or is obfuscated.
            // If the method name survived, this finds it
            // directly; if not, zero strong hits is the
            // evidence that it was obfuscated too.
            val sources = ArrayList<DexScanSource>()
            try {
                val info = application.applicationInfo
                info.sourceDir?.let { sources.add(DexScanSource(it, DexSourceKind.sourceDir)) }
                info.splitSourceDirs?.forEach { sources.add(DexScanSource(it, DexSourceKind.split)) }
            } catch (t: Throwable) { }
            sources.addAll(scan.dexNames.map { DexScanSource(it, DexSourceKind.dexfile) })
            val xrefCandidates = mutableListOf<XrefCandidate>()
            val methodDumps = LinkedHashMap<String, GatewayMethodDump>()
            val (methodSection, stringSection, strongClasses) =
                scanDexMethods(sources, xrefCandidates, methodDumps)
            // 1.7.1: reserve every compact reader row before class descriptions.
            val describeBudget = minOf(20000, maxOf(128, 59000 -
                methodSection.toByteArray(Charsets.UTF_8).size -
                stringSection.toByteArray(Charsets.UTF_8).size))
            val describeSection = describeXrefClasses(
                loader, xrefCandidates, methodDumps[stateClinitTarget], describeBudget)
            NotificationChecks.recordPresenceCandidates(
                presenceCandidateReport(
                    if (initialReason == 0) "cnf" else "loaded",
                    loaded, loadFail, scan,
                    budgetPresenceSection(stringSection + methodSection +
                        describeSection)))
            for ((_, c) in loaded) {
                if (c == null) continue
                val r = tryPresenceOn(c)
                if (r == -1) {
                    presenceAppliedUsers.add(userId)
                    NotificationChecks.probePresence(0)
                    Log.i(TAG, "Enabled background presence surface (scan) for Muse in Space $userId")
                    return
                }
                if (r != 0 && r != 1) reason = r
            }
            for (name in strongClasses) {
                val c = try {
                    loader.loadClass(name)
                } catch (t: Throwable) { null } ?: continue
                val r = tryPresenceOn(c)
                if (r == -1) {
                    presenceAppliedUsers.add(userId)
                    NotificationChecks.probePresence(0)
                    Log.i(TAG, "Enabled background presence surface (method scan) for Muse in Space $userId")
                    return
                }
                if (r != 0 && r != 1) reason = r
            }
            // 1.5.4: methods referencing the
            // presence_surface string with a
            // (String/Object, boolean) void signature
            // are the renamed entry candidates; try
            // them exactly.
            for (cand in xrefCandidates) {
                if (cand.target != "presence_surface") continue
                if (cand.returnDesc != "V") continue
                if (cand.params.size != 2) continue
                if (cand.params[1] != "Z") continue
                if (cand.params[0] != "Ljava/lang/String;" &&
                    cand.params[0] != "Ljava/lang/Object;") continue
                val c = try {
                    loader.loadClass(cand.className)
                } catch (t: Throwable) { null } ?: continue
                if (tryXrefMethod(c, cand)) {
                    presenceAppliedUsers.add(userId)
                    NotificationChecks.probePresence(0)
                    Log.i(TAG, "Enabled background presence surface (xref) for Muse in Space $userId")
                    return
                }
            }
        } catch (t: Throwable) {
            // reason already classified where possible
        }
        NotificationChecks.probePresence(1)
        NotificationChecks.probePresenceFail(reason)
        Log.w(TAG, "Could not enable Muse background presence in Space $userId reason=$reason")
    }

    // Returns -1 on success, else a failure category:
    // 1 no_method, 2 no_instance, 3 access, 4 invoke,
    // 5 other. Flexible: method name contains Presence
    // and Visible (or the exact original name), two
    // params (owner: String/Object/any supertype of
    // String, boolean/Boolean), INSTANCE field or
    // static method, non-public members via
    // setAccessible.
    private fun tryPresenceOn(clazz: Class<*>): Int {
        var sawMethod = false
        var reason = 1
        var c: Class<*>? = clazz
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) {
                val n = m.name
                if (!((n.startsWith("mark") || n.startsWith("set")) &&
                        n.contains("Presence") && n.contains("Visible"))) continue
                if (m.returnType != Void.TYPE &&
                    m.returnType != Unit::class.java) continue
                val p = m.parameterTypes
                if (p.size != 2) continue
                if (p[1] != Boolean::class.javaPrimitiveType &&
                    p[1] != Boolean::class.java) continue
                if (!p[0].isAssignableFrom(String::class.java)) continue
                sawMethod = true
                try {
                    m.isAccessible = true
                    val target: Any? =
                        if (java.lang.reflect.Modifier.isStatic(m.modifiers)) null
                        else presenceInstance(clazz)
                    if (!java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                        target == null) {
                        reason = 2
                        continue
                    }
                    m.invoke(target, MUSE_PRESENCE_OWNER, true)
                    return -1
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    reason = 4
                } catch (e: IllegalAccessException) {
                    reason = 3
                } catch (t: Throwable) {
                    if (reason == 1) reason = 5
                }
            }
            c = c.superclass
        }
        return if (sawMethod) reason else 1
    }

    // Exact-method variant for xref candidates: name
    // is obfuscated, signature already verified from
    // the dex method table.
    private fun tryXrefMethod(
        clazz: Class<*>, cand: XrefCandidate
    ): Boolean {
        // Exact overload only: declared in the xref
        // class, exact parameter types from the dex
        // signature, primitive boolean, void return.
        val wantFirst = if (cand.params[0] ==
            "Ljava/lang/String;") String::class.java
            else Any::class.java
        for (m in clazz.declaredMethods) {
            run {
                if (m.name != cand.methodName) return@run
                if (m.returnType != Void.TYPE) return@run
                val p = m.parameterTypes
                if (p.size != 2) return@run
                if (p[0] != wantFirst) return@run
                if (p[1] != Boolean::class.javaPrimitiveType)
                    return@run
                try {
                    m.isAccessible = true
                    val isStatic = java.lang.reflect.Modifier
                        .isStatic(m.modifiers)
                    val target: Any? =
                        if (isStatic) null else presenceInstance(clazz)
                    if (!isStatic && target == null) return@run
                    m.invoke(target, MUSE_PRESENCE_OWNER, true)
                    return true
                } catch (t: Throwable) {
                    // next overload
                }
            }
        }
        return false
    }

    private fun presenceInstance(clazz: Class<*>): Any? {
        var c: Class<*>? = clazz
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (!java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                if (!clazz.isAssignableFrom(f.type) &&
                    f.name != "INSTANCE") continue
                try {
                    f.isAccessible = true
                    val v = f.get(null)
                    if (v != null) return v
                } catch (t: Throwable) {
                    // try next field
                }
            }
            c = c.superclass
        }
        return null
    }

    // Full dex scan (1.5.1): every dex element of every
    // classloader in the chain, no entry budget, 60s
    // deadline on a background thread, candidate cap
    // 120. Coverage stats returned so the report header
    // can prove whether the scan actually finished:
    // complete only when every dex element was fully
    // enumerated with no deadline/cap/error.
    private data class PresenceScan(
        val names: List<String>,
        val dexTotal: Int,
        val dexScanned: Int,
        val entries: Long,
        val deadlineHit: Boolean,
        val capped: Boolean,
        val loaders: Int,
        val noPathList: Int,
        val dexNull: Int,
        val dexErrors: Int,
        val dexNames: List<String>
    ) {
        val complete: Boolean
            get() = !deadlineHit && !capped && dexErrors == 0 &&
                dexScanned == dexTotal
        fun stats(): String =
            "dex=" + dexScanned + "/" + dexTotal +
            " entries=" + entries +
            " deadline_hit=" + (if (deadlineHit) 1 else 0) +
            " capped=" + (if (capped) 1 else 0) +
            " loaders=" + loaders +
            " no_pathlist=" + noPathList +
            " dex_null=" + dexNull +
            " dex_err=" + dexErrors
    }

    private fun scanPresenceCandidates(loader: ClassLoader): PresenceScan {
        val found = LinkedHashSet<String>()
        var dexScanned = 0
        var entries = 0L
        var deadlineHit = false
        var capped = false
        var loaders = 0
        var noPathList = 0
        var dexNull = 0
        var dexErrors = 0
        val deadline = System.currentTimeMillis() + 60000
        // Phase 1: collect every dex file up front so
        // dexTotal covers parent loaders too, even when
        // the deadline/cap stops phase 2 early. A loader
        // with no pathList field at all (boot loader) is
        // counted separately, not as an error; a present
        // but null/unreadable pathList is an error, so
        // complete=1 cannot hide an uninspected loader.
        val dexFiles = ArrayList<dalvik.system.DexFile>()
        try {
            var cl: ClassLoader? = loader
            while (cl != null) {
                loaders++
                val pathListField = findField(cl.javaClass, "pathList")
                if (pathListField == null) {
                    noPathList++
                } else {
                    val pathList = try {
                        pathListField.isAccessible = true
                        pathListField.get(cl)
                    } catch (t: Throwable) {
                        dexErrors++
                        null
                    }
                    val elements = if (pathList == null) null else try {
                        val elementsField =
                            findField(pathList.javaClass, "dexElements")
                        elementsField?.let {
                            it.isAccessible = true
                            it.get(pathList) as? Array<*>
                        }
                    } catch (t: Throwable) {
                        dexErrors++
                        null
                    }
                    if (pathList != null && elements == null) {
                        dexErrors++
                    }
                    if (elements != null) {
                        for (el in elements) {
                            if (el == null) continue
                            val dexField = findField(el.javaClass, "dexFile")
                            var dexReadFailed = false
                            val dex = try {
                                dexField?.let {
                                    it.isAccessible = true
                                    it.get(el) as? dalvik.system.DexFile
                                }
                            } catch (t: Throwable) {
                                dexReadFailed = true
                                null
                            }
                            // Resource-only elements have a
                            // null dexFile by design; that is
                            // not an error and must not block
                            // complete=1 (1.5.1 miscounted
                            // these and the new report never
                            // replaced the old one).
                            if (dexReadFailed) dexErrors++
                            else if (dex == null) dexNull++
                            else dexFiles.add(dex)
                        }
                    }
                }
                cl = cl.parent
            }
        } catch (t: Throwable) {
            dexErrors++
        }
        // Phase 2: enumerate entries.
        for (dex in dexFiles) {
            if (deadlineHit || capped) break
            var exhausted = true
            try {
                val names = dex.entries()
                var sinceCheck = 0
                while (names.hasMoreElements()) {
                    if (++sinceCheck >= 4096) {
                        sinceCheck = 0
                        if (System.currentTimeMillis() >= deadline) {
                            deadlineHit = true
                            exhausted = false
                            break
                        }
                    }
                    entries++
                    val name = names.nextElement()
                    val low = name.lowercase()
                    // 1.5.2 widened: lifecycle/presence
                    // in any package, or aura surface/
                    // visibility/foreground/background.
                    if (((low.contains("lifecycle") ||
                            low.contains("presence")) ||
                        (low.contains("aura") &&
                            (low.contains("surface") ||
                                low.contains("visibility") ||
                                low.contains("foreground") ||
                                low.contains("background")))) &&
                        !name.contains("$")) {
                        found.add(name)
                        if (found.size >= 120) {
                            capped = true
                            exhausted = false
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                dexErrors++
                exhausted = false
            }
            if (exhausted) dexScanned++
        }
        return PresenceScan(found.toList(), dexFiles.size,
            dexScanned, entries, deadlineHit, capped,
            loaders, noPathList, dexNull, dexErrors,
            dexFiles.mapNotNull {
                try { it.name } catch (t: Throwable) { null }
            })
    }

    // 1.4.9/1.5.0: candidate report for diagnostics. Ranked,
    // order, no timestamps (content compare dedupes
    // across profiles). Method filter is record-only
    // and wider than the try pattern. Own-declared
    // methods first, then keyword priority, then
    // signature; matched/omitted counts recorded so
    // the 20 cap cannot silently hide the entry.
    // Bounded by a deadline checked between classes;
    // complete=0 marks a partial report.
    private fun presenceCandidateReport(
        originalState: String,
        loaded: List<Pair<String, Class<*>?>>,
        loadFail: Map<String, String>,
        scan: PresenceScan,
        methodSection: String
    ): String {
        // 1.5.0: the 1.4.9 report could reach 60k chars
        // and pushed the whole diagnostic export over
        // its 80 KiB limit (too_large, nothing reached
        // Drive). Budget the details: describe every
        // candidate, rank by relevance, keep full detail
        // for the strongest ones within a byte budget, and
        // list the rest by name only so no candidate
        // name is lost. complete= still means the scan
        // itself finished; details_omitted= says how
        // many classes were name-only.
        val deadline = System.currentTimeMillis() + 20000
        data class Entry(val name: String, val text: String, val score: Int)
        val entries = ArrayList<Entry>()
        var complete = if (scan.complete) 1 else 0
        if (methodSection.contains("presence_sections_omitted=")) complete = 0
        for (i in loaded.indices) {
            val (name, c) = loaded[i]
            if (System.currentTimeMillis() > deadline) {
                complete = 0
                for (j in i until loaded.size) {
                    entries.add(Entry(loaded[j].first, "", -2))
                }
                break
            }
            if (c == null) {
                entries.add(Entry(name,
                    name + " load_fail=" +
                        (loadFail[name] ?: "other") + "\n", -1))
                continue
            }
            try {
                val (text, score) = describePresenceCandidate(c)
                entries.add(Entry(name, text, score))
            } catch (t: Throwable) {
                entries.add(Entry(name,
                    name + " describe_fail=" +
                        (if (t is LinkageError) "linkage" else "other") +
                        "\n", -1))
            }
        }
        entries.sortWith(compareByDescending<Entry> { it.score }
            .thenBy { it.name })
        val body = StringBuilder(methodSection)
        // Byte budget (not chars) with space reserved for
        // the header and every candidate name, so the
        // omitted-names tail can never be cut off by
        // the display/export caps downstream.
        fun utf8(text: String) =
            text.toByteArray(Charsets.UTF_8).size
        var reserve = 900 + utf8(methodSection)
        for (entry in entries) reserve += utf8(entry.name) + 1
        // 1.7.1: compact readers have no row/byte cutoff. Class descriptions
        // use the remaining scan-section budget, within the shared 60k guard.
        // Keep at most 14k of legacy reflection details; reserve names first.
        val detailBudget = maxOf(0, minOf(14000,
            NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES - reserve))
        var used = 0
        val omitted = ArrayList<String>()
        for (entry in entries) {
            val entryBytes = utf8(entry.text)
            if (entry.text.isNotEmpty() &&
                used + entryBytes <= detailBudget) {
                body.append(entry.text)
                used += entryBytes
            } else {
                omitted.add(entry.name)
            }
        }
        if (omitted.isNotEmpty()) {
            body.append("details omitted for export budget")
                .append(" (names only):\n")
            val nameBudget = maxOf(0,
                NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES -
                    utf8(methodSection) - 900)
            var namesOmitted = 0
            for (name in omitted) {
                if (utf8(body.toString()) - utf8(methodSection) + utf8(name) + 1 > nameBudget) {
                    namesOmitted++
                } else body.append(name).append('\n')
            }
            if (namesOmitted > 0) body.append("candidate names omitted=")
                .append(namesOmitted).append('\n')
        }
        return "scan=(lifecycle|presence)|aura+(surface|visibility|foreground|background) inner excluded " +
            scan.stats() +
            " candidates=" + loaded.size +
            " complete=" + complete +
            " budgeted=1 details_omitted=" + omitted.size +
            " original=" + PRESENCE_CLASS + ":" + originalState +
            "\n" + body.toString()
    }

    // 1.5.2 dex method-table scan. Parses classes*.dex
    // from the guest APK/splits (and DexFile names) and
    // collects methods whose name contains "Presence",
    // strong when it also contains "Visible". Returns
    // the report section (byte-capped, strong first)
    // and the strong defining class names to try.
    // Bounds-checked throughout; a malformed dex counts
    // as an error, never a crash. Names/signatures only.
    private data class XrefCandidate(
        val className: String,
        val methodName: String,
        val params: List<String>,
        val returnDesc: String,
        val access: Int,
        val target: String,
        val invokes: List<String> = emptyList()
    )

    // Producers reserve the first 58k for ordered evidence, before legacy class details.
    // Whole lines only: source evidence leads, then flow and presence before legacy dumps.
    private fun budgetPresenceSection(text: String): String {
        if (text.toByteArray(Charsets.UTF_8).size <= 58000) return text
        val out = StringBuilder()
        var bytes = 0
        var omitted = 0
        var full = false
        for (line in text.lineSequence()) {
            val size = line.toByteArray(Charsets.UTF_8).size + 1
            if (full || bytes + size > 57900) { omitted++; full = true }
            else { out.append(line).append('\n'); bytes += size }
        }
        return out.append("presence_sections_omitted=").append(omitted).append('\n').toString()
    }

    private data class DexMethodHit(
        val clazz: String, val name: String,
        val sig: String, val strong: Boolean
    )

    // 1.5.8: exact DEX descriptors, including return types and staticness.
    // These targets are diagnostic only; never add them to presence tries.
    private val gatewayDumpClass =
        "Lcom/facebook/aura/gateway/HatchGatewayConnection;"
    private val gatewayDumpSignatures = linkedMapOf(
        "A01(LX/4ue;)Lcom/facebook/aura/gateway/HatchGatewayConnection;" to true,
        "A02(Lcom/facebook/aura/gateway/HatchGatewayConnection;)Lcom/facebook/aura/gateway/connection/ConnectionEngine;" to true,
        "A0B(LX/6z2;Lcom/facebook/aura/gateway/HatchGatewayConnection;Ljava/lang/String;Z)Z" to true,
        "A0Y(Ljava/lang/String;)V" to false,
        "A0Z(Ljava/lang/String;)V" to false,
        "A0a(Ljava/lang/String;)V" to false,
        "A0e(Ljava/lang/String;)Z" to false
    )
    // Engine signatures are not established yet: match these names only in
    // this exact class, and retain the full descriptor/access of each overload.
    private val engineDumpClass =
        "Lcom/facebook/aura/gateway/connection/ConnectionEngine;"
    private val engineDumpNames = linkedSetOf("A05", "A06", "A02", "A09")
    // 1.6.5: discover full descriptors from DEX, never invoke these entries.
    private val managerDumpClass =
        "Lcom/facebook/aura/gateway/service/HatchGatewayServiceManager;"
    // 1.7.3: diagnostic-only entry clues, independent of string-xref discovery.
    private val presenceDumpClass = "LX/7Ub;"
    private val hostDumpClass =
        "Lcom/facebook/aura/gateway/HatchGatewayConnection\$GatewayConnectionEngineHost;"
    // 1.7.4: runtime names and metadata only; these never enter presence tries.
    private val leaseClassName = listOf("X", "5sf").joinToString(".")
    private val leaseContextName = listOf("X", "1D4").joinToString(".")
    private val leaseDumpClass = "L" + leaseClassName.replace('.', '/') + ";"
    private val leaseContextClass = "L" + leaseContextName.replace('.', '/') + ";"
    private val leaseStringTargets = linkedSetOf("presence_surface", "host_lease", "operation_lease")

    // 1.8.5: bounded static evidence only. Each lane has its own reservation;
    // noise in one lane cannot evict posts, exact lease entries or release pairs.
    private class ProbeRows(private val lanes: List<String>, private val limit: Int = 24) {
        private val rows = lanes.associateWith { linkedMapOf<String, Int>() }
        private val dropped = lanes.associateWith { 0L }.toMutableMap()
        fun add(lane: String, line: String, priority: Int = 1) {
            val values = rows.getValue(lane)
            if (line in values) return
            if (line.toByteArray(Charsets.UTF_8).size > 1536) {
                dropped[lane] = dropped.getValue(lane) + 1; return
            }
            if (values.size >= limit) {
                dropped[lane] = dropped.getValue(lane) + 1
                val weakest = values.minByOrNull { it.value }!!
                if (weakest.value >= priority) return
                values.remove(weakest.key)
            }
            values[line] = priority
        }
        fun report(budget: Int): String = buildString {
            val share = (budget - lanes.size * 100) / lanes.size
            for (lane in lanes) {
                var bytes = 0
                var omitted = dropped.getValue(lane)
                val body = StringBuilder()
                for ((line, _) in rows.getValue(lane).entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })) {
                    val size = line.toByteArray(Charsets.UTF_8).size + 1
                    if (bytes + size > share) omitted++ else { body.append(line).append('\n'); bytes += size }
                }
                append("probe_lane ").append(lane).append(" retained=").append(rows.getValue(lane).size)
                    .append(" lines_omitted=").append(omitted).append('\n').append(body)
            }
        }
        fun copyInto(target: ProbeRows) {
            for (lane in lanes) {
                for ((line, priority) in rows.getValue(lane)) target.add(lane, line, priority)
                target.dropped[lane] = target.dropped.getValue(lane) + dropped.getValue(lane)
            }
        }
    }

    private class NotificationPostScan {
        val rows = ProbeRows(listOf("post", "builder", "channel", "pending_intent", "extras", "deep_link"))
        var codeMethods = 0L
        var invokes = 0L
        var frameworkCalls = 0L
        var strings = 0L
        var posts = 0L
        fun report(deadlineHit: Boolean, complete: Boolean = false): String =
            "method_dump notification_post_v1 found=$posts read_only=1 values=0 static_evidence=1" +
                " complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n" +
                "notification_control code_methods=$codeMethods invokes=$invokes framework_calls=$frameworkCalls" +
                " const_strings=$strings zero_hits=not_proof_of_absence\n" + rows.report(7800)
    }

    // Exact DEX owners only. These never enter reflection discovery or presence tries.
    private val notificationDumpClasses = linkedSetOf("LX/6he;", "LX/6ke;", "LX/6kf;", "LX/1Rm;", "LX/6gR;")

    private class NotificationDumpClass {
        // Separate lanes protect signatures and extra keys from invoke-heavy methods.
        val rows = ProbeRows(listOf("signature", "invoke", "extras"), 256)
        val methods = linkedSetOf<String>()
        private val invokeTargets = linkedSetOf<String>()
        var methodsDropped = 0L
        var invokes = 0L
        var extras = 0L
        fun method(signature: String, access: Int, code: Boolean) {
            if (signature in methods) return
            if (methods.size >= 256 || signature.length > 1024) { methodsDropped++; return }
            methods.add(signature)
            rows.add("signature", "notification_signature $signature access=$access code=${if (code) 1 else 0}")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int, key: String?) {
            invokes++
            // Preserve distinct full targets before repeated sites, regardless of
            // framework/guest/java/kotlin owner; early call spam cannot hide late APIs.
            val priority = if (target.length <= 1024 && target !in invokeTargets && invokeTargets.size < 256) {
                invokeTargets.add(target); 2
            } else 1
            rows.add("invoke", "notification_invoke caller=$caller pc=$pc opcode=$opcode target=$target", priority)
            if (key != null) {
                extras++
                rows.add("extras", "notification_extra_key caller=$caller pc=$pc target=$target key=$key relation=operand")
            }
        }
    }

    private class NotificationDumpScan {
        val classes = linkedMapOf<String, NotificationDumpClass>()
    }

    private fun describeNotificationDump(scan: NotificationDumpScan, deadlineHit: Boolean, complete: Boolean): String {
        val found = scan.classes.values.sumOf { it.methods.size }
        val out = StringBuilder("method_dump notification_dump_v1 found=$found targets=5" +
            " read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1" +
            " scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
        // Each exact owner has its own budget. Full DEX descriptors are never abbreviated;
        // omitted rows and unobserved classes are explicit, including partial scans.
        for (owner in notificationDumpClasses) {
            val entry = scan.classes[owner]
            out.append("notification_class ").append(owner).append(" observed=").append(if (entry == null) 0 else 1)
                .append(" methods=").append(entry?.methods?.size ?: 0)
                .append(" methods_dropped=").append(entry?.methodsDropped ?: 0)
                .append(" invokes=").append(entry?.invokes ?: 0).append(" extras=").append(entry?.extras ?: 0).append('\n')
            if (entry != null) out.append(entry.rows.report(3000))
        }
        return out.append("notification_dump_v1 zero_hits=not_proof_of_absence\n").toString()
    }

    private fun notificationExtraKey(target: String, args: List<Int>, literals: Map<Int, String>): String? {
        val owner = target.substringBefore(';') + ";"
        val method = target.substringAfter(";.").substringBefore('(')
        if (owner !in setOf("Landroid/content/Intent;", "Landroid/os/Bundle;", "Landroid/os/BaseBundle;")) return null
        if (!target.contains("(Ljava/lang/String;")) return null
        if (!(method.startsWith("put") || method.startsWith("get") || method in setOf("hasExtra", "containsKey", "remove", "removeExtra"))) return null
        return args.getOrNull(1)?.let { literals[it] }?.takeIf { notificationKey(it) }
    }

    // 1.8.5: DEX metadata and reverse invokes only; never load or construct the model.
    private val notificationModelClass = "LX/6hh;"
    private fun notificationModelTarget(owner: String, name: String): String? = when {
        owner == notificationModelClass && name == "<init>" -> "construct"
        owner == "LX/6he;" && name in setOf("A00", "A01", "A05") -> name
        else -> null
    }

    private fun notificationModelKeyLane(key: String): String? {
        val words = key.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase().split('_', '.')
        return when {
            "session" in words -> "session"
            words.any { it in setOf("chat", "conversation", "thread") } -> "chat"
            "target" in words -> "target"
            else -> null
        }
    }

    private class NotificationModelScan {
        // Independent reservations: model bodies cannot evict signatures, callers
        // or operand keys. All code is scanned even after the detail lanes fill.
        val metadata = ProbeRows(listOf("field", "signature", "body"), 256)
        val callers = ProbeRows(listOf("construct", "A00", "A01", "A05"), 256)
        val extras = ProbeRows(listOf("session", "chat", "target"), 256)
        var observed = false
        var fields = 0L
        var methods = 0L
        var codeMethods = 0L
        var callSites = 0L
        var callerMethods = 0L
        fun report(deadlineHit: Boolean, complete: Boolean): String =
            "method_dump notif_model_v1 found=${fields + methods + callSites} owner=LX/6hh;" +
                " read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1" +
                " scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n" +
                "notif_model_control observed=${if (observed) 1 else 0} fields=$fields methods=$methods" +
                " code_methods=$codeMethods call_sites=$callSites caller_methods=$callerMethods" +
                " counts=observations zero_hits=not_proof_of_absence\n" +
                metadata.report(3000) + callers.report(4800) + extras.report(3000)
    }

    // 1.8.6: exact coroutine metadata and static invokes; no guest execution.
    private val notificationCallerClasses get() = NotificationCallerScan.owners

    private fun notificationBuilder(target: String): Boolean = target.substringBefore(';') + ";" in setOf(
        "Landroid/app/Notification\$Builder;", "Landroidx/core/app/NotificationCompat\$Builder;",
        "Landroid/support/v4/app/NotificationCompat\$Builder;")

    // Classify constants without retaining their values, even identifier-shaped message text.
    private fun notificationStringCategory(value: String): String = when {
        value.isEmpty() -> "empty"
        value.contains(Regex("(?i)token|secret|password|auth|cookie|credential|bearer")) -> "sensitive"
        value.contains("://") -> "uri"
        !notificationKey(value) -> "text"
        notificationModelKeyLane(value) != null -> notificationModelKeyLane(value)!!
        value.contains("notification", ignoreCase = true) -> "notification"
        else -> "identifier"
    }

    private class NotificationCallerClass {
        // Each owner and evidence category has a reservation. Generic invoke spam
        // cannot hide late builders, operand keys, constructors or string categories.
        val rows = ProbeRows(listOf("builder", "extras", "strings", "caller", "field", "constructor", "suspend", "invoke"), 256)
        private val targets = linkedSetOf<String>()
        private val builderTargets = linkedSetOf<String>()
        private val constructors = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var methods = 0L
        var invokes = 0L
        var strings = 0L
        var callSites = 0L
        fun construct(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in constructors) return
            if (identity.length <= 2048 && constructors.size < 256) constructors.add(identity)
            rows.add("caller", "notif_caller_construct caller=$caller access=$access pc=$pc opcode=$opcode target=$target")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int, key: String?, builder: Boolean) {
            invokes++
            val seen = if (builder) builderTargets else targets
            val priority = if (target.length <= 1024 && target !in seen && seen.size < 256) {
                seen.add(target); 2
            } else 1
            val detail = "caller=$caller pc=$pc opcode=$opcode target=$target"
            if (builder) rows.add("builder", "notif_caller_builder $detail", priority)
            else rows.add("invoke", "notif_caller_invoke $detail", priority)
            if (key != null) rows.add("extras", "notif_caller_extra_key $detail key=$key relation=operand")
        }
    }

    private class NotificationCallerScan {
        companion object { val owners = linkedSetOf("LX/7UH;", "LX/4eB;") }
        val classes = linkedMapOf<String, NotificationCallerClass>()
        fun entry(owner: String) = classes.getOrPut(owner) { NotificationCallerClass() }
        fun report(deadlineHit: Boolean, complete: Boolean): String = buildString {
            val found = classes.values.sumOf { it.fields + it.methods + it.callSites }
            append("method_dump notif_caller_v1 found=$found targets=2 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            for (owner in owners) {
                val entry = classes[owner]
                append("notif_caller_control owner=$owner observed=${if (entry?.observed == true) 1 else 0}")
                append(" fields=${entry?.fields ?: 0} methods=${entry?.methods ?: 0} invokes=${entry?.invokes ?: 0}")
                append(" const_strings=${entry?.strings ?: 0} call_sites=${entry?.callSites ?: 0}\n")
                if (entry != null) append(entry.rows.report(6400))
            }
            append("notif_caller_v1 counts=observations zero_hits=not_proof_of_absence\n")
        }
    }

    // 1.8.7: DEX-only FCM entry evidence. Resolve inheritance after all sources,
    // so a subclass may precede its parent in another classes*.dex or split.
    private class FcmEntryScan {
        companion object {
            const val service = "Lcom/google/firebase/messaging/FirebaseMessagingService;"
            const val remote = "Lcom/google/firebase/messaging/RemoteMessage;"
            val callbacks = setOf("onMessageReceived(" + remote + ")V", "onNewToken(Ljava/lang/String;)V")
        }
        private val parents = linkedMapOf<String, String>()
        private val entries = linkedMapOf<String, Pair<String, ProbeRows>>()
        private val rows = ProbeRows(listOf("getter", "hatch_notif", "channel"), 128)
        var classesDropped = 0L
        var entriesDropped = 0L
        var getters = 0L
        var strings = 0L
        var channels = 0L
        fun parent(owner: String, parent: String) {
            if (owner.length > 512 || parent.length > 512 || parents.size >= 131072 && owner !in parents) {
                classesDropped++; return
            }
            parents[owner] = parent
        }
        fun entry(owner: String, signature: String, access: Long, code: Boolean, virtual: Boolean): ProbeRows? {
            if (!virtual || access and 10L != 0L || signature !in callbacks || owner == service) return null
            val caller = "$owner.$signature"
            entries[caller]?.let { return it.second }
            if (entries.size >= 256 || caller.length > 1024) { entriesDropped++; return null }
            val body = ProbeRows(listOf("entry_invoke"), 32)
            entries[caller] = "fcm_override caller=$caller access=$access code=${if (code) 1 else 0}" to body
            return body
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int, body: ProbeRows?, getter: Boolean, important: Boolean) {
            if (getter) {
                getters++
                rows.add("getter", "fcm_getter caller=$caller pc=$pc opcode=$opcode target=$target")
            }
            body?.add("entry_invoke", "fcm_entry_invoke caller=$caller pc=$pc opcode=$opcode target=$target",
                if (getter || important) 3 else 1)
        }
        fun hatch(caller: String, pc: Int, exact: Boolean) {
            strings++
            // Do not export suffixes: a prefix match can contain arbitrary content.
            rows.add("hatch_notif", "fcm_hatch_notif caller=$caller pc=$pc key=hatch_notif match=${if (exact) "exact" else "prefix"}")
        }
        fun channel(caller: String, target: String, pc: Int, id: String?) {
            channels++
            rows.add("channel", "fcm_channel caller=$caller pc=$pc target=$target channel_id=${id ?: "unknown"} relation=operand",
                if (id == null) 1 else 3)
        }
        fun report(deadlineHit: Boolean, complete: Boolean): String {
            val resolved = hashMapOf(service to true, "Ljava/lang/Object;" to false)
            fun subclass(owner: String): Boolean? {
                val path = linkedSetOf<String>()
                var current = owner
                while (current !in resolved) {
                    if (!path.add(current) || path.size > 128) return null
                    current = parents[current] ?: return null
                }
                val result = resolved.getValue(current)
                for (item in path) resolved[item] = result
                return result
            }
            val metadata = ProbeRows(listOf("subclass", "on_message", "on_token"), 128)
            val invokes = ProbeRows(listOf("entry_invoke"), 128)
            var subclasses = 0L
            var overrides = 0L
            var unresolved = 0L
            for ((owner, parent) in parents) if (owner != service && subclass(owner) == true) {
                subclasses++
                metadata.add("subclass", "fcm_subclass owner=$owner super=$parent base=$service")
            }
            for ((caller, entry) in entries) {
                val owner = caller.substringBefore(';') + ";"
                when (subclass(owner)) {
                    true -> {
                        overrides++
                        metadata.add(if (caller.substringAfter(";.").startsWith("onMessageReceived(")) "on_message" else "on_token", entry.first)
                        entry.second.copyInto(invokes)
                    }
                    null -> unresolved++
                    false -> Unit
                }
            }
            return "method_dump fcm_entry_v1 found=${subclasses + overrides + getters + strings + channels}" +
                " read_only=1 values=0 content=0 tokens=0 guest_invocation=0 static_evidence=1" +
                " scan_complete=${if (complete && classesDropped == 0L && entriesDropped == 0L && unresolved == 0L) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n" +
                "fcm_control classes=${parents.size} subclasses=$subclasses overrides=$overrides getters=$getters" +
                " hatch_notif_xrefs=$strings channel_calls=$channels classes_dropped=$classesDropped entries_dropped=$entriesDropped" +
                " hierarchy_unresolved=$unresolved counts=observations zero_hits=not_proof_of_absence\n" +
                metadata.report(3000) + rows.report(3600) + invokes.report(1400)
        }
    }

    private fun fcmGetter(target: String): Boolean {
        val owner = target.substringBefore(';') + ";"
        val signature = target.substringAfter(";.")
        return owner in setOf(FcmEntryScan.remote, "Lcom/google/firebase/messaging/RemoteMessage\$Notification;") &&
            signature.startsWith("get") && signature.contains("()") && !signature.endsWith("()V")
    }

    private fun fcmChannelArgument(target: String): Int? = when {
        target == "Landroid/app/NotificationChannel;.<init>(Ljava/lang/String;Ljava/lang/CharSequence;I)V" -> 1
        notificationBuilder(target) && target.substringAfter(";.").startsWith("setChannelId(Ljava/lang/String;)") -> 1
        notificationBuilder(target) && target.substringAfter(";.") == "<init>(Landroid/content/Context;Ljava/lang/String;)V" -> 2
        else -> null
    }

    // 1.8.8: exact builder owners, DEX metadata/operands only; never guest discovery.
    private val notificationBuilderClasses get() = NotificationBuilderScan.owners

    private fun notificationBuilderKey(target: String, args: List<Int>, literals: Map<Int, String>): String? {
        notificationExtraKey(target, args, literals)?.let { return it }
        // FCM data-map / JSON lookups are keys only when the exact key operand
        // has the hatch_notif prefix. Arbitrary prefix strings are never exported.
        val signature = target.substringAfter(";.")
        val owner = target.substringBefore(';') + ";"
        val keyLookup = owner in setOf("Ljava/util/Map;", "Ljava/util/HashMap;", "Landroid/util/ArrayMap;") &&
            signature in setOf("get(Ljava/lang/Object;)Ljava/lang/Object;", "containsKey(Ljava/lang/Object;)Z") ||
            owner == "Lorg/json/JSONObject;" && signature.startsWith("optString(Ljava/lang/String;") ||
            owner == "Lorg/json/JSONObject;" && signature == "getString(Ljava/lang/String;)Ljava/lang/String;"
        if (!keyLookup) return null
        return args.getOrNull(1)?.let { literals[it] }?.takeIf { it.startsWith("hatch_notif") && notificationKey(it) }
    }

    private class NotificationBuilderClass {
        val rows = ProbeRows(listOf("hatch_notif", "builder", "pending_intent", "extras", "caller", "field", "signature", "invoke"), 256)
        private val targets = hashMapOf<String, MutableSet<String>>()
        private val callers = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var methods = 0L
        var invokes = 0L
        var extras = 0L
        var callSites = 0L
        private fun priority(lane: String, target: String): Int {
            val seen = targets.getOrPut(lane) { linkedSetOf() }
            return if (target.length <= 1024 && target !in seen && seen.size < 256) {
                seen.add(target); 2
            } else 1
        }
        fun caller(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in callers) return
            if (identity.length <= 2048 && callers.size < 256) callers.add(identity)
            rows.add("caller", "notif_builder_caller caller=$caller access=$access pc=$pc opcode=$opcode target=$target",
                priority("caller", target))
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int, key: String?, builder: Boolean) {
            invokes++
            val detail = "caller=$caller pc=$pc opcode=$opcode target=$target"
            val pending = target.startsWith("Landroid/app/PendingIntent;.")
            when {
                builder -> rows.add("builder", "notif_builder_builder $detail", priority("builder", target))
                pending -> rows.add("pending_intent", "notif_builder_pending_intent $detail", priority("pending_intent", target))
                else -> rows.add("invoke", "notif_builder_invoke $detail", priority("invoke", target))
            }
            if (key != null) {
                extras++
                if (key.startsWith("hatch_notif"))
                    rows.add("hatch_notif", "notif_builder_hatch_notif $detail key=$key relation=operand", priority("hatch_notif", key))
                else rows.add("extras", "notif_builder_extra_key $detail key=$key relation=operand", priority("extras", key))
            }
        }
    }

    private class NotificationBuilderScan {
        companion object { val owners = linkedSetOf("LX/6gB;", "LX/1S3;") }
        val classes = linkedMapOf<String, NotificationBuilderClass>()
        fun entry(owner: String) = classes.getOrPut(owner) { NotificationBuilderClass() }
        fun report(deadlineHit: Boolean, complete: Boolean): String = buildString {
            val found = classes.values.sumOf { it.fields + it.methods + it.callSites }
            append("method_dump notif_builder_v1 found=$found targets=2 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            for (owner in owners) {
                val entry = classes[owner]
                append("notif_builder_control owner=$owner observed=${if (entry?.observed == true) 1 else 0}")
                append(" fields=${entry?.fields ?: 0} methods=${entry?.methods ?: 0} invokes=${entry?.invokes ?: 0}")
                append(" extras=${entry?.extras ?: 0} call_sites=${entry?.callSites ?: 0}\n")
                if (entry != null) append(entry.rows.report(6400))
            }
            append("notif_builder_v1 counts=observations zero_hits=not_proof_of_absence\n")
        }
    }

    // 1.9.10: resolve push-origin case from DEX types; literals leave only as fixed categories.
    // Never load, initialize or invoke the origin class, or read runtime field values.
    private class PushOriginScan {
        companion object {
            const val owner = "LX/5uf;"
            // The device owner differs only in case. Normalize representation for
            // discovery, then retain the actual type IDs and spelling in every lane.
            fun ownerDescriptor(value: String): String {
                if (value.startsWith("[")) return value
                val name = if (value.startsWith("L") && value.endsWith(";"))
                    value.substring(1, value.length - 1) else value
                return "L" + name.replace('.', '/') + ";"
            }
            fun matchesOwner(value: String): Boolean = ownerDescriptor(value).equals(owner, ignoreCase = true)
            fun stringCategory(value: String): String = PushHandlerScan.stringCategory(value)
        }
        val rows = ProbeRows(listOf("field", "constructor", "method", "invoke", "caller", "string"), 256)
        private val targets = linkedSetOf<String>()
        private val callers = linkedSetOf<String>()
        private val categories = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var constructors = 0L
        var methods = 0L
        var invokes = 0L
        var callSites = 0L
        var strings = 0L
        var dexFiles = 0L
        var typeRefs = 0L
        var normalizedTypeRefs = 0L
        var caseOnlyTypeRefs = 0L
        var methodRefs = 0L
        var classDefs = 0L
        // Only fixed-length case/separator variants of owner can enter this set.
        // Keep all matches explicit; never collapse distinct DEX identities.
        private val resolvedDescriptors = sortedSetOf<String>()
        fun typeReference(descriptor: String): Boolean {
            if (!matchesOwner(descriptor)) return false
            val normalized = ownerDescriptor(descriptor)
            resolvedDescriptors.add(descriptor)
            typeRefs++
            if (descriptor != normalized) normalizedTypeRefs++
            if (normalized != owner) caseOnlyTypeRefs++
            return true
        }
        fun method(signature: String, name: String, access: Long, code: Boolean) {
            val lane = if (name == "<init>") { constructors++; "constructor" } else { methods++; "method" }
            rows.add(lane, "push_origin_signature $signature access=$access code=${if (code) 1 else 0} kind=$lane")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int) {
            invokes++
            val priority = if (target.length <= 1024 && target !in targets && targets.size < 256) {
                targets.add(target); 2
            } else 1
            rows.add("invoke", "push_origin_invoke caller=$caller pc=$pc opcode=$opcode target=$target", priority)
        }
        fun caller(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in callers) return
            if (identity.length <= 2048 && callers.size < 256) callers.add(identity)
            rows.add("caller", "push_origin_caller caller=$caller access=$access pc=$pc opcode=$opcode target=$target")
        }
        fun constant(caller: String, value: String, pc: Int, opcode: Int) {
            strings++
            val category = stringCategory(value)
            val priority = if (categories.add(category)) 2 else 1
            rows.add("string", "push_origin_string caller=$caller pc=$pc opcode=$opcode category=$category", priority)
        }
        fun report(deadlineHit: Boolean, complete: Boolean, byteBudget: Int = 11000): String = buildString {
            val found = fields + constructors + methods + invokes + callSites + strings
            append("method_dump push_origin_v1 found=$found targets=1 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            append("push_origin_control owner=$owner observed=${if (observed) 1 else 0}")
            append(" fields=$fields constructors=$constructors methods=$methods invokes=$invokes call_sites=$callSites const_strings=$strings\n")
            append("push_origin_match_v1 dex_files=$dexFiles type_refs=$typeRefs normalized_type_refs=$normalizedTypeRefs")
            append(" case_only_type_refs=$caseOnlyTypeRefs method_refs=$methodRefs class_defs=$classDefs case_sensitive=0\n")
            append("push_origin_resolution_v1 requested_descriptor=$owner resolved_descriptor=${resolvedDescriptors.joinToString(",").ifEmpty { "none" }} candidates=${resolvedDescriptors.size}\n")
            append(rows.report(byteBudget - 1000))
            append("push_origin_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only\n")
        }
    }

    // 1.9.12: loss-accounted rows. Scanning and displaying evidence have separate
    // limits; neither a row cap nor export fitting may masquerade as a full list.
    private class ExactProbeRows {
        private val rows = linkedSetOf<String>()
        private var dropped = 0L
        var rowCapDropped = 0L; private set
        var longLineDropped = 0L; private set
        fun add(line: String) {
            if (line in rows) return
            if (rows.size >= 2048) { dropped++; rowCapDropped++; return }
            if (line.toByteArray(Charsets.UTF_8).size > 1536) { dropped++; longLineDropped++; return }
            rows.add(line)
        }
        fun render(budget: Int): Pair<String, Long> {
            val body = StringBuilder()
            var remaining = budget
            var omitted = dropped
            for (line in rows) {
                val bytes = line.toByteArray(Charsets.UTF_8).size + 1
                if (bytes > remaining) omitted++ else { body.append(line).append('\n'); remaining -= bytes }
            }
            return body.toString() to omitted
        }
    }

    // Independent from the retained origin/chain collectors, including acquisition time.
    // These are static references, not proof of scheduling or runtime reachability.
    private class PushReferenceScan {
        companion object {
            const val REPORT_BYTES = 24000
            fun upstreamType(value: String) = PushOriginScan.ownerDescriptor(value.trimStart('['))
                .equals("LX/7UA;", ignoreCase = true)
            fun singletonField(owner: String, name: String) =
                PushOriginScan.matchesOwner(owner) && name.equals("A00", ignoreCase = true)
        }
        val singleton = ExactProbeRows()
        val upstream = ExactProbeRows()
        val failures = ExactProbeRows()
        val targets = linkedSetOf<String>()
        val targetDefinitions = linkedSetOf<String>()
        var targetsDropped = 0L
        var singletonSites = 0L
        var upstreamSites = 0L
        var classesTotal = 0L
        var classesScanned = 0L
        var hopClassesScanned = 0L
        var sourcesTotal = 0
        val sourcesFinished = IntArray(2)
        var dexFiles = 0L
        var errors = 0L
        var deadlineHit = false
        var inventoryComplete = true
        var targetScope = false
        var pass = 0

        fun recordInvoke(location: String, caller: String, target: String, pc: Int, op: Int) {
            singleton.add("push_refs_singleton_invoke $location depth=$pass caller=$caller pc=$pc opcode=$op target=$target")
            if (pass == 0 && target.startsWith("L") && target !in targets) {
                if (targets.size < 128 && target.length <= 1024) targets.add(target) else targetsDropped++
            }
        }

        fun report(): String {
            val acquisitionComplete = !deadlineHit && errors == 0L && inventoryComplete && dexFiles > 0 &&
                sourcesFinished.all { it == sourcesTotal } && classesScanned == classesTotal &&
                hopClassesScanned == classesTotal
            val status = failures.render(1000)
            return buildString {
                append("push_refs_coverage_v1920 classes_scanned=$classesScanned/$classesTotal")
                append(" class_percent=${if (classesTotal == 0L) 0 else classesScanned * 100 / classesTotal} denominator=${if (targetScope) "target_dex" else "known_dex"} scope=${if (targetScope) "target_dex" else "provided_dex"}")
                append(" source_inventory_complete=${if (inventoryComplete) 1 else 0} sources_completed=${sourcesFinished[0]}/$sourcesTotal")
                append(" hop_sources_completed=${sourcesFinished[1]}/$sourcesTotal hop_classes_scanned=$hopClassesScanned/$classesTotal")
                append(" dex_files=$dexFiles errors=$errors acquisition_complete=${if (acquisitionComplete) 1 else 0}\n")
                for ((lane, rows) in listOf("singleton" to singleton, "upstream" to upstream)) {
                    val rendered = rows.render(9000)
                    val reasons = mutableListOf<String>()
                    if (deadlineHit) reasons.add("deadline")
                    if (errors > 0) reasons.add("source_or_parse_error")
                    if (!acquisitionComplete && !deadlineHit && errors == 0L) reasons.add("source_incomplete")
                    if (rows.rowCapDropped > 0) reasons.add("row_cap")
                    if (rows.longLineDropped > 0) reasons.add("line_byte_cap")
                    if (rendered.second > rows.rowCapDropped + rows.longLineDropped || status.second > 0) reasons.add("output_budget")
                    if (lane == "singleton" && targetsDropped > 0) reasons.add("one_hop_target_cap")
                    append("push_refs_${lane}_v1920 scan_complete=${if (reasons.isEmpty()) 1 else 0}")
                    append(" deadline_hit=${if (deadlineHit) 1 else 0} reason=${reasons.joinToString(",").ifEmpty { "none" }}")
                    append(" reference_sites=${if (lane == "singleton") singletonSites else upstreamSites}")
                    append(" lines_omitted=${rendered.second} row_cap_dropped=${rows.rowCapDropped} line_byte_dropped=${rows.longLineDropped}\n")
                    append(rendered.first)
                }
                append("push_refs_one_hop targets=${targets.size} defined=${targetDefinitions.size} targets_dropped=$targetsDropped")
                append(" unresolved=${targets.count { it !in targetDefinitions }} depth_limit=1\n")
                append(status.first)
                append("push_refs_status lines_omitted=${status.second} reason=${if (status.second > 0) "output_budget" else "none"}\n")
                append("push_refs_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0")
                append(" dispatch=explicit_dex_references dynamic_dispatch=not_inferred zero_hits=not_proof_of_absence\n")
            }
        }
    }

    // 1.9.20: exact Aura identities, priority definitions and bounded upstream lanes.
    // Ak5 is a method, not permission to expand every use of its owner interface.
    private class AttachUpstreamScan(val activeLane: String? = null) {
        companion object {
            const val REPORT_BYTES = 44000
            const val HANDLER = "Lcom/facebook/aura/notifications/push/AuraPushHandler;"
            const val MODEL = "LX/73x;"
            const val PUSH_MODEL = "LX/6V0;"
            const val A06 = "$HANDLER.A06(LX/6V0;LX/6Ba;Ljava/lang/String;ZZ)V"
            const val A02 = "$HANDLER.A02(LX/6Uw;$HANDLER$PUSH_MODEL" + "LX/6Ba;Ljava/lang/String;LX/2XT;)V"
            const val EVENT = "Lcom/facebook/aura/gateway/connection/ConnectionEvent\$LifecycleChanged;"
            // Each critical question owns a clock and an output pool, before the rest.
            val lanes = listOf("ak5", "a02", "6v0", "5v1", "a06", "73x", "attach")
            fun same(actual: String, requested: String) = actual == requested
            fun simple(actual: String, requested: String) =
                actual.substringAfterLast('/').removeSuffix(";") == requested
            fun modelLane(type: String): String? = when (type) { MODEL -> "73x"; PUSH_MODEL -> "a06"; else -> null }
            fun json(type: String) = type == "Lcom/google/gson/JsonObject;" || type == "Lorg/json/JSONObject;"
            // Owner, name, parameter order and return type are all case-sensitive.
            fun ak5(owner: String, name: String, params: List<String>, result: String) =
                owner == HANDLER && name == "Ak5" && result == "V" && params.size == 3 &&
                    simple(params[0], "PushInfraMetaData") && params[1] == "Ljava/lang/String;" && params[2] == "Lorg/json/JSONObject;"
            fun attachment(actual: String) = simple(actual, "HatchNodeClientAttachment")
            fun function(actual: String) = same(actual, "Lkotlin/jvm/functions/Function0;") ||
                same(actual, "Lkotlin/jvm/functions/Function1;")
            fun constructorType(actual: String) = same(actual, "LX/5u0;") || same(actual, "LX/5v1;")
            val attachOwners = listOf("LX/5uF;", "LX/6LX;", "LX/6LY;", "LX/5u0;", "LX/5v1;")
            fun attachOwner(actual: String) = attachment(actual) || attachOwners.any { same(actual, it) }
            fun release(name: String) = name.lowercase(java.util.Locale.ROOT) in
                listOf("release", "detach", "close", "dispose", "cancel", "oncleared", "unregister", "unregistercallback", "unregisterlistener", "removecallbacks")
            fun scheduling(owner: String, name: String) = owner == "LX/6LX;" && name == "A6S"
            fun attachMethod(owner: String, name: String) = owner == "LX/5v1;" || scheduling(owner, name) ||
                attachOwner(owner) && release(name) || owner == "LX/5uF;" && name == "run"
            fun priorityOwner(owner: String, lane: String?) = when (lane) {
                "a02" -> owner == HANDLER
                "6v0" -> owner == PUSH_MODEL
                "5v1" -> owner == "LX/5v1;"
                "a06" -> owner == HANDLER || owner == PUSH_MODEL
                "ak5" -> owner == HANDLER
                "73x" -> owner == MODEL
                "attach" -> attachOwner(owner)
                else -> owner == HANDLER || modelLane(owner) != null || attachOwner(owner)
            }
            fun request(actual: String): String? = when {
                same(actual, HANDLER) -> HANDLER
                same(actual, MODEL) -> MODEL
                same(actual, PUSH_MODEL) -> PUSH_MODEL
                same(actual, EVENT) -> EVENT
                attachOwners.any { same(actual, it) } -> attachOwners.first { same(actual, it) }
                attachment(actual) -> "HatchNodeClientAttachment"
                simple(actual, "JsonObject") -> "JsonObject"
                function(actual) -> "Function0/Function1"
                else -> null
            }
        }
        val references = lanes.associateWith { ExactProbeRows() }
        val dumps = lanes.associateWith { ExactProbeRows() }
        val resolutions = lanes.associateWith { ExactProbeRows() }
        val details = lanes.associateWith { ExactProbeRows() }
        val handleRelease = ExactProbeRows()
        val modelJson = ExactProbeRows()
        val registrations = ExactProbeRows()
        val attachRoots = listOf("run", "schedule", "fields", "handles", "release").associateWith { ExactProbeRows() }
        val upstreamRoots = listOf("callers", "a02", "model", "json").associateWith { ExactProbeRows() }
        val sites = lanes.associateWith { longArrayOf(0) }
        val targets = lanes.associateWith { linkedSetOf<String>() }
        val definitions = lanes.associateWith { linkedSetOf<String>() }
        val targetsDropped = lanes.associateWith { longArrayOf(0) }
        // Identity sets never cap silently: table acquisition has its own deadline.
        val priorityMethods = hashSetOf<String>()
        val seenSites = hashSetOf<String>()
        val factoryLanes = linkedMapOf<String, String>()
        val inventoriedDex = linkedSetOf<String>()
        val failures = ExactProbeRows()
        var pass = 0
        var sourcesTotal = 0
        val sourcesFinished = IntArray(3)
        val classesScanned = LongArray(3)
        var classesTotal = 0L
        var dexFiles = 0L
        var errors = 0L
        var deadlineHit = false
        var inventoryComplete = true
        fun enabled(lane: String) = activeLane == null || activeLane == lane ||
            lane == "a06" && activeLane in listOf("a02", "6v0") || lane == "attach" && activeLane == "5v1"
        fun referenceLane(lane: String, caller: String, target: String): String = when {
            lane == "a06" && (target == A02 || caller == A02) -> "a02"
            lane == "a06" && (target == PUSH_MODEL || target.startsWith("$PUSH_MODEL.") ||
                caller.startsWith("$PUSH_MODEL.") || factoryLanes[target] == "a06" || factoryLanes[caller] == "a06") -> "6v0"
            lane == "attach" && (caller.startsWith("LX/5v1;.") || target.startsWith("LX/5v1;.")) -> "5v1"
            else -> lane
        }
        fun accepts(lane: String) = activeLane == null || activeLane == lane
        fun referenceRows(lane: String, caller: String, target: String, kind: String): ExactProbeRows = when {
            lane == "ak5" && kind == "callback_registration" -> registrations
            lane == "a06" && kind == "upstream_invoke" -> upstreamRoots.getValue("callers")
            kind == "model_definition" -> details.getValue(lane)
            lane == "a06" && (target == A02 || caller == A02) -> upstreamRoots.getValue("a02")
            lane == "a06" && kind.startsWith("json_model") -> upstreamRoots.getValue("json")
            lane == "a06" && (target == PUSH_MODEL || target.startsWith("$PUSH_MODEL.") || caller.startsWith("$PUSH_MODEL.")) -> upstreamRoots.getValue("model")
            lane == "attach" && (release(caller.substringAfter(";.").substringBefore('(')) || kind.startsWith("release")) -> attachRoots.getValue("release")
            lane == "attach" && (caller.startsWith("LX/5v1;.") || target.startsWith("LX/5v1;.")) -> attachRoots.getValue("handles")
            lane == "attach" && (kind.startsWith("scheduling") || caller.startsWith("LX/6LX;.A6S(")) -> attachRoots.getValue("schedule")
            else -> references.getValue(lane)
        }
        fun dump(lane: String, caller: String, line: String) {
            val owner = caller.substringBefore(";.") + ";"
            val name = caller.substringAfter(";.").substringBefore('(')
            val group = if (lane != "attach") null else when {
                same(owner, "LX/5uF;") && name == "run" -> "run"
                scheduling(owner, name) -> "schedule"
                release(name) -> "release"
                same(owner, "LX/5v1;") -> "handles"
                else -> null
            }
            (if (lane == "5v1" && release(name)) handleRelease else if (group != null) attachRoots.getValue(group) else if (lane == "a06" && caller == A02) upstreamRoots.getValue("a02")
                else if (lane == "a06" && owner == PUSH_MODEL) upstreamRoots.getValue("model") else dumps.getValue(lane)).add(line)
        }
        fun recordInvoke(lane: String, location: String, caller: String, target: String, pc: Int, op: Int) {
            if (!enabled(lane)) return
            dump(lane, caller, "attach_push_invoke lane=$lane $location depth=${(pass - 1).coerceAtLeast(0)} caller=$caller pc=$pc opcode=$op target=$target")
            val set = targets.getValue(lane)
            val owner = target.substringBefore(";.") + ";"
            val exactHop = lane in listOf("attach", "5v1") || lane in listOf("a06", "a02", "6v0") && (same(owner, HANDLER) || same(owner, PUSH_MODEL) || factoryLanes[target] == "a06") ||
                lane == "73x" && (same(owner, MODEL) || factoryLanes[target] == lane)
            if (pass <= 1 && exactHop && target.startsWith("L") && target !in set) {
                if (set.size < 128 && target.length <= 1024) set.add(target) else targetsDropped.getValue(lane)[0]++
            }
        }
        fun report(): String = buildString {
            val complete = !deadlineHit && errors == 0L && inventoryComplete && dexFiles > 0 &&
                sourcesFinished.all { it == sourcesTotal } && classesScanned.all { it == classesTotal }
            val status = failures.render(300)
            append("attach_push_coverage_v1920 classes_scanned=${classesScanned[1]}/$classesTotal")
            append(" class_percent=${if (classesTotal == 0L) 0 else classesScanned[1] * 100 / classesTotal} denominator=target_dex scope=target_dex")
            append(" inventory_classes_scanned=${classesScanned[0]}/$classesTotal hop_classes_scanned=${classesScanned[2]}/$classesTotal")
            append(" sources_completed=${sourcesFinished[1]}/$sourcesTotal inventory_sources_completed=${sourcesFinished[0]}/$sourcesTotal")
            append(" hop_sources_completed=${sourcesFinished[2]}/$sourcesTotal source_inventory_complete=${if (inventoryComplete) 1 else 0}")
            append(" dex_files=$dexFiles errors=$errors acquisition_complete=${if (complete) 1 else 0} lane=${activeLane ?: "all"}\n")
            for (lane in lanes.filter { accepts(it) }) {
                val roots = when (lane) {
                    "ak5" -> listOf(registrations)
                    "6v0" -> listOf(modelJson)
                    "5v1" -> listOf(handleRelease)
                    "attach" -> attachRoots.values.toList()
                    "a06" -> upstreamRoots.values.toList()
                    else -> emptyList()
                }
                val rows = listOf(references.getValue(lane), details.getValue(lane)) + roots +
                    listOf(dumps.getValue(lane), resolutions.getValue(lane))
                val limits = if (lane == "attach") listOf(700, 300, 900, 1200, 500, 500, 1200, 400, 300)
                    else if (lane == "a06") listOf(1000, 300, 300, 300, 300, 300, 1000, 300)
                    else if (lane == "5v1") listOf(800, 1800, 1800, 1800, 300)
                    else if (lane == "6v0") listOf(1800, 600, 700, 1500, 200)
                    else if (lane == "ak5") listOf(1200, 400, 1600, 1200, 400)
                    else listOf(2000, 400, 1200, 400)
                val rendered = rows.zip(limits).map { (r, limit) -> r.render(limit) }
                val omitted = rendered.sumOf { it.second }
                val rowCap = rows.sumOf { it.rowCapDropped }
                val byteCap = rows.sumOf { it.longLineDropped }
                val reasons = mutableListOf<String>()
                if (deadlineHit) reasons.add("deadline")
                if (errors > 0) reasons.add("source_or_parse_error")
                if (!complete && !deadlineHit && errors == 0L) reasons.add("source_incomplete")
                if (rowCap > 0) reasons.add("row_cap")
                if (byteCap > 0) reasons.add("line_byte_cap")
                if (omitted > rowCap + byteCap || status.second > 0) reasons.add("output_budget")
                if (targetsDropped.getValue(lane)[0] > 0) reasons.add("one_hop_target_cap")
                append("attach_push_${lane}_v1920 scan_complete=${if (reasons.isEmpty()) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}")
                append(" reason=${reasons.joinToString(",").ifEmpty { "none" }} reference_sites=${sites.getValue(lane)[0]}")
                append(" lines_omitted=$omitted row_cap_dropped=$rowCap line_byte_dropped=$byteCap\n")
                rendered.forEach { append(it.first) }
                append("attach_push_one_hop lane=$lane targets=${targets.getValue(lane).size} defined=${definitions.getValue(lane).size}")
                append(" targets_dropped=${targetsDropped.getValue(lane)[0]} unresolved=${targets.getValue(lane).count { it !in definitions.getValue(lane) }} depth_limit=1\n")
            }
            append(status.first)
            append("attach_push_status lines_omitted=${status.second} reason=${if (status.second > 0) "output_budget" else "none"}\n")
            append("attach_push_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0")
            append(" provenance=basic_block_static registration=argument_reference_only dynamic_dispatch=not_inferred zero_hits=not_proof_of_absence\n")
        }
    }

    private data class ProbeValue(val type: String, val source: String)

    private class PushChainScan {
        companion object {
            val owners = listOf("LX/BGH;", "LX/DHP;", "LX/3U8;")
            fun requested(owner: String) = owners.firstOrNull {
                PushOriginScan.ownerDescriptor(owner).equals(it, ignoreCase = true)
            }
        }
        val rows = owners.associateWith { ExactProbeRows() }
        val resolved = owners.associateWith { sortedSetOf<String>() }
        val defined = linkedSetOf<String>()
        val targets = linkedSetOf<String>()
        val targetDefinitions = linkedSetOf<String>()
        val hops = ExactProbeRows()
        val callers = ExactProbeRows()
        var targetsDropped = 0L
        var classesTotal = 0L
        var classesScanned = 0L
        var sourcesFinished = 0
        var sourcesTotal = 0
        var definitionsOnly = false
        var chainOnly = false
        var targetScope = false
        var inventoryComplete = true
        fun type(owner: String) { requested(owner)?.let { resolved.getValue(it).add(owner) } }
        fun recordInvoke(owner: String, caller: String, target: String, pc: Int, opcode: Int, hop: Boolean) {
            val line = "push_chain_invoke depth=${if (hop) 1 else 0} caller=$caller pc=$pc opcode=$opcode target=$target"
            if (hop) { hops.add(line); return }
            val request = requested(owner) ?: return
            rows.getValue(request).add(line)
            val name = caller.substringAfter(";.").substringBefore('(')
            if (request == "LX/BGH;" || name in listOf("A04", "A06")) {
                if (!target.startsWith("L") || target in targets) return
                if (targets.size < 128) targets.add(target) else targetsDropped++
            }
        }
        fun report(complete: Boolean, deadline: Boolean, errors: Long, budget: Int): String {
            val rootBudget = (budget - 4500) / 6
            val rendered = owners.associateWith { rows.getValue(it).render(rootBudget) }
            val unresolved = ExactProbeRows()
            for (target in targets) if (target !in targetDefinitions)
                unresolved.add("push_chain_unresolved target=$target reason=external_or_missing_or_unscanned")
            val missing = unresolved.render(rootBudget / 3)
            val hop = hops.render(rootBudget * 2 / 3)
            val calls = callers.render(rootBudget * 2)
            val omitted = rendered.values.sumOf { it.second } + hop.second + missing.second + calls.second
            val reasons = mutableListOf<String>()
            if (deadline) reasons.add("deadline")
            if (errors > 0) reasons.add("source_or_parse_error")
            if (!complete && !deadline && errors == 0L) reasons.add("source_incomplete")
            if (omitted > 0) reasons.add("output_budget")
            if (targetsDropped > 0) reasons.add("one_hop_target_cap")
            val full = complete && omitted == 0L && targetsDropped == 0L
            return buildString {
                append("method_dump push_chain_v1920 found=${defined.size} read_only=1 values=0 content=0 guest_invocation=0")
                append(" scan_complete=${if (full) 1 else 0} deadline_hit=${if (deadline) 1 else 0} reason=${reasons.joinToString(",").ifEmpty { "none" }}\n")
                append("push_chain_coverage sources_completed=$sourcesFinished/$sourcesTotal classes_scanned=$classesScanned/$classesTotal")
                append(" class_percent=${if (classesTotal == 0L) 0 else classesScanned * 100 / classesTotal} denominator=${if (targetScope) "target_dex" else "known_dex"} scope=${if (targetScope) "target_dex" else "provided_dex"}")
                append(" source_inventory_complete=${if (inventoryComplete && (complete || sourcesFinished == sourcesTotal && sourcesTotal > 0)) 1 else 0}\n")
                for (request in owners) {
                    append("push_chain_resolution requested_descriptor=$request resolved_descriptor=${resolved.getValue(request).joinToString(",").ifEmpty { "none" }}")
                    append(" defined=${resolved.getValue(request).count { it in defined }} lines_omitted=${rendered.getValue(request).second}\n")
                    append(rendered.getValue(request).first)
                }
                append("push_chain_one_hop targets=${targets.size} defined=${targetDefinitions.size} targets_dropped=$targetsDropped lines_omitted=${hop.second + missing.second}\n")
                append(missing.first).append(hop.first)
                append("push_origin_callers_v1920 scope=static_noarg_void_and_run scan_complete=${if (complete && calls.second == 0L) 1 else 0}")
                append(" reason=${if (!complete) (reasons.filter { it != "output_budget" && it != "one_hop_target_cap" } + if (calls.second > 0) listOf("output_budget") else emptyList()).joinToString(",") else if (calls.second > 0) "output_budget" else "none"}")
                append(" lines_omitted=${calls.second} dispatch=explicit_dex_invokes dynamic_dispatch=not_inferred\n")
                append(calls.first)
            }
        }
    }

    // 1.9.3: exact upstream push DEX metadata; literals leave only as fixed categories.
    // Never load, initialize or invoke the upstream class, or read runtime field values.
    private class PushUpstreamScan {
        companion object {
            const val owner = "LX/7UA;"
            fun stringCategory(value: String): String = PushHandlerScan.stringCategory(value)
        }
        val rows = ProbeRows(listOf("field", "constructor", "method", "invoke", "caller", "string"), 256)
        private val targets = linkedSetOf<String>()
        private val callers = linkedSetOf<String>()
        private val categories = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var constructors = 0L
        var methods = 0L
        var invokes = 0L
        var callSites = 0L
        var strings = 0L
        fun method(signature: String, name: String, access: Long, code: Boolean) {
            val lane = if (name == "<init>") { constructors++; "constructor" } else { methods++; "method" }
            rows.add(lane, "push_upstream_signature $signature access=$access code=${if (code) 1 else 0} kind=$lane")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int) {
            invokes++
            val priority = if (target.length <= 1024 && target !in targets && targets.size < 256) {
                targets.add(target); 2
            } else 1
            rows.add("invoke", "push_upstream_invoke caller=$caller pc=$pc opcode=$opcode target=$target", priority)
        }
        fun caller(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in callers) return
            if (identity.length <= 2048 && callers.size < 256) callers.add(identity)
            rows.add("caller", "push_upstream_caller caller=$caller access=$access pc=$pc opcode=$opcode target=$target")
        }
        fun constant(caller: String, value: String, pc: Int, opcode: Int) {
            strings++
            val category = stringCategory(value)
            val priority = if (categories.add(category)) 2 else 1
            rows.add("string", "push_upstream_string caller=$caller pc=$pc opcode=$opcode category=$category", priority)
        }
        fun report(deadlineHit: Boolean, complete: Boolean): String = buildString {
            val found = fields + constructors + methods + invokes + callSites + strings
            append("method_dump push_upstream_v1 found=$found targets=1 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            append("push_upstream_control owner=$owner observed=${if (observed) 1 else 0}")
            append(" fields=$fields constructors=$constructors methods=$methods invokes=$invokes call_sites=$callSites const_strings=$strings\n")
            append(rows.report(9000))
            append("push_upstream_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only\n")
        }
    }

    // 1.9.2: exact push-handler DEX metadata; literals leave only as fixed categories.
    // Never load, initialize or invoke the handler, or read runtime field values.
    private class PushHandlerScan {
        companion object {
            const val owner = "Lcom/facebook/aura/notifications/push/AuraPushHandler;"
            fun stringCategory(value: String): String {
                if (value.isEmpty()) return "empty"
                // Bound classification work; neither the literal nor its length is reported.
                if (value.length > 256) return "other"
                val low = value.lowercase(java.util.Locale.ROOT)
                return when {
                    listOf("token", "secret", "password", "auth", "credential", "cookie", "bearer").any { it in low } -> "credential"
                    "://" in value -> "uri"
                    '@' in value -> "address"
                    "notif" in low -> "notification"
                    "push" in low -> "push"
                    "message" in low -> "message"
                    listOf("thread", "conversation", "session").any { it in low } -> "conversation"
                    else -> "other"
                }
            }
        }
        val rows = ProbeRows(listOf("field", "constructor", "method", "invoke", "caller", "string"), 256)
        private val targets = linkedSetOf<String>()
        private val callers = linkedSetOf<String>()
        private val categories = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var constructors = 0L
        var methods = 0L
        var invokes = 0L
        var callSites = 0L
        var strings = 0L
        fun method(signature: String, name: String, access: Long, code: Boolean) {
            val lane = if (name == "<init>") { constructors++; "constructor" } else { methods++; "method" }
            rows.add(lane, "push_handler_signature $signature access=$access code=${if (code) 1 else 0} kind=$lane")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int) {
            invokes++
            val priority = if (target.length <= 1024 && target !in targets && targets.size < 256) {
                targets.add(target); 2
            } else 1
            rows.add("invoke", "push_handler_invoke caller=$caller pc=$pc opcode=$opcode target=$target", priority)
        }
        fun caller(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in callers) return
            if (identity.length <= 2048 && callers.size < 256) callers.add(identity)
            rows.add("caller", "push_handler_caller caller=$caller access=$access pc=$pc opcode=$opcode target=$target")
        }
        fun constant(caller: String, value: String, pc: Int, opcode: Int) {
            strings++
            val category = stringCategory(value)
            val priority = if (categories.add(category)) 2 else 1
            rows.add("string", "push_handler_string caller=$caller pc=$pc opcode=$opcode category=$category", priority)
        }
        fun report(deadlineHit: Boolean, complete: Boolean): String = buildString {
            val found = fields + constructors + methods + invokes + callSites + strings
            append("method_dump push_handler_v1 found=$found targets=1 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            append("push_handler_control owner=$owner observed=${if (observed) 1 else 0}")
            append(" fields=$fields constructors=$constructors methods=$methods invokes=$invokes call_sites=$callSites const_strings=$strings\n")
            append(rows.report(12500))
            append("push_handler_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only\n")
        }
    }

    // 1.9.1: exact source DEX metadata only; no values or guest execution.
    private class NotificationSourceClass(val source: Boolean) {
        val rows = ProbeRows(if (source) listOf("field", "constructor", "method", "invoke", "caller")
            else listOf("caller"), 256)
        private val targets = linkedSetOf<String>()
        private val callers = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var constructors = 0L
        var methods = 0L
        var invokes = 0L
        var callSites = 0L
        fun method(signature: String, name: String, access: Long, code: Boolean) {
            val lane = if (name == "<init>") { constructors++; "constructor" } else { methods++; "method" }
            rows.add(lane, "notif_source_signature $signature access=$access code=${if (code) 1 else 0} kind=$lane")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int) {
            invokes++
            val priority = if (target.length <= 1024 && target !in targets && targets.size < 256) {
                targets.add(target); 2
            } else 1
            rows.add("invoke", "notif_source_invoke caller=$caller pc=$pc opcode=$opcode target=$target", priority)
        }
        fun caller(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in callers) return
            if (identity.length <= 2048 && callers.size < 256) callers.add(identity)
            rows.add("caller", "notif_source_caller caller=$caller access=$access pc=$pc opcode=$opcode target=$target")
        }
    }

    private class NotificationSourceScan {
        companion object {
            val sources = linkedSetOf("LX/2Ax;", "LX/2BF;")
            val models = linkedSetOf("LX/4sB;", "LX/73x;", "LX/6gJ;")
            val owners = sources + models
        }
        val classes = linkedMapOf<String, NotificationSourceClass>()
        fun entry(owner: String) = classes.getOrPut(owner) { NotificationSourceClass(owner in sources) }
        fun report(deadlineHit: Boolean, complete: Boolean): String = buildString {
            val found = classes.values.sumOf { it.fields + it.constructors + it.methods + it.invokes + it.callSites }
            append("method_dump notif_source_v1 found=$found targets=5 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            for (owner in owners) {
                val entry = classes[owner]
                append("notif_source_control owner=$owner observed=${if (entry?.observed == true) 1 else 0}")
                append(" fields=${entry?.fields ?: 0} constructors=${entry?.constructors ?: 0} methods=${entry?.methods ?: 0}")
                append(" invokes=${entry?.invokes ?: 0} call_sites=${entry?.callSites ?: 0}\n")
                if (entry != null) append(entry.rows.report(if (owner in sources) 4000 else 1000))
            }
            append("notif_source_v1 counts=observations zero_hits=not_proof_of_absence\n")
        }
    }

    // 1.8.9: exact flow/model DEX metadata only; never load, initialize or invoke guests.
    private val notificationFlowClasses get() = NotificationFlowScan.owners

    private class NotificationFlowClass(val flow: Boolean) {
        // Emit bodies, reverse calls and each model have independent reservations.
        val rows = ProbeRows(if (flow) listOf("field", "constructor", "emit", "invoke", "caller")
            else listOf("field", "constructor"), 256)
        private val targets = linkedSetOf<String>()
        private val callers = linkedSetOf<String>()
        var observed = false
        var fields = 0L
        var constructors = 0L
        var emits = 0L
        var invokes = 0L
        var callSites = 0L
        fun method(signature: String, name: String, access: Long, code: Boolean) {
            val lane = when {
                name == "<init>" -> { constructors++; "constructor" }
                flow && name == "emit" -> { emits++; "emit" }
                else -> return
            }
            rows.add(lane, "notif_flow_signature $signature access=$access code=${if (code) 1 else 0} kind=$lane")
        }
        fun call(caller: String, target: String, pc: Int, opcode: Int) {
            invokes++
            // Preserve late distinct targets even after repeated invoke sites fill a lane.
            val priority = if (target.length <= 1024 && target !in targets && targets.size < 256) {
                targets.add(target); 2
            } else 1
            rows.add("invoke", "notif_flow_invoke caller=$caller pc=$pc opcode=$opcode target=$target", priority)
        }
        fun caller(caller: String, target: String, access: Long, pc: Int, opcode: Int) {
            callSites++
            val identity = "$caller->$target"
            if (identity in callers) return
            if (identity.length <= 2048 && callers.size < 256) callers.add(identity)
            rows.add("caller", "notif_flow_caller caller=$caller access=$access pc=$pc opcode=$opcode target=$target")
        }
    }

    private class NotificationFlowScan {
        companion object {
            const val flowOwner = "LX/29F;"
            val owners = linkedSetOf(flowOwner, "LX/4sB;", "LX/73x;", "LX/6gJ;")
        }
        val classes = linkedMapOf<String, NotificationFlowClass>()
        fun entry(owner: String) = classes.getOrPut(owner) { NotificationFlowClass(owner == flowOwner) }
        fun report(deadlineHit: Boolean, complete: Boolean): String = buildString {
            val found = classes.values.sumOf { it.fields + it.constructors + it.emits + it.callSites }
            append("method_dump notif_flow_v1 found=$found targets=4 read_only=1 values=0 content=0 guest_invocation=0 static_evidence=1")
            append(" scan_complete=${if (complete) 1 else 0} deadline_hit=${if (deadlineHit) 1 else 0}\n")
            for (owner in owners) {
                val entry = classes[owner]
                append("notif_flow_control owner=$owner observed=${if (entry?.observed == true) 1 else 0}")
                append(" fields=${entry?.fields ?: 0} constructors=${entry?.constructors ?: 0} emits=${entry?.emits ?: 0}")
                append(" invokes=${entry?.invokes ?: 0} call_sites=${entry?.callSites ?: 0}\n")
                // Keep origin/upstream/handler/source/flow reservations inside 58k.
                // Including headers: 11000 + 10000 + 13500 + 13000 + 9500 = 57000.
                if (entry != null) append(entry.rows.report(if (owner == flowOwner) 5000 else 1000))
            }
            append("notif_flow_v1 counts=observations zero_hits=not_proof_of_absence\n")
        }
    }

    private fun guestProbeOwner(owner: String): Boolean =
        !owner.startsWith("Ltop/niunaijun/") && !owner.startsWith("Landroid/") &&
            !owner.startsWith("Landroidx/") && !owner.startsWith("Ljava/") && !owner.startsWith("Lkotlin/")

    // Only identifier-shaped API operands may leave the scanner. No URI suffix,
    // title/body string, token value or arbitrary const-string is retained.
    private fun notificationKey(value: String): Boolean = value.length in 1..80 &&
        Regex("[A-Za-z][A-Za-z0-9_.]{0,79}").matches(value) &&
        !Regex("[0-9]{4,}").containsMatchIn(value) &&
        !Regex("(?i)token|secret|password|auth|cookie|credential|bearer").containsMatchIn(value)

    private fun notificationCall(scan: NotificationPostScan, caller: String, target: String, pc: Int,
            args: List<Int>, literals: Map<Int, String>, numbers: Map<Int, Int>) {
        scan.invokes++
        val owner = target.substringBefore(';') + ";"
        val method = target.substringAfter(";.").substringBefore('(')
        if (owner.startsWith("Landroid/")) scan.frameworkCalls++
        val builder = owner in setOf("Landroid/app/Notification\$Builder;",
            "Landroidx/core/app/NotificationCompat\$Builder;", "Landroid/support/v4/app/NotificationCompat\$Builder;")
        val manager = owner in setOf("Landroid/app/NotificationManager;", "Landroidx/core/app/NotificationManagerCompat;",
            "Landroid/support/v4/app/NotificationManagerCompat;")
        fun row(lane: String, detail: String = "", priority: Int = 1) = scan.rows.add(lane,
            "notification_$lane caller=$caller pc=$pc target=$target$detail", priority)
        fun key(index: Int) = args.getOrNull(index)?.let { literals[it] }?.takeIf { notificationKey(it) }
        fun importance(index: Int): String = when (args.getOrNull(index)?.let { numbers[it] }) {
            0 -> "none"; 1 -> "min"; 2 -> "low"; 3 -> "default"; 4 -> "high"; 5 -> "max"; else -> "unknown"
        }
        if (manager && method == "notify" && target.contains("Landroid/app/Notification;")) {
            scan.posts++; row("post", " message_kind=unknown")
        }
        if (builder && method in setOf("<init>", "build", "setContentIntent", "setCategory", "setChannelId")) {
            val category = args.getOrNull(1)?.let { literals[it] }
            row("builder", if (method == "setCategory") " category=" + (if (category == "msg") "message" else "unknown") else "", if (method in setOf("build", "setCategory", "setContentIntent")) 3 else 1)
            if (method == "setChannelId" || method == "<init>" && target.contains("Landroid/content/Context;Ljava/lang/String;"))
                row("channel", " channel_key=" + (key(if (method == "<init>") 2 else 1) ?: "unknown"))
        }
        if (owner == "Landroid/app/NotificationChannel;" && method in setOf("<init>", "setImportance"))
            row("channel", " channel_key=" + (if (method == "<init>") key(1) ?: "unknown" else "unknown") +
                " importance=" + importance(if (method == "<init>") 3 else 1))
        if (owner == "Landroid/app/PendingIntent;" && method in setOf("getActivity", "getActivities", "getBroadcast", "getService", "getForegroundService"))
            row("pending_intent", " extras_relation=same_method_candidate")
        if (owner in setOf("Landroid/content/Intent;", "Landroid/os/Bundle;") &&
            (method.startsWith("put") || method.startsWith("get") || method == "hasExtra") && target.contains("(Ljava/lang/String;"))
            key(1)?.let { row("extras", " key=$it relation=operand") }
        if (owner == "Landroid/content/Intent;" && method in setOf("getData", "getDataString", "setData") ||
            owner == "Landroid/net/Uri;" && method in setOf("parse", "getScheme", "getHost", "getPath"))
            row("deep_link", " relation=handler_candidate")
    }

    private class LeaseEntryScan {
        val rows = ProbeRows(listOf("A00", "A01", "A02", "release", "surface"), 24)
        var invokes = 0L
        var entryHits = 0L
        fun report(): String = "lease_entry_control invokes=$invokes entry_hits=$entryHits" +
            " pairing=static_candidate runtime_state=unknown\n" + rows.report(5800)
    }

    private fun leaseEntryCall(scan: LeaseEntryScan, caller: String, target: String, pc: Int) {
        scan.invokes++
        val owner = target.substringBefore(';') + ";"
        val name = target.substringAfter(";.").substringBefore('(')
        if (owner == "LX/6fe;" && name !in setOf("<init>", "<clinit>", "equals", "hashCode", "toString")) {
            val lane = if (name in setOf("A00", "A01", "A02")) name else "release"
            if (lane != "release") scan.entryHits++
            scan.rows.add(lane, "lease_caller caller=$caller pc=$pc target=$target kind=" +
                (if (lane == "release") "paired_method_candidate" else "entry"),
                if (probeCallKind(target) == "release") 3 else 2)
        }
        val nearGateway = caller.startsWith("Lcom/facebook/aura/gateway/") || owner.startsWith("Lcom/facebook/aura/gateway/")
        if (nearGateway && (name.contains("register", true) || name.contains("surface", true) ||
                owner.contains("Surface") || owner.contains("Lease")))
            scan.rows.add("surface", "surface_registration caller=$caller pc=$pc target=$target relation=candidate")
    }

    // 1.8.0: DEX-only evidence. Never enters reflection loading or guest dispatch.
    private val presenceProbeClasses = linkedSetOf("LX/6fe;", "LX/6fg;", "LX/7Uv;",
        leaseDumpClass, gatewayDumpClass, hostDumpClass, engineDumpClass)
    private fun namedPresenceProbe(owner: String): Boolean {
        val name = owner.substringAfterLast('/').lowercase()
        return owner in presenceProbeClasses ||
            (owner.startsWith("Lcom/facebook/aura/gateway/") &&
                (name.contains("lease") || name.contains("surface") || name.contains("presence") || name.contains("transport")))
    }
    private class PresenceProbeClass {
        val methods = LinkedHashMap<String, GatewayMethodDump>()
        var dropped = 0L
    }
    private class PresenceProbeScan {
        val classes = LinkedHashMap<String, PresenceProbeClass>()
        var dropped = 0L
        val leaseEntry = LeaseEntryScan()
    }
    private fun recordPresenceProbe(scan: PresenceProbeScan, owner: String, entry: PresenceProbeClass) {
        if (owner.startsWith("Ltop/niunaijun/") || scan.classes.containsKey(owner)) return
        if (owner.length > 512 || (owner !in presenceProbeClasses &&
                scan.classes.keys.count { it !in presenceProbeClasses } >= 12)) { scan.dropped++; return }
        scan.classes[owner] = entry
    }

    private fun probePriority(dump: GatewayMethodDump): Int =
        dump.fields.size * 4 + dump.decisions.size * 2 + dump.invokes.count { probeCallKind(it) != "call" } * 8

    private fun probeMethodPriority(signature: String, dump: GatewayMethodDump): Int =
        probePriority(dump) + when {
            signature.startsWith("LX/6fe;.") && signature.substringAfter(";.").substringBefore('(') in setOf("A00", "A01", "A02") -> 10000
            probeCallKind(signature) != "call" -> 1000
            else -> 0
        }

    private fun probeCallKind(signature: String): String {
        val low = signature.lowercase()
        return when {
            listOf("release", ".close(", ".remove(", ".unregister(", ".dispose(").any { it in low } -> "release"
            signature.startsWith("LX/6fe;.") && signature.substringAfter(";.").substringBefore('(') in setOf("A00", "A01", "A02") -> "lease_entry"
            listOf("acquire", ".put(", ".add(").any { it in low } -> "lease_write"
            "register" in low && ("surface" in low || "gateway" in low) -> "surface_registration"
            "snapshot" in low || signature.startsWith(gatewayDumpClass + ".A03(") -> "snapshot"
            "transport" in low || "sendpresence" in low || "publishpresence" in low -> "transport"
            else -> "call"
        }
    }

    private fun describePresenceProbe(scan: PresenceProbeScan, deadlineHit: Boolean): String {
        val out = StringBuilder("method_dump presence_probe_v4 found=" + scan.classes.values.sumOf { it.methods.size } +
            " classes=" + scan.classes.size + " classes_dropped=" + scan.dropped +
            " deadline_hit=" + (if (deadlineHit) 1 else 0) + " read_only=1 values=0 static_evidence=1\n")
        out.append(scan.leaseEntry.report())
        val dynamic = scan.classes.keys.filter { it !in presenceProbeClasses }.sorted()
        var omitted = 0L
        // Correlation uses exact field descriptors shared by writers and snapshot readers.
        // These are code sites, not a claim about runtime lease state or branch outcomes.
        val accesses = scan.classes.values.flatMap { it.methods.values }.flatMap { it.fields }.groupBy { it.field }
        var correlationBytes = 0
        for ((field, sites) in accesses.toSortedMap()) {
            if (sites.none { it.write } || sites.none { !it.write }) continue
            val line = "probe_correlate field=" + field + " writes=" + sites.count { it.write } +
                " reads=" + sites.count { !it.write } + "\n"
            val size = line.toByteArray(Charsets.UTF_8).size
            if (correlationBytes + size > 1200) omitted++ else { out.append(line); correlationBytes += size }
        }
        for (owner in presenceProbeClasses + dynamic) {
            // Independent shares and priority selection protect late release/transport methods.
            val budget = if (owner in presenceProbeClasses) 1200 else 2000 / maxOf(1, dynamic.size)
            val entry = scan.classes[owner]
            val header = "probe_class " + owner + " methods=" + (entry?.methods?.size ?: 0) +
                " dropped=" + (entry?.dropped ?: 0) + "\n"
            var bytes = header.toByteArray(Charsets.UTF_8).size
            if (bytes > budget) { omitted++; continue }
            out.append(header)
            fun line(value: String) {
                val size = value.toByteArray(Charsets.UTF_8).size
                if (bytes + size > budget) omitted++ else { out.append(value); bytes += size }
            }
            val ranked = entry?.methods.orEmpty().entries.sortedWith(
                compareByDescending<Map.Entry<String, GatewayMethodDump>> { probeMethodPriority(it.key, it.value) }.thenBy { it.key })
            var headerBytes = 0
            for ((signature, dump) in ranked) {
                val value = "probe_dump " + shortFieldReader(signature) + " access=" + dump.access +
                    " invokes_dropped=" + dump.invokesDropped + " evidence_dropped=" + dump.evidenceDropped + "\n"
                val size = value.toByteArray(Charsets.UTF_8).size
                if (headerBytes + size > budget / 3) omitted++ else { line(value); headerBytes += size }
            }
            // Important calls first; then interleave each method's field/branch sites.
            // Ordinary call spam can never consume the release/transport budget.
            for ((signature, dump) in ranked) for ((index, invoke) in dump.invokes.withIndex()) {
                if (probeCallKind(invoke) == "call") continue
                line("  probe_invoke " + shortFieldReader(signature) + " kind=" + probeCallKind(invoke) +
                    " -> " + shortFieldReader(invoke) + " pc=" + (dump.invokePcs.getOrNull(index) ?: -1) + "\n")
            }
            for (row in 0 until 24) for ((signature, dump) in ranked) {
                val caller = shortFieldReader(signature)
                dump.fields.getOrNull(row)?.let { field ->
                    line("  probe_field " + caller + " pc=" + field.pc +
                        (if (field.write) " write " else " read ") + field.field + "\n")
                }
                dump.decisions.getOrNull(row)?.let { line("  probe_decision " + caller + " " + it + "\n") }
            }
            for (row in 0 until 40) for ((signature, dump) in ranked) {
                val invoke = dump.invokes.getOrNull(row) ?: continue
                if (probeCallKind(invoke) == "call") line("  probe_invoke " + shortFieldReader(signature) +
                    " kind=call -> " + shortFieldReader(invoke) + " pc=" + (dump.invokePcs.getOrNull(row) ?: -1) + "\n")
            }
        }
        return out.append("presence_probe_v4 lines_omitted=").append(omitted).append('\n').toString()
    }

    // 1.8.2: static guest DEX strings and adjacent Intent getter operands only.
    // Schemes are candidates, never launched. No URI tails, values or guest invocation.
    private class SessionLinkScan {
        val keys = linkedSetOf<String>()
        val schemes = linkedSetOf<String>()
        val readers = linkedMapOf<String, MutableSet<String>>()
        var dropped = 0
        fun key(value: String): Boolean = value.length <= 80 && Regex(
            "(?i)(?:[a-z][a-z0-9_]*\\.)*(?:extra[_.]?)?(?:session|chat|conversation)[_.]?id").matches(value)
        fun literal(value: String): String? {
            if (key(value)) {
                if (value !in keys && keys.size >= 32) { dropped++; return null }
                keys.add(value); return value
            }
            val scheme = Regex("^([a-z][a-z0-9+.-]{1,31})://").find(value)?.groupValues?.get(1)
            if (scheme != null && scheme !in setOf("http", "https", "file", "content")) {
                if (schemes.size < 16) schemes.add(scheme) else if (scheme !in schemes) dropped++
            }
            return null
        }
        fun reader(key: String, caller: String) {
            if (key !in keys || !this.key(key) || caller.startsWith("Ltop/niunaijun/")) return
            val owners = readers.getOrPut(key) { linkedSetOf() }
            if (caller.length <= 512 && owners.size < 8) owners.add(caller) else dropped++
        }
        fun report(complete: Boolean): String {
            val proven = readers.filterValues { it.isNotEmpty() }.keys
            val selected = proven.singleOrNull()?.takeIf { complete && dropped == 0 }
            val out = StringBuilder("session_link_v1 read_only=1 values=0 complete=" +
                (if (complete) 1 else 0) + " dropped=" + dropped + "\n")
            out.append("session_link_selected=").append(selected ?: "none").append('\n')
            for (key in keys.sorted()) {
                out.append("session_link_key ").append(key).append(" getter_hits=")
                    .append(readers[key]?.size ?: 0).append('\n')
            }
            for (scheme in schemes.sorted()) out.append("session_link_scheme ").append(scheme).append('\n')
            return out.toString()
        }
    }

    private fun isLeaseDumpMethod(name: String, params: List<String>): Boolean =
        name == "A00" && params.size == 3 && params[0] == leaseContextClass &&
            params[1].startsWith("L") && params[1].endsWith("/HatchScreen;") &&
            params[2] == "Ljava/util/Map;"
    private val gatewayEngineTarget = gatewayDumpClass + "." +
        gatewayDumpSignatures.keys.single { it.startsWith("A02(") }
    // 1.6.0: established by the LifecycleChanged constructor callers in 1.5.9.
    // Match the exact descriptor for both the body and reverse invoke xrefs.
    private val engineA0ASignature = "A0A()V"
    private val engineA0ATarget = engineDumpClass + "." + engineA0ASignature
    private val lifecycleStateClass = "LX/6yp;"
    private val stateClinitTarget = lifecycleStateClass + ".<clinit>()V"
    // 1.6.4: exact eight-boolean state constructor; diagnostic reverse xref only.
    private val stateConstructorSignature = "<init>(ZZZZZZZZ)V"
    private val stateConstructorTarget = lifecycleStateClass + "." + stateConstructorSignature
    private val lifecycleEventClasses = linkedSetOf(
        "Lcom/facebook/aura/gateway/connection/ConnectionEvent\$LifecycleChanged;",
        "Lcom/facebook/aura/gateway/connection/ConnectionEvent\$PauseRequested;",
        "Lcom/facebook/aura/gateway/connection/ConnectionEvent\$PauseDetected;"
    )
    private data class CallerXref(
        val access: Int,
        val constructors: List<String>,
        val invokes: List<String>,
        val invokesDropped: Int,
        val engineA0A: Boolean = false,
        val stateConstructor: Boolean = false
    )
    private data class PresenceEntryCaller(
        val access: Int, val targets: List<String>, val targetsDropped: Int
    )
    private class LeaseMethodRefs {
        val methods = LinkedHashMap<String, Int>()
        var dropped = 0L
        fun record(signature: String, access: Int) {
            if (methods.containsKey(signature)) return
            if (methods.size < 100) methods[signature] = access else dropped++
        }
    }
    // Separate from XrefCandidate: diagnostic callers must never enter tries.
    // 1.9.6: all non-origin probes are opt-in only for historical JVM fixtures.
    // Production never enables them: origin owns the entire scan/report budget.
    private class CallerXrefScan(leaseTargets: Set<String>, val legacyProbes: Boolean = false,
                               val referenceProbe: PushReferenceScan? = null,
                               val attachUpstreamProbe: AttachUpstreamScan? = null) {
        val pushOrigin = PushOriginScan()
        val pushChain = PushChainScan()
        val pushUpstream by lazy { PushUpstreamScan() }
        val pushHandler by lazy { PushHandlerScan() }
        val notificationSource by lazy { NotificationSourceScan() }
        val notificationFlow by lazy { NotificationFlowScan() }
        val notificationBuilder by lazy { NotificationBuilderScan() }
        val fcmEntry by lazy { FcmEntryScan() }
        val notificationPost by lazy { NotificationPostScan() }
        val notificationDump by lazy { NotificationDumpScan() }
        val notificationModel by lazy { NotificationModelScan() }
        val notificationCaller by lazy { NotificationCallerScan() }
        val presenceProbe by lazy { PresenceProbeScan() }
        val sessionLink by lazy { SessionLinkScan() }
        val leaseCallers = LeaseMethodRefs()
        val leaseStrings = leaseTargets.associateWith { LeaseMethodRefs() }
        val fieldReads = FieldReadScan()
        val presenceCallers = LinkedHashMap<String, PresenceEntryCaller>()
        var presenceDropped = 0L
        val callers = LinkedHashMap<String, CallerXref>()
        val seen = HashSet<String>()
        var dropped = 0L
        // Independent caps: constructor noise cannot evict A0A callers.
        val engineCallers = LinkedHashMap<String, CallerXref>()
        val engineSeen = HashSet<String>()
        var engineDropped = 0L
        // Independent of event/engine noise; shared across all DEX sources.
        val stateCallers = LinkedHashMap<String, CallerXref>()
        val stateSeen = HashSet<String>()
        var stateDropped = 0L
    }

    // 1.7.1: diagnostic field readers only, shared across DEX sources. Retain
    // at most 60 distinct method signatures per field; later gateway readers
    // can evict lower-priority readers even after a cap is reached. Dropped
    // counts are sightings (including evictions), not unique-reader counts.
    private class FieldReadScan {
        val readers = Array(8) { LinkedHashMap<String, Int>() }
        val dropped = LongArray(8)

        fun record(field: Int, signature: String, priority: Int) {
            val entries = readers[field]
            if (entries.containsKey(signature)) return
            if (entries.size >= 60) {
                val victim = entries.entries.minByOrNull { it.value }
                dropped[field]++
                if (victim == null || victim.value >= priority) return
                entries.remove(victim.key)
            }
            entries[signature] = priority
        }
    }

    private fun isBoilerplateFieldReader(owner: String, name: String): Boolean {
        if (owner == engineDumpClass) return name == "<init>"
        if (owner != lifecycleStateClass) return false
        return name in setOf("<init>", "equals", "hashCode", "toString", "copy", "copy\$default") ||
            Regex("component[1-9][0-9]*").matches(name)
    }

    private fun shortFieldType(descriptor: String): String {
        val type = descriptor.dropWhile { it == '[' }
        return type.removePrefix("L").removeSuffix(";").substringAfterLast('/') +
            "[]".repeat(descriptor.length - type.length)
    }

    private fun shortFieldReader(signature: String): String {
        val owner = signature.substringBefore(";.") + ";"
        val method = signature.substringAfter(";.")
        val params = method.substringAfter('(').substringBefore(')')
        val shortParams = Regex("\\[*([VZBSCIJFD]|L[^;]+;)").findAll(params)
            .joinToString(",") { shortFieldType(it.value) }
        return shortFieldType(owner) + "." + method.substringBefore('(') +
            "(" + shortParams + "):" + shortFieldType(method.substringAfter(')'))
    }

    private fun describeFieldReads(scan: FieldReadScan, deadlineHit: Boolean): String {
        val sb = StringBuilder("field_reads_6yp_v2 hits=")
            .append(scan.readers.sumOf { it.size }).append(" dropped=").append(scan.dropped.sum())
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("field_reads owner=").append(lifecycleStateClass)
            .append(" type=Z opcode=iget-boolean cap_per_field=60 dropped=sightings\n")
        // Group by field, then connection/gateway/other readers. Keep the full
        // descriptor as the identity so abbreviated overloads never dedupe.
        for (field in 0..7) {
            val entries = scan.readers[field]
            sb.append("field A0").append(field)
                .append(" readers=").append(entries.size)
                .append(" dropped=").append(scan.dropped[field]).append("\n")
            for (priority in 2 downTo 0) {
                for (signature in entries.filterValues { it == priority }.keys.sorted()) {
                    sb.append("  read A0").append(field).append(' ')
                        .append(shortFieldReader(signature)).append('\n')
                }
            }
        }
        sb.append("field_reads reader_lines_omitted=0\n")
        return sb.toString()
    }

    private fun describeCallerXrefs(scan: CallerXrefScan, deadlineHit: Boolean): String {
        val sb = StringBuilder("caller_xref presence_entry_v1 hits=")
            .append(scan.presenceCallers.size).append(" dropped=").append(scan.presenceDropped)
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("caller_xref state_6yp_constructor_v1 hits=")
            .append(scan.stateCallers.size).append(" dropped=").append(scan.stateDropped)
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("caller_xref engine_a0a_v1 hits=")
            .append(scan.engineCallers.size).append(" dropped=").append(scan.engineDropped)
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("caller_xref lifecycle_constructors_v1 hits=")
            .append(scan.callers.size).append(" dropped=").append(scan.dropped)
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
        var bytes = sb.toString().toByteArray(Charsets.UTF_8).size
        fun addLine(line: String, cap: Int): Boolean {
            val lb = line.toByteArray(Charsets.UTF_8).size
            if (bytes + lb > cap) return false
            sb.append(line); bytes += lb
            return true
        }
        // First 2k of the existing 8k caller section: exact owners/prototypes
        // are identities; only the display is shortened. No type-only xrefs.
        var presenceCallersOmitted = 0
        var presenceTargetsOmitted = 0
        for ((index, entry) in scan.presenceCallers.entries.withIndex()) {
            val caller = entry.value
            val line = "entry_caller[" + index + "] " + shortFieldReader(entry.key) +
                " access=" + caller.access + " targets_dropped=" + caller.targetsDropped + "\n"
            if (!addLine(line, 2000 - 128)) {
                presenceCallersOmitted++
                presenceTargetsOmitted += caller.targets.size
                continue
            }
            for (target in caller.targets) {
                if (!addLine("  entry_caller[" + index + "] calls " +
                        shortFieldReader(target) + "\n", 2000 - 128)) presenceTargetsOmitted++
            }
        }
        addLine("presence_entry callers_omitted=" + presenceCallersOmitted +
            " target_lines_omitted=" + presenceTargetsOmitted + "\n", 2000)
        addLine("target " + stateConstructorTarget + "\n", 5000)
        addLine("target " + engineA0ATarget + "\n", 5000)
        for (target in lifecycleEventClasses) addLine("target " + target + ".<init>\n", 5000)
        // State construction is the current clue; older callers follow, deduped.
        val ordered = LinkedHashMap(scan.stateCallers)
        for ((key, caller) in scan.engineCallers) {
            if (!ordered.containsKey(key)) ordered[key] = caller
        }
        for ((key, caller) in scan.callers) {
            if (!ordered.containsKey(key)) ordered[key] = caller
        }
        val shown = LinkedHashMap<Int, CallerXref>()
        var callersOmitted = 0
        var invokesOmitted = 0
        // Headers first, reserving ~3k for round-robin invoke rows. Every row
        // names its caller index, even when another caller intervenes.
        for ((index, entry) in ordered.entries.withIndex()) {
            val caller = entry.value
            val line = "caller[" + index + "] " + entry.key +
                " access=" + caller.access + " state_constructor=" + caller.stateConstructor +
                " engine_a0a=" + caller.engineA0A + " constructors=" +
                caller.constructors.joinToString(",") +
                " invokes=" + caller.invokes.size +
                " invokes_dropped=" + caller.invokesDropped + "\n"
            if (addLine(line, 5000)) shown[index] = caller
            else { callersOmitted++; invokesOmitted += caller.invokes.size }
        }
        for (row in 0 until 20) for ((index, caller) in shown) {
            if (row < caller.invokes.size && !addLine(
                    "  caller[" + index + "] invoke " + caller.invokes[row] + "\n",
                    8000 - 128)) invokesOmitted++
        }
        sb.append("caller_xref callers_omitted=").append(callersOmitted)
            .append(" invoke_lines_omitted=").append(invokesOmitted).append("\n")
        return sb.toString()
    }

    // Reserve 4k of the existing 6k string-xref section. Each target gets its
    // own share, so a noisy string cannot hide the other strings or A00 callers.
    private fun describeLeaseXrefs(scan: CallerXrefScan, deadlineHit: Boolean): String {
        val sb = StringBuilder()
        fun section(marker: String, target: String, refs: LeaseMethodRefs) {
            val part = StringBuilder(marker + " lease_entry_v1 target=" + target +
                " hits=" + refs.methods.size + " dropped=" + refs.dropped +
                " deadline_hit=" + (if (deadlineHit) 1 else 0) + "\n")
            var bytes = part.toString().toByteArray(Charsets.UTF_8).size
            var omitted = 0
            for ((signature, access) in refs.methods) {
                val line = "  ref " + shortFieldReader(signature) + " access=" + access + "\n"
                val size = line.toByteArray(Charsets.UTF_8).size
                if (bytes + size > 1000 - 96) omitted++
                else { part.append(line); bytes += size }
            }
            part.append("  lease_entry refs_omitted=").append(omitted).append("\n")
            sb.append(part)
        }
        section("caller_xref", shortFieldType(leaseDumpClass) + ".A00", scan.leaseCallers)
        for ((target, refs) in scan.leaseStrings) section("string_xref", target, refs)
        return sb.toString()
    }

    private data class ProbeField(val field: String, val write: Boolean, val pc: Int)

    private data class GatewayMethodDump(
        val access: Int,
        val invokes: List<String>,
        val strings: List<String>,
        val invokesDropped: Int = 0,
        val fields: List<ProbeField> = emptyList(),
        val decisions: List<String> = emptyList(),
        val evidenceDropped: Int = 0,
        val invokePcs: List<Int> = emptyList()
    )

    private fun describeGatewayMethods(
        dumps: Map<String, GatewayMethodDump>, deadlineHit: Boolean
    ): String {
        fun namedSignatures(clazz: String, name: String): List<String> {
            val prefix = clazz + "." + name + "("
            val matches = dumps.keys.filter { it.startsWith(prefix) }.sorted()
            return if (matches.isEmpty()) listOf(prefix + "*)") else matches
        }
        // Entry clues first; rebalance the existing 9k section. Overloads
        // share their selector's budget, leaving independent legacy shares.
        val priorityBudgets = LinkedHashMap<String, Int>()
        fun prioritize(clazz: String, name: String, budget: Int) {
            val matches = namedSignatures(clazz, name)
            for (signature in matches) priorityBudgets[signature] = budget / matches.size
        }
        prioritize(leaseDumpClass, "A00", 2200)
        val leaseTargets = priorityBudgets.keys.toSet()
        prioritize(presenceDumpClass, "invoke", 1200)
        prioritize(hostDumpClass, "A05", 900)
        val presenceTargets = priorityBudgets.keys.filter { it !in leaseTargets }.toSet()
        val compactTargets = presenceTargets + leaseTargets
        prioritize(engineDumpClass, "A05", 700)
        prioritize(engineDumpClass, "A06", 700)
        prioritize(gatewayDumpClass, "A03", 600)
        priorityBudgets[gatewayEngineTarget] = 400
        prioritize(managerDumpClass, "A00", 500)
        val sb = StringBuilder("method_dump lease_entry_v1 targets=1 found=")
            .append(leaseTargets.count { dumps.containsKey(it) })
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("method_dump presence_entry_v1 targets=2 found=")
            .append(presenceTargets.count { dumps.containsKey(it) })
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("method_dump lifecycle_dispatch_v1 targets=5 found=")
            .append(priorityBudgets.keys.count { it !in compactTargets && dumps.containsKey(it) })
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0).append("\n")
            .append("method_dump gateway_entry_v1 class=").append(gatewayDumpClass)
            .append(" targets=").append(3 + gatewayDumpSignatures.size + engineDumpNames.size)
            .append(" found=").append(dumps.keys.count { it != stateClinitTarget && it !in compactTargets })
            .append(" deadline_hit=").append(if (deadlineHit) 1 else 0)
            .append("\n")
        var bytes = sb.toString().toByteArray(Charsets.UTF_8).size
        val signatures = priorityBudgets.keys.toMutableList()
        signatures.add(engineA0ATarget)
        for (signature in gatewayDumpSignatures.keys) {
            val target = gatewayDumpClass + "." + signature
            if (target !in signatures) signatures.add(target)
        }
        for (name in engineDumpNames) {
            for (target in namedSignatures(engineDumpClass, name)) {
                if (target !in signatures) signatures.add(target)
            }
        }
        // The same 9k section includes all markers, headers and tails.
        val perMethod = maxOf(0, (9000 - bytes - 128 - priorityBudgets.values.sum()) /
            maxOf(1, signatures.size - priorityBudgets.size))
        var omitted = 0
        for (signature in signatures) {
            val dump = dumps[signature]
            val display = if (signature in compactTargets && dump != null)
                shortFieldReader(signature) else signature
            val header = "dump " + display + if (dump == null) {
                " missing\n"
            } else " access=" + dump.access + " invokes_dropped=" + dump.invokesDropped + "\n"
            val headerBytes = header.toByteArray(Charsets.UTF_8).size
            if (bytes + headerBytes > 9000 - 128) { omitted++; continue }
            sb.append(header)
            bytes += headerBytes
            var methodBytes = headerBytes
            val methodBudget = priorityBudgets[signature] ?: perMethod
            var methodOmitted = 0
            if (dump == null) continue
            fun addLine(line: String) {
                val lb = line.toByteArray(Charsets.UTF_8).size
                if (methodBytes + lb > methodBudget - 64 ||
                    bytes + lb > 9000 - 128) {
                    methodOmitted++; omitted++; return
                }
                sb.append(line)
                methodBytes += lb
                bytes += lb
            }
            if (signature in compactTargets) {
                // Interleave so presence_surface survives a long invoke list.
                for (index in 0 until maxOf(dump.strings.size, dump.invokes.size)) {
                    if (index < dump.strings.size)
                        addLine("  const-string " + dump.strings[index] + "\n")
                    if (index < dump.invokes.size) {
                        val invoke = dump.invokes[index]
                        addLine("  invoke " + (if (invoke == "invoke_truncated") invoke
                            else shortFieldReader(invoke)) + "\n")
                    }
                }
            } else if (signature in priorityBudgets) {
                for (invoke in dump.invokes) addLine("  invoke " + invoke + "\n")
                for (value in dump.strings) addLine("  const-string " + value + "\n")
            } else for (index in 0 until maxOf(dump.strings.size, dump.invokes.size)) {
                if (index < dump.strings.size)
                    addLine("  const-string " + dump.strings[index] + "\n")
                if (index < dump.invokes.size)
                    addLine("  invoke " + dump.invokes[index] + "\n")
            }
            if (methodOmitted > 0) {
                val line = "  dump lines omitted=" + methodOmitted + "\n"
                sb.append(line)
                bytes += line.toByteArray(Charsets.UTF_8).size
            }
        }
        if (omitted > 0) sb.append("method_dump lines omitted=")
            .append(omitted).append("\n")
        return sb.toString()
    }

    // 1.5.5: describe xref classes (and parameter
    // types) so the presence entry can be identified
    // from fields/methods around the reference point.
    // 1.5.7: include the keepalive clue classes even if
    // this scan misses their xrefs. Metadata only; no
    // initialization, field values or guest invocation.
    private fun describeXrefClasses(
        loader: ClassLoader,
        xrefCandidates: List<XrefCandidate>,
        stateClinit: GatewayMethodDump?,
        byteBudget: Int
    ): String {
        // Lease metadata first; explicit shares total 19.55k within the
        // unchanged adaptive 20k cap. No initialization or field values.
        val names = linkedSetOf(
            leaseClassName,
            leaseContextName,
            "X.7Ub",
            "com.facebook.aura.gateway.service.HatchGatewayServiceManager",
            listOf("X", "6yp").joinToString("."),
            "X.1bO",
            "X.7Sj",
            "X.6Z7",
            "X.Ami",
            "com.facebook.aura.gateway.connection.ConnectionEvent\$LifecycleChanged",
            "com.facebook.aura.gateway.connection.ConnectionEvent\$PauseRequested",
            "com.facebook.aura.gateway.connection.ConnectionEvent\$PauseDetected",
            "com.facebook.aura.gateway.HatchGatewayConnection",
            "com.facebook.aura.gateway.HatchGatewayConnection\$GatewayConnectionEngineHost",
            "X.701",
            "X.6zu",
            "X.6z2",
            "X.4ue"
        )
        for (cand in xrefCandidates) {
            names.add(cand.className)
            for (param in cand.params) {
                if (param.startsWith("L") &&
                    param.endsWith(";")) {
                    names.add(param.removePrefix("L")
                        .removeSuffix(";").replace('/', '.'))
                }
            }
        }
        val sb = StringBuilder()
        sb.append("class_describe classes=")
            .append(names.size).append("\n")
        var bytes = sb.toString().toByteArray(
            Charsets.UTF_8).size
        var omitted = 0
        var classBytes = 0
        var classBudget = 1500
        var classOmitted = 0
        fun addLine(line: String): Boolean {
            val lb = line.toByteArray(Charsets.UTF_8).size
            // Reserve footer space globally and for each class.
            if (bytes + lb > byteBudget - 128 ||
                classBytes + lb > classBudget - 128) {
                omitted++; classOmitted++; return false
            }
            sb.append(line)
            bytes += lb
            classBytes += lb
            return true
        }
        for (name in names) {
            classBytes = 0
            classBudget = when (name) {
                leaseClassName -> 2000
                leaseContextName -> 1200
                "X.7Ub" -> 1000
                "com.facebook.aura.gateway.service.HatchGatewayServiceManager" -> 1500
                listOf("X", "6yp").joinToString(".") -> 3000
                "X.1bO", "X.6Z7", "X.Ami" -> 600
                "X.7Sj" -> 750
                "X.701", "X.6zu", "X.6z2", "X.4ue" -> 575
                else -> 1200
            }
            classOmitted = 0
            fun displayType(type: Class<*>): String =
                if (name == "X.7Ub" || name == leaseClassName || name == leaseContextName)
                    type.simpleName else type.name
            val clazz = try {
                loader.loadClass(name)
            } catch (t: Throwable) {
                val category = when (t) {
                    is ClassNotFoundException -> "cnf"
                    is NoClassDefFoundError -> "ncdf"
                    is LinkageError -> "linkage"
                    else -> "other"
                }
                addLine("class " + name + " load_fail " +
                    category + "\n")
                null
            }
            if (clazz != null && !addLine("class " + name + " super=" +
                (clazz.superclass?.let { displayType(it) } ?: "none") + " enum=" + clazz.isEnum +
                " access=" + clazz.modifiers + "\n")) continue
            if (name == listOf("X", "6yp").joinToString(".")) {
                addLine("  clinit " + stateClinitTarget + if (stateClinit == null) {
                    " missing\n"
                } else " access=" + stateClinit.access + "\n")
                // Literals are from DEX code, never enumConstants/field reads.
                var literalBytes = 0
                if (stateClinit != null) for (value in stateClinit.strings) {
                    val line = "  clinit const-string " + value + "\n"
                    val lb = line.toByteArray(Charsets.UTF_8).size
                    // Leave room for static fields even with many long literals.
                    if (literalBytes + lb > 1500) { omitted++; classOmitted++; continue }
                    if (addLine(line)) literalBytes += lb
                }
            }
            if (clazz == null) continue
            try {
                // State static fields first, including enum/sealed singletons;
                // metadata only, regardless of whether Kotlin kept its metadata.
                val fields = clazz.declaredFields.sortedWith(
                    compareByDescending<java.lang.reflect.Field> {
                        name == listOf("X", "6yp").joinToString(".") && java.lang.reflect.Modifier.isStatic(it.modifiers)
                    }.thenBy { it.name })
                val shownFields = if (name == listOf("X", "6yp").joinToString(".")) fields.take(24) else fields.take(12)
                for (f in shownFields) {
                    addLine("  field " + f.name + ":" +
                        displayType(f.type) + " static=" +
                        java.lang.reflect.Modifier
                            .isStatic(f.modifiers) + "\n")
                }
                if (fields.size > shownFields.size) addLine("  fields omitted=" +
                    (fields.size - shownFields.size) + "\n")
            } catch (t: Throwable) {
                addLine("  fields_fail " +
                    t.javaClass.simpleName + "\n")
            }
            try {
                for (ctor in clazz.declaredConstructors.sortedBy { it.toString() }) {
                    val ps = ctor.parameterTypes.joinToString(",") { displayType(it) }
                    addLine("  ctor (" + ps + ") access=" + ctor.modifiers + "\n")
                }
            } catch (t: Throwable) {
                addLine("  ctors_fail " + t.javaClass.simpleName + "\n")
            }
            try {
                for (m in clazz.declaredMethods.sortedBy { it.toString() }) {
                    val ps = m.parameterTypes.joinToString(",") {
                        displayType(it)
                    }
                    addLine("  method " + m.name + "(" + ps +
                        ")" + displayType(m.returnType) + " static=" +
                        java.lang.reflect.Modifier
                            .isStatic(m.modifiers) + "\n")
                }
            } catch (t: Throwable) {
                addLine("  methods_fail " +
                    t.javaClass.simpleName + "\n")
            }
            if (classOmitted > 0) {
                val line = "  class lines omitted=" + classOmitted + "\n"
                val lb = line.toByteArray(Charsets.UTF_8).size
                if (bytes + lb <= byteBudget - 64) {
                    sb.append(line)
                    bytes += lb
                }
            }
        }
        if (omitted > 0) {
            sb.append("describe lines omitted=")
                .append(omitted).append("\n")
        }
        return sb.toString()
    }

    private val xrefDropped = LongArray(1)
    private val packageClasses = LinkedHashSet<String>()

    // 1.6.1: preserve source provenance without exporting paths or exception text.
    private enum class DexSourceKind { sourceDir, split, dexfile }
    private data class DexScanSource(val path: String, val kind: DexSourceKind,
                                     val targetDex: Map<Int, Long>? = null, val inventorySource: Int? = null)

    private class TargetDexInventory {
        val sources = ArrayList<DexScanSource>()
        val rows = ExactProbeRows()
        var complete = true
        var deadlineHit = false
        var errors = 0L
        var dexFiles = 0
        var classes = 0L
        fun report(): String {
            val rendered = rows.render(2200)
            return "target_dex_inventory_v1920 scope=class_defs_only complete=${if (complete) 1 else 0}" +
                " deadline_hit=${if (deadlineHit) 1 else 0} errors=$errors dex_files=$dexFiles classes=$classes" +
                " selected_dex=${sources.sumOf { it.targetDex!!.size }} selected_classes=${sources.sumOf { it.targetDex!!.values.sum() }}" +
                " lines_omitted=${rendered.second}\n" + rendered.first
        }
    }
    private enum class DexSourceFailure {
        missing_file, unreadable, not_zip, no_dex, parse_error, other
    }

    // 1.6.2: source metadata contains only categories/counts. The current
    // stage survives an exception; nested table reads restore it on success.
    private enum class DexFailureStage {
        open, zip_list, no_dex_entry, dex_read, dex_header, string_table,
        type_table, proto_table, field_table, method_table, class_defs, other
    }
    private enum class DexHeader { zip_pk, dex_magic, other, empty, unreadable }
    private class DexSourceMetadata {
        var inventoryOnly = false
        var inventoryClasses = 0L
        var expectedClasses: Long? = null
        val targetOwners = linkedSetOf<String>()
        var sourceIndex = 0
        var dexIndex = 0
        var size = "unknown"
        var header = DexHeader.unreadable
        var zipEntries = "unknown"
        var classesDex = 0
        var dexEntries = 0
        var dexCountsComplete = false
        var stage = DexFailureStage.open
        var skippedEntries = 0L
        private var failureStage: DexFailureStage? = null
        private var exception = "none"

        fun fail(t: Throwable? = null) {
            if (failureStage != null) return
            failureStage = stage
            // No message, cause, stack, source path or ZIP entry name.
            exception = t?.javaClass?.simpleName?.take(80) ?: "none"
        }

        fun report(kind: DexSourceKind): String =
            "method_scan source_metadata kind=" + kind +
                " size=" + size + " header=" + header +
                " zip_entries=" + zipEntries + " classes_dex=" + classesDex +
                " dex_entries=" + dexEntries +
                " dex_counts_complete=" + (if (dexCountsComplete) 1 else 0) +
                " failure_stage=" + (failureStage?.name ?: "none") +
                " exception=" + exception + "\n"
    }

    private inline fun <T> atDexStage(
        metadata: DexSourceMetadata, stage: DexFailureStage, block: () -> T
    ): T {
        val previous = metadata.stage
        metadata.stage = stage
        val result = block()
        // Deliberately not in finally: preserve the innermost failing stage.
        metadata.stage = previous
        return result
    }

    // 1.6.3: each invalid entry (including dependent entries) counts once per
    // DEX, even when several methods reference it. Table/header checks stay
    // outside this boundary. Recover only malformed-data exceptions.
    private inline fun <T> readDexEntry(
        metadata: DexSourceMetadata, invalid: java.util.BitSet, index: Int,
        block: () -> T
    ): T? {
        if (invalid[index]) return null
        val previous = metadata.stage
        try {
            return block()
        } catch (_: IllegalArgumentException) {
            // Invalid index, offset, length or descriptor.
        } catch (_: IndexOutOfBoundsException) {
            // A truncated variable-length entry.
        } finally {
            metadata.stage = previous
        }
        if (!invalid[index]) {
            invalid.set(index)
            metadata.skippedEntries++
        }
        return null
    }

    private fun sourceSizeBucket(size: Long): String = when {
        size < 1048576L -> "<1MiB"
        size < 10485760L -> "1-10MiB"
        size <= 67108864L -> "10-64MiB"
        else -> ">64MiB"
    }

    private fun zipEntryBucket(count: Int): String = when {
        count == 0 -> "0"
        count <= 100 -> "1-100"
        count <= 1000 -> "101-1000"
        else -> ">1000"
    }

    private fun sourceHeader(file: File): DexHeader = file.inputStream().use { input ->
        val prefix = ByteArray(8)
        var count = 0
        while (count < prefix.size) {
            val read = input.read(prefix, count, prefix.size - count)
            if (read <= 0) break
            count += read
        }
        when {
            count == 0 -> DexHeader.empty
            count >= 2 && prefix[0] == 0x50.toByte() &&
                prefix[1] == 0x4b.toByte() -> DexHeader.zip_pk
            count == 8 && prefix[0] == 'd'.code.toByte() &&
                prefix[1] == 'e'.code.toByte() && prefix[2] == 'x'.code.toByte() &&
                prefix[3] == 0x0a.toByte() && prefix[7] == 0.toByte() &&
                (4..6).all { prefix[it] in 0x30.toByte()..0x39.toByte() } -> DexHeader.dex_magic
            else -> DexHeader.other
        }
    }

    private fun inventoryTargetDex(sources: List<DexScanSource>, budgetMs: Long = 12000): TargetDexInventory {
        val inventory = TargetDexInventory()
        val deadline = System.currentTimeMillis() + budgetMs
        fun expired(): Boolean {
            if (System.currentTimeMillis() < deadline) return false
            inventory.complete = false; inventory.deadlineHit = true
            return true
        }
        for ((sourceIndex, source) in sources.distinctBy { it.path }.withIndex()) {
            if (expired()) break
            var dexIndex = 0
            val selected = linkedMapOf<Int, Long>()
            fun failure(category: String, count: Long = 1) {
                inventory.complete = false; inventory.errors += count
                inventory.rows.add("target_dex_failure source=$sourceIndex dex=$dexIndex category=$category count=$count")
            }
            fun inspect(input: java.io.InputStream) {
                val metadata = DexSourceMetadata().also { it.inventoryOnly = true }
                try {
                    val out = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(65536)
                    while (!expired()) {
                        val count = input.read(chunk)
                        if (count < 0) break
                        require(out.size().toLong() + count <= 67108864L)
                        out.write(chunk, 0, count)
                    }
                    if (expired()) return
                    val result = parseDexBytes(out.toByteArray(), LinkedHashMap(), deadline, LinkedHashSet(),
                        LongArray(3), ArrayList(), LinkedHashMap(), CallerXrefScan(emptySet()), metadata)
                    inventory.dexFiles++; inventory.classes += metadata.inventoryClasses
                    if (result.second) { inventory.complete = false; inventory.deadlineHit = true }
                    // Select definitions only: a type reference alone does not select a DEX.
                    if (metadata.targetOwners.isNotEmpty()) {
                        selected[dexIndex] = metadata.inventoryClasses
                        for (owner in metadata.targetOwners) inventory.rows.add(
                            "target_dex_selected source=$sourceIndex dex=$dexIndex owner=$owner classes=${metadata.inventoryClasses}")
                    }
                } catch (ignored: Exception) { failure("read_or_parse_error") }
                finally { if (metadata.skippedEntries > 0) failure("invalid_entries", metadata.skippedEntries) }
            }
            try {
                var file = File(source.path)
                if (!file.isFile && source.path.contains(":")) file = File(source.path.substringBeforeLast(":"))
                when (sourceHeader(file)) {
                    DexHeader.dex_magic -> { dexIndex++; file.inputStream().use { inspect(it) } }
                    DexHeader.zip_pk -> java.util.zip.ZipFile(file).use { zip ->
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            if (expired()) break
                            val entry = entries.nextElement()
                            if (entry.isDirectory || !entry.name.endsWith(".dex", ignoreCase = true)) continue
                            dexIndex++
                            try { zip.getInputStream(entry).use { inspect(it) } }
                            catch (ignored: Exception) { failure("dex_unreadable") }
                        }
                    }
                    else -> failure("unsupported_source")
                }
                if (dexIndex == 0 && !inventory.deadlineHit) failure("no_dex")
            } catch (ignored: Exception) { failure("source_unreadable") }
            if (selected.isNotEmpty()) inventory.sources.add(source.copy(targetDex = selected, inventorySource = sourceIndex))
        }
        return inventory
    }

    private fun scanPushReferences(sources: List<DexScanSource>, budgetMs: Long = 60000,
                                   inventory: TargetDexInventory? = null): String {
        val scan = PushReferenceScan()
        val refs = CallerXrefScan(emptySet(), referenceProbe = scan)
        val unique = sources.distinctBy { it.path }
        scan.sourcesTotal = unique.size
        if (inventory != null) {
            scan.inventoryComplete = inventory.complete
            scan.errors = inventory.errors
            scan.deadlineHit = inventory.deadlineHit
            scan.targetScope = true
            scan.classesTotal = unique.sumOf { it.targetDex!!.values.sum() }
            scan.dexFiles = unique.sumOf { it.targetDex!!.size }.toLong()
        }
        val deadline = System.currentTimeMillis() + budgetMs
        fun expired(): Boolean {
            if (System.currentTimeMillis() < deadline) return false
            scan.deadlineHit = true
            return true
        }
        for (pass in 0..1) {
            scan.pass = pass
            for ((sourceOrder, source) in unique.withIndex()) {
                val sourceIndex = source.inventorySource ?: sourceOrder
                if (expired()) { if (pass == 0) scan.inventoryComplete = false; break }
                var sourceOk = true
                var dexIndex = 0
                fun failure(category: String) {
                    sourceOk = false
                    scan.errors++
                    if (pass == 0) scan.inventoryComplete = false
                    scan.failures.add("push_refs_failure pass=$pass source=$sourceIndex dex=$dexIndex category=$category")
                }
                fun parse(input: java.io.InputStream) {
                    val metadata = DexSourceMetadata().also { it.sourceIndex = sourceIndex; it.dexIndex = dexIndex; it.expectedClasses = source.targetDex?.get(dexIndex) }
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(65536)
                        while (!expired()) {
                            val count = input.read(chunk)
                            if (count < 0) break
                            require(out.size().toLong() + count <= 67108864L)
                            out.write(chunk, 0, count)
                        }
                        if (expired()) { sourceOk = false; if (pass == 0) scan.inventoryComplete = false; return }
                        val result = parseDexBytes(out.toByteArray(), LinkedHashMap(), deadline, LinkedHashSet(),
                            LongArray(3), ArrayList(), LinkedHashMap(), refs, metadata)
                        if (result.second) { scan.deadlineHit = true; sourceOk = false }
                    } catch (ignored: Exception) {
                        failure("read_or_parse_error")
                    } finally {
                        if (metadata.skippedEntries > 0) {
                            sourceOk = false
                            scan.errors += metadata.skippedEntries
                            scan.failures.add("push_refs_failure pass=$pass source=$sourceIndex dex=$dexIndex category=invalid_entries count=${metadata.skippedEntries}")
                        }
                    }
                }
                try {
                    var file = File(source.path)
                    if (!file.isFile && source.path.contains(":")) file = File(source.path.substringBeforeLast(":"))
                    when (sourceHeader(file)) {
                        DexHeader.dex_magic -> { dexIndex++; file.inputStream().use { parse(it) } }
                        DexHeader.zip_pk -> java.util.zip.ZipFile(file).use { zip ->
                            val entries = zip.entries()
                            while (entries.hasMoreElements()) {
                                if (expired()) { sourceOk = false; if (pass == 0) scan.inventoryComplete = false; break }
                                val entry = entries.nextElement()
                                // Include nonstandard/nested DEX entries, not only classesN.dex.
                                if (entry.isDirectory || !entry.name.endsWith(".dex", ignoreCase = true)) continue
                                dexIndex++
                                if (source.targetDex != null && dexIndex !in source.targetDex) continue
                                try { zip.getInputStream(entry).use { parse(it) } }
                                catch (ignored: Exception) { failure("dex_unreadable") }
                            }
                        }
                        else -> failure("unsupported_source")
                    }
                    if (dexIndex == 0 && !scan.deadlineHit) failure("no_dex")
                } catch (ignored: Exception) { failure("source_unreadable") }
                if (sourceOk && !scan.deadlineHit) scan.sourcesFinished[pass]++
            }
        }
        for (target in scan.targets) if (target !in scan.targetDefinitions)
            scan.singleton.add("push_refs_singleton_unresolved target=$target reason=external_or_missing_or_unscanned")
        return scan.report()
    }

    private fun scanAttachUpstream(sources: List<DexScanSource>, budgetMs: Long = 32000,
                                   inventory: TargetDexInventory = inventoryTargetDex(sources, minOf(budgetMs, 12000))): String {
        // Separate clocks and output pools: a generic callback/attach flood
        // cannot consume A06, Ak5 registration or 73x acquisition or rows.
        return AttachUpstreamScan.lanes.joinToString("") { lane ->
            scanAttachLane(inventory, lane, budgetMs / AttachUpstreamScan.lanes.size)
        } + inventory.report()
    }

    private fun scanAttachLane(inventory: TargetDexInventory, lane: String, budgetMs: Long): String {
        val scan = AttachUpstreamScan(lane)
        val refs = CallerXrefScan(emptySet(), attachUpstreamProbe = scan)
        val unique = inventory.sources
        scan.sourcesTotal = unique.size
        scan.inventoryComplete = inventory.complete
        scan.deadlineHit = inventory.deadlineHit
        scan.errors = inventory.errors
        for (source in unique) for ((dex, classes) in source.targetDex!!) {
            scan.inventoriedDex.add("source=${source.inventorySource} dex=$dex")
            scan.classesTotal += classes; scan.dexFiles++
        }
        var deadline = 0L
        var passDeadlineHit = false
        fun expired(): Boolean {
            if (System.currentTimeMillis() < deadline) return false
            scan.deadlineHit = true
            passDeadlineHit = true
            return true
        }
        for (pass in 0..2) {
            scan.pass = pass
            // Key definitions, callers and one-hop work have independent clocks.
            deadline = System.currentTimeMillis() + budgetMs * (when (pass) { 0 -> 3; 1 -> 6; else -> 1 }) / 10
            passDeadlineHit = false
            for ((sourceOrder, source) in unique.withIndex()) {
                val sourceIndex = source.inventorySource ?: sourceOrder
                if (expired()) { if (pass == 0) scan.inventoryComplete = false; break }
                var sourceOk = true
                var dexIndex = 0
                fun failure(category: String) {
                    sourceOk = false
                    scan.errors++
                    if (pass == 0) scan.inventoryComplete = false
                    scan.failures.add("attach_push_failure pass=$pass source=$sourceIndex dex=$dexIndex category=$category")
                }
                fun parse(input: java.io.InputStream) {
                    val metadata = DexSourceMetadata().also { it.sourceIndex = sourceIndex; it.dexIndex = dexIndex; it.expectedClasses = source.targetDex?.get(dexIndex) }
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(65536)
                        while (!expired()) {
                            val count = input.read(chunk)
                            if (count < 0) break
                            require(out.size().toLong() + count <= 67108864L)
                            out.write(chunk, 0, count)
                        }
                        if (passDeadlineHit) { sourceOk = false; if (pass == 0) scan.inventoryComplete = false; return }
                        val result = parseDexBytes(out.toByteArray(), LinkedHashMap(), deadline, LinkedHashSet(),
                            LongArray(3), ArrayList(), LinkedHashMap(), refs, metadata)
                        if (result.second) {
                            scan.deadlineHit = true; passDeadlineHit = true; sourceOk = false
                            if (pass == 0) scan.inventoryComplete = false
                        }
                    } catch (ignored: Exception) {
                        failure("read_or_parse_error")
                    } finally {
                        if (metadata.skippedEntries > 0) {
                            sourceOk = false
                            if (pass == 0) scan.inventoryComplete = false
                            scan.errors += metadata.skippedEntries
                            scan.failures.add("attach_push_failure pass=$pass source=$sourceIndex dex=$dexIndex category=invalid_entries count=${metadata.skippedEntries}")
                        }
                    }
                }
                try {
                    var file = File(source.path)
                    if (!file.isFile && source.path.contains(":")) file = File(source.path.substringBeforeLast(":"))
                    when (sourceHeader(file)) {
                        DexHeader.dex_magic -> { dexIndex++; file.inputStream().use { parse(it) } }
                        DexHeader.zip_pk -> java.util.zip.ZipFile(file).use { zip ->
                            val entries = zip.entries()
                            while (entries.hasMoreElements()) {
                                if (expired()) { sourceOk = false; if (pass == 0) scan.inventoryComplete = false; break }
                                val entry = entries.nextElement()
                                // Include nonstandard/nested DEX entries, not only classesN.dex.
                                if (entry.isDirectory || !entry.name.endsWith(".dex", ignoreCase = true)) continue
                                dexIndex++
                                if (source.targetDex != null && dexIndex !in source.targetDex) continue
                                try { zip.getInputStream(entry).use { parse(it) } }
                                catch (ignored: Exception) { failure("dex_unreadable") }
                            }
                        }
                        else -> failure("unsupported_source")
                    }
                    if (dexIndex == 0 && !passDeadlineHit) failure("no_dex")
                } catch (ignored: Exception) { failure("source_unreadable") }
                if (sourceOk && !passDeadlineHit) scan.sourcesFinished[pass]++
            }
        }
        for (target in scan.targets.getValue(lane))
            if (target !in scan.definitions.getValue(lane)) scan.dumps.getValue(lane).add(
                "attach_push_unresolved lane=$lane target=$target reason=external_or_missing_or_unscanned")
        return scan.report()
    }

    private fun scanDexMethods(
        sources: List<DexScanSource>,
        xrefCandidates: MutableList<XrefCandidate>,
        methodDumps: MutableMap<String, GatewayMethodDump>
    ): Triple<String, String, List<String>> {
        xrefDropped[0] = 0
        packageClasses.clear()
        val hits = LinkedHashMap<String, DexMethodHit>()
        val stringHits = LinkedHashSet<String>()
        val callerXrefs = CallerXrefScan(leaseStringTargets)
        val stringCounters = LongArray(3) // total, matches, dropped
        var sourcesOk = 0
        var dexParsed = 0
        var methodsTotal = 0L
        var skippedEntries = 0L
        var errors = 0
        var methodDeadlineHit = false
        // Same path deduplication/order as before; application sources take
        // precedence over duplicate DexFile names. Resolution is unchanged.
        val inventory = inventoryTargetDex(sources)
        val unique = inventory.sources
        val attachReport = if (!callerXrefs.legacyProbes) scanAttachUpstream(unique, inventory = inventory) else ""
        val deadline = System.currentTimeMillis() + 60000
        val sourceFailures = ArrayList<String>()
        var sourceFailuresOmitted = 0
        val sourceMetadata = ArrayList<String>()
        var sourceMetadataOmitted = 0
        var sourceBytes = 0
        callerXrefs.pushChain.sourcesTotal = unique.size
        callerXrefs.pushChain.targetScope = true
        callerXrefs.pushChain.inventoryComplete = inventory.complete
        callerXrefs.pushChain.classesTotal = unique.sumOf { it.targetDex!!.values.sum() }
        errors += inventory.errors.toInt()
        methodDeadlineHit = inventory.deadlineHit
        // First give every root class a chance, then scan all caller bodies and
        // exact one-hop methods across sources (including earlier DEX files).
        for (pass in 0..1) {
        callerXrefs.pushChain.definitionsOnly = pass == 0
        callerXrefs.pushChain.chainOnly = pass == 1
        for ((sourceOrder, source) in unique.withIndex()) {
                val sourceIndex = source.inventorySource ?: sourceOrder
            if (System.currentTimeMillis() >= deadline) {
                methodDeadlineHit = true
                break
            }
            // First failure per attempted source, including partially read ZIPs.
            val metadata = DexSourceMetadata().also { it.sourceIndex = sourceIndex }
            var failure: DexSourceFailure? = null
            var stage = DexSourceFailure.other
            try {
                var file = File(source.path)
                if (!file.isFile && source.path.contains(":")) {
                    val prefix = source.path.substringBeforeLast(":")
                    if (File(prefix).isFile) file = File(prefix)
                }
                if (!file.isFile) {
                    failure = if (!file.exists()) DexSourceFailure.missing_file
                        else DexSourceFailure.other
                    metadata.fail()
                    errors++
                    continue
                }
                metadata.size = sourceSizeBucket(file.length())
                metadata.header = sourceHeader(file)
                var parsedHere = 0
                if (metadata.header == DexHeader.dex_magic) {
                    metadata.stage = DexFailureStage.dex_read
                    metadata.dexIndex = 1
                    metadata.expectedClasses = source.targetDex?.get(1)
                    if (file.length() > 67108864L) {
                        errors++
                        failure = DexSourceFailure.other
                        metadata.fail()
                    } else {
                        stage = DexSourceFailure.unreadable
                        val bytes = file.readBytes()
                        stage = DexSourceFailure.parse_error
                        val (count, truncated) = parseDexBytes(
                            bytes, hits, deadline,
                            stringHits, stringCounters, xrefCandidates, methodDumps, callerXrefs, metadata)
                        methodsTotal += count
                        if (truncated) methodDeadlineHit = true
                        parsedHere++
                    }
                } else {
                    stage = DexSourceFailure.not_zip
                    java.util.zip.ZipFile(file).use { zip ->
                        stage = DexSourceFailure.unreadable
                        metadata.stage = DexFailureStage.zip_list
                        // Count before parsing: a malformed first DEX must not
                        // hide later entries or a non-classes*.dex layout.
                        metadata.zipEntries = zipEntryBucket(zip.size())
                        val inventory = zip.entries()
                        while (inventory.hasMoreElements()) {
                            if (System.currentTimeMillis() >= deadline) {
                                methodDeadlineHit = true
                                break
                            }
                            val entry = inventory.nextElement()
                            if (!entry.isDirectory && entry.name.endsWith(".dex", ignoreCase = true)) metadata.dexEntries++
                            if (entry.name.matches(Regex("classes\\d*\\.dex"))) metadata.classesDex++
                        }
                        metadata.dexCountsComplete = !methodDeadlineHit
                        var sawDex = false
                        metadata.stage = DexFailureStage.zip_list
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            if (System.currentTimeMillis() >= deadline) {
                                methodDeadlineHit = true
                                break
                            }
                            metadata.stage = DexFailureStage.zip_list
                            val entry = entries.nextElement()
                            if (entry.isDirectory || !entry.name.endsWith(".dex", ignoreCase = true)) continue
                            metadata.dexIndex++
                            if (source.targetDex != null && metadata.dexIndex !in source.targetDex) continue
                            metadata.expectedClasses = source.targetDex?.get(metadata.dexIndex)
                            sawDex = true
                            try {
                                stage = DexSourceFailure.unreadable
                                metadata.stage = DexFailureStage.dex_read
                                if (entry.size > 67108864L) {
                                    errors++
                                    if (failure == null) failure = DexSourceFailure.other
                                    metadata.fail()
                                    metadata.stage = DexFailureStage.zip_list
                                    continue
                                }
                                val bytes = zip.getInputStream(entry)
                                    .use { input ->
                                        val buf = java.io.ByteArrayOutputStream()
                                        val chunk = ByteArray(65536)
                                        var total = 0L
                                        while (true) {
                                            val r = input.read(chunk)
                                            if (r < 0) break
                                            total += r
                                            if (total > 67108864L) break
                                            buf.write(chunk, 0, r)
                                        }
                                        if (total > 67108864L) null
                                        else buf.toByteArray()
                                    }
                                if (bytes == null) {
                                    errors++
                                    if (failure == null) failure = DexSourceFailure.other
                                    metadata.fail()
                                    metadata.stage = DexFailureStage.zip_list
                                    continue
                                }
                                stage = DexSourceFailure.parse_error
                                val (count, truncated) =
                                    parseDexBytes(bytes, hits, deadline,
                                        stringHits, stringCounters, xrefCandidates, methodDumps, callerXrefs, metadata)
                                stage = DexSourceFailure.unreadable
                                methodsTotal += count
                                if (truncated) methodDeadlineHit = true
                                parsedHere++
                            } catch (t: Exception) {
                                errors++
                                metadata.fail(t)
                                if (failure == null) failure = when {
                                    stage == DexSourceFailure.parse_error -> DexSourceFailure.parse_error
                                    t is java.io.IOException || t is SecurityException -> DexSourceFailure.unreadable
                                    else -> DexSourceFailure.other
                                }
                            }
                            metadata.stage = DexFailureStage.zip_list
                        }
                        if (!sawDex && !methodDeadlineHit) {
                            failure = DexSourceFailure.no_dex
                            metadata.stage = DexFailureStage.no_dex_entry
                            metadata.fail()
                        }
                        metadata.stage = DexFailureStage.other
                    }
                }
                if (parsedHere > 0) {
                    if (pass == 0) { sourcesOk++; dexParsed += parsedHere }
                    if (pass == 1 && !methodDeadlineHit && failure == null) callerXrefs.pushChain.sourcesFinished++
                } else {
                    errors++
                    if (failure == null) failure = DexSourceFailure.other
                    metadata.stage = DexFailureStage.other
                    metadata.fail()
                }
            } catch (t: Throwable) {
                errors++
                metadata.fail(t)
                if (failure == null) failure = when {
                    t is SecurityException -> DexSourceFailure.unreadable
                    stage == DexSourceFailure.not_zip && t is java.util.zip.ZipException ->
                        DexSourceFailure.not_zip
                    stage == DexSourceFailure.parse_error || t is java.util.zip.ZipException ->
                        DexSourceFailure.parse_error
                    t is java.io.IOException -> DexSourceFailure.unreadable
                    else -> DexSourceFailure.other
                }
            } finally {
                skippedEntries += metadata.skippedEntries
                // Paired rows fit inside the existing 4k method section.
                // Successes also carry metadata; omissions are counted below.
                val failureLine = if (failure == null) "" else
                    "method_scan source_failure kind=" + source.kind +
                        " category=" + failure + "\n"
                val metadataLine = metadata.report(source.kind)
                val rowBytes = (failureLine + metadataLine).toByteArray(Charsets.UTF_8).size
                if (sourceMetadata.size < 16 && sourceBytes + rowBytes <= 3200) {
                    if (failure != null) sourceFailures.add(failureLine)
                    sourceMetadata.add(metadataLine)
                    sourceBytes += rowBytes
                } else {
                    sourceMetadataOmitted++
                    if (failure != null) sourceFailuresOmitted++
                }
            }
        }
        }
        // Exclude our own classes: parent loaders can
        // surface the host dex, whose probePresence*
        // methods are noise here.
        val sorted = hits.values
            .filter { !it.clazz.startsWith("Ltop/niunaijun/") }
            .sortedWith(
            compareByDescending<DexMethodHit> { it.strong }
                .thenBy { it.clazz }.thenBy { it.name })
        val strong = sorted.filter { it.strong }
        val sb = StringBuilder()
        sb.append("method_scan sources=").append(sourcesOk)
            .append("/").append(unique.size)
            .append(" dex_parsed=").append(dexParsed)
            .append(" methods=").append(methodsTotal)
            .append(" presence_methods=").append(sorted.size)
            .append(" strong=").append(strong.size)
            .append(" errors=").append(errors)
            .append(" skipped_entries=").append(skippedEntries)
            .append(" deadline_hit=")
            .append(if (methodDeadlineHit) 1 else 0)
            .append("\n")
        for (line in sourceFailures) sb.append(line)
        if (sourceFailuresOmitted > 0) {
            sb.append("method_scan source_failures_omitted=")
                .append(sourceFailuresOmitted).append("\n")
        }
        for (line in sourceMetadata) sb.append(line)
        if (sourceMetadataOmitted > 0) {
            sb.append("method_scan source_metadata_omitted=")
                .append(sourceMetadataOmitted).append("\n")
        }
        // Keep the existing 84k reservation intact; attach/upstream has its own 44k.
        if (!callerXrefs.legacyProbes) {
            val metadata = PUSH_ORIGIN_SCAN_MODE + inventory.report() + "method_scan scope=target_dex\n" + sb.toString()
            val originBudget = NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES - PushReferenceScan.REPORT_BYTES -
                AttachUpstreamScan.REPORT_BYTES -
                metadata.toByteArray(Charsets.UTF_8).size
            val complete = inventory.complete && !methodDeadlineHit && errors == 0 && skippedEntries == 0L &&
                callerXrefs.pushChain.sourcesFinished == unique.size && dexParsed > 0
            return Triple(metadata, attachReport + callerXrefs.pushOrigin.report(methodDeadlineHit, complete, 14000) +
                callerXrefs.pushChain.report(complete, methodDeadlineHit, errors + skippedEntries,
                    originBudget - 14000) + scanPushReferences(unique, inventory = inventory), emptyList())
        }
        var omitted = 0
        var sectionBytes = sb.toString()
            .toByteArray(Charsets.UTF_8).size
        for (hit in sorted) {
            val line = "method " + hit.clazz + " " +
                hit.name + hit.sig +
                (if (hit.strong) " strong" else "") + "\n"
            val lineBytes = line.toByteArray(Charsets.UTF_8).size
            if (sectionBytes + lineBytes > 4000 - 64) {
                omitted++
                continue
            }
            sb.append(line)
            sectionBytes += lineBytes
        }
        if (omitted > 0) {
            sb.append("method lines omitted=").append(omitted)
                .append("\n")
        }
        val strongClasses = strong.map {
            it.clazz.removePrefix("L").removeSuffix(";")
                .replace('/', '.')
        }.distinct()
        // 1.5.3 string-pool section: presence-related
        // string constants (feature flags, surface
        // names, log tags) may point at the renamed
        // entry even when class/method names are
        // obfuscated. Ranked, byte-capped, filtered.
        val rankedStrings = stringHits.sortedWith(
            compareByDescending<String> {
                val low = it.lowercase()
                when {
                    low.contains("presence") &&
                        (low.contains("visible") ||
                            low.contains("surface")) -> 3
                    low.contains("presence") -> 2
                    else -> 1
                }
            }.thenBy { it })
        val ssb = StringBuilder()
        ssb.append("string_scan strings_total=")
            .append(stringCounters[0])
            .append(" matches=").append(stringCounters[1])
            .append(" unique=").append(rankedStrings.size)
            .append(" dropped=").append(stringCounters[2])
            .append(" deadline_hit=")
            .append(if (methodDeadlineHit) 1 else 0)
            .append("\n")
        var sOmitted = 0
        var sBytes = ssb.toString()
            .toByteArray(Charsets.UTF_8).size
        for (value in rankedStrings) {
            val line = "string " + value + "\n"
            val lineBytes = line.toByteArray(Charsets.UTF_8).size
            if (sBytes + lineBytes > 4000 - 64) { sOmitted++; continue }
            ssb.append(line)
            sBytes += lineBytes
        }
        if (sOmitted > 0) {
            ssb.append("string lines omitted=")
                .append(sOmitted).append("\n")
        }
        val xsb = StringBuilder(describeLeaseXrefs(callerXrefs, methodDeadlineHit))
        xsb.append("xref_scan targets=keepalive+presence_surface hits=")
            .append(xrefCandidates.size)
            .append(" dropped=").append(xrefDropped[0])
            .append(" deadline_hit=")
            .append(if (methodDeadlineHit) 1 else 0)
            .append("\n")
        var xOmitted = 0
        var xBytes = xsb.toString()
            .toByteArray(Charsets.UTF_8).size
        for (cand in xrefCandidates) {
            val line = "xref " + cand.target + " " +
                cand.className + "." + cand.methodName +
                "(" + cand.params.joinToString(",") + ")" +
                cand.returnDesc + " access=" + cand.access + "\n"
            val lineBytes = line.toByteArray(Charsets.UTF_8).size
            if (xBytes + lineBytes > 6000 - 64) { xOmitted++; continue }
            xsb.append(line)
            xBytes += lineBytes
            for (inv in cand.invokes) {
                val iline = "  invoke " + inv + "\n"
                val iBytes = iline.toByteArray(
                    Charsets.UTF_8).size
                if (xBytes + iBytes > 6000 - 64) { xOmitted++; continue }
                xsb.append(iline)
                xBytes += iBytes
            }
        }
        if (xOmitted > 0) {
            xsb.append("xref lines omitted=")
                .append(xOmitted).append("\n")
        }
        val psb = StringBuilder()
        psb.append("package_scan gateway_classes=")
            .append(packageClasses.size)
            .append(" filtered=connection+HatchGateway\n")
        var pBytes = psb.toString().toByteArray(
            Charsets.UTF_8).size
        var pOmitted = 0
        for (desc in packageClasses.sorted()) {
            val line = "pkg " + desc + "\n"
            val lb = line.toByteArray(Charsets.UTF_8).size
            if (pBytes + lb > 4000 - 64) { pOmitted++; continue }
            psb.append(line)
            pBytes += lb
        }
        if (pOmitted > 0) {
            psb.append("pkg lines omitted=")
                .append(pOmitted).append("\n")
        }
        return Triple(sb.toString(),
            callerXrefs.pushOrigin.report(methodDeadlineHit, !methodDeadlineHit && errors == 0 &&
                skippedEntries == 0L && sourcesOk == unique.size && dexParsed > 0) +
            callerXrefs.pushUpstream.report(methodDeadlineHit, !methodDeadlineHit && errors == 0 &&
                skippedEntries == 0L && sourcesOk == unique.size && dexParsed > 0) +
            callerXrefs.pushHandler.report(methodDeadlineHit, !methodDeadlineHit && errors == 0 &&
                skippedEntries == 0L && sourcesOk == unique.size && dexParsed > 0) +
            callerXrefs.notificationSource.report(methodDeadlineHit, !methodDeadlineHit && errors == 0 &&
                skippedEntries == 0L && sourcesOk == unique.size && dexParsed > 0) +
            callerXrefs.notificationFlow.report(methodDeadlineHit, !methodDeadlineHit && errors == 0 &&
                skippedEntries == 0L && sourcesOk == unique.size && dexParsed > 0) +
            callerXrefs.sessionLink.report(!methodDeadlineHit && errors == 0 && skippedEntries == 0L &&
                sourcesOk == unique.size && dexParsed > 0) +
                describeFieldReads(callerXrefs.fieldReads, methodDeadlineHit) +
                describeCallerXrefs(callerXrefs, methodDeadlineHit) +
                ssb.toString() + xsb.toString() + psb.toString() +
                describeGatewayMethods(methodDumps, methodDeadlineHit),
            strongClasses)
    }

    // Shared by string_scan and the targeted const-string dump.
    // Keep the privacy predicate identical for both reporting paths.
    private fun isDiagnosticString(value: String): Boolean {
        val low = value.lowercase()
        val opaque = value.length > 40 &&
            !value.contains(' ') &&
            !value.contains('_') &&
            !value.contains('-')
        // Exclude our own strings if the host
        // dex is ever among the sources, and keep
        // anything credential- or identity-shaped
        // out of diagnostics: no assignments, no
        // addresses, no long digit runs, no
        // sentences, no auth vocabulary.
        val digitRun = Regex("\\d{4,}").containsMatchIn(value)
        return !low.contains("musespace") &&
            !value.startsWith("CC_PRESENCE") &&
            !low.contains("cum presence") &&
            !value.contains("://") &&
            !value.contains('@') &&
            !value.contains('=') && !digitRun &&
            value.count { it == ' ' } <= 2 &&
            !opaque &&
            !low.contains("token") &&
            !low.contains("secret") &&
            !low.contains("password") &&
            !low.contains("api_key") &&
            !low.contains("apikey") &&
            !low.contains("auth") &&
            !low.contains("credential") &&
            !low.contains("bearer") &&
            !low.contains("session") &&
            !low.contains("cookie") &&
            !low.contains("private") &&
            value.none { it.code < 32 }
    }

    // Returns method_id count scanned and whether the
    // deadline truncated the loop. Only unreadable tables/header abort a DEX;
    // invalid entries are counted and skipped at their nearest safe boundary.
    private fun parseDexBytes(
        b: ByteArray,
        hits: MutableMap<String, DexMethodHit>,
        deadline: Long,
        stringHits: MutableSet<String>,
        stringCounters: LongArray,
        xrefCandidates: MutableList<XrefCandidate>,
        methodDumps: MutableMap<String, GatewayMethodDump>,
        callerXrefs: CallerXrefScan,
        metadata: DexSourceMetadata
    ): Pair<Long, Boolean> {
        val legacyProbes = callerXrefs.legacyProbes
        metadata.stage = DexFailureStage.dex_header
        require(b.size >= 112)
        require(b[0] == 'd'.code.toByte() &&
            b[1] == 'e'.code.toByte() &&
            b[2] == 'x'.code.toByte() && b[3] == 0x0a.toByte() &&
            b[7] == 0.toByte() &&
            (4..6).all { b[it] in 0x30.toByte()..0x39.toByte() })
        fun u16(off: Int): Int {
            require(off >= 0 && off <= b.size - 2)
            return (b[off].toInt() and 0xff) or
                ((b[off + 1].toInt() and 0xff) shl 8)
        }
        fun u32(off: Int): Long {
            require(off >= 0 && off <= b.size - 4)
            return (b[off].toLong() and 0xff) or
                ((b[off + 1].toLong() and 0xff) shl 8) or
                ((b[off + 2].toLong() and 0xff) shl 16) or
                ((b[off + 3].toLong() and 0xff) shl 24)
        }
        require(u32(32) == b.size.toLong() && u32(36) == 112L)
        require(u32(40) == 0x12345678L)
        fun table(sizeAt: Int, offAt: Int, width: Int, stage: DexFailureStage): Pair<Long, Int> =
            atDexStage(metadata, stage) {
                val count = u32(sizeAt)
                val off = u32(offAt)
                require(if (count == 0L) off == 0L else
                    off >= 112L && off % 4L == 0L && off <= b.size.toLong() &&
                        count <= (b.size.toLong() - off) / width)
                count to off.toInt()
            }
        // Validate fixed table extents before accepting any evidence from this DEX.
        val (stringIdsSize, stringIdsOff) = table(56, 60, 4, DexFailureStage.string_table)
        val (typeIdsSize, typeIdsOff) = table(64, 68, 4, DexFailureStage.type_table)
        val (protoIdsSize, protoIdsOff) = table(72, 76, 12, DexFailureStage.proto_table)
        val (fieldIdsSize, fieldIdsOff) = table(80, 84, 8, DexFailureStage.field_table)
        val (methodIdsSize, methodIdsOff) = table(88, 92, 8, DexFailureStage.method_table)
        val (classDefsSize, classDefsOff) = table(96, 100, 32, DexFailureStage.class_defs)
        require(metadata.expectedClasses == null || metadata.expectedClasses == classDefsSize)
        val invalidStrings = java.util.BitSet()
        val invalidTypes = java.util.BitSet()
        val invalidProtos = java.util.BitSet()
        val invalidFields = java.util.BitSet()
        val invalidMethods = java.util.BitSet()
        val invalidClasses = java.util.BitSet()
        val validProtos = java.util.BitSet()
        val validMethods = java.util.BitSet()
        fun uleb(offIn: Int): Pair<Long, Int> {
            var off = offIn
            var result = 0L
            for (shift in 0..28 step 7) {
                require(off >= 0 && off < b.size)
                val v = b[off++].toInt() and 0xff
                require(shift < 28 || v <= 0x0f)
                result = result or ((v and 0x7f).toLong() shl shift)
                if (v and 0x80 == 0) return result to off
            }
            throw IllegalArgumentException()
        }
        fun stringBounds(idx: Long): Pair<Int, Int> {
            require(idx in 0 until stringIdsSize)
            return requireNotNull(readDexEntry(metadata, invalidStrings, idx.toInt()) {
                val data = u32(stringIdsOff + (idx * 4).toInt())
                require(data >= 112L && data < b.size.toLong())
                val (length, off) = uleb(data.toInt())
                var end = off
                var units = 0L
                // MUTF-8 permits encoded NUL and individual UTF-16 surrogates,
                // but no four-byte sequences or overlong non-NUL encodings.
                while (end < b.size && b[end] != 0.toByte()) {
                    val first = b[end++].toInt() and 0xff
                    when {
                        first < 0x80 -> Unit
                        first in 0xc0..0xdf -> {
                            require(end < b.size)
                            val second = b[end++].toInt() and 0xff
                            require(second in 0x80..0xbf)
                            require(first >= 0xc2 || first == 0xc0 && second == 0x80)
                        }
                        first in 0xe0..0xef -> {
                            require(end <= b.size - 2)
                            val second = b[end++].toInt() and 0xff
                            val third = b[end++].toInt() and 0xff
                            require(second in 0x80..0xbf && third in 0x80..0xbf)
                            require(first != 0xe0 || second >= 0xa0)
                        }
                        else -> throw IllegalArgumentException()
                    }
                    units++
                    require(units <= length)
                }
                require(end < b.size && units == length)
                off to end
            })
        }
        fun stringAt(idx: Long): String = atDexStage(metadata, DexFailureStage.string_table) {
            val (off, end) = stringBounds(idx)
            String(b, off, end - off, Charsets.UTF_8)
        }
        val typeNames = HashMap<Long, String>()
        fun typeAt(idx: Long): String = atDexStage(metadata, DexFailureStage.type_table) {
            require(idx in 0 until typeIdsSize)
            typeNames[idx] ?: requireNotNull(readDexEntry(metadata, invalidTypes, idx.toInt()) {
                val desc = stringAt(u32(typeIdsOff + (idx * 4).toInt()))
                val element = desc.dropWhile { it == '[' }
                require(element.length == 1 && element[0] in "VZBSCIJFD" ||
                    element.startsWith("L") && element.endsWith(";") && element.length > 2)
                require(desc == "V" || element != "V")
                typeNames[idx] = desc
                desc
            })
        }
        fun typeList(paramsOff: Long): List<String> {
            // Zero is the legal encoding for no parameters/interfaces.
            if (paramsOff == 0L) return emptyList()
            require(paramsOff >= 112L && paramsOff % 4L == 0L && paramsOff <= b.size.toLong() - 4)
            val count = u32(paramsOff.toInt())
            require(count <= (b.size.toLong() - paramsOff - 4) / 2)
            val params = ArrayList<String>()
            for (j in 0 until count.toInt()) {
                val desc = typeAt(u16((paramsOff + 4 + j * 2L).toInt()).toLong())
                require(desc != "V")
                params.add(desc)
            }
            return params
        }
        fun protoAt(protoIdx: Long): Pair<List<String>, String> = atDexStage(metadata, DexFailureStage.proto_table) {
            require(protoIdx in 0 until protoIdsSize)
            requireNotNull(readDexEntry(metadata, invalidProtos, protoIdx.toInt()) {
                val proto = protoIdsOff + (protoIdx * 12).toInt()
                val shorty = stringAt(u32(proto))
                val returnType = typeAt(u32(proto + 4))
                val params = typeList(u32(proto + 8))
                fun shortType(desc: String): Char = if (desc[0] == '[') 'L' else desc[0]
                require(shorty.length == params.size + 1 && shorty[0] == shortType(returnType))
                for (j in params.indices) require(shorty[j + 1] == shortType(params[j]))
                validProtos.set(protoIdx.toInt())
                params to returnType
            })
        }
        fun validateMethod(methodIdx: Long) {
            require(methodIdx in 0 until methodIdsSize && !invalidMethods[methodIdx.toInt()])
            if (validMethods[methodIdx.toInt()]) return
            requireNotNull(readDexEntry(metadata, invalidMethods, methodIdx.toInt()) {
                val base = (methodIdsOff + methodIdx * 8).toInt()
                val clazz = typeAt(u16(base).toLong())
                require(clazz.startsWith("L") || clazz.startsWith("["))
                require(stringAt(u32(base + 4)).isNotEmpty())
                val protoIdx = u16(base + 2).toLong()
                require(protoIdx in 0 until protoIdsSize && validProtos[protoIdx.toInt()])
                validMethods.set(methodIdx.toInt())
            })
        }
        fun methodSignature(methodIdx: Long): String = atDexStage(metadata, DexFailureStage.method_table) {
            require(methodIdx in 0 until methodIdsSize)
            requireNotNull(readDexEntry(metadata, invalidMethods, methodIdx.toInt()) {
                validateMethod(methodIdx)
                val base = (methodIdsOff + methodIdx * 8).toInt()
                val name = stringAt(u32(base + 4))
                require(name.isNotEmpty())
                val (params, returnType) = protoAt(u16(base + 2).toLong())
                name + "(" + params.joinToString("") + ")" + returnType
            })
        }
        fun opcodeLen(op: Int): Int = when (op) {
            0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19,
            0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29,
            in 0x2d..0x3d, in 0x44..0x6d, in 0x90..0xaf,
            in 0xd0..0xe2, 0xfe, 0xff -> 2
            0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24,
            0x25, 0x26, 0x2a, 0x2b, 0x2c, in 0x6e..0x72,
            in 0x74..0x78, 0xfc, 0xfd -> 3
            0xfa, 0xfb -> 4
            0x18 -> 5
            else -> 1
        }

        if (metadata.inventoryOnly) {
            metadata.inventoryClasses = classDefsSize
            for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                readDexEntry(metadata, invalidClasses, ci.toInt()) {
                    val owner = typeAt(u32(classDefsOff + (ci * 32).toInt()))
                    require(owner.startsWith("L"))
                    if (AttachUpstreamScan.priorityOwner(owner, null) || PushOriginScan.matchesOwner(owner) ||
                        PushChainScan.requested(owner) != null || PushReferenceScan.upstreamType(owner))
                        metadata.targetOwners.add(owner)
                }
            }
            return 0L to false
        }

        callerXrefs.attachUpstreamProbe?.let { scan ->
            val location = "source=${metadata.sourceIndex} dex=${metadata.dexIndex}"
            // A later independent pass may reach a DEX the inventory timed out
            // before. Count each known DEX once so coverage never exceeds 100%.
            if (scan.inventoriedDex.add(location)) { scan.classesTotal += classDefsSize; scan.dexFiles++ }
            data class Method(val owner: String, val name: String, val params: List<String>, val result: String, val full: String)
            val methods = HashMap<Long, Method>()
            fun methodAt(index: Long): Method = methods.getOrPut(index) {
                require(index in 0 until methodIdsSize)
                val base = methodIdsOff + (index * 8).toInt()
                val (params, result) = protoAt(u16(base + 2).toLong())
                validateMethod(index)
                val owner = typeAt(u16(base).toLong())
                Method(owner, stringAt(u32(base + 4)), params, result, "$owner.${methodSignature(index)}").also { m ->
                    // Resolve typed JSON factories on demand, including references in
                    // an earlier DEX. Inventory never walks unrelated method tables.
                    val lane = AttachUpstreamScan.modelLane(result)
                    if (lane != null && params.any { AttachUpstreamScan.json(it) }) scan.factoryLanes[m.full] = lane
                }
            }
            fun fieldAt(index: Long): Triple<String, String, String> {
                require(index in 0 until fieldIdsSize)
                val base = fieldIdsOff + (index * 8).toInt()
                val owner = typeAt(u16(base).toLong())
                val type = typeAt(u16(base + 2).toLong())
                val name = stringAt(u32(base + 4))
                require(owner.startsWith("L") && type != "V" && name.isNotEmpty())
                return Triple(owner, name, type)
            }
            fun resolution(lane: String, request: String, actual: String) {
                val actualLane = scan.referenceLane(lane, actual, actual)
                if (!scan.accepts(actualLane)) return
                val rows = if (actualLane == "6v0" && request.startsWith("JsonObject->")) scan.modelJson
                    else if (actualLane == "a06" && request.startsWith("JsonObject->")) scan.upstreamRoots.getValue("json")
                    else scan.resolutions.getValue(actualLane)
                rows.add("attach_push_resolution lane=$actualLane $location requested=$request resolved=$actual case_sensitive=1")
            }
            if (scan.pass == 0) {
                for (ti in 0 until typeIdsSize) {
                    if (System.currentTimeMillis() >= deadline) return 0L to true
                    readDexEntry(metadata, invalidTypes, ti.toInt()) {
                        val actual = typeAt(ti)
                        AttachUpstreamScan.request(actual)?.let { request ->
                            if (request == "JsonObject") return@let // Retain only model-linked JSON parsing below.
                            resolution(when {
                                AttachUpstreamScan.same(actual, AttachUpstreamScan.HANDLER) || actual == AttachUpstreamScan.PUSH_MODEL -> "a06"
                                AttachUpstreamScan.same(actual, AttachUpstreamScan.MODEL) || AttachUpstreamScan.simple(actual, "JsonObject") -> "73x"
                                else -> "attach"
                            }, request, actual)
                        }
                    }
                }
            }
            val priorityClasses = ArrayList<Long>()
            val otherClasses = ArrayList<Long>()
            for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                val owner = readDexEntry(metadata, invalidClasses, ci.toInt()) {
                    typeAt(u32(classDefsOff + (ci * 32).toInt()))
                }
                if (owner != null && AttachUpstreamScan.priorityOwner(owner, scan.activeLane)) priorityClasses.add(ci)
                else otherClasses.add(ci)
            }
            for (ci in priorityClasses + otherClasses) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                val before = metadata.skippedEntries
                metadata.stage = DexFailureStage.class_defs
                val scanned = readDexEntry(metadata, invalidClasses, ci.toInt()) attachClass@{
                    val base = classDefsOff + (ci * 32).toInt()
                    val owner = typeAt(u32(base))
                    require(owner.startsWith("L"))
                    // Reserve the first pass for known definitions. Full caller scans
                    // cannot crowd out the handler, models, 5v1 or release methods.
                    val priorityOwner = AttachUpstreamScan.priorityOwner(owner, scan.activeLane)
                    if (scan.pass == 0 && !priorityOwner) return@attachClass
                    val data = u32(base + 24)
                    if (data == 0L) return@attachClass
                    require(data >= 112L && data < b.size.toLong())
                    var off = data.toInt()
                    val (sf, o1) = uleb(off); off = o1
                    val (inf, o2) = uleb(off); off = o2
                    val (dm, o3) = uleb(off); off = o3
                    val (vm, o4) = uleb(off); off = o4
                    for (count in longArrayOf(sf, inf)) {
                        var index = 0L
                        for (i in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return 0L to true
                            val (diff, n1) = uleb(off); off = n1; index += diff
                            val (fieldAccess, n2) = uleb(off); off = n2
                            require(index in 0 until fieldIdsSize)
                            readDexEntry(metadata, invalidFields, index.toInt()) {
                                val (fo, fn, ft) = fieldAt(index)
                                require(fo == owner)
                                if (scan.pass == 0 && scan.accepts("5v1") && owner == "LX/5v1;")
                                    scan.details.getValue("5v1").add("attach_push_field lane=5v1 $location owner=$owner field=$fo.$fn:$ft access=$fieldAccess static=${if (fieldAccess and 8L != 0L) 1 else 0} values=0")
                            }
                        }
                    }
                    val classMethods = ArrayList<Triple<Long, Long, Long>>()
                    for (count in longArrayOf(dm, vm)) {
                        var index = 0L
                        for (i in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return 0L to true
                            val (diff, n1) = uleb(off); off = n1; index += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            if (index !in 0 until methodIdsSize) { metadata.skippedEntries++; continue }
                            classMethods.add(Triple(index, access, codeOff))
                        }
                    }
                    // Release bodies precede other 5v1 bodies; metadata for every
                    // 5v1 method was already reserved in the definition-only pass.
                    val orderedMethods = if (owner == "LX/5v1;") classMethods.sortedBy {
                        val method = readDexEntry(metadata, invalidMethods, it.first.toInt()) { methodAt(it.first) }
                        if (method != null && AttachUpstreamScan.release(method.name)) 0 else 1
                    } else classMethods
                    for ((index, access, codeOff) in orderedMethods) {
                            if (System.currentTimeMillis() >= deadline) return 0L to true
                            readDexEntry(metadata, invalidMethods, index.toInt()) attachMethod@{
                                val m = methodAt(index)
                                require(m.owner == owner)
                                val caller = m.full
                                val priorityMethod = scan.enabled("a06") && (caller == AttachUpstreamScan.A06 || caller == AttachUpstreamScan.A02 || owner == AttachUpstreamScan.PUSH_MODEL) ||
                                    scan.enabled("ak5") && AttachUpstreamScan.ak5(owner, m.name, m.params, m.result) ||
                                    scan.enabled("73x") && owner == AttachUpstreamScan.MODEL ||
                                    scan.enabled("attach") && AttachUpstreamScan.attachMethod(owner, m.name)
                                val focusedPriority = when (scan.activeLane) {
                                    "a02" -> caller == AttachUpstreamScan.A02
                                    "6v0" -> owner == AttachUpstreamScan.PUSH_MODEL
                                    "5v1" -> owner == "LX/5v1;"
                                    else -> priorityMethod
                                }
                                if (scan.pass == 0 && !focusedPriority) return@attachMethod
                                if (scan.pass == 1 && "$location $caller" in scan.priorityMethods) return@attachMethod
                                val matched = linkedSetOf<String>()
                                val wholeMethod = linkedSetOf<String>()
                                val directSites = AttachUpstreamScan.lanes.associateWith { HashSet<Int>() }
                                if (scan.pass == 2) for (lane in AttachUpstreamScan.lanes) {
                                    for (requested in scan.targets.getValue(lane)) if (caller == requested) {
                                        matched.add(lane); scan.definitions.getValue(lane).add(requested)
                                        resolution(lane, requested, caller)
                                    }
                                }
                                if (scan.pass == 2 && matched.isEmpty()) return@attachMethod
                                fun reference(baseLane: String, kind: String, target: String, pc: Int = -1, op: Int = -1) {
                                    val lane = scan.referenceLane(baseLane, caller, target)
                                    if (scan.pass > 1 || !scan.accepts(lane)) return
                                    matched.add(lane)
                                    if (scan.seenSites.add("$lane $location $caller $kind $pc $target")) scan.sites.getValue(lane)[0]++
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) directSites.getValue(lane).add(pc)
                                    if (AttachUpstreamScan.attachMethod(owner, m.name) || owner == AttachUpstreamScan.HANDLER ||
                                        AttachUpstreamScan.modelLane(owner) != null || scan.factoryLanes[caller] != null) wholeMethod.add(lane)
                                    scan.referenceRows(lane, caller, target, kind).add("attach_push_reference lane=$lane $location kind=$kind owner=$owner caller=$caller pc=$pc opcode=$op target=$target")
                                }
                                // Definitions have a separate small metadata pool. Reserve
                                // Ak5 reference rows for actual invoke/registration sites.
                                if (scan.pass <= 1 && scan.enabled("ak5") && AttachUpstreamScan.ak5(owner, m.name, m.params, m.result)) {
                                    matched.add("ak5"); wholeMethod.add("ak5")
                                    resolution("ak5", caller, caller)
                                    scan.details.getValue("ak5").add("attach_push_signature lane=ak5 $location kind=callback_definition owner=$owner caller=$caller access=$access code=${if (codeOff == 0L) 0 else 1}")
                                }
                                scan.factoryLanes[caller]?.let { reference(it, "json_model_builder", caller) }
                                if (caller == AttachUpstreamScan.A06) reference("a06", "handler_definition", caller)
                                if (caller == AttachUpstreamScan.A02) reference("a06", "upstream_definition", caller)
                                AttachUpstreamScan.modelLane(owner)?.let { reference(it, "model_definition", caller) }
                                val runEntry = owner == "LX/5uF;" && m.name == "run" && m.params.isEmpty() && m.result == "V"
                                val scheduling = AttachUpstreamScan.scheduling(owner, m.name)
                                val attachRoot = AttachUpstreamScan.attachMethod(owner, m.name)
                                if (attachRoot) {
                                    reference("attach", when {
                                        runEntry -> "run_definition"
                                        scheduling -> "scheduling_definition"
                                        AttachUpstreamScan.release(m.name) -> "release_definition"
                                        else -> "attach_definition"
                                    }, caller)
                                    val attachLane = scan.referenceLane("attach", caller, caller)
                                    if (scan.pass <= 1 && scan.accepts(attachLane)) scan.details.getValue(attachLane).add(
                                        "attach_push_method lane=$attachLane $location caller=$caller access=$access code=${if (codeOff == 0L) 0 else 1}")
                                }
                                if (scan.pass == 0 && owner == "LX/5v1;") return@attachMethod
                                if (codeOff != 0L) {
                                    require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                    val code = codeOff.toInt()
                                    val size = u32(code + 12)
                                    require(size <= (b.size.toLong() - code - 16) / 2)
                                    val start = code + 16
                                    val end = start + (size * 2).toInt()
                                    fun walk(visit: (Int, Int, Int, Int) -> Unit): Boolean {
                                        var p = start
                                        while (p < end) {
                                            if (System.currentTimeMillis() >= deadline) return false
                                            val unit = u16(p); val op = unit and 0xff
                                            if (op == 0 && unit != 0) {
                                                require(p <= end - 4)
                                                val bytes = when (unit) {
                                                    0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                                    0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                                    0x0300 -> {
                                                        require(p <= end - 8)
                                                        ((u32(p + 4) * u16(p + 2) + 1) / 2 + 4) * 2
                                                    }
                                                    else -> throw IllegalArgumentException()
                                                }
                                                require(bytes <= end - p); p += bytes.toInt(); continue
                                            }
                                            val length = opcodeLen(op)
                                            require(length * 2 <= end - p)
                                            visit(p, (p - start) / 2, op, unit)
                                            p += length * 2
                                        }
                                        return true
                                    }
                                    fun isInvoke(op: Int) = op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb
                                    // Cheap instruction filter before provenance/CFG work. Generic
                                    // methods still count toward coverage, but never expand Aura.
                                    var relevant = matched.isNotEmpty() || scan.pass == 2 ||
                                        scan.enabled("ak5") && AttachUpstreamScan.HANDLER in m.params
                                    if (!relevant && !walk { p, _, op, _ ->
                                        val operand = if (opcodeLen(op) >= 2) u16(p + 2).toLong() else -1L
                                        if (isInvoke(op)) {
                                            val target = methodAt(operand)
                                            relevant = relevant ||
                                                scan.enabled("a06") && (target.full == AttachUpstreamScan.A06 || target.full == AttachUpstreamScan.A02) ||
                                                (AttachUpstreamScan.modelLane(target.owner)?.let { scan.enabled(it) } == true || scan.factoryLanes[target.full]?.let { scan.enabled(it) } == true) ||
                                                scan.enabled("ak5") && (AttachUpstreamScan.ak5(target.owner, target.name, target.params, target.result) ||
                                                    target.result == AttachUpstreamScan.HANDLER || AttachUpstreamScan.HANDLER in target.params) ||
                                                scan.enabled("attach") && AttachUpstreamScan.attachMethod(target.owner, target.name)
                                        } else if (op == 0x22) {
                                            val type = typeAt(operand)
                                            relevant = relevant || AttachUpstreamScan.modelLane(type)?.let { scan.enabled(it) } == true ||
                                                scan.enabled("attach") && type == "LX/5v1;" || scan.enabled("ak5") && type == AttachUpstreamScan.HANDLER
                                        } else if (op in 0x52..0x6d) {
                                            val (fo, _, ft) = fieldAt(operand)
                                            relevant = relevant || scan.enabled("attach") && fo == "LX/5v1;" ||
                                                scan.enabled("ak5") && ft == AttachUpstreamScan.HANDLER
                                        }
                                    }) return 0L to true
                                    if (!relevant) return@attachMethod
                                    val joins = HashSet<Int>()
                                    // Stop symbolic origins at control-flow joins. Do not guess across
                                    // exception edges; those bodies explicitly report unknown origins.
                                    if (scan.pass <= 1 && !walk { p, pc, op, unit ->
                                        if (scan.accepts(scan.referenceLane("attach", caller, caller)) && (runEntry || scheduling || attachRoot && AttachUpstreamScan.release(m.name)) &&
                                            (op in 0x28..0x2c || op in 0x32..0x3d || op in 0x0e..0x11 || op in 0x1d..0x1e)) {
                                            val branch = when (op) {
                                                0x28 -> pc + (unit shr 8).toByte().toInt()
                                                0x29, in 0x32..0x3d -> pc + u16(p + 2).toShort().toInt()
                                                0x2a -> pc + u32(p + 2).toInt()
                                                else -> -1
                                            }
                                            scan.dump(scan.referenceLane("attach", caller, caller), caller, "attach_push_control lane=${scan.referenceLane("attach", caller, caller)} $location caller=$caller pc=$pc opcode=$op branch_pc=$branch values=0")
                                        }
                                        when (op) {
                                            0x28 -> joins.add(pc + (unit shr 8).toByte().toInt())
                                            0x29, in 0x32..0x3d -> joins.add(pc + u16(p + 2).toShort().toInt())
                                            0x2a -> joins.add(pc + u32(p + 2).toInt())
                                            0x2b, 0x2c -> {
                                                val payload = p.toLong() + u32(p + 2).toInt().toLong() * 2
                                                require(payload >= start && payload <= end - 4L)
                                                val q = payload.toInt(); val count = u16(q + 2)
                                                require(u16(q) == if (op == 0x2b) 0x0100 else 0x0200)
                                                val targets = q + if (op == 0x2b) 8 else 4 + count * 4
                                                require(targets <= end && count <= (end - targets) / 4)
                                                for (j in 0 until count) joins.add(pc + u32(targets + j * 4).toInt())
                                            }
                                        }
                                    }) return 0L to true
                                    val registers = HashMap<Int, ProbeValue>()
                                    val registerCount = u16(code)
                                    val inputCount = u16(code + 2)
                                    require(inputCount <= registerCount)
                                    var parameterRegister = registerCount - inputCount
                                    if (access and 8L == 0L && parameterRegister < registerCount)
                                        registers[parameterRegister++] = ProbeValue(owner, "this")
                                    for ((param, type) in m.params.withIndex()) {
                                        if (parameterRegister < registerCount) registers[parameterRegister] = ProbeValue(type, "parameter:$param")
                                        parameterRegister += if (type == "J" || type == "D") 2 else 1
                                    }
                                    var result: ProbeValue? = null
                                    val buildsModels = linkedSetOf<String>()
                                    var readsJson = m.params.any { AttachUpstreamScan.json(it) }
                                    if (scan.pass < 2 && !walk { p, pc, op, unit ->
                                        if (pc in joins || u16(code + 6) != 0) { registers.clear(); result = null }
                                        val operand = if (opcodeLen(op) >= 2) u16(p + 2).toLong() else -1L
                                        val a = unit ushr 8
                                        val priorResult = result
                                        result = null
                                        fun put(reg: Int, value: ProbeValue?) {
                                            require(reg in 0 until registerCount)
                                            registers.remove(reg)
                                            if (value != null) registers[reg] = value
                                        }
                                        when {
                                            op in 0x01..0x09 -> {
                                                val format = (op - 1) % 3
                                                val dest = if (format == 0) a and 15 else if (format == 1) a else operand.toInt()
                                                val from = if (format == 0) a ushr 4 else if (format == 1) operand.toInt() else u16(p + 4)
                                                put(dest, registers[from])
                                                if (op in 0x04..0x06) registers.remove(dest + 1)
                                            }
                                            op in 0x0a..0x0c -> { put(a, priorResult); if (op == 0x0b) registers.remove(a + 1) }
                                            op in 0x12..0x19 -> {
                                                val dest = if (op == 0x12) a and 15 else a
                                                put(dest, ProbeValue(if (op >= 0x16) "J" else "I", "constant:redacted"))
                                                if (op >= 0x16) registers.remove(dest + 1)
                                            }
                                            op == 0x22 -> {
                                                val type = typeAt(operand); put(a, ProbeValue(type, "new_instance:pc$pc:$type"))
                                                AttachUpstreamScan.modelLane(type)?.let {
                                                    buildsModels.add(type); reference(it, "model_new", type, pc, op)
                                                }
                                            }
                                            op == 0x1f -> { typeAt(operand); /* Keep the original origin through a cast. */ }
                                            op in 0x52..0x6d -> {
                                                readDexEntry(metadata, invalidFields, operand.toInt()) {
                                                    val (fo, fn, ft) = fieldAt(operand)
                                                    val target = "$fo.$fn:$ft"
                                                    if (op in 0x52..0x58 || op in 0x60..0x66) {
                                                        val dest = if (op < 0x60) a and 15 else a
                                                        put(dest, ProbeValue(ft, "field:$target"))
                                                        if (op == 0x53 || op == 0x61) registers.remove(dest + 1)
                                                    }
                                                    // 6LX.A01 is a ubiquitous scope field, not an attach call site.
                                                    if (fo == "LX/5v1;") reference("attach", "field", target, pc, op)
                                                    if (scan.pass <= 1 && scan.accepts(scan.referenceLane("attach", caller, caller)) && attachRoot)
                                                        scan.dump(scan.referenceLane("attach", caller, caller), caller, "attach_push_field_access lane=${scan.referenceLane("attach", caller, caller)} $location caller=$caller pc=$pc opcode=$op target=$target values=0")
                                                }
                                            }
                                            op == 0x1a || op == 0x1b -> {
                                                stringAt(if (op == 0x1b) u32(p + 2) else operand)
                                                put(a, ProbeValue("Ljava/lang/String;", "constant:redacted"))
                                            }
                                            isInvoke(op) -> {
                                                readDexEntry(metadata, invalidMethods, operand.toInt()) {
                                                    val target = methodAt(operand)
                                                    val init = target.name == "<init>"
                                                    val handler = target.full == AttachUpstreamScan.A06 || target.full == AttachUpstreamScan.A02
                                                    if (handler)
                                                        reference("a06", if (target.full == AttachUpstreamScan.A02) "upstream_invoke" else "handler_invoke", target.full, pc, op)
                                                    val modelLane = AttachUpstreamScan.modelLane(target.owner)
                                                    if (modelLane != null && init) {
                                                        buildsModels.add(target.owner); reference(modelLane, "model_constructor", target.full, pc, op)
                                                    }
                                                    scan.factoryLanes[target.full]?.let { reference(it, "json_model_factory", target.full, pc, op) }
                                                    if (AttachUpstreamScan.ak5(target.owner, target.name, target.params, target.result)) reference("ak5", "callback_invoke", target.full, pc, op)
                                                    val scheduleCall = AttachUpstreamScan.scheduling(target.owner, target.name)
                                                    val releaseCall = AttachUpstreamScan.release(target.name) && (attachRoot || AttachUpstreamScan.attachOwner(target.owner))
                                                    if (scheduleCall) reference("attach", "scheduling_invoke", target.full, pc, op)
                                                    if (releaseCall) reference("attach", "release_invoke", target.full, pc, op)
                                                    if (scan.pass <= 1 && scan.enabled("attach") && scheduling) {
                                                        val kind = when (target.name.lowercase(java.util.Locale.ROOT)) {
                                                            "post", "postdelayed", "postattime" -> "handler_enqueue"
                                                            "execute", "submit", "schedule" -> "executor_enqueue"
                                                            "launch", "dispatch" -> "dispatch"
                                                            "run", "invoke" -> "direct_call"
                                                            "cancel", "remove", "removecallbacks" -> "cancel"
                                                            else -> "other"
                                                        }
                                                        scan.dump("attach", caller, "attach_push_schedule lane=attach $location caller=$caller pc=$pc opcode=$op target=${target.full} kind=$kind semantics=declared_api_only")
                                                    }
                                                    val ctor = init && target.owner == "LX/5v1;"
                                                    if (ctor) reference("attach", "constructor", target.full, pc, op)
                                                    if (AttachUpstreamScan.json(target.owner) || AttachUpstreamScan.json(target.result)) readsJson = true
                                                    val range = op in 0x74..0x78 || op == 0xfb
                                                    val wordCount = if (range) a else a ushr 4
                                                    require(range || wordCount <= 5)
                                                    val args = if (range) List(wordCount) { u16(p + 4) + it } else {
                                                        val packed = u16(p + 4)
                                                        listOf(packed and 15, (packed ushr 4) and 15, (packed ushr 8) and 15,
                                                            (packed ushr 12) and 15, a and 15).take(wordCount)
                                                    }
                                                    require(args.all { it in 0 until registerCount })
                                                    var word = if (op == 0x71 || op == 0x77) 0 else 1
                                                    for ((arg, type) in target.params.withIndex()) {
                                                        val reg = args.getOrNull(word)
                                                        val value = reg?.let { registers[it] }
                                                        val source = value?.source ?: if (u16(code + 6) != 0) "unknown_exception_flow" else "unknown"
                                                        val actualType = value?.type ?: "unknown"
                                                        val ak5Call = AttachUpstreamScan.ak5(target.owner, target.name, target.params, target.result)
                                                        val registration = !ak5Call && target.owner != AttachUpstreamScan.HANDLER &&
                                                            (actualType == AttachUpstreamScan.HANDLER || type == AttachUpstreamScan.HANDLER)
                                                        if (registration) reference("ak5", "callback_registration", target.full, pc, op)
                                                        val baseLane = if (registration || ak5Call) "ak5" else if (ctor || scheduling || scheduleCall || releaseCall) "attach" else if (handler) "a06" else modelLane
                                                        val lane = baseLane?.let { scan.referenceLane(it, caller, target.full) }
                                                        if (scan.pass <= 1 && lane != null && scan.accepts(lane) && (registration || ctor || scheduling || scheduleCall || releaseCall || handler || ak5Call || init && modelLane != null)) {
                                                            val row = "attach_push_argument lane=$lane $location caller=$caller pc=$pc target=${target.full} arg=$arg declared_type=$type register=${reg ?: -1} source_type=$actualType origin=$source"
                                                            if (scheduling || registration) scan.dump(lane, caller, row)
                                                            else scan.referenceRows(lane, caller, target.full, "argument").add(row)
                                                        }
                                                        word += if (type == "J" || type == "D") 2 else 1
                                                    }
                                                    if (target.result != "V") result = ProbeValue(target.result, "invoke_result:pc$pc:${target.full}")
                                                }
                                            }
                                            // Unmodelled instructions invalidate origins rather than reusing
                                            // stale registers (arithmetic, array loads, invoke-custom, etc.).
                                            op !in 0x32..0x3d && op !in listOf(0x00, 0x0e, 0x0f, 0x10, 0x11, 0x1d, 0x1e) -> registers.clear()
                                        }
                                    }) return 0L to true
                                    if (scan.pass <= 1 && readsJson) for (model in buildsModels) {
                                        val lane = AttachUpstreamScan.modelLane(model) ?: continue
                                        scan.factoryLanes[caller] = lane
                                        resolution(lane, "JsonObject->$model", caller)
                                        reference(lane, "json_model_builder", caller)
                                    }
                                    if (matched.isNotEmpty() && !walk { p, pc, op, _ ->
                                        if (isInvoke(op)) readDexEntry(metadata, invalidMethods, u16(p + 2)) {
                                            val target = methodAt(u16(p + 2).toLong())
                                            for (lane in matched) if (scan.pass == 2 || lane in wholeMethod || pc in directSites.getValue(lane))
                                                scan.recordInvoke(lane, location, caller, target.full, pc, op)
                                        } else if (op == 0xfc || op == 0xfd) for (lane in matched) {
                                            if (scan.pass == 2 || lane in wholeMethod)
                                                scan.recordInvoke(lane, location, caller, "dynamic_call_site:${u16(p + 2)}", pc, op)
                                        }
                                    }) return 0L to true
                                }
                                if (scan.pass == 0) scan.priorityMethods.add("$location $caller")
                                for (lane in matched) scan.dump(lane, caller, "attach_push_signature lane=$lane $location depth=${(scan.pass - 1).coerceAtLeast(0)} owner=$owner caller=$caller access=$access code=${if (codeOff == 0L) 0 else 1}")
                            }
                    }
                }
                if (scanned != null && metadata.skippedEntries == before) scan.classesScanned[scan.pass]++
            }
            return methodIdsSize to false
        }

        callerXrefs.referenceProbe?.let { scan ->
            if (scan.pass == 0 && !scan.targetScope) { scan.classesTotal += classDefsSize; scan.dexFiles++ }
            val location = "source=${metadata.sourceIndex} dex=${metadata.dexIndex}"
            for (pi in 0 until protoIdsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                readDexEntry(metadata, invalidProtos, pi.toInt()) { protoAt(pi) }
            }
            val singletonFields = HashSet<Long>()
            val upstreamFields = HashSet<Long>()
            val upstreamMethods = HashSet<Long>()
            val upstreamTypes = HashSet<Long>()
            fun fieldAt(index: Long): Triple<String, String, String> {
                require(index in 0 until fieldIdsSize)
                val base = fieldIdsOff + (index * 8).toInt()
                val owner = typeAt(u16(base).toLong())
                val type = typeAt(u16(base + 2).toLong())
                val name = stringAt(u32(base + 4))
                require(owner.startsWith("L") && type != "V" && name.isNotEmpty())
                return Triple(owner, name, type)
            }
            for (ti in 0 until typeIdsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                readDexEntry(metadata, invalidTypes, ti.toInt()) {
                    val type = typeAt(ti)
                    if (PushReferenceScan.upstreamType(type)) {
                        upstreamTypes.add(ti)
                        if (scan.pass == 0) scan.upstream.add("push_refs_upstream_resolution $location requested_descriptor=LX/7UA; resolved_descriptor=$type")
                    }
                }
            }
            for (fi in 0 until fieldIdsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                readDexEntry(metadata, invalidFields, fi.toInt()) {
                    val (owner, name, type) = fieldAt(fi)
                    if (PushReferenceScan.singletonField(owner, name)) {
                        singletonFields.add(fi)
                        if (scan.pass == 0) scan.singleton.add("push_refs_singleton_resolution $location requested_descriptor=LX/5uf; requested_field=A00 resolved_field=$owner.$name:$type case_sensitive=0")
                    }
                    if (PushReferenceScan.upstreamType(owner) || PushReferenceScan.upstreamType(type)) upstreamFields.add(fi)
                }
            }
            for (mi in 0 until methodIdsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                readDexEntry(metadata, invalidMethods, mi.toInt()) {
                    validateMethod(mi)
                    val base = methodIdsOff + (mi * 8).toInt()
                    val (params, result) = protoAt(u16(base + 2).toLong())
                    if (PushReferenceScan.upstreamType(typeAt(u16(base).toLong())) ||
                        PushReferenceScan.upstreamType(result) || params.any { PushReferenceScan.upstreamType(it) }) upstreamMethods.add(mi)
                }
            }
            for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return 0L to true
                val before = metadata.skippedEntries
                metadata.stage = DexFailureStage.class_defs
                val scanned = readDexEntry(metadata, invalidClasses, ci.toInt()) referenceClass@{
                    val base = classDefsOff + (ci * 32).toInt()
                    val owner = typeAt(u32(base))
                    require(owner.startsWith("L"))
                    if (scan.pass == 0) {
                        val parent = u32(base + 8)
                        val parents = typeList(u32(base + 12)).toMutableList()
                        if (parent != 0xffffffffL) parents.add(typeAt(parent))
                        for (type in parents) if (PushReferenceScan.upstreamType(type)) {
                            scan.upstreamSites++
                            scan.upstream.add("push_refs_upstream_reference $location kind=supertype owner=$owner target=$type")
                        }
                    }
                    val data = u32(base + 24)
                    if (data == 0L) return@referenceClass
                    require(data >= 112L && data < b.size.toLong())
                    var off = data.toInt()
                    val (sf, o1) = uleb(off); off = o1
                    val (inf, o2) = uleb(off); off = o2
                    val (dm, o3) = uleb(off); off = o3
                    val (vm, o4) = uleb(off); off = o4
                    for (count in longArrayOf(sf, inf)) {
                        var index = 0L
                        for (i in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return 0L to true
                            val (diff, n1) = uleb(off); off = n1; index += diff
                            val (_, n2) = uleb(off); off = n2
                            require(index in 0 until fieldIdsSize)
                            readDexEntry(metadata, invalidFields, index.toInt()) {
                                val (fieldOwner, name, type) = fieldAt(index)
                                require(fieldOwner == owner)
                                if (scan.pass == 0 && PushReferenceScan.upstreamType(type)) {
                                    scan.upstreamSites++
                                    scan.upstream.add("push_refs_upstream_reference $location kind=field_declaration owner=$owner field=$name:$type")
                                }
                            }
                        }
                    }
                    for (count in longArrayOf(dm, vm)) {
                        var index = 0L
                        for (i in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return 0L to true
                            val (diff, n1) = uleb(off); off = n1; index += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            if (index !in 0 until methodIdsSize) { metadata.skippedEntries++; continue }
                            readDexEntry(metadata, invalidMethods, index.toInt()) referenceMethod@{
                                require(typeAt(u16(methodIdsOff + (index * 8).toInt()).toLong()) == owner)
                                val signature = methodSignature(index)
                                val caller = "$owner.$signature"
                                val hop = scan.pass == 1 && caller in scan.targets
                                if (scan.pass == 1 && !hop) return@referenceMethod
                                val branch = if (signature.substringBefore('(').equals("Ak5", true)) "Ak5_callback" else "other_entry"
                                fun upstream(kind: String, target: String, pc: Int = -1, op: Int = -1) {
                                    scan.upstreamSites++
                                    scan.upstream.add("push_refs_upstream_reference $location kind=$kind owner=$owner caller=$caller access=$access pc=$pc opcode=$op target=$target branch=$branch")
                                }
                                if (scan.pass == 0 && index in upstreamMethods) upstream("signature", caller)
                                if (hop) {
                                    scan.targetDefinitions.add(caller)
                                    scan.singleton.add("push_refs_singleton_signature $location depth=1 owner=$owner caller=$caller access=$access code=${if (codeOff == 0L) 0 else 1}")
                                }
                                if (codeOff == 0L) return@referenceMethod
                                require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                val code = codeOff.toInt()
                                val size = u32(code + 12)
                                require(size <= (b.size.toLong() - code - 16) / 2)
                                val end = code + 16 + (size * 2).toInt()
                                fun walk(visit: (Int, Int, Int) -> Unit): Boolean {
                                    var p = code + 16
                                    while (p < end) {
                                        if (System.currentTimeMillis() >= deadline) return false
                                        val unit = u16(p)
                                        val op = unit and 0xff
                                        if (op == 0 && unit != 0) {
                                            require(p <= end - 4)
                                            val bytes = when (unit) {
                                                0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                                0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                                0x0300 -> {
                                                    require(p <= end - 8)
                                                    ((u32(p + 4) * u16(p + 2) + 1) / 2 + 4) * 2
                                                }
                                                else -> throw IllegalArgumentException()
                                            }
                                            require(bytes <= end - p)
                                            p += bytes.toInt(); continue
                                        }
                                        val length = opcodeLen(op)
                                        require(length * 2 <= end - p)
                                        visit((p - code - 16) / 2, op, if (length >= 2) u16(p + 2) else -1)
                                        p += length * 2
                                    }
                                    return true
                                }
                                var singletonReader = false
                                if (scan.pass == 0 && !walk { pc, op, operand ->
                                    val ref = operand.toLong()
                                    if (op in 0x52..0x6d) {
                                        require(ref in 0 until fieldIdsSize)
                                        readDexEntry(metadata, invalidFields, operand) {
                                            val (fo, fn, ft) = fieldAt(ref)
                                            val target = "$fo.$fn:$ft"
                                            // sget/sget-wide/sget-object and primitive variants only.
                                            if (op in 0x60..0x66 && ref in singletonFields) {
                                                singletonReader = true; scan.singletonSites++
                                                scan.singleton.add("push_refs_singleton_reference $location owner=$owner caller=$caller access=$access pc=$pc opcode=$op target=$target")
                                            }
                                            if (ref in upstreamFields) upstream("field", target, pc, op)
                                        }
                                    }
                                    if (op in listOf(0x1c, 0x1f, 0x20, 0x22, 0x23, 0x24, 0x25)) {
                                        val type = typeAt(ref)
                                        if (ref in upstreamTypes) upstream("type", type, pc, op)
                                    }
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) {
                                        require(ref in 0 until methodIdsSize)
                                        if (ref in upstreamMethods) readDexEntry(metadata, invalidMethods, operand) {
                                            val target = typeAt(u16(methodIdsOff + operand * 8).toLong()) + "." + methodSignature(ref)
                                            upstream("invoke", target, pc, op)
                                        }
                                    }
                                }) return 0L to true
                                if (singletonReader) scan.singleton.add("push_refs_singleton_signature $location depth=0 owner=$owner caller=$caller access=$access code=1")
                                // Rewalk only matched bodies so invokes before the sget are included,
                                // without retaining unbounded method instructions in memory.
                                if ((singletonReader || hop) && !walk { pc, op, operand ->
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) {
                                        require(operand.toLong() in 0 until methodIdsSize)
                                        readDexEntry(metadata, invalidMethods, operand) {
                                            val target = typeAt(u16(methodIdsOff + operand * 8).toLong()) + "." + methodSignature(operand.toLong())
                                            scan.recordInvoke(location, caller, target, pc, op)
                                        }
                                    } else if (op == 0xfc || op == 0xfd) scan.recordInvoke(location, caller, "dynamic_call_site:$operand", pc, op)
                                }) return 0L to true
                            }
                        }
                    }
                }
                if (scanned != null && metadata.skippedEntries == before) {
                    if (scan.pass == 0) scan.classesScanned++ else scan.hopClassesScanned++
                }
            }
            return methodIdsSize to false
        }

        // 1.9.10: resolve case-insensitively from type refs, then use those exact
        // per-DEX IDs for definitions and callers. Counts retain case/representation
        // differences, while the report identifies every resolved descriptor.
        // Instruction strings and source paths never leave here.
        val originTypeIds = HashSet<Long>()
        val origin = callerXrefs.pushOrigin
        val chain = callerXrefs.pushChain
        if (!chain.chainOnly) { origin.dexFiles++; if (!chain.targetScope) chain.classesTotal += classDefsSize }
        // Check unreferenced type/proto entries too, without turning a bad
        // row into a whole-table failure. All loops retain the scan deadline.
        for (ti in 0 until typeIdsSize) {
            if (System.currentTimeMillis() >= deadline) return 0L to true
            readDexEntry(metadata, invalidTypes, ti.toInt()) {
                val descriptor = typeAt(ti)
                if (PushOriginScan.matchesOwner(descriptor)) {
                    originTypeIds.add(ti)
                    if (!chain.chainOnly) origin.typeReference(descriptor)
                }
                if (!chain.chainOnly) chain.type(descriptor)
            }
        }
        for (pi in 0 until protoIdsSize) {
            if (System.currentTimeMillis() >= deadline) return 0L to true
            readDexEntry(metadata, invalidProtos, pi.toInt()) { protoAt(pi) }
        }
        // Run push-origin diagnostics first. Within each DEX, exact origin
        // definitions/bodies precede reverse callers. All passes
        // share the acquisition deadline and malformed-entry accounting.
        fun scanPushOrigin(): Boolean {
            val refs = HashMap<Long, String>()
            for (mi in 0 until methodIdsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.method_table
                readDexEntry(metadata, invalidMethods, mi.toInt()) {
                    val base = methodIdsOff + (mi * 8).toInt()
                    val ownerType = u16(base).toLong()
                    if (ownerType in originTypeIds) {
                        validateMethod(mi)
                        refs[mi] = typeAt(ownerType)
                        if (!chain.chainOnly) origin.methodRefs++
                    }
                }
            }
            for (sourcePass in if (chain.definitionsOnly) listOf(true) else listOf(true, false)) for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.class_defs
                var considered = false
                val scanned = readDexEntry(metadata, invalidClasses, ci.toInt()) sourceClass@{
                    val base = (classDefsOff + ci * 32).toInt()
                    val ownerType = u32(base)
                    val owner = typeAt(ownerType)
                    require(owner.startsWith("L"))
                    val originClass = ownerType in originTypeIds
                    val root = PushChainScan.requested(owner)
                    val source = if (chain.chainOnly) chain.targets.any { it.startsWith("$owner.") }
                        else originClass || root != null
                    if (source != sourcePass) return@sourceClass
                    considered = true
                    // Every class is considered for entry callers; host code cannot be a
                    // guest entry, but an explicit reference still remains static evidence.
                    val entry = if (source && originClass && !chain.chainOnly)
                        origin.also { it.observed = true; it.classDefs++ } else null
                    if (source && root != null && !chain.chainOnly) chain.defined.add(owner)
                    if (!source && refs.isEmpty()) return@sourceClass
                    val dataOff = u32(base + 24)
                    if (dataOff == 0L) return@sourceClass
                    require(dataOff >= 112L && dataOff < b.size.toLong())
                    var off = dataOff.toInt()
                    val (staticFields, o1) = uleb(off); off = o1
                    val (instanceFields, o2) = uleb(off); off = o2
                    val (directMethods, o3) = uleb(off); off = o3
                    val (virtualMethods, o4) = uleb(off); off = o4
                    for ((group, count) in longArrayOf(staticFields, instanceFields).withIndex()) {
                        var fieldIdx = 0L
                        for (fi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; fieldIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            if (source && !chain.chainOnly) {
                                require(fieldIdx in 0 until fieldIdsSize)
                                metadata.stage = DexFailureStage.field_table
                                readDexEntry(metadata, invalidFields, fieldIdx.toInt()) {
                                    val fieldBase = fieldIdsOff + (fieldIdx * 8).toInt()
                                    require(typeAt(u16(fieldBase).toLong()) == owner)
                                    val type = typeAt(u16(fieldBase + 2).toLong())
                                    val name = stringAt(u32(fieldBase + 4))
                                    require(type != "V" && name.isNotEmpty())
                                    if (entry != null) {
                                        entry.fields++
                                        entry.rows.add("field", "push_origin_field $owner.$name:$type access=$access static=${if (group == 0) 1 else 0}")
                                    }
                                    if (root != null) chain.rows.getValue(root).add("push_chain_field $owner.$name:$type access=$access static=${if (group == 0) 1 else 0}")
                                }
                            }
                        }
                    }
                    for (count in longArrayOf(directMethods, virtualMethods)) {
                        var methodIdx = 0L
                        for (mi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; methodIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            if (methodIdx !in 0 until methodIdsSize) {
                                metadata.skippedEntries++; continue
                            }
                            metadata.stage = DexFailureStage.method_table
                            readDexEntry(metadata, invalidMethods, methodIdx.toInt()) sourceMethod@{
                                validateMethod(methodIdx)
                                require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == owner)
                                val signature = methodSignature(methodIdx)
                                val caller = "$owner.$signature"
                                val dumpRoot = source && root != null && !chain.chainOnly
                                val dumpHop = chain.chainOnly && caller in chain.targets
                                if (entry != null) entry.method(caller, signature.substringBefore('('), access, codeOff != 0L)
                                val signatureRow = "push_chain_signature $caller access=$access code=${if (codeOff != 0L) 1 else 0}"
                                if (dumpRoot) chain.rows.getValue(root!!).add(signatureRow)
                                if (dumpHop) { chain.targetDefinitions.add(caller); chain.hops.add(signatureRow) }
                                if (codeOff == 0L || entry == null && !dumpRoot && !dumpHop && refs.isEmpty()) return@sourceMethod
                                require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                val code = codeOff.toInt()
                                val size = u32(code + 12)
                                var p = code + 16
                                require(size <= (b.size.toLong() - p) / 2)
                                val end = p + (size * 2).toInt()
                                while (p < end) {
                                    if (System.currentTimeMillis() >= deadline) return false
                                    val unit = u16(p)
                                    val op = unit and 0xff
                                    if (op == 0 && unit != 0) {
                                        require(p <= end - 4)
                                        val bytes = when (unit) {
                                            0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                            0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                            0x0300 -> {
                                                require(p <= end - 8)
                                                ((u32(p + 4) * u16(p + 2) + 1) / 2 + 4) * 2
                                            }
                                            else -> throw IllegalArgumentException()
                                        }
                                        require(bytes <= (end - p).toLong())
                                        p += bytes.toInt(); continue
                                    }
                                    require(opcodeLen(op) * 2 <= end - p)
                                    if (entry != null && (op == 0x1a || op == 0x1b)) {
                                        val stringIdx = if (op == 0x1a) u16(p + 2).toLong() else u32(p + 2)
                                        require(stringIdx in 0 until stringIdsSize)
                                        readDexEntry(metadata, invalidStrings, stringIdx.toInt()) {
                                            entry.constant(caller, stringAt(stringIdx), (p - code - 16) / 2, op)
                                        }
                                    }
                                    // invoke-custom references a call-site, not a method_id.
                                    // Keep the site category/index without resolving bootstrap arguments.
                                    if (entry != null && (op == 0xfc || op == 0xfd))
                                        entry.call(caller, "dynamic_call_site:${u16(p + 2)}", (p - code - 16) / 2, op)
                                    if ((dumpRoot || dumpHop) && (op == 0xfc || op == 0xfd))
                                        chain.recordInvoke(owner, caller, "dynamic_call_site:${u16(p + 2)}", (p - code - 16) / 2, op, dumpHop)
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) {
                                        val refIdx = u16(p + 2).toLong()
                                        require(refIdx in 0 until methodIdsSize)
                                        if (entry != null || dumpRoot || dumpHop || refIdx in refs) readDexEntry(metadata, invalidMethods, refIdx.toInt()) {
                                            validateMethod(refIdx)
                                            val targetOwner = typeAt(u16(methodIdsOff + (refIdx * 8).toInt()).toLong())
                                            val targetSignature = methodSignature(refIdx)
                                            val target = "$targetOwner.$targetSignature"
                                            val pc = (p - code - 16) / 2
                                            if (entry != null) entry.call(caller, target, pc, op)
                                            if (dumpRoot || dumpHop) chain.recordInvoke(owner, caller, target, pc, op, dumpHop)
                                            if (!chain.definitionsOnly && refIdx in refs &&
                                                (targetSignature == "run()V" || targetSignature.endsWith("()V") &&
                                                !targetSignature.startsWith("<") && op in listOf(0x71, 0x77)))
                                                chain.callers.add("push_origin_entry_caller source=${metadata.sourceIndex} dex=${metadata.dexIndex} caller=$caller access=$access pc=$pc opcode=$op target=$target")
                                            if (!chain.definitionsOnly && !owner.startsWith("Ltop/niunaijun/") && refIdx in refs && op in 0x6e..0x78 &&
                                                (!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76))
                                                callerXrefs.pushOrigin
                                                    .caller(caller, target, access, pc, op)
                                        }
                                    }
                                    p += opcodeLen(op) * 2
                                }
                            }
                        }
                    }
                }
                if (considered && scanned != null && !chain.definitionsOnly) chain.classesScanned++
            }
            return true
        }
        if (!scanPushOrigin()) return 0L to true
        // Return for every DEX, so later DEX entries also get the full origin deadline.
        // No legacy method, field, string, session-key or caller pass runs in production.
        if (!legacyProbes) return methodIdsSize to false
        // Run upstream push diagnostics after push origin. Within each DEX, exact upstream
        // definitions/bodies precede reverse callers. All passes
        // share the acquisition deadline and malformed-entry accounting.
        fun scanPushUpstream(): Boolean {
            val refs = HashMap<Long, String>()
            for (mi in 0 until methodIdsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.method_table
                readDexEntry(metadata, invalidMethods, mi.toInt()) {
                    val base = methodIdsOff + (mi * 8).toInt()
                    val owner = typeAt(u16(base).toLong())
                    if (owner == PushUpstreamScan.owner) {
                        validateMethod(mi)
                        refs[mi] = owner
                    }
                }
            }
            for (sourcePass in listOf(true, false)) for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.class_defs
                readDexEntry(metadata, invalidClasses, ci.toInt()) sourceClass@{
                    val base = (classDefsOff + ci * 32).toInt()
                    val owner = typeAt(u32(base))
                    require(owner.startsWith("L"))
                    val source = owner == PushUpstreamScan.owner
                    if (source != sourcePass || owner.startsWith("Ltop/niunaijun/")) return@sourceClass
                    val entry = if (source) callerXrefs.pushUpstream.also { it.observed = true } else null
                    if (!source && refs.isEmpty()) return@sourceClass
                    val dataOff = u32(base + 24)
                    if (dataOff == 0L) return@sourceClass
                    require(dataOff >= 112L && dataOff < b.size.toLong())
                    var off = dataOff.toInt()
                    val (staticFields, o1) = uleb(off); off = o1
                    val (instanceFields, o2) = uleb(off); off = o2
                    val (directMethods, o3) = uleb(off); off = o3
                    val (virtualMethods, o4) = uleb(off); off = o4
                    for ((group, count) in longArrayOf(staticFields, instanceFields).withIndex()) {
                        var fieldIdx = 0L
                        for (fi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; fieldIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            if (source) {
                                require(fieldIdx in 0 until fieldIdsSize)
                                metadata.stage = DexFailureStage.field_table
                                readDexEntry(metadata, invalidFields, fieldIdx.toInt()) {
                                    val fieldBase = fieldIdsOff + (fieldIdx * 8).toInt()
                                    require(typeAt(u16(fieldBase).toLong()) == owner)
                                    val type = typeAt(u16(fieldBase + 2).toLong())
                                    val name = stringAt(u32(fieldBase + 4))
                                    require(type != "V" && name.isNotEmpty())
                                    entry!!.fields++
                                    entry.rows.add("field", "push_upstream_field $owner.$name:$type access=$access static=${if (group == 0) 1 else 0}")
                                }
                            }
                        }
                    }
                    for (count in longArrayOf(directMethods, virtualMethods)) {
                        var methodIdx = 0L
                        for (mi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; methodIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            if (methodIdx !in 0 until methodIdsSize) {
                                metadata.skippedEntries++; continue
                            }
                            metadata.stage = DexFailureStage.method_table
                            readDexEntry(metadata, invalidMethods, methodIdx.toInt()) sourceMethod@{
                                validateMethod(methodIdx)
                                require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == owner)
                                val signature = methodSignature(methodIdx)
                                val caller = "$owner.$signature"
                                if (source) entry!!.method(caller, signature.substringBefore('('), access, codeOff != 0L)
                                if (codeOff == 0L) return@sourceMethod
                                require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                val code = codeOff.toInt()
                                val size = u32(code + 12)
                                var p = code + 16
                                require(size <= (b.size.toLong() - p) / 2)
                                val end = p + (size * 2).toInt()
                                while (p < end) {
                                    if (System.currentTimeMillis() >= deadline) return false
                                    val unit = u16(p)
                                    val op = unit and 0xff
                                    if (op == 0 && unit != 0) {
                                        require(p <= end - 4)
                                        val bytes = when (unit) {
                                            0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                            0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                            0x0300 -> {
                                                require(p <= end - 8)
                                                ((u32(p + 4) * u16(p + 2) + 1) / 2 + 4) * 2
                                            }
                                            else -> throw IllegalArgumentException()
                                        }
                                        require(bytes <= (end - p).toLong())
                                        p += bytes.toInt(); continue
                                    }
                                    require(opcodeLen(op) * 2 <= end - p)
                                    if (source && (op == 0x1a || op == 0x1b)) {
                                        val stringIdx = if (op == 0x1a) u16(p + 2).toLong() else u32(p + 2)
                                        require(stringIdx in 0 until stringIdsSize)
                                        readDexEntry(metadata, invalidStrings, stringIdx.toInt()) {
                                            entry!!.constant(caller, stringAt(stringIdx), (p - code - 16) / 2, op)
                                        }
                                    }
                                    // invoke-custom references a call-site, not a method_id.
                                    // Keep the site category/index without resolving bootstrap arguments.
                                    if (source && (op == 0xfc || op == 0xfd))
                                        entry!!.call(caller, "dynamic_call_site:${u16(p + 2)}", (p - code - 16) / 2, op)
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) {
                                        val refIdx = u16(p + 2).toLong()
                                        require(refIdx in 0 until methodIdsSize)
                                        if (source || refIdx in refs) readDexEntry(metadata, invalidMethods, refIdx.toInt()) {
                                            validateMethod(refIdx)
                                            val targetOwner = typeAt(u16(methodIdsOff + (refIdx * 8).toInt()).toLong())
                                            val targetSignature = methodSignature(refIdx)
                                            val target = "$targetOwner.$targetSignature"
                                            val pc = (p - code - 16) / 2
                                            if (source) entry!!.call(caller, target, pc, op)
                                            if (refIdx in refs && op in 0x6e..0x78 &&
                                                (!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76))
                                                callerXrefs.pushUpstream
                                                    .caller(caller, target, access, pc, op)
                                        }
                                    }
                                    p += opcodeLen(op) * 2
                                }
                            }
                        }
                    }
                }
            }
            return true
        }
        if (!scanPushUpstream()) return 0L to true
        // Run push-handler diagnostics after upstream push. Within each DEX, exact handler
        // definitions/bodies precede reverse callers. All passes
        // share the acquisition deadline and malformed-entry accounting.
        fun scanPushHandler(): Boolean {
            val refs = HashMap<Long, String>()
            for (mi in 0 until methodIdsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.method_table
                readDexEntry(metadata, invalidMethods, mi.toInt()) {
                    val base = methodIdsOff + (mi * 8).toInt()
                    val owner = typeAt(u16(base).toLong())
                    val name = stringAt(u32(base + 4))
                    if (owner == PushHandlerScan.owner) {
                        validateMethod(mi)
                        refs[mi] = owner
                    }
                }
            }
            for (sourcePass in listOf(true, false)) for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.class_defs
                readDexEntry(metadata, invalidClasses, ci.toInt()) sourceClass@{
                    val base = (classDefsOff + ci * 32).toInt()
                    val owner = typeAt(u32(base))
                    require(owner.startsWith("L"))
                    val source = owner == PushHandlerScan.owner
                    if (source != sourcePass || owner.startsWith("Ltop/niunaijun/")) return@sourceClass
                    val entry = if (source) callerXrefs.pushHandler.also { it.observed = true } else null
                    if (!source && refs.isEmpty()) return@sourceClass
                    val dataOff = u32(base + 24)
                    if (dataOff == 0L) return@sourceClass
                    require(dataOff >= 112L && dataOff < b.size.toLong())
                    var off = dataOff.toInt()
                    val (staticFields, o1) = uleb(off); off = o1
                    val (instanceFields, o2) = uleb(off); off = o2
                    val (directMethods, o3) = uleb(off); off = o3
                    val (virtualMethods, o4) = uleb(off); off = o4
                    for ((group, count) in longArrayOf(staticFields, instanceFields).withIndex()) {
                        var fieldIdx = 0L
                        for (fi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; fieldIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            if (source) {
                                require(fieldIdx in 0 until fieldIdsSize)
                                metadata.stage = DexFailureStage.field_table
                                readDexEntry(metadata, invalidFields, fieldIdx.toInt()) {
                                    val fieldBase = fieldIdsOff + (fieldIdx * 8).toInt()
                                    require(typeAt(u16(fieldBase).toLong()) == owner)
                                    val type = typeAt(u16(fieldBase + 2).toLong())
                                    val name = stringAt(u32(fieldBase + 4))
                                    require(type != "V" && name.isNotEmpty())
                                    entry!!.fields++
                                    entry.rows.add("field", "push_handler_field $owner.$name:$type access=$access static=${if (group == 0) 1 else 0}")
                                }
                            }
                        }
                    }
                    for (count in longArrayOf(directMethods, virtualMethods)) {
                        var methodIdx = 0L
                        for (mi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; methodIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            if (methodIdx !in 0 until methodIdsSize) {
                                metadata.skippedEntries++; continue
                            }
                            metadata.stage = DexFailureStage.method_table
                            readDexEntry(metadata, invalidMethods, methodIdx.toInt()) sourceMethod@{
                                validateMethod(methodIdx)
                                require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == owner)
                                val signature = methodSignature(methodIdx)
                                val caller = "$owner.$signature"
                                if (source) entry!!.method(caller, signature.substringBefore('('), access, codeOff != 0L)
                                if (codeOff == 0L) return@sourceMethod
                                require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                val code = codeOff.toInt()
                                val size = u32(code + 12)
                                var p = code + 16
                                require(size <= (b.size.toLong() - p) / 2)
                                val end = p + (size * 2).toInt()
                                while (p < end) {
                                    if (System.currentTimeMillis() >= deadline) return false
                                    val unit = u16(p)
                                    val op = unit and 0xff
                                    if (op == 0 && unit != 0) {
                                        require(p <= end - 4)
                                        val bytes = when (unit) {
                                            0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                            0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                            0x0300 -> {
                                                require(p <= end - 8)
                                                ((u32(p + 4) * u16(p + 2) + 1) / 2 + 4) * 2
                                            }
                                            else -> throw IllegalArgumentException()
                                        }
                                        require(bytes <= (end - p).toLong())
                                        p += bytes.toInt(); continue
                                    }
                                    require(opcodeLen(op) * 2 <= end - p)
                                    if (source && (op == 0x1a || op == 0x1b)) {
                                        val stringIdx = if (op == 0x1a) u16(p + 2).toLong() else u32(p + 2)
                                        require(stringIdx in 0 until stringIdsSize)
                                        readDexEntry(metadata, invalidStrings, stringIdx.toInt()) {
                                            entry!!.constant(caller, stringAt(stringIdx), (p - code - 16) / 2, op)
                                        }
                                    }
                                    // invoke-custom references a call-site, not a method_id.
                                    // Keep the site category/index without resolving bootstrap arguments.
                                    if (source && (op == 0xfc || op == 0xfd))
                                        entry!!.call(caller, "dynamic_call_site:${u16(p + 2)}", (p - code - 16) / 2, op)
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) {
                                        val refIdx = u16(p + 2).toLong()
                                        require(refIdx in 0 until methodIdsSize)
                                        if (source || refIdx in refs) readDexEntry(metadata, invalidMethods, refIdx.toInt()) {
                                            validateMethod(refIdx)
                                            val targetOwner = typeAt(u16(methodIdsOff + (refIdx * 8).toInt()).toLong())
                                            val targetSignature = methodSignature(refIdx)
                                            val target = "$targetOwner.$targetSignature"
                                            val pc = (p - code - 16) / 2
                                            if (source) entry!!.call(caller, target, pc, op)
                                            if (refIdx in refs && op in 0x6e..0x78 &&
                                                (!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76))
                                                callerXrefs.pushHandler
                                                    .caller(caller, target, access, pc, op)
                                        }
                                    }
                                    p += opcodeLen(op) * 2
                                }
                            }
                        }
                    }
                }
            }
            return true
        }
        if (!scanPushHandler()) return 0L to true
        // Run source diagnostics before general field/method/string scans. Within
        // each DEX, source definitions/bodies precede reverse callers. All passes
        // share the acquisition deadline and malformed-entry accounting.
        fun scanNotificationSource(): Boolean {
            val refs = HashMap<Long, String>()
            for (mi in 0 until methodIdsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.method_table
                readDexEntry(metadata, invalidMethods, mi.toInt()) {
                    val base = methodIdsOff + (mi * 8).toInt()
                    val owner = typeAt(u16(base).toLong())
                    val name = stringAt(u32(base + 4))
                    if (owner in NotificationSourceScan.sources ||
                        owner in NotificationSourceScan.models && name == "<init>") {
                        validateMethod(mi)
                        refs[mi] = owner
                    }
                }
            }
            for (sourcePass in listOf(true, false)) for (ci in 0 until classDefsSize) {
                if (System.currentTimeMillis() >= deadline) return false
                metadata.stage = DexFailureStage.class_defs
                readDexEntry(metadata, invalidClasses, ci.toInt()) sourceClass@{
                    val base = (classDefsOff + ci * 32).toInt()
                    val owner = typeAt(u32(base))
                    require(owner.startsWith("L"))
                    val source = owner in NotificationSourceScan.sources
                    if (source != sourcePass || owner.startsWith("Ltop/niunaijun/")) return@sourceClass
                    val entry = if (owner in NotificationSourceScan.owners)
                        callerXrefs.notificationSource.entry(owner).also { it.observed = true } else null
                    if (!source && refs.isEmpty()) return@sourceClass
                    val dataOff = u32(base + 24)
                    if (dataOff == 0L) return@sourceClass
                    require(dataOff >= 112L && dataOff < b.size.toLong())
                    var off = dataOff.toInt()
                    val (staticFields, o1) = uleb(off); off = o1
                    val (instanceFields, o2) = uleb(off); off = o2
                    val (directMethods, o3) = uleb(off); off = o3
                    val (virtualMethods, o4) = uleb(off); off = o4
                    for ((group, count) in longArrayOf(staticFields, instanceFields).withIndex()) {
                        var fieldIdx = 0L
                        for (fi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; fieldIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            if (source) {
                                require(fieldIdx in 0 until fieldIdsSize)
                                metadata.stage = DexFailureStage.field_table
                                readDexEntry(metadata, invalidFields, fieldIdx.toInt()) {
                                    val fieldBase = fieldIdsOff + (fieldIdx * 8).toInt()
                                    require(typeAt(u16(fieldBase).toLong()) == owner)
                                    val type = typeAt(u16(fieldBase + 2).toLong())
                                    val name = stringAt(u32(fieldBase + 4))
                                    require(type != "V" && name.isNotEmpty())
                                    entry!!.fields++
                                    entry.rows.add("field", "notif_source_field $owner.$name:$type access=$access static=${if (group == 0) 1 else 0}")
                                }
                            }
                        }
                    }
                    for (count in longArrayOf(directMethods, virtualMethods)) {
                        var methodIdx = 0L
                        for (mi in 0 until count) {
                            if (System.currentTimeMillis() >= deadline) return false
                            val (diff, n1) = uleb(off); off = n1; methodIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            if (methodIdx !in 0 until methodIdsSize) {
                                metadata.skippedEntries++; continue
                            }
                            metadata.stage = DexFailureStage.method_table
                            readDexEntry(metadata, invalidMethods, methodIdx.toInt()) sourceMethod@{
                                validateMethod(methodIdx)
                                require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == owner)
                                val signature = methodSignature(methodIdx)
                                val caller = "$owner.$signature"
                                if (source) entry!!.method(caller, signature.substringBefore('('), access, codeOff != 0L)
                                if (codeOff == 0L) return@sourceMethod
                                require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                val code = codeOff.toInt()
                                val size = u32(code + 12)
                                var p = code + 16
                                require(size <= (b.size.toLong() - p) / 2)
                                val end = p + (size * 2).toInt()
                                while (p < end) {
                                    if (System.currentTimeMillis() >= deadline) return false
                                    val unit = u16(p)
                                    val op = unit and 0xff
                                    if (op == 0 && unit != 0) {
                                        require(p <= end - 4)
                                        val bytes = when (unit) {
                                            0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                            0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                            0x0300 -> {
                                                require(p <= end - 8)
                                                ((u32(p + 4) * u16(p + 2) + 1) / 2 + 4) * 2
                                            }
                                            else -> throw IllegalArgumentException()
                                        }
                                        require(bytes <= (end - p).toLong())
                                        p += bytes.toInt(); continue
                                    }
                                    require(opcodeLen(op) * 2 <= end - p)
                                    if (op in 0x6e..0x72 || op in 0x74..0x78 || op == 0xfa || op == 0xfb) {
                                        val refIdx = u16(p + 2).toLong()
                                        require(refIdx in 0 until methodIdsSize)
                                        if (source || refIdx in refs) readDexEntry(metadata, invalidMethods, refIdx.toInt()) {
                                            validateMethod(refIdx)
                                            val targetOwner = typeAt(u16(methodIdsOff + (refIdx * 8).toInt()).toLong())
                                            val targetSignature = methodSignature(refIdx)
                                            val target = "$targetOwner.$targetSignature"
                                            val pc = (p - code - 16) / 2
                                            if (source) entry!!.call(caller, target, pc, op)
                                            if (refIdx in refs && op in 0x6e..0x78 &&
                                                (!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76))
                                                callerXrefs.notificationSource.entry(refs.getValue(refIdx))
                                                    .caller(caller, target, access, pc, op)
                                        }
                                    }
                                    p += opcodeLen(op) * 2
                                }
                            }
                        }
                    }
                }
            }
            return true
        }
        if (!scanNotificationSource()) return 0L to true
        // Exact field references, local to this DEX. Same names on other owners
        // or non-boolean fields never qualify, even with an iget-boolean opcode.
        val stateFieldRefs = HashMap<Int, Int>()
        for (fi in 0 until fieldIdsSize) {
            if (System.currentTimeMillis() >= deadline) return 0L to true
            metadata.stage = DexFailureStage.field_table
            readDexEntry(metadata, invalidFields, fi.toInt()) {
                val base = fieldIdsOff + (fi * 8).toInt()
                val owner = typeAt(u16(base).toLong())
                val type = typeAt(u16(base + 2).toLong())
                val name = stringAt(u32(base + 4))
                require(owner.startsWith("L") && type != "V" && name.isNotEmpty())
                if (owner == lifecycleStateClass && type == "Z" &&
                    name.length == 3 && name.startsWith("A0") && name[2] in '0'..'7') {
                    stateFieldRefs[fi.toInt()] = name[2] - '0'
                }
            }
        }
        // Method IDs are local to each DEX. Only actual constructor invokes
        // count; new-instance/type references or same-named methods do not.
        val lifecycleConstructors = HashSet<Long>()
        val engineA0ARefs = HashSet<Long>()
        val stateConstructorRefs = HashSet<Long>()
        val presenceMethodRefs = HashSet<Long>()
        val leaseMethodRefs = HashSet<Long>()
        val notificationModelRefs = HashMap<Long, String>()
        val notificationCallerRefs = HashMap<Long, String>()
        val notificationBuilderRefs = HashMap<Long, String>()
        val notificationFlowRefs = HashSet<Long>()
        var i = 0L
        var truncated = false
        while (i < methodIdsSize) {
            metadata.stage = DexFailureStage.method_table
            if (i % 8192L == 0L && i > 0 &&
                System.currentTimeMillis() >= deadline) {
                truncated = true
                break
            }
            readDexEntry(metadata, invalidMethods, i.toInt()) {
                validateMethod(i)
                val off = methodIdsOff + (i * 8).toInt()
                val classIdx = u16(off).toLong()
                val protoIdx = u16(off + 2).toLong()
                val nameIdx = u32(off + 4)
                val name = stringAt(nameIdx)
                if (typeAt(classIdx) == NotificationFlowScan.flowOwner && name in setOf("<init>", "emit"))
                    notificationFlowRefs.add(i)
                if (legacyProbes && typeAt(classIdx) in notificationBuilderClasses) notificationBuilderRefs[i] = typeAt(classIdx)
                if (legacyProbes) notificationModelTarget(typeAt(classIdx), name)?.let { notificationModelRefs[i] = it }
                if (legacyProbes && typeAt(classIdx) in notificationCallerClasses && name == "<init>")
                    notificationCallerRefs[i] = typeAt(classIdx)
                if (typeAt(classIdx) == presenceDumpClass) presenceMethodRefs.add(i)
                if (typeAt(classIdx) == leaseDumpClass && name == "A00") leaseMethodRefs.add(i)
                if (name == "<init>" && typeAt(classIdx) in lifecycleEventClasses) {
                    lifecycleConstructors.add(i)
                }
                if (name == "A0A" && typeAt(classIdx) == engineDumpClass &&
                    methodSignature(i) == engineA0ASignature) {
                    engineA0ARefs.add(i)
                }
                if (name == "<init>" && typeAt(classIdx) == lifecycleStateClass &&
                    methodSignature(i) == stateConstructorSignature) {
                    stateConstructorRefs.add(i)
                }
                if (name.contains("Presence")) {
                    val (allParams, returnType) = protoAt(protoIdx)
                    val params = allParams.take(64).toMutableList()
                    if (allParams.size > params.size) params.add("+" + (allParams.size - params.size) + "more")
                    val clazz = typeAt(classIdx)
                    val sig = "(" + params.joinToString(",") +
                        ")" + returnType
                    val hit = DexMethodHit(clazz, name, sig,
                        name.contains("Visible"))
                    hits[clazz + " " + name + sig] = hit
                }
            }
            i++
        }
        // String pool: byte-pattern prefilter for
        // "presence"/"visible" (ASCII in MUTF-8), decode
        // only matches. Filters keep URLs, addresses,
        // long opaque tokens and secret-ish strings out
        // of diagnostics.
        fun containsAscii(
            from: Int, to: Int, pattern: String
        ): Boolean {
            if (to - from < pattern.length) return false
            var pos = from
            val last = to - pattern.length
            while (pos <= last) {
                var j = 0
                while (j < pattern.length) {
                    var c = b[pos + j].toInt() and 0xff
                    if (c in 65..90) c += 32
                    if (c != pattern[j].code) break
                    j++
                }
                if (j == pattern.length) return true
                pos++
            }
            return false
        }
        val targetIdx = HashMap<Long, String>()
        val leaseTargetIdx = HashMap<Long, String>()
        val sessionTargetIdx = HashMap<Long, String>()
        metadata.stage = DexFailureStage.string_table
        var si = 0L
        while (si < stringIdsSize) {
            if (si % 8192L == 0L && si > 0 &&
                System.currentTimeMillis() >= deadline) {
                truncated = true
                break
            }
            stringCounters[0]++
            readDexEntry(metadata, invalidStrings, si.toInt()) {
                val (off, end) = stringBounds(si)
                if (end - off in 4..160 && listOf("session", "chat", "conversation", "://").any { containsAscii(off, end, it) }) {
                    callerXrefs.sessionLink.literal(String(b, off, end - off, Charsets.UTF_8))?.let {
                        sessionTargetIdx[si] = it
                    }
                }
                if (end - off in 10..16) {
                    val raw = String(b, off, end - off, Charsets.UTF_8)
                    if (raw in leaseStringTargets) leaseTargetIdx[si] = raw
                }
                if (end - off in 3..80 &&
                    containsAscii(off, end, "keepalive")) {
                    val raw = String(b, off, end - off,
                        Charsets.UTF_8)
                    val lowRaw = raw.lowercase()
                    if (!raw.contains("://") &&
                        !raw.contains('@') && !raw.contains('=') &&
                        !Regex("\\d{4,}").containsMatchIn(raw) &&
                        raw.count { it == ' ' } <= 2 &&
                        !lowRaw.contains("token") &&
                        !lowRaw.contains("secret") &&
                        !lowRaw.contains("password") &&
                        !lowRaw.contains("api_key") &&
                        !lowRaw.contains("apikey") &&
                        !lowRaw.contains("auth") &&
                        !lowRaw.contains("credential") &&
                        !lowRaw.contains("bearer") &&
                        !lowRaw.contains("session") &&
                        !lowRaw.contains("cookie") &&
                        !lowRaw.contains("private") &&
                        targetIdx.size < 40) {
                        targetIdx[si] = raw
                    }
                }
                if (end - off == 16) {
                    val raw = String(b, off, end - off,
                        Charsets.UTF_8)
                    if (raw == "presence_surface") {
                        targetIdx[si] = raw
                    }
                }
                if (end - off in 3..80 &&
                    (containsAscii(off, end, "presence") ||
                        containsAscii(off, end, "keepalive") ||
                        (containsAscii(off, end, "visible") &&
                            containsAscii(off, end, "surface")))) {
                    val value = String(b, off, end - off,
                        Charsets.UTF_8)
                    if (isDiagnosticString(value)) {
                        stringCounters[1]++
                        if (stringHits.size < 2000) {
                            stringHits.add(value)
                        } else if (!stringHits.contains(value)) {
                            stringCounters[2]++
                        }
                    }
                }
            }
            si++
        }
        // Xref phase (1.5.4): walk class_defs ->
        // class_data -> code_item instructions looking
        // for const-string references to the target
        // strings. Opcode lengths are code units;
        // payload pseudo-instructions handled by ident.
        run {
            metadata.stage = DexFailureStage.class_defs
            fun gatewaySignature(methodIdx: Long, access: Long): String? {
                require(methodIdx in 0 until methodIdsSize)
                val base = (methodIdsOff + methodIdx * 8).toInt()
                val clazz = typeAt(u16(base).toLong())
                if (clazz == leaseDumpClass) {
                    // HatchScreen's package and the return type are discovered
                    // from DEX; keep their full descriptors as the identity.
                    val (params, _) = protoAt(u16(base + 2).toLong())
                    return (clazz + "." + methodSignature(methodIdx)).takeIf {
                        isLeaseDumpMethod(stringAt(u32(base + 4)), params)
                    }
                }
                if (clazz == presenceDumpClass || clazz == hostDumpClass) {
                    val name = stringAt(u32(base + 4))
                    return (clazz + "." + methodSignature(methodIdx)).takeIf {
                        (clazz == presenceDumpClass && name == "invoke") ||
                            (clazz == hostDumpClass && name == "A05")
                    }
                }
                if (clazz == engineDumpClass) {
                    val name = stringAt(u32(base + 4))
                    return if (name in engineDumpNames ||
                        methodSignature(methodIdx) == engineA0ASignature)
                        clazz + "." + methodSignature(methodIdx) else null
                }
                if (clazz == managerDumpClass) {
                    return (clazz + "." + methodSignature(methodIdx)).takeIf {
                        stringAt(u32(base + 4)) == "A00"
                    }
                }
                if (clazz == gatewayDumpClass && stringAt(u32(base + 4)) == "A03") {
                    // Static state factory; keep every discovered descriptor.
                    return (clazz + "." + methodSignature(methodIdx)).takeIf { (access and 8L) != 0L }
                }
                if (clazz == lifecycleStateClass) {
                    return stateClinitTarget.takeIf {
                        methodSignature(methodIdx) == "<clinit>()V" && (access and 8L) != 0L
                    }
                }
                if (clazz != gatewayDumpClass) return null
                val signature = methodSignature(methodIdx)
                val expectedStatic = gatewayDumpSignatures[signature] ?: return null
                return (clazz + "." + signature).takeIf { expectedStatic == ((access and 8L) != 0L) }
            }
            var ci = 0L
            while (ci < classDefsSize) {
                if (ci % 256L == 0L && ci > 0 &&
                    System.currentTimeMillis() >= deadline) {
                    truncated = true
                    break
                }
                val classEntry = ci++
                readDexEntry(metadata, invalidClasses, classEntry.toInt()) classEntry@{
                    val base = (classDefsOff + classEntry * 32).toInt()
                    val classIdx = u32(base)
                    val dataOff = u32(base + 24).toInt()
                    val classDesc = typeAt(classIdx)
                    require(classDesc.startsWith("L"))
                    val fcmGuest = legacyProbes && !classDesc.startsWith("Ltop/niunaijun/")
                    val model by lazy { callerXrefs.notificationModel }
                    val modelClass = legacyProbes && classDesc == notificationModelClass
                    if (modelClass) model.observed = true
                    val notificationFlowClass = if (classDesc in notificationFlowClasses)
                        callerXrefs.notificationFlow.entry(classDesc).also { it.observed = true } else null
                    val notificationBuilderClass = if (legacyProbes && classDesc in notificationBuilderClasses)
                        callerXrefs.notificationBuilder.entry(classDesc).also { it.observed = true } else null
                    val notificationCoroutine = if (legacyProbes && classDesc in notificationCallerClasses)
                        callerXrefs.notificationCaller.entry(classDesc).also { it.observed = true } else null
                    val notificationClass = if (legacyProbes && classDesc in notificationDumpClasses)
                        callerXrefs.notificationDump.classes.getOrPut(classDesc) { NotificationDumpClass() } else null
                    val probeClass = PresenceProbeClass()
                    val namedProbe = legacyProbes && namedPresenceProbe(classDesc)
                    val collectProbe = legacyProbes && (namedProbe || guestProbeOwner(classDesc))
                    if (namedProbe) recordPresenceProbe(callerXrefs.presenceProbe, classDesc, probeClass)
                    val superIdx = u32(base + 8)
                    if (superIdx != 0xffffffffL) require(typeAt(superIdx).startsWith("L"))
                    require(typeList(u32(base + 12)).all { it.startsWith("L") })
                    val sourceIdx = u32(base + 16)
                    if (sourceIdx != 0xffffffffL) stringAt(sourceIdx)
                    for (offset in intArrayOf(20, 24, 28)) {
                        val value = u32(base + offset)
                        require(value == 0L || value >= 112L && value < b.size.toLong())
                    }
                    if (fcmGuest && superIdx != 0xffffffffL)
                        callerXrefs.fcmEntry.parent(classDesc, typeAt(superIdx))
                    if (packageClasses.size < 200) {
                        val desc = typeAt(classIdx)
                        // 1.5.7: gateway Json/serializer classes
                        // exhausted both collection and output
                        // caps. Collect only connection clues.
                        if (desc.startsWith(
                                "Lcom/facebook/aura/gateway/connection/") ||
                            desc.startsWith(
                                "Lcom/facebook/aura/gateway/HatchGateway")) {
                            packageClasses.add(desc)
                        }
                    }
                    val dumpClass = typeAt(classIdx) == gatewayDumpClass ||
                        typeAt(classIdx) == leaseDumpClass ||
                        typeAt(classIdx) == presenceDumpClass ||
                        typeAt(classIdx) == hostDumpClass ||
                        typeAt(classIdx) == engineDumpClass ||
                        typeAt(classIdx) == managerDumpClass ||
                        typeAt(classIdx) == lifecycleStateClass
                    // Invoke callers must be found even without xref strings
                    // and outside the targeted dump classes.
                    if (dataOff == 0 || (!fcmGuest && !guestProbeOwner(classDesc) && targetIdx.isEmpty() && leaseTargetIdx.isEmpty() && sessionTargetIdx.isEmpty() && !dumpClass && !namedProbe &&
                            lifecycleConstructors.isEmpty() && engineA0ARefs.isEmpty() &&
                            stateConstructorRefs.isEmpty() && stateFieldRefs.isEmpty() &&
                            presenceMethodRefs.isEmpty() && leaseMethodRefs.isEmpty() && notificationModelRefs.isEmpty() &&
                            notificationCallerRefs.isEmpty() && notificationBuilderRefs.isEmpty() && notificationFlowRefs.isEmpty())) return@classEntry
                    require(dataOff >= 112 && dataOff < b.size)
                    var off = dataOff
                    val (staticFields, o1) = uleb(off); off = o1
                    val (instanceFields, o2) = uleb(off); off = o2
                    val (directMethods, o3) = uleb(off); off = o3
                    val (virtualMethods, o4) = uleb(off); off = o4
                    for ((fieldGroup, count) in longArrayOf(staticFields, instanceFields).withIndex()) {
                        var fieldIdx = 0L
                        for (f in 0 until count) {
                            if (f % 256L == 0L && System.currentTimeMillis() >= deadline) return i to true
                            val (diff, n1) = uleb(off); off = n1
                            val (access, n2) = uleb(off); off = n2
                            fieldIdx += diff
                            if (modelClass || notificationCoroutine != null || notificationBuilderClass != null || notificationFlowClass != null) {
                                require(fieldIdx in 0 until fieldIdsSize)
                                readDexEntry(metadata, invalidFields, fieldIdx.toInt()) {
                                    val fieldBase = fieldIdsOff + (fieldIdx * 8).toInt()
                                    require(typeAt(u16(fieldBase).toLong()) == classDesc)
                                    val signature = classDesc + "." + stringAt(u32(fieldBase + 4)) +
                                        ":" + typeAt(u16(fieldBase + 2).toLong())
                                    if (notificationFlowClass != null) {
                                        notificationFlowClass.fields++
                                        notificationFlowClass.rows.add("field", "notif_flow_field $signature access=$access static=${if (fieldGroup == 0) 1 else 0}")
                                    }
                                    if (notificationBuilderClass != null) {
                                        notificationBuilderClass.fields++
                                        notificationBuilderClass.rows.add("field", "notif_builder_field $signature access=$access static=${if (fieldGroup == 0) 1 else 0}")
                                    }
                                    if (modelClass) {
                                        model.fields++
                                        model.metadata.add("field", "notif_model_field $signature access=$access static=${if (fieldGroup == 0) 1 else 0}")
                                    }
                                    if (notificationCoroutine != null) {
                                        notificationCoroutine.fields++
                                        notificationCoroutine.rows.add("field", "notif_caller_field $signature access=$access static=${if (fieldGroup == 0) 1 else 0}")
                                    }
                                }
                            }
                        }
                    }
                    for ((methodGroup, group) in longArrayOf(
                            directMethods, virtualMethods).withIndex()) {
                        var methodIdx = 0L
                        var g = 0L
                        while (g < group) {
                            if (g % 64L == 0L && g > 0 &&
                                System.currentTimeMillis() >= deadline) {
                                truncated = true
                                return i to truncated
                            }
                            val (diff, n1) = uleb(off); off = n1
                            methodIdx += diff
                            val (access, n2) = uleb(off); off = n2
                            val (codeOff, n3) = uleb(off); off = n3
                            g++
                            if (methodIdx !in 0 until methodIdsSize) {
                                metadata.skippedEntries++
                                continue
                            }
                            readDexEntry(metadata, invalidMethods, methodIdx.toInt()) methodEntry@{
                                validateMethod(methodIdx)
                                val staticCaller = classDesc + "." + methodSignature(methodIdx)
                                require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == classDesc)
                                val flowMethodName = methodSignature(methodIdx).substringBefore('(')
                                notificationFlowClass?.method(staticCaller, flowMethodName, access, codeOff != 0L)
                                val flowEmit = notificationFlowClass?.flow == true && flowMethodName == "emit"
                                if (notificationBuilderClass != null) {
                                    notificationBuilderClass.methods++
                                    notificationBuilderClass.rows.add("signature", "notif_builder_signature $staticCaller access=$access code=${if (codeOff != 0L) 1 else 0}")
                                }
                                val fcmBody = if (fcmGuest) callerXrefs.fcmEntry.entry(
                                    classDesc, methodSignature(methodIdx), access, codeOff != 0L, methodGroup == 1) else null
                                val coroutineMethod = notificationCoroutine != null &&
                                    (methodSignature(methodIdx).startsWith("<init>(") || methodSignature(methodIdx).startsWith("invokeSuspend("))
                                if (coroutineMethod) {
                                    require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == classDesc)
                                    notificationCoroutine!!.methods++
                                    val lane = if (methodSignature(methodIdx).startsWith("<init>(")) "constructor" else "suspend"
                                    notificationCoroutine.rows.add(lane, "notif_caller_signature $staticCaller access=$access code=${if (codeOff != 0L) 1 else 0}")
                                }
                                if (modelClass) {
                                    require(typeAt(u16(methodIdsOff + (methodIdx * 8).toInt()).toLong()) == classDesc)
                                    model.methods++
                                    model.metadata.add("signature", "notif_model_signature $staticCaller access=$access code=${if (codeOff != 0L) 1 else 0}",
                                        if (methodSignature(methodIdx).startsWith("<init>(")) 2 else 1)
                                }
                                notificationClass?.method(staticCaller, access.toInt(), codeOff != 0L)
                                val staticGuest = legacyProbes && guestProbeOwner(classDesc)
                                val modelCaller = notificationModelRefs.isNotEmpty() && !classDesc.startsWith("Ltop/niunaijun/")
                                val coroutineCaller = notificationCallerRefs.isNotEmpty() && !classDesc.startsWith("Ltop/niunaijun/")
                                val builderCaller = notificationBuilderRefs.isNotEmpty() && !classDesc.startsWith("Ltop/niunaijun/")
                                val flowCaller = notificationFlowRefs.isNotEmpty() && !classDesc.startsWith("Ltop/niunaijun/")
                                val probeSignature = if (collectProbe) classDesc + "." + methodSignature(methodIdx) else null
                                val probeInvokes = ArrayList<String>()
                                val probeInvokePcs = ArrayList<Int>()
                                var probeDropped = 0
                                val probeFields = ArrayList<ProbeField>()
                                val probeDecisions = ArrayList<String>()
                                var probeEvidenceDropped = 0
                                fun recordProbeMethod() {
                                    if (probeSignature == null) return
                                    if (probeClass.methods.containsKey(probeSignature)) return
                                    val dump = GatewayMethodDump(access.toInt(), probeInvokes.toList(), emptyList(),
                                        probeDropped, probeFields.toList(), probeDecisions.toList(), probeEvidenceDropped, probeInvokePcs.toList())
                                    if (probeSignature.length > 1024) { probeClass.dropped++; return }
                                    if (probeClass.methods.size >= 48) {
                                        val weakest = probeClass.methods.minByOrNull { probeMethodPriority(it.key, it.value) }!!
                                        probeClass.dropped++
                                        if (probeMethodPriority(weakest.key, weakest.value) >= probeMethodPriority(probeSignature, dump)) return
                                        probeClass.methods.remove(weakest.key)
                                    }
                                    probeClass.methods[probeSignature] = dump
                                }
                                if (codeOff == 0L) recordProbeMethod()
                                if (codeOff == 0L) return@methodEntry
                                val dumpSignature = if (dumpClass)
                                    atDexStage(metadata, DexFailureStage.method_table) {
                                        gatewaySignature(methodIdx, access)
                                    } else null
                                if (staticGuest) callerXrefs.notificationPost.codeMethods++
                                if (modelCaller) model.codeMethods++
                                val modelTargets = linkedMapOf<String, Pair<String, Int>>()
                                val modelExtras = ProbeRows(listOf("session", "chat", "target"), 64)
                                val literalRegisters = HashMap<Int, String>()
                                val numberRegisters = HashMap<Int, Int>()
                                val leaseTargets = linkedSetOf<String>()
                                val releaseTargets = linkedSetOf<String>()
                                val code = codeOff.toInt()
                                require(codeOff >= 112L && codeOff % 4L == 0L && codeOff <= b.size.toLong() - 16)
                                val insnsSize = u32(code + 12)
                                var p = code + 16
                                require(insnsSize <= (b.size.toLong() - p) / 2)
                                val end = p + (insnsSize * 2).toInt()
                                val methodInvokes = ArrayList<String>()
                                var methodInvokesDropped = 0
                                // Entry and A05/A06 dumps need every owner, including java/kotlin.
                                val allDumpInvokes = dumpSignature != null &&
                                    (dumpSignature.startsWith(presenceDumpClass + ".") ||
                                        dumpSignature.startsWith(leaseDumpClass + ".A00(") ||
                                        dumpSignature.startsWith(hostDumpClass + ".A05(") ||
                                        dumpSignature.startsWith(engineDumpClass + ".A05(") ||
                                        dumpSignature.startsWith(engineDumpClass + ".A06("))
                                var fieldsRead = 0
                                val methodStrings = LinkedHashSet<String>()
                                val pendingTargets = ArrayList<String>()
                                val pendingConstructors = LinkedHashSet<String>()
                                val callerInvokes = ArrayList<String>()
                                val callerInvokeSeen = HashSet<String>()
                                var callerInvokesDropped = 0
                                var callsEngineA0A = false
                                val engineInvokes = ArrayList<String>()
                                val engineInvokeSeen = HashSet<Long>()
                                var engineInvokesDropped = 0
                                var callsStateConstructor = false
                                val stateInvokes = ArrayList<String>()
                                val stateInvokeSeen = HashSet<Long>()
                                var stateInvokesDropped = 0
                                val presenceCalls = LinkedHashSet<String>()
                                var presenceCallsDropped = 0
                                var callsLeaseA00 = false
                                val leaseStrings = LinkedHashSet<String>()
                                var sessionKey: String? = null
                                var sessionRegister = -1
                                while (p + 2 <= end) {
                                    if ((p - code - 16) % 4096 == 0 &&
                                        System.currentTimeMillis() >= deadline) return i to true
                                    val unit = (b[p].toInt() and 0xff) or
                                        ((b[p + 1].toInt() and 0xff) shl 8)
                                    val op = unit and 0xff
                                    if (op == 0 && unit != 0) {
                                        require(p <= end - 4)
                                        val payloadBytes = when (unit) {
                                            0x0100 -> (u16(p + 2) * 2L + 4) * 2
                                            0x0200 -> (u16(p + 2) * 4L + 2) * 2
                                            0x0300 -> {
                                                require(p <= end - 8)
                                                val width = u16(p + 2)
                                                val size = u32(p + 4)
                                                ((size * width + 1) / 2 + 4) * 2
                                            }
                                            else -> throw IllegalArgumentException()
                                        }
                                        require(payloadBytes <= (end - p).toLong())
                                        sessionKey = null; sessionRegister = -1
                                        literalRegisters.clear(); numberRegisters.clear()
                                        p += payloadBytes.toInt()
                                        continue
                                    }
                                    require(opcodeLen(op) * 2 <= end - p)
                                    if (probeSignature != null && op in 0x52..0x6d) {
                                        val fieldIdx = u16(p + 2)
                                        readDexEntry(metadata, invalidFields, fieldIdx) {
                                            require(fieldIdx.toLong() in 0 until fieldIdsSize)
                                            val fieldBase = fieldIdsOff + fieldIdx * 8
                                            val field = typeAt(u16(fieldBase).toLong()) + "." + stringAt(u32(fieldBase + 4)) +
                                                ":" + typeAt(u16(fieldBase + 2).toLong())
                                            if (modelClass) model.metadata.add("body",
                                                "notif_model_field_access caller=$staticCaller pc=${(p - code - 16) / 2} opcode=$op field=$field")
                                            if (probeFields.size < 24 && field.length <= 512)
                                                probeFields.add(ProbeField(field, op in 0x59..0x5f || op in 0x67..0x6d,
                                                    (p - code - 16) / 2))
                                            else probeEvidenceDropped++
                                        }
                                    }
                                    if (probeSignature != null && (op in 0x32..0x3d || op in 0x2b..0x2c)) {
                                        val pc = (p - code - 16) / 2
                                        val offset = if (op in 0x32..0x3d) u16(p + 2).toShort().toInt() else u32(p + 2).toInt()
                                        if (probeDecisions.size < 12) probeDecisions.add("pc=" + pc + " op=" + op + " target=" + (pc + offset))
                                        else probeEvidenceDropped++
                                    }
                                    if (op == 0x55) { // iget-boolean, format 22c (field@BBBB)
                                        val fieldIdx = u16(p + 2)
                                        if (fieldIdx.toLong() !in 0 until fieldIdsSize) {
                                            metadata.skippedEntries++
                                        } else stateFieldRefs[fieldIdx]?.let { field ->
                                            fieldsRead = fieldsRead or (1 shl field)
                                        }
                                    }
                                    if ((op in 0x6e..0x72 ||
                                            op in 0x74..0x78 ||
                                            op == 0xfa || op == 0xfb) &&
                                        p + 4 <= end) {
                                        val refIdx = ((b[p + 2].toInt()
                                            and 0xff) or
                                            ((b[p + 3].toInt() and 0xff)
                                                shl 8)).toLong()
                                        require(refIdx in 0 until methodIdsSize)
                                        readDexEntry(metadata, invalidMethods, refIdx.toInt()) {
                                            validateMethod(refIdx)
                                            metadata.stage = DexFailureStage.method_table
                                            val rBase = (methodIdsOff +
                                                refIdx * 8).toInt()
                                            val rClass = typeAt(
                                                u16(rBase).toLong())
                                            val rName = stringAt(
                                                u32(rBase + 4))
                                            if (flowEmit || flowCaller) {
                                                val target = rClass + "." + methodSignature(refIdx)
                                                val pc = (p - code - 16) / 2
                                                if (flowEmit) notificationFlowClass!!.call(staticCaller, target, pc, op)
                                                if (flowCaller && refIdx in notificationFlowRefs && op in 0x6e..0x78 &&
                                                    (rName != "<init>" || op == 0x70 || op == 0x76))
                                                    callerXrefs.notificationFlow.entry(NotificationFlowScan.flowOwner)
                                                        .caller(staticCaller, target, access, pc, op)
                                            }
                                            if (fcmGuest || staticGuest || modelCaller || coroutineCaller) {
                                                val target = rClass + "." + methodSignature(refIdx)
                                                val pc = (p - code - 16) / 2
                                                val args = if (op in 0x74..0x78) {
                                                    val count = unit ushr 8
                                                    if (count <= 16) List(count) { u16(p + 4) + it } else emptyList()
                                                } else if (op in 0x6e..0x72) {
                                                    val packed = u16(p + 4)
                                                    val count = unit ushr 12
                                                    if (count <= 5) List(count) { if (it == 4) (unit ushr 8) and 15 else (packed ushr (it * 4)) and 15 } else emptyList()
                                                } else emptyList()
                                                val extraKey = notificationExtraKey(target, args, literalRegisters)
                                                notificationBuilderClass?.call(staticCaller, target, pc, op,
                                                    notificationBuilderKey(target, args, literalRegisters), notificationBuilder(target))
                                                if (builderCaller && op in 0x6e..0x78) {
                                                    notificationBuilderRefs[refIdx]?.let { owner ->
                                                        if (rName != "<init>" || op == 0x70 || op == 0x76)
                                                            callerXrefs.notificationBuilder.entry(owner).caller(staticCaller, target, access, pc, op)
                                                    }
                                                }
                                                if (fcmGuest) {
                                                    callerXrefs.fcmEntry.call(staticCaller, target, pc, op, fcmBody,
                                                        fcmGetter(target), notificationBuilder(target))
                                                    fcmChannelArgument(target)?.let { index ->
                                                        val id = args.getOrNull(index)?.let { literalRegisters[it] }?.takeIf { notificationKey(it) }
                                                        callerXrefs.fcmEntry.channel(staticCaller, target, pc, id)
                                                    }
                                                }
                                                if (coroutineMethod) notificationCoroutine!!.call(staticCaller, target, pc, op, extraKey, notificationBuilder(target))
                                                if (coroutineCaller && (op == 0x70 || op == 0x76)) {
                                                    notificationCallerRefs[refIdx]?.let { owner ->
                                                        val entry = callerXrefs.notificationCaller.entry(owner)
                                                        entry.construct(staticCaller, target, access, pc, op)
                                                    }
                                                }
                                                if (modelClass) model.metadata.add("body",
                                                    "notif_model_invoke caller=$staticCaller pc=$pc opcode=$op target=$target")
                                                if (modelCaller) {
                                                    notificationModelRefs[refIdx]?.let { lane ->
                                                        // A constructor reference qualifies only at invoke-direct[/range].
                                                        if (lane != "construct" || op == 0x70 || op == 0x76) {
                                                            model.callSites++
                                                            if (target !in modelTargets) {
                                                                if (modelTargets.size < 256) modelTargets[target] = lane to pc
                                                                else model.callers.add(lane, "notif_model_caller caller=$staticCaller access=$access pc=$pc target=$target")
                                                            }
                                                        }
                                                    }
                                                    if (extraKey != null) notificationModelKeyLane(extraKey)?.let { lane ->
                                                        modelExtras.add(lane, "notif_model_extra_key caller=$staticCaller target=$target key=$extraKey relation=operand caller_relation=same_method_candidate")
                                                    }
                                                }
                                                if (staticGuest) notificationCall(callerXrefs.notificationPost, staticCaller, target, pc, args, literalRegisters, numberRegisters)
                                                notificationClass?.call(staticCaller, target, pc, op,
                                                    notificationExtraKey(target, args, literalRegisters))
                                                if (staticGuest) leaseEntryCall(callerXrefs.presenceProbe.leaseEntry, staticCaller, target, pc)
                                                if (staticGuest && rClass == "LX/6fe;" && rName in setOf("A00", "A01", "A02") && leaseTargets.size < 12)
                                                    leaseTargets.add(target)
                                                if (staticGuest && probeCallKind(target) == "release" && releaseTargets.size < 12) releaseTargets.add(target)
                                            }
                                            // getStringExtra's key argument must be the immediately preceding
                                            // const-string register. Mere co-occurrence never establishes a route.
                                            val keyRegister = if (op == 0x6e && (unit ushr 12) == 2)
                                                (u16(p + 4) ushr 4) and 15
                                                else if (op == 0x74 && (unit ushr 8) == 2) u16(p + 4) + 1 else -1
                                            if (sessionKey != null && keyRegister == sessionRegister &&
                                                rClass == "Landroid/content/Intent;" &&
                                                methodSignature(refIdx) == "getStringExtra(Ljava/lang/String;)Ljava/lang/String;" &&
                                                (classDesc.startsWith("Lcom/facebook/aura/") || classDesc.startsWith("LX/")) &&
                                                (methodSignature(methodIdx).startsWith("onCreate(") ||
                                                    methodSignature(methodIdx).startsWith("onNewIntent("))) {
                                                callerXrefs.sessionLink.reader(sessionKey!!, classDesc + "." + methodSignature(methodIdx))
                                            }
                                            if (probeSignature != null) {
                                                val invoke = rClass + "." + methodSignature(refIdx)
                                                if (probeInvokes.size < 40 && invoke.length <= 1024) {
                                                    probeInvokes.add(invoke); probeInvokePcs.add((p - code - 16) / 2)
                                                }
                                                else {
                                                    probeDropped++
                                                    if (invoke.length <= 1024 && probeCallKind(invoke) != "call") {
                                                        val replace = probeInvokes.indexOfLast { probeCallKind(it) == "call" }
                                                        if (replace >= 0) {
                                                            probeInvokes[replace] = invoke
                                                            probeInvokePcs[replace] = (p - code - 16) / 2
                                                        }
                                                    }
                                                }
                                            }
                                            // Detect the target even after the invoke-detail caps.
                                            if (refIdx in leaseMethodRefs) callsLeaseA00 = true
                                            if (refIdx in presenceMethodRefs) {
                                                val target = rClass + "." + methodSignature(refIdx)
                                                if (target !in presenceCalls) {
                                                    if (presenceCalls.size < 20) presenceCalls.add(target)
                                                    else presenceCallsDropped++
                                                }
                                            }
                                            if (refIdx in engineA0ARefs) callsEngineA0A = true
                                            if (refIdx in stateConstructorRefs) callsStateConstructor = true
                                            if (refIdx in lifecycleConstructors) {
                                                pendingConstructors.add(rClass.substringAfter('$')
                                                    .removeSuffix(";"))
                                            }
                                            if (!rClass.startsWith(
                                                    "Ljava/") &&
                                                !rClass.startsWith(
                                                    "Lkotlin/")) {
                                                if (engineA0ARefs.isNotEmpty() && refIdx !in engineA0ARefs &&
                                                    engineInvokeSeen.add(refIdx)) {
                                                    if (engineInvokes.size < 20) {
                                                        engineInvokes.add(rClass + "." + methodSignature(refIdx))
                                                    } else engineInvokesDropped++
                                                }
                                                if (stateConstructorRefs.isNotEmpty() && refIdx !in stateConstructorRefs &&
                                                    stateInvokeSeen.add(refIdx)) {
                                                    if (stateInvokes.size < 20) {
                                                        stateInvokes.add(rClass + "." + methodSignature(refIdx))
                                                    } else stateInvokesDropped++
                                                }
                                                val invoke = rClass + "." + rName
                                                if (refIdx !in lifecycleConstructors &&
                                                    callerInvokeSeen.add(invoke)) {
                                                    if (callerInvokes.size < 20) callerInvokes.add(invoke)
                                                    else callerInvokesDropped++
                                                }
                                            }
                                            if (allDumpInvokes || (!rClass.startsWith("Ljava/") &&
                                                    !rClass.startsWith("Lkotlin/"))) {
                                                if (methodInvokes.size < 60) {
                                                    // Full descriptors for targeted dumps; legacy xrefs
                                                    // keep their existing class/name-only detail.
                                                    methodInvokes.add(rClass + "." +
                                                        if (dumpSignature != null) methodSignature(refIdx) else rName)
                                                } else {
                                                    methodInvokesDropped++
                                                    if (!methodInvokes.contains("invoke_truncated"))
                                                        methodInvokes.add("invoke_truncated")
                                                }
                                            }
                                        }
                                    }
                                    metadata.stage = DexFailureStage.class_defs
                                    var sIdx = -1L
                                    if (op == 0x1a && p + 4 <= end) {
                                        sIdx = ((b[p + 2].toInt()
                                            and 0xff) or
                                            ((b[p + 3].toInt() and 0xff)
                                                shl 8)).toLong()
                                    } else if (op == 0x1b && p + 6 <= end) {
                                        sIdx = u32(p + 2)
                                    }
                                    if (dumpSignature != null && sIdx in 0 until stringIdsSize) {
                                        readDexEntry(metadata, invalidStrings, sIdx.toInt()) {
                                            val value = stringAt(sIdx)
                                            if (value.toByteArray(Charsets.UTF_8).size in 3..80 &&
                                                isDiagnosticString(value)) {
                                                if (methodStrings.size < 60) {
                                                    methodStrings.add(value)
                                                } else if (!methodStrings.contains(value)) {
                                                    methodStrings.add("string_truncated")
                                                }
                                            }
                                        }
                                    }
                                    // Conservative straight-line operand tracking. Clear at control flow,
                                    // unknown writes and calls; never infer a key from mere adjacency.
                                    if (fcmGuest || staticGuest || modelCaller || coroutineCaller) {
                                        if (sIdx in 0 until stringIdsSize) {
                                            if (staticGuest) callerXrefs.notificationPost.strings++
                                            val value = stringAt(sIdx)
                                            if (fcmGuest && value.startsWith("hatch_notif"))
                                                callerXrefs.fcmEntry.hatch(staticCaller, (p - code - 16) / 2, value == "hatch_notif")
                                            if (coroutineMethod) {
                                                notificationCoroutine!!.strings++
                                                val category = notificationStringCategory(value)
                                                notificationCoroutine.rows.add("strings",
                                                    "notif_caller_string owner=$classDesc category=$category",
                                                    if (category in setOf("text", "identifier")) 1 else 2)
                                            }
                                            val scheme = Regex("^(hatch|aura)(?:://|$)", RegexOption.IGNORE_CASE).find(value)?.groupValues?.get(1)?.lowercase()
                                            if (staticGuest && scheme != null) callerXrefs.notificationPost.rows.add("deep_link",
                                                "notification_deep_link caller=$staticCaller pc=${(p - code - 16) / 2} scheme=$scheme relation=literal_xref", 3)
                                            val reg = unit ushr 8
                                            numberRegisters.remove(reg)
                                            if (notificationKey(value)) literalRegisters[reg] = value else literalRegisters.remove(reg)
                                        } else if (op in setOf(0x12, 0x13, 0x14)) {
                                            val reg = if (op == 0x12) (unit ushr 8) and 15 else unit ushr 8
                                            val value = when (op) {
                                                0x12 -> (unit.toShort().toInt() shr 12)
                                                0x13 -> u16(p + 2).toShort().toInt()
                                                else -> u32(p + 2).toInt()
                                            }
                                            literalRegisters.remove(reg); numberRegisters[reg] = value
                                        } else if (op in setOf(0x01, 0x07, 0x02, 0x08, 0x03, 0x09)) {
                                            val dest = if (op in setOf(0x01, 0x07)) (unit ushr 8) and 15 else if (op in setOf(0x02, 0x08)) unit ushr 8 else u16(p + 2)
                                            val from = if (op in setOf(0x01, 0x07)) unit ushr 12 else if (op in setOf(0x02, 0x08)) u16(p + 2) else u16(p + 4)
                                            val text = literalRegisters[from]; val number = numberRegisters[from]
                                            literalRegisters.remove(dest); numberRegisters.remove(dest)
                                            if (text != null) literalRegisters[dest] = text
                                            if (number != null) numberRegisters[dest] = number
                                        } else {
                                            // new-instance writes one destination but preserves other constants.
                                            if (op == 0x22) { literalRegisters.remove(unit ushr 8); numberRegisters.remove(unit ushr 8) }
                                            else { literalRegisters.clear(); numberRegisters.clear() }
                                        }
                                    }
                                    sessionKey = sessionTargetIdx[sIdx]
                                    sessionRegister = if (sessionKey != null) unit ushr 8 else -1
                                    val target = targetIdx[sIdx]
                                    leaseTargetIdx[sIdx]?.let { leaseStrings.add(it) }
                                    if (target != null &&
                                        !pendingTargets.contains(target)) {
                                        pendingTargets.add(target)
                                    }
                                    p += opcodeLen(op) * 2
                                }
                                recordProbeMethod()
                                if (modelTargets.isNotEmpty()) {
                                    model.callerMethods++
                                    for ((target, site) in modelTargets) model.callers.add(site.first,
                                        "notif_model_caller caller=$staticCaller access=$access pc=${site.second} target=$target")
                                    modelExtras.copyInto(model.extras)
                                }
                                if (leaseTargets.isNotEmpty()) {
                                    for (entry in leaseTargets) for (release in releaseTargets)
                                        callerXrefs.presenceProbe.leaseEntry.rows.add("release",
                                            "lease_pair caller=$staticCaller entry=$entry release=$release relation=same_method_candidate", 3)
                                }
                                if (legacyProbes && leaseStrings.any { it == "host_lease" || it == "operation_lease" })
                                    recordPresenceProbe(callerXrefs.presenceProbe, classDesc, probeClass)
                                if (dumpSignature != null && !methodDumps.containsKey(dumpSignature)) {
                                    methodDumps[dumpSignature] = GatewayMethodDump(
                                        access.toInt(), methodInvokes.toList(), methodStrings.toList(),
                                        methodInvokesDropped)
                                }
                                if ((callsLeaseA00 || leaseStrings.isNotEmpty()) &&
                                    !classDesc.startsWith("Ltop/niunaijun/")) {
                                    val key = classDesc + "." + methodSignature(methodIdx)
                                    if (callsLeaseA00) callerXrefs.leaseCallers.record(key, access.toInt())
                                    for (target in leaseStrings)
                                        callerXrefs.leaseStrings.getValue(target).record(key, access.toInt())
                                }
                                if (presenceCalls.isNotEmpty() && !classDesc.startsWith("Ltop/niunaijun/")) {
                                    val key = classDesc + "." + methodSignature(methodIdx)
                                    if (!callerXrefs.presenceCallers.containsKey(key)) {
                                        if (callerXrefs.presenceCallers.size < 60) {
                                            callerXrefs.presenceCallers[key] = PresenceEntryCaller(
                                                access.toInt(), presenceCalls.toList(), presenceCallsDropped)
                                        } else callerXrefs.presenceDropped++
                                    }
                                }
                                if (fieldsRead != 0 && !classDesc.startsWith("Ltop/niunaijun/")) {
                                    val method = methodSignature(methodIdx)
                                    if (!isBoilerplateFieldReader(classDesc, method.substringBefore('('))) {
                                        val signature = classDesc + "." + method
                                        val priority = when {
                                            classDesc.startsWith("Lcom/facebook/aura/gateway/connection/") -> 2
                                            classDesc.startsWith("Lcom/facebook/aura/gateway/") -> 1
                                            else -> 0
                                        }
                                        for (field in 0..7) if (fieldsRead and (1 shl field) != 0) {
                                            callerXrefs.fieldReads.record(field, signature, priority)
                                        }
                                    }
                                }
                                if (callsStateConstructor) {
                                    val classDesc = typeAt(classIdx)
                                    if (!classDesc.startsWith("Ltop/niunaijun/")) {
                                        val key = classDesc + "." + methodSignature(methodIdx)
                                        if (callerXrefs.stateSeen.add(key)) {
                                            if (callerXrefs.stateCallers.size < 60) {
                                                callerXrefs.stateCallers[key] = CallerXref(access.toInt(),
                                                    pendingConstructors.toList(), stateInvokes.toList(),
                                                    stateInvokesDropped, engineA0A = callsEngineA0A,
                                                    stateConstructor = true)
                                            } else callerXrefs.stateDropped++
                                        }
                                    }
                                }
                                if (pendingConstructors.isNotEmpty()) {
                                    val classDesc = typeAt(classIdx)
                                    if (!classDesc.startsWith("Ltop/niunaijun/")) {
                                        val key = classDesc + "." + methodSignature(methodIdx)
                                        if (callerXrefs.seen.add(key)) {
                                            if (callerXrefs.callers.size < 60) {
                                                callerXrefs.callers[key] = CallerXref(access.toInt(),
                                                    pendingConstructors.toList(), callerInvokes.toList(),
                                                    callerInvokesDropped)
                                            } else callerXrefs.dropped++
                                        }
                                    }
                                }
                                if (callsEngineA0A) {
                                    val classDesc = typeAt(classIdx)
                                    if (!classDesc.startsWith("Ltop/niunaijun/")) {
                                        val key = classDesc + "." + methodSignature(methodIdx)
                                        if (callerXrefs.engineSeen.add(key)) {
                                            if (callerXrefs.engineCallers.size < 60) {
                                                callerXrefs.engineCallers[key] = CallerXref(access.toInt(),
                                                    pendingConstructors.toList(), engineInvokes.toList(),
                                                    engineInvokesDropped, engineA0A = true,
                                                    stateConstructor = callsStateConstructor)
                                            } else callerXrefs.engineDropped++
                                        }
                                    }
                                }
                                for (target in pendingTargets) {
                                    metadata.stage = DexFailureStage.method_table
                                    val mBase = (methodIdsOff +
                                        methodIdx * 8).toInt()
                                    require(mBase + 8 <= b.size)
                                    val nameIdx = u32(mBase + 4)
                                    val (params, returnDesc) = protoAt(u16(mBase + 2).toLong())
                                    val classDesc = typeAt(classIdx)
                                    if (!classDesc.startsWith(
                                            "Ltop/niunaijun/")) {
                                        val cand = XrefCandidate(
                                            classDesc.removePrefix("L")
                                                .removeSuffix(";")
                                                .replace('/', '.'),
                                            stringAt(nameIdx),
                                            params, returnDesc,
                                            access.toInt(), target,
                                            methodInvokes.toList())
                                        if (xrefCandidates.contains(cand)) {
                                            // duplicate reference
                                        } else if (xrefCandidates.size
                                                < 100) {
                                            xrefCandidates.add(cand)
                                        } else {
                                            xrefDropped[0]++
                                        }
                                    }
                                }
                                metadata.stage = DexFailureStage.class_defs
                            }
                        }
                    }
                }
            }
        }
        return i to truncated
    }

    private fun describePresenceCandidate(clazz: Class<*>): Pair<String, Int> {
        val sb = StringBuilder()
        val mods = clazz.modifiers
        val lowName = clazz.name.lowercase()
        var score = when {
            lowName.contains("presence") -> 40
            lowName.contains("lifecycle") -> 10
            else -> 0
        }
        sb.append(clazz.name)
        if (java.lang.reflect.Modifier.isInterface(mods)) sb.append(" interface")
        if (java.lang.reflect.Modifier.isAbstract(mods)) sb.append(" abstract")
        clazz.superclass?.let { sb.append(" extends ").append(it.name) }
        val ifaces = try { clazz.interfaces } catch (t: Throwable) { emptyArray() }
        if (ifaces.isNotEmpty()) {
            sb.append(" implements ")
                .append(ifaces.joinToString(",") { it.name })
        }
        sb.append('\n')
        // Singleton-ish static fields: name/type only,
        // values never read here.
        var c: Class<*>? = clazz
        while (c != null && c != Any::class.java) {
            val fields = try { c.declaredFields } catch (t: Throwable) {
                sb.append("  fields_unreadable\n"); emptyArray()
            }
            for (f in fields) {
                if (!java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                val fname = f.name
                if (fname != "INSTANCE" &&
                    !fname.lowercase().contains("instance") &&
                    f.type != clazz) continue
                score += 20
                sb.append("  field static ").append(fname)
                    .append(":").append(typeName(f.type))
                if (c != clazz) sb.append(" @").append(c.name)
                sb.append('\n')
            }
            c = c.superclass
        }
        val ctors = try { clazz.declaredConstructors } catch (t: Throwable) {
            sb.append("  ctors_unreadable\n"); emptyArray()
        }
        for (ctor in ctors.sortedBy { it.parameterTypes.size }.take(2)) {
            sb.append("  ctor (")
                .append(ctor.parameterTypes.joinToString(",") { typeName(it) })
                .append(")")
            if (java.lang.reflect.Modifier.isPublic(ctor.modifiers)) sb.append(" public")
            sb.append('\n')
        }
        // Related methods, own class first then parents.
        data class M(val depth: Int, val prio: Int, val sig: String)
        val seen = HashSet<String>()
        val methods = ArrayList<M>()
        var depth = 0
        c = clazz
        while (c != null && c != Any::class.java && depth < 6) {
            val declared = try { c.declaredMethods } catch (t: Throwable) {
                sb.append("  methods_unreadable @").append(c.name).append('\n')
                emptyArray()
            }
            for (m in declared) {
                if (m.isSynthetic || m.isBridge) continue
                val low = m.name.lowercase()
                val prio = when {
                    low.contains("presence") || low.contains("surface") ||
                        low.contains("visibility") -> 0
                    low.contains("foreground") || low.contains("background") ||
                        low.contains("visible") -> 1
                    low.contains("lifecycle") || low.contains("active") ||
                        low.contains("resume") || low.contains("pause") ||
                        low.contains("state") -> 2
                    else -> continue
                }
                val params = m.parameterTypes.joinToString(",") { typeName(it) }
                val key = m.name + "(" + params + ")"
                if (!seen.add(key)) continue
                val sig = (if (java.lang.reflect.Modifier.isStatic(m.modifiers))
                    "static " else "") +
                    (if (java.lang.reflect.Modifier.isPublic(m.modifiers))
                        "public " else "") +
                    m.name + "(" + params + "):" + typeName(m.returnType) +
                    (if (c != clazz) " @" + c.name else "")
                methods.add(M(depth, prio, sig))
            }
            c = c.superclass
            depth++
        }
        methods.sortWith(compareBy({ it.depth }, { it.prio }, { it.sig }))
        var methodScore = 0
        for (m in methods) {
            methodScore += when (m.prio) { 0 -> 30; 1 -> 10; else -> 2 }
        }
        score += minOf(methodScore, 120)
        for (m in methods.take(12)) {
            sb.append("  method ").append(m.sig).append('\n')
        }
        if (methods.size > 12) {
            sb.append("  methods matched=").append(methods.size)
                .append(" omitted=").append(methods.size - 12).append('\n')
        }
        return sb.toString() to score
    }

    private fun typeName(t: Class<*>): String =
        t.name.removePrefix("java.lang.")

    private fun findField(
        clazz: Class<*>,
        name: String
    ): java.lang.reflect.Field? {
        var c: Class<*>? = clazz
        while (c != null && c != Any::class.java) {
            try {
                return c.getDeclaredField(name)
            } catch (e: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return null
    }

    fun attachBaseContext(context: Context) {
        try {
            BlackBoxCore.get().doAttachBaseContext(
                context,
                object : ClientConfiguration() {
                    override fun getHostPackageName(): String = context.packageName
                    override fun isHideRoot(): Boolean = mHideRoot
                    override fun isEnableDaemonService(): Boolean = mDaemonEnable
                    override fun isEnableLauncherActivity(): Boolean = false
                    override fun isUseVpnNetwork(): Boolean = false
                    override fun isDisableFlagSecure(): Boolean = mDisableFlagSecure
                    override fun requestInstallPackage(file: File?, userId: Int): Boolean = false
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error in attachBaseContext: ${e.message}")
        }
    }

    fun doOnCreate(context: Context) {
        try {
            BlackBoxCore.get().doCreate()
            // 1.3.91 one-time guest GMS/GSF identity reset.
            if (BlackBoxCore.get().isMainProcess) {
                top.niunaijun.blackbox.core.system.notification.GmsIdentityReset.runOnceAsync()
                // 1.3.96 active guest GMS checkin trigger
                // (guest GMS never schedules checkin itself).
                top.niunaijun.blackbox.core.system.notification.GmsCheckinTrigger.runOnceAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in doOnCreate: ${e.message}")
        }
    }

    companion object {
        private val pushOriginProbeStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        private const val PUSH_ORIGIN_SCAN_MODE =
            "push_origin_scan_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0\n"
        private val lifecycleProbeStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        private const val TAG = "BlackBoxLoader"
        private const val MUSE_PKG = "com.facebook.aura"
        private const val MUSE_PRESENCE_OWNER = "musespace_presence"
        private const val PRESENCE_CLASS =
            "com.facebook.aura.lifecycle.AuraAppLifecycleManager"
    }
}
