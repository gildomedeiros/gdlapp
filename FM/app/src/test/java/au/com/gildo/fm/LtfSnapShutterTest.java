package au.com.gildo.fm;

import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.function.Consumer;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfSnapShutterTest {
    private long now=1000;
    private final ArrayList<String> commands=new ArrayList<>(), events=new ArrayList<>();
    private final ReplayMount motors=new ReplayMount(()->now,0x800000,0x800000);
    private Consumer<String> during=cmd->{};
    private String fail="";
    private int failures, fixes;
    private final GoTo mount=new GoTo(new GoTo.Model() {
        public long time(){ return now; }
        public String reply(String cmd,long at) throws IOException {
            commands.add(cmd);
            during.accept(cmd);
            if(cmd.equals(fail) && failures-->0) throw new IOException("reply lost");
            return cmd.startsWith("O")?"":motors.reply(cmd,at);
        }
    },(e,v)->events.add(e));
    private final LtfBurstPolicy demand=new LtfBurstPolicy(8,6000,6000,3000,1.5,2000);
    private final LtfSnapShutter snap=new LtfSnapShutter(mount,demand,owner->{});
    private final GoTo.Point pivot=new GoTo.Point(-28,153,3);
    private final Gpf gps=new Gpf(pivot,0,2000,5,1000,12,()->1,(e,v)->{});
    private final Ltf ltf=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
        new GoTo.Reference(pivot,0,0,0x800000,0x800000,1,-1),gps,()->true,
        ()->new Gpf.AimOptions(1,true,10,0),ReplayMount.PAN,new Ltf.Speeds(800,9,1.1),
        20_000,1.5,1.5,1000,.1);

    @Test public void startupTestPressesOnceForHalfASecondWithoutGpsOrARide() {
        snap.queueStartupTest();
        assertFalse(snap.zoomAllowed());
        ltf.enableSnap(snap,()->{});
        ltf.tick();
        now+=499; ltf.tick();
        assertEquals(List.of("O11"),commands);
        now++; ltf.tick(); ltf.tick(); snap.finish();
        assertEquals(List.of("O11","O10"),commands);
        assertFalse(events.contains("ltf_burst_trigger"));
        assertEquals(new Ltf.HsCounts(0,0,0),ltf.hsCounts());
    }

    @Test public void realBurstExtendsStartupContactWithoutRepressOrEarlyRelease() {
        snap.queueStartupTest(); snap.pressIfDue();
        now+=300; fast(); snap.pressIfDue();
        now+=200; snap.releaseIfDue();
        assertEquals(List.of("O11"),commands);
        now+=5800; snap.releaseIfDue();
        assertEquals(List.of("O11","O10"),commands);
        assertTrue(snap.zoomAllowed());
    }

    @Test public void lostStartupAckRecoversOffWithoutRepeatingTheTest() {
        failReplies("O11",1); snap.queueStartupTest(); snap.pressIfDue();
        now+=500; snap.releaseIfDue(); snap.pressIfDue();
        assertEquals(List.of("O11","O10"),commands);
        fast(); snap.pressIfDue(); snap.finish();
        assertEquals(List.of("O11","O10","O11","O10"),commands);
    }

    @Test public void stoppingDuringStartupPulseReleasesImmediately() {
        snap.queueStartupTest(); snap.pressIfDue(); snap.finish();
        assertEquals(List.of("O11","O10"),commands);
    }

    private void arm() { commands.clear(); ltf.enableSnap(snap,()->{}); }
    private void fast(){demand.fix(now,now,++fixes,true,9,3,false);}
    private void gpsFix() {
        var pt=Geo.destination(pivot,45,100);
        gps.observe(LoRaTelemetry.parse(String.format(Locale.ROOT,"RX,GPS,1,%d,%.12f,%.12f,8,1,-80,8,0",
            now,pt.lat(),pt.lon())),now,null);
    }
    private void failReplies(String command,int count) { fail=command; failures=count; }

    @Test public void snapBeforePanAndTiltWhileContactRemainsHeld() {
        arm(); gpsFix(); fast(); ltf.tick();
        assertEquals("O11",commands.get(0));
        assertTrue(commands.indexOf("J1")>0);
        assertTrue(commands.indexOf("J2")>commands.indexOf("J1"));
        assertFalse(commands.contains("O10"));
        commands.clear(); now+=6000; ltf.tick();
        assertEquals("O10",commands.get(commands.size()-1));
        assertFalse(commands.contains("O11"));
    }

    @Test public void dueOffComesAfterBothMotorStarts() {
        arm(); fast(); snap.pressIfDue(); commands.clear();
        now+=6000; gpsFix(); ltf.tick();
        assertTrue(commands.containsAll(List.of("J1","J2","O10")));
        assertEquals("O10",commands.get(commands.size()-1));
    }

    @Test public void newPressBetweenPanAndTiltNeverSplitsPanSetup() {
        arm(); gpsFix();
        boolean[] queued={false};
        during=cmd->{if(cmd.startsWith("G1")) queued[0]=true;};
        ltf.enableSnap(snap,()->{if(queued[0]) {fast(); queued[0]=false;}});
        ltf.tick();
        assertTrue(commands.contains("J1"));
        assertEquals(commands.indexOf("J1")+1,commands.indexOf("O11"));
        assertTrue(commands.indexOf("J2")>commands.indexOf("O11"));
    }

    @Test public void phoneTapDuringPanSetupWaitsForPanAcknowledgementBeforeTilt() {
        arm(); gpsFix();
        during=cmd->{if(cmd.startsWith("G1")) snap.queuePhoneTap(now);};
        ltf.tick();
        assertTrue(commands.contains("J1"));
        assertEquals(commands.indexOf("J1")+1,commands.indexOf("O11"));
        assertTrue(commands.indexOf("J2")>commands.indexOf("O11"));
        assertTrue(events.contains("ltf_snap_input"));
    }

    @Test public void remoteTapArrivingDuringTiltIsSentAfterTheCompleteTiltSequence() {
        arm(); gpsFix();
        var receiver=new LoRaEvents();
        boolean[] pending={false};
        during=cmd->{if(cmd.startsWith("G2")) pending[0]=true;};
        ltf.enableSnap(snap,()->{
            if(pending[0]) {
                receiver.dispatch("RX,EVENT,SINGLE_TAP,1,7,42,183450",now,
                    (line,at,event,outcome)->LtfSnapShutter.receiverEvent(mount.trace,snap,gps,line,at,event,outcome));
                pending[0]=false;
            }
        });
        ltf.tick();
        assertTrue(commands.contains("J2"));
        assertEquals(commands.indexOf("J2")+1,commands.indexOf("O11"));
    }

    @Test public void arrivalDuringTiltWaitsForTiltStart() {
        arm(); gpsFix(); during=cmd->{if(cmd.startsWith("G2")) fast();};
        ltf.tick();
        assertTrue(commands.contains("J2"));
        assertEquals(commands.indexOf("J2")+1,commands.indexOf("O11"));
    }

    @Test public void newDemandBeforeQueuedOffKeepsContactHeldWithoutAnotherPress() {
        arm(); fast(); snap.pressIfDue();
        now+=6500; fast(); snap.pressIfDue(); snap.releaseIfDue();
        assertEquals(List.of("O11"),commands);
        now+=6000; snap.releaseIfDue();
        assertEquals(List.of("O11","O10"),commands);
        snap.finish(); assertEquals(2,commands.size());
    }

    @Test public void lossOfSnapOnReplyStillRunsBothAxisGroupsAndRecovers() {
        arm(); gpsFix(); fast(); failReplies("O11",1); ltf.tick();
        assertTrue(commands.containsAll(List.of("O11","J1","J2")));
        assertFalse(events.contains("ltf_pan_failure")); assertFalse(events.contains("ltf_tilt_failure"));
        now+=500; snap.pressIfDue(); snap.releaseIfDue(); snap.pressIfDue();
        assertEquals(List.of("O10","O11"),commands.subList(commands.size()-2,commands.size()));
    }

    @Test public void lostOffReplyMustRecoverBeforeAnotherBurst() {
        arm(); fast(); snap.pressIfDue(); now+=6000; failReplies("O10",1); snap.releaseIfDue();
        fast(); snap.pressIfDue(); now+=500; snap.releaseIfDue(); snap.pressIfDue();
        assertEquals(List.of("O11","O10","O10","O11"),commands);
    }

    @Test public void expiredDemandNeverPressesAndIdleZoomResumesAfterRelease() {
        arm(); fast(); now+=6000; snap.pressIfDue(); snap.releaseIfDue();
        assertTrue(commands.isEmpty()); assertTrue(snap.zoomAllowed());
        fast(); assertFalse(snap.zoomAllowed()); snap.pressIfDue(); now+=6001;
        assertFalse(snap.zoomAllowed()); snap.releaseIfDue(); assertTrue(snap.zoomAllowed());
    }

    @Test public void startupAndShutdownRecoverUnknownReleaseAndExposePermanentFailure() {
        failReplies("O10",1); snap.recoverPreviousSession(); fast(); snap.pressIfDue();
        assertEquals(List.of("O10"),commands);
        now+=500; snap.releaseIfDue(); snap.pressIfDue();
        failReplies("O10",4); snap.cancel(); snap.pressIfDue(); snap.finish();
        assertTrue(snap.cleanupWarning().contains("unconfirmed")); assertFalse(snap.zoomAllowed());
        assertEquals(List.of("O10","O10","O11","O10","O10","O10"),commands);
    }

    @Test public void actualUdpFramesUseAccessoryOnlyTimeoutAndAnAcknowledgedRelease() throws Exception {
        InetAddress local=InetAddress.getLoopbackAddress();
        try(DatagramSocket server=new DatagramSocket(0,local)){
            var wire=new ArrayList<String>(); var timeouts=new ArrayList<Integer>();
            var errors=new java.util.concurrent.atomic.AtomicReference<Throwable>();
            Thread device=new Thread(()->{
                try {
                    server.setSoTimeout(3000);
                    for(int i=0;i<3;i++){
                        DatagramPacket pkt=new DatagramPacket(new byte[64],64); server.receive(pkt);
                        wire.add(new String(pkt.getData(),0,pkt.getLength(),java.nio.charset.StandardCharsets.US_ASCII));
                        if(i>0) {
                            byte[] reply=(i==1?"=001\r":"=\r").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                            server.send(new DatagramPacket(reply,reply.length,pkt.getSocketAddress()));
                        }
                    }
                } catch(Throwable t) {errors.set(t);}
            }); device.start();
            GoTo real=Ltf.connection(()->new DatagramSocket(){
                @Override public synchronized void setSoTimeout(int value) throws SocketException {
                    super.setSoTimeout(value); timeouts.add(value);
                }
            },new InetSocketAddress(local,server.getLocalPort()),(e,v)->{});
            assertThrows(IOException.class,()->real.setSnap(true,()->true,null));
            assertFalse(real.panMoving());
            real.setSnap(false,()->true,null); device.join(4000);
            assertNull(errors.get()); assertFalse(device.isAlive());
            assertEquals(List.of(":O11\r",":f1\r",":O10\r"),wire);
            assertEquals(List.of(GoTo.SNAP_REPLY_TIMEOUT_MS,700,GoTo.SNAP_REPLY_TIMEOUT_MS),timeouts);
        }
    }
}
