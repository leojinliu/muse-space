"""Source checks for profile-specific GMS startup and registration observation."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
base = root / 'Bcore/src/main/java/top/niunaijun/blackbox'
keeper = (base / 'core/system/NotificationKeeper.java').read_text()
checks = (base / 'core/system/notification/NotificationChecks.java').read_text()
process = (base / 'core/system/BProcessManagerService.java').read_text()
push = (base / 'core/system/PushReceiver.java').read_text()
delegate = (base / 'fake/delegate/ServiceConnectionDelegate.java').read_text()
dispatch = (base / 'app/dispatcher/AppServiceDispatcher.java').read_text()
power = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/DiagnosticSync.kt').read_text()
for role in ('main', 'persistent'):
    for stage in ('start_unavailable', 'start_null', 'start_mismatch', 'start_dead', 'start_exception', 'start_slots_full', 'bind_exception', 'bind_invalid', 'lease_exception'):
        assert f'gms_{role}_{stage}' in checks
    for state in ('live', 'idle'):
        assert f'gms_{role}_sample_{state}' in push
assert 'NotificationChecks.record(Event.valueOf("gms_"' in keeper
assert 'sample = null;\n                        queueSample();' in keeper
assert 'gms_persistent_start_slots_full' in process
assert 'NotificationChecks.reply(stubRecord.mServiceIntent)' in dispatch
assert 'NotificationChecks.replySince(callbackAt)' in delegate
assert 'registration_no_reply_before_release' in delegate
# Diagnostic blind spots fixed in 1.3.59 must stay fixed.
assert 'tag.startsWith("gms_grace_")' in checks
assert 'token state unknown' in checks and 'token present' not in checks
for step in ('receive_other_target','receive_no_target','reply_other_target','reply_no_target',
             'gms_grace_enter','gms_grace_rebind','gms_grace_destroy'):
    assert step in checks
for item in ('isPowerSaveMode', 'isDeviceIdleMode', 'isInteractive', 'isIgnoringBatteryOptimizations', 'ACTION_BATTERY_CHANGED'):
    assert item in power
assert 'versionCode = 600' in (root / 'build.gradle').read_text()
assert 'versionName = "1.9.20"' in (root / 'build.gradle').read_text()
print('notification liveness source checks passed')

# Watchdog must supersede only the current attempt, release its gate, and retry.
assert 'a.current() && !a.leaseRequested' in keeper
assert 'a.stage("attempt_stuck");\n                            a.fail();' in keeper
assert 'gms.get(key()) == this' in keeper and 'if (!current()) return;' in keeper
assert 'gmsInitializing == this' in keeper and 'NotificationKeeper.this.notifyAll()' in keeper
assert 'TimeUnit.NANOSECONDS.timedWait' in keeper and 'remaining <= 0' in keeper
assert '(owner.info.id % 21 * 13) % 21' in keeper
assert len({(i * 13) % 21 for i in range(1, 4)}) == 3
for role in ('main', 'persistent'):
    for stage in ('start_call', 'bind_call', 'bind_returned', 'attempt_stuck', 'bind_lt10', 'bind_10_45', 'bind_over45'):
        assert f'gms_{role}_{stage}' in checks

assert "xVersion = '1.9.20'" in (root / "build.gradle").read_text()

# 1.3.60 registration-process lease and probes must stay wired.
proxy_service = (base / 'proxy/ProxyService.java').read_text()
active_services = (base / 'core/system/am/ActiveServices.java').read_text()
ams = (base / 'core/system/am/BActivityManagerService.java').read_text()
assert 'config.processName.startsWith(config.packageName + ".")' in proxy_service
assert 'DaemonService.registrationBind(' in active_services
assert 'registrationReplyIf(intent, userId)' in ams
assert 'void onGuestBackground()' in ams
for event in ('reg_proc_main','reg_proc_persistent','reg_proc_other','reg_lease_bound',
              'reg_lease_timeout','reg_lease_released_reply','reg_lease_released_death',
              'bg_transition','bg_sample_15','bg_sample_90','bg_sample_300',
              'bg_main_live','bg_persistent_live','bg_other_live'):
    assert event in checks, event
assert '120, TimeUnit.SECONDS' in keeper
assert 'REGISTRATION_GRACE_MS = 60_000L' in dispatch
for client in ('gms_grace_cancel_start','gms_grace_cancel_stop','gms_grace_cancel_replaced',
               'gms_grace_skip_record','gms_grace_skip_started','gms_grace_skip_connected',
               'gms_conn_cb_ok','gms_conn_cb_fail'):
    assert client in checks, client
assert 'Cumulative dispatch/receive/NEW_TOKEN/grace_destroy' in checks
assert 'probeConnectivity' in (base / 'fake/service/IConnectivityManagerProxy.java').read_text()
assert 'probeAlarmSet' in (base / 'fake/service/IAlarmManagerProxy.java').read_text()
assert 'probeWakeLockAcquire' in (base / 'fake/service/IPowerManagerProxy.java').read_text()
print('1.3.60 registration lease source checks passed')

# 1.3.64 registration-lease gate probes and client trigger must stay wired.
daemon = (base / 'core/system/DaemonService.java').read_text()
aidl = (root / 'Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/am/IBActivityManagerService.aidl').read_text()
proxy_am = (base / 'fake/service/IActivityManagerProxy.java').read_text()
for event in ('reg_gate_bind_known_gms','reg_gate_bind_known_other','reg_gate_bind_unknown_gms',
              'reg_gate_bind_unresolved','reg_gate_bind_no_process','reg_gate_name_null',
              'reg_gate_daemon_absent','reg_gate_keeper_absent','reg_gate_daemon_destroyed',
              'reg_gate_keeper_closed','reg_gate_keeper_stopped','reg_gate_process_null',
              'reg_gate_client_caller_unknown','reg_gate_client_caller_not_main',
              'reg_gate_client_user_mismatch','reg_gate_client_name_invalid',
              'reg_gate_client_no_gms_process','reg_gate_client_fallback_process',
              'reg_gate_client_triggered'):
    assert event in checks, event
assert 'entry.event.name().startsWith("reg_gate_")' in checks
assert 'reg_gate_bind_unresolved' in active_services
assert 'registrationBindClient' in daemon and 'MuseProcesses.isMain(caller, caller.userId)' in daemon
assert 'findAnyProcessRecord' in daemon
assert 'void onRegistrationBind(int userId, String processName);' in aidl
assert aidl.rstrip().endswith('}')
assert aidl.index('void onGuestBackground();') < aidl.index('void onRegistrationBind')
assert 'void onRegistrationBind(int userId, String processName)' in ams
assert 'onRegistrationBind(userId,' in proxy_am
# Client trigger fires only after the server bindService call returned.
assert proxy_am.index('BlackBoxCore.getBActivityManager().bindService(') < proxy_am.index('onRegistrationBind(userId,')
assert proxy_am.index('onRegistrationBind(userId,') < proxy_am.index('Object result = method.invoke(who, args);')
# Keeper records gates before early return and falls back on null name.
assert keeper.index('reg_gate_process_null') < keeper.index('reg_proc_main')
assert 'process.processName != null ? process.processName : process.getPackageName()' in keeper
for client in ('gms_bind_keep_reject_init','gms_bind_keep_reject_config'):
    assert client in checks and client in proxy_service, client
print('1.3.64 registration gate source checks passed')

# 1.3.64 history retention + client trigger probes + action categories.
for event in ('reg_gate_bind_null_gms','reg_gate_bind_other_gms'):
    assert event in checks and event in active_services, event
assert 'intent.getAction() == null' in active_services
for client in ('reg_client_trigger_call','reg_client_trigger_ok',
               'reg_client_trigger_service_null','reg_client_trigger_remote_exception',
               'reg_client_trigger_runtime_exception'):
    assert client in checks and client in proxy_am, client
assert 'tag.startsWith("reg_client_")' in checks
bam = (base / 'fake/frameworks/BActivityManager.java').read_text()
assert 'public int onRegistrationBind(int userId, String processName)' in bam
assert 'catch (RemoteException failure)' in bam and 'catch (RuntimeException failure)' in bam
assert proxy_am.index('reg_client_trigger_call') < proxy_am.index('onRegistrationBind(userId,')
# Retention budgets: reg rows keep newest 40, persistent capped per stage
# across aliases and in total, daemon markers capped.
assert 'reg > 40' in checks and 'persistent > 40' in checks
assert 'capEvent(entries, entry.event, 4)' in checks
assert 'regEvent(e)' in checks
print('1.3.64 retention and trigger probe source checks passed')

# 1.3.65 started-service hold + registration exit-reason category.
exit_diag = (base / 'core/system/ExitDiagnostics.java').read_text()
for event in ('reg_hold_start_ok','reg_hold_start_failed','reg_hold_stopped',
              'reg_hold_stop_failed','reg_exit_self','reg_exit_signal',
              'reg_exit_low_memory','reg_exit_user','reg_exit_unknown'):
    assert event in checks, event
assert 'name.startsWith("reg_hold_")' in checks and 'name.startsWith("reg_exit_")' in checks
assert 'ACTION_REG_HOLD' in proxy_service and 'ACTION_REG_HOLD_STOP' in proxy_service
assert 'stopSelf(holdId)' in proxy_service and 'keepConfigValid' in proxy_service
assert 'gms_bind_hold_reject_init' in checks and 'gms_bind_hold_reject_config' in proxy_service
assert 'startHoldLocked()' in keeper and 'stopHoldLocked(0)' in keeper
assert 'ProxyService.ACTION_REG_HOLD' in keeper and 'ACTION_REG_HOLD_STOP' in keeper
assert 'context.stopService(' not in keeper.split('class RegLease')[1].split('guestBackground')[0]
assert 'ExitDiagnostics.registrationEnded(process)' in keeper
assert 'static void registrationEnded' in exit_diag and 'classifyRegistration' in exit_diag
assert 'REASON_EXIT_SELF' in exit_diag and 'REASON_LOW_MEMORY' in exit_diag
print('1.3.65 hold and exit-reason source checks passed')

# 1.3.66 foreground-service hold + exit details inside the reg budget.
for event in ('reg_hold_fgs_ok','reg_hold_fgs_failed','reg_hold_fgs_stopped',
              'reg_hold_fgs_stop_failed','reg_signal_9','reg_signal_other',
              'reg_signal_unknown','reg_importance_foreground',
              'reg_importance_cached','reg_importance_unknown',
              'reg_subreason_none','reg_subreason_too_many_empty',
              'reg_subreason_trim_empty','reg_subreason_unknown'):
    assert event in checks, event
assert 'name.startsWith("reg_signal_")' in checks
assert 'name.startsWith("reg_importance_")' in checks
assert 'name.startsWith("reg_subreason_")' in checks
assert 'gms_bind_hold_fgs_ok' in checks and 'gms_bind_hold_fgs_failed' in proxy_service
assert 'ACTION_REG_HOLD_FGS' in proxy_service and 'ACTION_REG_HOLD_FGS' in keeper
assert 'startForegroundService(' in keeper
# Slot must reach startForeground before validating the hold config.
assert proxy_service.index('startHoldForeground(intent)') < proxy_service.index('keepConfigValid(intent, true)')
assert 'FOREGROUND_SERVICE_TYPE_DATA_SYNC' in proxy_service
assert 'stopHoldForeground()' in proxy_service and 'STOP_FOREGROUND_REMOVE' in proxy_service
assert 'musespace_daemon_channel' in proxy_service and 'IMPORTANCE_MIN' in proxy_service
assert 'regSubreason(row)' in exit_diag and 'regImportance(row)' in exit_diag
assert 'Event.reg_signal_9' in exit_diag
manifest = (root / 'Bcore/src/main/AndroidManifest.xml').read_text()
assert 'FOREGROUND_SERVICE_DATA_SYNC' in manifest and 'dataSync' in manifest
print('1.3.66 foreground hold and exit-detail source checks passed')

# 1.3.67 guest AMS kill/restart interception. The visible FGS
# registration slot still died by SIGKILL on device, so explicit kill
# calls must be recorded (enum only, PUSH ring) and GMS-targeted or
# unscoped uid/pid calls swallowed instead of passing to the real AMS.
iam = (base / 'fake/service/IActivityManagerProxy.java').read_text()
for method in ('killBackgroundProcesses', 'restartPackage', 'forceStopPackage',
               'forceStopPackageAsUser', 'killPackageProcesses',
               'killApplicationProcess', 'killApplicationWithSystemException',
               'killUid', 'killPids', 'killProcessGroup',
               'killAllBackgroundProcesses', 'killProcessesBelowForeground'):
    assert f'@ProxyMethod("{method}")' in iam, method
for event in ('gms_kill_bg_processes', 'gms_kill_restart_package',
              'gms_kill_force_stop', 'gms_kill_uid', 'gms_kill_app_process',
              'gms_kill_app_system_exception', 'gms_kill_pids',
              'gms_kill_process_group', 'gms_kill_all_bg', 'gms_kill_below_fg',
              'gms_kill_package_processes', 'gms_kill_target_gms',
              'gms_kill_target_muse', 'gms_kill_target_other',
              'gms_kill_target_unknown', 'gms_kill_caller_gms',
              'gms_kill_caller_muse', 'gms_kill_caller_other',
              'gms_kill_swallowed', 'gms_kill_passed'):
    assert event in checks, event
assert 'tag.startsWith("gms_kill_")' in checks
assert 'boolean swallow = packageTarget ? targetGms : true;' in iam
assert 'method.getReturnType() == boolean.class ? Boolean.TRUE : null' in iam
assert 'return method.invoke(who, args);' in iam
# Server-side kill paths stay limited to uninstall/clear/stop/install
# and keep their container_kill records; onProcessDie must not kill.
assert process.count('.kill(NotificationChecks.Event.container_kill_') == 3
die = process[process.index('public void onProcessDie'):process.index('public ProcessRecord findProcessRecord')]
assert '.kill(' not in die and 'killProcess' not in die
print('1.3.67 kill-call interception source checks passed')

# 1.3.68 delayed registration unbind + guest GMS persistent flag.
# No AMS kill call appeared on device and the slot still died by
# SIGKILL right after the guest unbound, so the guest bind is held
# open for 90s and guest GMS presents FLAG_PERSISTENT (not SYSTEM).
delegate = (base / 'fake/delegate/ServiceConnectionDelegate.java').read_text()
assert 'REG_UNBIND_DELAY_MS = 90_000L' in delegate
assert 'public synchronized int delayUnbind(Runnable realUnbind)' in delegate
assert 'public synchronized boolean cancelDelayedUnbind()' in delegate
assert 'Client.reg_unbind_released' in delegate
assert 'Client.reg_unbind_failed' in delegate
for event in ('reg_unbind_delayed', 'reg_unbind_extended',
              'reg_unbind_released', 'reg_unbind_failed',
              'reg_unbind_rebind_cancelled'):
    assert event in checks, event
assert 'tag.startsWith("reg_unbind_")' in checks
assert 'releasing.isRegistration()' in iam
assert 'Client.reg_unbind_delayed' in iam
assert 'Client.reg_unbind_extended' in iam
assert 'Client.reg_unbind_rebind_cancelled' in iam
pm_compat = (base / 'core/system/pm/PackageManagerCompat.java').read_text()
assert 'ai.flags |= ApplicationInfo.FLAG_PERSISTENT;' in pm_compat
assert '"com.google.android.gms".equals(ai.packageName)' in pm_compat
assert 'ai.flags |= ApplicationInfo.FLAG_SYSTEM' not in pm_compat
print('1.3.68 delayed-unbind and persistent-flag source checks passed')

# 1.3.70 registration bind remapped into the :persistent slot.
# The fresh main-process slot died by SIGKILL ~130ms after bind on
# device even bound + FGS-held, so the stub must target persistent.
daemon = (base / 'core/system/DaemonService.java').read_text()
assert 'Event.reg_remap_persistent' in active_services
assert 'Event.reg_remap_fallback_main' in active_services
assert '"com.google.android.gms:persistent"' in active_services
assert 'registration && "com.google.android.gms".equals(bindProcessName)' in active_services
assert 'registrationBind(\n                    userId, bindProcessName, processRecord)' in active_services
assert 'Event.reg_remap_client_persistent' in daemon
for event in ('reg_remap_persistent', 'reg_remap_fallback_main',
              'reg_remap_client_persistent'):
    assert event in checks, event
assert 'name.startsWith("reg_remap_")' in checks
print('1.3.70 persistent-slot registration remap source checks passed')

# 1.3.75: double-lease fix only, on the .70 baseline. Client trigger must
# never lease the GMS main-process slot; main-name reports lease the
# :persistent slot only, and the any-process fallback drops main records.
assert 'never lease the GMS main-process slot' in daemon
assert 'gms.equals(process.processName)) process = null' in daemon
assert 'if (process == null && !gms.equals(processName))' in daemon
print('1.3.75 double-lease fix source checks passed')


# 1.3.76: connectivity rewrite only, on the .75 baseline. No wakelock
# pass-through, no checkin probes, no reply wrapper, no name flip.
conn = (base / 'fake/service/IConnectivityManagerProxy.java').read_text()
assert 'rewriteCallingPackage(args)' in conn and 'wrapCallback(args)' in conn
assert 'unwrapCallback(args)' in conn
assert 'probeConnArrival' in conn and 'probeConnRewrite' in conn
for event in ('gms_conn_cb_rewrite', 'gms_conn_cb_arrival'):
    assert event in checks, event
assert 'tag.startsWith("gms_conn_")' in checks
print('1.3.76 connectivity-only source checks passed')


# 1.3.77: GMS wakelock pass-through only, on the .76 baseline. No
# alarm pass-through/probes, no checkin probes, no reply wrapper,
# no name flip.
power = (base / 'fake/service/IPowerManagerProxy.java').read_text()
assert 'passWakeLock(who, method, args, true)' in power
assert 'passWakeLock(who, method, args, false)' in power
assert '"com.google.android.gms".equals(BActivityThread.getAppPackageName())' in power
assert 'BlackBoxCore.getHostPkg()' in power
for event in ('gms_wake_pass', 'gms_wake_swallowed'):
    assert event in checks, event
assert 'tag.startsWith("gms_wake_")' in checks
print('1.3.77 wakelock-only source checks passed')

# 1.3.78: checkin/MCS/GSF + swallowed-alarm probes only, on the .77
# baseline. Pure observation: no behaviour change, no alarm
# pass-through, no reply wrapper, no name flip.
alarm = (base / 'fake/service/IAlarmManagerProxy.java').read_text()
assert 'probeAlarmCategory(args)' in alarm
assert 'return 0;' in alarm
iam78 = (base / 'fake/service/IActivityManagerProxy.java').read_text()
assert iam78.count('probeGmsService(') == 3
assert 'intent.getAction(), true, false' in iam78
assert 'intent.getAction(), false, true' in iam78
for event in ('gms_alarm_wakeup', 'gms_alarm_interval_none',
              'gms_alarm_interval_short', 'gms_alarm_interval_long',
              'gms_svc_checkin_bind', 'gms_svc_checkin_start',
              'gms_svc_mcs_bind', 'gms_svc_mcs_start',
              'gms_svc_gsf_bind', 'gms_svc_gsf_start',
              'gms_svc_blocked_bind'):
    assert event in checks, event
assert 'tag.startsWith("gms_alarm_")' in checks
assert 'tag.startsWith("gms_svc_")' in checks
assert 'tag.startsWith("gms_svc_")' in checks  # .79 routing fallback
print('1.3.78 checkin/MCS/alarm probe-only source checks passed')

# 1.3.79: blocked-bind identification only, on the .78 baseline.
# Bloat filter lists wearable/nearby/wallet/etc + vending only;
# checkin/mcs/gcm/iid are not listed, so no service is unblocked.
# Probe leak fixed: svc probes run in the caller process, so the
# old provider gate dropped non-blocked checkin/MCS probes.
gmscore = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/core/GmsCore.java').read_text()
for sub in ('.wearable.', '.nearby.', '.wallet.', '.clearcut.', '.feedback.'):
    assert sub in gmscore, sub
for sub in ('checkin', '.mcs.', '.gcm.', '.iid.'):
    assert sub not in gmscore, sub
for event in ('gms_svc_blocked_checkin', 'gms_svc_blocked_mcs',
              'gms_svc_blocked_gsf', 'gms_svc_blocked_other',
              'gms_svc_blocked_unknown',
              'gms_svc_caller_muse', 'gms_svc_caller_gms',
              'gms_svc_caller_other',
              'gms_svc_pkg_gms', 'gms_svc_pkg_gsf',
              'gms_svc_pkg_muse', 'gms_svc_pkg_other',
              'gms_svc_action_register', 'gms_svc_action_checkin',
              'gms_svc_action_mcs', 'gms_svc_action_other',
              'gms_svc_action_unknown'):
    assert event in checks, event
assert 'providerProcess == 0 && clientProcess == 0 && otherProcess == 0' in checks
assert 'c.contains(".gcm.")' in checks
assert 'cloudmessaging' in checks
print('1.3.79 blocked-bind identification source checks passed')

# 1.3.80: GSF/checkin provider + broadcast probes only, on .79.
# GetContentProvider routes gsf/gms authorities to the host
# provider; observe outcome categories and checkin/MCS
# broadcast sends. No active checkin trigger, no behaviour change.
iam = (base / 'fake/service/IActivityManagerProxy.java').read_text()
for event in ('gms_gsf_provider_ok', 'gms_gsf_provider_null',
              'gms_gsf_provider_denied', 'gms_gsf_provider_guest',
              'gms_gms_provider_ok', 'gms_gms_provider_null',
              'gms_gms_provider_denied',
              'gms_bc_checkin_send', 'gms_bc_mcs_send',
              'gms_bc_gtalk_send'):
    assert event in checks, event
assert 'probeGsfProvider' in checks and 'probeGsfProvider' in iam
assert 'probeCheckinBroadcast' in checks and 'probeCheckinBroadcast' in iam
assert 'tag.startsWith("gms_gsf_")' in checks
assert 'tag.startsWith("gms_bc_")' in checks
print('1.3.80 GSF/checkin probe-only source checks passed')

# 1.3.81: registration request field-category probes only,
# on .80. Presence/category enums from the bind intent
# extras and the original calling-package argument; the
# sender value is never read and no binder is wrapped.
for event in ('reg_req_extras_none', 'reg_req_extras_some',
              'reg_req_sender_present', 'reg_req_sender_absent',
              'reg_req_app_present', 'reg_req_app_absent',
              'reg_req_subtype_present', 'reg_req_subtype_absent',
              'reg_req_extrapkg_muse', 'reg_req_extrapkg_host',
              'reg_req_extrapkg_absent',
              'reg_req_intentpkg_gms', 'reg_req_intentpkg_absent',
              'reg_req_caller_muse', 'reg_req_caller_host',
              'reg_req_caller_absent'):
    assert event in checks, event
assert 'probeRegistrationRequest' in checks and 'probeRegistrationRequest' in iam
assert 'extras.keySet()' in iam
assert 'tag.startsWith("reg_req_")' in checks
assert 'gms_svc_rule_vending' in checks and 'blockedRule' in checks
assert 'event == Client.notify_cancel_started' in checks
print('1.3.81 registration request category source checks passed')

# 1.3.84: reg_req zero on device was PUSH-ring eviction by
# alarm/wakelock churn, not a routing drop. Registration
# events get their own REG ring, churn is deduped, and the
# probe records hit/miss. Routing completeness: every
# gms_/reg_/registration_ Client enum must match a prefix
# handled in client() (provider, caller-fallback, or REG),
# extracted from the real source, not a stub.
import re
assert 'reg_req_probe_hit' in checks and 'reg_req_probe_miss' in checks
assert 'client(Client.reg_req_probe_hit)' in checks
assert 'Ring.REG' in checks and 'notification-reg-v1' in checks
assert 'readRing(ctx,Ring.REG)' in checks
assert 'event == Client.gms_alarm_interval_none' in checks
assert 'event == Client.gms_wake_pass' in checks
client_body = checks[checks.index('public static void client(Client event)'):]
prefixes = set(re.findall(r'tag\.startsWith\("([a-z_]+)"\)', client_body))
enum_body = checks[checks.index('public enum Client'):]
enum_body = enum_body[:enum_body.index('\n    }')]
names = re.findall(r'^\s+((?:gms|reg|registration)_[a-z0-9_]+)[,\s]', enum_body, re.M)
names = sorted(set(names))
assert len(names) > 70, len(names)
unrouted = [n for n in names if not any(n.startswith(p) for p in prefixes)]
assert not unrouted, unrouted
# Eviction simulation with the real ring assignment: churn
# goes to PUSH, reg_req to REG, so 500 churn rows cannot
# evict registration evidence.
def ring_of(tag):
    if tag.startswith('back_'): return 'BACK'
    if tag.startswith(('push_', 'notify_', 'registration_reply_')): return 'DELIVERY'
    if tag.startswith(('registration_', 'reg_client_', 'reg_unbind_', 'reg_req_', 'reg_msg_', 'gms_net_', 'reg_id_', 'reg_onbind_', 'reg_reply_', 'reg_fcm_', 'reg_auth_', 'reg_result_', 'reg_identity_')): return 'REG'
    return 'PUSH'
rings = {'PUSH': [], 'REG': []}
for i in range(500):
    rings[ring_of('gms_alarm_interval_none')].append(i)
    rings['PUSH'] = rings['PUSH'][-128:]
rings[ring_of('reg_req_probe_hit')].append('hit')
rings[ring_of('reg_req_sender_present')].append('sender')
assert rings['REG'] == ['hit', 'sender']
print('1.3.82 reg probe ring/routing source checks passed')

# 1.3.84: DNS category probe + messenger descriptor category.
# IDnsResolverProxy previously never injected (getWho null);
# now pass-through only, no fallback rewriting. Messenger
# message contents have no hook point without a wrapper.
dns = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IDnsResolverProxy.java').read_text()
assert 'probeDns' in dns and 'getAddrInfo' in dns
assert 'createFallbackDnsResult' not in dns
assert 'gms_net_dns_iid' in checks and 'probeDns' in checks
assert 'reg_msg_descriptor_messenger' in checks
assert 'probeMessengerDescriptor' in checks
delegate = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/ServiceConnectionDelegate.java').read_text()
assert 'probeMessengerDescriptor' in delegate
assert 'tag.startsWith("gms_net_")' in checks
assert 'tag.startsWith("reg_msg_")' in checks
print('1.3.84 dns/descriptor probe source checks passed')

# 1.3.84: identity-view consistency + DNS positive control.
# getPackageUid rewrites an installed guest package to the host
# package and asks the host PMS, so GMS can see host UID for the
# Muse package while creator UID is the guest BUid.
assert 'reg_id_creator_pkg_muse' in checks and 'reg_id_match_no' in checks
assert 'probeIdentityCreatorPkg' in checks and 'probeIdentityPackageUid' in checks
assert 'probeIdentityBinder' in checks and 'probeOnBindError' in checks
assert 'tag.startsWith("reg_id_")' in checks
assert 'tag.startsWith("reg_onbind_")' in checks
iam84 = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IActivityManagerProxy.java').read_text()
assert 'probeIdentityCreatorPkg' in iam84 and 'probeIdentityCreatorUid' in iam84
assert 'probeIdentityBinder' in iam84
ipm = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IPackageManagerProxy.java').read_text()
assert 'probeIdentityPackageUid' in ipm and 'probeIdentityPackagesForUid' in ipm
assert 'gms_net_dns_control' in checks and 'gms_net_dns_final_ok' in checks
assert 'outcome(result)' in dns and 'result != null' not in dns
disp = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/app/dispatcher/AppServiceDispatcher.java').read_text()
assert 'probeOnBindError' in disp
daemon = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/core/system/DaemonService.java').read_text()
assert 'reg_lease_declared_main' in daemon and 'reg_lease_declared_main' in checks
print('1.3.84 identity/dns-control probe source checks passed')

# 1.3.88: getPackageUid returns guest appId for installed guest
# packages (same view as creator UID), host/uninstalled unchanged.
assert 'reg_id_pkguid_fix_applied' in checks
assert 'probeIdentityPackageUidFix' in ipm
assert 'isInstalled(argPkg, BlackBoxCore.getUserId())' in ipm
assert 'return ai.uid' in ipm
print('1.3.88 identity fix source checks passed')

# 1.3.88: safe registration binder wrapper, thinnest form.
assert 'reg_reply_transact_in' in checks and 'reg_reply_oneway' in checks
assert 'tag.startsWith("reg_reply_")' in checks
assert 'wrapRegistrationBinder' in disp
assert 'delegate.transact(code, data, reply, flags)' in disp
assert 'mRegistrationWrappers' in disp
print('1.3.88 safe wrapper source checks passed')

# 1.3.88: Codex logcat probes: FCM availability branch,
# AUTHENTICATION_FAILED result category, identity read paths.
assert 'reg_fcm_avail_ok' in checks and 'probeFcmAvailability' in checks
assert 'reg_auth_failed' in checks and 'AUTHENTICATION_FAILED' in checks
assert 'reg_identity_gsf_query' in checks and 'probeIdentityProvider' in checks
assert 'reg_identity_settings_android_id' in checks
assert 'reg_identity_checkin_start' in checks
assert 'tag.startsWith("reg_identity_")' in checks
assert 'tag.startsWith("reg_fcm_")' in checks
assert 'probeFcmAvailability' in ipm
cps = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/ContentProviderStub.java').read_text()
sps = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/SystemProviderStub.java').read_text()
assert 'probeIdentityProvider' in cps and 'probeIdentityProvider' in sps
print('1.3.88 codex logcat probe source checks passed')

# 1.3.89: vending signature presentation fix. The fake
# PackageInfo had no signatures; host real info is presented,
# vending app info comes from host, checkSignatures answers
# the vending/gms pair, bloat filter unchanged.
assert 'reg_vending_pkg_host' in checks and 'probeVendingPresentation' in checks
assert 'reg_checksig_match' in checks
assert 'tag.startsWith("reg_vending_")' in checks
assert 'probeVendingPresentation' in ipm
assert 'GET_SIGNING_CERTIFICATES' in ipm
assert 'SIGNATURE_MATCH' in ipm and 'checkSignatures' in ipm
print('1.3.89 vending signature source checks passed')

# 1.3.90: GSF provider guest routing. Guest GSF installed per
# profile; host-forced GServices identity mismatched guest
# checkin state (c2dm -19). Guest route, host fallback only.
iam = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IActivityManagerProxy.java').read_text()
assert 'reg_gsf_route_guest' in checks and 'probeGsfRoute' in checks
assert 'tag.startsWith("reg_gsf_")' in checks
assert 'probeGsfRoute(0)' in iam and 'probeGsfRoute(1)' in iam
assert 'contains("com.google.android.gsf")\n                        || auth.equals' not in iam
print('1.3.90 gsf guest routing source checks passed')

# 1.3.91: one-time guest GMS/GSF identity reset + probe
# visibility. Marker per profile, clearPackage only for
# gms/gsf, unidentified gsf-route probes write P999.
reset = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/GmsIdentityReset.java').read_text()
assert 'gms-identity-reset-v91-' in reset
assert '"com.google.android.gms"' in reset and '"com.google.android.gsf"' in reset
assert 'com.facebook.aura' not in reset
assert 'clearPackage' in reset and 'probeGmsReset' in reset
assert 'reg_gms_reset_done' in checks and 'reg_gsf_route_same_process' in checks
assert 'writeReg(event, 999)' in checks
loader = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/BlackBoxLoader.kt').read_text()
assert 'GmsIdentityReset.runOnceAsync()' in loader and 'isMainProcess' in loader
assert 'probeGsfRoute(sameProcess ? 3 : 1)' in iam
print('1.3.91 gms identity reset source checks passed')

# 1.3.92: checkin trigger chain. Alarm set was swallowed for
# every guest although PendingIntents are proxied back into
# the guest; forward guest GMS/GSF alarms only. Diagnostics
# export starts with a checkin summary (no logcat needed).
alarm = (base / 'fake/service/IAlarmManagerProxy.java').read_text()
assert 'probeCheckinTrigger(0)' in alarm and 'probeCheckinTrigger(2)' in alarm
assert '"com.google.android.gms".equals(caller)' in alarm
assert 'replaceFirstAppPkg(args)' in alarm
assert 'method.invoke(who, args)' in alarm
job = (base / 'fake/service/IJobServiceProxy.java').read_text()
assert 'checkinJob' in job and 'probeCheckinTrigger(3)' in job
for event in ('reg_checkin_alarm_forward','reg_checkin_alarm_fail',
              'reg_checkin_alarm_swallowed_other','reg_checkin_job_schedule',
              'reg_checkin_job_blocked','reg_checkin_job_fail',
              'reg_checkin_alarm_fired','reg_checkin_job_run'):
    assert event in checks, event
assert 'tag.startsWith("reg_checkin_")' in checks
assert 'Checkin summary 24h ring counts' in checks
assert 'checkinSummary(context)' in checks
assert '+ render(context,true) + guestReport(context)' in checks
for label in ('alarm forward/fail/swallowed_other/fired/fired_other',
              'job schedule/blocked/fail/run','svc checkin bind/start blocked',
              'gsf route guest/host_fallback/null/same_process',
              'gms_reset done/fail/skip','auth_failed = ',
              'net dns iid/fcm/mcs/google/other','token state unknown unless NEW_TOKEN'):
    assert label in checks, label
receiver = (base / 'proxy/ProxyBroadcastReceiver.java').read_text()
assert 'probeCheckinTrigger(checkin ? 6 : 8)' in receiver
proxy_job = (base / 'proxy/ProxyJobService.java').read_text()
assert 'probeCheckinTrigger(7)' in proxy_job
print('1.3.92 checkin trigger + diagnostics summary source checks passed')

# 1.3.93: precise target categories on the .92 baseline. Probe
# only: alarm forward range, lease, channel, grace untouched.
for event in ('reg_alarm_fwd_checkin','reg_alarm_fwd_mcs',
              'reg_alarm_fwd_other','reg_alarm_fwd_unknown',
              'reg_alarm_delay_due','reg_alarm_delay_lt1m',
              'reg_alarm_delay_1_10m','reg_alarm_delay_10_60m',
              'reg_alarm_delay_gt60m','reg_alarm_delay_unknown',
              'reg_alarm_svc_fired_checkin','reg_alarm_svc_fired_mcs',
              'reg_alarm_svc_fired_other','reg_alarm_svc_fired_unknown',
              'reg_alarm_bc_fired_checkin','reg_alarm_bc_fired_mcs',
              'reg_alarm_bc_fired_other','reg_alarm_bc_fired_unknown',
              'reg_job_sched_checkin','reg_job_sched_mcs',
              'reg_job_sched_other','reg_job_sched_unknown',
              'reg_job_run_checkin','reg_job_run_mcs',
              'reg_job_run_other','reg_job_run_unknown'):
    assert event in checks, event
# Routing self-check: new prefixes must reach the REG ring and
# the unidentified-process fallback, not be dropped by client().
assert checks.count('tag.startsWith("reg_alarm_")') >= 3
assert checks.count('tag.startsWith("reg_job_")') >= 3
assert 'probeCategory' in checks and 'writeReg(event, 998)' in checks
for label in ('alarm fwd cat checkin/mcs/other/unknown',
              'delay due/<1m/1-10m/10-60m/>60m/unknown',
              'alarm fired svc cat checkin/mcs/other/unknown',
              'job sched cat checkin/mcs/other/unknown'):
    assert label in checks, label
assert 'probeAlarmForward(args)' in alarm
proxy_service93 = (base / 'proxy/ProxyService.java').read_text()
assert 'probeAlarmServiceFired' in proxy_service93
assert 'probeAlarmBroadcastFired(a, c)' in receiver
assert 'probeJobScheduled' in job
assert 'probeJobRun(cls)' in proxy_job
print('1.3.93 precise category probe source checks passed')

# 1.3.95: persistent cumulative checkin counters + PI
# creation-time classification. Probe only.
for event in ('reg_pi_create_bc_checkin','reg_pi_create_svc_checkin',
              'reg_pi_create_act_checkin','reg_pi_create_act_unknown'):
    assert event in checks, event
assert checks.count('tag.startsWith("reg_pi_")') >= 3
assert 'checkin-counters-v1' in checks
assert 'bumpCumulative(CC_SVC_FIRED' in checks
assert 'bumpCumulative(CC_BC_FIRED' in checks
assert 'bumpCumulative(CC_JOB_RUN' in checks
assert 'probePendingIntentCreate' in checks
assert 'cumulative checkin counters since' in checks
assert 'cum pi create bc/svc/act cat' in checks
am = (base / 'fake/service/IActivityManagerProxy.java').read_text()
assert 'probePendingIntentCreate(type,' in am
print('1.3.95 cumulative counters + PI creation source checks passed')

# 1.3.96: active guest checkin trigger. Behaviour change is
# only the throttled android.server.checkin.CHECKIN broadcast.
for event in ('reg_checkin_trigger_sent','reg_checkin_trigger_fail',
              'reg_checkin_trigger_skip'):
    assert event in checks, event
assert 'CC_TRIGGER_SENT=30' in checks
assert 'cum checkin trigger sent/fail/skip' in checks
trigger = (base / 'core/system/notification/GmsCheckinTrigger.java').read_text()
assert 'android.server.checkin.CHECKIN' in trigger
assert 'checkin-trigger-v1920-' in trigger
assert 'probeCheckinTriggerResult(0)' in trigger
loader = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/BlackBoxLoader.kt').read_text()
assert 'GmsCheckinTrigger.runOnceAsync()' in loader
assert 'isMainProcess' in loader
print('1.3.96 active checkin trigger source checks passed')

# 1.3.98: trigger failure reasons + freeze probes.
for event in ('reg_checkin_trigger_fail_no_receiver',
              'reg_checkin_trigger_fail_process_not_up',
              'reg_checkin_trigger_fail_shadow_null',
              'reg_checkin_trigger_fail_exception',
              'reg_checkin_trigger_fail_remote_exception',
              'reg_checkin_trigger_thread_start',
              'reg_checkin_trigger_thread_done',
              'reg_checkin_heartbeat_ok','reg_checkin_heartbeat_slow'):
    assert event in checks, event
assert 'CC_COUNT=108' in checks
assert 'cum trigger fail reason no_receiver/process_not_up/' in checks
assert 'probeCheckinTriggerFail(failReason)' in trigger
assert 'tryExplicit' in trigger
assert 'MATCH_DISABLED_COMPONENTS' in trigger
assert 'probeMainHeartbeat' in trigger
assert 'reg_checkin_trigger_explicit_sent' in checks
assert 'CheckinService$TriggerReceiver' in trigger
assert 'SECRET_CODE' in trigger
print('1.3.98 trigger failure reasons + freeze probe source checks passed')

# 1.3.99: guest/host GMS component inventory in diagnostics.
inventory = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/GmsComponentInventory.java').read_text()
assert 'Guest GMS/GSF component inventory' in inventory
for kw in ('"checkin"', '"gcm"', '"c2dm"', '"fcm"', '"iid"'):
    assert kw in inventory, kw
assert 'MAX_HITS_PER_PACKAGE' in inventory
assert 'truncated, showing' in inventory
assert 'splitSourceDirs' in inventory
assert 'getBPackageManager().getService()' in inventory
assert 'pms_unavailable' in inventory
assert 'GmsComponentInventory.report(context)' in checks
print('1.3.99 component inventory source checks passed')

# 1.4.1: trigger/inventory must query the daemon over binder,
# not the main-process empty PMS/process singletons.
assert 'getBPackageManager().getService()' in trigger
assert 'BPackageManagerService.get()' not in trigger.replace(
    'BPackageManagerService.get() / BProcessManagerService', '')
assert 'getRunningAppProcesses' in trigger
assert 'findProcessRecord' not in trigger
print('1.4.1 daemon binder query source checks passed')

# 1.4.1: dynamic re-broadcast loop guard + daemon/wait probes.
pbr = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyBroadcastReceiver.java').read_text()
assert '_B_|_dynamic_sent_' in pbr and 'probeBroadcastLoopGuard' in pbr
assert 'CC_DAEMON_DEAD=40' in checks and 'probeDaemonDead' in checks
assert 'probeTriggerWait' in checks
print('1.4.1 loop guard + daemon probe source checks passed')

# 1.4.2: bounded daemon inventory (GMS full PackageInfo reply
# parcel too large -> DeadObjectException, daemon alive) +
# throttle: sent=30m cooldown, 6h only on observed svc
# checkin activity, old v96 marker ignored, skip reasons split.
aidl = (root / 'Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/pm/IBPackageManagerService.aidl').read_text()
assert 'getComponentInventory' in aidl
pms_svc = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/BPackageManagerService.java').read_text()
assert 'public String getComponentInventory' in pms_svc
assert 'getComponentInventory(pkg, userId)' in inventory
assert 'parcel_too_large binder_alive' in inventory
assert 'probeInventoryParcelTooLarge' in checks
assert 'CC_COUNT=108' in checks
assert 'checkin-trigger-v1920-' in trigger
assert 'COOLDOWN_MS = 30L' in trigger and 'ACTIVITY_MS = 6L' in trigger
assert 'svcCheckinActivityCount' in trigger and 'svcCheckinActivityCount' in checks
assert 'probeTriggerSkipReason(true)' in trigger
assert 'probeTriggerSkipReason(false)' in trigger
print('1.4.2 bounded inventory + throttle source checks passed')

# 1.4.3: Spaces switcher names must not depend on lazy
# fragment creation (unvisited pages read userID=0 ->
# Remark0 for all), and checkin completion-layer probes
# record categories only, never values/cursor contents.
frag = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/apps/AppsFragment.kt').read_text()
assert 'get() = arguments?.getInt("userID", field) ?: field' in frag
main_act = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/MainActivity.kt').read_text()
assert 'updateUserRemark(currentUser)' in main_act
stub = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/ContentProviderStub.java').read_text()
assert 'probeGservicesProvider' in stub and 'gservicesKeyCategory' in stub
assert 'CC_GSF_QUERY=50' in checks and 'CC_DNS_CHECKIN_HOST=63' in checks
assert 'probeGservicesProvider' in checks
assert 'cum gservices op query/write/call' in checks
print('1.4.3 space names + completion probes source checks passed')

# 1.4.4: SecretCode explicit trigger runs before implicit
# (not only as fallback), counted apart; old 6h markers
# ignored via new prefix; android_id presence categories
# only; cumulative gsf route positive control.
assert 'trySecretCode(context, userId)' in trigger
assert 'probeSecretCodeTrigger(secretSent)' in trigger
assert 'CheckinServiceSecretCodeReceiver' in trigger
assert 'android_secret_code://2432546' in trigger
assert 'CC_SECRET_SENT=64' in checks and 'CC_COUNT=108' in checks
assert 'probeAndroidIdPresence' in checks
assert 'cum secret_code sent/fail' in checks
sys_stub = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/SystemProviderStub.java').read_text()
assert 'argsContainAndroidId' in sys_stub
assert 'probeAndroidIdPresence(kind)' in sys_stub
print('1.4.4 secret code + identity probe source checks passed')
assert 'shadow.setComponent' in trigger and 'ProxyBroadcastReceiver' in trigger
print('1.4.4 shadow explicit proxy component check passed')

# 1.4.6: carrier shadow action rewritten off the protected
# SECRET_CODE action; secret fail split by reason; marker
# prefix rotated so 1.4.5 markers do not block the retry.
assert '".stub_receiver"' in trigger
assert 'catch (SecurityException e)' in trigger
assert 'probeSecretCodeFailReason(failReason)' in trigger
assert 'checkin-trigger-v1920-' in trigger
assert 'CC_SECRET_FAIL_SECURITY=76' in checks
assert 'cum secret_code fail reason' in checks
print('1.4.6 secret carrier + fail reason source checks passed')

# 1.4.7: SecretCode delivery-chain stage probes + implicit
# control; marker prefix rotated for immediate retry.
assert 'probeCheckinDelivery' in checks
assert 'CC_SECRET_CARRIER=78' in checks
assert 'CC_IMPLICIT_DAEMON_QUEUED=88' in checks
assert 'cum secret delivery carrier' in checks
assert 'checkin-trigger-v1920-' in trigger
proxy_src = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyBroadcastReceiver.java').read_text()
assert 'probeCheckinDelivery(a, c, 0)' in proxy_src
ams_src = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/BActivityManagerService.java').read_text()
assert ams_src.count('probeCheckinDelivery') >= 4
bat_src = (root / 'Bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java').read_text()
assert bat_src.count('probeCheckinDelivery') >= 5
print('1.4.7 secret delivery probe source checks passed')

# 1.4.7: presence restore A/B, default on, toggle + probe.
loader_src = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/BlackBoxLoader.kt').read_text()
assert 'markPresenceSurfaceVisible' in loader_src
assert 'musespace_presence' in loader_src
assert 'probePresence(0)' in loader_src and 'probePresence(1)' in loader_src
assert 'CC_PRESENCE_APPLIED=92' in checks
assert 'cum presence applied/failed/skipped_off' in checks
assert 'presence_enable' in (root / 'app/src/main/res/xml/setting.xml').read_text()
print('1.4.7 presence A/B source checks passed')

# 1.4.8: presence flexible reflection + dex scan + fail
# reason split; marker prefix rotated.
assert 'probePresenceFail' in checks and 'probePresenceScan' in checks
assert 'CC_PRESENCE_FAIL_CNF=95' in checks
assert 'cum presence fail reason' in checks
assert 'scanPresenceCandidates' in loader_src
assert 'tryPresenceOn' in loader_src
assert 'checkin-trigger-v1920-' in trigger
print('1.4.8 presence flexible reflection source checks passed')

# 1.4.9: presence candidate names recorded to diagnostics
# (record-only; no blind call), deduped single file.
assert 'recordPresenceCandidates' in checks
assert 'presence-candidates-v1' in checks
assert 'Presence candidates' in checks
assert 'presenceCandidateReport' in loader_src
assert 'describePresenceCandidate' in loader_src
print('1.4.9 presence candidate recording source checks passed')

# 1.5.0: budgeted candidate report + fitted export so
# diagnostics can never fail with too_large again.
assert 'budgeted=1' in loader_src and 'details_omitted=' in loader_src
assert 'methods.take(12)' in loader_src
assert 'candidate report truncated for export' in checks
assert 'presenceCandidateCount' in checks
sync_src = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/DiagnosticSync.kt').read_text()
assert 'fitReport' in sync_src
assert 'diagnostics truncated to fit export limit' in sync_src
assert 'MAX_REPORT_BYTES = 192 * 1024' in sync_src
print('1.5.0 budgeted candidates + fitted export source checks passed')

# 1.5.1: full-coverage background scan + coverage stats
# + keep the report with the most candidates.
assert 'musespace-presence-scan' in loader_src
assert 'scanPresenceAsync' in loader_src
assert 'deadline_hit=' in loader_src and 'dex_err=' in loader_src
assert 'found.size >= 120' in loader_src
assert 'existingCount > newCount' in checks
print('1.5.1 scan coverage + retention source checks passed')

# 1.5.2: widened class filter + dex method-table scan.
assert 'scanDexMethods' in loader_src
assert 'parseDexBytes' in loader_src
assert 'method_scan sources=' in loader_src
assert 'dex_null=' in loader_src
assert 'statsUpgrade' in checks
print('1.5.2 widened search + method scan source checks passed')

# 1.5.3: dex string-pool scan for presence clues.
assert 'string_scan strings_total=' in loader_src
assert 'containsAscii' in loader_src
print('1.5.3 string pool scan source checks passed')

# 1.5.4: xref scan for presence_surface references.
assert 'xref_scan targets=keepalive+presence_surface' in loader_src
assert 'tryXrefMethod' in loader_src
print('1.5.4 xref scan source checks passed')

# 1.5.5: invoke listing + xref class describe.
assert 'class_describe classes=' in loader_src
assert 'methodInvokes' in loader_src
print('1.5.5 invoke+describe source checks passed')

# 1.5.6: keepalive string+xref expansion, gateway package list.
assert 'package_scan gateway_classes=' in loader_src
assert 'containsAscii(off, end, "keepalive")' in loader_src
print('1.5.6 keepalive expansion source checks passed')

# 1.5.7: filter at collection time so gateway Json/serializer
# classes cannot consume the 200-class cap or 4000-byte section.
package_collection = loader_src.split('if (packageClasses.size < 200) {', 1)[1].split(
    'val dumpClass =', 1)[0]
assert '"Lcom/facebook/aura/gateway/connection/"' in package_collection
assert '"Lcom/facebook/aura/gateway/HatchGateway"' in package_collection
assert '"Lcom/facebook/aura/gateway/"' not in package_collection
assert '||' in package_collection and 'packageClasses.add(desc)' in package_collection
assert 'pBytes + lb > 4000' in loader_src and 'pkg lines omitted=' in loader_src
gateway_marker = 'filtered=connection+HatchGateway'
package_section = loader_src.split('psb.append("package_scan gateway_classes=")', 1)[1].split(
    'return Triple', 1)[0]
assert gateway_marker in package_section

# Explicit clue classes are first, independent of xref discovery;
# existing xref classes and parameter types still join the same set.
describe = loader_src.split('private fun describeXrefClasses(', 1)[1].split(
    'private val xrefDropped', 1)[0]
for name in ('com.facebook.aura.gateway.HatchGatewayConnection',
             r'com.facebook.aura.gateway.HatchGatewayConnection\$GatewayConnectionEngineHost',
             'X.701', 'X.6zu'):
    assert describe.index('"' + name + '"') < describe.index('for (cand in xrefCandidates)'), name
assert 'linkedSetOf(' in describe and 'names.add(cand.className)' in describe
assert 'for (param in cand.params)' in describe and 'names.add(param.removePrefix("L")' in describe
assert 'loader.loadClass(name)' in describe
for category in ('is ClassNotFoundException -> "cnf"', 'is NoClassDefFoundError -> "ncdf"',
                 'is LinkageError -> "linkage"', 'else -> "other"'):
    assert category in describe, category
assert '" load_fail " +' in describe and 'category + "\\n"' in describe
assert 'clazz.declaredFields' in describe and 'clazz.declaredMethods' in describe
assert 'bytes + lb > byteBudget - 128' in describe and 'describe lines omitted=' in describe
for operation in ('.invoke(', '.newInstance(', '.get(null)', 'Class.forName(', '.isAccessible ='):
    assert operation not in describe, operation

# Existing 1.5.6 reports already have both section names. The new
# marker must bypass both candidate-count and scan-completeness guards.
retention = checks.split('public static void recordPresenceCandidates(', 1)[1].split(
    'private static int presenceCandidateCount(', 1)[0]
upgrade = retention.split('boolean gatewayUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{gateway_marker}")' in upgrade
assert f'!existing.contains("{gateway_marker}")' in upgrade
method_upgrade = retention.split('boolean methodUpgrade =', 1)[1].split(';', 1)[0]
assert '|| gatewayUpgrade' in method_upgrade
string_guard = retention.split('if (existingStringComplete', 1)[1].split('return;', 1)[0]
assert '&& !gatewayUpgrade' in string_guard
assert 'checkin-trigger-v156-' not in trigger
print('1.5.7 filtered gateway collection, explicit describe + retention source checks passed')


# 1.5.8: exact gateway method bodies are a separate diagnostic collection,
# independent of keepalive/presence xrefs and never fed to presence reflection.
dump_marker = 'method_dump gateway_entry_v1'
gateway = loader_src.split('private val gatewayDumpClass =', 1)[1].split(
    '// 1.5.5: describe xref classes', 1)[0]
assert '"Lcom/facebook/aura/gateway/HatchGatewayConnection;"' in gateway
expected_dump_targets = {
    'A01(LX/4ue;)Lcom/facebook/aura/gateway/HatchGatewayConnection;': 'true',
    'A02(Lcom/facebook/aura/gateway/HatchGatewayConnection;)Lcom/facebook/aura/gateway/connection/ConnectionEngine;': 'true',
    'A0B(LX/6z2;Lcom/facebook/aura/gateway/HatchGatewayConnection;Ljava/lang/String;Z)Z': 'true',
    'A0Y(Ljava/lang/String;)V': 'false',
    'A0Z(Ljava/lang/String;)V': 'false',
    'A0a(Ljava/lang/String;)V': 'false',
    'A0e(Ljava/lang/String;)Z': 'false',
}
actual_dump_targets = dict(re.findall(r'"(A[^"\n]+)" to (true|false)', gateway))
assert actual_dump_targets == expected_dump_targets
parser = loader_src.split('private fun parseDexBytes(', 1)[1].split(
    'private fun describePresenceCandidate(', 1)[0]
matcher = parser.split('fun gatewaySignature(', 1)[1].split('var ci = 0L', 1)[0]
for fragment in ('val clazz = typeAt(u16(base).toLong())',
                 'clazz != gatewayDumpClass', 'val signature = methodSignature(methodIdx)',
                 'gatewayDumpSignatures[signature] ?: return null',
                 'expectedStatic == ((access and 8L) != 0L)'):
    assert fragment in matcher, fragment
signature = parser.split('fun methodSignature(', 1)[1].split('val lifecycleConstructors', 1)[0]
for fragment in ('params.joinToString("")', 'protoAt(u16(base + 2).toLong())',
                 'require(methodIdx in 0 until methodIdsSize)', 'validateMethod(methodIdx)'):
    assert fragment in signature, fragment
# Prototype validation now lives in one shared reader; 64 is an output cap,
# never a DEX validity limit (see the 1.6.3 regression assertions below).
proto = parser.split('fun protoAt(', 1)[1].split('fun validateMethod(', 1)[0]
for fragment in ('require(protoIdx in 0 until protoIdsSize)', 'typeAt(u32(proto + 4))',
                 'stringAt(u32(proto))', 'typeList(u32(proto + 8))'):
    assert fragment in proto, fragment
assert 'targetIdx.isEmpty() && leaseTargetIdx.isEmpty() && sessionTargetIdx.isEmpty() && !dumpClass' in parser
assert 'gatewaySignature(methodIdx, access)' in parser
assert 'methodDumps[dumpSignature] = GatewayMethodDump(' in parser
assert 'methodInvokes.toList(), methodStrings.toList()' in parser
# Both normal and jumbo const-string opcodes; only the targeted methods
# decode/report additional literals, behind the existing length/privacy gate.
for fragment in ('op == 0x1a', 'op == 0x1b', 'sIdx = u32(p + 2)',
                 'dumpSignature != null && sIdx in 0 until stringIdsSize',
                 'value.toByteArray(Charsets.UTF_8).size in 3..80',
                 'isDiagnosticString(value)', 'methodStrings.size < 60',
                 'methodStrings.add("string_truncated")',
                 'methodInvokes.size < 60', '"invoke_truncated"',
                 '"Ljava/"', '"Lkotlin/"'):
    assert fragment in parser, fragment
assert parser.count('isDiagnosticString(value)') == 2
privacy = loader_src.split('private fun isDiagnosticString(', 1)[1].split(
    '// Returns method_id count', 1)[0]
for word in ('musespace', 'CC_PRESENCE', 'cum presence', 'token', 'secret',
             'password', 'api_key', 'apikey', 'auth', 'credential', 'bearer',
             'session', 'cookie', 'private'):
    assert f'"{word}"' in privacy, word
for fragment in ('!value.contains("://")', "!value.contains('@')",
                 "!value.contains('=')", r'Regex("\\d{4,}")',
                 "value.count { it == ' ' } <= 2", '!opaque',
                 'value.length > 40', "!value.contains('_')",
                 "!value.contains('-')", 'value.none { it.code < 32 }'):
    assert fragment in privacy, fragment
for fragment in (dump_marker, '" missing\\n"', '"  const-string "', '"  invoke "',
                 '" deadline_hit="', '9000 - bytes - 128',
                 'bytes + lb > 9000 - 128', 'method_dump lines omitted=',
                 'dump lines omitted='):
    assert fragment in gateway, fragment
assert 'describeGatewayMethods(methodDumps, methodDeadlineHit)' in loader_src
assert loader_src.count('xrefCandidates.add(cand)') == 1
for operation in ('.invoke(', '.newInstance(', '.get(null)', 'Class.forName(', '.isAccessible ='):
    assert operation not in gateway + parser + privacy, operation

# The nine older explicit classes retain their relative order; field noise cannot
# exhaust either the entire section or a class's method allowance.
explicit_names = (r'com.facebook.aura.gateway.connection.ConnectionEvent\$LifecycleChanged',
                  r'com.facebook.aura.gateway.connection.ConnectionEvent\$PauseRequested',
                  r'com.facebook.aura.gateway.connection.ConnectionEvent\$PauseDetected',
                  'com.facebook.aura.gateway.HatchGatewayConnection',
                  r'com.facebook.aura.gateway.HatchGatewayConnection\$GatewayConnectionEngineHost',
                  'X.701', 'X.6zu', 'X.6z2', 'X.4ue')
positions = [describe.index('"' + name + '"') for name in explicit_names]
assert positions == sorted(positions)
assert positions[-1] < describe.index('for (cand in xrefCandidates)')
for fragment in ('fields.take(12)', 'fields omitted=', 'classBytes + lb > classBudget - 128',
                 'class lines omitted=', 'bytes + lb > byteBudget - 128'):
    assert fragment in describe, fragment
assert 2000 + 1200 + 1000 + 1500 + 3000 + 3 * 600 + 750 + 5 * 1200 + 4 * 575 + 128 < 20000

# Upgrade over 1.5.7 even when it had more candidates or complete string/xrefs.
dump_upgrade = retention.split('boolean methodDumpUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{dump_marker}")' in dump_upgrade
assert f'!existing.contains("{dump_marker}")' in dump_upgrade
assert '|| methodDumpUpgrade' in method_upgrade
assert '&& !methodDumpUpgrade' in string_guard
assert '&& !methodUpgrade' in retention

# The six fixed section caps include omission tails. Reader rows reserve their
# bytes before class descriptions; storage/export still share 60k UTF-8 bytes.
for fragment in ('sectionBytes + lineBytes > 4000 - 64', 'sBytes + lineBytes > 4000 - 64',
                 'xBytes + lineBytes > 6000 - 64', 'xBytes + iBytes > 6000 - 64',
                 'pBytes + lb > 4000 - 64'):
    assert fragment in loader_src, fragment
assert 4000 + 4000 + 6000 + 4000 + 9000 + 8000 == 35000
assert 'PRESENCE_CANDIDATE_MAX_BYTES = 128000' in checks
assert 'NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES - reserve' in loader_src
assert 'candidate names omitted=' in loader_src
assert 'capPresenceReport(report, "\\n... truncated\\n")' in retention
assert 'new byte[PRESENCE_CANDIDATE_MAX_BYTES + 1024]' in checks
cap = checks.split('private static String capPresenceReport(', 1)[1].split(
    'public static void recordPresenceCandidates(', 1)[0]
assert '.length <= PRESENCE_CANDIDATE_MAX_BYTES' in cap
assert 'PRESENCE_CANDIDATE_MAX_BYTES - marker.getBytes(' in cap
assert '.replaceFirst("complete=1", "complete=0") + marker' in cap
assert 'NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES + 1024' in sync_src
assert 60000 + 1024 + 2 * 128 < 112 * 1024
assert 'checkin-trigger-v157-' not in trigger
print('1.5.8 exact gateway dump, shared privacy, fair describe budgets + retention source checks passed')


# 1.5.9: reverse constructor invoke xrefs are diagnostic only. Discovery must
# work without string xrefs, outside gateway classes, and after invoke caps.
caller_marker = 'caller_xref lifecycle_constructors_v1'
event_classes = loader_src.split('private val lifecycleEventClasses =', 1)[1].split(
    'private data class CallerXref(', 1)[0]
assert re.findall(r'"(L[^"\n]+;)"', event_classes) == [
    r'Lcom/facebook/aura/gateway/connection/ConnectionEvent\$' + name + ';'
    for name in ('LifecycleChanged', 'PauseRequested', 'PauseDetected')]
for fragment in ('val lifecycleConstructors = HashSet<Long>()',
                 'name == "<init>" && typeAt(classIdx) in lifecycleEventClasses',
                 'lifecycleConstructors.add(i)',
                 'targetIdx.isEmpty() && leaseTargetIdx.isEmpty() && sessionTargetIdx.isEmpty() && !dumpClass &&',
                 'lifecycleConstructors.isEmpty()',
                 'val pendingConstructors = LinkedHashSet<String>()',
                 'op in 0x6e..0x72', 'op in 0x74..0x78',
                 'if (refIdx in lifecycleConstructors)',
                 'pendingConstructors.isNotEmpty()',
                 'val key = classDesc + "." + methodSignature(methodIdx)',
                 'callerXrefs.seen.add(key)', 'callerXrefs.callers.size < 60',
                 'callerXrefs.callers[key] = CallerXref(access.toInt()',
                 'pendingConstructors.toList(), callerInvokes.toList()',
                 'else callerXrefs.dropped++'):
    assert fragment in parser, fragment
invokes = parser.split('if ((op in 0x6e..0x72', 1)[1].split('var sIdx = -1L', 1)[0]
assert invokes.index('if (refIdx in lifecycleConstructors)') < invokes.index('methodInvokes.size < 60')
other_invokes = invokes.split('if (!rClass.startsWith(', 1)[1]
for fragment in ('"Ljava/"', '"Lkotlin/"', 'refIdx !in lifecycleConstructors',
                 'callerInvokeSeen.add(invoke)', 'callerInvokes.size < 20',
                 'else callerInvokesDropped++'):
    assert fragment in other_invokes, fragment
# One local collection shared across raw/split DEX reads, with a fresh set of
# target method IDs for each DEX. New callers are never XrefCandidates.
scan = loader_src.split('private fun scanDexMethods(', 1)[1].split(
    'private fun isDiagnosticString(', 1)[0]
assert scan.count('val callerXrefs = CallerXrefScan(leaseStringTargets)') == 1
assert scan.count('stringHits, stringCounters, xrefCandidates, methodDumps, callerXrefs, metadata)') == 2
assert 'describeCallerXrefs(callerXrefs, methodDeadlineHit)' in scan
assert loader_src.count('callerXrefs.callers[key] =') == 1
caller_collection = parser.split('if (pendingConstructors.isNotEmpty())', 1)[1].split(
    'for (target in pendingTargets)', 1)[0]
for operation in ('xrefCandidates', 'strongClasses', 'tryPresenceOn', 'tryXrefMethod'):
    assert operation not in caller_collection, operation
caller_output = loader_src.split('private fun describeCallerXrefs(', 1)[1].split(
    'private data class GatewayMethodDump(', 1)[0]
for fragment in (caller_marker, '" dropped="', '" deadline_hit="',
                 '" access="', '" constructors="', '" invokes_dropped="',
                 'line.toByteArray(Charsets.UTF_8).size', 'bytes + lb > cap',
                 'addLine(line, 5000)', '8000 - 128', 'for (row in 0 until 20)',
                 'caller_xref callers_omitted=', 'invoke_lines_omitted='):
    assert fragment in caller_output, fragment
assert caller_output.index('addLine(line, 5000)') < caller_output.index('for (row in 0 until 20)')
for operation in ('.invoke(', '.newInstance(', '.get(null)', 'Class.forName(', '.isAccessible ='):
    assert operation not in caller_output + caller_collection + describe, operation

# Event metadata includes constructors before methods, without initializing
# classes or reading values; all explicit classes fit their fair shares.
assert 'clazz.declaredConstructors.sortedBy' in describe
assert 'ctor.parameterTypes.joinToString' in describe
assert '") access=" + ctor.modifiers' in describe
assert 'ctors_fail' in describe
assert describe.index('clazz.declaredConstructors') < describe.index('clazz.declaredMethods')

# Engine A02/A09 are exact-class/name selectors; report all found overloads
# with full descriptors/access and the same filtered const-string path.
assert '"Lcom/facebook/aura/gateway/connection/ConnectionEngine;"' in gateway
assert 'engineDumpNames = linkedSetOf("A05", "A06", "A02", "A09")' in gateway
for fragment in ('clazz == engineDumpClass', 'name in engineDumpNames',
                 'clazz + "." + methodSignature(methodIdx)'):
    assert fragment in matcher, fragment
assert 'typeAt(classIdx) == engineDumpClass' in parser
for fragment in ('for (name in engineDumpNames)', 'matches.isEmpty()',
                 'for (target in namedSignatures(engineDumpClass, name))', 'headerBytes > 9000 - 128'):
    assert fragment in gateway, fragment
assert parser.count('isDiagnosticString(value)') == 2

# The caller marker independently bypasses the old count/complete guards,
# including reports that already have the 1.5.8 method-dump marker.
caller_upgrade = retention.split('boolean callerXrefUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{caller_marker}")' in caller_upgrade
assert f'!existing.contains("{caller_marker}")' in caller_upgrade
assert '|| callerXrefUpgrade' in method_upgrade
assert '&& !callerXrefUpgrade' in string_guard
assert 'checkin-trigger-v158-' not in trigger
assert 'checkin-trigger-v1920-' in trigger
assert 'Presence candidates (1.9.8 budgeted;' in checks
print('1.5.9 constructor callers, engine dumps, describe priorities + retention source checks passed')


# 1.6.0: lifecycle state metadata and DEX <clinit> literals are diagnostic only.
# New clues lead the list, with static fields ahead of instance-field noise.
assert describe.index('listOf("X", "6yp")') < describe.index('"X.7Sj"') < positions[0]
for fragment in ('listOf("X", "6yp").joinToString(".") -> 3000', '"X.7Sj" -> 750', 'else -> 1200',
                 'clazz.isEnum', 'clazz.modifiers', 'compareByDescending<java.lang.reflect.Field>',
                 'name == listOf("X", "6yp").joinToString(".") && java.lang.reflect.Modifier.isStatic(it.modifiers)',
                 'fields.take(24)', 'fields.size - shownFields.size',
                 'stateClinitTarget', 'stateClinit.strings', 'clinit const-string ',
                 'literalBytes + lb > 1500', 'classOmitted++'):
    assert fragment in describe, fragment
assert 'private val lifecycleStateClass = "LX/6yp;"' in gateway
assert 'private val stateClinitTarget = lifecycleStateClass + ".<clinit>()V"' in gateway
assert 'typeAt(classIdx) == lifecycleStateClass' in parser
for fragment in ('clazz == lifecycleStateClass', 'return stateClinitTarget.takeIf',
                 'methodSignature(methodIdx) == "<clinit>()V" && (access and 8L) != 0L'):
    assert fragment in matcher, fragment
assert 'scanDexMethods(sources, xrefCandidates, methodDumps)' in loader_src
assert 'loader, xrefCandidates, methodDumps[stateClinitTarget], describeBudget)' in loader_src
# The initializer shares the existing normal/jumbo, length and privacy gate.
assert parser.count('isDiagnosticString(value)') == 2
for operation in ('.enumConstants', '.getEnumConstants(', '.get(null)', '.invoke(',
                  '.newInstance(', 'Class.forName(', '.isAccessible ='):
    assert operation not in describe + parser + gateway, operation

# A0A must match exact class, parameter list AND return type, for both dump
# and reverse lookup. Per-DEX target indices, no reliance on string matches.
engine_marker = 'caller_xref engine_a0a_v1'
assert 'private val engineA0ASignature = "A0A()V"' in gateway
assert 'private val engineA0ATarget = engineDumpClass + "." + engineA0ASignature' in gateway
for fragment in ('val engineA0ARefs = HashSet<Long>()',
                 'name == "A0A" && typeAt(classIdx) == engineDumpClass &&',
                 'methodSignature(i) == engineA0ASignature', 'engineA0ARefs.add(i)',
                 'lifecycleConstructors.isEmpty() && engineA0ARefs.isEmpty()',
                 'if (refIdx in engineA0ARefs) callsEngineA0A = true',
                 'if (callsEngineA0A)', 'callerXrefs.engineSeen.add(key)',
                 'callerXrefs.engineCallers.size < 60', 'else callerXrefs.engineDropped++',
                 'pendingConstructors.toList(), engineInvokes.toList()',
                 'engineInvokesDropped, engineA0A = true'):
    assert fragment in parser, fragment
assert 'methodSignature(methodIdx) == engineA0ASignature' in matcher
assert invokes.index('if (refIdx in engineA0ARefs)') < invokes.index('engineInvokes.size < 20')
assert invokes.index('if (refIdx in engineA0ARefs)') < invokes.index('methodInvokes.size < 60')
# Details exclude the target itself, dedupe exact method IDs (overloads kept),
# include constructors as other targets, and retain the java/kotlin filter.
for fragment in ('engineA0ARefs.isNotEmpty() && refIdx !in engineA0ARefs',
                 'engineInvokeSeen.add(refIdx)', 'engineInvokes.size < 20',
                 'engineInvokes.add(rClass + "." + methodSignature(refIdx))',
                 'else engineInvokesDropped++'):
    assert fragment in other_invokes, fragment
engine_collection = parser.split('if (callsEngineA0A)', 1)[1].split(
    'for (target in pendingTargets)', 1)[0]
assert 'val key = classDesc + "." + methodSignature(methodIdx)' in engine_collection
assert '!classDesc.startsWith("Ltop/niunaijun/")' in engine_collection
assert 'CallerXref(access.toInt()' in engine_collection
for operation in ('xrefCandidates', 'strongClasses', 'tryPresenceOn', 'tryXrefMethod'):
    assert operation not in engine_collection, operation

# Independent discovery caps; engine callers follow state callers (1.6.4),
# before event callers, deduped in the 8k caller section.
for fragment in (engine_marker, 'scan.engineCallers.size', 'scan.engineDropped',
                 'addLine("target " + engineA0ATarget', 'for ((key, caller) in scan.engineCallers)',
                 'if (!ordered.containsKey(key)) ordered[key] = caller',
                 'ordered.entries.withIndex()', '" engine_a0a=" + caller.engineA0A'):
    assert fragment in caller_output, fragment
assert caller_output.index(engine_marker) < caller_output.index(caller_marker)
assert caller_output.index('for ((key, caller) in scan.engineCallers)') < caller_output.index('for ((key, caller) in scan.callers)')
# 1.6.5 moves the current entry chain ahead of the older A0A body, while
# preserving its exact descriptor and sharing the unchanged 9k section.
for fragment in ('val signatures = priorityBudgets.keys.toMutableList()',
                 'signatures.add(engineA0ATarget)',
                 'for (signature in gatewayDumpSignatures.keys)',
                 'val methodBudget = priorityBudgets[signature] ?: perMethod',
                 '9000 - bytes - 128 - priorityBudgets.values.sum()',
                 'methodBytes + lb > methodBudget - 64',
                 'dumps.keys.count { it != stateClinitTarget && it !in compactTargets }'):
    assert fragment in gateway, fragment

# Upgrade over a complete 1.5.9 report, independent of legacy markers/counts.
engine_upgrade = retention.split('boolean engineCallerUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{engine_marker}")' in engine_upgrade
assert f'!existing.contains("{engine_marker}")' in engine_upgrade
assert '|| engineCallerUpgrade' in method_upgrade
assert '&& !engineCallerUpgrade' in string_guard
assert 'checkin-trigger-v159-' not in trigger
assert 'checkin-trigger-v1920-' in trigger
assert 'Presence candidates (1.9.8 budgeted;' in checks
print('1.6.0 state metadata/clinit, exact A0A dump/callers, bounded priorities + retention source checks passed')

# 1.6.1: DEX evidence takes precedence over every marker/count upgrade. Empty
# storage may refresh; positive stored evidence requires positive new evidence.
evidence_guard = retention.split('// 1.6.1: evidence outranks', 1)[1].split(
    'int existingCount =', 1)[0]
assert 'existing != null && presenceScanHasEvidence(existing)' in evidence_guard
assert 'if (!presenceScanHasEvidence(text)) return;' in evidence_guard
assert retention.index(evidence_guard) < retention.index('boolean gatewayUpgrade =')
evidence = checks.split('private static final java.util.regex.Pattern PRESENCE_SCAN_EVIDENCE', 1)[1].split(
    'private static String capPresenceReport(', 1)[0]
for fragment in ('(?m)^', 'method_scan', 'sources=', 'dex_parsed=',
                 'caller_xref', 'hits=', 'method_dump', 'found=', '0*[1-9][0-9]*',
                 'report != null && PRESENCE_SCAN_EVIDENCE.matcher(report).find()'):
    assert fragment in evidence, fragment

# Source provenance follows existing resolution and path deduplication. Only
# fixed kind/category enums are emitted, at most 16 paired rows plus omission tails.
kinds = loader_src.split('private enum class DexSourceKind {', 1)[1].split('}', 1)[0]
assert {s.strip() for s in kinds.split(',')} == {'sourceDir', 'split', 'dexfile'}
categories = loader_src.split('private enum class DexSourceFailure {', 1)[1].split('}', 1)[0]
assert {s.strip() for s in categories.split(',')} == {
    'missing_file', 'unreadable', 'not_zip', 'no_dex', 'parse_error', 'other'}
sources = loader_src.split('private fun scanPresenceAsync(', 1)[1].split('val sources = ArrayList<DexScanSource>()', 1)[1].split(
    'val xrefCandidates =', 1)[0]
for fragment in ('info.sourceDir?', 'info.splitSourceDirs?', 'scan.dexNames.map',
                 'DexScanSource(it, DexSourceKind.sourceDir)',
                 'DexScanSource(it, DexSourceKind.split)',
                 'DexScanSource(it, DexSourceKind.dexfile)'):
    assert fragment in sources, fragment
for fragment in ('sources: List<DexScanSource>', 'inventoryTargetDex(sources)',
                 'File(source.path)', 'source.path.substringBeforeLast(":")',
                 'if (File(prefix).isFile) file = File(prefix)',
                 'if (!file.exists()) DexSourceFailure.missing_file',
                 't is SecurityException -> DexSourceFailure.unreadable',
                 't is java.io.IOException -> DexSourceFailure.unreadable',
                 'stage == DexSourceFailure.not_zip && t is java.util.zip.ZipException',
                 'stage == DexSourceFailure.parse_error || t is java.util.zip.ZipException',
                 'if (!sawDex && !methodDeadlineHit) {\n                            failure = DexSourceFailure.no_dex'):
    assert fragment in scan, fragment
assert scan.count('stage = DexSourceFailure.parse_error') == 2
assert scan.index('val bytes = file.readBytes()') < scan.index('stage = DexSourceFailure.parse_error')
failure_output = scan.split('} finally {', 1)[1].split('// Exclude our own classes:', 1)[0]
for fragment in ('if (failure != null)', 'sourceMetadata.size < 16',
                 '"method_scan source_failure kind=" + source.kind',
                 '" category=" + failure + "\\n"', 'if (failure != null) sourceFailuresOmitted++'):
    assert fragment in failure_output, fragment
for operation in ('source.path', 'file.', 'entry.', 't.', 'toString()', 'Log.'):
    assert operation not in failure_output, operation
assert scan.count('errors++') == 7  # Existing increments plus one per failed ZIP DEX.
assert scan.count('sourcesOk++') == scan.count('dexParsed += parsedHere') == 1
# Failure lines count toward the existing 4k method section, not a new budget.
assert scan.index('for (line in sourceFailures) sb.append(line)') < scan.index('var sectionBytes =')
assert scan.index('"method_scan source_failures_omitted="') < scan.index('var sectionBytes =')
assert 'sectionBytes + lineBytes > 4000 - 64' in scan
assert 3200 + 2 * 80 + 512 + 64 < 4000  # paired rows + omission tails + header + method tail
assert 'PRESENCE_CANDIDATE_MAX_BYTES = 128000' in checks
assert 'MAX_REPORT_BYTES = 192 * 1024' in sync_src
assert 'checkin-trigger-v160-' not in trigger
assert 'checkin-trigger-v1920-' in trigger
print('1.6.1 evidence-first retention, capped category-only source failures + export budgets passed')

# 1.6.2: metadata-only diagnostics localize the first failure for every attempted
# source, even on success or early continue. ZIP inventory precedes parsing, so
# counts survive a broken first DEX. Partial counts explicitly remain partial.
metadata = loader_src.split('private class DexSourceMetadata {', 1)[1].split(
    'private inline fun <T> atDexStage(', 1)[0]
stages = loader_src.split('private enum class DexFailureStage {', 1)[1].split('}', 1)[0]
assert {s.strip() for s in stages.split(',')} == {
    'open', 'zip_list', 'no_dex_entry', 'dex_read', 'dex_header', 'string_table',
    'type_table', 'proto_table', 'field_table', 'method_table', 'class_defs', 'other'}
headers = loader_src.split('private enum class DexHeader {', 1)[1].split('}', 1)[0]
assert {s.strip() for s in headers.split(',')} == {'zip_pk', 'dex_magic', 'other', 'empty', 'unreadable'}
for field in ('size=', 'header=', 'zip_entries=', 'classes_dex=', 'dex_entries=',
              'dex_counts_complete=', 'failure_stage=', 'exception='):
    assert '" ' + field + '"' in metadata, field
for fragment in ('var size = "unknown"', 'var header = DexHeader.unreadable',
                 'var zipEntries = "unknown"', 'var dexCountsComplete = false',
                 'var stage = DexFailureStage.open', 'if (failureStage != null) return',
                 'failureStage = stage', 't?.javaClass?.simpleName?.take(80)',
                 'failureStage?.name ?: "none"'):
    assert fragment in metadata, fragment
for operation in ('source.path', 'file.', 'entry.', '.message', '.cause', '.stackTrace',
                  'toString()', 'Log.', 'readBytes', '.invoke(', '.get(null)'):
    assert operation not in metadata, operation

probes = loader_src.split('private fun sourceSizeBucket(', 1)[1].split('private fun scanDexMethods(', 1)[0]
for fragment in ('size < 1048576L', 'size < 10485760L', 'size <= 67108864L',
                 '"<1MiB"', '"1-10MiB"', '"10-64MiB"', '">64MiB"',
                 'count == 0 -> "0"', 'count <= 100 -> "1-100"',
                 'count <= 1000 -> "101-1000"', 'else -> ">1000"',
                 'val prefix = ByteArray(8)', 'while (count < prefix.size)',
                 'count == 0 -> DexHeader.empty', 'count >= 2', 'count == 8',
                 'prefix[7] == 0.toByte()', 'else -> DexHeader.other'):
    assert fragment in probes, fragment
inventory = scan.split('val inventory = zip.entries()', 1)[1].split('var sawDex = false', 1)[0]
for fragment in ('entry.name.endsWith(".dex", ignoreCase = true)', 'metadata.dexEntries++',
                 r'entry.name.matches(Regex("classes\\d*\\.dex"))', 'metadata.classesDex++',
                 'System.currentTimeMillis() >= deadline', 'methodDeadlineHit = true',
                 'metadata.dexCountsComplete = !methodDeadlineHit'):
    assert fragment in inventory, fragment
assert scan.index('metadata.zipEntries = zipEntryBucket(zip.size())') < scan.index(inventory)
assert scan.index(inventory) < scan.index('parseDexBytes(bytes, hits, deadline,')
assert 'metadata.size = sourceSizeBucket(file.length())' in scan
assert 'metadata.header = sourceHeader(file)' in scan
assert 'metadata.fail(t)' in scan
assert 'val metadataLine = metadata.report(source.kind)' in failure_output
assert 'sourceBytes + rowBytes <= 3200' in failure_output
assert '(failureLine + metadataLine).toByteArray(Charsets.UTF_8).size' in failure_output
assert 'sourceBytes += rowBytes' in failure_output
assert 'sourceMetadataOmitted++' in failure_output
assert scan.index('for (line in sourceMetadata) sb.append(line)') < scan.index('var sectionBytes =')
assert scan.index('"method_scan source_metadata_omitted="') < scan.index('var sectionBytes =')

# Nested successful lookups must restore the caller's stage, while an exception
# retains the innermost table stage rather than just saying "method_table".
stage_scope = loader_src.split('private inline fun <T> atDexStage(', 1)[1].split(
    '// 1.6.3: each invalid entry', 1)[0]
assert stage_scope.index('metadata.stage = stage') < stage_scope.index('val result = block()')
assert stage_scope.index('val result = block()') < stage_scope.index('metadata.stage = previous')
assert 'finally {' not in stage_scope and 'catch (' not in stage_scope
for table, helper in (('string_table', 'stringAt'), ('type_table', 'typeAt'), ('method_table', 'methodSignature'), ('proto_table', 'protoAt')):
    assert re.search(r'fun ' + helper + r'\([^\n]+atDexStage\(metadata, DexFailureStage\.' + table, parser)
assert parser.index('metadata.stage = DexFailureStage.dex_header') < parser.index('require(b.size >= 112)')
assert parser.index('metadata.stage = DexFailureStage.method_table\n') < parser.index('val off = methodIdsOff')
assert parser.index('metadata.stage = DexFailureStage.string_table\n') < parser.index('while (si < stringIdsSize)')
assert parser.index('table(96, 100, 32, DexFailureStage.class_defs)') < parser.index('while (ci < classDefsSize)')
assert parser.count('atDexStage(metadata, DexFailureStage.proto_table)') == 1
assert re.search(r'atDexStage\(metadata, DexFailureStage.method_table\) \{\s+gatewaySignature', parser)
for operation in ('.invoke(', '.get(null)', '.newInstance(', 'Class.forName(', '.isAccessible ='):
    assert operation not in scan + metadata + probes + stage_scope + parser, operation
assert 'checkin-trigger-v161-' not in trigger
assert 'checkin-trigger-v1920-' in trigger
assert 'Presence candidates (1.9.8 budgeted;' in checks
print('1.6.2 category-only source metadata, ZIP inventory, nested failure stages + shared byte cap passed')


# 1.6.3: structural validation precedes entry recovery; malformed rows do not
# terminate a table, DEX, or ZIP source. Repeated references count only once.
entry = loader_src.split('private inline fun <T> readDexEntry(', 1)[1].split(
    'private fun sourceSizeBucket(', 1)[0]
for fragment in ('if (invalid[index]) return null', 'catch (_: IllegalArgumentException)',
                 'catch (_: IndexOutOfBoundsException)', 'finally {',
                 'metadata.stage = previous', 'if (!invalid[index])',
                 'invalid.set(index)', 'metadata.skippedEntries++', 'return null'):
    assert fragment in entry, fragment
for operation in ('Throwable', 'catch (_: Exception)', '.message', '.stackTrace', 'Log.'):
    assert operation not in entry, operation
assert 'var skippedEntries = 0L' in metadata
assert 'skippedEntries += metadata.skippedEntries' in failure_output
assert '.append(" skipped_entries=").append(skippedEntries)' in scan
for kind in ('Strings', 'Types', 'Protos', 'Methods', 'Classes'):
    assert 'val invalid' + kind + ' = java.util.BitSet()' in parser
    assert 'readDexEntry(metadata, invalid' + kind + ',' in parser
for fragment in ('val classEntry = ci++', 'return@classEntry', 'return@methodEntry',
                 'readDexEntry(metadata, invalidMethods, refIdx.toInt())',
                 'readDexEntry(metadata, invalidStrings, sIdx.toInt())',
                 'if (methodIdx !in 0 until methodIdsSize)', 'metadata.skippedEntries++'):
    assert fragment in parser, fragment
# ULEB, uint offsets/counts and code payload arithmetic must not wrap Int.
for fragment in ('off <= b.size - 2', 'off <= b.size - 4',
                 'require(u32(32) == b.size.toLong() && u32(36) == 112L)',
                 'require(u32(40) == 0x12345678L)', 'b[7] == 0.toByte()',
                 'count <= (b.size.toLong() - off) / width',
                 'require(shift < 28 || v <= 0x0f)',
                 'require(end < b.size && units == length)',
                 'require(insnsSize <= (b.size.toLong() - p) / 2)',
                 'require(payloadBytes <= (end - p).toLong())',
                 'require(opcodeLen(op) * 2 <= end - p)'):
    assert fragment in parser, fragment
for size, off, width, stage in ((56,60,4,'string_table'), (64,68,4,'type_table'),
                              (72,76,12,'proto_table'), (80,84,8,'field_table'), (88,92,8,'method_table'),
                              (96,100,32,'class_defs')):
    table = f'table({size}, {off}, {width}, DexFailureStage.{stage})'
    assert parser.index(table) < parser.index('val invalidStrings =')
type_list = parser.split('fun typeList(', 1)[1].split('fun protoAt(', 1)[0]
for fragment in ('if (paramsOff == 0L) return emptyList()', 'paramsOff % 4L == 0L',
                 'paramsOff <= b.size.toLong() - 4',
                 'require(count <= (b.size.toLong() - paramsOff - 4) / 2)',
                 'for (j in 0 until count.toInt())', 'require(desc != "V")'):
    assert fragment in type_list, fragment
assert type_list.index('if (paramsOff == 0L)') < type_list.index('val count = u32(')
assert 'require(count in 0..64)' not in parser
assert 'allParams.take(64)' in parser  # Existing presence report display limit.
for fragment in ('shorty.length == params.size + 1', 'shorty[0] == shortType(returnType)',
                 'shorty[j + 1] == shortType(params[j])'):
    assert fragment in proto, fragment
zip_loop = scan.split('val entries = zip.entries()', 1)[1].split('if (!sawDex', 1)[0]
assert zip_loop.index('try {') < zip_loop.index('zip.getInputStream(entry)')
assert zip_loop.index('parseDexBytes(') < zip_loop.index('catch (t: Exception)')
assert zip_loop.index('parsedHere++') < zip_loop.index('catch (t: Exception)')
for fragment in ('errors++', 'metadata.fail(t)', 'if (failure == null)',
                 'stage == DexSourceFailure.parse_error -> DexSourceFailure.parse_error'):
    assert fragment in zip_loop.split('catch (t: Exception)', 1)[1], fragment
assert 'break' not in zip_loop.split('catch (t: Exception)', 1)[1]
# Guard the candidate validator itself: release filename, badging, actual
# BuildConfig and marker must all move together on the next release as well.
candidate = (root / 'tests/check_candidate.py').read_text()
for fragment in ('MuseSpace-1.9.20-UNSIGNED.apk', "versionCode='600' versionName='1.9.20'",
                 "('VERSION_CODE','600')", "('VERSION_NAME','\"1.9.20\"')",
                 'checkin-trigger-v1920-', 'skipped_entries='):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v162-' not in trigger + candidate
# No new report section/budget: the extra count stays inside the method header.
assert 3200 + 2 * 80 + 512 + 64 < 4000
assert 'PRESENCE_CANDIDATE_MAX_BYTES = 128000' in checks
assert 'MAX_REPORT_BYTES = 192 * 1024' in sync_src
for operation in ('.invoke(', '.get(null)', '.newInstance(', 'Class.forName(', '.isAccessible ='):
    assert operation not in entry + parser + scan, operation
print('1.6.3 per-entry recovery, shared proto bounds, multi-DEX continuation + release assertions passed')

# 1.6.4: exact eight-boolean state constructor reverse invokes. Per-DEX IDs,
# independent caller cap, no dependence on strings or a targeted dump class.
state_marker = 'caller_xref state_6yp_constructor_v1'
assert 'private val stateConstructorSignature = "<init>(ZZZZZZZZ)V"' in gateway
assert 'private val stateConstructorTarget = lifecycleStateClass + "." + stateConstructorSignature' in gateway
for fragment in ('val stateConstructorRefs = HashSet<Long>()',
                 'name == "<init>" && typeAt(classIdx) == lifecycleStateClass &&',
                 'methodSignature(i) == stateConstructorSignature', 'stateConstructorRefs.add(i)',
                 'stateConstructorRefs.isEmpty() && stateFieldRefs.isEmpty() &&',
                 'val stateCallers = LinkedHashMap<String, CallerXref>()',
                 'val stateSeen = HashSet<String>()', 'var stateDropped = 0L'):
    assert fragment in parser + gateway, fragment
skip_class = parser.split('if (dataOff == 0 ||', 1)[1].split('return@classEntry', 1)[0]
for fragment in ('targetIdx.isEmpty()', '!dumpClass', 'lifecycleConstructors.isEmpty()',
                 'engineA0ARefs.isEmpty() &&', 'stateConstructorRefs.isEmpty()'):
    assert fragment in skip_class, fragment
assert invokes.index('if (refIdx in stateConstructorRefs) callsStateConstructor = true') < invokes.index('stateInvokes.size < 20')
assert invokes.index('if (refIdx in stateConstructorRefs)') < invokes.index('methodInvokes.size < 60')
# Keep overloads distinct, exclude the matched constructor, count dropped
# unique targets; discovery keeps running even after detail caps fill.
for fragment in ('stateConstructorRefs.isNotEmpty() && refIdx !in stateConstructorRefs',
                 'stateInvokeSeen.add(refIdx)', 'stateInvokes.size < 20',
                 'stateInvokes.add(rClass + "." + methodSignature(refIdx))',
                 'else stateInvokesDropped++'):
    assert fragment in other_invokes, fragment
state_collection = parser.split('if (callsStateConstructor)', 1)[1].split(
    'if (pendingConstructors.isNotEmpty())', 1)[0]
for fragment in ('val key = classDesc + "." + methodSignature(methodIdx)',
                 '!classDesc.startsWith("Ltop/niunaijun/")',
                 'callerXrefs.stateSeen.add(key)', 'callerXrefs.stateCallers.size < 60',
                 'callerXrefs.stateCallers[key] = CallerXref(access.toInt()',
                 'pendingConstructors.toList(), stateInvokes.toList()',
                 'stateInvokesDropped, engineA0A = callsEngineA0A',
                 'stateConstructor = true', 'else callerXrefs.stateDropped++'):
    assert fragment in state_collection, fragment
assert loader_src.count('callerXrefs.stateCallers[key] =') == 1
for operation in ('xrefCandidates', 'strongClasses', 'tryPresenceOn', 'tryXrefMethod'):
    assert operation not in state_collection, operation

# New evidence leads headers, targets and deduped callers; all rows retain
# their caller index and omission counts within the same UTF-8 section cap.
for fragment in (state_marker, 'scan.stateCallers.size', 'scan.stateDropped',
                 'addLine("target " + stateConstructorTarget', 'LinkedHashMap(scan.stateCallers)',
                 '" state_constructor=" + caller.stateConstructor'):
    assert fragment in caller_output, fragment
assert caller_output.index(state_marker) < caller_output.index(engine_marker) < caller_output.index(caller_marker)
assert caller_output.index('stateConstructorTarget') < caller_output.index('engineA0ATarget')
assert caller_output.index('LinkedHashMap(scan.stateCallers)') < caller_output.index('for ((key, caller) in scan.engineCallers)')
assert caller_output.count('if (!ordered.containsKey(key)) ordered[key] = caller') == 2
assert '" access=" + caller.access' in caller_output
assert '8000 - 128' in caller_output and 'for (row in 0 until 20)' in caller_output

# Manager metadata leads, with a small helper share. Every field/method still
# reports staticness; loadClass/metadata inspection cannot initialize guests.
manager = 'com.facebook.aura.gateway.service.HatchGatewayServiceManager'
assert describe.index('"' + manager + '"') < describe.index('listOf("X", "6yp")') < describe.index('"X.1bO"') < describe.index('"X.7Sj"')
for fragment in ('"' + manager + '" -> 1500', '"X.1bO", "X.6Z7", "X.Ami" -> 600',
                 '"X.701", "X.6zu", "X.6z2", "X.4ue" -> 575',
                 '.isStatic(f.modifiers)', '.isStatic(m.modifiers)',
                 'classBytes + lb > classBudget - 128', 'bytes + lb > byteBudget - 128'):
    assert fragment in describe, fragment
for operation in ('.invoke(', '.newInstance(', '.get(null)', 'Class.forName(',
                  '.isAccessible =', '.enumConstants', '.getEnumConstants('):
    assert operation not in state_collection + caller_output + describe + parser + gateway, operation

# Independently upgrade 1.6.3's existing engine marker, but only after the
# shared positive-evidence guard; ordinary count/completeness guards remain.
state_upgrade = retention.split('boolean stateCallerUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{state_marker}")' in state_upgrade
assert f'!existing.contains("{state_marker}")' in state_upgrade
assert '|| stateCallerUpgrade' in method_upgrade
assert '&& !stateCallerUpgrade' in string_guard
assert retention.index('if (!presenceScanHasEvidence(text)) return;') < retention.index('boolean stateCallerUpgrade =')
for fragment in (state_marker, '<init>(ZZZZZZZZ)V', manager, 'X.1bO'):
    assert fragment in loader_src + trigger, fragment
assert 'checkin-trigger-v163-' not in trigger + candidate
assert 'checkin-trigger-v1920-' in trigger
assert 'Presence candidates (1.9.8 budgeted;' in checks
assert 'PRESENCE_CANDIDATE_MAX_BYTES = 128000' in checks
assert 'MAX_REPORT_BYTES = 192 * 1024' in sync_src
print('1.6.4 state constructor callers, manager/helper metadata, retention upgrade + bounded export passed')


# 1.6.5: full dispatch/state-factory/manager method bodies. Unknown signatures
# come from exact-class/name matching; every A06 overload is retained, without
# guessing a return type or feeding the targets into presence reflection.
lifecycle_dump_marker = 'method_dump lifecycle_dispatch_v1'
for fragment in ('private val managerDumpClass =',
                 '"Lcom/facebook/aura/gateway/service/HatchGatewayServiceManager;"',
                 'gatewayDumpSignatures.keys.single { it.startsWith("A02(") }'):
    assert fragment in gateway, fragment
engine_match = matcher.split('if (clazz == engineDumpClass)', 1)[1].split(
    'if (clazz == managerDumpClass)', 1)[0]
assert 'name in engineDumpNames' in engine_match
assert 'clazz + "." + methodSignature(methodIdx)' in engine_match
assert 'access and' not in engine_match  # A06 may be static or instance.
manager_match = matcher.split('if (clazz == managerDumpClass)', 1)[1].split(
    'if (clazz == gatewayDumpClass', 1)[0]
assert 'stringAt(u32(base + 4)) == "A00"' in manager_match
assert 'clazz + "." + methodSignature(methodIdx)' in manager_match
factory_match = matcher.split('if (clazz == gatewayDumpClass &&', 1)[1].split(
    'if (clazz == lifecycleStateClass)', 1)[0]
assert 'stringAt(u32(base + 4)) == "A03"' in factory_match
assert 'clazz + "." + methodSignature(methodIdx)' in factory_match
assert '(access and 8L) != 0L' in factory_match
assert 'return (clazz + "." + signature).takeIf' in matcher
assert 'typeAt(classIdx) == managerDumpClass ||' in parser
# Existing DEX invoke opcodes/filter/cap remain; only targeted dump rows gain
# parameter + return descriptors, including constructors and overloads.
for fragment in ('methodInvokes.add(rClass + "." +',
                 'if (dumpSignature != null) methodSignature(refIdx) else rName',
                 'methodInvokes.size < 60', '"invoke_truncated"'):
    assert fragment in other_invokes, fragment
assert 'methodSignature(refIdx)' in other_invokes
assert 'rClass + "." + rName)' not in other_invokes
for operation in ('tryPresenceOn', 'tryXrefMethod', 'strongClasses.add', '.invoke(',
                  '.newInstance(', '.get(null)', 'Class.forName(', '.isAccessible ='):
    assert operation not in matcher + gateway, operation

# Each current selector gets a bounded share, divided across overloads. Exact
# canonical keys keep declaring classes and return types in every dump header.
priorities = ('prioritize(engineDumpClass, "A05", 700)',
              'prioritize(engineDumpClass, "A06", 700)',
              'prioritize(gatewayDumpClass, "A03", 600)',
              'priorityBudgets[gatewayEngineTarget] = 400',
              'prioritize(managerDumpClass, "A00", 500)')
assert [gateway.index(x) for x in priorities] == sorted(gateway.index(x) for x in priorities)
for fragment in (lifecycle_dump_marker, 'dumps.keys.filter { it.startsWith(prefix) }.sorted()',
                 'listOf(prefix + "*)") else matches',
                 'priorityBudgets[signature] = budget / matches.size',
                 'priorityBudgets.keys.count { it !in compactTargets && dumps.containsKey(it) }',
                 'val target = gatewayDumpClass + "." + signature',
                 'if (target !in signatures) signatures.add(target)',
                 'val header = "dump " + display', '" access=" + dump.access',
                 'maxOf(1, signatures.size - priorityBudgets.size)'):
    assert fragment in gateway, fragment
assert gateway.index(priorities[-1]) < gateway.index('signatures.add(engineA0ATarget)')
priority_output = gateway.split('if (signature in priorityBudgets)', 1)[1].split('} else for', 1)[0]
assert priority_output.index('for (invoke in dump.invokes)') < priority_output.index('for (value in dump.strings)')
assert 2200 + 1200 + 900 + 700 + 700 + 600 + 400 + 500 == 7200 < 9000 - 128
assert 'bytes + headerBytes > 9000 - 128' in gateway
assert 'bytes + lb > 9000 - 128' in gateway
assert 'dump lines omitted=' in gateway and 'method_dump lines omitted=' in gateway

# Brief helpers fit alongside all older explicit classes; no value reads or
# class initialization are introduced by the metadata descriptions.
for name in ('X.6Z7', 'X.Ami'):
    assert describe.index('"' + name + '"') < positions[0]
assert '"X.1bO", "X.6Z7", "X.Ami" -> 600' in describe
assert 2000 + 1200 + 1000 + 1500 + 3000 + 3 * 600 + 750 + 5 * 1200 + 4 * 575 + 128 < 20000
for operation in ('.invoke(', '.newInstance(', '.get(null)', 'Class.forName(',
                  '.isAccessible =', '.enumConstants', '.getEnumConstants('):
    assert operation not in describe + parser + gateway, operation

# Distinct marker upgrades even a complete 1.6.4 report with every old marker;
# positive evidence is still required and both completeness/count guards stay.
lifecycle_upgrade = retention.split('boolean lifecycleDumpUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{lifecycle_dump_marker}")' in lifecycle_upgrade
assert f'!existing.contains("{lifecycle_dump_marker}")' in lifecycle_upgrade
assert '|| lifecycleDumpUpgrade' in method_upgrade
assert '&& !lifecycleDumpUpgrade' in string_guard
assert retention.index('if (!presenceScanHasEvidence(text)) return;') < retention.index('boolean lifecycleDumpUpgrade =')
for fragment in (lifecycle_dump_marker, '"A06"', '"A03"', '"A00"', 'X.6Z7', 'X.Ami',
                 'Lcom/facebook/aura/gateway/service/HatchGatewayServiceManager;'):
    assert fragment in loader_src + trigger, fragment
assert 'checkin-trigger-v164-' not in trigger + candidate
assert 'checkin-trigger-v1920-' in trigger
assert 'Presence candidates (1.9.8 budgeted;' in checks
assert 'PRESENCE_CANDIDATE_MAX_BYTES = 128000' in checks
assert 'MAX_REPORT_BYTES = 192 * 1024' in sync_src
assert 4000 + 4000 + 6000 + 4000 + 9000 + 8000 == 35000 < 60000
assert 60000 + 1024 + 2 * 128 < 112 * 1024
print('1.6.5 full lifecycle dispatch/entry dumps, brief helpers, retention upgrade + bounded export passed')

# 1.8.5: exact lifecycle access/dispatch every 5s on the bounded guest-main worker.
probe = loader_src.split('private fun startMuseLifecycleProbe(', 1)[1].split(
    '// 1.9.8: one read-only DEX scan', 1)[0]
start_probe, sample_probe = probe.split('private fun sampleMuseLifecycleState(', 1)
sample_probe, read_state = sample_probe.split('private fun readMuseLifecycleState(', 1)
read_state, dispatch_state = read_state.split('private fun dispatchMuseLifecycleState(', 1)
assert 'startMuseLifecycleProbe(packageName, processName, application)' in loader_src.split(
    'override fun afterApplicationOnCreate(', 1)[1].split('override fun onStoragePermissionNeeded', 1)[0]
assert 'startMuseLifecycleProbe' not in loader_src.split('override fun afterApplicationOnCreate(', 1)[0]
for fragment in ('packageName != MUSE_PKG || processName != MUSE_PKG || application == null',
                 'lifecycleProbeStarted.compareAndSet(false, true)', 'application.classLoader',
                 'newSingleThreadScheduledExecutor', '"musespace-lifecycle-probe"',
                 'isDaemon = true', 'scheduleWithFixedDelay',
                 '0L, 5L, java.util.concurrent.TimeUnit.SECONDS', 'catch (t: Throwable)',
                 'worker?.shutdownNow()', 'lifecycleProbeStarted.set(false)'):
    assert fragment in start_probe, fragment
assert start_probe.index('packageName != MUSE_PKG') < start_probe.index('compareAndSet') < start_probe.index('application.classLoader')
assert 'private val lifecycleProbeStarted = java.util.concurrent.atomic.AtomicBoolean(false)' in loader_src
assert 'mPresenceEnable' not in start_probe + sample_probe + read_state
assert probe.count('scheduleWithFixedDelay') == 1 and 'scheduleAtFixedRate' not in probe
for fragment in ('readMuseLifecycleState(loader)', 'catch (t: Throwable)',
                 'is MuseLifecycleReadFailure -> t.reason',
                 'is ClassNotFoundException, is NoClassDefFoundError -> 0',
                 'is NoSuchMethodException -> 1',
                 'is IllegalAccessException, is SecurityException -> 4',
                 'is java.lang.reflect.InvocationTargetException -> 5', 'else -> 6',
                 'var dispatchReason = -3', 'pattern = sample.pattern',
                 'dispatchReason = dispatchMuseLifecycleState(loader, sample)',
                 'NotificationChecks.recordMuseLifecycleState(pattern, reason, dispatchReason)',
                 'catch (ignored: Throwable)'):
    assert fragment in sample_probe, fragment
assert sample_probe.index('pattern = sample.pattern') < sample_probe.index('dispatchMuseLifecycleState(loader, sample)')
for name in ('com.facebook.aura.gateway.service.HatchGatewayServiceManager',
             'com.facebook.aura.gateway.HatchGatewayConnection'):
    assert f'loader.loadClass("{name}")' in read_state
assert 'loader.loadClass(listOf("X", "6yp").joinToString("."))' in read_state  # split: lint misparses literal
assert read_state.count('getDeclaredMethod(') == 2
assert 'manager.getDeclaredMethod("A00")' in read_state
assert 'connection.getDeclaredMethod("A03", connection)' in read_state
assert read_state.count('.invoke(') == 2
assert 'getConnection.invoke(null) ?: throw MuseLifecycleReadFailure(2)' in read_state
assert 'getState.invoke(null, conn) ?: throw MuseLifecycleReadFailure(3)' in read_state
for fragment in ('isStatic(getConnection.modifiers)', 'getConnection.returnType != connection',
                 'isStatic(getState.modifiers)', 'getState.returnType != stateClass',
                 'throw NoSuchMethodException()', 'getConnection.isAccessible = true',
                 'getState.isAccessible = true', 'stateClass.getDeclaredField(name)',
                 'field.type != Boolean::class.javaPrimitiveType', 'isStatic(field.modifiers)',
                 'field.isAccessible = true', 'field.getBoolean(state)', 'pattern shl 1'):
    assert fragment in read_state, fragment
assert 'arrayOf("A00", "A01", "A02", "A03", "A04", "A05", "A06", "A07")' in read_state
assert read_state.index('getState.returnType != stateClass') < read_state.index('getConnection.invoke(null)')
assert 'return MuseLifecycleSample(connection, stateClass, conn, pattern)' in read_state
assert '.newInstance(' not in read_state
assert '.set(' not in read_state + dispatch_state  # The worker's AtomicBoolean reset is unrelated.
for forbidden in ('.setBoolean(', '.declaredMethods', '.declaredFields',
                  '.get(null)', 'Class.forName(', 'Log.', '.message', 'Thread.sleep', '.toString()'):
    assert forbidden not in probe, forbidden
assert dispatch_state.index('try {') < dispatch_state.index('if (!mPresenceEnable) return -2') < dispatch_state.index('loader.loadClass(')
for fragment in ('loader.loadClass("com.facebook.aura.gateway.connection.ConnectionEngine")',
                 'loader.loadClass(listOf("X", "0ve").joinToString("."))',
                 '"com.facebook.aura.gateway.connection.ConnectionEvent\\$LifecycleChanged"',
                 'sample.connection.getDeclaredMethod("A02", sample.connection)',
                 'engineClass.getDeclaredMethod("A06", engineClass, eventBase)',
                 'sample.stateClass.getDeclaredConstructor(',
                 '*Array(8) { Boolean::class.javaPrimitiveType!! }',
                 'eventClass.getDeclaredConstructor(sample.stateClass)',
                 'isStatic(getEngine.modifiers)', 'getEngine.returnType != engineClass',
                 'isStatic(dispatch.modifiers)', 'dispatch.returnType != Void.TYPE',
                 '!eventBase.isAssignableFrom(eventClass)', 'throw NoSuchMethodException()',
                 'getEngine.isAccessible = true', 'dispatch.isAccessible = true',
                 'stateConstructor.isAccessible = true', 'eventConstructor.isAccessible = true',
                 'getEngine.invoke(null, sample.conn) ?: return 2',
                 'Array<Any>(8) { index -> (sample.pattern and (1 shl (7 - index))) != 0 }',
                 'flags[0] = true', 'flags[1] = false', 'stateConstructor.newInstance(*flags)',
                 'eventConstructor.newInstance(state)', 'dispatch.invoke(null, engine, event)',
                 'return -1', 'catch (t: Throwable)',
                 'is ClassNotFoundException, is NoClassDefFoundError -> 0',
                 'is NoSuchMethodException -> 1',
                 'is IllegalAccessException, is SecurityException -> 3',
                 'is java.lang.reflect.InvocationTargetException -> 4', 'else -> 5'):
    assert fragment in dispatch_state, fragment
assert dispatch_state.count('getDeclaredMethod(') == dispatch_state.count('.invoke(') == 2
assert dispatch_state.count('getDeclaredConstructor(') == dispatch_state.count('.newInstance(') == 2
assert dispatch_state.count('flags[') == 2  # Only A00 and A01 are overridden; A02..A07 stay sampled.
steps = ('eventClass.getDeclaredConstructor(sample.stateClass)', '!eventBase.isAssignableFrom(eventClass)',
         'getEngine.invoke(null, sample.conn)', 'val flags = Array<Any>(8)',
         'flags[0] = true', 'flags[1] = false', 'stateConstructor.newInstance(*flags)',
         'eventConstructor.newInstance(state)', 'dispatch.invoke(null, engine, event)')
assert [dispatch_state.index(step) for step in steps] == sorted(dispatch_state.index(step) for step in steps)
# Obfuscated digit segments must stay runtime-joined for lint, including byte checks.
for segment in ('6yp', '0ve'):
    literal = '.'.join(('X', segment))
    assert literal not in probe
    assert 'b"' + literal + '"' not in candidate
for kotlin_source in root.rglob('*.kt'):
    assert '.'.join(('X', '6yp')) not in kotlin_source.read_text(), kotlin_source

lifecycle_store = checks.split('private static File museLifecycleFile(', 1)[1].split(
    '// 1.4.9: presence candidate', 1)[0]
for fragment in ('"muse-lifecycle-state-v1"', 'new long[7]', 'WRITER.execute',
                 'writerLock(f)', 'new AtomicFile(museLifecycleFile(ctx))',
                 'store.finishWrite(stream)', 'store.failWrite(stream)', 'catch (Throwable',
                 'Long.MAX_VALUE', 'final int profile = traceLabel;', '"%06x"',
                 'sampledAt >= state.sampledAt', 'state.samples = incrementMuseLifecycle',
                 'state.failures[reason] = incrementMuseLifecycle', 'bit = 7; bit >= 0; bit--',
                 '"lifecycle_state_v1 global samples="',
                 'cnf/no_method/null_conn/null_state/access/invoke/other='):
    assert fragment in lifecycle_store, fragment
for fragment in ('new long[6]', 'version != 1 && version != 2', 'if (version == 2)',
                 'out.writeInt(2)', 'dispatchReason >= -2 && dispatchReason < 6',
                 'dispatchReason == -3', 'state.dispatchOk = incrementMuseLifecycle',
                 'state.dispatchSkippedOff = incrementMuseLifecycle',
                 'state.dispatchFailures[dispatchReason] = incrementMuseLifecycle',
                 'out.writeLong(state.dispatchOk)', 'out.writeLong(state.dispatchSkippedOff)',
                 'for (long count : state.dispatchFailures) out.writeLong(count)',
                 'lifecycle_dispatch_v1 global ok/skipped_off=',
                 'cnf/no_method/null_engine/access/invoke/other='):
    assert fragment in lifecycle_store, fragment
for forbidden in ('bumpCumulative', 'ccPending', 'Client.', 'Event.', 'getUserId', 'userId',
                  'getMessage()', 'printStackTrace'):
    assert forbidden not in lifecycle_store, forbidden
assert 'CC_COUNT=108' in checks
# State/dispatch summary plus heading fit the protected 1024-byte allowance;
# the candidate report still has its entire 60,000-byte budget.
state_summary = lifecycle_store.split('private static String museLifecycleForSummary(', 1)[1]
assert state_summary.index('writerLock(f)') < state_summary.index('readMuseLifecycle(ctx)')
assert 'if (lock == null) return "lifecycle_state_v1 busy\\n";' in state_summary
assert checks.index('+ museLifecycleForSummary(ctx)') < checks.index('+ presenceCandidatesForSummary(ctx)')
assert 'NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES + 1024' in sync_src
assert 'MAX_REPORT_BYTES = 192 * 1024' in sync_src
for fragment in ('musespace-lifecycle-probe', 'muse-lifecycle-state-v1',
                 'lifecycle_state_v1 global samples=', 'A00-A07=',
                 'cnf/no_method/null_conn/null_state/access/invoke/other=',
                 'lifecycle_dispatch_v1 global ok/skipped_off=',
                 'cnf/no_method/null_engine/access/invoke/other=', 'b"0ve"', 'b"A02"'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v1920-' in trigger + candidate
assert all(old not in trigger + candidate for old in ('checkin-trigger-v165-', 'checkin-trigger-v166-', 'checkin-trigger-v167-', 'checkin-trigger-v168-', 'checkin-trigger-v169-', 'checkin-trigger-v170-', 'checkin-trigger-v171-'))
assert 'private var mPresenceEnable by AppSharedPreferenceDelegate(App.getContext(), true)' in loader_src
print('1.8.5 lifecycle dispatch every 5s, toggle/process guards, cumulative diagnostics and export source checks passed')

# 1.7.1: field-reader probe uses the same DEX walk/deadline and never adds
# reflection/dispatch candidates. Match field owner, boolean type and A00..A07
# before accepting only the iget-boolean opcode at an instruction boundary.
field_refs = parser.split('val stateFieldRefs =', 1)[1].split(
    '// Method IDs are local', 1)[0]
for fragment in ('0 until fieldIdsSize', 'System.currentTimeMillis() >= deadline',
                 'DexFailureStage.field_table', 'readDexEntry(metadata, invalidFields, fi.toInt())',
                 'fieldIdsOff + (fi * 8).toInt()', 'typeAt(u16(base).toLong())',
                 'typeAt(u16(base + 2).toLong())', 'stringAt(u32(base + 4))',
                 'owner == lifecycleStateClass && type == "Z"',
                 'name.length == 3 && name.startsWith("A0")', "name[2] in '0'..'7'",
                 "stateFieldRefs[fi.toInt()] = name[2] - '0'"):
    assert fragment in field_refs, fragment
assert 'stateFieldRefs.isEmpty()' in skip_class
field_opcode = parser.split('if (op == 0x55)', 1)[1].split('if ((op in 0x6e', 1)[0]
for fragment in ('u16(p + 2)', 'fieldIdx.toLong() !in 0 until fieldIdsSize',
                 'stateFieldRefs[fieldIdx]', 'fieldsRead = fieldsRead or (1 shl field)'):
    assert fragment in field_opcode, fragment
assert parser.index('p += payloadBytes.toInt()') < parser.index('if (op == 0x55)')
assert parser.index('require(opcodeLen(op) * 2 <= end - p)') < parser.index('if (op == 0x55)')
field_collection = parser.split('if (fieldsRead != 0', 1)[1].split('if (callsStateConstructor)', 1)[0]
for fragment in ('!classDesc.startsWith("Ltop/niunaijun/")',
                 'val method = methodSignature(methodIdx)',
                 "!isBoilerplateFieldReader(classDesc, method.substringBefore('('))",
                 'classDesc + "." + method',
                 '"Lcom/facebook/aura/gateway/connection/") -> 2',
                 '"Lcom/facebook/aura/gateway/") -> 1', 'else -> 0',
                 'for (field in 0..7)', 'callerXrefs.fieldReads.record(field, signature, priority)'):
    assert fragment in field_collection, fragment
field_scan = loader_src.split('private class FieldReadScan {', 1)[1].split(
    'private fun describeCallerXrefs(', 1)[0]
for fragment in ('Array(8) { LinkedHashMap<String, Int>() }', 'LongArray(8)',
                 'if (entries.containsKey(signature)) return', 'entries.size >= 60',
                 'minByOrNull { it.value }', 'victim.value >= priority',
                 'entries.remove(victim.key)', 'dropped[field]++',
                 'field_reads_6yp_v2 hits=', 'field_reads owner=', 'type=Z opcode=iget-boolean',
                 'for (priority in 2 downTo 0)', 'filterValues { it == priority }.keys.sorted()',
                 'for (field in 0..7)', '.append(shortFieldReader(signature))',
                 'field_reads reader_lines_omitted=0'):
    assert fragment in field_scan, fragment
assert 'val fieldReads = FieldReadScan()' in loader_src
assert scan.index('describeFieldReads(callerXrefs.fieldReads, methodDeadlineHit)') < scan.index(
    'describeCallerXrefs(callerXrefs, methodDeadlineHit)')
for operation in ('.invoke(', '.newInstance(', '.get(null)', 'Class.forName(',
                  '.isAccessible =', 'xrefCandidates', 'strongClasses', 'tryPresenceOn', 'tryXrefMethod'):
    assert operation not in field_refs + field_scan + field_collection, operation
assert 'field_reads_6yp_v[12] hits=' in evidence
field_upgrade = retention.split('boolean fieldReadsUpgrade =', 1)[1].split(';', 1)[0]
assert 'text.contains("field_reads_6yp_v2")' in field_upgrade
assert '!existing.contains("field_reads_6yp_v2")' in field_upgrade
assert 'fieldReadsHaveEvidence(text) && !fieldReadsHaveEvidence(existing)' in field_upgrade
assert '|| fieldReadsUpgrade' in method_upgrade and '&& !fieldReadsUpgrade' in string_guard
assert retention.index('fieldReadsHaveEvidence(existing) && !fieldReadsHaveEvidence(text)') < retention.index(
    'boolean fieldReadsUpgrade =')

# A05/A06 include Java/Kotlin invoke owners with exact prototypes; other
# diagnostic callers retain their existing filters. Collection and output caps
# both expose omissions. No guest calls are added to obtain this information.
all_invokes = parser.split('val allDumpInvokes =', 1)[1].split('var fieldsRead =', 1)[0]
for name in ('A05', 'A06'):
    assert f'dumpSignature.startsWith(engineDumpClass + ".{name}(")' in all_invokes
assert 'if (allDumpInvokes || (!rClass.startsWith("Ljava/") &&' in invokes
assert 'methodInvokesDropped++' in invokes
assert 'methodInvokesDropped)' in parser
assert '" invokes_dropped=" + dump.invokesDropped' in gateway
for marker in ('field_reads_6yp_v2', 'reader_lines_omitted=0', '"A05"', '"A06"'):
    assert marker in loader_src, marker
for path in root.rglob('*.kt'):
    assert '.'.join(('X', '6yp')) not in path.read_text(), path
assert 4000 + 4000 + 6000 + 4000 + 9000 + 8000 == 35000 < 60000
print('1.7.1 exact boolean readers, priority caps, A05/A06 invokes, retention and export source checks passed')

# 1.7.1: filter boilerplate before the per-field cap, keep exact identities,
# and emit every retained reader grouped by field with compact prototypes.
boilerplate = field_scan.split('private fun isBoilerplateFieldReader(', 1)[1].split(
    'private fun shortFieldType(', 1)[0]
for fragment in ('owner == engineDumpClass', 'owner != lifecycleStateClass',
                 '"<init>"', '"equals"', '"hashCode"', '"toString"', '"copy"',
                 r'"copy\$default"', 'Regex("component[1-9][0-9]*").matches(name)'):
    assert fragment in boilerplate, fragment
assert field_collection.index('!isBoilerplateFieldReader(') < field_collection.index('.record(')
field_report = field_scan.split('private fun describeFieldReads(', 1)[1]
assert field_report.index('for (field in 0..7)') < field_report.index('for (priority in 2 downTo 0)')
assert '4000' not in field_report and 'omitted++' not in field_report and '.take(' not in field_report
for fragment in ('descriptor.dropWhile', 'substringAfterLast', '"[]".repeat',
                 'Regex(', 'findAll(params)', '.joinToString(",")', 'shortFieldType(method.substringAfter'):
    assert fragment in field_scan, fragment
for fragment in ('val describeBudget = minOf(20000, maxOf(128, 59000 -',
                 'methodSection.toByteArray(Charsets.UTF_8).size -',
                 'stringSection.toByteArray(Charsets.UTF_8).size))'):
    assert fragment in loader_src, fragment
assert 'bytes + lb <= byteBudget - 64' in describe
for reader_bytes in (512, 4000, 12000, 20000):
    describe_bytes = min(20000, max(128, 59000 - 35000 - reader_bytes))
    assert 35000 + reader_bytes + describe_bytes <= 59000 < 60000
print('1.7.1 filtered compact readers, complete grouped output and adaptive describe budget source checks passed')

# 1.8.5: diagnostic-only entry bodies, callers and metadata. Exact owners,
# all overloads, no dependence on string discovery, and no new guest calls.
entry_marker = 'method_dump presence_entry_v1'
for fragment in ('private val presenceDumpClass = "LX/7Ub;"',
                 r'"Lcom/facebook/aura/gateway/HatchGatewayConnection\$GatewayConnectionEngineHost;"',
                 'prioritize(presenceDumpClass, "invoke", 1200)',
                 'prioritize(hostDumpClass, "A05", 900)', entry_marker,
                 'presenceTargets.count { dumps.containsKey(it) }',
                 'shortFieldReader(signature)', 'shortFieldReader(invoke)'):
    assert fragment in gateway, fragment
entry_match = matcher.split('if (clazz == presenceDumpClass || clazz == hostDumpClass)', 1)[1].split(
    'if (clazz == engineDumpClass)', 1)[0]
assert 'clazz == presenceDumpClass && name == "invoke"' in entry_match
assert 'clazz == hostDumpClass && name == "A05"' in entry_match
assert 'methodSignature(methodIdx)' in entry_match and 'access and' not in entry_match
for fragment in ('typeAt(classIdx) == presenceDumpClass ||', 'typeAt(classIdx) == hostDumpClass ||',
                 'val presenceMethodRefs = HashSet<Long>()',
                 'if (typeAt(classIdx) == presenceDumpClass) presenceMethodRefs.add(i)',
                 'presenceMethodRefs.isEmpty()', 'if (refIdx in presenceMethodRefs)',
                 'presenceCalls.size < 20', 'else presenceCallsDropped++',
                 'callerXrefs.presenceCallers.size < 60', 'else callerXrefs.presenceDropped++'):
    assert fragment in parser, fragment
assert invokes.index('if (refIdx in presenceMethodRefs)') < invokes.index('methodInvokes.size < 60')
for fragment in ('dumpSignature.startsWith(presenceDumpClass + ".")',
                 'dumpSignature.startsWith(hostDumpClass + ".A05(")'):
    assert fragment in all_invokes, fragment
entry_collection = parser.split('if (presenceCalls.isNotEmpty()', 1)[1].split('if (fieldsRead != 0', 1)[0]
for fragment in ('!classDesc.startsWith("Ltop/niunaijun/")',
                 'classDesc + "." + methodSignature(methodIdx)',
                 '!callerXrefs.presenceCallers.containsKey(key)'):
    assert fragment in entry_collection, fragment
for operation in ('xrefCandidates', 'strongClasses', 'tryPresenceOn', 'tryXrefMethod', '.invoke(',
                  '.newInstance(', '.get(null)', 'Class.forName(', '.isAccessible ='):
    assert operation not in entry_collection + entry_match, operation
for fragment in ('caller_xref presence_entry_v1', 'shortFieldReader(entry.key)', 'shortFieldReader(target)',
                 '2000 - 128', 'presence_entry callers_omitted=', 'target_lines_omitted='):
    assert fragment in caller_output, fragment
assert describe.index('"X.7Ub"') < describe.index('"' + manager + '"')
for fragment in ('"X.7Ub" -> 1000', 'type.simpleName', 'displayType(f.type)',
                 'displayType(m.returnType)', 'displayType(it)'):
    assert fragment in describe, fragment
entry_upgrade = retention.split('boolean presenceEntryUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{entry_marker}")' in entry_upgrade
assert f'!existing.contains("{entry_marker}")' in entry_upgrade
assert '|| presenceEntryUpgrade' in method_upgrade and '&& !presenceEntryUpgrade' in string_guard
assert retention.index('fieldReadsHaveEvidence(existing) && !fieldReadsHaveEvidence(text)') < retention.index(
    'boolean presenceEntryUpgrade =')
for fragment in (entry_marker, 'caller_xref presence_entry_v1', 'LX/7Ub;', 'X.7Ub',
                 'GatewayConnectionEngineHost;', 'checkin-trigger-v1920-'):
    assert fragment in loader_src + trigger, fragment
assert 'checkin-trigger-v172-' not in trigger + candidate
print('1.8.5 presence entry dumps, compact callers/metadata, bounded retention and unchanged 5s dispatch checks passed')

# 1.8.5: lease metadata/body/callers/string references are diagnostic only.
lease_marker = 'method_dump lease_entry_v1'
for fragment in ('listOf("X", "5sf").joinToString(".")',
                 'listOf("X", "1D4").joinToString(".")',
                 'leaseClassName.replace', 'leaseContextName.replace',
                 'linkedSetOf("presence_surface", "host_lease", "operation_lease")',
                 'name == "A00" && params.size == 3 && params[0] == leaseContextClass',
                 'params[1].startsWith("L") && params[1].endsWith("/HatchScreen;")',
                 'params[2] == "Ljava/util/Map;"',
                 'prioritize(leaseDumpClass, "A00", 2200)', lease_marker):
    assert fragment in gateway, fragment
for literal in ('X.6yp', 'X.5sf', 'X.1D4'):
    assert literal not in loader_src, literal
lease_match = matcher.split('if (clazz == leaseDumpClass)', 1)[1].split(
    'if (clazz == presenceDumpClass', 1)[0]
assert 'isLeaseDumpMethod(stringAt(u32(base + 4)), params)' in lease_match
for fragment in ('val leaseMethodRefs = HashSet<Long>()',
                 'typeAt(classIdx) == leaseDumpClass && name == "A00"',
                 'leaseMethodRefs.isEmpty()', 'leaseTargetIdx.isEmpty()',
                 'if (refIdx in leaseMethodRefs) callsLeaseA00 = true',
                 'if (raw in leaseStringTargets) leaseTargetIdx[si] = raw',
                 'leaseTargetIdx[sIdx]?.let { leaseStrings.add(it) }',
                 'dumpSignature.startsWith(leaseDumpClass + ".A00(")'):
    assert fragment in parser, fragment
assert invokes.index('if (refIdx in leaseMethodRefs)') < invokes.index('methodInvokes.size < 60')
lease_collection = parser.split('if ((callsLeaseA00 || leaseStrings.isNotEmpty())', 1)[1].split(
    'if (presenceCalls.isNotEmpty()', 1)[0]
for fragment in ('!classDesc.startsWith("Ltop/niunaijun/")',
                 'classDesc + "." + methodSignature(methodIdx)',
                 'callerXrefs.leaseCallers.record', 'callerXrefs.leaseStrings.getValue(target).record'):
    assert fragment in lease_collection, fragment
for operation in ('xrefCandidates', 'strongClasses', 'tryPresenceOn', 'tryXrefMethod',
                  '.invoke(', '.newInstance(', '.get(null)', 'Class.forName(', '.isAccessible ='):
    assert operation not in lease_collection + lease_match, operation
assert 'val leaseStrings = leaseTargets.associateWith { LeaseMethodRefs() }' in gateway
assert 'methods.size < 100' in gateway and 'else dropped++' in gateway
lease_output = gateway.split('private fun describeLeaseXrefs(', 1)[1].split(
    'private data class GatewayMethodDump(', 1)[0]
for fragment in ('shortFieldReader(signature)', '1000 - 96', 'refs_omitted=',
                 'section("caller_xref"', 'section("string_xref"', 'deadline_hit='):
    assert fragment in lease_output, fragment
assert 'StringBuilder(describeLeaseXrefs(callerXrefs, methodDeadlineHit))' in loader_src
assert describe.index('leaseClassName,') < describe.index('leaseContextName,') < describe.index('"X.7Ub"')
for fragment in ('leaseClassName -> 2000', 'leaseContextName -> 1200', 'type.simpleName'):
    assert fragment in describe, fragment
lease_upgrade = retention.split('boolean leaseEntryUpgrade =', 1)[1].split(';', 1)[0]
assert f'text.contains("{lease_marker}")' in lease_upgrade
assert f'!existing.contains("{lease_marker}")' in lease_upgrade
assert '|| leaseEntryUpgrade' in method_upgrade and '&& !leaseEntryUpgrade' in string_guard
assert retention.index('fieldReadsHaveEvidence(existing) && !fieldReadsHaveEvidence(text)') < retention.index(
    'boolean leaseEntryUpgrade =')
assert 'string_xref lease_entry_v1' in evidence
for fragment in (lease_marker, 'lease_entry_v1 target=', 'string_xref', 'refs_omitted=',
                 'host_lease', 'operation_lease', '5sf', '1D4', '/HatchScreen;', 'Ljava/util/Map;'):
    assert fragment in loader_src + trigger, fragment
assert 'checkin-trigger-v173-' not in trigger + candidate
print('1.8.5 lease entry probe, independent all-method string xrefs, retention and short-signature budgets passed')

# 1.8.5: host-only file metadata, independent of the unchanged guest worker.
inventory = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/GuestFilesInventory.kt').read_text()
for fragment in ('guest_files_v1', 'BEnvironment.getVirtualRoot()',
                 'BEnvironment.getDataDir("com.facebook.aura", it)',
                 'listOf("databases", "shared_prefs", "files")',
                 'Files.newDirectoryStream(', 'BasicFileAttributes::class.java, NOFOLLOW_LINKS',
                 'attrs.isSymbolicLink', 'path.toRealPath() != path', 'path.startsWith(root)',
                 'MAX_REPORT_BYTES = 16000', 'MAX_PROFILES = 16', 'MAX_USER_ENTRIES = 64',
                 'MAX_ENTRIES = 128', 'MAX_FILES = 40', 'MAX_DEPTH = 3', 'BUDGET_NS = 250_000_000L',
                 'while (!expired())', 'entries >= MAX_ENTRIES || files >= MAX_FILES',
                 'rows_omitted=', 'profiles_capped=', 'cache_dirs_skipped=', 'names_skipped=',
                 'depth_skipped=', 'deadline_hit=', 'attrs.size()', 'attrs.lastModifiedTime().toMillis()',
                 'counts=observed_lower_bounds', 'safeName(name)', 'rowBytes + row.length <= bytes - 256'):
    assert fragment in inventory, fragment
for operation in ('readBytes(', 'readText(', 'readLines(', 'InputStream', 'RandomAccessFile',
                  'newByteChannel(', 'newInputStream(', 'FileChannel', 'getSharedPreferences(',
                  'SQLiteDatabase', 'openDatabase(', 'FileInputStream', 'FileOutputStream',
                  '.write(', '.writeText(', '.mkdir', '.delete(', '.rename', '.setLastModified(',
                  '.message', 'Log.', 'printStackTrace', '.invoke(', '.newInstance(', 'NotificationChecks.'):
    assert operation not in inventory, operation
for fragment in ('val guestFiles = GuestFilesInventory.report()', 'utf8Size(guestFiles) + 2',
                 'return body + "\\n\\n" + guestFiles', 'MAX_REPORT_BYTES - reserveBytes'):
    assert fragment in sync_src, fragment
assert 'GuestFilesInventory' not in loader_src + keeper + checks + trigger
for path in (root / 'app/src').rglob('*.kt'):
    assert 'X.6yp' not in path.read_text(), path
for fragment in ('guest_files_v1', 'metadata_only=1', 'rows_omitted=', 'cache_dirs_skipped=',
                 'profiles_capped=', 'names_skipped=', 'age=mtime_bucket'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v174-' not in trigger + candidate
assert 60000 + 1024 + 16000 + 1024 < 112 * 1024
print('1.8.5 host guest-files metadata probe, bounded export reservation, privacy and release guards passed')

# 1.8.5: host SQLite diagnostics, no guest-side scheduling, writes or raw values.
offline = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/OfflineDatabaseProbe.kt').read_text()
for fragment in ('offline_db_v1', 'hatch_offline_conversation.db', 'SQLiteDatabase.OPEN_READONLY',
                 'SQLiteDatabase.NO_LOCALIZED_COLLATORS', 'if (!db.isReadOnly)',
                 'DatabaseErrorHandler { throw SQLiteDatabaseCorruptException() }',
                 'immutable=0', 'PRAGMA query_only=ON', 'PRAGMA query_only', 'PRAGMA busy_timeout=0',
                 'SELECT name FROM sqlite_master WHERE type=\'table\' LIMIT 9', 'PRAGMA table_info(',
                 'SELECT COUNT(*) FROM', "SELECT MAX(CASE WHEN typeof($col)='integer' THEN $col ELSE NULL END)",
                 'max_age=$bucket', 'cursor.getString(1) to cursor.getString(2)',
                 'type.uppercase(Locale.ROOT).contains("INT") && timeName(name)',
                 'SCHEMA_REPORT_BYTES = 3000', 'MAX_PROFILES = 16', 'MAX_USER_ENTRIES = 64',
                 'MAX_TABLES = 8', 'MAX_COLUMNS = 32', 'MAX_QUERIES = 96',
                 'BUDGET_NS = 1_000_000_000L', 'PROFILE_MS = 100L',
                 'rawQuery(sql, null, signal)', 'signal.cancel()', 'alarm.cancel(false)',
                 'future.get(1500L, TimeUnit.MILLISECONDS)', 'running.compareAndSet(false, true)',
                 'running.set(false)', 'profile_labels=report_local', 'SCHEMA_REPORT_BYTES - 512',
                 'BasicFileAttributes::class.java, NOFOLLOW_LINKS', 'attrs.isSymbolicLink',
                 'listOf("-wal", "-shm", "-journal")', 'path.toRealPath() != path',
                 'SQLiteDatabaseLockedException', 'SQLiteTableLockedException',
                 'SQLiteDatabaseCorruptException', 'OperationCanceledException',
                 'SQLiteAccessPermException', 'SQLiteCantOpenDatabaseException', 'SQLiteDiskIOException'):
    assert fragment in offline, fragment
for forbidden in ('execSQL(', 'OPEN_READWRITE', 'CREATE_IF_NECESSARY', 'immutable=1',
                  'wal_checkpoint', 'journal_mode', 'SQLiteOpenHelper', 'DefaultDatabaseErrorHandler',
                  '.getMessage(', '.message', 'Log.', 'printStackTrace', 'getBlob(', 'getDouble(',
                  'getSharedPreferences(', '.write', '.delete(', '.mkdir', 'SELECT *',
                  'NotificationChecks.', '.invoke(', '.newInstance('):
    assert forbidden not in offline, forbidden
assert 'OfflineDatabaseProbe' not in loader_src + keeper + checks + trigger
assert 'val offlineDb = OfflineDatabaseProbe.report()' in sync_src
assert 'utf8Size(guestFiles) + 2 + utf8Size(offlineDb) + 2' in sync_src
assert 'guestFiles + "\\n\\n" + offlineDb' in sync_src
assert 60000 + 1024 + 16000 + 15000 + 4 + 2 * 128 + 1024 < 112 * 1024
for fragment in ('offline_db_v1', 'hatch_offline_conversation.db', 'immutable=0',
                 'PRAGMA query_only=ON', 'PRAGMA table_info(', 'SELECT COUNT(*) FROM',
                 'SELECT MAX(CASE WHEN typeof(', 'max_age=', 'profile_labels=report_local'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v175-' not in trigger + candidate
print('1.8.5 read-only offline DB probe, cancellation, privacy, export and release guards passed')

# 1.8.5: polling startup/posting retired; dormant read utilities stay isolated from the 5s worker.
poll = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/OfflineMessagePoller.kt').read_text()
app = (root / 'app/src/main/java/top/niunaijun/blackboxa/app/App.kt').read_text()
sessions = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/SpaceSessions.kt').read_text()
for fragment in ('offline_poll_v1 disabled=1 notifications=0 content=0',
                 'fun start(context: Context) = Unit',
                 'hatch_offline_conversation.db', 'SQLiteDatabase.OPEN_READONLY',
                 'SQLiteDatabase.NO_LOCALIZED_COLLATORS', 'check(db.isReadOnly)',
                 'DatabaseErrorHandler { throw SQLiteDatabaseCorruptException() }',
                 'PRAGMA busy_timeout=0', 'PRAGMA query_only=ON', 'PRAGMA query_only',
                 'FROM offline_messages AS m', 'MAX(rid), MAX(stamp)',
                 "typeof(m.timestamp)='integer'", "typeof(m.role)!='text'", 'CASE lower(m.role)',
                 "WHEN 'user' THEN 0", "WHEN 'human' THEN 1", "WHEN 'system' THEN 2",
                 "WHEN 'assistant' THEN 3 ELSE 4", 'roles[3] + roles[4]',
                 'rid > CAST(? AS INTEGER) OR stamp > CAST(? AS INTEGER)',
                 'putLong(key + "rowid", next.rowid)', 'putLong(key + "timestamp", next.timestamp).commit()',
                 'counters.add("foreground_unknown")', 'tap_session',
                 'if (previous == null || reset)', 'counters.add("new", sample.candidates)',
                 'counters.add("ok")', 'counters.add("fail")', 'counters.add("notify")',
                 'roles_new ', '"unknown" to 0L', 'attrs.isSymbolicLink', 'NOFOLLOW_LINKS',
                 'listOf("-wal", "-shm", "-journal")'):
    assert fragment in poll, fragment
for forbidden in ('execSQL(', 'OPEN_READWRITE', 'CREATE_IF_NECESSARY', 'immutable=1',
                  'wal_checkpoint', 'journal_mode', 'SQLiteOpenHelper', 'DefaultDatabaseErrorHandler',
                  'getDouble(', 'cursor.getString(', 'SELECT *', 'm.content', 'm.json',
                  'm.title', 'm.snippet', 'Log.', '.message', 'printStackTrace',
                  'startForeground', 'startService(', 'WorkManager', 'AlarmManager', 'WakeLock',
                  'launchApk', '.mkdir', '.delete(', 'readText(', 'readBytes('):
    assert forbidden not in poll.replace('PreviewSource.message', ''), forbidden
for forbidden in ('newSingleThreadScheduledExecutor', 'scheduleWithFixedDelay', 'musespace-offline-poll',
                  'NotificationManager', 'Notification.Builder', 'PendingIntent', 'manager.notify(',
                  'fun post(', 'New message', 'musespace-offline:', 'getSharedPreferences(', 'BlackBoxCore'):
    assert forbidden not in poll, forbidden
assert 'OfflineMessagePoller' not in app
# The only runtime use is the fixed disabled status in diagnostic exports.
for path in (root / 'app/src').rglob('*.kt'):
    if path.name not in ('OfflineMessagePoller.kt', 'DiagnosticSync.kt'):
        assert 'OfflineMessagePoller' not in path.read_text(), path
assert 'it.user == user && it.state.phase == Phase.VISIBLE && it.live()' in sessions
assert 'OfflineMessagePoller' not in loader_src + keeper + checks + trigger
assert poll.index('putLong(key + "timestamp", next.timestamp).commit()') < poll.index('if (sample.candidates == 0L)')
assert 'val offlinePoll = OfflineMessagePoller.report()' in sync_src
assert 'utf8Size(offlinePoll) + 2' in sync_src and 'offlineDb + "\\n\\n" + offlinePoll' in sync_src
for fragment in ('offline_poll_v1 disabled=1 notifications=0 content=0', 'offline_messages', 'checkin-trigger-v1920-'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v176-' not in trigger + candidate
print('1.8.5 retired polling startup/posting, dormant reader privacy and release guards passed')

# 1.8.5: optional bounded preview and profile-specific home-shortcut PendingIntent.
preview = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/MessagePreview.kt').read_text()
shortcut_intent = (root / 'app/src/main/java/top/niunaijun/blackboxa/util/AppShortcutIntent.kt').read_text()
shortcut_util = (root / 'app/src/main/java/top/niunaijun/blackboxa/util/ShortcutUtil.kt').read_text()
shortcut_activity = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/ShortcutActivity.kt').read_text()
for fragment in ('MAX(CASE WHEN fresh AND kind IN (3,4) THEN rid END)',
                 "typeof(json) IN ('blob','text')", 'length(CAST(json AS BLOB)) BETWEEN 1 AND ${MessagePreview.MAX_BYTES}',
                 'FROM offline_messages WHERE rowid = CAST(? AS INTEGER) LIMIT 1',
                 'MessagePreview.extract(cursor.getBlob(0))', 'sample.copy(preview = preview, sessionId = sessionId,',
                 '"preview_ok" to 0L', '"preview_fallback" to 0L'):
    assert fragment in poll, fragment
for fragment in ('MAX_BYTES = 64 * 1024', 'MAX_CHARS = 120', 'MAX_DEPTH = 32', 'MAX_NODES = 2048',
                 'blob.size > MAX_BYTES', 'is JSONObject', 'is JSONArray',
                 'listOf("text", "content", "body", "message")', 'plain.take(MAX_CHARS)', 'isHighSurrogate()'):
    assert fragment in preview, fragment
for forbidden in ('Log.', 'printStackTrace', '.message', 'println(', 'writeText', 'writeBytes'):
    assert forbidden not in preview + poll.replace('PreviewSource.message', ''), forbidden
assert 'AppShortcutIntent.create(context, info.packageName, userID)' in shortcut_util
for fragment in ('ShortcutActivity::class.java', 'Intent.ACTION_MAIN', '.putExtra("pkg", packageName)', '.putExtra("userId", userId)'):
    assert fragment in shortcut_intent, fragment
assert 'if (targetUri == null)' in shortcut_activity and 'BlackBoxCore.get().launchApk(pkg, userID)' in shortcut_activity
assert 'MainActivity::class.java' not in poll and 'target_intent_uri' not in shortcut_intent
for fragment in ('length(CAST(json AS BLOB))',):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v177-' not in trigger + candidate
for path in root.rglob('*.kt'):
    assert 'X.' + '6yp' not in path.read_text(), path
print('1.8.5 bounded JSON preview, content-free diagnostics, shared home-shortcut profile taps and release assertions passed')

# 1.8.5: bounded decoding and independent structure-only JSON diagnostics.
payload = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/MessagePayload.kt').read_text()
shape = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/JsonShapeProbe.kt').read_text()
for fragment in ('MAX_DECODED_BYTES = 4 * MAX_BYTES', 'MAX_VARIANTS = 8', 'MAX_TRANSFORMS = 3',
                 'MAX_DEPTH = 32', 'GZIPInputStream', 'InflaterInputStream', 'Base64.decode',
                 'Charsets.UTF_8', 'Charsets.UTF_16LE', 'Charsets.UTF_16BE', 'newDecoder()',
                 'JSONTokener(text)', 'parser.nextValue()', 'parser.nextClean()', 'readBounded'):
    assert fragment in payload, fragment
for fragment in ('if (parsed) null else {', 'ProtobufPayload.parse(variant.bytes)',
                 'ProtobufPayload.longestText(variant.bytes, wire)', 'longest?.let(::clean)'):
    assert fragment in preview, fragment
for fragment in ('FROM offline_messages ORDER BY rowid DESC LIMIT 3', "typeof(role)!='text'",
                 "CASE lower(role) WHEN 'user' THEN 0 WHEN 'human' THEN 1",
                 'length(CAST(json AS BLOB))', 'hex(substr(CAST(json AS BLOB),1,1))',
                 'MAX_REPORT_BYTES = 12000', 'MAX_DEPTH = 4', 'MAX_NODES = 128',
                 'listOf("brace", "bracket", "other", "binary")', 'top=', 'paths_omitted=',
                 'type=', ' len=', 'safeKey(key)', 'MessagePayload.parse(text)'):
    assert fragment in shape, fragment
for forbidden in ('getString(', 'MessagePreview', 'Log.', 'printStackTrace', '.message',
                  'value.toString()', 'writeText(', 'writeBytes('):
    assert forbidden not in shape, forbidden
for fragment in ('json_shape_v1 structure_only=1 values=0 text=0 latest=3',
                 'query(JsonShapeProbe.SQL)', 'JsonShapeProbe.collect(it, shapeShare - HeadBytesProbe.PROFILE_REPORT_BYTES - 96, ::guard)',
                 'MAX_REPORT_BYTES = SCHEMA_REPORT_BYTES + JsonShapeProbe.MAX_REPORT_BYTES'):
    assert fragment in offline, fragment
for fragment in ('json_shape_v1', 'structure_only=1', 'paths_omitted=', 'ORDER BY rowid DESC LIMIT 3',
                 'checkin-trigger-v1920-'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v178-' not in trigger + candidate
assert 61024 + 16000 + 15000 + 1024 + 6 + 2 * 128 + 1024 < 112 * 1024
print('1.8.5 JSON shape privacy, depth/byte/export budgets, encoded previews and release assertions passed')

# 1.8.5: field-aware protobuf previews and value-free shapes; no raw wire fragment scan.
proto = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/ProtobufPayload.kt').read_text()
for fragment in ('MAX_DEPTH = 5', 'MAX_FIELDS = 2048', 'tag > 0xffffffffL',
                 'number == 0L', 'size > (end - pos).toLong()', 'part > 1',
                 'Charsets.UTF_8.newDecoder()', 'field.wire != 2', 'field.children',
                 'normalized.length > (longest?.length ?: 0)', 'humanText(text)',
                 'words.count { it.length >= 2 } >= 2', 'words.none { it.length > 24 }',
                 '(latin + cjk) * 100 >= count * 65',
                 'proto_shape_v1 values=0', 'field=${field.number} wire=${field.wire}',
                 'len=${bucket(field.length)}', 'fields_omitted='):
    assert fragment in proto, fragment
assert 'private fun printable(' not in preview
assert 'printableScan(' not in preview.split('fun extract(blob:', 1)[1]
assert 'ProtobufPayload.shape(wire, maxBytes - 32, guard)' in shape
proto_shape = proto.split('fun shape(', 1)[1]
for forbidden in ('longestText(', 'humanText(', 'newDecoder()', '.toString() + text', 'substring('):
    assert forbidden not in proto_shape, forbidden
for forbidden in ('Log.', 'printStackTrace', 'println(', '.message', 'writeText(', 'writeBytes('):
    assert forbidden not in proto, forbidden
for fragment in ('val sessionId: String?', 'SESSION_SQL', "typeof(session_id) IN ('text','integer')",
                 'length(CAST(session_id AS BLOB)) BETWEEN 1 AND 512',
                 'val sessionId = readSession(db, rowid)'):
    assert fragment in poll, fragment
assert 'sessionId' not in poll.split('internal class Counters {', 1)[1].split('fun report(): String = "offline_poll_v1 disabled=', 1)[0]
# Historical helpers are dormant in 1.9.8; production checks below
# enforce that neither their collection nor their report consumes origin's budget.
for fragment in ('proto_shape_v1', 'fields_omitted=', 'session_id', 'checkin-trigger-v1920-'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v179-' not in trigger + candidate
print('1.8.5 recursive protobuf previews, private structure/session fallback, bounded read-only DEX probes and retention checks passed')

# 1.8.5: session-matched thread previews and bounded header-only diagnostics.
head = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/HeadBytesProbe.kt').read_text()
for fragment in ('PreviewSource { snippet, title, message, fallback }',
                 "FROM offline_threads WHERE typeof(session_id) IN ('text','integer')",
                 'AND CAST(session_id AS TEXT) = ? ORDER BY rowid DESC LIMIT 1',
                 'arrayOf(sessionId)', 'MessagePreview.extractThread(cursor.getBlob(0))',
                 'listOf(PreviewSource.snippet, PreviewSource.title)',
                 'preview_source=${it.key} count=${it.value}', 'counters.preview('):
    assert fragment in poll, fragment
assert poll.index('readThreadPreview(db, sessionId, source) ?: continue') < poll.index('val preview = readPreview(db, rowid)')
for fragment in ('fun extractThread(', 'Charsets.UTF_8.newDecoder()', 'MessagePayload.parse(text)',
                 'ProtobufPayload.longestText(variant.bytes, wire)',
                 'ProtobufPayload.humanText(text)', 'blob.size > MAX_BYTES'):
    assert fragment in preview, fragment
for fragment in ('head_bytes_v1 magic_only=1 text=0', 'metrics=head16',
                 'HeadBytesProbe.queries', 'query(sql, HeadBytesProbe::collect)',
                 'HeadBytesProbe.PROFILE_REPORT_BYTES', 'out.append(shapes).append(heads)'):
    assert fragment in offline, fragment
for fragment in ('HEAD_BYTES = 16', 'PROFILE_REPORT_BYTES = 384',
                 '"json" to "offline_messages"', '"snippet" to "offline_threads"', '"title" to "offline_threads"',
                 'substr(CAST($column AS BLOB),1,16)', 'ORDER BY rowid DESC LIMIT 1',
                 'bytes.take(HEAD_BYTES)', 'entropy=$bucket', 'printable_ratio=', 'value in 32..126'):
    assert fragment in head, fragment
for forbidden in ('MessagePreview', 'MessagePayload', 'newDecoder', 'getString(', 'Log.', 'println(',
                  'printStackTrace', '.message', 'String(bytes', 'writeText', 'writeBytes'):
    assert forbidden not in head, forbidden
for fragment in ('head_bytes_v1', 'magic_only=1', 'printable_ratio=', 'entropy=',
                 'offline_threads', 'snippet', 'title'):
    assert fragment in candidate, fragment
assert 'checkin-trigger-v180-' not in trigger + candidate
print('1.8.5 thread previews, source counters, header magic privacy/budgets and release assertions passed')

# 1.8.5: reject uncertainty at every display boundary and keep probes passive.
for fragment in ('count < 8', 'symbols * 100 > count * 20', 'cjk * 100 >= count * 60',
                 'latin * 100 >= count * 60', 'point == 0xfffd', 'Character.isISOControl(point)'):
    assert fragment in proto, fragment
assert 'printableScan' not in preview
assert 'DEBOUNCE_MS' not in poll and 'notify_ms' not in poll and 'lastElapsed' not in poll
assert 'it.task(BlackBoxCore.getContext(), true) != null' in sessions
for fragment in ('session_link_v1', 'session_link_selected=', 'session_link_scheme ',
                 'getStringExtra(Ljava/lang/String;)Ljava/lang/String;', 'keyRegister == sessionRegister',
                 'proven.singleOrNull()', 'complete && dropped == 0',
                 'probe_correlate field=', 'probe_field ', 'probe_decision ', 'evidence_dropped=',
                 'probePriority', 'probeCallKind', 'probeClass.methods.remove(weakest.key)'):
    assert fragment in loader_src, fragment
assert 'budgetPresenceSection(stringSection + methodSection +' in loader_src
assert 'val body = StringBuilder(methodSection)' in loader_src
for fragment in ('sessionLinkExtra', 'target.putExtra(extra, sessionId)', 'session_extra_key',
                 'Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP'):
    assert fragment in shortcut_activity, fragment
for fragment in ('session_link_v1', 'session_extra_key'):
    assert fragment in loader_src + shortcut_activity, fragment
assert 'checkin-trigger-v181-' not in trigger + candidate
print('1.8.5 strict previews, reliable poll/tap gates, static session and presence v4 evidence passed')

# 1.8.5: true-notification DEX evidence, independent prioritized lease lanes,
# passive completion observations and protected export reservations.
checkin_probe = (root / 'app/src/main/java/top/niunaijun/blackboxa/view/main/CheckinProbe.kt').read_text()
static_probes = loader_src.split('// 1.8.5: bounded static evidence only.', 1)[1].split('private fun isLeaseDumpMethod', 1)[0]
for fragment in ('notification_post_v1', 'notification_control code_methods=', 'framework_calls=',
                 '"post", "builder", "channel", "pending_intent", "extras", "deep_link"',
                 'NotificationManager;', 'NotificationChannel;', 'PendingIntent;',
                 'channel_key=', 'importance=', 'relation=operand', 'message_kind=unknown',
                 'presence_probe_v4', 'lease_entry_control invokes=', '"A00", "A01", "A02", "release", "surface"',
                 'owner == "LX/6fe;"', 'surface_registration caller=', 'probeMethodPriority',
                 'values.remove(weakest.key)', 'line.toByteArray(Charsets.UTF_8).size'):
    assert fragment in static_probes, fragment
for forbidden in ('Class.forName', '.invoke(', '.get(null)', 'tryPresenceOn(', 'tryXrefOn(', 'loadClass('):
    assert forbidden not in static_probes, forbidden
for fragment in ('notificationCall(callerXrefs.notificationPost', 'leaseEntryCall(callerXrefs.presenceProbe.leaseEntry',
                 'scheme=$scheme relation=literal_xref', 'lease_pair caller=', 'relation=same_method_candidate',
                 'literalRegisters.clear(); numberRegisters.clear()'):
    assert fragment in loader_src, fragment
for fragment in ('checkin_probe_v2', 'checkin_enabled', 'android_id', 'last_checkin', 'last_success', 'last_attempt',
                 'mcs_state', 'mcs_connect', 'mcs_disconnect', 'mcs_reconnect', 'mcs_heartbeat',
                 'checkin_control', 'parsed=$parsed rows=$rows matched=$matched',
                 'OPEN_READONLY', 'NO_LOCALIZED_COLLATORS', 'DatabaseErrorHandler', 'PRAGMA query_only=ON',
                 'NOFOLLOW_LINKS', 'path.toRealPath() != path', 'MAX_ROWS = 256', 'MAX_FILE_BYTES = 131072',
                 'stop.set(true)', 'running.compareAndSet(false, true)', 'alarm.cancel(false)',
                 '!text.contains("<!")', 'resolveEntity', 'unobserved', 'mixed'):
    assert fragment in checkin_probe, fragment
for forbidden in ('contentResolver', 'getContentProvider', 'startService', 'sendBroadcast', 'loadClass',
                  'getSharedPreferences', 'writeText', 'writeBytes', 'execSQL', 'Log.', 'printStackTrace', '.message'):
    assert forbidden not in checkin_probe, forbidden
for fragment in ('probeMcsConnection(intent)',):
    assert fragment in proxy_am, fragment
for fragment in ('providerProcess == 0 || intent == null', 'CC_MCS_CONTROL=102', 'CC_MCS_STATE_OBSERVED=103',
                 'CC_MCS_CONNECTED=104', 'CC_MCS_DISCONNECTED=105', 'CC_MCS_CONNECTING=106', 'CC_MCS_UNKNOWN=107',
                 'checkinProbeCounters', 'current_state=unknown'):
    assert fragment in checks, fragment
for fragment in ('CheckinProbe.report() + NotificationChecks.checkinProbeCounters(ctx)',
                 'utf8Size(checkin) + 2', '+ "\\n\\n" + checkin', '192 * 1024'):
    assert fragment in sync_src, fragment
for fragment in ('checkin_probe_v2',
                 'mcs_connection broadcast_control=', 'checkin-trigger-v1920-'):
    assert fragment in candidate, fragment
for path in root.rglob('*.kt'):
    assert 'X.' + '6yp' not in path.read_text(), path
assert 'checkin-trigger-v182-' not in trigger
print('1.8.5 static notification posts, prioritized leases, passive checkin completion and privacy/control/budget guards passed')

# Historical helper checks follow; 1.9.8 production isolation is asserted below.
assert 'val legacyProbes: Boolean = false' in loader_src
assert 'CallerXrefScan(leaseStringTargets)' in scan
assert 'legacyProbes = true' not in loader_src
legacy_lanes = {
    'notificationBuilder': 'NotificationBuilderScan',
    'fcmEntry': 'FcmEntryScan',
    'notificationPost': 'NotificationPostScan',
    'notificationDump': 'NotificationDumpScan',
    'notificationModel': 'NotificationModelScan',
    'notificationCaller': 'NotificationCallerScan',
    'presenceProbe': 'PresenceProbeScan',
}
for lane, cls in legacy_lanes.items():
    assert f'val {lane} by lazy {{ {cls}() }}' in loader_src, lane
    assert f'callerXrefs.{lane}' not in scan, lane
for fragment in (
    'val legacyProbes = callerXrefs.legacyProbes',
    'if (legacyProbes && typeAt(classIdx) in notificationBuilderClasses)',
    'if (legacyProbes) notificationModelTarget(',
    'if (legacyProbes && typeAt(classIdx) in notificationCallerClasses',
    'val fcmGuest = legacyProbes &&',
    'val modelClass = legacyProbes &&',
    'if (legacyProbes && classDesc in notificationBuilderClasses)',
    'if (legacyProbes && classDesc in notificationCallerClasses)',
    'if (legacyProbes && classDesc in notificationDumpClasses)',
    'val namedProbe = legacyProbes &&',
    'val collectProbe = legacyProbes &&',
    'val staticGuest = legacyProbes &&',
    'if (legacyProbes && leaseStrings.any',
):
    assert fragment in parser, fragment
# Flow invokes must work without any legacy booleans or operand decoding.
flow_calls = parser.split('if (flowEmit || flowCaller) {', 1)[1].split(
    'if (fcmGuest || staticGuest || modelCaller || coroutineCaller)', 1)[0]
assert 'notificationFlowClass!!.call(' in flow_calls
assert '.caller(staticCaller, target, access, pc, op)' in flow_calls
for forbidden in ('literalRegisters', 'numberRegisters', 'notificationExtraKey', 'stringAt('):
    assert forbidden not in flow_calls, forbidden
# Retired rows cannot block a v1920 report refresh. Source upgrades precede flow retention.
for lane in ('PresenceProbe', 'NotificationPost', 'NotificationDump', 'NotificationModel',
             'NotificationCaller', 'FcmEntry', 'NotificationBuilder'):
    assert f'preserves{lane}' not in checks, lane
assert 'if (!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && !preservesNotificationFlow(existing, text)) return;' in retention

# Check candidate prefixes against Kotlin string assembly, not a guessed joined
# detail string; DEX stores interpolation prefixes as separate constants.
import ast
literal_prefixes = [s.split('$', 1)[0] for s in re.findall(r'"((?:\\.|[^"\\])*)"', loader_src)]
candidate_markers = [node.value.decode() for node in ast.walk(ast.parse(candidate))
                     if isinstance(node, ast.Constant) and isinstance(node.value, bytes)
                     and node.value.startswith((b'notif_flow_', b'method_dump notif_flow_',
                                                b'notif_source_', b'method_dump notif_source_',
                                                b'push_handler_', b'method_dump push_handler_',
                                                b'push_upstream_', b'method_dump push_upstream_',
                                                b'push_origin_', b'method_dump push_origin_'))]
assert candidate_markers
for marker in candidate_markers:
    assert any(marker in literal for literal in literal_prefixes), marker
# Retired probes are not release requirements: R8 can discard their helpers.
for marker in ('notif_builder_', 'fcm_entry_v1', 'presence_probe_v4', 'notif_caller_',
               'notif_model_', 'notification_post_v1', 'notification_dump_v1'):
    assert marker not in candidate, marker
assert 'checkin-trigger-v1920-' in trigger and 'checkin-trigger-v189-' not in trigger
assert 'range(182, 200)' in candidate
print('1.9.4 legacy collection/output disabled, independent flow invokes, retention migration and exact marker formats passed')

# 1.9.0: exact flow/model metadata and emit invoke xrefs; no guest execution.
flow_probe = loader_src.split('    // 1.8.9: exact flow/model DEX metadata only;', 1)[1].split('    private fun guestProbeOwner', 1)[0]
for fragment in ('const val flowOwner = "LX/29F;"', '"LX/4sB;", "LX/73x;", "LX/6gJ;"',
                 'listOf("field", "constructor", "emit", "invoke", "caller")',
                 'else listOf("field", "constructor"), 256)', 'name == "<init>"', 'flow && name == "emit"',
                 'notif_flow_signature $signature', 'notif_flow_invoke caller=$caller',
                 'notif_flow_caller caller=$caller', 'method_dump notif_flow_v1 found=',
                 'read_only=1 values=0 content=0 guest_invocation=0', 'targets.size < 256',
                 'callers.size < 256', 'identity in callers', '5000 else 1000',
                 'counts=observations zero_hits=not_proof_of_absence'):
    assert fragment in flow_probe, fragment
for forbidden in ('Class.forName', 'loadClass(', '.invoke(', '.get(null)', '.newInstance(',
                  'tryPresenceOn(', 'tryXrefOn(', 'MessagePreview', 'Log.', 'xrefCandidates', 'stringAt(',
                  'literalRegisters', 'notificationExtraKey'):
    assert forbidden not in flow_probe, forbidden
for fragment in ('val notificationFlow by lazy { NotificationFlowScan() }', 'val notificationFlowRefs = HashSet<Long>()',
                 'typeAt(classIdx) == NotificationFlowScan.flowOwner && name in setOf("<init>", "emit")',
                 'notificationFlowRefs.isEmpty()', 'classDesc in notificationFlowClasses',
                 'notif_flow_field $signature access=$access', 'notificationFlowClass?.method(',
                 'notificationFlowClass?.flow == true && flowMethodName == "emit"',
                 'if (flowEmit) notificationFlowClass!!.call(staticCaller, target, pc, op)',
                 'flowCaller && refIdx in notificationFlowRefs && op in 0x6e..0x78',
                 '(rName != "<init>" || op == 0x70 || op == 0x76)'):
    assert fragment in loader_src, fragment
assert scan.index('callerXrefs.notificationFlow.report(') < scan.index('callerXrefs.sessionLink.report(')
# Flow keeps its own report reservation, with no legacy probe reservations.
assert 9500 < 57900
assert 'val deadline = System.currentTimeMillis() + 60000' in scan
for fragment in ('preservesNotificationFlow(existing, text)', 'notificationFlowHasEvidence(text)',
                 '|| notificationFlowUpgrade', '&& !notificationFlowUpgrade'):
    assert fragment in checks, fragment
for marker in ('method_dump notif_flow_v1 found=', 'LX/29F;', 'LX/4sB;', 'LX/73x;', 'LX/6gJ;',
               'notif_flow_control owner=', 'notif_flow_field ', 'notif_flow_signature ',
               'notif_flow_invoke caller=', 'notif_flow_caller caller='):
    assert marker in loader_src, marker
assert 'checkin-trigger-v1920-' in trigger and 'checkin-trigger-v188-' not in trigger
assert 'range(182, 200)' in candidate
assert '0L, 5L, java.util.concurrent.TimeUnit.SECONDS' in start_probe
for path in (root / 'app').rglob('*.kt'):
    assert 'X.' + '6yp' not in path.read_text(), path
print('Historical helper: prioritized read-only flow/model metadata, emit invokes/callers, retention, exact marker formats and 5s dispatch passed')

# 1.9.1 source diagnostics still precede general scans, following the new handler
# reservation. Only DEX metadata/instruction references are collected.
source_probe = loader_src.split('    // 1.9.1: exact source DEX metadata only;', 1)[1].split(
    '    // 1.8.9: exact flow/model DEX metadata only;', 1)[0]
source_scan = parser.split('        fun scanNotificationSource(): Boolean {', 1)[1].split(
    '        // Exact field references, local to this DEX.', 1)[0]
for fragment in ('linkedSetOf("LX/2Ax;", "LX/2BF;")',
                 'linkedSetOf("LX/4sB;", "LX/73x;", "LX/6gJ;")',
                 'listOf("field", "constructor", "method", "invoke", "caller")',
                 'else listOf("caller"), 256)', '4000 else 1000',
                 'targets.size < 256', 'callers.size < 256', 'identity in callers',
                 'read_only=1 values=0 content=0 guest_invocation=0'):
    assert fragment in source_probe, fragment
for fragment in ('owner in NotificationSourceScan.sources ||',
                 'owner in NotificationSourceScan.models && name == "<init>"',
                 'for (sourcePass in listOf(true, false))',
                 'source != sourcePass', 'owner.startsWith("Ltop/niunaijun/")',
                 'notif_source_field $owner.$name:$type',
                 'if (source) entry!!.method(', 'if (source) entry!!.call(',
                 'refIdx in refs && op in 0x6e..0x78',
                 '(!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76)',
                 '.caller(caller, target, access, pc, op)', 'System.currentTimeMillis() >= deadline',
                 'require(opcodeLen(op) * 2 <= end - p)', 'if (!scanNotificationSource()) return 0L to true'):
    assert fragment in source_scan, fragment
for forbidden in ('Class.forName', 'loadClass(', '.invoke(', '.get(null)', '.newInstance(',
                  'tryPresenceOn(', 'tryXrefOn(', 'MessagePreview', 'Log.', 'literalRegisters',
                  'numberRegisters', 'notificationExtraKey', 'xrefCandidates', 'field.get',
                  'const-string', 'sessionLink'):
    assert forbidden not in source_probe + source_scan, forbidden
assert parser.index('if (!scanNotificationSource())') < parser.index('val stateFieldRefs') < parser.index('var si = 0L')
assert scan.index('callerXrefs.notificationSource.report(') < scan.index('callerXrefs.notificationFlow.report(')
assert 13000 + 9500 < 57900
for fragment in ('preservesNotificationSource(existing, text)', 'notificationSourceHasEvidence(text)',
                 '!notificationSourceUpgrade && !preservesNotificationFlow(existing, text)',
                 '!notificationSourceUpgrade && existing != null && presenceScanHasEvidence(existing)'):
    assert fragment in checks, fragment
for marker in ('method_dump notif_source_v1 found=', 'LX/2Ax;', 'LX/2BF;',
               'notif_source_control owner=', 'notif_source_field ', 'notif_source_signature ',
               'notif_source_invoke caller=', 'notif_source_caller caller='):
    assert marker in loader_src, marker
assert 'checkin-trigger-v1920-' in trigger and 'checkin-trigger-v190-' not in trigger
assert 'range(182, 200)' in candidate
print('Historical helper: source-before-flow read-only DEX scan, model constructor callers, retention and exact DEX marker formats passed')

# The 1.9.2 handler remains ahead of source/flow diagnostics, after upstream push.
# Instruction strings are fixed categories, with no raw literal/operand export.
push_probe = loader_src.split('    // 1.9.2: exact push-handler DEX metadata;', 1)[1].split(
    '    // 1.9.1: exact source DEX metadata only;', 1)[0]
push_scan = parser.split('        fun scanPushHandler(): Boolean {', 1)[1].split(
    '        // Run source diagnostics before general field/method/string scans.', 1)[0]
for fragment in ('const val owner = "Lcom/facebook/aura/notifications/push/AuraPushHandler;"',
                 'listOf("field", "constructor", "method", "invoke", "caller", "string"), 256)',
                 'push_handler_signature $signature', 'push_handler_invoke caller=$caller',
                 'push_handler_caller caller=$caller', 'push_handler_string caller=$caller',
                 'category=$category', 'stringCategory(value)', 'rows.report(12500)',
                 'read_only=1 values=0 content=0 guest_invocation=0', 'strings=categories_only',
                 'targets.size < 256', 'callers.size < 256', 'identity in callers'):
    assert fragment in push_probe, fragment
for fragment in ('owner == PushHandlerScan.owner', 'for (sourcePass in listOf(true, false))',
                 'source != sourcePass', 'owner.startsWith("Ltop/niunaijun/")',
                 'push_handler_field $owner.$name:$type', 'if (source) entry!!.method(',
                 'if (source) entry!!.call(', 'refIdx in refs && op in 0x6e..0x78',
                 '(!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76)',
                 'source && (op == 0x1a || op == 0x1b)', 'stringAt(stringIdx)',
                 'entry!!.constant(caller,', 'source && (op == 0xfc || op == 0xfd)',
                 'dynamic_call_site:', 'System.currentTimeMillis() >= deadline',
                 'require(opcodeLen(op) * 2 <= end - p)', 'if (!scanPushHandler()) return 0L to true'):
    assert fragment in push_scan, fragment
for forbidden in ('Class.forName', 'loadClass(', '.invoke(', '.get(null)', '.newInstance(',
                  'tryPresenceOn(', 'tryXrefOn(', 'MessagePreview', 'Log.', 'field.get',
                  'literalRegisters', 'numberRegisters', 'notificationExtraKey', 'xrefCandidates',
                  'sessionLink', 'append(value)', '$value', 'value.take('):
    assert forbidden not in push_probe + push_scan, forbidden
assert parser.index('if (!scanPushHandler())') < parser.index('if (!scanNotificationSource())')
assert scan.index('callerXrefs.pushHandler.report(') < scan.index('callerXrefs.notificationSource.report(')
assert 13500 + 13000 + 9500 < 57900
for fragment in ('preservesPushHandler(existing, text)', 'pushHandlerHasEvidence(text)',
                 '!pushHandlerHasEvidence(existing)',
                 '!pushUpstreamUpgrade && !pushHandlerUpgrade && !preservesNotificationSource(existing, text)',
                 '!pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && !preservesNotificationFlow(existing, text)',
                 '!pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && existing != null && presenceScanHasEvidence(existing)'):
    assert fragment in checks, fragment
for marker in ('method_dump push_handler_v1 found=',
               'Lcom/facebook/aura/notifications/push/AuraPushHandler;',
               'push_handler_control owner=', 'push_handler_field ', 'push_handler_signature ',
               'push_handler_invoke caller=', 'push_handler_caller caller=', 'push_handler_string caller=',
               'push_handler_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only'):
    assert marker in loader_src, marker
assert 'checkin-trigger-v1920-' in trigger and 'checkin-trigger-v191-' not in trigger
assert 'range(182, 200)' in candidate
assert '0L, 5L, java.util.concurrent.TimeUnit.SECONDS' in start_probe
assert 'CheckinProbe.report() + NotificationChecks.checkinProbeCounters(ctx)' in sync_src
print('Historical helper: push-handler-before-source read-only DEX scan, category privacy, retention, budgets, v1920 DEX marker formats and 5s dispatch passed')

# The 1.9.3 upstream push pass follows origin and precedes handler/source/flow.
# Instruction strings are fixed categories, with no raw literal/operand export.
upstream_probe = loader_src.split('    // 1.9.3: exact upstream push DEX metadata;', 1)[1].split(
    '    // 1.9.2: exact push-handler DEX metadata;', 1)[0]
upstream_scan = parser.split('        fun scanPushUpstream(): Boolean {', 1)[1].split(
    '        // Run push-handler diagnostics after upstream push.', 1)[0]
for fragment in ('const val owner = "LX/7UA;"',
                 'listOf("field", "constructor", "method", "invoke", "caller", "string"), 256)',
                 'push_upstream_signature $signature', 'push_upstream_invoke caller=$caller',
                 'push_upstream_caller caller=$caller', 'push_upstream_string caller=$caller',
                 'category=$category', 'stringCategory(value)', 'rows.report(9000)',
                 'read_only=1 values=0 content=0 guest_invocation=0', 'strings=categories_only',
                 'targets.size < 256', 'callers.size < 256', 'identity in callers'):
    assert fragment in upstream_probe, fragment
for fragment in ('owner == PushUpstreamScan.owner', 'for (sourcePass in listOf(true, false))',
                 'source != sourcePass', 'owner.startsWith("Ltop/niunaijun/")',
                 'push_upstream_field $owner.$name:$type', 'if (source) entry!!.method(',
                 'if (source) entry!!.call(', 'refIdx in refs && op in 0x6e..0x78',
                 '(!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76)',
                 'source && (op == 0x1a || op == 0x1b)', 'stringAt(stringIdx)',
                 'entry!!.constant(caller,', 'source && (op == 0xfc || op == 0xfd)',
                 'dynamic_call_site:', 'System.currentTimeMillis() >= deadline',
                 'require(opcodeLen(op) * 2 <= end - p)', 'if (!scanPushUpstream()) return 0L to true'):
    assert fragment in upstream_scan, fragment
for forbidden in ('Class.forName', 'loadClass(', '.invoke(', '.get(null)', '.newInstance(',
                  'tryPresenceOn(', 'tryXrefOn(', 'MessagePreview', 'Log.', 'field.get',
                  'literalRegisters', 'numberRegisters', 'notificationExtraKey', 'xrefCandidates',
                  'sessionLink', 'append(value)', '$value', 'value.take('):
    assert forbidden not in upstream_probe + upstream_scan, forbidden
assert parser.index('if (!scanPushUpstream())') < parser.index('if (!scanPushHandler())')
assert scan.index('callerXrefs.pushUpstream.report(') < scan.index('callerXrefs.pushHandler.report(')
assert 10000 + 13500 + 13000 + 9500 < 57900
for fragment in ('preservesPushUpstream(existing, text)', 'pushUpstreamHasEvidence(text)',
                 '!pushUpstreamHasEvidence(existing)',
                 '!pushUpstreamUpgrade && !preservesPushHandler(existing, text)',
                 '!pushUpstreamUpgrade && !pushHandlerUpgrade && !preservesNotificationSource(existing, text)',
                 '!pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && !preservesNotificationFlow(existing, text)',
                 '!pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && existing != null && presenceScanHasEvidence(existing)'):
    assert fragment in checks, fragment
for marker in ('method_dump push_upstream_v1 found=',
               'LX/7UA;',
               'push_upstream_control owner=', 'push_upstream_field ', 'push_upstream_signature ',
               'push_upstream_invoke caller=', 'push_upstream_caller caller=', 'push_upstream_string caller=',
               'push_upstream_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only'):
    assert marker in loader_src, marker
assert 'checkin-trigger-v1920-' in trigger and 'checkin-trigger-v192-' not in trigger
assert 'range(182, 200)' in candidate
assert '0L, 5L, java.util.concurrent.TimeUnit.SECONDS' in start_probe
assert 'CheckinProbe.report() + NotificationChecks.checkinProbeCounters(ctx)' in sync_src
print('Historical helper: upstream-push-before-handler read-only DEX scan, category privacy, retention, budgets, v1920 DEX marker formats and 5s dispatch passed')

# 1.9.10: the resolved push origin is the first diagnostic pass and export section.
# Instruction strings are fixed categories, with no raw literal/operand export.
origin_probe = loader_src.split('    // 1.9.10: resolve push-origin case from DEX types;', 1)[1].split(
    '    // 1.9.3: exact upstream push DEX metadata;', 1)[0]
origin_scan = parser.split('        fun scanPushOrigin(): Boolean {', 1)[1].split(
    '        // Run upstream push diagnostics after push origin.', 1)[0]
for fragment in ('const val owner = "LX/5uf;"',
                 'listOf("field", "constructor", "method", "invoke", "caller", "string"), 256)',
                 'push_origin_signature $signature', 'push_origin_invoke caller=$caller',
                 'push_origin_caller caller=$caller', 'push_origin_string caller=$caller',
                 'category=$category', 'stringCategory(value)', 'rows.report(byteBudget - 1000)',
                 'read_only=1 values=0 content=0 guest_invocation=0', 'strings=categories_only',
                 'targets.size < 256', 'callers.size < 256', 'identity in callers'):
    assert fragment in origin_probe, fragment
for fragment in ('ownerType in originTypeIds', 'for (sourcePass in if (chain.definitionsOnly) listOf(true) else listOf(true, false))',
                 'source != sourcePass', 'owner.startsWith("Ltop/niunaijun/")',
                 'push_origin_field $owner.$name:$type', 'if (entry != null) entry.method(',
                 'if (entry != null) entry.call(', 'refIdx in refs && op in 0x6e..0x78',
                 '(!targetSignature.startsWith("<init>(") || op == 0x70 || op == 0x76)',
                 'entry != null && (op == 0x1a || op == 0x1b)', 'stringAt(stringIdx)',
                 'entry.constant(caller,', 'entry != null && (op == 0xfc || op == 0xfd)',
                 'dynamic_call_site:', 'System.currentTimeMillis() >= deadline',
                 'require(opcodeLen(op) * 2 <= end - p)', 'if (!scanPushOrigin()) return 0L to true'):
    assert fragment in origin_scan, fragment
for forbidden in ('Class.forName', 'loadClass(', '.invoke(', '.get(null)', '.newInstance(',
                  'tryPresenceOn(', 'tryXrefOn(', 'MessagePreview', 'Log.', 'field.get',
                  'literalRegisters', 'numberRegisters', 'notificationExtraKey', 'xrefCandidates',
                  'sessionLink', 'append(value)', '$value', 'value.take('):
    assert forbidden not in origin_probe + origin_scan, forbidden
assert parser.index('if (!scanPushOrigin())') < parser.index('if (!scanPushUpstream())')
assert scan.index('callerXrefs.pushOrigin.report(') < scan.index('callerXrefs.pushUpstream.report(')
assert 11000 + 10000 + 13500 + 13000 + 9500 < 57900
for fragment in ('preservesPushOrigin(existing, text)', 'pushOriginHasEvidence(text)',
                 '!pushOriginHasEvidence(existing)',
                 '!pushOriginUpgrade && !preservesPushUpstream(existing, text)',
                 '!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !preservesNotificationSource(existing, text)',
                 '!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && !preservesNotificationFlow(existing, text)',
                 '!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && existing != null && presenceScanHasEvidence(existing)'):
    assert fragment in checks, fragment
for marker in ('method_dump push_origin_v1 found=',
               'LX/5uf;',
               'push_origin_control owner=', 'push_origin_field ', 'push_origin_signature ',
               'push_origin_invoke caller=', 'push_origin_caller caller=', 'push_origin_string caller=',
               'push_origin_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only'):
    assert marker in candidate, marker
assert 'checkin-trigger-v1920-' in trigger and 'checkin-trigger-v193-' not in trigger
assert 'range(182, 200)' in candidate
assert '0L, 5L, java.util.concurrent.TimeUnit.SECONDS' in start_probe
assert 'CheckinProbe.report() + NotificationChecks.checkinProbeCounters(ctx)' in sync_src
print('1.9.4 push-origin-first read-only DEX scan, category privacy, retention, budgets, v1920 DEX marker formats and 5s dispatch passed')

# Require exact prefix constants: joined descriptor/signature rows are not DEX literals.
origin_markers = [marker for marker in candidate_markers
                  if marker.startswith(('push_origin_', 'method_dump push_origin_'))]
assert len(origin_markers) == 13
for marker in origin_markers:
    assert marker in [literal.removesuffix(r'\n') for literal in literal_prefixes], marker
assert 'b"LX/5uf;"' in candidate
assert 'val pushOrigin = PushOriginScan()' in loader_src
assert retention.index('preservesPushOrigin(existing, text)') < retention.index('preservesPushUpstream(existing, text)')
assert 'fun stringCategory(value: String): String = PushHandlerScan.stringCategory(value)' in origin_probe
assert 'val deadline = System.currentTimeMillis() + 60000' in scan
for path in root.rglob('*.kt'):
    assert 'X.' + '6yp' not in path.read_text(), path
print('1.9.4 exact origin marker prefixes, first retention priority, shared deadline and Kotlin literal guard passed')

# 1.9.8: production runs only the read-only origin probe. Historical helpers
# above remain available to explicit JVM fixtures, never to lifecycle callbacks.
callbacks = loader_src.split('fun addLifecycleCallback()', 1)[1].split('private fun startMuseLifecycleProbe(', 1)[0]
assert 'startPushOriginProbe(packageName, processName, application)' in callbacks
assert 'enableMuseBackgroundPresence(' not in callbacks
assert 'startMuseLifecycleProbe(packageName, processName, application)' in callbacks
origin_start = loader_src.split('private fun startPushOriginProbe(', 1)[1].split('// Historical helpers below', 1)[0]
for fragment in ('pushOriginProbeStarted.compareAndSet(false, true)', 'isDaemon = true',
                 'musespace-push-origin-probe', 'info.sourceDir?', 'info.splitSourceDirs?',
                 'pushOriginDexSources(application.classLoader)', 'dex?.name?',
                 'scanDexMethods(sources, ArrayList(), LinkedHashMap())',
                 'recordPresenceCandidates(origin + metadata)'):
    assert fragment in origin_start, fragment
for forbidden in ('loadClass(', 'Class.forName', '.invoke(', '.newInstance(', '.get(null)',
                  'scanPresenceCandidates(', 'tryPresenceOn(', 'tryXrefMethod(', 'dex.entries()',
                  'MessagePreview', 'Log.', '.message', 'scheduleWithFixedDelay'):
    assert forbidden not in origin_start, forbidden
assert loader_src.count('enableMuseBackgroundPresence(') == 1  # dormant definition only
assert 'if (!scanPushOrigin()) return 0L to true' in parser
origin_exit = parser.index('if (!legacyProbes) return methodIdsSize to false')
assert parser.index('if (!scanPushOrigin())') < origin_exit < parser.index('fun scanPushUpstream()')
assert origin_exit < parser.index('val stateFieldRefs') < parser.index('var si = 0L')
production_report = scan.split('if (!callerXrefs.legacyProbes) {', 1)[1].split('        var omitted = 0', 1)[0]
for fragment in ('PUSH_ORIGIN_SCAN_MODE + inventory.report()',
                 'NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES -',
                 'metadata.toByteArray(Charsets.UTF_8).size',
                 'return Triple(metadata, attachReport + callerXrefs.pushOrigin.report(',
                 'originBudget - 14000) + scanPushReferences(unique, inventory = inventory), emptyList())'):
    assert fragment in production_report, fragment
assert production_report.count('.report(') == 3
assert 'rows.report(byteBudget - 1000)' in origin_probe
for lane, cls in dict(legacy_lanes, pushUpstream='PushUpstreamScan', pushHandler='PushHandlerScan',
                      notificationSource='NotificationSourceScan', notificationFlow='NotificationFlowScan',
                      sessionLink='SessionLinkScan').items():
    assert f'val {lane} by lazy {{ {cls}() }}' in loader_src, lane
for marker in ('method_dump gateway_entry_v1', 'method_dump lifecycle_dispatch_v1',
               'method_dump presence_entry_v1', 'method_dump lease_entry_v1',
               'method_dump push_upstream_v1', 'method_dump push_handler_v1',
               'method_dump notif_source_v1', 'method_dump notif_flow_v1',
               'caller_xref', 'field_reads_6yp_', 'session_link_selected='):
    assert marker not in candidate, marker
assert 'boolean pushOriginUpgrade = originOnlyReport || (' in retention
assert retention.index('if (!chainUpgrade && !preservesPushOrigin(existing, text)) return;') < retention.index('boolean originOnlyReport')
assert 'if (!originOnlyReport) return;' in retention
assert 'existing.contains("scan_complete=1") && !text.contains("scan_complete=1")' in retention
assert 'checkin-trigger-v1920-' in trigger
assert 'range(182, 200)' in candidate
assert '0L, 5L, java.util.concurrent.TimeUnit.SECONDS' in start_probe
assert 'CheckinProbe.report() + NotificationChecks.checkinProbeCounters(ctx)' in sync_src
print('1.9.8 origin-only startup/DEX passes/report budget, no guest invocation, retired release requirements, retention, v1920 markers, counters and 5s dispatch passed')

# 1.9.10: discover the actual spelling case-insensitively in the type table.
# Every lane uses the resulting IDs; reported descriptors preserve DEX identity.
for fragment in ('fun ownerDescriptor(value: String)', 'name.replace(\'.\', \'/\')',
                 'if (value.startsWith("[")) return value',
                 'fun matchesOwner(value: String): Boolean = ownerDescriptor(value).equals(owner, ignoreCase = true)',
                 'private val resolvedDescriptors = sortedSetOf<String>()',
                 'fun typeReference(descriptor: String): Boolean',
                 'if (!matchesOwner(descriptor)) return false',
                 'resolvedDescriptors.add(descriptor)', 'typeRefs++',
                 'if (descriptor != normalized) normalizedTypeRefs++',
                 'if (normalized != owner) caseOnlyTypeRefs++',
                 'push_origin_match_v1 dex_files=', 'normalized_type_refs=',
                 'case_only_type_refs=', 'method_refs=', 'class_defs=', 'case_sensitive=0',
                 'push_origin_resolution_v1 requested_descriptor=$owner resolved_descriptor=',
                 'resolvedDescriptors.joinToString(",").ifEmpty { "none" }',
                 'candidates=${resolvedDescriptors.size}'):
    assert fragment in origin_probe, fragment
for fragment in ('val originTypeIds = HashSet<Long>()',
                 'if (!chain.chainOnly) origin.typeReference(descriptor)',
                 'origin.methodRefs++', 'it.classDefs++'):
    assert fragment in parser, fragment
assert parser.index('if (!chain.chainOnly) origin.typeReference(descriptor)') < parser.index('fun scanPushOrigin()')
assert origin_scan.count('ownerType in originTypeIds') == 2
assert 'owner == PushOriginScan.owner' not in origin_scan
assert 'ignoreCase' not in origin_scan
origin_preservation = checks.split('private static boolean preservesPushOrigin(', 1)[1].split(
    'private static boolean pushUpstreamHasEvidence(', 1)[0]
assert 'line.matches("push_origin_(field|signature|invoke|caller|string) .*")' in origin_preservation
assert 'b"push_origin_match_v1 dex_files="' in candidate
assert 'b"push_origin_resolution_v1 requested_descriptor="' in candidate
assert 'b" resolved_descriptor="' in candidate
assert 'b" case_sensitive=0' in candidate
assert 'push_origin_scan_v1920' in loader_src and 'push_origin_scan_v1920' in checks
print('1.9.10 case-insensitive origin type resolution, actual descriptors, shared lane IDs, counters, retention and candidate markers passed')

# 1.9.14 also retires the local 1.9.10 checkin marker from release DEX.
assert 'checkin-trigger-v1910-' not in trigger + candidate
assert 'for version in (*range(182, 200), 1910, 1911, 1912, 1913, 1914, 1915, 1916, 1917):' in candidate

# 1.9.12 production uses two passes, prioritizes all roots, and reports omissions.
for fragment in ('for (pass in 0..1)', 'chain.classesScanned++', 'class_percent=',
                 'target_dex', 'sources_completed=', 'one_hop_target_cap',
                 'push_origin_entry_caller source='):
    assert fragment in loader_src, fragment
assert 'val pushChain = PushChainScan()' in loader_src
assert 'chainUpgrade' in retention and 'previousChain && !chainReport' in retention
assert '.replace("scan_complete=1", "scan_complete=0")' in checks
print('1.9.12 new-target priority, cross-DEX passes, explicit completeness and cache migration guards passed')

# 1.9.14 reference discovery is independent of retained origin/chain time and space.
reference_acquisition = loader_src.split('private fun scanPushReferences(', 1)[1].split('private fun scanDexMethods(', 1)[0]
reference_parser = parser.split('callerXrefs.referenceProbe?.let { scan ->', 1)[1].split('// 1.9.10:', 1)[0]
reference_model = loader_src.split('private class PushReferenceScan {', 1)[1].split('private class PushChainScan', 1)[0]
for fragment in ('budgetMs: Long = 60000', 'scan.pass = pass', 'for (pass in 0..1)',
                 'entry.name.endsWith(".dex", ignoreCase = true)', 'scan.inventoryComplete = false',
                 'metadata.skippedEntries', 'external_or_missing_or_unscanned'):
    assert fragment in reference_acquisition, fragment
for fragment in ('op in 0x60..0x66 && ref in singletonFields', 'singletonReader || hop',
                 'ref in upstreamFields', 'ref in upstreamTypes', 'ref in upstreamMethods',
                 '"Ak5_callback" else "other_entry"', 'kind=field_declaration', 'kind=supertype'):
    assert fragment in reference_parser, fragment
for fragment in ('name.equals("A00", ignoreCase = true)', 'const val REPORT_BYTES = 24000',
                 'classes_scanned=', 'class_percent=', 'source_inventory_complete=', 'scan_complete=',
                 'lines_omitted=', 'row_cap', 'line_byte_cap', 'output_budget', 'one_hop_target_cap'):
    assert fragment in reference_model, fragment
assert 'PRESENCE_CANDIDATE_MAX_BYTES - PushReferenceScan.REPORT_BYTES -' in production_report
assert 128000 - 44000 - 24000 == 60000
assert 128000 + 1024 + 16000 + 15000 + 12000 + 1024 + 6 + 2 * 128 + 1024 < 192 * 1024
for forbidden in ('loadClass(', 'Class.forName', '.newInstance(', '.get(null)', 'Log.', '.message'):
    assert forbidden not in reference_acquisition + reference_parser + reference_model, forbidden
assert 'referenceUpgrade' in retention and 'previousReferences && !referenceReport' in retention
assert 'push_refs_(singleton|upstream)_(reference|signature|invoke|resolution|unresolved)' in retention
print('1.9.14 reference matching, independent acquisition/output budgets, explicit completeness and cache retention passed')

# 1.9.20: exact identities, priority definitions, independent lanes and bounded reports.
attach_model = loader_src.split('private class AttachUpstreamScan(', 1)[1].split('private data class ProbeValue', 1)[0]
attach_acquisition = loader_src.split('private fun scanAttachUpstream(', 1)[1].split('private fun scanDexMethods(', 1)[0]
attach_parser = parser.split('callerXrefs.attachUpstreamProbe?.let { scan ->', 1)[1].split('callerXrefs.referenceProbe?.let', 1)[0]
for fragment in ('budgetMs: Long = 32000', 'System.currentTimeMillis() + budgetMs', 'for (pass in 0..2)',
                 'scan.pass = pass', 'scan.inventoryComplete = false', 'metadata.skippedEntries',
                 'entry.name.endsWith(".dex", ignoreCase = true)', 'external_or_missing_or_unscanned',
                 'scanAttachLane(inventory, lane, budgetMs / AttachUpstreamScan.lanes.size)',
                 'AttachUpstreamScan(lane)', 'passDeadlineHit = false',
                 'when (pass) { 0 -> 3; 1 -> 6; else -> 1 }'):
    assert fragment in attach_acquisition, fragment
for fragment in ('const val REPORT_BYTES = 44000', 'classes_scanned=', 'class_percent=',
                 'inventory_classes_scanned=', 'hop_classes_scanned=', 'source_inventory_complete=',
                 'acquisition_complete=', 'scan_complete=', 'lines_omitted=', 'row_cap',
                 'line_byte_cap', 'output_budget', 'one_hop_target_cap', 'depth_limit=1',
                 'read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0',
                 'provenance=basic_block_static', 'registration=argument_reference_only',
                 'dynamic_dispatch=not_inferred', 'zero_hits=not_proof_of_absence',
                 'actual == requested', 'owner == HANDLER && name == "Ak5" && result == "V" && params.size == 3',
                 'simple(params[0], "PushInfraMetaData")', 'params[1] == "Ljava/lang/String;"', 'params[2] == "Lorg/json/JSONObject;"',
                 'const val MODEL = "LX/73x;"', 'const val PUSH_MODEL = "LX/6V0;"',
                 'val lanes = listOf("ak5", "a02", "6v0", "5v1", "a06", "73x", "attach")', 'val upstreamRoots', 'val attachRoots',
                 'val limits = if (lane == "attach")'):
    assert fragment in attach_model, fragment
for fragment in ('AttachUpstreamScan.ak5(owner, m.name, m.params, m.result)',
                 'caller == requested', 'resolution(lane, requested, caller)',
                 'requested=$request resolved=$actual case_sensitive=1',
                 '"handler_invoke"', '"upstream_invoke"', '"upstream_definition"',
                 '"model_new"', '"model_constructor"', '"json_model_factory"', '"json_model_builder"',
                 'scan.pass == 2 && matched.isEmpty()', 'pc in directSites.getValue(lane)',
                 'source_type=$actualType origin=$source', '"parameter:$param"', '"field:$target"',
                 '"new_instance:pc$pc:$type"', '"invoke_result:pc$pc:${target.full}"',
                 '"constant:redacted"', '"unknown_exception_flow"', 'registers.clear()',
                 'scan.pass == 0 && !priorityOwner', '"$location $caller" in scan.priorityMethods',
                 'if (fo == "LX/5v1;") reference', '"run_definition"', '"scheduling_definition"',
                 '"scheduling_invoke"', '"release_definition"', '"release_invoke"',
                 'attach_push_field lane=', 'attach_push_method lane=', 'attach_push_field_access lane=',
                 'attach_push_control lane=', 'attach_push_schedule lane='):
    assert fragment in attach_parser, fragment
assert 'AttachUpstreamScan.REPORT_BYTES -' in production_report
assert 'attachReport + callerXrefs.pushOrigin.report' in production_report
assert loader_src.index('val attachReport = if (!callerXrefs.legacyProbes) scanAttachUpstream(unique, inventory = inventory)') < loader_src.index('val deadline = System.currentTimeMillis() + 60000', loader_src.index('private fun scanDexMethods('))
assert parser.index('callerXrefs.attachUpstreamProbe?.let') < parser.index('callerXrefs.referenceProbe?.let')
assert 'val legacyProbes: Boolean = false' in loader_src
for forbidden in ('loadClass(', 'Class.forName', '.newInstance(', '.get(null)', 'Log.', '.message',
                  'tryPresenceOn(', 'tryXrefMethod(', 'MessagePreview', 'NotificationManager',
                  'equals("Ak5", true)', 'case_sensitive=0', 'AttachUpstreamScan.attachOwner(fo)'):
    assert forbidden not in attach_model + attach_acquisition + attach_parser, forbidden
assert 'attachUpgrade || referenceUpgrade' in retention
assert 'previousAttach && !attachReport' in retention
assert 'attach_push_(reference|argument|signature|invoke|resolution|unresolved|field|method|field_access|control|schedule)' in retention
for marker in ('attach_push_coverage_v1920 classes_scanned=', 'attach_push_v1920 read_only=1',
               'attach_push_reference lane=', 'attach_push_argument lane=', 'attach_push_signature lane=',
               'attach_push_resolution lane=', 'attach_push_invoke lane=', 'attach_push_one_hop lane=',
               'attach_push_field lane=', 'attach_push_schedule lane=', 'run_definition',
               'scheduling_invoke', 'release_invoke', 'upstream_invoke', 'LX/6V0;'):
    assert marker in candidate, marker
assert 'exit_link_v1915' in sync_src and 'b"exit_link_v1915"' in candidate
assert '0L, 5L, java.util.concurrent.TimeUnit.SECONDS' in start_probe
assert 'v1918' not in loader_src + trigger + checks
print('1.9.20 exact Aura/73x prototypes, A02/6V0 upstream, priority lanes, bounded attach/release output, markers and passive boundaries passed')

# 1.9.20: one inventory gates every production acquisition path.
inventory = loader_src.split('private fun inventoryTargetDex(', 1)[1].split('private fun scanPushReferences(', 1)[0]
inventory_parser = parser.split('if (metadata.inventoryOnly) {', 1)[1].split('callerXrefs.attachUpstreamProbe?.let', 1)[0]
for fragment in ('metadata.targetOwners.isNotEmpty()', 'selected[dexIndex] = metadata.inventoryClasses',
                 'source.copy(targetDex = selected, inventorySource = sourceIndex)', 'scope=class_defs_only'):
    assert fragment in inventory + loader_src, fragment
assert 'methodAt(' not in inventory_parser and 'codeOff' not in inventory_parser
for fragment in ('metadata.inventoryClasses = classDefsSize', 'typeAt(u32(classDefsOff',
                 'AttachUpstreamScan.priorityOwner(owner, null)'):
    assert fragment in inventory_parser, fragment
for acquisition in (scan, reference_acquisition, attach_acquisition):
    assert 'source.targetDex' in acquisition
assert 'scanAttachUpstream(unique, inventory = inventory)' in scan
assert 'scanPushReferences(unique, inventory = inventory)' in scan
assert 'val unique = inventory.sources' in scan
for fragment in ('callback_registration', 'actualType == AttachUpstreamScan.HANDLER',
                 'for (ci in priorityClasses + otherClasses)', 'classMethods.sortedBy',
                 'scan.pass == 0 && owner == "LX/5v1;"', 'scan.details.getValue(attachLane)'):
    assert fragment in attach_parser, fragment
assert 'denominator=target_dex scope=target_dex' in attach_model
assert '"ak5", "a02", "6v0", "5v1", "a06", "73x", "attach"' in retention
assert 'v1919' not in loader_src + trigger + checks
print('1.9.20 class-definition inventory, target-only production acquisition, four priority budgets and release reservation passed')
