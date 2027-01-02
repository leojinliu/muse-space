"""Inspect actual R8 output with SDK 35 tools. Run from the project root."""
import os,re,subprocess,sys,zipfile
from pathlib import Path
apk=Path(sys.argv[1]) if len(sys.argv)>1 else Path("app/build/outputs/apk/release/MuseSpace-1.9.20-UNSIGNED.apk")
sdk=Path(os.environ['ANDROID_HOME'])/'build-tools'/'35.0.0'
def run(tool,*args):
    return subprocess.check_output([sdk/tool,*args]).decode(errors="replace")
info=run('aapt','dump','badging',apk)
pkg='com.local.musespace'
ns='top.niunaijun.blackboxa.view.main.'
assert "package: name='com.local.musespace' versionCode='600' versionName='1.9.20'" in info
assert 'application-debuggable' not in info and "native-code: 'arm64-v8a'" in info
assert "application-label:'Muse Space'" in info and f"launchable-activity: name='{ns}WelcomeActivity'" in info
print("PASS package, version, release, launch activity, label and ABI")
xml=run('aapt','dump','xmltree',apk,'AndroidManifest.xml')
assert 'spacetrace' not in xml and '${' not in xml
authorities=re.findall(r'android:authorities\(.*?\)="([^"]+)"',xml)
assert len(set(authorities))==len(authorities)==54
assert set(authorities)=={pkg+'.proxy_content_provider_'+str(i) for i in range(50)}|{pkg+'.blackbox.FileProvider',pkg+'.blackbox.SystemCallProvider',pkg+'.androidx-startup',pkg+'.blackbox.attachments'}
for component in ['AttachmentActivity','AttachmentProvider']:
    block,=[b for b in re.split(r'^      E: ',xml,flags=re.M) if '"top.niunaijun.blackbox.'+component+'"' in b]
    assert re.search(r'android:exported\(.*?\)=\(type 0x12\)0x0\b',block)
    assert 'intent-filter' not in block
    if component=='AttachmentProvider':
        assert re.search(r'android:grantUriPermissions\(.*?\)=\(type 0x12\)0x0\b',block)
        assert 'grant-uri-permission' not in block
print('PASS 54 provider authorities and private attachment components')
for name in [ns+'DualEntryActivity','top.niunaijun.blackbox.ColdWindowService']:
    block,=[b for b in re.split(r'^      E: ',xml,flags=re.M) if '"'+name+'"' in b]
    assert re.search(r'android:enabled\(.*?\)=\(type 0x12\)0xffffffff',block)
    assert re.search(r'android:exported\(.*?\)=\(type 0x12\)0x0\b',block)
    assert 'intent-filter' not in block
    if 'Activity' in name:
        for k in ('excludeFromRecents','noHistory'):assert re.search(r'android:'+k+r'\(.*?\)=\(type 0x12\)0xffffffff',block)
print('PASS private enabled pin activity and window endpoint')
assert ns+'ShortcutActivity' in xml
service, = [block for block in re.split(r'^      E: ',xml,flags=re.M) if '"'+ns+'DiagnosticJob"' in block]
assert 'android.permission.BIND_JOB_SERVICE' in service and 'intent-filter' not in service
assert re.search(r'android:exported\(.*?\)=\(type 0x12\)0x0\b',service)
assert 'android.permission.RECEIVE_BOOT_COMPLETED' in info
print('PASS private diagnostic service and reboot permission')
perms=lambda s:sorted(r for r in s.splitlines() if r.startswith('uses-permission'))
assert len(perms(info))==25
if len(sys.argv)>2:
    prev=run('aapt','dump','badging',sys.argv[2]).replace(pkg+'.spacetrace',pkg)
    assert perms(info)==perms(prev)
    print('PASS permission parity against supplied comparison APK')
run('zipalign','-c','-P','16','4',apk)
signed=subprocess.run([sdk/'apksigner','verify','--print-certs',apk],capture_output=True,text=True)
assert signed.returncode and 'Missing META-INF/MANIFEST.MF' in signed.stderr+signed.stdout
assert b'APK Sig Block 42' not in apk.read_bytes()
with zipfile.ZipFile(apk) as z:
    assert z.testzip() is None and not any(re.match(r'META-INF/[^/]+\.(RSA|SF|DSA|EC)$',n,re.I) for n in z.namelist())
    assert 'lib/arm64-v8a/libblackbox.so' in z.namelist()
    dex=b''.join(z.read(n) for n in z.namelist() if n.endswith('.dex'))
