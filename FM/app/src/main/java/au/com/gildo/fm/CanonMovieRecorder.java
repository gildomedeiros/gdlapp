package au.com.gildo.fm;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import static au.com.gildo.fm.CanonQualityPolicy.Size;

/** One Canon recording session, called exclusively by the camera worker. */
final class CanonMovieRecorder {
    private static final String QUALITY = "/shooting/settings/moviequality";
    private static final String TEMPERATURE = "/devicestatus/temperature";
    private final long session;
    private final CameraSettings settings;
    private final CanonRideFeed feed;
    private final CanonQualityPolicy policy;
    private final GoTo.Trace log;
    private final LongSupplier clock;
    private String temperature, quality, stopReason, gapReason, unavailable;
    private long sampledTemperatureAt = -1;
    private List<?> choices = List.of();
    private boolean confirmed, everStarted, interruptibleStop, stopSent;
    private long firstStopSend = -1, latestStartSend = -1, nextAbilityCheck, fastChecksUntil;
    private long nextStop, switchRetry, stoppedAt = -1;

    CanonMovieRecorder(long session, CameraSettings settings, CanonRideFeed feed, GoTo.Trace log, LongSupplier clock) {
        this.session = session;
        this.settings = settings;
        this.feed = feed;
        this.log = log;
        this.clock = clock;
        policy = new CanonQualityPolicy(settings, log);
        log.event("camera_quality_session","trackingPressMs",session,"cameraSessionMs",feed.session,"resolutionMode",settings.manualResolution?"manual":"auto","rideOffMs",settings.rideOffMs,
                "fullHdMs",settings.fullHdMs,"heatCooldownMs",settings.heatCooldownMs);
    }

    long trackingSession() { return feed.session; }
    boolean owns(long id) { return session == id; }
    boolean needsMaintenance(long now) {
        updateRide();
        return stopReason != null || (!settings.manualResolution && (policy.deadlineDue(now) ||
                (quality == null && now >= switchRetry)));
    }

    boolean awaitingEvent(CameraRecording recording) {
        return stopReason != null || (!confirmed && recording.startedAt() >= 0);
    }

    boolean promptEventCheck(CameraRecording recording) {
        return clock.getAsLong() < fastChecksUntil && awaitingEvent(recording);
    }

    boolean allowsWrite(String method,String path,String body) {
        if (settings.manualResolution && "PUT".equals(method) && QUALITY.equals(path)) return false;
        if ("PUT".equals(method) && QUALITY.equals(path) && everStarted && !"heat_protection".equals(policy.reason))
            return feed.confirmedOff(clock.getAsLong());
        if (interruptibleStop && !stopSent && "{\"action\":\"stop\"}".equals(body)
                && !feed.confirmedOff(clock.getAsLong())) {
            log.event("camera_quality_deferred","reason","ride changed before Stop send","requested",stopReason);
            stopReason = null;
            interruptibleStop = false;
            return false;
        }
        return true;
    }

    void sending(String path,String body) {
        if (!"/shooting/control/recbutton".equals(path)) return;
        long now = clock.getAsLong();
        fastChecksUntil = now + 2000;
        if ("{\"action\":\"stop\"}".equals(body)) {
            stopSent = true;
            if (firstStopSend < 0) firstStopSend = now;
        } else if ("{\"action\":\"start\"}".equals(body)) {
            if (latestStartSend < 0) latestStartSend = now;
        }
    }
    String qualityLabel() {
        if (settings.manualResolution) return "Manual resolution";
        return quality == null ? "unconfirmed" : quality;
    }

    void observed(String action,long now) {
        if ("start".equals(action)) {
            confirmed = everStarted = true;
            if (stoppedAt >= 0) {
                log.event("camera_recording_gap","reason",gapReason,"stopObservedMs",stoppedAt,
                        "startObservedMs",now,"observedGapMs",now-stoppedAt,"quality",quality,
                        "minGapMs",latestStartSend < 0 ? null : Math.max(0,latestStartSend-stoppedAt),
                        "maxGapMs",firstStopSend < 0 ? null : now-firstStopSend);
                stoppedAt = -1;
            }
            latestStartSend = firstStopSend = -1;
        } else if ("stop".equals(action)) {
            if (stoppedAt < 0 && (everStarted || stopReason != null)) {
                stoppedAt = now;
                gapReason = stopReason == null ? "camera_reported_stop" : stopReason;
            }
            confirmed = false;
            stopReason = null;
            stopSent = interruptibleStop = false;
            nextStop = 0;
        }
    }

