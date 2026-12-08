package au.com.gildo.fm;

import java.io.IOException;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** A sight check uses one measured horizontal range and the current landmark reference. */
final class TargetElevationCheck {
    static final int TARGET = 11;
    // Allow stopped encoder readings to settle by up to 1/20 of a 0.1° tilt nudge.
    private static final double SETTLING_TOLERANCE_DEG = 0.005;
    enum Action { PAN_LEFT, PAN_RIGHT, AIM, TILT_UP, TILT_DOWN, KEEP, SAVE, ACCEPT_SAVED }
    record Confirmation(double height, double range) {
        static Confirmation withoutSightCheck(double saved) {
            if (!Double.isFinite(saved)) throw new IllegalArgumentException("Invalid saved target elevation");
            return new Confirmation(saved,Double.NaN);
        }
        boolean hasSightRange() { return Double.isFinite(range); }
        String description() {
            String metres=LiveGpsSource.formatMetres(height)+" m";
            return hasSightRange()?metres+" at "+LiveGpsSource.formatMetres(range)+" m":metres+" · saved, no sight check";
        }
    }
    record Reading(double range, int pan, int tilt, double saved, double proposed) {
        Confirmation keepSaved() {
            return new Confirmation(saved,range);
        }
        String comparison() {
            return String.format(Locale.US, "Target elevation · %.3f m → %.3f m · checked at %s m",
                saved, proposed, LiveGpsSource.formatMetres(range));
        }
    }

    static double height(GoTo.Reference ref, int encoder, int cpr, double range) {
        if (!Double.isFinite(range) || range <= 0) throw new IllegalArgumentException("Enter a positive horizontal distance");
        double angle = ref.elevation() + ref.tiltSign() * GoTo.delta(encoder, ref.tilt()) * 360.0 / cpr;
        if (Math.abs(angle) >= 90) throw new IllegalArgumentException("Tilt must point toward the virtual fix");
        double height = ref.pivot().elevation() + range * Math.tan(Math.toRadians(angle));
        if (!Double.isFinite(height)) throw new IllegalArgumentException("Invalid target elevation");
        return height;
    }

    static int requestedCount(Action action,boolean fixedTilt,GoTo.Reference ref,int from,int cpr,
                              double range,double saved) {
        if(action==Action.AIM) {
            if(!Double.isFinite(range) || range<=0) throw new IllegalArgumentException("Enter a positive horizontal distance");
            return fixedTilt?from:GoTo.tiltTarget(Geo.elevation(range,ref.pivot().elevation(),saved),ref,cpr);
        }
        boolean pan=action==Action.PAN_LEFT || action==Action.PAN_RIGHT;
        if(!pan && fixedTilt) throw new IllegalArgumentException("Tilt nudges require tilt to be enabled");
        double degrees=switch(action) {
            case PAN_LEFT -> -10; case PAN_RIGHT -> 10;
            case TILT_UP -> 0.1; case TILT_DOWN -> -0.1;
            default -> throw new IllegalArgumentException("Invalid adjustment");
        };
        int counts=Math.max(1,(int)Math.round(Math.abs(degrees)*cpr/360));
        int goal=(from+(degrees>0?1:-1)*(pan?ref.panSign():ref.tiltSign())*counts)&0xffffff;
        if(!pan) height(ref,goal,cpr,range);
        return goal;
    }

    static Reading measure(GoTo.Encoders enc, GoTo.Reference ref, int cpr, double range, double saved) {
        double observed = height(ref, enc.tilt(), cpr, range);
        int initial = GoTo.tiltTarget(Geo.elevation(range,ref.pivot().elevation(),saved),ref,cpr);
        double proposed = initial == enc.tilt() ? saved : Math.rint(observed * 1000) / 1000;
        return new Reading(range, enc.pan(), enc.tilt(), saved, proposed);
    }

    static Confirmation snapshot(GoTo gt, GoTo.Reference ref, int tiltCpr, double range) throws IOException {
        var tilt = gt.readEncoder(2);
        double metres = Math.rint(height(ref,tilt.count(),tiltCpr,range) * 1000) / 1000;
        gt.trace.event("target_elevation_snapshot","tiltCount",tilt.count(),"readMs",tilt.timeMs(),
            "rangeM",range,"heightM",metres);
        return new Confirmation(metres,range);
    }

    static void requireSamePointing(Reading reading, GoTo.Encoders enc, int panCpr, int tiltCpr) throws IOException {
        if (reading == null) throw new IOException("Aim at the check distance again.");
        int panChange = Math.abs(GoTo.delta(enc.pan(),reading.pan()));
        int tiltChange = Math.abs(GoTo.delta(enc.tilt(),reading.tilt()));
        if (panChange > settlingCounts(panCpr) || tiltChange > settlingCounts(tiltCpr)) {
            throw new IOException("Camera position changed (pan "+panChange+" counts, tilt "+tiltChange+
                " counts). Aim at the check distance again.");
        }
    }

    private static int settlingCounts(int countsPerRevolution) {
        return Math.max(1,(int)(countsPerRevolution * SETTLING_TOLERANCE_DEG / 360.0));
    }

    static void move(GoTo gt, int axis, int from, int to, int cpr, BooleanSupplier active)
        throws IOException, InterruptedException {
        int step = GoTo.delta(to,from);
        if (step == 0) return;
        if (!active.getAsBoolean()) throw new IOException("Elevation check stopped");
        gt.setPositionMode(axis,GoTo.positionMode(step,cpr),step);
        if (!active.getAsBoolean()) throw new IOException("Elevation check stopped");
        gt.setAbsoluteTarget(axis,to);
        if (!active.getAsBoolean()) throw new IOException("Elevation check stopped");
        try {
            gt.startAxis(axis,null);
            boolean observedMoving=false;
            long start=gt.time();
            while (active.getAsBoolean()) {
                if (gt.moving(axis)) observedMoving=true;
                else {
                    int error=Math.abs(GoTo.delta(gt.readEncoder(axis).count(),to));
                    if (error<=2 || observedMoving) break;
                    if (gt.time()-start>=2000) throw new IOException("Motor reported stopped short of the requested position");
                }
                Thread.sleep(100);
            }
            if (!active.getAsBoolean()) throw new IOException("Elevation check stopped");
        } catch (IOException | InterruptedException e) {
            if (active.getAsBoolean()) LiveTracking.awaitFullStop(gt,active);
            throw e;
        }
    }
}