print('PASS ZIP integrity, native library, alignment and no signature')
for name in [b"musespace-push-origin-probe",
             b"presence-candidates-v1", b"Presence candidates", b"recordPresenceCandidates",
             b"diagnostics truncated to fit export limit", b"skipped_entries=",
             b"guest_files_v1", b"metadata_only=1", b"rows_omitted=", b"cache_dirs_skipped=",
             b"profiles_capped=", b"names_skipped=", b"age=mtime_bucket",
             b"offline_db_v1", b"hatch_offline_conversation.db", b"schema_counts_age_only=1",
             b"immutable=0", b"PRAGMA query_only=ON", b"PRAGMA table_info(",
             b"SELECT COUNT(*) FROM", b"SELECT MAX(CASE WHEN typeof(", b"max_age=",
             b"profile_labels=report_local", b"musespace-offline-db", b"musespace-offline-db-deadline",
             b"offline_poll_v1 disabled=1 notifications=0 content=0", b"offline_messages",
             b"length(CAST(json AS BLOB))",
             b"json_shape_v1", b"structure_only=1", b"paths_omitted=", b"ORDER BY rowid DESC LIMIT 3",
             b"Ljava/util/zip/GZIPInputStream;", b"Ljava/util/zip/InflaterInputStream;", b"Landroid/util/Base64;",
             b"checkin-trigger-v1920-", b"6yp", b"A06", b"A03", b"A00",
             b"com.facebook.aura.gateway.service.HatchGatewayServiceManager",
             b"musespace-lifecycle-probe", b"muse-lifecycle-state-v1", b"lifecycle_state_v1 global samples=",
             b"A00-A07=", b"cnf/no_method/null_conn/null_state/access/invoke/other=",
             b"lifecycle_dispatch_v1 global ok/skipped_off=",
             b"cnf/no_method/null_engine/access/invoke/other=", b"A02", b"0ve",
             b"com.facebook.aura.gateway.connection.ConnectionEngine",
             b"com.facebook.aura.gateway.connection.ConnectionEvent$LifecycleChanged"]:
    assert name in dex, name
for marker in (b"proto_shape_v1", b"fields_omitted=", b"session_id"):
    assert marker in dex, marker
print("PASS 1.9.4 protobuf structure and session fallback")
for marker in (b"head_bytes_v1", b"magic_only=1", b"printable_ratio=", b"entropy=",
               b"offline_threads", b"snippet", b"title"):
    assert marker in dex, marker
print("PASS 1.9.4 bounded header magic and offline thread structure")
assert b"skipPresence" not in dex
for method in (b"registerFrameCommitCallback", b"unregisterFrameCommitCallback"):
    assert method in dex, method
print("PASS Space entrance frame commit and cancellation in release DEX")
for marker in (b"muse-source-v1", b"muse-background-v1", b"window_no_visible_result",
               b"notify_fcm_stack", b"notify_unknown", b"notify_ws_stack", b"notify_sync_stack",
               b"reg_reply_request_forwarded", b"background_600s", b"background_1800s_late"):
    assert marker in dex, marker
print('PASS notification evidence and extended sampling in release DEX')
assert b"guest_lifecycle" in dex
print('PASS presence A/B markers in release DEX, native lifecycle marker present')
dump=run('dexdump',apk)
cfg=dump.split("Class descriptor  : 'Ltop/niunaijun/blackboxa/BuildConfig;'",1)[1].split("Direct methods",1)[0]
for k,v in [('DEBUG','false'),('APPLICATION_ID','"com.local.musespace"'),('BUILD_TYPE','"release"'),('VERSION_CODE','600'),('VERSION_NAME','"1.9.20"')]:
    assert re.search("name +: '"+k+"'.*?value +: "+re.escape(v),cfg,re.S),k
