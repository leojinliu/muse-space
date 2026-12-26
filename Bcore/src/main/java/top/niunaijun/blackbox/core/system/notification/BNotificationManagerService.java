package top.niunaijun.blackbox.core.system.notification;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.os.Binder;
import android.os.Bundle;
import android.os.Parcelable;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import android.os.Build;
import android.os.RemoteException;
import android.util.Pair;
import android.service.notification.StatusBarNotification;
import static top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event;
import static top.niunaijun.blackbox.core.system.notification.NotificationChecks.record;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import black.android.app.BRNotificationChannel;
import black.android.app.BRNotificationChannelGroup;
import black.android.app.BRNotificationO;
import black.android.app.NotificationChannelContext;
import black.android.app.NotificationChannelGroupContext;
import black.android.app.NotificationOContext;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class BNotificationManagerService extends IBNotificationManagerService.Stub implements ISystemService {
    private final static BNotificationManagerService sService = new BNotificationManagerService();
    public static final String CHANNEL_BLACK = "@black-";
    public static final String GROUP_BLACK = "@black-group-";

    private NotificationChannelManager mNotificationChannelManager;
    private final NotificationPresence presence;

    public BNotificationManagerService() { this(new NotificationPresence()); }
    BNotificationManagerService(NotificationPresence presence) { this.presence = presence; }
    private final Map<String, NotificationRecord> mNotificationRecords = new HashMap<>();

    private final NotificationManager mRealNotificationManager =
            (NotificationManager) BlackBoxCore.getContext().getSystemService(Context.NOTIFICATION_SERVICE);

    public static BNotificationManagerService get() {
        return sService;
    }

    @Override
    public void systemReady() {
        mNotificationChannelManager = NotificationChannelManager.get();
    }


    private NotificationRecord getNotificationRecord(String packageName, int userId) {
        String key = packageName + "-" + userId;
        synchronized (mNotificationRecords) {
            NotificationRecord notificationRecord = mNotificationRecords.get(key);
            if (notificationRecord == null) {
                notificationRecord = new NotificationRecord();
                mNotificationRecords.put(key, notificationRecord);
            }
            return notificationRecord;
        }
    }

    private void removeNotificationRecord(String packageName, int userId) {
        String key = packageName + "-" + userId;
        synchronized (mNotificationRecords) {
            mNotificationRecords.remove(key);
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public NotificationChannel getNotificationChannel(String channelId, int userId) throws RemoteException {
        if (!BuildCompat.isOreo() || channelId == null || caller(userId) == null) return null;
        // Android returns a parcel copy. Preserve sound, vibration and user choices,
        // and translate only the scoped identifiers back to the guest.
        NotificationChannel channel = mRealNotificationManager.getNotificationChannel(getBlackChannelId(channelId,userId));
        if (channel != null) resetNotificationChannel(channel);
        return channel;
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public List<NotificationChannel> getNotificationChannels(String packageName, int userId) {
        List<NotificationChannel> result = new ArrayList<>();
        ProcessRecord process = caller(userId);
        if (!BuildCompat.isOreo() || process == null || !process.getPackageName().equals(packageName)) return result;
        List<NotificationChannel> channels = mRealNotificationManager.getNotificationChannels();
        if (channels == null) return result;
        String suffix = CHANNEL_BLACK + userId;
        for (NotificationChannel c : channels) {
            if (c == null || c.getId() == null || !c.getId().endsWith(suffix)) continue;
            resetNotificationChannel(c);
            result.add(c);
        }
        return result;
    }

    @Override
    public List<NotificationChannelGroup> getNotificationChannelGroups(String packageName, int userId) throws RemoteException {
        ProcessRecord process = caller(userId);
        if (process == null || !process.getPackageName().equals(packageName)) return new ArrayList<>();
        NotificationRecord notificationRecord = getNotificationRecord(packageName, userId);
        synchronized (notificationRecord.mNotificationChannelGroups) {
            return new ArrayList<>(notificationRecord.mNotificationChannelGroups.values());
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void createNotificationChannel(NotificationChannel notificationChannel, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null || processByPid.userId != userId)
            return;
        handleNotificationChannel(notificationChannel, userId);
        try {
            mRealNotificationManager.createNotificationChannel(notificationChannel);
        } finally {
            resetNotificationChannel(notificationChannel);
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void deleteNotificationChannel(String channelId, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null || processByPid.userId != userId)
            return;
        if (channelId != null) mRealNotificationManager.deleteNotificationChannel(getBlackChannelId(channelId,userId));
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void createNotificationChannelGroup(NotificationChannelGroup notificationChannelGroup, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null || processByPid.userId != userId)
            return;
        handleNotificationGroup(notificationChannelGroup, userId);
        mRealNotificationManager.createNotificationChannelGroup(notificationChannelGroup);

        resetNotificationGroup(notificationChannelGroup);
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannelGroups) {
            notificationRecord.mNotificationChannelGroups.put(notificationChannelGroup.getId(), notificationChannelGroup);
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void deleteNotificationChannelGroup(String groupId, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null || processByPid.userId != userId)
            return;
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannelGroups) {
            NotificationChannelGroup remove = notificationRecord.mNotificationChannelGroups.remove(groupId);
            if (remove != null) {
                String blackGroupId = getBlackGroupId(remove.getId(), userId);
                mRealNotificationManager.deleteNotificationChannelGroup(blackGroupId);
            }
        }
    }

    private ProcessRecord caller(int userId) {
        return caller(userId,false);
    }

    private ProcessRecord caller(int userId, boolean posting) {
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        if (process == null || userId < 0 || process.userId != userId) {
            if (posting) record(process == null ? Event.notify_caller_missing : Event.notify_profile_mismatch);
            else record(process == null ? Event.unknown_caller : Event.caller_profile_mismatch);
            return null;
        }
        return process;
    }

    private static Event origin(ProcessRecord p, boolean cancel, boolean all) {
        String pkg = p.getPackageName();
        if ("com.google.android.gms".equals(pkg))
            return !cancel ? Event.post_provider : all ? Event.cancel_all_provider : Event.cancel_one_provider;
        if (!"com.facebook.aura".equals(pkg))
            return !cancel ? Event.post_other : all ? Event.cancel_all_other : Event.cancel_one_other;
        if (pkg.equals(p.processName))
            return !cancel ? Event.post_main : all ? Event.cancel_all_main : Event.cancel_one_main;
        return !cancel ? Event.post_worker : all ? Event.cancel_all_worker : Event.cancel_one_worker;
    }

    // Android uses the host package and group for summary cancellation. Tags
    // alone cannot keep one profile's summary from dismissing another's children.
    private static boolean scopeGroup(Notification n, String pkg, int user, String independentKey) {
        if (Build.VERSION.SDK_INT < 21 || n.getGroup() == null) return true;
        String key = independentKey != null ? independentKey : NotificationRoute.tag(pkg,user,n.getGroup());
        try {
            java.lang.reflect.Field field = Notification.class.getDeclaredField("mGroupKey");
            field.setAccessible(true);
            field.set(n,key);
            return key.equals(n.getGroup());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    // The manager and the notification service are different processes.
    // A single app-private marker provides an immediate, reversible opt-out.
    private static java.io.File groupingPreference(android.content.Context context) {
        return new java.io.File(context.getNoBackupFilesDir(),"keep-original-message-groups");
    }

    public static boolean separateMessages(android.content.Context context) {
        try { return !groupingPreference(context).exists(); }
        catch (RuntimeException unavailable) { return false; }
    }

    public static boolean separateMessages(android.content.Context context, boolean enable) {
        try {
            java.io.File marker = groupingPreference(context);
            if (enable) marker.delete(); else marker.createNewFile();
            return marker.exists() != enable;
        } catch (java.io.IOException | RuntimeException unavailable) { return false; }
    }

    // Separate message children into a one-row group so they alert on their
    // own and a summary sweep cannot dismiss them. Push posts come from a
    // secondary process whose visibility is unknown, not stopped, so
    // eligibility is "not known foreground". Keep the original tag/id,
    // channel, timeout, ONLY_ALERT_ONCE, intents and all explicit cancellation paths.
    @TargetApi(26)
    private static String separateKey(Notification n, NotificationChecks.Submission post,
                                      NotificationChecks.Submission previous, String pkg,
                                      int user, String key, int id) {
        if (!"com.facebook.aura".equals(pkg) || (!post.background && (previous == null || !previous.separated))
                || !Notification.CATEGORY_MESSAGE.equals(n.category)
                || (n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_ONGOING_EVENT |
                    Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_NO_CLEAR)) != 0) return null;
        if (!separateMessages(BlackBoxCore.getContext())) {
            post.snapshot(user,Event.message_separation_off);
            return null;
        }
        // Disjoint from the hash-only namespace of normal groups. One stable
        // group per row also prevents Android's automatic ungrouped bundling.
        return key + ":message:" + id;
    }

    @Override
    public synchronized void enqueueNotificationWithTag(int id, String tag, Notification notification, int userId, int visibility) {
        ProcessRecord process = caller(userId,true);
        if (process == null) return;
        NotificationChecks.Submission observation = NotificationChecks.received(userId);
        String pkg = process.getPackageName();
        observation.origin(userId,origin(process,false,false),process.diagnosticNumber);
        observation.visibility(userId,false,visibility);
        String group;
        try {
            group = notification.getGroup();
            if (Build.VERSION.SDK_INT >= 24 && !mRealNotificationManager.areNotificationsEnabled()) {
                record(Event.app_blocked,userId);
                return;
            }
            if (Build.VERSION.SDK_INT >= 26 && !prepareChannel(notification, userId, observation)) return;
        } catch (RuntimeException | LinkageError failure) {
            record(Event.channel_failed,userId);
            return;
        }
        try {
            String key = NotificationRoute.tag(pkg, userId, tag);
            NotificationRecord state = getNotificationRecord(pkg, userId);
            Pair<String,Integer> row = Pair.create(key,id);
            if (Build.VERSION.SDK_INT >= 21 && group != null) {
                String separate = Build.VERSION.SDK_INT >= 26 ? separateKey(notification,observation,
                        state.timing.get(row),pkg,userId,key,id) : null;
                boolean scoped = scopeGroup(notification,pkg,userId,separate);
                observation.snapshot(userId,scoped ? Event.group_scoped : Event.group_scope_failed);
                if (scoped && separate != null) {
                    boolean suppressed = notification.getGroupAlertBehavior() == Notification.GROUP_ALERT_SUMMARY;
                    boolean reroute = suppressed && (observation.importance < NotificationManager.IMPORTANCE_DEFAULT || observation.quiet);
                    // A separated child has no summary to alert for it.
                    // Notification has no setter; Builder owns the field.
                    if (Build.VERSION.SDK_INT >= 26 &&
                            notification.getGroupAlertBehavior() == Notification.GROUP_ALERT_SUMMARY) {
                        try {
                            java.lang.reflect.Field alert = Notification.class
                                    .getDeclaredField("mGroupAlertBehavior");
                            alert.setAccessible(true);
                            alert.setInt(notification, Notification.GROUP_ALERT_ALL);
                            observation.snapshot(userId, notification.getGroupAlertBehavior() == Notification.GROUP_ALERT_ALL
                                    ? Event.message_alert_behavior_set : Event.message_alert_behavior_failed);
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                            observation.snapshot(userId,Event.message_alert_behavior_failed);
                        }
                    }
                    // Reroute failure must not drop the row: post on the original channel.
                    if (reroute) routeMessageAlert(notification,userId,observation);
                    observation.separated = true;
                    observation.snapshot(userId,Event.message_separated);
                }
            }
            if (Build.VERSION.SDK_INT >= 26 && notification.getTimeoutAfter() > 0 && notification.getTimeoutAfter() <= 10000)
                observation.snapshot(userId,Event.post_timeout_short);
            if (Build.VERSION.SDK_INT >= 26) alertPolicy(notification,observation,userId);
            sanitizeSmallIcon(notification);
            mRealNotificationManager.notify(key, id, notification);
            state.names.remove(row);
            if ((tag == null || tag.length() <= 1024) && (group == null || group.length() <= 1024)) {
                state.names.put(row,Pair.create(tag,group));
                if (state.names.size() > 256) state.names.remove(state.names.keySet().iterator().next());
            }
            state.recent.remove(row);
            state.recent.add(row);
            if (Build.VERSION.SDK_INT >= 23 && state.recent.size() > 256)
                state.recent.remove(state.recent.iterator().next());
            // Android accepting a notification is not proof of display.
            if (state.timing.remove(row) != null) observation.snapshot(userId,Event.post_reused_key);
            state.timing.put(row,observation);
            if (state.timing.size() > 256) state.timing.remove(state.timing.keySet().iterator().next());
            observation.submitted(userId);
            if (Build.VERSION.SDK_INT >= 23)
                presence.schedule(this,mRealNotificationManager,state,row,observation,userId);
        } catch (RuntimeException | LinkageError failure) {
            record(Event.submit_failed,userId);
        }
    }

    // Observe Android alert policy without accessing the message, changing
    // channel settings, or treating a silent row as a failed post.
    @TargetApi(26)
    private static void alertPolicy(Notification n, NotificationChecks.Submission request, int user) {
        try {
            if ((n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0)
                request.snapshot(user,Event.post_alert_once);
            if (n.getGroup() == null) return;
            boolean summary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
            request.snapshot(user,summary ? Event.group_summary : Event.group_child);
            if (n.getGroupAlertBehavior() == (summary ? Notification.GROUP_ALERT_CHILDREN : Notification.GROUP_ALERT_SUMMARY))
                request.snapshot(user,Event.group_alert_suppressed);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    @TargetApi(26)
    private boolean prepareChannel(Notification notification, int userId, NotificationChecks.Submission observation) {
        NotificationOContext fields = BRNotificationO.get(notification);
        String raw = notification.getChannelId();
        if (raw != null && !raw.isEmpty()) {
            String id = getBlackChannelId(raw,userId);
            NotificationChannel channel = mRealNotificationManager.getNotificationChannel(id);
            if (channel == null) {
                // Preserve existing fallback and user settings. A disabled channel
                // is never replaced or routed into another one.
                NotificationChannel fallback = new NotificationChannel(id,
                        "Space " + (userId + 1) + " Notifications", NotificationManager.IMPORTANCE_HIGH);
                fallback.setShowBadge(true);
                mRealNotificationManager.createNotificationChannel(fallback);
                channel = mRealNotificationManager.getNotificationChannel(id);
            }
            if (channel == null) { record(Event.channel_failed,userId); return false; }
            observation.importance = channel.getImportance();
            if (observation.importance == NotificationManager.IMPORTANCE_NONE ||
                    groupBlocked(channel)) { record(Event.channel_blocked,userId); return false; }
            try {
                observation.quiet = channel.getSound() == null && !channel.shouldVibrate();
                if (observation.quiet) observation.snapshot(userId,Event.channel_quiet);
            } catch (RuntimeException | LinkageError ignored) { observation.quiet = true; }
            if (fields._check_mChannelId() == null) { record(Event.channel_failed,userId); return false; }
            fields._set_mChannelId(id);
            if (!id.equals(notification.getChannelId())) { record(Event.channel_failed,userId); return false; }
        }
        // This key is supplied by the guest, never a pre-scoped channel group.
        // Preserve ordinary legacy keys but distinguish "x" from "x@black-group-0".
        if (fields._check_mGroupKey() != null && fields.mGroupKey() != null)
            fields._set_mGroupKey(fields.mGroupKey() + GROUP_BLACK + userId);
        return true;
    }

    @TargetApi(26)
    private boolean routeMessageAlert(Notification notification, int userId, NotificationChecks.Submission observation) {
        String id = getBlackChannelId("musespace-message-alerts",userId);
        NotificationChannel channel = mRealNotificationManager.getNotificationChannel(id);
        if (channel == null) {
            channel = new NotificationChannel(id,"Space " + (userId + 1) + " Message Alerts",NotificationManager.IMPORTANCE_HIGH);
            channel.setShowBadge(true);
            channel.enableVibration(true);
            mRealNotificationManager.createNotificationChannel(channel);
            channel = mRealNotificationManager.getNotificationChannel(id);
        }
        if (channel == null || BRNotificationO.get(notification)._check_mChannelId() == null) {
            record(Event.channel_failed,userId); return false;
        }
        BRNotificationO.get(notification)._set_mChannelId(id);
        if (!id.equals(notification.getChannelId())) { record(Event.channel_failed,userId); return false; }
        observation.importance = channel.getImportance();
        observation.snapshot(userId,Event.message_alert_rerouted);
        return true;
    }

    private boolean groupBlocked(NotificationChannel channel) {
        if (Build.VERSION.SDK_INT < 28 || channel.getGroup() == null) return false;
        NotificationChannelGroup group = mRealNotificationManager.getNotificationChannelGroup(channel.getGroup());
        return group != null && group.isBlocked();
    }

    private void sanitizeSmallIcon(Notification notification) {
        if (notification == null) {
            return;
        }
        try {
            int hostIconRes = BlackBoxCore.getContext().getApplicationInfo().icon;
            if (hostIconRes == 0) {
                hostIconRes = android.R.drawable.ic_dialog_info;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Icon smallIcon = notification.getSmallIcon();
                if (smallIcon == null
                        || (smallIcon.getType() == Icon.TYPE_RESOURCE
                        && !BlackBoxCore.getHostPkg().equals(smallIcon.getResPackage()))) {
                    Icon replacement = Icon.createWithResource(BlackBoxCore.getHostPkg(), hostIconRes);
                    java.lang.reflect.Field field = Notification.class.getDeclaredField("mSmallIcon");
                    field.setAccessible(true);
                    field.set(notification, replacement);
                }
            }
            notification.icon = hostIconRes;
        } catch (Throwable ignored) {
        }
    }

    // Filter before crossing into a guest. Keep Android's paged list transport
    // so a set of large notifications need not fit a single Binder transaction.
    @Override
    @TargetApi(23)
    public Bundle activeRows(int userId) {
        ProcessRecord process = caller(userId);
        if (process == null || Build.VERSION.SDK_INT < 23) return null;
        String pkg = process.getPackageName();
        String prefix = NotificationRoute.prefix(pkg,userId);
        List<StatusBarNotification> result = new ArrayList<>();
        boolean missing = false;
        try {
            NotificationRecord state = getNotificationRecord(pkg,userId);
            Map<Pair<String,Integer>,Pair<String,String>> names;
            synchronized (this) { names = new HashMap<>(state.names); }
            StatusBarNotification[] rows = mRealNotificationManager.getActiveNotifications();
            if (rows == null) return null;
            for (StatusBarNotification row : rows) {
                if (row == null || !BlackBoxCore.getHostPkg().equals(row.getPackageName())) continue;
                String key = row.getTag();
                if (key == null || !key.startsWith(prefix)) continue;
                Pair<String,Integer> id = Pair.create(key,row.getId());
                Pair<String,String> original = names.get(id);
                Notification n = row.getNotification();
                // Only ungrouped null tags are reversible without a mapping.
                if (original == null && (!key.equals(prefix+"none") || n.getGroup() != null)) {
                    missing = true;
                    continue;
                }
                synchronized (this) {
                    if (state.names.get(id) != original) continue;
                }
                if (original != null && n.getGroup() != null) {
                    java.lang.reflect.Field field = Notification.class.getDeclaredField("mGroupKey");
                    field.setAccessible(true);
                    field.set(n,original.second);
                }
                if (Build.VERSION.SDK_INT >= 26 && n.getChannelId() != null &&
                        n.getChannelId().endsWith(CHANNEL_BLACK + userId)) {
                    BRNotificationO.get(n)._set_mChannelId(getRealChannelId(n.getChannelId()));
                }
                result.add(new StatusBarNotification(pkg,pkg,row.getId(),
                        original == null ? null : original.first,process.buid,0,0,n,row.getUser(),row.getPostTime()));
            }
            if (caller(userId) != process) return null;
            Bundle out = new Bundle();
            out.putParcelable("rows",(Parcelable)ParceledListSliceCompat.create(result));
            if (missing) NotificationChecks.process(Event.active_query_unmapped,userId,process.diagnosticNumber);
            if (!result.isEmpty()) NotificationChecks.process(Event.active_query_matched,userId,process.diagnosticNumber);
            return out;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            NotificationChecks.process(Event.active_query_failed,userId,process.diagnosticNumber);
            return null;
        }
    }

    @Override
    public synchronized void cancelNotificationWithTag(int id, String tag, int userId, int visibility) {
        ProcessRecord process = caller(userId);
        if (process == null) return;
        String pkg = process.getPackageName();
        try {
            String key = NotificationRoute.tag(pkg,userId,tag);
            mRealNotificationManager.cancel(key,id);
            NotificationRecord state = getNotificationRecord(pkg,userId);
            Pair<String,Integer> row = Pair.create(key,id);
            state.names.remove(row);
            boolean submittedHere = state.recent.remove(row);
            NotificationChecks.Submission observation = state.timing.remove(row);
            if (observation != null) {
                observation.origin(userId,origin(process,true,false),process.diagnosticNumber);
                observation.visibility(userId,true,visibility);
                observation.cancelled(userId);
            }
            else record(submittedHere ? Event.cancel_after_submit : Event.cancelled,userId);
        } catch (RuntimeException failure) { record(Event.cancel_failed,userId); }
    }

    @Override
    public synchronized void cancelAllForCaller(int userId, int visibility) {
        ProcessRecord process = caller(userId);
        if (process != null) clearRows(process.getPackageName(),userId,process,visibility);
    }

    public synchronized void clearRows(String pkg, int userId) {
        clearRows(pkg,userId,null,0);
    }

    private void clearRows(String pkg, int userId, ProcessRecord process, int visibility) {
        if (userId < 0) return;
        String prefix = NotificationRoute.prefix(pkg,userId);
        NotificationRecord state = getNotificationRecord(pkg,userId);
        boolean failed = false;
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                for (StatusBarNotification row : mRealNotificationManager.getActiveNotifications()) {
                    String key = row.getTag();
                    if (key != null && key.startsWith(prefix))
                        state.recent.add(Pair.create(key,row.getId()));
                }
            } catch (RuntimeException unavailable) { failed = true; }
        }
        for (java.util.Iterator<Pair<String,Integer>> it = state.recent.iterator(); it.hasNext();) {
            Pair<String,Integer> row = it.next();
            try {
                mRealNotificationManager.cancel(row.first,row.second);
                state.names.remove(row);
                NotificationChecks.Submission observation = state.timing.remove(row);
                if (observation != null) {
                    if (process == null) observation.snapshot(userId,Event.cleanup_row);
                    else {
                        observation.origin(userId,origin(process,true,true),process.diagnosticNumber);
                        observation.visibility(userId,true,visibility);
                        observation.cancelled(userId);
                    }
                }
                it.remove();
            } catch (RuntimeException failure) { failed = true; }
        }
        record(failed ? Event.cancel_failed : "com.google.android.gms".equals(pkg)
                ? Event.gms_cleanup : Event.cleared,userId);
    }

    @TargetApi(Build.VERSION_CODES.O)
    private void handleNotificationChannel(NotificationChannel notificationChannel, int userId) {
        NotificationChannelContext channelContext = BRNotificationChannel.get(notificationChannel);
        String channelId = channelContext.mId();
        String blackChannelId = getBlackChannelId(channelId, userId);
        channelContext._set_mId(blackChannelId);

        notificationChannel.setGroup(getBlackGroupId(notificationChannel.getGroup(), userId));
    }

    private void resetNotificationChannel(NotificationChannel notificationChannel) {
        NotificationChannelContext channelContext = BRNotificationChannel.get(notificationChannel);
        String channelId = channelContext.mId();
        String realChannelId = getRealChannelId(channelId);
        channelContext._set_mId(realChannelId);
        notificationChannel.setGroup(getRealGroupId(notificationChannel.getGroup()));
    }

    private void handleNotificationGroup(NotificationChannelGroup notificationChannelGroup, int userId) {
        NotificationChannelGroupContext groupContext = BRNotificationChannelGroup.get(notificationChannelGroup);
        String groupId = groupContext.mId();
        String blackGroupId = getBlackGroupId(groupId, userId);
        groupContext._set_mId(blackGroupId);

        List<NotificationChannel> notificationChannels = groupContext.mChannels();
        if (notificationChannels != null) {
            for (NotificationChannel notificationChannel : notificationChannels) {
                createNotificationChannel(notificationChannel, userId);
            }
        }
    }

    private void resetNotificationGroup(NotificationChannelGroup notificationChannelGroup) {
        NotificationChannelGroupContext groupContext = BRNotificationChannelGroup.get(notificationChannelGroup);
        String groupId = groupContext.mId();
        String realGroupId = getRealGroupId(groupId);
        groupContext._set_mId(realGroupId);

        List<NotificationChannel> notificationChannels = groupContext.mChannels();
        if (notificationChannels != null) {
            for (NotificationChannel notificationChannel : notificationChannels) {
                resetNotificationChannel(notificationChannel);
            }
        }
    }

    @SuppressLint("NewApi")
    public synchronized void deletePackageNotification(String packageName, int userId) {
        if (userId < 0) return;
        clearRows(packageName,userId);
        // Channels are persistent Android user preferences. A guest process
        // exiting must not erase a user's settings or other processes' rows.
        removeNotificationRecord(packageName, userId);
    }

    private String getBlackChannelId(String channelId, int userId) {
        if (channelId == null || channelId.endsWith(CHANNEL_BLACK + userId)) {
            return channelId;
        }
        return channelId + CHANNEL_BLACK + userId;
    }

    private String getRealChannelId(String channelId) {
        if (channelId == null || !channelId.contains(CHANNEL_BLACK)) {
            return channelId;
        }
        return channelId.substring(0,channelId.lastIndexOf(CHANNEL_BLACK));
    }

    private String getBlackGroupId(String groupId, int userId) {
        if (groupId == null || groupId.endsWith(GROUP_BLACK + userId))
            return groupId;
        return groupId + GROUP_BLACK + userId;
    }

    private String getRealGroupId(String groupId) {
        if (groupId == null || !groupId.contains(GROUP_BLACK))
            return groupId;
        return groupId.substring(0,groupId.lastIndexOf(GROUP_BLACK));
    }
}
