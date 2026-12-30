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
                    enableMuseBackgroundPresence(packageName, processName, application, userId, false)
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
                    enableMuseBackgroundPresence(packageName, processName, application, userId, true)
                }

                override fun onStoragePermissionNeeded(packageName: String?, userId: Int): Boolean = false
            })
        } catch (e: Exception) {
            Log.e(TAG, "Error adding lifecycle callback: ${e.message}")
        }
    }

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
            if (!allowScan || presenceScanDone) {
                NotificationChecks.probePresence(1)
                NotificationChecks.probePresenceFail(reason)
                return
            }
            presenceScanDone = true
            val candidates = scanPresenceCandidates(loader)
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
            NotificationChecks.recordPresenceCandidates(
                presenceCandidateReport(
                    if (clazz == null) "cnf" else "loaded",
                    loaded, loadFail, candidates.size >= 40))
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

    // Bounded dex scan: class names containing "aura"
    // and ("lifecycle" or "presence"), capped. Names
    // stay in-process; only the count is probed.
    private fun scanPresenceCandidates(loader: ClassLoader): List<String> {
        val out = ArrayList<String>()
        var budget = 200000
        val deadline = System.currentTimeMillis() + 3000
        try {
            var cl: ClassLoader? = loader
            while (cl != null && out.size < 40) {
                val pathListField = findField(cl.javaClass, "pathList")
                val pathList = pathListField?.let {
                    it.isAccessible = true
                    it.get(cl)
                }
                if (pathList != null) {
                    val elementsField = findField(pathList.javaClass, "dexElements")
                    val elements = elementsField?.let {
                        it.isAccessible = true
                        it.get(pathList) as? Array<*>
                    }
                    if (elements != null) {
                        for (el in elements) {
                            if (el == null || out.size >= 40) continue
                            val dexField = findField(el.javaClass, "dexFile")
                            val dex = dexField?.let {
                                it.isAccessible = true
                                it.get(el) as? dalvik.system.DexFile
                            } ?: continue
                            val entries = dex.entries()
                            while (entries.hasMoreElements() &&
                                out.size < 40 && budget > 0 &&
                                System.currentTimeMillis() < deadline) {
                                budget--
                                val name = entries.nextElement()
                                val low = name.lowercase()
                                if (low.contains("aura") &&
                                    (low.contains("lifecycle") ||
                                        low.contains("presence")) &&
                                    !name.contains("$")) {
                                    out.add(name)
                                }
                            }
                        }
                    }
                }
                cl = cl.parent
            }
        } catch (t: Throwable) {
            // scan is best-effort; count probe still fires
        }
        return out
    }

    // 1.4.9: candidate report for diagnostics. Stable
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
        scanCapped: Boolean
    ): String {
        val deadline = System.currentTimeMillis() + 2000
        val body = StringBuilder()
        // complete=1 only when the scan hit no cap and
        // every candidate was described in time.
        var complete = if (scanCapped) 0 else 1
        for ((name, c) in loaded.sortedBy { it.first }) {
            if (System.currentTimeMillis() > deadline) {
                complete = 0
                body.append("... report deadline, remaining classes omitted\n")
                break
            }
            if (c == null) {
                body.append(name).append(" load_fail=")
                    .append(loadFail[name] ?: "other").append('\n')
                continue
            }
            try {
                body.append(describePresenceCandidate(c))
            } catch (t: Throwable) {
                body.append(name).append(" describe_fail=")
                    .append(if (t is LinkageError) "linkage" else "other")
                    .append('\n')
            }
        }
        return "scan filter: class name contains aura + " +
            "(lifecycle|presence), inner classes excluded; " +
            "candidates=" + loaded.size +
            " complete=" + complete +
            " original=" + PRESENCE_CLASS + ":" + originalState +
            "\n" + body.toString()
    }

    private fun describePresenceCandidate(clazz: Class<*>): String {
        val sb = StringBuilder()
        val mods = clazz.modifiers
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
        for (ctor in ctors.sortedBy { it.parameterTypes.size }.take(3)) {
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
        for (m in methods.take(20)) {
            sb.append("  method ").append(m.sig).append('\n')
        }
        if (methods.size > 20) {
            sb.append("  methods matched=").append(methods.size)
                .append(" omitted=").append(methods.size - 20).append('\n')
        }
        return sb.toString()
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
        private const val TAG = "BlackBoxLoader"
        private const val MUSE_PKG = "com.facebook.aura"
        private const val MUSE_PRESENCE_OWNER = "musespace_presence"
        private const val PRESENCE_CLASS =
            "com.facebook.aura.lifecycle.AuraAppLifecycleManager"
    }
}
