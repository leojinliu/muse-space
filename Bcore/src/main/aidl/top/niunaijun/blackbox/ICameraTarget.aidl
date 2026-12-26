package top.niunaijun.blackbox;
import android.os.ParcelFileDescriptor;

// Private return channel. The camera never receives this binder or the guest URI.
interface ICameraTarget {
    boolean save(in ParcelFileDescriptor source);
}
