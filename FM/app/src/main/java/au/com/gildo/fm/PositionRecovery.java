package au.com.gildo.fm;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** One session's position recovery, executed by the same command worker as Live Tracking. */
final class PositionRecovery {
    private enum Phase { WATCH, STOPPING_PAN, AIMING, WAITING_FOR_STOP }
    private final GoTo mount;
    private final GoTo.Reference reference;
    private final int cpr;
    private final double maxAgeMs, distanceM;
    private final long delayMs, waveWindowMs;
    private final BooleanSupplier active;
    private Phase phase = Phase.WATCH;
    private LiveGpsSource.Fix fix, snapshotCutoff;
    private long lastBlockedRevision = -1;
    private GoTo.PanSample sample;
    private long since = -1, snapshotId = -1, started, nextRead;
    private boolean near, ready, waitingForFreshFix, cancelMove;
    private int insideFixes;
    private long lastRideAt = -1;
    private int snapshotTurn;
    private Long oppositeRidePacket;
    private double bearing, range;

    PositionRecovery(GoTo mount, GoTo.Reference reference, int cpr, double maxAgeMs,
                     double distanceM, double delaySeconds, double waveWindowSeconds, BooleanSupplier active) {
        this.mount = mount;
        this.reference = reference;
        this.cpr = cpr;
        this.maxAgeMs = maxAgeMs;
        this.distanceM = distanceM;
        this.delayMs = Math.max(1, Math.round(delaySeconds * 1000));
        waveWindowMs = Math.max(1, Math.round(waveWindowSeconds * 1000));
        this.active = active;
        mount.trace.event("pr_settings", "distanceM", distanceM, "delayMs", delayMs,
            "waveWindowMs", waveWindowMs, "insideFixesRequired", 2);
    }

    boolean ownsMount() { return phase != Phase.WATCH; }

    /** Called by the live and replay session controllers on the shared mount worker. */
    void track(LiveTracking lt, LiveSpeedReport speed, LiveGpsFilter.Snapshot published,
               LiveTracking.Targets target, boolean holdForRange) throws IOException {
        if (tick(lt, speed)) return;
        if (target != null && snapshotCutoff != null && !afterSnapshot(published.fix())) {
            if (lastBlockedRevision != published.revision()) {
                lastBlockedRevision = published.revision();
                mount.trace.event("pr_target_retired", "packet", published.fix().packet().sequence,
                    "sourceReceivedMs", published.fix().receivedAt(), "positionRevision", published.revision(),
                    "snapshotPacket", snapshotCutoff.packet().sequence, "snapshotReceivedMs", snapshotCutoff.receivedAt());
            }
            target = null;
        }
        lt.track(target, holdForRange);
    }

    private boolean afterSnapshot(LiveGpsSource.Fix source) {
        if (source.receivedAt() != snapshotCutoff.receivedAt())
            return source.receivedAt() > snapshotCutoff.receivedAt();
        // Batched packets may share a receipt millisecond. Receiver sequence wraps at 32 bits.
        long advance = (source.packet().sequence - snapshotCutoff.packet().sequence) & 0xffffffffL;
        return advance > 0 && advance < 0x80000000L;
    }

    GoTo.PanSample latestSample(GoTo.PanSample lt) {
        return lt != null && (sample == null || lt.timeMs() > sample.timeMs()) ? lt : sample;
    }

    void resetSource() {
        resetTimer("GPS source changed");
        fix = snapshotCutoff = null;
        lastBlockedRevision = -1;
        if (ownsMount()) cancelMove = true;
    }

    void observe(LiveGpsSource.Fix accepted, boolean insideMinimum, GoTo.PanSample ltSample) {
        sample = latestSample(ltSample);
        if (fix != null && accepted.packet().sequence == fix.packet().sequence
                && accepted.receivedAt() == fix.receivedAt()) return;
        fix = accepted;
        near = insideMinimum;
        GoTo.Point point = accepted.raw(), pivot = reference.pivot();
        range = Geo.distance(pivot.lat(), pivot.lon(), point.lat(), point.lon());
        if (near || range < 0.1) {
            insideFixes = 0;
            if (!ready && fresh(mount.time())) resetTimer("Surfer too close");
            if (ownsMount()) cancelMove = true;
            return;
        }
        bearing = Geo.bearing(pivot.lat(), pivot.lon(), point.lat(), point.lon());
        if (since >= 0 && fresh(mount.time()) && sample != null && Math.abs(gap(sample)) <= distanceM) {
            insideFixes++;
            if (insideFixes == 2) resetTimer("Two consecutive fresh fixes within PR distance");
        } else {
            insideFixes = 0;
        }
    }

