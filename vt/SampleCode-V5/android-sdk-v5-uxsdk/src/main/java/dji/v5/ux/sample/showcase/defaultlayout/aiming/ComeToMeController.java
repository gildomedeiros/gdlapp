package dji.v5.ux.sample.showcase.defaultlayout.aiming;
import java.util.Locale;
/**
 * VT 3.0 forward/backward planner plus independent ride evidence; never calls flight APIs.
 * WAITING qualifies an approach, HOLDING latches arrival, RETURNING owns navigation yaw.
 * STOPPED latches a movement timeout until a new explicit Start or manual reposition.
 * Fresh fixes update band and ride evidence; the 100 ms loop advances qualification and commands.
 */
public final class ComeToMeController {
    public enum Phase { OFF, WAITING, APPROACHING, HOLDING, RETURNING, STOPPED }
    public Phase phase=Phase.OFF;
    public String reason="off", returnReason="none", event="none", noRideTimerEvent="none";
    public double centralLat=Double.NaN,centralLon=Double.NaN,bandLat=Double.NaN,bandLon=Double.NaN;
    public double bandBearing=Double.NaN,sideways=Double.NaN,distance=Double.NaN,centralDistance=Double.NaN;
    public double speedKmh=Double.NaN,forward=0,headingError=Double.NaN,returnHeading=Double.NaN;
    public boolean riding, insideBand, captureRequired=true;
    public long qualifiedMs,slowMs,inactiveMs,attemptElapsedMs,centralGeneration,rideRemainingMs;
    // VT 3.1: qualifySince is the last credited monotonic timer tick.
    private long qualifySince=-1,inactiveSince=-1,attemptSince=-1,lastFix=-1;
    private boolean runEnabled;
    public double returnTargetLat=Double.NaN,returnTargetLon=Double.NaN,returnTargetRemaining=Double.NaN;
    public double returnBoundaryDistance=Double.NaN;
    public boolean returnPending;
    private long pendingReturnSince=-1;
    private boolean softReturn(){return positioning!=null;}
    private double boundaryAt(AimingSession.Inputs in){
        return positioning.boundaryDistance(in.lat,in.lon,initialCentralLat,initialCentralLon);
    }
    // VT 3.1: GPS gaps count toward qualification; rides and non-GPS pauses retain their existing rules.
    public String qualificationStatus="idle", qualificationEvent="none";
    public boolean gpsPaused, hasFilmed;
    public double approachStartThreshold() {
        // VT 3.6: One configurable margin applies before and after the first filming hold.
        return settings.filmingDistance+settings.reapproachMargin;
    }
    private void resetQualification(String why) {
        qualifiedMs=0; qualifySince=-1; qualificationStatus="waiting"; qualificationEvent="reset_"+why;
    }
    private void freezeQualification(String why) {
        if(!qualificationStatus.equals("frozen_"+why)) qualificationEvent="frozen_"+why;
        qualificationStatus="frozen_"+why; qualifySince=-1;
    }
    private void advanceQualification(long now) {
        if(!runEnabled || captureRequired) return;
        if(riding) { freezeQualification("ride"); return; }
        if(qualifySince>=0 && now>=qualifySince)
            qualifiedMs=Math.min(ComeToMeSettings.QUALIFY_MS,qualifiedMs+now-qualifySince);
        qualifySince=now;
        qualificationStatus=qualifiedMs>=ComeToMeSettings.QUALIFY_MS ? "qualified" : "counting";
    }
    /** Monotonic ride expiry is independent of GPS and safety pauses. */
    public void advanceRideClock(long now) {
        if(ride.advance(now)) { riding=false; slowMs=0; speedKmh=Double.NaN; event="ride_expired"; }
        rideRemainingMs=ride.remainingMs(now);
    }
    /** No new approach without fresh GPS; the qualification clock keeps running. */
    public void pauseForGps(long now) {
        event="none"; noRideTimerEvent="none"; qualificationEvent="none"; ride.event="none";
        if(!gpsPaused) {
            ride.clearEvidence("stale_gps"); slowMs=0; speedKmh=Double.NaN;
            approachAligned=false; returnAligned=false;
        }
        advanceRideClock(now);
        gpsPaused=true; forward=right=0; advanceQualification(now);
        if(!riding && !captureRequired) qualificationStatus=qualifiedMs>=ComeToMeSettings.QUALIFY_MS
                ? "qualified_waiting_fresh_gps" : "counting_without_fresh_gps";
        expireAttempt(now);
    }

    public double approachStartLat=Double.NaN, approachStartLon=Double.NaN;
    public double approachTargetLat=Double.NaN, approachTargetLon=Double.NaN;
    public double approachHeading=Double.NaN, approachDistance=Double.NaN, approachProgress=Double.NaN;
    public double returnStartLat=Double.NaN, returnStartLon=Double.NaN, returnBearing=Double.NaN;
    public double returnDistance=Double.NaN, returnProgress=Double.NaN, returnCompletionCentralDistance=Double.NaN;
    public boolean returnAligned;
    public boolean approachAligned, speedJumpRejected;
    public long rejectedSpeedJumps;
    public final RideDetector ride=new RideDetector();
    public WaveLinePositioning positioning;
    final TapPositioning taps=new TapPositioning();
    boolean tapRoute;
    public double right,projectedSeparation=Double.NaN,alignmentError=Double.NaN;
    public String journeyKind="none";
    public double initialCentralLat=Double.NaN,initialCentralLon=Double.NaN;
    public String pathCheckStatus="not_checked",pathBlockReason="none";
    public String filmingSideStatus() {
        return positioning==null || !Double.isFinite(projectedSeparation) ? "unavailable"
            : projectedSeparation>0 ? "correct_side" : "wrong_side";
    }
    public long destinationFixTime=-1;
    public AngleRoutePlanner.Plan route;
    public int routeIndex;
    public long recoveryAttempts,lastRecoveryAt=-1,journeyId;
    public String recoveryStatus="none",lastRecoveryResult="none",lastJourneyBlock="none";
    private boolean journeyOpen;
    public java.util.function.Consumer<JourneyOutcome> outcomeListener=o->{};
    public static final class JourneyOutcome {
        public final long id,elapsedMs;public final String outcome,cause,lastBlock;
        public final double surferLat,surferLon,targetLat,targetLon;
        JourneyOutcome(ComeToMeController m,String outcome,String cause){id=m.journeyId;elapsedMs=m.attemptElapsedMs;
            this.outcome=outcome;this.cause=cause;lastBlock=m.lastJourneyBlock;
            surferLat=m.routeSurferLat;surferLon=m.routeSurferLon;targetLat=m.approachTargetLat;targetLon=m.approachTargetLon;}
    }
    private void openJourney(){journeyId++;journeyOpen=true;lastJourneyBlock="none";recoveryAttempts=0;lastRecoveryAt=-1;recoveryStatus=lastRecoveryResult="none";}
    private void finishJourney(String outcome,String cause){
        if(!journeyOpen)return;journeyOpen=false;
        try{outcomeListener.accept(new JourneyOutcome(this,outcome,cause));}catch(RuntimeException ignored){}
    }
    public void cancel(String cause){finishJourney("cancelled",cause);cancel();}
    public double routeSurferLat=Double.NaN,routeSurferLon=Double.NaN,angleErrorDegrees=Double.NaN;
    public String routeStatus="none",clockwiseFailure="none",anticlockwiseFailure="none";
    public double[] clockwiseFailureValues,anticlockwiseFailureValues;
    public int failedSegment=-1;
    public double failedClearance=Double.NaN,failedBoundary=Double.NaN,failedExcursion=Double.NaN;
    public double waypointLat(){return route==null?approachTargetLat:route.points[routeIndex][0];}
    public double waypointLon(){return route==null?approachTargetLon:route.points[routeIndex][1];}
    public boolean angleApproach(){return positioning!=null&&positioning.diagonal();}

