"""Run the actual release DiagnosticSync bytecode with a simulated document provider and scheduler."""
from pathlib import Path
import tempfile, subprocess, os, sys
from kotlin_harness import compile_kotlin
root = Path(__file__).resolve().parents[1]
classes = root / "app/build/tmp/kotlin-classes/release"
cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home()/"tools/gradle-cache"))
stdlib = sorted((cache/"caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib").glob("*/*/kotlin-stdlib-[0-9]*.jar"))[-1]
host = "top.niunaijun.blackboxa.view.main."
fixtures = {
"android.os.Bundle":"public class Bundle {}",
"android.os.CancellationSignal":"public class CancellationSignal {}",
"android.net.Uri": """public record Uri(String value) {
 public static Uri parse(String value){return new Uri(value);}
 public String getAuthority(){return java.net.URI.create(value).getAuthority();}
 public String getScheme(){return value.split(":")[0];}
 public String toString(){return value;}
}""",
"android.provider.DocumentsContract": """public class DocumentsContract {
 public static boolean isDocumentUri(Context c, Uri uri){return uri.value().contains("/document/");}
}""",
"android.content.UriPermission": """public record UriPermission(Uri uri){
 public Uri getUri(){return uri;}
 public static boolean read;
 public boolean isReadPermission(){return read;}
 public boolean isWritePermission(){return true;}
}""",
"android.content.ComponentName": "public record ComponentName(Context ctx, Class<?> type){}",
"android.content.ContentResolver": """public class ContentResolver {
 public List<UriPermission> grants=new ArrayList<>();
 public int writes, opens, reads, refreshes;
 public boolean rejectWt;
 public boolean refresh(Uri uri,android.os.Bundle a,android.os.CancellationSignal b){refreshes++;return false;}
 public boolean noRead, stale, trailing, readFailure, fallback;
 public String lastMode;
 public int slow;
 public InputStream openInputStream(Uri uri) throws IOException {
   assert UriPermission.read && grants.contains(new UriPermission(uri));reads++;
   if(readFailure)throw new IOException("SECRET");
   if(stale || slow-->0)return new ByteArrayInputStream("OLD".getBytes());
   byte[] data=output.toByteArray();
   return new ByteArrayInputStream(trailing?Arrays.copyOf(data,data.length+3):data);
 }
 public boolean missing, denied, shortWrite, failOnce, unsupported;

 public boolean offline, refuse;
 public ByteArrayOutputStream output;
 public List<UriPermission> getPersistedUriPermissions(){return grants;}
 public void takePersistableUriPermission(Uri uri,int mode){
   if(mode==1){if(noRead)throw new SecurityException();UriPermission.read=true;return;}
   assert mode==2;
   if(!refuse && grants.isEmpty())grants.add(new UriPermission(uri));
 }
 public void releasePersistableUriPermission(Uri uri,int mode){
   assert mode==2||mode==3;
   if(mode==3)UriPermission.read=false;
   grants.remove(new UriPermission(uri));
 }
 public OutputStream openOutputStream(Uri uri,String mode) throws IOException {
   assert grants.contains(new UriPermission(uri)) && (mode.equals("wt")||mode.equals("rwt"));
   lastMode=mode;
   if(rejectWt && mode.equals("wt"))throw new UnsupportedOperationException();
   if(fallback && mode.equals("rwt"))throw new IllegalArgumentException();
   opens++;
   if(denied)throw new SecurityException("SECRET");
   if(missing)throw new FileNotFoundException("SECRET");
   if(unsupported)throw new UnsupportedOperationException("SECRET");
   if(failOnce){failOnce=false;return null;}
   if(offline)throw new IOException("SECRET");
   if(shortWrite)return new OutputStream(){
     public void write(int b)throws IOException{throw new IOException("SECRET");}
   };
   writes++;
   return output=new ByteArrayOutputStream();
 }
}""",
"android.content.Context": """public class Context {
 public static final int MODE_PRIVATE=0;
 public SharedPreferences prefs=new TestPreferences();
 public SharedPreferences getSharedPreferences(String name,int mode){assert name.equals("diagnostics-nas")&&mode==0;return prefs;}
 public Context getApplicationContext(){return this;}
 public ContentResolver resolver=new ContentResolver();
 public JobScheduler scheduler=new JobScheduler();
 public ContentResolver getContentResolver(){return resolver;}
 public String getPackageName(){return "host";}
 public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
 public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter){if(unavailable) throw new SecurityException(\"SECRET\"); return new Intent();}
 public File getNoBackupFilesDir(){return new File(".");}
 public boolean unavailable;
 public <T>T getSystemService(Class<T> type){
   if(type==JobScheduler.class)return type.cast(scheduler);
   if(unavailable)throw new SecurityException("SECRET");
   if(type==android.app.ActivityManager.class)return type.cast(new android.app.ActivityManager());
   if(type==android.os.PowerManager.class)return type.cast(new android.os.PowerManager());
   if(type==android.net.ConnectivityManager.class)return type.cast(new android.net.ConnectivityManager());
   return null;
 }
}""",
"android.content.SharedPreferences": """public interface SharedPreferences {
 String getString(String key,String fallback);
 Editor edit();
 interface Editor { Editor putString(String key,String value); boolean commit(); }
}""",
"android.content.TestPreferences": """public class TestPreferences implements SharedPreferences {
 public Map<String,String> values=new HashMap<>();
 public String getString(String key,String fallback){return values.getOrDefault(key,fallback);}
 public Editor edit(){return new Editor();}
 public class Editor implements SharedPreferences.Editor {
  public Editor putString(String key,String value){values.put(key,value);return this;}
  public boolean commit(){return true;}
 }
}""",
"androidx.annotation.RequiresApi": "public @interface RequiresApi { int value(); }",
"top.niunaijun.blackboxa.BuildConfig": "public class BuildConfig { public static final String VERSION_NAME=\"1.9.19\"; public static final int VERSION_CODE=599; }",
"android.content.Intent":"public class Intent {public static final String ACTION_BATTERY_CHANGED=\"battery\"; public int getIntExtra(String key,int fallback){return key.equals(\"level\")?50:key.equals(\"scale\")?100:2;}}",
"android.content.BroadcastReceiver":"public abstract class BroadcastReceiver {}",
"android.content.IntentFilter":"public class IntentFilter {public IntentFilter(String action){}}",
"android.os.BatteryManager":"public class BatteryManager {public static final String EXTRA_LEVEL=\"level\", EXTRA_SCALE=\"scale\", EXTRA_STATUS=\"status\"; public static final int BATTERY_STATUS_CHARGING=2, BATTERY_STATUS_FULL=5, BATTERY_STATUS_DISCHARGING=3, BATTERY_STATUS_NOT_CHARGING=4;}",
"android.content.pm.PackageInfo":"public class PackageInfo {public long lastUpdateTime=10000;}",
"android.content.pm.PackageManager":"""public class PackageManager {
 public PackageInfo getPackageInfo(String name,int flags){assert name.equals("host");return new PackageInfo();}
}""",
"android.app.ApplicationExitInfo":"""public record ApplicationExitInfo(String getProcessName,long getTimestamp,int getReason,int getStatus) {
 public static Map<Long,String> tags=new HashMap<>();
 public static int uid=42;
 public int getRealUid(){return uid;}
 public int getImportance(){return 100;}
 public byte[] getProcessStateSummary(){
  String tag=tags.get(getTimestamp);
  return tag==null?null:tag.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
 }
 public String getDescription(){
  if(getReason!=6)throw new AssertionError("non-ANR description");
  if(getTimestamp==51000)return "ANR in SECRET\\nReason: Broadcast of Intent { SECRET }";
  return getTimestamp==50000 ? "Input dispatching timed out (SECRET)" : "SECRET";
 }
 public int getPid(){return 77;}
 public static String sample="";
 public static int reads;
 public InputStream getTraceInputStream(){
  reads++;
  if(getTimestamp<51000 || uid!=42 || getReason!=6)throw new AssertionError("wrong trace");
  return new ByteArrayInputStream(sample.getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
}""",
"android.app.ActivityManager":"""public class ActivityManager {
 public boolean isBackgroundRestricted(){return true;}
 public static List<ApplicationExitInfo> rows=new ArrayList<>();
 public List<ApplicationExitInfo> getHistoricalProcessExitReasons(String pkg,int pid,int n){
  assert pkg.equals("host") && pid==0 && n==64;
  return rows;
 }
}""",
"android.os.PowerManager":"public class PowerManager {public boolean isDeviceIdleMode(){return false;} public boolean isPowerSaveMode(){return true;} public boolean isInteractive(){return true;} public boolean isIgnoringBatteryOptimizations(String p){return false;}}",
"android.net.ConnectivityManager":"public class ConnectivityManager {public static int state=3; public int getRestrictBackgroundStatus(){return state;}}",
"android.app.job.JobService":"public class JobService extends Context {}",
"android.app.job.JobParameters":"public class JobParameters {}",
"android.app.job.JobInfo":"""public class JobInfo {
 public static class Builder {
   long interval;boolean persisted;
   public Builder(int id,ComponentName n){assert id==1 && n.type().getSimpleName().equals("DiagnosticJob");}
   public Builder setPeriodic(long period){interval=period;return this;}
   public Builder setPersisted(boolean value){persisted=value;return this;}
   public JobInfo build(){assert persisted && interval==900000;return new JobInfo();}
 }
}""",
"android.app.job.JobScheduler":"""public class JobScheduler {
 public JobInfo pending;
 public boolean reject;
 public JobScheduler forNamespace(String name){assert name.equals("muse-diagnostics");return this;}
 public JobInfo getPendingJob(int id){assert id==1;return pending;}
 public int schedule(JobInfo job){if(reject)return 0;pending=job;return 1;}
 public void cancel(int id){assert id==1;pending=null;}
}""",
"android.util.AtomicFile":"""public record AtomicFile(File file){
 public FileInputStream openRead() throws IOException{return new FileInputStream(file);}
 public FileOutputStream startWrite() throws IOException{return new FileOutputStream(file);}
 public void finishWrite(FileOutputStream out)throws IOException{out.close();}
 public void failWrite(FileOutputStream out)throws IOException{out.close();delete();}
 public void delete(){file.delete();}
}""",
"android.os.Process":"public class Process {public static int myUid(){return 42;}}",
"android.os.Build":"public class Build { public static class VERSION{public static int SDK_INT=34;} }",
"androidx.core.app.NotificationManagerCompat":"""public class NotificationManagerCompat {
 public static NotificationManagerCompat from(Context ctx){return new NotificationManagerCompat();}
 public boolean areNotificationsEnabled(){return true;}
}""",
"top.niunaijun.blackboxa.app.AppManager":"""public class AppManager {
 public static BlackBoxLoader getMBlackBoxLoader(){return new BlackBoxLoader();}
}""",
host+"BlackBoxLoader":"public class BlackBoxLoader {public boolean daemonEnable(){return false;}}",
host+"SpaceSessions":"""public class SpaceSessions {
 public static final SpaceSessions INSTANCE=new SpaceSessions();
 public String events="task_missing";
 public String reportForHelp(){return events;}
}""",
"top.niunaijun.blackbox.core.system.notification.NotificationChecks":"""public class NotificationChecks {
 public static final int PRESENCE_CANDIDATE_MAX_BYTES=128000;
 public static String checkinProbeCounters(Context c){return "";}
 public static class Registration {public static String report(Context c,long since){return since>0?"reset_ok":"initial";}}
 public static String diagnostics(Context c){return "resume_bound\\nLast app request (any profile) 2026-01-01T00:00:00.000Z\\n2026-01-01T00:00:00Z  old_push";}
}""",
"top.niunaijun.blackbox.ShareLaunch":"""public class ShareLaunch {
 public static String diagnostics(Context c){return "chooser_request\\n2026-01-01T00:00:00Z  old_share";}
}""",
host+"TestSync":"""public class TestSync {
 static DiagnosticSync sync=DiagnosticSync.INSTANCE;
 static Context ctx=new Context();
 static Uri uri=Uri.parse("content://private/document/SECRET");
 static void refused(Uri dest){
   try{sync.enable(ctx,dest);throw new AssertionError();}catch(Exception expected){}
 }
 static int httpStatus=201, puts;
 static byte[] nasBytes;
 static String reloadDelivery(){
   try {
     var field=DiagnosticSync.class.getDeclaredField("latestDelivery");
     field.setAccessible(true);field.set(null,null);
     return sync.deliveryMessage(ctx);
   } catch(ReflectiveOperationException e){throw new AssertionError(e);}
 }
 static class NasConnection extends java.net.HttpURLConnection {
   ByteArrayOutputStream body=new ByteArrayOutputStream();
   NasConnection(java.net.URL url){super(url);}
   public void connect(){}
   public boolean usingProxy(){return false;}
   public void disconnect(){}
   public OutputStream getOutputStream(){
     puts++;
     assert url.getHost().equals("workspace.nobaddays.eu.cc");
     assert url.getPath().equals("/v1/file");
     assert java.net.URLDecoder.decode(url.getQuery(),java.nio.charset.StandardCharsets.UTF_8)
         .matches("path=shared/tasks/diag/diag-[0-9]+-[a-f0-9-]+[.]txt");
     assert getRequestMethod().equals("PUT") && !getInstanceFollowRedirects();
     assert getConnectTimeout()==10000 && getReadTimeout()==15000;
     assert getRequestProperty("User-Agent").equals("MuseSpace/1.9.19");
     assert getRequestProperty("CF-Access-Client-Id").equals("TEST_ID_1912");
     assert getRequestProperty("CF-Access-Client-Secret").equals("TEST_SECRET_1912");
     assert getRequestProperty("Authorization").equals("Bearer TEST_KEY_1912");
     return body;
   }
   public int getResponseCode() throws IOException {
     nasBytes=body.toByteArray();
     if(httpStatus==0)throw new java.net.SocketTimeoutException("TEST_SECRET_1912");
     if(httpStatus==-1)throw new javax.net.ssl.SSLException("TEST_SECRET_1912");
     if(httpStatus==-2)throw new IOException("TEST_SECRET_1912");
     return httpStatus;
   }
   public InputStream getInputStream(){throw new AssertionError("must not read auth response body");}
   public InputStream getErrorStream(){throw new AssertionError("must not read error response body");}
 }
 public static void main(String[] args){
   java.net.URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new java.net.URLStreamHandler(){
     protected java.net.URLConnection openConnection(java.net.URL url){return new NasConnection(url);}
   } : null);
   var cr=ctx.resolver;
   sync.update(ctx,()->false);
   assert !sync.updateNow(ctx);
   assert !sync.enabled(ctx) && cr.writes==0 && ctx.scheduler.pending==null;
   refused(Uri.parse("file:///document/SECRET"));
   refused(Uri.parse("content://private/tree/SECRET"));
   cr.refuse=true;refused(uri);cr.refuse=false;
   assert !sync.enabled(ctx) && cr.writes==0 && cr.grants.isEmpty();
   System.out.println("PASS default off, document scope and grant required");
   sync.enable(ctx,uri);
   var first=cr.output.toString();
   assert first.contains("UTC · setup") && first.contains("Previous file write unknown"):first;
   assert first.contains("task_missing") && first.contains("resume_bound") && first.contains("System on") && first.contains("Daemon setting off") && !first.contains("SECRET"):first;
   assert first.contains("Host at export · background restricted on · device idle off · power save mode on · interactive on · battery 50% · charging on · battery optimization exempt off · data saver restricted"):first;
   assert first.contains("No matching exit records"):first;
   var exits=android.app.ActivityManager.rows;
   String j="J123456789abcdef0P12";
   String prev="J123456789abcdef1P12";
   var tags=android.app.ApplicationExitInfo.tags;
   tags.put(50000L,"MS15/1/muse_main/abcdef/"+j+"/12000");
   tags.put(50001L,"MS15/1/gms_persistent/abcdef/"+prev+"/50001");
   tags.put(50002L,"MS15/2/muse_main/abcdef/"+j+"/12000"); // wrong slot
   tags.put(50003L,"MS15/1/muse_main/abcdef/"+j+"/50004"); // future
   tags.put(50004L,"MS15/1/muse_main/abcdef/"+j+"/11000 SECRET");
   tags.put(50005L,"MS15/1/muse_main/abcdef/"+j+"/9999"); // pre-update
   tags.put(50006L,"SECRET".repeat(50));
   for(long t=50000;t<=50007;t++)exits.add(new android.app.ApplicationExitInfo("host:p1",t,6,0));
   String old=SpaceSessions.INSTANCE.events;
   SpaceSessions.INSTANCE.events="Earlier process\\n1970-01-01T00:00:48Z  F1 S1 death_visible "+prev+
    "\\nCurrent process\\n1970-01-01T00:00:19Z  F1 S3 back_parked T3 "+j+
    "\\n1970-01-01T00:00:49Z  F1 S1 death_visible T1 +99ms "+j+
    "\\n1970-01-01T00:00:50Z  F1 S2 death_background T2 "+j+
    "\\n1970-01-01T00:00:50.315Z  F1 S1 death_home_hint T1 "+j+
    "\\n1970-01-01T00:00:51Z  F1 S4 back_yielded T4 "+prev;
   String linked=sync.report(ctx).split("Shortcuts ·")[0];
   assert linked.contains("owner=muse_main profile=abcdef "+j+" space30=cur/F1/S1/death_visible@-1000ms,cur/F1/S2/death_background@0ms,cur/F1/S1/death_home_hint@315ms"):linked;
   assert linked.contains("owner=gms_persistent profile=abcdef "+prev+" anr=unknown"):linked;
   assert linked.contains("anr=input state=foreground") && !linked.contains("SECRET") && !linked.contains("host:p1"):linked;
   assert !linked.contains("prev/") && !linked.contains("back_parked") && !linked.contains("back_yielded"):linked;
   assert linked.lines().filter(line->line.contains("owner=unknown")).count()==6:linked;
   android.app.ApplicationExitInfo.uid=43;
   assert !sync.report(ctx).contains("owner=muse_main");
   android.app.ApplicationExitInfo.uid=42;
   assert android.app.ApplicationExitInfo.reads==0;
   tags.clear(); exits.clear();
   tags.put(51000L,"MS15/1/gms_main/abcdef/"+j+"/12000");
   exits.add(new android.app.ApplicationExitInfo("host:p1",51000L,6,0));
   String head="----- pid 77 at SECRET -----\\nCmd line: host:p1\\n\\"main\\" prio=5 tid=1 Native\\n";
   String frames="  at android.os.BinderProxy.transactNative(Native method)\\n"+
     "  at android.app.LoadedApk$ReceiverDispatcher$Args.run(SECRET)\\n";
   android.app.ApplicationExitInfo.sample=head+frames;
   String detail=sync.report(ctx);
   assert detail.contains("anr=broadcast state=foreground main_sample=binder main_path=receiver"):detail;
   assert !detail.contains("SECRET") && !detail.contains("host:p1") && !detail.contains("BinderProxy");
   for(String bad:List.of(head.replace("77","78"),head.replace("host:p1","host:p2"),
       head.replace("tid=1","tid=11"),head.replace("main","worker"),"x".repeat(65536)+head)){
       android.app.ApplicationExitInfo.sample=bad+frames;
       assert sync.report(ctx).contains("main_sample=unavailable");
   }
   android.app.ApplicationExitInfo.sample=head+"  - waiting to lock SECRET\\n"+
      "  at android.app.ActivityThread.handleBindService(SECRET)\\n\\"worker\\" tid=3\\n"+frames;
   assert sync.report(ctx).contains("main_sample=monitor main_path=service");
   int reads=android.app.ApplicationExitInfo.reads;
   android.app.ApplicationExitInfo.uid=43;
   assert !sync.report(ctx).contains("main_sample=") && android.app.ApplicationExitInfo.reads==reads;
   android.app.ApplicationExitInfo.uid=42;
   for(int i=1;i<=11;i++){
     tags.put(51000L+i,tags.get(51000L));
     exits.add(new android.app.ApplicationExitInfo("host:p1",51000L+i,6,0));
   }
   String batch=sync.report(ctx);
   assert batch.lines().filter(line->line.contains(" main_sample=")).count()==8;
   assert android.app.ApplicationExitInfo.reads-reads<=8;
   System.out.println("PASS 1.9.17 GMS main ANR attribution, bounded sample, isolated threads, privacy and burst cap");
   tags.clear(); exits.clear(); SpaceSessions.INSTANCE.events=old;
   System.out.println("PASS 1.9.17 same slot, epoch isolation, two Spaces, +/-30s, unknowns, ANR type and privacy");
   exits.add(new android.app.ApplicationExitInfo("host",10000,4,0));
   exits.add(new android.app.ApplicationExitInfo("host",10001,4,0));
   exits.add(new android.app.ApplicationExitInfo("host:black",10002,6,0));
   exits.add(new android.app.ApplicationExitInfo("host:p13",10003,5,0));
   exits.add(new android.app.ApplicationExitInfo("host:p1",10004,6,0));
   exits.add(new android.app.ApplicationExitInfo("host:p1",10005,4,0));
   exits.add(new android.app.ApplicationExitInfo("host:p1",10006,2,11));
   exits.add(new android.app.ApplicationExitInfo("host:p1",10007,3,0));
   exits.add(new android.app.ApplicationExitInfo("host:p1",10008,999,0));
   exits.add(new android.app.ApplicationExitInfo("host:p1SECRET",10009,6,0));
   exits.add(new android.app.ApplicationExitInfo("SECRET",10010,6,0));
   exits.add(new android.app.ApplicationExitInfo("host",Long.MAX_VALUE,6,0));
   String history=sync.report(ctx);
   assert history.contains("10.001Z  host exit_crash") && history.contains("host_service exit_anr"):history;
   assert history.contains("guest_slot exit_native") && history.contains("guest_slot exit_anr") &&
          history.contains("guest_slot exit_crash") && history.contains("guest_slot exit_signal_segv") &&
          history.contains("guest_slot exit_memory") && history.contains("guest_slot exit_other"):history;
   assert !history.contains("10Z  host") && !history.contains("10.009Z") && !history.contains("10.010Z") &&
          !history.contains("host exit_anr") && !history.contains("SECRET") && !history.contains("host:p"):history;
   for(int i=0;i<50;i++)exits.add(new android.app.ApplicationExitInfo("host:p0",12000+i,1,0));
   String burst=sync.report(ctx);
   assert burst.contains("exit list shortened") && burst.contains("guest_slot exit_native") &&
          burst.contains("host exit_crash") && burst.contains("12.049Z  guest_slot exit_self"):burst;
   assert burst.lines().filter(line->line.contains("  guest_slot exit_")).count()==14:burst;
   System.out.println("PASS bounded OS exit reasons, host, service, guest slots, update cutoff, privacy and burst retention");
   ctx.unavailable=true;
   String missing=sync.report(ctx);
   assert missing.contains("Exit history unavailable"):missing;
   assert missing.contains("background restricted unknown · device idle unknown · power save mode unknown · interactive unknown · battery unknown · charging unknown · battery optimization exempt unknown · data saver unknown")&&!missing.contains("SECRET");
   ctx.unavailable=false;
   android.net.ConnectivityManager.state=2;assert sync.report(ctx).contains("data saver exempt");
   android.net.ConnectivityManager.state=1;assert sync.report(ctx).contains("data saver off");
   System.out.println("PASS host limits at export, exempt and unavailable states, no exception contents");
   assert sync.status(ctx).contains("Auto export on") && cr.writes==1;
   refused(Uri.parse("content://private/document/OTHER"));
   assert cr.grants.size()==1;
   System.out.println("PASS initial report, private URI omitted, single destination and persistent 15 min job");
   SpaceSessions.INSTANCE.events="verified";
   sync.update(ctx,()->true);
   assert cr.writes==1;
   assert sync.update(ctx,()->false) && cr.writes==1;
   assert new File("diagnostics-last-write").setLastModified(System.currentTimeMillis()-61000);
   cr.offline=true;sync.update(ctx,()->false);
   assert sync.status(ctx).contains("provider is unavailable") && cr.writes==1;
   cr.offline=false;sync.update(ctx,()->false);
   assert cr.writes==2 && cr.output.toString().contains("verified") && !cr.output.toString().contains("task_missing");
   assert sync.status(ctx).contains("Auto export on");
   assert cr.output.toString().contains("UTC · scheduled");
   assert !cr.output.toString().contains("Previous file write unknown");
   System.out.println("PASS cancelled tick, provider error then successful overwrite");
   SpaceSessions.INSTANCE.events="界".repeat(80000);
   assert sync.updateNow(ctx) && cr.writes==3 && cr.output.size()<=192*1024;
   assert cr.output.toString().contains("diagnostics truncated to fit export limit");
   assert !sync.report(ctx).contains("too_large");
   SpaceSessions.INSTANCE.events="page_check"+"x".repeat(32000);
   assert sync.updateNow(ctx) && cr.output.toString().contains("UTC · manual");
   assert cr.output.size()>32000;
   System.out.println("PASS expanded diagnostic export and UTF-8 byte limit");
   assert cr.output.toString().contains("chooser_request");
   assert cr.output.toString().contains("page_check") && !cr.output.toString().contains("SECRET");
   assert sync.report(ctx).contains("UTC · preview") && cr.writes==4;
   System.out.println("PASS manual update, generated time, previous write marker and size bound");
   sync.disable(ctx);sync.update(ctx,()->false);
   assert cr.grants.isEmpty() && !sync.enabled(ctx) && cr.writes==4 && ctx.scheduler.pending==null;
   System.out.println("PASS stop releases write grant, cancels job and prevents stale tick");
   sync.enable(ctx,uri);cr.grants.clear();sync.update(ctx,()->false);
   assert !sync.updateNow(ctx);
   assert cr.writes==5 && sync.status(ctx).contains("Auto export needs setup");
   assert sync.manual(ctx)==DiagnosticSync.Issue.permission;
   assert sync.report(ctx).contains("Last export error permission") && !sync.report(ctx).contains("SECRET");
   System.out.println("PASS revoked access prevents writes");
   assert sync.reconnect(ctx,Uri.parse("content://private/document/OTHER"))==DiagnosticSync.Issue.wrong_file;
   assert cr.grants.isEmpty() && cr.writes==5;
   ctx.scheduler.pending=null;
   assert sync.reconnect(ctx,uri)==null && cr.writes==6 && cr.grants.size()==1;
   assert ctx.scheduler.pending!=null && !sync.report(ctx).contains("Last export error");
   System.out.println("PASS only original file reconnects, restoring write access and missing job");
   int n=cr.opens;
   assert sync.confirmation(ctx)==null && cr.lastMode.equals("rwt");
   cr.denied=true;assert sync.manual(ctx)==DiagnosticSync.Issue.permission && cr.opens==n+1;
   cr.denied=false;cr.missing=true;assert sync.manual(ctx)==DiagnosticSync.Issue.missing && cr.opens==n+3;
   cr.missing=false;cr.unsupported=true;assert sync.manual(ctx)==DiagnosticSync.Issue.unsupported && cr.opens==n+5;
   assert !sync.report(ctx).contains("SECRET");
   System.out.println("PASS missing, revoked and unsupported kept distinct without retrying denied access or leaking errors");
   cr.unsupported=false;cr.shortWrite=true;
   assert sync.manual(ctx)==DiagnosticSync.Issue.incomplete && cr.opens==n+6;
   System.out.println("PASS no retry after writing starts");
   cr.shortWrite=false;cr.failOnce=true;
   assert sync.manual(ctx)==null && cr.opens==n+8 && cr.writes==7;
   assert !sync.report(ctx).contains("Last export error") && !cr.output.toString().contains("SECRET");
   System.out.println("PASS transient open failure recovered with exactly one retry");
   sync.disable(ctx);
   assert sync.reconnect(ctx,uri)==DiagnosticSync.Issue.destination && cr.grants.isEmpty();
   int before=cr.writes;
   sync.maintain(ctx);assert cr.writes==before && ctx.scheduler.pending==null;
   sync.enable(ctx,uri);
   ctx.scheduler.pending=null;sync.maintain(ctx);
   assert ctx.scheduler.pending!=null && cr.writes==before+1;
   var job=ctx.scheduler.pending;
   var marker=new File("diagnostics-last-write");
   assert marker.setLastModified(System.currentTimeMillis()-901000);
   sync.maintain(ctx);sync.maintain(ctx);
   assert sync.update(ctx,()->false);
   System.out.println("PASS first scheduled tick coalesced after setup or catch-up, manual write remains available");
   assert cr.writes==before+2 && cr.output.toString().contains("UTC · catch-up") && ctx.scheduler.pending==job;
   assert marker.setLastModified(System.currentTimeMillis()-901000);
   cr.offline=true;int prior=cr.opens;sync.maintain(ctx);sync.maintain(ctx);
   assert cr.opens==prior+2;
   cr.offline=false;assert sync.manual(ctx)==null;
   ctx.scheduler.pending=null;cr.grants.clear();sync.maintain(ctx);
   assert ctx.scheduler.pending==null && cr.writes==before+3 && cr.grants.isEmpty();
   sync.disable(ctx);
   System.out.println("PASS lost job repair, catch-up once, retry throttle, revoked grant and disabled state");
   UriPermission.read=false;
   cr.noRead=true;sync.enable(ctx,uri);int r=cr.reads;
   assert sync.confirmation(ctx)==DiagnosticSync.Issue.unverified && cr.lastMode.equals("wt") && cr.reads==r;
   cr.noRead=false;
   assert sync.reconnect(ctx,uri)==null && sync.confirmation(ctx)==null && cr.reads==r+1;
   System.out.println("PASS upgrade from write-only, same-file consent, verified readback");
   cr.fallback=true;assert sync.manual(ctx)==null && cr.lastMode.equals("wt");cr.fallback=false;
   cr.slow=1;int attempts=cr.writes;
   assert sync.manual(ctx)==null && cr.writes==attempts+1;
   long previous=marker.lastModified();
   cr.stale=true;
   assert sync.manual(ctx)==DiagnosticSync.Issue.stale && cr.writes==attempts+2;
   cr.stale=false;cr.trailing=true;
   assert sync.manual(ctx)==DiagnosticSync.Issue.stale && cr.writes==attempts+3;
   cr.trailing=false;cr.readFailure=true;
   assert sync.manual(ctx)==DiagnosticSync.Issue.unreadable && cr.writes==attempts+4;
   assert marker.lastModified()==previous && !sync.report(ctx).contains("SECRET");
   cr.readFailure=false;assert sync.manual(ctx)==null;
   sync.disable(ctx);assert !UriPermission.read;
   System.out.println("PASS mode fallback, delayed reads, stale file, trailing data, no duplicate overwrite");
   Uri drive=Uri.parse("content://com.google.android.apps.docs.storage/document/SECRET");
   int baseline=cr.writes;
   sync.enable(ctx,drive);
   assert cr.lastMode.equals("wt") && cr.refreshes==1 && cr.writes==baseline+1;
   assert sync.report(ctx).contains("Destination Drive") && !sync.report(ctx).contains("SECRET");
   assert sync.manual(ctx)==null && cr.writes==baseline+2 && cr.refreshes==2;
   cr.rejectWt=true;assert sync.manual(ctx)==null && cr.lastMode.equals("rwt") && cr.writes==baseline+3;
   cr.rejectWt=false;cr.shortWrite=true;
   assert sync.manual(ctx)==DiagnosticSync.Issue.incomplete && cr.refreshes==3;
   cr.shortWrite=false;sync.disable(ctx);
   sync.enable(ctx,Uri.parse("content://com.android.providers.downloads.documents/document/SECRET"));
   assert sync.report(ctx).contains("Destination device") && sync.status(ctx).contains("device");
   assert cr.refreshes==3 && cr.lastMode.equals("rwt");sync.disable(ctx);
   System.out.println("PASS Drive truncating stream, fallback before write, refresh and local-only distinction");
   SpaceSessions.INSTANCE.events="Earlier process\\n2026-01-01T00:00:00.018Z  old_shortcut";
   assert sync.report(ctx).contains("old_push");
   int beforeReset=cr.writes;
   sync.clearHistory(ctx);
   String cleared=sync.report(ctx);
   assert cleared.contains("No matching exit records") && !cleared.contains("guest_slot exit_native");
   assert cleared.contains("Events since ") && cleared.contains("reset_ok") &&
       !cleared.contains("old_") && !cleared.contains("Last app request") && cr.writes==beforeReset:cleared;
   try { Thread.sleep(12); } catch (InterruptedException e) { throw new AssertionError(e); }
   SpaceSessions.INSTANCE.events+="\\n"+java.time.Instant.now()+"  new_item";
   sync.enable(ctx,drive);
   assert cr.output.toString().contains("new_item") && !cr.output.toString().contains("old_");
   sync.clearHistory(ctx);
   assert sync.enabled(ctx) && sync.manual(ctx)==null && !cr.output.toString().contains("new_item");
   sync.disable(ctx);
   System.out.println("PASS report cutoff, refresh and repeated reset");
   ctx.scheduler.reject=true;refused(uri);
   assert cr.grants.isEmpty() && !sync.enabled(ctx) && ctx.scheduler.pending==null;
   System.out.println("PASS scheduler refusal rolls back local destination and grant");
   ctx.scheduler.reject=false;
   var nas=NasDiagnostics.INSTANCE;
   var credentials=new NasDiagnostics.Credentials("TEST_ID_1912","TEST_SECRET_1912","TEST_KEY_1912");
   assert !nas.save(ctx,new NasDiagnostics.Credentials("bad\\nheader","TEST_SECRET_1912","TEST_KEY_1912"));
   assert nas.save(ctx,credentials) && nas.configured(ctx);
   int driveBefore=cr.writes;
   assert sync.manual(ctx)==null && puts==1 && cr.writes==driveBefore;
   assert sync.confirmation(ctx)==null && sync.deliveryMessage(ctx).contains("NAS：上传成功");
   assert !sync.enabled(ctx) && ctx.scheduler.pending==null;
   assert !sync.update(ctx,()->false) && puts==1; // stopped/stale scheduled tick cannot upload
   assert !new String(nasBytes,java.nio.charset.StandardCharsets.UTF_8).contains("TEST_");
   sync.enable(ctx,uri);
   assert puts==2 && cr.writes==driveBefore; // setup also prefers NAS
   assert sync.update(ctx,()->false) && puts==2; // first scheduled tick coalesced
   int[] statuses={302,401,403,404,429,500,101,0,-1,-2};
   String[] categories={"redirect","authentication","authentication","client_error","client_error","server_error","unexpected_status","timeout","tls","network"};
   for(int i=0;i<statuses.length;i++){
     httpStatus=statuses[i];
     int oldWrites=cr.writes;
     assert sync.manual(ctx)==null && cr.writes==oldWrites+1;
     assert Arrays.equals(nasBytes,cr.output.toByteArray()); // same snapshot, no regenerated log
     String expected=categories[i]+(statuses[i]>0?" ("+statuses[i]+")":"")+" →";
     assert sync.deliveryMessage(ctx).contains(expected):sync.deliveryMessage(ctx);
     assert reloadDelivery().contains(expected):sync.deliveryMessage(ctx);
     assert !sync.deliveryMessage(ctx).contains("TEST_") && !sync.report(ctx).contains("TEST_");
   }
   File pending=new File("diagnostics-pending");
   int retained=pending.listFiles().length;
   cr.shortWrite=true;
   assert sync.manual(ctx)==DiagnosticSync.Issue.incomplete;
   assert pending.listFiles().length==retained+1;
   assert sync.deliveryMessage(ctx).contains("副本已保留");
   try { assert Arrays.stream(pending.listFiles()).anyMatch(file -> {
     try{return Arrays.equals(java.nio.file.Files.readAllBytes(file.toPath()),nasBytes);}
     catch(IOException e){throw new AssertionError(e);}
   }); } catch(Exception e){throw new AssertionError(e);}
   cr.shortWrite=false;
   int sent=puts;
   assert nas.save(ctx,new NasDiagnostics.Credentials("","",""));
   assert sync.manual(ctx)==null && puts==sent && sync.deliveryMessage(ctx).contains("missing_credentials");
   assert nas.save(ctx,credentials);
   assert nas.upload(ctx,new byte[]{1},"diag-1-abc.txt",()->true).getCategory()==NasDiagnostics.Category.cancelled && puts==sent;
   sync.disable(ctx);
   assert !sync.update(ctx,()->false) && puts==sent;
   httpStatus=404;
   assert sync.manual(ctx)==DiagnosticSync.Issue.destination && puts==sent+1;
   assert reloadDelivery().contains("client_error (404)") && sync.deliveryMessage(ctx).contains("副本已保留");
   try(var out=new DataOutputStream(new FileOutputStream("diagnostics-delivery"))){
     out.writeUTF("client_error,Drive,checked,0");
   }catch(IOException e){throw new AssertionError(e);}
   assert reloadDelivery().contains("NAS：client_error → Drive："); // pre-1.9.13 record
   System.out.println("PASS NAS URL/credentials/header/UA, no redirect, success without Drive, setup priority, same-byte fallback, HTTP error status UI/persistence, legacy records, durable snapshots, stop/cancel and privacy");
 }
}"""
}
# Isolate the unrelated Android disk/DB probes. Their payloads are fixtures here.
for cls in ("GuestFilesInventory", "OfflineDatabaseProbe", "OfflineMessagePoller", "CheckinProbe"):
    fixtures[host+cls]=("public class "+cls+" { public static final "+cls+
        " INSTANCE=new "+cls+"(); public String report(){return getClass().getSimpleName();} }")
