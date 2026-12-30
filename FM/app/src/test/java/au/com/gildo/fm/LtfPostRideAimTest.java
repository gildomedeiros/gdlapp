package au.com.gildo.fm;

import java.io.IOException;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class LtfPostRideAimTest {
    private static List<JSONObject> tests(LtfStagesTest.Run r) {
        return r.rows("ltf_burst_trigger").stream()
            .filter(e->"post_ride_aim".equals(e.optString("trigger"))).toList();
    }

    private static List<String> steps(LtfStagesTest.Run r) {
        return r.rows("ltf_post_ride_aim").stream().map(e->e.optString("subStageId")).toList();
    }

    private static LtfStagesTest.Run run(long post,long hold) {
        var r=new LtfStagesTest.Run(0,post);
        r.shutter.enablePostAim(r.stages,hold,1.5);
        r.ltf.enableSnap(r.shutter,()->{});
        r.speed();
        r.slow(5);
        return r;
    }

    private static void settle(LtfStagesTest.Run r) {
        assertEquals("S06",r.stages.stage());
        r.ltf.tick(); // GOTOF toward the surfer at 0 m lead.
        assertEquals(1,r.rows("ltf_pan_start_sent").size());
        r.waitFor(800);
        r.ltf.tick(); // Confirm standstill. The last fix was received before stop.
        assertTrue(tests(r).isEmpty());
        r.fix(3.42,100,500);
        r.ltf.tick();
    }

    @Test public void oneMeasuredBurstPerPostWithOriginalDeadlineAndUnchangedLead() {
        var r=run(30000,1000);
        long start=r.now;
        settle(r);
        assertEquals(List.of("S06-T1","S06-T2","S06-T3"),steps(r));
        assertEquals(1,tests(r).size());
        var test=tests(r).get(0);
        assertEquals("S06",test.optString("stageId"));
        assertEquals("S06-02",test.optString("ruleId"));
        assertEquals("S06-T3",test.optString("subStageId"));
        assertEquals(1,test.optLong("rideId"));
        assertEquals(0,test.optDouble("stageSignedLeadM"),0);
        assertEquals(r.seq,test.optLong("packet"));
        assertEquals(r.now+1000,test.optLong("untilMs"));
        assertEquals(.42,test.optDouble("realGapM"),.001);
        assertEquals(1.5,test.optDouble("toleranceM"),0);
        assertEquals(Math.toDegrees(.03),test.optDouble("headingDeg"),.001);
        assertEquals(r.now,test.optLong("encoderReadMs"));
        assertTrue(test.optLong("encoderCount")>LtfStagesTest.MID);
        assertTrue(test.optLong("settledSinceMs")<test.optLong("receivedMs"));
        assertFalse(r.shutter.released());
        r.waitFor(999);
        assertFalse(r.shutter.released());
        assertEquals(1,r.shutter.idleWaitMs(150));
        r.waitFor(1);
        assertTrue(r.shutter.released());
        assertEquals("S06-T4",r.stages.subStage());
        for(String cmd:new String[]{"on","off"}) {
            var request=r.rows("ltf_snap_"+cmd+"_request").get(1);
            var ack=r.rows("ltf_snap_"+cmd+"_ack").get(1);
            assertEquals(test.optLong("burstId"),request.optLong("burstId"));
            assertEquals(request.optLong("snapRequestId"),ack.optLong("snapRequestId"));
        }
        r.fix(1.6,100,1500); r.ltf.tick();
        r.fix(3,100,1500); r.ltf.tick();
        assertEquals(1,tests(r).size());
        r.waitFor(start+30000-r.now);
        assertEquals("S01",r.stages.stage());
        assertNull(r.stages.subStage());
        assertEquals(9,r.gps.moveAim(r.selected,false).appliedM(),0);
        assertEquals(List.of("S06-T1","S06-T2","S06-T3","S06-T4"),steps(r));
    }

    @Test public void alreadyCentredDoesNotRequireGoingOutsideAndReenteringTolerance() {
        var r=new LtfStagesTest.Run(0,30000);
        r.shutter.enablePostAim(r.stages,1000,1.5);
        r.ltf.enableSnap(r.shutter,()->{});
        r.fix(-3,100,0);
        r.fix(0,100,500);
        r.waitFor(20000);
        assertEquals("S06",r.stages.stage());
        r.fix(0,100,500);
        r.ltf.tick();
        r.fix(0,100,500);
        r.ltf.tick();
        assertEquals(1,tests(r).size());
        assertEquals(0,tests(r).get(0).optDouble("realGapM"),.001);
        assertTrue(r.rows("ltf_pan_start_sent").isEmpty());
    }

    @Test public void tapOrSpeedDuringFinalAimCheckWinsBeforeTestPress() {
        for(boolean tap:new boolean[]{true,false}) {
            var r=run(30000,1000);
            r.ltf.tick();
            r.waitFor(800);
            r.ltf.tick();
            r.fix(3.42,100,500);
            boolean[] sent={false};
            r.ltf.enableSnap(r.shutter,()->{
                if(sent[0]) return;
                sent[0]=true;
                if(tap) r.tap(9); else r.fix(6.42,100,500);
            });
            r.ltf.tick();
            assertEquals(tap?"S02":"S05",r.stages.stage());
            assertTrue(tests(r).isEmpty());
            assertEquals("S06-T5",steps(r).get(steps(r).size()-1));
            assertFalse(r.shutter.released());
        }
    }

    @Test public void expiryBeforeAimLogsCancellationOnceWithoutTest() {
        var r=run(500,1000);
        r.ltf.tick();
        r.waitFor(500);
        assertEquals("S01",r.stages.stage());
        assertEquals(List.of("S06-T1","S06-T5"),steps(r));
        var missed=r.rows("ltf_post_ride_aim").get(1);
        assertEquals("S06",missed.optString("stageId"));
        assertEquals("S06 expired before aim confirmed",missed.optString("reason"));
        assertTrue(tests(r).isEmpty());
        assertEquals(1,r.rows("ltf_snap_on_request").size());
    }

    @Test public void zeroHoldOrZeroPostDoesNotAddCaptureOrSubstage() {
        var r=run(30000,0);
        settle(r);
        assertTrue(steps(r).isEmpty());
        assertTrue(tests(r).isEmpty());
        r=run(0,1000);
        assertEquals("S01",r.stages.stage());
        assertTrue(steps(r).isEmpty());
        assertTrue(tests(r).isEmpty());
    }

    @Test public void postExpiryClipsTheHold() {
        var r=run(1500,1000);
        settle(r);
        assertEquals(r.now+200,tests(r).get(0).optLong("untilMs"));
        r.waitFor(200);
        assertTrue(r.shutter.released());
        assertEquals("S01",r.stages.stage());
        assertEquals("S06-T4",steps(r).get(3));
    }

    @Test public void tapOrTakeoffDuringTestKeepsShutterDownAndNeverDelaysTransition() {
        for(boolean tap:new boolean[]{true,false}) {
            var r=run(30000,1000);
            settle(r);
            if(tap) r.tap(9); else r.fix(6.42,100,500);
            assertEquals(tap?"S02":"S05",r.stages.stage());
            assertFalse(r.shutter.released());
            r.waitFor(1100);
            assertFalse(r.shutter.released());
            assertEquals(1,r.rows("ltf_snap_off_request").size());
            assertEquals(2,r.rows("ltf_snap_on_request").size());
            assertNull(r.stages.subStage());
            assertEquals(1,tests(r).size());
            if(!tap) {
                r.waitFor(20000);
                assertEquals("S06-T1",r.stages.subStage());
                assertEquals(2,r.stages.rideId());
            }
        }
    }

    @Test public void phoneButtonOwnsItsFullHoldWithoutRepeatingTheTest() {
        var r=run(30000,1000);
        settle(r);
        r.shutter.queuePhoneTap(r.now);
        r.sync();
        assertEquals("S06-T4",r.stages.subStage());
        r.waitFor(5999);
        assertFalse(r.shutter.released());
        r.waitFor(1);
        assertTrue(r.shutter.released());
        assertEquals(2,r.rows("ltf_snap_on_request").size());
        assertEquals(1,tests(r).size());
    }

    @Test public void freshSettledFeedbackIsRequiredAndExistingShutterHoldsWin() {
        var r=run(30000,1000);
        var f=r.gps.fresh(r.now);
        r.shutter.checkPostAim(f,null,0,0);
        r.shutter.checkPostAim(f,new GoTo.PanSample(1,r.now-1001),0,0);
        r.shutter.checkPostAim(f,new GoTo.PanSample(1,r.now),0,1.51);
        assertEquals(List.of("S06-T1"),steps(r));
        r.shutter.queuePhoneTap(r.now);
        r.fix(3,100,500);
        r.shutter.checkPostAim(r.gps.fresh(r.now),new GoTo.PanSample(1,r.now),0,-1.5);
        assertTrue(tests(r).isEmpty());
        r.waitFor(5500);
        r.shutter.checkPostAim(r.gps.fresh(r.now),new GoTo.PanSample(1,r.now),0,0);
        assertTrue(tests(r).isEmpty());
        r.fix(3,100,500);
        r.shutter.checkPostAim(r.gps.fresh(r.now),new GoTo.PanSample(1,r.now),0,-1.5);
        assertEquals(1,tests(r).size());
    }

    @Test public void missingOnReplyDoesNotRepeatTestOrLeaveShutterUnknown() {
        var r=new LtfStagesTest.Run(0,30000);
        var shutter=new LtfSnapShutter(new GoTo(new GoTo.Model(){
            public long time(){return r.now;}
            public String reply(String command,long at) throws IOException {
                if(command.equals("O11")) throw new IOException("no reply");
                return "";
            }
        },r.log),r.policy,owner->{});
        shutter.enablePostAim(r.stages,1000,1.5);
        r.ltf.enableSnap(shutter,()->{});
        r.speed(); r.slow(5);
        settle(r);
        assertEquals("S06-T4",r.stages.subStage());
        assertEquals(1,r.rows("ltf_snap_on_failed").size());
        r.fix(3.42,100,500);
        r.ltf.tick();
        assertTrue(shutter.released());
        assertEquals(1,tests(r).size());
        assertEquals(2,r.rows("ltf_snap_on_request").size());
    }
}
