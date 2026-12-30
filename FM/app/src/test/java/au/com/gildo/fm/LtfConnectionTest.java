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
    @Test public void idleEncoderReplyCanSpanOrdinaryGpsButNeverBlocksTakeoffOrRearming() throws Exception {
        for(String action:List.of("fix","takeoff","retap","shutter")) {
            var loop=InetAddress.getLoopbackAddress();
            try(var peer=new DatagramSocket(0,loop)) {
                peer.setSoTimeout(3000);
                var events=new ArrayList<String>();
                GoTo.Trace log=(event,fields)->events.add(event);
                var mount=Ltf.connection(()->new DatagramSocket(0,loop),(InetSocketAddress)peer.getLocalSocketAddress(),log);
                var gps=new Gpf(LtfStagesTest.P,0,2000,5,100,12,()->1,log);
                gps.configureRules(LtfRulePair.read(FmService.DEFAULTS));
                var mode=new Gpf.AimOptions(1,true,4,0,false,Gpf.RidePan.HS_OPPOSITE,false);
                var ltf=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
                    new GoTo.Reference(LtfStagesTest.P,0,0,LtfStagesTest.MID,LtfStagesTest.MID,1,-1),
                    gps,()->true,()->mode,ReplayMount.PAN,new Ltf.Speeds(800,9,1.1),20000,1.5,1.5,null,.5);
                var snap=new LtfSnapShutter(mount,new LtfBurstPolicy(-1,6000,6000,0,1.5,2000),owner->{});
                long tap=mount.time();
                gps.observe(LoRaTelemetry.parse("RX,GPS,1,500,-28.069,153.4,12,1,-75,9,0"),tap-500,null);
                gps.tapTakeoff(tap,"SINGLE_TAP");
                var server=new FutureTask<Void>(()->{
                    for(String cmd:List.of(":f1",":j1")) {
                        var packet=new DatagramPacket(new byte[64],64);
                        peer.receive(packet);
                        assertEquals(cmd,new String(packet.getData(),0,packet.getLength(),StandardCharsets.US_ASCII).trim());
                        if(cmd.equals(":f1")) {
                            byte[] bytes="=001\r".getBytes(StandardCharsets.US_ASCII);
                            peer.send(new DatagramPacket(bytes,bytes.length,packet.getSocketAddress()));
                        }
                    }
                    return null;
                });
                var worker=new Thread(server);
                worker.setDaemon(true); worker.start();
                var wakes=new AtomicInteger();
                Runnable input=()->{
                    if(wakes.get()!=1) return;
                    if(action.equals("shutter")) snap.queuePhoneTap(mount.time());
                    else if(action.equals("retap")) gps.tapTakeoff(mount.time(),"DOUBLE_TAP");
                    else {
                        String lon=action.equals("takeoff")?"153.40003":"153.4";
                        gps.observe(LoRaTelemetry.parse("RX,GPS,2,1000,-28.069,"+lon+",12,1,-75,9,0"),mount.time(),null);
                    }
                };
                if(action.equals("shutter")) ltf.enableSnap(snap,input);
                ltf.idleWait((ms,socket)->{
                    assertTrue(ms>0 && ms<=150);
                    if(wakes.incrementAndGet()==1) return true;
                    assertEquals("fix",action);
                    var bytes="=000080\r".getBytes(StandardCharsets.US_ASCII);
                    try {peer.send(new DatagramPacket(bytes,bytes.length,socket.getLocalSocketAddress()));}
                    catch(IOException ex) {throw new AssertionError(ex);}
                    return false;
                },input);
                ltf.tick();
                server.get(4,TimeUnit.SECONDS);
                assertEquals(action.equals("fix"),events.contains("ltf_tap_aim"));
                assertEquals(!action.equals("fix"),events.contains("gti_exchange_cancelled"));
                assertEquals(action.equals("takeoff")?1:0,gps.speedTakeoffs());
                assertEquals(action.equals("retap")?2:1,gps.armSerial());
                assertFalse(events.contains("ltf_pan_failure"));
            }
        }
    }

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
