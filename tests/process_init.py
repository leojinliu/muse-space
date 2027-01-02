"""Run the process manager against failed, blocked and late GMS IPC. JDK 21."""
from pathlib import Path
import subprocess, tempfile

def read(filename):
    f, = (Path(__file__).resolve().parents[1]/"Bcore/src/main/java").rglob(filename+".java")
    return f.read_text()
def method(s, mark):
    i=s.index(mark); return s[i:s.index('\n    }',i)+6]
pm=read('BProcessManagerService')
start=pm[pm.index("    private static final class GmsStart"):pm.index("    private int parseBPid(")]
for sig in ('public ProcessRecord findProcessRecord(', 'public void killPackageAsUser(',
            'public void killAllByPackageName(', 'boolean prepareTokenProcess(',
            'public ProcessRecord findProcessByPid(', 'boolean canRecoverMuse('):
    start+=method(pm,sig)
init=method(pm,'private static final class ExitEpoch')+method(pm,'private boolean initAppProcessL(')
remove=method(read('MuseProcesses'),'static boolean removeExact(')
binder=method(read('BundleCompat'),'public static IBinder getBinder(Bundle bundle')
provider=method(read('ProviderCall'),'public static Bundle callSafely(')
src="""import java.util.*;
import java.util.concurrent.*;
class Probe {
    private final Map<Integer,Map<String, ProcessRecord>> mProcessMap=new HashMap<>();
    private final List<ProcessRecord> mPidsSelfLocked=Collections.synchronizedList(new ArrayList<>());
    private final Object mProcessLock=new Object();
    static String TAG="probe";
    static class ApplicationInfo {String name;}
    static class Binder {static int getCallingPid(){return 101;}}
    static class ActivityManager {
        static class RunningAppProcessInfo {String processName;}
        List<RunningAppProcessInfo> getRunningAppProcesses(){return List.of();}
    }
    static class Context {
        static String ACTIVITY_SERVICE="activity";
        Object getSystemService(String name){return new ActivityManager();}
    }
    static class DaemonService {static volatile boolean held=true;static boolean holds(ProcessRecord r){return held;}}
    static class PushReceiver {
        static boolean providerForCaller(int user){return user==0;}
        static boolean alive(ProcessRecord r){return r!=null && r.bActivityThread.isBinderAlive();}
    }
    boolean ownsMuse(ProcessRecord r,int user){return user==0 && r.pid==101;}
    int parseBPid(String p){return 9;}
    String getProcessName(Context c,int pid){return "proxy";}

    static class BPackageManagerService {
        static BPackageManagerService get(){return new BPackageManagerService();}
        ApplicationInfo getApplicationInfo(String pkg,int a,int user){ApplicationInfo i=new ApplicationInfo();i.name=pkg;return i;}
        int getAppId(String s){return s.equals(GMS)?1:2;}
    }
    static class BUserHandle {static int getAppId(int id){return id%10000;} static int getUid(int u,int id){return u*10000+id;}}
    static class Log {static void d(Object... args){}}
    static class Slog extends Log {}
    static class SpaceTrace {static boolean shortcuts(){return false;}}
    static class DualPause {static int ownerOf(int u){return u;}}
    static class Process {static int myUid(){return 1;}}
    static class AppConfig {static String KEY="test";}
    static class BlackBoxCore {static Context getContext(){return new Context();}}
    static class ProxyManifest {static int FREE_COUNT=50;static String getProcessName(int id){return "proc";}}
    static class Build {static class VERSION {static int SDK_INT=37;}}
    static class BRBundle {static BRBundle get(Bundle b){throw new AssertionError();} IBinder getIBinder(String k){throw new AssertionError();}}
    static class IBinder {String key; boolean isBinderAlive(){return !("dead".equals(fault) && blocked());} IBinder asBinder(){return this;}}
    static class Bundle {void putParcelable(Object...args){} void putInt(Object...args){} void putString(Object...args){} IBinder getBinder(String k){IBinder b=new IBinder();b.key=k;return b;}}
    static class BundleCompat {"""+binder+"""}
    static String fault;
    static Probe instance;
    static ProcessRecord first;
    static final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
    static final CountDownLatch group=new CountDownLatch(4);
    static boolean blocked(){return Thread.currentThread().getName().startsWith("gms-owner");}
    static void stall(){
        if(Thread.holdsLock(instance.mProcessLock))throw new AssertionError("global lock held across IPC");
        entered.countDown();
        group.countDown();
        try{if(!release.await(8,TimeUnit.SECONDS))throw new AssertionError("gate");}
        catch(InterruptedException e){throw new AssertionError(e);}
    }
    static class ProviderCall {"""+provider+"""
        static Bundle call(Object...args) throws IllegalAccessException {
            if(blocked() && !fault.equals("attach"))stall();
            if(first==null && (fault.equals("unchecked") || fault.equals("unavailable"))){
                first=instance.startingGms.get(0).record;
                if(launch(instance,GMS,0)!=null)throw new AssertionError("reentrant lookup");
                if(fault.equals("unchecked"))throw new IllegalStateException("provider");
                throw new IllegalAccessException("simulated provider unavailable");
            }
            return new Bundle();
        }
    }
    static class MuseProcesses {static boolean isMain(Object...args){return false;} """+remove+"""}
    static class NotificationChecks {
        enum Event {container_kill_package,container_kill_profile,gms_main_start_slots_full,gms_persistent_start_slots_full,gms_started}
        static void record(Object...args){} static void process(Object...args){} static String profileLabel(int i){return "test";}
    }
    Object gmsClass(Object...args){return null;}
    static class Gate {
        final CountDownLatch opened=new CountDownLatch(1);
        void open(){opened.countDown();}
        void block(){try{opened.await();}catch(Exception e){throw new AssertionError(e);}}
    }
    static class ProcessRecord {
        int uid,bpid,buid,callingBUid,userId,museOwner,diagnosticNumber,pid;
        String processName; Gate initLock=new Gate(); IBinder bActivityThread, launchLife;
        String pkg;
        ProcessRecord(ApplicationInfo i,String p){processName=p;pkg=i.name;}
        String getPackageName(){return pkg;}
        void kill(NotificationChecks.Event e){}
        AppConfig getClientConfig(){return new AppConfig();}
        String getProviderAuthority(){return "fake";}
    }
    boolean attachClientL(ProcessRecord r,IBinder b){
        assert "_Black_|_client_".equals(b.key);
        assert r.launchLife!=b && "_ms_launch_life".equals(r.launchLife.key);
        r.bActivityThread=b;
        if(blocked() && fault.equals("attach"))stall();
        r.initLock.opened.countDown();return true;}
    int getPid(Object...args){return 1;}
    void onProcessDie(ProcessRecord p){throw new AssertionError();}
    void createProc(ProcessRecord r){}
    int getBUidByPidOrPackageName(Object...args){return 1;}
    static final String GMS="com.google.android.gms";
    """+start+init+"""
    static ProcessRecord launch(Probe p,String pkg,int u){return p.startProcessLocked(pkg,pkg,u,-1,-1);}
    static void isolation()throws Exception{
        Probe p=instance;
        String muse="com.facebook.aura";
        var warm=launch(p,muse,1);
        for(int i=0;i<100;i++)assert launch(p,muse,1)==warm;
        String name=fault.equals("persistent")?GMS+".persistent":GMS;
        var main=new ProcessRecord(new ApplicationInfo(),muse);main.pid=101;
        var owner=new FutureTask<ProcessRecord>(()->{
            if(fault.equals("restart")){
                p.restartAppProcess(GMS,name,0);
                return p.findProcessRecord(GMS,name,0);
            }
            if(fault.equals("revoke")){
                assert !p.prepareTokenProcess(main,name);
                return p.findProcessRecord(GMS,name,0);
            }
            return p.startProcessLocked(GMS,name,0,-1,-1);
        });
        Thread t=new Thread(owner,"gms-owner");
        t.start();
        try{
            if(!entered.await(2,TimeUnit.SECONDS)){owner.get(1,TimeUnit.SECONDS);throw new AssertionError();}
            int reserved=p.startingGms.get(0).record.bpid;
            assert p.findProcessRecord(GMS,name,0)==null && !p.canRecoverMuse(3,reserved);
            assert p.startProcessLocked(muse,muse,3,reserved,-1)==null;
            assert launch(p,muse,1)==warm;
            var cold=launch(p,muse,2);
            var otherGms=p.startProcessLocked(GMS,name,2,-1,-1);
            assert cold!=null && otherGms!=null && cold.bpid!=reserved && otherGms.bpid!=reserved;
            assert cold.bpid!=warm.bpid && cold.bpid!=otherGms.bpid && !owner.isDone();
            if(fault.equals("cancel"))p.killPackageAsUser(GMS,0);
            if(fault.equals("all"))p.killAllByPackageName(GMS);
            if(fault.equals("revoke"))DaemonService.held=false;
            if(fault.equals("timeout")){
                assert p.startProcessLocked(GMS,name,0,-1,-1)==null && !owner.isDone();
                assert launch(p,muse,2)==cold;
            }
            if(fault.equals("cancel") || fault.equals("all")){
                assert p.slotReserved(reserved) && launch(p,muse,3).bpid!=reserved;
                assert p.startProcessLocked(GMS,name,0,-1,-1)==null;
                if(fault.equals("cancel"))assert p.findProcessRecord(GMS,name,2)==otherGms;
            }
            if(fault.equals("join")){
                var second=new FutureTask<ProcessRecord>(()->launch(p,GMS,0));
                Thread thread=new Thread(second);thread.start();
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);
                while(thread.getState()!=Thread.State.TIMED_WAITING && System.nanoTime()<end)Thread.yield();
                assert !second.isDone() && p.startingGms.size()==1 && launch(p,muse,1)==warm;
                release.countDown();
                assert second.get(2,TimeUnit.SECONDS)==owner.get(2,TimeUnit.SECONDS);
            }
        } finally {release.countDown();}
        ProcessRecord result=owner.get(2,TimeUnit.SECONDS);
        boolean discarded=Set.of("cancel","all","dead","revoke").contains(fault);
        assert (result==null)==discarded && p.findProcessRecord(GMS,name,0)==result;
        assert p.startingGms.isEmpty();
        if(discarded)assert p.startProcessLocked(GMS,name,0,-1,-1)!=null;
        if(fault.equals("restart"))assert result.bpid==9;
        System.out.println("PASS GMS isolation "+fault);
    }
    static void simultaneous()throws Exception{
        Probe p=instance;
        List<FutureTask<ProcessRecord>> owners=new ArrayList<>();
        for(int user=0;user<4;user++){
            int u=user;
            var task=new FutureTask<ProcessRecord>(()->launch(p,GMS,u));
            owners.add(task);
            new Thread(task,"gms-owner-"+u).start();
        }
        Set<Integer> slots=new HashSet<>();
        try{
            assert group.await(3,TimeUnit.SECONDS);
            for(var pending:p.startingGms)assert slots.add(pending.record.bpid);
            assert slots.size()==4 && p.mPidsSelfLocked.isEmpty() && p.mProcessMap.isEmpty();
            var interrupt=new FutureTask<Boolean>(()->{
                Thread.currentThread().interrupt();
                return launch(p,GMS,0)==null && Thread.currentThread().isInterrupted();
            });
            new Thread(interrupt).start();
            assert interrupt.get(2,TimeUnit.SECONDS);
            var pool=Executors.newFixedThreadPool(4);
            try{
                List<Future<ProcessRecord>> results=new ArrayList<>();
                for(int user=0;user<4;user++){
                    int u=user;
                    results.add(pool.submit(()->{
                        var first=launch(p,"com.facebook.aura",u);
                        for(int n=0;n<100;n++)assert launch(p,"com.facebook.aura",u)==first;
                        return first;
                    }));
                }
                for(var task:results)assert slots.add(task.get(3,TimeUnit.SECONDS).bpid);
                assert slots.size()==8 && p.startingGms.size()==4;
            }finally{pool.shutdownNow();}
            p.killPackageAsUser(GMS,2);
        }finally{release.countDown();}
        for(int u=0;u<4;u++){
            ProcessRecord record=owners.get(u).get(2,TimeUnit.SECONDS);
            assert (record==null)==(u==2) && p.findProcessRecord(GMS,GMS,u)==record;
        }
        assert p.mPidsSelfLocked.size()==7 && p.startingGms.isEmpty();
        System.out.println("PASS concurrent GMS stalls, four profiles, interrupted duplicate and late cancellation");
    }
    public static void main(String[] args)throws Exception{
        instance=new Probe();
        fault=args[0];
        if(fault.equals("concurrent")){simultaneous();return;}
        if(!fault.equals("unavailable") && !fault.equals("unchecked")){isolation();return;}
        try {
            if(launch(instance,GMS,0)!=null || fault.equals("unchecked"))throw new AssertionError();
        } catch(IllegalStateException e){
            if(!fault.equals("unchecked") || !"provider".equals(e.getMessage()))throw e;
        }
        if(!instance.startingGms.isEmpty() || first.initLock.opened.getCount()!=0 || !instance.mPidsSelfLocked.isEmpty() ||
                !instance.mProcessMap.isEmpty())throw new AssertionError("unfinished record");
        var pool=Executors.newFixedThreadPool(2);
        try {
            var retry=pool.submit(()->launch(instance,GMS,0));
            var other=pool.submit(()->launch(instance,"test.muse",1));
            ProcessRecord a=retry.get(2,TimeUnit.SECONDS), b=other.get(2,TimeUnit.SECONDS);
            if(a==null || b==null || a==first || a.bpid==b.bpid ||
                    launch(instance,GMS,0)!=a || launch(instance,"test.muse",1)!=b ||
                    instance.mPidsSelfLocked.size()!=2)throw new AssertionError("retry");
        } finally {pool.shutdownNow();}
        System.out.println("PASS process recovery "+fault);
    }
}"""
with tempfile.TemporaryDirectory() as directory:
    Path(directory,"Probe.java").write_text(src)
    subprocess.run(["javac","-proc:none","Probe.java"],cwd=directory,check=True)
    for fault in ("unavailable","unchecked","join","timeout","cancel","all","persistent",
                  "attach","restart","dead","revoke","concurrent"):
        subprocess.run(["java","-ea","Probe",fault],cwd=directory,timeout=14,check=True)
