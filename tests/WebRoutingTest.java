package top.niunaijun.blackbox.fake.service;

import android.app.Instrumentation;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import top.niunaijun.blackbox.*;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.Reflector;
import java.lang.reflect.Method;
import static top.niunaijun.blackbox.BlackBoxCore.*;

public class WebRoutingTest extends Instrumentation {
    static int request = -1;
    static boolean missing, denied;
    static Method api;
    static Intent sent;
    static final String URL = "https://example.invalid/articles/road?q=NEWS#section";
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public int startActivity(Object thread,String caller,String tag,Intent i,String type,
            IBinder token,String who,int code,int flags,Object profiler,Bundle options) {
        system++;
        check(i==sent && getHostPkg().equals(caller) && i.getComponent()==null && code==request);
        if(denied) throw new SecurityException();
        if(missing) throw new ActivityNotFoundException();
        return 0;
    }
    public ActivityResult launch(Object a,Object b,Object c,Object d,Intent i) throws Throwable {
        Object[] params={null,"com.facebook.aura",null,i,null,null,null,request,0,null,null};
        new ActivityManagerCommonProxy.StartActivity().hook(this,api,params);
        return null;
    }
    static Intent view(String url){return new Intent(Intent.ACTION_VIEW,Uri.parse(url));}
    static void test(String name,Intent i,boolean external) throws Exception {
        sent=i;
        system=virtual=queries=0;
        int flags=i.getFlags(); String url=i.getDataString();
        var m=Reflector.on(WebRoutingTest.class).method("launch",Object.class,Object.class,Object.class,Object.class,Intent.class);
        var result=ShareLaunch.invoke(m,new WebRoutingTest(),new Object[]{null,null,null,null,i});
        if(system!=(external?1:0)||virtual!=(external?0:1)||queries!=1)
            throw new AssertionError(name+" system="+system+" virtual="+virtual+" lookups="+queries);
        check(flags==i.getFlags() && url.equals(i.getDataString()) && ((missing||denied||virtualResult<0)==(result!=null)));
        System.out.println("PASS "+name);
    }
    static ResolveInfo handler(String host){
        ResolveInfo r=new ResolveInfo();
        r.activityInfo=new ActivityInfo();
        r.activityInfo.packageName="com.facebook.aura";
        r.activityInfo.name="Viewer";
        r.filter=new IntentFilter(Intent.ACTION_VIEW);
        r.filter.addDataScheme("https");
        r.filter.addDataScheme("http");
        if(host!=null) r.filter.addDataAuthority(host,null);
        return r;
    }
    public static void main(String[] args)throws Exception {
        api=WebRoutingTest.class.getMethod("startActivity",Object.class,String.class,String.class,
            Intent.class,String.class,IBinder.class,String.class,int.class,int.class,Object.class,Bundle.class);
        handler=handler(null);
        test("generic virtual handler yields to Android",view(URL),true);
        test("browsable article",view(URL).addCategory(Intent.CATEGORY_BROWSABLE),true);
        test("HTTP article",view("http://docs.example.invalid/news"),true);
        test("clear top article",view(URL).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),true);
        test("new document article",view(URL).addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT),true);
        test("single top and no history",view(URL).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_NO_HISTORY),true);
        test("article title code",view("https://example.invalid/articles/learn-to-code"),true);
        test("article title state",view("https://example.invalid/news/the-state-of-ai"),true);
        test("article callback",view("https://example.invalid/blog/learn-to-code?%63ode=abc"),false);
        test("article auth",view("https://example.invalid/news/login-with-code"),false);
        test("article token",view("https://example.invalid/news/oauth2-state"),false);
        test("require nonbrowser",view(URL).addFlags(0x400),true);
        test("require default",view(URL).addFlags(0x200),true);
        String post = "https://x.com/example/status/12345";
        handler=handler("x.com");
        test("article status",view(post).addFlags(0x600),true);
        test("article status with recents flag",view(post).addFlags(0x00800000),true);
        test("protected result",view(post).addFlags(0x02000000),false);
        test("status auth",view(post+"?state=test"),false);
        test("status explicit",view(post).setPackage("viewer"),false);
        test("status grant",view(post).addFlags(1),false);
        test("status extra",view(post).putExtra("session","test"),false);
        test("status spoof",view("https://x.com.invalid/example/status/12345"),false);
        test("status login",view("https://x.com/login/status/12345"),false);
        test("status path escape",view(post+"/../login"),false);
        test("status unknown flag",view(post).addFlags(0x8000),false);
        handler.filter=null;
        test("article status without resolved filter",view(post),true);
        virtualResult=-1;test("rejected virtual launch reports failure",view(URL),false);virtualResult=0;
        missing=true;test("restricted no handler",view(post).addFlags(0x400),true);missing=false;
        handler=handler(null);
        test("forward result",view(URL).addFlags(0x02000000),false);
        test("clear task",view(URL).addFlags(0x00008000),false);
        test("internal space",view("https://agent.meta.ai/space/room"),false);
        test("internal case and dot",view("https://Agent.Meta.AI./space/room"),false);
        test("login flow",view("https://id.example.invalid/oauth2/authorize"),false);
        test("encoded callback",view("https://example.invalid/read?%63ode=123"),false);
        test("fragment credentials",view("https://example.invalid/#access_token=test"),false);
        test("explicit target",view(URL).setPackage("viewer"),false);
        test("custom tabs extras",view(URL).putExtra("session","test"),false);
        test("URI grants",view(URL).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),false);
        test("non-web",view("demo://space/abc"),false);
        test("foreign category",view(URL).addCategory("private"),false);
        test("credentials",view("https://user@example.invalid/"),false);
        request=12; test("activity result",view(URL),false);request=-1;
        BActivityThread.pkg="other";test("other caller",view(URL),false);BActivityThread.pkg="com.facebook.aura";
        handler=handler("example.invalid");test("specific deep link",view(URL),false);
        handler=handler("*.invalid");test("domain pattern",view(URL),false);
        handler=handler("*");test("wildcard viewer",view(URL),true);
        handler.filter=null;test("unclassified filter",view(URL),false);
        handler=null;test("no virtual handler",view(URL),true);
        handler=handler(null); denied=true;test("browser refused, no retry",view(URL),true);denied=false;
        test("private address",view("https://127.0.0.1/private"),false);
        test("unusual port",view("https://example.invalid:8888/private"),false);
        test("product deep link",view("https://m.me/space"),false);
        test("double escaped callback",view("https://example.invalid/?%2563ode=x"),false);
        handler=handler(null); missing=true;test("browser unavailable, no retry",view(URL),true);
    }
}
