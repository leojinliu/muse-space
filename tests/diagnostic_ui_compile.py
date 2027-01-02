"""Type-check the real settings/help UI against cached AndroidX and SDK 35.

Project services/generated bindings are stand-ins; this is not an APK or UI test.
"""
import os
import re
import tempfile
import zipfile
from pathlib import Path
from kotlin_harness import ROOT, CACHE, compile_kotlin

sources = ROOT/'app/src/main/java/top/niunaijun/blackboxa'
fixtures = {
 'top.niunaijun.blackboxa.BuildConfig': 'object BuildConfig { const val VERSION_NAME="1.9.19"; const val VERSION_CODE=599 }',
 'top.niunaijun.blackboxa.app.AppManager': '''object AppManager { val mBlackBoxLoader=Loader() }
 class Loader {
  fun daemonEnable()=false; fun hideRoot()=false; fun presenceEnable()=false; fun disableFlagSecure()=false
  fun invalidDaemonEnable(v:Boolean){}; fun invalidHideRoot(v:Boolean){}
  fun invalidPresenceEnable(v:Boolean){}; fun invalidDisableFlagSecure(v:Boolean){}
 }''',
 'top.niunaijun.blackbox.BlackBoxCore': 'object BlackBoxCore { fun get()=this; val isSupportGms=true }',
 'top.niunaijun.blackbox.core.system.notification.NotificationChecks': '''object NotificationChecks {
  const val PRESENCE_CANDIDATE_MAX_BYTES=128000
  fun recent(c:android.content.Context)=""; fun diagnostics(c:android.content.Context)=""
  fun checkinProbeCounters(c:android.content.Context)=""
  object Registration { fun report(c:android.content.Context,t:Long)="" }
 }''',
 'top.niunaijun.blackbox.core.system.notification.BNotificationManagerService': '''object BNotificationManagerService {
  fun separateMessages(c:android.content.Context)=false
  fun separateMessages(c:android.content.Context,v:Boolean)=true
 }''',
 'top.niunaijun.blackbox.core.system.DaemonService': '''class DaemonService: android.app.Service() {
  override fun onBind(i:android.content.Intent):android.os.IBinder?=null
 }''',
 'top.niunaijun.blackboxa.util.ToastEx': 'fun androidx.fragment.app.Fragment.toast(id:Int) {}',
 'top.niunaijun.blackboxa.view.gms.GmsManagerActivity': 'object GmsManagerActivity { fun start(c:android.content.Context){} }',
 'top.niunaijun.blackboxa.view.base.BaseActivity': '''open class BaseActivity:androidx.appcompat.app.AppCompatActivity() {
 fun initToolbar(t:androidx.appcompat.widget.Toolbar,id:Int,showBack:Boolean){}
 }''',
 'top.niunaijun.blackboxa.databinding.ActivityHelpBinding': '''class ActivityHelpBinding {
 val root:android.view.View get()=error("binding compile only")
 val version:android.widget.TextView get()=error("binding compile only")
 val repository:android.widget.TextView get()=error("binding compile only")
 val toolbarLayout=ToolbarBinding()
 companion object { fun inflate(i:android.view.LayoutInflater)=ActivityHelpBinding() }
 }
 class ToolbarBinding { val toolbar:androidx.appcompat.widget.Toolbar get()=error("binding compile only") }''',
 'top.niunaijun.blackbox.ShareLaunch': 'object ShareLaunch { fun diagnostics(c:android.content.Context)="" }',
}
for name in ('GuestFilesInventory','OfflineDatabaseProbe','OfflineMessagePoller','CheckinProbe'):
    fixtures['top.niunaijun.blackboxa.view.main.'+name] = 'object '+name+' { fun report()="" }'
fixtures['top.niunaijun.blackboxa.view.main.SpaceSessions']='object SpaceSessions { fun reportForHelp()="" }'
resources = '\n'.join((sources/p).read_text() for p in ('view/setting/SettingFragment.kt','view/main/HelpActivity.kt'))
strings = sorted(set(re.findall(r'R.string.(\w+)', resources)))
fixtures['top.niunaijun.blackboxa.R']='object R { object xml { const val setting=1 }; object string { '+ '; '.join('const val '+s+'=1' for s in strings)+' } }'

with tempfile.TemporaryDirectory() as tmp:
    work=Path(tmp)
    deps=[]
    # Use one cached version per AndroidX artifact to avoid duplicate definitions.
    for group in CACHE.iterdir():
        if not group.name.startswith('androidx.') and group.name != 'org.jetbrains.kotlinx': continue
        for artifact in group.iterdir():
            versions=sorted(artifact.iterdir(), key=lambda p: tuple(int(x) for x in re.findall(r'\d+',p.name)))
            candidates=[]
            for version in reversed(versions):
                candidates=list(version.glob('*/*.aar'))+list(version.glob('*/*.jar'))
                if candidates: break
            for dependency in candidates:
                if dependency.suffix=='.jar': deps.append(dependency)
                else:
                    with zipfile.ZipFile(dependency) as z:
                        if 'classes.jar' not in z.namelist(): continue
                        jar=work/(group.name+'-'+artifact.name+'.jar')
                        jar.write_bytes(z.read('classes.jar')); deps.append(jar)
    files=[]
    for name,body in fixtures.items():
        package,_,short=name.rpartition('.')
        path=work/(short+'.kt'); path.write_text('package '+package+'\n'+body);files.append(path)
    sdk=Path(os.environ.get('ANDROID_HOME',Path.home()/'tools/android-sdk'))
    compile_kotlin(files+[sources/p for p in ('view/setting/SettingFragment.kt','view/main/HelpActivity.kt',
        'view/main/DiagnosticSync.kt','view/main/NasDiagnostics.kt')], work/'classes',
        [sdk/'platforms/android-35/android.jar', *deps])
print('PASS full settings/help/export Kotlin compilation against Android SDK 35 and cached AndroidX (project collaborators/bindings stubbed)')
