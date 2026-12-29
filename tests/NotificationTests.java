package top.niunaijun.blackbox.core.system;

import android.app.*;
import android.os.SystemClock;
import java.util.*;
import java.util.concurrent.*;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.notification.*;
import top.niunaijun.blackbox.core.system.user.*;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;

public final class NotificationTests {
    static void pass(String label){System.out.println("PASS "+label);}
    static void rows() throws Exception {
        var clock = new Timer();
        var server = PresenceFixture.make(clock);
        var ctx = BlackBoxCore.getContext();
        var nm = ctx.manager;
        var one = new ProcessRecord(1);
        var two = new ProcessRecord(12);
        BProcessManagerService.p = one;
        // Existing v1 history must be compacted before receiving another write.
        var file=new java.io.File(ctx.getNoBackupFilesDir(),"notification-checks-v1");
        try(var out=new java.io.DataOutputStream(new java.io.FileOutputStream(file))){
            out.writeInt(16);
            for(int i=0;i<16;i++){
                out.writeLong(System.currentTimeMillis()/60000L);
                out.writeUTF(i==0?"bound":"cancelled");
            }
        }
        String old=NotificationChecks.recent(ctx);
        assert old.lines().count()==2 && old.contains("cancel_requested") && old.endsWith("bound"):old;
        pass("compact 1.3.13 cancellation history on read");
        byte[] oldLog=java.nio.file.Files.readAllBytes(file.toPath());
        try(var out=new java.io.DataOutputStream(new java.io.FileOutputStream(file))){
            out.writeInt(2);
            for(String row:new String[]{"submitted/abcdef/N91 +2300ms level4","submitted/abcdef/N92 private"}){
                out.writeLong(-System.currentTimeMillis());out.writeUTF(row);
            }
        }
        String safe=NotificationChecks.diagnostics(ctx);
        assert safe.contains("N91 +2300ms level4") && !safe.contains("private") && !safe.contains("N92"):safe;
        java.nio.file.Files.write(file.toPath(),oldLog);
        pass("unrecognized notification details rejected");
        // Replay a full buffer including a crash and a request, then append churn.
        try(var out=new java.io.DataOutputStream(new java.io.FileOutputStream(file))){
            out.writeInt(160);
            for(int j=0;j<160;j++){
                out.writeLong(-System.currentTimeMillis());
                out.writeUTF(switch(j){
                    case 0 -> "main_ended/abcdef/P71";
                    case 1 -> "exit_native/abcdef/P71";
                    case 2 -> "native_worker_thread/abcdef/P71";
                    case 3 -> "submitted/abcdef/N31 +4ms level4";
                    default -> "gms_started/abcdef/P72";
                });
            }
        }
        NotificationChecks.process(NotificationChecks.Event.gms_ended,1,73);
        String burst="";
        for(int j=0;j<200;j++){
            Thread.sleep(10);
            burst=NotificationChecks.diagnostics(ctx);
            if(burst.contains("P73")) break;
        }
        assert burst.contains("P73") && burst.contains("main_ended") && burst.contains("exit_native") &&
                burst.contains("native_worker_thread") && burst.contains("N31 +4ms level4");
        assert burst.lines().filter(row->row.contains("gms_started")).count()==155;
        java.nio.file.Files.write(file.toPath(),oldLog);
        pass("provider turnover preserves main exit evidence and requests within 160 rows");
        try(var out=new java.io.DataOutputStream(new java.io.FileOutputStream(file))){
            out.writeInt(2);
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("gms_persistent_attempt_scheduled/abcdef");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("submitted/abcdef/N31");
        }
        for(int i=0;i<500;i++) NotificationChecks.process(NotificationChecks.Event.gms_started,1,100+i);
        NotificationChecks.process(NotificationChecks.Event.gms_ended,1,999);
        String persistent="";
        for(int i=0;i<200;i++) {
            Thread.sleep(10); persistent=NotificationChecks.diagnostics(ctx);
            if(persistent.contains("P999")) break;
        }
        assert persistent.contains("gms_persistent_attempt_scheduled") && persistent.contains("N31") && persistent.contains("P999"):persistent;
        java.nio.file.Files.write(file.toPath(),oldLog);
        pass("persistent startup and requests survive main churn");
        // 1.3.64: persistent churn across rotating aliases must not evict
        // registration-lease evidence from the 160-row history.
        try(var out=new java.io.DataOutputStream(new java.io.FileOutputStream(file))){
            out.writeInt(7);
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("reg_lease_bound/abcdef/P42");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("reg_hold_fgs_ok/abcdef/P42");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("reg_exit_signal/abcdef/P42");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("reg_signal_9/abcdef/P42");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("reg_importance_cached/abcdef/P42");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("reg_subreason_trim_empty/abcdef/P42");
            out.writeLong(-System.currentTimeMillis()); out.writeUTF("submitted/abcdef/N31");
        }
        var persistentStages=new NotificationChecks.Event[]{
            NotificationChecks.Event.gms_persistent_attempt_scheduled,
            NotificationChecks.Event.gms_persistent_attempt_started,
            NotificationChecks.Event.gms_persistent_start_call,
            NotificationChecks.Event.gms_persistent_bind_call,
            NotificationChecks.Event.gms_persistent_bind_returned,
            NotificationChecks.Event.gms_persistent_bind_lt10,
            NotificationChecks.Event.gms_persistent_lease_requested,
            NotificationChecks.Event.gms_persistent_lease_bound,
            NotificationChecks.Event.gms_persistent_sample_live};
        for(int i=0;i<600;i++)
            NotificationChecks.record(persistentStages[i%persistentStages.length],1000+i);
        NotificationChecks.process(NotificationChecks.Event.gms_ended,1,998);
        String leaseRetained="";
        for(int i=0;i<300;i++) {
            Thread.sleep(10); leaseRetained=NotificationChecks.diagnostics(ctx);
            if(leaseRetained.contains("P998")) break;
        }
        assert leaseRetained.contains("reg_lease_bound") && leaseRetained.contains("reg_hold_fgs_ok") && leaseRetained.contains("reg_exit_signal") && leaseRetained.contains("reg_signal_9") && leaseRetained.contains("reg_importance_cached") && leaseRetained.contains("reg_subreason_trim_empty") && leaseRetained.contains("N31") && leaseRetained.contains("P998"):leaseRetained;
        assert leaseRetained.lines().filter(row->row.contains("gms_persistent_")).count()<=40:leaseRetained;
        java.nio.file.Files.write(file.toPath(),oldLog);
        pass("registration lease evidence survives persistent churn across aliases");
        NotificationChecks.record(NotificationChecks.Event.disconnected);
        NotificationChecks.record(NotificationChecks.Event.cancel_failed);
        for(int i=0;i<100;i++){
            server.cancelNotificationWithTag(312,"absent",1,0);
            server.cancelAllForCaller(1,0);
        }
        String history="";
        for(int i=0;i<150;i++){
            Thread.sleep(10);
            history=NotificationChecks.recent(ctx);
            if(history.lines().count()==5 && history.contains("clear_requested") && history.contains("cancel_requested"))break;
        }
        assert nm.rows.isEmpty() && history.lines().count()==5 && history.contains("disconnected") &&
            history.contains("cancel_failed") && history.endsWith("bound") && !history.contains("absent"):history;
        pass("200 cancel requests retain binding, disconnect and failure evidence");
        server.createNotificationChannel(new NotificationChannel("messages","Updates",3),1);
        server.enqueueNotificationWithTag(23,"A",new Notification(),1,0);
        server.enqueueNotificationWithTag(23,"B",new Notification(),1,0);
        server.enqueueNotificationWithTag(23,"A",new Notification(),1,0);
        assert nm.rows.size()==2;
        one.processName="com.facebook.aura:worker";
        one.diagnosticNumber=4;
        SystemClock.now+=1832;
        server.cancelNotificationWithTag(23,"A",1,0);
        assert nm.rows.size()==1;
        for (int i=0;i<150;i++) {
            Thread.sleep(10);
            history=NotificationChecks.recent(ctx);
            if (history.contains("cancel_after_submit")) break;
        }
        assert history.contains("received") && history.contains("submitted") &&
            history.contains("cancel_after_submit") && history.contains("cancel_requested"):history;
        pass("separate absent cancel, known submit and caller receipt");
        String details=NotificationChecks.diagnostics(ctx);
        assert details.contains("N3 +1832ms") && details.contains("N3 +0ms level3"):details;
        assert details.contains("N2 +0ms level3") && !details.contains("N2 +1832ms"):details;
        assert !details.contains("messages") && !details.contains("absent"):details;
        assert details.contains("Z  received") && details.contains("Z  submitted"):details;
        pass("timestamped per-request timings match latest submission, with channel level");
        assert details.lines().anyMatch(x->x.contains("post_main") && x.endsWith("N3 P1"));
        assert details.lines().anyMatch(x->x.contains("cancel_one_worker") && x.endsWith("N3 P4"));
        assert details.lines().anyMatch(x->x.contains("post_reused_key") && x.endsWith("N3"));
        one.processName=one.getPackageName();
        one.diagnosticNumber=1;
        pass("tag update and exact cancellation with main and worker provenance");
        for (String tag : new String[]{null,"","secret","SECRET"}) server.enqueueNotificationWithTag(23,tag,new Notification(),1,0);
        assert nm.rows.size()==5;
        for(var row:nm.rows.keySet())assert !row.getTag().contains("secret");
        pass("null, empty and case-sensitive tags remain distinct");
        BProcessManagerService.p=two;
        server.enqueueNotificationWithTag(3,"B",new Notification(),12,0);
        assert nm.rows.size()==6;
        server.cancelAllForCaller(1,0);
        server.cancelNotificationWithTag(23,"B",1,0);
        assert nm.rows.size()==6;
        server.enqueueNotificationWithTag(23,"test",new Notification(),1,0);
        BProcessManagerService.p=null;
        server.enqueueNotificationWithTag(23,"test",new Notification(),1,0);
        server.clearRows("com.google.android.gms",1);
        for (int i=0;i<150;i++) {
            Thread.sleep(10);
            details=NotificationChecks.diagnostics(ctx);
            if(details.contains("gms_cleanup")) break;
        }
        assert details.contains("notify_profile_mismatch") && details.contains("notify_caller_missing") &&
            details.contains("gms_cleanup"):details;
        pass("distinguish rejected posts from provider cleanup without clearing Muse");
        assert nm.rows.size()==6;
        pass("1/23 and 12/3 isolation, wrong user and unknown caller");
        BProcessManagerService.p=one;
        BProcessManagerService.get().exit();
        assert nm.rows.size()==6 && nm.channels.size()==2;
        pass("process death preserves notifications and channels");
        nm.notify(null,555,new Notification());
        server=PresenceFixture.make(clock);
        server.cancelAllForCaller(1,0);
        assert nm.rows.size()==2 && nm.rows.keySet().stream().anyMatch(r->r.getTag()==null);
        pass("server restart and scoped clear preserve peer and host rows");
        var ch=nm.channels.get("messages@black-1");
        ch.imp=0;
        server.enqueueNotificationWithTag(2,"X",new Notification(),1,0);
        assert nm.rows.size()==2 && nm.channels.size()==2 && ch.imp==0;
        ch.imp=4;ch.group="blocked";
        server.enqueueNotificationWithTag(2,"X",new Notification(),1,0);
        assert nm.rows.size()==2;
        ch.group=null;
        nm.enabled=false;
        server.enqueueNotificationWithTag(2,"X",new Notification(),1,0);
        assert nm.rows.size()==2;
        nm.enabled=true;nm.bad=true;
        server.enqueueNotificationWithTag(2,"X",new Notification(),1,0);
        assert nm.rows.size()==2;
        pass("blocked channel, blocked group, denied app, dispatch failure");
        nm.bad=false;
        nm.channels.remove("messages@black-1");
        server.enqueueNotificationWithTag(2,"X",new Notification(),1,0);
        assert nm.rows.size()==3 && nm.channels.size()==2;
        nm.noSnapshot=true;
        server.cancelAllForCaller(1,0);
        assert nm.rows.size()==2;
        nm.noSnapshot=false;
        BProcessManagerService.p=two;
        server.enqueueNotificationWithTag(3,"B",new Notification(),12,0);
        BProcessManagerService.p=one;
        server.deletePackageNotification(one.getPackageName(),12);
        assert nm.rows.size()==1;
        pass("channel re-create, snapshot unavailable, explicit cleanup");
        for(int i=0;i<205;i++)NotificationChecks.record(NotificationChecks.Event.submitted);
        NotificationChecks.record(NotificationChecks.Event.app_blocked);
        String log="";
        for(int i=0;i<150;i++) {
            Thread.sleep(10);
            log=NotificationChecks.recent(ctx);
            if(log.startsWith("0m  app_blocked\n")&&log.lines().count()==16)break;
        }
        assert log.lines().count()==16 && log.lines().allMatch(line->line.matches("[01]m  (app_blocked|submitted)")):log;
        assert !log.contains("secret");
        String retained=NotificationChecks.diagnostics(ctx);
        assert retained.contains("cancel_one_worker") && retained.contains("N3 +1832ms") &&
                retained.contains("cancel_all_main") && retained.contains("cleanup_row"):retained;
        pass("bounded and redacted local history with individual and bulk cancellation retained");
        NotificationChecks.record(NotificationChecks.Event.bound,1);
        NotificationChecks.record(NotificationChecks.Event.submitted,1);
        NotificationChecks.record(NotificationChecks.Event.bound,12);
        for(int i=0;i<150;i++) {
            Thread.sleep(10);
            log=NotificationChecks.recent(ctx);
            if(log.lines().filter(l->l.contains(" · ")).count()==3)break;
        }
        var labels=log.lines().limit(3).map(l->l.split(" · ")[1]).toList();
        assert labels.get(0).matches("[a-f0-9]{6}") && labels.get(1).equals(labels.get(2)) &&
            !labels.get(0).equals(labels.get(1)):log;
        pass("anonymous profile correlation and separation");
        var client=top.niunaijun.blackbox.fake.frameworks.BNotificationManager.get();
        int size=nm.rows.size();
        BlackBoxCore.binder=null;
        assert client.getNotificationChannel("messages")==null;
        assert client.getNotificationChannels("com.facebook.aura").isEmpty();
        assert client.getNotificationChannelGroups("com.facebook.aura").isEmpty();
        client.createNotificationChannel(new NotificationChannel("extra","X",2));
        assert !nm.channels.containsKey("extra@black-1");
        pass("missing service during channel setup does not crash");
        assert NotificationChecks.diagnostics(ctx).contains("channel_ipc_failed");
        client.enqueueNotificationWithTag(417,"private",new Notification());
        assert nm.rows.size()==size && NotificationChecks.recent(ctx).contains("ipc_failed");
        BlackBoxCore.binder=server;
        client.createNotificationChannel(new NotificationChannel("extra","X",2));
        assert nm.channels.containsKey("extra@black-1");
        assert client.getNotificationChannel("extra").getImportance()==2;
        assert client.getNotificationChannels("com.facebook.aura").stream().anyMatch(c->c.getId().equals("messages"));
        assert server.getNotificationChannels("com.facebook.aura",12).isEmpty();
        assert server.getNotificationChannels("other",1).isEmpty();
        nm.channels.get("extra@black-1").imp=0;
        assert client.getNotificationChannel("extra").getImportance()==0;
        nm.channels.get("extra@black-1").imp=4;
        assert client.getNotificationChannel("extra").getImportance()==4;
        client.deleteNotificationChannel("extra");
        assert client.getNotificationChannel("extra")==null;
        pass("reacquire before channel operations and honor changed Android channel settings");
        client.enqueueNotificationWithTag(417,"private",new Notification());
        assert nm.rows.size()==size+1;
        assert !NotificationChecks.recent(ctx).contains("private");
        assert NotificationChecks.recent(ctx).contains("Last app request (any profile)");
        pass("guest entry marker even when server is missing");
        pass("missing IPC diagnostic and one pre-send reacquisition");
        assert clock.jobs.size()==2;
        clock.advance(12);
        server.enqueueNotificationWithTag(421,"one",new Notification(),1,0);
        Notification grouped=new Notification();
        NotificationChannel.quiet=true;
        grouped.mGroupKey="privateGroup";
        grouped.mGroupAlertBehavior=Notification.GROUP_ALERT_SUMMARY;
        grouped.flags=Notification.FLAG_ONLY_ALERT_ONCE;
        server.enqueueNotificationWithTag(421,"one",grouped,1,0);
        NotificationChannel.quiet=false;
        server.enqueueNotificationWithTag(421,"two",new Notification(),1,0);
        server.enqueueNotificationWithTag(421,"three",new Notification(),1,0);
        server.cancelNotificationWithTag(421,"three",1,0);
        server.enqueueNotificationWithTag(424,"late",new Notification(),1,0);
        server.enqueueNotificationWithTag(425,"withdrawn",new Notification(),1,0);
        assert clock.jobs.size()==1;
        nm.cancel(PresenceFixture.key("late"),424);
        nm.cancel(PresenceFixture.key("withdrawn"),425);
        String key=PresenceFixture.key("two");
        nm.cancel(key,421);
        nm.notify(key,422,new Notification());
        clock.advance(2);
        assert clock.jobs.size()==2;
        nm.notify(PresenceFixture.key("late"),424,new Notification());
        server.cancelNotificationWithTag(425,"withdrawn",1,0);
        clock.advance(4);
        nm.cancel(PresenceFixture.key("late"),424);
        clock.advance(5);
        assert clock.jobs.isEmpty();
        nm.noSnapshot=true;
        server.enqueueNotificationWithTag(423,"last",new Notification(),1,0);
        clock.advance(2);
        nm.noSnapshot=false;
        String snapshot="";
        for(int i=0;i<200;i++) {
            Thread.sleep(10);
            snapshot=NotificationChecks.diagnostics(ctx);
            if(snapshot.contains("snapshot_unavailable"))break;
        }
        var block=snapshot.split("  cancel_after_submit",3)[0];
        assert block.lines().filter(l->l.contains("  active_late · ")).count()==1 :snapshot;
        pass("late Android row confirmed once, no false negative for an intervening cancellation");
        block=snapshot.split("  cancel_after_submit",3)[0]+snapshot.split("  cancel_after_submit",3)[1];
        assert block.lines().filter(l->l.contains("  active · ")).count()==1 :snapshot;
        assert block.lines().filter(l->l.contains("  not_active · ")).count()==1 :snapshot;
        assert block.contains("  snapshot_unavailable · ") && !block.contains(key) :snapshot;
        assert block.contains("row_still_active") && block.contains("row_disappeared") :snapshot;
        assert snapshot.contains("group_alert_suppressed") && snapshot.contains("post_alert_once") &&
                snapshot.contains("channel_quiet") && !snapshot.contains("privateGroup"):snapshot;
        pass("silent group policy and second Android snapshot distinguish disappeared from retained");
        // After a confirmed post, invalidate its follow-up by cancelling
        // or replacing it. A failed system query is a different observation.
        for(int id=450;id<453;id++) server.enqueueNotificationWithTag(id,"test",new Notification(),1,0);
        clock.advance(2);
        server.cancelNotificationWithTag(450,"test",1,0);
        server.enqueueNotificationWithTag(451,"test",new Notification(),1,0);
        clock.advance(2);
        nm.noSnapshot=true;
        clock.advance(6);
        nm.noSnapshot=false;
        clock.advance(2);
        for(int i=0;i<200;i++){
            Thread.sleep(10);
            snapshot=NotificationChecks.diagnostics(ctx);
            if(snapshot.contains("row_recheck_unavailable") && snapshot.indexOf("row_still_active") <
                    snapshot.indexOf("row_recheck_unavailable"))break;
        }
        assert snapshot.lines().filter(l->l.contains("  row_recheck_unavailable · ")).count()==1:snapshot;
        assert snapshot.indexOf("row_still_active")>=0 &&
                snapshot.indexOf("row_still_active")<snapshot.indexOf("row_recheck_unavailable"):snapshot;
        pass("cancelled and replaced rows skip follow-up, unavailable distinguished from disappearance");
        NotificationChecks.process(NotificationChecks.Event.container_kill_profile,1,9);
        NotificationChecks.signal(NotificationChecks.Event.gms_exit_signal,1,12,9);
        NotificationChecks.signal(1,9,9);
        NotificationChecks.signal(1,10,6);
        NotificationChecks.signal(1,11,255);
        for(int i=0;i<200;i++){
            Thread.sleep(10);
            snapshot=NotificationChecks.diagnostics(ctx);
            if(snapshot.contains("P11"))break;
        }
        assert snapshot.contains("container_kill_profile") && snapshot.contains("P9 SIGKILL(9)") &&
            snapshot.contains("P12 SIGKILL(9)") && snapshot.contains("P10 SIGABRT(6)") && snapshot.contains("P11") && !snapshot.contains("signal(255)"):snapshot;
        pass("host request and bounded signal names with distinct process labels");
        pass("Android active check matches tag and id, coalesces updates, skips cancels and distinguishes unavailable");
        NotificationChecks.identify("other",51);
        NotificationChecks.client(NotificationChecks.Client.app_check_off);
        NotificationChecks.identify("com.google.android.gms",53);
        NotificationChecks.client(NotificationChecks.Client.push_receiver);
        NotificationChecks.client(NotificationChecks.Client.gms_bind_enter);
        // 1.3.67: kill-call probes record under the caller guest.
        NotificationChecks.client(NotificationChecks.Client.gms_kill_bg_processes);
        NotificationChecks.client(NotificationChecks.Client.gms_kill_target_gms);
        NotificationChecks.client(NotificationChecks.Client.gms_kill_caller_gms);
        NotificationChecks.client(NotificationChecks.Client.gms_kill_swallowed);
        NotificationChecks.identify("com.facebook.aura",52);
        NotificationChecks.client(NotificationChecks.Client.gms_bind_ready);
        NotificationChecks.client(NotificationChecks.Client.gms_kill_uid);
        NotificationChecks.client(NotificationChecks.Client.gms_kill_caller_muse);
        Object a1=new Object(),a2=new Object();
        BackgroundProbe.notification(false);
        BackgroundProbe.transition(a1,true);BackgroundProbe.transition(a2,true);
        BackgroundProbe.transition(a1,false);BackgroundProbe.notification(true);
        BackgroundProbe.transition(a2,false);BackgroundProbe.notification(false);BackgroundProbe.notification(true);
        for(int swipe=0;swipe<3;swipe++){
            NotificationChecks.client(NotificationChecks.Client.back_system_started);
            NotificationChecks.client(NotificationChecks.Client.back_system_cancelled);
        }
        NotificationChecks.client(NotificationChecks.Client.back_system_invoked);
        NotificationChecks.client(NotificationChecks.Client.back_drop_idle);
        NotificationChecks.client(NotificationChecks.Client.back_cover_restored);
        NotificationChecks.client(NotificationChecks.Client.back_drop_completed);
        NotificationChecks.delivery("secret action",true);
        NotificationChecks.delivery("com.google.android.c2dm.intent.RECEIVE",false);
        NotificationChecks.delivery("com.google.firebase.MESSAGING_EVENT",true);
        NotificationChecks.client(NotificationChecks.Client.activity_stopped);
        NotificationChecks.client(NotificationChecks.Client.app_check_on);
        NotificationChecks.client(NotificationChecks.Client.push_dynamic);
        NotificationChecks.client(NotificationChecks.Client.push_bind);
        NotificationChecks.client(NotificationChecks.Client.push_bound);
        NotificationChecks.attempted();
        NotificationChecks.ipcFailed();
        for(int i=0;i<200;i++){
            Thread.sleep(10);
            snapshot=NotificationChecks.diagnostics(ctx);
            if(snapshot.contains("P52 notify_ipc_error"))break;
        }
        assert snapshot.split("P52 back_system_started",-1).length==4 &&
                snapshot.split("P52 back_system_cancelled",-1).length==4 &&
                snapshot.split("P52 back_system_invoked",-1).length==2:snapshot;
        assert snapshot.contains("P52 notify_post_unknown") && snapshot.contains("P52 notify_cancel_started") &&
                snapshot.contains("P52 notify_post_stopped") && snapshot.contains("P52 notify_cancel_stopped"):snapshot;
        pass("aggregate started/stopped and unknown at guest post and cancellation");
        pass("successive gesture starts, cancels and commit remain distinct");
        String backs=snapshot.split("Back checks",2)[1].split("Delivery checks",2)[0];
        assert backs.contains("P52 back_drop_idle") && backs.contains("P52 back_cover_restored")
                && backs.contains("P52 back_drop_completed"):backs;
        pass("Back drop and restoration reasons survive export in the Back ring");
        assert snapshot.contains("Push checks") && snapshot.contains("P53 gms_bind_enter") &&
                !snapshot.contains("P53 push_receiver") && !snapshot.contains("P52 gms_bind_ready"):snapshot;
        assert snapshot.contains("P53 gms_kill_bg_processes") &&
                snapshot.contains("P53 gms_kill_target_gms") &&
                snapshot.contains("P53 gms_kill_caller_gms") &&
                snapshot.contains("P53 gms_kill_swallowed") &&
                snapshot.contains("P52 gms_kill_uid") &&
                snapshot.contains("P52 gms_kill_caller_muse"):snapshot;
        pass("kill-call probes record under GMS and Muse callers in Push ring");
        assert snapshot.contains("P52 push_dynamic") && snapshot.contains("P52 push_bind") && snapshot.contains("P52 push_bound");
        assert snapshot.contains("P52 push_receiver") && snapshot.contains("P52 push_service") &&
                snapshot.contains("P52 activity_stopped") && snapshot.contains("P52 app_check_on") &&
                snapshot.contains("P52 notify_called") && snapshot.contains("P52 notify_ipc_error") &&
                !snapshot.contains("P51 ") && !snapshot.contains("secret action") &&
                !snapshot.replace("com.google.android.gms","")
                .replace("com.google.android.gsf","").contains("com.google.")
                && snapshot.contains("Guest GMS/GSF component inventory") && !NotificationChecks.recent(ctx).contains("Guest checks"):snapshot;
        for (int i=0;i<70;i++) {
            NotificationChecks.client(NotificationChecks.Client.back_focus_lost);
            NotificationChecks.client(NotificationChecks.Client.registration_bind);
        }
        NotificationChecks.client(NotificationChecks.Client.registration_release_fast);
        for(int i=0;i<200;i++){
            Thread.sleep(10);
            snapshot=NotificationChecks.diagnostics(ctx);
            if(snapshot.contains("P52 registration_release_fast") && snapshot.contains("P52 activity_stopped") &&
                    snapshot.contains("P52 push_receiver") && snapshot.contains("P52 back_system_invoked"))break;
        }
        assert snapshot.contains("P52 registration_release_fast") && snapshot.contains("P52 activity_stopped") &&
                snapshot.contains("P52 push_receiver") && snapshot.contains("P52 back_system_invoked");
        assert snapshot.contains("P53 gms_bind_enter") :snapshot;
        pass("early provider marker survives a full round of four registration traces");
        NotificationChecks.identify("com.facebook.aura",52,"abcdef");
        var a=NotificationChecks.Registration.begin("com.google.iid.TOKEN_REQUEST");
        SystemClock.now+=41;
        var b=NotificationChecks.Registration.begin("com.google.iid.TOKEN_REQUEST");
        NotificationChecks.Registration.request("com.google.android.gms.iid.MessengerCompat", "start");
        NotificationChecks.Registration.request("unknown", "broadcast");
        NotificationChecks.Registration.request("unknown", "invalid");
        a.note(NotificationChecks.Registration.Step.connected);
        SystemClock.now+=72;
        b.note(NotificationChecks.Registration.Step.release_cleanup);
        a.note(NotificationChecks.Registration.Step.release_client);
        NotificationChecks.delivery("com.google.firebase.messaging.NEW_TOKEN",true);
        NotificationChecks.delivery("com.google.android.c2dm.intent.RECEIVE",false);
        NotificationChecks.delivery("com.google.firebase.MESSAGING_EVENT",true);
        NotificationChecks.identify("com.google.android.gms",53,"abcdef");
        NotificationChecks.Registration.outgoing("com.google.android.c2dm.intent.REGISTRATION","com.facebook.aura",false);
        NotificationChecks.Registration.outgoing("com.google.android.c2dm.intent.RECEIVE","com.facebook.aura",false);
        NotificationChecks.Registration.outgoing("com.google.android.c2dm.intent.RECEIVE","other",false);
        NotificationChecks.Registration.outgoing("com.google.android.c2dm.intent.RECEIVE",null,false);
        NotificationChecks.Registration.outgoing("com.google.android.c2dm.intent.REGISTRATION","other",false);
        NotificationChecks.Registration.outgoing("com.google.android.c2dm.intent.REGISTRATION","",true);
        NotificationChecks.client(NotificationChecks.Client.gms_grace_enter);
        NotificationChecks.client(NotificationChecks.Client.gms_grace_rebind);
        NotificationChecks.client(NotificationChecks.Client.gms_grace_destroy);
        NotificationChecks.Registration.outgoing("com.google.android.gtalkservice.intent.GTALK_SERVICE_DISCONNECTED",null,false);
        NotificationChecks.identify("com.facebook.aura",55,"123abc");
        NotificationChecks.delivery("com.google.android.c2dm.intent.RECEIVE",false);
        String trace="";
        for(int i=0;i<150;i++){
            Thread.sleep(10);trace=NotificationChecks.Registration.report(ctx,0);
            if(trace.contains("123abc P55 app_receive"))break;
        }
        assert trace.contains("abcdef P52 R1 release_client +113ms connected+72ms") && trace.contains("R2 release_cleanup +72ms"):trace;
        assert trace.contains("last NEW_TOKEN 20") && trace.contains("last transport signal disconnected") &&
             trace.contains("GMS→Muse attempts 1 (other target 1 · no target 1)") &&
             trace.contains("GMS attempts 1 (other target 1 · no target 1) · app observed 0") &&
             trace.contains("GMS grace enter/rebind/destroy = 1/1/1") &&
             trace.contains("token state unknown") && !trace.contains("token present"):trace;
        assert trace.contains("R2 start_messenger_compat") && trace.contains("R2 broadcast_other") : trace;
        assert trace.contains("Channels bind mc/tr/reg/other = 0/2/0/0 · start = 1/0/0/0 · broadcast = 0/0/0/1") : trace;
        assert !trace.contains("com.facebook");
        assert NotificationChecks.Registration.report(ctx,System.currentTimeMillis()).equals("No observations");
        NotificationChecks.identify("com.facebook.aura",52);
        pass("registration concurrent attempts, release timing, process labels, signal counters and cutoff");
        pass("bind churn and repeated swipes preserve delivery, lifecycle and prior gesture");
        var first=new Notification();var again=new Notification();var peer=new Notification();
        first.mGroupKey=again.mGroupKey=peer.mGroupKey="shared-private-group";
        BProcessManagerService.p=one;
        server.enqueueNotificationWithTag(81,null,first,1,0);
        server.enqueueNotificationWithTag(82,null,again,1,0);
        BProcessManagerService.p=two;
        server.enqueueNotificationWithTag(81,null,peer,12,0);
        assert first.getGroup().equals(again.getGroup()) && !first.getGroup().equals(peer.getGroup()) &&
                !first.getGroup().contains("private") && !peer.getGroup().contains("private");
        pass("summary cancellation group is isolated per profile");
        BProcessManagerService.p=new ProcessRecord(1){
            public String getPackageName(){return "com.google.android.gms";}
        };
        server.enqueueNotificationWithTag(80,null,new Notification(),1,0);
        int rowsBefore=nm.rows.size();
        BProcessManagerService.get().exit();
        assert nm.rows.size()==rowsBefore;
        server.cancelAllForCaller(1,0);
        assert nm.rows.size()==rowsBefore-1;
        pass("GMS worker death leaves rows intact, explicit provider clear scoped");
        BProcessManagerService.p=one;
        pass("guest markers limited to Muse, fixed stage names and service-local process label");


    }

