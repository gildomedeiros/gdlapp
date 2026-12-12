package au.com.gildo.fm;

import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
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

    @Test public void lokoHelloAndMixedDatagramTriggerOneBurstAndHsOnCachedFix() throws Exception {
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
            byte[] payload=("RX,GPS,21,183400,-28.0,153.001,8,1,-80,8,0\nRX,NOFIX\n"+tap+"\n"+tap)
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            ground.send(new java.net.DatagramPacket(payload,payload.length,hello.getSocketAddress()));
            java.util.function.Consumer<Object> feed=row->{
                try {
                    gps.observe((LoRaTelemetry)field(row,"fix").get(row),field(row,"receivedAt").getLong(row),
                        (String)field(row,"rejection").get(row));
                } catch(Exception failure) { throw new AssertionError(failure); }
            };
            poll.invoke(service,GoTo.now(),feed);
            assertEquals(21,gps.fresh(GoTo.now()).packet());
            assertEquals(1,events.stream().filter("ltf_takeoff"::equals).count());
            shutter.syncRide(GoTo.now(),gps.rideUntil(),21L);
            pan.tick();
            assertEquals("O11",wire.get(0));
            assertTrue(wire.indexOf("J1")>0);
            assertTrue(events.contains("ltf_hs_kickoff_started"));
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
