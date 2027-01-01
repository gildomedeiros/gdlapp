package au.com.gildo.fm;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.concurrent.*;

/** Optional live trim. The mount worker advances one phase per poll without waiting on the motor. */
final class LtfTiltAdjustment {
    interface Save { void measured(double previous, TargetElevationCheck.Confirmation result) throws Exception; }
    private enum Action { STEP, APPLY, CANCEL }
    private record Tap(int sign,long at,Long packet,long generation,double degrees,boolean simulation,Action action) {}
    // Keep the measured start position across every step until Apply or Cancel succeeds.
    private record Preview(long packet,int origin) {}
    private volatile Preview preview;
    boolean pending() { return preview!=null; }
    private final Save save;
    private final BooleanSupplier physical;
    private final Runnable changed;
    private final Executor writer;
    private record Measured(Tap tap,long packet,double range,int count,long readMs,double previous,double height) {}
    private Measured measured;
    private CompletableFuture<String> saving;
    private volatile Tap tap;
    private volatile String message="";
    private boolean started,logged;
    private int goal;
    private long sent;
    LtfTiltAdjustment(Save save,BooleanSupplier physical) { this(save,physical,()->{},Runnable::run); }
    LtfTiltAdjustment(Save save,BooleanSupplier physical,Runnable changed,Executor writer) {
        this.writer=writer;this.save=save; this.physical=physical; this.changed=changed;
    }
    boolean available() { return tap==null && physical.getAsBoolean(); }
    String message() { return message; }
    void request(int sign,long at,Gpf gps) {
        if(!gps.simulating()) request(sign,at,gps,0.1);
    }
    synchronized void decide(boolean apply,long at,Gpf gps) {
        var p=preview;
        if(p==null || !gps.simulating() || !available()) return;
        message=apply?"Checking final tilt":"Restoring original tilt";
        tap=new Tap(0,at,p.packet,gps.generation(),0,true,apply?Action.APPLY:Action.CANCEL);
    }
    synchronized void request(int sign,long at,Gpf gps,double degrees) {
        if(!Double.isFinite(degrees) || degrees<=0 || degrees>1) return;
        if((sign!=1 && sign!=-1) || !available()) return;
        var fix=gps.trackingFix(at);
        message="Waiting to adjust tilt";
        tap=new Tap(sign,at,fix!=null && fix.inRange()?fix.packet():null,gps.generation(),degrees,gps.simulating(),Action.STEP);
    }
    private void finish(String text) { message=text; started=logged=false; tap=null; changed.run(); }
    private static Gpf.Fix usable(Gpf gps,GoTo mount) throws IOException {
        var f=gps.trackingFix(mount.time());
        if(f==null || !f.inRange()) throw new IOException("No fresh GPS fix in range");
        return f;
    }
    boolean poll(GoTo mount,Gpf gps,GoTo.Reference ref,int cpr,int period,LtfSimulation simulation,boolean mayStart,
                 BooleanSupplier active,Runnable requestTiltStop) {
        if(saving!=null) { if(saving.isDone()) finishSave(mount.trace,gps); return true; }
        var t=tap;
        if(preview!=null && !gps.simulating()) {
            mount.trace.event("ltf_sim_tilt_discard","packet",preview.packet,"reason","simulation ended");
            preview=null;
            message="Simulation tilt discarded";
            changed.run();
        }
        // While inspecting the framing, suppress automatic tilt back to the saved height.
        if(t==null) return pending();
        try {
            if(!logged) {
                if(t.simulation) simulation.tiltReading(null);
                logRequest(mount.trace,t);
                logged=true;
            }
            if(t.packet==null || !physical.getAsBoolean() || gps.generation()!=t.generation || !active.getAsBoolean())
                throw new IOException("No valid live GPS reference");
            if(mount.time()-t.at>=10000) throw new IOException("Timed out waiting for tilt");
            var f=usable(gps,mount);
            if(t.simulation!=gps.simulating() || (t.simulation && f.packet()!=t.packet))
                throw new IOException("Calibration target changed");
            if((!mayStart && !started) || mount.moving(2)) return true;
            var sample=mount.readEncoder(2);
            f=usable(gps,mount);
            double range=Geo.distance(ref.pivot().lat(),ref.pivot().lon(),f.raw().lat(),f.raw().lon());
            if(!started && t.action!=Action.APPLY) {
                goal=t.action==Action.CANCEL?preview.origin:
                    TargetElevationCheck.tiltStep(ref,sample.count(),cpr,range,t.sign*t.degrees);
                if(t.action==Action.CANCEL && goal==sample.count()) {
                    simulation.tiltReading(sample.count());
                    restored(mount.trace,t,sample.count());
                    return true;
                }
                mount.setPositionMode(2,"2",GoTo.delta(goal,sample.count()));
                mount.setStepPeriod(2,period);
                mount.setAbsoluteTarget(2,goal);
                usable(gps,mount);
                if(!active.getAsBoolean() || !physical.getAsBoolean()) throw new IOException("LTF stopped or GPS source changed");
                if(t.simulation && preview==null) preview=new Preview(f.packet(),sample.count());
                started=true; sent=mount.time();
                mount.startAxis(2,null);
                mount.trace.event("ltf_tilt_nudge_start","packet",f.packet(),"rangeM",range,"fromCount",sample.count(),"targetCount",goal);
                message=t.action==Action.CANCEL?"Restoring original tilt":"Adjusting tilt"; changed.run();
                return true;
            }
            int tolerance=Math.max(1,(int)(cpr*0.005/360));
            if(started && Math.abs(GoTo.delta(goal,sample.count()))>tolerance) {
                if(mount.time()-sent<2000) return true;
                throw new IOException("Tilt stopped short of the requested position");
            }
            if(t.simulation) simulation.tiltReading(sample.count());
            if(t.action==Action.CANCEL) {
                restored(mount.trace,t,sample.count());
                return true;
            }
            double previous=gps.targetElevation();
            double height=Math.rint(TargetElevationCheck.height(ref,sample.count(),cpr,range)*1000)/1000;
            if(!active.getAsBoolean() || !physical.getAsBoolean()) throw new IOException("LTF stopped or GPS source changed");
            if(t.simulation && t.action==Action.STEP) {
                mount.trace.event("ltf_sim_tilt_preview","packet",t.packet,"rangeM",range,
                    "originalCount",preview.origin,"encoderCount",sample.count(),"previewM",height,"savedM",previous);
                finish("Preview · "+LiveGpsSource.formatMetres(height)+" m · Unsaved");
                return true;
            }
            measured=new Measured(t,f.packet(),range,sample.count(),sample.timeMs(),previous,height);
            message="Saving Target elevation (m)"; changed.run();
            saving=CompletableFuture.supplyAsync(()->{
                try {
                    if(!active.getAsBoolean() || !physical.getAsBoolean() || t.generation!=gps.generation())
                        throw new IOException("LTF stopped or GPS source changed");
                    save.measured(previous,new TargetElevationCheck.Confirmation(height,range));
                    return null;
                } catch(Exception failure) { return failure.toString(); }
            },writer);
            if(saving.isDone()) finishSave(mount.trace,gps);
        } catch(Exception failure) {
            if(started)requestTiltStop.run();
            String why=failure.getMessage()==null?failure.toString():failure.getMessage();
            mount.trace.event("ltf_tilt_height_not_saved","tapMs",t.at,"tapPacket",t.packet,"reason",why);
            finish("Tilt adjustment not saved · "+why);
        }
        return true;
    }
    private void restored(GoTo.Trace log,Tap t,int count) {
        log.event("ltf_sim_tilt_cancel","packet",t.packet,"originalCount",preview.origin,"encoderCount",count);
        preview=null;
        finish("Original tilt restored · No change saved");
    }
    private static void logRequest(GoTo.Trace log,Tap t) {
        if(t.action==Action.STEP)
            log.event("ltf_tilt_tap","tapMs",t.at,"packet",t.packet,"direction",t.sign>0?"up":"down","degrees",t.degrees,"simulation",t.simulation);
        else log.event("ltf_sim_tilt_decision","tapMs",t.at,"packet",t.packet,"action",t.action.name());
    }
    private void finishSave(GoTo.Trace log,Gpf gps) {
        var m=measured; String error=saving.join();
        saving=null; measured=null;
        log.event(error==null?"ltf_tilt_height_saved":"ltf_tilt_height_not_saved",
            "tapPacket",m.tap.packet,"packet",m.packet,"rangeM",m.range,"encoderCount",m.count,
            "readMs",m.readMs,"previousM",m.previous,"heightM",m.height,"reason",error);
        if(error==null) {
            gps.setTargetElevation(m.height);
            preview=null;
        }
        finish(error==null?"Saved Target elevation (m) · "+LiveGpsSource.formatMetres(m.height)+" m":"Tilt adjustment not saved · "+error);
    }
    void close(GoTo.Trace log,Gpf gps) {
        if(saving!=null) finishSave(log,gps);
        if(preview!=null) {
            log.event("ltf_sim_tilt_discard","packet",preview.packet,"reason","Tracking ended");
            preview=null;
        }
        var t=tap;
        if(t!=null) {
            if(!logged) logRequest(log,t);
            log.event("ltf_tilt_height_not_saved","tapMs",t.at,"tapPacket",t.packet,"reason","Tracking ended");
            finish("Tilt adjustment not saved · Tracking ended");
        }
    }
}
