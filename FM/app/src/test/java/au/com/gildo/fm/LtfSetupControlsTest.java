package au.com.gildo.fm;

import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=Application.class, manifest=Config.NONE)
public class LtfSetupControlsTest {
    private static Field field(Object owner,String name) throws Exception {
        Field field=owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void render(MainActivity activity) throws Exception {
        var render=MainActivity.class.getDeclaredMethod("render");
        render.setAccessible(true);
        render.invoke(activity);
    }

    @Test public void readingsStayWithFlagsAndPreviewFollowsLiveMapOnMainScreen() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var readings=(View)field(activity,"dashboardTelemetry").get(activity);
        var screen=(LinearLayout)readings.getParent();
        var flagRow=(View)field(activity,"videoInputFlagRow").get(activity);
        assertSame(screen,flagRow.getParent());
        assertTrue(screen.indexOfChild(flagRow)<screen.indexOfChild(readings));
        var scroll=(ScrollView)screen.getChildAt(screen.indexOfChild(readings)+1);
        var main=(LinearLayout)scroll.getChildAt(0);
        var setup=(FieldSetupTimeline)field(activity,"setup").get(activity);
        var calibration=setup.body(FieldSetupTimeline.Step.CALIBRATE);
        assertEquals("Calibrate here",((Button)calibration.getChildAt(0)).getText().toString());
        assertEquals("Go to landmark",((Button)calibration.getChildAt(1)).getText().toString());
        var preview=(Button)field(activity,"cameraPreviewButton").get(activity);
        assertSame(main,preview.getParent());
        assertEquals("Live Map",((Button)main.getChildAt(main.indexOfChild(preview)-1)).getText().toString());
        assertTrue(main.getChildAt(main.indexOfChild(preview)+1) instanceof android.widget.ImageView);
    }

