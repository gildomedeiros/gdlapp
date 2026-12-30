package au.com.gildo.fm;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/** Only the LTF tracking worker changes the GTi output. The zoom worker may read its state. */
final class LtfSnapShutter {
    private enum State { OFF, ON, UNKNOWN }
    private static final long RETRY_MS=500;
    private final LtfBurstPolicy policy;
    private final GoTo mount;
    private final Consumer<LtfSnapShutter> resumeZoom;
    private volatile State state=State.OFF;
    private volatile boolean closing;
    private volatile ConnectionFlag status=ConnectionFlag.good("SNAP ON GTI · ready");
    private LtfBurstPolicy.Burst current;
    private LtfPostRideAim postAim;
    static final long STARTUP_HOLD_MS=500;
    private volatile boolean startupPending;
    private volatile long startupUntil=-1;
    private boolean startupHeld;
    private long retryAt;
    void queueStartupTest() {
        startupPending=true;
        mount.trace.event("ltf_snap_startup_test","holdMs",STARTUP_HOLD_MS,"actionMs",mount.time(),
            "wallTimeMs",System.currentTimeMillis());
    }
    private int presses;
    private String warning="";
    private record ZoomEvent(boolean resumed,String reason,long at,long wall) {}
    private final ConcurrentLinkedQueue<ZoomEvent> zoomEvents=new ConcurrentLinkedQueue<>();
    private String zoomWait;

    LtfSnapShutter(GoTo mount,LtfBurstPolicy policy,Consumer<LtfSnapShutter> resumeZoom) {
        this.mount=mount;
        this.policy=policy;
        this.resumeZoom=resumeZoom;
    }

    ConnectionFlag status() { return status; }
    void enablePostAim(LtfStages stages,long holdMs,double tolerance) {
        if(holdMs<=0 || stages.config.postMs()<=0) return;
        postAim=new LtfPostRideAim(mount.trace,holdMs,tolerance);
        stages.postAim(postAim);
    }

    boolean waitingForPostAim() { return postAim!=null && postAim.pending(); }

    // Called after checking all normal triggers, outside the motor command sequences.
    void checkPostAim(Gpf.Fix fix,GoTo.PanSample sample,double heading,double gap) {
        long now=mount.time();
        if(!waitingForPostAim() || closing || !postAim.ready(now,fix,sample,gap)) return;
        if(state!=State.OFF || now<retryAt || needsService()) return;
        current=postAim.start(policy,now,fix,sample,heading,gap);
        send(true,LtfPostRideAim.TRIGGER);
        if(state!=State.ON) postAim.finish(mount.time(),"SNAP ON unconfirmed");
        if(state==State.OFF) current=null;
    }

    void releaseExpiredTest() {
        if(postAim!=null && current!=null && LtfPostRideAim.TRIGGER.equals(current.trigger())
                && mount.time()>=postAim.until()) releaseIfDue();
    }
    String cleanupWarning() { return warning; }
    boolean released() { return state==State.OFF; }
    private final java.util.ArrayDeque<Long> phoneTaps=new java.util.ArrayDeque<>();

    synchronized void queuePhoneTap(long at) {
        if(!closing) {
            phoneTaps.addLast(at);
            notifyAll();
        }
    }

    synchronized int idleWaitMs(int max) {
        if(!phoneTaps.isEmpty()) return 0;
        if(postAim!=null && postAim.until()>=0)
            max=(int)Math.max(0,Math.min(max,postAim.until()-mount.time()));
        return startupUntil<0?max:(int)Math.max(0,Math.min(max,startupUntil-mount.time()));
    }

    synchronized boolean needsService() {
        return !phoneTaps.isEmpty() || state==State.UNKNOWN || (state==State.ON)!=wanted();
    }

