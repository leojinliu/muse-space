package top.niunaijun.blackboxa.view.main

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.*
import android.widget.Toast
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import top.niunaijun.blackbox.DualWatch
import top.niunaijun.blackbox.GuestWatch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.DualRelay
import top.niunaijun.blackbox.DualLife
import top.niunaijun.blackboxa.view.main.DualState.Phase

/**
 * Extra Muse documents have their own namespace and no retained-card flag.
 * A launcher digest alone never authorizes navigation.
 * Only live, stopped, verified root Activities can move to the foreground.
 */
@RequiresApi(29)
internal object SpaceSessions {
    private const val CHANNEL = 2
    private val sessions = mutableMapOf<String, Session>()

    // Main thread, transient, per profile. A dead guest never grants a relaunch.
    // A second death on another icon counts, a duplicate callback does not.
    internal class SelectionFailures {
        private val last = mutableMapOf<Int, Long>()
        private val paused = mutableMapOf<Int, Long>()
        fun cautious(user: Int, now: Long) = last[user]?.let { now-it in 0L..300000L } == true
        fun blocked(user: Int, now: Long) = paused[user]?.let { now-it in 0L until 60000L } == true
        fun died(user: Int, now: Long) {
            if (cautious(user,now)) paused[user] = now
            last[user] = now
        }
        fun clear(user: Int) { last.remove(user); paused.remove(user) }
    }
    private val failures = SelectionFailures()
    // At most one confirmed departure per shortcut. A normal loss, a dead
    // Binder or an empty recent-tasks list by itself is never a departure.
    private val exits = mutableMapOf<String, SessionRecovery.InProcess>()
    private val main = Handler(Looper.getMainLooper())
    private val document = Regex("ms-space-[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")

    private var recent: Session? = null
    private var pending: Session? = null
    fun idle() = pending == null

    // Main looper only; unknown/untracked or dead guests do not suppress host alerts.
    fun isProfileForeground(user: Int): Boolean? {
        val tracked = sessions.values.filter { it.user == user }
        if (tracked.isEmpty()) return null
        return tracked.any {
            it.user == user && it.state.phase == Phase.VISIBLE && it.live() &&
                it.task(BlackBoxCore.getContext(), true) != null
        }
    }

    // Main looper only. A fixed vocabulary, with no titles, URIs, IDs,
    // account details or wall-clock timestamps. Help has a separate bounded history.
    private val events = java.util.ArrayDeque<String>()
    private fun note(code: String) = note(code,null,-1)
    private fun note(code: String, source: String?, user: Int) = note(code,source,user,null)
    private fun note(code: String, source: String?, user: Int, trace: ShortcutTrace?) =
        note(code,source,user,trace,null)
    private fun note(code: String, source: String?, user: Int, trace: ShortcutTrace?, link: String?) {
        if (!ShortcutHistory.accepts(code)) return
        if (events.size == 12) events.removeFirst()
        events.addLast(code)
        runCatching { ShortcutHistory.record(code,source,user,trace,link) }
        android.util.Log.i("MuseDual","event=space_" + code)
    }
    fun recentChecks(): String = events.joinToString("\n").ifEmpty { "No checks in this process." }

    fun checksForHelp(): String = runCatching {
        val past = ShortcutHistory.earlier()
        if (past.isEmpty()) recentChecks()
        else "Earlier process\n$past\n\nCurrent process\n" + recentChecks()
    }.getOrElse { recentChecks() }

    fun reportForHelp(): String = ShortcutHistory.report()

    // Record entry before the task lookup, even if validation returns early.
    fun desktopEntry() { runCatching { ShortcutHistory.record("desktop_entry",null,-1,null) } }

    fun pinLookup(source: String, user: Int, legacy: Boolean) {
        runCatching {
            ShortcutHistory.record(if (legacy) "legacy_route" else "space_lookup",source,user,null)
        }
    }

    private var previousHint: Toast? = null
    fun dismissHint() {
        previousHint?.cancel()
        previousHint = null
    }

    fun takeOver(source: String, user: Int): Boolean {
        val old = pending ?: return true
        if (old.retireDeadLaunch()) return idle()
        // Repeated taps while this exact document is still launching
        // cannot safely create a second instance or reset its deadline.
        if (old.source == source && old.user == user && old.state.pending() &&
                old.state.instance is IBinder && !(old.state.instance as IBinder).isBinderAlive) {
            old.guestDeath()
            old.discard()
            return idle()
        }
        if (old.source == source && old.user == user && old.state.pending()) {
            note("already_opening",source,user)
            return false
        }
        note("superseded",old.source,old.user)
        old.finish(false)
        return idle()
    }

    fun recent(source: String) = recent?.source == source

    @RequiresApi(34)
    fun reset(host: Context, user: Int, source: String) {
        check(idle())
        exits.remove(source)
        SessionRecovery.reset(host,user,source)
        sessions[source]?.apply {
            setupResume = null; userTookOver = false; retry = null; failedFirst = false; predecessor = null
            bound = false
            remember()
        }
        // Keep the live page so the next visit can enroll it again.
    }

    // Only detach a failed first attempt. The old task is left intact.
    // The next launcher tap goes through the complete normal validation path.
    @RequiresApi(34)
    fun retryFirst(host: Context, user: Int, source: String, proof: FirstPage): Boolean {
        val s = sessions[source] ?: return false
        if (!s.failedFirst) return false
        check(idle() && s.user == user && s.state.phase == Phase.BACKGROUND &&
            s.task(host) != null && proof.user == user && proof.source == source && proof.valid(host))
        check(DualRelay.publish(CHANNEL,user,source,null))
        if (recent === s) recent = null
        s.stopWatching()
        sessions.remove(source)
        return true
    }

    private class Session(val source: String, val user: Int) {
        var trace: ShortcutTrace? = null
        private var link: String? = null
        private var ambiguousLink = false
        private fun note(code: String) = SpaceSessions.note(code,source,user,trace,link)
        fun detail(code: String) { runCatching { ShortcutHistory.record(code,source,user,trace,link) } }

        // Called only after DualState accepted both Binder identities.
        private fun observeLink(event: String, message: Message) {
            if (ambiguousLink || event !in listOf("created","resumed","restored","stopped")) return
            val next = message.data.getString("exitLink") ?: return
            if (!ShortcutHistory.validLink(next) || (link != null && link != next)) {
                ambiguousLink = true
                link = null
                detail("exit_link_conflict")
            } else link = next
        }

        // Death of one process may invalidate several documents. Snapshot the
        // phase of each one before discard. Never promote a parked sibling.
        private fun exitContext() {
            runCatching {
                val phase = state.phase
                detail(when (phase) {
                    Phase.VISIBLE -> "death_visible"
                    Phase.BACKGROUND -> "death_background"
                    Phase.RESTORING -> "death_restoring"
                    Phase.CREATED_ONCE, Phase.OPENING -> "death_loading"
                    else -> "death_unknown"
                })
                if (phase == Phase.BACKGROUND || phase == Phase.INVALID || Build.VERSION.SDK_INT < 34) return
                val at = SystemClock.elapsedRealtime()
                val original = trace
                val originalLink = link
                main.postDelayed({
                    if (sessions[source] == null && SystemClock.elapsedRealtime()-at in 0L..1500L) {
                        runCatching { ShortcutHistory.homeHint { result ->
                            if (sessions[source] == null && SystemClock.elapsedRealtime()-at in 0L..2500L)
                                runCatching { ShortcutHistory.record(
                                    if (result == "home_visible_hint") "death_home_hint" else "death_destination_unknown",
                                    source,user,original,originalLink) }
                        } }
                    }
                },350L)
            }
        }
        var predecessor: SessionRecovery.InProcess? = null
        var failedFirst = false
        // A missing record must not turn a previously bound live session
        // into an open-only task. Only reset may opt this session out.
        var bound = false
        // Suppresses only a redundant setup prompt for the exact live page.
        // This is not an enrollment, a target grant or a navigation permission.
        var userTookOver = false
        var retry: PageGrant? = null
        var ticket: IBinder? = null
        var grant: PageGrant? = null
        var setupResume: IBinder? = null
        private var setupGeneration = 0L
        var runner: ColdDirect.Run? = null
        var interrupted = false
        private var observing = false
        private var attempt = 0L

