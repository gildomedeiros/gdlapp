package au.com.gildo.fm;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** One live Canon burst session. Aiming only publishes demand. All camera I/O is serial here. */
final class LtfBurstCamera {
    static final String DRIVE="/shooting/settings/drive", SHUTTER="/shooting/control/shutterbutton/manual";
    static final String MOVIE_MODE="/shooting/control/moviemode";
    interface VideoStopCheck { void verify() throws IOException; }
    static final class SetupRequiresAction extends IOException {
        SetupRequiresAction(String message) { super(message); }
    }
    interface Exchange {
        JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed,Runnable beforeBodyWrite) throws Exception;
        default JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed) throws Exception {
            return call(method,path,body,allowed,()->{});
        }
    }
    private static final long SHUTTER_RETRY_MS=200;
    private record Event(String name,Object[] fields) {}
    final LtfBurstPolicy policy;
    private final Exchange camera;
    private final LongSupplier clock;
    private final boolean autofocusAtStart;
    private final VideoStopCheck previousVideo;
    private final Consumer<LtfBurstCamera> resumeZoom;
    private final Semaphore lensAccess=new Semaphore(1);
    private String zoomWait;
    private volatile boolean setupPaused;
    private final java.util.concurrent.atomic.AtomicBoolean retryRequested=new java.util.concurrent.atomic.AtomicBoolean();
    private int setupRejections;
    private final ConcurrentLinkedQueue<Event> events=new ConcurrentLinkedQueue<>();
    private final ScheduledExecutorService io=Executors.newSingleThreadScheduledExecutor(r->new Thread(r,"LTF-photo"));
    private volatile boolean closing;
    private volatile ConnectionFlag status=ConnectionFlag.pending("Burst photos · preparing Canon");
    private volatile boolean ready,releaseRequired;
    private boolean movieModeOff,restore,uncertain;
    private String original,drive;
    private long nextTry;
    private int acknowledged;
    private volatile String cleanupWarning="";
    String cleanupWarning() { return cleanupWarning; }
    private LtfBurstPolicy.Burst pressed;
    LtfBurstCamera(LtfBurstPolicy policy,Exchange camera,LongSupplier clock,boolean autofocusAtStart,
                   VideoStopCheck previousVideo,Consumer<LtfBurstCamera> resumeZoom) {
        this.policy=policy; this.camera=camera; this.clock=clock;
        this.autofocusAtStart=autofocusAtStart;
        this.previousVideo=previousVideo;
        this.resumeZoom=resumeZoom;
    }
    boolean canRetrySetup() { return setupPaused && !closing && !retryRequested.get(); }
    void retrySetup() {
        if(canRetrySetup()) retryRequested.set(true);
    }
    void start() { io.scheduleWithFixedDelay(this::tick,0,40,TimeUnit.MILLISECONDS); }
    ConnectionFlag status() { return status; }
    private String zoomWaitReason() {
        if(closing) return "session ending";
        if(!ready) return "burst setup";
        if(releaseRequired) return "waiting for shutter release";
        var demand=policy.latest();
        return demand!=null && clock.getAsLong()<demand.until()?"burst pending":null;
    }
    // Called on the zoom worker. Emit transitions once, even if many polls are deferred.
    synchronized boolean zoomAllowed() {
        String reason=zoomWaitReason();
        if(!java.util.Objects.equals(zoomWait,reason)) {
            note(reason==null?"zoom_resumed":"zoom_deferred","reason",reason==null?zoomWait:reason);
            zoomWait=reason;
        }
        return reason==null;
    }
    boolean beginZoom() {
        if(!zoomAllowed() || !lensAccess.tryAcquire()) return false;
        if(zoomAllowed()) return true;
        endZoom();
        return false;
    }
    void endZoom() { lensAccess.release(); }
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
        throw new SetupRequiresAction("No continuous drive advertised. Select a still-photo mode on the Canon.");
    }
    private boolean active(long id) {
        var b=policy.latest();
        return !closing && b!=null && b.id()==id && clock.getAsLong()<b.until();
    }
    private void verifyStillMode() throws Exception {
        previousVideo.verify();
        String mode=camera.call("GET",MOVIE_MODE,null,()->!closing).getString("status");
        if("on".equals(mode)) {
            note("movie_mode_off_requested");
            camera.call("POST",MOVIE_MODE,new JSONObject().put("action","off"),()->!closing);
            mode=camera.call("GET",MOVIE_MODE,null,()->!closing).getString("status");
        }
        if("on".equals(mode)) throw new SetupRequiresAction("Canon Movie Mode is still on. Select a still-photo mode on the Canon.");
        if(!"off".equals(mode)) throw new IOException("Canon Movie Mode OFF unconfirmed");
        movieModeOff=true;
        note("movie_mode_checked","status",mode);
    }
    private void prepare() throws Exception {
        if(!movieModeOff) verifyStillMode();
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
        status=ConnectionFlag.good("Burst photos ready · "+drive);
        note("ready","drive",drive,"previousDrive",original);
        ready=true;
        if(zoomWaitReason()==null) resumeZoom.accept(this);
    }
    private void release(String reason) throws Exception {
        var b=pressed;
        note("release_sent","burstId",b.id(),"packet",b.lastFix(),"reason",reason);
        JSONObject reply=camera.call("POST",SHUTTER,new JSONObject().put("action","release").put("af",false),()->true);
        note("release_ack","burstId",b.id(),"packet",b.lastFix(),"reason",reason,"httpStatus",200,"response",reply.toString());
        uncertain=false;pressed=null;releaseRequired=false;
        status=ConnectionFlag.good("Burst photos ready · "+drive);
        if(zoomWaitReason()==null) resumeZoom.accept(this);
    }
    private void press(LtfBurstPolicy.Burst burst) throws Exception {
        long id=burst.id();
        JSONObject body=new JSONObject().put("action","full_press").put("af",autofocusAtStart);
        pressed=burst;
        note("press_attempt","burstId",id,"packet",burst.lastFix(),"firstFix",burst.firstFix());
        JSONObject reply=camera.call("POST",SHUTTER,body,()->active(id),()->{
            // From the first possible body byte onward a lost reply requires a release.
            uncertain=true;
            releaseRequired=true;
            note("press_sent","burstId",id,"packet",burst.lastFix(),"firstFix",burst.firstFix(),
                    "trigger",burst.trigger(),"groundKmh",burst.speed(),"af",autofocusAtStart);
        });
        uncertain=false;
        acknowledged++;
        status=ConnectionFlag.good("Burst photos · shutter held · #"+id);
        note("press_ack","burstId",id,"packet",burst.lastFix(),"httpStatus",200,"response",reply.toString());
    }
    void tick() {
        if(retryRequested.getAndSet(false) && !closing) {
            setupPaused=false;
            setupRejections=0;
            nextTry=0;
            status=ConnectionFlag.pending("Preparing burst photos");
            note("setup_retry");
        }
        if(setupPaused || clock.getAsLong()<nextTry) return;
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
            if(!lensAccess.tryAcquire()) return; // An admitted zoom request may finish.
            try {
                if(active(b.id())) press(b);
            } finally { lensAccess.release(); }
        } catch(Exception failure) {
            // A camera rejection can mean the physical dial changed. Verify the mode again.
            if(!ready && failure instanceof SetupRequiresAction) movieModeOff=false;
            if(!ready && !closing && failure instanceof SetupRequiresAction && ++setupRejections>=2) {
                setupPaused=true;
                status=ConnectionFlag.failed("Burst not ready · "+failure.getMessage());
                note("setup_paused","reason",failure.toString(),"attempts",setupRejections);
                return;
            }
            if(!(failure instanceof SetupRequiresAction)) setupRejections=0;
            nextTry=clock.getAsLong()+(pressed!=null?SHUTTER_RETRY_MS:2000);
            status=ConnectionFlag.failed("Burst photos · "+failure.getMessage());
            if(!ready && !closing) note("setup_retry_scheduled","stage",movieModeOff?"continuous_drive":"video_stop_or_movie_mode",
                    "reason",failure.toString(),"delayMs",2000);
            note("error","burstId",pressed==null?null:pressed.id(),"packet",pressed==null?null:pressed.lastFix(),
                "releasePending",releaseRequired,"reason",failure.toString());
            if(pressed!=null && !releaseRequired) {
                note("press_not_sent","burstId",pressed.id(),"packet",pressed.lastFix(),"reason",failure.toString(),
                        "burstStillActive",active(pressed.id()));
                pressed=null;
            }
        }
    }
    void cancel() { closing=true; }
    // Called after mount cleanup. Never waits on the tracking loop or on the UI.
    void finish(GoTo.Trace log) {
        cancel();
        var done=io.submit(()->{
            lensAccess.acquireUninterruptibly();
            try { cleanUp(); } finally { lensAccess.release(); }
        });
        io.shutdown();
        boolean interrupted=Thread.interrupted();
        try {
            for(;;) try { done.get(); break; }
            catch(InterruptedException e) { interrupted=true; }
            catch(ExecutionException e) { note("cleanup_error","reason",e.toString()); break; }
        } finally { drain(log); if(interrupted) Thread.currentThread().interrupt(); }
    }
    private void cleanUp() {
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
    }
}