    @SuppressWarnings("unchecked")
    static void queries() throws Exception {
        var server = PresenceFixture.make(new Timer());
        var client=top.niunaijun.blackbox.fake.frameworks.BNotificationManager.get();
        var nm=BlackBoxCore.getContext().manager;
        nm.rows.clear();
        BlackBoxCore.binder=server;
        var one=new ProcessRecord(1);
        BProcessManagerService.p=new ProcessRecord(12);
        server.enqueueNotificationWithTag(5,"same",new Notification(),12,0);
        BProcessManagerService.p=new ProcessRecord(1){
            public String getPackageName(){return "com.google.android.gms";}
        };
        server.enqueueNotificationWithTag(5,"same",new Notification(),1,0);
        nm.notify(null,5,new Notification());
        assert server.activeRows(12)==null;
        BProcessManagerService.p=null;
        assert client.activeRows()==null;
        BProcessManagerService.p=one;
        assert ((List<?>)client.activeRows()).isEmpty();
        pass("guest query excludes host, GMS, wrong caller and another profile with the same id");
        var item=new Notification();item.mGroupKey="privateGroup";
        client.enqueueNotificationWithTag(5,"same",item);
        for(String name:new String[]{null,"","private"}) client.enqueueNotificationWithTag(5,name,new Notification());
        var active=(List<android.service.notification.StatusBarNotification>)client.activeRows();
        assert active.size()==4 && nm.rows.size()==7;
        var tags=new HashSet<String>();
        for(var row:active){
            assert row.getId()==5 && row.getPackageName().equals(one.getPackageName());
            assert row.getNotification().getChannelId().equals("messages") && row.getPostTime()==42;
            tags.add(row.getTag());
            if("same".equals(row.getTag()))assert row.getNotification().getGroup().equals("privateGroup");
        }
        assert tags.equals(new HashSet<>(Arrays.asList(null,"","private","same")));
        assert !item.getGroup().equals("privateGroup") && item.getChannelId().equals("messages@black-1");
        pass("guest query restores tags, channel, group and package without changing Android rows");
        client.cancelNotificationWithTag(5,"same");
        assert nm.rows.size()==6 && ((List<?>)client.activeRows()).size()==3;
        nm.cancel(PresenceFixture.key("private"),5);
        assert ((List<?>)client.activeRows()).size()==2 && nm.rows.size()==5;
        nm.noSnapshot=true;assert client.activeRows()==null;nm.noSnapshot=false;
        BlackBoxCore.binder=PresenceFixture.make(new Timer());
        assert ((List<?>)client.activeRows()).size()==1 && nm.rows.size()==5;
        pass("dismissals are final, errors and lost tag mappings never return peers or repost");
        BlackBoxCore.binder=server;
        client.cancelAllForCaller();
        assert nm.rows.size()==3;
        Object a=new Object();
        BackgroundProbe.transition(a,true);BackgroundProbe.transition(a,false);
        client.enqueueNotificationWithTag(19,"secretRecord",new Notification());
        SystemClock.now+=6668;
        BackgroundProbe.transition(a,true);client.cancelNotificationWithTag(19,"secretRecord");
        String log="";
        for(int i=0;i<200;i++){
            Thread.sleep(10);
            log=NotificationChecks.diagnostics(BlackBoxCore.getContext());
            if(log.contains("+6668ms")) break;
        }
        String seq=log.lines().filter(x->x.contains("+6668ms")).findFirst().orElseThrow().split(" ")[5];
        assert log.lines().anyMatch(x->x.contains("submit_stopped") && x.endsWith(" "+seq)):log;
        assert log.lines().anyMatch(x->x.contains("cancel_started") && x.endsWith(" "+seq)):log;
        assert !log.contains("secretRecord") && !log.contains("privateGroup");
        pass("same request links stopped post to started cancel after 6668ms, no tags logged");
    }

