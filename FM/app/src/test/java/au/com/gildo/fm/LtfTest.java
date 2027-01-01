package au.com.gildo.fm;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import org.junit.Test;

import static org.junit.Assert.*;

public class LtfTest {
    private static final int MID = 0x800000;
    private final GoTo.Point pivot = new GoTo.Point(-28, 153, 2);
    private final ArrayList<String> commands = new ArrayList<>();
    private final ArrayList<String> events = new ArrayList<>();
    private final java.util.Map<String,java.util.Map<String,Object>> last = new java.util.HashMap<>();
    private final GoTo.Trace trace = (event, fields) -> {
        events.add(event);
        var row=new java.util.HashMap<String,Object>();
        for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
        last.put(event,row);
        if (event.equals("ltf_pan_start_sent"))
            for (int i=0; i<fields.length; i+=2)
                if ("packet".equals(fields[i])) lastStartPacket=(long)fields[i+1];
    };
    private long now = 1000;
    private int sequence;
    private boolean loseSnapReply;
    private boolean loseStartReply, loseEncoderReply, loseStopCommand, routeOffline, reportsMoving;
    private Integer encoderOverride;
    private long lastStartPacket = -1;
    private final ReplayMount motors = new ReplayMount(() -> now, MID, MID);
    private final GoTo mount = new GoTo(new GoTo.Model() {
        public long time() { return now; }
        public String reply(String command, long at) throws IOException {
            if(command.equals("j2") && loseTiltRead) throw new IOException("No tilt encoder");
            if(routeOffline) throw new IOException("Wi-Fi route lost");
            commands.add(command);
            if(command.equals("O11") && loseSnapReply) {
                now+=GoTo.SNAP_REPLY_TIMEOUT_MS;
                throw new IOException("SNAP reply lost");
            }
            if(command.startsWith("O")) return "";
            if(command.equals("f1") && reportsMoving) return "011";
            if(command.equals("j1") && encoderOverride!=null) return GoTo.encode(encoderOverride);
            if (command.equals("j1") && loseEncoderReply) {
                loseEncoderReply = false;
                throw new IOException("encoder reply lost");
            }
            if (command.equals("K1") && loseStopCommand) {
                loseStopCommand = false;
                throw new IOException("Stop command lost");
            }
            String reply = motors.reply(command, at);
            if (command.equals("J1") && loseStartReply) {
                loseStartReply = false;
                throw new IOException("Start reply lost after motor moved");
            }
            return reply;
        }
    }, trace);
    private final Gpf gps = new Gpf(pivot, 0, 2000, 5, 50, 12, this::selectedSide, trace);
    private Gpf.AimOptions options = new Gpf.AimOptions(-1, true,2,0);
    private final Ltf ltf = new Ltf(mount, new GoTo.MountSetup(ReplayMount.CPR, ReplayMount.CPR, "", ""),
        new GoTo.Reference(pivot, 0, 0, MID, MID, 1, -1), gps, () -> true, () -> options, ReplayMount.PAN, new Ltf.Speeds(800,9,1.1), 60_000, 1.5, 1.5, null, 0.5);

    @Test public void tiltToleranceAppliesBeforeAndDuringRideWithoutBlockingPan() {
        for (boolean ride : new boolean[]{false,true}) {
            for (double tolerance : new double[]{0.25,0.5,1.0}) {
                var sent = new ArrayList<String>();
                var sim = new ReplayMount(() -> now,MID,MID);
                var motor = new GoTo(new GoTo.Model() {
                    public long time() { return now; }
                    public String reply(String command,long at) throws IOException {
                        sent.add(command); return sim.reply(command,at);
                    }
                },trace);
                var source = new Gpf(pivot,0,2000,5,50,12,()->-1,trace);
                // 720 encoder counts/revolution gives an exact 0.5 degree error on this fix.
                var controller = new Ltf(motor,new GoTo.MountSetup(ReplayMount.CPR,720,"",""),
                    new GoTo.Reference(pivot,0,0,MID,MID,1,-1),source,()->true,()->options,
                    ReplayMount.PAN,new Ltf.Speeds(800,9,1.1),60_000,1.5,1.5,1000,tolerance);
                for(double bearing : ride?new double[]{356.5,356}:new double[]{356}) {
                    now+=500;
                    var pos=Geo.destination(pivot,bearing,250);
                    source.observe(LoRaTelemetry.parse(String.format(Locale.ROOT,
                        "RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0",++sequence,now,pos.lat(),pos.lon())),now,null);
                }
                controller.tick();
                assertEquals(ride?"HS":"GOTOF",last.get("ltf_pan_start_sent").get("mode"));
                assertTrue(sent.contains("j2"));
                assertEquals(tolerance<0.5,sent.contains("J2"));
            }
        }
    }

