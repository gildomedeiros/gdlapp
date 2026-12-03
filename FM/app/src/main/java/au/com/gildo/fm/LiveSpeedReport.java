package au.com.gildo.fm;

import java.util.ArrayList;
import org.json.JSONObject;

/** Passive measurements on the phone's monotonic receive/encoder clock, before pan lead. */
final class LiveSpeedReport {
    static final long WINDOW_MS = 5000, UPDATE_MS = 1000;
    private static final long MAX_ENCODER_GAP_MS = 1000;

    private record Position(long id, long time, GoTo.Point point, double range, double bearing) {}
    private record Encoder(long time, Integer count, boolean idle) {}

    /** The tracking worker supplies only observations it already makes. */
    static final class PanHistory {
        private final ArrayList<Encoder> samples = new ArrayList<>();
        private long firstMeasured = -1;

        void encoder(GoTo.PanSample sample, boolean confirmedIdle) {
            if (firstMeasured < 0) firstMeasured = sample.timeMs();
            add(new Encoder(sample.timeMs(), sample.count(), confirmedIdle));
        }

        void start(long time) {
            Encoder last = last();
            if (last != null && last.idle) add(new Encoder(time, last.count, false));
        }

        void unknown(long time) {
            Encoder last = last();
            if (last != null && last.count != null) add(new Encoder(time, null, false));
        }

        private Encoder last() { return samples.isEmpty() ? null : samples.get(samples.size() - 1); }

        private void add(Encoder sample) {
            Encoder last = last();
            if (last != null && sample.time == last.time) samples.remove(samples.size() - 1);
            samples.add(sample);
            // Keep a predecessor for interpolation and room for one GPS/update interval.
            while (samples.size() > 1 && samples.get(1).time < sample.time - 2 * WINDOW_MS) samples.remove(0);
        }

        double sidewaysMetres(long from, long to, double r0, double r1, double radiansPerCount) {
            long covered = from;
            double metres = 0;
            for (int i = 0; i < samples.size() && covered < to; i++) {
                Encoder a = samples.get(i);
                Encoder b = i + 1 < samples.size() ? samples.get(i + 1) : null;
                long end = b == null ? to : Math.min(to, b.time);
                if (end <= covered) continue;
                if (a.time > covered || a.count == null) return Double.NaN;
                boolean changed = b != null && b.count != null && !b.count.equals(a.count);
                if (!a.idle || changed) {
                    if (b == null || b.count == null || b.time - a.time > MAX_ENCODER_GAP_MS) return Double.NaN;
                    double fraction = (double)(end - covered) / (b.time - a.time);
                    double midpoint = ((covered - from) + (end - covered) * 0.5) / (to - from);
                    metres += GoTo.delta(b.count, a.count) * radiansPerCount * fraction * (r0 + (r1 - r0) * midpoint);
                }
                covered = end;
            }
            return covered == to ? metres : Double.NaN;
        }
    }

    private final GoTo.Point mount;
    private final double radiansPerCount, maxAgeMs, waveRideThresholdKmh;
    private final PanHistory pan;
    private final ArrayList<Position> positions = new ArrayList<>();
    private CanonRideFeed rideFeed;
    void rideFeed(CanonRideFeed feed) { this.rideFeed=feed; }
    private long nextReport;
    private boolean waitingForFixes = true;

    LiveSpeedReport(GoTo.Point mount, int panCpr, int panSign, double maxAgeMs, PanHistory pan, double waveRideThresholdKmh) {
        this.mount = mount;
        this.radiansPerCount = panSign * 2 * Math.PI / panCpr;
        this.maxAgeMs = maxAgeMs;
        this.pan = pan;
        this.waveRideThresholdKmh = waveRideThresholdKmh;
    }

    private long lastRideDetectedAt = -1, lastRideFixId = -1;
    private int lastRideTurn;

    int lastRideTurn() { return lastRideTurn; } // Bearing around the mount: CW +1, ACW -1, unknown/radial 0.
    long lastRideFixId() { return lastRideFixId; }

    long lastRideDetectedAt() { return lastRideDetectedAt; }

    void resetGps() {
        positions.clear();
        waitingForFixes = true;
    }

