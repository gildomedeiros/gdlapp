package au.com.gildo.fm;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Live LTF transitions. Only the tracking worker advances the clock or writes events.
 * Receipt time owns the session, armed, ride and post-ride deadlines. Only the
 * consecutive low-speed interval uses the transmitter's unsigned GPS clock. */
final class LtfStages {
    record Config(double introM,double endKmh,long slowMs,long postMs) {}
    final Config config;
    final long session;
    private final GoTo.Trace log;
    private final Supplier<Gpf.AimOptions> choices;
    private final Runnable changed;
    private LtfPostRideAim postAim;
    private final AtomicBoolean skip=new AtomicBoolean();
    private volatile String stage="START";
    private GoTo.Point origin;
    private Long originPacket;
    private long postUntil=-1, rideId, slowSince=-1, slowReceived=-1, slowPacket, slowSender;
    private boolean qualified, armedWithoutLead;
    private LoRaEvents.Key tap;
    private String source;
    private long order;

    LtfStages(Config config,long session,GoTo.Trace log,Supplier<Gpf.AimOptions> choices,Runnable changed) {
        this.config=config;
        this.session=session;
        this.log=log;
        this.choices=choices;
        this.changed=changed;
    }

    String stage() { return stage; }
    void postAim(LtfPostRideAim test) { postAim=test; }
    String subStage() { return postAim==null?null:postAim.step(); }
    long rideId() { return rideId; }
    boolean inRide() { return stage.equals("S05"); }
    boolean intro() { return stage.equals("S00"); }
    boolean requestSkip() { return intro() && skip.compareAndSet(false,true); }
    boolean zeroLead() { return stage.equals("SIM") || intro() || stage.equals("S06") || (stage.equals("S02") && armedWithoutLead); }
    boolean zeroLeadAtTap() { return armedWithoutLead; }

    Gpf.AimOptions aim(Gpf.AimOptions selected,boolean wave) {
        if(wave || !zeroLead() || !selected.useLead()) return selected.forMove(wave);
        return new Gpf.AimOptions(selected.side(),false,selected.leadM(),selected.revision(),
            selected.leadAfterTakeoff(),selected.ridePan(),selected.oppositeGoto());
    }

    private void transition(long at,String next,String rule,String reason,Long packet) {
        String previous=stage;
        stage=next;
        var a=choices.get();
        log.event("ltf_stage","step",++order,"atMs",at,"fromStage",previous,"toStage",next,
            "ruleId",rule,"reason",reason,"packet",packet,"rideId",rideId>0?rideId:null,
            "deviceId",tap==null?null:tap.device(),"bootId",tap==null?null:tap.boot(),
            "eventNumber",tap==null?null:tap.number(),"source",source,
            "rideBranch",a.branch(),"postUntilMs",postUntil>=0?postUntil:null);
        if(next.equals("S01")) rideId=0;
        if(!next.equals("S03") && !next.equals("S04") && !next.equals("END")) changed.run();
    }

    void start() {
        if(config.introM()>0) transition(session,"S00","S00","session start",null);
        else {
            bypass("S00",session,"S00","intro distance is zero");
            transition(session,"S01","NORMAL-ENTER","session start",null);
        }
    }

    private void bypass(String skipped,long at,String rule,String reason) {
        log.event("ltf_stage_skipped","skippedStage",skipped,"atMs",at,"ruleId",rule,"reason",reason);
    }

    void advance(long now,double maxAge) {
        if(intro() && skip.getAndSet(false)) transition(now,"S01","S00-04","Skip intro",null);
        if(postUntil>=0 && now>=postUntil) {
            long deadline=postUntil;
            if(postAim!=null) postAim.exit(deadline,postAim.pending()?
                "S06 expired before aim confirmed":"post-ride timer expired");
            postUntil=-1;
            transition(deadline,"S01","S06-03","post-ride timer expired",null);
        }
        if(slowSince>=0 && now-slowReceived>maxAge) breakSlow(now,"stale GPS");
    }

    void position(Gpf.Fix fix) {
        if(!intro() || fix.received()<session) return;
        var p=fix.raw();
        if(origin==null) { origin=p; originPacket=fix.packet(); }
        double d=Geo.distance(origin.lat(),origin.lon(),p.lat(),p.lon());
        log.event("ltf_intro_distance","packet",fix.packet(),"originPacket",originPacket,
            "distanceM",d,"thresholdM",config.introM(),"ruleId","S00-01");
        if(d+1e-6>=config.introM()) transition(fix.received(),"S01","S00-01","intro distance reached",fix.packet());
    }

