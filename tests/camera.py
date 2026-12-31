"""Compile production camera route and host activity against JVM test doubles. No device or real photo."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

root = Path(__file__).resolve().parents[1]
b = root/'Bcore/src/main/java/top/niunaijun/blackbox'
pkg = 'top.niunaijun.blackbox.'
providers = 'fake/service/context/providers/'
stubs = {
pkg+'core.system.notification.NotificationChecks':'''class NotificationChecks {
 public static void probeIdentityProvider(String value,String op){}
 public static void probeGservicesProvider(int op,int key,int result){throw new AssertionError();}
}''',
'android.content.ContentValues':'class ContentValues extends java.util.HashMap<String,Object> {}',
'android.os.IInterface':'interface IInterface {}',
'black.android.content.BRAttributionSource':'class BRAttributionSource {}',
pkg+'utils.compat.ContextCompat':'class ContextCompat {}',
pkg+'utils.Slog':'class Slog {public static void w(String t,String s){} public static void d(String t,String s){}}',
pkg+'fake.hook.ClassInvocationStub':'''abstract class ClassInvocationStub implements java.lang.reflect.InvocationHandler {
 protected abstract Object getWho();
 protected abstract void inject(Object base,Object proxy);
 protected abstract void onBindMethod();
 public abstract boolean isBadEnv();
 public void injectHook(){}
 public Object getProxyInvocation(){
   Object base=getWho();
   return java.lang.reflect.Proxy.newProxyInstance(base.getClass().getClassLoader(),base.getClass().getInterfaces(),this);
 }
}''',
'android.content.CaptureProvider':'''interface CaptureProvider extends android.os.IInterface {
 android.os.ParcelFileDescriptor openAssetFile(Object attribution,android.net.Uri uri,String mode,Object cancel);
 String openFile(String pkg,String tag,android.net.Uri uri,String mode,Object cancel);
 String openTypedAssetFile(Object attribution,android.net.Uri uri,String mime,android.os.Bundle options,Object cancel);
}''',
'android.content.PhotoFiles':'''class PhotoFiles implements CaptureProvider {
 public static final CaptureProvider proxy=(CaptureProvider)new top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub().wrapper(new PhotoFiles(),"host");
 public android.os.ParcelFileDescriptor openAssetFile(Object attribution,android.net.Uri uri,String mode,Object cancel) {
   if(!"rw".equals(mode)) {
     System.err.println("Provider rejected mode: "+mode);
     throw new IllegalArgumentException("invalid file mode");
   }
   Context.opened++;
   return Context.missingProvider?null:new android.os.ParcelFileDescriptor();
 }
 public String openFile(String pkg,String tag,android.net.Uri uri,String mode,Object cancel) {
   return pkg+"|"+tag+"|"+mode;
 }
 public String openTypedAssetFile(Object attribution,android.net.Uri uri,String mime,android.os.Bundle options,Object cancel) {
   return mime;
 }
}''',
'android.Manifest': 'class Manifest {public static class permission {public static String CAMERA="camera";}}',
'android.provider.MediaStore':'class MediaStore {public static String ACTION_IMAGE_CAPTURE="android.media.action.IMAGE_CAPTURE",EXTRA_OUTPUT="output";}',
'android.os.Build':'class Build {public static class VERSION {public static int SDK_INT=37;}}',
'android.os.IBinder':'interface IBinder {}',
'android.os.Looper':'class Looper {public static Looper getMainLooper(){return null;}}',
'android.os.Handler':'class Handler {public Handler(Looper l){} public void post(Runnable r){r.run();}}',
'android.os.Bundle':'''class Bundle extends java.util.HashMap<String,Object> {
 public void putBoolean(String k,boolean v){put(k,v);}public boolean getBoolean(String k){return Boolean.TRUE.equals(get(k));}
 public void putString(String k,String v){put(k,v);} public String getString(String k){return (String)get(k);}
 public void putBinder(String k,IBinder v){put(k,v);}public IBinder getBinder(String k){return (IBinder)get(k);}
 public void putInt(String k,int v){put(k,v);}public int getInt(String k){return (Integer)getOrDefault(k,0);}
}''',
'android.os.ParcelFileDescriptor':'''class ParcelFileDescriptor implements java.io.Closeable {
 public static final int MODE_READ_ONLY=1;
 public static java.io.ByteArrayOutputStream dest;
 public java.io.File f;public long getStatSize(){return f.length();}
 public static ParcelFileDescriptor open(java.io.File file,int mode){var p=new ParcelFileDescriptor();p.f=file;return p;}
 public Object getFileDescriptor(){return null;}public void close(){}
 public static class AutoCloseInputStream extends java.io.FileInputStream {public AutoCloseInputStream(ParcelFileDescriptor p)throws Exception{super(p.f);}}
 public static class AutoCloseOutputStream extends java.io.ByteArrayOutputStream {public AutoCloseOutputStream(ParcelFileDescriptor p){dest=this;}}
}''',
'android.system.StructStat':'class StructStat {public int st_mode=1,st_nlink=1,st_size;}',
'android.system.Os':'class Os {public static StructStat stat=new StructStat();public static StructStat fstat(Object fd){return stat;}public static void ftruncate(Object fd,int n){}}',
'android.system.OsConstants':'class OsConstants {public static boolean S_ISREG(int m){return m==1;}}',
'android.net.Uri':'''record Uri(String authority) {
 public String getPath(){return null;}
 public String getScheme(){return "content";} public String getAuthority(){return authority;}
 public String getUserInfo(){return null;} public String getFragment(){return null;}
}''',
'android.content.pm.PackageManager':'class PackageManager {public static final int PERMISSION_GRANTED=0;}',
'android.content.pm.ProviderInfo':'class ProviderInfo {public String authority="guest.images",packageName="com.facebook.aura";public boolean grantUriPermissions=true,exported;}',
'android.content.Context':'''class Context {
 public java.io.File getCacheDir(){return new java.io.File(".");}public String getPackageName(){return "host";}
 public Context getContentResolver(){return this;} public static int opened;public static boolean missingProvider;
 public android.os.ParcelFileDescriptor openFileDescriptor(android.net.Uri uri,String mode){
  assert uri.getAuthority().equals("guest.images") && mode.equals("rw");return PhotoFiles.proxy.openAssetFile(new Object(),uri,mode,null);}
}''',
'android.content.ClipData':'''class ClipData {
 public android.net.Uri uri; public int count=1; public int getItemCount(){return count;}
 public ClipData getItemAt(int x){return this;} public android.net.Uri getUri(){return uri;}
 public static ClipData newRawUri(String s,android.net.Uri u){ClipData c=new ClipData();c.uri=u;return c;}
}''',
'android.content.ActivityNotFoundException':'class ActivityNotFoundException extends RuntimeException {}',
'android.content.Intent':'''class Intent {
 public String action,component,pkg; public int flags; public ClipData clip;
 public android.os.Bundle e=new android.os.Bundle();
 public static final int FLAG_GRANT_READ_URI_PERMISSION=1,FLAG_GRANT_WRITE_URI_PERMISSION=2,FLAG_ACTIVITY_NO_ANIMATION=0x10000;
 public Intent(){}public Intent(String a){action=a;}public String getAction(){return action;}
 public String getComponent(){return component;} public String getPackage(){return pkg;}
 public Object getSelector(){return null;}public Object getData(){return null;} public String getType(){return null;}
 public Object getCategories(){return null;}public int getFlags(){return flags;}public void addFlags(int f){flags|=f;}
 public ClipData getClipData(){return clip;}public void setClipData(ClipData c){clip=c;}
 public Intent setClassName(String h,String c){assert h.equals("host");component=c;return this;}
 public Intent putExtras(android.os.Bundle b){e=b;return this;} public android.os.Bundle getExtras(){return e;}
 public boolean hasExtra(String k){return e.containsKey(k);}public Intent putExtra(String k,Object v){e.put(k,v);return this;}
 public Object getParcelableExtra(String k){return e.get(k);}public int getIntExtra(String k,int d){return e.getInt(k);}
}''',
'android.graphics.Bitmap':'''class Bitmap {
 public enum CompressFormat {JPEG}
 public boolean recycled,broken;public int width=48;
 public int getWidth(){return width;} public int getHeight(){return 48;} public boolean isRecycled(){return recycled;}
 public boolean compress(CompressFormat format,int quality,java.io.OutputStream out) throws java.io.IOException {
  assert format==CompressFormat.JPEG && quality==95;
  if(broken)return false;out.write(new byte[]{1,2,3});return true;
 }
}''',
'android.content.DialogInterface':'''interface DialogInterface {
 interface OnClickListener {void onClick(DialogInterface d,int which);}
 interface OnCancelListener {void onCancel(DialogInterface d);}
}''',
'android.app.AlertDialog':'''class AlertDialog implements android.content.DialogInterface {
 public static AlertDialog last; public OnClickListener yes,no; public OnCancelListener cancel;
 public boolean dismissed;
 public void dismiss(){dismissed=true;}
 public static class Builder {
  private final AlertDialog d=new AlertDialog();
  public Builder(Activity a){}
  public Builder setTitle(CharSequence title){return this;}
  public Builder setMessage(CharSequence msg){return this;}
  public Builder setNegativeButton(CharSequence label,OnClickListener l){d.no=l;return this;}
  public Builder setPositiveButton(CharSequence label,OnClickListener l){d.yes=l;return this;}
  public Builder setOnCancelListener(OnCancelListener l){d.cancel=l;return this;}
  public AlertDialog show(){return last=d;}
 }
}''',
'android.graphics.BitmapFactory':'''class BitmapFactory {
 public static class Options {public boolean inJustDecodeBounds;public int outWidth,outHeight;}
 public static boolean valid=true;
 public static void decodeFile(String f,Options o){assert o.inJustDecodeBounds;if(valid)o.outWidth=o.outHeight=16;}
}''',
'android.app.Activity':'''class Activity extends android.content.Context {
 public static final int RESULT_CANCELED=0,RESULT_OK=-1;
 public android.content.Intent intent,sent,reply;public int permission,requests,code,starts,revokes;
 public boolean missing;public volatile boolean finished;
 public static final int OVERRIDE_TRANSITION_OPEN=0,OVERRIDE_TRANSITION_CLOSE=1;
 public int noMotion,legacy;
 public void overrideActivityTransition(int kind,int enter,int exit) {
  assert android.os.Build.VERSION.SDK_INT>=34 && enter==0 && exit==0;
  assert !finished && starts==0 && requests==0 && (kind==0 || kind==1);
  assert (noMotion & (1<<kind))==0;
  noMotion |= 1<<kind;
 }
 public void overridePendingTransition(int enter,int exit) {
  assert android.os.Build.VERSION.SDK_INT<34 && enter==0 && exit==0 && finished;
  legacy++;
 }
 public void onCreate(android.os.Bundle state){}public void onDestroy(){}public void onSaveInstanceState(android.os.Bundle state){}
 public void onActivityResult(int r,int s,android.content.Intent i){}public Object getLastNonConfigurationInstance(){return null;}
 public Object onRetainNonConfigurationInstance(){return null;}
 public android.content.Intent getIntent(){return intent;} public int checkSelfPermission(String n){return permission;}
 public void requestPermissions(String[] p,int code){requests++;assert p.length==1 && code==20;}
 public void onRequestPermissionsResult(int code,String[] n,int[] r){}
 public void setResult(int r){code=r;}public void setResult(int r,android.content.Intent i){reply=i;code=r;}
 public void finish(){finished=true;} public boolean isFinishing(){return finished;}
 public void revokeUriPermission(android.net.Uri u,int flags){assert flags==3;revokes++;}
 public void startActivityForResult(android.content.Intent i,int r){
  assert r==21; starts++;if(missing)throw new android.content.ActivityNotFoundException();sent=i;}
}'''.replace('public void onCreate','protected void onCreate').replace('public void onDestroy','protected void onDestroy').replace('public void onSave','protected void onSave').replace('public void onActivityResult','protected void onActivityResult'),
pkg+'utils.compat.BuildCompat':'class BuildCompat {public static boolean isR(){return true;}}',
pkg+'BlackBoxCore':'class BlackBoxCore {public static int getHostUid(){return 1234;} public static String getHostPkg(){return "host";}}',
pkg+'app.BActivityThread':'''class BActivityThread {
 public static int user=1; public static String pkg="com.facebook.aura"; public static String getAppPackageName(){return pkg;}
 public static int getUserId(){return user;}public static android.content.Context getApplication(){return new android.content.Context();}
 public static android.content.pm.ProviderInfo p=new android.content.pm.ProviderInfo();
 public static java.util.List<android.content.pm.ProviderInfo> getProviders(){return java.util.List.of(p);}
}''',
pkg+'fake.provider.FileProvider':'''class FileProvider {
 public static java.io.File latest;
 public static android.net.Uri getUriForFile(Object ctx,String authority,java.io.File file){
  assert authority.equals("host.blackbox.FileProvider");latest=file;return new android.net.Uri(authority);}
}''',
pkg+'ICameraTarget':'''interface ICameraTarget {boolean save(android.os.ParcelFileDescriptor image);
 abstract class Stub implements ICameraTarget,android.os.IBinder {public static ICameraTarget asInterface(android.os.IBinder b){return (ICameraTarget)b;}}}''',
pkg+'ShareLaunch':'''class ShareLaunch {
 static int cameraOwner(){return 5;} static int cameraAttempt(){return 4;}
 enum Stage {'''+(b/'ShareLaunch.java').read_text().split('enum Stage {',1)[1].split('}',1)[0]+'''}
 static java.util.List<Stage> events=new java.util.ArrayList<>();static Stage last;static void record(Stage s,int p,int n){assert p==5&&n==4;events.add(s);last=s;}
}''',
}
with TemporaryDirectory() as tmp:
 t=Path(tmp)
 for k,body in stubs.items():
    prefix,name=k.rsplit('.',1)
    (t/(name+'.java')).write_text('package '+prefix+'; public '+body)
 sources=[b/(name+'.java') for name in ['CameraRoute','CameraCaptureActivity','CaptureCopy','utils/compat/StartActivityCompat',providers+'ContentProviderStub',providers+'BContentProvider','utils/AttributionSourceUtils']]
 subprocess.run(['javac','-sourcepath','','-d',t,*sources,*t.glob('*.java'),root/'tests/CameraTest.java'],cwd=t,check=True)
 subprocess.run(['java','-ea','-cp',t,pkg+'CameraTest'],cwd=t,check=True,timeout=20)