    public boolean presetApproach() {return positioning!=null;}
    private ComeToMeSettings settings=ComeToMeSettings.defaults();

    /** Begin a new explicit session. Automatic excursions never recapture central. */
    public void start(ComeToMeSettings config,long now) {
        cancel(); positioning=null; settings=config; runEnabled=config.enabled;
        taps.reset();
        phase=runEnabled ? Phase.WAITING : Phase.OFF; reason=runEnabled ? "capture_central" : "disabled";
        inactiveSince=-1;
    }

    /** Invalidate the whole plan on Stop/control loss; no implicit flight back. */
    public void cancel() {
        taps.discard(this,"session_ended");
        finishJourney("cancelled","session_reset");
        gpsPaused=false; hasFilmed=false; qualificationStatus="idle"; qualificationEvent="none";
        phase=Phase.OFF; reason="off"; returnReason="none"; runEnabled=false; captureRequired=true;
        centralLat=centralLon=bandLat=bandLon=bandBearing=Double.NaN;
        initialCentralLat=initialCentralLon=projectedSeparation=alignmentError=Double.NaN;
        pathCheckStatus="not_checked";pathBlockReason="none";
        distance=centralDistance=sideways=headingError=returnHeading=Double.NaN;
        clearApproach(); clearReturn(); returnPending=false;pendingReturnSince=-1; speedJumpRejected=false; rejectedSpeedJumps=0;
        forward=right=0; riding=false; insideBand=false; qualifiedMs=slowMs=inactiveMs=attemptElapsedMs=0;
        qualifySince=inactiveSince=attemptSince=lastFix=-1; ride.reset(); speedKmh=Double.NaN;
    }

    /** Pauses retain the destination and attempt clock; manual intervention requires a new anchor. */
    public void pause(boolean manual,long now) {
        taps.discard(this,"paused");
        gpsPaused=false; forward=right=0; resetQualification(manual ? "manual" : "other_pause"); slowMs=0; ride.clearEvidence("pause"); speedKmh=Double.NaN;
        approachAligned=false; returnAligned=false;
        if(manual) {
            finishJourney("cancelled","pilot_intervention");
            hasFilmed=false;
            clearApproach(); clearReturn();returnPending=false;pendingReturnSince=-1;
            captureRequired=true; ride.reset(); riding=false; phase=runEnabled ? Phase.WAITING : Phase.OFF; attemptSince=-1;
            reason="manual_reposition"; inactiveSince=-1; lastFix=-1;
        }
        expireAttempt(now);
    }

    /** Do not restart an expired attempt automatically, including after a GPS pause. */
    private boolean expireAttempt(long now) {
        attemptElapsedMs=returnPending&&pendingReturnSince>=0 ? Math.max(0,now-pendingReturnSince) : attemptSince<0 ? 0 : Math.max(0,now-attemptSince);
        if((phase==Phase.APPROACHING || phase==Phase.RETURNING || returnPending) && attemptElapsedMs>=ComeToMeSettings.ATTEMPT_MS) {
            finishJourney("timed_out","movement_timeout");
            phase=Phase.STOPPED; reason="movement_timeout";returnPending=false;pendingReturnSince=-1; forward=right=0; return true;
        }
        return phase==Phase.STOPPED;
    }

    /** Freeze the lineup orientation until exit; changing aircraft heading does not rotate the band. */

    private void createBand(AimingSession.Inputs in,long now) {
        bandLat=in.target.lat; bandLon=in.target.lon;
        bandBearing=YawAimingMath.bearingToTarget(in.lat,in.lon,bandLat,bandLon);
        resetQualification("band_created"); qualifySince=now; sideways=0; insideBand=true;
    }

    /**
     * Fast detection interrupts approach and enables responsive aiming. VT 3.3 initial
     * detection cancels the no-ride timer; fixed ride expiry never authorizes return.
     * Observe even when translation is disabled or its movement timeout has latched.
     */
    private void observeSpeed(AimingSession.Fix fix,long now) {
        boolean wasRiding=ride.riding;
        if(ride.riding) return; // VT 3.3: no speed assessment while the fixed timer runs.
        ride.observe(fix,settings,now);
        riding=ride.riding; speedKmh=ride.fastSpeed; slowMs=ride.slowMs; rideRemainingMs=ride.remainingMs(now);
        speedJumpRejected=ride.rejected; rejectedSpeedJumps=ride.rejectedCount;
        event=ride.event;
        if(!runEnabled || phase==Phase.STOPPED) return;
        if(!wasRiding && riding) {
            finishJourney("cancelled","ride_detected");
            clearApproach(); freezeQualification("ride");
            if(phase!=Phase.RETURNING) { phase=Phase.WAITING; attemptSince=-1; reason="ride_detected"; }
        }
        if(event.equals("ride_started")) { inactiveSince=-1; noRideTimerEvent="cancelled_ride_detected"; }
    }

