from pathlib import Path
import subprocess,tempfile
base=Path(__file__).resolve().parents[1]/Path("Bcore/src/main/java/top/niunaijun/blackbox/core/system")
s=(base/"ExitDiagnostics.java").read_text()
assert all(token not in s for token in ('getDescription','getProcessStateSummary'))
cases=['EXIT_SELF','SIGNALED','LOW_MEMORY','CRASH','CRASH_NATIVE','ANR','USER_REQUESTED','USER_STOPPED','DEPENDENCY_DIED']
events=['self','signal','memory','crash','native','anr','user','user','dependency']
classes={
'android.app.ApplicationExitInfo':'''class ApplicationExitInfo {
 public static final int SUBREASON_TOO_MANY_CACHED=2; public int subreason=0; public int getSubReason(){return subreason;} public int importance=100; public long rss=300*1024L;
 public int getImportance(){return importance;} public long getRss(){return rss;}
 public int traces=0; public java.io.InputStream getTraceInputStream() throws java.io.IOException{traces++;return null;} public int reads=0;public int getStatus(){reads++;return 9;} public int pid=3,uid=4,reason=4; public String name="host:peer"; public long time=19999;
 public int getRealUid(){return uid;} public int getPid(){return pid;} public int getReason(){return reason;}
 public String getProcessName(){return name;} public long getTimestamp(){return time;}
''' + "".join(f"public static final int REASON_{v}={i};" for i,v in enumerate(cases,1))+'}',
'android.app.ActivityManager':'''class ActivityManager{
 public static int capability=1;
 public static boolean isLowMemoryKillReportSupported(){if(capability<0)throw new SecurityException();return capability==1;}
 public java.util.List<ApplicationExitInfo> rows=new java.util.ArrayList<>();
 public java.util.List<ApplicationExitInfo> getHistoricalProcessExitReasons(String pkg,int pid,int n){assert pkg.equals("host") && pid==3 && n==8;return rows;}}''',
'android.content.Context':'''class Context {
 public android.app.ActivityManager am=new android.app.ActivityManager(); public String getPackageName(){return "host";}
 public <T> T getSystemService(Class<T> t){return t.cast(am);} }''',
'android.os.Process':'class Process{public static int myUid(){return 4;}}',
'android.os.Build':'class Build {public static class VERSION{public static final int SDK_INT=37;}}',
'android.annotation.TargetApi':'@interface TargetApi {int value();}',
'top.niunaijun.blackbox.BlackBoxCore':'class BlackBoxCore { public static android.content.Context getContext(){return null;} }',
'top.niunaijun.blackbox.proxy.ProxyManifest':'class ProxyManifest {public static String getProcessName(int i){return null;}}',
'top.niunaijun.blackbox.core.system.ProcessRecord':'class ProcessRecord { public int pid,userId,diagnosticNumber,bpid;public long recordCreated;}',
'top.niunaijun.blackbox.core.system.notification.NotificationChecks':'class NotificationChecks{ public static int sig; public static void signal(Event e,int a,int b,int s){assert e==Event.gms_exit_signal;process(e,a,b);signal(a,b,s);} public static void signal(int a,int b,int s){assert a==8 && b==7;sig=s;} public static void process(Event e,int a,int b){before=previous;previous=last;last=e;} public static Event before,previous,last; public enum Event {reg_exit_anr,reg_exit_crash,reg_exit_dependency,reg_exit_low_memory,reg_exit_native,reg_exit_other,reg_exit_self,reg_exit_signal,reg_exit_unknown,reg_exit_user,reg_importance_background,reg_importance_cached,reg_importance_foreground,reg_importance_unknown,reg_importance_visible,reg_signal_9,reg_signal_other,reg_signal_unknown,gms_exit_row_missing,gms_subreason_none,gms_subreason_unknown,gms_subreason_other,gms_subreason_too_many_cached,lmk_report_supported,lmk_report_unsupported,lmk_report_unknown,kill_foreground,kill_visible,kill_background,kill_cached,kill_state_unknown,kill_rss_small,kill_rss_medium,kill_rss_large,kill_rss_unknown,gms_kill_foreground, gms_kill_visible, gms_kill_background, gms_kill_cached, gms_kill_state_unknown,gms_kill_rss_small,gms_kill_rss_medium,gms_kill_rss_large,gms_kill_rss_unknown,gms_anr_first_minute,gms_anr_later,gms_exit_anr,gms_exit_unknown,gms_exit_signal,gms_exit_native,native_app,native_system,native_graphics,native_container,native_runtime,native_unavailable,native_main_thread,native_worker_thread,native_sig_segv, native_sig_abrt, native_sig_bus, native_sig_ill,        native_sig_fpe, native_sig_trap, native_sig_other, native_sig_unknown,        native_top_libc, native_top_runtime, native_top_graphics, native_top_container,        native_top_app, native_top_system, native_top_other,        native_stack_container, native_stack_graphics, native_stack_app,native_other,exit_other,main_ended,exit_unknown,'+','.join('exit_'+e for e in sorted(set(events)))+'}}',
'top.niunaijun.blackbox.core.system.ExitCases':'''class ExitCases {
 public static void main(String[] ignored){
    var c=new android.content.Context();
    var row=new android.app.ApplicationExitInfo();
    assert ExitDiagnostics.subreason(row).name().equals("gms_subreason_none");
    row.subreason=2; assert ExitDiagnostics.subreason(row).name().equals("gms_subreason_too_many_cached");
    row.subreason=99; assert ExitDiagnostics.subreason(row).name().equals("gms_subreason_other");
    c.am.rows.add(row);
    assert ExitDiagnostics.unique(c,3,"host:peer",19000,20000)==row;
    ExitDiagnostics.publish(c,3,"host:peer",19000,20000,8,7);
    assert row.reads==0 && row.traces==0;
    row.reason=5;
    ExitDiagnostics.publishProvider(c,3,"host:peer",19000,20000,8,7);
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.last.name().equals("gms_exit_native");
    ExitDiagnostics.publishProvider(c,3,"wrong",19000,20000,8,7);
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.last.name().equals("gms_exit_unknown");
    assert row.traces==0 && row.reads==0;
    System.out.println("PASS provider exit matches exact process without trace access");
    ExitDiagnostics.publish(c,3,"host:peer",19000,20000,8,7);
    assert row.traces==1 && row.reads==0;
    row.reason=2;
    ExitDiagnostics.publishProvider(c,3,"host:peer",19000,20000,8,7);
    assert row.reads==1 && row.traces==1 && top.niunaijun.blackbox.core.system.notification.NotificationChecks.sig==9;
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.before.name().equals("gms_kill_rss_medium");
    row.reason=6;
    ExitDiagnostics.publishProvider(c,3,"host:peer",19000,20000,8,7);
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.previous.name().equals("gms_anr_first_minute");
    row.time=80000;
    ExitDiagnostics.publishProvider(c,3,"host:peer",19000,80000,8,7);
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.previous.name().equals("gms_anr_later");
    assert row.reads==1 && row.traces==1;
    row.time=19999;row.reason=2;
    System.out.println("PASS GMS exact RSS bucket and early vs later ANR without trace or status read");
    int i=0;
    String[] expected={"foreground","visible","background","cached","state_unknown","state_unknown"};
    for(int importance:new int[]{100,200,300,400,0,1000}){
        row.importance=importance;
        ExitDiagnostics.publishProvider(c,3,"host:peer",19000,20000,8,7);
        assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.previous.name().equals("gms_exit_signal");
        assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.last.name().equals("gms_kill_"+expected[i++]);
    }
    assert row.traces==1;
    row.importance=100;
    row.reads=0;
    System.out.println("PASS exact GMS signal status without native trace");
    ExitDiagnostics.publish(c,3,"host:peer",19000,20000,8,7);
    assert row.reads==1 && top.niunaijun.blackbox.core.system.notification.NotificationChecks.sig==9;
    System.out.println("PASS only matched signaled exit reads status and retains process label");
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.previous.name().equals("kill_foreground");
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.last.name().equals("kill_rss_medium");
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.before.name().equals("lmk_report_supported");
    android.app.ActivityManager.capability=0;
    ExitDiagnostics.publish(c,3,"host:peer",19000,20000,8,7);
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.before.name().equals("lmk_report_unsupported");
    android.app.ActivityManager.capability=-1;
    row.importance=400;row.rss=0;
    ExitDiagnostics.publish(c,3,"host:peer",19000,20000,8,7);
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.previous.name().equals("kill_cached");
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.last.name().equals("kill_rss_unknown");
    System.out.println("PASS exact SIGKILL records coarse importance and RSS only");
    assert row.reads==3;
    assert top.niunaijun.blackbox.core.system.notification.NotificationChecks.before.name().equals("lmk_report_unknown");
    System.out.println("PASS LMK reporting available, unsupported and exception, never reclassify SIGKILL");
    row.uid=44;assert ExitDiagnostics.unique(c,3,"host:peer",19000,20000)==null;
    row.uid=4;row.pid=5;assert ExitDiagnostics.unique(c,3,"host:peer",19000,20000)==null;
    row.pid=3;assert ExitDiagnostics.unique(c,3,"host:wrong",19000,20000)==null;
    for(long t:new long[]{100,18999,21001,99999}){row.time=t;assert ExitDiagnostics.unique(c,3,"host:peer",19000,20000)==null;}
    row.time=19999;c.am.rows.add(row);assert ExitDiagnostics.unique(c,3,"host:peer",19000,20000)==null;
    ExitDiagnostics.publish(c,3,"host:peer",19000,20000,8,7);
    assert row.reads==3;
    c.am.rows.clear();assert ExitDiagnostics.unique(c,3,"host:peer",19000,20000)==null;
    assert ExitDiagnostics.classify(-1).name().equals("exit_unknown");
    assert ExitDiagnostics.classify(88).name().equals("exit_other");
    System.out.println("PASS no rows, duplicates, stale or future time, same PID wrong user or process");
''' + ''.join(f'assert ExitDiagnostics.classify({i}).name().equals("exit_{e}");' for i,e in enumerate(events,1))+'''
    System.out.println("PASS exit reason categories and no description or stack access");
 }}'''
}
with tempfile.TemporaryDirectory() as t:
 d=Path(t)
 for name,body in classes.items():
    pkg,short=name.rsplit('.',1)
    (d/(short+'.java')).write_text('package '+pkg+';public '+body)
 subprocess.run(['javac','-d',d,base/'ExitDiagnostics.java',base/'NativeSummary.java',*d.glob('*.java')],check=True)
 subprocess.run(['java','-ea','-cp',d,'top.niunaijun.blackbox.core.system.ExitCases'],check=True)