    private void updateRide() {
        for (var change : feed.drain(clock.getAsLong())) {
            if (settings.manualResolution)
                log.event("camera_ride_changed","ride",change.riding()==null?"unknown":change.riding(),"fixId",change.fix(),"observedMs",change.time());
            else policy.ride(change);
        }
    }

    private static Map<?,?> object(String response) throws IOException {
        try {
            if (ConfigJson.parse(response) instanceof Map<?,?> map) return map;
        } catch (IllegalArgumentException invalid) { throw new IOException("Invalid Canon JSON",invalid); }
        throw new IOException("Expected Canon JSON object");
    }

    private void temperature(CameraRecording.Exchange camera) {
        String next = null;
        try {
            Object value = object(camera.send("GET",TEMPERATURE,null)).get("status");
            if (!(value instanceof String s) || s.trim().isEmpty()) throw new IOException("Missing temperature status");
            next = s;
        } catch (IOException failure) {
            log.event("camera_temperature_error","message",failure.toString());
        }
        if (!Objects.equals(next,temperature))
            log.event("camera_temperature_changed","previous",temperature,"status",next == null ? "unknown" : next);
        temperature = next;
        if (!settings.manualResolution) policy.temperature(next,clock.getAsLong());
    }

    static Size size(String value) {
        if (value == null) return null;
        if (value.startsWith("fhd_") || value.startsWith("1920x1080_")) return Size.FHD;
        if (value.startsWith("4k_") || value.startsWith("3840x2160_")) return Size.UHD;
        return null;
    }

    // The SX70 advertises complete tokens. Prefer matching fps/codec and normal
    // PAL/NTSC frame rates over high-frame-rate Full HD during cooling.
    static String choose(Size size, String current, List<?> choices) {
        if (size(current) == size) return current;
        String best = null;
        int bestScore = -1;
        String[] old = current == null ? new String[0] : current.split("_");
        for (Object entry : choices) {
            if (!(entry instanceof String token) || size(token) != size || !token.matches("[a-zA-Z0-9x_]+")) continue;
            String[] parts = token.split("_");
            if (parts.length < 2) continue;
            boolean normalRate = List.of("2500","2997","3000","2400","2398").contains(parts[1]);
            int score = normalRate ? 8 : 0;
            if (old.length > 1 && parts[1].equals(old[1])) score += 4;
            if (old.length > 2 && parts.length > 2 && parts[2].equals(old[2])) score += 2;
            if (token.endsWith("_standard")) score++;
            if (score > bestScore) { best = token; bestScore = score; }
        }
        return best;
    }

    private void readQuality(CameraRecording.Exchange camera) throws IOException {
        Map<?,?> data = object(camera.send("GET",QUALITY,null));
        if (!(data.get("value") instanceof String value) || value.isEmpty()) throw new IOException("Missing movie quality");
        quality = value;
        if (data.get("ability") instanceof List<?> list && !list.isEmpty()) choices = list;
        log.event("camera_quality_readback","value",quality,"trackingPressMs",session);
    }

    private String automaticQuality(CameraRecording recording, CameraRecording.Exchange camera,long now) {
        if (quality == null && now >= switchRetry) {
            try {
                if (!everStarted && recording.startedAt() < 0) {
                    // The available 4K choices depend on Movie Mode.
                    String mode = "/shooting/control/moviemode";
                    if ("off".equals(object(camera.send("GET",mode,null)).get("status")))
                        camera.send("POST",mode,"{\"action\":\"on\"}");
                }
                readQuality(camera);
            } catch (IOException failure) { qualityFailed(failure); }
        }
        updateRide();
        now = clock.getAsLong();
        Size current = size(quality);
        Size desired = policy.target(now,current,confirmed);
        String token = choose(desired,quality,choices);
        if (token == null && quality != null && now >= nextAbilityCheck) {
            nextAbilityCheck = now + 60_000;
            try {
                readQuality(camera);
                token = choose(desired,quality,choices);
            } catch (IOException failure) { qualityFailed(failure); }
        }
        if (token == null && !desired.name().equals(unavailable)) {
            unavailable = desired.name();
            log.event("camera_quality_unavailable","requested",unavailable,"current",quality,"ability",choices);
        } else if (token != null) unavailable = null;
        return token;
    }