    /** Start a return once; further ride/band events cannot reset its destination or deadline. */

    private void beginReturn(String cause,AimingSession.Inputs in,long now) {
        if(phase==Phase.RETURNING || phase==Phase.STOPPED) return;
        if(softReturn()) {
            returnBoundaryDistance=boundaryAt(in);
            if(returnBoundaryDistance>=-1e-6 && returnBoundaryDistance<=settings.returnBoundaryStandOffMetres) {
                finishJourney("cancelled",cause);clearApproach();clearReturn();
                returnBoundaryDistance=boundaryAt(in);returnReason=cause;finishReturn("return_already_in_restart_zone");return;
            }
        }
        long resumedSince=returnPending?pendingReturnSince:-1;
        finishJourney("cancelled",cause);
        clearApproach(); clearReturn(); createBand(in,now); returnReason=cause; forward=right=0; inactiveSince=-1;
        noRideTimerEvent="cancelled_return_"+cause;
        // Every return starts from the current aircraft position, never from the prior excursion.
        returnStartLat=in.lat; returnStartLon=in.lon;
        returnBearing=YawAimingMath.bearingToTarget(in.lat,in.lon,centralLat,centralLon);
        returnHeading=(returnBearing+180)%360;
        returnDistance=Math.max(0,centralDistance-ComeToMeSettings.ARRIVAL_RADIUS);
        returnProgress=0;
        if(softReturn()) {
            returnBoundaryDistance=boundaryAt(in);
            double[] target;
            if(returnBoundaryDistance<0) {
                // Recovery starts outside the permitted half-plane: nearest point on stand-off line.
                double recovery=settings.returnBoundaryStandOffMetres-returnBoundaryDistance;
                target=positioning.shore.point(in.lat,in.lon,
                    positioning.shore.seaNorth*recovery,positioning.shore.seaEast*recovery);
            } else {
                double fraction=1-settings.returnBoundaryStandOffMetres/returnBoundaryDistance;
                double[] toCentral=positioning.shore.offset(initialCentralLat,initialCentralLon,in.lat,in.lon);
                target=positioning.shore.point(in.lat,in.lon,toCentral[0]*fraction,toCentral[1]*fraction);
            }
            returnTargetLat=target[0];returnTargetLon=target[1];
            returnDistance=returnTargetRemaining=YawAimingMath.distance(in.lat,in.lon,returnTargetLat,returnTargetLon);
            returnBearing=YawAimingMath.bearingToTarget(in.lat,in.lon,returnTargetLat,returnTargetLon);
            returnHeading=(returnBearing+180)%360;
            if(YawAimingMath.distance(returnTargetLat,returnTargetLon,centralLat,centralLon)>=settings.excursionStop()) {
                returnPending=true;pendingReturnSince=resumedSince>=0?resumedSince:now;
                phase=Phase.WAITING;reason="return_target_excursion_limit";event=reason;return;
            }
        }
        returnPending=false;pendingReturnSince=-1;
        if(returnDistance==0) {
            finishReturn("already_near_central");
        } else { phase=Phase.RETURNING; reason=cause; attemptSince=resumedSince>=0?resumedSince:now; }

    }