        private var death: GuestWatch? = null
        private var launchLife: IBinder? = null
        private var launchWatch: GuestWatch? = null

        // Before CREATED there is no root endpoint. Watch the exact process
        // returned with this document, even if another icon takes over.
        fun watchLaunch(token: IBinder?): Boolean {
            if (token == null) return true // Unknown lifetime: keep the normal deadline.
            launchLife = token
            launchWatch = GuestWatch.start(token, { main.postDelayed(it,0L) }) {
                if (launchLife === token) retireDeadLaunch()
            }
            return !retireDeadLaunch() && sessions[source] === this
        }

        // Also checked on a tap that races a queued death callback. Cancellation
        // does not grant access or remove the persisted Space binding.
        fun retireDeadLaunch(): Boolean {
            val token = launchLife ?: return false
            if (sessions[source] !== this || state.phase != Phase.OPENING || token.isBinderAlive) return false
            exitContext()
            note("launch_process_died")
            discard()
            return true
        }

        private fun stopLaunchWatch() {
            launchLife = null
            launchWatch?.close()
            launchWatch = null
        }

        // An input event ends page verification, not ownership of the root.
        // Keep the recipient while the document is cached, including while parked.
        fun watchRoot() {
            if (death != null || sessions[source] !== this) return
            val endpoint = state.instance as? IBinder ?: return
            val process = state.process as? IBinder ?: return
            stopLaunchWatch()
            death = GuestWatch.start(endpoint, { main.postDelayed(it,0L) }) {
                if (sessions[source] === this && state.instance === endpoint &&
                        state.process === process && !endpoint.isBinderAlive) {
                    if (pending === this) guestDeath() else {
                        exitContext()
                        detail("root_binder_died")
                    }
                    // No launch from a death callback. The next explicit tap
                    // still needs a valid owner, lifetime, document and grant.
                    discard()
                }
            }
        }

        fun stopWatching() {
            stopLaunchWatch()
            death?.close()
            death = null
        }

        fun guestDeath() {
            exitContext()
            note("guest_died")
            val run = runner ?: return
            if (run.selectedAt < 0 || run.outcome != "selection_returned") return
            val now = SystemClock.elapsedRealtime()
            detail(when (run.postCheck) {
                12 -> "post_query"
                13 -> "post_walk"
                14 -> "post_sample"
                15 -> "post_returned"
                else -> "post_waiting"
            })
            detail(when (now-run.selectedAt) {
                in 0L..99L -> "selection_lt100"
                in 100L..499L -> "selection_lt500"
                in 500L..1799L -> "selection_lt1800"
                else -> "selection_later"
            })
            failures.died(user,now)
        }

        fun waitForProof(ms: Long) {
            check(pending == null)
            pending = this
            val current = ++attempt
            watchRoot()
            note(if (ticket != null) "resume" else if (grant != null) "launch" else "remember")
            main.postDelayed({
                if (pending === this && current == attempt) {
                    note("wait_expired")
                    finish(false)
                }
            },ms)
        }

        fun finish(success: Boolean) {
            if (pending !== this) return
            val first = grant is FirstPage
            if (grant != null) {
                userTookOver = !success && runner?.seenBeforeInput == true
            }
            if (first) failedFirst = !success && !userTookOver
            // Early input never authorizes learning the visible page. Keep
            // the prior proof for a new explicit tap, including after Back.
            retry = if (success) null else (runner?.observedRetry ?: grant)
            ticket = null
            pending = null
            val prior = runner
            runner = null
            prior?.close()
            if (prior?.rowRestarted == true) detail("resume_row_stable")
            if (prior?.seenBeforeInput == true) detail("target_seen_before_input")
            if (success) {
                if (prior != null) failures.clear(user)
                note("verified")
            }
            else if (prior != null) note(prior.outcome)
            grant = null
            observing = false
        }

        // An offer is not a grant. Only this visible document can complete it.
        // A new lifecycle report, a reset or a competing launch retires the offer.
        @RequiresApi(34)
        private fun offerSetup(resume: IBinder?) {
            if (resume == null || pending != null || retry != null || interrupted ||
                userTookOver || failedFirst || grant != null || state.phase != Phase.VISIBLE) return
            val app = BlackBoxCore.getContext()
            if (!SessionRecovery.undecided(app,user,source)) return
            val binding = DualBinding.forObservation(CHANNEL,state,key,proxy,null,null)
            val current = attempt
            val generation = ++setupGeneration
            setupResume = resume
            fun live() = generation == setupGeneration && setupResume === resume && sessions[source] === this && current == attempt &&
                state.phase == Phase.VISIBLE && pending == null && retry == null && !interrupted &&
                binding.confirms(state.task,user,state.process,state.instance) && task(app,true) != null
            detail("pin_setup")
            SessionRecovery.offer(app,source,binding,observer.binder,resume,::live) { ok ->
                if (setupResume === resume) {
                    setupResume = null
                    if (ok) bound = true
                    note(if (ok) "verified" else "observe_failed")
                    hint(app,if (ok) "已绑定当前 Space" else "未能确认，请切到目标 Space 后再点绑定")
                    if (!ok) main.postDelayed({
                        if (sessions[source] === this && setupResume == null && generation == setupGeneration && current == attempt &&
                            state.phase == Phase.VISIBLE) runCatching { offerSetup(resume) }
                    },350)
                }
            }
        }

        @RequiresApi(34)
        fun observe(resume: IBinder?) {
            if (observing || resume == null || (ticket != null && ticket !== resume)) return finish(false)
            observing = true
            detail("observe_begin")
            val app = BlackBoxCore.getContext()
            val b = DualBinding.forObservation(CHANNEL,state,key,proxy,null,null)
            val current = attempt
            fun live() = pending === this && current == attempt && observing && sessions[source] === this &&
                b.confirms(state.task,user,state.process,state.instance) && state.phase == Phase.VISIBLE &&
                runCatching { task(app,true) != null && SessionRecovery.safe(app,user,source) }.getOrDefault(false)
            if (!live()) {
                note("task_unverified")
                return finish(false)
            }
            val prior = requireNotNull(grant)
            // Index 0 is the target. Index 1 is the peer or single-Space proof. No slot is read or assigned.
            val run = ColdDirect.Run(ColdDirect(prior),0,null,ColdDirect.Timeline())
            run.cautious = failures.cautious(user,SystemClock.elapsedRealtime())
            if (run.cautious) detail("selection_settle")
            runner = run
            detail("page_check")
            run.begin(app,b,observer.binder,resume,null,::live,{ end ->
                main.postDelayed({ if (runner === run) {
                    note("reply_timeout")
                    finish(false)
                } },
                    maxOf(0L,end-SystemClock.elapsedRealtime()))
            }) { next,_ ->
                if (runner === run) finish(runCatching {
                    check(next != null && live() && prior.valid(app))
                    SessionRecovery.save(app,source,b,next,prior.ids)
                    bound = true
                }.isSuccess)
            }
        }