    static Notification message(){
        Notification n=new Notification();
        n.id="chatTest";n.mGroupKey="privateRoom";n.category=Notification.CATEGORY_MESSAGE;
        n.flags=Notification.FLAG_ONLY_ALERT_ONCE;
        return n;
    }
    static void backgroundMessages() throws Exception {
        var clock=new Timer(); var service=PresenceFixture.make(clock);
        var ctx=BlackBoxCore.getContext();var nm=ctx.manager;
        nm.rows.clear();BProcessManagerService.p=new ProcessRecord(1);
        assert BNotificationManagerService.separateMessages(ctx);
        var summary=message();summary.flags=Notification.FLAG_GROUP_SUMMARY;
        summary.mGroupAlertBehavior=Notification.GROUP_ALERT_CHILDREN;
        service.enqueueNotificationWithTag(1,"summary",summary,1,-1);
        var first=message();var second=message();
        service.enqueueNotificationWithTag(2,"same",first,1,-1);
        service.enqueueNotificationWithTag(3,"same",second,1,-1);
        assert !first.getGroup().equals(summary.getGroup()) && !second.getGroup().equals(first.getGroup());
        assert first.flags==Notification.FLAG_ONLY_ALERT_ONCE && first.id.equals("chatTest@black-1");
        assert !first.getGroup().contains("privateRoom") && !first.getGroup().contains("same");
        pass("stopped chat rows isolated by id with original alert-once flag and channel");
        var update=message();
        service.enqueueNotificationWithTag(2,"same",update,1,1);
        assert first.getGroup().equals(update.getGroup()) && nm.rows.size()==3;
        var rows=(List<android.service.notification.StatusBarNotification>)service.activeRows(1).getParcelable("rows");
        assert rows.size()==3 && rows.stream().allMatch(row->"privateRoom".equals(row.getNotification().getGroup()));
        pass("same-key update retains protection, guest still sees original groups");
        var muted=message();muted.mGroupAlertBehavior=Notification.GROUP_ALERT_SUMMARY;
        service.enqueueNotificationWithTag(4,null,muted,1,-1);
        assert !muted.getGroup().equals(summary.getGroup()) && muted.mGroupAlertBehavior==Notification.GROUP_ALERT_ALL;
        for(int i=0;i<9;i++){
            var n=message();
            if(i==0)n.category=null;
            if(i==1)n.flags|=Notification.FLAG_FOREGROUND_SERVICE;
            if(i==2)n.flags|=Notification.FLAG_ONGOING_EVENT;
            if(i==3)n.flags|=Notification.FLAG_NO_CLEAR;
            if(i==4 || i==5)n.mGroupAlertBehavior=Notification.GROUP_ALERT_SUMMARY;
            if(i==4)NotificationChannel.quiet=true;
            if(i==5)nm.channels.get("chatTest@black-1").imp=2;
            if(i==8) assert BNotificationManagerService.separateMessages(ctx,false);
            service.enqueueNotificationWithTag(20+i,null,n,1,i==6?1:i==7?0:-1);
            if(i==4 || i==5) {
                assert !n.getGroup().equals(summary.getGroup()) && n.mGroupAlertBehavior==Notification.GROUP_ALERT_ALL;
                assert n.id.equals("musespace-message-alerts@black-1");
            } else if(i==7) assert !n.getGroup().equals(summary.getGroup());
            else assert n.getGroup().equals(summary.getGroup()):i;
            nm.channels.get("chatTest@black-1").imp=4;NotificationChannel.quiet=false;
        }
        assert BNotificationManagerService.separateMessages(ctx,true);
        nm.channels.get("musespace-message-alerts@black-1").imp=2;
        var lowered=message(); lowered.mGroupAlertBehavior=Notification.GROUP_ALERT_SUMMARY;
        nm.channels.get("chatTest@black-1").imp=2;
        service.enqueueNotificationWithTag(29,null,lowered,1,-1);
        assert lowered.id.equals("musespace-message-alerts@black-1") && nm.channels.get(lowered.id).imp==2;
        service.cancelNotificationWithTag(29,null,1,1);
        nm.channels.get("chatTest@black-1").imp=4;
        assert BNotificationManagerService.separateMessages(ctx);
        pass("quiet and low suppressed messages rerouted; exclusions and unknown-visibility behavior preserved");
        var suffix=message();suffix.mGroupKey+="@black-group-1";
        service.enqueueNotificationWithTag(5,null,suffix,1,1);
        assert !summary.getGroup().equals(suffix.getGroup());
        service.cancelNotificationWithTag(1,"summary",1,1);
        assert nm.rows.size()==7 && nm.rows.containsValue(update) && nm.rows.containsValue(second) &&
                nm.rows.containsValue(muted) && nm.rows.containsValue(suffix);
        pass("summary sweep spares eligible messages and suffix-shaped guest groups");
        service.cancelNotificationWithTag(2,"same",1,1);
        assert nm.rows.size()==6 && !nm.rows.containsValue(update);
        service.cancelAllForCaller(1,1);
        clock.advance(35);assert nm.rows.isEmpty() && clock.jobs.isEmpty();
        pass("explicit one and all cancellation remain final, no replay");
        for(int id=31;id<=35;id++) service.enqueueNotificationWithTag(id,null,message(),1,-1);
        clock.advance(11);assert clock.jobs.size()==1;
        nm.cancel(PresenceFixture.key(null),31);
        service.cancelNotificationWithTag(32,null,1,0);
        service.enqueueNotificationWithTag(33,null,new Notification(),1,1);
        clock.advance(20);assert clock.jobs.isEmpty() && nm.rows.size()==3;
        service.enqueueNotificationWithTag(36,null,message(),1,-1);
        clock.advance(11);nm.noSnapshot=true;clock.advance(20);nm.noSnapshot=false;
        String log="";
        for(int i=0;i<200;i++){
            Thread.sleep(10);log=NotificationChecks.diagnostics(ctx);
            if(log.contains("row_unknown_30s"))break;
        }
        assert log.lines().filter(x->x.contains("row_present_30s")).count()==2:log;
        assert log.lines().filter(x->x.contains("row_missing_30s")).count()==1:log;
        assert log.contains("row_unknown_30s") && log.contains("message_separated") &&
                !log.contains("privateRoom") && !log.contains("chatTest"):log;
        pass("30s sample distinguishes missing, retained and unavailable, skips replaced or cancelled rows");
    }