    /**
     * Called only with validated inputs and confirmed control. Alignment is checked independently
     * of the yaw controller; zero yaw is never evidence that forward movement is permitted.
     */
    public void update_state_machine(AimingSession.Inputs in,long now,double dt) {
        update_state_machine(in,now,dt,in.target!=null && now>=in.target.time && now-in.target.time<=3000);
    }
    // Only existing navigation may run with old surfer GPS. All aircraft checks stay active.
    public void update_state_machine(AimingSession.Inputs in,long now,double dt,boolean freshSurfer) {
        update_state_machine(in,now,dt,freshSurfer,false);
    }
    public void update_state_machine(AimingSession.Inputs in,long now,double dt,boolean freshSurfer,boolean retreatBlocked) {
        if(!freshSurfer && !approaching() && !returning()) { pauseForGps(now); return; }
        qualificationEvent="none";
        if(gpsPaused) { gpsPaused=false; qualificationEvent="resumed_fresh_gps"; }
        event="none"; noRideTimerEvent="none"; speedJumpRejected=false; forward=right=0;
        pathCheckStatus="not_checked";pathBlockReason="none";
        ride.event="none"; ride.newPacket=false; ride.rejected=false;
        advanceRideClock(now);
        boolean timedOut=expireAttempt(now); // Observation may continue; an expired move cannot be revived by a fast detection.
        if(in.target==null) return;
        boolean newFix=freshSurfer && in.target.time!=lastFix;
        long oldFix=lastFix;
        if(newFix) {
            if(!event.equals("ride_expired")) observeSpeed(in.target,now);
            lastFix=in.target.time;
        }
        if(!runEnabled) return;
        if(captureRequired) {
            if(!in.steadyHover()) { reason="waiting_for_hover"; return; }
            centralLat=in.lat; centralLon=in.lon; centralGeneration++; captureRequired=false;
            if(!Double.isFinite(initialCentralLat)) {initialCentralLat=in.lat;initialCentralLon=in.lon;}
            createBand(in,now); inactiveSince=-1; event="central_captured"; reason="lineup_qualification";
        }
        distance=YawAimingMath.distance(in.lat,in.lon,in.target.lat,in.target.lon);
        centralDistance=YawAimingMath.distance(in.lat,in.lon,centralLat,centralLon);
        if(positioning!=null) {
            if(angleApproach()){projectedSeparation=alignmentError=Double.NaN;}
            else {double[] measures=positioning.measures(in);projectedSeparation=measures[0];alignmentError=measures[1];}
        }
        inactiveMs=inactiveSince<0 ? 0 : Math.max(0,now-inactiveSince);
        if(timedOut) return;
        if(newFix) {
            if(oldFix>=0 && lastFix<oldFix) resetQualification("clock_reset");

            double north=Math.toRadians(in.target.lat-bandLat)*6371000;
            double east=Math.toRadians(YawAimingMath.shortestHeadingError(in.target.lon,bandLon))
                    *6371000*Math.cos(Math.toRadians(bandLat));
            sideways=east*Math.cos(Math.toRadians(bandBearing))-north*Math.sin(Math.toRadians(bandBearing));
            insideBand=Math.abs(sideways)<=settings.lineupWidth/2;
            if(!insideBand) {
                createBand(in,now);
                if(phase!=Phase.RETURNING && phase!=Phase.APPROACHING) { phase=Phase.WAITING; reason="band_exit"; attemptSince=-1; }
                if(event.equals("none")) event="band_recreated";
            }
            if(riding) freezeQualification("ride");
            // VT 3.2: Ride end only releases the ride gate. It neither returns to central
            // nor recreates the band; ordinary distance/GPS/control gates decide the next approach.
        }
        advanceQualification(now);
        // Retreat/cooldown suppress new navigation without suppressing fresh ride evidence.
        if(retreatBlocked) {
            if(returning())replaceApproachForRetreat();
            reason="retreat_or_cooldown";return;
        }
        if(!ride.confirmed && (returnPending || inactiveSince>=0 && now-inactiveSince>=settings.inactivityMs)) {
            beginReturn("no_ride_timeout",in,now);
            if(!returning())return; // Keep completion/blocked restart neutral for this tick.
        }
        inactiveMs=inactiveSince<0 ? 0 : Math.max(0,now-inactiveSince);
        if(phase==Phase.RETURNING) {
            if(softReturn()) {
                returnBoundaryDistance=boundaryAt(in);
                returnTargetRemaining=YawAimingMath.distance(in.lat,in.lon,returnTargetLat,returnTargetLon);
                returnProgress=returnDistance-returnTargetRemaining;
                if(!returnLegAllowed(in)) {reason="return_boundary_or_excursion_blocked";event=reason;return;}
            } else returnProgress=projectedReturnProgress(in);
            headingError=YawAimingMath.shortestHeadingError(returnHeading,in.heading);
            // VT 3.2: Release navigation ownership before the sub-metre crawl.
            if(returnDistance-returnProgress<=ComeToMeSettings.COMPLETION_TOLERANCE && (!softReturn()||boundaryAt(in)>=-1e-6)) {
                finishReturn(returnProgress>=returnDistance ? "return_travel_completed" : "return_arrival_tolerance"); return;
            }
            // Keep the transition neutral. Align once, then hold this saved heading during travel.
            if(now==attemptSince) { reason="return_alignment"; return; }
            if(!returnAligned) {
                if(!aligned(headingError)) { reason="return_alignment"; return; }
                returnAligned=true;
            }
            reason="moving_backward";
            if(softReturn()) {
                double[] v=positioning.velocity(in,returnTargetLat,returnTargetLon,arrivalSpeed(returnTargetRemaining));
                if(!boundaryMotionAllowed(in,v[0],v[1])) {reason="return_central_boundary";return;}
                forward=v[0];right=v[1];reason="moving_to_restart_target";
            } else forward=-arrivalSpeed(returnDistance-returnProgress);
            return;
        }

        headingError=YawAimingMath.shortestHeadingError(
                YawAimingMath.bearingToTarget(in.lat,in.lon,in.target.lat,in.target.lon),in.heading);
        if(riding) { reason="ride_detected"; return; }
        if(positioning!=null) { updatePreset(in,now,freshSurfer);return; }
        // VT 3.1: A holding tripod may re-approach only beyond the configurable margin.
        // Keep the no-ride timer running; small distance changes never seize yaw ownership.
        if((phase==Phase.WAITING || (phase==Phase.HOLDING && !reason.equals("excursion_limit")))
                && qualifiedMs>=ComeToMeSettings.QUALIFY_MS) {
            // VT 3.6: Ignore sub-micrometre geodesic rounding at the shared boundary.
            if(distance<=approachStartThreshold()+0.000001) {
                if(!hasFilmed) enterFilmingHold(now);
                else { phase=Phase.HOLDING; reason="within_reapproach_margin"; }
                return;
            }
            openJourney();phase=Phase.APPROACHING; attemptSince=now;
            approachStartLat=in.lat; approachStartLon=in.lon;
            approachTargetLat=in.target.lat; approachTargetLon=in.target.lon;
            approachHeading=YawAimingMath.bearingToTarget(in.lat,in.lon,in.target.lat,in.target.lon);
            approachDistance=distance-settings.filmingDistance;
            approachProgress=0; approachAligned=false;
        }
        if(phase!=Phase.APPROACHING) return;
        // Progress is net displacement along the frozen heading, never accumulated GPS steps.
        approachProgress=projectedProgress(in);
        headingError=YawAimingMath.shortestHeadingError(approachHeading,in.heading);
        // VT 3.2: Saved projected travel, not live surfer distance, defines arrival.
        if(approachDistance-approachProgress<=ComeToMeSettings.COMPLETION_TOLERANCE) {
            enterFilmingHold(now);
            if(approachProgress<approachDistance) reason="approach_arrival_tolerance";
            return;
        }
        // VT 3.2: Stop 1 m inside the hard 250 m boundary instead of crawling toward it.
        if(centralDistance>=settings.excursionStop()) {
            finishJourney("cancelled","excursion_limit");phase=Phase.HOLDING; reason="excursion_limit"; attemptSince=-1; return;
        }
        // Align once (and again after a safety pause); heading corrections continue during travel.
        if(!approachAligned) {
            if(!aligned(headingError)) { reason="approach_alignment"; return; }
            approachAligned=true;
        }
        reason="moving_forward";
        double remaining=Math.min(approachDistance-approachProgress,
                settings.maxExcursionMetres-centralDistance);
        forward=arrivalSpeed(remaining);
    }


