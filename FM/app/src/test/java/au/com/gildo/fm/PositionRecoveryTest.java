package au.com.gildo.fm;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Test;

public class PositionRecoveryTest {
    private static final int MID = 0x800000;
    private final GoTo.Point pivot = new GoTo.Point(-28, 153, 0);
    private long now = 1000, id;
    private boolean active = true, tiltMoving, failNextTiltRead;
    private long setTargetDelay;
    private final ReplayMount motors = new ReplayMount(() -> now, MID, MID);
    private final List<String> commands = new ArrayList<>();
    private final Map<String, List<Map<String,Object>>> events = new HashMap<>();
    private final GoTo.Trace trace = (name, fields) -> {
        if (!name.startsWith("pr_")) return;
        var row = new HashMap<String,Object>();
        for (int i = 0; i < fields.length; i += 2) row.put((String)fields[i], fields[i+1]);
        events.computeIfAbsent(name, k -> new ArrayList<>()).add(row);
    };
    private final GoTo gt = new GoTo(new GoTo.Model() {
        public long time() { return now; }
        public String reply(String command, long t) throws IOException {
            commands.add(command);
            if (command.startsWith("S1")) now += setTargetDelay;
            if (command.equals("f2") && failNextTiltRead) {
                failNextTiltRead = false;
                throw new IOException("missing tilt status");
            }
            if (command.equals("f2") && tiltMoving) return "011";
            return motors.reply(command, t);
        }
    }, trace);
    private final LiveTracking lt = new LiveTracking(gt, ReplayMount.CPR, ReplayMount.PAN, null,
        true, 1, () -> active, s -> {});
    private final GoTo.Reference reference = new GoTo.Reference(pivot, 0, 0, MID, MID, 1, 1);
    private final PositionRecovery pr = new PositionRecovery(gt, reference, ReplayMount.CPR,
        1500, 5, 30, 60, () -> active);
    private final LiveSpeedReport speed = new LiveSpeedReport(pivot, ReplayMount.CPR, 1, 1500, lt.panFeedback, 12);
    private final LiveGpsSource source = new LiveGpsSource(now);

    private void fix(double bearing, double range) {
        var point = Geo.destination(pivot, bearing, range);
        var packet = LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0",++id, now, point.lat(), point.lon()));
        var fix = source.toFilterInput(packet, now, pivot, 0, true);
        pr.observe(fix, range < 5, lt.lastPanSample());
        speed.fix(fix);
        speed.report(now, trace);
    }

    private void tick(double bearing, double range) throws IOException {
        fix(bearing, range);
        pr.tick(lt, speed);
        now += 500;
    }

    private void reachTakeover() throws IOException {
        // The first in-range position starts the distance timer.
        while (now < 31000) tick(20, 100);
        assertFalse(pr.ownsMount());
        assertFalse(commands.contains("J1"));
        tick(20, 100);
        assertTrue(pr.ownsMount());
        assertEquals(30000L, events.get("pr_takeover").get(0).get("elapsedMs"));
    }

    @Test public void snapshotsOnceAndHandsBackOnlyWithBothAxesConfirmedStopped() throws Exception {
        reachTakeover();
        tick(20,100);
        assertTrue(commands.contains("J1"));
        long snapshot = id;
        tiltMoving = true;
        for (int i=0;i<20;i++) tick(20,100);
        assertTrue(pr.ownsMount());
        assertEquals(1, commands.stream().filter(c -> c.startsWith("S1")).count());
        assertFalse(events.containsKey("pr_handover"));
        tiltMoving = false;
        failNextTiltRead = true;
        tick(20,100);
        assertTrue(pr.ownsMount());
        tick(20,100);
        assertFalse(pr.ownsMount());
        var row = events.get("pr_handover").get(0);
        assertEquals(snapshot,row.get("snapshotPacket"));
        assertEquals(id,row.get("latestPacket"));
        assertEquals(true,row.get("panStopped"));
        assertEquals(true,row.get("tiltStopped"));
        assertEquals(0L,commands.stream().filter("J2"::equals).count());
        lt.track(new LiveTracking.Targets(id,1,GoTo.panTarget(70,reference,ReplayMount.CPR),null,1,100),false);
        assertEquals(2L,commands.stream().filter("J1"::equals).count());
        for(int i=0;i<10;i++) tick(70,100);
        assertEquals(1,events.get("pr_takeover").size());
    }

