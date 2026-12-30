package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Tests the real GPS parser, takeoff detector, pan decisions and simulated GTi together. */
public class LtfGotoHoldTest {
    private static final int MID=0x800000;
    private static final GoTo.Point ORIGIN=new GoTo.Point(-28.06989,0,0);
    private static final class Run {
        long now=10_000;
        int packet;
        final List<Map<String,Object>> events=new ArrayList<>();
        final GoTo.Trace log=(name,fields)->{
            var row=new HashMap<String,Object>();
            row.put("event",name);
            for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
            events.add(row);
        };
        Gpf.AimOptions options;
        final Gpf gps=new Gpf(ORIGIN,0,2000,5,60,12,()->options.side(),log);
        final Ltf ltf;
        final ReplayMount motor=new ReplayMount(()->now,MID,MID);
        Run(int side,boolean after,boolean preserve,double lead,double heading,long cooldown) {
            options=new Gpf.AimOptions(side,true,lead,0,after,Gpf.RidePan.GOTOF,true);
            gps.configureTap(30_000,1,12);
            ltf=new Ltf(new GoTo(motor,log),new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
                new GoTo.Reference(ORIGIN,heading,0,MID,MID,1,-1),gps,()->true,()->options,
                ReplayMount.PAN,new Ltf.Speeds(800,9,1.1),20_000,1.5,1.5,null,0.5,cooldown,preserve);
        }
        void read(GoTo.Point pt,long sender) {
            var msg=String.format(Locale.ROOT,"RX,GPS,%d,%d,%.12f,%.12f,12,1,-75,9,0",++packet,sender,pt.lat(),pt.lon());
            gps.observe(LoRaTelemetry.parse(msg),now,null);
            assertEquals(packet,gps.fresh(now).packet());
        }
        // Signed lateral metres at 100 m range. Positive is CW across north.
        void fix(double m,double range) {
            now+=1000;
            read(Geo.destination(ORIGIN,Geo.wrap(Math.toDegrees(m/100)),range),now);
            ltf.tick();
        }
        void takeoff() {
            int s=options.side();
            read(Geo.destination(ORIGIN,Geo.wrap(Math.toDegrees(-.03*s)),100.2),now);
            gps.tapTakeoff(now,"SINGLE_TAP");
            fix(-1.8*s,100);
            assertEquals(1,gps.tapTakeoffs());
        }
        List<Map<String,Object>> starts() {
            return events.stream().filter(e->"ltf_pan_start_sent".equals(e.get("event"))).toList();
        }
        Map<String,Object> decision(String decision) {
            return events.stream().filter(e->decision.equals(e.get("decision"))).findFirst().orElseThrow();
        }
    }

    @Test public void recorded17702HoldsThroughWobbleAndResetsAt17715() {
        // #17691 through #17715, original receipt/sender offsets and GPS grid.
        // Longitude translated by a constant so the original location isn't needed.
        int[] arrival={-5370,-4937,-4493,-3996,-3497,-2997,-2499,-1997,-1371,-993,-351,
            0,644,1094,1500,2002,2505,3223,3504,4090,4550,5020,5504,6201,6503};
        int[] sender={-5500,-4999,-4500,-3999,-3500,-3000,-2500,-2000,-1500,-1000,-500,
            0,500,1000,1500,2000,2500,3000,3500,4000,4500,5000,5500,6000,6500};
        int[] north={1,1,2,3,5,6,8,10,12,15,17,19,21,23};
        int[] east={-1,-2,-3,-4,-5,-6,-6,-6,-6,-5,-4,-3,-2,-2};
        for(boolean preserve:new boolean[]{false,true}) {
            var r=new Run(1,false,preserve,10,202.854453244,0);
            r.packet=17690;
            for(int i=0;i<arrival.length;i++) {
                r.now=10_000+arrival[i];
                var p=new GoTo.Point(-28.07120+(i<11?0:north[i-11])*1e-5,-.00052+(i<11?0:east[i-11])*1e-5,0);
                r.read(p,100_000+sender[i]);
                if(i==0) r.gps.tapTakeoff(++r.now,"SINGLE_TAP");
                r.ltf.tick();
                if(r.packet<17715) assertTrue("premature correction at "+r.packet,r.starts().isEmpty());
            }
            assertEquals(17691L,r.decision("F01 initial hold").get("tapPacket"));
            assertEquals(17702L,r.decision("F01 initial hold").get("takeoffPacket"));
            assertEquals(-8.23,(double)r.decision("preserve existing heading").get("signedGapM"),.01);
            assertEquals(17709L,r.decision("F06 virtual tap reset").get("packet"));
            assertEquals(1,r.starts().size());
            var sent=r.starts().get(0);
            assertEquals(17715L,sent.get("aimSourcePacket"));
            assertEquals(preserve?12.18:2.18,(double)sent.get("signedGapM"),.02);
            assertEquals("S05-09",sent.get("branch"));
            assertEquals(-1,sent.get("rideSide"));
        }
    }

