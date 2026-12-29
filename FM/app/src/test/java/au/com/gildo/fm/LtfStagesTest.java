package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import static org.junit.Assert.*;

public class LtfStagesTest {
    static final GoTo.Point P=new GoTo.Point(-28.07,153.4,0);
    static final int MID=0x800000;

    static final class Run {
        long now=10000, sender=10000, seq;
        List<JSONObject> events=new ArrayList<>();
        Gpf.AimOptions selected=new Gpf.AimOptions(1,true,9,1,false,Gpf.RidePan.GOTOF,true);
        LtfStageTrace trace;
        final GoTo.Trace log=(name,args)->{
            try {
                JSONObject row=new JSONObject().put("event",name);
                for(int i=0;i<args.length;i+=2) row.put((String)args[i],args[i+1]);
                trace.tag(row,name,now);
                events.add(new JSONObject(row.toString()));
            } catch(Exception ex){throw new AssertionError(ex);}
        };
        final LoRaEvents receiver=new LoRaEvents();
        final Gpf gps=new Gpf(P,0,2000,5,120,12,()->selected.side(),log);
        final LtfStages stages;
        final Ltf ltf;
        final CanonRideFeed video=new CanonRideFeed(now,true);
        final CanonRideFeed continuous=new CanonRideFeed(now,false);
        final LtfBurstPolicy policy=new LtfBurstPolicy(-1,6000,6000,0,1.5,2000);
        final LtfSnapShutter shutter=new LtfSnapShutter(new GoTo(new GoTo.Model() {
            public long time(){return now;}
            public String reply(String command,long at){return "";}
        },log),policy,o->{});
        Run() { this(50,30000); }
        Run(double intro,long post) { this(intro,post,new Ltf.Speeds(800,9,1.1)); }
        Run(double intro,long post,Ltf.Speeds speeds) {
            stages=new LtfStages(new LtfStages.Config(intro,4,2000,post),now,log,()->selected,()->{});
            trace=new LtfStageTrace(stages,()->selected,500000);
            gps.liveStages(stages);
            var mount=new GoTo(new ReplayMount(()->now,MID,MID),log);
            ltf=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
                new GoTo.Reference(P,0,0,MID,MID,1,-1),gps,()->true,()->selected,
                ReplayMount.PAN,speeds,20000,1.5,1.5,null,.5,0,true);
            ltf.setKickoffMs(3000);
            stages.start();
        }
        void sync() {
            gps.advance(now);
            var f=gps.fresh(now);
            shutter.syncRide(now,gps.rideUntil(),f==null?null:f.packet());
            shutter.pressIfDue();
            shutter.releaseIfDue();
            video.videoWindow(gps.videoWindowId(),gps.videoUntil(now),now);
            continuous.videoWindow(gps.videoWindowId(),gps.videoUntil(now),now);
        }
        void tap(int event) {
            receiver.dispatch("RX,EVENT,"+(event%2==0?"DOUBLE_TAP":"SINGLE_TAP")+",1,17,"+event+",123",now,
                (wire,at,e,outcome)->LtfSnapShutter.receiverEvent(log,shutter,gps,wire,at,e,outcome));
            sync();
        }
        void waitFor(long delay) { now+=delay; sender+=delay; sync(); }
        void fix(double lateral,double range,long delay) {
            sender+=delay;
            now+=delay;
            var pt=Geo.destination(P,Geo.wrap(Math.toDegrees(lateral/100)),range);
            String msg=String.format(Locale.ROOT,"RX,GPS,%d,%d,%.12f,%.12f,12,1,-75,9,0",++seq,sender&0xffffffffL,pt.lat(),pt.lon());
            gps.observe(LoRaTelemetry.parse(msg),now,null);
            sync();
        }
        void speed() {fix(0,100,0); fix(3,100,500); assertEquals("S05",stages.stage());}
        List<JSONObject> rows(String event){return events.stream().filter(r->r.optString("event").equals(event)).toList();}
        List<String> path(){return rows("ltf_stage").stream().map(r->r.optString("toStage")).toList();}
        List<String> rules(){return rows("ltf_stage").stream().map(r->r.optString("ruleId")).toList();}
        void slow(int count){for(int n=0;n<count;n++) fix(3,100,500);}
    }

    @Test public void introUsesNetDistanceIncludingInsideMinimumAndNeverReopens() {
        var r=new Run();
        r.fix(0,2,0);
        r.fix(0,32,10000);
        r.fix(0,2,10000);
        r.gps.observe(null,r.now,"NOFIX");
        r.fix(0,51.9,20000);
        assertEquals("S00",r.stages.stage());
        assertEquals(0,r.gps.moveAim(r.selected,false).appliedM(),0);
        r.fix(0,52,500);
        r.fix(0,2,20000);
        assertEquals(List.of("S00","S01"),r.path());
        assertTrue(r.rules().contains("S00-01"));
        assertEquals(9,r.gps.moveAim(r.selected,false).appliedM(),0);
        assertFalse(r.stages.requestSkip());
        assertEquals("S00",new Run().stages.stage());
    }

    @Test public void skipBeforeFirstFixAndBothZeroBypasses() {
        var r=new Run();
        assertTrue(r.stages.requestSkip());
        r.sync();
        assertEquals(List.of("S00","S00-04"),r.rules());
        assertTrue(r.rows("ltf_snap_on_request").isEmpty());
        r=new Run(0,0);
        r.speed();
        r.waitFor(20000);
        assertEquals(List.of("S01","S03","S04","S05","S01"),r.path());
        assertEquals(2,r.rows("ltf_stage_skipped").size());
        assertTrue(r.rules().contains("S06-06"));
    }

    @Test public void speedWinsDistanceInSameBatchAndPostExpiryUsesDeadline() {
        var r=new Run(2,30000);
        r.speed();
        assertEquals(List.of("S00","S00-03","SPEED-GO","S05-09"),r.rules());
        r.waitFor(20050);
        assertEquals("S06",r.stages.stage());
        assertEquals(0,r.gps.moveAim(r.selected,false).appliedM(),0);
        r.waitFor(29949);
        assertEquals("S06",r.stages.stage());
        r.waitFor(1);
        assertEquals("S01",r.stages.stage());
        assertTrue(r.rules().contains("S06-03"));
        assertEquals(9,r.gps.moveAim(r.selected,false).appliedM(),0);
    }

    @Test public void tapDuringNofixIsUsedOnceAndNewTapResetsTimer() {
        var r=new Run();
        r.gps.observe(null,r.now,"NOFIX");
        for(int n=0;n<6;n++) r.tap(2);
        assertEquals(1,r.gps.receivedTaps());
        assertEquals(List.of("S00","S00-02"),r.rules());
        var armed=r.rows("ltf_stage").get(1);
        assertFalse(armed.has("packet"));
        assertEquals(2,armed.optLong("eventNumber"));
        assertEquals(5,r.rows("ltf_lora_event").stream().filter(e->e.optString("outcome").equals("duplicate")).count());
        r.waitFor(4200); r.tap(3); r.waitFor(4999);
        assertEquals("S02",r.stages.stage());
        assertTrue(r.stages.zeroLeadAtTap());
        r.waitFor(1);
        assertEquals("S01",r.stages.stage());
        assertEquals(1,r.rows("ltf_snap_on_ack").size());
        assertEquals(-1,r.video.recordingId(r.now));
    }

    @Test public void postTapCancelsRemainingTimerAndCannotResurrectIt() {
        var r=new Run();
        r.speed(); r.waitFor(30000);
        for(int i=0;i<6;i++) r.tap(1);
        assertEquals("S02",r.stages.stage());
        assertEquals(20000,r.rows("ltf_post_cancel").get(0).optLong("remainingMs"));
        r.waitFor(5000);
        assertEquals("S01",r.stages.stage());
        r.waitFor(20000); r.stages.finish(r.now);
        assertEquals(List.of("S00","S03","S04","S05","S06","S02","S01","END"),r.path());
        assertTrue(r.rules().contains("S06-04"));
        for(var row:r.events) assertTrue(row.has("sessionElapsedMs")&&row.has("stageId")&&row.has("logOrder"));
    }

    @Test public void slowTapDistanceTakeoffNeedsFastFixEvenIfRidingInOppositeDirection() {
        var r=new Run();
        r.fix(0,100,0); r.tap(1);
        long clip=r.video.recordingId(r.now);
        r.fix(1.4,99.8,1000);
        assertEquals(1,r.gps.tapTakeoffs());
        assertEquals(clip,r.video.recordingId(r.now));
        r.ltf.tick();
        assertTrue(r.rows("ltf_gotof_hold").isEmpty());
        for(int i=0;i<8;i++) r.fix(1.4,99.8,500);
        assertEquals("S05",r.stages.stage());
        long until=r.gps.rideUntil();
        r.fix(4.4,99.8,500); // CW qualifies for early end even though ride renewal requires ACW.
        assertEquals(until,r.gps.rideUntil());
        for(int i=0;i<5;i++) r.fix(4.4,99.8,500);
        assertEquals("S06",r.stages.stage());
        assertEquals(List.of("S00","S02","S04","S05","S06"),r.path());
        assertEquals(-1,r.video.recordingId(r.now));
    }

    @Test public void fiveSlowFixesStopBurstAndClipImmediatelyButNotSessionVideo() {
        var r=new Run();
        r.speed(); r.slow(4);
        assertEquals("S05",r.stages.stage());
        assertNotNull(r.policy.latest());
        assertTrue(r.video.recordingId(r.now)>0);
        r.slow(1);
        assertEquals("S06",r.stages.stage());
        assertNull(r.policy.latest());
        assertEquals(-1,r.video.recordingId(r.now));
        assertEquals(10000,r.continuous.recordingId(r.now));
        assertEquals(1,r.rows("ltf_snap_off_ack").size());
        assertEquals(r.rows("ltf_snap_off_request").get(0).optLong("snapRequestId"),r.rows("ltf_snap_off_ack").get(0).optLong("snapRequestId"));
        assertFalse(r.gps.effectivePanWindow(r.now,20000));
        r.fix(6,100,500);
        assertEquals("S05",r.stages.stage());
        assertTrue(r.rules().contains("S06-05"));
        assertEquals(2,r.gps.windowId());
        r.waitFor(20000); r.waitFor(29999);
        assertEquals("S06",r.stages.stage());
        r.waitFor(1);
        assertEquals("S01",r.stages.stage());
    }

    @Test public void independentTapHoldSurvivesEarlyEndAndRetriesDoNotCancelPost() {
        var r=new Run(); r.fix(0,100,0); r.tap(1);
        r.fix(3,100,500); r.slow(5);
        assertEquals("S06",r.stages.stage());
        assertTrue(r.rows("ltf_snap_off_ack").isEmpty());
        r.tap(1);
        assertEquals("S06",r.stages.stage());
        r.waitFor(3000);
        assertEquals(1,r.rows("ltf_snap_off_ack").size());
    }

    @Test public void receiverStatusDoesNotResetButNofixAndMalformedGpsBreakContinuity() {
        for(String wire:List.of("OK,HELLO","RAW,NOFIX,5,2210,0,379,-89,8.0,0","RX,GPS,bad")) {
            var r=new Run(); r.speed(); r.slow(3);
            r.gps.observeLive(wire,null,r.now,"Not a GPS packet",false,null,r.now);
            r.slow(2);
            assertEquals(wire,wire.startsWith("OK")?"S06":"S05",r.stages.stage());
        }
    }

    @Test public void slowIntervalRequiresContinuityAndRetainsQualification() {
        for(String gap:List.of("lost packet","NOFIX","rejected","stale","speed","jump","range")) {
            var r=new Run(); r.speed(); r.slow(4);
            switch(gap) {
                case "lost packet" -> r.seq++;
                case "NOFIX","rejected" -> r.gps.observe(null,r.now,gap);
                case "stale" -> r.waitFor(2500);
                case "speed" -> { r.fix(3,101,500); r.fix(3,100,500); }
                case "jump" -> r.fix(3,500,500);
                case "range" -> { r.fix(3,4,4000); r.fix(3,100,4000); }
            }
            r.slow(4);
            assertEquals(gap,"S05",r.stages.stage());
            r.slow(1);
            assertEquals(gap,"S06",r.stages.stage());
            assertEquals(1,r.rows("ltf_end_qualified").size());
        }
    }

    @Test public void unsignedSenderTimeDeterminesHoldEvenWhenArrivalsAreBatched() {
        var r=new Run(); r.sender=0xffffffffL-1500; r.seq=0xffffffffL-3;
        r.speed();
        for(int i=0;i<5;i++) {
            r.now-=500;
            r.seq&=0xffffffffL;
            if(r.seq==0xffffffffL) r.seq=-1;
            r.slow(1);
        }
        assertEquals("S06",r.stages.stage());
        assertEquals(2000,r.rows("ltf_slow_fix").get(4).optLong("slowMs"));
    }

    @Test public void everyBranchAndLeadPairUsesTheSameIntroAndPostOverride() {
        int count=0;
        for(int side:new int[]{1,-1}) for(var pan:Gpf.RidePan.values()) for(boolean opposite:new boolean[]{false,true}) {
            if(opposite && pan!=Gpf.RidePan.GOTOF) continue;
            for(boolean before:new boolean[]{false,true}) for(boolean after:new boolean[]{false,true}) {
                var r=new Run();
                r.selected=new Gpf.AimOptions(side,before,9,1,after,pan,opposite);
                var o=r.selected;
                assertEquals(0,r.gps.moveAim(o,false).appliedM(),0);
                r.stages.requestSkip(); r.sync();
                assertEquals(before?9:0,r.gps.moveAim(o,false).appliedM(),0);
                r.fix(0,100,0); r.fix(3*side,100,500); r.ltf.tick();
                assertTrue(r.rules().contains(o.branch()));
                boolean reverse=opposite || pan==Gpf.RidePan.HS_OPPOSITE;
                assertEquals(reverse?-side:side,r.gps.moveAim(o,true).side());
                assertEquals(after && pan!=Gpf.RidePan.HOLD?9:0,r.gps.moveAim(o,true).appliedM(),0);
                var sent=r.rows("ltf_pan_start_sent");
                if(pan==Gpf.RidePan.HOLD) assertTrue(sent.isEmpty());
                else {
                    assertFalse(o+" "+r.rows("ltf_pan_idle"),sent.isEmpty());
                    var row=sent.get(0);
                    assertEquals(o.branch(),row.optString("branchId"));
                    assertEquals(pan.hs()?"HS":"GOTOF",row.optString("mode"));
                    assertEquals(after?9*(reverse?-side:side):0,row.optDouble("signedLeadM"),0);
                    assertEquals(row.optLong("panRequestId"),r.rows("ltf_pan_start_ack").get(0).optLong("panRequestId"));
                }
                r.waitFor(20000); r.ltf.tick();
                assertFalse(r.ltf.waveWindowOpen());
                assertEquals(0,r.gps.moveAim(o,false).appliedM(),0);
                r.waitFor(30000);
                assertEquals(before?9:0,r.gps.moveAim(o,false).appliedM(),0);
                assertEquals(o,r.selected);
                count++;
            }
        }
        assertEquals(40,count);
    }

    @Test public void realPanTargetsAreZeroForIntroAndPostThenUseSavedLead() {
        var r=new Run();
        r.fix(1,100,0); r.ltf.tick();
        var intro=r.rows("ltf_pan_start_sent").get(0);
        assertEquals("S00",intro.optString("branch"));
        assertEquals(0,intro.optDouble("signedLeadM"),0);
        r.waitFor(1500); r.ltf.tick();
        r.stages.requestSkip(); r.sync(); r.ltf.tick();
        var normal=r.rows("ltf_pan_start_sent").get(1);
        assertEquals("S01",normal.optString("branch"));
        assertEquals(9,normal.optDouble("signedLeadM"),0);

        var post=new Run(0,30000);
        post.speed(); post.slow(5); post.ltf.tick();
        var target=post.rows("ltf_pan_start_sent").get(0);
        assertEquals("S06",target.optString("branch"));
        assertEquals("S06-02",target.optString("ruleId"));
        assertEquals(0,target.optDouble("signedLeadM"),0);
        post.waitFor(1000); post.ltf.tick();
        post.fix(3,100,29000); post.ltf.tick();
        assertEquals(9,post.rows("ltf_pan_start_sent").get(1).optDouble("signedLeadM"),0);
    }

    @Test public void belowThresholdTapRideExpiresNormallyAndFastQualificationIsPerRide() {
        var r=new Run(0,30000);
        r.speed(); r.slow(5);
        r.tap(2); r.fix(4.5,99.8,1000);
        assertEquals(1,r.gps.tapTakeoffs());
        for(int n=0;n<8;n++) r.fix(4.5,99.8,500);
        assertEquals("S05",r.stages.stage());
        r.waitFor(16000);
        assertEquals("S06",r.stages.stage());
        assertEquals("ride deadline",r.rows("ltf_ride_end").get(1).optString("reason"));
    }

    @Test public void exactlyTwelveDoesNotQualifyAndAnUninterruptedSlowIntervalCannotOverrideIt() {
        var r=new Run();
        r.fix(0,100,0); r.tap(1); r.fix(1.3,99.6,1000);
        for(int i=0;i<7;i++) {
            var fix=LoRaTelemetry.parse("RX,GPS,"+(40+i)+","+(22000+500*i)+",-28,153,10,1,-70,4,0");
            assertFalse(r.stages.endsEarly(fix,r.now+i*500,i==0?12:0,12,2000));
        }
        assertTrue(r.rows("ltf_end_qualified").isEmpty());
        assertEquals("S05",r.stages.stage());
    }

    @Test public void exactSpeedLimitsAndSilenceCannotConfirmEnd() {
        var r=new Run(); r.speed();
        for(int i=0;i<6;i++) {
            var f=LoRaTelemetry.parse("RX,GPS,"+(20+i)+","+(20000+500*i)+",-28,153,10,1,-70,4,0");
            assertFalse(r.stages.endsEarly(f,r.now+i*500,i==3?4:1,12,2000));
        }
        r.waitFor(10000);
        assertEquals("S05",r.stages.stage());
        assertTrue(r.rows("ltf_ride_end").isEmpty());
    }
}
