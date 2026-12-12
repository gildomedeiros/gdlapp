package au.com.gildo.fm;

import java.util.function.IntSupplier;

/** GPS and fixed signed lead for one LTF session. */
final class Gpf {
    record Fix(long packet, long received, GoTo.Point raw, boolean inRange, boolean riding) {}
    record AimOptions(int side, boolean useLead, double leadM, long revision, boolean leadAfterTakeoff) {
        AimOptions(int side,boolean useLead,double leadM,long revision) { this(side,useLead,leadM,revision,true); }
        AimOptions forMove(boolean wave) {
            return wave && useLead && !leadAfterTakeoff ? new AimOptions(side,false,leadM,revision,false) : this;
        }
        double appliedM() { return useLead ? leadM : 0; }
        boolean sameAim(AimOptions other) { return other!=null && side==other.side && appliedM()==other.appliedM(); }
    }

    private final GoTo.Point pivot;
    double targetElevation() { return elevation; }
    void setTargetElevation(double metres) { elevation=metres; }
    private double elevation;
    private final double maxAge, minimumRange, jumpKmh, rideKmh;
    private final GoTo.Trace log;
    private final IntSupplier selectedSide;
    private LoRaTelemetry accepted, rejected;
    // Owned by this LTF session. Input resets clear freshness, but keep the chosen test position.
    private LoRaTelemetry frozenPosition;
    interface PhotoFix { void accepted(Fix fix,double groundKmh); }
    private PhotoFix photos;
    void observePhotos(PhotoFix observer) { photos=observer; }
    private volatile Fix latest;
    private long lastSender = -1, lastRide = -1, lastOppositeRide = -1, rejectedSince;
    private int rejectedRepeats, moveSide;
    private long lastMoveRide = -1;
    private long windowDurationMs = 60_000, windowId;
    private volatile long generation;
    long generation() { return generation; }
    void configureWindow(long durationMs) { windowDurationMs = durationMs; }
    long windowId() { return windowId; }

    Gpf(GoTo.Point pivot, double elevation, double maxAge, double minimumRange, double jumpKmh,
        double rideKmh, IntSupplier selectedSide, GoTo.Trace log) {
        this.pivot = pivot;
        this.elevation = elevation;
        this.maxAge = maxAge;
        this.minimumRange = Math.max(.1, minimumRange);
        this.jumpKmh = jumpKmh;
        this.rideKmh = rideKmh;
        this.log = log;
        this.selectedSide = selectedSide;
    }

    void reset() {
        generation++;
        accepted = rejected = null;
        latest = null;
        lastSender = lastRide = lastMoveRide = lastOppositeRide = -1;
    }

    long rideUntil() { return lastRide < 0 ? -1 : lastRide + windowDurationMs; }

    void tapTakeoff(long received,String type) {
        boolean opening=!inWaveWindow(received,windowDurationMs);
        if(opening) {
            windowId++;
            lastRide=received;
            if(moveSide!=0) lastMoveRide=received;
        }
        Fix fix=fresh(received);
        log.event("ltf_takeoff","source",type,"opened",opening,"waveWindowId",windowId,
            "receivedMs",received,"untilMs",rideUntil(),"packet",fix==null?null:fix.packet(),
            "fixAgeMs",fix==null?null:received-fix.received(),"inRange",fix!=null && fix.inRange());
    }

    void observe(LoRaTelemetry fix, long received, String rejection) {
        observe(fix, received, rejection, false);
    }

    void observe(LoRaTelemetry fix, long received, String rejection, boolean freezeCoordinates) {
        observe(fix, received, rejection, freezeCoordinates, fix == null ? null : fix.deviceId);
    }

