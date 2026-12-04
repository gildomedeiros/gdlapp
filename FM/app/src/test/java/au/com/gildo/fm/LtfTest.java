package au.com.gildo.fm;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import org.junit.Test;

import static org.junit.Assert.*;

public class LtfTest {
    private static final int MID = 0x800000;
    private final GoTo.Point pivot = new GoTo.Point(-28, 153, 2);
    private final ArrayList<String> commands = new ArrayList<>();
    private final ArrayList<String> events = new ArrayList<>();
    private final java.util.Map<String,java.util.Map<String,Object>> last = new java.util.HashMap<>();
    private final GoTo.Trace trace = (event, fields) -> {
        events.add(event);
        var row=new java.util.HashMap<String,Object>();
        for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
        last.put(event,row);
        if (event.equals("ltf_pan_start_sent"))
            for (int i=0; i<fields.length; i+=2)
                if ("packet".equals(fields[i])) lastStartPacket=(long)fields[i+1];
    };
    private long now = 1000;
    private int sequence;
    private boolean loseStartReply, loseEncoderReply, loseStopCommand, routeOffline, reportsMoving;
    private Integer encoderOverride;
    private long lastStartPacket = -1;
    private final ReplayMount motors = new ReplayMount(() -> now, MID, MID);
    private final GoTo mount = new GoTo(new GoTo.Model() {
        public long time() { return now; }
        public String reply(String command, long at) throws IOException {
            if(routeOffline) throw new IOException("Wi-Fi route lost");
            commands.add(command);
            if(command.equals("f1") && reportsMoving) return "011";
            if(command.equals("j1") && encoderOverride!=null) return GoTo.encode(encoderOverride);
            if (command.equals("j1") && loseEncoderReply) {
                loseEncoderReply = false;
                throw new IOException("encoder reply lost");
            }
            if (command.equals("K1") && loseStopCommand) {
                loseStopCommand = false;
                throw new IOException("Stop command lost");
            }
            String reply = motors.reply(command, at);
            if (command.equals("J1") && loseStartReply) {
                loseStartReply = false;
                throw new IOException("Start reply lost after motor moved");
            }
            return reply;
        }
    }, trace);
    private final Gpf gps = new Gpf(pivot, 0, 2000, 5, 50, 12, 2, this::selectedSide, trace);
    private Gpf.AimOptions options = new Gpf.AimOptions(-1, true);
    private final Ltf ltf = new Ltf(mount, new GoTo.MountSetup(ReplayMount.CPR, ReplayMount.CPR, "", ""),
        new GoTo.Reference(pivot, 0, 0, MID, MID, 1, -1), gps, () -> true, () -> options, ReplayMount.PAN, new Ltf.Speeds(800,9,1.1), 60_000, 1.5, 1.5, null);

    private int selectedSide() { return options.side(); }

