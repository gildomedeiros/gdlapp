package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static au.com.gildo.fm.LtfRulePair.*;
import static au.com.gildo.fm.LtfTapRules.Action.*;
import static au.com.gildo.fm.LtfTapRules.Rule.*;

public class LtfTakeoffTest {
    private static final GoTo.Point P=LtfStagesTest.P;
    private static Gpf.AimOptions mode(int side,LtfRulePair pair) {
        var pan=switch(pair) {
            case OPPOSITE_HS -> Gpf.RidePan.HS_OPPOSITE;
            case SAME_HS -> Gpf.RidePan.HS_SAME;
            case HOLD -> Gpf.RidePan.HOLD;
            default -> Gpf.RidePan.GOTOF;
        };
        return new Gpf.AimOptions(side,true,3,1,true,pan,pair==OPPOSITE_GOTOF);
    }
    private static LtfStagesTest.Run run(int side,LtfRulePair pair,String[] fields) {
        var r=new LtfStagesTest.Run(0,30000);
        r.selected=mode(side,pair);
        r.gps.configureRules(LtfRulePair.read(fields));
        return r;
    }
    private static Gpf.Fix point(int number,double x,double range) {
        var p=Geo.destination(P,Geo.wrap(Math.toDegrees(Math.asin(x/range))),range);
        return new Gpf.Fix(number,number*500L,p,true,false);
    }
    private static LtfTapRules path(LtfTapRules.Rule rule,int sign,boolean closer,Gpf.Fix tap) {
        return new LtfTapRules(P,new Settings(rule,closer,Reference.AUTO,true),sign,tap);
    }

