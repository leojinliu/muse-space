package top.niunaijun.blackbox;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/** Only the host process maintains this index. Paths never come from a picker or a client. */
final class AttachmentStore {
    static final int MAX_FILES = 16;
    static final long BATCH_BYTES = 256L * 1024 * 1024;
    static final long TTL = 60 * 60 * 1000L;

    interface Owner { boolean alive(); }

    static final class Entry {
        final String id = UUID.randomUUID().toString();
        final String name, type;
        final File file;
        final int pid;
        final Owner owner;
        long expires;

        Entry(File file, String name, String type, int pid, Owner owner) {
            this.file = file;
            this.pid = pid;
            this.owner = owner;
            this.type = type;
            String safe = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}/\\\\]", "_").trim();
            this.name = safe.isEmpty() || safe.equals(".") || safe.equals("..") ? "attachment"
                    : safe.substring(Math.max(0, safe.length() - 200));
        }

        boolean usable(long now) {
            return expires > now && owner.alive() && file.isFile();
        }
    }

    private final List<Entry> live = new ArrayList<>();

    synchronized void purge(long now) {
        Iterator<Entry> entries = live.iterator();
        while (entries.hasNext()) {
            Entry e = entries.next();
            if (!e.usable(now)) {
                entries.remove();
                e.file.delete();
            }
        }
    }

    synchronized Entry find(String id, int caller, long now) {
        for (Entry e : live) {
            if (e.pid == caller && e.id.equals(id) && e.usable(now)) return e;
        }
        return null;
    }

    synchronized void publish(List<Entry> batch, long now) throws IOException {
        purge(now);
        if (batch.isEmpty() || batch.size() > MAX_FILES || live.size() + batch.size() > 64)
            throw new IOException();
        long remaining = 2 * BATCH_BYTES;
        for (Entry e : live) remaining -= e.file.length();
        for (Entry e : batch) {
            remaining -= e.file.length();
            e.expires = now + TTL;
            if (remaining < 0 || !e.usable(now)) throw new IOException();
        }
        live.addAll(batch);
    }

    // Unknown-length Drive streams and short reads are both valid. Never publish a prefix.
    static long copy(InputStream in, File file, long remaining, Owner owner) throws IOException {
        byte[] buf = new byte[64 * 1024];
        try (FileOutputStream out = new FileOutputStream(file)) {
            for (;;) {
                if (!owner.alive() || Thread.currentThread().isInterrupted()) throw new IOException();
                int n = in.read(buf);
                if (n == -1) return remaining;
                if (n <= 0 || n > remaining) throw new IOException();
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
    }
}
