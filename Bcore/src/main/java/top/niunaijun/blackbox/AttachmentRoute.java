package top.niunaijun.blackbox;

import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.compat.StartActivityCompat;

/** Recognise only implicit file picks for a result. Leave shares, camera and web intents alone. */
public final class AttachmentRoute {
    private static final String MUSE = "com.facebook.aura";
    private AttachmentRoute() {}

    public static Object[] prepare(Intent outer, Object[] args) {
        if (outer == null) return null;
        String action = outer.getAction();
        if (!pick(action) && !Intent.ACTION_CHOOSER.equals(action)) return null;
        try {
            if (!MUSE.equals(BActivityThread.getAppPackageName()) || !implicit(outer)) return null;
            Intent pick = outer;
            if (Intent.ACTION_CHOOSER.equals(action)) {
                pick = outer.getParcelableExtra(Intent.EXTRA_INTENT);
                if (pick == null || !pick(pick.getAction()) || !implicit(pick)) return null;
            }
            int pos = StartActivityCompat.getIntentIndex();
            String host = BlackBoxCore.getHostPkg();
            if ((pos != 2 && pos != 3) || args.length <= StartActivityCompat.getRequestCodeIndex()
                    || args[pos] != outer || !(MUSE.equals(args[1]) || host.equals(args[1]))
                    || StartActivityCompat.getResultTo(args) == null
                    || StartActivityCompat.getRequestCode(args) < 0) return null;

            // Copy filters only. No nested intents, output targets, initial URIs or guest grants.
            Bundle input = new Bundle();
            input.putBinder("life", new Binder());
            input.putInt("pid", Process.myPid());
            input.putString("mime", pick.getType() == null ? "*/*" : pick.getType());
            input.putStringArray(Intent.EXTRA_MIME_TYPES, pick.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
            input.putBoolean(Intent.EXTRA_ALLOW_MULTIPLE, pick.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
            input.putBoolean(Intent.EXTRA_LOCAL_ONLY, pick.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false));
            Object[] call = args.clone();
            call[1] = host;
            if (pos == 3) call[2] = null;
            call[pos] = new Intent().setClassName(host, AttachmentActivity.class.getName())
                    .putExtras(input).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
            call[pos + 1] = null; // the private activity itself has no resolved MIME type
            return call;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static boolean pick(String action) {
        return Intent.ACTION_OPEN_DOCUMENT.equals(action) || Intent.ACTION_GET_CONTENT.equals(action);
    }

    private static boolean implicit(Intent i) {
        return i.getComponent() == null && i.getPackage() == null && i.getSelector() == null
                && i.getData() == null && i.getClipData() == null && !i.hasExtra(android.provider.MediaStore.EXTRA_OUTPUT)
                && (i.getFlags() & (Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_FORWARD_RESULT)) == 0;
    }
}