    void simulation(long at,boolean enabled,String reason,Long packet) {
        cancelPost(at,reason);
        breakSlow(at,reason);
        if(inRide()) log.event("ltf_ride_end","atMs",at,"reason",reason,"waveWindowId",rideId,"postDurationMs",0);
        armedWithoutLead=qualified=false;
        tap=null;
        source=null;
        transition(at,enabled?"SIM":"S01",enabled?"SIM-01":"SIM-07",reason,packet);
    }

    private void cancelPost(long at,String reason) {
        if(postUntil<0) return;
        if(postAim!=null) postAim.exit(at,reason);
        log.event("ltf_post_cancel","atMs",at,"reason",reason,"untilMs",postUntil,"remainingMs",Math.max(0,postUntil-at));
        postUntil=-1;
    }

    void arm(long at,String type,LoRaEvents.Key key,Long packet) {
        armedWithoutLead=zeroLead();
        tap=key;
        source=type;
        String rule=intro()?"S00-02":stage.equals("S06")?"S06-04":"TAP-01";
        cancelPost(at,type);
        rideId=0;
        transition(at,"S02",rule,stage.equals("S02")?"new tap resets arming":"Heltec tap",packet);
    }

    void armExpired(long deadline) {
        transition(deadline,"S01","TAP-04","armed timer expired",null);
        tap=null;
        source=null;
    }

    void takeoff(long at,long id,String trigger,long packet) {
        String rule=intro()?"S00-03":stage.equals("S06")?"S06-05":"SPEED-GO";
        cancelPost(at,"speed takeoff");
        rideId=id;
        source=trigger;
        if("speed".equals(trigger)) {
            transition(at,"S03",rule,"speed and direction qualify",packet);
            transition(at,"S04","SPEED-GO","speed takeoff",packet);
        } else {
            transition(at,"S04","REF-START","tap distance takeoff",packet);
        }
        qualified=false;
        slowSince=-1;
        transition(at,"S05",choices.get().branch(),"ride opened",packet);
    }

    void breakSlow(long at,String reason) {
        if(slowSince<0) return;
        log.event("ltf_slow_reset","atMs",at,"reason",reason,"lastSlowPacket",slowPacket,
            "slowMs",(slowSender-slowSince)&0xffffffffL,"requiredMs",config.slowMs());
        slowSince=-1;
    }

    boolean endsEarly(LoRaTelemetry fix,long at,double kmh,double threshold,double maxAge) {
        if(!inRide()) return false;
        if(!qualified && kmh>threshold) {
            qualified=true;
            log.event("ltf_end_qualified","packet",fix.sequence,"groundKmh",kmh,"thresholdKmh",threshold);
        }
        if(!qualified) return false;
        if(kmh>=config.endKmh() || kmh>threshold) {
            breakSlow(at,"at or above end speed");
            return false;
        }
        if(slowSince>=0 && (((fix.sequence-slowPacket)&0xffffffffL)!=1 ||
                ((fix.senderMs-slowSender)&0xffffffffL)>maxAge || at-slowReceived>maxAge))
            breakSlow(at,"GPS sequence or time gap");
        if(slowSince<0) slowSince=fix.senderMs;
        slowReceived=at;
        slowSender=fix.senderMs;
        slowPacket=fix.sequence;
        long elapsed=(slowSender-slowSince)&0xffffffffL;
        log.event("ltf_slow_fix","packet",fix.sequence,"groundKmh",kmh,"thresholdKmh",config.endKmh(),
            "senderMs",slowSender,"slowSinceSenderMs",slowSince,"slowMs",elapsed,"requiredMs",config.slowMs(),
            "decision",elapsed>=config.slowMs()?"confirmed":elapsed==0?"started":"waiting");
        return elapsed>=config.slowMs();
    }

    void endRide(long at,String reason,Long packet,long deadline) {
        slowSince=-1;
        qualified=false;
        log.event("ltf_ride_end","atMs",at,"ruleId","RIDE-04","reason",reason,"packet",packet,
            "waveWindowId",rideId,"deadlineMs",deadline,"postDurationMs",config.postMs());
        if(config.postMs()>0) {
            postUntil=at+config.postMs();
            transition(at,"S06","S06-01",reason,packet);
            if(postAim!=null) postAim.enter(at,postUntil);
        } else {
            bypass("S06",at,"S06-06","post-ride duration is zero");
            transition(at,"S01","S06-06",reason,packet);
        }
        tap=null;
        source=null;
    }

    void reset(long at) {
        breakSlow(at,"GPS source reset");
        if(inRide() || stage.equals("S02")) {
            transition(at,"S01","NORMAL-ENTER","GPS source reset",null);
            tap=null;
            source=null;
        }
    }

    void finish(long at) {
        breakSlow(at,"session end");
        cancelPost(at,"session end");
        transition(at,"END","SESSION-END","session stopped",null);
    }
}
