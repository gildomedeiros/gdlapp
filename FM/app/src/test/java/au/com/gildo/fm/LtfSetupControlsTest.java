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
