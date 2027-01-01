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
        String probeEmpty = "method_dump presence_probe_v2 found=0 classes=3 deadline_hit=1\n";
        String probePositive = "method_dump presence_probe_v2 found=1 classes=1 deadline_hit=0\n"
                + "probe_dump LX/6fe;.read()V access=1 invokes_dropped=0\n"
                + "  probe_invoke LX/6fe;.read()V -> Ljava/lang/String;.valueOf(I)Ljava/lang/String;\n";
        String probeStored = storedFields + probePositive;
        assertCandidateRetention(storedFields, nextEmpty + fieldEvidence + probeEmpty, storedFields);
        assertCandidateRetention(storedFields, nextEmpty + fieldEvidence + probePositive,
                nextEmpty + fieldEvidence + probePositive);
        assertCandidateRetention(probeStored, storedFields + probeEmpty, probeStored);
        assertCandidateRetention(probeStored, storedFields, probeStored);
        assertCandidateRetention(probeStored, storedFields + probePositive.replace(
                "  probe_invoke LX/6fe;.read()V -> Ljava/lang/String;.valueOf(I)Ljava/lang/String;\n", ""), probeStored);
        assertCandidateRetention(probeStored, storedFields + probePositive.replace("found=1", "found=0"), probeStored);
        // Candidate-only, ambiguous and partial reports cannot authorize a tap extra.
        for (String key : new String[]{"session_id", "conversationId", "com.facebook.aura.extra_chat_id"}) {
            String route = "session_link_v1 read_only=1 values=0 complete=1 dropped=0\n"
                    + "session_link_selected=" + key + "\n";
            assertCandidateRetention("", route, route);
            assert key.equals(NotificationChecks.sessionLinkExtra(BlackBoxCore.getContext()));
            assertCandidateRetention("", route.replace("complete=1", "complete=0"), route.replace("complete=1", "complete=0"));
            assert NotificationChecks.sessionLinkExtra(BlackBoxCore.getContext()) == null;
        }
        String v3 = probePositive.replace("presence_probe_v2", "presence_probe_v3")
                + "  probe_field 6fe.read():V pc=0 read LX/6fe;.active:Z\n"
                + "  probe_decision 6fe.read():V pc=2 op=56 target=4\n";
        assertCandidateRetention(probeStored, storedFields + v3, storedFields + v3);
        assertCandidateRetention(storedFields + v3, probeStored, storedFields + v3);
        assertCandidateRetention(storedFields + v3, storedFields + v3.replace(
                "  probe_field 6fe.read():V pc=0 read LX/6fe;.active:Z\n", ""), storedFields + v3);
        assertCandidateRetention(storedFields + v3, storedFields + v3.replace(
                "  probe_decision 6fe.read():V pc=2 op=56 target=4\n", ""), storedFields + v3);
        String v4 = v3.replace("presence_probe_v3", "presence_probe_v4")
                + "lease_caller caller=LX/Caller;.call()V pc=0 target=LX/6fe;.A00()V kind=entry\n"
                + "lease_pair caller=LX/Caller;.call()V entry=LX/6fe;.A00()V release=LX/6fe;.release()V relation=same_method_candidate\n"
                + "surface_registration caller=LX/Caller;.call()V pc=2 target=Lcom/facebook/aura/gateway/Surface;.register()V relation=candidate\n";
        assertCandidateRetention(storedFields + v3, storedFields + v4, storedFields + v4);
        assertCandidateRetention(storedFields + v4, storedFields + v3, storedFields + v4);
        for (String prefix : new String[]{"lease_caller ", "lease_pair ", "surface_registration "}) {
            String partial = v4.lines().filter(line -> !line.startsWith(prefix)).collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(storedFields + v4, storedFields + partial, storedFields + v4);
        }
        String posts = "method_dump notification_post_v1 found=1 read_only=1 values=0\n"
                + "notification_post caller=LX/Poster;.post()V pc=0 target=Landroid/app/NotificationManager;.notify(ILandroid/app/Notification;)V\n"
                + "notification_extras caller=LX/Poster;.post()V pc=2 key=session_id relation=operand\n";
        String current = storedFields + v4 + posts;
        assertCandidateRetention(storedFields + v4, current, current);
        assertCandidateRetention(current, storedFields + v4, current);
        assertCandidateRetention(current, current.replace("notification_extras caller=LX/Poster;.post()V pc=2 key=session_id relation=operand\n", ""), current);
        // Even a notification-only retained report survives a later empty scan.
        assertCandidateRetention(posts, nextEmpty, posts);
        String notificationDump = "method_dump notification_dump_v1 found=1 targets=5 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notification_signature LX/6he;.A00(Landroid/content/Intent;)V access=1 code=1\n"
                + "notification_invoke caller=LX/6he;.A00(Landroid/content/Intent;)V pc=2 opcode=110 target=Landroid/content/Intent;.getStringExtra(Ljava/lang/String;)Ljava/lang/String;\n"
                + "notification_extra_key caller=LX/6he;.A00(Landroid/content/Intent;)V pc=2 key=conversation_id relation=operand\n";
        String withDump = current + notificationDump;
        assertCandidateRetention(current, withDump, withDump);
        assertCandidateRetention(withDump, current, withDump);
        // Notification-only evidence is retained too, independently of post/lease hits.
        assertCandidateRetention(notificationDump, nextEmpty, notificationDump);
        for (String prefix : new String[]{"notification_signature ", "notification_invoke ", "notification_extra_key "}) {
            String partial = notificationDump.lines().filter(line -> !line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(notificationDump, partial, notificationDump);
            assertCandidateRetention(withDump, current + partial, withDump);
        }
        assertCandidateRetention(withDump, withDump.replace("found=1 targets=5", "found=1 targets=5 deadline_hit=1"),
                withDump.replace("found=1 targets=5", "found=1 targets=5 deadline_hit=1"));
        String model = "method_dump notif_model_v1 found=3 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_model_control observed=1 fields=1 methods=1 call_sites=1\n"
                + "notif_model_field LX/6hh;.A00:Ljava/lang/String; access=1 static=0\n"
                + "notif_model_signature LX/6hh;.<init>()V access=1 code=1\n"
                + "notif_model_caller caller=LX/Caller;.call()V access=1 pc=0 target=LX/6he;.A05()V\n"
                + "notif_model_extra_key caller=LX/Caller;.call()V target=Landroid/content/Intent;.getStringExtra(Ljava/lang/String;)Ljava/lang/String; key=target_id relation=operand caller_relation=same_method_candidate\n"
                + "notif_model_invoke caller=LX/6hh;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n"
                + "notif_model_field_access caller=LX/6hh;.<init>()V pc=3 opcode=91 field=LX/6hh;.A00:Ljava/lang/String;\n";
        String withModel = withDump + model;
        assertCandidateRetention(withDump, withModel, withModel);
        assertCandidateRetention(withModel, withDump, withModel);
        assertCandidateRetention(model, nextEmpty, model);
        for (String prefix : new String[]{"notif_model_field ", "notif_model_signature ", "notif_model_caller ",
                "notif_model_extra_key ", "notif_model_invoke ", "notif_model_field_access "}) {
            String partial = model.lines().filter(line -> !line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(withModel, withDump + partial, withModel);
            // Each evidence type is protected independently, without metadata/post/lease hits.
            String only = model.lines().filter(line -> line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(only, nextEmpty, only);
        }
        String partialModel = withModel.replace("notif_model_v1 found=3", "notif_model_v1 found=3 deadline_hit=1");
        assertCandidateRetention(withModel, partialModel, partialModel);
        String coroutine = "method_dump notif_caller_v1 found=4 targets=2 read_only=1 values=0 content=0 guest_invocation=0\n"
                + "notif_caller_control owner=LX/7UH; observed=1 fields=1 methods=1 invokes=1 const_strings=1 call_sites=1\n"
                + "notif_caller_field LX/7UH;.A00:Ljava/lang/String; access=1 static=0\n"
                + "notif_caller_signature LX/7UH;.<init>()V access=1 code=1\n"
                + "notif_caller_builder caller=LX/7UH;.invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object; pc=0 opcode=110 target=Landroid/app/Notification$Builder;.build()Landroid/app/Notification;\n"
                + "notif_caller_extra_key caller=LX/4eB;.invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object; pc=2 key=session_id relation=operand\n"
                + "notif_caller_string owner=LX/7UH; category=identifier\n"
                + "notif_caller_construct caller=LX/Caller;.create()V access=1 pc=0 opcode=112 target=LX/4eB;.<init>()V\n"
                + "notif_caller_invoke caller=LX/7UH;.<init>()V pc=0 opcode=112 target=Ljava/lang/Object;.<init>()V\n";
        String withCoroutine = withModel + coroutine;
        assertCandidateRetention(withModel, withCoroutine, withCoroutine);
        assertCandidateRetention(withCoroutine, withModel, withCoroutine);
        assertCandidateRetention(coroutine, nextEmpty, coroutine);
        for (String prefix : new String[]{"notif_caller_field ", "notif_caller_signature ", "notif_caller_builder ",
                "notif_caller_extra_key ", "notif_caller_string ", "notif_caller_construct ", "notif_caller_invoke "}) {
            String partial = coroutine.lines().filter(line -> !line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(withCoroutine, withModel + partial, withCoroutine);
            String only = coroutine.lines().filter(line -> line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(only, nextEmpty, only);
        }
        String partialCoroutine = withCoroutine.replace("notif_caller_v1 found=4", "notif_caller_v1 found=4 deadline_hit=1");
        assertCandidateRetention(withCoroutine, partialCoroutine, partialCoroutine);
        String emptyCoroutine = "method_dump notif_caller_v1 found=0 targets=2\nnotif_caller_control owner=LX/7UH; observed=0\n";
        assertCandidateRetention(storedFields, nextEmpty + fieldEvidence + emptyCoroutine, storedFields);
        String fcm = "method_dump fcm_entry_v1 found=6 read_only=1 values=0 content=0 tokens=0 guest_invocation=0\n"
                + "fcm_control subclasses=1 overrides=1 getters=1 hatch_notif_xrefs=1 channel_calls=1\n"
                + "fcm_subclass owner=LX/Fcm; super=Lcom/google/firebase/messaging/FirebaseMessagingService;\n"
                + "fcm_override caller=LX/Fcm;.onNewToken(Ljava/lang/String;)V access=1 code=1\n"
                + "fcm_entry_invoke caller=LX/Fcm;.onNewToken(Ljava/lang/String;)V pc=0 target=LX/Handler;.accept(Ljava/lang/String;)V\n"
                + "fcm_getter caller=LX/Fcm;.read()V pc=0 target=Lcom/google/firebase/messaging/RemoteMessage;.getData()Ljava/util/Map;\n"
                + "fcm_hatch_notif caller=LX/Fcm;.read()V pc=3 key=hatch_notif match=exact\n"
                + "fcm_channel caller=LX/Fcm;.read()V pc=5 channel_id=alerts relation=operand\n";
        String withFcm = withCoroutine + fcm;
        assertCandidateRetention(withCoroutine, withFcm, withFcm);
        assertCandidateRetention(withFcm, withCoroutine, withFcm);
        assertCandidateRetention(fcm, nextEmpty, fcm);
        for (String prefix : new String[]{"fcm_subclass ", "fcm_override ", "fcm_entry_invoke ",
                "fcm_getter ", "fcm_hatch_notif ", "fcm_channel "}) {
            String partial = fcm.lines().filter(line -> !line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(withFcm, withCoroutine + partial, withFcm);
            String only = fcm.lines().filter(line -> line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(only, nextEmpty, only);
        }
        String partialFcm = withFcm.replace("fcm_entry_v1 found=6", "fcm_entry_v1 found=6 deadline_hit=1");
        assertCandidateRetention(withFcm, partialFcm, partialFcm);
        String emptyFcm = "method_dump fcm_entry_v1 found=0\nfcm_control subclasses=0 overrides=0\n";
        assertCandidateRetention(storedFields, nextEmpty + fieldEvidence + emptyFcm, storedFields);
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
        String withBuilder = withFcm + builder;
        assertCandidateRetention(withFcm, withBuilder, withBuilder);
        assertCandidateRetention(withBuilder, withFcm, withBuilder);
        assertCandidateRetention(builder, nextEmpty, builder);
        for (String prefix : new String[]{"notif_builder_field ", "notif_builder_signature ", "notif_builder_builder ",
                "notif_builder_pending_intent ", "notif_builder_extra_key ", "notif_builder_hatch_notif ",
                "notif_builder_caller ", "notif_builder_invoke "}) {
            String partial = builder.lines().filter(line -> !line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(withBuilder, withFcm + partial, withBuilder);
            String only = builder.lines().filter(line -> line.startsWith(prefix))
                    .collect(java.util.stream.Collectors.joining("\n")) + "\n";
            assertCandidateRetention(only, nextEmpty, only);
        }
        String partialBuilder = withBuilder.replace("notif_builder_v1 found=8", "notif_builder_v1 found=8 deadline_hit=1");
        assertCandidateRetention(withBuilder, partialBuilder, partialBuilder);
        String emptyBuilder = "method_dump notif_builder_v1 found=0 targets=2\nnotif_builder_control owner=LX/6gB; observed=0\n";
        assertCandidateRetention(storedFields, nextEmpty + fieldEvidence + emptyBuilder, storedFields);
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
        String withFlow = withBuilder + flow;
        assertCandidateRetention(withBuilder, withFlow, withFlow);
        assertCandidateRetention(withFlow, withBuilder, withFlow);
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
        // New flow evidence cannot erase an existing presence or builder result.
        assertCandidateRetention(withBuilder, flow, withBuilder);
        assertCandidateRetention(withFlow, flow, withFlow);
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
        assert full.getBytes(utf8).length == 60000;
        java.nio.file.Files.delete(file);
        NotificationChecks.recordPresenceCandidates(full);
        NotificationChecks.WRITER.submit(() -> {}).get();
        assert java.nio.file.Files.readString(file).equals(full);
        assert NotificationChecks.diagnostics(context).contains(full.trim());
        // Multibyte overflow is explicitly partial, valid UTF-8 and <=60k,
        // including the footer. It must not be measured in Java chars.
        java.nio.file.Files.delete(file);
        NotificationChecks.recordPresenceCandidates(complete + "界😀\n".repeat(12000));
        NotificationChecks.WRITER.submit(() -> {}).get();
        byte[] bytes = java.nio.file.Files.readAllBytes(file);
        assert bytes.length <= 60000;
        String capped = utf8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        assert capped.contains("complete=0") && !capped.contains("complete=1");
        assert capped.endsWith("\n... truncated\n");
        // Old oversized files receive a visible export marker as well.
        java.nio.file.Files.writeString(file, complete + "界😀\n".repeat(12000));
        var summary = NotificationChecks.class.getDeclaredMethod(
                "presenceCandidatesForSummary", android.content.Context.class);
        summary.setAccessible(true);
        String exported = (String) summary.invoke(null, context);
        assert exported.getBytes(utf8).length <= 60000;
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
        System.out.println("PASS 1.8.5 notification/lease evidence retention and passive MCS state positive controls");
        System.out.println("PASS source hints, unknown/ambiguous, socket accounting, bounded rings, reset, registration windows");
    }
}