    private void updatePreset(AimingSession.Inputs in,long now,boolean freshSurfer) {
        if(angleApproach()){updateAngle(in,now,freshSurfer);return;}
        double[] measures=positioning.measures(in);projectedSeparation=measures[0];alignmentError=measures[1];
        if(!approaching()) {
            if(phase!=Phase.WAITING&&phase!=Phase.HOLDING)return;
            if(!freshSurfer) {reason="waiting_fresh_planning_fix";return;}
            if(projectedSeparation<=0) {reason="wrong_filming_side_hold";return;}
            boolean close=projectedSeparation>approachStartThreshold()+.000001;
            boolean align=Math.abs(alignmentError)>positioning.tolerance;
            if(!close&&!align) {if(!hasFilmed)enterFilmingHold(now);else {phase=Phase.HOLDING;reason="within_projected_margin";}return;}
            double separation=close?settings.filmingDistance:projectedSeparation;
            double[] target=positioning.destination(in,separation);
            pathBlockReason=positioning.pathBlockReason(in,target[0],target[1],centralLat,centralLon);
            pathCheckStatus=pathBlockReason.equals("none")?"allowed":"blocked";
            if(!pathBlockReason.equals("none")) {reason="alignment_path_or_destination_blocked";return;}
            approachStartLat=in.lat;approachStartLon=in.lon;approachTargetLat=target[0];approachTargetLon=target[1];
            approachHeading=YawAimingMath.bearingToTarget(in.lat,in.lon,target[0],target[1]);
            approachDistance=YawAimingMath.distance(in.lat,in.lon,target[0],target[1]);approachProgress=0;
            destinationFixTime=in.target.time;journeyKind=close?"projected_reapproach":"alignment_only_preserve_projection";
            openJourney();approachAligned=true;phase=Phase.APPROACHING;attemptSince=now;event="fixed_destination_planned";
            reason=journeyKind;return; // Neutral transition; yaw continues aiming at the surfer.
        }
        double remaining=YawAimingMath.distance(in.lat,in.lon,approachTargetLat,approachTargetLon);
        approachProgress=approachDistance-remaining;
        if(remaining<=ComeToMeSettings.COMPLETION_TOLERANCE) {enterFilmingHold(now);reason="fixed_destination_arrived";return;}
        if(centralDistance>=settings.excursionStop()) {finishJourney("cancelled","excursion_limit");phase=Phase.HOLDING;reason="excursion_limit";attemptSince=-1;return;}
        double[] v=positioning.velocity(in,approachTargetLat,approachTargetLon,arrivalSpeed(Math.min(remaining,settings.maxExcursionMetres-centralDistance)));
        forward=v[0];right=v[1];reason="moving_to_fixed_destination_aiming_surfer";
    }
    private boolean angleLegAllowed(AimingSession.Inputs in) {
        AngleRoutePlanner.Check c=route!=null&&route.escapeFirst&&routeIndex==0?
            AngleRoutePlanner.escapeCheck(positioning,in.lat,in.lon,waypointLat(),waypointLon(),routeSurferLat,routeSurferLon,initialCentralLat,initialCentralLon,centralLat,centralLon):
            AngleRoutePlanner.check(positioning,in.lat,in.lon,waypointLat(),waypointLon(),
            routeSurferLat,routeSurferLon,initialCentralLat,initialCentralLon,centralLat,centralLon);
        if(!c.reason.equals("none")){pathCheckStatus="blocked";pathBlockReason=c.reason;lastJourneyBlock=c.reason;failedSegment=routeIndex;
            failedClearance=c.clearance;failedBoundary=c.boundary;failedExcursion=c.excursion;return false;}
        pathCheckStatus="allowed";pathBlockReason="none";return true;
    }
    // A candidate owns its snapshot and diagnostics until accepted. A failed tap
    // must not change the active journey, its original deadline or its waypoint.
    static final class AnglePlan {
        final double radius;
        final double[] target;
        final AngleRoutePlanner.Plan route;
        final String kind;
        AnglePlan(double radius,double[] target,AngleRoutePlanner.Plan route,String kind) {
            this.radius=radius;this.target=target;this.route=route;this.kind=kind;
        }
        boolean allowed(){return route==null || "none".equals(route.reason);}
    }

    private boolean withinTolerance(WaveLinePositioning preset,double error) {
        return distance<=approachStartThreshold()+1e-6 && Math.abs(error)<=preset.angleTolerance+1e-6;
    }

    private AnglePlan planAngle(AimingSession.Inputs in,WaveLinePositioning preset,boolean tap) {
        boolean close=distance>approachStartThreshold()+1e-6;
        // Retreat has priority below clearance. In the planning gap, validate
        // both the outward escape and the tail to the filming radius in one pass.
        boolean gap=tap && distance>=preset.clearance() && distance+1e-6<preset.planningClearance();
        double radius=close||gap?settings.filmingDistance:distance;
        double[] target=preset.destination(in,radius);
        AngleRoutePlanner.Plan candidate=AngleRoutePlanner.recover(preset,in,target,in.target.lat,in.target.lon,
                in.target.time,initialCentralLat,initialCentralLon,centralLat,centralLon);
        return new AnglePlan(radius,target,candidate,gap?"tap_outward_to_filming_distance":
                close?"direct_distance_reapproach":"angle_alignment_preserve_direct_distance");
    }

    AnglePlan tryTapAngle(AimingSession.Inputs in,long now,double target) {
        WaveLinePositioning candidate=positioning.withAngle(target);
        double error=candidate.angleError(in);
        AnglePlan plan=withinTolerance(candidate,error)
                ?new AnglePlan(distance,null,null,"within_distance_and_angle_tolerance")
                :planAngle(in,candidate,true);
        if(!plan.allowed())return plan;
        long started=approaching()?attemptSince:-1;
        finishJourney("cancelled","tap_reposition");
        clearApproach();
        forward=right=0;
        positioning=candidate;
        angleErrorDegrees=error;
        if(plan.route==null){
            enterFilmingHold(now);
            reason=plan.kind;
        }else{
            tapRoute=true;
            installAnglePlan(in,plan,started>=0?started:now);
        }
        return plan;
    }