    @Test public void repeatResetsThenSwitchToSelectedRideLeadInBothDirections() {
        for(int s:new int[]{1,-1}) for(boolean after:new boolean[]{false,true})
        for(boolean preserve:new boolean[]{false,true}) {
            var r=new Run(s,after,preserve,3,0,0);
            r.takeoff();
            r.fix(.2*s,100);
            r.fix(1.5*s,100);
            assertTrue(r.starts().isEmpty());
            r.fix(1.7*s,100);
            r.now+=150;
            r.ltf.tick(); // Changing the effective side of the reset must not stop it.
            r.fix(1.7*s,100);
            assertEquals(1,r.starts().size());
            assertEquals(preserve?3*s:0,(double)r.starts().get(0).get("signedLeadM"),1e-6);
            double next=(preserve?6.5:3.5)*s;
            r.fix(next,100);
            r.fix(next,100);
            assertEquals(2,r.starts().size());
            assertEquals(preserve?3*s:0,(double)r.starts().get(1).get("signedLeadM"),1e-6);
            r.fix(next-.8*s,100);
            assertEquals(2,r.starts().size());
            r.fix(next-1.7*s,100);
            assertEquals(3,r.starts().size());
            assertEquals(after?-3*s:0,(double)r.starts().get(2).get("signedLeadM"),1e-6);
            assertEquals(1,r.gps.receivedTaps());
            assertEquals(1,r.gps.tapTakeoffs());
            assertEquals(0,r.gps.speedTakeoffs());
            assertEquals(0,r.ltf.dashboard().confirmedHs());
        }
    }

    @Test public void pureRadialMotionStationaryAndStaleFixHoldUntilExpiry() {
        var r=new Run(1,true,true,3,0,0);
        r.takeoff();
        r.fix(-1.8,100);
        r.fix(-1.8,96);
        r.fix(-1.8,103);
        r.now+=3000;
        r.ltf.tick();
        assertTrue(r.starts().isEmpty());
        r.now=r.gps.rideUntil();
        r.fix(-1.8,103);
        assertEquals("S01",r.starts().get(0).get("branch"));
        assertEquals(3.0,r.starts().get(0).get("signedLeadM"));
        r.decision("F08 ride ended");
    }

    @Test public void reversalBeforeTapLineAndAcrossBatchedFixesUsesLatestFix() {
        var r=new Run(1,true,true,10,0,0);
        r.takeoff();
        r.now+=1000;
        r.read(Geo.destination(ORIGIN,0,100),r.now);
        r.now+=1000;
        r.read(Geo.destination(ORIGIN,Math.toDegrees(-.016),100),r.now);
        r.ltf.tick();
        assertEquals(-10.0,r.starts().get(0).get("signedLeadM"));
        assertEquals(4L,r.starts().get(0).get("aimSourcePacket"));
        r.decision("F05 reversal");
    }