print('PASS actual DEX BuildConfig')
for name in ['FirstPage','SessionRecovery','SpaceSessions','MusePins','HelpActivity','DualLab','DualPins','DualLedger','ColdPlan','ColdPermit','DualBinding','MarkerLab','RestartGrant','DualEntryActivity','ShortcutActivity','MainActivity','WelcomeActivity']:
    assert "Class descriptor  : 'L"+ns.replace('.','/')+name+";'" in dump,name
for name in ['SpacePin','DualRelay','DualWatch','DualAudit','TabProbe','MarkKey','ColdWindowService','SpaceTrace','DualLife']:
    assert "Class descriptor  : 'Ltop/niunaijun/blackbox/"+name+";'" in dump,name
for word in ["provider_current","provider_rotated","provider_signer_unknown","provider_signer_mismatch",
             "provider_caller_changed","provider_source_changed","token_route_restricted","token_route_invalid",
             "back_edge_unclaimed","back_edge_kept","back_yield_pointer","back_yield_direction","back_yield_tap",
             "registration_permission_ok","registration_permission_denied","registration_lookup",
             "registration_provider_unverified","token_route_ready","token_no_match","token_prepared",
             "token_queued","registration_profile_blocked","back_rearmed","back_unconfirmed","warm_serial","warm_slow","Host at export","background_300s_late","background_90s_late","back_yielded","resume_delegate_restored","target_seen_before_input","prepare_rejected","local_session","relay_session","bring_front","observe_begin","start_activity","上传诊断（NAS 优先 / Drive 回退）","Previous file write","exit_timeout","exit_proved","owner_stopped","rebuild_blocked","android.intent.action.CREATE_DOCUMENT","android.intent.action.SENDTO","muse-diagnostics","tracking_rechecked","tracking_paused","previous_guest_live","cancel_requested","clear_requested","Notification checks","notification-checks-v1","cancelAllNotifications","bind_timeout","retry_pending","submit_failed","channel_blocked","app_blocked","retries_exhausted","msn1:"]:
    assert word.encode() in dex,word
print("PASS notification routing, retry and diagnostics markers in release DEX")
for word in ['assigned_row','assigned_loading','node_resume', 'node_at_commit', 'node_id_lost', 'node_id_replaced', 'node_unassigned', 'node_state'] + ['scan_callback_changed','credentials_unavailable','not_task_root','node_window_changed','link_refused','endpoint_changed','attach_timeout','attach_changed','callback_changed','callback_missing','event=first_attach_guard','begin_pending','scan_pending','early_focus_loss','early_input','guard_timeout','grant_changed','incomplete_tags','superseded','stop_confirmed','row_grew','tags_pending','Export diagnostics','Auto export','Stop sync','android.intent.action.CREATE_DOCUMENT','android.intent.action.SENDTO','Muse-Space-diagnostics.txt','muse-diagnostics','exit_proved','owner_stopped','exit_timeout','rebuild_blocked','warm_recheck','exitChallenge','event=task_finished','event=task_recovered','entry_preselected','entry_existing','entry_parked','back_preselected','idle_recheck','entry_revealed','back_restored','back_selected','back_parked','back_refused','back_changed','back_disarmed','link_ready_probe','registerOnBackInvokedCallback','unregisterOnBackInvokedCallback','moveTaskToBack','getOverlay','repairTicket','repairOwner','com.local.musespace.FIRST.v1','Reset shortcut','space-restore-v1-', 'Clear records','bindLabel','bindLife','ms-space-','No Space shortcuts found for this profile.', 'Clear shortcut records for this profile?', 'Ready to retry on the next tap', 'Could not verify ','com.local.musespace.ADD.v1.', 'com.local.musespace.RESTORE.', 'mt3-', 'guest_lifecycle','resume_delegate_late','resume_other_callback','shortcuts','getTaskForActivity','hatch-space-tab-','prepareDualTask','setDualLink','getDualLink','requestPinShortcut','updateShortcuts','moveToFront']:
    assert word.encode() in dex,word
