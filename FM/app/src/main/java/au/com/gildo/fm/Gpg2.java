package au.com.gildo.fm;

final class Gpg2 {
    record Config(double radius, double tiltTolerance, double lead, double waveThreshold, long cooldownMs, double jumpCutoff) {}
    record Target(long packet, GoTo.Point point, long received, int panDirection, boolean tilt) {}

    private final Config config;
    private final GoTo.Point pivot;
    private final double elevation, maxAge, minRange;
    private final GoTo.Trace log;
    private LoRaTelemetry accepted, rejected;
    private long received, lastSender=-1, reversingSince=-1;
    private double course, speed;
    private int lastPan;

    Gpg2(Config config, GoTo.Point pivot, double elevation, double maxAge, double minRange, GoTo.Trace log) {
        this.config=config;
        this.pivot=pivot;
        this.elevation=elevation;
        this.maxAge=maxAge;
        this.minRange=minRange;
        this.log=log;
    }

    void reset() {
        accepted=rejected=null;
        lastSender=reversingSince=-1;
        speed=0;
    }

    void observe(LoRaTelemetry fix, long at, String rejection) {
        observe(fix, at, rejection, fix == null ? null : fix.deviceId);
    }

    void observe(LoRaTelemetry fix, long at, String rejection, Long deviceId) {
        log.event("gpg2_fix","packet",fix==null?null:fix.sequence,"receivedMs",at,
            "lat",fix==null?null:fix.lat,"lon",fix==null?null:fix.lon,"rejection",rejection,"deviceId",deviceId);
        if(fix==null || rejection!=null) return;
        if(lastSender>=0 && ((fix.senderMs-lastSender)&0xffffffffL)>=0x80000000L) reset();
        lastSender=fix.senderMs;
        double nextSpeed=0;
        if(accepted!=null) {
            long elapsed=(fix.senderMs-accepted.senderMs)&0xffffffffL;
            double metres=Geo.distance(accepted.lat,accepted.lon,fix.lat,fix.lon);
            double kmh=elapsed>0?metres*3600/elapsed:Double.POSITIVE_INFINITY;
            boolean repeat=rejected!=null && rejected.lat==fix.lat && rejected.lon==fix.lon;
            if(repeat || kmh>config.jumpCutoff()) {
                rejected=fix;
                log.event("gpg2_jump_rejected","packet",fix.sequence,"anchorPacket",accepted.sequence,
                    "distanceM",metres,"intervalMs",elapsed,"repeat",repeat);
                return;
            }
            if(metres>=.1) {
                nextSpeed=kmh;
                course=Geo.bearing(accepted.lat,accepted.lon,fix.lat,fix.lon);
            }
        }
        speed=nextSpeed;
        accepted=fix;
        rejected=null;
        received=at;
        log.event("gpg2_speed","packet",fix.sequence,"groundKmh",speed,"waveRide",riding());
    }

    record CameraFix(GoTo.Point point,long packet,long received,boolean riding) {}

    CameraFix cameraFix(long now) {
        if(!usable(now)) return null;
        return new CameraFix(new GoTo.Point(accepted.lat,accepted.lon,elevation),accepted.sequence,received,riding());
    }

    private boolean riding() { return speed>config.waveThreshold(); }

    boolean hasFix() { return accepted!=null; }

    boolean insideMinimum() {
        return accepted!=null && Geo.distance(pivot.lat(),pivot.lon(),accepted.lat,accepted.lon)<Math.max(.1,minRange);
    }

    boolean usable(long now) {
        return accepted!=null && now>=received && now-received<=maxAge && !insideMinimum();
    }

    Target evaluate(long now, double heading, double tilt, boolean tiltEnabled) {
        return evaluate(now,heading,tilt,true,tiltEnabled);
    }

    Target evaluate(long now, double heading, double tilt, boolean panReady, boolean tiltReady) {
        if(!usable(now)) { reversingSince=-1; return null; }
        double range=Geo.distance(pivot.lat(),pivot.lon(),accepted.lat,accepted.lon);
        double bearing=Geo.bearing(pivot.lat(),pivot.lon(),accepted.lat,accepted.lon);
        double gap=range*Math.toRadians(Geo.delta(bearing,heading));
        double tiltError=Geo.elevation(range,pivot.elevation(),elevation)-tilt;
        boolean pan=panReady && Math.abs(gap)>config.radius();
        boolean tiltMove=tiltReady && Math.abs(tiltError)>config.tiltTolerance();
        GoTo.Point target=new GoTo.Point(accepted.lat,accepted.lon,elevation);
        double lead=riding()?config.lead():0;
        if(lead>0) {
            GoTo.Point ahead=Geo.destination(target,course,lead);
            double targetRange=Geo.distance(pivot.lat(),pivot.lon(),ahead.lat(),ahead.lon());
            if(targetRange>=Math.max(.1,minRange)) target=new GoTo.Point(ahead.lat(),ahead.lon(),target.elevation());
            else lead=0;
        }
        double targetBearing=Geo.bearing(pivot.lat(),pivot.lon(),target.lat(),target.lon());
        int direction=pan?(int)Math.signum(Geo.delta(targetBearing,heading)):0;
        if(direction!=0 && direction==-lastPan) {
            if(reversingSince<0) reversingSince=now;
            long remaining=config.cooldownMs()-(now-reversingSince);
            if(remaining>0) {
                log.event("gpg2_reversal_wait","packet",accepted.sequence,"remainingMs",remaining,"gapM",gap);
                direction=0;
            }
        } else if(panReady) reversingSince=-1;
        log.event("gpg2_aim","packet",accepted.sequence,"rangeM",range,"headingDeg",panReady?heading:null,"tiltDeg",tiltReady?tilt:null,
            "gapM",panReady?gap:null,"tiltErrorDeg",tiltReady?tiltError:null);
        if(direction==0 && !tiltMove) return null;
        log.event("gpg2_publish","packet",accepted.sequence,"lat",target.lat(),"lon",target.lon(),
            "leadM",lead,"waveRide",riding(),"panDirection",direction,"tilt",tiltMove);
        return new Target(accepted.sequence,target,received,direction,tiltMove);
    }

    void clearReversal() { reversingSince=-1; }

    void started(int direction) {
        if(direction==0) return;
        lastPan=direction;
        reversingSince=-1;
    }
}