    private void installAnglePlan(AimingSession.Inputs in,AnglePlan plan,long started) {
        AngleRoutePlanner.Plan p=plan.route;
        clockwiseFailure=p.clockwiseFailure;anticlockwiseFailure=p.anticlockwiseFailure;
        clockwiseFailureValues=p.clockwiseFailureValues;anticlockwiseFailureValues=p.anticlockwiseFailureValues;
        failedSegment=p.failedSegment;failedClearance=p.failedClearance;failedBoundary=p.failedBoundary;failedExcursion=p.failedExcursion;
        pathCheckStatus=plan.allowed()?"allowed":"blocked";pathBlockReason=p.reason;
        if(!plan.allowed()){reason=p.reason;routeStatus="blocked";return;}
        route=p;routeIndex=0;routeSurferLat=in.target.lat;routeSurferLon=in.target.lon;
        approachStartLat=in.lat;approachStartLon=in.lon;approachTargetLat=plan.target[0];approachTargetLon=plan.target[1];
        approachHeading=YawAimingMath.bearingToTarget(in.lat,in.lon,approachTargetLat,approachTargetLon);
        approachDistance=p.length;approachProgress=0;destinationFixTime=in.target.time;
        journeyKind=plan.kind;
        openJourney();routeStatus="planned";approachAligned=true;phase=Phase.APPROACHING;
        attemptSince=started;
        event="fixed_route_planned";reason=journeyKind;
    }

    private void updateAngle(AimingSession.Inputs in,long now,boolean freshSurfer) {
        projectedSeparation=Double.NaN;alignmentError=Double.NaN;
        // Retreat, return, timeout and ride checks have already run this cycle.
        if(freshSurfer && distance>=1e-6 && centralDistance<settings.excursionStop()
                && taps.resolve(this,in))return;
        angleErrorDegrees=positioning.angleError(in);
        if(!approaching()) {
            if(phase!=Phase.WAITING&&phase!=Phase.HOLDING)return;
            if(!freshSurfer){reason="waiting_fresh_planning_fix";return;}
            if(distance<1e-6){reason="coincident_position_hold";return;}
            if(withinTolerance(positioning,angleErrorDegrees)){
                tapRoute=false;
                attemptSince=-1;
                if(!hasFilmed)enterFilmingHold(now);else {phase=Phase.HOLDING;reason="within_distance_and_angle_tolerance";}return;}
            installAnglePlan(in,planAngle(in,positioning,false),now);
            return;
        }
        double remaining=YawAimingMath.distance(in.lat,in.lon,waypointLat(),waypointLon());
        if(remaining<=ComeToMeSettings.COMPLETION_TOLERANCE && boundaryAt(in)>=-1e-6 && angleLegAllowed(in)){
            if(routeIndex==route.points.length-1){routeStatus="arrived";enterFilmingHold(now);reason="fixed_destination_arrived";return;}
            routeIndex++;routeStatus="waypoint_transition";reason="waypoint_transition";return;
        }
        if(centralDistance>=settings.excursionStop()){finishJourney("cancelled","excursion_limit");phase=Phase.HOLDING;reason="excursion_limit";routeStatus="blocked";attemptSince=-1;return;}
        if(!angleLegAllowed(in)){
            reason=pathBlockReason;routeStatus="blocked";
            if(lastRecoveryAt<0||now-lastRecoveryAt>=1000){
                lastRecoveryAt=now;recoveryAttempts++;
                AngleRoutePlanner.Plan replacement=AngleRoutePlanner.recover(positioning,in,
                    new double[]{approachTargetLat,approachTargetLon},routeSurferLat,routeSurferLon,destinationFixTime,
                    initialCentralLat,initialCentralLon,centralLat,centralLon);
                clockwiseFailure=replacement.clockwiseFailure;anticlockwiseFailure=replacement.anticlockwiseFailure;
                clockwiseFailureValues=replacement.clockwiseFailureValues;anticlockwiseFailureValues=replacement.anticlockwiseFailureValues;
                if(replacement.reason.equals("none")){
                    route=replacement;routeIndex=0;approachDistance=replacement.length;approachProgress=0;
                    routeStatus="replanned";recoveryStatus=replacement.escapeFirst?"outward_escape_planned":"route_replanned";
                    reason=recoveryStatus;event="fixed_route_replanned";pathCheckStatus="allowed";pathBlockReason="none";
                }else{
                    recoveryStatus=replacement.reason;reason=replacement.reason;pathBlockReason=replacement.reason;
                    failedSegment=replacement.failedSegment;failedClearance=replacement.failedClearance;
                    failedBoundary=replacement.failedBoundary;failedExcursion=replacement.failedExcursion;
                }
                lastRecoveryResult=recoveryStatus;
            }
            return; // Stop before executing any replacement; preserve the original attempt clock.
        }
        double total=remaining;for(int i=routeIndex+1;i<route.points.length;i++)total+=YawAimingMath.distance(route.points[i-1][0],route.points[i-1][1],route.points[i][0],route.points[i][1]);
        approachProgress=approachDistance-total;routeStatus="traveling";
        double[] v=positioning.velocity(in,waypointLat(),waypointLon(),arrivalSpeed(Math.min(remaining,settings.maxExcursionMetres-centralDistance)));
        // No positioning reserve/horizon: veto a shoreward command if already on the boundary line.
        double normal=v[0]*(Math.cos(Math.toRadians(in.heading))*positioning.shore.seaNorth+Math.sin(Math.toRadians(in.heading))*positioning.shore.seaEast)
            +v[1]*(-Math.sin(Math.toRadians(in.heading))*positioning.shore.seaNorth+Math.cos(Math.toRadians(in.heading))*positioning.shore.seaEast);
        if(positioning.boundaryDistance(in.lat,in.lon,initialCentralLat,initialCentralLon)<=0&&normal< -1e-6){reason="route_central_boundary";return;}
        recoveryStatus="none";failedSegment=-1;failedClearance=failedBoundary=failedExcursion=Double.NaN;
        forward=v[0];right=v[1];reason="moving_saved_route_aiming_surfer";
    }
    /** Record arrival once. Subsequent band exits and arrivals cannot erase an active countdown. */

    private void enterFilmingHold(long now) {
        tapRoute=false;
        finishJourney("arrived","fixed_destination_arrived");
        hasFilmed=true;
        phase=Phase.HOLDING; reason="filming_distance_reached"; attemptSince=-1; forward=right=0;
        if(inactiveSince<0) { inactiveSince=now; noRideTimerEvent="started_filming_hold"; }
    }

