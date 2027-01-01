package au.com.gildo.fm;

import static org.junit.Assert.*;
import java.util.ArrayList;
import org.junit.Test;

public class TargetElevationCheckTest {
    @Test public void checkIsTiedToThisCalibrationAndConfirmedHeight() {
        String[] values=FmService.DEFAULTS.clone();
        new LandmarkCalibration(90,-2).saveReference(values,new GoTo.Encoders(100,200));
        var session=new LandmarkCalibration.Session();
        var accepted=new TargetElevationCheck.Confirmation(1.9,200);
        assertFalse(session.surferSetupBlock(values).isEmpty());
        session.captured(values);
        assertFalse(session.surferSetupBlock(values).isEmpty());
        values[FmService.TILT_DISABLE]="true";
        assertFalse(session.surferSetupBlock(values).isEmpty());
        assertThrows(IllegalStateException.class,()->session.verifiedElevation(values,accepted));
        values[11]="1.9";
        session.verifiedElevation(values,accepted);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        values[11]="1.900";
        session.checkTargetValue(values);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        values[11]="1.5";
        session.checkTargetValue(values);
        values[11]="1.9";
        assertFalse(session.surferSetupBlock(values).isEmpty());
        session.verifiedElevation(values,accepted);
        session.beginSightCheck();
        assertFalse(session.surferSetupBlock(values).isEmpty());
        session.verifiedElevation(values,accepted);
        session.captured(values);
        assertNull(session.checkedElevation(values));
        session.verifiedElevation(values,accepted);
        values[LandmarkCalibration.PIVOT_ELEVATION]="4";
        assertTrue(session.reconcile(values));
        assertFalse(session.surferSetupBlock(values).isEmpty());
    }

    @Test public void acceptingSavedHeightRequiresManualModeAndCurrentCalibration() {
        String[] values=FmService.DEFAULTS.clone();
        var session=new LandmarkCalibration.Session();
        var saved=TargetElevationCheck.Confirmation.withoutSightCheck(2.3);
        values[TargetElevationCheck.TARGET]="2.3";
        values[FmService.MANUAL_CAMERA]="true";
        assertThrows(IllegalStateException.class,()->session.verifiedElevation(values,saved));
        new LandmarkCalibration(90,-2).saveReference(values,new GoTo.Encoders(100,200));
        session.captured(values);
        session.verifiedElevation(values,saved);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        assertFalse(saved.hasSightRange());
        assertTrue(saved.description().contains("no sight check"));
        values[FmService.MANUAL_CAMERA]="false";
        assertFalse(session.surferSetupBlock(values).isEmpty());
        assertThrows(IllegalStateException.class,()->session.verifiedElevation(values,saved));
        session.checkTargetValue(values);
        values[FmService.MANUAL_CAMERA]="true";
        assertNull(session.checkedElevation(values));
        session.verifiedElevation(values,saved);
        session.captured(values);
        assertNull(session.checkedElevation(values));
    }

    @Test public void keepingOriginalConfirmsMeasuredFramingAtTheSavedHeight() {
        String[] values=FmService.DEFAULTS.clone();
        values[TargetElevationCheck.TARGET]="1.00";
        new LandmarkCalibration(90,-2).saveReference(values,new GoTo.Encoders(100,200));
        var session=new LandmarkCalibration.Session();
        session.captured(values);
        var reading=new TargetElevationCheck.Reading(200,100,210,1,1.35,-0.47);
        var kept=reading.keepSaved();
        session.verifiedElevation(values,kept);
        assertEquals(1,session.checkedElevation(values).height(),0);
        assertEquals(200,kept.range(),0);
        assertEquals("1.00",values[TargetElevationCheck.TARGET]);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        values[TargetElevationCheck.TARGET]="1.35";
        session.checkTargetValue(values);
        assertFalse(session.surferSetupBlock(values).isEmpty());
    }

