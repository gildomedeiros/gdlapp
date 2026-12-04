package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.Locale;
import org.junit.Test;

import static au.com.gildo.fm.LiveGpsSource.Direction.*;
import static org.junit.Assert.*;

public class LiveGpsFilterTest {
    private static final GoTo.Point MOUNT = new GoTo.Point(-28.079233, 153.401026, 4);
    private final LiveGpsSource source = new LiveGpsSource(0);
    private final ArrayList<String> decisions = new ArrayList<>();
    private LiveGpsFilter filter = newFilter(4, 0);
    private long senderIntervalMs = 4000; // Keep fallback fixtures below shortcut speed.

    private LiveGpsFilter newFilter(int maxHeld, double leadM) {
        return new LiveGpsFilter(MOUNT, maxHeld, 2000, leadM,
            LiveGpsFilter.DEFAULT_JUMP_CUTOFF_KMH, LiveGpsFilter.DEFAULT_REVERSAL_TOLERANCE_M, (event, fields) -> {
            if (event.equals("live_gps_filter_decision")) decisions.add(fields[1] + " " + fields[5]);
        });
    }

    @Test public void strongMoveConfirmsStartupAndReversalWithoutLead() {
        senderIntervalMs = 500;
        filter = newFilter(8, 5);
        input(1, 0, 100);
        input(2, 1, 100);
        assertEquals(CLOCKWISE, filter.latest().direction());
        assertEquals(0, filter.latest().panLeadM(), 0);
        input(3, 2, 100);
        assertEquals(5, filter.latest().panLeadM(), 0);
        input(4, 1, 100);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        assertEquals(0, filter.latest().panLeadM(), 0);
    }

    @Test public void agreeingMovesConfirmEarlyWhenRuleZeroAllowsPublication() {
        senderIntervalMs = 500;
        input(1, 0, 100);
        input(2, .55, 100);
        assertNull(filter.latest());
        input(3, 1.24, 100);
        assertEquals(CLOCKWISE, filter.latest().direction());
        assertEquals(3, filter.latest().fix().packet().sequence);

        filter.resetInput();
        input(4, 0, 100);
        input(5, .69, 100);
        input(6, 1.24, 100);
        assertNull(filter.latest()); // The qualifying second move is within the Rule 0 hold distance.
    }

    @Test public void startupAndMovingReversalRequireThreeConsecutiveFixes() {
        input(1, 0, 100);
        input(2, 2, 100);
        input(3, 4, 100);
        assertNull(filter.latest());
        input(4, 6, 100);
        assertEquals(CLOCKWISE, filter.latest().direction());
        assertEquals(4, filter.latest().fix().packet().sequence);

        input(5, 5, 100);
        input(6, 4, 100);
        assertEquals(CLOCKWISE, filter.latest().direction());
        assertEquals(1, filter.latest().revision());
        input(7, 3, 100);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        assertEquals(2, filter.latest().revision());
        assertTrue(decisions.contains("GPS_DATA_FILTER_RULE_1 confirm"));
        assertTrue(decisions.contains("GPS_DATA_FILTER_RULE_6 publish"));
    }

    @Test public void forwardSpikeDoesNotReverseThreeCorrectedClockwiseFixes() {
        startClockwise();
        input(5, 9.6, 100); // Forward spike, within the separate jump-speed cutoff.
        input(6, 8, 100);
        assertRule(1, 6, "counterclockwise direction (1/3)");
        assertEquals(5, filter.latest().fix().packet().sequence);

        input(7, 10, 100);
        assertEquals(7, filter.latest().fix().packet().sequence);
        assertEquals(CLOCKWISE, filter.latest().direction());
        input(8, 12, 100);
        assertEquals(8, filter.latest().fix().packet().sequence);
        assertEquals(CLOCKWISE, filter.latest().direction());
    }