        @RequiresApi(34)
        fun recordExit(m: Message) {
            if (m.what != top.niunaijun.blackbox.DualWatch.LOST || m.arg1 != state.task ||
                m.arg2 != user || m.data.getString("endedKey") != key || !live() ||
                m.data.getBinder("process") !== state.process || m.data.getBinder("instance") !== state.instance) return
            val app = BlackBoxCore.getContext()
            val saved = SessionRecovery.load(app,user,source) ?: return
            val carry = (retry as? SessionRecovery.ObservedRetry)?.takeIf {
                it.owns(saved,state.process,state.instance,state.task,key) && it.valid(app)
            }
            if (m.data.getString("endedLife") != (carry?.guestLife ?: saved.life)) return
            // If Back interrupted the final checks, the signed record still
            // names the predecessor. Carry only that same verified target.
            if (carry == null && !saved.identifies(state.task,key,proxy)) {
                val old = predecessor ?: return
                if (!old.ended || old.process !== state.process || !old.valid(app)) return
            }
            // Keep a contact, never a transferable authorization. Only the
            // exact signed predecessor can answer a fresh exit challenge.
            retainEndpoint = carry != null || saved.identifies(state.task,key,proxy)
            note("root_ended")
            exits[source] = SessionRecovery.InProcess(saved,state.process as IBinder,
                state.instance as IBinder,state.task,key,true,carry)
        }

        // A destination hint is never a lifecycle event or proof of navigation.
        private var lastBack = -1L
        private var screenEpoch = 0L
        private fun observeBack(m: Message) {
            if (state.phase != Phase.VISIBLE || m.arg1 != state.task || m.arg2 != user ||
                state.process == null || state.instance == null ||
                m.data.getBinder("process") !== state.process ||
                m.data.getBinder("instance") !== state.instance) return
            val code = m.data.getString("spaceEvent") ?: return
            if (!ShortcutHistory.guestEvent(code)) return
            detail(code)
            if (code in listOf("back_parked","back_changed","back_refused","back_yield_direction",
                    "back_edge_kept")) lastBack = SystemClock.elapsedRealtime()
        }

        private fun observeScreen(event: String) {
            val generation = ++screenEpoch
            val back = lastBack
            lastBack = -1L
            when (event) {
                "created" -> detail("activity_created")
                "resumed" -> detail("activity_resumed")
                "restored" -> detail("activity_restored")
                "lost" -> detail("activity_lost")
                "stopped" -> {
                    detail("activity_stopped")
                    if (back < 0L || SystemClock.elapsedRealtime()-back !in 0L..2500L ||
                        Build.VERSION.SDK_INT < 34) return
                    val attempt = trace
                    ShortcutHistory.homeHint { code ->
                        if (generation == screenEpoch && sessions[source] === this &&
                            trace === attempt && state.phase == Phase.BACKGROUND) detail(code)
                    }
                }
            }
        }

        private var retainEndpoint = false
        var endedLink = false
        lateinit var key: String
        lateinit var proxy: ComponentName
        val state = DualState(user)
        val observer = Messenger(Handler(Looper.getMainLooper()) { message ->
            // Always consume the diagnostics channel, including malformed or stale
            // observations. It must never reach the state machine or cancel setup.
            if (message.what == DualWatch.SPACE_DIAGNOSTIC) {
                if (sessions[source] === this) runCatching { observeBack(message) }
                return@Handler true
            }
            if (sessions[source] === this) {
                if (message.what == DualWatch.INTERRUPTED && state.phase == Phase.BACKGROUND &&
                    message.arg1 == state.task && message.arg2 == user &&
                    message.data.getBinder("process") === state.process &&
                    message.data.getBinder("instance") === state.instance) {
                    interrupted = true
                    note("tracking_paused")
                    return@Handler true
                }
                setupGeneration++
                setupResume = null
                val event = state.accept(message.what,message.arg1,message.arg2,
                    message.data.getBinder("process"),message.data.getBinder("instance"),null)
                runCatching { observeLink(event, message) }
                runCatching { observeScreen(event) }
                if (event == "created" || event == "resumed" || event == "restored") watchRoot()
                if (pending === this && Build.VERSION.SDK_INT >= 34) {
                    if (event == "resumed" || event == "restored") {
                        if (observing) note("resumed_again")
                        try { observe(message.data.getBinder("resume")) } catch (_: Exception) {
                            if (runner == null) note("observe_failed")
                            finish(false)
                        }
                    } else if (event != "created") {
                        note(if (event == "stopped") "stopped" else "session_lost")
                        finish(false)
                    }
                } else if (Build.VERSION.SDK_INT >= 34 && (event == "resumed" || event == "restored")) {
                    detail("resume_without_request")
                    runCatching { offerSetup(message.data.getBinder("resume")) }
                }
                if (state.phase == Phase.INVALID) {
                    if (Build.VERSION.SDK_INT >= 34) runCatching { recordExit(message) }
                    discard()
                } else if (event == "stopped") remember()
            }
            true
        })

        fun live() = (state.process as? IBinder)?.isBinderAlive == true &&
            (state.instance as? IBinder)?.isBinderAlive == true

        fun discard() {
            if (sessions[source] !== this) return
            stopWatching()
            finish(false)
            if (recent === this) recent = null
            sessions.remove(source)
            if (retainEndpoint && live() && publishEndpoint(true)) return
            DualRelay.publish(CHANNEL,user,source,null)
        }

        fun timeout(ms: Long) {
            val phase = state.phase
            val epoch = ++generation
            main.postDelayed({
                if (epoch == generation && sessions[source] === this && state.pending() &&
                    (phase == Phase.OPENING || phase == state.phase)) discard()
            },ms)
        }
        private var generation = 0

        fun remember() {
            if (state.phase != Phase.BACKGROUND || !live()) return
            recent = this
            publishEndpoint(false)
        }

        // The private service only returns a link after this host dies.
        // The guest and this observer must still be alive when registered.
        private fun publishEndpoint(ended: Boolean): Boolean =
            DualRelay.publish(CHANNEL,user,source,Bundle().apply {
                if (ended) putInt("endedOnly",1)
                // A veto only. Never use this bit to authorize a move or selection.
                if (bound) putInt("boundSpace",1)
                if (Build.VERSION.SDK_INT >= 34) runCatching {
                    (retry as? SessionRecovery.ObservedRetry)?.publish(BlackBoxCore.getContext(),this)
                }
                putInt("user",user)
                putString("icon",source)
                putString("key",key)
                putParcelable("proxy",proxy)
                putInt("task",state.task)
                putBinder("observer",observer.binder)
                putBinder("instance",state.instance as IBinder)
                putBinder("process",state.process as IBinder)
            })

        var taskFailure = "task_changed"
            private set

        fun task(host: Context, visible: Boolean = false): ActivityManager.AppTask? {
            fun reject(code: String): ActivityManager.AppTask? {
                taskFailure = code
                return null
            }
            if (!live()) return reject("guest_gone")
            if (state.phase != (if (visible) Phase.VISIBLE else Phase.BACKGROUND) || !document.matches(key) ||
                proxy.packageName != host.packageName) return reject("task_changed")
            val matches = try {
                host.getSystemService(ActivityManager::class.java).appTasks.map {
                    it to requireNotNull(it.taskInfo)
                }.filter { (_,info) -> info.taskId == state.task || info.baseIntent?.identifier == key }
            } catch (_: RuntimeException) {
                return reject("task_unreadable")
            }
            val (task,info) = matches.singleOrNull() ?:
                return reject(if (matches.isEmpty()) "task_missing" else "task_duplicate")
            val base = info.baseIntent ?: return reject("task_base")
            if (info.taskId != state.task || base.identifier != key || base.component != proxy ||
                base.data != null || base.action != null ||
                base.flags and Intent.FLAG_ACTIVITY_RETAIN_IN_RECENTS != 0) return reject("task_base")
            if (!info.isRunning) return reject("task_inactive")
            if (info.numActivities != 1) return reject("task_stack")
            if (info.topActivity != null && info.topActivity != proxy) return reject("task_top")
            taskFailure = "task_changed"
            return task
        }
    }

