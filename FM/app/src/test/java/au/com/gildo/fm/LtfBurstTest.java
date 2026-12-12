package au.com.gildo.fm;

import java.io.IOException;
import java.util.*;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfBurstTest {
    private long time=1000;
    final LtfBurstPolicy policy=new LtfBurstPolicy(8,6000,6000,3000,1.5,2000);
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
        var b=fix(50,0,-1.5,false);assertEquals(3050,b.until());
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
    @Test public void zeroEntryHoldSkipsEntriesWhileSpeedTapAndRideStillRequestBursts() {
        var burst=new LtfBurstPolicy(8,6000,2000,0,1.5,2000);
        assertNull(burst.fix(0,0,1,true,0,1.5,false));
        assertNull(burst.fix(500,500,2,true,0,2,false));
        assertNull(burst.fix(1000,1000,3,true,8,1,false));
        assertNull(burst.latest());
        var tap=burst.tap(1100,1100);
        assertEquals("tap",tap.trigger()); assertEquals(3100,tap.until());
        burst.fix(1500,1500,4,true,0,3,false);
        assertNull(burst.fix(2000,2000,5,true,0,1,false));
        assertSame(tap,burst.latest());
        burst.fix(2500,2500,6,true,0,3,false);
        var speed=burst.fix(3000,3000,7,true,9,1,false);
        assertEquals("speed",speed.trigger()); assertEquals(9000,speed.until());
        assertEquals(tap.id(),speed.id());
        burst.ride(3300,23300,7L);
        assertEquals("wave",burst.latest().trigger()); assertEquals(23300,burst.latest().until());
        assertEquals(speed.id(),burst.latest().id());
    }

    private List<String> motorTrace(boolean photos,int side,long entryHoldMs) {
        var commands=new ArrayList<String>();
        long[] t={1000}; int mid=0x800000;
        var sim=new ReplayMount(()->t[0],mid,mid);
        var motor=new GoTo(new GoTo.Model() {
            public long time(){return t[0];}
            public String reply(String command,long at)throws IOException{
                commands.add(command);return command.startsWith("O")?"":sim.reply(command,at);
            }
        },(e,v)->{});
        var pivot=new GoTo.Point(-28,153,0);
        var g=new Gpf(pivot,0,2000,5,90,12,()->side,(e,v)->{});
        var options=new Gpf.AimOptions(side,true,10,0);
        var lt=new Ltf(motor,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,mid,mid,1,-1),g,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),20_000,1.5,1.5,1000,.5);
        var burst=new LtfBurstPolicy(8,6000,6000,entryHoldMs,1.5,2000);
        if(photos) {
            var snap=new LtfSnapShutter(motor,burst,owner->{});
            lt.enableSnap(snap,()->{});
        }
        if(photos) g.observePhotos((f,s)->burst.fix(t[0],f.received(),f.packet(),f.inRange(),s,lt.realPhotoGap(f),g.effectivePanWindow(t[0],20_000)));
        for(int i=0;i<55;i++){
            t[0]+=500;
            var pt=Geo.destination(pivot,360+side*(i<5?0:i<30?(i-5)*.9:(55-i)*.9),200);
            var input=LoRaTelemetry.parse(String.format(Locale.ROOT,"RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0",i,t[0],pt.lat(),pt.lon()));
            g.observe(input,t[0],null);
            lt.tick();
        }
        if(photos) {
            assertNotNull(burst.latest());
            assertTrue(commands.contains("O11"));
            commands.removeIf(c->c.startsWith("O"));
        } else assertFalse(commands.stream().anyMatch(c->c.startsWith("O")));
        assertTrue(commands.contains("J1"));
        return commands;
    }
    @Test public void cameraObserverLeavesEveryMountCommandIdenticalCwAndAcw(){
        for(int side:new int[]{1,-1}) {
            var video=motorTrace(false,side,0);
            assertEquals(video,motorTrace(true,side,0));
            assertEquals(video,motorTrace(true,side,3000));
        }
    }
    @Test public void videoAndSnapModeCalculateSameZoomTarget(){
        for(String mode:new String[]{"bands","auto-fit","off"}){
            var video=zoomRun(LtfCaptureMode.VIDEO,mode);
            assertEquals(video,zoomRun(LtfCaptureMode.SNAP_ON_GTI,mode));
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
        var policy=new LtfBurstPolicy(8,6000,6000,3000,1.5,2000);long session=1000;
        boolean photos=capture!=LtfCaptureMode.VIDEO;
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
            var pos=FmService.CameraPosition.fromLtf(pivot,gps.fresh(time),2000,gps.oppositeZoomUntil(2000),.7);
            var input=FmService.CameraPosition.zoomInput(pos,session,time);
            if(i<5) assertEquals(i==2||i==3?.7:1,input.zoomFactor,0);
            targets.add(plan.decide(settings,input,time,0,10000,1).target);
        }
        if(photos) assertNotNull(policy.latest());
        return targets;
    }

    @Test public void oldSettingsMigrateAndPhotoOnlyFieldsDoNotBlockVideoLtOrLtg2() throws Exception {
        var values=FmService.DEFAULTS.clone();values[FmService.LTF_BURST_SPEED]="3";values[FmService.LTF_BURST_HOLD]="1";
        values[FmService.LTF_ENTRY_HOLD]="3";
        var migrated=SettingsFile.decode(new JSONObject(),values);
        assertEquals("-1",migrated[FmService.LTF_BURST_SPEED]);assertEquals("6",migrated[FmService.LTF_BURST_HOLD]);
        assertEquals("6",migrated[FmService.LTF_SNAP_HOLD]);
        assertEquals("0",FmService.DEFAULTS[FmService.LTF_ENTRY_HOLD]);
        assertEquals("0",migrated[FmService.LTF_ENTRY_HOLD]);
        for(String hold:new String[]{"0","2","3","0.001"}) {
            String key=FmService.KEYS[FmService.LTF_ENTRY_HOLD];
            var loaded=SettingsFile.readSnapshot(new JSONObject().put(key,hold),values);
            assertEquals(hold,loaded.values()[FmService.LTF_ENTRY_HOLD]);
            assertEquals(hold,loaded.document().getJSONObject("settings").getString(key));
            FmService.validateEditedField(loaded.values(),FmService.LTF_ENTRY_HOLD);
            assertEquals("",FmService.burstSettingsBlock(loaded.values()));
        }
        for(String hold:new String[]{"-1","0.0001","NaN","2147484"}) {
            var invalid=migrated.clone();invalid[FmService.LTF_ENTRY_HOLD]=hold;
            assertFalse(FmService.burstSettingsBlock(invalid).isEmpty());
        }
        for(int i:new int[]{FmService.LTF_BURST_HOLD,FmService.LTF_SNAP_HOLD}) {
            var invalid=migrated.clone();invalid[i]="0";
            assertEquals("",FmService.ltfSettingsBlock(invalid));
            assertTrue(FmService.burstSettingsBlock(invalid).contains(FmService.KEYS[i]));
            assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(invalid,i));
        }
        migrated[FmService.LTF_BURST_SPEED]="bad";
        assertEquals("",FmService.ltfSettingsBlock(migrated));
        assertTrue(FmService.burstSettingsBlock(migrated).contains("burst start speed"));
        FmService.validateLiveSettings(migrated);
        assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(migrated,FmService.LTF_BURST_SPEED));
        migrated[FmService.LTF_BURST_SPEED]="8";migrated[FmService.VIDEO_INPUT]="phone video";
        migrated[FmService.MANUAL_CAMERA]="true"; migrated[6]="";
        assertEquals("",FmService.burstSettingsBlock(migrated));
    }
}
