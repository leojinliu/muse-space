package top.niunaijun.blackbox;

import android.Manifest;
import android.app.Activity;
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

    private void note(ShareLaunch.Stage stage) {
        ShareLaunch.record(stage, getIntent().getIntExtra("owner",0), getIntent().getIntExtra("number",0));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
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
        if (request != CAPTURE || job != null || isFinishing()) return;
        revoke();
        if (result != RESULT_OK) { fail(camera_cancelled); return; }
        if (preview) {
            try {
                Object bitmap = data == null ? null : data.getParcelableExtra("data");
                if (bitmap instanceof Bitmap) {
                    setResult(RESULT_OK,new Intent().putExtra("data",(Bitmap)bitmap));
                    note(camera_preview);
                    finish();
                    return;
                }
            } catch (RuntimeException ignored) {}
            fail(camera_empty);
            return;
        }
        if (image == null || !CaptureCopy.validSize(image.length())) { fail(camera_empty); return; }
        job = new CopyJob(image, target);
        job.attach(this);
        new Thread(job, "CameraReturn").start();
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
    }

    @Override public Object onRetainNonConfigurationInstance() { return job; }

    @Override protected void onDestroy() {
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
        private Boolean saved;
        CopyJob(File file, ICameraTarget target) { this.image = file; this.target = target; }
        void detach(CameraCaptureActivity activity) { if (owner == activity) owner = null; }
        void attach(CameraCaptureActivity activity) { owner = activity; deliver(); }
        void deliver() {
            if (owner == null || saved == null || owner.isFinishing()) return;
            owner.note(saved ? camera_saved : camera_copy_failed);
            if (saved) owner.setResult(RESULT_OK);
            owner.finish();
            owner = null;
        }
        public void run() {
            boolean ok = false;
            try (ParcelFileDescriptor in = ParcelFileDescriptor.open(image, ParcelFileDescriptor.MODE_READ_ONLY)) {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(image.getAbsolutePath(), bounds);
                if (bounds.outWidth > 0 && bounds.outHeight > 0) ok = target.save(in);
            } catch (Exception ignored) {
            } finally {
                image.delete();
            }
            final boolean done = ok;
            new Handler(Looper.getMainLooper()).post(() -> { saved = done; deliver(); });
        }
    }
}