    fun clear(user: Int): Boolean {
        failures.clear(user)
        exits.entries.removeAll { it.value.user == user }
        if (pending?.user == user) pending?.finish(false)
        if (recent?.user == user) recent = null
        val cleared = Build.VERSION.SDK_INT < 34 || SessionRecovery.clear(BlackBoxCore.getContext(),user)
        val ok = DualRelay.publish(CHANNEL,user,"clear-sessions",null)
        sessions.values.filter { it.user == user }.forEach { it.stopWatching() }
        sessions.entries.removeAll { it.value.user == user }
        return ok && cleared
    }

    private fun hint(host: Context,msg: String) {
        dismissHint()
        previousHint = Toast.makeText(host.applicationContext,msg,Toast.LENGTH_LONG).also { it.show() }
    }

    // CHECK is read-only here. Only the original guest Binder can attest
    // a finish missed by a dead observer. Absence from recents is insufficient.
    @RequiresApi(34)
    private suspend fun finished(host: Context, s: Session, b: DualBinding): SessionRecovery.InProcess? {
        val saved = SessionRecovery.load(host,s.user,s.source)
        val carry = (s.retry as? SessionRecovery.ObservedRetry)?.takeIf {
            saved != null && it.owns(saved,b.process,b.instance,b.task,b.key) &&
                it.accepts(b,it.guestLife) && it.valid(host)
        }
        if (saved == null || (!saved.matches(b) && carry == null)) {
            s.detail(if (saved == null) "record_missing" else "record_mismatch")
            return null
        }
        val challenge = Binder()
        val answer = CompletableDeferred<Boolean>()
        var refusal = "exit_rejected"
        val request = Message.obtain(null,DualWatch.CHECK,b.task,b.user)
        request.data.apply {
            putBinder("exitChallenge",challenge)
            putBinder("process",b.process as IBinder)
            putBinder("instance",b.instance as IBinder)
            putString("key",b.key)
        }
        request.replyTo = Messenger(Handler(Looper.getMainLooper()) { m ->
            if (!answer.isCompleted && m.what == DualWatch.LOST &&
                m.data.getBinder("exitReceipt") === challenge &&
                b.confirms(m.arg1,m.arg2,m.data.getBinder("process"),m.data.getBinder("instance"))) {
                refusal = when (m.data.getInt("exitStatus",0)) {
                    1 -> "owner_replaced"
                    2 -> "owner_gone"
                    3 -> "config_change"
                    4 -> "destroyed_unconfirmed"
                    5 -> "owner_resumed"
                    6 -> "owner_starting"
                    7 -> "owner_interrupted"
                    8 -> "owner_stopped"
                    9 -> "owner_not_stopped"
                    else -> "exit_rejected"
                }
            }
            answer.complete(m.what == DualWatch.LOST && m.data.getBinder("exitChallenge") === challenge &&
                m.data.getString("endedKey") == b.key && m.data.getString("endedLife") == (carry?.guestLife ?: saved.life) &&
                b.confirms(m.arg1,m.arg2,m.data.getBinder("process"),m.data.getBinder("instance")))
            true
        })
        try {
            Messenger(b.instance as IBinder).send(request)
            val result = withTimeoutOrNull(650) { answer.await() }
            if (result != true) {
                s.detail(if (result == null) "exit_timeout" else refusal)
                return null
            }
            s.detail("exit_proved")
        } finally { answer.cancel() }
        return SessionRecovery.InProcess(saved,b.process as IBinder,b.instance as IBinder,b.task,b.key,true,carry)
    }

