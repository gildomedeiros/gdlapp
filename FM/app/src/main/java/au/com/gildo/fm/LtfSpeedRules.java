package au.com.gildo.fm;

/** S03 only. Pan, zoom and ride timers remain owned by Gpf. */
final class LtfSpeedRules {
    enum Action { IGNORE, OPEN_RIDE, RENEW_RIDE }
    record Check(Action action, int direction, int selectedSide, boolean priorInRange, boolean aboveThreshold) {}

    static Check evaluate(GoTo.Point pivot,LoRaTelemetry previous,LoRaTelemetry fix,
            double minimumRange,boolean inRange,double kmh,double threshold,
            Gpf.AimOptions mode,boolean opening,boolean anyDirection) {
        int side=opening?mode.side():mode.rideSide();
        boolean fast=kmh>threshold;
        // A separate zoom check may still need the bearing when the armed limit is higher.
        if(!inRange || previous==null)
            return new Check(Action.IGNORE,0,side,false,fast);
        // A step out of the minimum range has no usable starting bearing.
        if(Geo.distance(pivot.lat(),pivot.lon(),previous.lat,previous.lon)<minimumRange)
            return new Check(Action.IGNORE,0,side,false,fast);
        double turn=Geo.delta(Geo.bearing(pivot.lat(),pivot.lon(),fix.lat,fix.lon),
            Geo.bearing(pivot.lat(),pivot.lon(),previous.lat,previous.lon));
        int direction=Math.abs(turn)<1e-7?0:(int)Math.signum(turn);
        Action action=Action.IGNORE;
        if(fast && (anyDirection || direction==side)) action=opening?Action.OPEN_RIDE:Action.RENEW_RIDE;
        return new Check(action,direction,side,true,fast);
    }

    private LtfSpeedRules() {}
}