    private double gap(GoTo.PanSample encoder) {
        double heading = GoTo.panHeading(encoder.count(), reference, cpr);
        return range * Math.toRadians(Geo.delta(bearing, heading));
    }

    private void resetTimer(String reason) {
        if (since >= 0) mount.trace.event("pr_timer_reset", "reason", reason, "startedMs", since,
            "packet", fix == null ? null : fix.packet().sequence);
        clearCountdown();
    }

    private void clearCountdown() {
        since = -1;
        ready = false;
        insideFixes = 0;
        waitingForFreshFix = false;
    }

    private boolean fresh(long now) {
        return fix != null && now - fix.receivedAt() <= maxAgeMs;
    }

    private boolean protectedRide(long now) {
        return lastRideAt >= 0 && now - lastRideAt < waveWindowMs;
    }

    private void waitForFreshFix(long now) {
        if (!waitingForFreshFix) mount.trace.event("pr_wait_for_fresh_fix",
            "packet", fix.packet().sequence, "fixAgeMs", now - fix.receivedAt(), "startedMs", since);
        waitingForFreshFix = true;
    }

    private void noteReady(long now) {
        if (since >= 0 && !ready && now - since >= delayMs) {
            ready = true;
            mount.trace.event("pr_ready", "packet", fix.packet().sequence, "startedMs", since,
                "timerMs", now - since, "fixAgeMs", now - fix.receivedAt(), "rideProtected", protectedRide(now));
        }
    }

