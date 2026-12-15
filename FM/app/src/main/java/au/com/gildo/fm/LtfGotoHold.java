package au.com.gildo.fm;

/** One tap-distance ride. Only the LTF worker changes this state. No motor I/O. */
final class LtfGotoHold {
    enum Action { HOLD, RESET, OUTSIDE }

    final long window;
    final Gpf.AimOptions resetAim;
    private final Gpf.AimOptions before;
    private final GoTo.Point pivot;
    private final GoTo.Trace trace;
    private final double tolerance, tapBearing, takeoffBearing;
    private final long tapPacket, takeoffPacket;
    private double tapLine, aimLine, peak, lastBearing, reverseM, beyondM;
    private boolean entered, crossed, moving;
    private int cycle;
    private long peakPacket;
    private Gpf.Fix latest, logged;
    private String releaseReason;
    private String holdRule="F03";

    LtfGotoHold(long window, Gpf.AimOptions before, boolean preserve, double tolerance,
                GoTo.Point pivot, Gpf.Fix tap, Gpf.Fix takeoff, GoTo.Trace trace) {
        this.window=window;
        this.before=before;
        this.tolerance=tolerance;
        this.pivot=pivot;
        this.trace=trace;
        tapPacket=tap.packet();
        peakPacket=takeoffPacket=takeoff.packet();
        tapLine=tapBearing=bearing(tap);
        peak=lastBearing=takeoffBearing=bearing(takeoff);
        latest=takeoff;
        // The lead sign for resets belongs to the pre-takeoff side, even on S05-09/10.
        resetAim=new Gpf.AimOptions(before.side(),preserve,before.leadM(),before.revision(),
            before.leadAfterTakeoff(),before.ridePan(),before.oppositeGoto());
    }

    boolean moving() { return moving; }

    private double bearing(Gpf.Fix fix) {
        return Geo.bearing(pivot.lat(),pivot.lon(),fix.raw().lat(),fix.raw().lon());
    }

    private double forward(double to,double from) {
        return before.side()*Geo.delta(to,from);
    }

    private double metres(double degrees) {
        var pt=latest.raw();
        return Math.toRadians(degrees)*Geo.distance(pivot.lat(),pivot.lon(),pt.lat(),pt.lon());
    }

    // Measure cumulative retreat from the most advanced bearing. Range alone cannot
    // cause a crossing, trigger a correction, or turn a small wobble into a reversal.
    void observe(Gpf.Fix fix) {
        if(releaseReason!=null) return;
        boolean stationary=latest.raw().lat()==fix.raw().lat() && latest.raw().lon()==fix.raw().lon();
        latest=fix;
        if(!fix.inRange()) { releaseReason="inside minimum range"; return; }
        double next=bearing(fix);
        double step=forward(next,lastBearing);
        holdRule=Math.abs(step)<1e-7?(stationary?"F03":"F04"):step>0?"F02":null;
        if(Math.abs(step)<1e-7) return;
        lastBearing=next;
        if(forward(next,peak)>0) { peak=next; peakPacket=fix.packet(); }
        reverseM=metres(forward(peak,next));
        if(step<0 && reverseM+1e-6>=tolerance) {
            releaseReason="F05 reversal";
            // The worker logs this fix once, at the handover.
        } else if(entered && !moving) {
            updateCrossing();
        }
    }

    private void updateCrossing() {
        beyondM=metres(forward(lastBearing,aimLine));
        if(!crossed && beyondM>1e-6) {
            crossed=true;
            tapLine=aimLine;
            log("F06 virtual tap reset");
        }
    }

    String releaseReason(Gpf.AimOptions current) {
        if(!before.sameAim(current) || current.ridePan()!=before.ridePan()
                || current.oppositeGoto()!=before.oppositeGoto()) return "live framing changed";
        return releaseReason;
    }

    Action evaluate(double heading) {
        if(!entered) {
            // Check the triggering fix even if more GPS arrived while the pan stopped.
            double width=forward(heading,tapBearing);
            double progress=forward(takeoffBearing,tapBearing);
            if(width<=0 || progress<0 || progress>width) return Action.OUTSIDE;
            entered=true;
            aimLine=heading;
            log("F01 initial hold");
            updateCrossing();
        }
        boolean reset=crossed && beyondM>tolerance+1e-6;
        if(logged!=latest) log(reset?"F07 correction due":"hold");
        return reset?Action.RESET:Action.HOLD;
    }

    void started() {
        moving=true;
        log("F07 correction started");
    }

    void settled(double heading) {
        moving=false;
        cycle++;
        aimLine=heading;
        crossed=false;
        beyondM=0;
        log("F07 new aim line");
        // A fast surfer may have passed the new heading during the correction.
        updateCrossing();
    }

    void log(String decision) {
        logged=latest;
        String rule=decision.startsWith("F0")?decision.substring(0,3):decision.equals("hold")?holdRule:null;
        trace.event("ltf_gotof_hold","ruleId",rule,"waveWindowId",window,"branch",before.branch(),"decision",decision,
            "packet",latest.packet(),"receivedMs",latest.received(),"tapPacket",tapPacket,"takeoffPacket",takeoffPacket,
            "tapBearingDeg",tapBearing,"virtualTapDeg",tapLine,"aimLineDeg",entered?aimLine:null,
            "surferBearingDeg",lastBearing,"peakBearingDeg",peak,"peakPacket",peakPacket,"reversalM",reverseM,
            "beyondAimM",entered && !moving?metres(forward(lastBearing,aimLine)):null,"toleranceM",tolerance,"cycle",cycle,
            "beforeSide",before.side(),"rideSide",before.rideSide(),"preserveLead",resetAim.useLead(),
            "resetSignedLeadM",resetAim.side()*resetAim.appliedM());
    }
}
