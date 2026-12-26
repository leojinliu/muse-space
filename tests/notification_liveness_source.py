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
for item in ('isPowerSaveMode', 'isDeviceIdleMode', 'isInteractive', 'isIgnoringBatteryOptimizations', 'ACTION_BATTERY_CHANGED'):
    assert item in power
assert 'versionCode = 481' in (root / 'build.gradle').read_text()
assert 'versionName = "1.3.51"' in (root / 'build.gradle').read_text()
print('notification liveness source checks passed')
