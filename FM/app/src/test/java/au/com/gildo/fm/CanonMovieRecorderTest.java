package au.com.gildo.fm;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.util.*;

public class CanonMovieRecorderTest {
    final String fhd="fhd_2500_ipb_standard", uhd="4k_2500_ipb_standard";
    @Test public void takeoffOnlyVideoUsesOneClipAcrossPanPausesAndSpeedExtensions() {
        CanonRideFeed gated=new CanonRideFeed(1000,true);
        assertEquals(-1,gated.recordingId(1000));
        assertTrue(gated.videoWindow(1,22000,2000));
        long clip=gated.recordingId(2000); assertEquals(2000,clip);
        assertFalse(gated.videoWindow(1,24000,4000));
        assertEquals(clip,gated.recordingId(23999));
        assertEquals(-1,gated.recordingId(24000));
        assertTrue(gated.videoWindow(1,24000,24000));
        assertFalse(gated.videoWindow(1,24000,25000));
        assertTrue(gated.videoWindow(2,46000,26000));
        assertNotEquals(clip,gated.recordingId(26000));
        CanonRideFeed continuous=new CanonRideFeed(1000);
        assertFalse(continuous.videoWindow(2,46000,26000));
        assertEquals(1000,continuous.recordingId(50000));
    }

    final CanonRideFeed feed=new CanonRideFeed(1);
    final CameraRecording recording=new CameraRecording();
    final List<String> commands=new ArrayList<>(), events=new ArrayList<>();
    long now;
    String quality=uhd, temp="normal", mode="on";
    boolean active=true, failTemperature, failWrite, invalidStop;
    CanonMovieRecorder recorder;
    public CanonMovieRecorderTest() {
        String[] values=FmService.DEFAULTS.clone();
        values[FmService.CANON_RIDE_OFF_MIN]="0.1";
        values[FmService.CANON_FHD_MIN]="0.2";
        values[FmService.CANON_HEAT_MIN]="0.3";
        values[CameraSettings.FIRST]="1";
        values[FmService.CANON_POLL_SECONDS]="0.1";
        recorder=new CanonMovieRecorder(1,new CameraSettings(values),feed,(event,fields)->
                events.add(event+" "+Arrays.toString(fields)),()->now);
    }

    String exchange(String method,String path,String body) throws IOException {
        if(!active) throw new IOException("ended");
        if(!recorder.allowsWrite(method,path,body)) throw new IOException("deferred");
        if(body!=null) recorder.sending(path,body);
        if(path.endsWith("temperature")) {
            if(failTemperature) throw new IOException("offline");
            return "{\"status\":\""+temp+"\"}";
        }
        if(path.endsWith("moviemode")) {
            if(method.equals("POST")) mode="on";
            return "{\"status\":\""+mode+"\"}";
        }
        if(path.endsWith("moviequality")) {
            if(method.equals("PUT")) {
                if(failWrite) throw new IOException("quality rejected");
                quality=(String)((Map<?,?>)ConfigJson.parse(body)).get("value");
                commands.add(quality);
            }
            return "{\"value\":\""+quality+"\",\"ability\":[\""+uhd+"\",\""+fhd+"\"]}";
        }
        if (invalidStop && body.contains("stop"))
            throw CameraRecording.HttpError.fromResponse(400,"{\"message\":\"Invalid parameter\"}");
        commands.add(body.contains("start")?"start":"stop");
        return "{}";
    }

    void event(String action) {
        recording.observe("{\"recbutton\":{\"action\":\""+action+"\"}}",now);
        recorder.observed(action,now);
    }
    void tick(long at,Boolean ride) throws IOException {
        now=at;
        feed.publish(ride,now,now+100_000,100L);
        recorder.update(recording,this::exchange,()->active);
    }
    void start() throws IOException {
        mode="off";
        tick(0,null);
        assertEquals("on",mode);
        assertEquals(List.of(fhd,"start"),commands);
        now=100;event("start");tick(100,false);commands.clear();
    }
    void reach4k() throws IOException {
        tick(12100,false);
        assertEquals(List.of("stop"),commands);
        now+=10;event("stop");tick(now,false);
        assertEquals(List.of("stop",uhd,"start"),commands);
        now+=10;event("start");commands.clear();
    }

    @Test public void manualResolutionSplitsOnlyAtClipLimitAndWaitsForStopEvent() throws Exception {
        String[] values=FmService.DEFAULTS.clone();
        values[FmService.MANUAL_RECORDING_RESOLUTION]="1";
        values[CameraSettings.FIRST]="1";
        recorder=new CanonMovieRecorder(1,new CameraSettings(values),feed,(name,fields)->{},()->now);
        temp="warning";
        tick(0,true);
        event("start");
        tick(10_000,false);
        tick(59_999,true);
        assertEquals(List.of("start"),commands);
        assertEquals("Manual resolution",recorder.qualityLabel());
        assertFalse(recorder.allowsWrite("PUT","/shooting/settings/moviequality","{}"));
        tick(60_000,true);
        tick(60_001,true);
        assertEquals(List.of("start","stop"),commands);
        event("stop");
        tick(60_002,true);
        assertEquals(List.of("start","stop","start"),commands);
        assertEquals(uhd,quality);
    }

