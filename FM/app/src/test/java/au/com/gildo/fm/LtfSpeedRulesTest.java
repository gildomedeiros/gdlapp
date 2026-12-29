package au.com.gildo.fm;

import org.junit.Test;
import static org.junit.Assert.*;

public class LtfSpeedRulesTest {
    // Reproduce the 0.1.173 directional settings for the existing compatibility tests.
    private static void configure(Gpf gps,boolean goAny,boolean hsAny) {
        var values=FmService.DEFAULTS.clone();
        values[FmService.LTF_OPPOSITE_GOTOF_ANY]=goAny?"1":"0";
        values[FmService.LTF_OPPOSITE_HS_ANY]=hsAny?"1":"0";
        for(var pair:new LtfRulePair[]{LtfRulePair.SAME_GOTOF,LtfRulePair.SAME_HS,LtfRulePair.HOLD})
            values[pair.speed]="0";
        gps.configureRules(LtfRulePair.read(values));
    }

    private static LtfStagesTest.Run run(int side,Gpf.RidePan pan,boolean opposite,boolean goAny,boolean hsAny) {
        var r=new LtfStagesTest.Run(0,30000);
        r.selected=new Gpf.AimOptions(side,false,3,1,true,pan,opposite);
        configure(r.gps,goAny,hsAny);
        r.fix(0,100,0);
        return r;
    }

    @Test public void allTenBranchesAndAllFourSettingPairsUseTheCorrectRule() {
        int cases=0;
        for(int side:new int[]{1,-1}) for(var pan:Gpf.RidePan.values())
        for(boolean opposite:new boolean[]{false,true}) {
            if(opposite && pan!=Gpf.RidePan.GOTOF) continue;
            for(int flags=0;flags<4;flags++) {
                boolean goAny=(flags&1)!=0, hsAny=(flags&2)!=0;
                boolean any=(opposite && goAny) || (pan==Gpf.RidePan.HS_OPPOSITE && hsAny);
                var r=run(side,pan,opposite,goAny,hsAny);
                int rideSide=r.selected.rideSide();
                r.fix(-3*side,100,500);
                assertEquals(any,r.stages.inRide());
                var check=r.rows("ltf_speed_check").stream().filter(e->e.optLong("packet")==2).findFirst().orElseThrow();
                assertEquals(any,check.optBoolean("anyDirection",!any));
                assertEquals(any,check.optBoolean("qualifies",!any));
                assertEquals(r.now+20000,r.gps.oppositeZoomUntil(20000));
                if(!any) r.fix(0,100,500);
                long until=r.gps.rideUntil();
                long clip=r.gps.videoWindowId();
                assertEquals(r.now+20000,until);
                int offset=any?-3*side:0;
                r.fix(offset-3*rideSide,100,500);
                assertEquals(until+(any?500:0),r.gps.rideUntil());
                assertEquals(any?"renew":"ignore",r.rows("gpf_fast_direction").get(any?1:2).optString("rideDecision"));
                r.fix(offset,100,500);
                assertEquals(until+1000,r.gps.rideUntil());
                assertEquals(1,r.gps.speedTakeoffs());
                assertEquals(clip,r.gps.videoWindowId());
                assertEquals(1,r.rows("ltf_snap_on_ack").size());
                assertEquals(rideSide,r.gps.moveAim(r.selected,true).side());
                cases++;
            }
        }
        assertEquals(40,cases);
    }

    @Test public void radialTravelCanOpenAndRenewButCannotBypassMinimumRangeOrJumpChecks() {
        for(int sign:new int[]{1,-1}) {
            var r=run(1,Gpf.RidePan.HS_OPPOSITE,false,false,true);
            r.fix(0,100+3*sign,500);
            assertEquals("S05",r.stages.stage());
            assertEquals(0,r.rows("ltf_takeoff").get(0).optInt("direction",99));
            r.fix(0,100,500);
            assertEquals(r.now+20000,r.gps.rideUntil());
            assertEquals(-1,r.gps.oppositeZoomUntil(20000));
            r.fix(0,200,500);
            assertEquals(r.now+19500,r.gps.rideUntil());
            assertEquals(1,r.rows("gpf_rejected_jump").size());
        }
        var r=new LtfStagesTest.Run(0,30000);
        configure(r.gps,true,true);
        r.fix(0,1,0); r.fix(0,4,500); r.fix(0,7,500);
        assertFalse(r.stages.inRide());
        r.fix(0,10,500);
        assertTrue(r.stages.inRide());
    }

