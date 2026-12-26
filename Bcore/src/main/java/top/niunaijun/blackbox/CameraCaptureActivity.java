package top.niunaijun.blackbox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import java.io.FileOutputStream;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import java.io.File;
import java.io.IOException;

import top.niunaijun.blackbox.fake.provider.FileProvider;
import static top.niunaijun.blackbox.ShareLaunch.Stage.*;

/** Private host activity. Only the system camera sees the temporary file grant. */
public final class CameraCaptureActivity extends Activity {
    private static final int PERMISSION = 20, CAPTURE = 21;
    private static final int GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private ICameraTarget target;
    private File image;
    private Uri grant;
    private CopyJob job;
    private boolean preview;
    private AlertDialog review;
    private boolean reviewing;

    private void note(ShareLaunch.Stage stage) {
        ShareLaunch.record(stage, getIntent().getIntExtra("owner",0), getIntent().getIntExtra("number",0));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Suppress only the relay's own transitions. Leave the camera and
        // permission UI in control of their windows and result lifecycles.
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        }
        setResult(RESULT_CANCELED);
        Bundle args = getIntent().getExtras();
        if (args == null || args.getInt("number") <= 0) { finish(); return; }
        preview = args.getBoolean("preview");
        target = ICameraTarget.Stub.asInterface(args.getBinder("target"));
        if (!preview && target == null) { finish(); return; }
        if (state != null) {
            job = (CopyJob)getLastNonConfigurationInstance();
            if (job != null) { job.attach(this); return; }
            String name = state.getString("photo");
            if (name != null && name.matches("capture-[-0-9]+[.]jpg")) {
                image = new File(directory(), name);
                grant = uri(image);
            }
            // Do not launch again on rotation, permission UI or process recreation.
            if (state.getBoolean("copying")) fail(camera_copy_failed);
            else if (state.getBoolean("reviewing")) {
                revoke();
                confirmFile();
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            note(camera_permission);
            requestPermissions(new String[]{Manifest.permission.CAMERA}, PERMISSION);
        } else launch();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code,names,results);
        if (code != PERMISSION) return;
        if (results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED) launch();
        else fail(camera_denied);
    }

    private File directory() { return new File(getCacheDir(), "muse-camera"); }
    private Uri uri(File f) { return FileProvider.getUriForFile(this, getPackageName()+".blackbox.FileProvider", f); }

    private void launch() {
        try {
            Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            if (!preview) {
                File dir = directory();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) {
                    if (f.getName().matches("capture-[-0-9]+[.]jpg") &&
                            f.lastModified() < System.currentTimeMillis()-86400000L) f.delete();
                }
                image = File.createTempFile("capture-", ".jpg", dir);
                grant = uri(image);
                camera.putExtra(MediaStore.EXTRA_OUTPUT,grant);
                camera.setClipData(ClipData.newRawUri("",grant));
                camera.addFlags(GRANT);
            }
            startActivityForResult(camera, CAPTURE);
            note(camera_dispatched);
        } catch (ActivityNotFoundException missing) {
            fail(camera_unavailable);
        } catch (SecurityException denied) {
            fail(camera_denied);
        } catch (IOException | RuntimeException error) {
            fail(camera_failed);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CAPTURE || job != null || reviewing || isFinishing()) return;
        revoke();
        if (result != RESULT_OK) {
            // Some cameras write the requested file but report cancellation.
            // Never treat those bytes as permission to attach a photo.
            if (result == RESULT_CANCELED && !preview && image != null &&
                    CaptureCopy.validSize(image.length())) confirmFile();
            else fail(camera_cancelled);
            return;
        }
        note(camera_result_ok);
        if (preview) {
            Bitmap small = thumbnail(data);
            if (small == null) { fail(camera_empty); return; }
            setResult(RESULT_OK,new Intent().putExtra("data",small));
            note(camera_preview);
            finish();
            return;
        }
        if (image == null) { fail(camera_empty); return; }
        Bitmap fallback = null;
        if (image.length() == 0) {
            // Only consume an in-memory thumbnail from a confirmed capture.
            // Never follow an arbitrary URI supplied by another application.
            fallback = thumbnail(data);
            if (fallback == null) { fail(camera_empty); return; }
            note(camera_bitmap_only);
        } else if (!CaptureCopy.validSize(image.length())) { fail(camera_empty); return; }
        copy(fallback);
    }

    private static Bitmap thumbnail(Intent data) {
        try {
            Object value = data == null ? null : data.getParcelableExtra("data");
            if (value instanceof Bitmap) {
                Bitmap bitmap = (Bitmap)value;
                if (!bitmap.isRecycled() && bitmap.getWidth() > 0 && bitmap.getHeight() > 0 &&
                        (long)bitmap.getWidth()*bitmap.getHeight() <= 4194304L) return bitmap;
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    private void confirmFile() {
        if (image == null || !CaptureCopy.validSize(image.length())) { fail(camera_cancelled); return; }
        reviewing = true;
        note(camera_review_file);
        boolean zh = "zh".equals(java.util.Locale.getDefault().getLanguage());
        review = new AlertDialog.Builder(this)
                .setTitle(zh ? "要把刚拍的照片附到聊天吗？" : "Attach this photo to the chat?")
                .setMessage(zh ? "相机返回了取消，但留下了照片文件。丢弃后将删除临时照片。" :
                        "The camera reported cancellation but left a photo file. Discard deletes the temporary photo.")
                .setNegativeButton(zh ? "丢弃" : "Discard", (dialog, which) -> decide(false))
                .setPositiveButton(zh ? "添加到聊天" : "Attach", (dialog, which) -> decide(true))
                .setOnCancelListener(dialog -> decide(false))
                .show();
    }

    private void decide(boolean attach) {
        if (!reviewing || isFinishing()) return;
        reviewing = false;
        if (!attach) { fail(camera_review_drop); return; }
        note(camera_review_accept);
        copy(null);
    }

    private void copy(Bitmap fallback) {
        job = new CopyJob(image, target, fallback);
        job.attach(this);
        new Thread(job, "CameraReturn").start();
    }

    @SuppressWarnings("deprecation")
    @Override public void finish() {
        super.finish();
        if (Build.VERSION.SDK_INT < 34) overridePendingTransition(0, 0);
    }

    private void revoke() {
        if (grant != null) {
            try { revokeUriPermission(grant, GRANT); } catch (RuntimeException ignored) {}
            grant = null;
        }
    }

    private void fail(ShareLaunch.Stage stage) { note(stage); finish(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (image != null) state.putString("photo",image.getName());
        state.putBoolean("copying",job != null);
        state.putBoolean("reviewing",reviewing);
    }

    @Override public Object onRetainNonConfigurationInstance() { return job; }

    @Override protected void onDestroy() {
        reviewing = false;
        if (review != null) review.dismiss();
        if (job != null) job.detach(this);
        if (isFinishing()) {
            revoke();
            if (image != null && job == null) image.delete();
        }
        super.onDestroy();
    }

    // Retain the in-flight copy but never the destroyed Activity on rotation.
    private static final class CopyJob implements Runnable {
        final File image;
        final ICameraTarget target;
        private CameraCaptureActivity owner;
        private final Bitmap fallback;
        private ShareLaunch.Stage outcome;
        CopyJob(File file, ICameraTarget target, Bitmap fallback) {
            this.image = file;
            this.target = target;
            this.fallback = fallback;
        }
        void detach(CameraCaptureActivity activity) { if (owner == activity) owner = null; }
        void attach(CameraCaptureActivity activity) { owner = activity; deliver(); }
        void deliver() {
            if (owner == null || outcome == null || owner.isFinishing()) return;
            owner.note(outcome);
            if (outcome == camera_saved) owner.setResult(RESULT_OK, new Intent());
            owner.finish();
            owner = null;
        }
        private ShareLaunch.Stage write() throws Exception {
            if (fallback != null) {
                try (FileOutputStream out = new FileOutputStream(image)) {
                    if (!fallback.compress(Bitmap.CompressFormat.JPEG, 95, out)) return camera_invalid_image;
                }
            }
            if (!CaptureCopy.validSize(image.length())) return camera_invalid_image;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(image.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return camera_invalid_image;
            try (ParcelFileDescriptor in = ParcelFileDescriptor.open(image, ParcelFileDescriptor.MODE_READ_ONLY)) {
                return target.save(in) ? camera_saved : camera_copy_failed;
            }
        }

        public void run() {
            ShareLaunch.Stage result;
            try { result = write(); }
            catch (Exception failure) { result = camera_copy_failed; }
            finally { image.delete(); }
            final ShareLaunch.Stage done = result;
            new Handler(Looper.getMainLooper()).post(() -> { outcome = done; deliver(); });
        }
    }
}
