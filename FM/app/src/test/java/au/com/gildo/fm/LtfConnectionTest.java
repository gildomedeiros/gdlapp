package au.com.gildo.fm;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfConnectionTest {
    @Test public void stopStatusAndNextStartAllUseCurrentRouteAndDistinctReplyPorts() throws Exception {
        InetAddress loop=InetAddress.getLoopbackAddress();
        try (DatagramSocket peer=new DatagramSocket(0,loop)) {
            peer.setSoTimeout(5000);
            List<String> commands=new ArrayList<>();
            List<Integer> receivedPorts=new ArrayList<>();
            FutureTask<Void> serve=new FutureTask<>(()->{
                for(int i=0;i<4;i++) {
                    byte[] data=new byte[64]; DatagramPacket p=new DatagramPacket(data,data.length);
                    peer.receive(p);
                    String cmd=new String(data,0,p.getLength(),StandardCharsets.US_ASCII).trim();
                    commands.add(cmd); receivedPorts.add(p.getPort());
                    byte[] reply=(cmd.equals(":f1")?"=001\r":"=\r").getBytes(StandardCharsets.US_ASCII);
                    peer.send(new DatagramPacket(reply,reply.length,p.getSocketAddress()));
                }
                return null;
            });
            Thread worker=new Thread(serve); worker.setDaemon(true); worker.start();
            AtomicInteger retired=new AtomicInteger(), reused=new AtomicInteger();
            AtomicBoolean online=new AtomicBoolean(true);
            GoTo client=Ltf.connection(()->{
                if(!online.get()) throw new IOException("route unavailable");
                // First socket after reconnect is deliberately assigned the retired local port.
                int port=reused.getAndSet(0);
                var s=new DatagramSocket(port,loop); retired.set(s.getLocalPort()); return s;
            },(InetSocketAddress)peer.getLocalSocketAddress(),(event,fields)->{});
            assertFalse(client.panMoving());
            int old=retired.get();
            online.set(false); assertThrows(IOException.class,client::panMoving);
            online.set(true); reused.set(old);
            client.stopPan(null); assertFalse(client.panMoving()); client.startAxis(1,null);
            serve.get(5,TimeUnit.SECONDS);
            assertEquals(List.of(":f1",":K1",":f1",":J1"),commands);
            assertEquals(4,new HashSet<>(receivedPorts).size());
        }
    }
}
