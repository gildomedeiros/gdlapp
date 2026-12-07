package au.com.gildo.fm;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfBurstTest {
    private long time=1000;
    final LtfBurstPolicy policy=new LtfBurstPolicy(8,6000,1.5,2000);
    private LtfBurstPolicy.Burst fix(long t,double speed,double gap,boolean wave){
        time=t;return policy.fix(t,t,t,true,speed,gap,wave);
    }

    @Test public void dbahSpeedBridgesNineRepeatsBeforeRideAndTimesOutWithoutAnotherFix(){
        assertNull(fix(0,8,8,false));
        var first=fix(1000,8.006,8,false);
        var restart=fix(3869,8.006,8,false);
        for(int i=1;i<=9;i++) assertNull(fix(3869+i*500,0,8,false));
        assertEquals(9869,restart.until());
        assertEquals(first.id(),fix(9299,10.673,7,false).id());
        assertEquals(first.id(),fix(10121,16.228,5,true).id());
        assertEquals(first.id()+1,fix(16121,12,6,true).id());
    }
    @Test public void entryFiresOnceAndOverlappingSpeedExtendsSameBurst(){
        assertNull(fix(0,0,Double.NaN,false));
        assertNull(fix(20,0,-1.51,false));
        var b=fix(50,0,-1.5,false);assertEquals(550,b.until());
        assertNull(fix(100,0,-1,false));
        assertEquals(b.id(),fix(200,9,-.1,false).id());
        fix(500,0,3,false);
        assertEquals(6200,fix(700,0,.1,false).until());
        fix(7100,0,3,true);
        assertNull(fix(7200,0,.1,true));
        assertNull(fix(7300,0,.1,false));
        fix(7400,0,3,false);assertEquals(b.id()+1,fix(7500,0,1,false).id());
    }
    @Test public void staleFutureAndOutOfRangeCannotStart(){
        assertNull(policy.fix(5000,2000,1,true,20,0,false));
        assertNull(policy.fix(5000,5001,2,true,20,0,false));
        assertNull(policy.fix(5000,5000,3,false,20,0,false));
        assertNotNull(policy.fix(5000,5000,4,true,15,Double.NaN,false));
        policy.reset();assertNull(policy.latest());
    }
    class Fake implements LtfBurstCamera.Exchange {
        String drive="single",movie="off";
        boolean failPress,failRelease,disconnect,rejectDrive,ignoreModeChange;
        int driveDisconnects;
        List<String> ops=new ArrayList<>();
        final List<Boolean> pressAf=new ArrayList<>(),releaseAf=new ArrayList<>();
        public JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed,Runnable beforeBodyWrite) throws Exception {
            assertTrue(allowed.getAsBoolean());
            if(disconnect) throw new IOException("Canon unreachable");
            if(path.equals(LtfBurstCamera.MOVIE_MODE)) {
                ops.add("movie "+(body==null?"check":body.getString("action")));
                if(body!=null && !ignoreModeChange) movie=body.getString("action");
                return new JSONObject().put("status",movie);
            }
            if(path.endsWith("/drive")){
                if(driveDisconnects>0) {
                    driveDisconnects--;
                    throw new java.net.ConnectException("Cannot connect to SX70");
                }
                if(rejectDrive || movie.equals("on")) throw new LtfBurstCamera.SetupRequiresAction("Mode not supported");
                if(body!=null) drive=body.getString("value");
                ops.add(method+" "+drive);
                return new JSONObject().put("value",drive).put("ability",new JSONArray("[\"single\",\"continuous\",\"highspeed\"]"));
            }
            assertEquals("/shooting/control/shutterbutton/manual",path);
            beforeBodyWrite.run();
            String action=body.getString("action");ops.add(action);
            (action.equals("full_press")?pressAf:releaseAf).add(body.getBoolean("af"));
            if(action.equals("full_press") && failPress){failPress=false;throw new IOException("reply lost");}
            if(action.equals("release") && failRelease){failRelease=false;throw new IOException("Canon busy");}
            return new JSONObject();
        }
    }
    final Fake api=new Fake();
    boolean previousVideoStopped=true;
    int zoomWakeups;
    final LtfBurstCamera camera=new LtfBurstCamera(policy,api,()->time,true,()->{
        if(!previousVideoStopped) throw new IOException("Waiting for Canon to confirm Video Stop");
    },owner->zoomWakeups++);
    final List<String> events=new ArrayList<>();
    final GoTo.Trace trace=(name,fields)->events.add(name);

    @Test public void videoIgnoresPhotoCheckbox(){
        assertEquals(LtfCaptureMode.VIDEO,LtfCaptureMode.selected(false,false));
        assertEquals(LtfCaptureMode.VIDEO,LtfCaptureMode.selected(false,true));
        assertEquals(LtfCaptureMode.BURST_AF,LtfCaptureMode.selected(true,true));
        assertEquals(LtfCaptureMode.BURST_NO_AF,LtfCaptureMode.selected(true,false));
    }

    @Test public void bothTriggersSendAndLogSelectedAfOncePerBurstAndAlwaysReleaseWithoutAf(){
        for(boolean af:new boolean[]{true,false}){
            var p=new LtfBurstPolicy(8,6000,1.5,2000);
            var canon=new Fake();
            var worker=new LtfBurstCamera(p,canon,()->time,af,()->{},owner->{});
            var presses=new ArrayList<Map<String,Object>>();
            GoTo.Trace log=(name,fields)->{
                if(!name.equals("ltf_burst_press_sent")) return;
                var row=new HashMap<String,Object>();
                for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
                presses.add(row);
            };
            time=1000; p.fix(time,time,21,true,0,1,false); worker.tick();  // aim entry
            time=1200; p.fix(time,time,22,true,9,0,false); worker.tick();  // extend only
            time=7199; worker.tick(); assertTrue(canon.releaseAf.isEmpty());
            time=7200; worker.tick();  // expired
            time=7220; p.fix(time,time,23,true,12,3,true); worker.tick(); // new speed burst
            worker.cancel(); worker.finish(log);  // stop with shutter still held
            assertEquals(Arrays.asList(af,af),canon.pressAf);
            assertEquals(Arrays.asList(false,false),canon.releaseAf);
            assertEquals("single",canon.drive);
            assertEquals(2,presses.size());
            assertEquals(af,presses.get(0).get("af")); assertEquals(af,presses.get(1).get("af"));
            assertEquals("aim_entry",presses.get(0).get("trigger")); assertEquals("speed",presses.get(1).get("trigger"));
            assertEquals(21L,presses.get(0).get("packet")); assertEquals(23L,presses.get(1).get("packet"));
        }
    }

    @Test public void onePressForBothTriggersAndReleaseAtDeadlineEvenWithoutGps(){
        camera.tick();assertEquals("highspeed",api.drive);
        fix(1010,0,1,false);camera.tick();
        fix(1040,10,1,false);camera.tick();
        time=7039;camera.tick();assertFalse(api.ops.contains("release"));
        time=7040;camera.tick();camera.finish(trace);
        assertEquals(1,Collections.frequency(api.ops,"full_press"));
        assertEquals(1,Collections.frequency(api.ops,"release"));
        assertTrue(events.contains("ltf_burst_press_ack"));assertTrue(events.contains("ltf_burst_release_ack"));
        assertEquals("single",api.drive);
    }
    @Test public void ambiguousPressIsReleasedAndStopRetriesBeforeDriveRestore(){
        api.failPress=true;fix(1000,9,3,false);camera.tick();
        assertEquals(1,Collections.frequency(api.ops,"full_press"));
        camera.cancel();api.failRelease=true;camera.finish(trace);
        assertEquals(2,Collections.frequency(api.ops,"release"));
        assertEquals("PUT single",api.ops.get(api.ops.size()-1));
        assertTrue(events.contains("ltf_burst_error"));assertFalse(events.contains("ltf_burst_press_ack"));
    }

    @Test public void refusedConnectionRetriesLiveFixAndNeverRequestsReleaseForUnsentPress() {
        camera.tick(); // Ready before the outage, as in both 0.1.150 field runs.
        api.disconnect=true;
        policy.fix(time,time,807,true,10.68,-2.9,false);
        camera.tick();
        time+=199; camera.tick();
        time++; camera.tick();
        assertFalse(camera.beginZoom());
        api.disconnect=false;
        time+=200; camera.tick();
        assertEquals(List.of(true),api.pressAf);
        assertTrue(api.releaseAf.isEmpty());
        camera.finish(trace);
        assertEquals(2,Collections.frequency(events,"ltf_burst_press_not_sent"));
        assertEquals(1,Collections.frequency(events,"ltf_burst_press_sent"));
        assertEquals(1,Collections.frequency(events,"ltf_burst_release_ack"));
    }

    @Test public void unsentPressFor1051DoesNotBlock1067AndStopDoesNotReleaseAnUnsentPress() {
        var fieldPolicy=new LtfBurstPolicy(1,6000,1.5,2000);
        var fieldCamera=new LtfBurstCamera(fieldPolicy,api,()->time,true,()->{},owner->{});
        fieldCamera.tick();
        api.disconnect=true;
        fieldPolicy.fix(time,time,1051,true,4.84,3,false);
        fieldCamera.tick();
        time+=8290;
        api.disconnect=false;
        fieldCamera.tick();
        assertTrue(api.pressAf.isEmpty());
        assertTrue(fieldCamera.beginZoom());
        fieldCamera.endZoom();
        fieldPolicy.fix(time,time,1067,true,8.01,3,false);
        fieldCamera.tick();
        assertEquals(List.of(true),api.pressAf);
        assertTrue(api.releaseAf.isEmpty());
        time+=6000; fieldCamera.tick();
        api.disconnect=true;
        time+=100;
        fieldPolicy.fix(time,time,1068,true,10,3,false);
        fieldCamera.tick();
        fieldCamera.finish(trace);
        assertEquals(1,Collections.frequency(events,"ltf_burst_release_sent"));
        assertEquals(1,Collections.frequency(events,"ltf_burst_press_ack"));
        assertEquals(2,Collections.frequency(events,"ltf_burst_press_not_sent"));
    }

    @Test public void lostReplyRequiresConfirmedReleaseBeforeNextBurstCanPress() {
        api.failPress=true;
        fix(time,12,3,false);
        camera.tick();
        time+=6001;
        fix(time,12,3,false); // A different burst is due while the first press is uncertain.
        api.failRelease=true;
        camera.tick();
        assertFalse(camera.beginZoom());
        assertEquals(1,api.pressAf.size());
        time+=200;
        camera.tick();
        assertEquals(1,api.pressAf.size());
        camera.tick();
        assertEquals(2,api.pressAf.size());
        camera.finish(trace);
        assertEquals(0,Collections.frequency(events,"ltf_burst_press_not_sent"));
        assertEquals(1,Collections.frequency(events,"ltf_burst_press_ack"));
        assertEquals(2,Collections.frequency(events,"ltf_burst_release_ack"));
    }

    @Test public void transportMarksFirstPossibleBodyWriteAndKeepsLostRepliesAmbiguous() throws Exception {
        JSONObject press=new JSONObject().put("action","full_press").put("af",true);
        for(String failure:List.of("connect","stream","expired","partial write","reply","success")) {
            List<String> steps=new ArrayList<>();
            HttpURLConnection connection=new HttpURLConnection(null) {
                public void connect() throws IOException {
                    steps.add("connect");
                    if(failure.equals("connect")) throw new ConnectException("Connection refused");
                }
                public OutputStream getOutputStream() throws IOException {
                    steps.add("stream");
                    if(failure.equals("stream")) throw new IOException("Stream unavailable");
                    return new OutputStream() {
                        public void write(int value) throws IOException {
                            if(!steps.contains("body")) steps.add("body");
                            if(failure.equals("partial write")) throw new IOException("Lost during write");
                        }
                    };
                }
                public int getResponseCode() throws IOException {
                    steps.add("reply");
                    if(failure.equals("reply")) throw new ConnectException("Lost after sending");
                    return 200;
                }
                public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
                public void disconnect() {}
                public boolean usingProxy() { return false; }
            };
            BooleanSupplier active=()->!failure.equals("expired") || !steps.contains("stream");
            java.util.concurrent.Callable<JSONObject> send=()->LtfCanonPhotoLink.exchange(connection,"POST",
                LtfBurstCamera.SHUTTER,press,active,()->steps.add("arm release"));
            if(failure.equals("success")) assertEquals(0,send.call().length());
            else assertThrows(IOException.class,send::call);
            assertEquals(failure,steps.contains("body"),steps.contains("arm release"));
            if(steps.contains("body")) assertEquals(steps.indexOf("body")-1,steps.indexOf("arm release"));
        }
    }
    private List<String> motorTrace(boolean photos,int side) {
        var commands=new ArrayList<String>();
        long[] t={1000}; int mid=0x800000;
        var sim=new ReplayMount(()->t[0],mid,mid);
        var motor=new GoTo(new GoTo.Model() {
            public long time(){return t[0];}
            public String reply(String command,long at)throws IOException{
                commands.add(command);return sim.reply(command,at);
            }
        },(e,v)->{});
        var pivot=new GoTo.Point(-28,153,0);
        var g=new Gpf(pivot,0,2000,5,90,12,()->side,(e,v)->{});
        var options=new Gpf.AimOptions(side,true,10,0);
        var lt=new Ltf(motor,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,mid,mid,1,-1),g,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),20_000,1.5,1.5,1000,.5);
        var burst=new LtfBurstPolicy(8,6000,1.5,2000);
        if(photos) g.observePhotos((f,s)->burst.fix(t[0],f.received(),f.packet(),f.inRange(),s,lt.realPhotoGap(f),g.effectivePanWindow(t[0],20_000)));
        for(int i=0;i<55;i++){
            t[0]+=500;
            var pt=Geo.destination(pivot,360+side*(i<5?0:i<30?(i-5)*.9:(55-i)*.9),200);
            var input=LoRaTelemetry.parse(String.format(Locale.ROOT,"RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0",i,t[0],pt.lat(),pt.lon()));
            g.observe(input,t[0],null);
            lt.tick();
        }
        if(photos) assertNotNull(burst.latest());
        assertTrue(commands.contains("J1"));
        return commands;
    }
    @Test public void cameraObserverLeavesEveryMountCommandIdenticalCwAndAcw(){
        for(int side:new int[]{1,-1}) assertEquals(motorTrace(false,side),motorTrace(true,side));
    }
    @Test public void videoAndBothBurstModesCalculateSameZoomTarget(){
        for(String mode:new String[]{"bands","auto-fit","off"}){
            var video=zoomRun(LtfCaptureMode.VIDEO,mode);
            for(var photos:new LtfCaptureMode[]{LtfCaptureMode.BURST_AF,LtfCaptureMode.BURST_NO_AF})
                assertEquals(video,zoomRun(photos,mode));
            if(mode.equals("off")) assertTrue(video.stream().allMatch(i->i==-1));
            else {
                assertTrue(video.get(1)>video.get(0)); // range increased
                assertTrue(video.get(2)<video.get(1)); // opposite ride
                assertEquals(video.get(2),video.get(3));
                assertEquals(video.get(1),video.get(4)); // returned to normal, still shooting
                assertEquals(Integer.valueOf(-1),video.get(5)); // stale GPS
            }
        }
    }
    private List<Integer> zoomRun(LtfCaptureMode capture,String mode){
        var v=FmService.DEFAULTS.clone();v[CameraSettings.FIRST+1]=mode;v[CameraSettings.SCALES]="1";
        var settings=new CameraSettings(v); var plan=new ZoomPlan();
        var pivot=new GoTo.Point(-28,153,0);
        var gps=new Gpf(pivot,0,2000,5,120,12,()->1,(event,fields)->{});
        var policy=new LtfBurstPolicy(8,6000,1.5,2000);var canon=new Fake();long session=1000;
        boolean photos=capture!=LtfCaptureMode.VIDEO;
        var shutter=photos?new LtfBurstCamera(policy,canon,()->time,capture==LtfCaptureMode.BURST_AF,()->{},owner->{}):null;
        if(photos) gps.observePhotos((f,s)->policy.fix(time,f.received(),f.packet(),f.inRange(),s,Double.NaN,false));
        assertEquals(photos?-1:session,CameraZoomReader.recordingSession(VideoInput.CANON,session,photos?session:-1));
        var targets=new ArrayList<Integer>();
        long[] times={1000,1500,2000,2500,4100,7001};
        double[] bearings={10,11,9,9,9}, ranges={148,155,155,155,155};
        for(int i=0;i<times.length;i++){
            time=times[i];
            if(i<ranges.length){
                var dest=Geo.destination(pivot,bearings[i],ranges[i]);
                gps.observe(LoRaTelemetry.parse(String.format(Locale.ROOT,"RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0",i+1,time,dest.lat(),dest.lon())),time,null);
            }
            if(photos) shutter.tick();
            var pos=FmService.CameraPosition.fromLtf(pivot,gps.fresh(time),2000,gps.oppositeZoomUntil(2000),.7);
            var input=FmService.CameraPosition.zoomInput(pos,session,time);
            if(i<5) assertEquals(i==2||i==3?.7:1,input.zoomFactor,0);
            targets.add(plan.decide(settings,input,time,0,10000,1).target);
        }
        if(photos){
            assertEquals(List.of(capture==LtfCaptureMode.BURST_AF),canon.pressAf);
            assertTrue(canon.releaseAf.isEmpty());shutter.finish((event,fields)->{});
        }
        return targets;
    }

    @Test public void videoToBurstToVideoVerifiesModeAndRestoresDrive() throws Exception {
        api.movie="on";
        previousVideoStopped=false;
        fix(time,12,3,false);
        camera.tick();
        assertTrue(api.ops.isEmpty());
        previousVideoStopped=true;
        time+=2100;
        camera.tick();
        assertEquals(List.of("movie check","movie off","movie check","GET single",
            "PUT highspeed","GET highspeed","full_press"),api.ops);
        camera.finish(trace);
        assertEquals("single",api.drive);
        assertTrue(events.contains("ltf_burst_release_ack"));
        List<String> requests=new ArrayList<>();
        new CameraRecording().update(9,10,()->time,(method,path,body)->{
            requests.add(path+" "+body);
            if(path.equals(LtfBurstCamera.MOVIE_MODE)) api.movie="on";
            else if(api.movie.equals("off")) throw new CameraRecording.HttpError(503,"Mode not supported");
            return "{}";
        });
        assertEquals("on",api.movie);
        assertEquals(3,requests.size());
    }

    @Test public void unsupportedDriveAndPersistentMovieModeOfferManualRetry() {
        for(String issue:List.of("drive","mode")) {
            var canon=new Fake();
            canon.rejectDrive=issue.equals("drive");
            canon.ignoreModeChange=issue.equals("mode");
            canon.movie=issue.equals("mode")?"on":"off";
            var p=new LtfBurstPolicy(8,6000,1.5,2000);
            var photos=new LtfBurstCamera(p,canon,()->time,true,()->{},owner->{});
            p.fix(time,time,1,true,12,3,false);
            photos.tick(); time+=2100; photos.tick();
            assertTrue(photos.canRetrySetup());
            int calls=canon.ops.size();
            time+=10000; photos.tick();
            assertEquals(calls,canon.ops.size());
            canon.disconnect=canon.rejectDrive=canon.ignoreModeChange=false;
            photos.retrySetup(); photos.tick();
            assertFalse(photos.canRetrySetup());
            assertEquals(ConnectionFlag.Level.GOOD,photos.status().level());
            assertTrue(canon.pressAf.isEmpty()); // The old demand expired during the outage.
            p.fix(time,time,2,true,12,3,false);
            photos.tick(); photos.finish(trace);
            assertEquals(1,canon.pressAf.size());
        }
    }

    @Test public void setupReconnectsAutomaticallyAndPressesBeforeFirstZoom() {
        assertFalse(camera.beginZoom());
        api.disconnect=true;
        for(int i=0;i<4;i++) {
            camera.tick();
            assertFalse(camera.canRetrySetup());
            assertFalse(camera.beginZoom());
            time+=2000;
        }
        fix(time,9.66,4,false);
        api.disconnect=false;
        camera.tick();
        assertEquals(List.of(true),api.pressAf);
        assertEquals(0,zoomWakeups);
        assertFalse(camera.beginZoom());
        time+=6000;
        api.failRelease=true;
        camera.tick();
        assertFalse(camera.beginZoom());
        assertEquals(0,zoomWakeups);
        time+=200;
        camera.tick();
        assertEquals(1,zoomWakeups);
        assertTrue(camera.beginZoom());
        camera.endZoom();
        camera.finish(trace);
        assertEquals(4,Collections.frequency(events,"ltf_burst_setup_retry_scheduled"));
        assertTrue(events.indexOf("ltf_burst_zoom_deferred")<events.indexOf("ltf_burst_ready"));
        assertTrue(events.indexOf("ltf_burst_release_ack")<events.indexOf("ltf_burst_zoom_resumed"));
    }

    @Test public void admittedZoomFinishesAndNewDemandPreventsAnotherLensRequest() {
        camera.tick();
        assertTrue(camera.beginZoom());
        fix(time,12,4,false);
        camera.tick();
        assertTrue(api.pressAf.isEmpty());
        assertFalse(camera.zoomAllowed()); // Read completed with demand pending. Skip its lens move.
        camera.endZoom();
        assertFalse(camera.beginZoom());
        camera.tick();
        assertEquals(1,api.pressAf.size());
        assertFalse(camera.beginZoom());
        camera.cancel();
        camera.finish(trace);
        assertEquals(1,api.releaseAf.size());
        assertFalse(camera.beginZoom());
    }

    @Test public void expiredTriggerDuringSetupIsSkippedAfterReconnection() {
        api.disconnect=true;
        fix(time,12,4,false);
        camera.tick();
        time+=7000;
        api.disconnect=false;
        camera.tick();
        assertTrue(api.pressAf.isEmpty());
        assertEquals(1,zoomWakeups);
        assertTrue(camera.beginZoom());
        camera.endZoom();
        camera.finish(trace);
    }

    @Test public void connectionLossAfterMovieOffRetriesDriveAndCatchesRecordedSpeedTriggers() {
        api.driveDisconnects=3;
        for(int i=0;i<3;i++) {
            camera.tick();
            time+=2000;
        }
        policy.fix(time,time,4321,true,9.663867,-3.62,false);
        camera.tick();
        assertEquals(1,Collections.frequency(api.ops,"movie check"));
        assertEquals(List.of(true),api.pressAf);
        time+=6000;
        camera.tick();
        assertTrue(camera.beginZoom());
        camera.endZoom();
        time+=26910;
        policy.fix(time,time,4384,true,8.006035,-1.60,false);
        camera.tick();
        camera.finish(trace);
        assertEquals(2,api.pressAf.size());
        assertEquals(2,api.releaseAf.size());
        assertFalse(events.contains("ltf_burst_setup_paused"));
    }

    @Test public void unsupportedSingleOrSelfTimerCannotSilentlyTakeOnePhoto() throws Exception {
        assertThrows(IOException.class,()->LtfBurstCamera.bestDrive(new JSONObject("{\"value\":\"single\",\"ability\":[\"self_continuous\"]}")));
        assertEquals("cont_super_hi",LtfBurstCamera.bestDrive(new JSONObject("{\"value\":\"highspeed\",\"ability\":[\"cont_super_hi\"]}")));
    }
    @Test public void oldSettingsMigrateAndPhotoOnlyFieldsDoNotBlockVideoLtOrLtg2() throws Exception {
        var values=FmService.DEFAULTS.clone();values[FmService.LTF_BURST_SPEED]="3";values[FmService.LTF_BURST_HOLD]="1";
        var migrated=SettingsFile.decode(new JSONObject(),values);
        assertEquals("8",migrated[FmService.LTF_BURST_SPEED]);assertEquals("6",migrated[FmService.LTF_BURST_HOLD]);
        migrated[FmService.LTF_BURST_SPEED]="bad";
        assertEquals("",FmService.ltfSettingsBlock(migrated));
        assertTrue(FmService.burstSettingsBlock(migrated).contains("burst start speed"));
        FmService.validateLiveSettings(migrated);
        assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(migrated,FmService.LTF_BURST_SPEED));
        migrated[FmService.LTF_BURST_SPEED]="8";migrated[FmService.VIDEO_INPUT]="phone video";
        assertTrue(FmService.burstSettingsBlock(migrated).contains("Canon"));
    }
}
