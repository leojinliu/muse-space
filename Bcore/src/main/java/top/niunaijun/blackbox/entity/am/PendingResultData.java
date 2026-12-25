package top.niunaijun.blackbox.entity.am;

import android.content.BroadcastReceiver;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

import java.util.UUID;

import black.android.content.BRBroadcastReceiverPendingResult;
import black.android.content.BRBroadcastReceiverPendingResultM;
import black.android.content.BroadcastReceiverPendingResultContext;
import black.android.content.BroadcastReceiverPendingResultMContext;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class PendingResultData implements Parcelable {
    private boolean assumeDelivered;
    public int mType;
    public boolean mOrderedHint;
    public boolean mInitialStickyHint;
    public IBinder mToken;
    public int mSendingUser;
    public int mFlags;
    public int mResultCode;
    public String mResultData;
    public Bundle mResultExtras;
    public boolean mAbortBroadcast;
    public boolean mFinished;
    public String mBToken;

    public PendingResultData(BroadcastReceiver.PendingResult pendingResult) {
        mBToken = UUID.randomUUID().toString();
        if (BuildCompat.isM()) {
            BroadcastReceiverPendingResultMContext resultMContext = BRBroadcastReceiverPendingResultM.get(pendingResult);
            mResultCode = resultMContext.mResultCode();
            mType = resultMContext.mType();
            mOrderedHint = resultMContext.mOrderedHint();
            mInitialStickyHint = resultMContext.mInitialStickyHint();
            mToken = resultMContext.mToken();
            mSendingUser = resultMContext.mSendingUser();
            mFlags = resultMContext.mFlags();
            mResultData = resultMContext.mResultData();
            mResultExtras = resultMContext.mResultExtras();
            mAbortBroadcast = resultMContext.mAbortBroadcast();
            mFinished = resultMContext.mFinished();
        } else {
            BroadcastReceiverPendingResultContext resultContext = BRBroadcastReceiverPendingResult.get(pendingResult);
            mResultCode = resultContext.mResultCode();
            mType = resultContext.mType();
            mOrderedHint = resultContext.mOrderedHint();
            mInitialStickyHint = resultContext.mInitialStickyHint();
            mToken = resultContext.mToken();
            mSendingUser = resultContext.mSendingUser();
            mResultData = resultContext.mResultData();
            mResultExtras = resultContext.mResultExtras();
            mAbortBroadcast = resultContext.mAbortBroadcast();
            mFinished = resultContext.mFinished();
        }
        // Newer Android versions explicitly track whether completion is expected.
        assumeDelivered = mType == 2 || (mType == 1 && !mOrderedHint);
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            try {
                java.lang.reflect.Field field = BroadcastReceiver.PendingResult.class.getDeclaredField("mAssumeDelivered");
                field.setAccessible(true);
                assumeDelivered = field.getBoolean(pendingResult);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
        }
    }

    public BroadcastReceiver.PendingResult build() {
        return create(mResultCode, mResultData, mResultExtras, mType, mOrderedHint, mInitialStickyHint,
                assumeDelivered, mToken, mSendingUser, mFlags);
    }

    // Only for an ordered, registered receiver rejected before guest dispatch.
    // Preserve the prior result and acknowledge the original dispatcher exactly once.
    public static boolean finishFiltered(int code, String data, Bundle extras, boolean sticky,
                                         IBinder token, int user, int flags) {
        try {
            BroadcastReceiver.PendingResult result = create(code, data, extras, 1, true, sticky,
                    false, token, user, flags);
            if (result == null) return false;
            result.finish();
            return true;
        } catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    private static BroadcastReceiver.PendingResult create(int code, String data, Bundle extras,
            int type, boolean ordered, boolean sticky, boolean assumed, IBinder token, int user, int flags) {
        // Do not attribute a virtual sender to a real Android UID or package.
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            try {
                java.lang.reflect.Constructor<BroadcastReceiver.PendingResult> ctor =
                        BroadcastReceiver.PendingResult.class.getDeclaredConstructor(int.class, String.class,
                                Bundle.class, int.class, boolean.class, boolean.class, boolean.class,
                                IBinder.class, int.class, int.class, int.class, String.class);
                ctor.setAccessible(true);
                return ctor.newInstance(code, data, extras, type, ordered, sticky, assumed,
                        token, user, flags, -1, null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
            try {
                java.lang.reflect.Constructor<BroadcastReceiver.PendingResult> ctor =
                        BroadcastReceiver.PendingResult.class.getDeclaredConstructor(int.class, String.class,
                                Bundle.class, int.class, boolean.class, boolean.class,
                                IBinder.class, int.class, int.class, int.class, String.class);
                ctor.setAccessible(true);
                return ctor.newInstance(code, data, extras, type, ordered, sticky,
                        token, user, flags, -1, null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
        }
        if (BuildCompat.isM())
            return BRBroadcastReceiverPendingResultM.get()._new(code, data, extras, type, ordered, sticky, token, user, flags);
        return BRBroadcastReceiverPendingResult.get()._new(code, data, extras, type, ordered, sticky, token, user);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeByte((byte)(assumeDelivered ? 1 : 0));
        dest.writeInt(this.mType);
        dest.writeByte(this.mOrderedHint ? (byte) 1 : (byte) 0);
        dest.writeByte(this.mInitialStickyHint ? (byte) 1 : (byte) 0);
        dest.writeStrongBinder(this.mToken);
        dest.writeInt(this.mSendingUser);
        dest.writeInt(this.mFlags);
        dest.writeInt(this.mResultCode);
        dest.writeString(this.mResultData);
        dest.writeBundle(this.mResultExtras);
        dest.writeByte(this.mAbortBroadcast ? (byte) 1 : (byte) 0);
        dest.writeByte(this.mFinished ? (byte) 1 : (byte) 0);
        dest.writeString(this.mBToken);
    }

    public void readFromParcel(Parcel source) {
        assumeDelivered = source.readByte() != 0;
        this.mType = source.readInt();
        this.mOrderedHint = source.readByte() != 0;
        this.mInitialStickyHint = source.readByte() != 0;
        this.mToken = source.readStrongBinder();
        this.mSendingUser = source.readInt();
        this.mFlags = source.readInt();
        this.mResultCode = source.readInt();
        this.mResultData = source.readString();
        this.mResultExtras = source.readBundle();
        this.mAbortBroadcast = source.readByte() != 0;
        this.mFinished = source.readByte() != 0;
        this.mBToken = source.readString();
    }

    protected PendingResultData(Parcel in) {
        readFromParcel(in);
    }

    public static final Parcelable.Creator<PendingResultData> CREATOR = new Parcelable.Creator<PendingResultData>() {
        @Override
        public PendingResultData createFromParcel(Parcel source) {
            return new PendingResultData(source);
        }

        @Override
        public PendingResultData[] newArray(int size) {
            return new PendingResultData[size];
        }
    };

    @Override
    public String toString() {
        return "PendingResultData{ordered=" + mOrderedHint + ", finished=" + mFinished + "}";
    }
}
