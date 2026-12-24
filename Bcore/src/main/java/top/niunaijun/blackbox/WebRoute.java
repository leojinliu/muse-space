package top.niunaijun.blackbox;

import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Only ordinary, implicit article links may bypass a catch-all virtual viewer. */
public final class WebRoute {
    private WebRoute() {}

    private static final Pattern AUTH = Pattern.compile(
            "(?:^|[^a-z0-9])(?:oauth[0-9]*|oidc|sso|auth|authn|authz|authorize|authorization|" +
            "authenticate|authentication|login|logout|sign[-_]?in|sign[-_]?up|callback|redirect|" +
            "redirect_uri|redirect_url|return_to|client_id|response_type|code|code_challenge|" +
            "code_verifier|nonce|state|session|token|id_token|access_token|refresh_token|ticket|" +
            "password|magic[-_]?link|verify|samlrequest|samlresponse)(?:$|[^a-z0-9])");

    static boolean article(Intent intent) {
        if (!ShareLaunch.plainWeb(intent)) return false;
        if ((intent.getFlags() & ~Intent.FLAG_ACTIVITY_NEW_TASK) != 0 ||
                (Build.VERSION.SDK_INT >= 29 && intent.getIdentifier() != null)) return false;
        Set<String> categories = intent.getCategories();
        if (categories != null) for (String category : categories) {
            if (!Intent.CATEGORY_DEFAULT.equals(category) && !Intent.CATEGORY_BROWSABLE.equals(category))
                return false;
        }
        // Inspect decoded components only for exclusions. Never reconstruct or log the URL.
        URI uri = URI.create(intent.getDataString());
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0,host.length()-1);
        if (host.indexOf('.') < 0 || host.endsWith(".local") || host.endsWith(".localhost") ||
                host.endsWith(".internal") || host.endsWith(".lan") ||
                host.indexOf(':') >= 0 || Character.isDigit(host.charAt(host.length()-1)) ||
                uri.getPort() != -1 && uri.getPort() != 443 && uri.getPort() != 80) return false;
        for (String domain : INTERNAL) {
            if (host.equals(domain) || host.endsWith("." + domain)) return false;
        }
        String decoded = uri.getSchemeSpecificPart() + "#" + uri.getFragment();
        return decoded.indexOf('%') < 0 && decoded.indexOf('\\') < 0 &&
                !AUTH.matcher(decoded.toLowerCase(Locale.ROOT)).find();
    }

    private static final String[] INTERNAL = {
            "meta.ai", "meta.com", "facebook.com", "fb.com", "fb.me", "instagram.com",
            "messenger.com", "m.me", "muse.ai"
    };

    public static boolean candidate(Intent intent, String type, int requestCode) {
        try {
            return requestCode == -1 && type == null && ShareLaunch.currentWeb(intent) && article(intent);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    public static boolean preferSystem(Intent intent, ResolveInfo match) {
        if (match == null || match.activityInfo == null || match.filter == null) return false;
        try {
            IntentFilter f = match.filter;
            if (!f.hasDataScheme(URI.create(intent.getDataString()).getScheme()) ||
                    f.countDataPaths() != 0 || f.countDataSchemeSpecificParts() != 0) return false;
            // A domain-specific match might be a deep link, even from another guest.
            return f.countDataAuthorities() == 0 || (f.countDataAuthorities() == 1 &&
                    "*".equals(f.getDataAuthority(0).getHost()) && f.getDataAuthority(0).getPort() < 0);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }
}
