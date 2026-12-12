package au.com.gildo.fm;

import org.junit.Test;
import static org.junit.Assert.*;

public class LandmarkCalibrationTest {
    @Test public void derivesTrueBearingAndElevationFromTheLandmark() {
        GoTo.Point pivot=new GoTo.Point(0,0,10);
        GoTo.Point landmark=new GoTo.Point(0,0.001,0);
        LandmarkCalibration calibration=LandmarkCalibration.calculate(pivot,landmark);
        assertEquals(90,calibration.bearing(),1e-9);
        assertEquals(-5.139,calibration.elevation(),0.001);
    }

    @Test public void blockedGotoIncludesTheActualLastCalibrationFailure() {
        String cause="GTi axis 1 is uninitialized";
        String blocked=LandmarkCalibration.requiredMessage(cause);
        assertTrue(blocked.contains(cause));
        assertTrue(blocked.contains("Calibrate here"));
        assertFalse(LandmarkCalibration.requiredMessage("").contains("Last calibration error"));
    }

    @Test(expected=IllegalArgumentException.class)
    public void rejectsMountPositionAsLandmark() {
        LandmarkCalibration.calculate(new GoTo.Point(0,0,2),new GoTo.Point(0,0,0));
    }

    @Test public void freshSessionClearsReferenceAndRejectsReloadOfPreviousSession() {
        String[] saved=FmService.DEFAULTS.clone();
        MountCoordinates.apply("0,0",saved);
        MountCoordinates.apply("0,0.001",saved,LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,LandmarkCalibration.COORDINATES);
        new LandmarkCalibration(90,0).saveReference(saved,new GoTo.Encoders(100,200));
        var original=saved.clone();
        var session=new LandmarkCalibration.Session();
        assertTrue(session.reconcile(saved));
        assertEquals("0.001",saved[LandmarkCalibration.LANDMARK_LON]);
        assertFalse(LandmarkCalibration.hasReference(saved));
        assertTrue(session.reconcile(original.clone()));
        session.captured(original);
        assertFalse(session.reconcile(original.clone()));
        String[] moved=original.clone();
        moved[LandmarkCalibration.LANDMARK_LON]="0.002";
        assertTrue(session.reconcile(moved));
        assertEquals("Landmark coordinates changed",session.reasonFor(moved));
        assertTrue(session.reconcile(original.clone()));
        var next=new LandmarkCalibration.Session();
        assertTrue(next.reconcile(original.clone()));
        assertEquals("New FM session",next.reasonFor(original));
    }

    @Test public void changingEitherCoordinatePairClearsCalibrationAndItsTiltConfirmation() {
        for(int key:new int[]{8,9,18,19}) {
            String[] values=FmService.DEFAULTS.clone();
            values[8]="-28"; values[9]="153"; values[18]="-27.99"; values[19]="153.01";
            new LandmarkCalibration(90,0).saveReference(values,new GoTo.Encoders(100,200));
            var session=new LandmarkCalibration.Session(); session.captured(values);
            values[FmService.MANUAL_CAMERA]="true";
            var check=TargetElevationCheck.Confirmation.withoutSightCheck(Double.parseDouble(values[11]));
            session.verifiedElevation(values,check);
            String original=values[key];
            values[key]=original+(original.contains(".")?"000":".000");
            assertFalse(session.reconcile(values));
            assertEquals(check,session.checkedElevation(values));
            values[key]=Double.toString(Double.parseDouble(original)+.0001);
            assertTrue(session.reconcile(values));
            assertFalse(LandmarkCalibration.hasReference(values));
            assertNull(session.checkedElevation(values));
            assertEquals(key<=9?"Mount coordinates changed":"Landmark coordinates changed",session.reason());
        }
    }

    @Test public void savedReferenceIsTiedToTheCalibratedSetup() {
        assertEquals(FmService.KEYS.length,FmService.DEFAULTS.length);
        String[] calibrated=FmService.DEFAULTS.clone();
        MountCoordinates.apply("0,0",calibrated);
        calibrated[LandmarkCalibration.PIVOT_ELEVATION]="10";
        MountCoordinates.apply("0,0.001",calibrated,LandmarkCalibration.LANDMARK_LAT,
            LandmarkCalibration.LANDMARK_LON,LandmarkCalibration.COORDINATES);
        calibrated[LandmarkCalibration.LANDMARK_HEIGHT]="0";
        new LandmarkCalibration(90,-5.139).saveReference(calibrated,new GoTo.Encoders(0x800000,0x800012));
        assertTrue(LandmarkCalibration.hasReference(calibrated));

        String[] edited=calibrated.clone();
        edited[LandmarkCalibration.LANDMARK_LON]="0.00100";
        assertFalse(LandmarkCalibration.clearStaleReference(calibrated,edited));
        edited[LandmarkCalibration.LANDMARK_HEIGHT]="1";
        assertFalse(LandmarkCalibration.hasReference(edited));
        assertTrue(LandmarkCalibration.clearStaleReference(calibrated,edited));
        assertEquals("",edited[LandmarkCalibration.PAN_COUNT]);
        assertEquals("1",edited[LandmarkCalibration.LANDMARK_HEIGHT]);
    }
}
