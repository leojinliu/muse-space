"""Exercise the actual guest stamp against a recording, blocking or missing AMS."""
from pathlib import Path
import tempfile
import subprocess

root = Path(__file__).resolve().parents[1]
source = root/'Bcore/src/main/java/top/niunaijun/blackbox/proxy/ExitStamp.java'
base = 'top.niunaijun.blackbox.'
stubs = {
    'android.annotation.TargetApi':'@interface TargetApi { int value(); }',
    'android.os.Build':'class Build {public static class VERSION {public static int SDK_INT=35;}}',
    'android.os.Bundle':'''class Bundle {
        public String epoch="123456789abcdef0", profile="abcdef";
        public int number=12;
        public String getString(String key){return switch(key) {
            case "_ms_exit_epoch" -> epoch;
            case "_ms_trace_label" -> profile;
            default -> throw new AssertionError();
        };}
        public int getInt(String key,int n){assert key.equals("_ms_process_number");return number;}
    }''',
    'android.content.Context':'''class Context {
        public android.app.ActivityManager am = new android.app.ActivityManager();
        public <T> T getSystemService(Class<T> c) {return c.cast(am);}
    }''',
    'android.app.ActivityManager':'''class ActivityManager {
        public final java.util.concurrent.LinkedBlockingQueue<String> rows=new java.util.concurrent.LinkedBlockingQueue<>();
        public java.util.concurrent.CountDownLatch gate=new java.util.concurrent.CountDownLatch(1);
        public void setProcessStateSummary(byte[] bytes) {
            assert Thread.currentThread().isDaemon();
            if (bytes != null) assert bytes.length <= 128;
            rows.add(bytes==null ? "clear" : new String(bytes,java.nio.charset.StandardCharsets.US_ASCII));
            try {gate.await(5, java.util.concurrent.TimeUnit.SECONDS);}
            catch(InterruptedException ex){throw new AssertionError(ex);}
            if (bytes==null) throw new SecurityException("unavailable");
        }
    }''',
    base+'DualWatch':'class DualWatch {public static volatile String exitLink;}',
    base+'entity.AppConfig':'class AppConfig {public String packageName,processName; public int bpid;}',
    base+'proxy.GuestChecks':'''class GuestChecks {
        public static void main(String[] args) throws Exception {
            String muse="com.facebook.aura",gms="com.google.android.gms";
            assert ExitStamp.role(muse,muse).equals("muse_main");
            assert ExitStamp.role(muse,muse+":other").equals("muse_child");
            assert ExitStamp.role(gms,gms).equals("gms_main");
            assert ExitStamp.role(gms,gms+":persistent").equals("gms_persistent");
            assert ExitStamp.role(gms,gms+":unstable").equals("gms_unstable");
            assert ExitStamp.role(gms,"private").equals("gms_child");
            assert ExitStamp.role("private",gms).equals("other_guest");
            var ctx=new android.content.Context();
            var b=new android.os.Bundle();
            var app=new top.niunaijun.blackbox.entity.AppConfig();
            app.packageName=muse; app.processName=muse; app.bpid=1;
            b.profile="PRIVATE"; ExitStamp.attach(ctx,app,b);
            b.profile="abcdef"; b.number=0; ExitStamp.attach(ctx,app,b);
            b.number=12; android.os.Build.VERSION.SDK_INT=29; ExitStamp.attach(ctx,app,b);
            assert top.niunaijun.blackbox.DualWatch.exitLink==null;
            android.os.Build.VERSION.SDK_INT=35;
            ExitStamp.attach(ctx,app,b);
            String label="J123456789abcdef0P12";
            String row=ctx.am.rows.poll(3,java.util.concurrent.TimeUnit.SECONDS);
            assert row!=null && row.matches("MS15/1/muse_main/abcdef/"+label+"/[0-9]{13}");
            assert label.equals(top.niunaijun.blackbox.DualWatch.exitLink);
            ExitStamp.attach(ctx,app,b);
            b.epoch="0123456789abcdef";
            ExitStamp.attach(ctx,app,b);
            assert top.niunaijun.blackbox.DualWatch.exitLink==null;
            ctx.am.gate.countDown();
            assert "clear".equals(ctx.am.rows.poll(3,java.util.concurrent.TimeUnit.SECONDS));
            assert ctx.am.rows.isEmpty();
            System.out.println("PASS role categories, API gate, private fields, one stamp, service rebind and unavailable AMS");
        }
    }'''
}
with tempfile.TemporaryDirectory() as tmp:
    sources = [source]
    for cls, body in stubs.items():
        package, name = cls.rsplit('.',1)
        file = Path(tmp)/(name+'.java')
        file.write_text(f'package {package}; public {body}')
        sources.append(file)
    subprocess.run(['javac','-d',tmp,*sources],check=True)
    subprocess.run(['java','-ea','-cp',tmp,base+'proxy.GuestChecks'],check=True,timeout=15)
