package au.com.gildo.fm;

import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Pan handover and fault recovery for LTF, independent of LT and LTG2. */
final class Ltf {
    private enum Pan { IDLE, GOTOF, HS, TEST, STOPPING }

    static final long GOTO_STALL_MS = 3_000, GOTO_SAMPLE_MS = 500, ENCODER_RETRY_MS = 1_500;
    private final GoTo mount; // One route-resolving connection and reply-port history for every command.
    private final GoTo.MountSetup setup;
    private final GoTo.Reference reference;
    private final Gpf gps;
    private final BooleanSupplier active;
    interface Selection extends Supplier<Gpf.AimOptions> {
        default boolean latch(Gpf.AimOptions options) { return options.equals(get()); }
        default boolean latch(Gpf.AimOptions selected, Gpf.AimOptions applied, boolean hs) { return latch(selected); }
        default void release() {}
    }
    private final Selection nextOptions;
    private final long gotoCooldownMs;
    private long gotoStoppedAt = -1;
    private boolean stoppingGoto;
    private long handledArmSerial;
    private Gpf.Fix lastCooldownFix;
    private volatile boolean wave;
    boolean waveWindowOpen() { return wave; }
    private volatile Gpf.AimOptions moveOptions;
    private Gpf.AimOptions observedOptions;
    private boolean moveDuringRide;
    private long observedWindow=-1;
    private boolean firstRideGoto, resumeAfterHandoverStop, resumeRideGoto;
    private LtfGotoHold gotoHold;
    Gpf.AimOptions activeOptions() { return moveOptions; }
    Long freshPacket(long at) { var f=gps.fresh(at); return f==null?null:f.packet(); }
    record Speeds(double first,double baseline,double multiplier) {
        boolean usesRange(boolean tapOrRestart) { return tapOrRestart || first==0; }
        double rate(boolean tapOrRestart,double range) {
            if (!usesRange(tapOrRestart)) return first;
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
    record HsCounts(int tapStarts,int receivedTaps,int speedStarts) {}
    private volatile int tapHsStarts, speedHsStarts;
    HsCounts hsCounts() { return new HsCounts(tapHsStarts,gps.receivedTaps(),speedHsStarts); }
    record Dashboard(int tapTakeoffs,int receivedTaps,int speedTakeoffs,int confirmedHs) {}
    Dashboard dashboard() { return new Dashboard(gps.tapTakeoffs(),gps.receivedTaps(),gps.speedTakeoffs(),tapHsStarts+speedHsStarts); }
    private long kickoffMs, kickoffUntil = -1;
    void setKickoffMs(long duration) { kickoffMs=duration; }
    private Gpf.Fix idleLogged, activeTargetFix;
    private Gpf.Fix gotoReference, lastDeferredFix;
    private Gpf.AimOptions referenceOptions;
    private long gpsGeneration;
    private record ReferenceCheck(String side, Double distance, Double limit, String decision) {
        boolean hold() { return "hold".equals(decision); }
    }
    private final long windowMs;
    private final double toleranceM, awayToleranceM;
    private final Integer tiltPeriod;
    private final double tiltToleranceDeg;
    private LtfTiltAdjustment trim;
    void enableTiltAdjustment(LtfTiltAdjustment adjust) { if(tiltPeriod!=null) trim=adjust; }
    boolean hasTilt() { return trim!=null; }
    private boolean restoreLiveTilt;
    boolean pendingTilt() { return trim!=null && trim.pending(); }
    boolean canNudgeTilt() { return trim!=null && trim.available(); }
    String tiltMessage() { return trim==null?"":trim.message(); }
    void nudgeTilt(int sign,long now) { if(trim!=null) trim.request(sign,now,gps); }
    private volatile Pan pan = Pan.IDLE;
    private int target, gotoSign;
    private long nextStop, nextTiltStop, lastPanMotion, nextTiming, nextGotoSample;
    private long encoderMissingSince = -1;
    private int encoderMisses, bestRemaining, noProgressSamples;
    private int lastPanCount;
    private long lastEncoderReadMs;
    private GoTo.PanSample photoEncoder;
    private GoTo.PanSample settledEncoder;
    private GoTo.PanSample readObservedPan() throws IOException {
        return photoEncoder=mount.readPan();
    }
    double realPhotoGap(Gpf.Fix fix) {
        if(photoEncoder==null || fix.received()<photoEncoder.timeMs() || fix.received()-photoEncoder.timeMs()>1000) return Double.NaN;
        double heading=GoTo.panHeading(photoEncoder.count(),reference,setup.panCpr());
        return photoGap(fix,heading);
    }
    private double photoGap(Gpf.Fix fix,double heading) {
        return rawRange(fix)*Math.toRadians(Geo.delta(bearing(fix.raw()),heading));
    }

    private void checkPostAim() {
        if(!shutter.waitingForPostAim() || !active.getAsBoolean()) return;
        // The last shutter checkpoint drained new fixes. Never reuse a sample from an
        // earlier tick or from a pan that started after the encoder was read.
        GoTo.PanSample sample=pan==Pan.IDLE && panIssue==null && gpsGeneration==gps.generation()
            ?settledEncoder:null;
        var fix=gps.fresh(mount.time());
        double heading=sample==null?Double.NaN:GoTo.panHeading(sample.count(),reference,setup.panCpr());
        double gap=sample!=null && fix!=null && fix.inRange()?photoGap(fix,heading):Double.NaN;
        shutter.checkPostAim(fix,sample,heading,gap);
    }
    private long moveDecisionReceived;
    private Long failedPanFix, failedTiltFix;
    private boolean rangeHold, wide, tiltActive, tiltStop, programmingPan;
    private String status, panIssue;

    Ltf(GoTo mount, GoTo.MountSetup setup, GoTo.Reference reference, Gpf gps,
        BooleanSupplier active, Selection nextOptions, GoTo.PanTiming timing, Speeds speeds, long windowMs, double toleranceM, double awayToleranceFactor, Integer tiltPeriod, double tiltToleranceDeg) {
        this(mount,setup,reference,gps,active,nextOptions,timing,speeds,windowMs,toleranceM,awayToleranceFactor,tiltPeriod,tiltToleranceDeg,0);
    }

    Ltf(GoTo mount, GoTo.MountSetup setup, GoTo.Reference reference, Gpf gps,
        BooleanSupplier active, Selection nextOptions, GoTo.PanTiming timing, Speeds speeds, long windowMs, double toleranceM, double awayToleranceFactor, Integer tiltPeriod, double tiltToleranceDeg, long gotoCooldownMs) {
        this(mount,setup,reference,gps,active,nextOptions,timing,speeds,windowMs,toleranceM,awayToleranceFactor,
            tiltPeriod,tiltToleranceDeg,gotoCooldownMs,false);
    }

    Ltf(GoTo mount, GoTo.MountSetup setup, GoTo.Reference reference, Gpf gps,
        BooleanSupplier active, Selection nextOptions, GoTo.PanTiming timing, Speeds speeds, long windowMs,
        double toleranceM, double awayToleranceFactor, Integer tiltPeriod, double tiltToleranceDeg,
        long gotoCooldownMs, boolean preserveGotoLead) {
        if(gotoCooldownMs<0) throw new IllegalArgumentException("Negative GOTOF cooldown");
        this.gotoCooldownMs = gotoCooldownMs;
        this.mount = mount;
        this.setup = setup;
        this.reference = reference;
        this.gps = gps;
        this.active = active;
        this.nextOptions = nextOptions;
        this.timing = timing;
        this.speeds = speeds;
        gps.configureWindow(windowMs);
        gps.useRideOptions(nextOptions);
        this.windowMs = windowMs;
        this.toleranceM = toleranceM;
        this.awayToleranceM = toleranceM * awayToleranceFactor;
        this.tiltPeriod = tiltPeriod;
        this.tiltToleranceDeg = tiltToleranceDeg;
        gps.observePan((fix,tap)->{
            if(tap!=null) {
                var before=nextOptions.get();
                if(before.ridePan()==Gpf.RidePan.GOTOF && before.appliedM()>0 && !gps.zeroLeadAtTap()) {
                    endGotoHold("previous ride ended");
                    gotoHold=new LtfGotoHold(gps.windowId(),before,preserveGotoLead,toleranceM,
                        reference.pivot(),tap,fix,mount.trace);
                }
            } else if(gotoHold!=null && gps.windowId()==gotoHold.window && gps.inWaveWindow(fix.received(),windowMs)) {
                gotoHold.observe(fix);
            }
        });
    }

    private void endGotoHold(String reason) {
        if(gotoHold!=null) {
            gotoHold.log(reason);
            gotoHold=null;
        }
    }

    static GoTo connection(GoTo.SocketFactory currentRoute, java.net.InetSocketAddress endpoint, GoTo.Trace log) {
        return new GoTo(currentRoute, endpoint, log, LiveTracking.RETAINED_REPLY_PORTS);
    }

    private LtfSimulation simulation;
    private Gpf.Fix simulationTarget;
    private long testUntil;
    private double testRate;
    void simulation(LtfSimulation sim) {
        simulation=sim;
        gps.simulation(sim);
    }
    private void simulationCommands() {
        if(simulation==null) return;
        LtfSimulation.Command command;
        while((command=simulation.poll())!=null) {
            long now=mount.time();
            if(!simulation.active()) {
                if(command.action()==LtfSimulation.Action.ENABLE && gps.startSimulation(now) && shutter!=null)
                    shutter.resetGpsDemand(now);
                continue;
            }
            if(command.action()==LtfSimulation.Action.EXIT) {
                gps.exitSimulation(now,"manual exit");
                continue;
            }
            if(pan==Pan.TEST || simulation.testSide!=0 || (trim!=null && !trim.available())) {
                simulation.message("Wait for the current test to finish.");
                continue;
            }
            simulation.message("");
            switch(command.action()) {
                case TILT -> {
                    if(trim!=null && pan==Pan.IDLE && !tiltActive && !tiltStop)
                        trim.request(command.value()>0?1:-1,now,gps,Math.abs(command.value()));
                    else simulation.message("Tilt unavailable or mount still moving.");
                }
                case APPLY_TILT,CANCEL_TILT -> {
                    if(pendingTilt() && pan==Pan.IDLE && !tiltActive && !tiltStop)
                        trim.decide(command.action()==LtfSimulation.Action.APPLY_TILT,now,gps);
                    else simulation.message("Wait for a tilt preview.");
                }
                case HS -> {
                    if(pan==Pan.IDLE && !tiltActive && !tiltStop && simulationTarget==simulation.target())
                        simulation.testSide=command.value()>0?1:-1;
                    else simulation.message("Wait for the mount to stop.");
                }
                case OUT,IN,CW,ACW,HOME -> {
                    if(pendingTilt()) simulation.message("Apply or cancel the tilt preview before moving the target.");
                    else simulation.move(command.action(),command.value(),now);
                }
                default -> {}
            }
        }
    }

    private void updateSimulation() {
        if(!gps.simulating()) return;
        String phase=panIssue!=null?panIssue:switch(pan) {
            case TEST -> "HS test";
            case STOPPING -> "Stopping";
            case IDLE -> simulation.hold?"Holding heading":"Stopped";
            default -> "GOTOF";
        };
        double gap=photoEncoder==null || mount.time()-photoEncoder.timeMs()>1000 ? Double.NaN :
            photoGap(simulation.target(),GoTo.panHeading(photoEncoder.count(),reference,setup.panCpr()));
        if(tiltPeriod!=null) simulation.updateElevations(reference,setup.tiltCpr(),gps.targetElevation());
        simulation.status(phase,gap);
        long deadline=pan==Pan.TEST?Math.min(testUntil,simulation.until()):simulation.until();
        idleBudgetMs=(int)Math.max(0,Math.min(idleBudgetMs,deadline-mount.time()));
    }

    // A timed HS test has no ride, kickoff, crossing or automatic return to the target.
    private void testPan(Gpf.Fix fix) throws IOException {
        if(fix==null && pan!=Pan.TEST) return;
        if(pan==Pan.TEST && (mount.time()>=testUntil || !canStart(fix,false))) {
            requirePanStop("HS simulation complete");
            return;
        }
        if(pan==Pan.IDLE && simulation.hold && simulation.testSide==0) {
            readObservedPan();
            return;
        }
        var rates=simulation.speeds();
        double range=rawRange(fix);
        double rate=rates.rate(true,range);
        if(pan==Pan.TEST) {
            if(rate!=testRate) {
                int period=mount.highSpeedPanPeriod(timing,rate*setup.panCpr()/GoTo.SIDEREAL_DAY_SECONDS);
                long remaining=Math.min(simulation.until(),testUntil)-mount.time();
                if(remaining>0) {
                    mount.testPanPeriod(period,(int)Math.min(700,remaining));
                    testRate=rate;
                    mount.trace.event("ltf_sim_hs_rate","multiplier",rates.multiplier(),"hsSidereal",rate,
                        "period",period,"stopMs",testUntil);
                }
            }
            // Keep the last 700 ms free of encoder queries that could delay Stop.
            if(Math.min(testUntil,simulation.until())-mount.time()>700) movingEncoder();
            return;
        }
        int side=simulation.testSide;
        simulation.testSide=0;
        if(!ensureHsTiming() || mount.panMoving() || !canStart(fix,false)) {
            simulation.message("HS unavailable. Check timing and standstill, then retry.");
            return;
        }
        int period=mount.highSpeedPanPeriod(timing,rate*setup.panCpr()/GoTo.SIDEREAL_DAY_SECONDS);
        mount.prepareHighSpeedPan(side*reference.panSign(),period);
        if(!canStart(fix,false)) return;
        clearReference("HS simulation");
        simulation.hold=true;
        activeTargetFix=fix;
        pan=Pan.TEST; // A lost Start reply also requires Stop.
        long ack=mount.startAxis(1,sent->mount.trace.event("ltf_sim_hs_sent","sentMs",sent,"simPacket",fix.packet()));
        testUntil=ack+2000;
        testRate=rate;
        mount.trace.event("ltf_sim_hs_start","ackMs",ack,"stopMs",testUntil,"side",side>0?"CW":"ACW",
            "rangeM",range,"baselineKmh",rates.baseline(),"multiplier",rates.multiplier(),"hsSidereal",rate,"period",period);
    }

    private LtfSnapShutter shutter;
    private Runnable readFixes;
    private GoTo.IdleWait waitForInput;
    private static final int IDLE_MS=150;
    private int idleBudgetMs;
    private long aimAttempt;
    void idleWait(GoTo.IdleWait wait,Runnable readFixes) {
        waitForInput=wait;
        this.readFixes=readFixes;
    }

    void enableSnap(LtfSnapShutter shutter,Runnable readBurstFixes) {
        this.shutter=shutter;
        this.readFixes=readBurstFixes;
    }

    // Only the tracking worker runs these checkpoints, always outside an axis command group.
    private void refreshSnap() {
        if(shutter==null || !active.getAsBoolean()) return;
        readFixes.run();
        shutter.pressIfDue();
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
                    : gps.tapArmed(mount.time()) ? "Tap armed · waiting for takeoff"
                    : fix == null ? "Waiting for fresh GPS"
                    : pan == Pan.IDLE && gotoHold!=null ? "GOTOF · holding lead"
                    : pan == Pan.TEST ? "HS simulation" : pan == Pan.IDLE ? "Holding aim" : pan == Pan.HS ? "Following in HS" : "GOTOF moving";
                if (!Objects.equals(status, message)) {
                    status = message;
                    report.accept("LTF · " + message);
                }
                if(idleBudgetMs<=0) continue;
                int waitMs=shutter==null?idleBudgetMs:shutter.idleWaitMs(idleBudgetMs);
                if(waitForInput!=null && waitForInput.await(waitMs,null)) continue;
                if(shutter==null) Thread.sleep(idleBudgetMs);
                else shutter.servicePhoneTapsWhileIdle(idleBudgetMs);
            }
        } finally {
            gps.exitSimulation(mount.time(),"Stop LTF");
            if(shutter!=null) shutter.cancel();
            mount.trace.event("ltf_input_end");
            report.accept("LTF · Waiting for full stop");
            boolean interrupted = Thread.interrupted();
            try {
                while (confirmStop.getAsBoolean()) {
                    try {
                        if (LiveTracking.awaitFullStop(mount, confirmStop, shutter==null?null:shutter::releaseIfDue))
                            mount.trace.event("ltf_stop", "confirmed", true);
                        break;
                    } catch (InterruptedException failure) {
                        interrupted = true;
                    }
                }
            } finally {
                if(trim!=null) trim.close(mount.trace,gps);
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    Gpf.Fix tick() {
        if (!active.getAsBoolean()) return null;
        if(gps.simulating()) gps.advance(mount.time());
        simulationCommands();
        if(shutter!=null) shutter.pressIfDue();
        Gpf.AimOptions requested = nextOptions.get();
        if (!requested.equals(observedOptions)) {
            mount.trace.event("ltf_options_observed", "side", requested.side(), "useLead", requested.useLead(),
                "selectedLeadM",requested.leadM(),"selectionId",requested.revision(),
                "enableLeadAfterTakeoff",requested.leadAfterTakeoff(),
                "ridePan",requested.ridePan().name(),"oppositeGoto",requested.oppositeGoto(),"branch",requested.branch(),
                "anyDirection",gps.rulesFor(requested).anyDirection(),"takeoffSettings",gps.ruleSummary(requested),
                "pending", moveOptions != null && !moveOptions.sameAim(gps.moveAim(requested,moveDuringRide)));
            observedOptions = requested;
        }
        gps.advance(mount.time());
        if(shutter!=null) shutter.releaseExpiredTest();
        boolean nextWave = gps.effectivePanWindow(mount.time(), windowMs);
        if (gpsGeneration != gps.generation()) {
            gpsGeneration = gps.generation();
            clearReference("GPS source reset");
        }
        if(gotoHold!=null && (!nextWave || gotoHold.window!=gps.windowId())) endGotoHold("F08 ride ended");
        if (nextWave != wave || (nextWave && observedWindow!=gps.windowId())) {
            wave = nextWave;
            clearReference("Wave window changed");
            observedWindow=gps.windowId();
            firstRideGoto=wave && requested.ridePan()==Gpf.RidePan.GOTOF;
            resumeRideGoto=false;
            mount.trace.event("ltf_window","active",wave,"waveWindowId",observedWindow,"branch",wave?requested.branch():gps.trackingStage(),
                "effectiveSide",wave?requested.rideSide():requested.side(),"signedLeadM",gps.signedLead(gps.moveAim(requested,wave)),
                "source",gps.windowSource(),"atMs",mount.time(),"rideUntilMs",gps.rideUntil());
        }
        boolean nextWide = mount.time() < gps.oppositeZoomUntil(windowMs);
        if (nextWide != wide) {
            wide = nextWide;
            mount.trace.event("ltf_zoom_window", "active", wide, "untilMs", gps.oppositeZoomUntil(windowMs));
        }
        Gpf.Fix fix = gps.trackingFix(mount.time());
        settledEncoder=null;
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
        refreshSnap();
        // A tap may have arrived at the shutter checkpoint while the pan sequence was running.
        if(handledArmSerial!=gps.armSerial()) {
            try { stopForNewTap(); }
            catch(IOException failure) { requirePanStop("Cannot confirm pan state after tap"); }
        }
        boolean allowTilt=encoderMisses==0 && pan!=Pan.STOPPING && pan!=Pan.TEST;
        if(pendingTilt() && !gps.simulating()) restoreLiveTilt=true;
        boolean manual=trim!=null && trim.poll(mount,gps,reference,setup.tiltCpr(),tiltPeriod,simulation,
            !rangeHold && !tiltStop && allowTilt,active,()->{tiltStop=true;tiltActive=true;});
        if (active.getAsBoolean() && (rangeHold || tiltStop || (!manual && allowTilt)))
            tickTilt(gps.trackingFix(mount.time()));
        if(shutter!=null) {
            refreshSnap();
            checkPostAim();
            shutter.releaseIfDue();
        }
        idleBudgetMs=logIdleTapAim();
        updateSimulation();
        return fix;
    }

    private boolean stopForNewTap() throws IOException {
        if(handledArmSerial==gps.armSerial()) return false;
        // A takeoff fix in the same UDP batch cannot cancel the original Stop request.
        boolean moving=pan!=Pan.IDLE || mount.panMoving();
        handledArmSerial=gps.armSerial();
        if(moving) stopForHandover("Heltec tap armed");
        return moving;
    }

    private void captureHeldAim() throws IOException {
        // M1–M3 need the heading to evaluate queued fixes. Their read also supplies the log.
        if(gps.needsTapHeading()) saveHeldAim(mount.readPan());
    }

    private void saveHeldAim(GoTo.PanSample sample) {
        gps.holdTapHeading(sample,GoTo.panHeading(sample.count(),reference,setup.panCpr()),mount.time());
    }

    private int logIdleTapAim() {
        // stopForNewTap verified standstill, or STOPPING completed. Use only spare idle
        // time after shutter service. Never start a second probe or change photoEncoder.
        if(pan!=Pan.IDLE || panIssue!=null || handledArmSerial!=gps.armSerial()
                || aimAttempt==handledArmSerial || !gps.wantsTapAimLog() || !active.getAsBoolean()) return IDLE_MS;
        int budget=shutter==null?IDLE_MS:shutter.idleWaitMs(IDLE_MS);
        long start=mount.time();
        if(budget<=0 || !gps.tapArmed(start)) return 0;
        aimAttempt=handledArmSerial;
        try {
            var sample=mount.readIdlePan(budget,waitForInput==null?null:this::inputInterruptsAim);
            if(sample==null) {
                if(aimAttempt==gps.armSerial() && gps.wantsTapAimLog()) gps.tapAimUnavailable("LTF input ready");
                return 0;
            }
            saveHeldAim(sample);
        } catch(IOException | IllegalArgumentException failure) {
            gps.tapAimUnavailable(failure.toString());
        }
        return (int)Math.max(0,IDLE_MS-(mount.time()-start));
    }

    private boolean inputInterruptsAim(int waitMs,java.net.DatagramSocket reply) {
        long deadline=mount.time()+waitMs;
        while(waitForInput.await(waitMs,reply)) {
            // Drain GPS on this worker, without issuing any GTi commands. A routine fix
            // can keep the same read in flight. A takeoff, rearm or shutter action wins.
            if(!active.getAsBoolean()) return true;
            readFixes.run();
            if(aimAttempt!=gps.armSerial() || !gps.wantsTapAimLog()
                    || (shutter!=null && shutter.needsService())) return true;
            waitMs=(int)(deadline-mount.time());
            if(waitMs<=0) return true;
        }
        return false;
    }

    private void tickPan(Gpf.Fix fix, Gpf.AimOptions options) throws IOException {
        if (fix != null) rangeHold = !fix.inRange();
        var virtual=gps.simulating()?simulation.target():null;
        if(virtual!=simulationTarget) {
            boolean boundary=virtual==null || simulationTarget==null;
            simulationTarget=virtual;
            if(boundary) {
                clearReference("Simulation target source changed");
                rangeHold=fix!=null && !fix.inRange();
                failedTiltFix=failedPanFix=null;
                gotoStoppedAt=-1;
                if(tiltActive) tiltStop=true;
            }
            if(pan!=Pan.IDLE && pan!=Pan.STOPPING) {
                requirePanStop("Simulation target changed");
                return;
            }
        }
        if(gotoHold!=null) {
            String reason=gotoHold.releaseReason(options);
            if(reason!=null) {
                boolean stopReset=gotoHold.moving();
                endGotoHold(reason);
                clearReference(reason);
                resumeRideGoto=wave && options.ridePan()==Gpf.RidePan.GOTOF;
                if(pan==Pan.GOTOF && stopReset) {
                    stopForHandover(reason);
                    return;
                }
            }
        }
        if (pan == Pan.STOPPING) {
            if (!mount.panMoving()) {
                if(stoppingGoto) beginGotoCooldown(mount.time());
                stoppingGoto=false;
                idle();
                mount.trace.event("ltf_pan_stopped", "confirmed", true);
                captureHeldAim();
                boolean resume=wave && resumeAfterHandoverStop;
                resumeAfterHandoverStop=false;
                if (!resume) return;
            } else {
                requirePanStop("Waiting for standstill");
                return;
            }
        }
        boolean armed=gps.tapArmed(mount.time());
        if(stopForNewTap()) return;
        if (rangeHold) {
            clearReference("Inside minimum range");
            if (pan != Pan.IDLE || mount.panMoving()) requirePanStop("Inside minimum range");
            else {
                idleReason(fix,"Inside minimum range",null,null);
                if(armed) captureHeldAim();
            }
            return;
        }
        if (armed) {
            captureHeldAim();
            return;
        }
        if(gps.simulating() && (pan==Pan.TEST || simulation.hold || simulation.testSide!=0)) {
            testPan(fix);
            return;
        }
        boolean hs=wave && options.ridePan().hs();
        if(!wave || options.ridePan()!=Gpf.RidePan.GOTOF) resumeRideGoto=false;
        Gpf.AimOptions moveAim=gotoHold!=null ? gotoHold.resetAim : gps.moveAim(options,wave);
        if (wave && options.ridePan()==Gpf.RidePan.HOLD) {
            firstRideGoto=false;
            if (pan!=Pan.IDLE || mount.panMoving()) requirePanStop("Ride holds current heading");
            return;
        }
        if (wave && hs) firstRideGoto=false;
        if (pan == Pan.GOTOF) {
            if (!mount.panMoving()) {
                long confirmedAt=mount.time();
                // A stopped motor may have fallen short. Do not suppress recovery with the new reference.
                if (!hs && gotoReference != null) {
                    settledEncoder=readObservedPan();
                    int end = settledEncoder.count();
                    double range = rawRange(activeTargetFix);
                    double residual = Math.abs(step(target,end)) * (2*Math.PI/setup.panCpr()) * range;
                    if (residual > toleranceM) {
                        failedPanFix = moveDecisionReceived;
                        mount.trace.event("gotof_short_stop","packet",activeTargetFix.packet(),"remainingM",residual,"encoderCount",end,"target",target);
                        clearReference("GoTo stopped short");
                        endGotoHold("GoTo stopped short");
                    } else if(gotoHold!=null && gotoHold.moving()) {
                        gotoHold.settled(GoTo.panHeading(end,reference,setup.panCpr()));
                    }
                }
                beginGotoCooldown(confirmedAt);
                idle();
                mount.trace.event("gotof_finished", "confirmed", true);
            } else if ((moveDuringRide && !wave) || (wave && !hs &&
                    (!moveOptions.sameAim(moveAim) || moveOptions.ridePan()!=moveAim.ridePan()
                        || (firstRideGoto && !moveDuringRide && fix!=null &&
                            Math.abs(Geo.delta(bearing(gps.aim(fix,moveAim)),bearing(gps.aim(activeTargetFix,moveOptions))))
                                * Math.PI/180 * rawRange(fix)>toleranceM)))) {
                stopForHandover("GOTOF framing changed at handover");
            } else if (hs && gotoSign != motorSign(options.ridePan()==Gpf.RidePan.HS_SAME?moveOptions:moveAim)) {
                stopForHandover("GoTo opposes takeoff direction");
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
            if (!hs && pan == Pan.GOTOF && fix != null && fix != lastDeferredFix && fix != activeTargetFix) {
                lastDeferredFix = fix;
                logReference(fix, moveOptions, checkReference(fix,moveOptions), "defer until standstill", activeTargetFix);
            }
            if (!wave || pan!=Pan.IDLE) return;
        }
        if (pan == Pan.HS) {
            if (!hs || fix == null || (moveOptions.side()!=moveAim.side() && (moveOptions.ridePan()!=Gpf.RidePan.HS_SAME || moveAim.ridePan()!=Gpf.RidePan.HS_SAME))) {
                requirePanStop(!wave?"Ride window expired":fix==null?"Stale GPS":"Ride pan changed");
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
            boolean kicking=kickoffUntil>=0 && mount.time()<kickoffUntil;
            if(kickoffUntil>=0 && !kicking) {
                mount.trace.event("ltf_hs_kickoff_finished","waveWindowId",lastStartedHsWindow,
                    "packet",fix.packet(),"untilMs",kickoffUntil,"encoderCount",count,"target",target,
                    "decision",crossed?"stop":"continue");
                kickoffUntil=-1;
            }
            if (crossed && !kicking) requirePanStop("HS target crossed",count);
            sample(count,fix,target,kicking?"HS kickoff":crossed?"HS crossing":"HS progress");
            return;
        }
        if (fix == null) return;
        if (Objects.equals(failedPanFix, fix.received())) { idleReason(fix,"Waiting for a newer fix after failure",null,null); return; }
        if (mount.panMoving()) { idleReason(fix,"Pan motor still moving",null,null); return; }
        GoTo.PanSample baseline=readObservedPan();
        settledEncoder=baseline;
        int count=baseline.count();
        boolean firstGoto=firstRideGoto && wave && !hs;
        double heading = GoTo.panHeading(count, reference, setup.panCpr());
        boolean resetting=false;
        if(gotoHold!=null) {
            var action=gotoHold.evaluate(heading);
            if(action==LtfGotoHold.Action.OUTSIDE) {
                endGotoHold("takeoff outside tap and aim lines");
            } else {
                if(firstGoto) {
                    mount.trace.event("ltf_first_ride_gotof","waveWindowId",gps.windowId(),"branch",options.branch(),
                        "packet",fix.packet(),"decision","preserve existing heading","headingDeg",heading,
                        "signedGapM",rawRange(fix)*Math.toRadians(Geo.delta(bearing(fix.raw()),heading)));
                    firstRideGoto=false;
                    firstGoto=false;
                    gotoStoppedAt=-1; // Consume the usual one-time handover bypass.
                }
                if(action==LtfGotoHold.Action.HOLD) {
                    idleReason(fix,"GOTOF lead hold",rawRange(fix)*Math.toRadians(Geo.delta(bearing(fix.raw()),heading)),toleranceM);
                    return;
                }
                resetting=true;
            }
        }
        if(!hs && !firstGoto && !resumeRideGoto && holdForGotoCooldown(fix)) return;
        Gpf.AimOptions applied=resetting ? gotoHold.resetAim : gps.moveAim(options,wave);
        int rideSign = motorSign(applied);
        ReferenceCheck check = hs ? null : resetting
            ? new ReferenceCheck("forward",null,toleranceM,"beyond held aim") : checkReference(fix,applied);
        // A lead edit inside the radius changes the aim, not the raw GPS reference.
        Gpf.Fix source = !firstGoto && check!=null && "selection changed".equals(check.decision()) ? gotoReference : fix;
        // Keep the operator's saved selection intact. HS tracks this effective aim until standstill.
        GoTo.Point aim = gps.aim(source, applied);
        double bearing = bearing(aim);
        double range = rawRange(source);
        double gap = range * Math.toRadians(Geo.delta(bearing, heading));
        int goal = GoTo.panTarget(bearing, reference, setup.panCpr());
        int delta = step(goal, count);
        boolean towardRideSide = delta * rideSign > 0;
        Double gotoTolerance = check == null ? null : check.limit();
        if (firstGoto || resumeRideGoto) {
            boolean framed=Math.abs(gap)<=toleranceM;
            mount.trace.event(firstGoto?"ltf_first_ride_gotof":"ltf_resume_ride_gotof","waveWindowId",gps.windowId(),"branch",options.branch(),
                "packet",fix.packet(),"signedGapM",gap,"cooldownRemainingMs",gotoStoppedAt<0?0:
                Math.max(0,gotoCooldownMs-(mount.time()-gotoStoppedAt)),"decision",framed?"already framed":"correct");
            if (framed) {
                firstRideGoto=resumeRideGoto=false;
                acceptReference(fix,source,applied,check,"first ride target already framed");
                return;
            }
        }
        if (!firstGoto && check != null && check.hold()) {
            if (idleLogged != fix) logReference(fix,applied,check,"hold",gotoReference);
            double heldGap=rawRange(gotoReference)*Math.toRadians(Geo.delta(bearing(gps.aim(gotoReference,applied)),heading));
            idleReason(fix,"Inside GPS reference tolerance",heldGap,gotoTolerance);
            return;
        }
        long windowId=gps.windowId();
        boolean restart=windowId==lastStartedHsWindow;
        boolean kickoff=hs && !restart && kickoffMs>0;
        if (!kickoff && (delta == 0 || (hs && !towardRideSide))) {
            if (check != null && canStart(fix,wave) && options.equals(nextOptions.get()))
                acceptReference(fix,source,applied,check,"already aimed");
            idleReason(fix,delta==0?"Already aimed":"Target behind selected HS direction",gap,gotoTolerance);
            return;
        }
        if (!canStart(fix, wave)) { idleReason(fix,"Fix or wave window changed before Start",gap,null); return; }
        int commandedTarget = (count + delta) & 0xffffff;
        programmingPan = true;
        String opener=gps.windowSource();
        boolean tapOpened="SINGLE_TAP".equals(opener) || "DOUBLE_TAP".equals(opener);
        boolean tapOrRestart=restart || tapOpened;
        Speeds speeds=simulation==null?this.speeds:simulation.speeds();
        boolean rangeRate=speeds.usesRange(tapOrRestart);
        double rate=speeds.rate(tapOrRestart,range);
        Integer period=null;
        if (hs) {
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
        if (!nextOptions.latch(options,applied,wave)) { idleReason(fix,"Selection changed during preparation",gap,null); return; }
        moveOptions = applied;
        moveDuringRide = wave;
        gps.beginMove(applied.side());
        activeTargetFix=source;
        moveDecisionReceived=fix.received();
        pan = hs ? Pan.HS : Pan.GOTOF; // Mark before Start, which may move the motor even when its reply is lost.
        target = hs ? goal : commandedTarget;
        lastPanCount = count;
        lastPanMotion = mount.time();
        gotoSign = Integer.signum(delta);
        nextGotoSample = lastPanMotion + GOTO_SAMPLE_MS;
        noProgressSamples = 0;
        bestRemaining = Math.abs(delta);
        final Integer sentPeriod=period;
        long ack = mount.startAxis(1, sent -> mount.trace.event("ltf_pan_start_sent", "mode", pan.name(),
            "packet",source.packet(),"aimSourcePacket",source.packet(),"decisionPacket",fix.packet(),"selectionId",options.revision(),
            "target", target, "signedGapM", gap, "sentMs", sent, "surferRangeM",range,"encoderCount",count,"encoderReadMs",baseline.timeMs(),"headingDeg",heading,
            "waveWindowId",wave?windowId:null,"takeoffSource",wave?opener:null,
            "branch",wave?options.branch():gps.trackingStage(),"hsSpeedMode",!hs?null:rangeRate?"range-based":"fixed",
            "speedReason",!hs?null:restart?"range restart":tapOpened?"tap first HS at range":
                rangeRate?"speed takeoff first HS at range":"first HS in wave window",
            "hsSidereal",hs?rate:null,"period",sentPeriod,"baselineKmh",hs && rangeRate?speeds.baseline():null,
            "appliedMultiplier",hs?(rangeRate?speeds.multiplier():1.0):null,
            "rideSide", wave?options.rideSide():applied.side(), "useLead", applied.useLead(), "selectedUseLead", options.useLead(), "enableLeadAfterTakeoff",options.leadAfterTakeoff(), "signedLeadM", gps.signedLead(applied),
            "aimLatitude", aim.lat(), "aimLongitude", aim.lon(), "gotoToleranceM", gotoTolerance));
        if (firstGoto || resumeRideGoto) firstRideGoto=resumeRideGoto=false;
        if (resetting) gotoHold.started();
        if (hs) {
            lastStartedHsWindow=windowId;
            if (!restart) {
                if (tapOpened) tapHsStarts++;
                else speedHsStarts++;
            }
        }
        kickoffUntil=kickoff?ack+kickoffMs:-1;
        if(kickoff) mount.trace.event("ltf_hs_kickoff_started","waveWindowId",windowId,"packet",fix.packet(),
            "replyMs",ack,"untilMs",kickoffUntil,"kickoffMs",kickoffMs,"signedGapM",gap);
        mount.trace.event("ltf_pan_start_ack","mode",pan.name(),"packet",source.packet(),"decisionPacket",fix.packet(),
            "aimSourcePacket",source.packet(),"selectionId",options.revision(),"signedLeadM",gps.signedLead(applied),"replyMs",ack,
            "waveWindowId",wave?windowId:null,"takeoffSource",wave?opener:null,"branch",wave?options.branch():gps.trackingStage(),"firstHsInWindow",hs && !restart,
            "tapHsStarts",tapHsStarts,"speedHsStarts",speedHsStarts);
        if (check != null) acceptReference(fix,source,applied,check,"GoTo Start acknowledged");
    }

    private double rawRange(Gpf.Fix fix) {
        return Geo.distance(reference.pivot().lat(),reference.pivot().lon(),fix.raw().lat(),fix.raw().lon());
    }

    private ReferenceCheck checkReference(Gpf.Fix fix, Gpf.AimOptions options) {
        if (gotoReference == null) return new ReferenceCheck("initial",null,null,"acquire");
        var a=gotoReference.raw(); var b=fix.raw();
        double distance=Geo.distance(a.lat(),a.lon(),b.lat(),b.lon());
        double turn=Geo.delta(bearing(b),bearing(a));
        boolean radial=Math.abs(turn)<1e-7;
        boolean away=!radial && turn*options.side()<0;
        double limit=away?awayToleranceM:toleranceM;
        // Coordinate round-off at an exact metre boundary is below a micrometre.
        String decision=distance>limit+1e-6?"displaced":!options.sameAim(referenceOptions)?"selection changed":"hold";
        return new ReferenceCheck(radial?"radial":away?"away":"ride",distance,limit,decision);
    }

    private void logReference(Gpf.Fix fix,Gpf.AimOptions options,ReferenceCheck check,String action,Gpf.Fix aimFix) {
        GoTo.Point aim=gps.aim(aimFix,options);
        mount.trace.event("gotof_reference","packet",fix.packet(),"referencePacket",gotoReference==null?null:gotoReference.packet(),
            "displacementM",check.distance(),"displacementSide",check.side(),"gotoToleranceM",check.limit(),
            "eligibility",check.decision(),"decision",action,"aimSourcePacket",aimFix.packet(),"rideSide",options.side(),
            "selectionId",options.revision(),"signedLeadM",gps.signedLead(options),"aimLatitude",aim.lat(),"aimLongitude",aim.lon());
    }

    private void acceptReference(Gpf.Fix fix,Gpf.Fix source,Gpf.AimOptions options,ReferenceCheck check,String action) {
        logReference(fix,options,check,action,source);
        gotoReference=source;
        referenceOptions=options;
        lastDeferredFix=null;
    }

    private void clearReference(String reason) {
        if (gotoReference != null)
            mount.trace.event("gotof_reference_reset","referencePacket",gotoReference.packet(),"reason",reason);
        gotoReference=null;
        referenceOptions=null;
        lastDeferredFix=null;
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
        return active.getAsBoolean() && !gps.tapArmed(now) && fix!=null && gps.trackingFix(now) == fix && (gps.simulating() || !gps.insideMinimum())
            && gps.effectivePanWindow(now, windowMs) == expectedWave;
    }

    private void beginGotoCooldown(long confirmedAt) {
        if(gotoCooldownMs==0) return;
        gotoStoppedAt=confirmedAt;
        lastCooldownFix=null;
        mount.trace.event("gotof_cooldown_start","packet",activeTargetFix==null?null:activeTargetFix.packet(),
            "confirmedAtMs",confirmedAt,"gotoCooldownMs",gotoCooldownMs);
    }

    private boolean holdForGotoCooldown(Gpf.Fix fix) {
        if(gotoStoppedAt<0) return false;
        long elapsed=mount.time()-gotoStoppedAt;
        if(elapsed>=gotoCooldownMs) {
            mount.trace.event("gotof_cooldown_expired","packet",fix.packet(),"confirmedAtMs",gotoStoppedAt,
                "gotoCooldownMs",gotoCooldownMs,"elapsedSinceStopMs",elapsed);
            gotoStoppedAt=-1;
            lastCooldownFix=null;
            return false;
        }
        if(fix!=lastCooldownFix) {
            mount.trace.event("ltf_pan_idle","packet",fix.packet(),"reason","GOTOF cooldown",
                "wave",wave,"confirmedAtMs",gotoStoppedAt,"cooldownRemainingMs",gotoCooldownMs-elapsed);
            lastCooldownFix=fix;
        }
        return true; // Leave the reference unchanged. The next tick reads the latest fresh fix.
    }

    private void idle() {
        pan = Pan.IDLE;
        gps.finishMove();
        moveOptions = null;
        nextOptions.release();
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
            var reading=readObservedPan();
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

    private void stopForHandover(String reason) {
        resumeAfterHandoverStop=true;
        requirePanStop(reason);
    }

    private void requirePanStop(String reason) { requirePanStop(reason,null); }

    private void requirePanStop(String reason,Integer crossingCount) {
        if (pan != Pan.STOPPING) {
            if(pan==Pan.TEST) mount.trace.event("ltf_sim_hs_stop","atMs",mount.time(),"reason",reason,"stopMs",testUntil);
            stoppingGoto=pan == Pan.GOTOF;
            if (stoppingGoto) {
                clearReference(reason);
                if(gotoHold!=null && gotoHold.moving()) endGotoHold(reason);
            }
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
        if(gps.simulating()) simulation.tiltReading(null);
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
            int goal = GoTo.tiltTarget(Geo.elevation(range, pivot.elevation(), gps.targetElevation()), reference, setup.tiltCpr());
            int delta = GoTo.delta(goal, count);
            // The last uncommitted step may be smaller than the ordinary tracking tolerance.
            boolean restore=restoreLiveTilt && !gps.simulating();
            if(restore && delta==0) { restoreLiveTilt=false; return; }
            if (!restore && Math.abs(delta * 360.0 / setup.tiltCpr()) <= tiltToleranceDeg) {
                if(gps.simulating()) simulation.tiltReading(count);
                return;
            }
            if(!canStart(fix,wave)) return;
            mount.setPositionMode(2, "2", delta);
            mount.setStepPeriod(2, tiltPeriod);
            mount.setAbsoluteTarget(2, goal);
            if (!canStart(fix, wave)) return;
            tiltActive = true;
            mount.startAxis(2, sent -> mount.trace.event("ltf_tilt_start_sent", "packet", fix.packet(), "sentMs", sent));
            if(restore) restoreLiveTilt=false;
        } catch (IOException | IllegalArgumentException failure) {
            failedTiltFix = fix == null ? null : fix.received();
            tiltStop = tiltActive;
            mount.trace.event("ltf_tilt_failure", "reason", failure.toString(), "packet", fix == null ? null : fix.packet());
        }
    }
}