    private void fix(double bearing, double range) {
        var p = Geo.destination(pivot, bearing, range);
        gps.observe(LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0", ++sequence, now, p.lat(), p.lon())), now, null);
    }

    @Test public void lostGotoStartReplyStopsAndRestartsOnNewFix() {
        fix(30, 100);
        loseStartReply = true;
        ltf.tick();
        assertTrue(commands.contains("K1"));
        assertTrue(events.contains("ltf_pan_failure"));
        ltf.tick(); // Confirm stop.
        ltf.tick(); // Do not retry the failed fix.
        assertEquals(1, commands.stream().filter("J1"::equals).count());
        now += 500;
        fix(30, 100);
        ltf.tick();
        assertEquals(2, commands.stream().filter("J1"::equals).count());
    }

    @Test public void oppositeGotoStopsBeforeHsAndStaleGpsStopsHs() {
        fix(3, 100);
        ltf.tick();
        assertTrue(commands.contains("G100"));
        now += 500;
        fix(359.8, 100);
        ltf.tick();
        assertTrue(commands.contains("K1"));
        assertFalse(commands.contains("G131"));
        ltf.tick(); // Confirm stop before setting another mode.
        ltf.tick();
        assertTrue(commands.contains("G131"));
        assertTrue(commands.indexOf("K1") < commands.indexOf("G131"));
        now += 2100;
        ltf.tick();
        assertEquals(2, commands.stream().filter("K1"::equals).count());
    }

    @Test public void matchingGotoFinishesAndHsContinuesAfterOneMissingEncoderReply() {
        fix(350, 100);
        ltf.tick();
        now += 500;
        fix(346.5, 100);
        ltf.tick();
        assertFalse(commands.contains("K1"));
        assertFalse(commands.contains("G131"));
        for (int i = 0; i < 8; i++) {
            now += 500;
            fix(346.5, 100);
            ltf.tick();
        }
        assertTrue(events.contains("gotof_finished"));
        assertTrue(commands.contains("G131"));
        loseEncoderReply = true;
        ltf.tick();
        assertFalse(commands.contains("K1"));
        now += 150;
        ltf.tick();
        assertTrue(events.contains("ltf_encoder_recovered"));
        assertEquals(2, commands.stream().filter("J1"::equals).count());
    }

    @Test public void failedStopDoesNotAllowModeChangeUntilRetriedAndConfirmed() {
        fix(3, 100);
        ltf.tick();
        now += 500;
        fix(359.8, 100);
        loseStopCommand = true;
        ltf.tick();
        ltf.tick();
        assertTrue(events.contains("ltf_pan_stop_failed"));
        assertFalse(commands.contains("G131"));
        now += 500;
        ltf.tick(); // The simulator's GoTo has now stopped on its own.
        ltf.tick();
        assertTrue(commands.contains("G131"));
        assertTrue(events.contains("ltf_pan_stopped"));
    }

    @Test public void gotoFinishesItsOriginalTargetThenUsesLatestOptions() {
        fix(30, 100);
        ltf.tick();
        String originalTarget = commands.stream().filter(c -> c.startsWith("S1")).findFirst().orElseThrow();
        options = new Gpf.AimOptions(1, false);
        now += 500;
        fix(30, 100);
        ltf.tick();
        assertFalse(commands.contains("K1"));
        assertEquals(1, commands.stream().filter(c -> c.startsWith("S1")).count());

        now += 10_000;
        fix(30, 100);
        ltf.tick(); // Observe the original move finish.
        ltf.tick();
        var targets = commands.stream().filter(c -> c.startsWith("S1")).toList();
        assertEquals(2, targets.size());
        assertNotEquals(originalTarget, targets.get(1));
        assertEquals("S1" + GoTo.encode(MID + Math.round(ReplayMount.CPR / 12f)), targets.get(1));
    }

    @Test public void hsKeepsItsDirectionAndLeadUntilTheNaturalTargetCrossing() {
        fix(0, 100);
        now += 600;
        fix(356, 100);
        ltf.tick();
        assertTrue(commands.contains("G131"));
        options = new Gpf.AimOptions(1, false);

        now += 1350; // At 800x the motor has swept about 4.51 degrees.
        fix(356, 100);
        ltf.tick(); // Past the raw GPS bearing, still short of the original lead point.
        assertFalse(commands.contains("K1"));
        assertFalse(commands.contains("G130"));
        now += 400;
        ltf.tick(); // Cross the original lead point.
        assertTrue(commands.contains("K1"));
        ltf.tick(); // Confirm stop.
        ltf.tick(); // The raw position is now ahead in the new CW direction.
        assertTrue(commands.indexOf("G130") > commands.indexOf("K1"));
    }

    @Test public void oppositeFastMoveWidensWithoutStartingOrExtendingPanWindow() {
        fix(0,100);
        now += 600;
        fix(4,100);
        assertTrue(gps.fresh(now).riding());
        assertFalse(gps.inWaveWindow(now,60_000));
        assertEquals(now+60_000,gps.oppositeZoomUntil(60_000));
        now += 600;
        fix(0,100);
        long matching = now;
        assertTrue(gps.inWaveWindow(now,60_000));
        now += 600;
        fix(4,100);
        assertEquals(now+60_000,gps.oppositeZoomUntil(60_000));
        assertFalse(gps.inWaveWindow(matching+60_000,60_000));
        ltf.tick();
        assertTrue(events.contains("ltf_zoom_window"));
        gps.reset();
        assertEquals(-1,gps.oppositeZoomUntil(60_000));
    }

    @Test public void zoomFactorUsesNormalOpticalZoomAndClampsAtOne() {
        var settings=new CameraSettings(FmService.DEFAULTS.clone());
        var zoom=new ZoomPlan();
        var normal=zoom.decide(settings,new ZoomPlan.Input(197,0,true,1),1000,0,200,1);
        var wide=zoom.decide(settings,new ZoomPlan.Input(197,0,true,1,.7),1001,0,200,1);
        assertEquals(8,((Number)normal.fields.get("limitedOpticalZoom")).doubleValue(),.001);
        assertEquals(5.6,((Number)wide.fields.get("limitedOpticalZoom")).doubleValue(),.001);
        var close=zoom.decide(settings,new ZoomPlan.Input(20,0,true,1,.7),1002,0,200,1);
        assertEquals(1,((Number)close.fields.get("limitedOpticalZoom")).doubleValue(),.001);
        var restored=zoom.decide(settings,new ZoomPlan.Input(197,0,true,1),1003,0,200,1);
        assertEquals(normal.target,restored.target);
    }

    @Test public void gotoAllowsMoreErrorBeforeTurningAwayFromSelectedSide() {
        fix(Math.toDegrees(4.0 / 100), 100); // Lead point is 2 m CW, away from ACW.
        ltf.tick();
        assertFalse(commands.contains("J1"));
        now += 500;
        fix(Math.toDegrees(4.5 / 100), 100); // Lead point is now 2.5 m CW.
        ltf.tick();
        assertTrue(commands.contains("J1"));
    }

    @Test public void gotoTurnsTowardSelectedSideAtBaseTolerance() {
        fix(Math.toDegrees(.25 / 100), 100); // Lead point is 1.75 m ACW.
        ltf.tick();
        assertTrue(commands.contains("J1"));
    }

    @Test public void reconnectConfirmsStopBeforeResumingOnLatestFix() {
        fix(30,100); ltf.tick();
        routeOffline=true;
        now+=500; fix(31,100); ltf.tick(); // Status and initial Stop cannot get through.
        assertTrue(events.contains("ltf_pan_stop_failed"));
        now+=500; fix(32,100); ltf.tick(); // Latest fix arrives while disconnected.
        routeOffline=false;
        now+=500; ltf.tick(); // Motor still moving, send Stop on restored route.
        assertEquals("K1",commands.get(commands.size()-1));
        now+=500; ltf.tick(); // Status confirms stopped.
        assertTrue(events.contains("ltf_pan_stopped"));
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        now+=150; ltf.tick(); // No new GPS packet on reconnection; the latest fix is still fresh.
        assertEquals(3,lastStartPacket);
        assertEquals(2,commands.stream().filter("J1"::equals).count());
    }

    @Test public void sideChangeAndFastFixDoNotInterruptCorrectClockwiseGoto() {
        fix(20,100); ltf.tick(); // ACW selected, GoTo is moving CW.
        options=new Gpf.AimOptions(1,false);
        now+=500; fix(23,100); ltf.tick(); // Fast CW qualifies the next move.
        assertTrue(gps.inWaveWindow(now,60_000));
        assertEquals(new Gpf.AimOptions(-1,true),ltf.activeOptions());
        assertFalse(commands.contains("K1"));
        now+=8_000; fix(30,100); ltf.tick(); // GoTo has finished.
        assertNull(ltf.activeOptions());
        ltf.tick();
        assertTrue(commands.contains("G130"));
        assertEquals(options,ltf.activeOptions());
        assertEquals(sequence,lastStartPacket);
    }

    @Test public void pendingOppositeRideDoesNotInterruptOrExtendAnActiveHsRide() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        assertTrue(commands.contains("G131"));
        options=new Gpf.AimOptions(1,false);
        reportsMoving=true;
        now+=59_500; fix(350,100); encoderOverride=MID-50; ltf.tick(); // Slow over the long interval.
        now+=500; fix(353.5,100); ltf.tick(); // New side qualifies exactly when old window expires.
        assertTrue(gps.inWaveWindow(now,60_000));
        assertTrue(commands.contains("K1"));
        assertFalse(commands.contains("G130"));
    }