    // The volatile relay can disappear before the guest. A fresh reply channel
    // belongs to a single lookup and cannot transfer a ticket across taps.
    @RequiresApi(34)
    private suspend fun locateRoot(host: Context, saved: SessionRecovery,
        detail: (String) -> Unit): Bundle? {
        val answer = CompletableDeferred<Pair<Int,Bundle>>()
        val mailbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (!answer.isCompleted && msg.arg2 == saved.user)
                answer.complete(msg.arg1 to if (msg.what == DualWatch.CONFIRMED) Bundle(msg.data) else Bundle())
            true
        })
        try {
            val candidates = withContext(Dispatchers.IO) {
                try { saved.locate(mailbox.binder) } catch (_: Exception) { null }
            }
            if (candidates == null) { detail("root_service_missing"); return null }
            val result = withTimeoutOrNull(650) { answer.await() }
            if (result == null) { detail("root_lookup_timeout"); return null }
            val row = saved.contact(host,candidates,result.first,result.second)
            detail(if (row == null) "root_no_match" else "root_found")
            return row
        } finally { answer.cancel() }
    }

    // The service only hands off a session after its former observer died.
    // The guest must acknowledge the replacement and original document key.
    suspend fun resume(host: DualEntryActivity, source: String, user: Int, ready: () -> Boolean): Boolean {
        val trace = ShortcutTrace()
        fun note(code: String) = SpaceSessions.note(code,source,user,trace)
        fun detail(code: String) { runCatching { ShortcutHistory.record(code,source,user,trace) } }
        if (failures.blocked(user,SystemClock.elapsedRealtime())) {
            note("selection_paused")
            hint(host,"Muse closed repeatedly. Open the profile manually, or retry the shortcut in a minute.")
            return true
        }
        var current = sessions[source]
        if (current != null && current.user == user && current.retireDeadLaunch()) current = null
        if (current != null && current.user == user && current.state.instance is IBinder &&
                current.state.process is IBinder && !current.live() && pending !== current) {
            detail("dead_session")
            current.discard()
            current = null
        }
        val rejoin = current == null
        var relayRecord: SessionRecovery? = null
        val s = current ?: run {
            val link = withContext(Dispatchers.IO) { DualRelay.read(CHANNEL,user,source) }
            val record = if (link == null && Build.VERSION.SDK_INT >= 34) {
                try { SessionRecovery.load(host,user,source) } catch (_: Exception) {
                    detail("record_unreadable")
                    hint(host,"Shortcut record unavailable. Choose Reset shortcut in Muse Space.")
                    return true
                }
            } else null
            fun waiting() = ready() && idle() && sessions[source] == null
            val incoming = if (link == null && Build.VERSION.SDK_INT >= 34 && record != null &&
                    exits[source] == null && waiting() && record.held(host)) {
                detail("root_lookup")
                val direct = locateRoot(host,record,::detail)
                if (!waiting()) return true
                // A handoff may have become visible while the guest replied.
                val late = withContext(Dispatchers.IO) { DualRelay.read(CHANNEL,user,source) }
                if (!waiting()) return true
                if (late != null) detail("relay_recovered")
                late ?: direct?.also {
                    if (!record.held(host)) return true
                    it.putInt("directRoot",1)
                }
            } else link
            if (incoming == null) {
                if (Build.VERSION.SDK_INT < 34) return false
                val saved = record ?: FirstPage.find(host,user,source) ?: return false
                detail(if (saved is SessionRecovery) "stored_record" else "first_pin")
                var next: PageGrant = saved
                var verified = saved.valid(host)
                if (!verified && saved is SessionRecovery) {
                    val exit = exits[source]?.takeIf { it.user == user && it.saved.life == saved.life }
                    if (exit != null) {
                        // STOP may reach the observer before Android removes the
                        // task. Allow a short, bounded drain only for a real finish.
                        for (pass in 0..5) {
                            if (!ready() || exits[source] !== exit || !exit.process.isBinderAlive) break
                            if (exit.valid(host)) {
                                next = exit
                                verified = true
                                break
                            }
                            if (pass < 5) delay(55)
                        }
                    }
                }
                if (!ready()) return true
                if (!verified) {
                    val held = saved is SessionRecovery && DualLife.inspect(host,saved.life) == DualLife.State.HELD
                    note(if (held) "previous_guest_live" else "previous_unverified")
                    hint(host,if (held) "暂时无法确认原任务。请从最近任务返回，或稍后再试。无需重置快捷方式。"
                        else "Could not verify the previous task. Try again or choose Reset shortcut in Muse Space.")
                    return true
                }
                if (next is SessionRecovery.InProcess) {
                    if (!DualRelay.publish(CHANNEL,user,source,null)) {
                        note("relay_unavailable")
                        hint(host,"Space service unavailable. Try again.")
                        return true
                    }
                    note("reopen_ended")
                }
                createTraced(host,source,user,ready,next,trace)
                return true
            }
            check(ready() && incoming.getString("icon") == source && incoming.getInt("user",-1) == user)
            // A stale relay can point to a live Chat task. Only the signed
            // original root may replace it. A sealed handoff has its own checks.
            val old = if (Build.VERSION.SDK_INT >= 34 && incoming.getInt("endedOnly",0) == 0 &&
                    incoming.getString("handoffLife") == null && incoming.getByteArray("handoffTag") == null) {
                val saved = try { record ?: SessionRecovery.load(host,user,source) } catch (_: Exception) {
                    note("record_unreadable")
                    hint(host,"暂时无法核验原 Space 绑定，请稍后再点原图标。")
                    return true
                }
                relayRecord = saved
                @Suppress("DEPRECATION")
                val component = requireNotNull(incoming.getParcelable<ComponentName>("proxy"))
                if (saved != null && !saved.identifies(incoming.getInt("task",-1),
                        requireNotNull(incoming.getString("key")),component)) {
                    detail("resume_relay_stale")
                    val exact = if (waiting() && saved.held(host)) locateRoot(host,saved,::detail) else null
                    if (!waiting()) return true
                    if (exact == null || !saved.held(host)) {
                        note("resume_record_mismatch")
                        hint(host,"旧任务与原 Space 不匹配，已保留绑定。请稍后再点原图标。")
                        return true
                    }
                    exact.apply { putInt("directRoot",1) }
                } else incoming
            } else incoming
            val key = requireNotNull(old.getString("key"))
            @Suppress("DEPRECATION")
            val proxy = requireNotNull(old.getParcelable<ComponentName>("proxy"))
            Session(source,user).also {
                it.key = key
                it.proxy = proxy
                it.bound = old.getInt("boundSpace",0) == 1
                it.endedLink = old.getInt("endedOnly",0) == 1
                check(it.state.recover(old.getInt("task",-1),old.getBinder("process"),old.getBinder("instance"),null))
                if (Build.VERSION.SDK_INT >= 34 && old.getInt("directRoot",0) == 1) {
                    val root = relayRecord ?: record ?: return true
                    val binding = DualBinding(CHANNEL,it.state,key,proxy,null)
                    if (!root.matches(binding) || !root.held(host)) return true
                    it.interrupted = true // Never degrade to resume-only on a discovered contact.
                    detail("direct_session")
                }
                if (Build.VERSION.SDK_INT >= 34 && (old.getString("handoffLife") != null ||
                        old.getByteArray("handoffTag") != null)) {
                    val binding = DualBinding(CHANNEL,it.state,key,proxy,null)
                    val retry = runCatching {
                        val saved = requireNotNull(SessionRecovery.load(host,user,source))
                        SessionRecovery.ObservedRetry.recover(host,old,saved,binding)
                    }.getOrNull()
                    if (retry == null) {
                        note("handoff_rejected")
                        if (ready()) hint(host,"Could not verify this Space. Check your recent apps.")
                        return true
                    }
                    it.retry = retry
                    it.bound = true
                    detail("handoff_checked")
                }
            }
        }
        s.trace = trace
        s.detail(if (rejoin) "relay_session" else "local_session")
        if (s.state.phase == Phase.VISIBLE || s.state.phase == Phase.RESTORING) {
            // A lost STOP report can leave a real stopped task marked
            // visible. Never infer STOP from a tap, timeout or task list.
            // Ask the exact guest, then revalidate the host and task again.
            suspend fun reconcile(): Boolean {
                if (Build.VERSION.SDK_INT < 34 || rejoin || s.state.phase != Phase.VISIBLE ||
                    s.user != user || !ready() || !idle() || sessions[source] !== s || !s.live()) return false
                val snapshot = DualBinding.forObservation(CHANNEL,s.state,s.key,s.proxy,null,null)
                if (s.task(host,true) == null) {
                    if (s.taskFailure != "task_missing") { s.detail(s.taskFailure); return false }
                    // A final STOP can be lost together with the task. Require an
                    // authenticated finish AND absence by both task id and key.
                    val exit = finished(host,s,snapshot) ?: return false
                    if (!ready() || !idle() || sessions[source] !== s || s.state.phase != Phase.VISIBLE ||
                        !snapshot.confirms(s.state.task,user,s.state.process,s.state.instance) ||
                        !exit.valid(host) || !ready()) return false
                    s.discard()
                    exits[source] = exit
                    note("exit_confirmed")
                    createTraced(host,source,user,ready,exit,trace)
                    return true
                }
                val life = when (val prior = s.retry) {
                    is SessionRecovery.ObservedRetry -> prior.guestLife.takeIf {
                        prior.accepts(snapshot,it) && prior.valid(host)
                    }
                    is SessionRecovery.InProcess -> prior.expectedLife.takeIf {
                        !prior.ended && prior.accepts(snapshot,it) && prior.valid(host)
                    }
                    else -> SessionRecovery.load(host,user,source)?.takeIf { it.matches(snapshot) }?.life
                }
                if (s.retry == null && life == null) return false
                val stopped = withTimeoutOrNull(450) {
                    DualLab.confirmSession(snapshot,s.observer.binder,null,life)
                } == true
                if (!ready() || !idle() || sessions[source] !== s) return true
                if (stopped && s.state.phase == Phase.VISIBLE && s.task(host,true) != null &&
                    snapshot.confirms(s.state.task,user,s.state.process,s.state.instance)) {
                    check(s.state.accept(DualWatch.STOPPED,snapshot.task,user,
                        snapshot.process,snapshot.instance,null) == "stopped")
                    s.remember()
                    note("stop_confirmed")
                } else if (!stopped) s.detail("stop_refused")
                return false
            }
            if (reconcile()) return true
            if (s.state.phase != Phase.BACKGROUND) s.detail("wait_stop")
            for (pass in 0..30) {
                if (s.state.phase == Phase.BACKGROUND || s.state.phase == Phase.INVALID) break
                if (pass == 15 && s.state.phase == Phase.VISIBLE) {
                    s.detail("stop_retry")
                    if (reconcile()) return true
                }
                delay(32)
            }
            if (!ready() || !idle() || sessions[source] !== s) return true
        }
        if (s.state.phase != Phase.BACKGROUND) {
            note("not_stopped")
            hint(host,"页面还在切换，请稍后再试。")
            return true
        }
        var needsObserver = rejoin
        fun valid() = ready() && s.user == user &&
            (if (needsObserver) sessions[source] == null else sessions[source] === s)
        if (!valid()) return true
        val proof = DualBinding(CHANNEL,s.state,s.key,s.proxy,null)
        // No moveToFront or tab request is allowed via an ended endpoint.
        // A dead observer is not evidence that a guest task was removed.
        if (s.endedLink) {
            val exit = if (Build.VERSION.SDK_INT >= 34 && rejoin && s.live() && idle())
                finished(host,s,proof) else null
            if (exit != null && valid() && idle() && exit.valid(host) && valid() &&
                DualRelay.publish(CHANNEL,user,source,null)) {
                exits[source] = exit
                note("exit_rechecked")
                createTraced(host,source,user,ready,exit,trace)
            } else if (ready()) {
                note("exit_unverified")
                hint(host,"Could not verify the previous task. Check your recent apps.")
            }
            return true
        }
        var available = s.task(host) != null
        if (!available && Build.VERSION.SDK_INT >= 34) {
            s.detail(if (rejoin) "rejoin_check" else "local_check")
            // Only the failure path waits for Android to finish publishing
            // the task. Never keep a task handle across a suspension.
            for (ms in longArrayOf(55,95,150)) {
                delay(ms)
                if (!ready() || !idle()) return true
                if (!valid() || s.state.phase != Phase.BACKGROUND || !s.live()) break
                if (s.task(host) != null) {
                    available = true
                    s.detail("task_recovered")
                    android.util.Log.i("MuseDual","event=task_recovered")
                    break
                }
            }
            if (!available) {
                // An observer can receive LOST during the wait. Otherwise
                // query the original endpoint without taking over the task.
                val recovered = if (valid() && s.state.phase == Phase.BACKGROUND && s.live())
                    finished(host,s,proof) else null
                val exit = exits[source]?.takeIf { sessions[source] == null &&
                    it.user == user && it.process === proof.process && it.saved.matches(proof) }
                    ?: recovered?.takeIf { valid() && s.state.phase == Phase.BACKGROUND }
                if (exit != null && ready() && idle() && exit.valid(host) && ready()) {
                    if (sessions[source] === s) s.discard()
                    else if (sessions[source] != null || !DualRelay.publish(CHANNEL,user,source,null)) return true
                    exits[source] = exit
                    note("exit_confirmed")
                    android.util.Log.i("MuseDual","event=task_finished")
                    createTraced(host,source,user,ready,exit,trace)
                    return true
                }
                if (exit != null) s.detail("rebuild_blocked")
                // The guest exchange may span a late Android task update.
                // A fresh snapshot still has to pass every original check.
                if (recovered == null && valid() && idle()) available = s.task(host) != null
            }
        }
        if (!available || !valid()) {
            if (!s.live()) s.detail("endpoint_dead")
            note(s.taskFailure)
            note("task_unverified")
            if (ready()) hint(host,"Could not verify the original task. Check your recent apps.")
            return true
        }
        // A failed automatic attempt must not turn a chat task into a
        // successful warm restore. Keep the exact prior proof, never learn
        // the visible page. A new launcher tap is required for every retry.
        val retry = if (Build.VERSION.SDK_INT >= 34) {
            // An existing signed binding must never fall through to resume_only.
            // A pending cold/reopen grant can describe a different predecessor.
            // Validate that grant as-is, never replace its target with a visible tab.
            val previous = s.retry
            val candidate = try {
                if (previous != null && previous !is FirstPage) previous
                else {
                    val saved = relayRecord ?: SessionRecovery.load(host,user,source)
                    if (saved != null) {
                        s.bound = true
                        if (!saved.matches(proof)) {
                            note("resume_record_mismatch")
                            hint(host,"旧任务与原 Space 不匹配，已保留绑定。请从最近任务检查。")
                            return true
                        }
                        SessionRecovery.InProcess(saved,proof.process as IBinder,
                            proof.instance as IBinder,proof.task,proof.key,false)
                    } else if (s.bound) {
                        note("resume_record_missing")
                        hint(host,"暂时无法读取原 Space 绑定，请稍后再点原图标。")
                        return true
                    } else FirstPage.find(host,user,source)
                }
            } catch (_: Exception) {
                note("record_unreadable")
                hint(host,"暂时无法核验原 Space 绑定，请稍后再点原图标。")
                return true
            }
            if (candidate != null && candidate !is FirstPage) {
                fun verified() = candidate.source == source && candidate.user == user &&
                    runCatching { candidate.valid(host) }.getOrDefault(false)
                if (!verified()) {
                    // One retry on the same evidence. No foreground move, UI
                    // selection or ticket while the record/lock is uncertain.
                    detail("resume_grant_recheck")
                    delay(120)
                    if (!valid() || !idle() || s.state.phase != Phase.BACKGROUND || s.retry !== previous ||
                        !proof.confirms(s.state.task,user,s.state.process,s.state.instance) ||
                        s.task(host) == null || !verified()) {
                        note("resume_grant_refused")
                        if (ready()) hint(host,"未能核验原 Space，请稍后再点原图标。无需重新绑定。")
                        return true
                    }
                }
                s.bound = true
            }
            candidate?.also { s.retry = it }
        } else null
        // A lost tracking event can retain the original endpoint, never a grant.
        // Only an authenticated record for this exact live document may resume.
        val savedLife = when (retry) {
            is SessionRecovery.InProcess -> retry.takeIf {
                !it.ended && it.saved.matches(proof) && it.accepts(proof,it.saved.life)
            }?.saved?.life
            is SessionRecovery.ObservedRetry -> {
                if (!retry.accepts(proof,retry.guestLife)) {
                    note("tracking_rejected")
                    return true
                }
                if (s.interrupted) detail("tracking_recheck_input")
                retry.guestLife
            }
            else -> null
        }
        if (s.interrupted && savedLife == null) {
            note("tracking_unverified")
            hint(host,"Could not verify the previous Space. Check your recent apps.")
            return true
        }
        // The service can retain a stopped guest after its manager dies.
        // Reattach first. DualWatch accepts a one-use resume ticket only
        // from the current observer, never in the replacement transaction.
        if (needsObserver && retry != null) {
            if (!DualLab.confirmSession(proof,s.observer.binder,null,savedLife) ||
                !valid() || !idle() || s.task(host) == null ||
                !proof.confirms(s.state.task,user,s.state.process,s.state.instance)) {
                hint(host,"Could not verify the original task. No Space was opened.")
                return true
            }
            // Keep the verified observer even if authorization changes
            // before the second check. A new tap must revalidate the grant.
            sessions[source] = s
            s.watchRoot()
            needsObserver = false
            s.remember()
            if (!valid() || !retry.valid(host)) return true
        }
        val ticket = retry?.let { Binder() }
        val confirmed = if (ticket != null) DualLab.confirmRetry(proof,s.observer.binder,ticket,savedLife)
            else DualLab.confirmSession(proof,if (needsObserver) s.observer.binder else null,
                null)
        if (!confirmed || !valid() || !idle() || s.state.phase != Phase.BACKGROUND ||
            (s.interrupted && savedLife == null) || (retry != null && (s.retry !== retry || !retry.valid(host))) ||
            (retry is SessionRecovery.ObservedRetry && (s.key != proof.key || s.proxy != proof.proxy)) ||
            !proof.confirms(s.state.task,user,s.state.process,s.state.instance)) {
            if (s.interrupted) note("tracking_rejected")
            hint(host,"Could not verify the original task. No Space was opened.")
            return true
        }
        // A manual/open-only pin may have gained a binding during CHECK.
        // Do not move an unchecked task, even if the guest accepted the observer.
        if (Build.VERSION.SDK_INT >= 34 && retry == null &&
            (s.bound || runCatching { SessionRecovery.load(host,user,source) != null }.getOrDefault(true))) {
            note("resume_binding_changed")
            if (ready()) hint(host,"Space 绑定已变化，请再点一次原图标。")
            return true
        }
        val task = s.task(host) ?: return true
        if (!valid()) return true
        if (needsObserver) {
            sessions[source] = s
            s.watchRoot()
            s.remember()
        }
        if (s.state.restore(user,1,s.live())) {
            try {
                if (retry != null) {
                    s.grant = retry
                    s.ticket = ticket
                    s.waitForProof(35000)
                    android.util.Log.i("MuseDual","event=retry_armed")
                } else note("resume_only")
                if (s.interrupted) {
                    note("tracking_rechecked")
                    s.interrupted = false
                }
                s.detail("bring_front")
                task.moveToFront()
                s.timeout(8000)
            } catch (e: Exception) {
                s.detail("restore_failed")
                s.discard()
                throw e
            }
        }
        return true
    }

    suspend fun create(host: DualEntryActivity, source: String, user: Int, ready: () -> Boolean, saved: PageGrant? = null) {
        createTraced(host,source,user,ready,saved,ShortcutTrace())
    }

    private suspend fun createTraced(host: DualEntryActivity, source: String, user: Int,
        ready: () -> Boolean, saved: PageGrant?, trace: ShortcutTrace) {
        check(ready() && sessions[source] == null)
        val s = Session(source,user)
        s.trace = trace
        s.detail("prepare_task")
        val lifetime = Bundle()
        val intent = withContext(Dispatchers.IO) {
            BlackBoxCore.getBActivityManager().service?.prepareSpaceTask(user,s.observer.binder,lifetime)
        }
        if (intent == null || intent.component?.packageName != host.packageName ||
            intent.identifier?.startsWith("ms-dual-") != true || intent.flags != 0x18082000 ||
            intent.action != null || intent.data != null || intent.selector != null ||
            intent.clipData != null || intent.type != null || !intent.categories.isNullOrEmpty() || intent.`package` != null || !ready()) {
            s.detail("prepare_rejected")
            hint(host,"Could not open this Space. Check that Muse works in this profile.")
            return
        }
        val key = "ms-space-" + requireNotNull(intent.identifier).removePrefix("ms-dual-")
        intent.identifier = key
        intent.flags = intent.flags and Intent.FLAG_ACTIVITY_RETAIN_IN_RECENTS.inv()
        check(document.matches(key) && sessions.values.none { it.key == key } &&
            host.getSystemService(ActivityManager::class.java).appTasks.none { it.taskInfo?.baseIntent?.identifier == key })
        s.key = key
        s.proxy = requireNotNull(intent.component)
        if (!ready()) return
        if (saved != null) {
            check(Build.VERSION.SDK_INT >= 34 && idle() && saved.source == source && saved.user == user &&
                saved.valid(host) && ready())
            s.grant = saved
            s.bound = saved !is FirstPage
            intent.putExtra("mt22.guard",1)
            s.waitForProof(60000)
        }
        s.predecessor = saved as? SessionRecovery.InProcess
        val exit = exits.remove(source)
        sessions[source] = s
        try {
            if (!s.watchLaunch(lifetime.getBinder("launchLife"))) {
                if (exit != null) exits[source] = exit
                if (ready()) hint(host,"Muse 已退出，请再点一次原图标。")
                return
            }
            if (saved == null && Build.VERSION.SDK_INT < 34)
                hint(host,"Press Home in the target Space, then tap this shortcut to return.")
            s.detail("start_activity")
            host.startActivity(intent)
            s.timeout(30000)
        } catch (e: Exception) {
            s.detail("start_failed")
            s.discard()
            if (exit != null) exits[source] = exit
            throw e
        }
    }
}