# Source is the default: verification must not depend on stale release bytecode.
source_mode = "--release" not in sys.argv
with tempfile.TemporaryDirectory() as tmp:
    paths=[]
    test_path=None
    objects = {host+name for name in ("SpaceSessions", "GuestFilesInventory", "OfflineDatabaseProbe", "OfflineMessagePoller", "CheckinProbe")}
    objects.add("top.niunaijun.blackboxa.app.AppManager")
    for name,body in fixtures.items():
        if source_mode and name in objects:
            continue
        pkg,_,base=name.rpartition(".")
        file=Path(tmp)/(base+".java")
        file.write_text(f"package {pkg}; import android.content.*; import android.net.Uri; import android.app.job.*; import java.util.*; import java.io.*; import {host}*;\n"+body+"\n")
        if name == host+"TestSync": test_path=file
        else: paths.append(str(file))
    if source_mode:
        subprocess.run(["javac","-proc:none","-d",tmp,*paths],check=True,cwd=tmp)
        classes = Path(tmp)/"kotlin"
        models = []
        for name in objects:
            pkg,_,base=name.rpartition(".")
            body = 'fun report() = "' + base + '"'
            if base == 'SpaceSessions': body = '@JvmField var events = "task_missing"; fun reportForHelp() = events'
            if base == 'AppManager': body = '@JvmStatic val mBlackBoxLoader = top.niunaijun.blackboxa.view.main.BlackBoxLoader()'
            file=Path(tmp)/(base+".kt")
            file.write_text(f"package {pkg}\nobject {base} {{ {body} }}")
            models.append(file)
        sdk = Path(os.environ.get('ANDROID_HOME', Path.home()/'tools/android-sdk'))
        compile_kotlin([root/'app/src/main/java/top/niunaijun/blackboxa/view/main'/name for name in
            ('DiagnosticSync.kt', 'NasDiagnostics.kt')] + models, classes,
            [sdk/'platforms/android-35/android.jar', tmp])
    cp=os.pathsep.join([tmp,str(classes),str(stdlib)])
    subprocess.run(["javac","-proc:none","-cp",cp,"-d",tmp,*([] if source_mode else paths),str(test_path)],check=True,cwd=tmp)
    subprocess.run(["java","-ea","-cp",cp,host+"TestSync"],check=True,cwd=tmp,timeout=90)