    @Test public void reversalDuringResetStopsBeforeReaimAndIgnoresRemainingCooldown() {
        var r=new Run(1,true,true,10,0,5000);
        r.takeoff();
        r.fix(1.7,100);
        assertEquals(1,r.starts().size());
        r.fix(-.2,100); // Long CW correction is still in flight.
        r.decision("F05 reversal");
        assertEquals(1,r.starts().size());
        assertEquals("ltf_pan_stop_sent",r.events.get(r.events.size()-1).get("event"));
        r.now+=100;
        r.ltf.tick();
        assertEquals(2,r.starts().size());
        assertEquals(-10.0,r.starts().get(1).get("signedLeadM"));
        var names=r.events.stream().map(e->e.get("event")).toList();
        assertTrue(names.indexOf("ltf_pan_stopped")>names.indexOf("ltf_pan_stop_sent"));
        assertTrue(names.lastIndexOf("ltf_pan_start_sent")>names.indexOf("ltf_pan_stopped"));
    }

    @Test public void stoppedResetObservesCooldownAndUsesFreshFixWhenItEnds() {
        var r=new Run(-1,false,false,3,0,2000);
        r.takeoff();
        r.fix(-1.8,100);
        r.fix(-1.8,100); // confirmed stop
        r.fix(-4,100);
        assertEquals(1,r.starts().size());
        r.fix(-5,100);
        assertEquals(2,r.starts().size());
        assertEquals((long)r.packet,r.starts().get(1).get("aimSourcePacket"));
        assertEquals(-3.2,(double)r.starts().get(1).get("signedGapM"),.01);
    }

    @Test public void distinctTapAndFurthestFixRemainSeparateAndLeadOffSkipsCycle() {
        var r=new Run(1,false,false,3,0,0);
        r.read(Geo.destination(ORIGIN,Geo.wrap(Math.toDegrees(-.04)),100),r.now);
        r.gps.tapTakeoff(r.now,"SINGLE_TAP");
        r.fix(-3,102);
        r.gps.tapTakeoff(r.now,"DOUBLE_TAP");
        r.fix(-4,103); // New furthest reference, not the tap origin.
        r.fix(-1.8,102);
        assertEquals(2L,r.decision("F01 initial hold").get("tapPacket"));
        assertEquals(2,r.gps.receivedTaps());
        assertEquals(1,r.gps.tapTakeoffs());
        assertTrue(r.starts().isEmpty());

        var off=new Run(1,false,true,3,0,0);
        off.options=new Gpf.AimOptions(1,false,3,0,false,Gpf.RidePan.GOTOF,false);
        off.takeoff();
        assertEquals(1,off.starts().size());
        assertEquals(-1.8,(double)off.starts().get(0).get("signedGapM"),.01);
    }

    @Test public void switchToHoldOrResetGpsCannotCarryHoldOverToNormalTracking() {
        var r=new Run(1,false,true,3,0,0);
        r.takeoff();
        r.options=new Gpf.AimOptions(1,true,3,1,false,Gpf.RidePan.HOLD,false);
        r.fix(2,100);
        r.decision("live framing changed");
        assertTrue(r.starts().isEmpty());
        r.gps.reset();
        r.fix(3,100);
        assertEquals("S01",r.starts().get(0).get("branch"));

        var batch=new Run(1,true,true,3,0,0);
        batch.read(Geo.destination(ORIGIN,358,100),batch.now);
        batch.gps.tapTakeoff(batch.now,"DOUBLE_TAP");
        batch.now+=1000;
        batch.read(Geo.destination(ORIGIN,359,99.9),batch.now);
        batch.gps.reset(); // Sender restarted before the first encoder evaluation.
        batch.fix(3,100);
        assertEquals("S01",batch.starts().get(0).get("branch"));
    }

    @Test public void speedAndOutOfBoundsTakeoffsKeepNormalRideTarget() {
        var speed=new Run(1,true,true,3,0,0);
        speed.fix(-5,100);
        speed.fix(-1,100);
        assertEquals("speed",speed.gps.windowSource());
        assertEquals(-3.0,speed.starts().get(speed.starts().size()-1).get("signedLeadM"));
        var out=new Run(1,true,true,3,20,0);
        out.read(Geo.destination(ORIGIN,24,101),out.now);
        out.gps.tapTakeoff(out.now,"DOUBLE_TAP");
        out.fix(Math.toRadians(25)*100,100);
        assertEquals(-3.0,out.starts().get(0).get("signedLeadM"));
        out.decision("takeoff outside tap and aim lines");
    }
}
