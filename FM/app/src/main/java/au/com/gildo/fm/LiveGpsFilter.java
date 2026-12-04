package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** GP's filtered, revisioned output for one Live Tracking session. */
final class LiveGpsFilter {
    static final int DEFAULT_HOLD_FIXES = 8;
    static final int DEFAULT_JUMP_CUTOFF_KMH = 50;
    static final int DEFAULT_WAVE_RIDE_THRESHOLD_KMH = 12;
    static final int DEFAULT_PAN_LEAD_M = 13;
    private static final int REQUIRED_DIRECTION_FIXES = 3;
    static final double DEFAULT_REVERSAL_TOLERANCE_M = 1.5;
    private static final double SMALL_STEP_M = 1, BEARING_ROUNDING_DEG = 1e-7;

    private static final double STRONG_SIDEWAYS_M = 1.5, AGREEING_SIDEWAYS_M = 2.0, FAST_SIDEWAYS_KMH = 7.2;

    enum State { MOVING }

    record RuleStatus(int rule, Long packet, String summary) {
        String displayText() {
            return ruleId(rule) + (packet == null ? "" : " · GPS #" + packet) + "\n" + summary;
        }
    }

    record Snapshot(LiveGpsSource.Fix fix, LiveGpsSource.Direction direction, State state,
                    long revision, long publishedAt, long freshAt, List<String> rules,
                    GoTo.Point panTarget, double panLeadM) {
        long ageMs(long now) { return Math.max(0, now - freshAt); }
    }

    private final GoTo.Point mount;
    private final int maxHeld;
    private final double maxAgeMs;
    private final double reversalToleranceM;
    private final double panLeadM;
    private final GoTo.Trace log;
    private LiveGpsSource.Fix previous;
    private Snapshot latest;
    private RuleStatus currentRule = new RuleStatus(4, null, "Waiting for a receiver fix");
    private LiveGpsSource.Direction pending, lastLateralDirection;
    private double lastSidewaysM;
    private long lastStepMs;
    private int pendingCount, heldCount;
    private boolean leadActive, toleratedReversalStep;
    private boolean gap;
    private long revision;
    private final double jumpCutoffKmh;
    private LoRaTelemetry trusted, rejectedJump;
    private long lastSenderMs = -1;

    LiveGpsFilter(GoTo.Point mount, int maxHeld, double maxAgeMs, double panLeadM,
                  double jumpCutoffKmh, double reversalToleranceM, GoTo.Trace log) {
        this.reversalToleranceM = reversalToleranceM;
        this.jumpCutoffKmh = jumpCutoffKmh;
        this.mount = mount;
        this.maxHeld = maxHeld;
        this.maxAgeMs = maxAgeMs;
        this.panLeadM = panLeadM;
        this.log = log;
    }

    Snapshot latest() { return latest; }
    RuleStatus currentRule() { return currentRule; }

    static boolean waveRideDetected(double surferGroundKmh, double thresholdKmh) {
        return surferGroundKmh > thresholdKmh;
    }

    void resetInput() {
        trusted = rejectedJump = null;
        lastSenderMs = -1;
        previous = null;
        latest = null;
        heldCount = 0;
        gap = false;
        leadActive = false;
        lastLateralDirection = null;
        lastSidewaysM = 0;
        lastStepMs = 0;
        clearDirectionEvidence();
        currentRule = new RuleStatus(4, null, "Waiting for a receiver fix");
    }

    void expire(long now) {
        if (!gap && previous != null && now - previous.receivedAt() > maxAgeMs) {
            gap = true;
            clearDirectionEvidence();
            decision(4, previous.packet().sequence, "clear_direction_evidence", "GPS gap");
            showRule(4, previous.packet().sequence, "GPS gap. Waiting for a fresh fix.");
        }
    }

    void reject(Long packet, String reason) {
        decision(4, packet, "reject", reason);
    }

    boolean accept(LiveGpsSource.Fix input, long now) {
        LoRaTelemetry next = input.packet();
        // The receiver has already verified the packet order, including sender restarts.
        if (lastSenderMs >= 0 && ((next.senderMs - lastSenderMs) & 0xffffffffL) >= 0x80000000L)
            resetInput();
        lastSenderMs = next.senderMs;
        if (trusted != null) {
            long elapsed = (next.senderMs - trusted.senderMs) & 0xffffffffL;
            double distance = Geo.distance(trusted.lat, trusted.lon, next.lat, next.lon);
            double kmh = elapsed > 0 ? distance * 3600 / elapsed : Double.NaN;
            boolean repeat = rejectedJump != null && next.lat == rejectedJump.lat && next.lon == rejectedJump.lon;
            if (repeat || elapsed == 0 || kmh > jumpCutoffKmh) {
                rejectedJump = next;
                String reason = repeat ? "Repeated rejected coordinate" : elapsed == 0 ? "No elapsed GPS time" : "GPS jump exceeds cutoff";
                log.event("live_gps_jump_rejected", "packet", next.sequence, "anchorPacket", trusted.sequence,
                    "senderMs", next.senderMs, "latitude", next.lat, "longitude", next.lon,
                    "distanceM", distance, "intervalMs", elapsed, "speedKmh", Double.isFinite(kmh) ? kmh : null,
                    "cutoffKmh", jumpCutoffKmh, "reason", reason);
                showRule(8, next.sequence, reason);
                return false;
            }
        }
        trusted = next;
        rejectedJump = null;
        applyRules(input, now);
        return true;
    }