    @Test public void aReversalCanConfirmAtTheOldTargetAfterHeldSmallMoves() {
        startClockwise();
        input(5, 6.5, 100);
        input(6, 7, 100);
        input(7, 7.5, 100);
        input(8, 7, 100);
        input(9, 6.5, 100);
        assertEquals(4, filter.latest().fix().packet().sequence);
        assertRule(1, 9, "counterclockwise direction (2/3)");

        input(10, 6, 100);
        assertEquals(10, filter.latest().fix().packet().sequence);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        assertEquals(2, filter.latest().revision());
    }

    @Test public void singleRepeatDuringMovementKeepsThreeFixReversalRule() {
        startClockwise();
        input(5, 6, 100);
        input(6, 4, 100);
        input(7, 2, 100);
        assertEquals(LiveGpsFilter.State.MOVING, filter.latest().state());
        assertEquals(CLOCKWISE, filter.latest().direction());
        input(8, 0, 100);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        assertTrue(decisions.contains("GPS_DATA_FILTER_RULE_1 clear_direction_evidence"));
    }

    @Test public void fourHalfMetreMovesHoldCoordinatesAndRefreshAgeBeforeTheFifth() {
        startClockwise();
        double halfMetre = Math.toDegrees(.5 / 100);
        for (int i = 1; i <= 4; i++) {
            input(4 + i, 6 + i * halfMetre, 100);
            assertEquals(1, filter.latest().revision());
            assertEquals(4, filter.latest().fix().packet().sequence);
            assertEquals((4 + i) * 500L, filter.latest().freshAt());
        }
        input(9, 6 + 5 * halfMetre, 100);
        assertEquals(2, filter.latest().revision());
        assertEquals(9, filter.latest().fix().packet().sequence);
        assertEquals(CLOCKWISE, filter.latest().direction());
        assertTrue(decisions.contains("GPS_DATA_FILTER_RULE_0 hold"));
    }

    @Test public void radialMovementLeavesPublishedTargetAndFreshnessIntact() {
        startClockwise();
        input(5, 6, 103);
        assertEquals(1, filter.latest().revision());
        assertEquals(2000, filter.latest().freshAt());
        assertEquals(CLOCKWISE, filter.latest().direction());
    }

    @Test public void oneSmallStepBackKeepsReversalCountWithoutPublishing() {
        startClockwise();
        input(5, 4, 100);
        input(6, 4.8, 100); // 1.40 m clockwise.
        assertEquals(4, filter.latest().fix().packet().sequence);
        assertRule(1, 6, "Kept 1/3");
        input(7, 3, 100);
        input(8, 1, 100);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
    }

    @Test public void secondSmallStepBackOrOneLargeStepClearsPendingReversal() {
        for (double step : new double[]{0.7, 1.2}) {
            filter = newFilter(4, 0);
            startClockwise();
            input(5, 4, 100);
            input(6, 4 + step, 100); // 1.22 m or 2.09 m
            int seq = 7;
            if (step == 0.7) input(seq++, 4 + 2 * step, 100); // Second small step in this attempt.
            input(seq++, 3, 100);
            input(seq++, 2, 100);
            assertEquals(CLOCKWISE, filter.latest().direction());
            input(seq, 1, 100);
            assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        }
    }

    @Test public void gapsClearPendingReversalEvidence() {
        startClockwise();
        input(5, 5, 100);
        input(6, 4, 100);
        filter.expire(5001);
        input(11, 3, 100);
        assertEquals(1, filter.latest().revision());
        input(12, 2, 100);
        assertEquals(1, filter.latest().revision());
        input(13, 1, 100);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        assertTrue(decisions.contains("GPS_DATA_FILTER_RULE_4 clear_direction_evidence"));
    }

