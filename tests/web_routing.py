"""Exercise StartActivity through the actual instrumentation bridge. No live links.
By default run with local JDK stand-ins. --art DIR builds a device fixture against SDK 35.
"""
from pathlib import Path
from tempfile import TemporaryDirectory
import os, subprocess, sys
tests=Path(__file__).resolve().parent
base=tests/'share_launch.py'
env={'__file__':str(base)}
exec(base.read_text().split('test="""')[0],env)
b=env['b']
stubs=env['stubs']
art=sys.argv[1:2]==['--art']
prefix='top.niunaijun.blackbox.'
stubs.update({prefix+k:v for k,v in {
'AttachmentRoute':'''class AttachmentRoute {
 public static Object[] prepare(android.content.Intent i,Object[] args){return null;}
}''',
'CameraRoute':'''class CameraRoute {
 public static Object[] prepare(android.content.Intent i,Object[] args){throw new AssertionError();}
}''',
'BlackBoxCore':'''class BlackBoxCore {
 public static android.content.Context context;
 public static android.content.Context getContext(){return context;}
 public static String getHostPkg(){return "real.host";}
 public static int system,virtual,queries,virtualResult;
 public static android.content.pm.ResolveInfo handler;
 public static BlackBoxCore get(){return new BlackBoxCore();}
 public static BlackBoxCore getPackageManager(){return get();}
 public static BlackBoxCore getBPackageManager(){return get();}
 public static BlackBoxCore getBActivityManager(){return get();}
 public android.content.pm.ResolveInfo resolveActivity(android.content.Intent i,int flags,String type,int user){
  queries++;
  if(handler!=null && (flags & android.content.pm.PackageManager.GET_RESOLVED_FILTER)==0){
     android.content.pm.ResolveInfo result=new android.content.pm.ResolveInfo();
     result.activityInfo=handler.activityInfo;
     return result;
  }
  return handler;
 }
 public int startActivityAms(Object... args){virtual++;return virtualResult;}
 public int startActivities(Object... args){throw new AssertionError();}
 public android.content.pm.PackageInfo getPackageArchiveInfo(Object... a){return null;}
 public boolean requestInstallPackage(Object... a){return false;}
 public void onActivityResumed(Object... a){} public void onActivityDestroyed(Object... a){}
 public void onFinishActivity(Object... a){} public Object getCallingPackage(Object... a){return null;}
 public Object getCallingActivity(Object... a){return null;}
}''',
'app.BActivityThread':'''class BActivityThread {
 public static String pkg="com.facebook.aura"; public static String getAppPackageName(){return pkg;}
 public static int getUserId(){return 1;} public static Object getApplication(){return null;}
}''',
'SpaceTrace':'class SpaceTrace {public static void event(Object... a){}}',
'fake.delegate.SpaceIntentProbe':'class SpaceIntentProbe {public static void sending(Object i){}}',
'fake.hook.ProxyMethod':'@interface ProxyMethod {String value();}',
'fake.hook.MethodHook':'abstract class MethodHook {protected abstract Object hook(Object w,java.lang.reflect.Method m,Object[] a)throws Throwable;}',
'fake.provider.FileProviderHandler':'''class FileProviderHandler {
 public static java.io.File convertFile(Object a,Object b){return null;}
 public static android.net.Uri convertFileUri(Object a,Object b){return null;}
}''',
'utils.Slog':'class Slog {public static void w(Object... a){}}',
'utils.MethodParameterUtils':'class MethodParameterUtils {public static void replaceFirstAppPkg(Object[] a){a[1]="real.host";}}',
'utils.ComponentUtils':'class ComponentUtils {public static boolean isRequestInstall(Object i){return false;}public static boolean isSelf(Object i){return false;}}',
'utils.compat.BuildCompat':'class BuildCompat {public static boolean isR(){return true;}}',
}.items()})
if art:
 stubs={k:v for k,v in stubs.items() if not k.startswith('android.')}