    private void applyRules(LiveGpsSource.Fix input, long now) {
        long packet = input.packet().sequence;
        GoTo.Point point = input.target();
        double bearing;
        try {
            if (point == null) throw new IllegalArgumentException("Offset position has no mount bearing");
            bearing = bearing(point);
        } catch (IllegalArgumentException failure) {
            clearDirectionEvidence();
            gap = true;
            reject(packet, failure.getMessage());
            showRule(4, packet, failure.getMessage());
            return;
        }
        expire(input.receivedAt());
        if (previous == null) {
            previous = input;
            showRule(4, packet, "Waiting to establish a direction");
            decision(4, packet, "set_startup_reference", "Waiting for direction",
                "referenceLatitude", point.lat(), "referenceLongitude", point.lon(), "referenceBearingDeg", bearing);
            return;
        }

        GoTo.Point prior = previous.target();
        long stepMs = (input.packet().senderMs - previous.packet().senderMs) & 0xffffffffL;
        boolean continuous = !gap && ((packet - previous.packet().sequence) & 0xffffffffL) == 1;
        if (!continuous) {
            clearDirectionEvidence();
            decision(4, packet, "clear_direction_evidence", "GPS receipt or sequence gap");
        }
        gap = false;
        previous = input;
        decision(4, packet, "accept", "Valid distinct GPS input");

        double priorBearing = bearing(prior);
        LiveGpsSource.Direction candidate = direction(priorBearing, bearing);
        boolean agreesWithLastStep = continuous && candidate != null && candidate == lastLateralDirection;
        double stepM = Geo.distance(prior.lat(), prior.lon(), point.lat(), point.lon());
        double sidewaysM = Geo.distance(mount.lat(), mount.lon(), point.lat(), point.lon())
            * Math.abs(Math.toRadians(Geo.delta(bearing, priorBearing)));
        boolean eligible = stepM > SMALL_STEP_M || heldCount >= maxHeld;
        boolean directionReady = confirmMovingDirection(packet, candidate, priorBearing, stepM,
            continuous ? sidewaysM : 0, continuous ? stepMs : 0, agreesWithLastStep, eligible);
        lastLateralDirection = continuous ? candidate : null;
        lastSidewaysM = sidewaysM;
        lastStepMs = stepMs;
        if (!eligible) {
            heldCount++;
            decision(0, packet, "hold", "Small change between consecutive GPS readings",
                "distanceM", stepM, "heldCount", heldCount, "holdLimit", maxHeld);
            refresh(packet, State.MOVING, input.receivedAt(), 0);
            showRule(0, packet, "Holding a change of 1 m or less (" + heldCount + "/" + maxHeld + ")");
            return;
        }
        decision(0, packet, "eligible", stepM > SMALL_STEP_M ? "Change over 1 m" : "Small-change hold limit reached",
            "distanceM", stepM, "heldCount", heldCount, "holdLimit", maxHeld);
        if (directionReady) {
            if (panLeadM > 0 && !leadActive && latest != null && latest.direction() == candidate && agreesWithLastStep) {
                leadActive = sidewaysM > SMALL_STEP_M;
            }
            publish(input, candidate, now, input.receivedAt(), 4, 1, 0, 6);
            showRule(6, packet, "Published new target · " + directionText(candidate));
        }
    }

