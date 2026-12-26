package top.niunaijun.blackbox;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class CaptureCopy {
    static boolean validSize(long size) { return size > 0 && size <= (64L << 20); }
    static void write(InputStream in, OutputStream out, long size) throws IOException {
        if (!validSize(size)) throw new IOException();
        byte[] buffer = new byte[65536];
        while (size > 0) {
            int n = in.read(buffer, 0, (int)Math.min(size, buffer.length));
            if (n <= 0) throw new IOException();
            out.write(buffer, 0, n);
            size -= n;
        }
        if (in.read() != -1) throw new IOException();
        out.flush();
    }
}
