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

    // A normal wait returns true if handled. During a held-aim read, true means input
    // interrupted the wait. Leave the pipe signalled if both sockets are ready.
    boolean await(DatagramSocket socket,int waitMs,DatagramSocket reply) {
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
                    udp=ownedDescriptor(socket);
                    source=socket;
                }
                local=readable(pipe[0]);
                network=readable(udp);
            }
            if(reply==null) {
                Os.poll(new StructPollfd[]{network,local},waitMs);
            } else {
                try(var fd=ownedDescriptor(reply)) {
                    var encoder=readable(fd);
                    Os.poll(new StructPollfd[]{network,local,encoder},waitMs);
                    if(encoder.revents!=0 || (network.revents==0 && local.revents==0)) return false;
                }
            }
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

    private static ParcelFileDescriptor ownedDescriptor(DatagramSocket socket) throws IOException {
        var handle=ParcelFileDescriptor.fromDatagramSocket(socket);
        // Before Android 10 fromDatagramSocket borrows the socket's descriptor.
        return android.os.Build.VERSION.SDK_INT<29?handle.dup():handle;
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