// Best-effort local diagnostics, not consulted by any routing decision.
// A timing context never participates in a routing decision or leaves the host.
private class ShortcutTrace {
    private val number = sequence.updateAndGet { if (it >= 999999) 1 else it + 1 }
    private val start = SystemClock.elapsedRealtime()
    fun suffix(): String {
        val elapsed = SystemClock.elapsedRealtime() - start
        return if (elapsed in 0L..120000L) " T$number +${elapsed}ms" else " T$number"
    }
    companion object { private val sequence = java.util.concurrent.atomic.AtomicInteger() }
}

// File access happens on the writer or the report's worker thread.
private object ShortcutHistory {
    private const val KEEP = 64
    private const val DAY = 86400000L
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { job ->
        Thread(job,"SpaceCheckLog").apply { isDaemon = true }
    }
    private val pending = java.util.ArrayDeque<Pair<Long,String>>()
    private var writing = false
    private val diskLock = Any()
    private var prior: List<Pair<Long,String>>? = null
    private val current = java.util.ArrayDeque<Pair<Long,String>>()
    // Never pass arbitrary values from a guest to disk, Help or logcat.
    private val guestEvents = setOf(
        "entry_revealed", "back_restored", "back_selected", "back_disarmed",
        "back_system_started", "back_system_cancelled", "back_system_invoked", "back_edge_attempt",
        "back_parked", "back_refused", "back_changed", "back_yielded", "back_retry",
        "back_yield_tap", "back_yield_direction", "back_yield_pointer", "back_yield_error",
        "back_edge_unclaimed", "back_edge_kept", "back_edge_cancel", "back_tap_mismatch",
        "back_drop_focus", "back_drop_yield", "back_drop_cover", "back_drop_lifecycle",
        "back_drop_idle", "back_drop_row", "back_drop_install", "back_drop_replaced",
        "back_flick_recovered", "back_load_wait", "back_load_cancelled", "back_load_unresolved",
        "back_park_error", "resume_owner_invalid", "resume_window_changed",
        "resume_detached", "resume_callback_changed", "resume_not_root", "resume_wait_window",
        "resume_wait_callback", "resume_wait_root", "resume_back_recovered",
        "resume_same_space", "resume_loading", "resume_mismatch",
        "row_same_space", "row_other_space", "row_idle", "main_chat_hint", "row_unknown"
    )
    fun guestEvent(code: String) = code in guestEvents
    private val vocabulary = setOf(
        "death_visible", "death_background", "death_restoring", "death_loading", "death_unknown",
        "exit_link_conflict", "death_home_hint", "death_destination_unknown",
        "space_lookup", "legacy_route", "activity_created", "activity_resumed", "activity_restored",
        "activity_stopped", "activity_lost", "home_visible_hint", "destination_unknown",
        "resume_relay_stale", "resume_record_mismatch", "resume_record_missing", "resume_binding_changed",
        "resume_grant_recheck", "resume_grant_refused",
        "desktop_entry", "resume_without_request", "cold_root", "cold_query", "cold_walk", "cold_compare", "cold_refresh_tag", "cold_refresh", "cold_validate",
        "post_waiting", "post_query", "post_walk", "post_sample", "post_returned",
        "selection_lt100", "selection_lt500", "selection_lt1800", "selection_later",
        "selection_settle", "selection_paused", "stop_retry", "stop_refused",
        "cold_settling", "cold_recheck", "selection_pending", "selection_returned",
        "root_lookup", "root_service_missing", "root_no_match", "root_lookup_timeout",
        "root_found", "relay_recovered", "direct_session",
        "guest_died", "launch_process_died", "root_binder_died", "dead_session", "local_session", "relay_session", "stored_record", "first_pin", "pin_setup", "observe_begin",
        "prepare_task", "prepare_rejected", "start_activity", "start_failed", "page_check",
        "target_seen_before_input", "bring_front", "restore_failed", "wait_stop", "record_unreadable",
        "owner_replaced", "owner_gone", "config_change", "destroyed_unconfirmed",
        "owner_resumed", "owner_starting", "owner_interrupted", "owner_stopped", "owner_not_stopped",
        "handoff_checked", "handoff_rejected", "record_missing", "record_mismatch", "exit_rejected", "exit_timeout", "exit_proved",
        "local_check", "rejoin_check", "task_recovered", "rebuild_blocked", "endpoint_dead",
        "after_scan", "already_opening", "attach_changed", "attach_timeout", "begin_error",
        "begin_expired", "begin_invalid", "begin_pending", "begin_rejected", "begin_send_failed",
        "begin_setup", "callback_changed", "callback_missing", "commit_invalid", "commit_pending",
        "commit_timeout", "credentials_unavailable", "deadline", "detached", "early_focus_loss",
        "early_input", "endpoint_changed", "exit_confirmed", "exit_rechecked", "exit_unverified",
        "grant_changed", "guard_changed", "guard_stop", "guard_timeout", "guest_gone",
        "incomplete_tags", "input", "launch", "link_error", "link_invalid",
        "link_lost", "link_missing", "link_refused", "link_timeout", "loading_timeout",
        "node_at_commit", "node_id_lost", "node_id_replaced", "node_resume", "node_state",
        "node_unassigned", "node_window_changed", "not_ready", "not_stopped", "not_task_root",
        "observe_failed", "post_check", "previous_guest_live", "previous_unverified", "probe_error",
        "profile_changed", "query_close", "query_open", "queue_failed", "refresh_failed",
        "relay_unavailable", "remember", "reopen_ended", "reply_rejected", "reply_timeout",
        "report_failed", "resume", "resume_only", "resumed_again", "root_ended",
        "root_unavailable", "row_changed", "sample_state", "save_failed", "scan_callback_changed",
        "scan_failed", "scan_other", "scan_pending", "scan_window_changed", "session_changed",
        "session_lost", "stop_confirmed", "stopped", "superseded", "tab_not_selected",
        "resume_row_timeout", "resume_row_stable", "row_missing", "tag_malformed", "page_multiple",
        "page_unsafe", "tag_duplicate", "label_duplicate", "row_oversize",
        "tag_conflict", "target_unmatched", "task_base", "task_changed", "task_duplicate",
        "task_inactive", "task_missing", "task_stack", "task_top", "task_unreadable",
        "task_unverified", "tracking_paused", "tracking_rechecked", "tracking_recheck_input", "tracking_rejected", "tracking_unverified",
        "verified", "wait_expired", "window_changed", "window_left", "window_not_ready"
    )
    fun accepts(code: String) = code in vocabulary || guestEvent(code)

