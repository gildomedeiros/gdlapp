package au.com.gildo.fm;

import static org.junit.Assert.*;
import java.util.ArrayList;
import org.junit.Test;

public class TargetElevationCheckTest {
    @Test public void checkIsTiedToThisCalibrationAndConfirmedHeight() {
        String[] values=FmService.DEFAULTS.clone();
        new LandmarkCalibration(90,-2).saveReference(values,new GoTo.Encoders(100,200));
        var session=new LandmarkCalibration.Session();
        var reading=new TargetElevationCheck.Reading(200,100,200,1,1.9);
        assertFalse(session.surferSetupBlock(values).isEmpty());
        session.captured(values);
        assertFalse(session.surferSetupBlock(values).isEmpty());
        values[FmService.TILT_DISABLE]="true";
        assertFalse(session.surferSetupBlock(values).isEmpty());
        assertThrows(IllegalStateException.class,()->session.verifiedElevation(values,reading));
        values[11]="1.9";
        session.verifiedElevation(values,reading);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        values[11]="1.900";
        session.checkTargetValue(values);
        assertTrue(session.surferSetupBlock(values).isEmpty());
        values[11]="1.5";
        session.checkTargetValue(values);
        values[11]="1.9";
        assertFalse(session.surferSetupBlock(values).isEmpty());
        session.verifiedElevation(values,reading);
        session.beginSightCheck();
        assertFalse(session.surferSetupBlock(values).isEmpty());
        session.verifiedElevation(values,reading);
        session.captured(values);
        assertNull(session.checkedElevation(values));
        session.verifiedElevation(values,reading);
        values[LandmarkCalibration.PIVOT_ELEVATION]="4";
        assertTrue(session.reconcile(values));
        assertFalse(session.surferSetupBlock(values).isEmpty());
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
            assertThrows(java.io.IOException.class,()->TargetElevationCheck.requireSamePointing(measured,new GoTo.Encoders(130,adjusted)));
            assertThrows(IllegalArgumentException.class,()->TargetElevationCheck.height(ref,adjusted,cpr,0));
        }
    }

    @Test public void panOnlySightCheckReadsFixedAngleAndNeverStartsTilt() throws Exception {
        var ref=new GoTo.Reference(new GoTo.Point(-28,153,3),45,0,400,100,1,1);
        int fixed=300;
        int requested=TargetElevationCheck.requestedCount(TargetElevationCheck.Action.AIM,true,ref,fixed,360000,200,1);
        var commands=new ArrayList<String>();
        var model=new GoTo.Model() {
            public long time(){ return 0; }
            public String reply(String c,long at){ commands.add(c); return ""; }
        };
        TargetElevationCheck.move(new GoTo(model,(name,fields)->{}),2,fixed,requested,360000,()->true);
        assertTrue(commands.isEmpty());
        assertEquals(3.698,TargetElevationCheck.measure(new GoTo.Encoders(400,fixed),ref,360000,200,1).proposed(),0.001);
        assertThrows(IllegalArgumentException.class,()->TargetElevationCheck.requestedCount(
            TargetElevationCheck.Action.TILT_UP,true,ref,fixed,360000,200,1));
    }

    @Test public void distanceAimOnlyCommandsTiltAndWaitsForItsActualMovement() throws Exception {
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
        TargetElevationCheck.move(new GoTo(model,(name,fields)->{}),2,100,200,360000,()->true);
        assertTrue(commands.contains("J2"));
        assertTrue(commands.stream().allMatch(c->c.charAt(1)=='2'));
        assertEquals(3,model.polls);
    }
}