    static class Timer extends ScheduledThreadPoolExecutor {
        Timer(){super(1);}
        class Entry extends FutureTask<Void> implements ScheduledFuture<Void> {
            long due;
            Entry(Runnable r,long delay){super(r,null);due=SystemClock.now+delay;}
            public long getDelay(TimeUnit u){return u.convert(due-SystemClock.now,TimeUnit.MILLISECONDS);}
            public int compareTo(Delayed other){return Long.compare(due,((Entry)other).due);}
        }
        PriorityQueue<Entry> jobs=new PriorityQueue<>();
        @Override public ScheduledFuture<?> schedule(Runnable r,long delay,TimeUnit unit){
            Entry task=new Entry(r,unit.toMillis(delay));jobs.add(task);return task;
        }
        void advance(long seconds)throws Exception{
            advanceMillis(1000*seconds);
        }
        void advanceMillis(long millis)throws Exception{
            long limit=SystemClock.now+millis;
            int max=100;
            while(!jobs.isEmpty() && jobs.peek().due<=limit) {
                assert --max>0;
                Entry e=jobs.remove();SystemClock.now=e.due;
                if(!e.isCancelled()){e.run();if(!e.isCancelled())e.get();}
            }
            SystemClock.now=limit;
        }
    }
    static class Inline extends ScheduledThreadPoolExecutor {
        Inline(){super(1);}
        public void execute(Runnable r){r.run();}
    }
    static class Fixture {
        final Service svc=new Service();
        final Timer time=new Timer();
        final NotificationKeeper keeper=new NotificationKeeper(svc,time,new Inline());
        Fixture() {
            BUserManagerService.users.clear();
            BUserManagerService.users.add(new BUserInfo(1));
            keeper.start();keeper.start();
        }
        void end()throws Exception{
            keeper.close();int count=svc.count();time.advance(600);assert count==svc.count();time.shutdownNow();
        }
    }

