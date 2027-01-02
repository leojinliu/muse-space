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
    static String candidateReport(int count, boolean complete, boolean deadline, boolean dump) {
        return "scan=fixture dex=1/1 candidates=" + count + " complete=" + (complete ? 1 : 0)
                + " budgeted=1\nmethod_scan sources=1/1\nstring_scan deadline_hit=" + (deadline ? 1 : 0)
                + "\nxref_scan deadline_hit=" + (deadline ? 1 : 0)
                + "\npackage_scan filtered=connection+HatchGateway\n"
                + (dump ? "method_dump gateway_entry_v1 targets=7 found=7\n" : "")
                + "class_describe classes=6\n";
    }
    static void assertCandidateRetention(String old, String next, String expected) throws Exception {
        var file = new java.io.File(BlackBoxCore.getContext().getNoBackupFilesDir(),
                "presence-candidates-v1").toPath();
        java.nio.file.Files.writeString(file, old);
        NotificationChecks.recordPresenceCandidates(next);
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert java.nio.file.Files.readString(file).equals(expected) : next;
    }
    static void emptyScanRetention() throws Exception {
        String engine = "caller_xref engine_a0a_v1 hits=0 dropped=0 deadline_hit=0\n";
        String caller = "caller_xref lifecycle_constructors_v1 hits=0 dropped=0 deadline_hit=0\n";
        String state = "caller_xref state_6yp_constructor_v1 hits=0 dropped=0 deadline_hit=0\n";
        String lifecycleDump = "method_dump lifecycle_dispatch_v1 targets=4 found=0 deadline_hit=1\n";
        String empty = candidateReport(120, true, false, true)
                .replace("sources=1/1", "sources=0/2 dex_parsed=0 methods=0 errors=2")
                .replace("found=7", "found=0") + engine + caller + state;
        String nextEmpty = empty.replace("candidates=120", "candidates=0")
                .replace("complete=1", "complete=0")
                + "method_scan source_failure kind=sourceDir category=missing_file\n";
        String metadata = "method_scan source_metadata kind=sourceDir size=>64MiB header=zip_pk"
                + " zip_entries=>1000 classes_dex=12 dex_entries=13 dex_counts_complete=1"
                + " failure_stage=proto_table exception=IllegalArgumentException\n"
                + "method_scan source_metadata kind=split size=<1MiB header=zip_pk"
                + " zip_entries=1-100 classes_dex=0 dex_entries=1 dex_counts_complete=1"
                + " failure_stage=no_dex_entry exception=none\n";
        String withMetadata = nextEmpty + metadata;
        String old = candidateReport(24, true, false, true) + caller.replace("hits=0", "hits=1");
        // Actual 1.6.0 regression: a new A0A marker plus all-zero summaries
        // must not displace a good 1.5.9 report, even with more candidates.
        assertCandidateRetention(old, empty, old);
        assertCandidateRetention(old, nextEmpty, old);
        // 1.6.4 marker alone must not displace 1.6.3 evidence either.
        String old163 = old + engine.replace("hits=0", "hits=1");
        assertCandidateRetention(old163, empty, old163);
        assertCandidateRetention(old163, nextEmpty, old163);
        // 1.6.5's new method-dump marker alone cannot replace 1.6.4 evidence.
        String old164 = old163 + state.replace("hits=0", "hits=1");
        assertCandidateRetention(old164, nextEmpty + lifecycleDump, old164);
        assertCandidateRetention(old164, withMetadata + lifecycleDump, old164);
        assertCandidateRetention(empty, nextEmpty + lifecycleDump, nextEmpty + lifecycleDump);
        // A new positive dump count is sufficient even without other evidence.
        String dispatchEvidence = nextEmpty + lifecycleDump.replace("found=0", "found=1");
        assertCandidateRetention(old164, dispatchEvidence, dispatchEvidence);
        // 1.7.1: the new marker alone is not evidence, and even successful
        // unrelated scans cannot erase previously recorded field readers.
        String fieldEmpty = "field_reads_6yp_v2 hits=0 dropped=0 deadline_hit=1\n";
        String fieldEvidence = fieldEmpty.replace("hits=0", "hits=1")
                + "field A00 readers=1 dropped=0\n  read A00 Reader.read(Z):V\n";
        String old169 = old164 + lifecycleDump.replace("found=0", "found=4");
        assertCandidateRetention(old169, nextEmpty + fieldEmpty, old169);
        assertCandidateRetention(old169, nextEmpty + fieldEvidence, nextEmpty + fieldEvidence);
        String storedFields = old169 + fieldEvidence;
        // 1.7.4: marker-only/empty scans cannot displace DEX or reader evidence.
        String entryEmpty = "method_dump presence_entry_v1 targets=2 found=0 deadline_hit=1\n"
                + "caller_xref presence_entry_v1 hits=0 dropped=0 deadline_hit=1\n";
        assertCandidateRetention(old169, nextEmpty + entryEmpty, old169);
        assertCandidateRetention(storedFields, nextEmpty + entryEmpty, storedFields);
        assertCandidateRetention(storedFields, old169 + entryEmpty, storedFields);
        assertCandidateRetention(old169, nextEmpty + entryEmpty.replace("found=0", "found=1"),
                nextEmpty + entryEmpty.replace("found=0", "found=1"));
        assertCandidateRetention(old169, nextEmpty + entryEmpty.replace("hits=0", "hits=1"),
                nextEmpty + entryEmpty.replace("hits=0", "hits=1"));
        String leaseEmpty = "method_dump lease_entry_v1 targets=1 found=0 deadline_hit=1\n"
                + "caller_xref lease_entry_v1 target=5sf.A00 hits=0 dropped=0 deadline_hit=1\n"
                + "string_xref lease_entry_v1 target=host_lease hits=0 dropped=0 deadline_hit=1\n";
        String old173 = old169 + entryEmpty.replace("found=0", "found=2");
        assertCandidateRetention(old173, nextEmpty + leaseEmpty, old173);
        assertCandidateRetention(storedFields, nextEmpty + leaseEmpty, storedFields);
        assertCandidateRetention(storedFields, old173 + leaseEmpty, storedFields);
        for (String signal : new String[]{"found=0", "target=5sf.A00 hits=0", "target=host_lease hits=0"}) {
            String positive = nextEmpty + leaseEmpty.replace(signal, signal.substring(0, signal.length() - 1) + "1");
            assertCandidateRetention(old173, positive, positive);
            assertCandidateRetention(storedFields, positive, storedFields);
            assertCandidateRetention(storedFields, positive + fieldEvidence, positive + fieldEvidence);
        }
        String v4 = "method_dump presence_probe_v4 found=1\n"
                + "probe_dump 6fe.read():V access=1\n";
        String posts = "method_dump notification_post_v1 found=1 read_only=1 values=0\n"
                + "notification_post caller=LX/Poster;.post()V pc=0 target=Landroid/app/NotificationManager;.notify(ILandroid/app/Notification;)V\n"
                + "notification_extras caller=LX/Poster;.post()V pc=2 key=session_id relation=operand\n";
        String notificationDump = "method_dump notification_dump_v1 found=1 targets=5 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notification_signature LX/6he;.A00(Landroid/content/Intent;)V access=1 code=1\n"
                + "notification_invoke caller=LX/6he;.A00(Landroid/content/Intent;)V pc=2 opcode=110 target=Landroid/content/Intent;.getStringExtra(Ljava/lang/String;)Ljava/lang/String;\n"
                + "notification_extra_key caller=LX/6he;.A00(Landroid/content/Intent;)V pc=2 key=conversation_id relation=operand\n";
        String model = "method_dump notif_model_v1 found=3 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_model_control observed=1 fields=1 methods=1 call_sites=1\n"
                + "notif_model_field LX/6hh;.A00:Ljava/lang/String; access=1 static=0\n"
                + "notif_model_signature LX/6hh;.<init>()V access=1 code=1\n"
                + "notif_model_caller caller=LX/Caller;.call()V access=1 pc=0 target=LX/6he;.A05()V\n"
                + "notif_model_extra_key caller=LX/Caller;.call()V target=Landroid/content/Intent;.getStringExtra(Ljava/lang/String;)Ljava/lang/String; key=target_id relation=operand caller_relation=same_method_candidate\n"
                + "notif_model_invoke caller=LX/6hh;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n"
                + "notif_model_field_access caller=LX/6hh;.<init>()V pc=3 opcode=91 field=LX/6hh;.A00:Ljava/lang/String;\n";
        String coroutine = "method_dump notif_caller_v1 found=4 targets=2 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_caller_control owner=LX/7UH; observed=1 fields=1 methods=1 invokes=1 const_strings=1 call_sites=1\n"
                + "notif_caller_field LX/7UH;.A00:Ljava/lang/String; access=1 static=0\n"
                + "notif_caller_signature LX/7UH;.<init>()V access=1 code=1\n"
                + "notif_caller_builder caller=LX/7UH;.invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object; pc=0 opcode=110 target=Landroid/app/Notification$Builder;.build()Landroid/app/Notification;\n"
                + "notif_caller_extra_key caller=LX/4eB;.invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object; pc=2 key=session_id relation=operand\n"
                + "notif_caller_string owner=LX/7UH; category=identifier\n"
                + "notif_caller_construct caller=LX/Caller;.create()V access=1 pc=0 opcode=112 target=LX/4eB;.<init>()V\n"
                + "notif_caller_invoke caller=LX/7UH;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n";
        String fcm = "method_dump fcm_entry_v1 found=6 read_only=1 values=0 content=0 tokens=0 guest_invocation=0\n"
                + "fcm_control subclasses=1 overrides=1 getters=1 hatch_notif_xrefs=1 channel_calls=1\n"
                + "fcm_subclass owner=LX/Fcm; super=Lcom/google/firebase/messaging/FirebaseMessagingService;\n"
                + "fcm_override caller=LX/Fcm;.onNewToken(Ljava/lang/String;)V access=1 code=1\n"
                + "fcm_entry_invoke caller=LX/Fcm;.onNewToken(Ljava/lang/String;)V pc=0 target=LX/Handler;.accept(Ljava/lang/String;)V\n"
                + "fcm_getter caller=LX/Fcm;.read()V pc=0 target=Lcom/google/firebase/messaging/RemoteMessage;.getData()Ljava/util/Map;\n"
                + "fcm_hatch_notif caller=LX/Fcm;.read()V pc=3 key=hatch_notif match=exact\n"
                + "fcm_channel caller=LX/Fcm;.read()V pc=5 channel_id=alerts relation=operand\n";
        String builder = "method_dump notif_builder_v1 found=8 targets=2 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_builder_control owner=LX/6gB; observed=1 fields=1 methods=1 invokes=3 extras=2 call_sites=1\n"
                + "notif_builder_field LX/6gB;.A00:Ljava/lang/String; access=1 static=0\n"
                + "notif_builder_signature LX/6gB;.A00()V access=1 code=1\n"
                + "notif_builder_builder caller=LX/6gB;.A00()V pc=0 target=Landroid/app/Notification$Builder;.build()Landroid/app/Notification;\n"
                + "notif_builder_pending_intent caller=LX/1S3;.A00()V pc=3 target=Landroid/app/PendingIntent;.getActivity(Landroid/content/Context;ILandroid/content/Intent;I)Landroid/app/PendingIntent;\n"
                + "notif_builder_extra_key caller=LX/6gB;.A00()V pc=6 key=session_id relation=operand\n"
                + "notif_builder_hatch_notif caller=LX/1S3;.A00()V pc=9 key=hatch_notif_session_id relation=operand\n"
                + "notif_builder_caller caller=LX/Caller;.create()V pc=0 target=LX/6gB;.A00()V\n"
                + "notif_builder_invoke caller=LX/6gB;.<init>()V pc=0 target=Ljava/lang/Object;.<init>()V\n";
        String flow = "method_dump notif_flow_v1 found=8 targets=4 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_flow_control owner=LX/29F; observed=1 fields=1 constructors=1 emits=1 invokes=1 call_sites=1\n"
                + "notif_flow_field LX/29F;.A00:LX/4sB; access=1 static=0\n"
                + "notif_flow_signature LX/29F;.<init>(LX/4sB;)V access=1 code=1 kind=constructor\n"
                + "notif_flow_signature LX/29F;.emit(Ljava/lang/Object;)V access=1 code=1 kind=emit\n"
                + "notif_flow_field LX/4sB;.A00:I access=1 static=0\n"
                + "notif_flow_signature LX/73x;.<init>(LX/6gJ;)V access=1 code=1 kind=constructor\n"
                + "notif_flow_signature LX/6gJ;.<init>()V access=1 code=1 kind=constructor\n"
                + "notif_flow_invoke caller=LX/29F;.emit(Ljava/lang/Object;)V pc=0 opcode=110 target=LX/6gB;.A00()V\n"
                + "notif_flow_caller caller=LX/Caller;.call()V access=1 pc=0 opcode=110 target=LX/29F;.emit(Ljava/lang/Object;)V\n";
        String withFlow = storedFields + flow;
        // Every retired probe can be replaced without carrying its rows forward.
        for (String retired : new String[]{v4, posts, notificationDump, model, coroutine, fcm, builder}) {
            assertCandidateRetention(storedFields + retired, withFlow, withFlow);
            assertCandidateRetention(retired, flow, flow);
            assertCandidateRetention(withFlow, storedFields + retired, withFlow);
        }
        assertCandidateRetention(storedFields + v4 + posts + notificationDump + model + coroutine + fcm + builder,
                withFlow, withFlow);
        assertCandidateRetention(storedFields, withFlow, withFlow);
        assertCandidateRetention(withFlow, storedFields, withFlow);
        assertCandidateRetention(flow, nextEmpty, flow);
        for (String line : flow.split("\\n")) {
            if (!line.matches("notif_flow_(field|signature|invoke|caller) .*")) continue;
            assertCandidateRetention(withFlow, withFlow.replace(line + "\n", ""), withFlow);
            assertCandidateRetention(line + "\n", nextEmpty, line + "\n");
        }
        String partialFlow = withFlow.replace("notif_flow_v1 found=8", "notif_flow_v1 found=8 deadline_hit=1");
        assertCandidateRetention(withFlow, partialFlow, partialFlow);
        String emptyFlow = "method_dump notif_flow_v1 found=0 targets=4\nnotif_flow_control owner=LX/29F; observed=0\n";
        assertCandidateRetention(storedFields, nextEmpty + fieldEvidence + emptyFlow, storedFields);
        // New flow evidence cannot erase existing field-reader evidence.
        assertCandidateRetention(storedFields, flow, storedFields);
        assertCandidateRetention(withFlow, flow, withFlow);
        String source = "method_dump notif_source_v1 found=6 targets=5 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_source_control owner=LX/2Ax; observed=1 fields=1 constructors=1 methods=1 invokes=1 call_sites=1\n"
                + "notif_source_field LX/2Ax;.A00:LX/4sB; access=1 static=0\n"
                + "notif_source_signature LX/2Ax;.<init>()V access=1 code=1 kind=constructor\n"
                + "notif_source_signature LX/2BF;.invoke()V access=1 code=1 kind=method\n"
                + "notif_source_invoke caller=LX/2Ax;.<init>()V pc=0 opcode=112 target=LX/4sB;.<init>()V\n"
                + "notif_source_caller caller=LX/Caller;.call()V access=1 pc=0 opcode=112 target=LX/2Ax;.<init>()V\n"
                + "notif_source_caller caller=LX/Caller;.call()V access=1 pc=3 opcode=118 target=LX/73x;.<init>()V\n";
        String withSource = source + withFlow;
        assertCandidateRetention(withFlow, withSource, withSource);
        // Source evidence has first priority when the shared deadline prevents older scans.
        assertCandidateRetention(withFlow, source, source);
        assertCandidateRetention(storedFields, source, source);
        assertCandidateRetention(withSource, withFlow, withSource);
        assertCandidateRetention(source, nextEmpty, source);
        for (String line : source.split("\\n")) {
            if (!line.matches("notif_source_(field|signature|invoke|caller) .*")) continue;
            assertCandidateRetention(withSource, withSource.replace(line + "\n", ""), withSource);
            assertCandidateRetention(line + "\n", nextEmpty, line + "\n");
        }
        String partialSource = source.replace("notif_source_v1 found=6", "notif_source_v1 found=6 deadline_hit=1");
        assertCandidateRetention(source, partialSource, partialSource);
        String emptySource = "method_dump notif_source_v1 found=0 targets=5\nnotif_source_control owner=LX/2Ax; observed=0\n";
        assertCandidateRetention(withFlow, nextEmpty + emptySource, withFlow);
        assertCandidateRetention(source, withFlow + emptySource, source);
        String push = "method_dump push_handler_v1 found=5 targets=1 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "push_handler_control owner=Lcom/facebook/aura/notifications/push/AuraPushHandler; observed=1\n"
                + "push_handler_field Lcom/facebook/aura/notifications/push/AuraPushHandler;.A00:I access=1 static=0\n"
                + "push_handler_signature Lcom/facebook/aura/notifications/push/AuraPushHandler;.<init>()V access=1 code=1 kind=constructor\n"
                + "push_handler_invoke caller=Lcom/facebook/aura/notifications/push/AuraPushHandler;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n"
                + "push_handler_caller caller=LX/Caller;.call()V access=1 pc=0 opcode=112 target=Lcom/facebook/aura/notifications/push/AuraPushHandler;.<init>()V\n"
                + "push_handler_string caller=Lcom/facebook/aura/notifications/push/AuraPushHandler;.handle()V pc=3 opcode=26 category=message\n";
        String withPush = push + withSource;
        // Handler evidence gets first priority even over complete, larger 1.9.1 reports.
        assertCandidateRetention(withSource, withPush, withPush);
        for (String older : new String[]{withSource, withFlow, storedFields, source, flow})
            assertCandidateRetention(older, push, push);
        assertCandidateRetention(withPush, withSource, withPush);
        assertCandidateRetention(push, nextEmpty, push);
        for (String line : push.split("\\n")) {
            if (!line.matches("push_handler_(field|signature|invoke|caller|string) .*")) continue;
            assertCandidateRetention(withPush, withPush.replace(line + "\n", ""), withPush);
            assertCandidateRetention(line + "\n", nextEmpty, line + "\n");
            assertCandidateRetention(withSource, line + "\n", line + "\n");
        }
        String partialPush = push.replace("push_handler_v1 found=5", "push_handler_v1 found=5 deadline_hit=1");
        assertCandidateRetention(push, partialPush, partialPush);
        String emptyPush = "method_dump push_handler_v1 found=0 targets=1\npush_handler_control observed=0\n";
        assertCandidateRetention(withSource, nextEmpty + emptyPush, withSource);
        assertCandidateRetention(push, withSource + emptyPush, push);
        String upstream = "method_dump push_upstream_v1 found=5 targets=1 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "push_upstream_control owner=LX/7UA; observed=1\n"
                + "push_upstream_field LX/7UA;.A00:I access=1 static=0\n"
                + "push_upstream_signature LX/7UA;.<init>()V access=1 code=1 kind=constructor\n"
                + "push_upstream_invoke caller=LX/7UA;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n"
                + "push_upstream_caller caller=LX/Caller;.call()V access=1 pc=0 opcode=112 target=LX/7UA;.<init>()V\n"
                + "push_upstream_string caller=LX/7UA;.handle()V pc=3 opcode=26 category=message\n";
        String withUpstream = upstream + withPush;
        // Upstream evidence gets first priority even over complete, larger 1.9.2 reports.
        assertCandidateRetention(withPush, withUpstream, withUpstream);
        for (String older : new String[]{withPush, withFlow, storedFields, source, flow})
            assertCandidateRetention(older, upstream, upstream);
        assertCandidateRetention(withUpstream, withPush, withUpstream);
        assertCandidateRetention(upstream, nextEmpty, upstream);
        for (String line : upstream.split("\\n")) {
            if (!line.matches("push_upstream_(field|signature|invoke|caller|string) .*")) continue;
            assertCandidateRetention(withUpstream, withUpstream.replace(line + "\n", ""), withUpstream);
            assertCandidateRetention(line + "\n", nextEmpty, line + "\n");
            assertCandidateRetention(withPush, line + "\n", line + "\n");
        }
        String partialUpstream = upstream.replace("push_upstream_v1 found=5", "push_upstream_v1 found=5 deadline_hit=1");
        assertCandidateRetention(upstream, partialUpstream, partialUpstream);
        String emptyUpstream = "method_dump push_upstream_v1 found=0 targets=1\npush_upstream_control observed=0\n";
        assertCandidateRetention(withPush, nextEmpty + emptyUpstream, withPush);
        assertCandidateRetention(upstream, withPush + emptyUpstream, upstream);
        String origin = "method_dump push_origin_v1 found=5 targets=1 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "push_origin_control owner=LX/5uf; observed=1\n"
                + "push_origin_field LX/5uf;.A00:I access=1 static=0\n"
                + "push_origin_signature LX/5uf;.<init>()V access=1 code=1 kind=constructor\n"
                + "push_origin_invoke caller=LX/5uf;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n"
                + "push_origin_caller caller=LX/Caller;.call()V access=1 pc=0 opcode=112 target=LX/5uf;.<init>()V\n"
                + "push_origin_string caller=LX/5uf;.handle()V pc=3 opcode=26 category=message\n";
        String withOrigin = origin + withUpstream;
        // Origin evidence gets first priority even over complete, larger 1.9.3 reports.
        assertCandidateRetention(withUpstream, withOrigin, withOrigin);
        for (String older : new String[]{withUpstream, withPush, withSource, withFlow, storedFields, upstream, source, flow})
            assertCandidateRetention(older, origin, origin);
        assertCandidateRetention(withOrigin, withUpstream, withOrigin);
        assertCandidateRetention(origin, nextEmpty, origin);
        for (String line : origin.split("\\n")) {
            if (!line.matches("push_origin_(field|signature|invoke|caller|string) .*")) continue;
            assertCandidateRetention(withOrigin, withOrigin.replace(line + "\n", ""), withOrigin);
            assertCandidateRetention(line + "\n", nextEmpty, line + "\n");
            assertCandidateRetention(withUpstream, line + "\n", line + "\n");
        }
        String partialOrigin = origin.replace("push_origin_v1 found=5", "push_origin_v1 found=5 deadline_hit=1");
        assertCandidateRetention(origin, partialOrigin, partialOrigin);
        String emptyOrigin = "method_dump push_origin_v1 found=0 targets=1\npush_origin_control observed=0\n";
        assertCandidateRetention(withUpstream, nextEmpty + emptyOrigin, withUpstream);
        assertCandidateRetention(origin, withUpstream + emptyOrigin, origin);
        String originMode = "push_origin_scan_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0\n";
        String originOnly = origin.replace("guest_invocation=0", "guest_invocation=0 scan_complete=1") + originMode;
        String originOnlyPartial = originOnly.replace("scan_complete=1", "scan_complete=0");
        String originOnlyEmpty = emptyOrigin + originMode;
        // Same origin rows migrate away from all older evidence and completeness gates.
        assertCandidateRetention(withOrigin + storedFields, originOnly, originOnly);
        assertCandidateRetention(withOrigin, originOnlyPartial, originOnlyPartial);
        assertCandidateRetention(withUpstream + storedFields, originOnlyEmpty, originOnlyEmpty);
        assertCandidateRetention(originOnlyPartial, originOnly, originOnly);
        assertCandidateRetention(originOnly, originOnlyPartial, originOnly);
        assertCandidateRetention(originOnly, originOnlyEmpty, originOnly);
        assertCandidateRetention(originOnly, withOrigin, originOnly);
        // Scan versions and match counters are controls, not evidence rows.
        // A v196 report containing real evidence must allow a v1920 refresh.
        String origin196 = originOnly.replace("push_origin_scan_v1920", "push_origin_scan_v196");
        String match1 = "push_origin_match_v1 dex_files=1 type_refs=1 normalized_type_refs=0 case_only_type_refs=0 method_refs=2 class_defs=1 case_sensitive=1\n";
        String match2 = match1.replace("dex_files=1", "dex_files=2");
        assertCandidateRetention(origin196, originOnly + match1, originOnly + match1);
        String origin197 = originOnly.replace("push_origin_scan_v1920", "push_origin_scan_v197");
        assertCandidateRetention(origin197 + match1, originOnly + match2, originOnly + match2);
        assertCandidateRetention(originOnly + match1, originOnly + match2, originOnly + match2);
        assertCandidateRetention(originOnly + match1, originOnlyEmpty + match2, originOnly + match1);
        assertCandidateRetention(emptyOrigin + match1, originOnlyEmpty + match2, originOnlyEmpty + match2);
        // Device v198/v199 report: a case-only type ref, but no origin evidence.
        // The v1920 report must replace it and retain the actual resolved spelling.
        String oldCaseOnly = (originOnlyEmpty + match1)
                .replace("push_origin_scan_v1920", "push_origin_scan_v198")
                .replace("type_refs=1 normalized", "type_refs=0 normalized")
                .replace("case_only_type_refs=0 method_refs=2 class_defs=1", "case_only_type_refs=1 method_refs=0 class_defs=0");
        String resolved = originOnly.replace("LX/5uf;", "LX/5uF;")
                + match1.replace("case_only_type_refs=0", "case_only_type_refs=1").replace("case_sensitive=1", "case_sensitive=0")
                + "push_origin_resolution_v1 requested_descriptor=LX/5uf; resolved_descriptor=LX/5uF; candidates=1\n";
        assertCandidateRetention(oldCaseOnly, resolved, resolved);
        assertCandidateRetention(resolved, oldCaseOnly, resolved);
        assertCandidateRetention(resolved, resolved.replace("scan_complete=1", "scan_complete=0"), resolved);
        // 1.9.12 must refresh local 1.9.10 reports without losing resolved evidence.
        String previousResolved = resolved.replace("push_origin_scan_v1920", "push_origin_scan_v1910");
        assertCandidateRetention(previousResolved, resolved, resolved);
        assertCandidateRetention(resolved, previousResolved, resolved);
        assertCandidateRetention(previousResolved, originOnlyEmpty, previousResolved);
        String chainHeader = "method_dump push_chain_v1920 found=3 read_only=1 scan_complete=1 reason=none\n";
        String chainRows = "push_chain_field LX/BGH;.state:LX/DHP; access=1 static=0\n"
                + "push_chain_signature LX/3U8;.A04(LX/4y3;)LX/7Kz; access=9 code=1\n"
                + "push_chain_invoke depth=1 caller=LX/Hop;.a()V target=LX/Other;.b()V\n"
                + "push_origin_entry_caller source=0 dex=1 caller=LX/Caller;.a()V target=LX/5uF;.run()V\n";
        String chain = resolved + chainHeader + chainRows;
        assertCandidateRetention(previousResolved, chain, chain);
        assertCandidateRetention(chain, previousResolved, chain);
        for (String row : chainRows.split("\n"))
            assertCandidateRetention(chain, chain.replace(row + "\n", ""), chain);
        assertCandidateRetention(chain, chain.replace(chainHeader, chainHeader.replace("scan_complete=1", "scan_complete=0")), chain);
        // Positive new-target evidence is not blocked by a previous-version full origin budget.
        String partialChain = originOnlyEmpty + chainHeader.replace("scan_complete=1", "scan_complete=0") + chainRows;
        assertCandidateRetention(previousResolved, partialChain, partialChain);
        // A capped one-hop dump must not weaken the independent caller coverage guard.
        String callersComplete = "push_origin_callers_v1920 scope=static_noarg_void_and_run scan_complete=1 reason=none\n";
        String chainWithCompleteCallers = partialChain + callersComplete;
        String callersIncomplete = chainWithCompleteCallers.replace(callersComplete,
                callersComplete.replace("scan_complete=1 reason=none", "scan_complete=0 reason=deadline"));
        assertCandidateRetention(chainWithCompleteCallers, callersIncomplete, chainWithCompleteCallers);
        assertCandidateRetention(chainWithCompleteCallers, partialChain, chainWithCompleteCallers);
        assertCandidateRetention(callersIncomplete, chainWithCompleteCallers, chainWithCompleteCallers);
        String referenceHeader = "push_refs_singleton_v1920 scan_complete=1 reason=none\n"
                + "push_refs_upstream_v1920 scan_complete=1 reason=none\n";
        String referenceRows = "push_refs_singleton_reference caller=LX/Scheduler;.a()V target=LX/5uF;.a00:LX/5uF;\n"
                + "push_refs_singleton_invoke depth=0 caller=LX/Scheduler;.a()V target=LX/Executor;.execute()V\n"
                + "push_refs_upstream_reference caller=LX/Other;.b()V target=LX/7UA;.entry()V branch=other_entry\n";
        String referenceMode = "push_refs_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0\n";
        String references = originOnlyEmpty + referenceHeader + referenceRows + referenceMode;
        // New reference evidence must migrate a full previous-version origin report.
        String previous1913 = chain.replace("v1920", "v1913");
        assertCandidateRetention(previous1913, references, references);
        assertCandidateRetention(references, previous1913, references);
        for (String row : referenceRows.split("\n"))
            assertCandidateRetention(references, references.replace(row + "\n", ""), references);
        for (String lane : new String[]{"singleton", "upstream"}) {
            String partial = references.replace("push_refs_" + lane + "_v1920 scan_complete=1",
                    "push_refs_" + lane + "_v1920 scan_complete=0");
            assertCandidateRetention(references, partial, references);
            assertCandidateRetention(partial, references, references);
        }
        String attachHeader = "attach_push_a06_v1920 scan_complete=1 reason=none\n"
                + "attach_push_ak5_v1920 scan_complete=1 reason=none\n"
                + "attach_push_a02_v1920 scan_complete=1 reason=none\n"
                + "attach_push_6v0_v1920 scan_complete=1 reason=none\n"
                + "attach_push_5v1_v1920 scan_complete=1 reason=none\n"
                + "attach_push_73x_v1920 scan_complete=1 reason=none\n"
                + "attach_push_attach_v1920 scan_complete=1 reason=none\n";
        String attachRows = "attach_push_reference lane=a06 kind=handler_invoke caller=LX/Receiver;.run()V\n"
                + "attach_push_argument lane=attach arg=0 origin=parameter:0\n"
                + "attach_push_signature lane=attach caller=LX/HatchNodeClientAttachment;.a01()V\n"
                + "attach_push_invoke lane=a06 caller=LX/Receiver;.run()V target=LX/Hop;.run()V\n"
                + "attach_push_resolution lane=a06 requested=LX/73x; resolved=LX/73x;\n"
                + "attach_push_unresolved lane=attach target=LX/External;.run()V\n"
                + "attach_push_field lane=attach field=LX/5u0;.A00:LX/5v1; values=0\n"
                + "attach_push_method lane=attach caller=LX/6LX;.A6S()V\n"
                + "attach_push_field_access lane=attach target=LX/5u0;.A00:LX/5v1; values=0\n"
                + "attach_push_control lane=attach pc=0 opcode=56 branch_pc=8 values=0\n"
                + "attach_push_schedule lane=attach kind=handler_enqueue\n";
        String attachMode = "attach_push_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0\n";
        String attach = references + attachHeader + attachRows + attachMode;
        assertCandidateRetention(references, attach, attach);
        String staleAttach = attach.replace("v1920", "v1918")
                .replace("resolved=LX/73x;", "resolved=LX/73X;");
        assertCandidateRetention(staleAttach, attach, attach);
        assertCandidateRetention(attach, staleAttach, attach);
        for (String version : new String[]{"v1914", "v1915", "v1916", "v1917", "v1918", "v1919"}) {
            String previousAttachVersion = chain.replace("v1920", version);
            assertCandidateRetention(previousAttachVersion, attach, attach);
            assertCandidateRetention(attach, previousAttachVersion, attach);
        }
        assertCandidateRetention(attach, references, attach);
        for (String row : attachRows.split("\n"))
            assertCandidateRetention(attach, attach.replace(row + "\n", ""), attach);
        for (String lane : new String[]{"ak5", "a02", "6v0", "5v1", "a06", "73x", "attach"}) {
            String partial = attach.replace("attach_push_" + lane + "_v1920 scan_complete=1",
                    "attach_push_" + lane + "_v1920 scan_complete=0");
            assertCandidateRetention(attach, partial, attach);
            assertCandidateRetention(partial, attach, attach);
        }
        for (String line : resolved.split("\n")) {
            if (line.matches("push_origin_(field|signature|invoke|caller|string) .*"))
                assertCandidateRetention(resolved, resolved.replace(line + "\n", ""), resolved);
        }
        for (String line : origin.split("\n")) {
            if (line.matches("push_origin_(field|signature|invoke|caller|string) .*"))
                assertCandidateRetention(originOnly, originOnly.replace(line + "\n", ""), originOnly);
        }
        assertCandidateRetention(storedFields, nextEmpty + fieldEmpty, storedFields);
        assertCandidateRetention(storedFields, old169 + fieldEmpty, storedFields);
        assertCandidateRetention(storedFields, old169, storedFields);
        assertCandidateRetention(old169 + fieldEmpty, nextEmpty + fieldEvidence, nextEmpty + fieldEvidence);
        // 1.7.1: v1 field hits remain evidence, but compact v2 readers upgrade
        // even complete/higher-candidate v1 reports. Empty v2 cannot erase them.
        String legacyFields = storedFields.replace("field_reads_6yp_v2", "field_reads_6yp_v1");
        assertCandidateRetention(legacyFields, nextEmpty + fieldEvidence, nextEmpty + fieldEvidence);
        assertCandidateRetention(legacyFields, nextEmpty + fieldEmpty, legacyFields);
        assertCandidateRetention(legacyFields, old169 + fieldEmpty, legacyFields);
        assertCandidateRetention(legacyFields, old169, legacyFields);
        assertCandidateRetention(storedFields, legacyFields, storedFields);
        // 1.6.2: useful metadata replaces an empty stored scan, including
        // complete/high-candidate ones. Entry counts are never DEX evidence.
        assertCandidateRetention("", withMetadata, withMetadata);
        assertCandidateRetention(empty, withMetadata, withMetadata);
        assertCandidateRetention(nextEmpty, withMetadata, withMetadata);
        assertCandidateRetention(old, withMetadata, old);
        assertCandidateRetention(withMetadata, old, old);
        // Every evidence signal independently protects storage. Neither a
        // deadline nor incomplete class coverage invalidates positive evidence.
        for (String evidence : new String[]{
                "method_scan sources=1/2 dex_parsed=0 errors=1 deadline_hit=1\n",
                "method_scan sources=0/2 dex_parsed=1 errors=1 deadline_hit=1\n",
                "caller_xref lifecycle_constructors_v1 hits=1 dropped=0 deadline_hit=1\n",
                "caller_xref engine_a0a_v1 hits=12 dropped=0 deadline_hit=1\n",
                "caller_xref state_6yp_constructor_v1 hits=1 dropped=0 deadline_hit=1\n",
                "method_dump gateway_entry_v1 targets=9 found=1 deadline_hit=1\n",
                "method_dump lifecycle_dispatch_v1 targets=4 found=1 deadline_hit=1\n",
                "method_dump presence_entry_v1 targets=2 found=1 deadline_hit=1\n",
                "caller_xref presence_entry_v1 hits=1 dropped=0 deadline_hit=1\n",
                "method_dump lease_entry_v1 targets=1 found=1 deadline_hit=1\n",
                "caller_xref lease_entry_v1 target=5sf.A00 hits=1 dropped=0 deadline_hit=1\n",
                "string_xref lease_entry_v1 target=presence_surface hits=1 dropped=0 deadline_hit=1\n",
                "string_xref lease_entry_v1 target=host_lease hits=1 dropped=0 deadline_hit=1\n",
                "string_xref lease_entry_v1 target=operation_lease hits=1 dropped=0 deadline_hit=1\n",
                "field_reads_6yp_v2 hits=0001 dropped=0 deadline_hit=1\n",
                "field_reads_6yp_v1 hits=0001 dropped=0 deadline_hit=1\n",
                "method_scan sources=0001/2\r\n",
                "method_scan dex_parsed=99999999999999999999"}) {
            String stored = "scan=fixture candidates=0 complete=0 budgeted=1\n" + evidence;
            assertCandidateRetention(stored, empty, stored);
            assertCandidateRetention(stored, withMetadata, stored);
            assertCandidateRetention(empty, stored, stored);
        }
        // Positive new evidence still enables the existing marker upgrade,
        // with fewer candidates/partial scans and each signal in isolation.
        for (String next : new String[]{
                nextEmpty.replace("sources=0/2", "sources=1/2"),
                nextEmpty.replace("dex_parsed=0", "dex_parsed=1"),
                nextEmpty.replace(caller, caller.replace("hits=0", "hits=1")),
                nextEmpty.replace(engine, engine.replace("hits=0", "hits=1")),
                nextEmpty.replace(state, state.replace("hits=0", "hits=1")),
                nextEmpty.replace("found=0", "found=1")}) {
            assertCandidateRetention(old, next, next);
            assertCandidateRetention(old163, next, next);
        }
        // Empty stored scans can refresh despite inflated candidate counts,
        // complete=1 or newer markers. Non-summary and malformed numbers do
        // not establish evidence; source totals and omission counts never do.
        for (String noEvidence : new String[]{
                "", metadata, "method_scan source_metadata_omitted=99\n",
                "method_scan sources=0/99 dex_parsed=0 errors=99\n",
                "method_scan sources=0/1\ndex_parsed=1\nhits=1 found=1\n",
                "class_describe classes=12\nmethod_scan source_failures_omitted=9\n",
                "method_scan sources=-1/2 dex_parsed=-1\ncaller_xref hits=-1\nmethod_dump found=-1\n",
                "method_scan sources=1x/2 dex_parsed=1x\ncaller_xref hits=1x\nmethod_dump found=1x\n",
                "method_scan sources=1.5/2 dex_parsed=1.5\ncaller_xref hits=1.5\nmethod_dump found=1.5\n",
                "field_reads_6yp_v2 hits=0 dropped=99\nfield A00 readers=99\n",
                "field_reads_6yp_v2 hits=-1\nfield_reads_6yp_v2 hits=1x\nfield_reads_6yp_v2 hits=1.5\n",
                "  field_reads_6yp_v2 hits=1\nfield_reads reader_lines_omitted=99\n",
                "field_reads_6yp_v1 hits=0 dropped=99\nfield A00 readers=99\n",
                "field_reads_6yp_v1 hits=-1\nfield_reads_6yp_v1 hits=1x\nfield_reads_6yp_v1 hits=1.5\n",
                "field_reads_6yp_v3 hits=1\n",
                "  method_scan sources=1/2\nmethod Example caller_xref hits=1\n  const-string method_dump found=1\n"}) {
            String stored = empty + noEvidence;
            assertCandidateRetention(stored, nextEmpty, nextEmpty);
            assertCandidateRetention(old, stored, old);
        }
        java.nio.file.Files.delete(new java.io.File(BlackBoxCore.getContext().getNoBackupFilesDir(),
                "presence-candidates-v1").toPath());
        System.out.println("PASS 1.6.1 scan evidence retention, empty refresh and marker upgrade guards");
        System.out.println("PASS 1.6.2 metadata refresh without displacing scan evidence");
        System.out.println("PASS 1.7.1 field-reader evidence survives empty/unrelated scans and upgrades zero-hit reports");
    }
    static void candidateRetention() throws Exception {
        var context = BlackBoxCore.getContext();
        var file = new java.io.File(context.getNoBackupFilesDir(), "presence-candidates-v1").toPath();
        // Each of the old candidate-count/completeness guards must allow the
        // 1.5.8 marker upgrade; once upgraded the normal guards still apply.
        for (int oldCount : new int[]{6, 24}) {
            for (boolean deadline : new boolean[]{false, true}) {
                String old = candidateReport(oldCount, true, false, false);
                String next = candidateReport(6, false, deadline, true);
                java.nio.file.Files.writeString(file, old);
                NotificationChecks.recordPresenceCandidates(next);
                NotificationChecks.WRITER.submit(() -> {}).get();
                assert java.nio.file.Files.readString(file).equals(next);
            }
        }
        // 1.5.9 independently supersedes a 1.5.8 report that already has
        // method_dump, even with fewer candidates or a partial scan.
        String callerMarker = "caller_xref lifecycle_constructors_v1 hits=1 dropped=0 deadline_hit=";
        for (int oldCount : new int[]{6, 24}) {
            for (boolean deadline : new boolean[]{false, true}) {
                String old = candidateReport(oldCount, true, false, true);
                String next = candidateReport(6, false, deadline, true)
                        + callerMarker + (deadline ? 1 : 0) + "\n";
                java.nio.file.Files.writeString(file, old);
                NotificationChecks.recordPresenceCandidates(next);
                NotificationChecks.WRITER.submit(() -> {}).get();
                assert java.nio.file.Files.readString(file).equals(next);
            }
        }
        String complete = candidateReport(24, true, false, true) + callerMarker + "0\n";
        java.nio.file.Files.writeString(file, complete);
        for (String partial : new String[]{candidateReport(6, false, true, true) + callerMarker + "1\n",
                candidateReport(6, true, false, true) + callerMarker + "0\n",
                candidateReport(24, false, false, true) + callerMarker + "0\n"}) {
            NotificationChecks.recordPresenceCandidates(partial);
            NotificationChecks.WRITER.submit(() -> {}).get();
            assert java.nio.file.Files.readString(file).equals(complete);
        }
        // 1.6.0 independently upgrades reports with both older markers.
        String engineMarker = "caller_xref engine_a0a_v1 hits=1 dropped=0 deadline_hit=";
        for (int oldCount : new int[]{6, 24}) {
            for (boolean deadline : new boolean[]{false, true}) {
                String old = candidateReport(oldCount, true, false, true) + callerMarker + "0\n";
                String next = candidateReport(6, false, deadline, true)
                        + engineMarker + (deadline ? 1 : 0) + "\n" + callerMarker + "0\n";
                java.nio.file.Files.writeString(file, old);
                NotificationChecks.recordPresenceCandidates(next);
                NotificationChecks.WRITER.submit(() -> {}).get();
                assert java.nio.file.Files.readString(file).equals(next);
            }
        }
        complete += engineMarker + "0\n";
        java.nio.file.Files.writeString(file, complete);
        for (String partial : new String[]{candidateReport(6, false, true, true) + callerMarker + "1\n",
                candidateReport(6, true, false, true) + callerMarker + "0\n",
                candidateReport(24, false, false, true) + callerMarker + "0\n"}) {
            NotificationChecks.recordPresenceCandidates(partial + engineMarker + "1\n");
            NotificationChecks.WRITER.submit(() -> {}).get();
            assert java.nio.file.Files.readString(file).equals(complete);
        }
        // 1.6.4 upgrades 1.6.3 independently of all older markers, including
        // fewer/equal candidates and deadline-truncated string/xref scans.
        String stateMarker = "caller_xref state_6yp_constructor_v1 hits=1 dropped=0 deadline_hit=";
        for (int oldCount : new int[]{6, 24}) {
            for (boolean deadline : new boolean[]{false, true}) {
                String old = candidateReport(oldCount, true, false, true)
                        + callerMarker + "0\n" + engineMarker + "0\n";
                String next = candidateReport(6, false, deadline, true)
                        + callerMarker + "0\n" + engineMarker + "0\n"
                        + stateMarker + (deadline ? 1 : 0) + "\n";
                assertCandidateRetention(old, next, next);
            }
        }
        complete += stateMarker + "0\n";
        for (String partial : new String[]{candidateReport(6, false, true, true),
                candidateReport(6, true, false, true), candidateReport(24, false, false, true)}) {
            assertCandidateRetention(complete, partial + callerMarker + "0\n"
                    + engineMarker + "0\n" + stateMarker + "1\n", complete);
        }
        // 1.6.5 independently supersedes 1.6.4 even when all legacy markers
        // and complete/high-count scans are already present. Same-marker
        // refreshes must still respect normal count/completeness guards.
        String lifecycleDump = "method_dump lifecycle_dispatch_v1 targets=4 found=4 deadline_hit=";
        for (int oldCount : new int[]{6, 24}) {
            for (boolean deadline : new boolean[]{false, true}) {
                String old = candidateReport(oldCount, true, false, true)
                        + callerMarker + "0\n" + engineMarker + "0\n" + stateMarker + "0\n";
                String next = candidateReport(6, false, deadline, true)
                        + callerMarker + "0\n" + engineMarker + "0\n" + stateMarker + "0\n"
                        + lifecycleDump + (deadline ? 1 : 0) + "\n";
                assertCandidateRetention(old, next, next);
            }
        }
        complete += lifecycleDump + "0\n";
        for (String partial : new String[]{candidateReport(6, false, true, true),
                candidateReport(6, true, false, true), candidateReport(24, false, false, true)}) {
            assertCandidateRetention(complete, partial + callerMarker + "0\n"
                    + engineMarker + "0\n" + stateMarker + "0\n" + lifecycleDump + "1\n", complete);
        }
        String fieldMarker = "field_reads_6yp_v2 hits=8 dropped=0 deadline_hit=";
        for (int oldCount : new int[]{6, 24}) {
            for (boolean deadline : new boolean[]{false, true}) {
                String old = candidateReport(oldCount, true, false, true)
                        + callerMarker + "0\n" + engineMarker + "0\n" + stateMarker + "0\n"
                        + lifecycleDump + "0\nfield_reads_6yp_v1 hits=52 dropped=0 deadline_hit=0\n"
                        + "field_reads reader_lines_omitted=42\n";
                String next = candidateReport(6, false, deadline, true)
                        + callerMarker + "0\n" + engineMarker + "0\n" + stateMarker + "0\n"
                        + lifecycleDump + "1\n" + fieldMarker + (deadline ? 1 : 0) + "\n";
                assertCandidateRetention(old, next, next);
            }
        }
        complete += fieldMarker + "0\n";
        for (String partial : new String[]{candidateReport(6, false, true, true),
                candidateReport(6, true, false, true), candidateReport(24, false, false, true)}) {
            assertCandidateRetention(complete, partial + callerMarker + "0\n"
                    + engineMarker + "0\n" + stateMarker + "0\n" + lifecycleDump + "1\n"
                    + fieldMarker + "1\n", complete);
        }
        // The new entry marker upgrades an otherwise complete 1.7.2 report
        // with every older marker, even with fewer candidates/partial scans.
        String entryMarker = "method_dump presence_entry_v1 targets=2 found=2 deadline_hit=";
        for (boolean deadline : new boolean[]{false, true}) {
            String next = candidateReport(6, false, deadline, true)
                    + callerMarker + "0\n" + engineMarker + "0\n" + stateMarker + "0\n"
                    + lifecycleDump + "0\n" + fieldMarker + "0\n"
                    + entryMarker + (deadline ? 1 : 0) + "\n";
            assertCandidateRetention(complete, next, next);
        }
        complete += entryMarker + "0\n";
        for (String partial : new String[]{candidateReport(6, false, true, true),
                candidateReport(6, true, false, true), candidateReport(24, false, false, true)}) {
            assertCandidateRetention(complete, partial + callerMarker + "0\n"
                    + engineMarker + "0\n" + stateMarker + "0\n" + lifecycleDump + "1\n"
                    + fieldMarker + "1\n" + entryMarker + "1\n", complete);
        }
        // Lease marker upgrades 1.7.3 despite fewer candidates/deadline,
        // without bypassing the evidence/reader guards tested above.
        String leaseMarker = "method_dump lease_entry_v1 targets=1 found=1 deadline_hit=";
        for (boolean deadline : new boolean[]{false, true}) {
            String next = candidateReport(6, false, deadline, true)
                    + callerMarker + "0\n" + engineMarker + "0\n" + stateMarker + "0\n"
                    + lifecycleDump + "0\n" + fieldMarker + "0\n" + entryMarker + "0\n"
                    + leaseMarker + (deadline ? 1 : 0) + "\n";
            assertCandidateRetention(complete, next, next);
        }
        complete += leaseMarker + "0\n";
        for (String partial : new String[]{candidateReport(6, false, true, true),
                candidateReport(6, true, false, true), candidateReport(24, false, false, true)}) {
            assertCandidateRetention(complete, partial + callerMarker + "0\n"
                    + engineMarker + "0\n" + stateMarker + "0\n" + lifecycleDump + "1\n"
                    + fieldMarker + "1\n" + entryMarker + "1\n" + leaseMarker + "1\n", complete);
        }
        var utf8 = java.nio.charset.StandardCharsets.UTF_8;
        String tail = "class X.4ue final_candidate_tail\n";
        int room = NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES
                - complete.getBytes(utf8).length - tail.getBytes(utf8).length;
        String full = complete + "界".repeat(room / 3) + "x".repeat(room % 3) + tail;
        assert full.getBytes(utf8).length == NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES;
        java.nio.file.Files.delete(file);
        NotificationChecks.recordPresenceCandidates(full);
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert java.nio.file.Files.readString(file).equals(full);
        assert NotificationChecks.diagnostics(context).contains(full.trim());
        // Multibyte overflow is explicitly partial, valid UTF-8 and within the storage budget,
        // including the footer. It must not be measured in Java chars.
        java.nio.file.Files.delete(file);
        String oversizedRows = "界😀\n".repeat(NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES / 8 + 1);
        NotificationChecks.recordPresenceCandidates(complete + oversizedRows);
        NotificationChecks.WRITER.submit(() -> {}).get();
        byte[] bytes = java.nio.file.Files.readAllBytes(file);
        assert bytes.length <= NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES;
        String capped = utf8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        assert capped.contains("complete=0") && !capped.contains("complete=1");
        assert capped.endsWith("\n... truncated\n");
        // Old oversized files receive a visible export marker as well.
        java.nio.file.Files.writeString(file, complete + oversizedRows);
        var summary = NotificationChecks.class.getDeclaredMethod(
                "presenceCandidatesForSummary", android.content.Context.class);
        summary.setAccessible(true);
        String exported = (String) summary.invoke(null, context);
        assert exported.getBytes(utf8).length <= NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES;
        assert exported.contains("candidate report truncated for export");
        assert exported.contains("complete=0");
        java.nio.file.Files.delete(file);
        System.out.println("PASS 1.5.8/1.5.9/1.6.0/1.6.4/1.6.5/1.7.1 candidate retention upgrades and UTF-8 storage/export budgets");
    }
    static void lifecycleState() throws Exception {
        var context = BlackBoxCore.getContext();
        var file = new java.io.File(context.getNoBackupFilesDir(), "muse-lifecycle-state-v1").toPath();
        var summary = NotificationChecks.class.getDeclaredMethod(
                "museLifecycleForSummary", android.content.Context.class);
        summary.setAccessible(true);
        java.nio.file.Files.deleteIfExists(file);
        String empty = (String) summary.invoke(null, context);
        assert empty.contains("global samples=0 latest_profile=unknown A00-A07=-------- sampled_ms=0");
        String sampleFailures = "\nlifecycle_fail cnf/no_method/null_conn/null_state/access/invoke/other=";
        String dispatchCounts = "\nlifecycle_dispatch_v1 global ok/skipped_off=";
        String dispatchFailures = "\nlifecycle_dispatch_fail cnf/no_method/null_engine/access/invoke/other=";
        assert empty.contains(sampleFailures + "0/0/0/0/0/0/0\n");
        assert empty.contains(dispatchCounts + "0/0\n");
        assert empty.endsWith(dispatchFailures + "0/0/0/0/0/0\n");
        NotificationChecks.identify("com.facebook.aura", 17, "a1b2c3");
        NotificationChecks.recordMuseLifecycleState(0x81, -1, -2);
        NotificationChecks.WRITER.submit(() -> {}).get();
        String first = (String) summary.invoke(null, context);
        assert first.contains("samples=1 latest_profile=a1b2c3 A00-A07=10000001");
        assert first.contains(dispatchCounts + "0/1\n");
        for (int reason = 0; reason < 7; reason++)
            NotificationChecks.recordMuseLifecycleState(-1, reason, -3);
        NotificationChecks.WRITER.submit(() -> {}).get();
        String failed = (String) summary.invoke(null, context);
        // Failures preserve both the last good pattern and its timestamp.
        assert failed.split("\n")[0].equals(first.split("\n")[0]);
        assert failed.contains(sampleFailures + "1/1/1/1/1/1/1\n");
        assert failed.substring(failed.indexOf(dispatchCounts)).equals(first.substring(first.indexOf(dispatchCounts)));
        NotificationChecks.identify("com.facebook.aura", 18, "d4e5f6");
        NotificationChecks.recordMuseLifecycleState(0x06, -1, -1);
        NotificationChecks.WRITER.submit(() -> {}).get();
        String next = (String) summary.invoke(null, context);
        assert next.contains("samples=2 latest_profile=d4e5f6 A00-A07=00000110");
        assert next.contains(sampleFailures + "1/1/1/1/1/1/1\n");
        assert next.contains(dispatchCounts + "1/1\n");
        // Dispatch failures still retain the observed pattern and count the sample.
        for (int reason = 0; reason < 6; reason++)
            NotificationChecks.recordMuseLifecycleState(0xc0, -1, reason);
        NotificationChecks.WRITER.submit(() -> {}).get();
        next = (String) summary.invoke(null, context);
        assert next.contains("samples=8 latest_profile=d4e5f6 A00-A07=11000000");
        assert next.contains(sampleFailures + "1/1/1/1/1/1/1\n");
        assert next.contains(dispatchCounts + "1/1\n");
        assert next.endsWith(dispatchFailures + "1/1/1/1/1/1\n");
        String diagnostics = NotificationChecks.diagnostics(context);
        assert diagnostics.contains(next);
        assert diagnostics.indexOf("\nPresence candidates") < diagnostics.indexOf(next);
        // Fixed storage and validation; a busy export never interferes with a writer.
        byte[] stored = java.nio.file.Files.readAllBytes(file);
        assert stored.length == 148;
        try (var journal = new java.io.RandomAccessFile(
                new java.io.File(context.getNoBackupFilesDir(), "registration-trace-v1"), "rw");
             var lock = journal.getChannel().lock()) {
            assert summary.invoke(null, context).equals("lifecycle_state_v1 busy\n");
            assert java.util.Arrays.equals(stored, java.nio.file.Files.readAllBytes(file));
        }
        for (int[] bad : new int[][]{{256,-1,-1}, {-2,0,-3}, {0,0,-3}, {-1,-1,-3}, {-1,7,-3},
                {0,-1,-3}, {0,-1,6}, {0,-1,-4}, {-1,0,-2}, {-1,0,-1}, {-1,0,0}})
            NotificationChecks.recordMuseLifecycleState(bad[0], bad[1], bad[2]);
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert java.util.Arrays.equals(stored, java.nio.file.Files.readAllBytes(file));
        assert next.equals(summary.invoke(null, context));
        // Upgrade a persisted 1.6.7 snapshot without losing its observations.
        try (var out = new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(file))) {
            out.writeInt(1); out.writeInt(255); out.writeInt(0xffffff);
            out.writeLong(Long.MAX_VALUE); out.writeLong(Long.MAX_VALUE);
            for (int i = 0; i < 7; i++) out.writeLong(Long.MAX_VALUE);
        }
        String legacy = (String) summary.invoke(null, context);
        assert legacy.contains("samples=" + Long.MAX_VALUE);
        assert legacy.contains(dispatchCounts + "0/0\n");
        NotificationChecks.recordMuseLifecycleState(0, -1, -1);
        NotificationChecks.WRITER.submit(() -> {}).get();
        String upgraded = (String) summary.invoke(null, context);
        assert upgraded.split("\n")[0].equals(legacy.split("\n")[0]);
        assert upgraded.split("\n")[1].equals(legacy.split("\n")[1]);
        assert upgraded.contains(dispatchCounts + "1/0\n");
        assert java.nio.file.Files.size(file) == 148;
        // Simulate restart at saturated counters, including all dispatch outcomes.
        try (var out = new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(file))) {
            out.writeInt(2); out.writeInt(255); out.writeInt(0xffffff);
            for (int i = 0; i < 17; i++) out.writeLong(Long.MAX_VALUE);
        }
        stored = java.nio.file.Files.readAllBytes(file);
        NotificationChecks.recordMuseLifecycleState(0, -1, -1);
        NotificationChecks.recordMuseLifecycleState(0, -1, -2);
        for (int reason = 0; reason < 6; reason++) NotificationChecks.recordMuseLifecycleState(0, -1, reason);
        for (int reason = 0; reason < 7; reason++) NotificationChecks.recordMuseLifecycleState(-1, reason, -3);
        NotificationChecks.WRITER.submit(() -> {}).get();
        String largest = (String) summary.invoke(null, context);
        assert largest.contains("samples=" + Long.MAX_VALUE);
        assert largest.contains("A00-A07=11111111 sampled_ms=" + Long.MAX_VALUE);
        assert largest.contains(sampleFailures + String.join("/", java.util.Collections.nCopies(7,
                Long.toString(Long.MAX_VALUE))) + "\n");
        assert largest.contains(dispatchCounts + Long.MAX_VALUE + "/" + Long.MAX_VALUE + "\n");
        assert largest.endsWith(dispatchFailures + String.join("/", java.util.Collections.nCopies(6,
                Long.toString(Long.MAX_VALUE))) + "\n");
        assert java.util.Arrays.equals(stored, java.nio.file.Files.readAllBytes(file));
        String heading = "Presence candidates (1.7.4 budgeted; metadata/filtered string constants, one deduped copy):\n";
        assert (heading + largest).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 1024;
        // A partial file is unknown, never a fabricated all-false state; next write recovers.
        java.nio.file.Files.write(file, java.util.Arrays.copyOf(stored, 84));
        assert empty.equals(summary.invoke(null, context));
        java.nio.file.Files.write(file, new byte[]{0,0,0,2});
        assert empty.equals(summary.invoke(null, context));
        NotificationChecks.recordMuseLifecycleState(0, -1, -2);
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert ((String) summary.invoke(null, context)).contains("samples=1 latest_profile=d4e5f6 A00-A07=00000000");
        java.nio.file.Files.delete(file);
        NotificationChecks.identify("com.facebook.aura", 0);
        System.out.println("PASS 1.6.8 lifecycle sample/dispatch persistence, migration, bit order, failure retention, saturation and protected export budget");
    }
    static void run() throws Exception {
        candidateRetention();
        emptyScanRetention();
        lifecycleState();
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
        NotificationChecks.identify("com.google.android.gms", 53);
        for (Object state : new Object[]{Boolean.TRUE, Boolean.FALSE, "connecting", "PRIVATE_SECRET"}) {
            var intent = new android.content.Intent("com.google.android.gcm.intent.SERVICE_STATE");
            intent.extras = new android.os.Bundle();
            intent.extras.values.put("connected", state);
            NotificationChecks.probeMcsConnection(intent);
        }
        NotificationChecks.probeMcsConnection(new android.content.Intent("unrelated.PRIVATE_ACTION"));
        NotificationChecks.WRITER.submit(() -> {}).get();
        String mcs = NotificationChecks.checkinProbeCounters(context);
        assert mcs.contains("broadcast_control=5 state_observed=4") : mcs;
        assert mcs.contains("connected_disconnected_connecting_unknown=1/1/1/1") : mcs;
        assert mcs.contains("current_state=unknown") && !mcs.contains("PRIVATE") : mcs;
        NotificationChecks.identify("com.facebook.aura", 22);
        NotificationChecks.probeMcsConnection(new android.content.Intent("com.google.android.gcm.intent.SERVICE_STATE"));
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert NotificationChecks.checkinProbeCounters(context).equals(mcs);
        System.out.println("PASS 1.9.4 push origin priority/retention, upstream push retention, push handler retention, source/flow retention, retired-probe migration and passive MCS state positive controls");
        System.out.println("PASS source hints, unknown/ambiguous, socket accounting, bounded rings, reset, registration windows");
    }
}