    @Test public void liveModeChangesOnlyAffectSubsequentSpeedChecks() {
        var r=run(1,Gpf.RidePan.HS_OPPOSITE,false,true,false);
        r.fix(-3,100,500);
        assertFalse(r.stages.inRide());
        r.selected=new Gpf.AimOptions(1,false,3,2,true,Gpf.RidePan.GOTOF,true);
        r.fix(-6,100,500);
        long until=r.gps.rideUntil();
        assertEquals(r.now+20000,until);
        r.ltf.tick();
        assertEquals(-1,r.rows("ltf_pan_start_sent").get(0).optInt("rideSide"));
        r.selected=new Gpf.AimOptions(1,false,3,3,true,Gpf.RidePan.HS_OPPOSITE,false);
        r.fix(-3,100,500);
        assertEquals(until,r.gps.rideUntil());
    }

    @Test public void zeroFirstSpeedUsesRangeInAllHsBranchesWithOrWithoutATap() {
        for(var pan:new Gpf.RidePan[]{Gpf.RidePan.HS_SAME,Gpf.RidePan.HS_OPPOSITE})
        for(int side:new int[]{1,-1}) for(boolean armed:new boolean[]{false,true}) {
            var r=new LtfStagesTest.Run(0,30000,new Ltf.Speeds(0,9,1.1));
            r.selected=new Gpf.AimOptions(side,false,0,1,false,pan,false);
            configure(r.gps,true,true);
            r.ltf.setKickoffMs(0);
            r.fix(0,177.52,0);
            if(armed) r.tap(1);
            r.fix(1.4*r.selected.rideSide(),177.52,500);
            r.ltf.tick();
            var sent=r.rows("ltf_pan_start_sent").get(0);
            assertEquals(r.selected.branch(),sent.optString("branch"));
            assertEquals(r.selected.rideSide(),sent.optInt("rideSide"));
            assertEquals("speed",sent.optString("takeoffSource"));
            assertEquals("range-based",sent.optString("hsSpeedMode"));
            assertEquals("speed takeoff first HS at range",sent.optString("speedReason"));
            assertEquals(177.52,sent.optDouble("surferRangeM"),.001);
            assertEquals(9,sent.optDouble("baselineKmh"),0);
            assertEquals(1.1,sent.optDouble("appliedMultiplier"),0);
            assertEquals(AimAtSurfer.siderealForRange(177.52)*1.1,sent.optDouble("hsSidereal"),.001);
            assertTrue(sent.optInt("period")>0);
            assertEquals(new Ltf.HsCounts(0,armed?1:0,1),r.ltf.hsCounts());
            assertTrue(r.rows("ltf_hs_kickoff_started").isEmpty());
        }
    }

    @Test public void firstHsOnSpeedAtZeroMatchesTapDistanceMotorPeriod() {
        int period=0;
        for(boolean speed:new boolean[]{false,true}) {
            var r=new LtfStagesTest.Run(0,30000,new Ltf.Speeds(speed?0:800,12,1.3));
            r.selected=new Gpf.AimOptions(1,false,0,1,false,Gpf.RidePan.HS_SAME,false);
            r.fix(0,201,0);
            r.tap(2);
            r.fix(1,200,speed?500:1000);
            r.ltf.tick();
            var sent=r.rows("ltf_pan_start_sent").get(0);
            assertEquals(speed?"speed":"DOUBLE_TAP",sent.optString("takeoffSource"));
            assertEquals("range-based",sent.optString("hsSpeedMode"));
            assertEquals((12/3.6)*GoTo.SIDEREAL_DAY_SECONDS/(2*Math.PI*200)*1.3,sent.optDouble("hsSidereal"),.001);
            assertEquals(1,r.rows("ltf_hs_kickoff_started").size());
            if(speed) assertEquals(period,sent.optInt("period"));
            else period=sent.optInt("period");
        }
    }

    @Test public void oppositeSpeedWhileArmedUsesSelectedHsAndSlowdownStillEndsRide() {
        var r=run(1,Gpf.RidePan.HS_OPPOSITE,false,true,true);
        r.tap(1);
        r.fix(-3,100,500); r.ltf.tick();
        var sent=r.rows("ltf_pan_start_sent").get(0);
        assertEquals(-1,sent.optInt("rideSide"));
        assertEquals(800,sent.optDouble("hsSidereal"),0);
        assertEquals("fixed",sent.optString("hsSpeedMode"));
        assertEquals(1,sent.optDouble("appliedMultiplier"),0);
        assertFalse(sent.has("baselineKmh"));
        assertEquals("speed",r.gps.windowSource());
        assertEquals(1,r.rows("ltf_hs_kickoff_started").size());
        r.fix(0,100,500);
        for(int i=0;i<5;i++) r.fix(0,100,500);
        assertEquals("S06",r.stages.stage());
        assertEquals(1,r.rows("ltf_snap_on_ack").size());
        assertEquals(1,r.rows("ltf_ride_end").size());
        r.fix(-3,100,500);
        assertEquals(2,r.gps.speedTakeoffs());
    }
}
