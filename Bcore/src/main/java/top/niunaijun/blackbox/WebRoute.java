package top.niunaijun.blackbox;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ResolveInfo;
import android.os.Build;

import top.niunaijun.blackbox.ShareLaunch.Stage;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Route eligible implicit links without letting a virtual viewer swallow them. */
public final class WebRoute {
    private WebRoute() {}

    private static final Pattern AUTH = Pattern.compile(
            "(?:^|[^a-z0-9])(?:oauth[0-9]*|oidc|sso|auth|authn|authz|authorize|authorization|" +
            "authenticate|authentication|login|logout|sign[-_]?in|sign[-_]?up|callback|redirect|" +
            "redirect_uri|redirect_url|return_to|client_id|response_type|code|code_challenge|" +
            "code_verifier|nonce|state|session|token|id_token|access_token|refresh_token|ticket|" +
            "password|magic[-_]?link|verify|samlrequest|samlresponse)(?:$|[^a-z0-9])");

    // Keep caller restrictions intact. Only Android can enforce REQUIRE_DEFAULT
    // and REQUIRE_NON_BROWSER correctly for an implicit external VIEW.
    private static final int VIEW_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK |
            Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP |
            Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_NO_HISTORY |
            Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS |
            Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT | Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER;

    private static final Pattern STATUS = Pattern.compile("/[A-Za-z0-9_]{1,15}/status/[0-9]{1,20}/?");

    // Only after exclude(): no component, extras, grants, result, login or local URL.
    private static boolean publicPost(URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getPort() == -1 &&
                (host.equals("x.com") || host.equals("www.x.com") ||
                 host.equals("twitter.com") || host.equals("www.twitter.com")) &&
                uri.getRawQuery() == null && uri.getRawFragment() == null &&
                STATUS.matcher(uri.getRawPath()).matches();
    }

    // A hyphenated article title can contain "code" or "state". Apply
    // this exception only in a public article slug, never in query, host,
    // fragment, encoded path separators, credentials or callback parameters.
    private static final Pattern TITLE = Pattern.compile(
            "^/(?:articles?|news|blog|posts?)/[a-z0-9]+(?:-[a-z0-9]+)+/?$");

    // Device sign-in opens a web page. Never forward arbitrary login flows,
    // callback parameters, encoded separators, fragments, ports or lookalike hosts.
    private static final Pattern DEVICE_PATH = Pattern.compile(
            "/(?:a/[A-Za-z0-9_-]{1,256}|admin/machines(?:/[A-Za-z0-9_-]{1,256})?)/?");

