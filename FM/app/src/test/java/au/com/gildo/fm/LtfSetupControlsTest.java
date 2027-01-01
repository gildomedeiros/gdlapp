package au.com.gildo.fm;

import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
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
    @Test public void simulationTiltButtonsPreviewThenApplyOrCancel() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            long[] clock={GoTo.now()};
            int mid=0x800000;
            var pivot=new GoTo.Point(-28,153,2);
            GoTo.Trace log=(event,data)->{};
            var gps=new Gpf(pivot,2,2000,5,50,12,()->1,log);
            var choice=new Gpf.AimOptions(1,false,0,0);
            var stages=new LtfStages(new LtfStages.Config(0,4,2000,30000),clock[0],log,()->choice,()->{});
            gps.liveStages(stages);
            stages.start();
            var motors=new ReplayMount(()->clock[0],mid,mid);
            var controller=new Ltf(new GoTo(motors,log),new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
                new GoTo.Reference(pivot,0,0,mid,mid,1,-1),gps,()->true,()->choice,ReplayMount.PAN,
                new Ltf.Speeds(800,9,1.1),60000,1.5,1.5,100,1);
            var saves=new ArrayList<Double>();
            controller.enableTiltAdjustment(new LtfTiltAdjustment((old,h)->saves.add(h.height()),()->true));
            var sim=new LtfSimulation(pivot,5,log,50,300000,new Ltf.Speeds(800,9,1.1),(k,v)->{},()->{});
            var marker=Geo.destination(pivot,90,60);
            sim.calibration(new GoTo.Point(marker.lat(),marker.lon(),2),2);
            controller.simulation(sim);
            field(service,"ltfRunning").set(service,true);
            field(service,"ltfStop").set(service,false);
            field(service,"ltfSimulation").set(service,sim);
            field(service,"ltfController").set(service,controller);
            var panel=(LtfSimulationPanel)field(activity,"simulationPanel").get(activity);
            gps.observe(LoRaTelemetry.parse("RX,GPS,1,1000,-27.99865,153,8,1,-80,8,0"),clock[0],null);
            sim.request(LtfSimulation.Action.ENABLE,0);
            controller.tick();
            panel.bind(service);
            var up=(Button)field(panel,"up").get(panel);
            var down=(Button)field(panel,"down").get(panel);
            var apply=(Button)field(panel,"apply").get(panel);
            var cancel=(Button)field(panel,"cancel").get(panel);
            var move=(Button)field(panel,"move").get(panel);
            var saved=(android.widget.TextView[])field(panel,"savedElevations").get(panel);
            var calculated=(android.widget.TextView[])field(panel,"calculatedElevations").get(panel);
            for(int i=0;i<3;i++) {
                assertEquals("2.000",saved[i].getText().toString());
                assertEquals("2.000",calculated[i].getText().toString());
                assertFalse(calculated[i] instanceof EditText);
                assertFalse(saved[i] instanceof EditText);
            }
            assertTrue(up.isEnabled() && down.isEnabled());
            assertFalse(apply.isEnabled() || cancel.isEnabled());
            up.performClick();
            controller.tick(); panel.bind(service);
            assertFalse(up.isEnabled() || apply.isEnabled());
            assertEquals("—",calculated[2].getText().toString());
            clock[0]+=500; controller.tick(); panel.bind(service);
            assertTrue(apply.isEnabled() && cancel.isEnabled());
            for(int i=0;i<3;i++) assertNotEquals(saved[i].getText().toString(),calculated[i].getText().toString());
            assertTrue(sim.state().calculated().target()>2);
            assertFalse(move.isEnabled());
            cancel.performClick(); controller.tick();
            clock[0]+=500; controller.tick(); panel.bind(service);
            assertTrue(saves.isEmpty());
            assertTrue(move.isEnabled());
            for(int i=0;i<3;i++) assertEquals("2.000",calculated[i].getText().toString());
            down.performClick(); controller.tick();
            clock[0]+=500; controller.tick(); panel.bind(service);
            assertTrue(saves.isEmpty());
            apply.performClick(); controller.tick(); panel.bind(service);
            assertEquals(1,saves.size());
            assertTrue(saves.get(0)<2);
            assertEquals("2.000",saved[0].getText().toString());
            assertEquals("2.000",saved[1].getText().toString());
            assertEquals(saves.get(0),sim.state().saved().target(),0);
            assertEquals(calculated[2].getText().toString(),saved[2].getText().toString());
            assertFalse(cancel.isEnabled() || apply.isEnabled());
            assertTrue(move.isEnabled());
        } finally {
            field(service,"ltfRunning").set(service,false);
            service.onDestroy();
        }
    }

    @Test public void simulationPanelAppliesLiveMultiplierToExistingSettingsAndKeepsDistance() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var prefs=service.getSharedPreferences("fm",0);
            SettingsFile.cache(prefs,FmService.DEFAULTS.clone());
            field(service,"settings").set(service,FmService.DEFAULTS.clone());
            field(service,"ltfRunning").set(service,true);
            field(service,"ltfStop").set(service,false);
            var save=FmService.class.getDeclaredMethod("saveSimulationSetting",int.class,double.class);
            save.setAccessible(true);
            var pivot=new GoTo.Point(-28,153,4);
            var sim=new LtfSimulation(pivot,5,(event,data)->{},50,300000,new Ltf.Speeds(800,9,1.1),
                (index,value)->{
                    try { save.invoke(service,index,value); }
                    catch(Exception e) { throw new AssertionError(e); }
                },()->{});
            field(service,"ltfSimulation").set(service,sim);
            var panel=(LtfSimulationPanel)field(activity,"simulationPanel").get(activity);
            panel.bind(service);
            var body=(View)field(panel,"body").get(panel);
            assertEquals(View.GONE,body.getVisibility());
            ((Button)field(panel,"toggle").get(panel)).performClick();
            assertEquals(LtfSimulation.Action.ENABLE,sim.poll().action());
            long now=GoTo.now();
            assertTrue(sim.start(new Gpf.Fix(12,now,Geo.destination(pivot,0,150),true,false),now));
            panel.bind(service);
            assertEquals(View.VISIBLE,body.getVisibility());
            ((EditText)field(panel,"distance").get(panel)).setText("40");
            ((Button)field(panel,"move").get(panel)).performClick();
            var cmd=sim.poll();
            assertEquals(LtfSimulation.Action.OUT,cmd.action());
            assertTrue(sim.move(cmd.action(),cmd.value(),now));
            var input=(EditText)field(panel,"multiplier").get(panel);
            input.setText("1.5");
            assertEquals(1.5,sim.speeds().multiplier(),0);
            input.setText("0");
            assertEquals(1.5,sim.speeds().multiplier(),0);
            sim.exit(now,"manual exit");
            panel.bind(service);
            assertEquals(View.GONE,body.getVisibility());
            var saved=SettingsFile.parseDocument(SettingsFile.contents(service,prefs)).getJSONObject("settings");
            assertEquals("1.5",saved.getString("LTF range-based HS speed multiplier"));
            assertEquals("40",saved.getString("LTF simulation movement distance (m)"));
            assertEquals("300",saved.getString("LTF simulation duration (s)"));
            assertEquals("800",saved.getString(FmService.KEYS[FmService.LTF_FIRST_HS]));
            assertEquals("1.5",SettingsFile.cached(prefs)[FmService.LTF_RESTART_MULT]);
            field(service,"ltfRunning").set(service,false);
            panel.bind(service);
            assertEquals(View.GONE,panel.getVisibility());
        } finally {
            service.onDestroy();
        }
    }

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

    private static String[] landmarkSightSettings(GoTo.Encoders enc) {
        String[] settings=FmService.DEFAULTS.clone();
        settings[MountCoordinates.LATITUDE]="-28.079591";
        settings[MountCoordinates.LONGITUDE]="153.401163";
        settings[LandmarkCalibration.PIVOT_ELEVATION]="3";
        settings[LandmarkCalibration.LANDMARK_HEIGHT]="0";
        settings[16]="1";
        settings[17]="-1";
        new LandmarkCalibration(352.3803330944407,-5.5142134221068035).saveReference(settings,enc);
        return settings;
    }

    private static final class SightMount implements GoTo.Model {
        final List<String> commands=new ArrayList<>();
        final int pan;
        int tilt,goal,settleOffset;
        boolean moving;

        SightMount(GoTo.Encoders start) { pan=start.pan(); tilt=start.tilt(); }
        public long time() { return commands.size()*100L; }
        public String reply(String cmd,long at) throws java.io.IOException {
            commands.add(cmd);
            if(cmd.startsWith("S2")) { goal=GoTo.decode(cmd.substring(2)); return ""; }
            return switch(cmd) {
                case "f1" -> "001";
                case "f2" -> {
                    if(!moving) yield "001";
                    moving=false;
                    tilt=goal+settleOffset;
                    yield "011";
                }
                case "j1" -> GoTo.encode(pan);
                case "j2" -> GoTo.encode(tilt);
                case "G201", "G200", "G220", "G221" -> "";
                case "J2" -> { moving=true; yield ""; }
                default -> throw new AssertionError("Unexpected GTi command "+cmd);
            };
        }
    }

    @Test public void aimAtLandmarkDistanceKeepsTiltWhenTargetMatchesLandmark() throws Exception {
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var enc=new GoTo.Encoders(8156245,7077106);
            var setup=new GoTo.MountSetup(2073600,2073600,"","");
            var session=(LandmarkCalibration.Session)field(service,"calibrationSession").get(service);
            var pivot=new GoTo.Point(-28.079591,153.401163,3);
            var mark=Geo.destination(pivot,250,23);
            for(double height:new double[]{0,1.75,-0.25}) {
                String[] settings=landmarkSightSettings(enc);
                settings[TargetElevationCheck.TARGET]=Double.toString(height);
                settings[LandmarkCalibration.LANDMARK_LAT]=Double.toString(mark.lat());
                settings[LandmarkCalibration.LANDMARK_LON]=Double.toString(mark.lon());
                settings[LandmarkCalibration.LANDMARK_HEIGHT]=Double.toString(height);
                settings[FmService.TILT_DISABLE]="false";
                LandmarkCalibration.calculate(pivot,new GoTo.Point(mark.lat(),mark.lon(),height)).saveReference(settings,enc);
                SettingsFile.cache(service.getSharedPreferences("fm",0),settings);
                field(service,"settings").set(service,settings);
                session.captured(settings);
                var model=new SightMount(enc);
                service.runSightCheck(TargetElevationCheck.Action.AIM,23,null,new GoTo(model,(event,fields)->{}),setup);
                assertEquals(List.of("f1","f2","j1","j2","j1","j2"),model.commands);
                assertEquals(enc.tilt(),service.sightReading().tilt());
                assertEquals(height,service.sightReading().proposed(),0);
                assertEquals(height,service.sightReading().keepSaved().height(),0);
            }
        } finally {
            service.onDestroy();
        }
    }

    @Test public void recordedLandmarkAimOnlyCorrectsTheDifferenceInRange() throws Exception {
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var enc=new GoTo.Encoders(8156245,7077106);
            String[] settings=landmarkSightSettings(enc);
            settings[TargetElevationCheck.TARGET]="0";
            settings[LandmarkCalibration.LANDMARK_LAT]="-28.079670";
            settings[LandmarkCalibration.LANDMARK_LON]="153.400914";
            settings[FmService.TILT_DISABLE]="false";
            new LandmarkCalibration(250.22158308395228,-6.592005091796765).saveReference(settings,enc);
            SettingsFile.cache(service.getSharedPreferences("fm",0),settings);
            field(service,"settings").set(service,settings);
            ((LandmarkCalibration.Session)field(service,"calibrationSession").get(service)).captured(settings);
            var setup=new GoTo.MountSetup(2073600,2073600,"","");
            var model=new SightMount(enc);
            var gt=new GoTo(model,(event,fields)->{});
            var aim=TargetElevationCheck.Action.AIM;
            service.runSightCheck(aim,25.96,null,gt,setup);
            assertEquals(List.of("f1","f2","j1","j2","j1","j2"),model.commands);
            service.runSightCheck(aim,35,null,gt,setup);
            assertEquals(7067355,model.goal);
            assertEquals("-4.90°",service.sightReading().tiltText());
            assertEquals("0.000 m",service.sightReading().heightText());
            service.runSightCheck(aim,23,null,gt,setup);
            assertEquals(7081941,model.goal);
            assertEquals("-7.43°",service.sightReading().tiltText());
            assertEquals("0.000 m",service.sightReading().heightText());
            assertEquals(0,service.sightReading().saved(),0);
        } finally {
            service.onDestroy();
        }
    }

    @Test public void aimUsesLandmarkHeightAndReportsActualTiltWithoutPanningOrSaving() throws Exception {
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var enc=new GoTo.Encoders(8156245,7571103);
            String[] settings=landmarkSightSettings(enc);
            settings[TargetElevationCheck.TARGET]="15.493";
            settings[FmService.TILT_DISABLE]="false";
            SettingsFile.cache(service.getSharedPreferences("fm",0),settings);
            field(service,"settings").set(service,settings);
            var session=(LandmarkCalibration.Session)field(service,"calibrationSession").get(service);
            session.captured(settings);
            var setup=new GoTo.MountSetup(2073600,2073600,"","");
            var model=new SightMount(enc);
            var commands=model.commands;
            model.settleOffset=-7;
            var gt=new GoTo(model,(event,fields)->{});
            var aim=TargetElevationCheck.Action.AIM;
            var measure=TargetElevationCheck.Action.MEASURE;
            assertThrows(IllegalArgumentException.class,()->service.runSightCheck(aim,Double.NaN,null,gt,setup));
            assertTrue(commands.isEmpty());
            service.runSightCheck(measure,30,null,gt,setup);
            assertEquals("0.104 m",service.sightReading().heightText());
            commands.clear();
            service.runSightCheck(aim,30,service.sightReading(),gt,setup);
            assertEquals(7409116,model.goal);
            assertEquals(List.of("f1","f2","j1","j2","G201","S2"+GoTo.encode(7409116),"J2",
                "f2","f2","j2","j1","j2"),commands);
            var reading=service.sightReading();
            assertEquals("+22.61°",reading.tiltText());
            assertEquals("15.494 m",reading.heightText());
            assertEquals(15.493,reading.keepSaved().height(),0);
            assertEquals(enc.pan(),reading.pan());
            // A second distance still uses the target entered in Step 7.
            model.settleOffset=0;
            service.runSightCheck(aim,100,null,gt,setup);
            assertEquals(7498324,model.goal);
            assertEquals("+7.12°",service.sightReading().tiltText());
            assertEquals("15.493 m",service.sightReading().heightText());
            assertEquals("100 m",service.sightReading().rangeText());
            assertEquals("15.493",SettingsFile.cached(service.getSharedPreferences("fm",0))[TargetElevationCheck.TARGET]);
            assertNull(service.confirmedSightReading());
            commands.clear();
            settings[FmService.TILT_DISABLE]="true";
            assertThrows(java.io.IOException.class,()->service.runSightCheck(aim,30,null,gt,setup));
            assertTrue(commands.isEmpty());
        } finally {
            service.onDestroy();
        }
    }

    @Test public void measureAtDistanceReadsOnlyStatusAndEncodersRegardlessOfSavedHeight() throws Exception {
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var enc=new GoTo.Encoders(8156245,7571103);
            String[] settings=landmarkSightSettings(enc);
            var setup=new GoTo.MountSetup(2073600,2073600,"","");
            var commands=new ArrayList<String>();
            var model=new GoTo.Model() {
                boolean moving;
                public long time() { return 1000; }
                public String reply(String cmd,long at) {
                    commands.add(cmd);
                    return switch(cmd) {
                        case "f1" -> "001";
                        case "f2" -> moving?"011":"001";
                        case "j1" -> GoTo.encode(enc.pan());
                        case "j2" -> GoTo.encode(enc.tilt());
                        default -> throw new AssertionError("Unexpected GTi command "+cmd);
                    };
                }
            };
            var gt=new GoTo(model,(event,fields)->{});
            var session=(LandmarkCalibration.Session)field(service,"calibrationSession").get(service);
            for(String saved:new String[]{"15.493","0","-1.5"}) {
                settings[TargetElevationCheck.TARGET]=saved;
                settings[FmService.TILT_DISABLE]=Boolean.toString(saved.equals("-1.5"));
                SettingsFile.cache(service.getSharedPreferences("fm",0),settings);
                field(service,"settings").set(service,settings);
                session.captured(settings);
                commands.clear();
                service.runSightCheck(TargetElevationCheck.Action.MEASURE,30,null,gt,setup);
                assertEquals(List.of("f1","f2","j1","j2"),commands);
                var reading=service.sightReading();
                assertEquals("-5.51°",reading.tiltText());
                assertEquals("0.104 m",reading.heightText());
                assertEquals("30 m",reading.rangeText());
                assertEquals(Double.parseDouble(saved),reading.keepSaved().height(),0);
                assertNull(service.confirmedSightReading());
                assertEquals(saved,SettingsFile.cached(service.getSharedPreferences("fm",0))[TargetElevationCheck.TARGET]);
            }
            commands.clear();
            assertThrows(IllegalArgumentException.class,()->service.runSightCheck(TargetElevationCheck.Action.MEASURE,0,null,gt,setup));
            assertTrue(commands.isEmpty());
            model.moving=true;
            assertThrows(java.io.IOException.class,()->service.runSightCheck(TargetElevationCheck.Action.MEASURE,30,null,gt,setup));
            assertEquals(List.of("f1","f2"),commands);
        } finally {
            service.onDestroy();
        }
    }

    @Test public void stepSevenShowsCalibratedTiltHeightAndDistanceForTheStoppedEncoder() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            field(activity,"service").set(activity,service);
            var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),359.28,-7.286054418732749,8241844,7929857,1,-1);
            var stopped=new GoTo.Encoders(8241844,7757660);
            var reading=TargetElevationCheck.measure(stopped,ref,2073600,30,15.493);
            field(service,"sightReading").set(service,reading);
            var distance=(EditText)field(activity,"elevationRange").get(activity);
            distance.setText("30");
            assertEquals("Measure at distance",((Button)field(activity,"checkMeasure").get(activity)).getText().toString());
            assertEquals("Aim at distance",((Button)field(activity,"checkAim").get(activity)).getText().toString());
            var rows=(LinearLayout)field(activity,"sightValues").get(activity);
            assertEquals(View.VISIBLE,rows.getVisibility());
            assertEquals(View.GONE,((View)field(activity,"sightMessage").get(activity)).getVisibility());
            String[] labels={"Measured tilt","Calculated target elevation","At horizontal distance"};
            String[] values={"+22.61°","15.493 m","30 m"};
            assertEquals(labels.length,rows.getChildCount());
            for(int i=0;i<labels.length;i++) {
                var row=(LinearLayout)rows.getChildAt(i);
                assertEquals(labels[i],((TextView)row.getChildAt(0)).getText().toString());
                assertEquals(values[i],((TextView)row.getChildAt(1)).getText().toString());
            }
            var save=(Button)field(activity,"checkSave").get(activity);
            assertEquals("Save calculated target elevation and confirm",save.getText().toString());
            assertEquals(View.VISIBLE,save.getVisibility());
            var keep=(Button)field(activity,"checkKeep").get(activity);
            assertEquals("Keep saved 15.493 m and confirm",keep.getText().toString());
            field(service,"sightReading").set(service,TargetElevationCheck.measure(
                new GoTo.Encoders(8241844,7757084),ref,2073600,30,15.493));
            render(activity);
            assertEquals("+22.71°",((TextView)field(activity,"sightTilt").get(activity)).getText().toString());
            assertNotEquals("15.493 m",((TextView)field(activity,"sightHeight").get(activity)).getText().toString());
            assertEquals("Keep saved 15.493 m and confirm",keep.getText().toString());
            distance.setText("31");
            assertEquals(View.GONE,rows.getVisibility());
            assertEquals(View.GONE,keep.getVisibility());
            assertEquals(View.GONE,save.getVisibility());
            assertEquals(View.VISIBLE,((View)field(activity,"sightMessage").get(activity)).getVisibility());
        } finally {
            service.onDestroy();
        }
    }

    @Test public void stepSevenAppliesPendingTargetBeforeAimAndUpdatesBothFieldsOnConfirmation() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var prefs=service.getSharedPreferences("fm",0);
            var enc=new GoTo.Encoders(8156245,7571103);
            String[] settings=landmarkSightSettings(enc);
            settings[TargetElevationCheck.TARGET]="15.493";
            settings[FmService.TILT_DISABLE]="false";
            settings[LandmarkCalibration.LANDMARK_LAT]="-28.079314";
            settings[LandmarkCalibration.LANDMARK_LON]="153.40112";
            new LandmarkCalibration(352.3803330944407,-5.5142134221068035).saveReference(settings,enc);
            SettingsFile.write(service,prefs,new SettingsFile.Snapshot(settings,"007",HotspotSettings.cached(prefs)));
            SettingsFile.cache(prefs,settings);
            field(service,"settings").set(service,settings);
            field(service,"foreground").set(service,true);
            field(service,"settingsLoaded").set(service,true);
            var session=(LandmarkCalibration.Session)field(service,"calibrationSession").get(service);
            session.captured(settings);
            session.verifiedElevation(settings,new TargetElevationCheck.Confirmation(15.493,30));
            field(activity,"service").set(activity,service);
            render(activity);
            var target=(EditText)field(activity,"elevationTarget").get(activity);
            assertEquals("15.493",target.getText().toString());
            target.setText("0");
            var after=MainActivity.class.getDeclaredMethod("afterSettings",Runnable.class);
            after.setAccessible(true);
            var seen=new ArrayList<String>();
            after.invoke(activity,(Runnable)()->seen.add(SettingsFile.cached(prefs)[TargetElevationCheck.TARGET]));
            ((ExecutorService)field(service,"settingsWatcher").get(service)).submit(()->{}).get(5,TimeUnit.SECONDS);
            ((ExecutorService)field(service,"worker").get(service)).submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            render(activity);
            assertEquals(List.of("0"),seen);
            assertNull(session.reasonFor(SettingsFile.cached(prefs)));
            assertNull(service.confirmedSightReading());
            var setup=new GoTo.MountSetup(2073600,2073600,"","");
            var model=new SightMount(enc);
            var gt=new GoTo(model,(event,fields)->{});
            service.runSightCheck(TargetElevationCheck.Action.AIM,30,null,gt,setup);
            assertEquals(7572234,model.goal);
            assertEquals("0.000 m",service.sightReading().heightText());
            model.tilt=enc.tilt();
            service.runSightCheck(TargetElevationCheck.Action.MEASURE,30,null,gt,setup);
            service.runSightCheck(TargetElevationCheck.Action.SAVE,30,service.sightReading(),gt,setup);
            render(activity);
            var originals=(EditText[])field(activity,"inputs").get(activity);
            assertEquals("0.104",target.getText().toString());
            assertEquals("0.104",originals[TargetElevationCheck.TARGET].getText().toString());
        } finally {
            service.onDestroy();
        }
    }

    @Test public void stepSevenSharesAndSavesAllThreeElevations() throws Exception {
        var activity=Robolectric.buildActivity(MainActivity.class).create().get();
        var service=Robolectric.buildService(FmService.class).create().get();
        try {
            var prefs=service.getSharedPreferences("fm",0);
            SettingsFile.cache(prefs,FmService.DEFAULTS.clone());
            field(service,"foreground").set(service,true);
            field(service,"settingsLoaded").set(service,true);
            field(activity,"service").set(activity,service);
            render(activity);
            var panel=(LinearLayout)field(activity,"elevationPanel").get(activity);
            var originals=(EditText[])field(activity,"inputs").get(activity);
            var steps=(android.util.SparseArray<?>)field(activity,"tiltElevationInputs").get(activity);
            int targetIndex=panel.indexOfChild((View)steps.get(TargetElevationCheck.TARGET));
            assertEquals(panel.indexOfChild((View)steps.get(LandmarkCalibration.LANDMARK_HEIGHT))+2,targetIndex);
            assertEquals("Target elevation (m)",((TextView)panel.getChildAt(targetIndex-1)).getText().toString());
            for(int key:new int[]{LandmarkCalibration.PIVOT_ELEVATION,LandmarkCalibration.LANDMARK_HEIGHT,TargetElevationCheck.TARGET}) {
                String next=key==LandmarkCalibration.PIVOT_ELEVATION?"4.25":key==TargetElevationCheck.TARGET?"-1.25":"-0.5";
                var entry=(EditText)steps.get(key);
                assertSame(panel,entry.getParent());
                assertTrue(entry.isEnabled());
                assertEquals(originals[key].getText().toString(),entry.getText().toString());
                originals[key].setText("3.75");
                assertEquals("3.75",entry.getText().toString());
                entry.setText(next);
                assertEquals(next,originals[key].getText().toString());
                entry.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                ((ExecutorService)field(service,"settingsWatcher").get(service)).submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                var saved=SettingsFile.parseDocument(SettingsFile.contents(service,prefs)).getJSONObject("settings");
                assertEquals(next,saved.getString(FmService.KEYS[key]));
            }
            field(service,"ltfRunning").set(service,true);
            render(activity);
            for(int i=0;i<steps.size();i++) assertFalse(((EditText)steps.valueAt(i)).isEnabled());
            field(service,"ltfRunning").set(service,false);
        } finally {
            service.onDestroy();
        }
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
        settings[FmService.TILT_DISABLE]="false";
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
        var measure=(Button)field(activity,"checkMeasure").get(activity);
        var aim=(Button)field(activity,"checkAim").get(activity);
        render(activity);
        assertTrue(measure.isEnabled());
        assertTrue(aim.isEnabled());
        ((EditText)field(activity,"elevationRange").get(activity)).setText("");
        render(activity);
        assertFalse(measure.isEnabled());
        assertFalse(aim.isEnabled());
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
