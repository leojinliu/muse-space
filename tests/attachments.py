"""Compile the real picker, private provider, store and route against deterministic JVM stand-ins."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

root = Path(__file__).resolve().parents[1]
pkg = 'top.niunaijun.blackbox.'
b = root / 'Bcore/src/main/java/top/niunaijun/blackbox'
stubs = {
pkg+'BlackBoxCore': 'class BlackBoxCore { public static String getHostPkg(){return "host";} }',
pkg+'app.BActivityThread': 'class BActivityThread {public static String pkg="com.facebook.aura"; public static String getAppPackageName(){return pkg;}}',
pkg+'utils.compat.BuildCompat': 'class BuildCompat {public static boolean isR(){return true;}}',
'android.os.IBinder':'interface IBinder {boolean isBinderAlive();}',
'android.os.Binder':'''class Binder implements IBinder {
 public boolean live=true; public boolean isBinderAlive(){return live;}
 public static int pid=42,uid=100;public static int getCallingUid(){return uid;}public static int getCallingPid(){return pid;}
}''',
'android.os.Process':'class Process {public static int myPid(){return 42;} public static int myUid(){return 100;}}',
'android.os.Bundle':'''class Bundle extends java.util.HashMap<String,Object>{
 public void putBinder(String k,IBinder v){put(k,v);} public IBinder getBinder(String k){return (IBinder)get(k);}
 public void putInt(String k,int v){put(k,v);} public int getInt(String k){return (int)getOrDefault(k,0);}
 public void putBoolean(String k,boolean v){put(k,v);} public boolean getBoolean(String k){return (boolean)getOrDefault(k,false);}
 public void putString(String k,String v){put(k,v);} public String getString(String k,String d){return (String)getOrDefault(k,d);}
 public void putStringArray(String k,String[] v){put(k,v);} public String[] getStringArray(String k){return (String[])get(k);}
}''',
'android.os.Looper':'class Looper {public static Looper getMainLooper(){return null;}}',
'android.os.Handler':'''class Handler {
 public Handler(Looper l){} public void post(Runnable r){r.run();}
 public void postDelayed(Runnable r,long delay){assert delay>0;}
}''',
'android.os.SystemClock':'class SystemClock {public static long time=1;public static long elapsedRealtime(){return time;}}',
'android.os.ParcelFileDescriptor':'''record ParcelFileDescriptor(java.io.File file) {
 public static final int MODE_READ_ONLY=7;
 public static ParcelFileDescriptor open(java.io.File f,int m){assert m==7;return new ParcelFileDescriptor(f);}
}''',
'android.provider.MediaStore':'class MediaStore {public static final String EXTRA_OUTPUT="output";}',
'android.provider.OpenableColumns':'interface OpenableColumns {String DISPLAY_NAME="_display_name",SIZE="_size";}',
'android.net.Uri':'''record Uri(String getScheme,String getAuthority,String getLastPathSegment) {
 public String getUserInfo(){return getAuthority.contains("@")?"user":null;}
 public static class Builder {String s,a,p;public Builder scheme(String v){s=v;return this;}
 public Builder authority(String v){a=v;return this;}public Builder appendPath(String v){p=v;return this;}
 public Uri build(){return new Uri(s,a,p);}}
}''',
'android.content.ClipData':'''class ClipData {
 public record Item(android.net.Uri getUri){} java.util.List<Item> items=new java.util.ArrayList<>();
 public ClipData(String label,String[] types,Item i){items.add(i);} public int getItemCount(){return items.size();}
 public void addItem(Item i){items.add(i);} public Item getItemAt(int i){return items.get(i);}
}''',
'android.content.Intent':'''class Intent {
 public static final String ACTION_OPEN_DOCUMENT="open",ACTION_GET_CONTENT="get",ACTION_CHOOSER="chooser",
 EXTRA_INTENT="intent",EXTRA_MIME_TYPES="mimes",EXTRA_ALLOW_MULTIPLE="multi",EXTRA_LOCAL_ONLY="local",CATEGORY_OPENABLE="openable";
 public static final int FLAG_ACTIVITY_NEW_TASK=1,FLAG_ACTIVITY_FORWARD_RESULT=2,FLAG_ACTIVITY_NO_ANIMATION=4,FLAG_GRANT_READ_URI_PERMISSION=8;
 android.os.Bundle b=new android.os.Bundle();String action,type; public String component;int flags;ClipData clip;android.net.Uri data;
 public Intent(){} public Intent(String a){action=a;} public String getAction(){return action;}
 public Intent setClassName(String p,String c){component=c;return this;} public String getComponent(){return component;}
 public Object getSelector(){return null;}public String getPackage(){return null;} public int getFlags(){return flags;}
 public Intent addFlags(int v){flags|=v;return this;} public Intent addCategory(String c){return this;}
 public Intent putExtra(String k,Object v){b.put(k,v);return this;}public Intent putExtras(android.os.Bundle v){b.putAll(v);return this;}
 public android.os.Bundle getExtras(){return b;}public boolean hasExtra(String k){return b.containsKey(k);}
 public boolean getBooleanExtra(String k,boolean d){return (boolean)b.getOrDefault(k,d);}
 public String[] getStringArrayExtra(String k){return b.getStringArray(k);} public Intent getParcelableExtra(String k){return (Intent)b.get(k);}
 public Intent setType(String s){type=s;return this;} public String getType(){return type;}
 public Intent setDataAndType(android.net.Uri u,String s){data=u;type=s;return this;}public android.net.Uri getData(){return data;}
 public Intent setClipData(ClipData c){clip=c;return this;} public ClipData getClipData(){return clip;}
}''',
'android.database.Cursor': 'interface Cursor extends AutoCloseable {boolean moveToFirst();String getString(int i);void close();}',
'android.database.MatrixCursor':'''class MatrixCursor implements Cursor {
 public java.util.List<Object> row=new java.util.ArrayList<>();
 public class RowBuilder {public void add(Object v){row.add(v);}} public RowBuilder newRow(){return new RowBuilder();}
 public MatrixCursor(String[] columns,int n){}public boolean moveToFirst(){return true;}
 public String getString(int i){return (String)row.get(i);}public void close(){}
}''',
'android.content.ContentValues':'class ContentValues {}',
'android.content.pm.PackageManager':'class PackageManager {public static int PERMISSION_GRANTED=0;}',
'android.content.Context':'''class Context {
 public String getPackageName(){return "host";}public Context getApplicationContext(){return this;}
 public java.io.File getCacheDir(){return new java.io.File(".");}
 public ContentResolver getContentResolver(){return new ContentResolver();}
 public int checkUriPermission(android.net.Uri u,int p,int id,int flags){assert flags==8;return u.getAuthority().equals("denied")?-1:0;}
}''',
'android.content.ContentResolver':'''class ContentResolver {
 public static int opens;
 public android.database.Cursor query(android.net.Uri uri,String[] c,String s,String[] a,String o){
  var cursor=new android.database.MatrixCursor(c,1);cursor.newRow().add(uri.getLastPathSegment());return cursor;}
 public String getType(android.net.Uri u){return u.getLastPathSegment().endsWith("pdf")?"application/pdf":null;}
 public java.io.InputStream openInputStream(android.net.Uri u) throws java.io.IOException {
  opens++;if(u.getAuthority().equals("offline"))throw new java.io.IOException();
  return new java.io.ByteArrayInputStream(u.getLastPathSegment().getBytes()){
   public int read(byte[] b,int off,int n){return super.read(b,off,Math.min(n,2));}};
 }
}''',
'android.content.ContentProvider':'''abstract class ContentProvider {
 public Context getContext(){return new Context();}public abstract boolean onCreate();
 public abstract String getType(android.net.Uri u);
 public abstract android.database.Cursor query(android.net.Uri u,String[] c,String s,String[] a,String o);
 public abstract android.os.ParcelFileDescriptor openFile(android.net.Uri u,String mode)throws java.io.FileNotFoundException;
 public abstract int update(android.net.Uri u,ContentValues v,String s,String[] a);
 public abstract int delete(android.net.Uri u,String s,String[] a);
 public abstract android.net.Uri insert(android.net.Uri u,ContentValues v);
}''',
'android.widget.Toast':'''class Toast {public static int LENGTH_LONG=1;
 public static Toast makeText(android.content.Context c,String s,int n){return new Toast();} public void show(){}}''',
'android.app.Activity':'''class Activity extends android.content.Context {
 public static final int RESULT_CANCELED=0,RESULT_OK=-1;public android.content.Intent intent,launched,result;
 public int code,starts;public volatile boolean finished;public boolean rotating;public Object retained;
 public android.content.Intent getIntent(){return intent;} public void setResult(int c){code=c;}
 public void setResult(int c,android.content.Intent i){code=c;result=i;}
 public Object getLastNonConfigurationInstance(){return retained;}public Object onRetainNonConfigurationInstance(){return null;}
 public void startActivityForResult(android.content.Intent i,int r){assert r==1;launched=i;starts++;}
 public void finish(){finished=true;}public boolean isFinishing(){return finished;}public boolean isChangingConfigurations(){return rotating;}
 protected void onDestroy(){}protected void onCreate(android.os.Bundle s){}protected void onSaveInstanceState(android.os.Bundle s){}
 protected void onActivityResult(int q,int r,android.content.Intent i){}
}''',
}
with TemporaryDirectory() as tmp:
    t=Path(tmp)
    for k,body in stubs.items():
        prefix,name=k.rsplit('.',1)
        (t/(name+'.java')).write_text('package '+prefix+'; public '+body)
    sources=[*b.glob('Attachment*.java'),b/'utils/compat/StartActivityCompat.java',root/'tests/AttachmentTest.java']
    subprocess.run(['javac','-sourcepath','','-d',t,*sources,*t.glob('*.java')],cwd=t,check=True)
    subprocess.run(['java','-ea','-cp',t,pkg+'AttachmentTest'],cwd=t,check=True,timeout=20)