    private void trackPublication(long packet, long sourceTime, long revision) throws IOException {
        var point = Geo.destination(pivot, 70, 100);
        var gps = LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0", packet, sourceTime, point.lat(), point.lon()));
        var fix = source.toFilterInput(gps, sourceTime, pivot, 0);
        var published = new LiveGpsFilter.Snapshot(fix, LiveGpsSource.Direction.CLOCKWISE,
            LiveGpsFilter.State.MOVING, revision, now, now, List.of(), point, 0);
        var target = new LiveTracking.Targets(packet, revision, GoTo.panTarget(70, reference, ReplayMount.CPR), null, 1, 100);
        pr.track(lt, speed, published, target, false);
    }

    @Test public void handoverUsesFixOrderEvenWhenAnOldTargetGetsNewFreshnessOrRevision() throws Exception {
        reachTakeover();
        tick(20, 100);
        long snapshot = id;
        long snapshotTime = (long)events.get("pr_snapshot").get(0).get("sourceReceivedMs");
        while (pr.ownsMount()) tick(20, 100);
        trackPublication(snapshot - 1, snapshotTime - 500, 1);
        trackPublication(snapshot - 1, snapshotTime - 500, 1); // Freshness-only update.
        trackPublication(snapshot, snapshotTime, 2); // Same fix published later as a centre.
        assertEquals(1L, commands.stream().filter("J1"::equals).count());
        assertEquals(2, events.get("pr_target_retired").size());
        trackPublication(snapshot + 1, snapshotTime, 3); // Subsequent packet in the same receipt millisecond.
        assertEquals(2L, commands.stream().filter("J1"::equals).count());
    }

    @Test public void targetReceivedDuringRecoveryCanStartOnTheHandoverTick() throws Exception {
        reachTakeover();
        tick(20, 100);
        long packet = id + 1, received = now;
        tiltMoving = true;
        for (int i=0; i<20; i++) tick(20, 100);
        trackPublication(packet, received, 3);
        assertTrue(pr.ownsMount());
        tiltMoving = false;
        trackPublication(packet, received, 3);
        assertFalse(pr.ownsMount());
        assertEquals(2L, commands.stream().filter("J1"::equals).count());
    }

    @Test public void proximityDuringMoveStopsPanAndRequiresNewTimerOutsideMinimum() throws Exception {
        reachTakeover();
        tick(20,100);
        tiltMoving = true;
        tick(20,2);
        assertTrue(commands.contains("K1"));
        assertTrue(pr.ownsMount());
        tiltMoving = false;
        tick(20,2);
        assertFalse(pr.ownsMount());
        for(int i=0;i<80;i++) tick(20,2);
        for(int i=0;i<40;i++) tick(20,100);
        assertEquals(1,events.get("pr_takeover").size());
    }

    @Test public void staleGpsLeavesRecoveryReadyForTheFirstFreshFix() throws Exception {
        tick(20,100);
        now = 32000;
        speed.report(now, trace);
        assertFalse(pr.tick(lt, speed));
        assertTrue(events.containsKey("pr_ready"));
        assertTrue(events.containsKey("pr_wait_for_fresh_fix"));
        assertFalse(events.containsKey("pr_timer_reset"));
        assertFalse(pr.ownsMount());
        tick(340,100);
        assertTrue(pr.ownsMount());
        pr.tick(lt, speed);
        assertEquals(id, events.get("pr_snapshot").get(0).get("packet"));
        assertEquals(1, events.get("pr_timer_start").size());
    }

    @Test public void twoFreshInsideFixesClearReadyAndOneOutsideBreaksThePair() throws Exception {
        // Age out between fixes so the speed detector cannot interpret these jumps as a ride.
        tick(20,100);
        now = 32000;
        pr.tick(lt,speed);
        tick(1,100);                         // First inside.
        pr.tick(lt,speed);                   // Rechecking the same fix cannot count twice.
        assertFalse(events.containsKey("pr_timer_reset"));
        now += 2000;
        tick(20,100);                        // Still READY; outside starts a new pair.
        assertTrue(pr.ownsMount());
        now += 2000;
        tick(359,100);                       // First inside again; no recovery motion needed.
        assertFalse(events.containsKey("pr_timer_reset"));
        tick(359,100);                       // Second, separate GPS packet at the same coordinates.
        assertEquals(id, events.get("pr_timer_reset").get(0).get("packet"));
        assertFalse(commands.contains("J1"));
        now += 2000;
        tick(20,100);
        assertFalse(pr.ownsMount());
        assertEquals(2, events.get("pr_timer_start").size());
    }

