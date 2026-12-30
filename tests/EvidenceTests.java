package top.niunaijun.blackbox.core.system.notification;

import android.os.SystemClock;
import java.io.FileDescriptor;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.notification.MuseEvidence.Event;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Registration;
import static top.niunaijun.blackbox.core.system.notification.MuseEvidence.*;

public final class EvidenceTests {
    static StackTraceElement frame(String c, String m) {
        return new StackTraceElement(c, m, "private.java", 1);
    }
    public static void main(String[] args) throws Exception {
        try { run(); } finally { NotificationChecks.WRITER.shutdown(); }
    }
    static void run() throws Exception {
        var fcm = frame("com.google.firebase.messaging.FirebaseMessagingService", "dispatchMessage");
        var sync = frame("android.content.AbstractThreadedSyncAdapter$SyncThread", "run");
        var ws = frame("okhttp3.internal.ws.RealWebSocket", "onReadMessage");
        var other = frame("com.google.firebase.messaging.FirebaseMessagingService", "onNewToken");
        assert origin(new StackTraceElement[]{other}) == Event.notify_unknown;
        assert origin(new StackTraceElement[]{fcm}) == Event.notify_fcm_stack;
        assert origin(new StackTraceElement[]{sync}) == Event.notify_sync_stack;
        assert origin(new StackTraceElement[]{ws}) == Event.notify_ws_stack;
        assert origin(new StackTraceElement[]{fcm, ws}) == Event.notify_mixed_stack;

        var context = BlackBoxCore.getContext();
        for (int i=0; i<3; i++)
            BlackBoxCore.inventoryUsers.add(new top.niunaijun.blackbox.core.system.user.BUserInfo(i));
        String inventory = GmsComponentInventory.report(context);
        assert inventory.contains("guest u0 com.google.android.gms version=stub")
                && inventory.contains("guest u1 com.google.android.gms same inventory as u0")
                && inventory.contains("guest u2 com.google.android.gms version=different")
                && inventory.contains("guest u2 com.google.android.gsf version=different");
        SystemClock.now = 100;
        NotificationChecks.identify("com.facebook.aura", 22, "00000a");
        var internet = new FileDescriptor();
        var local = new FileDescriptor();
        io("socket", 2, internet, false);
        io("socket", 1, local, false);
        io("write", internet, 987, false);
        Object a = new Object();
        BackgroundProbe.transition(a, true);
        BackgroundProbe.transition(a, false);
        io("read", local, 200, false);
        io("connect", internet, null, false);
        io("recvfrom", internet, 21, false);
        io("sendto", internet, 7, false);
        io("read", internet, null, true);
        io("read", internet, -1, false);
        io("close", internet, null, false);
        io("read", internet, 111, false);
        NotificationChecks.probeDns("private.example", 0);
        NotificationChecks.probeDns("private.example", 2);
        SystemClock.now += 100;
        NotificationChecks.delivery("com.google.android.c2dm.intent.RECEIVE", false);
        SystemClock.now += 10;
        NotificationChecks.delivery("com.google.firebase.MESSAGING_EVENT", true);
        SystemClock.now += 5;
        NotificationChecks.attempted();
        BackgroundProbe.cancellation(false);
        BackgroundProbe.cancellation(true);
        BackgroundProbe.transition(a, true);
        BackgroundProbe.transition(a, false);
        BackgroundProbe.transition(a, true);
        var bind = Registration.begin("com.google.android.c2dm.intent.REGISTER");
        bind.note(Registration.Step.connected);
        bind.note(Registration.Step.release_client);
        var refresh = Registration.begin("com.google.iid.TOKEN_REQUEST");
        NotificationChecks.delivery("com.google.firebase.messaging.NEW_TOKEN", true);
        refresh.note(Registration.Step.release_client);
        var reply = Registration.begin("com.google.iid.TOKEN_REQUEST");
        NotificationChecks.reply(new android.content.Intent("com.google.android.c2dm.intent.REGISTRATION") {
            public boolean hasExtra(String key) {return key.equals("registration_id");}
        });
        reply.note(Registration.Step.release_cleanup);
        var one = Registration.begin("com.google.iid.TOKEN_REQUEST");
        var two = Registration.begin("com.google.iid.TOKEN_REQUEST");
        NotificationChecks.delivery("com.google.firebase.messaging.NEW_TOKEN", true);
        NotificationChecks.reply(new android.content.Intent("com.google.android.c2dm.intent.REGISTRATION") {
            public boolean hasExtra(String key) {return key.equals("error");}
        });
        one.note(Registration.Step.release_client);
        two.note(Registration.Step.binder_death);
        NotificationChecks.identify("com.google.android.gms", 23, "00000a");
        mark(Event.stop);
        post();
        NotificationChecks.identify("com.facebook.aura", 22, "00000b");
        reply.note(Registration.Step.binder_death);
        post();
        NotificationChecks.WRITER.submit(() -> {}).get();
        String rows = NotificationChecks.diagnostics(context);
        String trace = Registration.report(context, 0);
        assert rows.contains("00000a P22 B1 notify_unknown +115ms rx/tx=21/7 connect/throw=1/1 dnsOk/other=1/1 ageMs(rx/RECEIVE/pushService)=115/15/5") : rows;
        assert rows.contains("00000a P22 B1 cancel_one") && rows.contains("00000a P22 B1 cancel_all");
        assert rows.contains("00000a P22 B2 return_to_app +0ms rx/tx=0/0");
        assert rows.contains("00000b P22 B0 notify_unknown ageMs(rx/RECEIVE/pushService)=-1/-1/-1");
        assert !rows.contains("P23 B") && !rows.contains("private.") && !trace.contains("00000b P22 R3");
        assert trace.contains("R1 window_no_visible_result") && trace.contains("R2 window_refresh_only")
                && trace.contains("R3 window_reply_only") && trace.contains("R4 window_reply_and_refresh")
                && trace.contains("R5 window_reply_and_refresh") : trace;
        for (int i = 0; i < 50; i++) mark(Event.sample15);
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert report(context,false).lines().filter(s -> s.contains("sample15")).count() == 40;
        assert report(context,true).contains("00000a P22 B1 notify_unknown");
        System.out.println("PASS source hints, unknown/ambiguous, socket accounting, bounded rings, reset, registration windows");
    }
}
