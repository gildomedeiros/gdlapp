package au.com.gildo.fm;

import android.app.Application;
import android.net.Network;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=Application.class, manifest=Config.NONE, shadows=LtfVideoWindowTest.CanonNetwork.class)
public class LtfVideoWindowTest {
    @Implements(Network.class)
    public static class CanonNetwork {
        static final List<String> buttons=new CopyOnWriteArrayList<>();
        static String pendingEvent="";
        @Implementation protected URLConnection openConnection(URL url) {
            return new HttpURLConnection(url) {
                final ByteArrayOutputStream body=new ByteArrayOutputStream();
                String response="{}";
                public void disconnect() {}
                public boolean usingProxy() { return false; }
                public void connect() {}
                public OutputStream getOutputStream() { return body; }
                public int getResponseCode() {
                    String path=url.getPath();
                    if(path.endsWith("/recbutton")) {
                        String action=body.toString(StandardCharsets.UTF_8).contains("start")?"start":"stop";
                        buttons.add(action);
                        pendingEvent="{\"recbutton\":{\"action\":\""+action+"\"}}";
                    } else if(path.endsWith("/event/polling") && !pendingEvent.isEmpty()) {
                        response=pendingEvent;
                        pendingEvent="";
                    } else if(path.endsWith("/temperature")) response="{\"status\":\"normal\"}";
                    return 200;
                }
                public InputStream getInputStream() { return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)); }
            };
        }
    }

    private void flush(CameraZoomReader reader) throws Exception {
        CountDownLatch ran=new CountDownLatch(1);
        reader.execute(ran::countDown);
        assertTrue(ran.await(5,TimeUnit.SECONDS));
    }

    @Test public void canonStartsOnlyAtTakeoffAndTwoWavesGetSeparateConfirmedStops() throws Exception {
        CanonNetwork.buttons.clear(); CanonNetwork.pendingEvent="";
        String[] values=FmService.DEFAULTS.clone();
        values[FmService.MANUAL_RECORDING_RESOLUTION]="1";
        values[CameraSettings.FIRST+1]="off";
        CameraSettings settings=new CameraSettings(values);
        long session=GoTo.now();
        CanonRideFeed ride=new CanonRideFeed(session,true);
        Network network=Shadow.newInstanceOf(Network.class);
        var reader=new CameraZoomReader(()->settings,()->VideoInput.CANON,()->network,
            ()->new ZoomPlan.Input(100,0,true,session),()->ride,()->-1L,()->null,
            new CameraLog(RuntimeEnvironment.getApplication()),()->{});
        try {
            reader.startTracking(session); flush(reader);
            assertTrue(CanonNetwork.buttons.isEmpty());
            for(int window=1;window<=2;window++) {
                long now=GoTo.now();
                assertTrue(ride.videoWindow(window,now+60_000,now));
                reader.recordingWindowChanged(ride); flush(reader);
                assertEquals("start",CanonNetwork.buttons.get(2*window-2));
                assertFalse(ride.videoWindow(window,now+65_000,now+50));
                reader.recordingWindowChanged(ride); flush(reader);
                assertEquals(2*window-1,CanonNetwork.buttons.size());
                assertTrue(ride.videoWindow(window,-1,GoTo.now()));
                reader.recordingWindowChanged(ride); flush(reader);
                assertEquals("stop",CanonNetwork.buttons.get(2*window-1));
            }
            assertEquals(List.of("start","stop","start","stop"),CanonNetwork.buttons);
        } finally {
            CountDownLatch closed=new CountDownLatch(1);
            reader.close(closed::countDown);
            assertTrue(closed.await(5,TimeUnit.SECONDS));
        }
    }
}