    @Test public void staleSnapshotImmediatelyBeforeStartKeepsTheElapsedTimer() throws Exception {
        reachTakeover();
        setTargetDelay = 2000;
        tick(20,100);
        assertFalse(commands.contains("J1"));
        setTargetDelay = 0;
        pr.tick(lt,speed);                   // Both axes stopped; return control.
        assertFalse(pr.ownsMount());
        tick(340,100);                       // Next fresh fix, no second countdown.
        assertTrue(pr.ownsMount());
        pr.tick(lt,speed);
        assertEquals(id,events.get("pr_snapshot").get(0).get("packet"));
        assertEquals(1,events.get("pr_timer_start").size());
    }

    @Test public void oppositeRideStopsRecoveryAndProtectionExpiresFromLastDetection() throws Exception {
        reachTakeover();
        tick(20,100);
        assertTrue(commands.contains("J1"));
        tiltMoving = true;
        tick(320,100);
        tick(310,100);
        assertTrue(speed.lastRideDetectedAt() >= 0);
        assertEquals("Opposite ride direction",events.get("pr_cancel").get(0).get("reason"));
        assertTrue(commands.contains("K1"));
        assertTrue(pr.ownsMount());
        tiltMoving = false;
        tick(90,100);
        assertFalse(pr.ownsMount());
        for (int i=0;i<110;i++) tick(90,100);
        assertEquals(1,events.get("pr_snapshot").size());
        assertTrue(events.get("pr_wave_window").size() >= 2);
        long expiry = speed.lastRideDetectedAt()+60000;
        now = expiry-1;
        fix(90,100);
        assertFalse(pr.tick(lt,speed));
        now = expiry;
        assertTrue(pr.tick(lt,speed));        // Already due. Wave OFF reconfirmation is unnecessary.
        pr.tick(lt,speed);
        assertEquals(2, events.get("pr_snapshot").size());
    }

    @Test public void sameDirectionRideFinishesSnapshotAndLaterOppositeRideCanInterrupt() throws Exception {
        reachTakeover();
        tick(20,100);
        tiltMoving=true;
        tick(70,100);
        tick(80,100);
        assertTrue(speed.lastRideDetectedAt()>=0);
        assertEquals(1,speed.lastRideTurn());
        assertFalse(commands.contains("K1"));
        assertEquals("keep_snapshot",events.get("pr_ride_direction").get(0).get("decision"));
        tick(310,100);
        tick(300,100);
        assertEquals(-1,speed.lastRideTurn());
        assertTrue(commands.contains("K1"));
        assertEquals(1,events.get("pr_cancel").size());
    }

    @Test public void sameDirectionRideHandsBackAtOriginalTarget() throws Exception {
        reachTakeover();
        tick(20,100);
        for(int i=0;i<20;i++) tick(70,100);
        assertFalse(commands.contains("K1"));
        assertFalse(pr.ownsMount());
        assertEquals(1,events.get("pr_snapshot").size());
        assertEquals(1,events.get("pr_handover").size());
    }

    @Test public void radialRideDoesNotInterruptSnapshotPan() throws Exception {
        reachTakeover();
        tick(20,100);
        tick(20,140);
        tick(20,180);
        assertTrue(speed.lastRideDetectedAt()>=0);
        assertEquals(0,speed.lastRideTurn());
        assertEquals("keep_snapshot",events.get("pr_ride_direction").get(0).get("decision"));
        assertFalse(commands.contains("K1"));
    }

    @Test public void stopPressedAfterTakeoverPreventsRecoveryStart() throws Exception {
        reachTakeover();
        active = false;
        tick(20,100);
        assertFalse(commands.contains("J1"));
    }

    @Test public void rideStartingBeforeSnapshotPreventsRecoveryStart() throws Exception {
        reachTakeover();
        now += 500;
        tick(80,100);
        tick(80,100);
        assertFalse(commands.contains("J1"));
        assertFalse(pr.ownsMount());
    }
}

