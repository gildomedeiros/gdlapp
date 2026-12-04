package au.com.gildo.fm;

import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Pan handover and fault recovery for LTF, independent of LT and LTG2. */
final class Ltf {
    private enum Pan { IDLE, GOTOF, HS, STOPPING }

    static final long GOTO_STALL_MS = 3_000, GOTO_SAMPLE_MS = 500, ENCODER_RETRY_MS = 1_500;
    private final GoTo mount; // One route-resolving connection and reply-port history for every command.
    private final GoTo.MountSetup setup;
    private final GoTo.Reference reference;
    private final Gpf gps;
    private final BooleanSupplier active;
    private final Supplier<Gpf.AimOptions> nextOptions;
    private volatile Gpf.AimOptions moveOptions;
    private Gpf.AimOptions observedOptions;
    Gpf.AimOptions activeOptions() { return moveOptions; }
    record Speeds(double first,double baseline,double multiplier) {
        double rate(boolean restart,double range) {
            if (!restart) return first;
            double rangeRate = clamp((baseline/3.6)*GoTo.SIDEREAL_DAY_SECONDS/(2*Math.PI*range));
            return clamp(rangeRate*multiplier);
        }
        private static double clamp(double value) {
            return Math.max(GoTo.MIN_HS_SIDEREAL,Math.min(value,GoTo.MAX_HS_SIDEREAL));
        }
    }
    private final Speeds speeds;
    private GoTo.PanTiming timing;
    private long lastStartedHsWindow = -1;
    private Gpf.Fix idleLogged, activeTargetFix;
    private final long windowMs;
    private final double toleranceM, awayToleranceM;
    private final Integer tiltPeriod;
    private Pan pan = Pan.IDLE;
    private int target, gotoSign;
    private long nextStop, nextTiltStop, lastPanMotion, nextTiming, nextGotoSample;
    private long encoderMissingSince = -1;
    private int encoderMisses, bestRemaining, noProgressSamples;
    private int lastPanCount;
    private long lastEncoderReadMs;
    private Long failedPanFix, failedTiltFix;
    private boolean rangeHold, wave, wide, tiltActive, tiltStop, programmingPan;
    private String status, panIssue;

    Ltf(GoTo mount, GoTo.MountSetup setup, GoTo.Reference reference, Gpf gps,
        BooleanSupplier active, Supplier<Gpf.AimOptions> nextOptions, GoTo.PanTiming timing, Speeds speeds, long windowMs, double toleranceM, double awayToleranceFactor, Integer tiltPeriod) {
        this.mount = mount;
        this.setup = setup;
        this.reference = reference;
        this.gps = gps;
        this.active = active;
        this.nextOptions = nextOptions;
        this.timing = timing;
        this.speeds = speeds;
        gps.configureWindow(windowMs);
        this.windowMs = windowMs;
        this.toleranceM = toleranceM;
        this.awayToleranceM = toleranceM * awayToleranceFactor;
        this.tiltPeriod = tiltPeriod;
    }

    static GoTo connection(GoTo.SocketFactory currentRoute, java.net.InetSocketAddress endpoint, GoTo.Trace log) {
        return new GoTo(currentRoute, endpoint, log, LiveTracking.RETAINED_REPLY_PORTS);
    }

