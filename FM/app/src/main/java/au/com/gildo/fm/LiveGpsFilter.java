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
    static final int DEFAULT_STATIONARY_CONFIRMATION_MS = 2_000;
    private static final int REQUIRED_DIRECTION_FIXES = 3;
    private static final double STATIONARY_RADIUS_M = 1.5;
    static final int DEFAULT_STATIONARY_DEPARTURE_M = 6;
    static final double DEFAULT_REVERSAL_TOLERANCE_M = 1.5;
    private static final double SMALL_STEP_M = 1, BEARING_ROUNDING_DEG = 1e-7;

    enum State { MOVING, STATIONARY }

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
    private final int stationaryConfirmationMs;
    private final double stationaryDepartureRadiusM, reversalToleranceM;
    private final double panLeadM;
    private final GoTo.Trace log;
    private LiveGpsSource.Fix previous;
    private LiveGpsSource.Fix stationaryAnchor;
    private GoTo.Point stationaryPosition;
    private Snapshot latest;
    private RuleStatus currentRule = new RuleStatus(4, null, "Waiting for a receiver fix");
    private Double firstBearing, stationaryBearing;
    private LiveGpsSource.Direction pending, lastLateralDirection;
    private int pendingCount, heldCount;
    private boolean leadActive, toleratedReversalStep;
    private boolean gap;
    private long revision;
    private final double jumpCutoffKmh;
    private LoRaTelemetry trusted, rejectedJump;
    private long lastSenderMs = -1;

    LiveGpsFilter(GoTo.Point mount, int maxHeld, double maxAgeMs, int stationaryConfirmationMs,
                  double panLeadM, GoTo.Trace log) {
        this(mount, maxHeld, maxAgeMs, stationaryConfirmationMs, panLeadM, DEFAULT_JUMP_CUTOFF_KMH,
            DEFAULT_STATIONARY_DEPARTURE_M, log);
    }

    LiveGpsFilter(GoTo.Point mount, int maxHeld, double maxAgeMs, int stationaryConfirmationMs,
                  double panLeadM, double jumpCutoffKmh, double stationaryDepartureRadiusM, GoTo.Trace log) {
        this(mount, maxHeld, maxAgeMs, stationaryConfirmationMs, panLeadM, jumpCutoffKmh,
            stationaryDepartureRadiusM, DEFAULT_REVERSAL_TOLERANCE_M, log);
    }

    LiveGpsFilter(GoTo.Point mount, int maxHeld, double maxAgeMs, int stationaryConfirmationMs,
                  double panLeadM, double jumpCutoffKmh, double stationaryDepartureRadiusM,
                  double reversalToleranceM, GoTo.Trace log) {
        this.reversalToleranceM = reversalToleranceM;
        this.stationaryDepartureRadiusM = stationaryDepartureRadiusM;
        this.jumpCutoffKmh = jumpCutoffKmh;
        this.mount = mount;
        this.maxHeld = maxHeld;
        this.maxAgeMs = maxAgeMs;
        this.stationaryConfirmationMs = stationaryConfirmationMs;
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
        stationaryAnchor = null;
        stationaryPosition = null;
        latest = null;
        firstBearing = null;
        stationaryBearing = null;
        heldCount = 0;
        gap = false;
        leadActive = false;
        lastLateralDirection = null;
        clearDirectionEvidence();
        currentRule = new RuleStatus(4, null, "Waiting for a receiver fix");
    }

    void expire(long now) {
        if (!gap && previous != null && now - previous.receivedAt() > maxAgeMs) {
            gap = true;
            clearDirectionEvidence();
            cancelStationaryCheck(previous.packet().sequence, "GPS receipt gap");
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
            cancelStationaryCheck(packet, "Unusable GPS target");
            reject(packet, failure.getMessage());
            showRule(4, packet, failure.getMessage());
            return;
        }
        expire(input.receivedAt());
        if (previous == null) {
            previous = input;
            firstBearing = bearing;
            showRule(4, packet, "Waiting to establish a direction");
            decision(4, packet, "set_startup_reference", "Waiting for direction",
                "referenceLatitude", point.lat(), "referenceLongitude", point.lon(), "referenceBearingDeg", bearing);
            return;
        }

        GoTo.Point prior = previous.target();
        boolean continuous = !gap && ((packet - previous.packet().sequence) & 0xffffffffL) == 1;
        if (!continuous) {
            clearDirectionEvidence();
            cancelStationaryCheck(packet, "GPS sequence gap");
            decision(4, packet, "clear_direction_evidence", "GPS receipt or sequence gap");
        }
        gap = false;
        previous = input;
        decision(4, packet, "accept", "Valid distinct GPS input");
        if (continuous && stationaryBearing == null && confirmStationary(input, prior, now)) return;

        double priorBearing = bearing(prior);
        if (stationaryBearing != null) {
            handleStationaryFix(input, now, bearing, priorBearing, continuous);
            return;
        }
        LiveGpsSource.Direction candidate = direction(priorBearing, bearing);
        boolean agreesWithLastStep = continuous && candidate != null && candidate == lastLateralDirection;
        lastLateralDirection = continuous ? candidate : null;
        double stepM = Geo.distance(prior.lat(), prior.lon(), point.lat(), point.lon());
        boolean directionReady = confirmMovingDirection(packet, candidate, priorBearing, stepM);
        if (stepM <= SMALL_STEP_M && heldCount < maxHeld) {
            heldCount++;
            decision(0, packet, "hold", "Small change between consecutive GPS readings",
                "distanceM", stepM, "heldCount", heldCount, "holdLimit", maxHeld);
            refresh(packet, state(), input.receivedAt(), 0);
            showRule(0, packet, "Holding a change of 1 m or less (" + heldCount + "/" + maxHeld + ")");
            return;
        }
        decision(0, packet, "eligible", stepM > SMALL_STEP_M ? "Change over 1 m" : "Small-change hold limit reached",
            "distanceM", stepM, "heldCount", heldCount, "holdLimit", maxHeld);
        if (directionReady) {
            if (panLeadM > 0 && !leadActive && latest != null && latest.direction() == candidate && agreesWithLastStep) {
                double sidewaysM = Geo.distance(mount.lat(), mount.lon(), point.lat(), point.lon())
                    * Math.abs(Math.toRadians(Geo.delta(bearing, priorBearing)));
                leadActive = sidewaysM > SMALL_STEP_M;
            }
            publish(input, candidate, now, input.receivedAt(), 4, 1, 0, 6);
            showRule(6, packet, "Published new target · " + directionText(candidate));
        } else if (candidate == null && direction(latest == null ? firstBearing : bearing(latest.fix().target()), bearing) == null) {
            rangeOnly(input, now);
        }
    }

    private void handleStationaryFix(LiveGpsSource.Fix input, long now, double bearing, double priorBearing, boolean continuous) {
        long packet = input.packet().sequence;
        GoTo.Point point = input.target();
        double distance = Geo.distance(stationaryPosition.lat(), stationaryPosition.lon(), point.lat(), point.lon());
        if (distance <= stationaryDepartureRadiusM) {
            decision(3, packet, "hold", "Fix within the Stationary departure radius",
                "distanceFromStationaryM", distance, "thresholdM", stationaryDepartureRadiusM);
            showRule(3, packet, "Holding a fix within " + LiveGpsSource.formatMetres(stationaryDepartureRadiusM) + " m of the Stationary reference");
            return;
        }
        LiveGpsSource.Direction departure = direction(stationaryBearing, bearing);
        if (departure == null && latest == null) {
            decision(3, packet, "hold", "Range-only departure with no established direction",
                "distanceFromStationaryM", distance, "thresholdM", stationaryDepartureRadiusM);
            showRule(3, packet, "Waiting for a fix that establishes direction");
            return;
        }
        if (departure == null) departure = latest.direction();
        decision(3, packet, "confirm", "Fix outside the Stationary departure radius",
            "referenceBearingDeg", stationaryBearing, "direction", departure.name(),
            "distanceFromStationaryM", distance, "thresholdM", stationaryDepartureRadiusM);
        stationaryBearing = null;
        stationaryPosition = null;
        publish(input, departure, now, input.receivedAt(), 4, 3, 6);
        lastLateralDirection = continuous ? direction(priorBearing, bearing) : null;
        showRule(3, packet, "Left Stationary. Published " + directionText(departure) + " direction.");
    }

    private boolean confirmStationary(LiveGpsSource.Fix input, GoTo.Point prior, long now) {
        long packet = input.packet().sequence;
        GoTo.Point point = input.target();
        if (stationaryAnchor == null) {
            if (samePosition(prior, point)) {
                stationaryAnchor = input;
                decision(2, packet, "start_check", "Consecutive fixes repeat the same coordinates",
                    "referenceLatitude", point.lat(), "referenceLongitude", point.lon(),
                    "startedMs", input.receivedAt(), "confirmationMs", stationaryConfirmationMs,
                    "radiusM", STATIONARY_RADIUS_M);
            }
            return false;
        }

        GoTo.Point anchor = stationaryAnchor.target();
        double distanceM = Geo.distance(anchor.lat(), anchor.lon(), point.lat(), point.lon());
        if (distanceM > STATIONARY_RADIUS_M) {
            cancelStationaryCheck(packet, "Fix outside the stationary radius");
            return false;
        }
        long elapsedMs = input.receivedAt() - stationaryAnchor.receivedAt();
        if (elapsedMs < stationaryConfirmationMs) return false;

        stationaryPosition = anchor;
        stationaryBearing = bearing(anchor);
        LiveGpsSource.Fix centre = stationaryAnchor;
        stationaryAnchor = null;
        leadActive = false;
        lastLateralDirection = null;
        clearDirectionEvidence();
        decision(2, packet, "stationary", "Consecutive fixes stayed within the stationary radius",
            "referenceLatitude", anchor.lat(), "referenceLongitude", anchor.lon(),
            "referenceBearingDeg", stationaryBearing, "centrePacket", centre.packet().sequence, "elapsedMs", elapsedMs,
            "confirmationMs", stationaryConfirmationMs, "radiusM", STATIONARY_RADIUS_M);
        if (latest != null) {
            publish(centre, latest.direction(), now, input.receivedAt(), 2, 7, 6);
        }
        showRule(2, packet, "Confirmed Stationary centre at GPS #" + centre.packet().sequence);
        return true;
    }

    private void cancelStationaryCheck(long packet, String reason) {
        if (stationaryAnchor == null) return;
        decision(2, packet, "cancel_check", reason, "anchorPacket", stationaryAnchor.packet().sequence);
        stationaryAnchor = null;
    }

    private boolean confirmMovingDirection(long packet, LiveGpsSource.Direction candidate, double reference, double stepM) {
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
        boolean ready = pendingCount == REQUIRED_DIRECTION_FIXES;
        showRule(1, packet, "Confirming " + directionText(candidate) + " direction ("
            + pendingCount + "/" + REQUIRED_DIRECTION_FIXES + ")");
        decision(1, packet, ready ? "confirm" : "hold", "Three supporting bearing changes required",
            "candidateDirection", candidate.name(), "referenceBearingDeg", reference, "count", pendingCount);
        return ready;
    }

    private void rangeOnly(LiveGpsSource.Fix input, long now) {
        long packet = input.packet().sequence;
        if (latest == null) {
            decision(5, packet, "hold", "GP has yet to publish a direction");
            showRule(5, packet, "Bearing unchanged. Waiting for a fix that establishes direction.");
        } else if (samePosition(latest.fix().target(), input.target())) {
            decision(5, packet, "refresh", "Coordinates unchanged");
            refresh(packet, state(), input.receivedAt(), 5);
            showRule(5, packet, "Coordinates unchanged. Keeping the published target.");
        } else {
            decision(5, packet, "retain_direction", "Range change at the published bearing",
                "direction", latest.direction().name());
            publish(input, latest.direction(), now, input.receivedAt(), 4, 0, 5, 6);
            showRule(5, packet, "Published a range change. Kept " + directionText(latest.direction()) + " direction.");
        }
    }

    private State state() { return stationaryBearing == null ? State.MOVING : State.STATIONARY; }

    private void publish(LiveGpsSource.Fix input, LiveGpsSource.Direction direction, long now, long freshAt, int... rules) {
        if (latest != null && latest.direction() != direction) leadActive = false;
        double appliedLeadM = leadActive ? panLeadM : 0;
        GoTo.Point panTarget = input.target();
        if (appliedLeadM > 0) {
            double signedLeadM = direction == LiveGpsSource.Direction.CLOCKWISE ? appliedLeadM : -appliedLeadM;
            panTarget = LiveGpsSource.rotateAroundMount(mount, panTarget, signedLeadM);
        }
        latest = new Snapshot(input, direction, state(), ++revision, now, freshAt, ruleIds(rules),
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

    private static boolean samePosition(GoTo.Point a, GoTo.Point b) {
        return a.lat() == b.lat() && a.lon() == b.lon();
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
        currentRule = new RuleStatus(rule, packet, state() == State.STATIONARY ? "Stationary · " + summary : summary);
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

