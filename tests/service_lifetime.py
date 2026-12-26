"""Run the real guest dispatcher and binder cache against local framework doubles."""
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

base = Path(__file__).resolve().parents[1]/'Bcore/src/main/java/top/niunaijun/blackbox'
pkg = 'top.niunaijun.blackbox.'
stubs = {
'android.os.SystemClock':'class SystemClock {public static long now,setup,call;public static long elapsedRealtime(){return now;}}',
'android.os.IBinder':'''class IBinder {
 public interface DeathRecipient {void binderDied();}
 public void linkToDeath(DeathRecipient d,int flags)throws RemoteException {}
 public void unlinkToDeath(DeathRecipient d,int flags){}
}''',
'android.os.RemoteException':'class RemoteException extends Exception {}',
'android.os.Handler':'class Handler {public void post(Runnable r){r.run();}}',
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
 gms_bind_release_failed,gms_bind_detached,gms_bind_release_slow}
 public static String history="";
 public static Client last;
 public static int slowSetup,slowCall;
 public static void client(Client e){last=e;history+=e.name()+" ";if(e==Client.gms_bind_setup_slow)slowSetup++;if(e==Client.gms_bind_call_slow)slowCall++;}
 public static boolean registration(String a,String p){return a.equals("register");}
 public static boolean isPush(String a){return false;}
 public static void reply(android.content.Intent i){}
 public static void delivery(String a,boolean s){}
}''',
}
test = '''
import android.content.Intent;
import static android.app.Service.*;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.app.dispatcher.AppServiceDispatcher;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
class Lifetime {
 public static void main(String[] args){
    var d=AppServiceDispatcher.get();
    Intent a=new Intent("register-a"), b=new Intent("register-b");
    android.os.SystemClock.setup=5000;android.os.SystemClock.call=4999;
    var first=d.onBind(a);
    assert first!=null && first==d.onBind(b) && binds==1;
    assert NotificationChecks.slowSetup==1 && NotificationChecks.slowCall==0;
    android.os.SystemClock.setup=4999;android.os.SystemClock.call=5000;
    d.onUnbind(a);
    assert NotificationChecks.last.name().equals("gms_bind_shared");
    assert destroys==0 && unbinds==0 && d.peekService(new Intent("register"))==first;
    NotificationChecks.history="";
    delay=4999;
    d.onUnbind(b);
    assert unbinds==1 && destroys==1;
    assert NotificationChecks.history.equals("gms_bind_last gms_bind_unbound gms_bind_destroying gms_bind_destroyed gms_bind_detached ");
    delay=0;
    d.onUnbind(b);
    assert creations==1 && destroys==1;
    System.out.println("PASS shared registration until last unbind and no resurrection");
    empty=true;
    assert d.onBind(a)==null && NotificationChecks.last.name().equals("gms_bind_null");
    d.onUnbind(a);
    assert destroys==2;
    System.out.println("PASS null registration binder without caching or death linkage");
    assert NotificationChecks.slowSetup==1 && NotificationChecks.slowCall==1;
    System.out.println("PASS independent registration setup and onBind timing at 4999/5000ms, cached and null");
    empty=false; UnbindRecord.started=1;
    d.onBind(a);d.onUnbind(a);
    assert NotificationChecks.last.name().equals("gms_bind_retained") && destroys==2;
    System.out.println("PASS started registration retained");
    for(boolean requested:new boolean[]{false,true}){
        rebind=requested;
        int n=rebinds;
        Intent i=new Intent("started"+requested);
        var binder=d.onBind(i);
        d.onUnbind(i);
        assert destroys==2 && d.onBind(i)==binder && rebinds==n+(requested?1:0);
        d.onUnbind(i);
        System.out.println("PASS started service honors onUnbind "+requested);
    }
    UnbindRecord.started=0;
    delay=5000;
    d.onBind(a);d.onUnbind(a);
    assert NotificationChecks.last.name().equals("gms_bind_release_slow");
    fail=true;delay=0;
    d.onBind(a);d.onUnbind(a);
    assert NotificationChecks.last.name().equals("gms_bind_release_failed");
    System.out.println("PASS slow and failed service teardown");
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
