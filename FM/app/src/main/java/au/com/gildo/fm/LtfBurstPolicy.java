package au.com.gildo.fm;

/** LTF camera demand only. All deadlines use the GPS receive / elapsed clock. */
final class LtfBurstPolicy {
    record Burst(long id,long firstFix,long lastFix,long start,long until,String trigger,double speed) {}
    private final double threshold,tolerance;
    private final long holdMs,maxAge;
    private boolean inside;
    private long serial;
    private volatile Burst latest;
    LtfBurstPolicy(double threshold,long holdMs,double tolerance,long maxAge) {
        this.threshold=threshold; this.holdMs=holdMs; this.tolerance=tolerance; this.maxAge=maxAge;
    }
    Burst latest() { return latest; }
    void reset() { inside=false; latest=null; }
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
        long until=received+(fast?holdMs:500);
        if(until<=now) return null;
        Burst prior=latest;
        boolean extend=prior!=null && received<prior.until();
        return latest=new Burst(extend?prior.id():++serial,extend?prior.firstFix():packet,packet,
            extend?prior.start():received,extend?Math.max(prior.until(),until):until,fast?"speed":"aim_entry",speed);
    }
}
