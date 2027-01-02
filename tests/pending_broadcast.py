"""JVM simulation of PendingResult construction and host timeout ownership. No device or accounts."""
from pathlib import Path
import subprocess, tempfile

core = Path(__file__).resolve().parents[1]/"Bcore/src/main/java/top/niunaijun/blackbox"
data = (core/'entity/am/PendingResultData.java').read_text()
manager = (core/'core/system/am/BroadcastManager.java').read_text()
# Use actual transport, reconstruction and timeout methods with synthetic framework versions.
data = data[data.index('public class PendingResultData'):].replace('public class PendingResultData','class PendingResultData').replace('android.os.Build','Build')
timer = manager[manager.index('    private final Map<String, PendingResultData>'):manager.index('    public static BroadcastManager startSystem')]
timer += manager[manager.index('    public void sendBroadcast('):manager.index('    @Override\n    public void onPackageUninstalled')]
registration = manager[manager.index('    private void registerPackage('):manager.index('    public void sendBroadcast(')]
registration += manager[manager.index('    @Override\n    public void onPackageUninstalled'):manager.rindex('}')].replace('@Override','')
stub = """
import java.util.*;
interface Parcelable {
 int describeContents();void writeToParcel(Parcel p,int flags);
 interface Creator<T>{T createFromParcel(Parcel p);T[] newArray(int n);}
}
class Parcel {
 List<Object> data=new ArrayList<>();int i;
 void writeInt(int v){data.add(v);} int readInt(){return (Integer)data.get(i++);}
 void writeByte(byte v){data.add(v);} byte readByte(){return (Byte)data.get(i++);}
 void writeString(String v){data.add(v);} String readString(){return (String)data.get(i++);}
 void writeBundle(Bundle b){data.add(b);} Bundle readBundle(){return (Bundle)data.get(i++);}
 void writeStrongBinder(IBinder v){data.add(v);} IBinder readStrongBinder(){return (IBinder)data.get(i++);}
}
class Bundle {}
class IBinder {}
class Build {static class VERSION{static int SDK_INT;}static class VERSION_CODES{static int O=26;}}
class ProxyBroadcastReceiver extends BroadcastReceiver {}
class Context {
 static final int RECEIVER_EXPORTED=2;
 Set<BroadcastReceiver> live=new HashSet<>();
 void registerReceiver(BroadcastReceiver r,Object filter,int... flags){assert live.add(r);}
 void unregisterReceiver(BroadcastReceiver r){assert live.remove(r);}
}
class BlackBoxCore {static Context context=new Context();static Context getContext(){return context;}}
class BPackage {
 String packageName="com.google.android.gms";
 static class ActivityIntentInfo {Object intentFilter=new Object();}
 static class Activity {List<ActivityIntentInfo> intents=List.of(new ActivityIntentInfo(),new ActivityIntentInfo());}
 List<Activity> receivers=List.of(new Activity());
}
class BPackageSettings {BPackage pkg=new BPackage();BPackageSettings getBPackageSetting(String name){return this;}}
class BuildCompat {static boolean isM(){return Build.VERSION.SDK_INT>=23;}}
class BroadcastReceiver {
 static class PendingResult {
  int code,flags;String data;Bundle extras;IBinder token;boolean mAssumeDelivered;
  static int finished,shape;static boolean fail;
  PendingResult(int c,String d,Bundle e,int type,boolean ordered,boolean sticky,IBinder t,int user,int flags) {
   code=c;data=d;extras=e;token=t;this.flags=flags;shape=9;
  }
  MODERN
  void finish(){finished++;if(fail)throw new IllegalStateException();}
 }
}
class BroadcastReceiverPendingResultContext {
 BroadcastReceiver.PendingResult r;
 int mResultCode(){return r.code;}int mType(){return 1;}
 boolean mOrderedHint(){return true;}boolean mInitialStickyHint(){return false;}
 IBinder mToken(){return r.token;}int mSendingUser(){return 8;}
 String mResultData(){return r.data;}Bundle mResultExtras(){return r.extras;}
 boolean mAbortBroadcast(){return false;}boolean mFinished(){return false;}
 BroadcastReceiver.PendingResult _new(int c,String d,Bundle e,int type,boolean ordered,boolean sticky,IBinder t,int user){
  var result=new BroadcastReceiver.PendingResult(c,d,e,type,ordered,sticky,t,user,0);
  BroadcastReceiver.PendingResult.shape=8;return result;
 }
}
class BroadcastReceiverPendingResultMContext extends BroadcastReceiverPendingResultContext {
 int mFlags(){return r.flags;}
 BroadcastReceiver.PendingResult _new(int c,String d,Bundle e,int type,boolean ordered,boolean sticky,IBinder t,int user,int f){
  return new BroadcastReceiver.PendingResult(c,d,e,type,ordered,sticky,t,user,f);
 }
}
class BRBroadcastReceiverPendingResultM {
 static BroadcastReceiverPendingResultMContext get(BroadcastReceiver.PendingResult... r){
  var c=new BroadcastReceiverPendingResultMContext();if(r.length>0)c.r=r[0];return c;
 }
}
class BRBroadcastReceiverPendingResult extends BRBroadcastReceiverPendingResultM {}
class Looper {static Looper getMainLooper(){return null;}}
class Slog {static void d(String t,String msg){}}
class Message {
 int what;Object obj;
 static Message obtain(Handler h,int what,Object obj){var m=new Message();m.what=what;m.obj=obj;return m;}
}
class Handler {
 List<Message> pending=new ArrayList<>();Handler(Looper l){}
 void handleMessage(Message msg){}
 void sendMessageDelayed(Message msg,int delay){pending.add(msg);}
 void removeMessages(int what,Object obj){assert obj!=null;pending.removeIf(m->m.obj==obj);}
}
class Run {
 static final int MSG_TIME_OUT=1,TIMEOUT=9000;static final String TAG="Test";
 final Map<String,List<BroadcastReceiver>> mReceivers=new HashMap<>();
 final BPackageSettings mPms=new BPackageSettings();
 REGISTRATION
 TIMER
 public static void main(String[] args){
  int shape=Integer.parseInt(args[0]);Build.VERSION.SDK_INT=switch(shape){case 8->21;case 9->31;case 11->34;default->37;};
  var t=new IBinder();var b=new Bundle();
  var src=new BroadcastReceiver.PendingResult(37,"test",b,1,true,false,t,8,42);
  src.mAssumeDelivered=true;
  var wire=new PendingResultData(src);
  Parcel p=new Parcel();wire.writeToParcel(p,0);
  var clone=PendingResultData.CREATOR.createFromParcel(p);
  assert clone.mBToken.equals(wire.mBToken);
  var rebuilt=clone.build();
  assert rebuilt.code==37 && rebuilt.token==t && rebuilt.extras==b && rebuilt.data.equals("test");
  assert rebuilt.flags==(shape==8?0:42) && BroadcastReceiver.PendingResult.shape==shape;
  assert rebuilt.mAssumeDelivered==(shape==12);
  assert !wire.toString().contains("test");
  System.out.println("PASS pending result roundtrip shape "+shape);
  assert PendingResultData.finishFiltered(37,"test",b,false,t,8,42);
  BroadcastReceiver.PendingResult.fail=true;
  assert !PendingResultData.finishFiltered(37,"test",b,false,t,8,42);
  assert BroadcastReceiver.PendingResult.finished==2;
  BroadcastReceiver.PendingResult.fail=false;
  System.out.println("PASS filtered acknowledgment never replayed shape "+shape);
  var server=new Run();
  String gms=server.mPms.pkg.packageName;
  for(int u=0;u<4;u++)server.onPackageInstalled(gms,u);
  Context ctx=BlackBoxCore.getContext();
  System.out.println("GMS host registrations for 4 installs, 2 filters: "+ctx.live.size());
  assert ctx.live.size()==2 && ctx.live.containsAll(server.mReceivers.get(gms));
  server.onPackageUninstalled(gms,false,1);assert ctx.live.size()==2;
  server.mPms.pkg.receivers.get(0).intents=List.of(new BPackage.ActivityIntentInfo());
  server.onPackageInstalled(gms,0);assert ctx.live.size()==1;
  server.onPackageUninstalled(gms,true,0);assert ctx.live.isEmpty();
  System.out.println("PASS GMS shared registration, profile removal, filter update and final unregister");
  server.sendBroadcast(wire);server.sendBroadcast(new PendingResultData(src));
  Message old=server.mHandler.pending.get(0);
  server.finishBroadcast(clone);server.finishBroadcast(clone);
  server.mHandler.handleMessage(old);
  assert server.mReceiversData.size()==1 && server.mHandler.pending.size()==1;
  Message other=server.mHandler.pending.get(0);
  server.mHandler.handleMessage(other);server.mHandler.handleMessage(other);
  assert server.mReceiversData.isEmpty() && BroadcastReceiver.PendingResult.finished==3;
  System.out.println("PASS completion, stale timeout, unrelated timeout and bounded map shape "+shape);
 }
}
"""
for shape in [8,9,11,12]:
    modern = ''
    if shape >= 11:
        modern = """PendingResult(int c,String d,Bundle e,int type,boolean ordered,boolean sticky,ASSUMED IBinder t,int user,int flags,int uid,String pkg){
          this(c,d,e,type,ordered,sticky,t,user,flags);assert uid==-1 && pkg==null;shape=SHAPE;SAVE
        }""".replace('ASSUMED','boolean assumed,' if shape==12 else '').replace('SHAPE',str(shape)).replace('SAVE','mAssumeDelivered=assumed;' if shape==12 else '')
    with tempfile.TemporaryDirectory() as d:
        Path(d,'Run.java').write_text(stub.replace('MODERN',modern).replace('TIMER',timer).replace('REGISTRATION',registration)+data)
        subprocess.run(['javac','Run.java'],cwd=d,check=True)
        subprocess.run(['java','-ea','Run',str(shape)],cwd=d,check=True,timeout=10)
