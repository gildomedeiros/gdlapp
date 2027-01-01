package au.com.gildo.fm;

import org.junit.Test;
import static org.junit.Assert.*;

public class LtfElevationsTest {
    private static final int CPR=3_600_000;
    private static final LtfElevations SAVED=new LtfElevations(4,1,1.25);
    private static GoTo.Reference ref(double range,int sign) {
        return new GoTo.Reference(new GoTo.Point(-28,153,4),0,Geo.elevation(range,4,1),0,4,1,sign);
    }

    // Synthesize encoder counts from independent landmark and surfer sight lines.
    private static LtfElevations observe(double p,double l,double t,double b,double r,int sign) {
        double delta=Geo.elevation(r,p,t)-Geo.elevation(b,p,l);
        int count=(4+sign*(int)Math.round(delta*CPR/360))&0xffffff;
        return SAVED.estimates(ref(b,sign),count,CPR,b,r);
    }

    @Test public void eachEstimateRecoversOneChangedHeightForEitherMotorSign() {
        for(int sign:new int[]{-1,1}) for(double range:new double[]{32,150,300}) {
            assertEquals(4.6,observe(4.6,1,1.25,60,range,sign).pivot(),.001);
            assertEquals(-.5,observe(4,-.5,1.25,60,range,sign).landmark(),.001);
            assertEquals(1.85,observe(4,1,1.85,60,range,sign).target(),.001);
        }
    }

    @Test public void zeroRelativeTiltIsSolvableAtDifferentRanges() {
        var v=SAVED.estimates(ref(60,1),4,CPR,60,120);
        assertEquals(.75,v.pivot(),1e-8);
        assertEquals(2.625,v.landmark(),1e-8);
        assertEquals(-2,v.target(),1e-8);
    }

    @Test public void inconsistentOrIndeterminateGeometryDoesNotInventAPivot() {
        var zero=SAVED.estimates(ref(60,1),4,CPR,60,60);
        assertTrue(Double.isNaN(zero.pivot()));
        assertEquals(1.25,zero.landmark(),1e-8);
        var impossible=SAVED.estimates(ref(60,1),4+CPR/36,CPR,60,60);
        assertTrue(Double.isNaN(impossible.pivot()));
        assertTrue(Double.isFinite(impossible.target()));
    }

    @Test public void noLandmarkRangeStillShowsTheMeasuredTarget() {
        var r=ref(50,1);
        var values=SAVED.estimates(r,4,CPR,Double.NaN,200);
        assertTrue(Double.isNaN(values.pivot()));
        assertTrue(Double.isNaN(values.landmark()));
        assertEquals(TargetElevationCheck.height(r,4,CPR,200),values.target(),0);
    }
}
