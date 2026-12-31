package top.niunaijun.blackbox;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Host-only document picker. Consume temporary grants while this activity is alive. */
public final class AttachmentActivity extends Activity {
    private static final int PICK = 1;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private Import job;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        Bundle input = getIntent().getExtras();
        if (input == null || input.getInt("pid") <= 0 || input.getBinder("life") == null
                || !input.getBinder("life").isBinderAlive()) { finish(); return; }
        if (state != null) {
            job = (Import) getLastNonConfigurationInstance();
            if (job != null) { job.activity = this; job.deliver(); }
            else if (state.getBoolean("copying")) fail();
            return;
        }
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(input.getString("mime", "*/*"))
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, input.getBoolean(Intent.EXTRA_ALLOW_MULTIPLE))
                .putExtra(Intent.EXTRA_LOCAL_ONLY, input.getBoolean(Intent.EXTRA_LOCAL_ONLY));
        String[] types = input.getStringArray(Intent.EXTRA_MIME_TYPES);
        if (types != null && types.length != 0) picker.putExtra(Intent.EXTRA_MIME_TYPES, types);
        try {
            startActivityForResult(picker, PICK);
        } catch (RuntimeException unavailable) {
            fail();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("copying", job != null);
    }

    @Override public Object onRetainNonConfigurationInstance() { return job; }

    @Override protected void onDestroy() {
        if (job != null && job.activity == this) {
            job.activity = null;
            if (!isChangingConfigurations()) job.cancelled = true;
        }
        super.onDestroy();
    }

    private void fail() {
        Toast.makeText(this, "Couldn't read the selected file. Try fewer or smaller files.", Toast.LENGTH_LONG).show();
        finish();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || isFinishing() || job != null) return;
        if (result != RESULT_OK) { finish(); return; }
        try {
            LinkedHashSet<Uri> selected = new LinkedHashSet<>();
            if (data == null) { fail(); return; }
            if (data.getData() != null) selected.add(data.getData());
            ClipData clip = data.getClipData();
            if (clip != null) {
                if (clip.getItemCount() > AttachmentStore.MAX_FILES) { fail(); return; }
                for (int i = 0; i < clip.getItemCount(); i++) selected.add(clip.getItemAt(i).getUri());
            }
            Bundle input = getIntent().getExtras();
            if (selected.isEmpty() || selected.size() > AttachmentStore.MAX_FILES ||
                    (selected.size() > 1 && !input.getBoolean(Intent.EXTRA_ALLOW_MULTIPLE))) { fail(); return; }
            for (Uri u : selected) {
                if (u == null || !"content".equals(u.getScheme()) || u.getAuthority() == null
                        || u.getUserInfo() != null || u.getAuthority().startsWith(getPackageName() + ".")
                        || checkUriPermission(u, Process.myPid(), Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                    fail(); return;
                }
            }
            job = new Import(this, input.getBinder("life"), input.getInt("pid"), selected);
            WORKER.execute(job);
        } catch (RuntimeException badResult) {
            fail();
        }
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0);
        } catch (RuntimeException ignored) { /* optional metadata */ }
        return null;
    }

    private static final class Import implements Runnable {
        private final Context context;
        private final IBinder life;
        private final int pid;
        private final LinkedHashSet<Uri> selected;
        private volatile boolean cancelled;
        // UI thread only. Retain the job across rotation, never relaunch the picker.
        private AttachmentActivity activity;
        private boolean done;
        private Intent result;

        Import(AttachmentActivity activity, IBinder life, int pid, LinkedHashSet<Uri> selected) {
            this.activity = activity;
            this.context = activity.getApplicationContext();
            this.life = life;
            this.pid = pid;
            this.selected = selected;
        }

        private Intent read(List<AttachmentStore.Entry> entries) throws IOException {
            ContentResolver resolver = context.getContentResolver();
            File dir = new File(context.getCacheDir(), "picked-v1");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
            long remaining = AttachmentStore.BATCH_BYTES;
            for (Uri u : selected) {
                if (cancelled || !life.isBinderAlive()) throw new IOException();
                String name = displayName(resolver, u);
                String type = resolver.getType(u);
                if (type == null || type.isEmpty()) type = "application/octet-stream";
                File file = File.createTempFile("pick-", ".tmp", dir);
                entries.add(new AttachmentStore.Entry(file, name, type, pid, life::isBinderAlive));
                try (InputStream in = resolver.openInputStream(u)) {
                    if (in == null) throw new IOException();
                    remaining = AttachmentStore.copy(in, file, remaining, () -> !cancelled && life.isBinderAlive());
                }
            }
            String host = context.getPackageName();
            Intent reply = new Intent();
            if (entries.size() == 1) {
                reply.setDataAndType(AttachmentProvider.uri(host, entries.get(0)), entries.get(0).type);
            } else {
                LinkedHashSet<String> types = new LinkedHashSet<>();
                for (AttachmentStore.Entry e : entries) types.add(e.type);
                ClipData clip = new ClipData("", types.toArray(new String[0]),
                        new ClipData.Item(AttachmentProvider.uri(host, entries.get(0))));
                for (int i = 1; i < entries.size(); i++)
                    clip.addItem(new ClipData.Item(AttachmentProvider.uri(host, entries.get(i))));
                reply.setClipData(clip);
            }
            return reply;
        }

        @Override public void run() {
            List<AttachmentStore.Entry> entries = new ArrayList<>();
            Handler main = new Handler(Looper.getMainLooper());
            Intent reply = null;
            try {
                Intent ready = read(entries);
                if (cancelled) throw new IOException();
                AttachmentProvider.STORE.publish(entries, SystemClock.elapsedRealtime());
                reply = ready;
                main.postDelayed(() -> WORKER.execute(() ->
                        AttachmentProvider.STORE.purge(SystemClock.elapsedRealtime())), AttachmentStore.TTL);
            } catch (IOException | RuntimeException failure) {
                for (AttachmentStore.Entry e : entries) e.file.delete();
            }
            Intent completed = reply;
            main.post(() -> { result = completed; done = true; deliver(); });
        }

        private void deliver() {
            if (!done || activity == null || activity.isFinishing()) return;
            if (result == null || !life.isBinderAlive()) { activity.fail(); return; }
            activity.setResult(RESULT_OK, result);
            activity.finish();
        }
    }
}