    static void warmups()throws Exception {
        Fixture f=new Fixture();
        for(int i=2;i<=4;i++) BUserManagerService.users.add(new BUserInfo(i));
        f.time.advance(1);
        assert f.svc.count()==1 && BProcessManagerService.p.userId==1;
        f.keeper.start();
        for(int i=2;i<=4;i++){
            f.time.advanceMillis(599);
            assert f.svc.count()==i-1;
            f.time.advanceMillis(1);
            assert f.svc.count()==i && BProcessManagerService.p.userId==i;
        }
        f.time.advance(60);assert f.svc.count()==4;
        f.end();
        pass("four warm starts spaced 600 ms, duplicate scan cannot rebind");

        f=new Fixture();
        for(int i=2;i<=4;i++) BUserManagerService.users.add(new BUserInfo(i));
        f.time.advance(1);
        f.keeper.stop(2);
        f.time.advanceMillis(600);
        assert f.svc.count()==2 && BProcessManagerService.p.userId==3;
        f.end();
        pass("stop removes queued profile, close drops remaining warmup");

        f=new Fixture();
        for(int i=2;i<=3;i++) BUserManagerService.users.add(new BUserInfo(i));
        f.time.advance(1);
        var live=BProcessManagerService.p=new ProcessRecord(2);
        f.keeper.resumed(live);
        assert f.svc.count()==2 && f.keeper.holds(live);
        f.time.advanceMillis(599);assert f.svc.count()==2;
        f.time.advanceMillis(1);
        assert f.svc.count()==3 && BProcessManagerService.p.userId==3;
        f.time.advance(10);assert f.svc.count()==3;
        f.end();
        pass("foreground bypasses queue without a duplicate scheduled start");

        class Lag extends Inline {
            final ArrayDeque<Runnable> pending=new ArrayDeque<>();
            public void execute(Runnable r){pending.addLast(r);}
        }
        var lag=new Lag();
        var timer=new Timer();
        var service=new Service();
        var keeper=new NotificationKeeper(service,timer,lag);
        keeper.start();timer.advance(1);
        timer.advanceMillis(15599);assert lag.pending.size()==1;
        timer.advanceMillis(1);assert lag.pending.size()==2;
        lag.pending.removeFirst().run();
        lag.pending.removeLast().run(); // the successful bind also schedules PushReceiver.inspect
        timer.advance(1);assert lag.pending.size()==1 && service.count()==1;
        lag.pending.removeFirst().run();
        lag.pending.removeLast().run(); // the successful bind also schedules PushReceiver.inspect
        timer.advanceMillis(599);assert lag.pending.isEmpty();
        timer.advanceMillis(1);assert lag.pending.size()==1;
        lag.pending.removeFirst().run();
        lag.pending.removeLast().run(); // the successful bind also schedules PushReceiver.inspect
        assert service.count()==3 && BProcessManagerService.p.userId==3;
        keeper.close();timer.shutdownNow();lag.shutdownNow();
        pass("slow warmup permits next start and late completion preserves its ownership");
    }

