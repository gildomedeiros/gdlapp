package au.com.gildo.fm;

/** Distance is measured before pan lead. GPS filtering continues while tracking holds motion. */
final class LiveRangeGate {
    private final GoTo.Point mount;
    private final double minimum;
    private boolean inside;

    LiveRangeGate(GoTo.Point mount,double minimum) { this.mount=mount; this.minimum=minimum; }
    void reset() { inside=false; }

    void observe(LiveGpsSource.Fix position) {
        LoRaTelemetry gps=position.packet();
        inside=Geo.distance(mount.lat(),mount.lon(),gps.lat,gps.lon)<minimum;
    }

    boolean inside() { return inside; }
    boolean allows(LiveGpsFilter.Snapshot fix) {
        if(inside || fix==null) return false;
        GoTo.Point p=fix.fix().target();
        return Geo.distance(mount.lat(),mount.lon(),p.lat(),p.lon())>=minimum;
    }

}
