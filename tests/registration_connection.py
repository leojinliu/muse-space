"""Exercise actual registration hook and delegate with local JVM framework doubles."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

b=Path(__file__).resolve().parents[1]/'Bcore/src/main/java/top/niunaijun/blackbox'
proxy=(b/'fake/service/IActivityManagerProxy.java').read_text()
def section(a,z):
    start=proxy.index(a)
    return proxy[start:proxy.index(z,start)]
methods=section('    private static boolean registrationRequest','    @ProxyMethod')+section(
    '    public static Object BindServiceCommon','    @ProxyMethod("bindService")')+section(
    '    public static class UnbindService','    @ProxyMethod("getRunningAppProcesses")')
stubs={
'android.content.Context':'class Context{public static final int BIND_EXTERNAL_SERVICE=0x80000000;}',
'android.content.ComponentName':'record ComponentName(String getPackageName,String name){}',
'android.content.Intent':'''class Intent {
 public ComponentName component;
 public Intent(){}
 public Intent(Intent other){component=other.component;}
 public void setComponent(ComponentName c){component=c;}
 public ComponentName getComponent(){return component;}
 public String getAction(){return "registration";}
 public String getPackage(){return "com.google.android.gms";}
 public int getIntExtra(String k,int d){return d;}
 public android.os.Bundle getExtras(){return null;}
}''',
'android.os.RemoteException':'class RemoteException extends Exception {}',
'android.os.Bundle':'class Bundle {public java.util.Set<String> keySet(){return java.util.Collections.emptySet();} public String getString(String k){return null;}}',
'android.os.IBinder':'''class IBinder {
 public interface DeathRecipient {void binderDied();}
 public DeathRecipient recipient;
 public void linkToDeath(DeathRecipient r,int f)throws RemoteException{assert recipient==null;recipient=r;}
 public boolean unlinkToDeath(DeathRecipient r,int f){assert recipient==r;recipient=null;return true;} public String getInterfaceDescriptor()throws RemoteException{return "android.os.IMessenger";}
}''',
'android.app.IBinderSession':'class IBinderSession {}',
'android.app.IServiceConnection':'''interface IServiceConnection {
 android.os.IBinder asBinder();
 void connected(android.content.ComponentName n,android.os.IBinder b)throws android.os.RemoteException;
 void connected(android.content.ComponentName n,android.os.IBinder b,IBinderSession session,boolean dead)throws android.os.RemoteException;
 abstract class Stub extends android.os.IBinder implements IServiceConnection {public android.os.IBinder asBinder(){return this;}}
}''',
'android.os.SystemClock':'class SystemClock {public static long now;public static long elapsedRealtime(){return now;}}',
'android.os.Process':'class Process {public static int myUid(){return 10002;}}',
'black.android.app.BRIServiceConnectionO':'''class BRIServiceConnectionO {
 public static BRIServiceConnectionO get(Object c){throw new AssertionError("callback replay");}
 public void connected(Object n,Object b,boolean dead){}
}''',
'top.niunaijun.blackbox.utils.compat.BuildCompat':'class BuildCompat {public static boolean isOreo(){return true;}}',
'top.niunaijun.blackbox.core.GmsCore':'class GmsCore {public static boolean isBlockedGmsBloatService(String p,String n){return false;}}',
'top.niunaijun.blackbox.core.system.notification.NotificationChecks':'''class NotificationChecks{
 public static class Registration {
  public enum Step {bind,accepted,refused,failed,reused,release_requested,release_client,release_cleanup,binder_death,connected,dead_service,null_service,callback_error}
  public static java.util.List<Step> events=new java.util.ArrayList<>();
  public static Registration begin(String action){Registration r=new Registration();r.note(Step.bind);return r;}
  public void note(Step s){events.add(s);}
  public static void request(String action,String transport){}
 }
 public enum Client {registration_bind,registration_resolved,registration_unresolved,registration_filtered,registration_route_missing,registration_bind_error,registration_unbound,registration_callback_error,registration_dead,registration_null,registration_connected,registration_wait_5s,registration_released_pending,registration_callback_enter,registration_release_fast,registration_release_later,registration_unbind_client,registration_unbind_cleanup,registration_reply_before_release,registration_no_reply_before_release,reg_client_trigger_call,reg_client_trigger_ok,reg_client_trigger_service_null,reg_client_trigger_remote_exception,reg_client_trigger_runtime_exception,reg_unbind_delayed,reg_unbind_extended,reg_unbind_released,reg_unbind_failed,reg_unbind_rebind_cancelled}
 public static Runnable pending; public static void afterBind(Runnable sample){pending=sample;}
 public static Client last,previous;
 public static java.util.List<Client> triggerEvents=new java.util.ArrayList<>();
 public static void client(Client c){previous=last;last=c;if(c.name().startsWith("reg_client_trigger_"))triggerEvents.add(c);}
 public static boolean knownRegistrationAction(String a){return false;}
 public static boolean registration(String a,String p){return p.equals("com.google.android.gms");}
 public static void registrationResult(Object r){} public static void probeGmsService(String p,String c,String a,boolean s,boolean b){} public static boolean replySince(long e){return false;} public static void probeRegistrationRequest(java.util.Set<String> k,String e,String i,String c,String h){} public static void probeMessengerDescriptor(String d){} public static void probeIdentityBinder(int m,int c,int h){}
}'''
}
test="""
import android.os.*;
import android.app.*;
import android.content.*;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;

