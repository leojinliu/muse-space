package top.niunaijun.blackbox;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.compat.StartActivityCompat;
import static top.niunaijun.blackbox.ShareLaunch.Stage.*;

/** A real camera cannot be given a write grant to an in-process guest provider. */
public final class CameraRoute {
    private static final String MUSE = "com.facebook.aura";
    private CameraRoute() {}

    static boolean owns(Uri uri) {
        if (!"content".equals(uri.getScheme()) || uri.getAuthority() == null ||
                uri.getUserInfo() != null || uri.getFragment() != null) return false;
        for (ProviderInfo p : BActivityThread.getProviders()) {
            if (p != null && MUSE.equals(p.packageName) && !p.exported &&
                    p.grantUriPermissions && p.authority != null) {
                for (String name : p.authority.split(";")) if (name.equals(uri.getAuthority())) return true;
            }
        }
        return false;
    }

    // Keep the system's resultTo token, resultWho, requestCode and caller task.
    // Only claim ordinary implicit capture-for-result calls from Muse.
    public static Object[] prepare(Intent i, Object[] args) {
        if (!MediaStore.ACTION_IMAGE_CAPTURE.equals(i.getAction()) ||
                !MUSE.equals(BActivityThread.getAppPackageName())) return null;
        int owner = ShareLaunch.cameraOwner(), number = ShareLaunch.cameraAttempt();
        ShareLaunch.record(camera_request, owner, number);
        try {
            int pos = StartActivityCompat.getIntentIndex();
            String host = BlackBoxCore.getHostPkg();
            if ((pos == 2 || pos == 3) && args.length > StartActivityCompat.getRequestCodeIndex() &&
                    args[pos] == i && (MUSE.equals(args[1]) || host.equals(args[1])) &&
                    StartActivityCompat.getResultTo(args) != null && StartActivityCompat.getRequestCode(args) >= 0 &&
                    StartActivityCompat.getResolvedType(args) == null && i.getComponent() == null &&
                    i.getPackage() == null && i.getSelector() == null && i.getType() == null &&
                    i.getData() == null && i.getCategories() == null &&
                    (i.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) == 0) {
                Object output = i.hasExtra(MediaStore.EXTRA_OUTPUT) ? i.getParcelableExtra(MediaStore.EXTRA_OUTPUT) : null;
                boolean preview = !i.hasExtra(MediaStore.EXTRA_OUTPUT);
                if ((preview || output instanceof Uri && owns((Uri) output)) &&
                        (i.getClipData() == null || !preview && i.getClipData().getItemCount() == 1 &&
                         output.equals(i.getClipData().getItemAt(0).getUri()))) {
                    Bundle extras = new Bundle();
                    extras.putInt("owner", owner);
                    extras.putInt("number", number);
                    extras.putBoolean("preview", preview);
                    ShareLaunch.record(preview ? camera_preview_request : camera_output_request, owner, number);
                    if (!preview) extras.putBinder("target", new Target((Uri) output, owner, number));
                    Object[] call = args.clone();
                    call[1] = host;
                    if (pos == 3) call[2] = null;
                    Intent bridge = new Intent().setClassName(host, CameraCaptureActivity.class.getName()).putExtras(extras);
                    bridge.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    call[pos] = bridge;
                    ShareLaunch.record(camera_bridge, owner, number);
                    return call;
                }
            }
        } catch (RuntimeException malformed) {
            // Preserve the original platform handling for unrecognised calls.
        }
        ShareLaunch.record(camera_original, owner, number);
        return null;
    }

    private static final class Target extends ICameraTarget.Stub {
        private final Uri uri;
        private final int user = BActivityThread.getUserId();
        private final AtomicBoolean used = new AtomicBoolean();
        private final int owner, number;
        Target(Uri uri, int owner, int number) {
            this.uri = uri;
            this.owner = owner;
            this.number = number;
        }

        private boolean reject(ShareLaunch.Stage stage) {
            ShareLaunch.record(stage, owner, number);
            return false;
        }

        // Runs on a guest Binder worker. Do not open the target until confirmation.
        @Override public boolean save(ParcelFileDescriptor source) {
            if (source == null) return false;
            try (ParcelFileDescriptor.AutoCloseInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(source)) {
                if (!used.compareAndSet(false,true) || user != BActivityThread.getUserId() ||
                        !MUSE.equals(BActivityThread.getAppPackageName()) || !owns(uri)) return reject(camera_target_changed);
                long size = source.getStatSize();
                if (!CaptureCopy.validSize(size)) return false;
                Context app = BActivityThread.getApplication();
                try (ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(uri, "rw")) {
                    if (fd == null) return reject(camera_target_unavailable);
                    StructStat st = Os.fstat(fd.getFileDescriptor());
                    if (!OsConstants.S_ISREG(st.st_mode) || st.st_size != 0 || st.st_nlink != 1) return reject(camera_target_unsafe);
                    try (ParcelFileDescriptor.AutoCloseOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                        try {
                            CaptureCopy.write(in, out, size);
                        } catch (IOException failure) {
                            Os.ftruncate(fd.getFileDescriptor(), 0);
                            return reject(camera_write_failed);
                        }
                    }
                }
                return true;
            } catch (Exception unavailable) { return reject(camera_target_unavailable); }
        }
    }
}
