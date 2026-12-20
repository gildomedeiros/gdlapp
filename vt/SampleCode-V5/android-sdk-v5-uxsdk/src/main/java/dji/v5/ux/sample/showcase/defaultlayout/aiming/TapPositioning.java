package dji.v5.ux.sample.showcase.defaultlayout.aiming;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.function.Consumer;

/** Executor-owned tap recognition. No callbacks or timers can submit aircraft commands. */
final class TapPositioning {
    private static final long WINDOW_MS=2000;
    private static final double LIMIT=80;
    private final ArrayDeque<LoRaInput.ReceivedTap> batch=new ArrayDeque<>();
    private LoRaInput source;
    private long generation;
    private long batchTime;
    private LoRaInput.ReceivedTap first;
    private double firstActual;
    private boolean resolved;
    private String last="";
    Consumer<Decision> listener=d->{};

    static final class Decision {
        final LoRaInput.ReceivedTap input;
        final String gesture,stage,status,reason;
        final double actual,previous,requested,target,radius;
        final long firstNumber,journeyId;
        final String routeDecision;
        final boolean cancelledRoute;
        Decision(LoRaInput.ReceivedTap input,long firstNumber,String gesture,String stage,String status,
                 String reason,double actual,double previous,double requested,ComeToMeController m,
                 ComeToMeController.AnglePlan plan) {
            this.input=input;this.firstNumber=firstNumber;this.gesture=gesture;this.stage=stage;
            this.status=status;this.reason=reason;this.actual=actual;
            this.previous=previous;this.requested=requested;
            this.target=m.angleApproach()?m.positioning.angleDegrees:Double.NaN;
            this.radius=plan==null?Double.NaN:plan.radius;
            this.journeyId=m.approaching()?m.journeyId:-1;
            this.cancelledRoute="accepted".equals(status)&&ComeToMeController.Phase.APPROACHING.name().equals(stage);
            this.routeDecision=!"accepted".equals(status)?(m.approaching()?"retained":"unchanged"):
                plan.route==null?"hold":cancelledRoute?"replaced":"planned";
        }
        void record(FullSessionLog log,long session,long cycle) {
            log.record("tap_positioning","session",session,"cycleId",cycle,"gesture",gesture,
                "deviceId",input.tap.deviceId,"bootId",input.tap.bootId,"eventNumber",input.tap.eventNumber,
                "firstEventNumber",firstNumber,"receivedAtMs",input.at,"stage",stage,"status",status,
                "reason",reason,"actualAngleDegrees",actual,"baseAngleDegrees",actual,
                "previousTargetDegrees",previous,"requestedTargetDegrees",requested,"newTargetDegrees",target,
                "requestedRadiusMetres",radius,"routeDecision",routeDecision,"journeyId",journeyId,
                "routeCancelled",cancelledRoute,"recheckRequested",status.equals("accepted"));
        }
    }

    String details(){return last;}
    boolean pending(){return first!=null;}
    void reset(){first=null;batch.clear();last="";source=null;}

    // Take a single batch per control tick. A new ride or retreat detected in
    // this same tick can still veto the entire batch, including an expiring single.
    void beginTick(LoRaInput input,ComeToMeController m,AimingSession.State state,boolean active,
                   RetreatController retreat,long now) {
        resolved=false;
        batchTime=now;
        long current=input==null?-1:input.drainTaps(batch);
        if(first!=null && (input!=source || generation!=current)) dropFirst(m,"gps_or_source_changed");
        generation=current;source=input;
        if(first==null && batch.isEmpty())return;
        if(!active) discard(m,state.name().toLowerCase(Locale.US));
        else if(!m.angleApproach()) discard(m,"diagonal_required");
        else if(m.captureRequired) discard(m,"capture_central");
        else if(m.riding || m.returning() || m.returnPending || retreat.active || retreat.cooling(now)
                || m.phase==ComeToMeController.Phase.STOPPED) discard(m,blocked(m,state,retreat,now));
    }

    void endTick(ComeToMeController m,AimingSession.State state,RetreatController retreat,long now) {
        if(!resolved && (first!=null || !batch.isEmpty())) discard(m,blocked(m,state,retreat,now));
    }

    private String blocked(ComeToMeController m,AimingSession.State state,RetreatController retreat,long now) {
        if(state!=AimingSession.State.AIMING)return state.name().toLowerCase(Locale.US);
        if(m.phase==ComeToMeController.Phase.STOPPED)return "movement_timeout";
        if(retreat.active)return "retreat";
        if(retreat.cooling(now))return "cooldown";
        if(m.riding)return "ride";
        if(m.returning() || m.returnPending)return "return";
        return "position_unavailable";
    }