    private void clearApproach() {
        tapRoute=false;
        route=null;routeIndex=0;routeStatus="none";routeSurferLat=routeSurferLon=angleErrorDegrees=Double.NaN;
        clockwiseFailure=anticlockwiseFailure="none";clockwiseFailureValues=anticlockwiseFailureValues=null;failedSegment=-1;failedClearance=failedBoundary=failedExcursion=Double.NaN;
        approachTargetLat=approachTargetLon=Double.NaN;
        approachStartLat=approachStartLon=approachHeading=approachDistance=approachProgress=Double.NaN;
        approachAligned=false;right=0;journeyKind="none";destinationFixTime=-1;
    }

    /** Local north/east projection from the saved drone origin; lateral travel contributes zero. */
    private double projectedProgress(AimingSession.Inputs in) {
        double north=Math.toRadians(in.lat-approachStartLat)*6371000;
        double east=Math.toRadians(YawAimingMath.shortestHeadingError(in.lon,approachStartLon))
                *6371000*Math.cos(Math.toRadians(approachStartLat));
        return north*Math.cos(Math.toRadians(approachHeading))+east*Math.sin(Math.toRadians(approachHeading));
    }

    /** Signed progress toward central along the frozen return bearing; sideways drift is excluded. */
    private double projectedReturnProgress(AimingSession.Inputs in) {
        double north=Math.toRadians(in.lat-returnStartLat)*6371000;
        double east=Math.toRadians(YawAimingMath.shortestHeadingError(in.lon,returnStartLon))
                *6371000*Math.cos(Math.toRadians(returnStartLat));
        return north*Math.cos(Math.toRadians(returnBearing))+east*Math.sin(Math.toRadians(returnBearing));
    }

    /** Latch travel completion and preserve its actual GPS miss distance for later analysis. */
    private void finishReturn(String completion) {
        phase=Phase.WAITING; reason=completion; event=completion; forward=right=0;
        attemptSince=-1; inactiveSince=-1; returnAligned=false;returnPending=false;pendingReturnSince=-1;
        returnCompletionCentralDistance=centralDistance;
    }

    private void clearReturn() {
        returnStartLat=returnStartLon=returnBearing=returnHeading=returnDistance=returnProgress=Double.NaN;
        returnCompletionCentralDistance=Double.NaN; returnAligned=false;
        returnTargetLat=returnTargetLon=returnTargetRemaining=returnBoundaryDistance=Double.NaN;
    }

    // VT 3.5: Cancel only the approach, preserving central, ride and no-ride bookkeeping.
    public void replaceApproachForRetreat() {
        if(returning()) {returnPending=true;pendingReturnSince=attemptSince;event="return_interrupted_retreat";}
        finishJourney("cancelled","retreat");
        clearApproach();attemptSince=-1;forward=right=0;
        phase=Phase.WAITING;reason="retreat";
    }
    public boolean approaching() { return phase==Phase.APPROACHING; }
    public boolean noRideTimerActive() { return inactiveSince>=0; }
    private static boolean aligned(double error) { return Double.isFinite(error)&&Math.abs(error)<=YawAimingMath.ALIGNMENT_DEGREES; }

    // Both command generation and the last pre-submission check use this slope.
    double arrivalSpeedPerMetre() {
        return tapRoute && approaching() && angleApproach()
                ?positioning.tapArrivalSpeedPerMetre:ComeToMeSettings.ARRIVAL_SPEED_PER_METRE;
    }

    private double arrivalSpeed(double remaining) {
        double desired=Math.min(settings.maxMovementSpeed,
                Math.max(0,remaining)*arrivalSpeedPerMetre());
        // VT 3.2: Retain the existing speed profile; callers now finish within 1 m, before the final crawl.
        desired=Math.min(settings.maxMovementSpeed,Math.max(0.05,desired));
        return desired; // VT 3.6: Remove the software acceleration ramp, retain arrival braking.
    }

    /** Revalidate translation against the last snapshot immediately before SDK submission. */
    public boolean permits(AimingSession.Inputs in,long now,double requested) {
        if(requested==0) return true;
        if(returning()&&softReturn())return permits(in,now,requested,0);
        // VT 3.6: Enforce the configured approach/return cap independently of retreat speed.
        if(!Double.isFinite(requested) || Math.abs(requested)>settings.maxMovementSpeed) return false;
        if(!runEnabled || captureRequired || in.validate(now,approaching() || returning())!=null || expireAttempt(now)) return false;
        // A newly arrived fix must pass the band/ride update before authorizing another movement.
        if(in.target.time!=lastFix) return false;
        double central=YawAimingMath.distance(in.lat,in.lon,centralLat,centralLon);
        if(requested>0) {
            return approaching() && approachAligned && !riding
                    && central<settings.excursionStop()
                    && approachDistance-projectedProgress(in)>ComeToMeSettings.COMPLETION_TOLERANCE;
        }
        // VT 3.2: Submission must use the same arrival boundary as the planner.
        return returning() && returnAligned && returnDistance-projectedReturnProgress(in)>ComeToMeSettings.COMPLETION_TOLERANCE;
    }

