package io.github.azip52.nativefloating;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/** The private presentation extension on the existing window organizer Binder. */
final class ViewportWire {
    static final String DESCRIPTOR = "io.github.azip52.nativefloating.viewport.v1";
    static final int TRANSACTION = IBinder.LAST_CALL_TRANSACTION - 1741;
    static final int START = 1;
    static final int PRESENT = 2;
    static final int STOP = 3;

    record Chrome(IBinder window, Rect frame, float scale) {
        void writeTo(Parcel data) {
            data.writeStrongBinder(window);
            data.writeTypedObject(frame, 0);
            data.writeFloat(scale);
        }
    }

    private final IBinder organizer;

    ViewportWire(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> type = Class.forName("android.window.WindowOrganizer", false, loader);
        var getter = type.getDeclaredMethod("getWindowOrganizerController");
        getter.setAccessible(true);
        organizer = ((IInterface) getter.invoke(null)).asBinder();
    }

    boolean send(int action, IBinder task, Rect visual, IBinder owner, Chrome... chrome) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(action);
            data.writeStrongBinder(task);
            data.writeTypedObject(visual, 0);
            data.writeStrongBinder(owner);
            data.writeInt(chrome.length);
            for (Chrome item : chrome) {
                item.writeTo(data);
            }
            if (organizer.transact(TRANSACTION, data, reply, 0)) {
                reply.readException();
                return reply.readBoolean();
            }
            return false;
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