for word in ['一键修复快捷方式','没有找到这个分身的 Space 图标','清除这个分身的快捷方式记录','帮助页查看状态','记住并打开','仅打开，以后不再询问','目标页未就绪，按 Home','页面未能恢复，按 Home','旧版 A/B 设置','设置这个 Space 图标','确认绑定 A · 添加或更新图标','管理图标与恢复','接入旧版 Muse 图标','为刚才的其他 Space 开启恢复','A/B 已占用或待修复','com.local.musespace.spacetrace','space-trace.txt','showTrace','Space 启动诊断']:
    assert word.encode() not in dex,word
print('PASS R8 class names, release routing, consent, revocation and no diagnostic target')

help_block, = [b for b in re.split(r'^      E: ',xml,flags=re.M) if '"'+ns+'HelpActivity"' in b]
assert re.search(r'android:exported\(.*?\)=\(type 0x12\)0x0\b',help_block)
assert 'intent-filter' not in help_block
resources=run('aapt','dump','--values','resources',apk)
for item in ['string/help_version','string/help_title','string/help_repo_url','layout/activity_help',
             'id/main_help','id/version','id/repository','https://github.com/leojinliu/muse-space']:
    assert item in resources,item
for old in ['id/shortcut_result','string/help_steps','string/help_shortcuts','string/help_source']:
    assert old not in resources,old
# R8 shortens the file names and aapt may generate a second API-specific layout.
layouts=re.findall(r':layout/activity_help: t=.*\n\s*\(string\d+\) "(res/[^"]+\.xml)"',resources)
assert layouts
for path in set(layouts):
    layout=run('aapt','dump','xmltree',apk,path)
    assert layout.count('E: TextView ')==2 and 'E: include ' in layout,path
    for field in ('version','repository'):
        field_id=re.search(r'spec resource (0x[0-9a-f]+) .*:id/'+field+r':',resources).group(1)
        assert field_id in layout,field
print('PASS private Help page with only version and repository link, English Reset shortcut flow')

for word in ("SIGKILL","SIGABRT","share-checks-v1","system_call","system_accepted","sender_paused",
             "sender_resumed","container_kill_profile","container_kill_package","container_kill_attach",
             "container_kill_cleanup","_ms_process_number","catch-up","diagnostics-write-failed"):
    assert word.encode() in dex,word
print("PASS exit, host stop, share stage and export recovery markers in release DEX")

for word in ("notification-guest-v1","app_check_off","push_receiver","notify_called","caller_guest_fixed","caller_host","host_tag_changed","denied_caller",
             "denied_uri","denied_attribution","grants_outer","native_unavailable",
             "native_container","cold_settling","cold_recheck","selection_pending",
             "selection_returned","diagnostics-verified","Reconnect file","rwt"):
    assert word.encode() in dex,word
print("PASS share, gate, native summary and document verification in release DEX")

for word in ("gms_bc_shadow_blocked","gms_bc_shadow_local","main_sample=","main_path=",
             "native_sig_segv","native_sig_abrt","native_top_libc","native_stack_container"):
    assert word.encode() in dex,word
print("PASS 1.9.17 GMS routing, ANR and native crash evidence in release DEX")

for word in ("cold_root","cold_query","cold_walk","cold_compare","cold_refresh_tag","cold_validate",
             "native_main_thread","native_worker_thread","push_queued","push_bind","push_bound","push_aux_ready",
             "push_receiver_return","push_dynamic","push_receiver_error","route_main","route_aux","gms_absent"):
    assert word.encode() in dex,word
print("PASS receiver, process and guarded first document markers in release DEX")

for word in ("tracking_recheck_input","text_preview_removed","text_grants_removed","share_original",
             "push_profile_blocked","background_15s","background_90s","background_delayed",
             "gms_live","gms_not_running","gms_started","gms_ended","_B_|_push_dynamic_only_"):
    assert word.encode() in dex,word
print("PASS interrupted document, text chooser, background samples and push isolation markers")

for word in ("handoff_checked","handoff_rejected","handoffTag","handoffLife","gms_sample_live",
             "gms_sample_idle","registration_bind_ok","registration_response","registration_bind_refused",
             "com.google.android.apps.docs.storage","Upload not confirmed"):
    assert word.encode() in dex,word
print("PASS verified session handoff, registration, delayed GMS samples and Drive delivery labels")

