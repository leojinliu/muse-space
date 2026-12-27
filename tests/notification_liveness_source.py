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
assert 'versionCode = 489' in (root / 'build.gradle').read_text()
assert 'versionName = "1.3.59"' in (root / 'build.gradle').read_text()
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

assert "xVersion = '1.3.59'" in (root / "build.gradle").read_text()
