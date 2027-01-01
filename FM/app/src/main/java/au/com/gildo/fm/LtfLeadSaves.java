package au.com.gildo.fm;

import java.util.concurrent.*;
import java.util.function.Consumer;

/** Ordered settings-file writes off the mount and UI threads. Trace writes stay on the mount worker. */
final class LtfLeadSaves {
    interface Store { void write(String action,Gpf.AimOptions selection) throws Exception; }
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private final ConcurrentLinkedQueue<Consumer<GoTo.Trace>> results=new ConcurrentLinkedQueue<>();
    private final Store store;
    private final Consumer<String> show;
    LtfLeadSaves(Store store,Consumer<String> show) { this.store=store; this.show=show; }
    static void patch(String[] v,String action,Gpf.AimOptions o) {
        if(action.equals("enable") || action.equals("disable")) v[FmService.LTF_USE_LEAD]=Boolean.toString(o.useLead());
        else if(action.equals("enable after takeoff") || action.equals("disable after takeoff")) v[FmService.LTF_WAVE_LEAD]=o.leadAfterTakeoff()?"1":"0";
        else if(action.equals("increase") || action.equals("decrease")) v[FmService.LTF_LEAD]=LiveGpsSource.formatMetres(o.leadM());
        else if(action.equals("GOTOF opposite") || action.equals("GOTOF same"))
            v[FmService.LTF_GOTO_OPPOSITE]=o.oppositeGoto()?"1":"0";
        else v[FmService.LTF_RIDE_PAN]=Gpf.RidePan.valueOf(action).name();
    }
    Executor executor() { return writer; }
    void submit(String action,Gpf.AimOptions o) {
        if(action.equals("switch side"))return;
        writer.execute(()->{
            String error=null;
            try { store.write(action,o); }
            catch(Exception ex) { error=ex.toString(); show.accept("LTF lead change not saved · "+error); }
            String reason=error;
            results.add(log->log.event(reason==null?"ltf_lead_saved":"ltf_lead_not_saved",
                "action",action,"selectionId",o.revision(),"selectedLeadM",o.leadM(),
                "useLead",o.useLead(),"enableLeadAfterTakeoff",o.leadAfterTakeoff(),"reason",reason));
        });
    }
    void submitSimulation(int index,double value,Callable<Void> save) {
        writer.execute(()->{
            try {
                save.call();
                results.add(log->log.event("ltf_sim_saved","setting",FmService.KEYS[index],"value",value));
            } catch(Exception failure) {
                String reason=failure.toString();
                show.accept(FmService.KEYS[index]+" not saved · "+reason);
                results.add(log->log.event("ltf_sim_not_saved","setting",FmService.KEYS[index],"value",value,"reason",reason));
            }
        });
    }
    void submitZoom(int slot,int direction,long pressedMs,Callable<String> save) {
        writer.execute(()->{
            try {
                String scales=save.call();
                var array=scales==null?null:new org.json.JSONArray(scales);
                results.add(log->log.event(array==null?"ltf_zoom_scale_limit":"ltf_zoom_scale_saved",
                    "slot",slot+1,"step",direction/10.0,"pressedMs",pressedMs,"canonZoomScales",array));
            } catch(Exception failure) {
                String reason=failure.toString();
                show.accept("LTF zoom scale could not be saved · "+reason);
                results.add(log->log.event("ltf_zoom_scale_not_saved","slot",slot+1,"step",direction/10.0,
                    "pressedMs",pressedMs,"reason",reason));
            }
        });
    }
    void drain(GoTo.Trace log) {
        Consumer<GoTo.Trace> event;
        while((event=results.poll())!=null) event.accept(log);
    }
    void finish(GoTo.Trace log) throws InterruptedException {
        writer.shutdown();
        while(!writer.awaitTermination(1,TimeUnit.SECONDS)) { /* motors have already stopped */ }
        drain(log);
    }
}