for word in ("registration_connected","registration_null","registration_dead","registration_callback_error",
             "registration_unbound","registration_route_missing","gms_exit_native","gms_exit_anr",
             "resume_stack_slow","restart_begin","restart_main_slow","resume_main_slow",
             "resume_queue_slow","resume_responsive","resume_recovered","web_request","web_targeted","web_system","web_preserved"):
    assert word.encode() in dex,word
print("PASS provider exits, service callbacks, restart responsiveness and web launch markers")

for word in ("lmk_report_supported","lmk_report_unsupported","lmk_report_unknown","kill_foreground","kill_cached","kill_rss_small","kill_rss_unknown","gms_cleanup",
             "notify_caller_missing","notify_profile_mismatch","caller_profile_mismatch",
             "post_query","post_walk","post_sample","post_returned","selection_lt100",
             "selection_settle","selection_paused","settleSelection","stop_refused","stop_retry",
             "resume_before_focus"):
    assert word.encode() in dex,word
print("PASS SIGKILL context, notification caller, post-selection, retry and pre-focus markers")

for word in ("resume_first_focus","resume_swap_pending","resume_swap_focused","resume_swap_again","resume_swap_unfocused",
             "gms_bind_setup_slow","gms_bind_call_slow","registration_wait_5s","registration_released_pending",
             "notification-push-v1","gms_bind_enter","gms_bind_service","gms_bind_ready",
             "gms_bind_null","gms_bind_failed","gms_bind_shared","gms_bind_last",
             "gms_container_kill_attach","gms_container_kill_package","gms_container_kill_profile"):
    assert word.encode() in dex,word
print("PASS first focus, registration waiting, provider dispatch, lifetime and stop markers")

for word in ("resume_focus_wait","resume_focus_ready","resume_focus_cancelled",
             "back_resume_check","back_resume_ready","back_resume_mismatch",
             "web_result","web_changed","web_auth","web_flags","web_compat_flags",
             "gms_bind_unbound","gms_bind_destroying","gms_bind_destroyed","gms_bind_detached",
             "gms_bind_retained","gms_bind_release_slow","gms_bind_release_failed",
             "gms_kill_cached","gms_kill_foreground","gms_kill_background","gms_kill_visible"):
    assert word.encode() in dex,word
print("PASS guarded focus wait, passive Back, web exclusions and registration teardown")

for word in ("back_system_invoked","back_system_started","back_system_cancelled","back_attached",
             "back_focus_lost","back_edge_attempt","back_edge_cancel","back_tap_restored",
             "back_tap_mismatch","back_tap_loading","back_resume_saved","registration_callback_enter",
             "web_public_post","web_virtual_rejected","web_non_browser","web_default_only",
             "web_both_required","web_no_match","web_browser_retry"):
    assert word.encode() in dex,word
print("PASS article return, gesture phases, web failure and registration callback markers")

for word in ("back_wait_link","back_link_changed","back_window_changed","registration_release_fast",
             "registration_release_later","post_reused_key","post_timeout_short","cancel_one_main",
             "cancel_one_worker","cancel_all_provider","group_scoped","group_scope_failed",
             "gms_kill_rss_medium","gms_anr_first_minute","notification-delivery-v1","notification-back-v1"):
    assert word.encode() in dex,word
print("PASS service readiness, isolated histories, cancellation, group and provider markers")

assert b"login.tailscale.com" in dex and b"admin/machines" in dex
assert b"auth.openai.com" in dex and b"/codex/device" in dex
print("PASS device page host and path filter in release DEX")
for word in ("root_binder_died","web_missing_target"):
    assert word.encode() in dex,word
print("PASS cached-root death and incomplete virtual target markers")

for signal in ("root_lookup", "root_service_missing", "root_no_match", "root_lookup_timeout",
               "root_found", "direct_session", "relay_recovered"):
    assert signal.encode() in dex,signal
print("PASS exact Space recovery and relay diagnostics in release DEX")
for word in ("back_retry_loading","back_retry_cancelled","back_focus_return","back_focus_restored","back_focus_mismatch",
             "row_still_active","row_disappeared","row_recheck_unavailable",
             "notify_post_started","notify_post_stopped","notify_post_unknown",
             "notify_cancel_started","notify_cancel_stopped","notify_cancel_unknown",
             "channel_quiet","post_alert_once","group_alert_suppressed"):
    assert word.encode() in dex,word
