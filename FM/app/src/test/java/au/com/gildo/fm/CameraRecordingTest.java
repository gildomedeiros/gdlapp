package au.com.gildo.fm;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class CameraRecordingTest {
    private final CameraRecording recording = new CameraRecording();
    private final List<String> actions = new ArrayList<>();
    private long now;

    private final CameraRecording.Exchange camera = (method, path, body) -> {
        actions.add(body);
        return "{}";
    };

    @Test public void stopFmStopsARecordingObservedDuringTrackingWithoutSendingStart() throws IOException {
        CameraRecording.TrackingStop stop=new CameraRecording.TrackingStop();
        stop.observe(recording.observe("{\"recbutton\":{\"status\":\"start\"}}",0),true);
        recording.update(1,0,()->0,camera);
        assertTrue(actions.isEmpty());
        assertTrue(stop.confirm((method,path,body)->{
            actions.add(method+" "+path);
            if(body!=null) assertEquals("{\"action\":\"stop\"}",body);
            return body==null?"{\"recbutton\":{\"action\":\"stop\"}}":"{}";
        },100));
        assertEquals(List.of("POST /shooting/control/recbutton","GET /event/polling"),actions);
        assertFalse(stop.needed());
    }

    @Test public void ackIsInsufficientAndStopIsRetriedUntilAnEventConfirmsIt() throws IOException {
        CameraRecording.TrackingStop stop=new CameraRecording.TrackingStop();
        stop.claim();
        String[] event={"{}"};
        CameraRecording.Exchange exchange=(method,path,body)->{
            actions.add(method);
            return body==null?event[0]:"{}";
        };
        assertFalse(stop.confirm(exchange,0));
        assertTrue(stop.pending());
        event[0]="{\"recbutton\":{\"status\":\"start\"}}";
        assertFalse(stop.confirm(exchange,1000));
        event[0]="{\"recbutton\":{\"status\":\"stop\"}}";
        assertTrue(stop.confirm(exchange,3000));
        assertTrue(stop.confirm(exchange,4000));
        assertEquals(List.of("POST","GET","GET","POST","GET"),actions);
    }

    @Test public void failedFinalStopKeepsRecordingPendingAndCanRecoverAfterWiFiReturns() throws IOException {
        CameraRecording.TrackingStop stop=new CameraRecording.TrackingStop();
        stop.claim();
        assertThrows(IOException.class,()->stop.confirm((method,path,body)->{ throw new IOException("offline"); },0));
        assertTrue(stop.pending());
        assertThrows(CameraRecording.HttpError.class,()->stop.confirm((method,path,body)->{
            if(body!=null) throw new CameraRecording.HttpError(400,"Invalid parameter");
            return "{}";
        },3000));
        assertTrue(stop.needed());
        assertTrue(stop.confirm((method,path,body)->{
            if(body!=null) throw new IOException("lost Stop reply");
            return "{\"recbutton\":{\"action\":\"stop\"}}";
        },6000));
    }

    @Test public void idleCameraOrDefinitelyRejectedStartDoesNotHoldShutdownOpen() throws IOException {
        CameraRecording.TrackingStop stop=new CameraRecording.TrackingStop();
        stop.observe("start",false);
        assertTrue(stop.confirm(camera,0));
        stop.claim();
        assertFalse(new CameraRecording.HttpError(503,"Device busy").rulesOutStart());
        assertTrue(new CameraRecording.HttpError(503,"Mode not supported").rulesOutStart());
        stop.discardRejectedStart();
        assertTrue(stop.confirm(camera,1000));
        assertTrue(actions.isEmpty());
    }

    @Test public void fmDefaultsToTwentyMinutesAndAcceptsContinuousRecording() {
        String[] settings=FmService.DEFAULTS.clone();
        assertEquals(20,new CameraSettings(settings).maxRecordingMinutes);
        settings[CameraSettings.FIRST]="0";
        assertEquals(0,new CameraSettings(settings).maxRecordingMinutes);
    }

    @Test public void startsOnceAndRollsAtTheLimit() throws Exception {
        recording.update(1, 1, () -> now, camera);
        now = 59999;
        recording.update(1, 1, () -> now, camera);
        assertEquals(List.of("{\"action\":\"start\"}"), actions);
        now = 60000;
        recording.update(1, 1, () -> now, camera);
        assertEquals(List.of("{\"action\":\"start\"}", "{\"action\":\"stop\"}", "{\"action\":\"start\"}"), actions);
        assertEquals(60000, recording.startedAt());
    }

    @Test public void usesCameraEventForExistingRecordingAndPreservesTimerOnDuplicate() throws Exception {
        recording.observe("{\"recbutton\":{\"action\":\"start\"}}", 0);
        recording.observe("{\"recbutton\":{\"status\":\"start\"}}", 40000);
        now = 55000;
        recording.update(1, 1, () -> now, camera);
        assertTrue(actions.isEmpty());
        now = 60000;
        recording.update(1, 1, () -> now, camera);
        assertEquals(List.of("{\"action\":\"stop\"}", "{\"action\":\"start\"}"), actions);
    }

    @Test public void zeroLimitAndStoppedAimingDoNotRoll() throws Exception {
        recording.update(1, 0, () -> now, camera);
        now = 90000;
        recording.update(1, 0, () -> now, camera);
        recording.update(-1, 0.5, () -> now, camera);
        assertEquals(List.of("{\"action\":\"start\"}"), actions);
    }

    @Test public void busyStartDoesNotChangeModeOrStopExistingVideo() throws Exception {
        assertThrows(IOException.class, () -> recording.update(1, 0.5, () -> now, (method, path, body) -> {
            actions.add(body);
            throw CameraRecording.HttpError.fromResponse(503, "{\"message\":\"Device busy\"}");
        }));
        now = 2999;
        recording.update(1, 0.5, () -> now, camera);
        assertEquals(List.of("{\"action\":\"start\"}"), actions);
        assertEquals(-1, recording.startedAt());
    }

    @Test public void entersMovieModeWhenCameraRequiresIt() throws Exception {
        recording.update(1, 0.5, () -> now, (method, path, body) -> {
            actions.add(body);
            if (actions.size() == 1) throw CameraRecording.HttpError.fromResponse(503, "{\"message\":\"Mode not supported\"}");
            return "{}";
        });
        assertEquals(List.of("{\"action\":\"start\"}", "{\"action\":\"on\"}", "{\"action\":\"start\"}"), actions);
        assertEquals(0, recording.startedAt());
    }

    @Test public void doesNotStartAgainAfterUnconfirmedStop() throws Exception {
        recording.observe("{\"recbutton\":{\"action\":\"start\"}}", 0);
        now = 60000;
        assertThrows(IOException.class, () -> recording.update(1, 1, () -> now, (method, path, body) -> {
            actions.add(body);
            throw new IOException("Timeout");
        }));
        assertEquals(List.of("{\"action\":\"stop\"}"), actions);
        assertEquals(0, recording.startedAt());
    }

    @Test public void startsNextClipWhenCameraAlreadyStoppedBeforeTheStopCommand() throws Exception {
        recording.observe("{\"recbutton\":{\"action\":\"start\"}}", 0);
        now = 60000;
        recording.update(1, 1, () -> now, (method, path, body) -> {
            actions.add(body);
            if (actions.size() == 1) throw CameraRecording.HttpError.fromResponse(400, "{\"message\":\"Invalid parameter\"}");
            return "{}";
        });
        assertEquals(List.of("{\"action\":\"stop\"}", "{\"action\":\"start\"}"), actions);
    }
}