    @Test public void repeatedFixesKeepTheTargetAndExpireAfterTheHoldLimit() {
        startClockwise();
        for (int seq = 5; seq <= 8; seq++) {
            input(seq, 6, 100);
            assertEquals(seq * 500L, filter.latest().freshAt());
        }
        for (int seq = 9; seq <= 14; seq++) input(seq, 6, 100);
        assertEquals(1, filter.latest().revision());
        assertEquals(4000, filter.latest().freshAt());
        input(15, 8, 100);
        assertRule(6, 15, "Published new target");
        filter.expire(9600);
        assertRule(4, 15, "Waiting for a fresh fix");
    }

    @Test public void leadRequiresLargeEnoughContinuingStepAndStaysOnThroughSlowdown() {
        filter = newFilter(0, 5);
        startClockwise();
        assertEquals(0, filter.latest().panLeadM(), 0);
        input(5, 6.4, 100);
        assertEquals(0, filter.latest().panLeadM(), 0);
        input(6, 6.8, 105);
        assertEquals(0, filter.latest().panLeadM(), 0);

        input(7, 8.8, 105);
        assertEquals(5, filter.latest().panLeadM(), 0);
        GoTo.Point fix = filter.latest().fix().target(), target = filter.latest().panTarget();
        assertEquals(105, Geo.distance(MOUNT.lat(), MOUNT.lon(), target.lat(), target.lon()), .0001);
        assertEquals(8.8, Geo.bearing(MOUNT.lat(), MOUNT.lon(), fix.lat(), fix.lon()), .0001);
        assertEquals(8.8 + Math.toDegrees(5.0 / 105),
            Geo.bearing(MOUNT.lat(), MOUNT.lon(), target.lat(), target.lon()), .0001);

        input(8, 9.2, 105);
        assertEquals(8, filter.latest().fix().packet().sequence);
        assertEquals(5, filter.latest().panLeadM(), 0);
    }

    @Test public void pendingReversalRetainsLeadAndConfirmedReversalPublishesWithoutIt() {
        filter = newFilter(4, 5);
        startClockwise();
        input(5, 8, 100);
        var led = filter.latest();
        assertEquals(5, led.panLeadM(), 0);
        input(6, 6, 100);
        input(7, 4, 100);
        assertSame(led, filter.latest());
        input(8, 2, 100);
        assertEquals(COUNTERCLOCKWISE, filter.latest().direction());
        assertEquals(0, filter.latest().panLeadM(), 0);
        input(9, 0, 100);
        assertEquals(5, filter.latest().panLeadM(), 0);
        assertEquals(360 - Math.toDegrees(5.0 / 100), Geo.bearing(MOUNT.lat(), MOUNT.lon(),
            filter.latest().panTarget().lat(), filter.latest().panTarget().lon()), .0001);
    }

    @Test public void gapClearsLeadTriggerEvidence() {
        filter = newFilter(4, 5);
        startClockwise();
        input(6, 8, 100);
        assertEquals(0, filter.latest().panLeadM(), 0);
        input(7, 10, 100);
        assertEquals(0, filter.latest().panLeadM(), 0);
        input(8, 12, 100);
        assertEquals(5, filter.latest().panLeadM(), 0);
    }

    private void assertRule(int rule, long packet, String summary) {
        var status = filter.currentRule();
        assertEquals(rule, status.rule());
        assertEquals(Long.valueOf(packet), status.packet());
        assertTrue(status.displayText().contains(summary));
    }

    private void startClockwise() {
        for (int i = 1; i <= 4; i++) input(i, (i - 1) * 2, 100);
        assertEquals(CLOCKWISE, filter.latest().direction());
    }

    private LiveGpsSource.Fix gpsFix(int seq, double bearing, double range) {
        GoTo.Point p = Geo.destination(MOUNT, bearing, range);
        long time = seq * 500L;
        LoRaTelemetry packet = LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.12f,%.12f,8,1.15,-85,7.0,0", seq, seq * senderIntervalMs, p.lat(), p.lon()));
        return source.toFilterInput(packet, time, MOUNT, 2);
    }

    private void input(int seq, double bearing, double range) {
        var fix = gpsFix(seq, bearing, range);
        filter.accept(fix, fix.receivedAt());
    }
}