    private boolean loseTiltRead;
    private Ltf trimController(LtfTiltAdjustment.Save save) {
        var c=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),60000,1.5,1.5,1000,.5);
        c.enableTiltAdjustment(new LtfTiltAdjustment(save,()->true));
        return c;
    }

    @Test public void optionalManualNudgesUseFreshRangeAndMeasuredTiltWithoutStoppingPan() {
        var heights=new ArrayList<Double>();
        var c=trimController((old,result)->heights.add(result.height()));
        fix(45,250);
        // Automatic tilt is inside its tolerance. The manual tap still commands the axis.
        c.tick();assertFalse(commands.contains("J2"));assertTrue(heights.isEmpty());
        c.nudgeTilt(1,now); c.tick();assertFalse(c.canNudgeTilt());assertTrue(heights.isEmpty());
        assertEquals(1,commands.stream().filter("J2"::equals).count());
        now+=500;fix(45,250);c.tick();assertTrue(c.canNudgeTilt());
        assertEquals(2+250*Math.tan(Math.toRadians(.1)),heights.get(0),.002);
        assertEquals(heights.get(0),gps.targetElevation(),0);
        assertEquals(1L,last.get("ltf_tilt_height_saved").get("tapPacket"));
        assertEquals(2L,last.get("ltf_tilt_height_saved").get("packet"));
        c.nudgeTilt(-1,now);c.tick();now+=500;fix(45,250);c.tick();
        assertEquals(2,heights.get(1),.002);assertEquals(1,commands.stream().filter("J1"::equals).count());
        assertFalse(commands.contains("K1"));
    }
    @Test public void staleGpsDuringTrimDoesNotChangeHeight() {
        var c=trimController((v,r)->fail("Unexpected save"));fix(45,250);
        c.nudgeTilt(1,now);c.tick();now+=2100;c.tick();
        assertEquals(0,gps.targetElevation(),0);
        assertTrue(c.tiltMessage().contains("not saved"));assertFalse(commands.contains("K1"));
    }
    @Test public void trimEncoderFailureDoesNotSaveOrStopPan() {
        var c=trimController((v,r)->fail("Unexpected save"));fix(45,250);
        c.nudgeTilt(1,now);c.tick();now+=550;loseTiltRead=true;c.tick();
        assertTrue(c.tiltMessage().contains("not saved"));assertEquals(0,gps.targetElevation(),0);
        assertFalse(commands.contains("K1"));
    }
    @Test public void trimStorageFailureKeepsHeightAndReleasesControls() {
        var c=trimController((v,r)->{throw new IOException("Disk unavailable");});fix(45,250);
        c.nudgeTilt(-1,now);c.tick();now+=600;c.tick();
        assertEquals(0,gps.targetElevation(),0);assertTrue(c.tiltMessage().contains("Disk unavailable"));assertTrue(c.canNudgeTilt());
    }
    @Test public void panContinuesAndNoAutomaticTiltRevertsWhileSettingsWriteIsPending() {
        var queue=new ArrayList<Runnable>();
        var c=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),60000,1.5,1.5,1000,.5);
        c.enableTiltAdjustment(new LtfTiltAdjustment((old,h)->{},()->true,()->{},queue::add));
        fix(60,250); c.nudgeTilt(1,now);c.tick();now+=500;fix(60,250);c.tick();
        assertEquals(1,queue.size());assertFalse(c.canNudgeTilt());assertEquals(0,gps.targetElevation(),0);
        var samples=java.util.Collections.frequency(commands,"j1");
        now+=650;fix(60,250);c.tick();
        assertTrue(java.util.Collections.frequency(commands,"j1")>samples);
        assertEquals(1,java.util.Collections.frequency(commands,"J2"));
        queue.remove(0).run();c.tick();
        assertTrue(c.canNudgeTilt());assertTrue(gps.targetElevation()>2);
    }

    @Test public void simulatedOrDisabledTiltCannotNudge() {
        var c=new LtfTiltAdjustment((v,r)->fail("Unexpected save"),()->false);
        c.request(1,now,gps);assertFalse(c.available());assertFalse(ltf.canNudgeTilt());
        assertEquals("",c.message());
    }

    private int selectedSide() { return options.side(); }

    private Ltf liveControls(LtfLeadControls c) {
        return new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,c,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),60_000,1.5,1.5,null,0.5);
    }

    @Test public void rapidEditsDuringGotoAreAllLoggedAndLastIsAppliedFromOriginalReference() {
        var c=new LtfLeadControls(-1,15,now);
        var l=liveControls(c);
        fix(0,100); l.tick();
        assertEquals(-15.0,last.get("ltf_pan_start_sent").get("signedLeadM"));
        for(int i=1;i<=3;i++) c.edit("decrease",now+i,l.freshPacket(now+i));
        now+=500;fix(.2,100);l.tick();
        assertEquals(15.0,l.activeOptions().appliedM(),0);
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        assertFalse(commands.contains("K1"));
        var rows=new ArrayList<java.util.Map<String,Object>>();
        c.drain((e,fields)->{trace.event(e,fields);rows.add(last.get(e));});
        assertEquals(3,rows.size());
        for(int i=0;i<3;i++){
            var r=rows.get(i); assertEquals((long)i+1,r.get("changeElapsedMs"));
            assertEquals((long)i+1,r.get("selectionId"));assertEquals(1L,r.get("packet"));
            assertEquals(15.0-i,r.get("previousLeadM"));assertEquals(14.0-i,r.get("selectedLeadM"));
            assertEquals(true,r.get("pending"));assertEquals(-15.0,r.get("activeSignedLeadM"));
        }
        now+=4_000;fix(.2,100);l.tick();l.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        var ack=last.get("ltf_pan_start_ack");
        assertEquals(1L,ack.get("aimSourcePacket"));assertEquals(3L,ack.get("decisionPacket"));
        assertEquals(3L,ack.get("selectionId"));assertEquals(-12.0,ack.get("signedLeadM"));
        assertEquals(1L,last.get("gotof_reference").get("aimSourcePacket"));
        assertEquals(15,new LtfLeadControls(-1,15,now).get().leadM(),0);
    }

    @Test public void idleEditReaimsWithoutNewFixButExpiredFixCannotStart() {
        var c=new LtfLeadControls(-1,2,now);var l=liveControls(c);
        fix(0,100);l.tick();now+=1000;l.tick(); // Finished.
        c.edit("increase",now,l.freshPacket(now));l.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        assertEquals(-3.0,last.get("ltf_pan_start_ack").get("signedLeadM"));
        now+=4000;l.tick();
        c.edit("disable",now,l.freshPacket(now));l.tick();
        assertNull(l.freshPacket(now));assertEquals(2,commands.stream().filter("J1"::equals).count());
        fix(.3,100);l.tick();assertEquals(0.0,Math.abs((double)last.get("ltf_pan_start_ack").get("signedLeadM")),0.0);
        assertEquals(1L,last.get("ltf_pan_start_ack").get("aimSourcePacket"));
        now+=1200;l.tick();c.edit("increase",now,l.freshPacket(now));l.tick(); // Adjust remembered value while off.
        assertEquals(3,commands.stream().filter("J1"::equals).count());
        c.edit("enable",now,l.freshPacket(now));l.tick();
        assertEquals(-4.0,last.get("ltf_pan_start_ack").get("signedLeadM"));
    }

    @Test public void hsUsesLatchedLeadOnEveryFixUntilNextStart() {
        var c=new LtfLeadControls(-1,2,now);var l=liveControls(c);
        fix(0,100);now+=500;fix(356.5,100);l.tick();
        c.edit("increase",now,l.freshPacket(now));now+=100;fix(356.4,100);l.tick();
        assertEquals(-2.0,last.get("ltf_pan_sample").get("signedLeadM"));
        assertFalse(commands.contains("K1"));assertEquals(1,commands.stream().filter("J1"::equals).count());
        encoderOverride=MID-ReplayMount.CPR/60;now+=100;l.tick();l.tick();
        now+=500;fix(354,100);l.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        assertEquals("HS",last.get("ltf_pan_start_ack").get("mode"));
        assertEquals(-3.0,last.get("ltf_pan_start_ack").get("signedLeadM"));
    }

    private Ltf shortWindow(LtfLeadControls c) {
        return new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,c,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),2000,1.5,1.5,null,0.5);
    }

    @Test public void noWaveLeadUsesRawFixForStartAndCrossingThenRestoresLatestSelection() {
        var c=new LtfLeadControls(-1,15,true,false,now); var l=shortWindow(c);
        fix(0,100); now+=500; fix(356.5,100); l.tick();
        var start=last.get("ltf_pan_start_sent");
        assertEquals("HS",start.get("mode")); assertEquals(false,start.get("useLead"));
        assertEquals(true,start.get("selectedUseLead")); assertEquals(0.0,(double)start.get("signedLeadM"),0);
        assertEquals(gps.fresh(now).raw().lat(),(double)start.get("aimLatitude"),0);
        assertEquals(gps.fresh(now).raw().lon(),(double)start.get("aimLongitude"),0);
        c.edit("increase",now,2L);c.drain(trace);
        assertEquals(0.0,(double)last.get("ltf_lead_change").get("activeSignedLeadM"),0);
        now+=100; fix(356.4,100); l.tick();
        assertFalse(commands.contains("K1"));
        var sample=last.get("ltf_pan_sample");
        assertEquals(sample.get("surferBearingDeg"),sample.get("aimBearingDeg"));
        encoderOverride=MID-ReplayMount.CPR/90; now+=100; l.tick();
        assertEquals("HS target crossed",last.get("ltf_pan_stop_decision").get("reason"));
        assertEquals(1,commands.stream().filter("K1"::equals).count());
        l.tick(); now+=2100;fix(356.4,100);l.tick();
        var post=last.get("ltf_pan_start_sent");
        assertEquals("GOTOF",post.get("mode")); assertEquals(-16.0,post.get("signedLeadM"));
        assertEquals(16,c.get().leadM(),0); assertTrue(c.get().useLead());
    }

    @Test public void disablingRideLeadDuringHsWaitsForNextStart() { switchDuringHs(true); }
    @Test public void enablingRideLeadDuringHsWaitsForNextStart() { switchDuringHs(false); }
    private void switchDuringHs(boolean initial) {
        var c=new LtfLeadControls(-1,2,true,initial,now);
        var l=shortWindow(c);
        fix(0,100); now+=500;fix(356.5,100);l.tick();
        double original=initial?-2.0:0.0, next=initial?0.0:-2.0;
        assertEquals(original,(double)last.get("ltf_pan_start_sent").get("signedLeadM"),0);
        c.edit(initial?"disable after takeoff":"enable after takeoff",now,l.freshPacket(now));c.drain(trace);
        assertEquals(true,last.get("ltf_lead_change").get("pending"));
        assertEquals(2L,last.get("ltf_lead_change").get("packet"));
        now+=100;fix(356.4,100);l.tick();
        assertFalse(commands.contains("K1"));assertEquals(1,commands.stream().filter("J1"::equals).count());
        assertEquals(original,gps.signedLead(l.activeOptions()),0);
        encoderOverride=MID-ReplayMount.CPR/60; now+=100;l.tick(); // naturally crosses the original target
        assertEquals("HS target crossed",last.get("ltf_pan_stop_decision").get("reason"));
        l.tick(); now+=800;fix(352,100);l.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        assertEquals(next,(double)last.get("ltf_pan_start_sent").get("signedLeadM"),0);
    }

    @Test public void liveRideLeadEditOutsideRideDoesNotMoveGotoOrResnapshotReference() {
        var c=new LtfLeadControls(-1,2,now);
        var l=shortWindow(c);
        fix(10,100);l.tick();var first=l.activeOptions();assertNotNull(first);
        c.edit("disable after takeoff",now,l.freshPacket(now));
        now+=100;fix(10,100);l.tick();
        assertSame(first,l.activeOptions());assertFalse(commands.contains("K1"));
        now+=4000;fix(10,100);l.tick();l.tick();
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        c.edit("enable after takeoff",now,l.freshPacket(now));l.tick();
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        now+=500;fix(12,100);l.tick();
        assertEquals("GOTOF",last.get("ltf_pan_start_sent").get("mode"));
        assertEquals(-2.0,(double)last.get("ltf_pan_start_sent").get("signedLeadM"),0);
    }

    @Test public void noWaveLeadDoesNotInterruptMatchingGotoOrReverseWhenAhead() {
        var c=new LtfLeadControls(-1,15,true,false,now); var l=shortWindow(c);
        fix(4,100);l.tick(); // GOTOF snapshots about 4.6 degrees ACW of the initial heading.
        assertEquals(-15.0,last.get("ltf_pan_start_sent").get("signedLeadM"));
        now+=500;fix(0.5,100);l.tick();
        assertFalse(commands.contains("K1")); assertEquals(1,commands.stream().filter("J1"::equals).count());
        now+=1300;l.tick();l.tick(); // GOTOF has completed its 4.6 degree move at 3 degrees/s.
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        assertEquals("Target behind selected HS direction",last.get("ltf_pan_idle").get("reason"));
    }

    @Test public void bothPhaseSwitchesOffKeepLeadAtZero() {
        var c=new LtfLeadControls(-1,15,false,false,now);var l=shortWindow(c);
        fix(358,100);l.tick();assertEquals(0.0,l.activeOptions().appliedM(),0);
        now+=500;fix(354.5,100);l.tick();
        for(int i=0;i<8;i++){now+=150;fix(354.5,100);l.tick();}
        assertEquals("HS",last.get("ltf_pan_start_sent").get("mode"));
        assertEquals(0.0,(double)last.get("ltf_pan_start_sent").get("signedLeadM"),0);
    }

    private Ltf cooldownController() {
        options=new Gpf.AimOptions(-1,false,10,0);
        return new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),60000,1.5,1.5,null,.5,2000);
    }

    private void firstGotoAndStandstill(Ltf c) {
        fix(3,100);c.tick();
        assertEquals(1,lastStartPacket);
        now+=1200;fix(3,100);c.tick();
        assertTrue(events.contains("gotof_finished"));
        assertEquals(now,last.get("gotof_cooldown_start").get("confirmedAtMs"));
    }

    @Test public void cooldownUsesLatestFreshFixAtDeadlineAndDoesNotSaveHeldTargets() {
        Ltf c=cooldownController();firstGotoAndStandstill(c);
        now+=800;fix(5,100);c.tick();c.tick();
        assertEquals(1,events.stream().filter("ltf_pan_idle"::equals).count());
        assertEquals(1200L,last.get("ltf_pan_idle").get("cooldownRemainingMs"));
        now+=1199;fix(7,100);c.tick();assertEquals(1,lastStartPacket);
        now++;c.tick(); // Existing fresh fix can be used on expiry.
        assertEquals(4,lastStartPacket);
        assertEquals(4L,last.get("ltf_pan_start_sent").get("aimSourcePacket"));
        assertEquals(2000L,last.get("gotof_cooldown_expired").get("elapsedSinceStopMs"));
    }

    @Test public void returnInsideReferenceDuringCooldownProducesNoQueuedStart() {
        Ltf c=cooldownController();firstGotoAndStandstill(c);
        now+=600;fix(5,100);c.tick();
        now+=1300;fix(3.1,100);c.tick();
        now+=100;c.tick();assertEquals(1,lastStartPacket);
        assertEquals("Inside GPS reference tolerance",last.get("ltf_pan_idle").get("reason"));
        assertEquals(1L,last.get("gotof_reference").get("referencePacket"));
    }

    @Test public void waveDuringCooldownStartsHsOnDetectingFixAndHsStopDoesNotArmTimer() {
        Ltf c=cooldownController();firstGotoAndStandstill(c);
        now+=500;fix(0,100);c.tick(); // Fast ACW with the target ahead of the stopped pan.
        now+=500;fix(357,100);c.tick();
        assertEquals("HS",last.get("ltf_pan_start_sent").get("mode"));
        assertEquals(3L,last.get("ltf_pan_start_sent").get("packet"));
        now+=2500;c.tick();c.tick();
        assertEquals(1,events.stream().filter("gotof_cooldown_start"::equals).count());
    }

    @Test public void cooldownDoesNotUseExpiredGpsAndInterruptedGotoArmsOnlyAtStandstill() {
        Ltf c=cooldownController();fix(6,100);c.tick();
        now+=160;routeOffline=true;c.tick();
        assertFalse(events.contains("gotof_cooldown_start"));
        routeOffline=false;now+=600;c.tick(); // Stop retry, or motor may already be stopped.
        now+=600;c.tick();assertTrue(events.contains("gotof_cooldown_start"));
        now+=2500;c.tick();assertEquals(1,lastStartPacket);
        fix(7,100);c.tick();assertEquals(2,lastStartPacket);
    }

    @Test public void speedCanOpenRideDuringArmedWaitWithNormalFirstSpeed() {
        var shutter=new LtfSnapShutter(mount,new LtfBurstPolicy(8,6000,6000,0,1.5,2000),s->{});
        ltf.enableSnap(shutter,()->{});
        ltf.setKickoffMs(3000);
        fix(25,200);
        shutter.fix(now,gps.fresh(now),10,5,false,trace);
        shutter.pressIfDue();
        assertTrue(commands.contains("O11"));
        assertEquals(new Ltf.HsCounts(0,0,0),ltf.hsCounts());
        gps.tapTakeoff(now,"DOUBLE_TAP");
        now+=500; fix(24,200); // Qualifying speed after the tap, before motor Start.
        ltf.tick();
        var start=last.get("ltf_pan_start_sent");
        assertEquals("speed",start.get("takeoffSource"));
        assertEquals(800.0,(double)start.get("hsSidereal"),0);
        assertEquals(new Ltf.HsCounts(0,1,1),ltf.hsCounts());
    }

    @Test public void stoppedHeadingUsesThePostStopCountAndOnlyOneRead() {
        gps.configureRules(LtfRulePair.read(FmService.DEFAULTS));
        fix(340,100); ltf.tick();
        assertEquals("GOTOF",last.get("ltf_pan_start_sent").get("mode"));
        now+=200;
        long tap=now;
        gps.tapTakeoff(tap,"SINGLE_TAP");
        commands.clear();
        ltf.tick();
        assertTrue(commands.contains("K1"));
        reportsMoving=true;
        now+=100; ltf.tick();
        assertFalse(commands.contains("j1"));
        assertFalse(last.containsKey("ltf_tap_aim"));
        reportsMoving=false;
        encoderOverride=MID-ReplayMount.CPR/4;
        now+=150; ltf.tick();
        assertTrue(events.indexOf("ltf_pan_stopped")<events.indexOf("ltf_tap_aim"));
        var aim=last.get("ltf_tap_aim");
        assertEquals(tap,aim.get("tapReceivedMs"));
        assertEquals(now,aim.get("encoderReadMs"));
        assertEquals(encoderOverride,aim.get("encoderCount"));
        assertEquals(270.0,(double)aim.get("headingDeg"),0);
        now+=1800; ltf.tick();
        assertEquals(1,java.util.Collections.frequency(commands,"j1"));
        assertFalse(commands.contains("J1"));
    }

    @Test public void missingOptionalAimDoesNotBlockM5OrTouchTheShutter() {
        options=new Gpf.AimOptions(1,true,4,0,false,Gpf.RidePan.HS_OPPOSITE,false);
        gps.configureRules(LtfRulePair.read(FmService.DEFAULTS));
        var policy=new LtfBurstPolicy(-1,6000,6000,0,1.5,2000);
        var snap=new LtfSnapShutter(mount,policy,owner->{});
        ltf.enableSnap(snap,()->{});
        fix(0,100);
        gps.tapTakeoff(now,"SINGLE_TAP");
        snap.queuePhoneTap(now);
        loseEncoderReply=true;
        ltf.tick(); ltf.tick();
        assertEquals(java.util.List.of("O11","f1","j1"),commands);
        assertTrue(last.containsKey("ltf_tap_aim_unavailable"));
        assertFalse(last.containsKey("ltf_tap_aim"));
        assertFalse(last.containsKey("ltf_pan_failure"));
        now+=1000; fix(359,100);
        assertEquals(1,gps.tapTakeoffs());
        assertEquals(1L,last.get("ltf_takeoff").get("referencePacket"));
        ltf.tick();
        assertEquals("HS",last.get("ltf_pan_start_sent").get("mode"));
        assertEquals(1,java.util.Collections.frequency(commands,"O11"));
        assertFalse(commands.contains("O10"));
    }

    @Test public void tapStopsMatchingGotoEvenWhenDistanceQualifiesInSamePoll() {
        ltf.setKickoffMs(3000);
        fix(340,100); ltf.tick();
        assertEquals("GOTOF",last.get("ltf_pan_start_sent").get("mode"));
        gps.tapTakeoff(now,"SINGLE_TAP");
        now+=1000; fix(339.3,99.9); // ACW takeoff confirmed before the next motor poll.
        ltf.tick();
        assertTrue(commands.contains("K1"));
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        now+=200; ltf.tick(); ltf.tick();
        assertEquals("HS",last.get("ltf_pan_start_sent").get("mode"));
        assertEquals("SINGLE_TAP",last.get("ltf_pan_start_sent").get("takeoffSource"));
    }

    @Test public void outwardStepsMoveReferenceAndInwardSidewaysStepsAccumulate() {
        gps.configureTap(5000,1.5,12);
        fix(10,100); gps.tapTakeoff(now,"DOUBLE_TAP");
        now+=500; fix(10.5,100.1); now+=500; fix(11,100.2);
        now+=500; fix(10.5,100); ltf.tick();
        assertTrue(gps.tapArmed(now)); assertFalse(commands.contains("J1"));
        now+=500; fix(10.1,99.9); ltf.setKickoffMs(3000); ltf.tick();
        assertEquals(3L,last.get("ltf_takeoff").get("referencePacket"));
        assertEquals("DOUBLE_TAP",last.get("ltf_pan_start_sent").get("takeoffSource"));
    }

    @Test public void onlyNewMaximumPivotRangeReplacesReferenceForEitherRideDirection() {
        for(int side : new int[]{1,-1}) {
            gps.reset();
            options=new Gpf.AimOptions(side,false,0,0);
            fix(0,100);
            gps.tapTakeoff(now,"DOUBLE_TAP");
            now+=1000; fix(side*0.7,100.1); // Crosses 1 m sideways while paddling out.
            assertEquals("furthest from pivot",last.get("ltf_tap_distance").get("decision"));
            long reference=sequence,referenceTime=now;
            now+=1000; fix(side*1.4,100.1); // Equal range, also beyond 1 m sideways.
            assertEquals("wait",last.get("ltf_tap_distance").get("decision"));
            now+=1000; fix(side*1.5,99.9);
            var takeoff=last.get("ltf_takeoff");
            assertEquals("takeoff",last.get("ltf_tap_distance").get("decision"));
            assertEquals((long)sequence,takeoff.get("packet"));
            assertEquals(reference,takeoff.get("referencePacket"));
            assertEquals(referenceTime,takeoff.get("referenceReceivedMs"));
            assertEquals(1.39,(double)takeoff.get("sidewaysM"),.02);
        }
    }

    @Test public void laterTapCannotSwitchASpeedOpenedWindowOrCountAFailedStart() {
        fix(30,100); now+=500; fix(28,100);
        gps.tapTakeoff(now,"SINGLE_TAP");
        ltf.setKickoffMs(3000); loseStartReply=true; ltf.tick();
        assertEquals("speed",last.get("ltf_pan_start_sent").get("takeoffSource"));
        assertEquals(800.0,last.get("ltf_pan_start_sent").get("hsSidereal"));
        assertEquals(new Ltf.HsCounts(0,1,0),ltf.hsCounts());
        now+=150; ltf.tick();
        now+=500; fix(26,100); ltf.tick();
        assertEquals(new Ltf.HsCounts(0,1,1),ltf.hsCounts());
    }

    @Test public void allTenBranchesUseTheirOwnDirectionAndEachPhaseLead() {
        var ids=new java.util.HashSet<String>();
        for(int side:new int[]{1,-1}) for(var pan:Gpf.RidePan.values())
            for(boolean opposite:pan==Gpf.RidePan.GOTOF?new boolean[]{false,true}:new boolean[]{false})
                for(boolean before:new boolean[]{false,true}) for(boolean after:new boolean[]{false,true}) {
                    var o=new Gpf.AimOptions(side,before,15,0,after,pan,opposite);
                    int during=(pan==Gpf.RidePan.HS_OPPOSITE || opposite)?-side:side;
                    ids.add(o.branch());
                    assertEquals(before?15*side:0,gps.signedLead(o.forMove(false)),0);
                    assertEquals(after && pan!=Gpf.RidePan.HOLD?15*during:0,gps.signedLead(o.forMove(true)),0);
                    assertEquals(during,o.rideSide());
                }
        for(int i=1;i<=10;i++) assertTrue(ids.contains(String.format(Locale.ROOT,"S05-%02d",i)));
    }

    @Test public void oppositeHsUsesBeforeDirectionToOpenAndRideDirectionToRenew() {
        options=new Gpf.AimOptions(1,false,15,1,true,Gpf.RidePan.HS_OPPOSITE,false);
        ltf.setKickoffMs(3000);
        fix(20,100); now+=500; fix(22,100); ltf.tick();
        var sent=last.get("ltf_pan_start_sent");
        assertEquals("S05-03",sent.get("branch"));
        assertEquals(-1,sent.get("rideSide"));
        assertEquals(-15.0,sent.get("signedLeadM"));
        assertEquals(800.0,sent.get("hsSidereal"));
        long open=gps.rideUntil();
        now+=500; fix(24,100);
        assertEquals(open,gps.rideUntil());
        now+=500; fix(22,100);
        assertEquals(open+1000,gps.rideUntil());
        assertEquals(new Ltf.Dashboard(0,0,1,1),ltf.dashboard());
    }

    @Test public void holdCapturesTakeoffWithoutPanAndReturnsToNormalGotoAtExpiry() {
        options=new Gpf.AimOptions(1,true,15,1,true,Gpf.RidePan.HOLD,false);
        fix(10,100); gps.tapTakeoff(now,"SINGLE_TAP");
        now+=1000; fix(10.8,99.8); ltf.tick();
        assertEquals(new Ltf.Dashboard(1,1,0,0),ltf.dashboard());
        assertFalse(commands.contains("J1"));
        now=gps.rideUntil(); fix(10.8,99.8); ltf.tick();
        assertEquals("S01",last.get("ltf_pan_start_ack").get("branch"));
        assertEquals(15.0,last.get("ltf_pan_start_sent").get("signedLeadM"));
    }

    @Test public void firstRideGotoBypassesCooldownOnceThenWaitsAfterNextStop() {
        var c=cooldownController();
        options=new Gpf.AimOptions(1,false,12,0,true,Gpf.RidePan.GOTOF,true);
        firstGotoAndStandstill(c);
        now+=500; fix(5,100); c.tick();
        var sent=last.get("ltf_pan_start_sent");
        assertEquals("S05-09",sent.get("branch"));
        assertEquals("GOTOF",sent.get("mode"));
        assertEquals(-12.0,sent.get("signedLeadM"));
        assertEquals(1500L,last.get("ltf_first_ride_gotof").get("cooldownRemainingMs"));
        now+=2500; fix(5,100); c.tick();
        now+=500; fix(3,100); c.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        assertEquals(1,events.stream().filter("ltf_first_ride_gotof"::equals).count());
        assertEquals(new Ltf.Dashboard(0,0,1,0),c.dashboard());
    }

    @Test public void liveChangeFromHsToOppositeHsWaitsForStandstillAndKeepsWindow() {
        options=new Gpf.AimOptions(-1,false,0,0,false,Gpf.RidePan.HS_SAME,false);
        ltf.setKickoffMs(3000);
        fix(10,100); now+=500; fix(8,100); ltf.tick();
        assertEquals("S05-02",last.get("ltf_pan_start_ack").get("branch"));
        long until=gps.rideUntil();
        options=new Gpf.AimOptions(-1,false,0,1,false,Gpf.RidePan.HS_OPPOSITE,false);
        ltf.tick();
        assertTrue(commands.contains("K1"));
        reportsMoving=true; now+=150; ltf.tick();
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        reportsMoving=false; ltf.tick(); ltf.tick();
        assertEquals("S05-04",last.get("ltf_pan_start_ack").get("branch"));
        assertEquals(1,events.stream().filter("ltf_hs_kickoff_started"::equals).count());
        assertEquals(until,gps.rideUntil());
    }

    @Test public void alreadyFramedAtTakeoffConsumesOnlyCooldownBypass() {
        var c=cooldownController();
        options=new Gpf.AimOptions(1,false,0,0,false,Gpf.RidePan.GOTOF,false);
        firstGotoAndStandstill(c);
        gps.tapTakeoff(now,"SINGLE_TAP");
        now+=1000; fix(3.65,99.9); c.tick();
        assertEquals("already framed",last.get("ltf_first_ride_gotof").get("decision"));
        now+=300; fix(5,100); c.tick();
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        assertEquals(1,events.stream().filter("ltf_first_ride_gotof"::equals).count());
    }

    private final ArrayList<String> simSettings=new ArrayList<>();
    private LtfSimulation simulation(Ltf controller,long duration) {
        var stages=new LtfStages(new LtfStages.Config(0,4,2000,30000),now,trace,()->options,()->{});
        gps.liveStages(stages);
        stages.start();
        var s=new LtfSimulation(pivot,5,trace,50,duration,new Ltf.Speeds(800,9,1.1),
            (index,value)->simSettings.add(index+"="+value),()->{});
        controller.simulation(s);
        s.request(LtfSimulation.Action.ENABLE,0);
        controller.tick();
        return s;
    }

    @Test public void homeNeedsFreshInRangeGpsAndCumulativeMovesUseFixedAxes() {
        var s=simulation(ltf,300000);
        assertFalse(s.active());
        fix(15,150);
        now+=2001;
        s.request(LtfSimulation.Action.ENABLE,0); ltf.tick();
        assertFalse(s.active());
        fix(15,150);
        s.request(LtfSimulation.Action.ENABLE,0); ltf.tick();
        assertTrue(s.active());
        long end=s.until();
        assertEquals(0,gps.moveAim(options,false).appliedM(),0);
        for(int i=1;i<=2;i++) {
            now+=100;
            s.request(LtfSimulation.Action.ACW,50); ltf.tick();
            var p=s.target().raw();
            assertEquals(Math.hypot(150,50*i),Geo.distance(pivot.lat(),pivot.lon(),p.lat(),p.lon()),.001);
            assertEquals(-Math.toDegrees(Math.atan2(50*i,150)),Geo.delta(Geo.bearing(pivot.lat(),pivot.lon(),p.lat(),p.lon()),15),.001);
        }
        s.request(LtfSimulation.Action.CW,50); ltf.tick();
        assertEquals(-50,s.state().last().cw(),0);
        s.request(LtfSimulation.Action.HOME,0); ltf.tick();
        assertEquals(5,s.state().path().size());
        assertEquals(150,s.state().last().range(),.001);
        s.request(LtfSimulation.Action.IN,148); ltf.tick();
        assertEquals(5,s.state().path().size());
        s.request(LtfSimulation.Action.OUT,50); ltf.tick();
        s.request(LtfSimulation.Action.OUT,50); ltf.tick();
        assertEquals(250,s.state().last().range(),.001);
        assertEquals(end,s.until());
        now=end;
        assertNull(ltf.tick());
        assertFalse(s.active());
        assertTrue(s.state().path().isEmpty());
        assertEquals(2,gps.moveAim(options,false).appliedM(),0);
    }

    @Test public void backgroundSpeedCannotTriggerCaptureAndTapResumesAtLatestRealPosition() {
        fix(0,150);
        var s=simulation(ltf,300000);
        gps.observePhotos((f,v)->fail("Unexpected photo fix during simulation"));
        now+=1000; fix(0,158); ltf.tick();
        assertEquals(-1,gps.rideUntil());
        assertEquals(150,s.state().home(),.001);
        assertEquals(2,gps.fresh(now).packet());
        assertTrue(gps.trackingFix(now).packet()<0);
        gps.tapTakeoff(now,"SINGLE_TAP"); ltf.tick();
        assertFalse(s.active());
        assertTrue(gps.tapArmed(now));
        assertEquals("S02",gps.trackingStage());
        assertSame(gps.fresh(now),gps.trackingFix(now));
    }

    @Test public void rangeTestRetimesInPlaceAndStopsAtOriginalDeadlineThenHolds() {
        fix(0,200);
        var s=simulation(ltf,300000);
        assertFalse(commands.contains("J1"));
        now+=200;
        s.request(LtfSimulation.Action.HS,1); ltf.tick();
        assertTrue(commands.contains("G130"));
        var start=last.get("ltf_sim_hs_start");
        assertEquals(189,(double)start.get("hsSidereal"),.6);
        assertEquals(now+2000,start.get("stopMs"));
        now+=950;
        s.multiplier(1.5);
        ltf.tick();
        assertEquals(257,(double)last.get("ltf_sim_hs_rate").get("hsSidereal"),.6);
        assertEquals(2,commands.stream().filter(c->c.startsWith("I1")).count());
        assertEquals(FmService.LTF_RESTART_MULT+"=1.5",simSettings.get(0));
        now+=1049; ltf.tick();
        assertFalse(commands.contains("K1"));
        now++; ltf.tick();
        assertTrue(commands.contains("K1"));
        now+=200; ltf.tick(); ltf.tick();
        assertEquals("Holding heading",s.state().pan());
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        assertEquals(0,ltf.dashboard().confirmedHs());
        assertEquals(-1,gps.rideUntil());
        s.request(LtfSimulation.Action.HOME,0); ltf.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
    }

    @Test public void realTapHsAfterExitUsesTheNewMultiplier() {
        fix(0,200);
        var s=simulation(ltf,300000);
        s.multiplier(1.5);
        now+=300;
        gps.tapTakeoff(now,"SINGLE_TAP");
        ltf.tick();
        now+=1000;
        fix(-.5,199);
        ltf.tick();
        assertTrue(ltf.waveWindowOpen());
        var row=last.get("ltf_pan_start_sent");
        assertEquals("HS",row.get("mode"));
        assertEquals(1.5,(double)row.get("appliedMultiplier"),0);
        assertEquals(AimAtSurfer.siderealForRange(199)*1.5,(double)row.get("hsSidereal"),.001);
        assertEquals(1,ltf.hsCounts().tapStarts());
    }

    @Test public void heltecTapWinsOverQueuedEnableAndStopsAnActiveTest() {
        var s=simulation(ltf,300000);
        assertFalse(s.active());
        fix(0,150);
        s.request(LtfSimulation.Action.ENABLE,0);
        gps.tapTakeoff(now,"SINGLE_TAP");
        ltf.tick();
        assertFalse(s.active());
        assertTrue(gps.tapArmed(now));
        now+=5500;
        fix(0,150);
        s.request(LtfSimulation.Action.ENABLE,0);
        ltf.tick();
        s.request(LtfSimulation.Action.HS,1);
        ltf.tick();
        assertTrue(commands.contains("J1"));
        now+=100;
        gps.tapTakeoff(now,"DOUBLE_TAP");
        ltf.tick();
        assertFalse(s.active());
        assertTrue(commands.contains("K1"));
        assertEquals("S02",gps.trackingStage());
        assertSame(gps.fresh(now),gps.trackingFix(now));
    }

    @Test public void expiryInterruptsHsBeforeTwoSeconds() {
        fix(0,150);
        var s=simulation(ltf,1000);
        s.request(LtfSimulation.Action.HS,1); ltf.tick();
        now+=1000;
        ltf.tick();
        assertFalse(s.active());
        assertTrue(commands.contains("K1"));
        assertEquals("timer expired",last.get("ltf_sim_exit").get("reason"));
    }

    @Test public void manualExitStopsHsAndRestoresFreshRealFix() {
        fix(0,150);
        var s=simulation(ltf,300000);
        s.request(LtfSimulation.Action.HS,-1); ltf.tick();
        assertTrue(commands.contains("G131"));
        now+=400; fix(0,150);
        s.request(LtfSimulation.Action.EXIT,0);
        assertSame(gps.fresh(now),ltf.tick());
        assertTrue(commands.contains("K1"));
        assertEquals("S01",gps.trackingStage());
        assertFalse(s.active());
    }

    @Test public void lostSimulationHsStartReplyRequiresStop() {
        fix(0,150);
        var s=simulation(ltf,300000);
        loseStartReply=true;
        s.request(LtfSimulation.Action.HS,1); ltf.tick();
        assertTrue(commands.contains("K1"));
        now+=200; ltf.tick(); ltf.tick();
        assertEquals(1,commands.stream().filter("J1"::equals).count());
    }

    @Test public void tiltUsesMeasuredEncoderWithSimulatedDistanceAndRetainsHeight() {
        var c=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(800,9,1.1),60000,1.5,1.5,100,1);
        var saved=new ArrayList<TargetElevationCheck.Confirmation>();
        c.enableTiltAdjustment(new LtfTiltAdjustment((previous,result)->saved.add(result),()->true));
        fix(0,150);
        var s=simulation(c,300000);
        now+=3000;
        s.request(LtfSimulation.Action.OUT,50); c.tick();
        s.request(LtfSimulation.Action.TILT,.2); c.tick();
        now+=1000; c.tick();
        assertTrue(saved.isEmpty());
        assertTrue(c.pendingTilt());
        assertEquals(0,gps.targetElevation(),0);
        assertTrue(c.tiltMessage().contains("Unsaved"));
        s.request(LtfSimulation.Action.APPLY_TILT,0); c.tick();
        assertEquals(1,commands.stream().filter("J2"::equals).count());
        assertFalse(c.pendingTilt());
        assertEquals(1,saved.size());
        assertEquals(200,(double)last.get("ltf_tilt_height_saved").get("rangeM"),.001);
        assertEquals(2+200*Math.tan(Math.toRadians(.2)),gps.targetElevation(),.002);
        s.request(LtfSimulation.Action.EXIT,0); c.tick();
        assertEquals(saved.get(0).height(),gps.targetElevation(),0);
    }

    private void previewStep(Ltf c,LtfSimulation s,double degrees) {
        s.request(LtfSimulation.Action.TILT,degrees);
        c.tick();
        assertFalse(c.canNudgeTilt());
        now+=800;
        c.tick();
        assertTrue(c.pendingTilt());
        assertTrue(c.canNudgeTilt());
    }

    @Test public void cancelRestoresOriginalEncoderAfterMultipleStepsWithoutSaving() throws Exception {
        var c=trimController((before,after)->fail("Only Apply may save"));
        fix(0,250);
        var s=simulation(c,300000);
        int initial=mount.readEncoder(2).count();
        previewStep(c,s,.2);
        previewStep(c,s,.2);
        previewStep(c,s,-.1);
        int preview=mount.readEncoder(2).count();
        assertTrue(preview<initial);
        now+=3000; c.tick();
        assertEquals(preview,mount.readEncoder(2).count());
        s.request(LtfSimulation.Action.OUT,50); c.tick();
        assertEquals(250,s.state().last().range(),.001);
        s.request(LtfSimulation.Action.CANCEL_TILT,0); c.tick();
        assertTrue(c.pendingTilt());
        now+=1300; c.tick();
        assertEquals(initial,mount.readEncoder(2).count());
        assertFalse(c.pendingTilt());
        assertEquals(0,gps.targetElevation(),0);
        assertEquals(initial,last.get("ltf_sim_tilt_cancel").get("originalCount"));
        s.request(LtfSimulation.Action.OUT,50); c.tick();
        assertEquals(300,s.state().last().range(),.001);
    }

    @Test public void applySavesFinalStepOnlyAndNextCancelReturnsToAppliedTilt() throws Exception {
        var saved=new ArrayList<Double>();
        var c=trimController((before,after)->saved.add(after.height()));
        fix(0,250);
        var s=simulation(c,300000);
        previewStep(c,s,.2);
        previewStep(c,s,-.1);
        assertTrue(saved.isEmpty());
        int adjusted=mount.readEncoder(2).count();
        s.request(LtfSimulation.Action.APPLY_TILT,0); c.tick();
        s.request(LtfSimulation.Action.APPLY_TILT,0); c.tick();
        assertEquals(1,saved.size());
        assertEquals(2+250*Math.tan(Math.toRadians(.1)),saved.get(0),.002);
        assertEquals(adjusted,mount.readEncoder(2).count());
        previewStep(c,s,-.2);
        s.request(LtfSimulation.Action.CANCEL_TILT,0); c.tick();
        now+=800; c.tick();
        assertEquals(adjusted,mount.readEncoder(2).count());
        assertEquals(1,saved.size());
        assertEquals(saved.get(0),gps.targetElevation(),0);
    }

    @Test public void failedApplyLeavesPreviewAvailableForCancel() throws Exception {
        var c=trimController((before,after)->{throw new IOException("No storage");});
        fix(0,250);
        var s=simulation(c,300000);
        previewStep(c,s,.1);
        s.request(LtfSimulation.Action.APPLY_TILT,0); c.tick();
        assertTrue(c.pendingTilt());
        assertTrue(c.tiltMessage().contains("No storage"));
        assertEquals(0,gps.targetElevation(),0);
        s.request(LtfSimulation.Action.CANCEL_TILT,0); c.tick();
        now+=800; c.tick();
        assertFalse(c.pendingTilt());
        assertEquals(MID,mount.readEncoder(2).count());
    }

    @Test public void expiryDiscardsPreviewAndRestoresLiveTiltEvenWithinTolerance() throws Exception {
        var c=trimController((before,after)->fail("Expired preview was saved"));
        gps.setTargetElevation(2);
        fix(0,250);
        var s=simulation(c,1500);
        previewStep(c,s,-.1);
        assertNotEquals(MID,mount.readEncoder(2).count());
        now+=700; c.tick();
        assertFalse(c.pendingTilt());
        assertFalse(s.active());
        assertEquals(2,gps.targetElevation(),0);
        now+=500; c.tick();
        assertEquals(MID,mount.readEncoder(2).count());
        assertTrue(events.contains("ltf_sim_tilt_discard"));
    }

    @Test public void realTapInterruptingPreviewMotionStopsTiltWithoutSaving() {
        var c=trimController((before,after)->fail("Interrupted preview was saved"));
        fix(0,250);
        var s=simulation(c,300000);
        s.request(LtfSimulation.Action.TILT,.5); c.tick();
        now+=100;
        gps.tapTakeoff(now,"SINGLE_TAP"); c.tick();
        assertTrue(commands.contains("K2"));
        assertFalse(c.pendingTilt());
        assertTrue(gps.tapArmed(now));
        assertEquals(0,gps.targetElevation(),0);
    }

    private void fix(double bearing, double range) {
        var p = Geo.destination(pivot, bearing, range);
        gps.observe(LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.12f,%.12f,8,1,-80,8,0", ++sequence, now, p.lat(), p.lon())), now, null);
    }

    @Test public void armedDisplacementStartsOnceBehindTargetAndChecksCrossingAtDeadline() {
        ltf.setKickoffMs(3000);
        fix(25,100.1); // Selected ACW. The target lies clockwise of the idle camera.
        now+=250;
        gps.tapTakeoff(now,"SINGLE_TAP");
        ltf.tick();
        assertFalse(commands.contains("J1"));
        now+=1000; fix(24.3,100); ltf.tick();
        assertTrue(commands.contains("J1"));
        assertEquals(2,lastStartPacket);
        assertEquals(now+3000,last.get("ltf_hs_kickoff_started").get("untilMs"));
        assertEquals(AimAtSurfer.siderealForRange(100)*1.1,(double)last.get("ltf_pan_start_sent").get("hsSidereal"),0.001);
        assertEquals("SINGLE_TAP",last.get("ltf_pan_start_ack").get("takeoffSource"));
        assertEquals(new Ltf.HsCounts(1,1,0),ltf.hsCounts());
        long start=now;
        now+=1500; fix(24.3,100); gps.tapTakeoff(now,"DOUBLE_TAP"); ltf.tick();
        assertEquals(new Ltf.HsCounts(1,2,0),ltf.hsCounts());
        now=start+2999; fix(25,100); ltf.tick();
        assertFalse(commands.contains("K1"));
        now++; ltf.tick();
        assertTrue(commands.contains("K1"));
        assertEquals("stop",last.get("ltf_hs_kickoff_finished").get("decision"));
        ltf.tick(); ltf.tick();
        assertEquals(1,commands.stream().filter("J1"::equals).count());
    }

    @Test public void kickoffDoesNotOverrideMissingStaleOrTooCloseGps() {
        ltf.setKickoffMs(3000);
        gps.tapTakeoff(now,"DOUBLE_TAP"); ltf.tick();
        assertFalse(commands.contains("J1"));
        fix(25,2); ltf.tick(); assertFalse(commands.contains("J1"));
        now+=5000; fix(25,25); now+=2001; ltf.tick();
        assertFalse(commands.contains("J1"));
        fix(25,25); ltf.tick(); assertEquals("GOTOF",last.get("ltf_pan_start_sent").get("mode"));
    }

    @Test public void speedOpensSameKickoffAndZeroRetainsAheadCheck() {
        fix(30,100); now+=500; fix(28,100);
        assertTrue(gps.inWaveWindow(now,60000));
        ltf.tick(); assertFalse(commands.contains("J1"));
        ltf.setKickoffMs(3000); ltf.tick();
        assertTrue(commands.contains("J1")); assertEquals(2,lastStartPacket);
    }

    @Test public void lostGotoStartReplyStopsAndRestartsOnNewFix() {
        fix(30, 100);
        loseStartReply = true;
        ltf.tick();
        assertTrue(commands.contains("K1"));
        assertTrue(events.contains("ltf_pan_failure"));
        ltf.tick(); // Confirm stop.
        ltf.tick(); // Do not retry the failed fix.
        assertEquals(1, commands.stream().filter("J1"::equals).count());
        now += 500;
        fix(30, 100);
        ltf.tick();
        assertEquals(2, commands.stream().filter("J1"::equals).count());
    }

    @Test public void oppositeGotoStopsBeforeHsAndStaleGpsStopsHs() {
        fix(3, 100);
        ltf.tick();
        assertTrue(commands.contains("G100"));
        now += 500;
        fix(359.8, 100);
        ltf.tick();
        assertTrue(commands.contains("K1"));
        assertFalse(commands.contains("G131"));
        ltf.tick(); // Confirm stop before setting another mode.
        ltf.tick();
        assertTrue(commands.contains("G131"));
        assertTrue(commands.indexOf("K1") < commands.indexOf("G131"));
        now += 2100;
        ltf.tick();
        assertEquals(2, commands.stream().filter("K1"::equals).count());
    }

    @Test public void matchingGotoFinishesAndHsContinuesAfterOneMissingEncoderReply() {
        fix(350, 100);
        ltf.tick();
        now += 500;
        fix(346.5, 100);
        ltf.tick();
        assertFalse(commands.contains("K1"));
        assertFalse(commands.contains("G131"));
        for (int i = 0; i < 8; i++) {
            now += 500;
            fix(346.5, 100);
            ltf.tick();
        }
        assertTrue(events.contains("gotof_finished"));
        assertTrue(commands.contains("G131"));
        loseEncoderReply = true;
        ltf.tick();
        assertFalse(commands.contains("K1"));
        now += 150;
        ltf.tick();
        assertTrue(events.contains("ltf_encoder_recovered"));
        assertEquals(2, commands.stream().filter("J1"::equals).count());
    }

    @Test public void failedStopDoesNotAllowModeChangeUntilRetriedAndConfirmed() {
        fix(3, 100);
        ltf.tick();
        now += 500;
        fix(359.8, 100);
        loseStopCommand = true;
        ltf.tick();
        ltf.tick();
        assertTrue(events.contains("ltf_pan_stop_failed"));
        assertFalse(commands.contains("G131"));
        now += 500;
        ltf.tick(); // The simulator's GoTo has now stopped on its own.
        ltf.tick();
        assertTrue(commands.contains("G131"));
        assertTrue(events.contains("ltf_pan_stopped"));
    }

    @Test public void gotoFinishesItsOriginalTargetThenUsesLatestOptions() {
        fix(30, 100);
        ltf.tick();
        String originalTarget = commands.stream().filter(c -> c.startsWith("S1")).findFirst().orElseThrow();
        options = new Gpf.AimOptions(1, false,2,0);
        now += 500;
        fix(30, 100);
        ltf.tick();
        assertFalse(commands.contains("K1"));
        assertEquals(1, commands.stream().filter(c -> c.startsWith("S1")).count());

        now += 10_000;
        fix(30, 100);
        ltf.tick(); // Observe the original move finish.
        ltf.tick();
        var targets = commands.stream().filter(c -> c.startsWith("S1")).toList();
        assertEquals(2, targets.size());
        assertNotEquals(originalTarget, targets.get(1));
        assertEquals("S1" + GoTo.encode(MID + Math.round(ReplayMount.CPR / 12f)), targets.get(1));
    }

    @Test public void hsKeepsItsDirectionAndLeadUntilTheNaturalTargetCrossing() {
        fix(0, 100);
        now += 600;
        fix(356, 100);
        ltf.tick();
        assertTrue(commands.contains("G131"));
        options = new Gpf.AimOptions(1, false,2,0);

        now += 1350; // At 800x the motor has swept about 4.51 degrees.
        fix(356, 100);
        ltf.tick(); // Past the raw GPS bearing, still short of the original lead point.
        assertFalse(commands.contains("K1"));
        assertFalse(commands.contains("G130"));
        now += 400;
        ltf.tick(); // Cross the original lead point.
        assertTrue(commands.contains("K1"));
        ltf.tick(); // Confirm stop.
        ltf.tick(); // The raw position is now ahead in the new CW direction.
        assertTrue(commands.indexOf("G130") > commands.indexOf("K1"));
    }

    @Test public void oppositeFastMoveWidensWithoutStartingOrExtendingPanWindow() {
        fix(0,100);
        now += 600;
        fix(4,100);
        assertTrue(gps.fresh(now).riding());
        assertFalse(gps.inWaveWindow(now,60_000));
        assertEquals(now+60_000,gps.oppositeZoomUntil(60_000));
        now += 600;
        fix(0,100);
        long matching = now;
        assertTrue(gps.inWaveWindow(now,60_000));
        now += 600;
        fix(4,100);
        assertEquals(now+60_000,gps.oppositeZoomUntil(60_000));
        assertFalse(gps.inWaveWindow(matching+60_000,60_000));
        ltf.tick();
        assertTrue(events.contains("ltf_zoom_window"));
        gps.reset();
        assertEquals(-1,gps.oppositeZoomUntil(60_000));
    }

    @Test public void zoomFactorUsesNormalOpticalZoomAndClampsAtOne() {
        var settings=new CameraSettings(FmService.DEFAULTS.clone());
        var zoom=new ZoomPlan();
        var normal=zoom.decide(settings,new ZoomPlan.Input(197,0,true,1),1000,0,200,1);
        var wide=zoom.decide(settings,new ZoomPlan.Input(197,0,true,1,.7),1001,0,200,1);
        assertEquals(8,((Number)normal.fields.get("limitedOpticalZoom")).doubleValue(),.001);
        assertEquals(5.6,((Number)wide.fields.get("limitedOpticalZoom")).doubleValue(),.001);
        var close=zoom.decide(settings,new ZoomPlan.Input(20,0,true,1,.7),1002,0,200,1);
        assertEquals(1,((Number)close.fields.get("limitedOpticalZoom")).doubleValue(),.001);
        var restored=zoom.decide(settings,new ZoomPlan.Input(197,0,true,1),1003,0,200,1);
        assertEquals(normal.target,restored.target);
    }

    // Signed straight-line displacement from the original surfer fix, at a fixed mount range.
    private void offset(double metres,long dt) {
        now+=dt;
        fix(Math.toDegrees(2*Math.asin(metres/200)),100);
        ltf.tick();
    }

    @Test public void gotoKeepsReferenceUntilAwayDisplacementExceedsMultipliedRadius() {
        offset(0,0); // Acquire the first fix, including the 2 m ACW lead.
        offset(0,1000); // Standstill.
        offset(2.25,1000);
        var hold=last.get("gotof_reference");
        assertEquals("hold",hold.get("decision"));
        assertEquals("away",hold.get("displacementSide"));
        assertEquals(2.25,(Double)hold.get("gotoToleranceM"),0);
        assertEquals(1L,hold.get("referencePacket"));
        // The new target is only just beyond the threshold and the requested motor turn is CW.
        offset(2.26,500);
        assertEquals("GoTo Start acknowledged",last.get("gotof_reference").get("decision"));
        assertEquals((long)sequence,lastStartPacket);
        assertEquals(-2.0,last.get("gotof_reference").get("signedLeadM"));
    }

    @Test public void givenReferenceSequenceAdvancesOnFourthFixAndMeasuresFromNewRawPosition() {
        offset(0,0); long initial=sequence;
        now+=1000;ltf.tick(); // Acquire then finish the first GoTo.
        for(double m : new double[]{-.6,-.5,-.8}) {
            offset(m,500);
            assertEquals(initial,last.get("gotof_reference").get("referencePacket"));
            assertEquals("hold",last.get("gotof_reference").get("decision"));
        }
        offset(-1.6,500); long next=sequence;
        var update=last.get("gotof_reference");
        assertEquals("ride",update.get("displacementSide"));
        assertEquals(initial,update.get("referencePacket"));
        assertEquals(next,update.get("aimSourcePacket"));
        assertEquals(1.6,(Double)update.get("displacementM"),.00001);
        assertEquals(-2.0,update.get("signedLeadM"));
        var endpoint=gps.aim(gps.fresh(now),options);
        assertEquals(endpoint.lat(),(Double)update.get("aimLatitude"),1e-10);
        assertEquals(endpoint.lon(),(Double)update.get("aimLongitude"),1e-10);
        now+=1000;ltf.tick();offset(-2.0,500);
        assertEquals(next,last.get("gotof_reference").get("referencePacket"));
        assertEquals(.4,(Double)last.get("gotof_reference").get("displacementM"),.0001);
        assertEquals(next,lastStartPacket);
    }

    @Test public void holdsAtRideSideEqualityAndWaveOpensBeforeReturningToReference() {
        offset(0,0); now+=1000;ltf.tick();
        offset(-1.5,1000);
        assertEquals("hold",last.get("gotof_reference").get("decision"));
        offset(2,2000); // Slow move toward peak, no wave and below the away-side radius.
        assertEquals("hold",last.get("gotof_reference").get("decision"));
        offset(.2,500); // Still CW of #1 but moved 1.8 m ACW in 0.5 s.
        assertEquals(true,last.get("ltf_window").get("active"));
        assertTrue(gps.inWaveWindow(now,60000));
        assertTrue((Double)last.get("gotof_reference").get("displacementM") < 2.25);
        assertEquals(1,events.stream().filter("gotof_reference_reset"::equals).count());
    }

    @Test public void missedGotoEndpointAllowsRecoveryEvenOnTheSameCoordinates() {
        offset(0,0); encoderOverride=MID;
        now+=1500;ltf.tick(); // Simulated status is stopped, but encoder is 2 m from the target.
        assertTrue(events.contains("gotof_short_stop"));
        ltf.tick();assertEquals(1,commands.stream().filter("J1"::equals).count());
        offset(0,500);assertEquals(2,commands.stream().filter("J1"::equals).count());
    }

    @Test public void radialMoveUsesBaseRadiusAndCanAdvanceWithoutSendingAMotorCommand() {
        options=new Gpf.AimOptions(1,false,2,0);
        fix(0,100);ltf.tick(); // Already aligned. Save #1.
        now+=1000;fix(0,101);ltf.tick();
        assertEquals("hold",last.get("gotof_reference").get("decision"));
        now+=1000;fix(0,101.7);ltf.tick();
        var check=last.get("gotof_reference");
        assertEquals("radial",check.get("displacementSide"));
        assertEquals("already aimed",check.get("decision"));
        assertEquals(1L,check.get("referencePacket"));
        assertEquals(3L,check.get("aimSourcePacket"));
        assertFalse(commands.contains("J1"));
        gps.reset();now+=500;fix(0,101.7);ltf.tick();
        assertNull(last.get("gotof_reference").get("referencePacket"));
        assertEquals(4L,last.get("gotof_reference").get("aimSourcePacket"));
    }

    @Test public void latestFixAtStandstillReplacesIntermediateMoves() {
        fix(30,100);ltf.tick();long original=lastStartPacket;
        now+=1000;fix(31,100);ltf.tick();
        now+=1000;fix(32,100);ltf.tick();
        assertEquals("defer until standstill",last.get("gotof_reference").get("decision"));
        assertEquals(original,last.get("gotof_reference").get("aimSourcePacket"));
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        now+=10000;fix(33,100);ltf.tick();ltf.tick();
        assertEquals((long)sequence,lastStartPacket);
        assertEquals(original,last.get("gotof_reference").get("referencePacket"));
    }

    @Test public void reconnectConfirmsStopBeforeResumingOnLatestFix() {
        fix(30,100); ltf.tick();
        routeOffline=true;
        now+=500; fix(31,100); ltf.tick(); // Status and initial Stop cannot get through.
        assertTrue(events.contains("ltf_pan_stop_failed"));
        now+=500; fix(32,100); ltf.tick(); // Latest fix arrives while disconnected.
        routeOffline=false;
        now+=500; ltf.tick(); // Motor still moving, send Stop on restored route.
        assertEquals("K1",commands.get(commands.size()-1));
        now+=500; ltf.tick(); // Status confirms stopped.
        assertTrue(events.contains("ltf_pan_stopped"));
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        now+=150; ltf.tick(); // No new GPS packet on reconnection; the latest fix is still fresh.
        assertEquals(3,lastStartPacket);
        assertEquals(2,commands.stream().filter("J1"::equals).count());
    }

    @Test public void sideChangeAndFastFixDoNotInterruptCorrectClockwiseGoto() {
        fix(20,100); ltf.tick(); // ACW selected, GoTo is moving CW.
        options=new Gpf.AimOptions(1,false,2,0);
        now+=500; fix(23,100); ltf.tick(); // Fast CW qualifies the next move.
        assertTrue(gps.inWaveWindow(now,60_000));
        assertEquals(new Gpf.AimOptions(-1,true,2,0),ltf.activeOptions());
        assertFalse(commands.contains("K1"));
        now+=8_000; fix(30,100); ltf.tick(); // GoTo has finished.
        assertNull(ltf.activeOptions());
        ltf.tick();
        assertTrue(commands.contains("G130"));
        assertEquals(options,ltf.activeOptions());
        assertEquals(sequence,lastStartPacket);
    }

    @Test public void pendingOppositeRideDoesNotInterruptOrExtendAnActiveHsRide() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        assertTrue(commands.contains("G131"));
        options=new Gpf.AimOptions(1,false,2,0);
        reportsMoving=true;
        now+=59_500; fix(350,100); encoderOverride=MID-50; ltf.tick(); // Slow over the long interval.
        now+=500; fix(353.5,100); ltf.tick(); // New side qualifies exactly when old window expires.
        assertTrue(gps.inWaveWindow(now,60_000));
        assertTrue(commands.contains("K1"));
        assertFalse(commands.contains("G130"));
    }

    @Test public void pendingSwitchDoesNotHideGenuineTakeoffOnActiveSide() {
        fix(20,100); ltf.tick(); // CW GoTo with ACW selected for this move.
        options=new Gpf.AimOptions(1,false,2,0);
        now+=500; fix(16.5,100); ltf.tick(); // Genuine ACW takeoff still interrupts the opposite GoTo.
        assertTrue(commands.contains("K1"));
    }

    @Test public void matchingGotoStallStopsThenHandsFreshTargetToHs() {
        fix(350,100); ltf.tick();
        reportsMoving=true; encoderOverride=MID;
        for(int i=1;i<=6;i++) {
            now+=500; fix(350-3*i,100); ltf.tick();
            if(i<6) assertFalse(commands.contains("K1"));
        }
        assertTrue(events.contains("gotof_stalled"));
        assertTrue(commands.contains("K1"));
        assertFalse(commands.contains("G131"));
        reportsMoving=false; encoderOverride=null;
        now+=150; ltf.tick(); ltf.tick();
        assertTrue(commands.contains("G131"));
        assertEquals(sequence,lastStartPacket);
    }

    @Test public void slowRealGotoProgressResetsStallClockAndBackAndForthNoiseDoesNot() {
        fix(350,100); ltf.tick();
        reportsMoving=true;
        for(int i=1;i<=12;i++) {
            now+=500; fix(346.5,100); encoderOverride=MID-(i/4); ltf.tick();
            assertFalse(commands.contains("K1"));
        }
        for(int i=1;i<=6;i++) {
            now+=500; fix(346.5,100); encoderOverride=MID-3+(i%2); ltf.tick();
        }
        assertTrue(events.contains("gotof_stalled"));
    }

    @Test public void missingHsSampleThenCrossingStopsOnFirstGoodReading() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        int n=commands.size();
        now+=150; loseEncoderReply=true; ltf.tick();
        assertEquals(java.util.List.of("j1"),commands.subList(n,commands.size()));
        now+=150; encoderOverride=MID-ReplayMount.CPR/30; ltf.tick();
        assertEquals(java.util.List.of("j1","j1","K1"),commands.subList(n,commands.size()));
    }

    @Test public void lostSnapOnAtHsCrossingStillChecksEncoderAndStopsInSamePass() {
        var policy=new LtfBurstPolicy(8,6000,6000,3000,1.5,2000);
        var snap=new LtfSnapShutter(mount,policy,owner->{});
        ltf.enableSnap(snap,()->{});
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        assertEquals("HS",last.get("ltf_pan_start_sent").get("mode"));
        now+=150; encoderOverride=MID-ReplayMount.CPR/30;
        policy.fix(now,now,3,true,10,3,true); loseSnapReply=true;
        int n=commands.size(); long start=now;
        ltf.tick();
        assertEquals(java.util.List.of("O11","j1","K1"),commands.subList(n,commands.size()));
        assertEquals(GoTo.SNAP_REPLY_TIMEOUT_MS,now-start);
        assertFalse(events.contains("ltf_pan_failure"));
    }

    @Test public void eachNewSlewSendsItsFirstStopEvenInsideThePreviousRetryInterval() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        encoderOverride=MID-ReplayMount.CPR/72; // Camera at -5 degrees, beyond the first lead target.
        now+=100; ltf.tick();
        assertEquals(1,commands.stream().filter("K1"::equals).count());
        now+=50; ltf.tick(); // Full stop confirmed.
        now+=150; fix(355.5,100); ltf.tick(); // Next lead target is ahead at about -5.65 degrees.
        assertEquals(2,commands.stream().filter("J1"::equals).count());
        now+=100; encoderOverride=MID-ReplayMount.CPR/55; ltf.tick();
        assertEquals(2,commands.stream().filter("K1"::equals).count());
    }

    @Test public void restoredRouteDoesNotStartOnExpiredFix() {
        fix(30,100); ltf.tick();
        routeOffline=true; now+=500; ltf.tick();
        routeOffline=false; now+=5_000; ltf.tick(); ltf.tick(); ltf.tick();
        assertTrue(events.contains("ltf_pan_stopped"));
        assertEquals(1,commands.stream().filter("J1"::equals).count());
        fix(32,100); ltf.tick();
        assertEquals(2,commands.stream().filter("J1"::equals).count());
    }

    @Test public void repeatedHsReadFailureRequiresConfirmedStop() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        now+=150; loseEncoderReply=true; ltf.tick();
        now+=150; loseEncoderReply=true; ltf.tick();
        assertTrue(commands.contains("K1"));
        ltf.tick();
        assertTrue(events.contains("ltf_pan_stopped"));
        now+=500; fix(353,100); ltf.tick();
        assertEquals(sequence,lastStartPacket);
    }

    @Test public void delayedHsRetryStopsWhenFeedbackBudgetHasExpired() {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        now+=150; loseEncoderReply=true; ltf.tick();
        now+=Ltf.ENCODER_RETRY_MS; fix(353,100); int n=commands.size(); ltf.tick();
        assertEquals(java.util.List.of("K1"),commands.subList(n,commands.size()));
    }

    @Test public void firstHsThenRangeRestartAndFreshWindow() throws Exception {
        fix(0,100); now+=500; fix(356.5,100); ltf.tick();
        assertEquals(800.0,last.get("ltf_pan_start_sent").get("hsSidereal"));
        int firstPeriod=(int)last.get("ltf_pan_start_sent").get("period");
        now+=150;fix(355.5,100);ltf.tick(); // A newer fix while moving must not reprogram speed.
        assertEquals(1,commands.stream().filter(v->v.startsWith("I1")).count());
        encoderOverride=MID-ReplayMount.CPR/60; now+=100; ltf.tick();
        var stop=last.get("ltf_pan_stop_decision");
        assertEquals((long)sequence,stop.get("packet"));
        assertEquals(encoderOverride,stop.get("encoderCount"));
        assertEquals(now,stop.get("encoderReadMs"));
        assertEquals("HS target crossed",stop.get("reason"));
        now+=150; ltf.tick(); now+=500;fix(353,100);ltf.tick();
        var start=last.get("ltf_pan_start_sent");
        assertEquals("range restart",start.get("speedReason"));
        assertEquals(new Ltf.HsCounts(0,0,1),ltf.hsCounts());
        assertEquals(false,last.get("ltf_pan_start_ack").get("firstHsInWindow"));
        assertEquals(AimAtSurfer.siderealForRange(100)*1.1,(double)start.get("hsSidereal"),0.001);
        assertTrue((int)start.get("period")>firstPeriod);
        assertTrue(commands.contains("I1"+GoTo.encode((int)start.get("period"))));
        now+=2100;ltf.tick();now+=150;ltf.tick(); // HS stopped on stale GPS.
        now+=61_000;fix(352,100);now+=500;fix(350,100);ltf.tick();
        assertEquals("first HS in wave window",last.get("ltf_pan_start_sent").get("speedReason"));
        assertEquals(800.0,last.get("ltf_pan_start_sent").get("hsSidereal"));
        assertEquals(new Ltf.HsCounts(0,0,2),ltf.hsCounts());
    }

    @Test public void zeroFirstSpeedRecomputesAtRestartWithoutCountingAnotherTakeoff() {
        var c=new Ltf(mount,new GoTo.MountSetup(ReplayMount.CPR,ReplayMount.CPR,"",""),
            new GoTo.Reference(pivot,0,0,MID,MID,1,-1),gps,()->true,()->options,ReplayMount.PAN,
            new Ltf.Speeds(0,9,1.1),60000,1.5,1.5,null,.5);
        fix(0,100); now+=500; fix(356.5,100); c.tick();
        var first=last.get("ltf_pan_start_sent");
        assertEquals(AimAtSurfer.siderealForRange(100)*1.1,(double)first.get("hsSidereal"),.001);
        encoderOverride=MID-ReplayMount.CPR/60; now+=150; c.tick();
        now+=150; c.tick(); now+=500; fix(353,102); c.tick();
        var restart=last.get("ltf_pan_start_sent");
        assertEquals("range restart",restart.get("speedReason"));
        assertEquals("range-based",restart.get("hsSpeedMode"));
        assertEquals(AimAtSurfer.siderealForRange(102)*1.1,(double)restart.get("hsSidereal"),.001);
        assertTrue((int)restart.get("period")>(int)first.get("period"));
        assertEquals(new Ltf.HsCounts(0,0,1),c.hsCounts());
    }

    @Test public void speedBoundsAndIndependentSettingsMatchLtAtDefaults() {
        var s=new Ltf.Speeds(650,9,1.1);
        assertEquals(650,s.rate(false,500),0);
        var auto=new Ltf.Speeds(0,9,1.1);
        for(double m:new double[]{5,15,100,200,4000}) {
            assertEquals(Math.min(800,AimAtSurfer.siderealForRange(m)*1.1),s.rate(true,m),1e-10);
            assertEquals(s.rate(true,m),auto.rate(false,m),0);
        }
        assertEquals(128,new Ltf.Speeds(800,1,.5).rate(true,3000),0);
    }

    @Test public void idleReasonRecordedOnceForAHeldFix() {
        options=new Gpf.AimOptions(-1,false,2,0);offset(0,0);offset(-.2,500);
        long rows=events.stream().filter("ltf_pan_idle"::equals).count();
        ltf.tick();
        assertEquals(rows,events.stream().filter("ltf_pan_idle"::equals).count());
        assertEquals("Inside GPS reference tolerance",last.get("ltf_pan_idle").get("reason"));
    }

    @Test public void rejectsJumpThenReacquiresAStableUsableFix() {
        fix(0, 100);
        now += 500;
        fix(0, 130);
        assertEquals(1, gps.fresh(now).packet());
        for (int i = 0; i < 4; i++) {
            now += 500;
            fix(0, 130);
        }
        assertEquals(sequence, gps.fresh(now).packet());
        assertFalse(gps.inWaveWindow(now, 60_000));
        assertTrue(events.contains("gpf_reacquired"));
    }
}
