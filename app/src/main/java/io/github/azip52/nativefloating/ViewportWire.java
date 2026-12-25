package io.github.azip52.nativefloating;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/** The private presentation extension on the existing window organizer Binder. */
final class ViewportWire {
    static final String DESCRIPTOR = "io.github.azip52.nativefloating.viewport.v3";
    static final int TRANSACTION = IBinder.LAST_CALL_TRANSACTION - 1741;
    static final int START = 1;
    static final int PRESENT = 2;
    static final int STOP = 3;
    static final int CAPTURE = 4;
    static final int ENTRY_READY = 5;
    static final int REJECTED = 0;
    static final int APPLIED = 1;
    static final int BUSY = 2;
    static final int MAX_CONTROLS = 6;

    private record Response(int status, Rect viewport) {}

    record Chrome(IBinder window, Rect frame) {
        void writeTo(Parcel data) {
            data.writeStrongBinder(window);
            data.writeTypedObject(frame, 0);
        }
    }

    private final IBinder organizer;

    ViewportWire(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> type = Class.forName("android.window.WindowOrganizer", false, loader);
        var getter = type.getDeclaredMethod("getWindowOrganizerController");
        getter.setAccessible(true);
        organizer = ((IInterface) getter.invoke(null)).asBinder();
    }

    Rect capture(IBinder task, IBinder owner) {
        return request(CAPTURE, task, null, owner).viewport;
    }

    int send(int action, IBinder task, Rect visual, IBinder owner, Chrome... chrome) {
        return request(action, task, visual, owner, chrome).status;
    }

    private Response request(int action, IBinder task, Rect visual, IBinder owner, Chrome... chrome) {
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
                int status = reply.readInt();
                return new Response(status, action == CAPTURE && status == APPLIED
                        ? reply.readTypedObject(Rect.CREATOR) : null);
            }
            return new Response(REJECTED, null);
        } catch (RemoteException | RuntimeException unavailable) {
            return new Response(REJECTED, null);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