# Exercise the production request site against a recording process API.
manager=(base/'BProcessManagerService.java').read_text()
assert 'container_kill_cleanup' not in manager
for site in ('profile','package','attach'):
 assert manager.count('.kill(NotificationChecks.Event.container_kill_'+site+')')==1
assert '.kill()' not in manager
pkg='top.niunaijun.blackbox.'
classes={
 'android.os.Process':'''class Process {
   public static String order="";
   public static void killProcess(int pid){assert pid==53;order+="stop";}
 }''',
 'android.os.Binder':'class Binder {}',
 'android.os.IBinder':'interface IBinder {}',
 'android.os.ConditionVariable':'class ConditionVariable {}',
 'android.os.IInterface':'interface IInterface {}',
 'android.content.pm.ApplicationInfo':'class ApplicationInfo {public String packageName;}',
 pkg+'core.IBActivityThread':'interface IBActivityThread {}',
 pkg+'proxy.ProxyManifest':'class ProxyManifest {public static String getProxyAuthorities(int i){return null;}}',
 pkg+'entity.AppConfig':'''class AppConfig {
   public String packageName,processName;public int bpid,buid,uid,callingBUid,userId;public Object token;
 }''',
 pkg+'core.system.MuseProcesses':'''class MuseProcesses {
   static boolean isMain(ProcessRecord p,int u){return p.processName.equals("main") && u==2;}
 }''',
 pkg+'core.system.notification.NotificationChecks':'''class NotificationChecks {
   public enum Event{container_kill_profile,gms_container_kill_profile}
   public static void process(Event e,int u,int label){
    if (e == Event.gms_container_kill_profile) {
      assert u==2 && label==3; android.os.Process.order+="gms ";return;
    }
    assert u==2 && label==1; android.os.Process.order+="request ";
   }
 }''',
 pkg+'core.system.StopCases':'''class StopCases {
   public static void main(String[] args){
    var e=top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event.container_kill_profile;
    var main=new ProcessRecord(null,"main");
    main.userId=2;main.kill(e);assert android.os.Process.order.isEmpty();
    main.pid=53;main.kill(e);assert android.os.Process.order.equals("request stop");
    var aux=new ProcessRecord(null,"helper");
    aux.userId=2;aux.pid=53;aux.kill(e);assert android.os.Process.order.equals("request stopstop");
    var info=new android.content.pm.ApplicationInfo();info.packageName="com.google.android.gms";
    var provider=new ProcessRecord(info,"helper");
    provider.userId=2;provider.pid=53;provider.kill(e);
    assert android.os.Process.order.equals("request stopstopgms stop");
    System.out.println("PASS separate provider stop request before stop");
    System.out.println("PASS main guest request before original stop, no spurious invalid PID or auxiliary event");
   }
 }'''
}
with tempfile.TemporaryDirectory() as t:
 d=Path(t)
 for name,body in classes.items():
    ns,short=name.rsplit('.',1)
    (d/(short+'.java')).write_text('package '+ns+';public '+body)
 subprocess.run(['javac','-d',d,base/'ProcessRecord.java',*d.glob('*.java')],check=True)
 subprocess.run(['java','-ea','-cp',d,pkg+'core.system.StopCases'],check=True)
