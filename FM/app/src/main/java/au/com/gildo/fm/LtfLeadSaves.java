package au.com.gildo.fm;

import java.util.concurrent.*;
import java.util.function.Consumer;

/** Ordered settings-file writes off the mount and UI threads. Trace writes stay on the mount worker. */
final class LtfLeadSaves {
    interface Store { void write(String action,Gpf.AimOptions selection) throws Exception; }
    private record Result(String action,Gpf.AimOptions selection,String error) {}
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private final ConcurrentLinkedQueue<Result> results=new ConcurrentLinkedQueue<>();
    private final Store store;
    private final Consumer<String> show;
    LtfLeadSaves(Store store,Consumer<String> show) { this.store=store; this.show=show; }
    static void patch(String[] v,String action,Gpf.AimOptions o) {
        if(action.equals("enable") || action.equals("disable")) v[FmService.LTF_USE_LEAD]=Boolean.toString(o.useLead());
        else if(action.equals("enable after takeoff") || action.equals("disable after takeoff")) v[FmService.LTF_WAVE_LEAD]=o.leadAfterTakeoff()?"1":"0";
        else if(action.equals("increase") || action.equals("decrease")) v[FmService.LTF_LEAD]=LiveGpsSource.formatMetres(o.leadM());
        else throw new IllegalArgumentException(action);
    }
    Executor executor() { return writer; }
    void submit(String action,Gpf.AimOptions o) {
        if(action.equals("switch side"))return;
        writer.execute(()->{
            String error=null;
            try { store.write(action,o); }
            catch(Exception ex) { error=ex.toString(); show.accept("LTF lead change not saved · "+error); }
            results.add(new Result(action,o,error));
        });
    }
    void drain(GoTo.Trace log) {
        Result r;
        while((r=results.poll())!=null) log.event(r.error==null?"ltf_lead_saved":"ltf_lead_not_saved",
            "action",r.action,"selectionId",r.selection.revision(),"selectedLeadM",r.selection.leadM(),
            "useLead",r.selection.useLead(),"enableLeadAfterTakeoff",r.selection.leadAfterTakeoff(),"reason",r.error);
    }
    void finish(GoTo.Trace log) throws InterruptedException {
        writer.shutdown();
        while(!writer.awaitTermination(1,TimeUnit.SECONDS)) { /* motors have already stopped */ }
        drain(log);
    }
}
