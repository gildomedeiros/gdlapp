package au.com.gildo.fm;

import static org.junit.Assert.*;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;

public class LiveSpeedReportTest {
    private final GoTo.Point mount = new GoTo.Point(-28.16, 153.55, 3);
    private final LiveGpsSource source = new LiveGpsSource(0);
    private final LiveSpeedReport.PanHistory pan = new LiveSpeedReport.PanHistory();
    private final LiveSpeedReport report = new LiveSpeedReport(mount, 36000, -1, 2000, pan,
        LiveGpsFilter.DEFAULT_WAVE_RIDE_THRESHOLD_KMH);
    private final Map<String,Object> row = new HashMap<>();
    private final GoTo.Trace log = (event, fields) -> {
        row.clear();
        for (int i = 0; i < fields.length; i += 2) row.put((String)fields[i], fields[i+1]);
    };

    private LiveGpsSource.Fix fix(int id, long time, long sender, double range, double bearing) {
        GoTo.Point point = Geo.destination(mount, bearing, range);
        LoRaTelemetry packet = LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0",id,sender,point.lat(),point.lon()));
        return source.toFilterInput(packet,time,mount,2);
    }

    @Test public void waveRideUsesStrictGroundSpeedComparison() {
        assertFalse(LiveGpsFilter.waveRideDetected(Math.nextDown(12.0),12));
        assertFalse(LiveGpsFilter.waveRideDetected(12,12));
        assertTrue(LiveGpsFilter.waveRideDetected(Math.nextUp(12.0),12));
    }

    @Test public void sameTwoRadialFixesCanDisagreeAtDifferentThresholdsWithoutPanFeedback() {
        var higherThreshold=new LiveSpeedReport(mount,36000,-1,2000,pan,16.5);
        for (LiveSpeedReport window:new LiveSpeedReport[]{report,higherThreshold}) {
            window.fix(fix(80,1000,1000,100,0));
            window.fix(fix(81,2000,2000,104,0));
            window.report(2000,log);
            assertEquals(14.4,(double)row.get("surferGroundKmh"),0.001);
            assertSame(JSONObject.NULL,row.get("panAtSurferKmh"));
            assertEquals(window==report?12.0:16.5,(double)row.get("waveRideThresholdKmh"),0);
            assertEquals(window==report,row.get("wave_ride_detected"));
        }
    }

    @Test public void firstTwoFixesGiveAlignedSpeedsUsingChangingRangeAndCalibratedPolarity() {
        report.fix(fix(5,1000,1000,100,359));
        pan.encoder(new GoTo.PanSample(1000,1000),false);
        report.report(1000,log);
        assertEquals(JSONObject.NULL,row.get("panAtSurferKmh"));
        assertSame(JSONObject.NULL,row.get("wave_ride_detected"));
        assertEquals(12.0,(double)row.get("waveRideThresholdKmh"),0);
        report.fix(fix(6,1500,1500,110,1));
        pan.encoder(new GoTo.PanSample(900,1500),false);
        report.report(1500,log);
        assertEquals(5L,row.get("firstFixId"));
        assertEquals(6L,row.get("lastFixId"));
        assertEquals(500L,row.get("durationMs"));
        assertEquals(105*Math.toRadians(2)*7.2,(double)row.get("surferSidewaysKmh"),0.0001);
        assertEquals(105*Math.toRadians(1)*7.2,(double)row.get("panAtSurferKmh"),0.0001);
        assertTrue((double)row.get("surferGroundKmh")>72);
        assertEquals("CLOCKWISE",row.get("surferDirection"));
        assertEquals("CLOCKWISE",row.get("panDirection"));
    }

    @Test public void clipsFiveSecondWindowAndIncludesConfirmedIdleButNeverInventsFeedback() {
        pan.encoder(new GoTo.PanSample(42,1000),true);
        for(int i=0;i<10;i++) report.fix(fix(i,1000+i*600,1000+i*600,120,20));
        report.report(6400,log);
        assertEquals(5000L,row.get("durationMs"));
        assertEquals(1400L,row.get("startMs"));
        assertEquals(0.,(double)row.get("panAtSurferKmh"),0);
        assertEquals(false,row.get("wave_ride_detected"));
        pan.start(6500);
        report.fix(fix(10,7500,7500,120,21));
        report.report(7500,log);
        assertEquals(JSONObject.NULL,row.get("panAtSurferKmh"));
        assertEquals("unknown",row.get("panFeedback"));
        report.report(10000,log);
        assertEquals("GPS stale",row.get("reason"));
        assertSame(JSONObject.NULL,row.get("wave_ride_detected"));
        report.fix(fix(11,11000,11000,120,30));
        report.fix(fix(12,11500,11500,120,31));
        report.report(11500,log);
        assertEquals(11L,row.get("firstFixId"));
        assertEquals(500L,row.get("durationMs"));
    }

    @Test public void unobservedIntervalsAndReversalsHaveDistinctResults() {
        pan.encoder(new GoTo.PanSample(0xfffffe,1000),false);
        pan.encoder(new GoTo.PanSample(2,1500),false);
        assertEquals(4.,pan.sidewaysMetres(1000,1500,1,1,1),0);
        pan.encoder(new GoTo.PanSample(0xfffffe,2000),false);
        assertEquals(0.,pan.sidewaysMetres(1000,2000,1,1,1),0);
        pan.encoder(new GoTo.PanSample(5,3500),false);
        assertTrue(Double.isNaN(pan.sidewaysMetres(2000,3500,1,1,1)));
    }

    @Test public void rejectedRepeatsNeverRefreshOrSeedTheNextCheck() {
        var filter=new LiveGpsFilter(mount,8,2000,2000,13,50,LiveGpsFilter.DEFAULT_STATIONARY_DEPARTURE_M,log);
        var initial=fix(1,1000,0xffffff00L,100,0);
        assertTrue(filter.accept(initial,1000));
        for(int i=2;i<=4;i++) assertTrue(filter.accept(fix(i,i*500+500,(0xffffff00L+(i-1)*500)&0xffffffffL,100,i-1),i*500+500));
        var previous=filter.latest();
        assertNotNull(previous);
        var spike=fix(5,3000,1744,180,60);
        assertFalse(filter.accept(spike,3000));
        assertEquals(4L,row.get("anchorPacket"));
        assertFalse(filter.accept(fix(6,20000,18744,180,60),20000));
        assertSame(previous,filter.latest());
        assertTrue(filter.accept(fix(7,20500,19244,100,4),20500));
        filter.resetInput();
        assertTrue(filter.accept(spike,3000));
    }
}