    @Test public void pendingSwitchDoesNotHideGenuineTakeoffOnActiveSide() {
        fix(20,100); ltf.tick(); // CW GoTo with ACW selected for this move.
        options=new Gpf.AimOptions(1,false);
        now+=500; fix(16.5,100); ltf.tick(); // Genuine ACW takeoff still interrupts the opposite GoTo.
        assertTrue(commands.contains("K1"));
    }

    @Test public void matchingGotoStallStopsThenHandsFreshTargetToHs() {
        fix(350,100); ltf.tick();
        reportsMoving=true; encoderOverride=MID;
        for(int i=1;i<=6;i++) {
            now+=500; fix(350-3*i,100); ltf.tick();
            if(i<6) assertFalse(commands.contains("K1"));
        }
        assertTrue(events.contains("gotof_stalled"));
        assertTrue(commands.contains("K1"));
        assertFalse(commands.contains("G131"));
        reportsMoving=false; encoderOverride=null;
        now+=150; ltf.tick(); ltf.tick();
        assertTrue(commands.contains("G131"));
        assertEquals(sequence,lastStartPacket);
    }

    @Test public void slowRealGotoProgressResetsStallClockAndBackAndForthNoiseDoesNot() {
        fix(350,100); ltf.tick();
        reportsMoving=true;
        for(int i=1;i<=12;i++) {
            now+=500; fix(346.5,100); encoderOverride=MID-(i/4); ltf.tick();
            assertFalse(commands.contains("K1"));
        }
        for(int i=1;i<=6;i++) {
            now+=500; fix(346.5,100); encoderOverride=MID-3+(i%2); ltf.tick();
        }
        assertTrue(events.contains("gotof_stalled"));
    }