    /** True holds LT commands for this tick. A user Stop always has priority. */
    boolean tick(LiveTracking lt, LiveSpeedReport speed) throws IOException {
        if (!active.getAsBoolean()) return true;
        long now = mount.time();
        sample = latestSample(lt.lastPanSample());
        if (speed.lastRideDetectedAt() > lastRideAt) {
            lastRideAt = speed.lastRideDetectedAt();
            mount.trace.event("pr_wave_window", "detectedAtMs", lastRideAt, "windowMs", waveWindowMs,
                "ridePacket", speed.lastRideFixId(), "surferTurn", speed.lastRideTurn());
            if (phase == Phase.AIMING) {
                if(snapshotTurn * speed.lastRideTurn() < 0) oppositeRidePacket=speed.lastRideFixId();
                mount.trace.event("pr_ride_direction", "snapshotPacket", snapshotId, "ridePacket", speed.lastRideFixId(),
                    "prTurn", snapshotTurn, "surferTurn", speed.lastRideTurn(),
                    "decision", oppositeRidePacket != null ? "opposite_stop" : "keep_snapshot");
            }
            if (!ready) resetTimer("Wave ride detected");
        }
        if (phase == Phase.WATCH) {
            if (fix == null) return false;
            noteReady(now);
            if (near || range < 0.1) return false;
            if (!fresh(now)) {
                if (ready) waitForFreshFix(now);
                return false;
            }
            waitingForFreshFix = false;
            // Reuse LT's encoder reads. An idle mount needs one baseline; after a Stop,
            // refresh while it coasts and verify the position again before taking control.
            if (sample == null || (lt.panMayBeMoving() && now - sample.timeMs() > 500)) {
                if (now < nextRead) return false;
                nextRead = now + 500;
                try { sample = lt.monitorPan(); }
                catch (IOException e) {
                    mount.trace.event("pr_feedback_failed", "reason", e.getMessage());
                    return false;
                }
            }
            now = mount.time();
            if (!fresh(now) || Math.abs(gap(sample)) <= distanceM) return false;
            if (since < 0) {
                since = now;
                mount.trace.event("pr_timer_start", "packet", fix.packet().sequence, "gapM", gap(sample), "startedMs", since);
            }
            noteReady(now);
            if (!ready || protectedRide(now)) return false;
            phase = Phase.STOPPING_PAN;
            started = now;
            snapshotId = -1;
            cancelMove = false;
            mount.trace.event("pr_takeover", "packet", fix.packet().sequence, "gapM", gap(sample), "elapsedMs", now-since);
            lt.yieldPan();
            return true; // Drain new GPS and wave observations before committing to a move.
        }
        if (near && ownsMount()) lt.stopActiveTilt();
        if (phase == Phase.STOPPING_PAN) {
            if (cancelMove || !ready || protectedRide(now) || !fresh(now)) {
                if (ready && fix != null && !fresh(now)) waitForFreshFix(now);
                phase = Phase.WAITING_FOR_STOP;
                mount.trace.event("pr_deferred", "ready", ready, "rideProtected", protectedRide(now),
                    "fresh", fresh(now), "packet", fix == null ? null : fix.packet().sequence);
            }
            else {
                try {
                    if (mount.panMoving()) return true;
                    sample = mount.readPan();
                } catch (IOException e) {
                    mount.trace.event("pr_feedback_failed", "phase", phase.name(), "reason", e.getMessage());
                    return true;
                }
                if (Math.abs(gap(sample)) <= distanceM) phase = Phase.WAITING_FOR_STOP;
                else {
                    int target = GoTo.panTarget(bearing, reference, cpr);
                    int step = AimAtSurfer.shortestStep(target, sample.count(), cpr);
                    int goal = (sample.count() + step) & 0xffffff;
                    if (!active.getAsBoolean()) return true;
                    mount.setPositionMode(1, GoTo.positionMode(step, cpr), step);
                    if (!active.getAsBoolean()) return true;
                    mount.setAbsoluteTarget(1, goal);
                    if (!active.getAsBoolean()) return true;
                    now = mount.time();
                    if (!fresh(now)) {
                        waitForFreshFix(now);
                        phase = Phase.WAITING_FOR_STOP;
                        return true;
                    }
                    snapshotCutoff = fix;
                    lastBlockedRevision = -1;
                    snapshotId = fix.packet().sequence;
                    snapshotTurn = Integer.signum(step) * reference.panSign();
                    oppositeRidePacket = null;
                    mount.trace.event("pr_snapshot", "packet", snapshotId, "latitude", fix.raw().lat(), "longitude", fix.raw().lon(),
                        "gapM", gap(sample), "rangeM", range, "baseline", sample.count(), "targetCount", goal, "prTurn", snapshotTurn, "leadM", 0,
                        "sourceReceivedMs", fix.receivedAt(), "fixAgeMs", now - fix.receivedAt(), "timerMs", now - since);
                    mount.startAxis(1, lt.panFeedback::start);
                    clearCountdown();
                    phase = Phase.AIMING;
                }
            }
            return true;
        }
        if (phase == Phase.AIMING && (cancelMove || oppositeRidePacket != null)) {
            mount.stopAxis(1, null);
            phase = Phase.WAITING_FOR_STOP;
            mount.trace.event("pr_cancel", "packet", snapshotId, "reason", cancelMove ? "Proximity or GPS source change" : "Opposite ride direction",
                "prTurn", snapshotTurn, "surferTurn", oppositeRidePacket == null ? null : -snapshotTurn, "ridePacket", oppositeRidePacket);
        }
        try {
            boolean panMoving = mount.panMoving();
            sample = mount.readPan();
            lt.panFeedback.encoder(sample, !panMoving);
            if (panMoving || mount.moving(2)) return true;
        } catch (IOException e) {
            mount.trace.event("pr_feedback_failed", "phase", phase.name(), "reason", e.getMessage());
            return true;
        }
        lt.resumeAfterRecovery(sample);
        mount.trace.event("pr_handover", "snapshotPacket", snapshotId < 0 ? null : snapshotId,
            "latestPacket", fix == null ? null : fix.packet().sequence, "panCount", sample.count(),
            "gapM", fix != null && !near && range >= 0.1 && now-fix.receivedAt()<=maxAgeMs ? gap(sample) : null,
            "elapsedMs", mount.time()-started, "panStopped", true, "tiltStopped", true);
        phase = Phase.WATCH;
        cancelMove = false;
        return false;
    }
}

