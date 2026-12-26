package io.github.azip52.nativefloating;

import android.graphics.Rect;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/** The private presentation extension on the existing window organizer Binder. */
final class ViewportWire {
    static final String DESCRIPTOR = "io.github.azip52.nativefloating.viewport.v5";
    static final int TRANSACTION = IBinder.LAST_CALL_TRANSACTION - 1741;
    static final int START = 1;
    static final int PRESENT = 2;
    static final int STOP = 3;
    static final int CAPTURE = 4;
    static final int ENTRY_READY = 5;
    static final int PARK = 6;
    static final int PROBE = 7;
    static final int PREPARE_EXIT = 8;
    private static final int READY = IBinder.FIRST_CALL_TRANSACTION;
    static final int UNKNOWN = -1;
    static final int GONE = 3;
    static final int REJECTED = 0;
    static final int APPLIED = 1;
    static final int BUSY = 2;
    static final int DRAW_PENDING = 4;
    static final int FRAME_READY = 9;
    static final int PREPARE_MAXIMIZE = 10;

    /** Unique per capture. The callback only wakes the main loop, which revalidates the task. */
    static final class Client extends Binder {
        interface Listener { void onReady(Client client, long generation); }
        private final Listener listener;
        long generation;

        Client(Listener listener) {
            this.listener = listener;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code != READY) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            long id = data.readLong();
            data.enforceNoDataAvail();
            listener.onReady(this, id);
            return true;
        }
    }

    static void notifyReady(IBinder owner, long generation) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeLong(generation);
            owner.transact(READY, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException ignored) {
            // Death handling releases the lease. A missed wake-up has a bounded client fallback.
        } finally {
            data.recycle();
        }
    }

    private record Response(int status, Rect viewport) {}

    record Chrome(IBinder window, Rect frame, boolean redraw) {
        void writeTo(Parcel data) {
            data.writeStrongBinder(window);
            data.writeTypedObject(frame, 0);
            data.writeBoolean(redraw);
        }
    }

    private final IBinder organizer;

    ViewportWire(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> type = Class.forName("android.window.WindowOrganizer", false, loader);
        var getter = type.getDeclaredMethod("getWindowOrganizerController");
        getter.setAccessible(true);
        organizer = ((IInterface) getter.invoke(null)).asBinder();
    }

    Rect capture(IBinder task, Client owner) {
        return request(CAPTURE, task, null, owner, null).viewport;
    }

    int send(int action, IBinder task, Rect visual, Client owner) {
        return send(action, task, visual, owner, null);
    }

    int send(int action, IBinder task, Rect visual, Client owner, Chrome chrome) {
        return request(action, task, visual, owner, chrome).status;
    }

    private Response request(int action, IBinder task, Rect visual, Client owner, Chrome chrome) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(action);
            data.writeStrongBinder(task);
            data.writeTypedObject(visual, 0);
            data.writeStrongBinder(owner);
            data.writeLong(owner.generation);
            data.writeBoolean(chrome != null);
            if (chrome != null) chrome.writeTo(data);
            if (organizer.transact(TRANSACTION, data, reply, 0)) {
                reply.readException();
                int status = reply.readInt();
                return new Response(status, action == CAPTURE && status == APPLIED
                        ? reply.readTypedObject(Rect.CREATOR) : null);
            }
            return new Response(REJECTED, null);
        } catch (RemoteException | RuntimeException unavailable) {
            return new Response(UNKNOWN, null);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