    @Test public void missingHsSampleThenCrossingStopsOnFirstGoodReading() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        int n=commands.size();
        now+=150; loseEncoderReply=true; ltf.tick();
        assertEquals(java.util.List.of("j1"),commands.subList(n,commands.size()));
        now+=150; encoderOverride=MID-ReplayMount.CPR/30; ltf.tick();
        assertEquals(java.util.List.of("j1","j1","K1"),commands.subList(n,commands.size()));
    }

    @Test public void eachNewSlewSendsItsFirstStopEvenInsideThePreviousRetryInterval() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        encoderOverride=MID-ReplayMount.CPR/72; // Camera at -5 degrees, beyond the first lead target.
        now+=100; ltf.tick();
        assertEquals(1,commands.stream().filter("K1"::equals).count());
        now+=50; ltf.tick(); // Full stop confirmed.
        now+=150; fix(355.5,100); ltf.tick(); // Next lead target is ahead at about -5.65 degrees.
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        now+=100; encoderOverride=MID-ReplayMount.CPR/55; ltf.tick();
        assertEquals(2,commands.stream().filter("K1"::equals).count());
    }

    @Test public void restoredRouteDoesNotStartOnExpiredFix() {
        fix(30,100); ltf.tick();
        routeOffline=true; now+=500; ltf.tick();
        routeOffline=false; now+=5_000; ltf.tick(); ltf.tick(); ltf.tick();
        assertTrue(events.contains("ltf_pan_stopped"));
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        fix(32,100); ltf.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
    }

    @Test public void repeatedHsReadFailureRequiresConfirmedStop() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        now+=150; loseEncoderReply=true; ltf.tick();
        now+=150; loseEncoderReply=true; ltf.tick();
        assertTrue(commands.contains("K1"));
        ltf.tick();
        assertTrue(events.contains("ltf_pan_stopped"));
        now+=500; fix(353,100); ltf.tick();
        assertEquals(sequence,lastStartPacket);
    }

    @Test public void delayedHsRetryStopsWhenFeedbackBudgetHasExpired() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        now+=150; loseEncoderReply=true; ltf.tick();
        now+=Ltf.ENCODER_RETRY_MS; fix(353,100); int n=commands.size(); ltf.tick();
        assertEquals(java.util.List.of("K1"),commands.subList(n,commands.size()));
    }

    @Test public void firstHsThenRangeRestartAndFreshWindow() throws Exception {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        assertEquals(800.0,last.get("ltf_pan_start_sent").get("hsSidereal"));
        int firstPeriod=(int)last.get("ltf_pan_start_sent").get("period");
        now+=150;fix(355.5,100);ltf.tick(); // A newer fix while moving must not reprogram speed.
        assertEquals(1,commands.stream().filter(v->v.startsWith("I1")).count());
        encoderOverride=MID-ReplayMount.CPR/60; now+=100; ltf.tick();
        var stop=last.get("ltf_pan_stop_decision");
        assertEquals((long)sequence,stop.get("packet"));
        assertEquals(encoderOverride,stop.get("encoderCount"));
        assertEquals(now,stop.get("encoderReadMs"));
        assertEquals("HS target crossed",stop.get("reason"));
        now+=150; ltf.tick(); now+=500;fix(353,100);ltf.tick();
        var start=last.get("ltf_pan_start_sent");
        assertEquals("range restart",start.get("speedReason"));
        assertEquals(AimAtSurfer.siderealForRange(100)*1.1,(double)start.get("hsSidereal"),0.001);
        assertTrue((int)start.get("period")>firstPeriod);
        assertTrue(commands.contains("I1"+GoTo.encode((int)start.get("period"))));
        now+=2100;ltf.tick();now+=150;ltf.tick(); // HS stopped on stale GPS.
        now+=61_000;fix(352,100);now+=500;fix(350,100);ltf.tick();
        assertEquals("first HS in wave window",last.get("ltf_pan_start_sent").get("speedReason"));
    }

    @Test public void speedBoundsAndIndependentSettingsMatchLtAtDefaults() {
        var s=new Ltf.Speeds(650,9,1.1);
        assertEquals(650,s.rate(false,500),0);
        for(double m:new double[]{5,15,100,200,4000})
            assertEquals(Math.min(800,AimAtSurfer.siderealForRange(m)*1.1),s.rate(true,m),1e-10);
        assertEquals(128,new Ltf.Speeds(800,1,.5).rate(true,3000),0);
    }

    @Test public void idleReasonRecordedOnceForAHeldFix() {
        options=new Gpf.AimOptions(-1,false);fix(0.2,100); ltf.tick();ltf.tick();
        assertEquals(1,events.stream().filter("ltf_pan_idle"::equals).count());
        assertEquals("Inside GoTo tolerance",last.get("ltf_pan_idle").get("reason"));
    }

    @Test public void rejectsJumpThenReacquiresAStableUsableFix() {
        fix(0, 100);
        now += 500;
        fix(0, 130);
        assertEquals(1, gps.fresh(now).packet());
        for (int i = 0; i < 4; i++) {
            now += 500;
            fix(0, 130);
        }
        assertEquals(sequence, gps.fresh(now).packet());
        assertFalse(gps.inWaveWindow(now, 60_000));
        assertTrue(events.contains("gpf_reacquired"));
    }
}