    void observe(LoRaTelemetry fix, long received, String rejection, boolean freezeCoordinates, Long deviceId) {
        log.event("gpf_raw", "packet", fix == null ? null : fix.sequence,
            "latitude", fix == null ? null : fix.lat, "longitude", fix == null ? null : fix.lon,
            "receivedMs", received, "senderMs", fix == null ? null : fix.senderMs, "rejection", rejection,
            "freezeGpsCoordinates", freezeCoordinates, "deviceId", deviceId);
        if (fix == null || rejection != null) return;
        if (!Double.isFinite(fix.lat) || !Double.isFinite(fix.lon)
                || Math.abs(fix.lat) > 90 || Math.abs(fix.lon) > 180) return;
        if (lastSender >= 0 && ((fix.senderMs - lastSender) & 0xffffffffL) >= 0x80000000L) reset();
        lastSender = fix.senderMs;
        double kmh = 0;
        LoRaTelemetry previous = accepted;
        if (accepted != null) {
            long interval = (fix.senderMs - accepted.senderMs) & 0xffffffffL;
            double distance = Geo.distance(accepted.lat, accepted.lon, fix.lat, fix.lon);
            kmh = interval > 0 ? distance * 3600 / interval : Double.POSITIVE_INFINITY;
            boolean repeat = rejected != null && rejected.lat == fix.lat && rejected.lon == fix.lon;
            if (!repeat) {
                rejectedSince = received;
                rejectedRepeats = 0;
            }
            if (repeat) rejectedRepeats++;
            boolean reacquired = repeat && rejectedRepeats >= 2 && received - rejectedSince >= maxAge && kmh <= jumpKmh;
            if (!reacquired && (kmh > jumpKmh || repeat)) {
                rejected = fix;
                log.event("gpf_rejected_jump", "packet", fix.sequence, "anchorPacket", accepted.sequence,
                    "distanceM", distance, "intervalMs", interval);
                return;
            }
            if (reacquired) {
                kmh = 0;
                log.event("gpf_reacquired", "packet", fix.sequence);
            }
        }
        accepted = fix;
        rejected = null;
        boolean inRange = !insideMinimum();
        LoRaTelemetry position = fix;
        if (freezeCoordinates) {
            if (frozenPosition == null && inRange) {
                frozenPosition = fix;
                log.event("ltf_gps_position_frozen", "packet", fix.sequence, "receivedMs", received,
                    "latitude", fix.lat, "longitude", fix.lon);
            }
            if (frozenPosition != null) position = frozenPosition;
            kmh = 0;
        }
        var point = new GoTo.Point(position.lat, position.lon, elevation);
        boolean riding = kmh > rideKmh;
        if (riding && inRange && previous != null) {
            double priorRange = Geo.distance(pivot.lat(), pivot.lon(), previous.lat, previous.lon);
            double turn = priorRange < minimumRange ? 0 : Geo.delta(
                Geo.bearing(pivot.lat(), pivot.lon(), fix.lat, fix.lon),
                Geo.bearing(pivot.lat(), pivot.lon(), previous.lat, previous.lon));
            int direction = Math.abs(turn) < 1e-7 ? 0 : (int)Math.signum(turn);
            int side = selectedSide.getAsInt();
            String timer = "none";
            // The next move and the in-flight move can have different selections.
            if (moveSide != 0 && direction == moveSide) lastMoveRide = received;
            if (direction == side) {
                boolean opening=!inWaveWindow(received,windowDurationMs);
                if (opening) windowId++;
                lastRide = received;
                log.event("ltf_takeoff","source","speed","opened",opening,"waveWindowId",windowId,
                    "receivedMs",received,"untilMs",rideUntil(),"packet",fix.sequence,"groundKmh",kmh,
                    "thresholdKmh",rideKmh,"selectedSide",side);
                timer = "pan";
            } else if (direction == -side) {
                lastOppositeRide = received;
                timer = "zoom";
            }
            log.event("gpf_fast_direction", "packet", fix.sequence, "direction",
                direction > 0 ? "CW" : direction < 0 ? "ACW" : "unknown",
                "selectedSide", side > 0 ? "CW" : "ACW", "groundKmh", kmh, "timer", timer,
                "receivedMs", received, "activeMoveSide", moveSide, "extendsActivePan", direction != 0 && direction == moveSide);
        }
        latest = new Fix(fix.sequence, received, point, inRange, riding);
        log.event("gpf_accepted", "packet", fix.sequence, "groundKmh", kmh,
            "waveRide", riding, "insideMinimum", !latest.inRange(),
            "frozenFromPacket", freezeCoordinates && frozenPosition != null ? frozenPosition.sequence : null);
        if(photos!=null) photos.accepted(latest,kmh);
    }

    double signedLead(AimOptions options) {
        return options.side() * options.appliedM();
    }

    GoTo.Point aim(Fix fix, AimOptions options) {
        return options.appliedM()!=0 ? LiveGpsSource.rotateAroundMount(pivot, fix.raw(), signedLead(options)) : fix.raw();
    }

    boolean insideMinimum() {
        return accepted != null && Geo.distance(pivot.lat(), pivot.lon(), accepted.lat, accepted.lon) < minimumRange;
    }

    Fix fresh(long now) {
        Fix fix=latest;
        return fix != null && now >= fix.received && now - fix.received <= maxAge ? fix : null;
    }

    long oppositeZoomUntil(long durationMs) {
        return lastOppositeRide < 0 ? -1 : lastOppositeRide + durationMs;
    }

    void beginMove(int side) {
        moveSide = side;
        lastMoveRide = lastRide; // Keep the remaining time of an already open ride window.
    }

    void finishMove() { moveSide = 0; lastMoveRide = -1; }

    boolean effectivePanWindow(long now, long durationMs) {
        if (moveSide == 0) return inWaveWindow(now, durationMs);
        return lastMoveRide >= 0 && now - lastMoveRide < durationMs;
    }

    boolean inWaveWindow(long now, long durationMs) {
        return lastRide >= 0 && now - lastRide < durationMs;
    }
}