    static void connections()throws Exception {
        Fixture f=new Fixture();
        PushReceiver.samples=0;
        f.time.advance(1);
        f.keeper.resumed(BProcessManagerService.p);
        f.time.advance(30);
        f.keeper.resumed(BProcessManagerService.p);
        f.time.advance(59);assert PushReceiver.samples==0;
        f.time.advance(1);assert PushReceiver.samples==1;
        f.time.advance(299);assert PushReceiver.samples==1;
        f.time.advance(1);assert PushReceiver.samples==2;
        f.keeper.resumed(BProcessManagerService.p);
        f.time.advance(90);assert PushReceiver.samples==2;
        f.keeper.resumed(BProcessManagerService.p);
        f.keeper.stop(1);
        f.end();
        assert PushReceiver.samples==2 && f.svc.count()==1;
        pass("90s then 300s Play services sample coalesces rapid resumes, stops on detach, never rebinds");
        f=new Fixture();
        BUserManagerService.users.clear();f.time.advance(1);
        BUserManagerService.users.add(new BUserInfo(1));f.time.advance(5);
        assert f.svc.count()==1;f.end();
        pass("late user list and duplicate starts");
        f=new Fixture();
        BProcessManagerService.unavailable=true;f.time.advance(1);
        BProcessManagerService.unavailable=false;ProcessRecord.bad=true;f.time.advance(5);
        ProcessRecord.bad=false;f.time.advance(20);
        assert f.svc.count()==1;f.end();
        pass("initial process lookup and initialization failure recover");
        for(int mode:new int[]{1,2,3}) {
            f=new Fixture();f.svc.mode(mode);f.time.advance(1);
            assert f.svc.count()==1;
            if(mode==3) f.time.advance(30);
            var old=f.svc.last();f.svc.mode(0);
            f.time.advance(4);assert f.svc.count()==1;
            f.time.advance(1);assert f.svc.count()==2;
            old.onBindingDied(null);old.onNullBinding(null);
            f.time.advance(600);assert f.svc.count()==2;
            f.end();
        }
        pass("refusal, bind exception, timeout and stale callback");
        f=new Fixture();f.svc.mode(1);f.time.advance(1000);assert f.svc.count()==4;f.end();
        pass("5/20/60 retry budget exhausted");
        f=new Fixture();f.time.advance(1);
        var old=f.svc.last();old.onServiceDisconnected(null);old.onBindingDied(null);
        f.time.advance(5);assert f.svc.count()==2;
        f.svc.last().onNullBinding(null);f.time.advance(19);assert f.svc.count()==2;
        f.time.advance(1);assert f.svc.count()==3;
        f.time.advance(61);f.svc.last().onBindingDied(null);
        f.time.advance(5);assert f.svc.count()==4;f.end();
        pass("one retry per disconnect and budget reset only after stable connection");
        f=new Fixture();f.svc.mode(1);f.time.advance(1);
        BUserManagerService.users.set(0,new BUserInfo(1));f.time.advance(100);
        assert f.svc.count()==1;f.end();
        f=new Fixture();f.svc.mode(1);f.time.advance(1);
        BPackageManagerService.available=false;f.time.advance(100);
        assert f.svc.count()==1;f.end();BPackageManagerService.available=true;
        pass("no retry for recycled profile or removed application");
        f=new Fixture();f.svc.mode(1);f.time.advance(1);f.keeper.stop(1);
        f.time.advance(150);assert f.svc.count()==1;f.end();
        f=new Fixture();f.svc.mode(3);f.time.advance(1);f.end();
        pass("explicit stop and service shutdown cancel future retries");
        f=new Fixture();f.svc.mode(1);f.time.advance(120);
        assert f.svc.count()==4;
        var stale=BProcessManagerService.p;
        var live=BProcessManagerService.p=new ProcessRecord(1);
        f.svc.mode(0);f.keeper.resumed(stale);assert f.svc.count()==4;
        f.keeper.resumed(live);f.keeper.resumed(live);f.time.advance(300);
        assert f.svc.count()==5 && BProcessManagerService.p==live;
        assert f.keeper.holds(live) && !f.keeper.holds(stale);
        var other=BProcessManagerService.p=new ProcessRecord(1);
        f.keeper.resumed(other);assert f.svc.count()==6;
        f.keeper.stop(1);f.keeper.resumed(other);f.time.advance(300);
        assert !f.keeper.holds(live) && !f.keeper.holds(other);
        assert f.svc.count()==6;
        f.end();f.keeper.resumed(other);assert f.svc.count()==6;
        pass("real resume restores exhausted or replaced binding once, stop respected");
        f=new Fixture();f.time.advance(1);
        BUserManagerService.users.add(new BUserInfo(12));
        live=BProcessManagerService.p=new ProcessRecord(12);
        f.keeper.resumed(live);f.keeper.resumed(live);
        assert f.svc.count()==2 && BProcessManagerService.p==live;
        f.end();
        pass("late second profile resumes without restarting either guest");
        f=new Fixture(); f.time.advance(1);
        var endpoint=BProcessManagerService.p.asBinder();
        var lost=endpoint.watch;
        var gone=f.svc.last();
        assert lost!=null;
        endpoint.live=false;
        lost.binderDied(); lost.binderDied();
        assert endpoint.watch==null;
        f.time.advance(4); assert f.svc.count()==1;
        f.time.advance(1); assert f.svc.count()==2;
        var replacement=BProcessManagerService.p.asBinder();
        assert replacement!=endpoint && replacement.watch!=null;
        gone.onServiceDisconnected(null); lost.binderDied(); f.time.advance(120);
        assert f.svc.count()==2 && replacement.watch!=null;
        var late=replacement.watch;
        f.keeper.stop(1); replacement.live=false; late.binderDied();
        f.time.advance(300); assert f.svc.count()==2 && replacement.watch==null;
        f.end();
        pass("missing disconnect, exactly one retry, old death and stopped profile fenced");
        var queue=new ArrayDeque<Runnable>();
        var dead=new android.os.Binder(); dead.live=false;
        int[] deaths={0};
        var before=top.niunaijun.blackbox.GuestWatch.start(dead,queue::add,()->deaths[0]++);
        assert queue.size()==1; before.close(); queue.remove().run(); assert deaths[0]==0;
        var after=top.niunaijun.blackbox.GuestWatch.start(dead,queue::add,()->deaths[0]++);
        after.binderDied(); assert queue.size()==1; queue.remove().run();
        after.close(); assert deaths[0]==1;
        pass("binder already dead, cancellation before delivery, duplicate callback");
        f=new Fixture();f.time.advance(1);
        var disconnected=f.svc.last();
        disconnected.onServiceDisconnected(null);
        var foreground=BProcessManagerService.p=new ProcessRecord(1);
        f.keeper.resumed(foreground);
        assert f.svc.count()==2 && BProcessManagerService.p==foreground;
        disconnected.onBindingDied(null);f.time.advance(6);
        assert f.svc.count()==2 && BProcessManagerService.p==foreground;
        f.svc.last().onServiceDisconnected(null);
        f.time.advance(19);assert f.svc.count()==2;
        f.time.advance(1);assert f.svc.count()==3;
        f.end();
        pass("verified foreground resume replaces queued retry once without resetting failure budget");
    }
    // 1.3.65/1.3.66: registration lease holds the slot foreground-first
    // with started-service fallback, extend does not duplicate the
    // hold, reply stops it, and a dead slot records exit diagnostics
    // instead of a stop start.
    static void regHold()throws Exception {
        Fixture f=new Fixture();
        var reg=new ProcessRecord(1);
        reg.processName="com.google.android.gms"; reg.diagnosticNumber=77;
        // Both dispatch paths refused: no hold, retried on extend.
        f.svc.startMode=1; f.svc.fgsMode=1;
        f.keeper.registrationBind(1,"com.google.android.gms",reg);
        for(int i=0;i<200 && f.svc.count()==0;i++) Thread.sleep(10);
        assert f.svc.starts.isEmpty():f.svc.starts;
        // Foreground dispatch accepted on extend; no duplicate after.
        f.svc.startMode=0; f.svc.fgsMode=0;
        f.keeper.registrationBind(1,"com.google.android.gms",reg);
        assert f.svc.starts.equals(java.util.List.of("hold_fgs")):f.svc.starts;
        f.keeper.registrationBind(1,"com.google.android.gms",reg);
        assert f.svc.starts.size()==1:f.svc.starts;
        f.keeper.registrationReply(1);
        assert f.svc.starts.equals(java.util.List.of("hold_fgs","hold_stop")):f.svc.starts;
        assert ExitDiagnostics.regEnded==0;
        // Foreground dispatch refused: started-service fallback holds.
        f.svc.fgsMode=1;
        f.keeper.registrationBind(1,"com.google.android.gms",reg);
        for(int i=0;i<200 && f.svc.starts.size()<3;i++) Thread.sleep(10);
        assert f.svc.starts.size()==3 && f.svc.starts.get(2).equals("hold"):f.svc.starts;
        f.keeper.registrationReply(1);
        assert f.svc.starts.equals(java.util.List.of("hold_fgs","hold_stop","hold","hold_stop")):f.svc.starts;
        // Dead slot: exit noted, no stop start into a dead process.
        f.svc.fgsMode=0;
        f.keeper.registrationBind(1,"com.google.android.gms",reg);
        for(int i=0;i<200 && f.svc.starts.size()<5;i++) Thread.sleep(10);
        assert f.svc.starts.size()==5 && f.svc.starts.get(4).equals("hold_fgs"):f.svc.starts;
        reg.asBinder().live=false;
        f.keeper.stop(1);
        assert ExitDiagnostics.regEnded==1;
        assert f.svc.starts.size()==5:f.svc.starts;
        f.end();
        pass("registration foreground hold, started fallback, no duplicate on extend, stop on reply, exit noted on death");
    }
    // 1.3.95: cumulative checkin counters persist in host
    // no-backup storage and survive a process restart (second
    // JVM run reads the same file with empty pending deltas).
    static void checkinCounters(boolean restartRead)throws Exception {
        var ctx=new android.content.Context();
        if (!restartRead) {
            NotificationChecks.probePendingIntentCreate(4,
                    "com.google.android.gms.checkin.CHECKIN_NOW",
                    "com.google.android.gms.checkin.CheckinService");
            NotificationChecks.probeAlarmServiceFired(
                    "com.google.android.gms.checkin.CHECKIN_NOW",
                    "com.google.android.gms.checkin.CheckinService");
            NotificationChecks.probeJobRun("com.example.OtherJob");
        }
        String details="";
        for(int i=0;i<200;i++){
            details=NotificationChecks.diagnostics(ctx);
            if (details.contains("cum pi create bc/svc/act cat checkin/mcs/other/unknown = 0/0/0/0 \u00b7 1/0/0/0 \u00b7 0/0/0/0")
                    && details.contains("fired svc cat = 1/0/0/0")
                    && details.contains("cum job run cat = 0/0/1/0")) break;
            Thread.sleep(10);
        }
        assert details.contains("cumulative checkin counters since "):details;
        assert details.contains("cum pi create bc/svc/act cat checkin/mcs/other/unknown = 0/0/0/0 \u00b7 1/0/0/0 \u00b7 0/0/0/0"):details;
        assert details.contains("fired svc cat = 1/0/0/0"):details;
        assert details.contains("cum job run cat = 0/0/1/0"):details;
        pass(restartRead ? "cumulative checkin counters survive restart"
                : "cumulative checkin counters recorded");
    }
    public static void main(String[] args)throws Exception {
        try {
            if (args.length>0 && args[0].equals("counters-read")) {
                checkinCounters(true);
            } else {
                checkinCounters(false);
                rows();queries();connections();warmups();backgroundMessages();regHold();
            }
        } catch(Throwable t){t.printStackTrace();System.exit(1);}
        System.exit(0);
    }
}