    // Android may hide tasks. Only a visible top task matching the resolved HOME
    // component is a hint. Never retain a component, package or task identifier.
    @Suppress("DEPRECATION")
    fun homeHint(report: (String) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val start = SystemClock.elapsedRealtime()
        writer.execute {
            val home = runCatching {
                val ctx = BlackBoxCore.getContext()
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .resolveActivity(ctx.packageManager) ?: return@runCatching false
                val top = ctx.getSystemService(ActivityManager::class.java)
                    ?.getRunningTasks(1)?.firstOrNull()
                top != null && top.isVisible && top.topActivity == launcher
            }.getOrDefault(false)
            runCatching {
                main.postDelayed({
                    report(if (home && SystemClock.elapsedRealtime()-start in 0L..1500L)
                        "home_visible_hint" else "destination_unknown")
                },0L)
            }
        }
    }
    private fun file() = android.util.AtomicFile(java.io.File(
        BlackBoxCore.getContext().noBackupFilesDir,"space-checks-v1"))

    // Short labels are local to this host process. Never serialize the map.
    private val profiles = mutableMapOf<Int,Int>()
    private val aliases = mutableMapOf<Pair<Int,String>,Int>()
    private val liveRows = java.util.ArrayDeque<Pair<Long,String>>()
    private val timed = Regex(""" T[1-9][0-9]{0,5}(?: [+][0-9]{1,6}ms)?$""")
    private val icon = Regex("""(?:F(?:[1-9]|[1-5][0-9]|6[0-4]) )?S(?:[1-9]|[1-5][0-9]|6[0-4])""")
    private val linkPattern = Regex("J[0-9a-f]{16}P[1-9][0-9]{0,5}")
    fun validLink(value: String) = linkPattern.matches(value)
    private fun allowedRow(raw: String): Boolean {
        val last = raw.substringAfterLast(' ')
        val base = if (validLink(last)) raw.dropLast(last.length+1) else raw
        val row = base.replace(timed,"")
        if (accepts(row)) return true // 447 and non-icon events
        return icon.matches(row.substringBeforeLast(' ')) && accepts(row.substringAfterLast(' '))
    }
    @Synchronized fun record(code: String, source: String?, user: Int, trace: ShortcutTrace?, link: String? = null) {
        if (!accepts(code)) return
        if (pending.size >= KEEP) pending.removeFirst()
        val tag = if (source == null) null else {
            val key = user to source
            aliases[key] ?: if (aliases.size >= 64) null else (aliases.size+1).also { aliases[key] = it }
        }
        val prefix = if (tag == null) "" else {
            val profile = profiles.getOrPut(user) { profiles.size+1 }
            "F$profile S$tag "
        }
        val suffix = if (link != null && tag != null && validLink(link)) " $link" else ""
        val row = System.currentTimeMillis() to (prefix + code + trace?.suffix().orEmpty() + suffix)
        if (liveRows.size >= KEEP) liveRows.removeFirst()
        liveRows.addLast(row)
        pending.addLast(row)
        if (writing) return
        writing = true
        try { writer.execute { flush() } } catch (_: Exception) { writing = false }
    }

