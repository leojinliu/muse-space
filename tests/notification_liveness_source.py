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
assert 'versionCode = 490' in (root / 'build.gradle').read_text()
assert 'versionName = "1.3.60"' in (root / 'build.gradle').read_text()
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

assert "xVersion = '1.3.60'" in (root / "build.gradle").read_text()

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
