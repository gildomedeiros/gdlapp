package au.com.gildo.fm;

import org.junit.Test;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import static org.junit.Assert.*;

public class SessionReplayTest {
    static SessionArchive.Entry entry(String name,String text) {
        return new SessionArchive.Entry(name,()->new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    static String header(String id,long wall) {
        return "{\"event\":\"run_start\",\"button\":\"Live Tracking\",\"run\":\""+id+"\",\"wallTimeMs\":"+wall+",\"pressMs\":1000}";
    }
    static String fix(String id,int packet,long time) {
        return "{\"event\":\"live_gps_raw_fix\",\"run\":\""+id+"\",\"packet\":"+packet+",\"senderMs\":"+time+
            ",\"receivedMs\":"+time+",\"receiverAccepted\":true,\"latitude\":-28.001,\"longitude\":153.001}";
    }
    static String geometry() {
        return "{\"settings\":{\"Mount coordinates\":\"-28,153\",\"Pivot elevation (m)\":3,"+
            "\"Landmark coordinates\":\"-28.002,153\",\"Landmark elevation (m)\":1,\"Video input\":\"phone video\"}}";
    }
    static final class TestCamera implements SessionPlayer.Camera {
        final List<String> actions=new ArrayList<>();
        final Set<Long> published=new LinkedHashSet<>();
        long session=-1;
        boolean sawEmpty;
        CanonRideFeed ride;
        public CanonRideFeed start(long press) {
            session=press;
            actions.add("start");
            return ride=new CanonRideFeed(press);
        }
        public void position(LiveGpsFilter.Snapshot fix) {
            if(fix==null) sawEmpty=true;
            else published.add(fix.fix().packet().sequence);
        }
        public CameraZoomReader.MapZoom zoom(Long fix) {return new CameraZoomReader.MapZoom(7.5,true);}
        public void stop() {actions.add("stop");}
    }
    static SessionPlayer.Drive drive(java.util.function.LongSupplier clock) {
        int mid=0x800000;
        var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),0,0,mid,mid,1,1);
        return new SessionPlayer.Drive(new GoTo(new ReplayMount(clock,mid,mid),(n,f)->{}),ref,
            ReplayMount.CPR,ReplayMount.CPR,ReplayMount.PAN,100);
    }
    @Test public void ordersRunsAndDeduplicatesCopiesWithSeparateFolderGeometry() throws Exception {
        String a=header("a",2000)+"\n"+fix("a",9,1234);
        String b=header("b",1000)+"\n"+fix("b",10,1111);
        var runs=SessionArchive.load(List.of(entry("a/logs/1.jsonl",a),entry("a/logs/copy.jsonl",a),
            entry("a/FM-settings.json",geometry()),entry("b/FM-settings.json",geometry().replace("-28.002","-28.003")),
            entry("b/logs/2.jsonl",b),entry("b/reports/track.kml","...")),()->true,(n,f)->{});
        assertEquals(2,runs.size());
        assertEquals("b",runs.get(0).id);
        assertEquals(-28.003,runs.get(0).geometry.landmark().lat(),0);
        assertEquals("a/FM-settings.json",runs.get(1).geometrySource);
    }
    @Test public void geometryUsesRecordedPositionsAndLocalEncoderCalibration() throws Exception {
        var geometry=SessionArchive.Geometry.settings(new org.json.JSONObject(geometry()));
        var local=new GoTo.Reference(new GoTo.Point(-27,154,80),25,-8,123456,678910,-1,1);
        String[] before=FmService.DEFAULTS.clone(), after=before.clone();
        geometry.validateRange();
        geometry.overwrite(after);
        assertEquals("-28.0",after[8]);
        assertEquals("153.0",after[9]);
        assertEquals("3.0",after[10]);
        assertEquals("-28.002",after[18]);
        assertEquals("153.0",after[19]);
        assertEquals("1.0",after[20]);
        for(int i=0;i<before.length;i++)
            if(i<8 || i>10 && i<18 || i>20) assertEquals("setting "+i,before[i],after[i]);
        var ref=geometry.pointing(local);
        assertEquals(geometry.mount(),ref.pivot());
        assertEquals(180,ref.bearing(),0.001);
        assertEquals(123456,ref.pan());
        assertEquals(678910,ref.tilt());
        assertEquals(-1,ref.panSign());
        assertEquals(1,ref.tiltSign());
        assertThrows(java.io.IOException.class,()->new SessionArchive.Geometry(geometry.mount(),geometry.mount()).validateRange());
    }

