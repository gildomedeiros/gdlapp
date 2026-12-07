package au.com.gildo.fm;

/** Worker-owned shutter demand. All deadlines use the FM receipt clock. */
final class LtfBurstPolicy {
    record Burst(long id,Long lastFix,long start,long until,String trigger) {}
    private final double threshold,tolerance;
    private final long speedHoldMs,tapHoldMs,entryHoldMs,maxAge;
    private boolean inside;
    private long serial;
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

    void reset() {
        inside=false;
        if(latest!=null && !latest.trigger().equals("tap")) latest=null;
    }

    Burst tap(long now,long received) {
        if(received>now || received+tapHoldMs<=now) return null;
        return update(received,null,"tap",tapHoldMs);
    }

    Burst fix(long now,long received,long packet,boolean inRange,double speed,double realGap,boolean wave) {
        if(now<received || now-received>maxAge || !inRange) return null;
        boolean entry=false;
        if(Double.isFinite(realGap)) {
            boolean within=Math.abs(realGap)<=tolerance;
            entry=within && !inside && !wave;
            inside=within;
        }
        boolean fast=Double.isFinite(speed) && speed>threshold;
        if(!fast && !entry) return null;
        long hold=fast?speedHoldMs:entryHoldMs;
        if(received+hold<=now) return null;
        return update(received,packet,fast?"speed":"aim_entry",hold);
    }

    private Burst update(long received,Long packet,String trigger,long hold) {
        Burst prior=latest;
        boolean active=prior!=null && received<prior.until();
        if(active && !trigger.equals("speed")) {
            if(prior.trigger().equals("speed")) return prior;
            if(prior.trigger().equals("tap") && trigger.equals("aim_entry")) return prior;
        }
        return latest=new Burst(active?prior.id():++serial,packet,active?prior.start():received,received+hold,trigger);
    }
}
