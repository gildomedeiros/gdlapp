package au.com.gildo.fm;

import java.io.IOException;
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
        String drive="single";boolean failPress, failRelease; List<String> ops=new ArrayList<>();
        final List<Boolean> pressAf=new ArrayList<>(),releaseAf=new ArrayList<>();
        public JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed) throws Exception {
            assertTrue(allowed.getAsBoolean());
            if(path.endsWith("/drive")){
                if(body!=null) drive=body.getString("value");
                ops.add(method+" "+drive);
                return new JSONObject().put("value",drive).put("ability",new JSONArray("[\"single\",\"continuous\",\"highspeed\"]"));
            }
            assertEquals("/shooting/control/shutterbutton/manual",path);
            String action=body.getString("action");ops.add(action);
            (action.equals("full_press")?pressAf:releaseAf).add(body.getBoolean("af"));
            if(action.equals("full_press") && failPress){failPress=false;throw new IOException("reply lost");}
            if(action.equals("release") && failRelease){failRelease=false;throw new IOException("Canon busy");}
            return new JSONObject();
        }
    }
    final Fake api=new Fake();
    final LtfBurstCamera camera=new LtfBurstCamera(policy,api,()->time,true);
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
            var worker=new LtfBurstCamera(p,canon,()->time,af);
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
    @Test public void videoAndBothBurstModesRequestSameZoomThroughRideAndHeldShutter(){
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
        var shutter=photos?new LtfBurstCamera(policy,canon,()->time,capture==LtfCaptureMode.BURST_AF):null;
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
