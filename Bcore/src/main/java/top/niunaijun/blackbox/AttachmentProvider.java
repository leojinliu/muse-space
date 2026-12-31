package top.niunaijun.blackbox;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Same UID is shared by all guests, so also require the original, still-live picker process. */
public final class AttachmentProvider extends ContentProvider {
    static final AttachmentStore STORE = new AttachmentStore();
    static final String SUFFIX = ".blackbox.attachments";

    @Override public boolean onCreate() {
        // Nothing is restored across host death. Remove leftover cache files before new imports.
        File[] stale = new File(getContext().getCacheDir(), "picked-v1").listFiles();
        if (stale != null) for (File f : stale) if (f.getName().startsWith("pick-")) f.delete();
        return true;
    }

    static Uri uri(String host, AttachmentStore.Entry entry) {
        return new Uri.Builder().scheme("content").authority(host + SUFFIX).appendPath(entry.id).build();
    }

    private AttachmentStore.Entry lookup(Uri uri) {
        if (Binder.getCallingUid() != Process.myUid()) return null;
        AttachmentStore.Entry e = STORE.find(uri.getLastPathSegment(), Binder.getCallingPid(),
                SystemClock.elapsedRealtime());
        return e != null && uri(getContext().getPackageName(), e).equals(uri) ? e : null;
    }

    @Override public String getType(Uri uri) {
        AttachmentStore.Entry e = lookup(uri);
        return e == null ? null : e.type;
    }

    @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
        AttachmentStore.Entry e = lookup(uri);
        if (e == null) return null;
        if (columns == null) columns = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, "mime_type"};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add(e.name);
            else if (OpenableColumns.SIZE.equals(column)) row.add(e.file.length());
            else if ("mime_type".equals(column)) row.add(e.type);
            else row.add(null);
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        AttachmentStore.Entry e = lookup(uri);
        if (e == null || !"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(e.file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
}
