package au.com.gildo.fm;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.concurrent.*;

/** Optional live trim. The mount worker advances one phase per poll without waiting on the motor. */
final class LtfTiltAdjustment {
    interface Save { void measured(double previous, TargetElevationCheck.Confirmation result) throws Exception; }
    private record Tap(int sign,long at,Long packet,long generation) {}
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
    synchronized void request(int sign,long at,Gpf gps) {
        if((sign!=1 && sign!=-1) || !available()) return;
        var fix=gps.fresh(at);
        message="Waiting to adjust tilt";
        tap=new Tap(sign,at,fix!=null && fix.inRange()?fix.packet():null,gps.generation());
    }
    private void finish(String text) { message=text; started=logged=false; tap=null; changed.run(); }
    private static Gpf.Fix usable(Gpf gps,GoTo mount) throws IOException {
        var f=gps.fresh(mount.time());
        if(f==null || !f.inRange()) throw new IOException("No fresh GPS fix in range");
        return f;
    }
    boolean poll(GoTo mount,Gpf gps,GoTo.Reference ref,int cpr,int period,boolean mayStart,
                 BooleanSupplier active,Runnable requestTiltStop) {
        if(saving!=null) { if(saving.isDone()) finishSave(mount.trace,gps); return true; }
        var t=tap;
        if(t==null)return false;
        try {
            if(!logged) {
                mount.trace.event("ltf_tilt_tap","tapMs",t.at,"packet",t.packet,"direction",t.sign>0?"up":"down");
                logged=true;
            }
            if(t.packet==null || !physical.getAsBoolean() || gps.generation()!=t.generation || !active.getAsBoolean())
                throw new IOException("No valid live GPS reference");
            if(mount.time()-t.at>=10000) throw new IOException("Timed out waiting for tilt");
            var f=usable(gps,mount);
            if((!mayStart && !started) || mount.moving(2)) return true;
            var sample=mount.readEncoder(2);
            f=usable(gps,mount);
            double range=Geo.distance(ref.pivot().lat(),ref.pivot().lon(),f.raw().lat(),f.raw().lon());
            if(!started) {
                goal=TargetElevationCheck.requestedCount(t.sign>0?TargetElevationCheck.Action.TILT_UP:TargetElevationCheck.Action.TILT_DOWN,
                    false,ref,sample.count(),cpr,range,gps.targetElevation());
                mount.setPositionMode(2,"2",GoTo.delta(goal,sample.count()));
                mount.setStepPeriod(2,period);
                mount.setAbsoluteTarget(2,goal);
                usable(gps,mount);
                if(!active.getAsBoolean() || !physical.getAsBoolean()) throw new IOException("LTF stopped or GPS source changed");
                started=true; sent=mount.time();
                mount.startAxis(2,null);
                mount.trace.event("ltf_tilt_nudge_start","packet",f.packet(),"rangeM",range,"fromCount",sample.count(),"targetCount",goal);
                message="Adjusting tilt"; changed.run();
                return true;
            }
            int tolerance=Math.max(1,(int)(cpr*0.005/360));
            if(Math.abs(GoTo.delta(goal,sample.count()))>tolerance) {
                if(mount.time()-sent<2000) return true;
                throw new IOException("Tilt stopped short of the requested position");
            }
            double previous=gps.targetElevation();
            double height=Math.rint(TargetElevationCheck.height(ref,sample.count(),cpr,range)*1000)/1000;
            if(!active.getAsBoolean() || !physical.getAsBoolean()) throw new IOException("LTF stopped or GPS source changed");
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
    private void finishSave(GoTo.Trace log,Gpf gps) {
        var m=measured; String error=saving.join();
        saving=null; measured=null;
        log.event(error==null?"ltf_tilt_height_saved":"ltf_tilt_height_not_saved",
            "tapPacket",m.tap.packet,"packet",m.packet,"rangeM",m.range,"encoderCount",m.count,
            "readMs",m.readMs,"previousM",m.previous,"heightM",m.height,"reason",error);
        if(error==null) gps.setTargetElevation(m.height);
        finish(error==null?"Saved Target elevation (m) · "+LiveGpsSource.formatMetres(m.height)+" m":"Tilt adjustment not saved · "+error);
    }
    void close(GoTo.Trace log,Gpf gps) {
        if(saving!=null) { finishSave(log,gps); return; }
        var t=tap;
        if(t!=null) {
            if(!logged) log.event("ltf_tilt_tap","tapMs",t.at,"packet",t.packet,"direction",t.sign>0?"up":"down");
            log.event("ltf_tilt_height_not_saved","tapMs",t.at,"tapPacket",t.packet,"reason","Tracking ended");
            finish("Tilt adjustment not saved · Tracking ended");
        }
    }
}