print("PASS transient focus, notification lifecycle, alert policy and retention markers")

for word in ("getAppActiveNotifications","activeRows","active_query_matched","active_query_failed",
             "active_query_unmapped","submit_started","submit_stopped","cancel_started","cancel_stopped",
             "mAssumeDelivered","finishFiltered","push_filtered_finished","gms_filtered_unfinished"):
    assert word.encode() in dex,word
print("PASS scoped guest query, request visibility and broadcast completion in release DEX")

cam, = [x for x in re.split(r'^      E: ',xml,flags=re.M) if '"top.niunaijun.blackbox.CameraCaptureActivity"' in x]
assert re.search(r'android:exported\(.*?\)=\(type 0x12\)0x0\b',cam)
assert 'intent-filter' not in cam and 'android.media.action.IMAGE_CAPTURE' in xml
for word in ('camera_request','camera_bridge','camera_permission','camera_saved','camera_copy_failed',
             'camera_result_ok','camera_output_request','camera_preview_request','camera_review_file',
             'camera_review_accept','camera_review_drop','camera_bitmap_only','camera_invalid_image',
             'camera_target_changed','camera_target_unavailable','camera_target_unsafe','camera_write_failed'):
    assert word.encode() in dex,word
print('PASS private capture activity, camera visibility and redacted stages')

for word in ("message_separated","message_separation_off","group_summary","group_child",
             "row_present_30s","row_missing_30s","row_unknown_30s","keep-original-message-groups",
             "registration_reply_id_field","registration_reply_error_field","registration_reply_removed_field",
             "registration_reply_unknown","registration_reply_ambiguous","registration_reply_unreadable",
             "android.settings.APP_NOTIFICATION_SETTINGS"):
    assert word.encode() in dex,word
# R8 may shorten resource paths. Resolve the actual compiled preferences by content.
with zipfile.ZipFile(apk) as z:
    screen,=[n for n in z.namelist() if n.endswith('.xml') and
             any('battery_keep_alive'.encode(enc) in z.read(n) for enc in ('utf8','utf-16-le'))]
settings=run('aapt','dump','xmltree',apk,screen)
for key in ('separate_messages','notification_channels'):
    assert key in settings,key
print("PASS independent message grouping, settings, 30s retention and registration reply classes")

# Check the release manifest's actual style ID, including after resource shrinking.
theme=re.search(r'android:theme\(.*?\)=@(0x[0-9a-f]+)',cam).group(1)
resources=run('aapt2','dump','resources',apk)
relay,=[r for r in resources.split('    resource ') if r.startswith(theme+' style/MuseCameraRelay\n')]
# Android framework attrs for translucent, preview, dim, animations, overlay,
# window background and both system bars. 0x0106000d is android:color/transparent.
for attr,value in {'01010058':'true','01010222':'true','0101021f':'false',
                   '010100ae':'@null','01010059':'@null','01010054':'@0x0106000d',
                   '01010451':'@0x0106000d','01010452':'@0x0106000d'}.items():
    assert ('0x'+attr+'='+value) in relay,relay
for method in ('overrideActivityTransition','overridePendingTransition'):
    assert method.encode() in dex,method
print("PASS transparent camera relay, no launch preview, dimming or relay animations in APK")

for word in ("resume_relay_stale", "resume_record_mismatch", "resume_record_missing",
             "resume_grant_recheck", "resume_grant_refused", "resume_binding_changed", "boundSpace"):
    assert word.encode() in dex,word
print("PASS bound Space resume checks and diagnostic markers in release DEX")
for word in ("back_cover_kept", "back_cover_restored", "back_cover_unconfirmed",
             "back_drop_cover", "back_drop_row", "back_drop_idle", "back_drop_tap",
             "back_drop_focus", "back_drop_key", "back_drop_motion", "back_drop_trackball",
             "back_drop_yield", "back_drop_replaced", "back_drop_lifecycle", "back_drop_guard",
             "back_drop_probe", "back_drop_passive", "back_drop_completed", "back_drop_install",
             "back_unregister_failed", "back_resume_candidate", "back_resume_reverified",
             "back_resume_retry", "back_resume_recheck", "back_resume_loading",
             "back_resume_focus", "back_resume_ime", "back_resume_changed", "back_resume_invalid",
             "back_resume_install", "back_resume_error", "back_resume_expired"):
    assert word.encode() in dex,word