    void servicePhoneTapsWhileIdle(long ms) throws InterruptedException {
        // Wake the shutter promptly without moving the next pan/tilt polling deadline forward.
        long end=System.nanoTime()+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(ms);
        while(!closing) {
            synchronized(this) {
                long remaining=end-System.nanoTime();
                if(startupUntil>=0) remaining=Math.min(remaining,
                    java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(startupUntil-mount.time()));
                if(postAim!=null && postAim.until()>=0) remaining=Math.min(remaining,
                    java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(postAim.until()-mount.time()));
                if(remaining<=0 || closing) return;
                if(phoneTaps.isEmpty()) {
                    java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this,remaining);
                    continue;
                }
            }
            pressIfDue();
        }
    }

    synchronized void cancel() { closing=true; notifyAll(); }

    private void drainPhoneTaps(long through) {
        while(true) {
            Long at;
            synchronized(this) {
                at=phoneTaps.peekFirst();
                if(at==null || at>through) return;
                phoneTaps.removeFirst();
            }
            tap("phone_button",at,null);
        }
    }

    static boolean receiverEvent(GoTo.Trace log,LtfSnapShutter shutter,Gpf gps,String line,long at,LoRaEvents.Event event,String outcome) {
        if(shutter!=null) shutter.drainPhoneTaps(at);
        gps.advance(at);
        boolean mapped="single_tap".equals(outcome) || "double_tap".equals(outcome);
        String result=mapped?(at<gps.rideUntil()?"ride_already_open":"armed"):outcome;
        log.event("ltf_lora_event","wire",line,"receivedMs",at,"eventType",event==null?null:event.type(),
            "deviceId",event==null?null:event.key().device(),"bootId",event==null?null:event.key().boot(),
            "eventNumber",event==null?null:event.key().number(),"senderMs",event==null?null:event.senderMs(),
            "outcome",result,"wallTimeMs",System.currentTimeMillis());
        if(mapped) {
            gps.tapTakeoff(at,event.type(),event.key());
            if(shutter!=null) shutter.tap("remote_"+outcome,at,event);
        }
        return mapped;
    }

    private void tap(String source,long at,LoRaEvents.Event event) {
        var before=policy.independentHold();
        var after=closing?null:policy.tap(mount.time(),at);
        mount.trace.event("ltf_snap_input","source",source,"receivedMs",at,
            "deviceId",event==null?null:event.key().device(),"bootId",event==null?null:event.key().boot(),
            "eventNumber",event==null?null:event.key().number(),"senderMs",event==null?null:event.senderMs(),
            "outcome",closing?"session_ended":after==null?"expired":after==before?"speed_in_control":"accepted",
            "burstId",after==null?null:after.id(),"timerOwner",after==null?null:after.trigger(),
            "untilMs",after==null?null:after.until(),"wallTimeMs",System.currentTimeMillis());
        if(after!=null && after!=before) logDemand(before,after,source,at,null,null,null,null);
    }

    void recoverPreviousSession() {
        // A disconnected run or terminated app can leave the mount output asserted.
        state=State.UNKNOWN;
        send(false,"previous_session_release_unconfirmed");
    }

    void fix(long now,Gpf.Fix f,double speed,double gap,boolean wave,GoTo.Trace log) {
        if(closing) return;
        drainPhoneTaps(f.received());
        var before=policy.independentHold();
        var burst=policy.fix(now,f.received(),f.packet(),f.inRange(),speed,gap,wave);
        if(burst==null) return;
        if(burst==before) {
            log.event("ltf_burst_input_held","trigger","aim_entry","packet",f.packet(),"receivedMs",f.received(),
                "realGapM",gap,"timerOwner",burst.trigger(),"burstId",burst.id(),"untilMs",burst.until(),
                "wallTimeMs",System.currentTimeMillis());
            return;
        }
        logDemand(before,burst,burst.trigger(),f.received(),f.packet(),Double.isFinite(speed)?speed:null,
            Double.isFinite(gap)?gap:null,wave);
    }

    private void logDemand(LtfBurstPolicy.Burst before,LtfBurstPolicy.Burst burst,String source,long received,
                           Long packet,Double speed,Double gap,Boolean wave) {
        boolean continued=before!=null && before.id()==burst.id();
        boolean takeover=continued && before.trigger().equals("tap") && burst.trigger().equals("speed");
        String event=takeover?"ltf_burst_handover":continued?"ltf_burst_extend":"ltf_burst_trigger";
        mount.trace.event(event,
            "burstId",burst.id(),"packet",packet,"receivedMs",received,"trigger",source,"groundKmh",speed,
            "realGapM",gap,"waveWindow",wave,"timerOwner",burst.trigger(),
            "effectiveTimerOwner",policy.latest().trigger(),"effectiveUntilMs",policy.latest().until(),
            "previousTimerOwner",continued?before.trigger():null,"previousUntilMs",continued?before.until():null,
            "tapTimerCancelled",takeover,"untilMs",burst.until(),"wallTimeMs",System.currentTimeMillis());
    }

    void syncRide(long now,long until,Long packet) {
        var before=policy.latest();
        policy.ride(now,until,packet);
        var after=policy.latest();
        if(after!=null && after!=before && "wave".equals(after.trigger()))
            logDemand(before,after,"wave",now,packet,null,null,true);
    }

    void resetGpsDemand(long at) {
        var before=policy.latest();
        policy.reset();
        if(before!=null && at<before.until()) mount.trace.event("ltf_burst_gps_reset","burstId",before.id(),
            "timerOwner",before.trigger(),"untilMs",before.until(),"retained",policy.latest()!=null,
            "actionMs",at,"wallTimeMs",System.currentTimeMillis());
    }

    private boolean wanted() {
        var burst=policy.latest();
        long now=mount.time();
        return !closing && (startupPending || now<startupUntil || (burst!=null && now<burst.until())
            || (postAim!=null && now<postAim.until()));
    }

    void pressIfDue() {
        drainPhoneTaps(mount.time());
        drainZoom();
        if(!wanted() || state==State.UNKNOWN) return;
        var demand=policy.latest();
        if(demand!=null && mount.time()<demand.until()) {
            if(postAim!=null && postAim.until()>=0) postAim.finish(mount.time(),"shutter handed to "+demand.trigger());
            current=demand;
        }
        if(state==State.OFF && mount.time()>=retryAt) {
            if(startupPending) {
                try { send(true,"startup_test"); }
                finally { startupPending=false; }
            } else if(current!=null) send(true,current.trigger());
        }
    }

    void releaseIfDue() {
        drainPhoneTaps(mount.time());
        drainZoom();
        if(startupUntil>=0 && mount.time()>=startupUntil) startupUntil=-1;
        if(state==State.OFF || mount.time()<retryAt) return;
        if(state==State.ON && wanted()) return;
        send(false,closing?"session_end":state==State.UNKNOWN?"confirm_release":startupHeld && current==null?"startup_test_complete":"hold_expired");
        if(postAim!=null) postAim.finish(mount.time(),state==State.OFF?"shutter released":"SNAP OFF unconfirmed");
    }

    private void event(String name,String reason,long at) {
        mount.trace.event("ltf_snap_"+name,"burstId",current==null?null:current.id(),
            "packet",current==null?null:current.lastFix(),"timerOwner",current==null?null:current.trigger(),
            "untilMs",current==null?null:current.until(),"reason",reason,"actionMs",at,"wallTimeMs",System.currentTimeMillis());
    }

    private void send(boolean on,String reason) {
        String action=on?"on":"off";
        try {
            long ack=mount.setSnap(on,()->!on || wanted(),at->{
                state=State.UNKNOWN;
                event(action+"_request",reason,at);
            });
            state=on?State.ON:State.OFF;
            retryAt=0;
            if(on) {
                presses++;
                startupHeld="startup_test".equals(reason);
                if(startupHeld) startupUntil=ack+STARTUP_HOLD_MS;
            } else {
                startupHeld=false;
                startupUntil=-1;
            }
            event(action+"_ack",reason,ack);
            status=ConnectionFlag.good(on?"SNAP ON GTI · shutter held":"SNAP ON GTI · ready");
            if(!on) {
                current=null;
                if(!closing && !wanted()) resumeZoom.accept(this);
            }
        } catch(java.util.concurrent.CancellationException expired) {
            // GPS expired or the operator stopped before the datagram was sent.
            event(action+"_skipped",expired.getMessage(),mount.time());
        } catch(IOException | RuntimeException failure) {
            retryAt=mount.time()+RETRY_MS;
            status=ConnectionFlag.failed("GTi shutter "+action+" unconfirmed");
            event(action+"_failed",failure.toString(),mount.time());
        }
    }

    // Keep Canon zoom deferred for pending/held bursts. It never owns the GTi transport.
    synchronized boolean zoomAllowed() {
        String reason=closing?"session ending":state!=State.OFF?"waiting for shutter release":(wanted() || !phoneTaps.isEmpty())?"burst pending":null;
        if(!Objects.equals(zoomWait,reason)) {
            zoomEvents.add(new ZoomEvent(reason==null,reason==null?zoomWait:reason,mount.time(),System.currentTimeMillis()));
            zoomWait=reason;
        }
        return reason==null;
    }

    private void drainZoom() {
        for(ZoomEvent e;(e=zoomEvents.poll())!=null;)
            mount.trace.event(e.resumed()?"ltf_burst_zoom_resumed":"ltf_burst_zoom_deferred",
                "reason",e.reason(),"actionMs",e.at(),"wallTimeMs",e.wall());
    }

    void finish() {
        cancel();
        drainPhoneTaps(Long.MAX_VALUE);
        for(int i=0;i<3 && state!=State.OFF;i++) send(false,"session_end");
        if(state!=State.OFF) warning="Check GTi SNAP cable · shutter release unconfirmed";
        else if(presses==0) warning="No GTi shutter press acknowledged";
        drainZoom();
        mount.trace.event("ltf_burst_end","releaseConfirmed",state==State.OFF,"pressAcknowledgements",presses,
            "warning",warning,"actionMs",mount.time(),"wallTimeMs",System.currentTimeMillis());
    }
}