    void run(BooleanSupplier confirmStop, Runnable observe, Consumer<String> report) throws InterruptedException {
        try {
            while (active.getAsBoolean()) {
                observe.run();
                if (!active.getAsBoolean()) break;
                Gpf.Fix fix = tick();
                String message = pan == Pan.STOPPING ? "Confirming pan stop"
                    : rangeHold ? "Waiting for surfer in range"
                    : panIssue != null ? panIssue
                    : fix == null ? "Waiting for fresh GPS"
                    : pan == Pan.IDLE ? "Holding aim" : pan == Pan.HS ? "Following in HS" : "GOTOF moving";
                if (!Objects.equals(status, message)) {
                    status = message;
                    report.accept("LTF · " + message);
                }
                Thread.sleep(150);
            }
        } finally {
            mount.trace.event("ltf_input_end");
            report.accept("LTF · Waiting for full stop");
            boolean interrupted = Thread.interrupted();
            try {
                while (confirmStop.getAsBoolean()) {
                    try {
                        if (LiveTracking.awaitFullStop(mount, confirmStop))
                            mount.trace.event("ltf_stop", "confirmed", true);
                        break;
                    } catch (InterruptedException failure) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    Gpf.Fix tick() {
        if (!active.getAsBoolean()) return null;
        Gpf.AimOptions requested = nextOptions.get();
        if (!requested.equals(observedOptions)) {
            mount.trace.event("ltf_options_observed", "side", requested.side(), "useLead", requested.useLead(),
                "pending", moveOptions != null && !requested.equals(moveOptions));
            observedOptions = requested;
        }
        boolean nextWave = gps.effectivePanWindow(mount.time(), windowMs);
        if (nextWave != wave) {
            wave = nextWave;
            mount.trace.event("ltf_window", "active", wave);
        }
        boolean nextWide = mount.time() < gps.oppositeZoomUntil(windowMs);
        if (nextWide != wide) {
            wide = nextWide;
            mount.trace.event("ltf_zoom_window", "active", wide, "untilMs", gps.oppositeZoomUntil(windowMs));
        }
        Gpf.Fix fix = gps.fresh(mount.time());
        try {
            panIssue = null;
            tickPan(fix, requested);
        } catch (IOException | IllegalArgumentException failure) {
            // A failed setter/Start waits for a new target. A failed status poll must not discard a fresh one.
            if (programmingPan && fix != null) failedPanFix = fix.received();
            panIssue = "Pan command failed · " + failure.getMessage();
            mount.trace.event("ltf_pan_failure", "phase", pan.name(), "reason", failure.toString(),
                "packet", fix == null ? null : fix.packet());
            if (pan != Pan.IDLE) requirePanStop("GTi command or status failed");
        } finally { programmingPan = false; }
        if (active.getAsBoolean() && (rangeHold || tiltStop || (encoderMisses == 0 && pan != Pan.STOPPING)))
            tickTilt(gps.fresh(mount.time()));
        return fix;
    }

    private void tickPan(Gpf.Fix fix, Gpf.AimOptions options) throws IOException {
        if (fix != null) rangeHold = !fix.inRange();
        if (pan == Pan.STOPPING) {
            if (!mount.panMoving()) {
                idle();
                mount.trace.event("ltf_pan_stopped", "confirmed", true);
            } else requirePanStop("Waiting for standstill");
            return;
        }
        if (rangeHold) {
            if (pan != Pan.IDLE || mount.panMoving()) requirePanStop("Inside minimum range");
            else idleReason(fix,"Inside minimum range",null,null);
            return;
        }
        if (pan == Pan.GOTOF) {
            if (!mount.panMoving()) {
                idle();
                mount.trace.event("gotof_finished", "confirmed", true);
            } else if (wave && gotoSign != motorSign(moveOptions)) {
                requirePanStop("GoTo opposes takeoff direction");
            } else if (mount.time() >= nextGotoSample) {
                Integer count = movingEncoder();
                if (count == null) return;
                long now = mount.time();
                nextGotoSample = now + GOTO_SAMPLE_MS;
                sample(count,activeTargetFix,target,"GOTOF progress");
                int remaining = Math.abs(GoTo.delta(target, count));
                if (remaining < bestRemaining) {
                    bestRemaining = remaining;
                    lastPanMotion = now;
                    noProgressSamples = 0;
                } else if (++noProgressSamples >= 2 && now - lastPanMotion >= GOTO_STALL_MS) {
                    mount.trace.event("gotof_stalled", "count", count, "target", target, "remainingCounts", remaining,
                        "noProgressMs", now - lastPanMotion, "samples", noProgressSamples);
                    requirePanStop("GoTo encoder stopped advancing");
                }
            }
            return;
        }
        if (pan == Pan.HS) {
            if (!wave || fix == null) {
                requirePanStop(!wave ? "Ride window expired" : "Stale GPS");
                return;
            }
            Integer count = movingEncoder();
            if (count == null) return;
            if (count != lastPanCount) {
                lastPanMotion = mount.time();
                lastPanCount = count;
            } else if (mount.time() - lastPanMotion >= 1_000) {
                if (!mount.panMoving()) {
                    idle();
                    mount.trace.event("ltf_hs_stopped_early");
                    return;
                }
                if (mount.time() - lastPanMotion >= 5_000) {
                    requirePanStop("HS encoder stopped advancing");
                    return;
                }
            }
            double nextBearing = bearing(gps.aim(fix, moveOptions));
            target = GoTo.panTarget(nextBearing, reference, setup.panCpr());
            activeTargetFix = fix;
            boolean crossed = step(target, count) * motorSign(moveOptions) <= 0;
            if (crossed) requirePanStop("HS target crossed",count);
            sample(count,fix,target,crossed?"HS crossing":"HS progress");
            return;
        }
        if (fix == null) return;
        if (Objects.equals(failedPanFix, fix.received())) { idleReason(fix,"Waiting for a newer fix after failure",null,null); return; }
        if (mount.panMoving()) { idleReason(fix,"Pan motor still moving",null,null); return; }
        GoTo.PanSample baseline=mount.readPan();
        int count=baseline.count();
        int rideSign = motorSign(options);
        GoTo.Point aim = gps.aim(fix, options);
        double bearing = bearing(aim);
        double heading = GoTo.panHeading(count, reference, setup.panCpr());
        double range = Geo.distance(reference.pivot().lat(), reference.pivot().lon(), fix.raw().lat(), fix.raw().lon());
        double gap = range * Math.toRadians(Geo.delta(bearing, heading));
        int goal = GoTo.panTarget(bearing, reference, setup.panCpr());
        int delta = step(goal, count);
        boolean towardRideSide = delta * rideSign > 0;
        double gotoTolerance = towardRideSide ? toleranceM : awayToleranceM;
        if (delta == 0 || (wave ? !towardRideSide : Math.abs(gap) <= gotoTolerance)) {
            idleReason(fix,delta==0?"Already aimed":wave?"Target behind selected HS direction":"Inside GoTo tolerance",gap,wave?null:gotoTolerance);
            return;
        }
        if (!canStart(fix, wave)) { idleReason(fix,"Fix or wave window changed before Start",gap,null); return; }
        int commandedTarget = (count + delta) & 0xffffff;
        programmingPan = true;
        long windowId=gps.windowId();
        boolean restart=windowId==lastStartedHsWindow;
        double rate=speeds.rate(restart,range);
        Integer period=null;
        if (wave) {
            if (!ensureHsTiming()) { idleReason(fix,"Waiting for HS motor timing",gap,null); return; }
            if (!canStart(fix,true)) { idleReason(fix,"Fix or wave window changed before HS setup",gap,null); return; }
            try {
                period=mount.highSpeedPanPeriod(timing,rate*setup.panCpr()/GoTo.SIDEREAL_DAY_SECONDS);
            } catch(IOException invalid) {
                timing=null;
                nextTiming=mount.time()+2_000;
                panIssue="Waiting for usable HS pan timing";
                mount.trace.event("ltf_hs_timing_failed","reason",invalid.toString(),"packet",fix.packet(),"hsSidereal",rate);
                idleReason(fix,panIssue,gap,null);
                return;
            }
            mount.prepareHighSpeedPan(rideSign, period);
        } else {
            mount.setPositionMode(1, GoTo.positionMode(delta, setup.panCpr()), delta);
            mount.setAbsoluteTarget(1, commandedTarget);
        }
        if (!canStart(fix, wave)) { idleReason(fix,"Fix or wave window changed before Start",gap,null); return; }
        if (!options.equals(nextOptions.get())) { idleReason(fix,"Selection changed during preparation",gap,null); return; }
        moveOptions = options;
        gps.beginMove(options.side());
        activeTargetFix=fix;
        pan = wave ? Pan.HS : Pan.GOTOF; // Mark before Start, which may move the motor even when its reply is lost.
        target = wave ? goal : commandedTarget;
        lastPanCount = count;
        lastPanMotion = mount.time();
        gotoSign = Integer.signum(delta);
        nextGotoSample = lastPanMotion + GOTO_SAMPLE_MS;
        noProgressSamples = 0;
        bestRemaining = Math.abs(delta);
        final Integer sentPeriod=period;
        long ack = mount.startAxis(1, sent -> mount.trace.event("ltf_pan_start_sent", "mode", pan.name(),
            "packet", fix.packet(), "target", target, "signedGapM", gap, "sentMs", sent, "surferRangeM",range,"encoderCount",count,"encoderReadMs",baseline.timeMs(),"headingDeg",heading,
            "waveWindowId",wave?windowId:null,"speedReason",!wave?null:restart?"range restart":"first HS in wave window",
            "hsSidereal",wave?rate:null,"period",sentPeriod,"baselineKmh",wave && restart?speeds.baseline():null,
            "appliedMultiplier",wave?(restart?speeds.multiplier():1.0):null,
            "rideSide", options.side(), "useLead", options.useLead(), "signedLeadM", gps.signedLead(options),
            "aimLatitude", aim.lat(), "aimLongitude", aim.lon(), "gotoToleranceM", wave ? null : gotoTolerance));
        if (wave) lastStartedHsWindow=windowId;
        mount.trace.event("ltf_pan_start_ack", "mode", pan.name(), "packet", fix.packet(), "replyMs", ack);
    }

    private int motorSign(Gpf.AimOptions options) {
        return options.side() * reference.panSign();
    }

    private double bearing(GoTo.Point aim) {
        return Geo.bearing(reference.pivot().lat(), reference.pivot().lon(), aim.lat(), aim.lon());
    }

    private boolean ensureHsTiming() {
        if (timing != null) return true;
        if (mount.time() >= nextTiming) {
            nextTiming = mount.time() + 2_000;
            try {
                timing = mount.readHighSpeedPanTiming();
                mount.trace.event("ltf_hs_timing_ready","timerHz",timing.frequency(),"ratio",timing.ratio());
                return true;
            } catch (IOException | IllegalArgumentException failure) {
                mount.trace.event("ltf_hs_timing_failed", "reason", failure.toString());
            }
        }
        panIssue = "Waiting for HS pan timing";
        return false;
    }

    private int step(int goal, int count) {
        return AimAtSurfer.shortestStep(goal, count, setup.panCpr());
    }

    private boolean canStart(Gpf.Fix fix, boolean expectedWave) {
        long now = mount.time();
        return active.getAsBoolean() && gps.fresh(now) == fix && !gps.insideMinimum()
            && gps.effectivePanWindow(now, windowMs) == expectedWave;
    }

    private void idle() {
        pan = Pan.IDLE;
        gps.finishMove();
        moveOptions = null;
        activeTargetFix = null;
        encoderMisses = 0;
        encoderMissingSince = -1;
    }

    private Integer movingEncoder() {
        long attempt = mount.time();
        if (encoderMisses > 0 && attempt - encoderMissingSince >= ENCODER_RETRY_MS) {
            requirePanStop("Encoder feedback deadline");
            return null;
        }
        try {
            var reading=mount.readPan();
            int count=reading.count();
            lastEncoderReadMs=reading.timeMs();
            if (encoderMisses > 0) mount.trace.event("ltf_encoder_recovered", "misses", encoderMisses, "count", count);
            encoderMisses = 0;
            encoderMissingSince = -1;
            return count;
        } catch (IOException failure) {
            if (encoderMisses++ == 0) encoderMissingSince = attempt;
            long elapsed = mount.time() - encoderMissingSince;
            mount.trace.event("ltf_encoder_missing", "mode", pan.name(), "misses", encoderMisses,
                "elapsedMs", elapsed, "reason", failure.toString());
            if (encoderMisses >= 2 || elapsed >= ENCODER_RETRY_MS) requirePanStop("Encoder feedback lost");
            return null;
        }
    }

    private void idleReason(Gpf.Fix fix,String reason,Double gap,Double tolerance) {
        if (fix==null || idleLogged==fix) return;
        idleLogged=fix;
        mount.trace.event("ltf_pan_idle","packet",fix.packet(),"reason",reason,"signedGapM",gap,"gotoToleranceM",tolerance,"wave",wave);
    }

    private void sample(int count,Gpf.Fix fix,int goal,String reason) {
        if (fix==null) return;
        GoTo.Point pivot=reference.pivot();
        double range=Geo.distance(pivot.lat(),pivot.lon(),fix.raw().lat(),fix.raw().lon());
        double heading=GoTo.panHeading(count,reference,setup.panCpr());
        mount.trace.event("ltf_pan_sample","packet",fix.packet(),"reason",reason,"encoderCount",count,"encoderReadMs",lastEncoderReadMs,"target",goal,
            "headingDeg",heading,"surferRangeM",range,"signedLeadM",gps.signedLead(moveOptions),
            "aimBearingDeg",bearing(gps.aim(fix,moveOptions)),"surferBearingDeg",bearing(fix.raw()));
    }

    private void requirePanStop(String reason) { requirePanStop(reason,null); }

    private void requirePanStop(String reason,Integer crossingCount) {
        if (pan != Pan.STOPPING) {
            nextStop = 0;
            mount.trace.event("ltf_pan_stop_decision", "mode", pan.name(), "reason", reason, "target", target,
                "packet",activeTargetFix==null?null:activeTargetFix.packet(),"encoderCount",crossingCount,"encoderReadMs",crossingCount==null?null:lastEncoderReadMs,
                "signedLeadM",moveOptions==null?null:gps.signedLead(moveOptions));
        }
        pan = Pan.STOPPING;
        if (mount.time() < nextStop) return;
        nextStop = mount.time() + 500;
        try {
            mount.stopPan(sent -> mount.trace.event("ltf_pan_stop_sent", "sentMs", sent));
        } catch (IOException failure) {
            mount.trace.event("ltf_pan_stop_failed", "reason", failure.toString());
        }
    }

    private void tickTilt(Gpf.Fix fix) {
        if (tiltPeriod == null) return;
        try {
            if (tiltStop || rangeHold) {
                if (!tiltActive || !mount.moving(2)) {
                    tiltStop = tiltActive = false;
                } else if (mount.time() >= nextTiltStop) {
                    nextTiltStop = mount.time() + 500;
                    mount.stopAxis(2, null);
                }
                return;
            }
            if (fix == null || !fix.inRange() || Objects.equals(failedTiltFix, fix.received()) || mount.moving(2)) return;
            tiltActive = false;
            var raw = fix.raw();
            var pivot = reference.pivot();
            double range = Geo.distance(pivot.lat(), pivot.lon(), raw.lat(), raw.lon());
            int count = mount.readEncoder(2).count();
            int goal = GoTo.tiltTarget(Geo.elevation(range, pivot.elevation(), raw.elevation()), reference, setup.tiltCpr());
            int delta = GoTo.delta(goal, count);
            if (Math.abs(delta * 360.0 / setup.tiltCpr()) <= .5 || !canStart(fix, wave)) return;
            mount.setPositionMode(2, "2", delta);
            mount.setStepPeriod(2, tiltPeriod);
            mount.setAbsoluteTarget(2, goal);
            if (!canStart(fix, wave)) return;
            tiltActive = true;
            mount.startAxis(2, sent -> mount.trace.event("ltf_tilt_start_sent", "packet", fix.packet(), "sentMs", sent));
        } catch (IOException | IllegalArgumentException failure) {
            failedTiltFix = fix == null ? null : fix.received();
            tiltStop = tiltActive;
            mount.trace.event("ltf_tilt_failure", "reason", failure.toString(), "packet", fix == null ? null : fix.packet());
        }
    }
}
