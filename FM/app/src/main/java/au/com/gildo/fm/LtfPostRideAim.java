package au.com.gildo.fm;

/** One optional alignment check per S06. Only the tracking worker changes state.
 * This hold has no ownership of the pan motor, ride deadline or ordinary bursts. */
final class LtfPostRideAim {
    static final String TRIGGER="post_ride_aim";
    private final GoTo.Trace log;
    private final long holdMs;
    private final double tolerance;
    private String step;
    private long entered, deadline, settledSince=-1;
    private LtfBurstPolicy.Burst test;
    private volatile long until=-1;

    LtfPostRideAim(GoTo.Trace log,long holdMs,double tolerance) {
        this.log=log;
        this.holdMs=holdMs;
        this.tolerance=tolerance;
    }

    String step() { return step; }
    long until() { return until; }
    boolean pending() { return "S06-T1".equals(step) || "S06-T2".equals(step); }

    private void change(String next,long at,Long packet,String reason) {
        if(next.equals(step)) return;
        step=next;
        log.event("ltf_post_ride_aim","subStageId",step,"atMs",at,"packet",packet,
            "burstId",test==null?null:test.id(),"reason",reason,"postUntilMs",deadline);
    }

    void enter(long at,long postUntil) {
        entered=at;
        deadline=postUntil;
        settledSince=-1;
        test=null;
        change("S06-T1",at,null,"waiting for on-target aim");
    }

    void exit(long at,String reason) {
        if(pending()) change("S06-T5",at,null,reason);
        else finish(at,reason);
        step=null;
        test=null;
    }

    void finish(long at,String reason) {
        if(until<0) return;
        until=-1;
        change("S06-T4",at,test.lastFix(),reason);
    }

    // Each observation uses a new stopped encoder sample from the normal GOTOF loop.
    // A fix acquired before standstill cannot verify the framing after the move.
    boolean ready(long now,Gpf.Fix fix,GoTo.PanSample sample,double gap) {
        if(!pending() || now>=deadline) return false;
        if(sample==null || sample.timeMs()<entered || sample.timeMs()>now || now-sample.timeMs()>1000) {
            settledSince=-1;
            change("S06-T1",now,null,"waiting for stopped encoder");
            return false;
        }
        if(settledSince<0) settledSince=sample.timeMs();
        if(fix==null || !fix.inRange() || !Double.isFinite(gap) || Math.abs(gap)>tolerance) {
            change("S06-T1",now,fix==null?null:fix.packet(),"waiting for fresh on-target fix");
            return false;
        }
        change("S06-T2",now,fix.packet(),"verify fix after standstill and shutter available");
        return fix.received()>settledSince;
    }

    LtfBurstPolicy.Burst start(LtfBurstPolicy policy,long now,Gpf.Fix fix,GoTo.PanSample sample,
                               double heading,double gap) {
        until=Math.min(deadline,now+holdMs);
        test=policy.postRideTest(now,fix.packet(),until);
        change("S06-T3",now,fix.packet(),"on target with pan stopped");
        log.event("ltf_burst_trigger","trigger",TRIGGER,"timerOwner",TRIGGER,
            "burstId",test.id(),"packet",fix.packet(),"receivedMs",fix.received(),"untilMs",until,
            "realGapM",gap,"toleranceM",tolerance,"headingDeg",heading,
            "encoderCount",sample.count(),"encoderReadMs",sample.timeMs(),"settledSinceMs",settledSince,
            "waveWindow",false,"wallTimeMs",System.currentTimeMillis());
        return test;
    }
}