    @Test public void startupFinishesDuringRideOrGpsLossWithoutInterruptingClip() throws Exception {
        start();
        tick(11900,true);tick(12200,true);tick(30000,null);
        assertTrue(commands.isEmpty());
        tick(31000,false);tick(36000,false);
        assertTrue(commands.isEmpty());
        tick(37000,false);
        tick(48999,false);assertTrue(commands.isEmpty());
        tick(49000,false);assertEquals(List.of("stop"),commands);
    }

    @Test public void noQualityWriteOrStartUntilCanonReportsStopAndLogContainsGap() throws Exception {
        start();tick(12100,false);
        tick(13000,false);assertEquals(List.of("stop"),commands);
        now=14000;event("stop");tick(14000,false);
        now=14200;event("start");
        assertEquals(List.of("stop",uhd,"start"),commands);
        assertTrue(events.stream().anyMatch(x->x.contains("observedGapMs, 200") && x.contains("maxGapMs, 2100")));
    }

    @Test public void anotherRideCancelsGraceAndMissingGpsRequiresFreshOffInterval() throws Exception {
        start();reach4k();
        tick(14000,true);tick(16000,false);tick(21000,true);tick(23000,false);
        tick(28000,null);tick(35000,null);tick(36000,false);tick(41999,false);
        assertTrue(commands.isEmpty());
        tick(42000,false);assertEquals(List.of("stop"),commands);
        now=42020;event("stop");tick(now,false);event("start");tick(now,false);
        assertEquals(fhd,quality);
        commands.clear();tick(54020,false);assertEquals(List.of("stop"),commands);
    }

    @Test public void heatOverridesRideThenWaitsForFreshTemperatureAndRideOff() throws Exception {
        start();reach4k();
        temp="warning";tick(14000,true);
        assertEquals(List.of("stop"),commands);
        now=14500;event("stop");tick(now,true);event("start");tick(now,true);
        assertEquals(fhd,quality);commands.clear();
        tick(20000,true);tick(32500,true); // still hot; renew for another interval
        temp="normal";tick(43000,true);failTemperature=true;tick(50600,true);
        failTemperature=false;tick(51000,true);assertTrue(commands.isEmpty());
        assertTrue(events.stream().anyMatch(x->x.contains("heat_cooldown, action, extended")));
    }

    @Test public void heatInExistingFullHdDoesNotSplitClipAndClipLimitDoesNotResetHeatTimer() throws Exception {
        start();temp="warning";tick(300,true);
        tick(18300,true);tick(36300,true);tick(54300,true);assertTrue(commands.isEmpty());
        tick(60100,true);now=60200;event("stop");tick(now,true);event("start");
        assertEquals(List.of("stop","start"),commands);
        assertTrue(events.stream().anyMatch(x->x.contains("clip_limit")));
        assertEquals(1,events.stream().filter(x->x.contains("heat_cooldown, action, started")).count());
    }

    @Test public void unsupportedOrRejectedSwitchResumesRecordingAndDoesNotRepeatedlyCutClip() throws Exception {
        start();tick(12100,false);now=12200;event("stop");
        failWrite=true;tick(now,false);event("start");tick(15000,false);
        assertEquals(List.of("stop","start"),commands);
        assertTrue(events.stream().anyMatch(x->x.startsWith("camera_quality_error")));
        assertNull(CanonMovieRecorder.choose(CanonQualityPolicy.Size.UHD,fhd,List.of(fhd)));
        assertEquals(fhd,CanonMovieRecorder.choose(CanonQualityPolicy.Size.FHD,uhd,
                List.of("fhd_11988_ipb_standard",fhd)));
    }

    @Test public void missingStopEventRecoversAtExistingResolutionWithoutGuessingGap() throws Exception {
        start();tick(12100,false);
        invalidStop=true;tick(15200,false);
        assertEquals(List.of("stop","start"),commands);
        assertEquals(fhd,quality);
        assertTrue(events.stream().anyMatch(x->x.startsWith("camera_stop_event_missing")));
        assertFalse(events.stream().anyMatch(x->x.startsWith("camera_recording_gap")));
    }

    @Test public void rideBeginningAfterStopRequestPreservesResolutionOnRestart() throws Exception {
        start();tick(12100,false);now=12300;event("stop");tick(now,true);
        assertEquals(List.of("stop","start"),commands);
        assertEquals(fhd,quality);
    }
}
