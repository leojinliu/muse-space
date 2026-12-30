"""Run the real guest dispatcher and binder cache against local framework doubles."""
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

base = Path(__file__).resolve().parents[1]/'Bcore/src/main/java/top/niunaijun/blackbox'
# The stub below mirrors NotificationChecks.client()'s provider filter; pin the
# real source so grace events cannot silently drop out of the log again.
_checks = (base/'core/system/notification/NotificationChecks.java').read_text()
assert 'tag.startsWith("gms_grace_")' in _checks, 'grace events must be provider events in client()'
pkg = 'top.niunaijun.blackbox.'
stubs = {
'android.os.SystemClock':'class SystemClock {public static long now,setup,call;public static long elapsedRealtime(){return now;}}',
'android.os.IBinder':'''class IBinder {
 public interface DeathRecipient {void binderDied();}
 public void linkToDeath(DeathRecipient d,int flags)throws RemoteException {}
 public void unlinkToDeath(DeathRecipient d,int flags){}
 public static final int FLAG_ONEWAY=1,FIRST_CALL_TRANSACTION=1,PING_TRANSACTION=1599098439;
 public static boolean accept=true;
 public static Parcel seen;
 public boolean transact(int c,Parcel d,Parcel r,int f)throws RemoteException {seen=d;return accept;}
}''',
'android.os.Parcel':'class Parcel {}',
'android.os.Binder':'''class Binder extends IBinder {
 public boolean transact(int c,Parcel d,Parcel r,int f)throws RemoteException {return onTransact(c,d,r,f);}
 protected boolean onTransact(int c,Parcel d,Parcel r,int f)throws RemoteException {return false;}
}''',
'android.os.RemoteException':'class RemoteException extends Exception {}',
'android.os.Handler':'''class Handler {
 public static java.util.List<Runnable> pending=new java.util.ArrayList<>();
 public void post(Runnable r){r.run();}
 public boolean postDelayed(Runnable r,long ms){if(ms!=60000)throw new AssertionError();pending.add(r);return true;}
 public void removeCallbacks(Runnable r){pending.remove(r);}
 public static void expire(){var work=new java.util.ArrayList<>(pending);pending.clear();for(var r:work)r.run();}
}''',
'android.content.pm.ServiceInfo':'class ServiceInfo {public String packageName="com.google.android.gms";}',
'android.content.res.Configuration':'class Configuration {}',
'android.content.Intent':'''class Intent {
 final String action; public Intent(String a){action=a;}
 public String getAction(){return action;}
 public void setExtrasClassLoader(ClassLoader l){}
 public static class FilterComparison {
   final String action; public FilterComparison(Intent i){action=i.action;}
   public boolean equals(Object o){return o instanceof FilterComparison other && action.equals(other.action);}
   public int hashCode(){return action.hashCode();}
 }
}''',
'android.app.Service':'''class Service {
 public static final int START_NOT_STICKY=2;
 public static int creations,binds,rebinds,unbinds,destroys;
 public static boolean rebind,empty;
 public Service(){creations++;android.os.SystemClock.now+=android.os.SystemClock.setup;}
 public ClassLoader getClassLoader(){return null;}
 public android.os.IBinder onBind(android.content.Intent i){binds++;android.os.SystemClock.now+=android.os.SystemClock.call;return empty?null:new android.os.IBinder();}
 public void onRebind(android.content.Intent i){rebinds++;}
 public boolean onUnbind(android.content.Intent i){unbinds++;return rebind;}
 public int onStartCommand(android.content.Intent i,int flags,int id){return 0;}
 public static long delay; public static boolean fail;
 public void onDestroy(){destroys++;android.os.SystemClock.now+=delay;if(fail)throw new RuntimeException();}
 public void onConfigurationChanged(android.content.res.Configuration c){}
 public void onLowMemory(){} public void onTrimMemory(int l){}
}''',
pkg+'app.BActivityThread':'class BActivityThread {}',
pkg+'proxy.record.ProxyServiceRecord':'''class ProxyServiceRecord {
 public android.content.Intent mServiceIntent;
 public android.content.pm.ServiceInfo mServiceInfo=new android.content.pm.ServiceInfo();
 public int mStartId,mUserId; public android.os.IBinder mToken;
 public static ProxyServiceRecord create(android.content.Intent proxy){
   var r=new ProxyServiceRecord();
   r.mServiceIntent=new android.content.Intent(proxy.getAction().split("-")[0]);return r;
 }
}''',
pkg+'entity.UnbindRecord':'class UnbindRecord {public static int started;public int getStartId(){return started;}}',
pkg+'BlackBoxCore':'''class BlackBoxCore {
 public static BlackBoxCore get(){return new BlackBoxCore();}
 public static BlackBoxCore currentActivityThread(){return get();}
 public static BlackBoxCore getBActivityManager(){return get();}
 public android.os.Handler getHandler(){return new android.os.Handler();}
 public static int getUserId(){return 1;}
 public void onServiceDestroy(android.content.Intent i,int u){}
 public void onStartCommand(android.content.Intent i,int u){}
 public entityPLACE.UnbindRecord onServiceUnbind(android.content.Intent i,int u){return new entityPLACE.UnbindRecord();}
 public android.app.Service createService(android.content.pm.ServiceInfo s,android.os.IBinder b){return new android.app.Service();}
}'''.replace('entityPLACE',pkg+'entity'),
pkg+'core.system.notification.NotificationChecks':'''class NotificationChecks {
 public enum Client {push_bind,push_bound,push_bind_failed,gms_bind_enter,gms_bind_ready,gms_bind_failed,
 gms_bind_service,gms_bind_cached,gms_bind_null,gms_bind_shared,gms_bind_last,gms_bind_setup_slow,gms_bind_call_slow,
 gms_bind_unbound,gms_bind_destroying,gms_bind_destroyed,gms_bind_retained,
 gms_bind_release_failed,gms_bind_detached,gms_bind_release_slow,gms_grace_enter,gms_grace_rebind,gms_grace_destroy,gms_grace_cancel_start,gms_grace_cancel_stop,gms_grace_cancel_replaced,gms_grace_skip_record,gms_grace_skip_started,gms_grace_skip_connected,reg_reply_transact_in,reg_reply_transact_out,reg_reply_transact_error,reg_reply_oneway,reg_reply_code_first,reg_reply_code_ping,reg_reply_code_other,reg_reply_request_forwarded,reg_reply_request_refused}
 public static String history="";
 public static Client last;
 public static int slowSetup,slowCall;
 public static boolean provider=true;
 public static void client(Client e){
   String tag=e.name();
   boolean providerEvent=tag.startsWith("gms_bind_")||tag.startsWith("gms_filtered_")||tag.startsWith("gms_grace_")||tag.startsWith("reg_reply_");
   if(providerEvent!=provider)return;
   last=e;history+=tag+" ";if(e==Client.gms_bind_setup_slow)slowSetup++;if(e==Client.gms_bind_call_slow)slowCall++;}
 public static boolean registration(String a,String p){return a.equals("register");}
 public static boolean isPush(String a){return false;}
 public static void reply(android.content.Intent i){}
 public static void delivery(String a,boolean s){}
 public static void probeOnBindError(Throwable e){}
}''',
}
test = '''
import android.content.Intent;
import static android.app.Service.*;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.app.dispatcher.AppServiceDispatcher;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
class Lifetime {
 public static void main(String[] args)throws Exception{
    var d=AppServiceDispatcher.get();
    Intent a=new Intent("register-a"), b=new Intent("register-b");
    android.os.SystemClock.setup=5000;android.os.SystemClock.call=4999;
    var first=d.onBind(a);
    assert first!=null && first==d.onBind(b) && binds==1;
    var parcel=new android.os.Parcel();
    assert first.transact(1,parcel,null,1) && android.os.IBinder.seen==parcel;
    assert NotificationChecks.last==NotificationChecks.Client.reg_reply_request_forwarded;
    android.os.IBinder.accept=false;
    assert !first.transact(1,parcel,null,1);
    assert NotificationChecks.last==NotificationChecks.Client.reg_reply_request_refused;
    android.os.IBinder.accept=true;
    first.transact(1599098439,parcel,null,0);
    assert NotificationChecks.last==NotificationChecks.Client.reg_reply_transact_out;
    System.out.println("PASS registration one-way forward/refusal vs ping, original parcel preserved");
    assert NotificationChecks.slowSetup==1 && NotificationChecks.slowCall==0;
    android.os.SystemClock.setup=4999;android.os.SystemClock.call=5000;
    d.onUnbind(a);
    assert NotificationChecks.last.name().equals("gms_bind_shared");
    assert destroys==0 && unbinds==0 && d.peekService(new Intent("register"))==first;
    NotificationChecks.history="";
    rebind=true;
    d.onUnbind(b);
    assert unbinds==0 && destroys==0 && android.os.Handler.pending.size()==1;
    assert NotificationChecks.last==NotificationChecks.Client.gms_grace_enter;
    d.onDestroy();
    assert destroys==0 && d.peekService(new Intent("register"))==first;
    assert d.onBind(a)==first && rebinds==0 && unbinds==0 && android.os.Handler.pending.isEmpty();
    assert NotificationChecks.history.contains("gms_grace_rebind ");
    android.os.Handler.expire();
    assert destroys==0;
    d.onUnbind(a);
    android.os.Handler.expire();
    assert destroys==1 && unbinds==1 && d.peekService(new Intent("register"))==null;
    assert NotificationChecks.last==NotificationChecks.Client.gms_grace_destroy;
    d.onDestroy();
    assert destroys==1;
    System.out.println("PASS grace survives proxy destruction, reuses instance, and destroys once after expiry");
    empty=true;
    assert d.onBind(a)==null && NotificationChecks.last==NotificationChecks.Client.gms_bind_null;
    d.onUnbind(a); android.os.Handler.expire();
    assert destroys==2 && unbinds==2;
    empty=false;
    UnbindRecord.started=1;
    d.onBind(a);d.onUnbind(a);
    assert NotificationChecks.last==NotificationChecks.Client.gms_bind_retained && destroys==2;
    assert android.os.Handler.pending.isEmpty();
    System.out.println("PASS null binder and started registration");
    UnbindRecord.started=0;
    Intent ordinary=new Intent("ordinary");
    d.onBind(ordinary); d.onUnbind(ordinary);
    assert destroys==3 && android.os.Handler.pending.isEmpty();
    System.out.println("PASS ordinary service destroys immediately");
 }
}
'''
with TemporaryDirectory() as tmp:
    root = Path(tmp)
    for name,body in stubs.items():
        package,cls = name.rsplit('.',1)
        (root/(cls+'.java')).write_text('package '+package+'; public '+body)
    (root/'Lifetime.java').write_text(test)
    subprocess.run(['javac','-proc:none','-d',root,base/'entity/ServiceRecord.java',
                    base/'app/dispatcher/AppServiceDispatcher.java',*root.glob('*.java')],check=True)
    subprocess.run(['java','-ea','-cp',root,'Lifetime'],check=True)
