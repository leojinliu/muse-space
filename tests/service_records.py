"""Test production service accounting with synthetic proxy and connection identities."""
from pathlib import Path
import subprocess, tempfile

root = Path(__file__).resolve().parents[1]
src = (root/'Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/ActiveServices.java').read_text()
def section(start,stop):
    at = src.index(start)
    return src[at:src.index(stop,at)]

code = '''
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
class IBinder {
    interface DeathRecipient {void binderDied();}
    DeathRecipient recipient;
    void linkToDeath(DeathRecipient d,int flags) throws RemoteException {recipient=d;}
    void unlinkToDeath(DeathRecipient d,int flags){}
}
class RemoteException extends Exception {}
class IEmpty {static class Stub extends IBinder {}}
class ServiceInfo {}
class ComponentName {}
class Intent {
    final String id;
    Intent(String id){this.id=id;}
    ComponentName getComponent(){return null;}
    record FilterComparison(String id){FilterComparison(Intent i){this(i.id);}}
}
class ProxyServiceRecord extends Intent {
    IBinder mToken;Intent mServiceIntent;
    ProxyServiceRecord(Intent i,IBinder key){super("proxy");mToken=key;mServiceIntent=i;}
    static ProxyServiceRecord create(Intent i){return (ProxyServiceRecord)i;}
}
class UnbindRecord {
    int starts,connections;
    void setComponentName(ComponentName c){}
    void setStartId(int n){starts=n;}
    void setBindCount(int n){connections=n;}
}
class Registry {
''' + section('    private final Map<Intent.FilterComparison,','    public void startService(') + '''
    ProxyServiceRecord connect(Intent intent,final IBinder binder,int userId){
        ServiceInfo serviceInfo=new ServiceInfo();
''' + section('        RunningServiceRecord runningServiceRecord;','        return createStubServiceIntent(') + '''
        return new ProxyServiceRecord(intent,runningServiceRecord);
    }
''' + section('    public void unbindService(', '    public void stopServiceToken(') + section('    public void onServiceDestroy(', '    private Intent createStubServiceIntent(') + section('    private RunningServiceRecord getOrCreateRunningServiceRecord(', '    private RunningServiceRecord findRunningServiceByToken(') + '''
    public static void main(String[] args) throws Exception {
        var r=new Registry();
        var a=new IBinder();var b=new IBinder();
        var first=r.connect(new Intent("same"),a,1);
        var second=r.connect(new Intent("same"),b,1);
        if(first.mToken!=second.mToken || r.onServiceUnbind(first,1).starts!=0)throw new AssertionError("bound-only counted as started");
        r.unbindService(a,1);
        r.onServiceDestroy(first,1);
        if(r.onServiceUnbind(second,1).connections!=1)throw new AssertionError("shared binding lost");
        b.recipient.binderDied();
        r.unbindService(b,1);
        if(r.onServiceUnbind(second,1).connections!=0)throw new AssertionError("unbalanced binder death");
        r.onServiceDestroy(second,1);
        if(!r.mRunningTokens.isEmpty())throw new AssertionError("binder leaked");
        System.out.println("PASS bind-only starts at zero, shared owner survives, client death counted once");
        var c=new IBinder();
        var third=r.connect(new Intent("same"),c,1);
        r.unbindService(c,1);
        r.onServiceDestroy(first,1);
        if(r.onServiceUnbind(first,1)!=null || r.onServiceUnbind(third,1)==null)throw new AssertionError("stale release");
        ((RunningServiceRecord)third.mToken).getAndIncrementStartId();
        r.onServiceDestroy(third,1);
        if(r.onServiceUnbind(third,1).starts!=1)throw new AssertionError("start count");
        System.out.println("PASS stale release ignored and started service retained");
    }
''' + src[src.index('    public static class RunningServiceRecord'):]
with tempfile.TemporaryDirectory() as tmp:
    Path(tmp,'Registry.java').write_text(code)
    subprocess.run(['javac','Registry.java'],cwd=tmp,check=True)
    subprocess.run(['java','-ea','Registry'],cwd=tmp,check=True)