print("PASS covered Back retention, revalidation and disarm reason labels in release DEX")
for word in ("prepareSpaceTask", "_ms_launch_life", "launchLife", "launch_process_died"):
    assert word.encode() in dex,word
print("PASS Space launch process lifetime and early death diagnostic in release DEX")

# 1.9.8: R8 may remove all dormant legacy scanners and formatters.
# Require only the active origin probe, passive checkin counters and dispatch.
for marker in (b"checkin_probe_v2", b"checkin_control", b"mcs_connection broadcast_control=",
               b"current_state=unknown", b"last_success", b"checkin_enabled", b"android_id",
               b"musespace-checkin-probe"):
    assert marker in dex, marker
for forbidden in (b"musespace-offline-poll", b"musespace-offline:", b"New message"):
    assert forbidden not in dex, forbidden
assert b"checkin-trigger-v1920-" in dex
for version in (*range(182, 200), 1910, 1911, 1912, 1913, 1914, 1915, 1916, 1917):
    assert f"checkin-trigger-v{version}-".encode() not in dex
print("PASS 1.9.14 polling retired, passive checkin counters and v1920 marker")

# Origin rows use separate Kotlin interpolation prefixes, never a joined owner/caller string.
for marker in (b"method_dump push_origin_v1 found=", b"LX/5uf;",
               b"push_origin_control owner=", b"push_origin_field ",
               b"push_origin_match_v1 dex_files=",
               b"push_origin_resolution_v1 requested_descriptor=",
               b" resolved_descriptor=", b" case_sensitive=0\n",
               b"push_origin_signature ", b"push_origin_invoke caller=",
               b"push_origin_caller caller=", b"push_origin_string caller=",
               b"push_origin_v1 counts=observations zero_hits=not_proof_of_absence strings=categories_only",
               b"push_origin_scan_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0"):
    assert marker in dex, marker
for marker in (b"method_dump push_chain_v1920 found=", b"push_chain_resolution requested_descriptor=",
               b"push_chain_field ", b"push_chain_signature ", b"push_chain_invoke depth=",
               b"push_chain_coverage sources_completed=", b"push_origin_entry_caller source=",
               b"push_origin_callers_v1920 scope=static_noarg_void_and_run scan_complete=",
               b"LX/BGH;", b"LX/DHP;", b"LX/3U8;", b"CF-Access-Client-Id",
               b"CF-Access-Client-Secret", b"Authorization", b"User-Agent", b"diagnostics-pending"):
    assert marker in dex, marker
# R8 may shorten XML paths. Follow each manifest reference into the packaged resource table.
resources=run('aapt2','dump','resources',apk)
for attr,name,sections in [('fullBackupContent','backup_rules',('full-backup-content',)),
                           ('dataExtractionRules','data_extraction_rules',('cloud-backup','device-transfer'))]:
    rid,=re.findall(r'android:'+attr+r'\([^)]*\)=@(0x[0-9a-f]+)',xml)
    resource,=re.findall(r'resource '+rid+r' xml/'+name+r'\s+\(\) \(file\) (res/\S+\.xml)',resources)
    rules=run('aapt','dump','xmltree',apk,resource)
    for section in sections:
        part=rules.split('E: '+section+' ',1)[1].split('\n  E: device-transfer ',1)[0]
        assert re.search(r'E: exclude [^\n]*\n\s*A: domain="sharedpref"[^\n]*\n\s*A: path="diagnostics-nas\.xml"',part),section
print("PASS NAS preferences excluded from legacy backup, cloud backup and device transfer")
print("PASS 1.9.14 resolved push origin descriptors, metadata, invokes, callers and category-only constants")
for marker in (b"push_refs_coverage_v1920 classes_scanned=", b"push_refs_singleton_reference ",
               b"push_refs_singleton_signature ", b"push_refs_singleton_invoke ",
               b"push_refs_singleton_resolution ", b"push_refs_upstream_reference ",
               b"push_refs_upstream_resolution ", b"push_refs_one_hop targets=",
               b"push_refs_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0"):
    assert marker in dex, marker