else:
 stubs.update({
 'android.net.Uri':'class Uri {String s; public static Uri parse(String s){Uri u=new Uri();u.s=s;return u;} public String toString(){return s;}}',
 'android.os.Bundle':'class Bundle{}','android.os.IBinder':'interface IBinder{}',
 'android.content.ComponentName':'class ComponentName{public ComponentName(String p,String c){}}',
 'android.content.pm.PackageInfo':'class PackageInfo{public String packageName;}',
 'android.content.pm.PackageManager':'class PackageManager{public static final int GET_META_DATA=128,GET_RESOLVED_FILTER=64;}',
 'android.content.pm.ActivityInfo':'class ActivityInfo{public String packageName,name;}',
 'android.content.pm.ResolveInfo':'class ResolveInfo{public ActivityInfo activityInfo;public android.content.IntentFilter filter;}',
 'android.content.IntentFilter':'''class IntentFilter{
  String host; public IntentFilter(String s){} public void addDataScheme(String s){}
  public void addDataAuthority(String s,String port){host=s;}
  public int countDataAuthorities(){return host==null?0:1;}
  public int countDataPaths(){return 0;} public int countDataSchemeSpecificParts(){return 0;}
  public boolean hasDataScheme(String scheme){return true;}
  public AuthorityEntry getDataAuthority(int i){return new AuthorityEntry(host);}
  public static class AuthorityEntry{String h;AuthorityEntry(String s){h=s;}public String getHost(){return h;}public int getPort(){return -1;}}
 }'''})
 stubs['android.content.Intent']=stubs['android.content.Intent'][:-1].replace('action=x.action;', 'action=x.action;data=x.data;cats=x.cats;')+'''
 public static final String CATEGORY_BROWSABLE="android.intent.category.BROWSABLE",CATEGORY_DEFAULT="android.intent.category.DEFAULT";
 public static final int FLAG_ACTIVITY_NEW_TASK=0x10000000, FLAG_ACTIVITY_CLEAR_TOP=0x04000000,
 FLAG_ACTIVITY_SINGLE_TOP=0x20000000, FLAG_ACTIVITY_NEW_DOCUMENT=0x00080000,
 FLAG_ACTIVITY_NO_HISTORY=0x40000000, FLAG_ACTIVITY_NO_ANIMATION=0x00010000, FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS=0x00800000,
 FLAG_ACTIVITY_REQUIRE_NON_BROWSER=0x400, FLAG_ACTIVITY_REQUIRE_DEFAULT=0x200;
 java.util.Set<String> cats;public java.util.Set<String> getCategories(){return cats;}
 public String getIdentifier(){return null;}
 public Intent addCategory(String c){cats=java.util.Set.of(c);return this;}
 public Intent(String a,android.net.Uri u){action=a;data=u.toString();}
 public Intent setData(android.net.Uri uri){data=uri.toString();return this;}
 public Intent setComponent(ComponentName c){component="test";return this;}
 public Intent setPackage(String s){pkg=s;return this;}
 public Intent addFlags(int f){flags|=f;return this;}
 public Intent putExtra(String k,String v){extras.put(k,v);return this;}
 public void setExtrasClassLoader(ClassLoader c){}
}'''
with TemporaryDirectory() as td:
 t=Path(td)
 for name,body in stubs.items():
    package,cls=name.rsplit('.',1)
    (t/(cls+'.java')).write_text('package '+package+'; public '+body)
 src=[b/'ShareLaunch.java',b/'TextChooser.java',b/'utils/Reflector.java',b/'fake/service/ActivityManagerCommonProxy.java',b/'utils/compat/StartActivityCompat.java',tests/'WebRoutingTest.java',*t.glob('*.java')]
 if (b/'WebRoute.java').exists():src.append(b/'WebRoute.java')
 if art:
    sdk=Path(os.environ['ANDROID_HOME'])
    jar=sdk/'platforms/android-35/android.jar'
    out=Path(sys.argv[2]).resolve()
    out.mkdir(exist_ok=True,parents=True)
    subprocess.run(['javac','--release','17','-cp',jar,'-d',t,*src],check=True)
    subprocess.run([sdk/'build-tools/35.0.0/d8','--min-api','34','--lib',jar,'--output',out,*t.rglob('*.class')],check=True)
 else:
    subprocess.run(['javac','-sourcepath','','-d',t,*src],cwd=t,check=True)
    subprocess.run(['java','-ea','-cp',t,prefix+'fake.service.WebRoutingTest'],cwd=t,check=True,timeout=20)
