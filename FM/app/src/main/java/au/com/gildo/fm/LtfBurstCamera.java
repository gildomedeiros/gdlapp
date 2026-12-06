package au.com.gildo.fm;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One live Canon burst session. Aiming only publishes demand. All camera I/O is serial here. */
final class LtfBurstCamera {
    static final String DRIVE="/shooting/settings/drive", SHUTTER="/shooting/control/shutterbutton/manual";
    interface Exchange { JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed) throws Exception; }
    private record Event(String name,Object[] fields) {}
    final LtfBurstPolicy policy;
    private final Exchange camera;
    private final LongSupplier clock;
    private final boolean autofocusAtStart;
    private final ConcurrentLinkedQueue<Event> events=new ConcurrentLinkedQueue<>();
    private final ScheduledExecutorService io=Executors.newSingleThreadScheduledExecutor(r->new Thread(r,"LTF-photo"));
    private volatile boolean closing;
    private volatile ConnectionFlag status=ConnectionFlag.pending("Burst photos · preparing Canon");
    // Only the camera worker touches these fields.
    private boolean ready,restore,releaseRequired,uncertain;
    private String original,drive;
    private long nextTry;
    private int acknowledged;
    private volatile String cleanupWarning="";
    String cleanupWarning() { return cleanupWarning; }
    private LtfBurstPolicy.Burst pressed;
    LtfBurstCamera(LtfBurstPolicy policy,Exchange camera,LongSupplier clock,boolean autofocusAtStart) {
        this.policy=policy; this.camera=camera; this.clock=clock;
        this.autofocusAtStart=autofocusAtStart;
    }
    void start() { io.scheduleWithFixedDelay(this::tick,0,40,TimeUnit.MILLISECONDS); }
    ConnectionFlag status() { return status; }
    private void note(String name,Object... fields) {
        Object[] v=java.util.Arrays.copyOf(fields,fields.length+4);
        v[fields.length]="actionMs";v[fields.length+1]=clock.getAsLong();
        v[fields.length+2]="wallTimeMs";v[fields.length+3]=System.currentTimeMillis();
        events.add(new Event("ltf_burst_"+name,v));
    }
    void drain(GoTo.Trace log) { for(Event e;(e=events.poll())!=null;) log.event(e.name(),e.fields()); }
    void fix(long now,Gpf.Fix f,double speed,double gap,boolean wave,GoTo.Trace log) {
        if(closing) return;
        var before=policy.latest();
        var b=policy.fix(now,f.received(),f.packet(),f.inRange(),speed,gap,wave);
        if(b!=null) log.event(before==null || before.id()!=b.id()?"ltf_burst_trigger":"ltf_burst_extend",
            "burstId",b.id(),"packet",f.packet(),"receivedMs",f.received(),"trigger",b.trigger(),"groundKmh",speed,
            "realGapM",Double.isFinite(gap)?gap:null,"untilMs",b.until(),"wallTimeMs",System.currentTimeMillis());
    }
    static String bestDrive(JSONObject reply) throws Exception {
        JSONArray choices=reply.optJSONArray("ability");
        for(String v:new String[]{"cont_super_hi","highspeed","continuous","lowspeed","silent_continuous"}) {
            if(v.equals(reply.optString("value"))) return v;
            for(int i=0;choices!=null && i<choices.length();i++) if(v.equals(choices.optString(i))) return v;
        }
        throw new IOException("No continuous drive advertised. Select a still-photo mode on the Canon.");
    }
    private boolean active(long id) {
        var b=policy.latest();
        return !closing && b!=null && b.id()==id && clock.getAsLong()<b.until();
    }
    private void prepare() throws Exception {
        JSONObject state=camera.call("GET",DRIVE,null,()->!closing);
        String current=state.getString("value");
        if(original==null) original=current;
        drive=bestDrive(state);
        if(!drive.equals(current)) {
            restore=true; // A lost PUT reply can still mean the setting changed.
            camera.call("PUT",DRIVE,new JSONObject().put("value",drive),()->!closing);
            if(!drive.equals(camera.call("GET",DRIVE,null,()->!closing).optString("value")))
                throw new IOException("Continuous drive change unconfirmed");
        }
        ready=true;
        status=ConnectionFlag.good("Burst photos ready · "+drive);
        note("ready","drive",drive,"previousDrive",original);
    }
    private void release(String reason) throws Exception {
        var b=pressed;
        note("release_sent","burstId",b.id(),"packet",b.lastFix(),"reason",reason);
        JSONObject reply=camera.call("POST",SHUTTER,new JSONObject().put("action","release").put("af",false),()->true);
        releaseRequired=uncertain=false;pressed=null;
        note("release_ack","burstId",b.id(),"packet",b.lastFix(),"reason",reason,"httpStatus",200,"response",reply.toString());
        status=ConnectionFlag.good("Burst photos ready · "+drive);
    }
    void tick() {
        if(clock.getAsLong()<nextTry) return;
        try {
            var b=policy.latest();
            if(releaseRequired) {
                if(b!=null && b.id()==pressed.id()) pressed=b;
                if(uncertain || !active(pressed.id())) release(closing?"session_end":uncertain?"press_unconfirmed":"hold_expired");
                return;
            }
            if(closing) return;
            if(!ready) prepare();
            b=policy.latest();
            if(b==null || !active(b.id())) return;
            final long id=b.id();
            pressed=b;releaseRequired=uncertain=true;
            JSONObject press=new JSONObject().put("action","full_press").put("af",autofocusAtStart);
            note("press_sent","burstId",id,"packet",b.lastFix(),"firstFix",b.firstFix(),"trigger",b.trigger(),"groundKmh",b.speed(),"af",autofocusAtStart);
            JSONObject reply=camera.call("POST",SHUTTER,press,()->active(id));
            uncertain=false; acknowledged++;
            status=ConnectionFlag.good("Burst photos · shutter held · #"+id);
            note("press_ack","burstId",id,"packet",b.lastFix(),"httpStatus",200,"response",reply.toString());
        } catch(Exception failure) {
            nextTry=clock.getAsLong()+(releaseRequired?200:2000);
            status=ConnectionFlag.failed("Burst photos · "+failure.getMessage());
            note("error","burstId",pressed==null?null:pressed.id(),"packet",pressed==null?null:pressed.lastFix(),
                "releasePending",releaseRequired,"reason",failure.toString());
        }
    }
    void cancel() { closing=true; }
    // Called after mount cleanup. Never waits on the tracking loop or on the UI.
    void finish(GoTo.Trace log) {
        cancel();
        var done=io.submit(()->{
            for(int i=0;releaseRequired && i<3;i++) try { release("session_end"); }
            catch(Exception e) { note("release_failed","attempt",i+1,"reason",e.toString()); }
            if(restore && !releaseRequired) try {
                // Restore only a drive mode this session selected.
                String actual=camera.call("GET",DRIVE,null,()->true).optString("value");
                if(drive.equals(actual)) camera.call("PUT",DRIVE,new JSONObject().put("value",original),()->true);
                note("drive_cleanup","observed",actual,"original",original);
            } catch(Exception e) {
                cleanupWarning="Check Canon drive mode · restoration unconfirmed";
                note("drive_restore_failed","reason",e.toString());
            }
            if(releaseRequired) cleanupWarning="Check Canon shutter · release unconfirmed";
            if(cleanupWarning.isEmpty() && acknowledged==0) cleanupWarning="No photo burst acknowledged";
            note("end","releaseConfirmed",!releaseRequired,"pressAcknowledgements",acknowledged,"warning",cleanupWarning);
        });
        io.shutdown();
        boolean interrupted=Thread.interrupted();
        try {
            for(;;) try { done.get(); break; }
            catch(InterruptedException e) { interrupted=true; }
            catch(ExecutionException e) { note("cleanup_error","reason",e.toString()); break; }
        } finally { drain(log); if(interrupted) Thread.currentThread().interrupt(); }
    }
}
