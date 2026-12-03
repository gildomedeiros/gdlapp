package au.com.gildo.fm;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import static au.com.gildo.fm.FmService.*;

final class SessionPlayer {
    interface Wait {void sleep(long ms) throws InterruptedException;}
    interface Display {void show(Long packet,int delivered,String pan,String videoInput,LiveMapFrame frame);}
    interface Camera {
        CanonRideFeed start(long session);
        void position(LiveGpsFilter.Snapshot published);
        CameraZoomReader.MapZoom zoom(Long latestPublishedFix);
        void stop();
    }
    record Drive(GoTo mount,GoTo.Reference calibrated,int panCpr,int tiltCpr,
                 GoTo.PanTiming panTiming,Integer tiltPeriod) {}

    static void finishLocalClip(VideoInput input,java.util.concurrent.CountDownLatch released,BooleanSupplier running,
                                Runnable showFinishing) throws InterruptedException {
        if(!input.recordsLocally() || released.getCount()==0) return;
        showFinishing.run();
        while(running.getAsBoolean() && !released.await(250,java.util.concurrent.TimeUnit.MILLISECONDS)) {
            // Local recorders must finish writing before a second run opens them.
        }
    }

    static void play(SessionArchive.Run run,String[] settings,Drive drive,Camera camera,GoTo.Trace log,BooleanSupplier active,
                     BooleanSupplier canConfirmStop,Display display,LongSupplier clock,Wait wait) throws IOException,InterruptedException {
        run.geometry.validateRange();
        var pivot=run.geometry.mount(); var mark=run.geometry.landmark();
        boolean tilt=tiltDisabled(settings);
        double elevation=tilt?Double.NaN:Double.parseDouble(settings[11]),age=Double.parseDouble(settings[3]),
            minimum=Double.parseDouble(settings[LIVE_MIN_RANGE]);
        var ref=run.geometry.pointing(drive.calibrated());
        var gt=drive.mount();
        int cpr=drive.panCpr();
        var initialEncoder=gt.readPan();
        long start=clock.getAsLong(),origin=run.origin(),press=start+(run.press-origin),end=start+run.duration();
        BooleanSupplier canMove=()->active.getAsBoolean() && clock.getAsLong()<end;
        var lt=new LiveTracking(gt,cpr,drive.panTiming(),drive.tiltPeriod(),tilt,Double.parseDouble(settings[LIVE_PAN_SPEED_MULTIPLIER]),canMove,s->{});
        double departureRadius=stationaryDepartureRadius(settings), reversalTolerance=reversalTolerance(settings);
        var gp=new LiveGpsFilter(pivot,(int)Double.parseDouble(settings[LIVE_GPS_HOLD]),age,
            (int)Double.parseDouble(settings[LIVE_GPS_STATIONARY_MS]),Double.parseDouble(settings[LIVE_PAN_LEAD]),
            Double.parseDouble(settings[LIVE_GPS_JUMP_KMH]),departureRadius,reversalTolerance,log);
        var gate=new LiveRangeGate(pivot,minimum);
        var speeds=new LiveSpeedReport(pivot,cpr,ref.panSign(),age,lt.panFeedback,Double.parseDouble(settings[WAVE_RIDE_THRESHOLD_KMH]));
        var cameraSettings=new CameraSettings(settings);
        var recovery=new PositionRecovery(gt,ref,cpr,age,recoverySetting(settings,PR_DISTANCE),
            recoverySetting(settings,PR_DELAY),recoverySetting(settings,PR_WAVE_WINDOW),canMove);
        var gps=new ReplayGpsFeed(run,start,elevation,gp,log,clock,active);
        boolean cameraStarted=false, cameraUpdates=true;
        long nextTick=press,nextDisplay=press,revision=-1;
        log.event("replay_configuration","waveRideThresholdKmh",Double.parseDouble(settings[WAVE_RIDE_THRESHOLD_KMH]),
            "jumpCutoffKmh",Double.parseDouble(settings[LIVE_GPS_JUMP_KMH]),"panLeadM",Double.parseDouble(settings[LIVE_PAN_LEAD]),
            "gpsMaxAgeMs",age,"holdCount",settings[LIVE_GPS_HOLD],"stationaryMs",settings[LIVE_GPS_STATIONARY_MS],
            "stationaryDepartureRadiusM",departureRadius,"reversalToleranceM",reversalTolerance,
            "minimumRangeM",minimum,"panMultiplier",settings[LIVE_PAN_SPEED_MULTIPLIER],"videoInput",cameraSettings.videoInput.label,
            "initialHeadingDeg",GoTo.panHeading(initialEncoder.count(),ref,cpr),"initialPanEncoder",initialEncoder.count(),
            "referencePanEncoder",ref.pan(),"referenceTiltEncoder",ref.tilt(),"panCpr",cpr,"tiltCpr",drive.tiltCpr(),
            "mountHardware","connected GTi","camera",cameraSettings.videoInput.label,"manualCamera",cameraSettings.manual,"autoZoom",cameraSettings.autoZoom);
        boolean reachedEnd=false;
        LiveTracking.Targets targets=null;
        try (gps) {
            gps.start();
            while(active.getAsBoolean()) {
                long now=clock.getAsLong(),offset=now-start;
                var batch=gps.read(now);
                for(var fix:batch.accepted()) {
                    gate.observe(fix);
                    recovery.observe(fix,gate.inside(),lt.lastPanSample());
                    speeds.fix(fix);
                }
                if(now>=nextTick || offset>=run.duration()) {
                    if(!cameraStarted && now>=press && active.getAsBoolean()) {
                        cameraStarted=true;
                        try { speeds.rideFeed(camera.start(press)); }
                        catch(RuntimeException failure) {
                            cameraUpdates=false;
                            log.event("replay_camera_start_error","reason",failure.toString());
                        }
                    }
                    var snapshot=batch.published();
                    if(cameraStarted && cameraUpdates) {
                        try { camera.position(snapshot); }
                        catch(RuntimeException failure) {
                            cameraUpdates=false;
                            log.event("replay_camera_position_error","reason",failure.toString());
                        }
                    }
                    boolean usable=snapshot!=null && snapshot.ageMs(now)<=age;
                    boolean hold=gate.inside() || (usable && !gate.allows(snapshot));
                    if(usable && revision!=snapshot.revision()) {
                        revision=snapshot.revision();targets=null;
                        var f=snapshot.fix();
                        try {
                            var target=AimAtSurfer.target(snapshot.panTarget(),ref,cpr);
                            Integer t=tilt?null:AimAtSurfer.tiltTarget(elevation,ref,target.rangeM(),drive.tiltCpr()).count();
                            int direction=ref.panSign()*(snapshot.direction()==LiveGpsSource.Direction.CLOCKWISE?1:-1);
                            double r=Geo.distance(pivot.lat(),pivot.lon(),f.target().lat(),f.target().lon());
                            targets=new LiveTracking.Targets(f.packet().sequence,revision,target.count(),t,direction,r);
                            log.event("replay_published_target","packet",f.packet().sequence,"latitude",f.target().lat(),
                                "longitude",f.target().lon(),"direction",snapshot.direction().name(),"panLeadM",snapshot.panLeadM(),
                                "aimLatitude",snapshot.panTarget().lat(),"aimLongitude",snapshot.panTarget().lon());
                        } catch(IllegalArgumentException e){log.event("live_target_unusable","reason",e.getMessage());}
                    }
                    speeds.report(now,log);
                    recovery.track(lt,speeds,snapshot,usable && gate.allows(snapshot)?targets:null,hold);
                    nextTick=now+LiveTracking.POLL_MS;
                    if(now>=nextDisplay || batch.delivered()==run.raw.size()&&offset>=run.duration()) {
                        var sample=recovery.latestSample(lt.lastPanSample());
                        String state=recovery.ownsMount()?"Position Recovery":lt.panState();
                        double heading=GoTo.panHeading((sample==null?initialEncoder:sample).count(),ref,cpr);
                        CameraZoomReader.MapZoom zoom=null;
                        if(cameraUpdates) {
                            try { zoom=camera.zoom(snapshot==null?null:snapshot.fix().packet().sequence); }
                            catch(RuntimeException failure) {
                                cameraUpdates=false;
                                log.event("replay_camera_observation_error","reason",failure.toString());
                            }
                        }
                        display.show(batch.packet(),batch.delivered(),state,cameraSettings.videoInput.displayName,
                            new LiveMapFrame(pivot,mark,batch.position(),batch.position()!=null&&now-batch.receivedAt()<=age,heading,true,state,zoom==null?null:zoom.optical(),zoom!=null && zoom.fresh(),cameraSettings.wideFrameFactor));
                        nextDisplay=now+1000;
                    }
                }
                reachedEnd=offset>=run.duration() && active.getAsBoolean();
                if(reachedEnd || !active.getAsBoolean()) break;
                long next=Math.min(nextTick,start+run.duration());
                long delay=next-clock.getAsLong();
                if(delay>0) wait.sleep(Math.min(delay,LiveTracking.POLL_MS));
            }
        } finally {
            log.event("replay_stopping","reason",reachedEnd?"End of recorded run":active.getAsBoolean()?"Playback interrupted":"Stop requested");
            // Recording stop is queued on its own worker before waiting for physical motor stops.
            try { if(cameraStarted) camera.stop(); }
            catch(RuntimeException failure) {
                log.event("replay_camera_stop_error","reason",failure.toString());
            }
            boolean stopped=false;
            do {
                try { stopped=LiveTracking.awaitFullStop(gt,canConfirmStop); }
                catch(InterruptedException interrupted) { log.event("replay_stop_unconfirmed","reason","Stop check interrupted"); }
            } while(!stopped && canConfirmStop.getAsBoolean());
            log.event("replay_full_stop","bothStopped",stopped);
            log.event("replay_run_end","rawDelivered",gps.delivered(),"rawTotal",run.raw.size(),"completed",stopped && reachedEnd,
                "elapsedPlaybackMs",clock.getAsLong()-start);
            if(!stopped) throw new IOException("Replay ended without a confirmed motor stop");
        }
    }
}