    // Read the old file once before the first write in this host process.
    private fun previous(): List<Pair<Long,String>> {
        prior?.let { return it }
        val rows = runCatching {
            val f = file()
            require(f.baseFile.length() <= 8192)
            java.io.DataInputStream(f.openRead()).use { stream ->
                val size = stream.readInt()
                require(size in 0..KEEP)
                List(size) {
                    val time = stream.readLong()
                    val code = stream.readUTF()
                    require(time > 0 && allowedRow(code))
                    time to code
                }.also { require(stream.read() == -1) }
            }
        }.getOrDefault(emptyList())
        prior = rows
        return rows
    }

    fun earlier(): String = synchronized(diskLock) {
        val now = System.currentTimeMillis()
        previous().filter { now-it.first in 0L..DAY }.joinToString("\n") { it.second }
    }

    // Do disk I/O only on the caller's worker thread. Never hold the record
    // lock while waiting for the writer. Include events pending an async flush.
    fun report(): String {
        val before = synchronized(diskLock) { previous() }
        val live = synchronized(this) { liveRows.toList() }
        val now = System.currentTimeMillis()
        fun lines(rows: List<Pair<Long,String>>) = rows.filter {
            now-it.first in 0L..DAY && allowedRow(it.second)
        }.joinToString("\n") { "${java.time.Instant.ofEpochMilli(it.first)}  ${it.second}" }
        val old = lines(before)
        val latest = lines(live).ifEmpty { "No recent checks" }
        return (if (old.isEmpty()) "" else "Earlier process\n$old\n\n") + "Current process\n$latest"
    }

    private fun flush() {
        while (true) {
            val batch = synchronized(this) {
                if (pending.isEmpty()) { writing = false; return }
                pending.toList().also { pending.clear() }
            }
            runCatching {
                synchronized(diskLock) {
                    previous()
                    for (row in batch) {
                        if (current.size >= KEEP) current.removeFirst()
                        current.addLast(row)
                    }
                    val f = file()
                    val stream = f.startWrite()
                    try {
                        val out = java.io.DataOutputStream(stream)
                        out.writeInt(current.size)
                        for ((time,code) in current) { out.writeLong(time); out.writeUTF(code) }
                        out.flush()
                        f.finishWrite(stream)
                    } catch (_: Exception) { f.failWrite(stream) }
                }
            }
        }
    }
}