    @Test public void stopFmComesAfterSettingsAndBeforeTheFinalReportSection() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var stop=(Button)field(activity,"stopFm").get(activity);
        var main=(LinearLayout)stop.getParent();
        int i=main.indexOfChild(stop);
        assertEquals("Stop FM",stop.getText().toString());
        assertTrue(stop.hasOnClickListeners());
        assertSame(field(activity,"settingsPanel").get(activity),main.getChildAt(i-1));
        assertTrue(((Button)main.getChildAt(i+1)).getText().toString().endsWith("Report"));
        assertSame(field(activity,"reportPanel").get(activity),main.getChildAt(i+2));
        assertEquals(main.getChildCount()-1,i+2);
    }

    @Test public void afterTapSpeedSitsBelowNormalSpeedAndSavesIndependently() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var prefs=service.getSharedPreferences("fm",0);
            SettingsFile.cache(prefs,FmService.DEFAULTS.clone());
            field(service,"foreground").set(service,true);
            field(service,"settingsLoaded").set(service,true);
            field(activity,"service").set(activity,service);
            render(activity);
            var panel=(LinearLayout)field(activity,"settingsPanel").get(activity);
            var inputs=(EditText[])field(activity,"inputs").get(activity);
            var normal=inputs[FmService.LTF_WAVE_KMH];
            var armed=inputs[FmService.LTF_TAP_WAVE_KMH];
            int row=panel.indexOfChild(normal);
            var testHold=inputs[FmService.LTF_POST_AIM_HOLD];
            assertSame(testHold,panel.getChildAt(panel.indexOfChild(inputs[FmService.LTF_POST_RIDE])+2));
            assertEquals("1",testHold.getText().toString());
            var label=(android.widget.TextView)panel.getChildAt(row+1);
            assertEquals("LTF wave ride speed threshold after tap (km/h)",label.getText().toString());
            assertSame(armed,panel.getChildAt(row+2));
            assertEquals(armed.getId(),label.getLabelFor());
            assertTrue(armed.isEnabled());
            assertEquals("9",armed.getText().toString());
            armed.setText("10.5");
            armed.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            ((ExecutorService)field(service,"settingsWatcher").get(service)).submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNull(armed.getError());
            var saved=SettingsFile.parseDocument(SettingsFile.contents(service,prefs)).getJSONObject("settings");
            assertEquals("10.5",saved.getString(FmService.KEYS[FmService.LTF_TAP_WAVE_KMH]));
            assertEquals("12",saved.getString(FmService.KEYS[FmService.LTF_WAVE_KMH]));
        } finally {
            service.onDestroy();
        }
    }

    @Test public void ltfEditKeepsHiddenTrackingAndNetworkValuesAndDiscoveryStillSaves() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var prefs=service.getSharedPreferences("fm",0);
            var initial=FmService.DEFAULTS.clone();
            initial[4]="192.168.4.17";
            initial[FmService.LIVE_PAN_SPEED_MULTIPLIER]="1.3";
            initial[FmService.LIVE_GPS_JUMP_KMH]="30";
            initial[FmService.WAVE_RIDE_THRESHOLD_KMH]="14";
            initial[FmService.GPG2_FIRST]="2";
            SettingsFile.cache(prefs,initial);
            SettingsFile.write(service,prefs,new SettingsFile.Snapshot(initial,"007",HotspotSettings.cached(prefs)));
            field(service,"foreground").set(service,true);
            field(service,"settingsLoaded").set(service,true);
            field(activity,"service").set(activity,service);
            render(activity);

            var inputs=(EditText[])field(activity,"inputs").get(activity);
            var hidden=new ArrayList<>(List.of(0,1,2,3,4,5,FmService.HS_GAP_WARNING,
                FmService.PR_DISTANCE,FmService.PR_DELAY,FmService.PR_WAVE_WINDOW,
                FmService.LIVE_PAN_SPEED_MULTIPLIER,FmService.LIVE_TILT_SPEED,FmService.LIVE_GPS_HOLD,
                FmService.LIVE_GPS_JUMP_KMH,FmService.WAVE_RIDE_THRESHOLD_KMH,
                FmService.LIVE_GPS_REVERSAL_TOLERANCE,FmService.LIVE_PAN_LEAD,FmService.SIMULATOR_SHOT_WIDTH));
            for(int i=FmService.GPG2_FIRST;i<=FmService.GPG2_LAST;i++) hidden.add(i);
            for(int i:hidden) assertNull(FmService.KEYS[i],inputs[i]);
            assertNotNull(inputs[FmService.LIVE_MIN_RANGE]);
            assertNotNull(inputs[FmService.LTF_GPS_AGE]);
            assertNotNull(inputs[FmService.LTF_WAVE_KMH]);
            assertSame(field(activity,"reportPanel").get(activity),((Button)field(activity,"chooseCsv").get(activity)).getParent());

            var writer=(ExecutorService)field(service,"settingsWatcher").get(service);
            var armed=inputs[FmService.LTF_TAP_WAVE_KMH];
            armed.setText("10");
            armed.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            writer.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var saved=SettingsFile.parseDocument(SettingsFile.contents(service,prefs)).getJSONObject("settings");
            assertEquals("10",saved.getString(FmService.KEYS[FmService.LTF_TAP_WAVE_KMH]));
            for(int i:hidden) assertEquals(FmService.KEYS[i],initial[i],saved.getString(FmService.KEYS[i]));

            var select=MainActivity.class.getDeclaredMethod("saveDiscoveredAddress",boolean.class,String.class);
            select.setAccessible(true);
            select.invoke(activity,true,"192.168.4.25");
            writer.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            saved=SettingsFile.parseDocument(SettingsFile.contents(service,prefs)).getJSONObject("settings");
            assertEquals("192.168.4.25",saved.getString("GTi IP"));
            assertEquals(initial[5],saved.getString("GTi port"));
        } finally {
            service.onDestroy();
        }
    }

    @Test public void skipIntroIsOnlyVisibleUntilIntroExit() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        field(activity,"service").set(activity,service);
        field(service,"ltfRunning").set(service,true);
        field(service,"busy").set(service,true);
        Button skip=(Button)field(activity,"ltfSkipIntro").get(activity);
        var stages=new LtfStages(new LtfStages.Config(50,4,2000,30000),1000,(e,f)->{},
            ()->new Gpf.AimOptions(1,true,9,0),()->{});
        field(service,"liveStages").set(service,stages);
        stages.start();
        render(activity);
        assertEquals(View.VISIBLE,skip.getVisibility());
        assertTrue(skip.isEnabled());
        skip.performClick();
        stages.advance(1020,2000);
        render(activity);
        assertEquals("S01",stages.stage());
        assertEquals(View.GONE,skip.getVisibility());
        service.onDestroy();
    }

    @Test public void liveSnapButtonSendsOnePressWithoutGpsOrCanon() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        field(activity,"service").set(activity,service);
        field(service,"ltfRunning").set(service,true);
        field(service,"busy").set(service,true);
        List<String> wire=new ArrayList<>();
        GoTo.Trace trace=(event,fields)->{};
        var mount=new GoTo(new GoTo.Model(){
            public long time(){return GoTo.now();}
            public String reply(String command,long at){wire.add(command);return "";}
        },trace);
        var gps=new Gpf(new GoTo.Point(-28,153,0),0,2000,5,90,12,()->1,trace);
        var controller=new Ltf(mount,null,null,gps,()->true,()->new Gpf.AimOptions(1,false,0,0),null,
            new Ltf.Speeds(800,9,1.1),20000,1.5,1.5,null,.5);
        field(service,"ltfController").set(service,controller);
        Button button=(Button)field(activity,"ltfSnap").get(activity);
        render(activity);
        assertFalse(button.isEnabled());
        assertEquals(View.GONE,button.getVisibility());
        var shutter=new LtfSnapShutter(mount,new LtfBurstPolicy(8,6000,6000,3000,1.5,2000),s->{});
        field(service,"ltfPhotos").set(service,shutter);
        render(activity);
        assertFalse(service.ready());
        assertTrue(button.isEnabled());
        assertEquals(View.VISIBLE,button.getVisibility());
        assertTrue(button.performClick());
        shutter.pressIfDue();
        assertEquals(List.of("O11"),wire);
        field(service,"ltfStop").set(service,true);
        render(activity);
        assertFalse(button.isEnabled());
    }

    @Test public void liveZoomButtonsReadAndSaveTheCanonArrayInOrder() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        field(activity,"service").set(activity,service);
        String[] initial=FmService.DEFAULTS.clone();
        initial[CameraSettings.SCALES]="[1.8, 2.2]";
        initial[FmService.MANUAL_CAMERA]="true";
        var prefs=service.getSharedPreferences("fm",0);
        SettingsFile.cache(prefs,initial);
        SettingsFile.write(service,prefs,new SettingsFile.Snapshot(initial,"007",HotspotSettings.cached(prefs)));
        field(service,"cameraSettings").set(service,new CameraSettings(initial));
        field(service,"ltfRunning").set(service,true);
        var errors=new ArrayList<String>();
        var writer=new LtfLeadSaves((a,o)->fail("unexpected lead edit"),errors::add);
        field(service,"ltfLeadSaves").set(service,writer);
        render(activity);
        var rows=(android.widget.LinearLayout)field(activity,"ltfZoomRows").get(activity);
        assertEquals(View.VISIBLE,rows.getVisibility());
        var first=(android.widget.LinearLayout)rows.getChildAt(0);
        var second=(android.widget.LinearLayout)rows.getChildAt(1);
        assertEquals("1.8",((android.widget.TextView)first.getChildAt(2)).getText().toString());
        first.getChildAt(3).performClick(); first.getChildAt(3).performClick();
        second.getChildAt(1).performClick();
        var events=new ArrayList<String>();
        writer.finish((e,v)->events.add(e));
        assertEquals(List.of(),errors);
        assertEquals(List.of("ltf_zoom_scale_saved","ltf_zoom_scale_saved","ltf_zoom_scale_saved"),events);
        assertArrayEquals(new double[]{2.0,2.1},service.liveLtfZoomSettings().zoomMultipliers,0);
        var reload=SettingsFile.read(service,prefs);
        var disk=SettingsFile.parseDocument(SettingsFile.contents(service,prefs)).getJSONObject("settings");
        var scales=disk.getJSONArray("Canon zoom scales");
        assertEquals(2,scales.length());
        assertEquals(2.0,scales.getDouble(0),0);
        assertEquals(2.1,scales.getDouble(1),0);
        assertEquals(initial[FmService.LTF_LEAD],SettingsFile.cached(prefs)[FmService.LTF_LEAD]);
        assertNotNull(reload);
        render(activity);
        assertEquals("2.0",((android.widget.TextView)first.getChildAt(2)).getText().toString());
        field(service,"ltfReplayRunning").set(service,true);
        render(activity);
        assertEquals(View.GONE,rows.getVisibility());
    }

    @Test public void liveVideoShowsReceivedTapsAndEnablesMarker() throws Exception {
        checkLiveDashboardAndMarker(false);
    }

    @Test public void liveSnapShowsReceivedTapsAndEnablesMarker() throws Exception {
        checkLiveDashboardAndMarker(true);
    }

    private void checkLiveDashboardAndMarker(boolean photos) throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        field(activity,"service").set(activity,service);
        field(service,"ltfRunning").set(service,true);
        field(service,"busy").set(service,true);
        var markers=new LtfRunMarkers();
        field(service,"ltfMarkers").set(service,markers);
        GoTo.Trace log=(e,v)->{};
        var gps=new Gpf(new GoTo.Point(-28,153,0),0,2000,5,90,12,()->1,log);
        var mount=new GoTo(new ReplayMount(GoTo::now,0x800000,0x800000),log);
        var pan=new Ltf(mount,null,null,gps,()->true,()->new Gpf.AimOptions(1,false,0,0),null,
            new Ltf.Speeds(800,9,1.1),20000,1.5,1.5,null,.5);
        var shutter=photos?new LtfSnapShutter(mount,new LtfBurstPolicy(-1,6000,2000,0,1.5,2000),s->{}):null;
        field(service,"ltfPhotos").set(service,shutter);
        field(service,"ltfController").set(service,pan);
        render(activity);
        var box=(android.widget.TextView)field(activity,"dashboardTelemetry").get(activity);
        String status=box.getText().toString();
        for(String item:List.of("Tap takeoffs [0, 0]","Speed takeoffs 0","Confirmed HS starts 0","Surfer-to-mount","zoom"))
            assertTrue(status,status.contains(item));
        var receiver=new LoRaEvents();
        LoRaEvents.Listener listener=(line,at,event,outcome)->LtfSnapShutter.receiverEvent(log,shutter,gps,line,at,event,outcome);
        for(int i=0;i<6;i++) receiver.dispatch("RX,EVENT,SINGLE_TAP,1,7,42,183450",GoTo.now(),listener);
        receiver.dispatch("RX,EVENT,DOUBLE_TAP,1,7,43,184450",GoTo.now(),listener);
        render(activity);
        assertTrue(box.getText().toString().contains("Tap takeoffs [0, 2]"));
        var button=(Button)field(activity,"ltfMark").get(activity);
        assertEquals(View.VISIBLE,button.getVisibility());
        assertFalse(service.ready());
        assertTrue(button.isEnabled());
        button.performClick();
        var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
        markers.drain((e,v)->fail("Cancel wrote "+e));
        button.performClick();
        dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        ((EditText)Shadows.shadowOf(dialog).getView()).setText("Board at the peak");
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        var entries=new ArrayList<String>();
        markers.drain((e,v)->{entries.add(e); assertTrue(java.util.Arrays.asList(v).contains("Board at the peak"));});
        assertEquals(List.of("ltf_test_marker"),entries);
        field(service,"ltfReplayRunning").set(service,true);
        render(activity);
        assertEquals(View.GONE,button.getVisibility());
        assertFalse(button.isEnabled());
        assertFalse(box.getText().toString().contains("triggered HS"));
    }

    @Test public void lokoHelloAndMixedDatagramArmHsAndTriggerOneBurst() throws Exception {
        var service=Robolectric.buildService(FmService.class).create().get();
        var loop=java.net.InetAddress.getLoopbackAddress();
        try(var ground=new java.net.DatagramSocket(0,loop); var phone=new java.net.DatagramSocket(0,loop)) {
            ground.setSoTimeout(1000); phone.setSoTimeout(10);
            field(service,"gps").set(service,phone);
            field(service,"receiver").set(service,ground.getLocalSocketAddress());
            var poll=FmService.class.getDeclaredMethod("readReceiverGps",long.class,java.util.function.Consumer.class);
            poll.setAccessible(true);
            poll.invoke(service,GoTo.now()+5000,null);
            var hello=new java.net.DatagramPacket(new byte[32],32);
            ground.receive(hello);
            assertEquals("HELLO",new String(hello.getData(),0,hello.getLength(),java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals(phone.getLocalPort(),hello.getPort());

            var wire=new ArrayList<String>();
            var events=new ArrayList<String>();
            GoTo.Trace log=(e,v)->events.add(e);
            var motors=new ReplayMount(GoTo::now,0x800000,0x800000);
            var mount=new GoTo(new GoTo.Model(){
                public long time(){return GoTo.now();}
                public String reply(String cmd,long at) throws java.io.IOException {
                    wire.add(cmd); return cmd.startsWith("O")?"":motors.reply(cmd,at);
                }
            },log);
            var pivot=new GoTo.Point(-28,153,2);
            var gps=new Gpf(pivot,0,2000,5,50,12,()->-1,log);
            var shutter=new LtfSnapShutter(mount,new LtfBurstPolicy(20,6000,6000,3000,1.5,2000),s->{});
            var pan=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
                new GoTo.Reference(pivot,0,0,0x800000,0x800000,1,-1),gps,()->true,
                ()->new Gpf.AimOptions(-1,false,0,0),ReplayMount.PAN,new Ltf.Speeds(800,9,1.1),20000,1.5,1.5,null,.5);
            pan.setKickoffMs(3000); pan.enableSnap(shutter,()->{});
            field(service,"liveLtfEvents").set(service,(LoRaEvents.Listener)(line,at,event,outcome)->
                LtfSnapShutter.receiverEvent(log,shutter,gps,line,at,event,outcome));
            String tap="RX,EVENT,DOUBLE_TAP,1,7,42,183450";
            byte[] payload=("RX,GPS,21,183400,-28.0,153.001,8,1,-80,8,0\nRAW,NOFIX,22,183900,0,379,-102,-3.5,2,1,3979\n"+tap+"\n"+tap)
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            ground.send(new java.net.DatagramPacket(payload,payload.length,hello.getSocketAddress()));
            java.util.function.Consumer<Object> feed=row->{
                try {
                    gps.observeLive((String)field(row,"line").get(row),(LoRaTelemetry)field(row,"fix").get(row),
                        field(row,"receivedAt").getLong(row),(String)field(row,"rejection").get(row),
                        false,(Long)field(row,"deviceId").get(row),GoTo.now());
                } catch(Exception failure) { throw new AssertionError(failure); }
            };
            poll.invoke(service,GoTo.now(),feed);
            assertEquals(21,gps.fresh(GoTo.now()).packet());
            assertEquals(2,events.stream().filter("gpf_raw"::equals).count());
            assertEquals(1,events.stream().filter("ltf_tap_armed"::equals).count());
            shutter.syncRide(GoTo.now(),gps.rideUntil(),21L);
            pan.tick();
            assertEquals("O11",wire.get(0));
            assertFalse(wire.contains("J1"));
            gps.observe(LoRaTelemetry.parse("RX,GPS,22,184400,-27.999989,153.000998,8,1,-80,8,0"),
                GoTo.now(),null);
            shutter.syncRide(GoTo.now(),gps.rideUntil(),22L);
            pan.tick();
            assertTrue(wire.indexOf("J1")>0);
            assertTrue(events.contains("ltf_hs_kickoff_started"));
            assertEquals(new Ltf.HsCounts(1,1,0),pan.hsCounts());
            shutter.finish(); assertEquals("O10",wire.get(wire.size()-1));
        }
    }

    @Test public void manualCameraCanFinishStepSevenWithoutDistanceOrMotorCommand() throws Exception {
        var service=Robolectric.buildService(FmService.class).create().get();
        String[] settings=FmService.DEFAULTS.clone();
        settings[FmService.MANUAL_CAMERA]="true";
        settings[TargetElevationCheck.TARGET]="2.3";
        new LandmarkCalibration(90,-2).saveReference(settings,new GoTo.Encoders(100,200));
        SettingsFile.cache(service.getSharedPreferences("fm",0),settings);
        field(service,"settings").set(service,settings);
        field(service,"cameraSettings").set(service,new CameraSettings(settings));
        field(service,"foreground").set(service,true);
        var connection=field(service,"gtiConnection");
        var constructor=connection.getType().getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        // A disconnected test transport makes any attempted GTi command fail the test.
        connection.set(service,constructor.newInstance(new InetSocketAddress("127.0.0.1",11880),null,null,null,null));
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        field(activity,"service").set(activity,service);
        Button accept=(Button)field(activity,"acceptSaved").get(activity);
        render(activity);
        assertFalse(accept.isEnabled());
        var session=(LandmarkCalibration.Session)field(service,"calibrationSession").get(service);
        session.captured(settings);
        ((EditText)field(activity,"elevationRange").get(activity)).setText("");
        render(activity);
        assertFalse(((Button)field(activity,"checkAim").get(activity)).isEnabled());
        assertEquals(View.VISIBLE,accept.getVisibility());
        assertTrue(accept.isEnabled());
        assertTrue(accept.performClick());
        ((ExecutorService)field(service,"worker").get(service)).submit(()->{}).get(5,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        render(activity);
        assertTrue(service.resultText(),service.surferSetupReady());
        assertEquals(2.3,service.confirmedSightReading().height(),0);
        assertFalse(service.confirmedSightReading().hasSightRange());
        assertEquals(View.GONE,accept.getVisibility());
        assertTrue(service.connectionFlag(ConnectionFlag.Channel.TARGET_ELEVATION).label().contains("no sight check"));
    }
}