    void discard(ComeToMeController m,String reason) {
        if(first!=null)dropFirst(m,reason);
        while(!batch.isEmpty())ignore(m,batch.removeFirst(),reason);
    }

    private void dropFirst(ComeToMeController m,String reason) {
        ignore(m,first,reason);
        first=null;
    }

    private void ignore(ComeToMeController m,LoRaInput.ReceivedTap e,String reason) {
        double target=m.angleApproach()?m.positioning.angleDegrees:Double.NaN;
        report(new Decision(e,e.tap.eventNumber,e.tap.gesture.name(),m.phase.name(),"ignored",reason,
            e==first?firstActual:Double.NaN,target,Double.NaN,m,null));
    }

    // A rejected proposal leaves the existing controller free to run this tick.
    boolean resolve(ComeToMeController m,AimingSession.Inputs in) {
        resolved=true;
        boolean accepted=false;
        while(!batch.isEmpty()) {
            LoRaInput.ReceivedTap e=batch.removeFirst();
            if(e.generation!=generation || e.fix==null || e.at<e.fix.time || e.at-e.fix.time>3000
                    || e.fixDevice!=e.tap.deviceId) {
                ignore(m,e,"no_matching_fresh_fix");
                continue;
            }
            if(first!=null && (first.tap.deviceId!=e.tap.deviceId || first.tap.bootId!=e.tap.bootId))
                dropFirst(m,"transmitter_changed");
            // Process arrival times in order even if a tick straddles the deadline.
            if(first!=null && e.at-first.at>WINDOW_MS) accepted|=finishSingle(m,in);
            if(first!=null && e.tap.gesture==LoRaTelemetry.Gesture.SINGLE_TAP) {
                accepted|=apply(m,in,e,first.tap.eventNumber,"PAIRED_SINGLE",firstActual,-1);
                first=null;
                continue;
            }
            double actual=m.positioning.currentAngle(in.lat,in.lon,e.fix);
            if(!Double.isFinite(actual)) {ignore(m,e,"angle_unavailable");continue;}
            if(e.tap.gesture==LoRaTelemetry.Gesture.DOUBLE_TAP) {
                // An explicit double wins immediately. No delayed reversal from a pending single.
                if(first!=null)dropFirst(m,"superseded_by_double");
                accepted|=apply(m,in,e,e.tap.eventNumber,"DOUBLE_TAP",actual,-1);
            } else {
                first=e;firstActual=actual;
                double previous=m.positioning.angleDegrees;
                report(new Decision(e,e.tap.eventNumber,"SINGLE_TAP",m.phase.name(),"pending","waiting_2s",
                    actual,previous,Double.NaN,m,null));
            }
        }
        if(first!=null && batchTime-first.at>=WINDOW_MS)accepted|=finishSingle(m,in);
        return accepted;
    }

    private boolean finishSingle(ComeToMeController m,AimingSession.Inputs in) {
        LoRaInput.ReceivedTap single=first;
        first=null;
        return apply(m,in,single,single.tap.eventNumber,"SINGLE_TAP",firstActual,1);
    }

    private boolean apply(ComeToMeController m,AimingSession.Inputs in,LoRaInput.ReceivedTap e,long firstNumber,
                          String gesture,double actual,int direction) {
        double previous=m.positioning.angleDegrees;
        double requested=actual+direction*m.positioning.positioningAngleStepDegrees;
        double target=Math.max(-LIMIT,Math.min(LIMIT,requested));
        // A first tap can pick the same angle as an ordinary S04, but its saved
        // surfer position may be old. Replan unless already against the limit.
        boolean atLimit=target!=requested && Math.abs(target-previous)<1e-6;
        String stage=m.phase.name();
        ComeToMeController.AnglePlan plan=atLimit?null:m.tryTapAngle(in,batchTime,target);
        boolean accepted=plan!=null && plan.allowed();
        String status=atLimit?"ignored":accepted?"accepted":"blocked";
        String reason=atLimit?"already_at_limit":!accepted?plan.route.reason:
                target==requested?"angle_step":"angle_limit";
        report(new Decision(e,firstNumber,gesture,stage,status,reason,actual,previous,target,m,plan));
        return accepted;
    }

    private void report(Decision d) {
        last="\nTap "+d.gesture+" · "+d.status+" · "+d.reason+" · "+d.stage;
        if(Double.isFinite(d.actual))last+=String.format(Locale.US,
            " · actual %+.1f° · target %+.1f° → %+.1f°",d.actual,d.previous,d.target);
        if(d.cancelledRoute)last+=" · old route cancelled";
        if("blocked".equals(d.status))last+=String.format(Locale.US," · requested %+.1f° · tap discarded",d.requested);
        try{listener.accept(d);}catch(RuntimeException ignored){ /* Diagnostics never control travel. */ }
    }
}