print("PASS 1.9.14 singleton/upstream static-reference and completeness markers")

for marker in (b"attach_push_coverage_v1920 classes_scanned=",
               b"attach_push_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0",
               b"attach_push_reference lane=", b"attach_push_argument lane=", b"attach_push_signature lane=",
               b"attach_push_resolution lane=", b"attach_push_invoke lane=", b"attach_push_one_hop lane=",
               b"attach_push_unresolved lane=", b"attach_push_field lane=", b"attach_push_method lane=",
               b"attach_push_field_access lane=", b"attach_push_control lane=", b"attach_push_schedule lane=",
               b"run_definition", b"scheduling_definition", b"scheduling_invoke", b"release_definition", b"release_invoke",
               b"LX/6LX;", b"A6S", b"attach_push_failure pass=", b"attach_push_status lines_omitted=",
               b" inventory_classes_scanned=", b" hop_classes_scanned=", b" source_inventory_complete=",
               b" provenance=basic_block_static registration=argument_reference_only",
               b"handler_invoke", b"model_new", b"model_constructor", b"json_model_factory", b"json_model_builder",
               b"callback_invoke", b"callback_definition", b"upstream_definition", b"unknown_exception_flow",
               b"PushInfraMetaData", b"Lorg/json/JSONObject;",
               b"LX/73x;", b"LX/6V0;", b"upstream_invoke", b"LX/5u0;", b"LX/5v1;", b"HatchNodeClientAttachment", b"Ak5",
               b"AuraPushHandler;", b"JsonObject", b"Function0;", b"Function1;", b"LifecycleChanged;",
               b"one_hop_target_cap", b"line_byte_cap", b"row_cap", b"output_budget"):
    assert marker in dex, marker
assert b"attach_push_coverage_v1915" not in dex
print("PASS 1.9.20 read-only attach/Aura references, true names, argument sources and explicit completeness markers")

for marker in (b"F profile", b"older shortcut rows omitted", b"spaceEvent", b"space_lookup",
               b"home_visible_hint", b"destination_unknown", b"main_chat_hint", b"row_idle",
               b"row_same_space", b"row_other_space", b"row_unknown", b"resume_same_space",
               b"back_edge_attempt", b"back_parked", b"back_yielded", b"activity_stopped"):
    assert marker in dex, marker
print("PASS 1.9.5 Space diagnostic markers survived release shrinking")

entrance=Path("Bcore/src/main/java/top/niunaijun/blackbox/SpaceEntrance.java").read_text()
assert "startActivity(" not in entrance and "CATEGORY_HOME" not in entrance
assert entrance.count("activity.moveTaskToBack(false)")==1
for marker in (b"back_flick_recovered", b"back_load_wait", b"back_load_unresolved", b"back_load_cancelled",
               b"back_park_error", b"guest_slot", b"host_service", b"getHistoricalProcessExitReasons",
               b"exit_crash", b"exit_native", b"exit_anr", b"Exit history unavailable",
               b"resume_back_recovered", b"resume_wait_callback", b"resume_wait_window",
               b"resume_wait_root", b"resume_window_changed", b"resume_owner_invalid"):
    assert marker in dex, marker
for marker in (b"exit_link_v1915", b"MS15/", b"setProcessStateSummary", b"getProcessStateSummary",
               b"death_visible", b"death_background", b"death_home_hint", b"exit_link_conflict"):
    assert marker in dex, marker
print("PASS 1.9.15 exit stamps and Space context in release DEX")
print("PASS 1.9.15 flick and loading guards, task parking, exit history and bounded passive recovery markers")

for marker in (b"target_dex_inventory_v1920", b"target_dex_selected source=", b"selected_dex=",
               b"denominator=target_dex scope=target_dex", b"callback_registration", b"a02", b"6v0", b"5v1"):
    assert marker in dex, marker
assert b"v1919" not in dex
print("PASS 1.9.20 inventoried target DEX scope and independent critical lanes in release DEX")