    @Test public void afterTapThresholdDefaultsToNineAndRoundTripsIndependently() throws Exception {
        int key=FmService.LTF_TAP_WAVE_KMH;
        String name="LTF wave ride speed threshold after tap (km/h)";
        assertEquals(name,FmService.KEYS[key]);
        var cached=FmService.DEFAULTS.clone();
        cached[key]="14";
        var original=new JSONObject().put(FmService.KEYS[FmService.LTF_WAVE_KMH],"13");
        var values=SettingsFile.decode(original,cached);
        assertEquals("9",values[key]);
        assertTrue(SettingsFile.upgradeSettingsFields(original,values));
        assertEquals("9",original.getString(name));
        values[key]="10.5";
        var doc=SettingsFile.readSnapshot(original,values).withValues(values).document();
        var loaded=SettingsFile.fromDocument(SettingsFile.parseDocument(SettingsFile.encode(doc)),cached).values();
        assertEquals("10.5",loaded[key]);
        assertEquals("13",loaded[FmService.LTF_WAVE_KMH]);
        assertEquals("",FmService.ltfSettingsBlock(loaded));
        for(String invalid:new String[]{"-1","NaN","Infinity","bad",""}) {
            loaded[key]=invalid;
            assertTrue(FmService.ltfSettingsBlock(loaded).contains(name));
            assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(loaded,key));
        }
    }

    @Test public void armedSpeedOnlyOpensAndDoesNotRenewZoomOrQualifySlowdown() {
        for(var pair:LtfRulePair.values()) for(int side:new int[]{1,-1}) {
            var r=run(side,pair,FmService.DEFAULTS);
            r.gps.configureTap(5000,2,9);
            r.fix(0,100,0);
            r.fix(1.5*side,100,500); // 10.8 km/h without a tap
            assertFalse(r.stages.inRide());
            r.tap(1);
            r.fix(0,100,500); // Opposite bearing, any direction enabled.
            assertEquals("speed",r.gps.windowSource());
            assertEquals("S05",r.stages.stage());
            var open=r.rows("ltf_takeoff").get(0);
            assertEquals(9,open.optDouble("thresholdKmh"),0);
            assertTrue(open.optBoolean("tapArmed"));
            assertFalse(r.gps.fresh(r.now).riding());
            assertEquals(-1,r.gps.oppositeZoomUntil(20000));
            long deadline=r.gps.rideUntil();
            r.tap(2); // A tap in S05 cannot lower the renewal threshold.
            r.fix(1.5*side,100,500);
            assertEquals(deadline,r.gps.rideUntil());
            r.fix(1.5*side,100,500);
            r.fix(1.5*side,100,1000);
            r.fix(1.5*side,100,1000);
            assertTrue(r.stages.inRide());
            assertTrue(r.rows("ltf_end_qualified").isEmpty());
            r.fix(4*side,100,500); // 18 km/h
            assertEquals(r.now+20000,r.gps.rideUntil());
            assertEquals(12,r.rows("ltf_takeoff").get(2).optDouble("thresholdKmh"),0);
            assertEquals(1,r.rows("ltf_end_qualified").size());
        }
    }

    @Test public void directionalCheckAndTapDistanceStillCompeteOnTheSameFix() {
        for(var pair:LtfRulePair.values()) for(int side:new int[]{1,-1}) {
            var fields=FmService.DEFAULTS.clone();
            fields[pair.speed]="0";
            var r=run(side,pair,fields);
            r.gps.configureTap(5000,2,9);
            r.fix(0,100,0); r.tap(2);
            r.fix(-1.5*side,100,500);
            assertTrue(r.gps.tapArmed(r.now));
            assertEquals(1,r.rows("ltf_tap_distance").size());
            r.fix(0,100,500);
            assertEquals("speed",r.gps.windowSource());
            assertEquals(1,r.rows("ltf_tap_distance").size());
        }
        var fields=FmService.DEFAULTS.clone();
        fields[OPPOSITE_HS.speed]="0";
        var r=run(1,OPPOSITE_HS,fields);
        r.gps.configureTap(5000,1,9);
        r.fix(0,100,0); r.tap(1); r.fix(-1.5,100,500);
        assertEquals("SINGLE_TAP",r.gps.windowSource());
        assertEquals(1,r.rows("ltf_takeoff").size());
    }

    @Test public void exactLimitAndExpiredArmCannotUseTheLowerSpeed() {
        var m=mode(1,OPPOSITE_HS);
        assertFalse(LtfSpeedRules.evaluate(P,null,null,5,true,9,9,m,true,true).aboveThreshold());
        var r=run(1,OPPOSITE_HS,FmService.DEFAULTS);
        r.gps.configureTap(500,2,9);
        r.fix(0,100,0); r.tap(1); r.fix(1.5,100,500);
        assertFalse(r.stages.inRide());
        assertFalse(r.gps.tapArmed(r.now));
        assertEquals(12,r.rows("ltf_speed_check").get(1).optDouble("thresholdKmh"),0);
        r.gps.configureTap(5000,10,16);
        r.tap(2); r.fix(-.5,100,500); // 14.4 km/h, a higher file setting must also work
        assertFalse(r.stages.inRide());
        assertEquals(r.now+20000,r.gps.oppositeZoomUntil(20000));
        r.fix(2,100,500);
        assertTrue(r.stages.inRide());
    }

    @Test public void settingsDefaultIndependentlyAndRoundTrip() throws Exception {
        var cached=FmService.DEFAULTS.clone();
        var original=new JSONObject().put("Custom","retained");
        for(int i=FmService.LTF_OPPOSITE_GOTOF_ANY;i<=FmService.LTF_TAP_WAVE_KMH;i++) cached[i]="bad";
        var values=SettingsFile.decode(original,cached);
        assertArrayEquals(FmService.DEFAULTS,values);
        assertTrue(SettingsFile.upgradeSettingsFields(original,values));
        for(var pair:LtfRulePair.values()) {
            var def=LtfRulePair.read(values).get(pair);
            assertEquals(pair.reference<0?M5:X,def.rule());
            assertTrue(def.anyDirection());
            assertFalse(def.closerOnly());
            for(int index:new int[]{pair.speed,pair.tap,pair.range,pair.reference}) {
                if(index<0) continue;
                String[] edited=values.clone();
                edited[index]=index==pair.tap?(pair.reference<0?"X":"M5"):"bad";
                assertTrue(FmService.ltfSettingsBlock(edited).contains(FmService.KEYS[index]));
                assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(edited,index));
            }
            var edited=values.clone();
            edited[pair.speed]="0";
            edited[pair.tap]="M4";
            edited[pair.range]="R2";
            if(pair.reference>=0) edited[pair.reference]="CW";
            assertEquals("",FmService.ltfSettingsBlock(edited));
            var doc=SettingsFile.readSnapshot(original,values).withValues(edited).document();
            var restored=SettingsFile.fromDocument(SettingsFile.parseDocument(SettingsFile.encode(doc)),values);
            for(int i=FmService.LTF_LEAD;i<=FmService.LTF_TAP_WAVE_KMH;i++)
                assertEquals(FmService.KEYS[i],edited[i],restored.values()[i]);
            assertEquals("retained",doc.getJSONObject("settings").getString("Custom"));
            var configs=LtfRulePair.read(restored.values());
            for(var other:LtfRulePair.values()) {
                assertEquals(pair!=other,configs.get(other).anyDirection());
                assertEquals(pair==other,configs.get(other).closerOnly());
                assertEquals(pair==other,configs.get(other).rule()==M4);
            }
        }
    }

    @Test public void allTenDefaultsOpenOnCorrectSideAllowIncreasingRangeAndKeepCapture() {
        for(var pair:LtfRulePair.values()) for(int side:new int[]{1,-1}) {
            var r=run(side,pair,FmService.DEFAULTS);
            assertEquals(pair,of(r.selected));
            assertEquals(3*side,r.gps.signedLead(r.gps.moveAim(r.selected,false)),0);
            r.fix(0,100,0);
            r.tap(1);
            long video=r.video.recordingId(r.now);
            assertEquals(1,r.rows("ltf_snap_on_ack").size());
            int dir=r.selected.rideSide();
            r.fix(-dir*1.6,101,1000);
            assertEquals("S02",r.stages.stage());
            r.fix(-dir*1.0,102,1000);
            assertEquals("S02",r.stages.stage());
            r.fix(-dir*.4,103,1000);
            assertEquals(1,r.gps.tapTakeoffs());
            assertEquals(0,r.gps.speedTakeoffs());
            var opened=r.rows("ltf_takeoff").get(0);
            assertEquals(1,opened.optInt("tapPacket"));
            assertEquals(2,opened.optInt("referencePacket"));
            assertEquals(dir,opened.optInt("testSide"));
            assertTrue(opened.optString("takeoffSettings").contains(pair.group));
            assertEquals(1,r.rows("ltf_snap_on_ack").size());
            assertEquals(video,r.video.recordingId(r.now));
            assertEquals(pair==HOLD?0:3*dir,r.gps.signedLead(r.gps.moveAim(r.selected,true)),0);
            r.waitFor(20000);
            assertEquals("S06",r.stages.stage());
            assertEquals(0,r.gps.moveAim(r.selected,false).appliedM(),0);
            assertEquals(-1,r.video.recordingId(r.now));
            r.waitFor(30000);
            assertEquals("S01",r.stages.stage());
            assertEquals(3,r.gps.moveAim(r.selected,false).appliedM(),0);
        }
    }

    @Test public void speedStartRenewAndRadialMotionForAllTenModes() {
        for(var pair:LtfRulePair.values()) for(int side:new int[]{1,-1}) for(boolean any:new boolean[]{true,false})
        for(int move:new int[]{-1,0,1}) for(int radial:new int[]{1,-1}) {
            var fields=FmService.DEFAULTS.clone();
            fields[pair.speed]=any?"1":"0";
            var r=run(side,pair,fields);
            r.fix(0,100,0);
            r.fix(2*move,100+radial*2,500);
            boolean opens=any || side==move;
            assertEquals(opens,r.stages.inRide());
            if(!opens) r.fix(2*move+side*2,100+radial*2,500);
            assertTrue(r.stages.inRide());
            long until=r.gps.rideUntil();
            r.gps.beginMove(r.selected.rideSide());
            r.fix(4*move+(opens?0:side*2),100+radial*4,500);
            boolean renew=any || r.selected.rideSide()==move;
            assertEquals(until+(renew?500:0),r.gps.rideUntil());
            assertEquals(renew,r.gps.effectivePanWindow(until,20000));
            assertEquals(1,r.gps.speedTakeoffs());
        }
        var m=mode(1,SAME_GOTOF);
        assertFalse(LtfSpeedRules.evaluate(P,null,null,5,true,12,12,m,true,true).aboveThreshold());
    }

    @Test public void simultaneousDistanceAndSpeedSelectOneSourceWithIndependentRangeCheck() {
        for(boolean any:new boolean[]{true,false}) {
            var fields=FmService.DEFAULTS.clone();
            fields[OPPOSITE_HS.speed]=any?"1":"0";
            var r=run(1,OPPOSITE_HS,fields);
            r.fix(0,100,0); r.tap(1); r.fix(-2,101,500);
            assertEquals(any?"speed":"SINGLE_TAP",r.gps.windowSource());
            assertEquals(1,r.gps.windowId());
            assertEquals(1,r.rows("ltf_snap_on_ack").size());
            assertEquals(1,r.rows("ltf_takeoff").size());
            assertEquals(any?0:1,r.rows("ltf_tap_distance").size());
            r.ltf.tick();
            assertEquals(any?"fixed":"range-based",r.rows("ltf_pan_start_sent").get(0).optString("hsSpeedMode"));
        }
        var fields=FmService.DEFAULTS.clone();
        fields[HOLD.range]="R2";
        var r=run(-1,HOLD,fields);
        r.fix(0,100,0); r.tap(2); r.fix(0,103,500);
        assertEquals("speed",r.gps.windowSource());
        r.ltf.tick();
        assertTrue(r.rows("ltf_pan_start_sent").isEmpty());
    }

    @Test public void aimTestsUseTheHeldLineAndM4OnlyUsesTheLastStep() {
        for(int sign:new int[]{-1,1}) {
            var tap=point(1,3*sign,180);
            var p1=point(2,2*sign,179.2);
            var p2=point(3,2.6*sign,177.6);
            var p3=point(4,3*sign,175.2);
            for(var rule:new LtfTapRules.Rule[]{M1,M2,M3,M4}) {
                var test=path(rule,sign,false,tap);
                assertEquals(rule==M1?UPDATE_REFERENCE:WAIT,test.evaluate(p1,tap,0,1).action());
                assertEquals(rule==M2?TAKEOFF:WAIT,test.evaluate(p2,p1,0,1).action());
                if(rule==M2) continue;
                assertEquals(rule==M1?TAKEOFF:WAIT,test.evaluate(p3,p2,0,1).action());
            }
            var across=point(5,-sign,176);
            var near=point(6,.6*sign,175);
            var p=path(M3,sign,false,tap);
            assertEquals(WAIT,p.evaluate(across,tap,0,1).action());
            assertEquals(WAIT,p.evaluate(near,across,0,1).action());
            assertEquals(TAKEOFF,p.evaluate(p3,near,0,1).action());
            assertEquals(TAKEOFF,path(M4,sign,false,across).evaluate(near,across,180,1).action());
        }
    }

    @Test public void allTapRulesLogOneHeldEncoderReadingAndRetapsResetIt() throws Exception {
        for(var rule:new LtfTapRules.Rule[]{M1,M2,M3,M4,M5}) {
            var f=FmService.DEFAULTS.clone();
            f[OPPOSITE_HS.tap]=rule.name();
            var r=run(1,OPPOSITE_HS,f);
            r.fix(.3,100,0); r.tap(1); r.ltf.tick(); r.ltf.tick();
            assertEquals(1,r.rows("ltf_tap_aim").size());
            var aim=r.rows("ltf_tap_aim").get(0);
            assertEquals("S02",aim.getString("stageId"));
            assertEquals(r.now,aim.getLong("tapReceivedMs"));
            assertEquals(r.now,aim.getLong("encoderReadMs"));
            assertEquals(LtfStagesTest.MID,aim.getInt("encoderCount"));
            assertEquals(0,aim.getDouble("headingDeg"),0);
            r.waitFor(500);
            r.tap(2); r.ltf.tick();
            assertEquals(2,r.rows("ltf_tap_aim").size());
            assertEquals(r.now,r.rows("ltf_tap_aim").get(1).getLong("tapReceivedMs"));
            r.fix(-1.3,99,1000);
            assertEquals(1,r.gps.tapTakeoffs());
            assertEquals("DOUBLE_TAP",r.gps.windowSource());
        }
    }

    @Test public void everyLiveBranchLogsHeldAimOnceEvenWithoutAFix() throws Exception {
        for(var pair:LtfRulePair.values()) for(int side:new int[]{1,-1}) {
            var f=FmService.DEFAULTS.clone();
            for(var rule:LtfTapRules.Rule.values()) {
                if(pair.reference<0 ? rule==S || rule==X : rule==M5) continue;
                f[pair.tap]=rule.name();
                var r=run(side,pair,f);
                r.tap(1);
                long tap=r.now;
                r.waitFor(135);
                r.ltf.tick();
                r.waitFor(1800);
                r.ltf.tick();
                r.tap(1); // radio retry
                r.ltf.tick();
                assertEquals(1,r.rows("ltf_tap_aim").size());
                var aim=r.rows("ltf_tap_aim").get(0);
                assertEquals(tap,aim.getLong("tapReceivedMs"));
                assertEquals(tap+135,aim.getLong("encoderReadMs"));
                assertEquals(1,r.rows("ltf_snap_on_ack").size());
                assertTrue(r.rows("ltf_pan_start_sent").isEmpty());
            }
        }
    }

    @Test public void idleTapInsideMinimumRangeLogsAimWithoutStartingPanOrRide() {
        for(var rule:new LtfTapRules.Rule[]{M1,M2,M3,M4,M5}) {
            var fields=FmService.DEFAULTS.clone();
            fields[OPPOSITE_HS.tap]=rule.name();
            var r=run(1,OPPOSITE_HS,fields);
            r.fix(0,2,0);
            assertTrue(r.gps.insideMinimum());
            r.ltf.tick();
            r.tap(1);
            r.ltf.tick();
            r.ltf.tick();
            assertEquals(1,r.rows("ltf_tap_aim").size());
            assertTrue(r.gps.tapArmed(r.now));
            assertTrue(r.rows("ltf_takeoff").isEmpty());
            assertTrue(r.rows("ltf_pan_start_sent").isEmpty());
        }
    }

    @Test public void noHeldReadingForExpiredOrAlreadyOpenedTap() {
        var r=run(1,OPPOSITE_HS,FmService.DEFAULTS);
        r.tap(1); r.waitFor(5000); r.ltf.tick();
        assertFalse(r.gps.tapArmed(r.now));
        assertTrue(r.rows("ltf_tap_aim").isEmpty());
        r.fix(0,100,0); r.tap(2); r.fix(3,100,500);
        r.ltf.tick();
        assertEquals("speed",r.gps.windowSource());
        assertTrue(r.rows("ltf_tap_aim").isEmpty());
        r.tap(3); r.ltf.tick();
        assertTrue(r.rows("ltf_tap_aim").isEmpty());
    }

    @Test public void extremesAndRangeGateMirrorAcrossNorthWithoutLosingTheTurningFix() {
        for(int sign:new int[]{1,-1}) for(var rule:new LtfTapRules.Rule[]{M5,X}) {
            var tap=point(1,0,180);
            var p1=point(2,-sign,181);
            var p2=point(3,sign*.4,181);
            var p3=point(4,sign*.2,180);
            var test=path(rule,sign,true,tap);
            assertEquals(UPDATE_REFERENCE,test.evaluate(p1,tap,Double.NaN,1).action());
            assertEquals(WAIT,test.evaluate(p2,p1,Double.NaN,1).action());
            var step=test.evaluate(p3,p2,Double.NaN,1);
            assertEquals(p1,step.reference());
            assertEquals(TAKEOFF,step.action());
            assertEquals(TAKEOFF,path(rule,sign,false,tap).evaluate(point(3,sign,180),tap,75,1).action());
        }
    }

    @Test public void explicitXReferenceCanReverseTapDirectionWithoutChangingRideSide() {
        for(var pair:new LtfRulePair[]{SAME_GOTOF,SAME_HS,HOLD}) for(int side:new int[]{-1,1}) {
            var f=FmService.DEFAULTS.clone();
            f[pair.reference]=side==1?"CW":"ACW";
            var r=run(side,pair,f);
            r.fix(0,100,0); r.tap(1); r.fix(-side*1.2,100,800);
            assertEquals(1,r.gps.tapTakeoffs());
            assertEquals(-side,r.rows("ltf_takeoff").get(0).optInt("testSide"));
            assertEquals(side,r.gps.moveAim(r.selected,true).side());
        }
    }

    @Test public void aimChecksRetainCrossingDuringStopButNeverReplayCaptureOrExpiredFixes() {
        var f=FmService.DEFAULTS.clone();
        f[OPPOSITE_HS.tap]="M3";
        for(int scenario=0;scenario<4;scenario++) {
            var r=run(1,OPPOSITE_HS,f);
            r.fix(.5,100,0); r.tap(1);
            r.fix(-.4,100,500);
            r.fix(-1.4,100,500);
            assertEquals("S02",r.stages.stage());
            if(scenario==1) r.waitFor(2200);
            if(scenario==2) r.tap(2);
            if(scenario==3) r.fix(-4,100,500);
            r.ltf.tick();
            assertEquals(scenario==0?1:0,r.gps.tapTakeoffs());
            assertEquals(scenario==3?1:0,r.gps.speedTakeoffs());
            assertEquals(1,r.rows("ltf_snap_on_ack").size());
            if(scenario==0) {
                assertEquals(3,r.rows("ltf_takeoff").get(0).optInt("packet"));
                assertEquals(2,r.rows("ltf_tap_distance").size());
                assertEquals(3,r.rows("gpf_accepted").size());
            }
        }
    }

    @Test public void savedLineAlwaysRequiresClosureAndModeChangesSeedAFreshReference() {
        var f=FmService.DEFAULTS.clone();
        f[HOLD.tap]="S";
        var r=run(1,SAME_HS,f);
        r.fix(0,100,0); r.tap(2);
        r.selected=mode(1,HOLD);
        r.fix(1.5,99,1000);
        assertEquals(0,r.gps.tapTakeoffs());
        r.fix(3,100,1000);
        assertEquals("furthest from pivot",r.rows("ltf_tap_distance").get(0).optString("decision"));
        r.fix(4.5,99,1000);
        var e=r.rows("ltf_takeoff").get(0);
        assertEquals(1,e.optInt("tapPacket"));
        assertEquals(3,e.optInt("referencePacket"));
        assertTrue(e.optString("takeoffSettings").contains("S R2"));
    }
}