    private boolean confirmMovingDirection(long packet, LiveGpsSource.Direction candidate, double reference, double stepM,
                                          double sidewaysM, long stepMs, boolean agreesWithLastStep, boolean eligible) {
        if (candidate == null) {
            clearDirectionEvidence();
            decision(1, packet, "clear_direction_evidence", "The bearing is unchanged",
                "referenceBearingDeg", reference, "count", 0);
            return false;
        }
        if (latest != null && latest.direction() == candidate) {
            if (pendingCount > 0 && !toleratedReversalStep && stepM <= reversalToleranceM) {
                toleratedReversalStep = true;
                decision(1, packet, "retain_reversal_votes", "One small step back during reversal",
                    "distanceM", stepM, "thresholdM", reversalToleranceM, "count", pendingCount);
                showRule(1, packet, "Kept " + pendingCount + "/3 reversal votes after one small step back");
                return false;
            }
            clearDirectionEvidence();
            decision(1, packet, "continue", "Direction already published",
                "candidateDirection", candidate.name(), "referenceBearingDeg", reference, "count", 0);
            return true;
        }
        pendingCount = pending == candidate ? Math.min(pendingCount + 1, REQUIRED_DIRECTION_FIXES) : 1;
        pending = candidate;
        double sidewaysKmh = stepMs > 0 ? sidewaysM * 3600 / stepMs : 0;
        double pairM = agreesWithLastStep ? sidewaysM + lastSidewaysM : 0;
        double pairKmh = agreesWithLastStep && stepMs > 0 && lastStepMs > 0
            ? pairM * 3600 / (stepMs + lastStepMs) : 0;
        String method = null;
        double evidenceM = sidewaysM, evidenceKmh = sidewaysKmh;
        if (pendingCount == REQUIRED_DIRECTION_FIXES) {
            method = "three_votes";
        } else if (sidewaysM >= STRONG_SIDEWAYS_M && sidewaysKmh >= FAST_SIDEWAYS_KMH) {
            method = "one_strong_move";
        } else if (pairM >= AGREEING_SIDEWAYS_M && pairKmh >= FAST_SIDEWAYS_KMH) {
            method = "two_agreeing_moves";
            evidenceM = pairM;
            evidenceKmh = pairKmh;
        }
        boolean ready = method != null;
        showRule(1, packet, "Confirming " + directionText(candidate) + " direction ("
            + pendingCount + "/" + REQUIRED_DIRECTION_FIXES + ")");
        decision(1, packet, ready ? "confirm" : "hold",
            ready ? "Direction evidence met" : "Waiting for supporting bearing changes",
            "candidateDirection", candidate.name(), "referenceBearingDeg", reference, "count", pendingCount,
            "confirmationMethod", method, "sidewaysM", evidenceM, "sidewaysKmh", evidenceKmh,
            "rule0Eligible", eligible);
        return ready;
    }

    private void publish(LiveGpsSource.Fix input, LiveGpsSource.Direction direction, long now, long freshAt, int... rules) {
        if (latest != null && latest.direction() != direction) leadActive = false;
        double appliedLeadM = leadActive ? panLeadM : 0;
        GoTo.Point panTarget = input.target();
        if (appliedLeadM > 0) {
            double signedLeadM = direction == LiveGpsSource.Direction.CLOCKWISE ? appliedLeadM : -appliedLeadM;
            panTarget = LiveGpsSource.rotateAroundMount(mount, panTarget, signedLeadM);
        }
        latest = new Snapshot(input, direction, State.MOVING, ++revision, now, freshAt, ruleIds(rules),
            panTarget, appliedLeadM);
        heldCount = 0;
        clearDirectionEvidence();
        decision(6, input.packet().sequence, "publish", "New position and GP direction",
            "direction", direction.name(), "state", latest.state().name());
    }

    private void refresh(long packet, State state, Long freshAt, int... rules) {
        if (latest == null) return;
        long time = freshAt == null ? latest.freshAt() : Math.max(freshAt, latest.freshAt());
        if (state == latest.state() && time == latest.freshAt()) return;
        latest = new Snapshot(latest.fix(), latest.direction(), state, latest.revision(), latest.publishedAt(),
            time, ruleIds(rules), latest.panTarget(), latest.panLeadM());
        decision(6, packet, "refresh", "Position revision and direction retained", "state", state.name());
    }

    private double bearing(GoTo.Point point) {
        return Geo.bearing(mount.lat(), mount.lon(), point.lat(), point.lon());
    }

    private static LiveGpsSource.Direction direction(double from, double to) {
        double delta = Geo.delta(to, from);
        if (Math.abs(delta) < BEARING_ROUNDING_DEG) return null;
        return delta > 0 ? LiveGpsSource.Direction.CLOCKWISE : LiveGpsSource.Direction.COUNTERCLOCKWISE;
    }

    private void clearDirectionEvidence() {
        pending = null;
        pendingCount = 0;
        toleratedReversalStep = false;
    }

    private void showRule(int rule, long packet, String summary) {
        currentRule = new RuleStatus(rule, packet, summary);
    }

    private static String directionText(LiveGpsSource.Direction direction) {
        return direction.name().toLowerCase(Locale.ROOT);
    }

    private static String ruleId(int rule) { return "GPS_DATA_FILTER_RULE_" + rule; }

    private static List<String> ruleIds(int[] rules) {
        List<String> ids = new ArrayList<>(rules.length);
        for (int rule : rules) ids.add(ruleId(rule));
        return Collections.unmodifiableList(ids);
    }

    private void decision(int rule, Long packet, String action, String reason, Object... detail) {
        Object[] fields = {"ruleId", ruleId(rule), "packet", packet, "action", action, "reason", reason,
            "positionRevision", latest == null ? null : latest.revision()};
        Object[] all = Arrays.copyOf(fields, fields.length + detail.length);
        System.arraycopy(detail, 0, all, fields.length, detail.length);
        log.event("live_gps_filter_decision", all);
    }
}