    @Test public void measuredHeightUsesEncoderPrecisionEvenWhenNearTheSavedHeight() {
        var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),90,0,100,1000,1,-1);
        int cpr=36000;
        var reading=TargetElevationCheck.measure(new GoTo.Encoders(100,1057),ref,cpr,200,1);
        assertEquals("-0.57°",reading.tiltText());
        assertEquals("1.010 m",reading.heightText());
        assertEquals(1,reading.keepSaved().height(),0);
        var level=TargetElevationCheck.measure(new GoTo.Encoders(100,1000),ref,cpr,30.5,1);
        assertEquals("0.00°",level.tiltText());
        assertEquals("3.000 m",level.heightText());
        assertEquals("30.5 m",level.rangeText());
    }

    @Test public void upwardAdjustmentRaisesHeightForBothSignsAndAcrossEncoderWrap() {
        int cpr=360000;
        for(int sign:new int[]{1,-1}) {
            var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),90,0,100,10,1,sign);
            int initial=GoTo.tiltTarget(Geo.elevation(200,3,1),ref,cpr);
            var original=TargetElevationCheck.measure(new GoTo.Encoders(100,initial),ref,cpr,200,1);
            assertEquals(1,original.proposed(),0);
            int adjusted=(initial+sign*250)&0xffffff;
            var measured=TargetElevationCheck.measure(new GoTo.Encoders(100,adjusted),ref,cpr,200,1);
            assertEquals(1.873,measured.proposed(),0.003);
            assertEquals(adjusted,GoTo.tiltTarget(Geo.elevation(200,3,measured.proposed()),ref,cpr));
            assertThrows(java.io.IOException.class,()->TargetElevationCheck.requireSamePointing(measured,new GoTo.Encoders(130,adjusted),cpr,cpr));
            assertThrows(IllegalArgumentException.class,()->TargetElevationCheck.height(ref,adjusted,cpr,0));
        }
    }

    @Test public void keptHeightAcceptsRecordedSettling() throws Exception {
        int pan=8708509,cpr=2073600;
        for(int measuredTilt:new int[]{8442045,8434363}) {
            var reading=new TargetElevationCheck.Reading(200,pan,measuredTilt,1,1.003,-0.57);
            TargetElevationCheck.requireSamePointing(reading,new GoTo.Encoders(pan,measuredTilt+5),cpr,cpr);
            assertEquals(1,reading.keepSaved().height(),0);
        }
    }

    @Test public void useMeasuredSnapshotsCurrentTiltOnceAndKeepsThatHeight() throws Exception {
        var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),90,0,100,1000,1,1);
        var commands=new ArrayList<String>();
        int[] actualTilt={1250};
        var gt=new GoTo(new GoTo.Model() {
            public long time() { return 1000; }
            public String reply(String command,long at) {
                commands.add(command);
                return GoTo.encode(actualTilt[0]);
            }
        },(event,fields)->{});
        var preview=TargetElevationCheck.measure(new GoTo.Encoders(100,1100),ref,360000,200,1);
        var captured=TargetElevationCheck.snapshot(gt,ref,360000,preview.range());
        assertEquals(3.873,captured.height(),0.0001);
        assertNotEquals(preview.proposed(),captured.height(),0.0001);
        String[] values=FmService.DEFAULTS.clone();
        new LandmarkCalibration(90,0).saveReference(values,new GoTo.Encoders(100,1000));
        var session=new LandmarkCalibration.Session();
        session.captured(values);
        values[TargetElevationCheck.TARGET]=Double.toString(captured.height());
        session.verifiedElevation(values,captured);
        actualTilt[0]=2500;
        assertEquals(3.873,session.checkedElevation(values).height(),0.0001);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        assertEquals(java.util.List.of("j2"),commands);
    }

    @Test public void settlingToleranceUsesEachAxisScaleAndEncoderWrap() throws Exception {
        int panCpr=360000,tiltCpr=2073600;
        var reading=new TargetElevationCheck.Reading(200,2,0xfffffe,1,1.003,-0.57);
        TargetElevationCheck.requireSamePointing(reading,new GoTo.Encoders(0xfffffd,26),panCpr,tiltCpr);
        assertThrows(java.io.IOException.class,()->TargetElevationCheck.requireSamePointing(
            reading,new GoTo.Encoders(0xfffffc,26),panCpr,tiltCpr));
        assertThrows(java.io.IOException.class,()->TargetElevationCheck.requireSamePointing(
            reading,new GoTo.Encoders(2,27),panCpr,tiltCpr));
    }

    @Test public void panOnlySightCheckReadsFixedAngleAndNeverStartsTilt() throws Exception {
        var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),45,0,400,100,1,1);
        int fixed=300;
        assertThrows(IllegalArgumentException.class,()->TargetElevationCheck.requestedCount(
            TargetElevationCheck.Action.MEASURE,false,ref,fixed,360000,200));
        assertEquals(3.698,TargetElevationCheck.measure(new GoTo.Encoders(400,fixed),ref,360000,200,1).proposed(),0.001);
        assertThrows(IllegalArgumentException.class,()->TargetElevationCheck.requestedCount(
            TargetElevationCheck.Action.TILT_UP,true,ref,fixed,360000,200));
    }

    @Test public void manualTiltNudgeOnlyCommandsTiltAndWaitsForItsActualMovement() throws Exception {
        var commands=new ArrayList<String>();
        var model=new GoTo.Model() {
            int polls;
            public long time() { return 1000+polls*100L; }
            public String reply(String cmd,long at) {
                commands.add(cmd);
                if(cmd.equals("f2")) return ++polls==2?"011":"001";
                if(cmd.equals("j2")) return GoTo.encode(polls<3?100:200);
                return "";
            }
        };
        var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),45,0,400,100,1,1);
        int goal=TargetElevationCheck.requestedCount(TargetElevationCheck.Action.TILT_UP,false,ref,100,360000,30);
        assertEquals(200,goal);
        TargetElevationCheck.move(new GoTo(model,(name,fields)->{}),2,100,goal,360000,()->true);
        assertTrue(commands.contains("J2"));
        assertTrue(commands.stream().allMatch(c->c.charAt(1)=='2'));
        assertEquals(3,model.polls);
    }
}