    void update(CameraRecording recording, CameraRecording.Exchange camera, BooleanSupplier active) throws IOException {
        long checkedAt = clock.getAsLong();
        // Fast Stop/Start event checks should not multiply the configured SX temperature polls.
        if (sampledTemperatureAt < 0 || checkedAt-sampledTemperatureAt >= settings.pollIntervalMs
                || policy.needsFreshHeatCheck(checkedAt)) {
            temperature(camera);
            sampledTemperatureAt = clock.getAsLong();
        }
        updateRide();
        long now = clock.getAsLong();
        if (!active.getAsBoolean()) return;
        String token = settings.manualResolution ? null : automaticQuality(recording,camera,now);
        now = clock.getAsLong();
        boolean change = token != null && !token.equals(quality) && now >= switchRetry;

        boolean rolling = recording.startedAt() >= 0;
        boolean split = rolling && settings.maxRecordingMinutes > 0 &&
                now-recording.startedAt() >= settings.maxRecordingMinutes*60_000L;
        if (rolling && stopReason == null && (split || change)) {
            boolean heat = "heat_protection".equals(policy.reason);
            if (!split && !heat && !feed.confirmedOff(clock.getAsLong())) return;
            interruptibleStop = !heat && !split;
            stopReason = change ? policy.reason : "clip_limit";
            log.event("camera_clip_stop_requested","reason",stopReason,"clipLimitDue",split,
                    "current",quality,"requested",change ? token : quality,"trackingPressMs",session);
        }
        if (stopReason != null) {
            if (now >= nextStop) {
                nextStop = now + 3000;
                try {
                    camera.send("POST","/shooting/control/recbutton","{\"action\":\"stop\"}");
                } catch (CameraRecording.HttpError error) {
                    // Canon can report "Invalid parameter" when a clip already ended.
                    // Recover footage at the existing quality without asserting a Stop event.
                    if (error.code != 400 || !error.detail.equalsIgnoreCase("Invalid parameter")) throw error;
                    log.event("camera_stop_event_missing","reason",stopReason,"recovery","request Start at current quality",
                            "observedGapMs",null,"cameraReply",error.detail);
                    switchRetry = now + 60_000;
                    firstStopSend = latestStartSend = -1;
                    stopReason = null;
                    confirmed = stopSent = interruptibleStop = false;
                    recording.reset();
                    if (active.getAsBoolean()) recording.update(session,0,clock,camera);
                }
            }
            return; // The camera's Stop event releases the quality write and next Start.
        }
        if (rolling) return;
        if (change && (!everStarted || "heat_protection".equals(policy.reason) || feed.confirmedOff(clock.getAsLong()))) {
            try {
                log.event("camera_quality_requested","reason",policy.reason,"previous",quality,"requested",token);
                camera.send("PUT",QUALITY,"{\"value\":\"" + token + "\"}");
                readQuality(camera);
                if (!token.equals(quality)) throw new IOException("Movie quality readback differs from request");
                log.event("camera_quality_confirmed","value",quality,"reason",policy.reason);
            } catch (IOException failure) {
                qualityFailed(failure);
                // A lost PUT reply may have applied. Read back before claiming a resolution.
                quality = null;
                try { readQuality(camera); }
                catch (IOException readFailure) { log.event("camera_quality_read_error","message",readFailure.toString()); }
            }
        }
        if (active.getAsBoolean())
            recording.update(session,0,clock,camera);
    }

    private void qualityFailed(IOException failure) {
        switchRetry = clock.getAsLong() + 60_000;
        log.event("camera_quality_error","message",failure.toString(),"retryAfterMs",switchRetry);
    }

    void end() {
        updateRide();
        policy.end();
        log.event("camera_quality_session_ended","trackingPressMs",session,"lastConfirmedQuality",quality,
                "pendingStopReason",stopReason,"openGapStopMs",stoppedAt < 0 ? null : stoppedAt);
    }
}
