package au.com.gildo.fm;

/** Worker-owned shutter demand. All deadlines use the FM receipt clock. */
final class LtfBurstPolicy {
    record Burst(long id,Long lastFix,long start,long until,String trigger) {}
    private final double threshold,tolerance;
    private final long speedHoldMs,tapHoldMs,entryHoldMs,maxAge;
    private boolean inside;
    private long serial;
    private Burst independent, ride;
    private volatile Burst latest;

    LtfBurstPolicy(double threshold,long speedHoldMs,long tapHoldMs,long entryHoldMs,double tolerance,long maxAge) {
        this.threshold=threshold;
        this.speedHoldMs=speedHoldMs;
        this.tapHoldMs=tapHoldMs;
        this.entryHoldMs=entryHoldMs;
        this.tolerance=tolerance;
        this.maxAge=maxAge;
    }

    Burst latest() { return latest; }
    Burst independentHold() { return independent; }

    // Share the session's ID sequence, never the ride/tap/speed timers.
    Burst postRideTest(long now,long packet,long until) {
        return new Burst(++serial,packet,now,until,LtfPostRideAim.TRIGGER);
    }

    void reset() {
        inside=false;
        ride=null;
        if(independent!=null && !independent.trigger().equals("tap")) independent=null;
        latest=independent;
    }

    void ride(long now,long until,Long packet) {
        if(until<=now) {
            ride=null;
        } else if(ride==null || ride.until()!=until) {
            ride=demand(now,packet,"wave",until);
        }
        selectDemand();
    }

    private Burst demand(long received,Long packet,String trigger,long until) {
        boolean continuing=latest!=null && received<latest.until();
        return new Burst(continuing?latest.id():++serial,packet,continuing?latest.start():received,until,trigger);
    }

    private void selectDemand() {
        latest=ride!=null && (independent==null || ride.until()>=independent.until())?ride:independent;
    }

    Burst tap(long now,long received) {
        if(received>now || received+tapHoldMs<=now) return null;
        return update(received,null,"tap",tapHoldMs);
    }

    Burst fix(long now,long received,long packet,boolean inRange,double speed,double realGap,boolean wave) {
        if(now<received || now-received>maxAge || !inRange) return null;
        boolean entry=false;
        if(entryHoldMs>0 && Double.isFinite(realGap)) {
            boolean within=Math.abs(realGap)<=tolerance;
            entry=within && !inside && !wave;
            inside=within;
        }
        boolean fast=threshold>0 && Double.isFinite(speed) && speed>threshold;
        if(!fast && !entry) return null;
        long hold=fast?speedHoldMs:entryHoldMs;
        if(received+hold<=now) return null;
        return update(received,packet,fast?"speed":"aim_entry",hold);
    }

    private Burst update(long received,Long packet,String trigger,long hold) {
        Burst prior=independent;
        boolean active=prior!=null && received<prior.until();
        if(active && !trigger.equals("speed")) {
            if(prior.trigger().equals("speed")) return prior;
            if(prior.trigger().equals("tap") && trigger.equals("aim_entry")) return prior;
        }
        independent=demand(received,packet,trigger,received+hold);
        selectDemand();
        return independent;
    }
}