    private boolean boundaryMotionAllowed(AimingSession.Inputs in,double f,double r) {
        double distance=boundaryAt(in);
        if(distance>1e-6)return true;
        double h=Math.toRadians(in.heading);
        double normal=f*(Math.cos(h)*positioning.shore.seaNorth+Math.sin(h)*positioning.shore.seaEast)
            +r*(-Math.sin(h)*positioning.shore.seaNorth+Math.cos(h)*positioning.shore.seaEast);
        return Double.isFinite(normal)&&(distance< -1e-6?normal>0:normal>=-1e-6);
    }
    private boolean returnLegAllowed(AimingSession.Inputs in) {
        return AngleRoutePlanner.boundaryLegAllowed(boundaryAt(in),
            positioning.boundaryDistance(returnTargetLat,returnTargetLon,initialCentralLat,initialCentralLon))
            && YawAimingMath.distance(in.lat,in.lon,centralLat,centralLon)<settings.excursionStop()
            && YawAimingMath.distance(returnTargetLat,returnTargetLon,centralLat,centralLon)<settings.excursionStop();
    }
    public boolean permits(AimingSession.Inputs in,long now,double requestedForward,double requestedRight) {
        if(requestedForward==0&&requestedRight==0)return true;
        if(returning()&&softReturn()) {
            double speed=Math.hypot(requestedForward,requestedRight);
            if(!Double.isFinite(speed)||speed>settings.maxMovementSpeed+.000001||!runEnabled||captureRequired||!returnAligned||
                    in.validate(now,true)!=null||expireAttempt(now)||in.target.time!=lastFix||!returnLegAllowed(in))return false;
            double remaining=YawAimingMath.distance(in.lat,in.lon,returnTargetLat,returnTargetLon);
            if(remaining<=ComeToMeSettings.COMPLETION_TOLERANCE && boundaryAt(in)>=-1e-6)return false;
            double[] v=positioning.velocity(in,returnTargetLat,returnTargetLon,arrivalSpeed(remaining));
            return boundaryMotionAllowed(in,requestedForward,requestedRight)&&Math.abs(requestedForward-v[0])<.01&&Math.abs(requestedRight-v[1])<.01;
        }
        if(!presetApproach()||returning())return requestedRight==0&&permits(in,now,requestedForward);
        double speed=Math.hypot(requestedForward,requestedRight);
        if(!Double.isFinite(speed)||speed>settings.maxMovementSpeed+.000001||!runEnabled||captureRequired||!approaching()||riding||
                in.validate(now,true)!=null||expireAttempt(now)||in.target.time!=lastFix)return false;
        double central=YawAimingMath.distance(in.lat,in.lon,centralLat,centralLon);
        double remaining=YawAimingMath.distance(in.lat,in.lon,waypointLat(),waypointLon());
        if(angleApproach()&&(route==null||!angleLegAllowed(in)))return false;
        if(angleApproach()&&positioning.boundaryDistance(in.lat,in.lon,initialCentralLat,initialCentralLon)<=0){
            double h=Math.toRadians(in.heading);
            double normal=requestedForward*(Math.cos(h)*positioning.shore.seaNorth+Math.sin(h)*positioning.shore.seaEast)
                +requestedRight*(-Math.sin(h)*positioning.shore.seaNorth+Math.cos(h)*positioning.shore.seaEast);
            if(normal< -1e-6)return false;
        }
        if(central>=settings.excursionStop()||(remaining<=ComeToMeSettings.COMPLETION_TOLERANCE && (!angleApproach()||boundaryAt(in)>=-1e-6)))return false;
        double[] v=positioning.velocity(in,waypointLat(),waypointLon(),arrivalSpeed(Math.min(remaining,settings.maxExcursionMetres-central)));
        // A changed heading/position must not rotate an already calculated body command toward another point.
        return (!angleApproach()||boundaryMotionAllowed(in,requestedForward,requestedRight))&&Math.abs(v[0]-requestedForward)<=.01&&Math.abs(v[1]-requestedRight)<=.01;
    }
    public ComeToMeSettings settings() { return settings; }
    public boolean returning() { return phase==Phase.RETURNING; }
    public String summary() {
        if(!runEnabled) return "Come to me: OFF";
        if(angleApproach())return String.format(Locale.US,"Come to me angle %.1f° · %s · %s\nDirect horizontal %.1f m (filming %.1f m; approach > %.1f m) · angle error %.1f° (tolerance %.1f°)\nRoute %s / %s · waypoint %d/%d · excursion %.1f/%.1f m",
            positioning.angleDegrees,phase,reason.replace('_',' '),distance,settings.filmingDistance,approachStartThreshold(),angleErrorDegrees,positioning.angleTolerance,
            route==null?"none":route.kind,routeStatus,route==null?0:routeIndex+1,route==null?0:route.points.length,centralDistance,settings.maxExcursionMetres);
        if(positioning!=null)return String.format(Locale.US,
            "Come to me %s · %s · %s\nProjected %s separation %.1f m (setting %.1f m; start > %.1f m) · Come-to-me %s alignment error %.1f m\nDirect horizontal surfer distance %.1f m · central %.1f m · fixed destination remaining %.1f m\nRide %d/%d s · no ride %d/%d s",
            positioning.mode,phase,reason.replace('_',' '),positioning.mode.equals("front")?"shoreward":"alongshore",
            projectedSeparation,settings.filmingDistance,approachStartThreshold(),positioning.mode.equals("front")?"alongshore":"shore-normal",
            alignmentError,distance,centralDistance,approachDistance-approachProgress,rideRemainingMs/1000,settings.rideDurationMs/1000,inactiveMs/1000,settings.inactivityMs/1000);
        return (gpsPaused ? "GPS stale · movement paused · " : "")+String.format(Locale.US,"Come to me: %s · %s · surfer %.0f m / target %.0f m · central %.0f m",
                phase,reason.replace('_',' '),distance,settings.filmingDistance,centralDistance)
                +" · lineup "+qualifiedMs/1000+"/"+ComeToMeSettings.QUALIFY_MS/1000+"s · "+qualificationStatus.replace('_',' ')+" · ride remaining "+rideRemainingMs/1000+"/"+settings.rideDurationMs/1000
                +"s · no ride "+inactiveMs/60000+"/"+settings.inactivityMs/60000+"min"
                +" · progress "+String.format(Locale.US,"%.1f/%.1f m",returning() ? returnProgress : approachProgress,returning() ? returnDistance : approachDistance)
                +" · no-ride timer "+(noRideTimerActive() ? "running" : "inactive")
                +" · re-approach > "+String.format(Locale.US,"%.0f m",settings.filmingDistance+settings.reapproachMargin)
                +" · attempt "+attemptElapsedMs/1000+"/300s";
    }
    public String details() {
        return String.format(Locale.US,"%s%nLineup %.0f m: %d/%d s · speed %.1f km/h · riding %s%nRide remaining %d/%d s · no ride %d/%d s · attempt %d/300 s",
                summary(),settings.lineupWidth,qualifiedMs/1000,ComeToMeSettings.QUALIFY_MS/1000,speedKmh,riding,rideRemainingMs/1000,settings.rideDurationMs/1000,
                inactiveMs/1000,settings.inactivityMs/1000,attemptElapsedMs/1000)
                +"\nRide policy: fixed duration; initial detection accepted immediately"
                +String.format(Locale.US,"%nReturn progress %.1f/%.1f m; completion distance to central %.1f m",
                        returnProgress,returnDistance,returnCompletionCentralDistance)
                +taps.details();
    }
}