    @Test public void gpsArrivesAtRecordedTimeWhileMountWorkerIsBlocked() throws Exception {
        String rows=header("r",1)+"\n"+fix("r",1,1000)+"\n"+fix("r",2,1200);
        var run=SessionArchive.load(List.of(entry("r.jsonl",rows),entry("FM-settings.json",geometry())),()->true,(n,f)->{}).get(0);
        var arrived=new java.util.concurrent.CountDownLatch(2);
        var gp=new LiveGpsFilter(run.geometry.mount(),8,1500,2000,0,50,LiveGpsFilter.DEFAULT_STATIONARY_DEPARTURE_M,(n,f)->{});
        List<Long> offsets=new ArrayList<>();
        long start=GoTo.now();
        GoTo.Trace capture=(n,f)->{
            if(n.equals("replay_raw_fix")) {
                for(int i=0;i<f.length;i+=2) if(f[i].equals("scheduledOffsetMs")) offsets.add((Long)f[i+1]);
                arrived.countDown();
            }
        };
        try(var gps=new ReplayGpsFeed(run,start,0,gp,capture,GoTo::now,()->true)) {
            gps.start();
            assertTrue("fixes must arrive independently of LT reads",arrived.await(3,java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(GoTo.now()-start>=200);
            var seen=gps.read(GoTo.now());
            assertEquals(List.of(0L,200L),offsets);
            assertEquals(2,seen.accepted().size());
            assertEquals(200,seen.accepted().get(1).receivedAt()-seen.accepted().get(0).receivedAt());
            assertTrue(gps.read(GoTo.now()).accepted().isEmpty());
        }
    }

    @Test public void tenSecondGapExpiresGpsWithoutInventingFixesOrChangingSettings() throws Exception {
        String a=header("run",2000)+"\n"+fix("run",1,1000)+"\n"+
            "{\"event\":\"live_gps_raw_fix\",\"run\":\"run\",\"receivedMs\":7000,\"receiverAccepted\":false,\"rejection\":\"duplicate\"}\n"+fix("run",2,11000);
        var run=SessionArchive.load(List.of(entry("my.jsonl",a),entry("FM-settings.json",geometry())),()->true,(n,f)->{}).get(0);
        String[] settings=FmService.DEFAULTS.clone();
        settings[FmService.VIDEO_INPUT]="canon";
        String[] before=settings.clone();
        long[] clock={1000};
        List<Long> accept=new ArrayList<>();
        var camera=new TestCamera();
        boolean[] stale={false};
        SessionPlayer.play(run,settings,drive(()->clock[0]),camera,(n,f)->{
            Map<Object,Object> fields=new HashMap<>();
            for(int i=0;i<f.length;i+=2) fields.put(f[i],f[i+1]);
            if(n.equals("replay_raw_fix")&&Boolean.TRUE.equals(fields.get("receiverAccepted"))) accept.add(clock[0]);
        },()->true,()->true,(id,count,pan,quality,map)->{if(map.surfer()!=null&&!map.gpsFresh()) stale[0]=true;},()->clock[0],ms->clock[0]+=ms);
        assertEquals(List.of(1000L,11000L),accept);
        assertTrue(stale[0]);
        assertEquals(List.of("start","stop"),camera.actions);
        assertArrayEquals(before,settings);
    }
    @Test public void cameraStartsBeforeFirstFixAndSeesPublishedPositionsAndActualReadback() throws Exception {
        StringBuilder rows=new StringBuilder(header("r",1));
        for(int i=0;i<6;i++) {
            String lon=String.format(Locale.ROOT,"%.5f",153-.00002*(i+1));
            rows.append('\n').append(fix("r",i+1,5000+500*i).replace("153.001",lon));
        }
        var run=SessionArchive.load(List.of(entry("r.jsonl",rows.toString()),entry("FM-settings.json",geometry())),()->true,(n,f)->{}).get(0);
        var clock=new java.util.concurrent.atomic.AtomicLong(1000);
        var camera=new TestCamera();
        Set<Long> publications=new LinkedHashSet<>();
        SessionPlayer.play(run,FmService.DEFAULTS,drive(clock::get),camera,(n,f)->{
            if(n.equals("replay_gp_published_fix")) publications.add((Long)f[1]);
            if(n.equals("replay_raw_fix")) assertEquals(List.of("start"),camera.actions);
        },()->true,()->true,(id,count,pan,input,map)->{
            assertEquals(7.5,map.zoom(),0);
            assertTrue(map.zoomFresh());
        },clock::get,clock::addAndGet);
        assertEquals(1000,camera.session);
        assertTrue(camera.sawEmpty);
        assertFalse(publications.isEmpty());
        assertEquals(publications,camera.published);
        assertEquals(List.of("start","stop"),camera.actions);
    }
    @Test public void stopDuringPhysicalPanConfirmsBothAxesBeforeReturning() throws Exception {
        StringBuilder rows=new StringBuilder(header("r",1));
        for(int i=0;i<6;i++) {
            String lon=String.format(Locale.ROOT,"%.5f",153-.00002*(i+1));
            rows.append('\n').append(fix("r",i+1,1000+500*i).replace("153.001",lon));
        }
        var run=SessionArchive.load(List.of(entry("r.jsonl",rows.toString()),entry("FM-settings.json",geometry())),()->true,(n,f)->{}).get(0);
        var clock=new java.util.concurrent.atomic.AtomicLong(1000);
        var active=new java.util.concurrent.atomic.AtomicBoolean(true);
        var commands=new ArrayList<String>();
        var motors=new ReplayMount(clock::get,0x800000,0x800000);
        var link=new GoTo.Model() {
            boolean firstTiltStopCheck=true;
            public long time(){return clock.get();}
            public String reply(String cmd,long now) throws java.io.IOException {
                commands.add(cmd);
                if(cmd.equals("J1")) active.set(false);
                if(cmd.equals("f2") && !active.get() && firstTiltStopCheck) {
                    firstTiltStopCheck=false;
                    return "011";
                }
                return motors.reply(cmd,now);
            }
        };
        var ref=drive(clock::get).calibrated();
        var realDrive=new SessionPlayer.Drive(new GoTo(link,(n,f)->{}),ref,ReplayMount.CPR,ReplayMount.CPR,ReplayMount.PAN,100);
        var camera=new TestCamera();
        SessionPlayer.play(run,FmService.DEFAULTS,realDrive,camera,(n,f)->{},active::get,()->true,
            (id,count,pan,quality,map)->{},clock::get,clock::addAndGet);
        assertEquals(List.of("start","stop"),camera.actions);
        assertFalse(camera.published.isEmpty());
        assertTrue("normal LT issued pan Start on the supplied drive",commands.contains("J1"));
        assertEquals(List.of("K1","K2","f1","f2","K2","f2"),commands.subList(commands.size()-6,commands.size()));
    }

    @Test public void missingCanonStopEventDoesNotHoldReplayButLocalClipsMustFinish() throws Exception {
        var pending=new CameraRecording.TrackingStop();
        pending.claim();
        assertFalse(pending.confirm((method,path,body)->"{}",1000));
        var unconfirmed=new java.util.concurrent.CountDownLatch(1);
        SessionPlayer.finishLocalClip(VideoInput.CANON,unconfirmed,()->{throw new AssertionError("Waited for Canon");},
            ()->fail("Canon blocked replay"));
        assertTrue(pending.needed());
        for(VideoInput local:List.of(VideoInput.PHONE,VideoInput.HDMI)) {
            var released=new java.util.concurrent.CountDownLatch(1);
            SessionPlayer.finishLocalClip(local,released,()->true,released::countDown);
            assertEquals(0,released.getCount());
        }
    }

    @Test public void unavailableCanonDoesNotAbortEitherRunOrSkipMotorStop() throws Exception {
        var run=SessionArchive.load(List.of(entry("r.jsonl",header("r",1)+"\n"+fix("r",1,1000)+"\n"+fix("r",2,1500)),
            entry("FM-settings.json",geometry())),()->true,(n,f)->{}).get(0);
        long[] clock={1000};
        List<String> events=new ArrayList<>();
        var offline=new SessionPlayer.Camera() {
            public CanonRideFeed start(long session){throw new IllegalStateException("SX unreachable");}
            public void position(LiveGpsFilter.Snapshot fix){throw new AssertionError("Camera unavailable");}
            public CameraZoomReader.MapZoom zoom(Long id){throw new AssertionError("Camera unavailable");}
            public void stop(){throw new IllegalStateException("SX Stop unconfirmed");}
        };
        for(int i=0;i<2;i++)
            SessionPlayer.play(run,FmService.DEFAULTS,drive(()->clock[0]),offline,(n,f)->events.add(n),
                ()->true,()->true,(id,count,pan,input,map)->{},()->clock[0],ms->clock[0]+=ms);
        for(String event:List.of("replay_camera_start_error","replay_camera_stop_error","replay_full_stop","replay_run_end"))
            assertEquals(event,2,Collections.frequency(events,event));
    }

    @Test public void cancellationDuringGapDoesNotConsumeNextFix() throws Exception {
        var run=SessionArchive.load(List.of(entry("x.jsonl",header("r",1)+"\n"+fix("r",1,1000)+"\n"+fix("r",2,11000)),
            entry("FM-settings.json",geometry())),()->true,(n,f)->{}).get(0);
        long[] clock={1000};int[] fixes={0};
        SessionPlayer.play(run,FmService.DEFAULTS,drive(()->clock[0]),new TestCamera(),(n,f)->{if(n.equals("replay_raw_fix"))fixes[0]++;},()->clock[0]<1500,()->true,
            (id,count,pan,quality,map)->{},()->clock[0],ms->clock[0]+=ms);
        assertEquals(1,fixes[0]);
        assertEquals(1500,clock[0]);
    }
}