public class ServiceTest {
 static String TAG="test";
 static class Slog {static void e(Object... o){} static void d(Object... o){}static void w(Object... o){}}
 static class MethodParameterUtils {static int toInt(Object o){return ((Number)o).intValue();}}
 static class AppSystemEnv {static boolean isOpenPackage(Object p){return false;}}
 static abstract class MethodHook {protected abstract Object hook(Object who,Method m,Object[] a)throws Throwable;}
 static class BActivityThread {static int getUserId(){return 8;} static String getAppPackageName(){return "com.facebook.aura";} static int getCallingBUid(){return 10001;}}
 static class BRLoadedApkServiceDispatcherInnerConnection {
   static BRLoadedApkServiceDispatcherInnerConnection get(Object arg){throw new AssertionError("replaced original");}
   WeakReference<?> mDispatcher(){return null;}
 }
 static class BRLoadedApkServiceDispatcher {static BRLoadedApkServiceDispatcher get(Object arg){return null;}void _set_mConnection(Object o){}}
 static class ResolveInfo{ResolveInfo serviceInfo=this;String packageName="com.google.android.gms",name="service",processName="com.google.android.gms";}
 static class BlackBoxCore {
  static IBinder key;
  static boolean missing;
  static BlackBoxCore getBActivityManager(){return new BlackBoxCore();}
  static BlackBoxCore getBPackageManager(){return new BlackBoxCore();}
  static String getHostPkg(){return "host";} static int getHostUid(){return 10002;}
  ResolveInfo resolveService(Object...a){return new ResolveInfo();}
  Intent bindService(Intent i,IBinder b,String type,int u){
    assert u==8 && key==null;key=b;
    if(missing)return null;
    Intent out=new Intent();out.setComponent(new ComponentName("host","local"));return out;
  }
  void unbindService(IBinder b,int u){assert key==b && u==8;key=null;}
  static int leaseTriggers;
  int onRegistrationBind(int u,String name){assert u==8 && "com.google.android.gms".equals(name);leaseTriggers++;return 0;}
 }
"""+methods+"""
 private static class PrivateDispatcher extends IServiceConnection.Stub {
    int calls; IBinderSession session;boolean error;
    public void connected(ComponentName n, IBinder b){throw new AssertionError();}
    public void connected(ComponentName n, IBinder b, IBinderSession s, boolean dead){
       assert n.name().equals("service");calls++;session=s;if(error)throw new IllegalStateException();
    }
 }
 static IServiceConnection systemKey;static int outcome=1,calls;
 public static int bind(Object a,Object b,Intent i,String type,IServiceConnection c,long flags,String pkg) {
    calls++;systemKey=c;
    assert flags==0x100000001L && pkg.equals("host") && i.component.name().equals("local");
    if(outcome<0)throw new SecurityException();
    return outcome;
 }
 public static boolean unbind(IServiceConnection c){assert systemKey==c;return true;}
 public static void main(String[] args)throws Throwable{
    PrivateDispatcher original=new PrivateDispatcher();
    Intent i=new Intent();
    Method bind=ServiceTest.class.getMethod("bind",Object.class,Object.class,Intent.class,String.class,IServiceConnection.class,long.class,String.class);
    Method unbind=ServiceTest.class.getMethod("unbind",IServiceConnection.class);
    for(int result:new int[]{1,1,0,-1,2}){
       outcome=result;BlackBoxCore.missing=result==2;int prior=calls;
       Object[] params={null,null,i,null,original,0x180000001L,"guest"};
       try{
          Object response=BindServiceCommon(null,bind,params,6);
          assert (int)response==(result==2?0:result) && result!=-1;
       }catch(SecurityException denied){assert result==-1;}
       assert i.component==null && calls==prior+(result==2?0:1);
       if(result==1){
          assert systemKey!=original && BlackBoxCore.key==original;
          NotificationChecks.pending.run();
          assert NotificationChecks.last==Client.registration_wait_5s;
          var session=new IBinderSession();
          var service=new IBinder();
          systemKey.connected(null,service,session,false);
          NotificationChecks.pending.run();
          assert NotificationChecks.previous==Client.registration_callback_enter;
          assert original.session==session && NotificationChecks.last==Client.registration_connected;
          systemKey.connected(null,null,null,false);assert NotificationChecks.last==Client.registration_null;
          systemKey.connected(null,null,null,true);assert NotificationChecks.last==Client.registration_dead;
          int n=original.calls;original.error=true;
          systemKey.connected(null,service,null,false);original.error=false;
          assert original.calls==n+1 && NotificationChecks.last==Client.registration_callback_error;
          systemKey.connected(null,service,session,false);
          SystemClock.now+=prior==0?60:150;
          ServiceConnectionDelegate.REG_UNBIND_DELAY_MS=50;
          assert (boolean)new UnbindService().hook(null,unbind,new Object[]{original});
          // 1.3.68: unbind is delayed; delegate and server key stay.
          assert NotificationChecks.last==Client.reg_unbind_delayed;
          assert ServiceConnectionDelegate.getDelegate(original)!=null && BlackBoxCore.key==original;
          // Repeat unbind is idempotent and resets the timer.
          assert (boolean)new UnbindService().hook(null,unbind,new Object[]{original});
          assert NotificationChecks.last==Client.reg_unbind_extended;
          Thread.sleep(300);
          assert NotificationChecks.last==Client.reg_unbind_released;
          systemKey.connected(null,service,null,false);
          NotificationChecks.pending.run();
          assert original.calls==n+2;
          var phases=NotificationChecks.Registration.events;
          assert phases.get(0).name().equals("bind") && phases.contains(NotificationChecks.Registration.Step.connected);
          assert phases.get(phases.size()-2).name().equals("release_requested") && phases.get(phases.size()-1).name().equals("release_client");
          assert NotificationChecks.previous==Client.registration_unbound;
       }
       assert original.recipient==null && BlackBoxCore.key==null && ServiceConnectionDelegate.getDelegate(original)==null;
       // Lease trigger fires once per tracked bind whose server route
       // resolved (not when the proxy route is missing, result==2).
       assert BlackBoxCore.leaseTriggers==(result==2?4:prior+1);
       assert NotificationChecks.triggerEvents.size()==BlackBoxCore.leaseTriggers*2 && NotificationChecks.triggerEvents.get(NotificationChecks.triggerEvents.size()-2)==Client.reg_client_trigger_call && NotificationChecks.triggerEvents.get(NotificationChecks.triggerEvents.size()-1)==Client.reg_client_trigger_ok;
       System.out.println("PASS registration "+result+" clean state, no replay");
    }
 }
}
"""
with TemporaryDirectory() as folder:
    root=Path(folder)
    for full,body in stubs.items():
        pkg,cls=full.rsplit('.',1)
        (root/(cls+'.java')).write_text('package '+pkg+'; public '+body)
    (root/'ServiceTest.java').write_text(test)
    subprocess.run(['javac','-proc:none','-d',root,b/'fake/delegate/ServiceConnectionDelegate.java',*root.glob('*.java')],check=True)
    subprocess.run(['java','-ea','-cp',root,'ServiceTest'],check=True)
