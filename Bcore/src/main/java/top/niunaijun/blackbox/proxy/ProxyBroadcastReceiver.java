package top.niunaijun.blackbox.proxy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.RemoteException;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;


public class ProxyBroadcastReceiver extends BroadcastReceiver {
    public static final String TAG = "ProxyBroadcastReceiver";

    private static final String DYNAMIC_ONLY = "_B_|_push_dynamic_only_";
    // 1.4.1: marker on the dynamic re-broadcast below. Without
    // it, an implicit guest broadcast (component == null, e.g.
    // android.server.checkin.CHECKIN) re-enters onReceive as a
    // fresh shadow and re-broadcasts forever: 1.4.0 device log
    // fired bc checkin 24556 / svc checkin start 11816 from one
    // trigger send, until the daemon binder died.
    private static final String DYNAMIC_SENT = "_B_|_dynamic_sent_";

    @Override
    public void onReceive(Context context, Intent intent) {
        intent.setExtrasClassLoader(context.getClassLoader());
        ProxyBroadcastRecord record = ProxyBroadcastRecord.create(intent);
        if (record.mIntent == null) {
            return;
        }
        // A host-scoped implicit shadow already visits dynamic receivers.
        // Only an explicit proxy needs a dynamic copy. Never schedule the
        // manifest a second time when that copy comes back via a filter.
        String gms = "com.google.android.gms";
        boolean play = gms.equals(record.mIntent.getPackage()) ||
                (record.mIntent.getComponent() != null && gms.equals(record.mIntent.getComponent().getPackageName()));
        if (play && (intent.getIntExtra("_B_|_user_id_", -1) < 0 ||
                intent.getBooleanExtra(DYNAMIC_SENT, false))) return;
        // 1.3.92: alarm PendingIntent fired back into guest.
        // Checkin-ish target category only; action/class never
        // recorded.
        try {
            String a = record.mIntent.getAction();
            String c = record.mIntent.getComponent() == null ? null
                    : record.mIntent.getComponent().getClassName();
            boolean checkin = (a != null && a.toLowerCase(java.util.Locale.US).contains("checkin"))
                    || (c != null && c.toLowerCase(java.util.Locale.US).contains("checkin"));
            NotificationChecks.probeCheckinTrigger(checkin ? 6 : 8);
            // 1.3.93: precise category alongside the .92 counts.
            NotificationChecks.probeAlarmBroadcastFired(a, c);
            // 1.4.7: secret carrier reached the proxy.
            NotificationChecks.probeCheckinDelivery(a, c, 0);
        } catch (Throwable ignored) { }
        boolean push = NotificationChecks.isPush(record.mIntent.getAction()) ||
                NotificationChecks.registrationBroadcast(record.mIntent.getAction());
        if (push && (intent.getIntExtra("_B_|_user_id_", -1) < 0 ||
                intent.getBooleanExtra(DYNAMIC_ONLY, false))) return;
        // Ordinary push shadows are already host-scoped broadcasts. Only
        // an explicit PendingIntent proxy needs a separate dynamic delivery.
        if (intent.getBooleanExtra(DYNAMIC_SENT, false)) {
            NotificationChecks.probeBroadcastLoopGuard();
        } else if (record.mIntent.getComponent() == null && record.mIntent.getAction() != null &&
                ((!push && !play) || intent.getComponent() != null)) {
            try {
                Intent dynamicShadow = new Intent(record.mIntent.getAction());
                dynamicShadow.setPackage(BlackBoxCore.getHostPkg());
                ProxyBroadcastRecord.saveStub(dynamicShadow, record.mIntent, record.mUserId);
                dynamicShadow.putExtra(DYNAMIC_SENT, true);
                if (push || play) dynamicShadow.putExtra(DYNAMIC_ONLY, true);
                context.sendBroadcast(dynamicShadow);
            } catch (Throwable ignored) {
            }
        }
        PendingResult pendingResult = goAsync();
        try {
            BlackBoxCore.getBActivityManager().scheduleBroadcastReceiver(record.mIntent, new PendingResultData(pendingResult), record.mUserId);
        } catch (RemoteException e) {
            pendingResult.finish();
        }
    }
}