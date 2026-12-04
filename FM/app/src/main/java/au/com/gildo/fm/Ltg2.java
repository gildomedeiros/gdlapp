package au.com.gildo.fm;

import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class Ltg2 {
    private Ltg2() {}

    private static final class Axis {
        final int number;
        final String name;
        Gpg2.Target target;

        Axis(int number,String name) {
            this.number=number;
            this.name=name;
        }

        GoTo.PanSample sample(GoTo mount, boolean needPosition, GoTo.Trace log) {
            try {
                if(mount.moving(number)) return null;
                stopped(mount.time(),"GoTo finished",log);
                return needPosition?mount.readEncoder(number):null;
            } catch(IOException failure) {
                log.event("ltg2_command_failed","phase","Axis feedback","motor",name,
                    "packet",target==null?null:target.packet(),"reason",failure.getMessage());
                return null;
            }
        }

        void stopped(long now,String reason,GoTo.Trace log) {
            if(target==null) return;
            log.event("ltg2_axis_stopped","motor",name,"packet",target.packet(),"confirmedMs",now,"reason",reason);
            target=null;
        }
    }

    static void run(GoTo mount, GoTo stopper, GoTo.MountSetup setup, GoTo.Reference reference, Gpg2 gps,
                    boolean tiltEnabled, BooleanSupplier active, BooleanSupplier confirmStop, Runnable readGps,
                    Consumer<String> status, GoTo.Trace log) throws InterruptedException {
        Axis pan=new Axis(1,"pan"), tilt=new Axis(2,"tilt");
        long failedFix=-1;
        String previousStatus=null;
        try {
            while(active.getAsBoolean()) {
                readGps.run();
                long now=mount.time();
                if(!active.getAsBoolean()) break;
                boolean usable=gps.usable(now);
                String message;
                if(gps.insideMinimum()) {
                    gps.clearReversal();
                    message="Surfer too close · waiting for an in-range fix";
                    if(pan.target!=null || tilt.target!=null) {
                        status.accept("LTG2 · Surfer too close · waiting for full stop");
                        log.event("ltg2_range_hold");
                        if(!LiveTracking.awaitFullStop(stopper,active)) break;
                        pan.stopped(mount.time(),"Minimum range",log);
                        tilt.stopped(mount.time(),"Minimum range",log);
                    }
                } else {
                    if(!usable) gps.clearReversal();
                    GoTo.PanSample panSample=(usable || pan.target!=null)?pan.sample(mount,usable,log):null;
                    GoTo.PanSample tiltSample=(tiltEnabled && usable || tilt.target!=null)
                        ?tilt.sample(mount,usable && tiltEnabled,log):null;
                    message=usable?"Waiting for a target":gps.hasFix()?"GPS fix is stale":"Waiting for a GPS fix";
                    if(pan.target!=null || tilt.target!=null) message=pan.target!=null && tilt.target!=null
                        ?"Pan and tilt moving":pan.target!=null?"Pan moving":"Tilt moving";
                    Gpg2.Target next=null;
                    try {
                        if((panSample!=null || tiltSample!=null) && active.getAsBoolean()) {
                            double heading=panSample==null?Double.NaN:GoTo.panHeading(panSample.count(),reference,setup.panCpr());
                            double elevation=tiltSample==null?Double.NaN:reference.elevation()
                                +GoTo.delta(tiltSample.count(),reference.tilt())*reference.tiltSign()*360.0/setup.tiltCpr();
                            next=gps.evaluate(mount.time(),heading,elevation,panSample!=null,tiltSample!=null);
                            if(next!=null && next.received()!=failedFix) {
                                boolean movePan=next.panDirection()!=0;
                                log.event("ltg2_goto","packet",next.packet(),"receivedMs",next.received(),
                                    "panDirection",next.panDirection(),"tilt",next.tilt());
                                if(movePan) pan.target=next;
                                if(next.tilt()) tilt.target=next;
                                GoTo.PositionResult result=mount.goToPositionAxes(setup,next.point(),reference,
                                    ()->active.getAsBoolean() && gps.usable(mount.time()),mount.time(),movePan,next.tilt(),next.packet());
                                if(result.requiredStartsAcknowledgedAtMs()==null) throw new IOException(result.report());
                                gps.started(next.panDirection());
                                message="GoTo GPS #"+next.packet();
                            }
                        }
                    } catch(IOException failure) {
                        if(!active.getAsBoolean()) break;
                        failedFix=next.received();
                        log.event("ltg2_command_failed","phase","GoTo","packet",next.packet(),"reason",failure.getMessage());
                        status.accept("LTG2 · GoTo failed · waiting for full stop");
                        if(!LiveTracking.awaitFullStop(stopper,active)) break;
                        pan.stopped(mount.time(),"GoTo failed",log);
                        tilt.stopped(mount.time(),"GoTo failed",log);
                        message="Waiting for a new GPS fix";
                    } catch(IllegalArgumentException failure) {
                        log.event("ltg2_target_unusable","packet",next==null?null:next.packet(),"reason",failure.getMessage());
                        message="Target unusable · waiting for a valid GPS fix";
                    }
                }
                if(!Objects.equals(previousStatus,message)) {
                    status.accept("LTG2 · "+message);
                    previousStatus=message;
                }
                Thread.sleep(250);
            }
        } finally {
            status.accept("LTG2 · Waiting for full stop");
            boolean interrupted=false;
            try {
                while(confirmStop.getAsBoolean()) {
                    try {
                        if(LiveTracking.awaitFullStop(stopper,confirmStop)) {
                            pan.stopped(mount.time(),"Session stopped",log);
                            tilt.stopped(mount.time(),"Session stopped",log);
                            log.event("ltg2_stop","confirmed",true);
                        }
                        break;
                    } catch(InterruptedException failure) {
                        interrupted=true;
                        log.event("ltg2_stop_interrupted");
                    }
                }
            } finally {
                if(interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
