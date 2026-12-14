package au.com.gildo.fm;

import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.IOException;
import java.net.DatagramSocket;

/** Wait on the existing Loko socket and a local wake pipe. Only the LTF worker reads UDP. */
final class LtfInputWake implements AutoCloseable {
    private final GoTo.Trace trace;
    private ParcelFileDescriptor[] pipe;
    private ParcelFileDescriptor udp;
    private DatagramSocket source;
    private boolean pending, disabled;
    private final byte[] signal={1};

    LtfInputWake(GoTo.Trace trace) { this.trace=trace; }

    synchronized void wake() {
        if (pending || disabled) return;
        if (pipe==null) { pending=true; return; }
        try {
            Os.write(pipe[1].getFileDescriptor(),signal,0,1);
            pending=true;
        } catch (Exception failure) { disable(failure); }
    }

    boolean await(DatagramSocket socket,int waitMs) {
        if (socket==null || socket.isClosed()) return false;
        try {
            StructPollfd local, network;
            synchronized(this) {
                if (disabled) return false;
                if (pipe==null) {
                    pipe=ParcelFileDescriptor.createPipe();
                    if (pending) { pending=false; return true; }
                }
                if (source!=socket) {
                    if (udp!=null) udp.close();
                    var handle=ParcelFileDescriptor.fromDatagramSocket(socket);
                    // Before Android 10 fromDatagramSocket borrows the socket's descriptor.
                    udp=android.os.Build.VERSION.SDK_INT<29?handle.dup():handle;
                    source=socket;
                }
                local=readable(pipe[0]);
                network=readable(udp);
            }
            Os.poll(new StructPollfd[]{network,local},waitMs);
            if ((network.revents & (OsConstants.POLLNVAL | OsConstants.POLLHUP))!=0)
                throw new IOException("Loko socket closed during idle wait");
            synchronized(this) {
                if ((local.revents & OsConstants.POLLIN)!=0) {
                    Os.read(pipe[0].getFileDescriptor(),signal,0,1);
                    pending=false;
                }
            }
            return true;
        } catch (Exception failure) { disable(failure); return false; }
    }

    private static StructPollfd readable(ParcelFileDescriptor handle) {
        StructPollfd fd=new StructPollfd();
        fd.fd=handle.getFileDescriptor();
        fd.events=(short)OsConstants.POLLIN;
        return fd;
    }

    private synchronized void disable(Exception failure) {
        if (!disabled) trace.event("ltf_input_wake_fallback","reason",failure.toString());
        disabled=true;
    }

    public synchronized void close() {
        disabled=true;
        closeHandle(udp);
        if (pipe!=null) for (var end:pipe) closeHandle(end);
    }

    private static void closeHandle(ParcelFileDescriptor fd) {
        if (fd!=null) try { fd.close(); } catch (IOException ignored) {}
    }
}
