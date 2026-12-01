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
    private final long delayMs;
    private final BooleanSupplier active;
    private Phase phase = Phase.WATCH;
    private LiveGpsSource.Fix fix;
    private GoTo.PanSample sample;
    private long since = -1, snapshotId = -1, started, nextRead;
    private boolean near, cancelMove;
    private double bearing, range;

    PositionRecovery(GoTo mount, GoTo.Reference reference, int cpr, double maxAgeMs,
                     double distanceM, double delaySeconds, BooleanSupplier active) {
        this.mount = mount;
        this.reference = reference;
        this.cpr = cpr;
        this.maxAgeMs = maxAgeMs;
        this.distanceM = distanceM;
        this.delayMs = Math.max(1, Math.round(delaySeconds * 1000));
        this.active = active;
        mount.trace.event("pr_settings", "distanceM", distanceM, "delayMs", delayMs);
    }

    boolean ownsMount() { return phase != Phase.WATCH; }

    GoTo.PanSample latestSample(GoTo.PanSample lt) {
        return lt != null && (sample == null || lt.timeMs() > sample.timeMs()) ? lt : sample;
    }

    void resetSource() {
        resetTimer("GPS source changed");
        fix = null;
        if (ownsMount()) cancelMove = true;
    }

    void observe(LiveGpsSource.Fix accepted, boolean insideMinimum, GoTo.PanSample ltSample) {
        sample = latestSample(ltSample);
        if (fix != null && accepted.receivedAt() - fix.receivedAt() > maxAgeMs) resetTimer("GPS expired");
        fix = accepted;
        near = insideMinimum;
        GoTo.Point point = accepted.raw(), pivot = reference.pivot();
        range = Geo.distance(pivot.lat(), pivot.lon(), point.lat(), point.lon());
        if (near || range < 0.1) {
            resetTimer("Surfer too close");
            if (ownsMount()) cancelMove = true;
            return;
        }
        bearing = Geo.bearing(pivot.lat(), pivot.lon(), point.lat(), point.lon());
        if (since >= 0 && sample != null && Math.abs(gap(sample)) <= distanceM)
            resetTimer("Surfer within PR distance");
    }

    private double gap(GoTo.PanSample encoder) {
        double heading = GoTo.panHeading(encoder.count(), reference, cpr);
        return range * Math.toRadians(Geo.delta(bearing, heading));
    }

    private void resetTimer(String reason) {
        if (since >= 0) mount.trace.event("pr_timer_reset", "reason", reason, "startedMs", since,
            "packet", fix == null ? null : fix.packet().sequence);
        since = -1;
    }

    private boolean eligible(long now, LiveSpeedReport speed) {
        return fix != null && !near && range >= 0.1 && now - fix.receivedAt() <= maxAgeMs
            && speed.confirmedOffSince(now) >= 0;
    }

    /** True holds LT commands for this tick. A user Stop always has priority. */
    boolean tick(LiveTracking lt, LiveSpeedReport speed) throws IOException {
        if (!active.getAsBoolean()) return true;
        long now = mount.time();
        sample = latestSample(lt.lastPanSample());
        if (phase == Phase.WATCH) {
            if (!eligible(now, speed)) {
                resetTimer("Ride ON, unknown, or GPS unavailable");
                return false;
            }
            // Reuse LT's encoder reads. An idle mount needs one baseline; after a Stop,
            // refresh while it coasts and verify the position again before taking control.
            if (sample == null || (lt.panMayBeMoving() && now - sample.timeMs() > 500)) {
                if (now < nextRead) return false;
                nextRead = now + 500;
                try { sample = lt.monitorPan(); }
                catch (IOException e) {
                    resetTimer("Pan encoder unavailable");
                    mount.trace.event("pr_feedback_failed", "reason", e.getMessage());
                    return false;
                }
            }
            if (Math.abs(gap(sample)) <= distanceM) {
                resetTimer("Surfer within PR distance");
                return false;
            }
            long offSince = speed.confirmedOffSince(now);
            if (since < offSince) {
                since = since < 0 ? now : offSince;
                mount.trace.event("pr_timer_start", "packet", fix.packet().sequence, "gapM", gap(sample), "startedMs", since);
            }
            if (now - since < delayMs) return false;
            phase = Phase.STOPPING_PAN;
            started = now;
            snapshotId = -1;
            cancelMove = false;
            mount.trace.event("pr_takeover", "packet", fix.packet().sequence, "gapM", gap(sample), "elapsedMs", now-since);
            since = -1;
            lt.yieldPan();
            return true; // Drain new GPS and wave observations before committing to a move.
        }
        if (near && ownsMount()) lt.stopActiveTilt();
        if (phase == Phase.STOPPING_PAN) {
            if (cancelMove || !eligible(now, speed) || speed.confirmedOffSince(now) > started) {
                phase = Phase.WAITING_FOR_STOP;
                mount.trace.event("pr_cancel", "reason", "Recovery conditions changed before motion");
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
                    if (!active.getAsBoolean() || !eligible(mount.time(), speed)) {
                        phase = Phase.WAITING_FOR_STOP;
                        return true;
                    }
                    snapshotId = fix.packet().sequence;
                    mount.trace.event("pr_snapshot", "packet", snapshotId, "latitude", fix.raw().lat(), "longitude", fix.raw().lon(),
                        "gapM", gap(sample), "rangeM", range, "baseline", sample.count(), "targetCount", goal, "leadM", 0);
                    mount.startAxis(1, lt.panFeedback::start);
                    phase = Phase.AIMING;
                }
            }
            return true;
        }
        if (cancelMove && phase == Phase.AIMING) {
            mount.stopAxis(1, null);
            phase = Phase.WAITING_FOR_STOP;
            mount.trace.event("pr_cancel", "packet", snapshotId, "reason", "Proximity or GPS source change");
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

