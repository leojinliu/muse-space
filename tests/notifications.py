"""JDK 21. Real notification service, route, history, and release keeper with local Android doubles."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

root=Path(__file__).resolve().parents[1]
base=root/'Bcore/src/main/java/top/niunaijun/blackbox'
core=base/'core/system'
n=core/'notification'
pkg='top.niunaijun.blackbox.core.system'
aidl=next((root/'Bcore/src/main/aidl').rglob('IBNotificationManagerService.aidl')).read_text()
methods=aidl[aidl.index('{')+1:aidl.rindex('}')].replace('in Notification','Notification').replace(';',' throws android.os.RemoteException;')
keeper=(core/'NotificationKeeper.java').read_text()
proxy=(base/'proxy/ProxyService.java').read_text()
assert 'scheduleGms(owner, GMS + ":persistent", 0, 0)' in keeper
assert 'gms.get(key()) == this' in keeper and 'gms.remove(key())' in keeper
assert 'Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT' in keeper
assert 'bound && alive >= 10000 ? 0 : failures' in keeper
assert all(x in keeper for x in ('gms_lease_bound','gms_lease_declined','gms_lease_null','gms_lease_timeout','gms_lease_disconnected','gms_alive_lt10','gms_alive_10_60','gms_alive_60_300','gms_alive_over300'))
assert 'config.processName.startsWith(config.packageName + ":")' in proxy
assert 'config.userId != intent.getIntExtra("keep_user", -1)' in proxy
assert 'config.bpid != intent.getIntExtra("keep_slot", -1)' in proxy
m=(core/'BProcessManagerService.java').read_text()
assert m.count('onNotificationProcessExit(record);')==1
death=m[m.index('    private void onNotificationProcessExit'):m.index('    public void onProcessDie')]
assert 'cancelAllNotifications' in (base/'fake/service/INotificationManagerProxy.java').read_text()
assert '@ProxyMethod("getAppActiveNotifications")' in (base/'fake/service/INotificationManagerProxy.java').read_text()
# GMS start failures must remain visible without a ProcessRecord.
for role in ("main", "persistent"):
    for stage in ("start_unavailable", "start_null", "start_mismatch", "start_dead", "start_exception", "bind_exception", "bind_invalid", "lease_exception", "start_slots_full"):
        assert "gms_" + role + "_" + stage in (core/'notification/NotificationChecks.java').read_text()
assert 'NotificationChecks.record(Event.valueOf("gms_"' in keeper
assert 'sample = null;\n                        queueSample();' in keeper

stubs={
'android.os.Parcelable':'interface Parcelable {}',
'android.os.Bundle':'''class Bundle {android.os.Parcelable rows;
 public void putParcelable(String k, android.os.Parcelable value){assert k.equals("rows");rows=value;}
 public android.os.Parcelable getParcelable(String k){assert k.equals("rows");return rows;}
 public final java.util.Map<String,Object> values=new java.util.HashMap<>(); public Object get(String k){return values.get(k);}}''',
'top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat':'''class ParceledListSliceCompat {
 public static class Slice extends ArrayList<Object> implements android.os.Parcelable {}
 public static Object create(List<?> rows){var ret=new Slice();ret.addAll(rows);return ret;} }''',
'android.os.Looper':'class Looper { public static Looper getMainLooper(){return null;} }',
'android.os.Handler':'class Handler { public Handler(Looper l){} public void removeCallbacksAndMessages(Object key){} public boolean postDelayed(Runnable r,long delay){return true;} }',
'android.annotation.SuppressLint':'@interface SuppressLint {String value();}',
'android.annotation.TargetApi':'@interface TargetApi {int value();}',
'android.os.Build':'class Build {public static class VERSION {public static int SDK_INT=37;} public static class VERSION_CODES{public static final int O=26,M=23;}}',
'android.os.RemoteException':'class RemoteException extends Exception {}',
'android.os.DeadObjectException':'class DeadObjectException extends RemoteException {}',
'android.system.OsConstants':'class OsConstants {public static final int AF_INET=2, AF_INET6=10;}',
'android.os.SystemClock':'class SystemClock {public static long now; public static long elapsedRealtime(){return now;}}',
'android.os.IBinder':'interface IBinder {interface DeathRecipient {void binderDied();} void linkToDeath(DeathRecipient r,int flags) throws RemoteException; boolean unlinkToDeath(DeathRecipient r,int flags); boolean isBinderAlive(); boolean pingBinder();}',
'android.os.Binder':'class Binder implements IBinder {public static int getCallingPid(){return 9;}public boolean live=true;public DeathRecipient watch;public void linkToDeath(DeathRecipient r,int flags) throws RemoteException {if (!live)throw new RemoteException();assert watch==null;watch=r;} public boolean unlinkToDeath(DeathRecipient r,int flags){if (watch!=r)return false;watch=null;return true;} public boolean isBinderAlive(){return live;} public boolean pingBinder(){return live;}}',
'android.R':'class R {public static class drawable{public static int ic_dialog_info=1;}}',
'android.util.AtomicFile':'''class AtomicFile {
 java.io.File f;public AtomicFile(java.io.File f){this.f=f;}
 public java.io.FileInputStream openRead() throws Exception {return new java.io.FileInputStream(f);}
 public java.io.FileOutputStream startWrite() throws Exception {return new java.io.FileOutputStream(f+".tmp");}
 public void finishWrite(java.io.FileOutputStream out)throws Exception{out.close();assert new java.io.File(f+".tmp").renameTo(f);}
 public void failWrite(java.io.FileOutputStream out){throw new AssertionError();}
}''',
'android.util.Pair':'''class Pair<A,B> {
 public final A first;public final B second;
 Pair(A a,B b){first=a;second=b;}
 public static <A,B> Pair<A,B> create(A a,B b){return new Pair<>(a,b);}
 public boolean equals(Object o){return o instanceof Pair p && java.util.Objects.equals(p.first,first)&&java.util.Objects.equals(p.second,second);}
 public int hashCode(){return java.util.Objects.hash(first,second);}
}''',
'android.graphics.drawable.Icon':'''class Icon {public static int TYPE_RESOURCE=1;public static Icon createWithResource(String s,int i){return new Icon();}
 public int getType(){return 1;}public String getResPackage(){return "host";}}''',
'android.app.Notification':'''class Notification {
 public android.graphics.drawable.Icon mSmallIcon;
 public String id="messages", group;
 public String mGroupKey;
 public String getGroup(){return mGroupKey;}
 public long getTimeoutAfter(){return 0;}
 public int flags,behavior;
 public String category;
 public static final String CATEGORY_MESSAGE="msg";
 public static final int FLAG_ONGOING_EVENT=2, FLAG_FOREGROUND_SERVICE=64, FLAG_NO_CLEAR=32;
 public static final int FLAG_GROUP_SUMMARY=512, FLAG_ONLY_ALERT_ONCE=8, GROUP_ALERT_ALL=0, GROUP_ALERT_CHILDREN=2, GROUP_ALERT_SUMMARY=1;
 public int mGroupAlertBehavior; public int getGroupAlertBehavior(){return mGroupAlertBehavior;}
 public int icon;
 public String getChannelId(){return id;}
 public android.graphics.drawable.Icon getSmallIcon(){return mSmallIcon;}
}''',
'android.app.NotificationChannel':'''class NotificationChannel {
 public String id, group; public int imp;
 public static boolean quiet; public Object getSound(){return quiet ? null : this;}public boolean shouldVibrate(){return false;}
 public NotificationChannel(String s,CharSequence t,int i){id=s;imp=i;}
 public String getId(){return id;}public String getName(){return id;}public int getImportance(){return imp;}
 public void setGroup(String g){group=g;}public String getGroup(){return group;}
 public void setDescription(String d){} public String getDescription(){return "";}
 public void enableVibration(boolean b){} public void setShowBadge(boolean b){}public boolean canShowBadge(){return true;}
}''',
'android.app.NotificationChannelGroup':'class NotificationChannelGroup {public String id;public String getId(){return id;}public boolean isBlocked(){return true;}}',
'android.service.notification.StatusBarNotification':'record StatusBarNotification(String getPackageName,String getOpPkg,int getId,String getTag,int uid,int pid,int score,Notification getNotification,int getUser,long getPostTime){public StatusBarNotification(String tag,int id){this("host","host",id,tag,1,0,0,null,0,42L);}}',
'android.app.NotificationManager':'''class NotificationManager {
 public static int IMPORTANCE_NONE=0, IMPORTANCE_DEFAULT=3, IMPORTANCE_HIGH=4;
 public boolean enabled=true, bad, noSnapshot;
 public final java.util.Map<String,NotificationChannel> channels=new java.util.HashMap<>();
 public final java.util.Map<android.service.notification.StatusBarNotification,Notification> rows=new java.util.HashMap<>();
 public boolean areNotificationsEnabled(){return enabled;}
 public void notify(String tag,int id,Notification n){if(bad)throw new IllegalStateException("secret");rows.put(new android.service.notification.StatusBarNotification(tag,id),n);}
 public void cancel(String tag,int id){
  var old=rows.remove(new android.service.notification.StatusBarNotification(tag,id));
  if(old!=null && old.mGroupKey!=null && (old.flags & Notification.FLAG_GROUP_SUMMARY)!=0)
    rows.values().removeIf(x->old.mGroupKey.equals(x.mGroupKey));
 }
 public android.service.notification.StatusBarNotification[] getActiveNotifications(){
  if(noSnapshot)throw new IllegalStateException();
  var result = new ArrayList<android.service.notification.StatusBarNotification>();
  rows.forEach((row,n)->{var clone=new Notification();clone.mGroupKey=n.mGroupKey;clone.id=n.id;
    result.add(new android.service.notification.StatusBarNotification("host","host",row.getId(),row.getTag(),1,0,0,clone,0,42L));});
  return result.toArray(android.service.notification.StatusBarNotification[]::new);}
 public void createNotificationChannel(NotificationChannel c){channels.putIfAbsent(c.id,new NotificationChannel(c.id,c.id,c.imp));}
 public NotificationChannel getNotificationChannel(String s){NotificationChannel c=channels.get(s);if(c==null)return null;NotificationChannel copy=new NotificationChannel(c.id,c.id,c.imp);copy.group=c.group;return copy;}
 public java.util.List<NotificationChannel> getNotificationChannels(){return channels.keySet().stream().map(this::getNotificationChannel).toList();}
 public void deleteNotificationChannel(String s){channels.remove(s);}
 public NotificationChannelGroup getNotificationChannelGroup(String id){return new NotificationChannelGroup();}
 public void createNotificationChannelGroup(NotificationChannelGroup g){}
 public void deleteNotificationChannelGroup(String s){}
}''',
'android.content.Context':'''class Context {
 public static final int BIND_AUTO_CREATE=1, BIND_IMPORTANT=64;public static final String NOTIFICATION_SERVICE="notification";
 public int icon=1;public Context getApplicationInfo(){return this;}
 public android.app.NotificationManager manager=new android.app.NotificationManager();
 public Object getSystemService(String name){return manager;}
 public java.io.File getNoBackupFilesDir(){return new java.io.File(".");}
 public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
}''',
'android.content.pm.ComponentInfo':'class ComponentInfo {public String name;public String packageName;public String processName;public boolean enabled=true;public boolean exported;}',
'android.content.pm.ActivityInfo':'class ActivityInfo extends ComponentInfo {}',
'android.content.pm.ServiceInfo':'class ServiceInfo extends ComponentInfo {}',
'android.content.pm.ApplicationInfo':'class ApplicationInfo {public String[] splitSourceDirs;}',
'android.content.pm.PackageInfo':'class PackageInfo {public String packageName;public String versionName;public ApplicationInfo applicationInfo;public ActivityInfo[] receivers;public ServiceInfo[] services;}',
'android.content.pm.PackageManager':'''class PackageManager {public static final int GET_RECEIVERS=2,GET_SERVICES=4,MATCH_DISABLED_COMPONENTS=512;
 public static class NameNotFoundException extends Exception {}
 public PackageInfo getPackageInfo(String p,int f)throws NameNotFoundException{throw new NameNotFoundException();}}''',
'android.content.ComponentName':'record ComponentName(String getPackageName,String getClassName){}',
'android.content.Intent':'''class Intent {public final String action;public Intent(String s){action=s;}public ComponentName cmp;
 public String getAction(){return action;} public boolean hasExtra(String k){throw new AssertionError();} public String getStringExtra(String k){return null;}
 public void setComponent(ComponentName n){cmp=n;} public void setIdentifier(String s){}
 public void putExtra(String k,int i){} public ComponentName getComponent(){return cmp;}
 public android.os.Bundle extras; public android.os.Bundle getExtras(){return extras;}}''',
'android.app.PendingIntent':'class PendingIntent {public android.content.Intent getIntent(){return null;}}',
'android.content.ServiceConnection':'''interface ServiceConnection {void onServiceConnected(ComponentName c,android.os.IBinder b);
 void onServiceDisconnected(ComponentName c);void onBindingDied(ComponentName c);void onNullBinding(ComponentName c);}''',
'android.app.Service':'''class Service extends android.content.Context {
 int count,mode; android.content.ServiceConnection last;android.content.ComponentName cmp;
 public boolean bindService(android.content.Intent i,android.content.ServiceConnection conn,int flags){
  last=conn;cmp=i.cmp;count++;if(mode==1)return false;
  if(mode==2)throw new SecurityException();
  if(mode==0)conn.onServiceConnected(cmp,new android.os.Binder());return true;}
 public void unbindService(android.content.ServiceConnection c){}
 public final java.util.List<String> starts=new java.util.concurrent.CopyOnWriteArrayList<>();
 public int startMode;
 public android.content.ComponentName startService(android.content.Intent i){
  if(startMode==1)throw new IllegalStateException("background");
  starts.add(i.getAction());return i.cmp;}
 public int fgsMode;
 public android.content.ComponentName startForegroundService(android.content.Intent i){
  if(fgsMode==1)throw new IllegalStateException("fgs background");
  starts.add(i.getAction());return i.cmp;}
 public int count(){return count;} public void mode(int m){mode=m;}
 public android.content.ServiceConnection last(){return last;}
}''',
'top.niunaijun.blackbox.BlackBoxCore':'''class BlackBoxCore {
 public static BlackBoxCore get(){return new BlackBoxCore();}
 public static android.os.IBinder binder;
 public android.os.IBinder getService(String name){return binder;}
 static android.content.Context app=new android.content.Context();public static android.content.Context getContext(){return app;}
 public static String getHostPkg(){return "host";} public static BlackBoxCore getBActivityManager(){return new BlackBoxCore();} public static top.niunaijun.blackbox.fake.frameworks.BPackageManager getBPackageManager(){return new top.niunaijun.blackbox.fake.frameworks.BPackageManager();} public void onGuestBackground(){} public java.util.List<top.niunaijun.blackbox.core.system.user.BUserInfo> getUsers(){return inventoryUsers;} public static final java.util.List<top.niunaijun.blackbox.core.system.user.BUserInfo> inventoryUsers = new java.util.ArrayList<>();}''',
'top.niunaijun.blackbox.utils.compat.BuildCompat':'class BuildCompat {public static boolean isOreo(){return true;}}',
'top.niunaijun.blackbox.proxy.ProxyManifest':'class ProxyManifest {public static String getProxyService(int slot){return "p"+slot;}}',
'top.niunaijun.blackbox.proxy.ProxyService':'class ProxyService {public static final String ACTION_KEEP_ALIVE="keep";public static final String ACTION_REG_HOLD="hold";public static final String ACTION_REG_HOLD_FGS="hold_fgs";public static final String ACTION_REG_HOLD_STOP="hold_stop";}',
pkg+'.ExitDiagnostics':'class ExitDiagnostics {public static int regEnded;static void registrationEnded(ProcessRecord p){regEnded++;}}',
'android.util.Log':'class Log {public static int w(String s,String m){return 0;}}',
'top.niunaijun.blackbox.app.BActivityThread':'class BActivityThread {public static int getUserId(){return 1;}}',
pkg+'.ServiceManager':'class ServiceManager {public static String NOTIFICATION_MANAGER="notification";}',
'top.niunaijun.blackbox.fake.frameworks.BlackManager':'''abstract class BlackManager<S> {
 protected abstract String getServiceName();
 public S getService(){return null;}
}''',
pkg+'.notification.IBNotificationManagerService': 'interface IBNotificationManagerService {android.os.IBinder asBinder();'+methods+' abstract class Stub extends android.os.Binder implements IBNotificationManagerService{public android.os.IBinder asBinder(){return this;} public static IBNotificationManagerService asInterface(android.os.IBinder b){return (IBNotificationManagerService)b;}}}',
pkg+'.notification.NotificationChannelManager':'class NotificationChannelManager {public static NotificationChannelManager get(){return null;}}',
pkg+'.ISystemService':'interface ISystemService {void systemReady();}',
pkg+'.user.BUserInfo':'class BUserInfo {public int id;public BUserInfo(int i){id=i;}}',
pkg+'.user.BUserManagerService':'''class BUserManagerService {
 public static final java.util.List<BUserInfo> users=new java.util.ArrayList<>();
 public static BUserManagerService get(){return new BUserManagerService();}
 public java.util.List<BUserInfo> getUsers(){return users;}
 public BUserInfo getUserInfo(int id){for(var u:users)if(u.id==id)return u;return null;}}''',
'top.niunaijun.blackbox.fake.frameworks.BPackageManager':'''class BPackageManager {
 public top.niunaijun.blackbox.core.system.pm.IBPackageManagerService getService(){
  return new top.niunaijun.blackbox.core.system.pm.IBPackageManagerService(){
   public android.content.pm.PackageInfo getPackageInfo(String p,int f,int u){
    android.content.pm.PackageInfo pi=new android.content.pm.PackageInfo();
    pi.packageName=p;pi.versionName="stub";
    android.content.pm.ActivityInfo r=new android.content.pm.ActivityInfo();
    r.packageName=p;r.name=p+".checkin.CheckinServiceTriggerReceiver";r.enabled=true;r.exported=true;r.processName=p;
    pi.receivers=new android.content.pm.ActivityInfo[]{r};
    pi.services=new android.content.pm.ServiceInfo[]{};
    return pi;}
   public String getComponentInventory(String p,int u){
    if(u==2)return "version=different";
    return "version=stub receivers=1 services=0\\n  recv "+p+".checkin.CheckinServiceTriggerReceiver enabled=true exported=true process="+p+"\\n  hits=1";}
   public android.os.IBinder asBinder(){return new android.os.Binder();}};}}''',
pkg+'.pm.IBPackageManagerService':'interface IBPackageManagerService {android.content.pm.PackageInfo getPackageInfo(String p,int f,int u) throws android.os.RemoteException; String getComponentInventory(String p,int u) throws android.os.RemoteException; android.os.IBinder asBinder();}',
pkg+'.pm.BPackageManagerService':'''class BPackageManagerService {
 public static boolean available=true;public static BPackageManagerService get(){return new BPackageManagerService();}
 public boolean isInstalled(String p,int u){return available && !p.equals("com.google.android.gms");} public android.content.pm.PackageInfo getPackageInfo(String p,int f,int u){return null;}}''',
pkg+'.ProcessRecord':'''class ProcessRecord {
 public String processName="com.facebook.aura"; public int userId,bpid,buid=33,diagnosticNumber=1;public static boolean bad;
 public ProcessRecord(int u){userId=u;bpid=u;}
 public String getPackageName(){return "com.facebook.aura";}
 public ProcessRecord bActivityThread=this;private final android.os.Binder token=new android.os.Binder(); public android.os.Binder asBinder(){return token;}
 public void bindApplication(){if(bad)throw new IllegalStateException();}
 public static class Lock{public boolean block(long t){return true;}} public Lock initLock=new Lock();
}''',
pkg+'.PushReceiver':'class PushReceiver { static int samples; static void sample(ProcessRecord p){samples++;} static void inspect(ProcessRecord p){} }',
pkg+'.MuseProcesses':'''class MuseProcesses {static String PKG="com.facebook.aura";
 static boolean isMain(ProcessRecord p,int u){return p.userId==u;}}''',
pkg+'.BProcessManagerService':'''class BProcessManagerService {
 public static ProcessRecord p=new ProcessRecord(1);public static boolean unavailable;
 public static BProcessManagerService get(){return new BProcessManagerService();}
 public ProcessRecord findProcessByPid(int pid){return p;}
 public ProcessRecord startProcessLocked(String pkg,String name,int id,int slot,int pid){return unavailable?null:(p=new ProcessRecord(id));}
 public ProcessRecord findProcessRecord(String a,String b,int u){return p;}
 public java.util.List<ProcessRecord> getPackageProcessAsUser(String a,int u){return java.util.List.of();}
 public void exit(){onNotificationProcessExit(p);}
'''+death+'}',
}
for name in ('Notification','NotificationChannel','NotificationChannelGroup'):
 ctx=name+('O' if name=='Notification' else '')+'Context'
 stubs['black.android.app.'+ctx]='class '+ctx+' { public '+name+''' n;
 public String mId(){return n.id;} public void _set_mId(String s){n.id=s;}
 public Object _check_mChannelId(){return this;}public void _set_mChannelId(String s){n.id=s;}
 public Object _check_mGroupKey(){return this;} public String mGroupKey(){return ((Notification)(Object)n).mGroupKey;} public void _set_mGroupKey(String g){((Notification)(Object)n).mGroupKey=g;}
 public List<NotificationChannel> mChannels(){return null;} }'''
 key='BR'+ctx[:-7]
 stubs['black.android.app.'+key]='class '+key+' {public static '+ctx+' get('+name+' n){var c=new '+ctx+'();c.n=n;return c;}}'
imports='import java.util.*;import android.app.*;import android.os.Bundle;import top.niunaijun.blackbox.core.system.notification.*;'
with TemporaryDirectory() as folder:
 t=Path(folder)
 for name,body in stubs.items():
  namespace,cls=name.rsplit('.',1)
  (t/(cls+'.java')).write_text('package '+namespace+';\n'+imports+'\npublic '+body)
 (t/'PresenceFixture.java').write_text('package top.niunaijun.blackbox.core.system.notification; public class PresenceFixture {public static String key(String tag){return NotificationRoute.tag("com.facebook.aura",1,tag);} public static BNotificationManagerService make(java.util.concurrent.ScheduledExecutorService timer){return new BNotificationManagerService(new NotificationPresence(timer));}}')
 files=[n/(c+'.java') for c in ['MuseEvidence','BackgroundProbe','BNotificationManagerService','NotificationPresence','NotificationRoute','NotificationRecord','NotificationChecks','GmsComponentInventory']]
 subprocess.run(['javac','-d',t,core/'NotificationKeeper.java',base/'GuestWatch.java',*files,base/'fake/frameworks/BNotificationManager.java',root/'tests/NotificationTests.java',root/'tests/EvidenceTests.java',*t.glob('*.java')],check=True)
 (t/'evidence').mkdir()
 subprocess.run(['java','-ea','-cp',t,pkg+'.notification.EvidenceTests'],cwd=t/'evidence',check=True,timeout=20)
 subprocess.run(['java','-ea','-cp',t,pkg+'.NotificationTests'],cwd=t,check=True,timeout=20)
 subprocess.run(['java','-ea','-cp',t,pkg+'.NotificationTests','counters-read'],cwd=t,check=True,timeout=20)
