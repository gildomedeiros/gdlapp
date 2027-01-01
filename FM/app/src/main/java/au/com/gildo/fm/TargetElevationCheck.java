package au.com.gildo.fm;

import java.io.IOException;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** A sight check uses the entered horizontal range and the current landmark reference. */
final class TargetElevationCheck {
    static final int TARGET = 11;
    // Allow stopped encoder readings to settle by up to 1/20 of a 0.1° tilt nudge.
    private static final double SETTLING_TOLERANCE_DEG = 0.005;
    enum Action { PAN_LEFT, PAN_RIGHT, MEASURE, AIM, TILT_UP, TILT_DOWN, KEEP, SAVE, ACCEPT_SAVED }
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
    record Reading(double range, int pan, int tilt, double saved, double proposed, double tiltDegrees) {
        Confirmation keepSaved() {
            return new Confirmation(saved,range);
        }
        String tiltText() {
            return Math.abs(tiltDegrees)<0.005 ? "0.00°" : String.format(Locale.US,"%+.2f°",tiltDegrees);
        }
        String heightText() { return String.format(Locale.US,"%.3f m",proposed); }
        String rangeText() { return LiveGpsSource.formatMetres(range)+" m"; }
        String description() {
            return "Measured tilt "+tiltText()+" · Calculated target elevation "+heightText()+" at "+rangeText();
        }
    }

    static double relativeTilt(GoTo.Reference ref,int encoder,int cpr) {
        return ref.tiltSign() * GoTo.delta(encoder, ref.tilt()) * 360.0 / cpr;
    }

    static double height(GoTo.Reference ref, int encoder, int cpr, double range) {
        return heightAtAngle(ref,ref.elevation()+relativeTilt(ref,encoder,cpr),range);
    }

    private static double heightAtAngle(GoTo.Reference ref, double angle, double range) {
        if (!Double.isFinite(range) || range <= 0) throw new IllegalArgumentException("Enter a positive horizontal distance");
        if (Math.abs(angle) >= 90) throw new IllegalArgumentException("Tilt must point toward the virtual fix");
        double height = ref.pivot().elevation() + range * Math.tan(Math.toRadians(angle));
        if (!Double.isFinite(height)) throw new IllegalArgumentException("Invalid target elevation");
        return height;
    }

    static GoTo.Encoders readStopped(GoTo gt) throws IOException {
        if(!gt.readMotionStatus().stopped()) throw new IOException("Wait for both motors to stop");
        return gt.captureReference();
    }

    static int requestedCount(Action action,boolean fixedTilt,GoTo.Reference ref,int from,int cpr,double range) {
        boolean pan=action==Action.PAN_LEFT || action==Action.PAN_RIGHT;
        if(!pan && fixedTilt) throw new IllegalArgumentException("Tilt nudges require tilt to be enabled");
        double degrees=switch(action) {
            case PAN_LEFT -> -10; case PAN_RIGHT -> 10;
            case TILT_UP -> 0.1; case TILT_DOWN -> -0.1;
            default -> throw new IllegalArgumentException("Invalid adjustment");
        };
        if(!pan) return tiltStep(ref,from,cpr,range,degrees);
        int counts=Math.max(1,(int)Math.round(Math.abs(degrees)*cpr/360));
        return (from+(degrees>0?1:-1)*ref.panSign()*counts)&0xffffff;
    }

    static int tiltStep(GoTo.Reference ref,int from,int cpr,double range,double degrees) {
        int counts=Math.max(1,(int)Math.round(Math.abs(degrees)*cpr/360));
        int goal=(from+(degrees>0?1:-1)*ref.tiltSign()*counts)&0xffffff;
        height(ref,goal,cpr,range);
        return goal;
    }

    static Reading measure(GoTo.Encoders enc, GoTo.Reference ref, int cpr, double range, double saved) {
        // The saved height is carried only for Keep saved and the setup consistency check.
        double angle = ref.elevation() + relativeTilt(ref,enc.tilt(),cpr);
        double proposed = Math.rint(heightAtAngle(ref,angle,range)*1000)/1000;
        return new Reading(range,enc.pan(),enc.tilt(),saved,proposed==0 ? 0 : proposed,angle);
    }

    static Confirmation snapshot(GoTo gt, GoTo.Reference ref, int tiltCpr, double range) throws IOException {
        var tilt = gt.readEncoder(2);
        double metres = Math.rint(height(ref,tilt.count(),tiltCpr,range) * 1000) / 1000;
        gt.trace.event("target_elevation_snapshot","tiltCount",tilt.count(),"readMs",tilt.timeMs(),
            "rangeM",range,"heightM",metres);
        return new Confirmation(metres,range);
    }

    static void requireSamePointing(Reading reading, GoTo.Encoders enc, int panCpr, int tiltCpr) throws IOException {
        if (reading == null) throw new IOException("Tap Measure at distance again.");
        int panChange = Math.abs(GoTo.delta(enc.pan(),reading.pan()));
        int tiltChange = Math.abs(GoTo.delta(enc.tilt(),reading.tilt()));
        if (panChange > settlingCounts(panCpr) || tiltChange > settlingCounts(tiltCpr)) {
            throw new IOException("Camera position changed (pan "+panChange+" counts, tilt "+tiltChange+
                " counts). Tap Measure at distance again.");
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
