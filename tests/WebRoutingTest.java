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
    static int firstCode, retryCode, expectedCalls = 1, expectedQueries = 1;
    static boolean retryMissing;
    static final int NON_BROWSER = Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER;
    static final int DEFAULT = Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT;
    static boolean missing, denied;
    static Method api;
    static Intent sent;
    static final String URL = "https://example.invalid/articles/road?q=NEWS#section";
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public int startActivity(Object thread,String caller,String tag,Intent i,String type,
            IBinder token,String who,int code,int flags,Object profiler,Bundle options) {
        system++;
        check(getHostPkg().equals(caller) && i.getComponent()==null && code==request);
        if (system == 2) {
            check(expectedCalls == 2 && i != sent && i.getPackage() == null);
            check(i.getAction().equals(sent.getAction()) && i.getDataString().equals(sent.getDataString()));
            check(java.util.Objects.equals(i.getCategories(),sent.getCategories()));
            check(i.getFlags() == (sent.getFlags() & ~(NON_BROWSER | DEFAULT)));
            if (retryMissing) throw new ActivityNotFoundException();
            return retryCode;
        }
        check(system == 1 && i == sent);
        if(denied) throw new SecurityException();
        if(missing) throw new ActivityNotFoundException();
        return firstCode;
    }
    public ActivityResult launch(Object a,Object b,Object c,Object d,Intent i) throws Throwable {
        Object[] params={null,"com.facebook.aura",null,i,null,null,null,request,0,null,null};
        Object start=new ActivityManagerCommonProxy.StartActivity().hook(this,api,params);
        // Android checks the proxy's final start result after the hook returns.
        if (Integer.valueOf(-91).equals(start) || Integer.valueOf(-92).equals(start))
            throw new ActivityNotFoundException();
        if (Integer.valueOf(-94).equals(start)) throw new SecurityException();
        return null;
    }
    static Intent view(String url){return new Intent(Intent.ACTION_VIEW,Uri.parse(url));}
    static void test(String name,Intent i,boolean external) throws Exception {
        sent=i;
        system=virtual=queries=0;
        int flags=i.getFlags(); String url=i.getDataString();
        var m=Reflector.on(WebRoutingTest.class).method("launch",Object.class,Object.class,Object.class,Object.class,Intent.class);
        int lastCode=expectedCalls==2?retryCode:firstCode;
        boolean failed=retryMissing||(missing && expectedCalls==1)||denied||virtualResult<0
                ||lastCode==-91||lastCode==-92||lastCode==-94;
        boolean handled=false;
        try {
            var result=ShareLaunch.invoke(m,new WebRoutingTest(),new Object[]{null,null,null,null,i});
            handled=result!=null;
            check(!failed || ShareLaunch.plainWeb(i) || virtualResult<0);
        } catch (Exception wrapped) {
            // Targeted and permission-bearing launches retain the caller's original failure.
            check(!ShareLaunch.plainWeb(i) && lastCode==-91);
            Throwable cause=wrapped;
            while(cause.getCause()!=null) cause=cause.getCause();
            check(cause instanceof ActivityNotFoundException);
            handled=true;
        }
        if(system!=(external?expectedCalls:0)||virtual!=(external?0:1)||queries!=expectedQueries)
            throw new AssertionError(name+" system="+system+" virtual="+virtual+" lookups="+queries);
        check(flags==i.getFlags() && url.equals(i.getDataString()) && failed==handled);
        System.out.println("PASS "+name);
    }
    static void retry(String name, Intent i, int failure) throws Exception {
        expectedCalls=2;
        firstCode=failure;
        missing=failure==0;
        try {test(name,i,true);}
        finally {expectedCalls=1;firstCode=retryCode=0;missing=retryMissing=false;}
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
        handler=new ResolveInfo();
        test("profile without visible activity opens browser",view("https://www.example.nz"),true);
        retry("incomplete match with browser restriction",view(URL).addFlags(NON_BROWSER),-91);
        handler=handler("example.invalid");
        handler.activityInfo.name=null;
        test("virtual activity missing name",view(URL),true);
        handler.activityInfo.name="Viewer";handler.activityInfo.packageName="";
        test("virtual activity missing package",view(URL),true);
        handler=handler("example.invalid");handler.filter=null;
        test("real component with missing filter stays private",view(URL),false);
        handler=handler(null);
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
        retryMissing=true;
        retry("status missing browser stops after one fallback",view(post).addFlags(NON_BROWSER),0);
        test("status primary succeeds, no browser duplicate",view(post).addFlags(NON_BROWSER),true);
        String topic="https://linux.do/t/topic/1234567";
        handler=handler(null);
        retry("chat ordinary topic without nonbrowser handler",view(topic).addFlags(NON_BROWSER),-91);
        retryCode=3;
        retry("Space returns to reused browser preserving flags and category",
                view(topic).addFlags(DEFAULT|NON_BROWSER|Intent.FLAG_ACTIVITY_NEW_TASK|
                        Intent.FLAG_ACTIVITY_CLEAR_TOP).addCategory(Intent.CATEGORY_BROWSABLE),-92);
        retry("missing raised as exception",view(topic).addFlags(DEFAULT),0);
        retry("HTTP topic from space",view("http://example.invalid/t/topic/41").addFlags(NON_BROWSER),-91);
        retryCode=-91;
        retry("second negative never loops",view(topic).addFlags(DEFAULT),-91);
        retryCode=-94;
        retry("retry access denied never loops",view(topic).addFlags(NON_BROWSER),-92);
        retry("status browser fallback after raw reject",view(post).addFlags(DEFAULT|NON_BROWSER),-91);
        firstCode=2;
        test("existing app task reused without duplicate launch",view(post).addFlags(NON_BROWSER),true);
        firstCode=0;
        handler=null;
        retry("no virtual match still allows browser",view(topic).addFlags(NON_BROWSER),-91);
        firstCode=-94;
        test("permission rejection never retried",view(topic).addFlags(NON_BROWSER),true);
        firstCode=-96;
        test("unrelated negative result never retried",view(topic).addFlags(DEFAULT),true);
        firstCode=-91;
        test("unrestricted missing handler not retried",view(topic),true);
        test("auth restriction untouched",view(topic+"?access_token=test").addFlags(NON_BROWSER),true);
        test("internal callback restriction untouched",view("https://m.me/space/abc").addFlags(DEFAULT),true);
        test("local URL restriction untouched",view("https://127.0.0.1/").addFlags(DEFAULT),true);
        expectedQueries=2; // Secondary package-specific lookup for targeted requests.
        test("custom tabs restriction untouched",view(topic).addFlags(NON_BROWSER).putExtra("session","test"),true);
        test("attachment restriction untouched",view(topic).addFlags(NON_BROWSER|1),true);
        expectedQueries=1;
        request=2;test("for-result restriction untouched",view(topic).addFlags(DEFAULT),true);request=-1;
        firstCode=0;
        denied=true;test("security exception never retried",view(topic).addFlags(NON_BROWSER),true);denied=false;
        handler=handler(null);
        test("forward result",view(URL).addFlags(0x02000000),false);
        test("clear task",view(URL).addFlags(0x00008000),false);
        test("internal space",view("https://agent.meta.ai/space/room"),false);
        test("internal case and dot",view("https://Agent.Meta.AI./space/room"),false);
        // Synthetic URLs only. This fixture has no network or real device credentials.
        String codex="https://auth.openai.com/codex/device";
        test("Codex device sign-in",view(codex),true);
        test("Codex device trailing slash",view("https://AUTH.OPENAI.COM/codex/device/"),true);
        retry("Codex browser fallback",view(codex).addFlags(NON_BROWSER),-91);
        retry("Codex missing activity",view(codex).addFlags(DEFAULT),0);
        handler=handler("auth.openai.com");
        test("Codex device bypasses virtual handler",view(codex),true);
        handler=handler(null);
        for(String other:new String[]{"http://auth.openai.com/codex/device",
                "https://auth.openai.com.example.invalid/codex/device",
                "https://auth.openai.com:443/codex/device","https://user@auth.openai.com/codex/device",
                "https://auth.openai.com/codex%2Fdevice","https://auth.openai.com/oauth/authorize",
                codex+"?state=test",codex+"?",codex+"#test",codex+"#",codex+"/callback",codex+"/../device"})
            test("restricted device URL",view(other),false);
        test("Codex explicit",view(codex).setPackage("viewer"),false);
        test("Codex extras",view(codex).putExtra("session","test"),false);
        request=12;test("Codex for result",view(codex),false);request=-1;
        denied=true;test("Codex denial",view(codex).addFlags(NON_BROWSER),true);denied=false;
        String deviceHost="https://login.tailscale.com";
        String device=deviceHost+"/a/fixture-only_123";
        test("device card escapes generic virtual viewer",view(device),true);
        test("device management",view(deviceHost+"/admin/machines"),true);
        test("device detail",view(deviceHost+"/admin/machines/fixture-123/"),true);
        test("case-insensitive device host",view("https://LOGIN.TAILSCALE.COM/a/fixture"),true);
        retry("device without matching app retries once",view(device).addFlags(NON_BROWSER),-91);
        denied=true;test("device security refusal never retried",view(device).addFlags(NON_BROWSER),true);denied=false;
        handler=handler("login.tailscale.com");
        test("device cannot be claimed by a virtual handler",view(device),true);
        handler.filter=null;test("device handler lacks filter",view(device),true);
        handler=handler(null);
        test("device http",view("http://login.tailscale.com/a/fixture"),false);
        test("device port",view(deviceHost+":443/a/fixture"),false);
        test("device spoofed host",view(deviceHost+".example.invalid/a/fixture"),false);
        test("device subdomain",view("https://x.login.tailscale.com/a/fixture"),false);
        test("device userinfo",view("https://spoof@login.tailscale.com/a/fixture"),false);
        test("device callback",view(deviceHost+"/oauth/callback"),false);
        test("device query",view(device+"?redirect_uri=test"),false);
        test("device fragment",view(device+"#token=test"),false);
        test("device encoded slash",view(device+"%2fother"),false);
        test("device traversal",view(device+"/../other"),false);
        test("device missing identifier",view(deviceHost+"/a/"),false);
        test("device explicit",view(device).setPackage("viewer"),false);
        test("device extras",view(device).putExtra("session","test"),false);
        test("device grant",view(device).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),false);
        request=12;test("device activity result",view(device),false);request=-1;
        BActivityThread.pkg="other";test("device other app",view(device),false);BActivityThread.pkg="com.facebook.aura";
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
