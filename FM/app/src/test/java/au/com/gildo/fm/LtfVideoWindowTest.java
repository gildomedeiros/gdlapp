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
        static final List<String> zoomCommands=new CopyOnWriteArrayList<>();
        static int zoomValue;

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
                    } else if(path.endsWith("/zoom")) {
                        if("POST".equals(getRequestMethod())) {
                            String value=body.toString(StandardCharsets.UTF_8);
                            zoomCommands.add(value);
                            zoomValue=Integer.parseInt(value.replaceAll("[^0-9]",""));
                        }
                        response="{\"value\":"+zoomValue+",\"ability\":{\"min\":0,\"max\":200,\"step\":1}}";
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

    @Test public void liveScaleRefreshSendsThePlannedZoomAndRespectsSnapPriority() throws Exception {
        String[] values=FmService.DEFAULTS.clone();
        values[CameraSettings.FIRST+1]="bands"; values[CameraSettings.SCALES]="[1.8]";
        values[FmService.CANON_POLL_SECONDS]="3600";
        var config=new java.util.concurrent.atomic.AtomicReference<>(new CameraSettings(values));
        var network=new java.util.concurrent.atomic.AtomicReference<Network>();
        long session=1234;
        var input=new ZoomPlan.Input(100,0,true,session,1,true);
        var photos=new java.util.concurrent.atomic.AtomicReference<LtfSnapShutter>();
        var reader=new CameraZoomReader(config::get,()->VideoInput.CANON,network::get,()->input,()->null,()->photos.get()==null?-1L:session,
            photos::get,new CameraLog(RuntimeEnvironment.getApplication()),()->{});
        try {
            flush(reader);
            CanonNetwork.zoomValue=0; CanonNetwork.zoomCommands.clear(); CanonNetwork.buttons.clear();
            network.set(Shadow.newInstanceOf(Network.class));
            values[CameraSettings.SCALES]="[1.9]"; config.set(new CameraSettings(values));
            reader.refreshLtfZoom(session,config.get()); flush(reader);
            int target=new ZoomPlan().decide(config.get(),input,0,0,200,1).target;
            assertEquals(target,CanonNetwork.zoomValue);
            assertEquals(1,CanonNetwork.zoomCommands.size());
            long[] clock={1000};
            var mount=new GoTo(new GoTo.Model(){
                public long time(){return clock[0];}
                public String reply(String command,long at){return "";}
            },(e,v)->{});
            var shutter=new LtfSnapShutter(mount,new LtfBurstPolicy(20,6000,6000,0,1.5,2000),reader::resumePhotoZoom);
            photos.set(shutter);
            shutter.queueStartupTest(); shutter.pressIfDue();
            values[CameraSettings.SCALES]="[2.0]"; config.set(new CameraSettings(values));
            reader.refreshLtfZoom(session,config.get()); flush(reader);
            assertEquals(1,CanonNetwork.zoomCommands.size());
            photos.set(null);
            reader.refreshLtfZoom(session+1,config.get()); flush(reader);
            assertEquals(1,CanonNetwork.zoomCommands.size());
            photos.set(shutter);
            // Releasing the contact rechecks the last selected scale through the ordinary burst path.
            clock[0]+=500; shutter.releaseIfDue(); flush(reader);
            assertEquals(2,CanonNetwork.zoomCommands.size());
            assertEquals(new ZoomPlan().decide(config.get(),input,0,0,200,1).target,CanonNetwork.zoomValue);
            assertTrue(CanonNetwork.buttons.isEmpty());
        } finally {
            CountDownLatch closed=new CountDownLatch(1);
            reader.close(closed::countDown);
            assertTrue(closed.await(5,TimeUnit.SECONDS));
        }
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
