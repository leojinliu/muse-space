"""Exercise the production restart probe with controllable main and timer queues."""
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

src=Path(__file__).resolve().parents[1]/'Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/ResumeProbe.java'
package='package top.niunaijun.blackbox.core.system.notification;'
files={
'Activity':'package android.app; public class Activity {}',
'Looper':'package android.os; public class Looper {public static Looper getMainLooper(){return null;}}',
'Handler':'''package android.os; public class Handler {
 public Handler(Looper l){}
 public static Runnable queued;
 public void postDelayed(Runnable r,long delay){assert delay==600;queued=r;}
}''',
'NotificationChecks':package+'''
public class NotificationChecks {
 public enum Client{restart_begin,restart_main_slow,resume_main_slow,resume_queue_slow,resume_responsive,resume_recovered}
 static Client last;static int count;
 public static void client(Client c){last=c;count++;}
}''',
'ProbeTest':package+'''
import android.app.Activity;
import android.os.Handler;
import static top.niunaijun.blackbox.core.system.notification.NotificationChecks.*;
import static top.niunaijun.blackbox.core.system.notification.ResumeProbe.*;
public class ProbeTest {
 static void fire()throws Exception{
    var field=ResumeProbe.class.getDeclaredField("current");field.setAccessible(true);
    var method=ResumeProbe.class.getDeclaredMethod("check");method.setAccessible(true);
    method.invoke(field.get(null));
 }
 public static void main(String[] args)throws Exception{
   var a=new Activity();var b=new Activity();
   entering(a); returned(a);
   assert count==0 && Handler.queued==null;
   restart(a);assert last==Client.restart_begin;fire();assert last==Client.restart_main_slow;
   entering(a);returned(a);Handler.queued.run();assert last==Client.resume_recovered;
   System.out.println("PASS cold launch ignored and slow warm restart recovered");
   restart(a);entering(a);fire();assert last==Client.resume_main_slow;
   returned(a);cancel(a);int n=count;Handler.queued.run();assert n==count;
   System.out.println("PASS resume phase and stopped activity cancellation");
   restart(a);entering(a);returned(a);fire();assert last==Client.resume_queue_slow;
   var stale=Handler.queued;restart(b);cancel(a);entering(b);returned(b);
   stale.run();assert last==Client.restart_begin;
   Handler.queued.run();assert last==Client.resume_responsive;
   System.out.println("PASS slow main queue, no stale ack across tasks, clean warm restart");
   System.exit(0);
 }
}'''
}
with TemporaryDirectory() as temp:
    dest=Path(temp)
    for name,body in files.items():
        (dest/(name+'.java')).write_text(body)
    subprocess.run(['javac','-proc:none','-d',temp,src,*dest.glob('*.java')],check=True)
    subprocess.run(['java','-ea','-cp',temp,'top.niunaijun.blackbox.core.system.notification.ProbeTest'],check=True,timeout=18)
