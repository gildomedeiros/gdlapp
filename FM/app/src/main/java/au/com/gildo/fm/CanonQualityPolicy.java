package au.com.gildo.fm;

/** Timers belong to the tracking session, independently of the Canon clip timer. */
final class CanonQualityPolicy {
    enum Size { FHD, UHD }
    private final CameraSettings settings;
    private final GoTo.Trace log;
    private Boolean ride;
    private boolean rideEnded, heatActive, heatKnown, hot;
    private long offUntil = -1, coolUntil = -1, heatUntil = -1;
    private boolean cooling = true;
    private String coolingReason = "startup", lastDeferral;
    String reason = "startup";

    CanonQualityPolicy(CameraSettings settings, GoTo.Trace log) {
        this.settings = settings;
        this.log = log;
    }

    void ride(CanonRideFeed.Change change) {
        ride = change.riding();
        log.event("camera_ride_changed","ride",ride == null ? "unknown" : ride,"fixId",change.fix(),"observedMs",change.time());
        if (Boolean.TRUE.equals(ride)) rideEnded = true;
        if (Boolean.FALSE.equals(ride) && rideEnded && offUntil < 0) {
            offUntil = change.time() + settings.rideOffMs;
            timer("ride_off","started",offUntil);
        } else if (!Boolean.FALSE.equals(ride) && offUntil >= 0) {
            timer("ride_off","cancelled",offUntil);
            offUntil = -1;
        }
    }

    void temperature(String status, long now) {
        heatKnown = status != null;
        hot = heatKnown && !"normal".equals(status);
        if (hot && !heatActive) {
            heatActive = true;
            log.event("camera_heat_protection","action","entered","temperatureStatus",status,"observedMs",now);
        }
        if (heatUntil >= 0 && now >= heatUntil && heatKnown) {
            timer("heat_cooldown","expired",heatUntil);
            if (hot) {
                heatUntil = now + settings.heatCooldownMs;
                timer("heat_cooldown","extended",heatUntil);
            } else {
                heatActive = false;
                heatUntil = -1;
            }
        }
    }

    private void timer(String name, String action, long deadline) {
        log.event("camera_quality_timer","timer",name,"action",action,"deadlineMs",deadline);
    }

    Size target(long now, Size current, boolean recordingConfirmed) {
        if (offUntil >= 0 && now >= offUntil) {
            timer("ride_off","expired",offUntil);
            offUntil = -1;
            rideEnded = false;
            if (coolUntil >= 0) timer("preventive_fhd","replaced",coolUntil);
            cooling = true;
            coolingReason = "ride_off";
            coolUntil = -1;
        }
        if (recordingConfirmed && current == Size.FHD) {
            if (heatActive && heatUntil < 0) {
                heatUntil = now + settings.heatCooldownMs;
                timer("heat_cooldown","started",heatUntil);
            }
            if (cooling && coolUntil < 0) {
                coolUntil = now + settings.fullHdMs;
                timer("preventive_fhd","started",coolUntil);
            }
        }
        if (coolUntil >= 0 && now >= coolUntil) {
            timer("preventive_fhd","expired",coolUntil);
            cooling = false;
            coolUntil = -1;
        }
        if (heatActive) {
            reason = "heat_protection";
            return Size.FHD;
        }
        Size planned = cooling ? Size.FHD : Size.UHD;
        reason = cooling ? coolingReason : "fhd_interval_complete";
        // Permit startup at FHD before the first GPS report. Once filming, only heat can
        // interrupt a ride. A GPS outage also leaves the existing clip running.
        if (current != null && planned != current &&
                !(cooling && coolingReason.equals("startup") && !recordingConfirmed) &&
                (!Boolean.FALSE.equals(ride) || offUntil >= 0 || (planned == Size.UHD && !heatKnown))) {
            String blocker = ride == null ? "ride_unknown" : Boolean.TRUE.equals(ride) ? "ride_active" :
                    offUntil >= 0 ? "ride_off_delay" : "temperature_unknown";
            if (!blocker.equals(lastDeferral))
                log.event("camera_quality_deferred","requested",planned.name(),"reason",blocker);
            lastDeferral = blocker;
            return current;
        }
        lastDeferral = null;
        return planned;
    }

    boolean needsFreshHeatCheck(long now) { return heatUntil >= 0 && now >= heatUntil; }

    boolean deadlineDue(long now) {
        return (offUntil >= 0 && now >= offUntil) || (coolUntil >= 0 && now >= coolUntil)
                || needsFreshHeatCheck(now);
    }

    void end() {
        if (offUntil >= 0) timer("ride_off","cancelled",offUntil);
        if (coolUntil >= 0) timer("preventive_fhd","cancelled",coolUntil);
        if (heatUntil >= 0) timer("heat_cooldown","cancelled",heatUntil);
    }
}