    private static boolean devicePage(URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                uri.getRawQuery() != null || uri.getRawFragment() != null) return false;
        String path = uri.getRawPath();
        if ("auth.openai.com".equalsIgnoreCase(uri.getRawAuthority())) {
            return "/codex/device".equals(path) || "/codex/device/".equals(path);
        }
        return "login.tailscale.com".equalsIgnoreCase(uri.getRawAuthority()) &&
                DEVICE_PATH.matcher(path).matches();
    }

    private static Stage exclude(Intent intent, String type, int requestCode) {
        if (requestCode != -1) return Stage.web_result;
        if (type != null) return Stage.web_type;
        if (!ShareLaunch.plainWeb(intent)) return Stage.web_changed;
        if ((intent.getFlags() & ~VIEW_FLAGS) != 0) return Stage.web_flags;
        if (Build.VERSION.SDK_INT >= 29 && intent.getIdentifier() != null) return Stage.web_identifier;
        Set<String> categories = intent.getCategories();
        if (categories != null) for (String category : categories) {
            if (!Intent.CATEGORY_DEFAULT.equals(category) && !Intent.CATEGORY_BROWSABLE.equals(category))
                return Stage.web_category;
        }
        URI uri = URI.create(intent.getDataString());
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0,host.length()-1);
        if (host.indexOf('.') < 0 || host.endsWith(".local") || host.endsWith(".localhost") ||
                host.endsWith(".internal") || host.endsWith(".lan") ||
                host.indexOf(':') >= 0 || Character.isDigit(host.charAt(host.length()-1)) ||
                uri.getPort() != -1 && uri.getPort() != 443 && uri.getPort() != 80) return Stage.web_local;
        for (String domain : INTERNAL) {
            if (host.equals(domain) || host.endsWith("." + domain)) return Stage.web_internal;
        }
        if (devicePage(uri)) return null;
        String decoded = uri.getSchemeSpecificPart() + "#" + uri.getFragment();
        if (decoded.indexOf('%') >= 0 || decoded.indexOf('\\') >= 0) return Stage.web_encoding;
        String path = uri.getRawPath().toLowerCase(Locale.ROOT);
        if (TITLE.matcher(path).matches() && uri.getRawQuery() == null && uri.getRawFragment() == null) {
            decoded = host + path.replaceAll("-(?:code|state)(?=-|/?$)", "-topic");
        }
        return AUTH.matcher(decoded.toLowerCase(Locale.ROOT)).find() ? Stage.web_auth : null;
    }

    private static final String[] INTERNAL = {
            "meta.ai", "meta.com", "facebook.com", "fb.com", "fb.me", "instagram.com",
            "messenger.com", "m.me", "muse.ai"
    };

    public static boolean candidate(Intent intent, String type, int requestCode) {
        if (!ShareLaunch.currentWeb(intent)) return false;
        Stage reason;
        try {
            reason = exclude(intent,type,requestCode);
        } catch (RuntimeException | LinkageError unavailable) {
            reason = Stage.web_unknown;
        }
        if (reason != null) ShareLaunch.webReason(intent,reason);
        else if ((intent.getFlags() & ~Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            ShareLaunch.webReason(intent,Stage.web_compat_flags);
        return reason == null;
    }

    private static final int REQUIRE = Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER |
            Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT;
    // Android 11+ ActivityManager start results mapped to ActivityNotFoundException.
    private static final int INTENT_NOT_RESOLVED = -91, CLASS_NOT_FOUND = -92;

    // Only called after candidate() and selection of the system route. Preserve
    // the app-link probe. Instrumentation converts a negative start result to
    // an exception *after* this proxy returns, so check the raw result here too.
    public static Object launchArticle(Intent intent, Method method, Object receiver, Object[] args,
                                       int index) throws Throwable {
        int flags = intent.getFlags();
        int required = flags & REQUIRE;
        if (Build.VERSION.SDK_INT < 30 || required == 0 || !ShareLaunch.currentWeb(intent) ||
                index < 0 || index >= args.length || args[index] != intent) {
            return ShareLaunch.dispatch(intent,method,receiver,args);
        }
        ShareLaunch.webReason(intent,required == REQUIRE ? Stage.web_both_required :
                required == Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER ?
                        Stage.web_non_browser : Stage.web_default_only);
        // Snapshot exactly what was approved. Never change the sender's Intent
        // or run resolution again inside the clone.
        Intent browser = new Intent(intent);
        browser.removeFlags(REQUIRE);
        try {
            Object result = ShareLaunch.dispatch(intent,method,receiver,args);
            if (!Integer.valueOf(INTENT_NOT_RESOLVED).equals(result) &&
                    !Integer.valueOf(CLASS_NOT_FOUND).equals(result)) return result;
        } catch (InvocationTargetException error) {
            if (!(error.getCause() instanceof ActivityNotFoundException)) throw error;
        }
        ShareLaunch.webReason(intent,Stage.web_no_match);
        Object[] retry = args.clone();
        retry[index] = browser;
        ShareLaunch.webReason(intent,Stage.web_browser_retry);
        // Same attempt, caller, task, categories, URI and options. Terminal
        // errors propagate to the existing single failure handler.
        return ShareLaunch.dispatch(intent,method,receiver,retry);
    }

    public static boolean preferSystem(Intent intent, ResolveInfo match) {
        try {
            URI uri = URI.create(intent.getDataString());
            if (devicePage(uri)) return true;
            if (publicPost(uri)) {
                ShareLaunch.webReason(intent,Stage.web_public_post);
                return true;
            }
            // Only eligible implicit links reach this method. An empty
            // resolution from another profile cannot supply a component.
            if (match == null || match.activityInfo == null || match.activityInfo.packageName == null ||
                    match.activityInfo.packageName.isEmpty() || match.activityInfo.name == null ||
                    match.activityInfo.name.isEmpty()) {
                ShareLaunch.webReason(intent,Stage.web_missing_target);
                return true;
            }
            if (match.filter == null) return false;
            IntentFilter f = match.filter;
            if (!f.hasDataScheme(uri.getScheme()) ||
                    f.countDataPaths() != 0 || f.countDataSchemeSpecificParts() != 0) return false;
            // A domain-specific match might be a deep link, even from another guest.
            return f.countDataAuthorities() == 0 || (f.countDataAuthorities() == 1 &&
                    "*".equals(f.getDataAuthority(0).getHost()) && f.getDataAuthority(0).getPort() < 0);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }
}