    void fix(LiveGpsSource.Fix fix) {
        GoTo.Point p = fix.raw();
        long time = fix.receivedAt();
        if (!positions.isEmpty()) {
            long prior = positions.get(positions.size() - 1).time;
            if (time < prior || time - prior > maxAgeMs) resetGps();
            else if (time == prior) positions.remove(positions.size() - 1);
        }
        double range = Geo.distance(mount.lat(), mount.lon(), p.lat(), p.lon());
        double bearing = range >= 0.1 ? Geo.bearing(mount.lat(), mount.lon(), p.lat(), p.lon()) : Double.NaN;
        positions.add(new Position(fix.packet().sequence, time, p, range, bearing));
        while (positions.size() > 1 && positions.get(1).time <= time - WINDOW_MS) positions.remove(0);
    }

    void report(long now, GoTo.Trace log) {
        Position last = positions.isEmpty() ? null : positions.get(positions.size() - 1);
        if (last == null || positions.size() < 2 || now - last.time > maxAgeMs) {
            waitingForFixes = true;
            if (now < nextReport) return;
            if (rideFeed != null) rideFeed.publish(null,now,now,last == null ? null : last.id);
            String reason = last == null ? "No accepted GPS fix" :
                now - last.time > maxAgeMs ? "GPS stale" : "Waiting for second GPS fix";
            log.event("live_speed_window", "firstFixId", null, "lastFixId", last == null ? null : last.id,
                "surferGroundKmh", JSONObject.NULL, "waveRideThresholdKmh", waveRideThresholdKmh, "wave_ride_detected", JSONObject.NULL,
                "surferSidewaysKmh", JSONObject.NULL, "panAtSurferKmh", JSONObject.NULL, "reason", reason);
            nextReport = now + UPDATE_MS;
            return;
        }
        if (!waitingForFixes && now < nextReport) return;
        waitingForFixes = false;
        long start = Math.max(positions.get(0).time, last.time - WINDOW_MS);
        // During startup, compare both speeds from the first available encoder reading.
        if (pan.firstMeasured > start && pan.firstMeasured < last.time) start = pan.firstMeasured;
        double ground = 0, sideways = 0, sweep = 0;
        long firstId = last.id;
        for (int i = 1; i < positions.size(); i++) {
            Position a = positions.get(i - 1), b = positions.get(i);
            if (b.time <= start) continue;
            long from = Math.max(start, a.time);
            if (from == start) firstId = a.id;
            double fraction = (double)(b.time - from) / (b.time - a.time);
            double rangeAtFrom = b.range + (a.range - b.range) * fraction;
            ground += fraction * Geo.distance(a.point.lat(), a.point.lon(), b.point.lat(), b.point.lon());
            sideways += fraction * Math.toRadians(Geo.delta(b.bearing, a.bearing)) * (rangeAtFrom + b.range) / 2;
            sweep += pan.sidewaysMetres(from, b.time, rangeAtFrom, b.range, radiansPerCount);
        }
        long duration = last.time - start;
        double rate = 3600.0 / duration;
        // Bearing calculations on a radial path can leave a sub-micrometre rounding residual.
        if (Math.abs(sideways) < 1e-6) sideways = 0;
        double surferGroundKmh = ground * rate;
        boolean detected = LiveGpsFilter.waveRideDetected(surferGroundKmh,waveRideThresholdKmh);
        if (detected) {
            lastRideDetectedAt = now;
            lastRideFixId = last.id;
            lastRideTurn = Double.isFinite(sideways) ? (int)Math.signum(sideways) : 0;
        }
        if (rideFeed != null) rideFeed.publish(detected,now,last.time + (long)maxAgeMs,last.id);
        log.event("live_speed_window", "firstFixId", firstId, "lastFixId", last.id, "startMs", start,
            "endMs", last.time, "durationMs", duration, "rangeM", last.range,
            "surferGroundKmh", surferGroundKmh, "waveRideThresholdKmh", waveRideThresholdKmh,
            "wave_ride_detected", detected,
            "surferSidewaysKmh", magnitudeKmh(sideways, rate),
            "surferDirection", direction(sideways), "panAtSurferKmh", magnitudeKmh(sweep, rate),
            "panDirection", direction(sweep), "panFeedback", Double.isFinite(sweep) ? "measured" : "unknown");
        nextReport = now + UPDATE_MS;
    }

    private static Object magnitudeKmh(double metres, double rate) {
        return Double.isFinite(metres) ? Math.abs(metres) * rate : JSONObject.NULL;
    }

    private static String direction(double displacement) {
        if (!Double.isFinite(displacement)) return null;
        if (displacement == 0) return "STATIONARY";
        return displacement > 0 ? "CLOCKWISE" : "COUNTERCLOCKWISE";
    }
}
