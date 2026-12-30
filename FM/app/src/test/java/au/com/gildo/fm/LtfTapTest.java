package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class LtfTapTest {
    private long now=1000;
    private final List<String> wire=new ArrayList<>();
    private final List<JSONObject> log=new ArrayList<>();
    private final GoTo.Trace trace=(name,fields)->{
        JSONObject row=new JSONObject();
        try {
            row.put("event",name);
            for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
            log.add(new JSONObject(row.toString()));
        } catch(Exception invalid){throw new AssertionError(invalid);}
    };
    private final GoTo mount=new GoTo(new GoTo.Model(){
        public long time(){return now;}
        public String reply(String command,long at){wire.add(command);return "";}
    },trace);
    private final LtfBurstPolicy policy=new LtfBurstPolicy(8,2000,9000,3000,1.5,2000);
    private final LtfSnapShutter shutter=new LtfSnapShutter(mount,policy,s->{});
    private final Gpf gps=new Gpf(new GoTo.Point(-28,153,0),0,2000,5,50,12,()->1,trace);
    private final LoRaEvents receiver=new LoRaEvents();
    private final LoRaEvents.Listener live=(line,t,event,outcome)->
        LtfSnapShutter.receiverEvent(trace,shutter,gps,line,t,event,outcome);

    private JSONObject last(String event) {
        for(int i=log.size()-1;i>=0;i--) if(log.get(i).optString("event").equals(event)) return log.get(i);
        throw new AssertionError("Missing "+event);
    }

    private LoRaTelemetry receiverFix(int packet, long sender, double lat, double lon) {
        return LoRaTelemetry.parse("RX,GPS,"+packet+","+sender+","+lat+","+lon+",10,1,-80,12,0");
    }

    private JSONObject liveRow(String line,LoRaTelemetry fix,String rejection) {
        gps.observeLive(line,fix,now,rejection,false,LoRaTelemetry.deviceId(line.split(",",-1)),now);
        return last("gpf_raw");
    }

    @Test public void gpsReceptionSurvivesLegacyFormatsDuplicatesAndJumpFiltering() throws Exception {
        for(String suffix:List.of("",",4219",",1,4219")) {
            String line="RX,GPS,42,22142,-28,153.001,18,0.7,-92,-7.5,4"+suffix;
            JSONObject row=liveRow(line,LoRaTelemetry.parse(line),suffix.isEmpty()?null:"Duplicate GPS sequence");
            assertEquals(42,row.getLong("packet"));
            assertEquals(22142,row.getLong("senderMs"));
            assertEquals(18,row.getInt("satellites"));
            assertEquals(0.7,row.getDouble("hdop"),0);
            assertEquals(-92,row.getInt("rssi"));
            assertEquals(-7.5,row.getDouble("snr"),0);
            assertEquals(4,row.getLong("missed"));
            assertEquals(suffix.equals(",1,4219"),row.has("deviceId"));
            now+=500;
        }
        String jump="RX,GPS,43,22642,-28,154,15,0.9,-115,0,7";
        JSONObject rejected=liveRow(jump,LoRaTelemetry.parse(jump),null);
        assertEquals(-115,rejected.getInt("rssi"));
        assertEquals(43,last("gpf_rejected_jump").getLong("packet"));
        assertEquals(42,gps.fresh(now).packet());
        assertEquals(1,log.stream().filter(j->"gpf_accepted".equals(j.optString("event"))).count());
    }

    @Test public void noFixHasPacketAndReceptionButNeverRefreshesPosition() throws Exception {
        String line="RX,GPS,41,21900,-28,153.001,18,0.7,-92,7.5,0,1,4219";
        liveRow(line,LoRaTelemetry.parse(line),null);
        long first=now;
        for(String suffix:List.of("",",3490",",3,3490")) {
            now+=500;
            JSONObject row=liveRow("RAW,NOFIX,42,22400,0,379,-89,8.0,5"+suffix,null,"Not a GPS packet");
            assertEquals("NOFIX",row.getString("rejection"));
            assertEquals(42,row.getLong("packet"));
            assertEquals(22400,row.getLong("senderMs"));
            assertEquals(0,row.getInt("satellites"));
            assertEquals(-89,row.getInt("rssi"));
            assertEquals(8,row.getDouble("snr"),0);
            assertEquals(5,row.getLong("missed"));
            assertEquals(suffix.equals(",3,3490"),row.has("deviceId"));
            for(String key:List.of("hdop","latitude","longitude")) assertFalse(row.has(key));
            assertEquals(first,gps.fresh(now).received());
        }
        assertNull(gps.fresh(first+2001));
        assertEquals(4,log.stream().filter(j->"gpf_raw".equals(j.optString("event"))).count());
    }

    @Test public void damagedRecordsKeepOnlyUsableMetadataAndDoNotBlockNextFix() throws Exception {
        var row=liveRow("RAW,NOFIX,4294967295,0,2,379,,NaN,4294967295",null,"Not a GPS packet");
        assertEquals(4294967295L,row.getLong("packet"));
        assertEquals(4294967295L,row.getLong("missed"));
        assertFalse(row.has("rssi"));
        assertFalse(row.has("snr"));
        row=liveRow("RX,GPS,44,23400,-28,153.001,0,Infinity,-111,1.5,",null,"Invalid counter");
        assertEquals(-111,row.getInt("rssi"));
        assertEquals(0,row.getInt("satellites"));
        for(String key:List.of("hdop","missed","latitude")) assertFalse(row.has(key));
        assertFalse(liveRow("RX,GPS,bad",null,"Not a GPS packet").has("packet"));
        gps.observeLive("OK,HELLO",null,now,"Not a GPS packet",false,null,now);
        assertEquals(3,log.stream().filter(j->"gpf_raw".equals(j.optString("event"))).count());
        assertNull(gps.fresh(now));
        String valid="RX,GPS,45,23900,-28,153.001,15,0.8,-89,5.5,0";
        liveRow(valid,LoRaTelemetry.parse(valid),null);
        assertEquals(45,gps.fresh(now).packet());
    }

    @Test public void syntheticReadingsStayOutOfReceiverMeasurements() throws Exception {
        gps.observeLive(null,receiverFix(45,1234,-28,153.001),now,null,false,null,now);
        var row=last("gpf_raw");
        assertEquals(45,row.getLong("packet"));
        assertEquals(1234,row.getLong("senderMs"));
        for(String key:List.of("rssi","snr","hdop","missed","satellites")) assertFalse(row.has(key));
    }

    @Test public void frozenFixUsesLiveTimingAndPreservesBothTapEvents() throws Exception {
        gps.observe(receiverFix(10,500,-28,153.001),now,null,true);
        now+=1000;
        gps.observe(receiverFix(11,1500,-28.00004,153.00102),now,null,true);
        assertEquals(10,last("ltf_gps_position_frozen").getLong("packet"));
        assertEquals(-28.00004,last("gpf_raw").getDouble("latitude"),0);
        assertEquals(1500,last("gpf_raw").getLong("senderMs"));
        assertEquals(0,last("gpf_accepted").getDouble("groundKmh"),0);
        assertEquals(new GoTo.Point(-28,153.001,0),gps.fresh(now).raw());
        assertEquals(11,gps.fresh(now).packet());
        assertEquals(now,gps.fresh(now).received());
        assertEquals(0,gps.windowId());
        receiver.dispatch("RX,EVENT,SINGLE_TAP,1,7,42,183450",now,live);
        shutter.pressIfDue();
        assertEquals(List.of("O11"),wire);
        assertEquals(0,gps.windowId());
        assertTrue(gps.tapArmed(now));
        assertEquals(11,last("ltf_tap_armed").getLong("packet"));
        now+=1500;
        gps.observe(receiverFix(12,3000,-28,154),now,null,true);
        assertEquals(12,last("gpf_rejected_jump").getLong("packet"));
        gps.observe(null,now,"NOFIX",true);
        now+=501;
        assertNull(gps.fresh(now));
        receiver.dispatch("RX,EVENT,DOUBLE_TAP,1,7,43,185451",now,live);
        assertEquals("DOUBLE_TAP",last("ltf_tap_armed").getString("source"));
        assertFalse(last("ltf_tap_armed").has("packet"));
    }

    @Test public void freezeWaitsForMinimumRangeAndStillHonoursRealRangeAndElevation() throws Exception {
        gps.observe(receiverFix(1,0,-28,153),now,null,true);
        assertFalse(gps.fresh(now).inRange());
        now+=1000;
        gps.observe(receiverFix(2,1000,-28,153.0001),now,null,true);
        assertEquals(2,last("ltf_gps_position_frozen").getLong("packet"));
        gps.setTargetElevation(3);
        now+=1000;
        gps.observe(receiverFix(3,2000,-28,153),now,null,true);
        assertFalse(gps.fresh(now).inRange());
        assertEquals(new GoTo.Point(-28,153.0001,3),gps.fresh(now).raw());
        gps.reset();
        assertNull(gps.fresh(now));
        now+=1000;
        gps.observe(receiverFix(4,3000,-28,153.002),now,null);
        assertEquals(153.002,gps.fresh(now).raw().lon(),0);
        gps.reset();
        now+=1000;
        gps.observe(receiverFix(5,4000,-28,153.003),now,null,true);
        assertEquals(new GoTo.Point(-28,153.0001,3),gps.fresh(now).raw());
        assertTrue(gps.fresh(now).inRange());
    }

    private void fix(double speed,double gap) {
        shutter.fix(now,new Gpf.Fix(99,now,null,true,false),speed,gap,false,trace);
    }

    @Test public void receiverLogsPacketDeviceIdsAndSixTapCopiesStillPressOnce() throws Exception {
        var tagged=LoRaTelemetry.parse("RX,GPS,42,22142,-28.07945,153.40157,18,0.7,-92,7.5,0,1,4219");
        gps.observe(tagged,now,null);
        assertEquals(1,last("gpf_raw").getLong("deviceId"));
        long fixTime=now;

        now+=258;
        String[] nofix="RAW,NOFIX,42,22400,0,379,-89,8.0,0,3,3490".split(",",-1);
        gps.observe(null,now,"Not a GPS packet",false,LoRaTelemetry.deviceId(nofix));
        assertEquals(3,last("gpf_raw").getLong("deviceId"));
        assertFalse(last("gpf_raw").has("latitude"));
        assertEquals(fixTime,gps.fresh(now).received());

        for(int copy=0;copy<6;copy++) {
            receiver.dispatch("RX,EVENT,SINGLE_TAP,3,113659244,7,22500",now,live);
            shutter.pressIfDue();
            assertEquals(3,last("ltf_lora_event").getLong("deviceId"));
            assertEquals(copy==0?"armed":"duplicate",last("ltf_lora_event").getString("outcome"));
            now+=500;
        }
        assertEquals(List.of("O11"),wire);
        assertEquals(1,gps.armSerial());
        assertEquals(0,gps.windowId());
        assertNull(gps.fresh(now));
    }

    @Test public void phoneWithoutGpsStartsAndDistinctTapExtendsThenReleasesAtDeadline() throws Exception {
        shutter.queuePhoneTap(now);
        assertFalse(shutter.zoomAllowed());
        shutter.pressIfDue();
        assertEquals(List.of("O11"),wire);
        assertEquals("phone_button",last("ltf_snap_input").getString("source"));
        assertFalse(last("ltf_snap_on_ack").has("packet"));
        now+=1000;shutter.queuePhoneTap(now);shutter.pressIfDue();
        assertEquals(11000,last("ltf_burst_extend").getLong("untilMs"));
        now=10999;shutter.releaseIfDue();assertEquals(List.of("O11"),wire);
        now++;shutter.releaseIfDue();assertEquals(List.of("O11","O10"),wire);
        assertEquals("hold_expired",last("ltf_snap_off_ack").getString("reason"));
    }

    @Test public void mixedWireRecordsAndRetryReleaseFromFirstReceiptEvenAcrossGpsReset() throws Exception {
        String tap="RX,EVENT,SINGLE_TAP,1,7,42,183450";
        assertFalse(receiver.dispatch("RX,GPS,3136,183000,-28,153,10,1,-80,12,0",now,live));
        assertTrue(receiver.dispatch(tap,now,live));shutter.pressIfDue();
        assertEquals(183450,last("ltf_snap_input").getLong("senderMs"));
        assertEquals(42,last("ltf_snap_input").getLong("eventNumber"));
        now+=600;shutter.resetGpsDemand(now);
        now+=100;receiver.dispatch(tap,now,live);shutter.releaseIfDue();
        assertEquals("duplicate",last("ltf_lora_event").getString("outcome"));
        assertEquals(10000,policy.latest().until());
        now=10000;shutter.releaseIfDue();assertEquals(List.of("O11","O10"),wire);
        now++;receiver.dispatch("RX,EVENT,SINGLE_TAP,1,8,42,33",now,live);shutter.pressIfDue();
        assertEquals(List.of("O11","O10","O11"),wire);
    }

    @Test public void speedCancelsLongerTapHoldWithoutAnOffAndTapDoesNotRestoreIt() throws Exception {
        receiver.dispatch("RX,EVENT,SINGLE_TAP,1,7,42,183450",now,live);shutter.pressIfDue();
        now=1800;fix(8,10);assertEquals("tap",policy.latest().trigger());
        now=2000;fix(8.01,10);shutter.pressIfDue();shutter.releaseIfDue();
        JSONObject handover=last("ltf_burst_handover");
        assertEquals(10000,handover.getLong("previousUntilMs"));
        assertEquals(4000,handover.getLong("untilMs"));assertTrue(handover.getBoolean("tapTimerCancelled"));
        assertEquals(99,handover.getLong("packet"));
        now=2200;shutter.queuePhoneTap(now);shutter.pressIfDue();
        assertEquals("speed_in_control",last("ltf_snap_input").getString("outcome"));
        now=2300;fix(10,10);now=2400;fix(0,0);shutter.releaseIfDue();
        assertEquals(List.of("O11"),wire);
        now=4300;shutter.releaseIfDue();assertEquals(List.of("O11","O10"),wire);
        assertEquals("speed",last("ltf_snap_off_request").getString("timerOwner"));
    }

    @Test public void unknownMalformedVideoAndDuplicateEventsCannotTriggerOrAdvanceGps() throws Exception {
        for(String line:List.of("RX,EVENT,TILT,1,2,1,9","RX,EVENT,SINGLE_TAP,1,2,2,-1",
            "RX,EVENT,SINGLE_TAP,1,2,2,4294967296","RX,EVENT,SINGLE_TAP","RX,EVENT")) {
            assertTrue(receiver.dispatch(line,now,live));
        }
        assertEquals("malformed",last("ltf_lora_event").getString("outcome"));
        String tap="RX,EVENT,SINGLE_TAP,1,2,2,9";
        receiver.dispatch(tap,now,(l,t,e,o)->LtfSnapShutter.receiverEvent(trace,null,gps,l,t,e,o));
        assertEquals("armed",last("ltf_lora_event").getString("outcome"));
        assertTrue(gps.tapArmed(now));
        assertFalse(gps.inWaveWindow(now,60000));
        receiver.dispatch(tap,now,live);shutter.pressIfDue();
        assertTrue(wire.isEmpty());assertNull(policy.latest());
        receiver.dispatch("RX,EVENT,SINGLE_TAP,2,2,2,9",now,live);shutter.pressIfDue();
        assertEquals(List.of("O11"),wire);
    }

    @Test public void doubleTapDuringNofixArmsWithoutWaveAndKeepsShutterDownThroughExpiry() {
        gps.configureWindow(20000);
        String packet="RX,EVENT,DOUBLE_TAP,1,7,42,183450";
        gps.observe(null,now,"NOFIX");
        receiver.dispatch(packet,now,live);
        shutter.syncRide(now,gps.rideUntil(),null); shutter.pressIfDue();
        assertEquals(List.of("O11"),wire);
        assertEquals(0,gps.windowId());
        assertNull(gps.fresh(now));
        now+=200; receiver.dispatch(packet,now,live);
        assertEquals("duplicate",last("ltf_lora_event").optString("outcome"));
        now+=200; receiver.dispatch("RX,EVENT,SINGLE_TAP,1,7,43,183850",now,live);
        assertEquals(-1,gps.rideUntil()); assertEquals(0,gps.windowId());
        now=6400; assertFalse(gps.tapArmed(now)); assertEquals(2,gps.armSerial());
        shutter.syncRide(now,gps.rideUntil(),null);
        shutter.pressIfDue(); shutter.releaseIfDue(); assertEquals(List.of("O11"),wire);
        now=10399; shutter.releaseIfDue(); assertEquals(List.of("O11"),wire);
        now++; shutter.releaseIfDue();
        assertEquals(List.of("O11","O10"),wire);
    }

    @Test public void speedBurstCanSpanBothEndsOfRideWithoutSecondPress() {
        fix(22,10); shutter.pressIfDue();
        long id=policy.latest().id();
        now+=10; shutter.syncRide(now,now+5000,88L); shutter.pressIfDue();
        now+=4999; fix(22,10); shutter.pressIfDue();
        now++; shutter.syncRide(now,now,null); shutter.releaseIfDue();
        assertEquals(id,policy.latest().id()); assertEquals(List.of("O11"),wire);
        now+=1999; shutter.releaseIfDue(); assertEquals(List.of("O11","O10"),wire);
    }

    @Test public void tap38WaitsOnOutward32696AndStartsOnInward32697OrFallsBackToSpeed() throws Exception {
        long[] arrivals={6896049,6896902,6896906,6897383,6897817,6898302,6899149,6899628,6900068,6900559};
        double[] lat={-28.08111,-28.08111,-28.08111,-28.08111,-28.08111,-28.08111,-28.08110,-28.08109,-28.08108,-28.08107};
        double[] lon={153.39108,153.39108,153.39108,153.39108,153.39108,153.39108,153.39108,153.39109,153.39109,153.39111};
        for(int duration:new int[]{5000,3000}) {
            var sample=new Gpf(new GoTo.Point(-28.08121,153.3922,1),0,2000,5,50,12,()->1,trace);
            sample.configureTap(duration,1.0,12);
            var video=new CanonRideFeed(1,true);
            for(int i=0;i<arrivals.length;i++) {
                long sender=16345719L+i*500+(i==6?1:0);
                sample.observe(receiverFix(32690+i,sender,lat[i],lon[i]),arrivals[i],null);
                if(i==0) {
                    sample.tapTakeoff(6896053,"DOUBLE_TAP");
                    assertTrue(video.videoWindow(sample.videoWindowId(),sample.videoUntil(6896053),6896053));
                } else {
                    video.videoWindow(sample.videoWindowId(),sample.videoUntil(arrivals[i]),arrivals[i]);
                    if(i<6) assertEquals(0,sample.windowId());
                    if(duration==5000 && i==6) assertEquals(0,sample.windowId());
                    if(duration==5000 && i==7) {
                        assertEquals("DOUBLE_TAP",sample.windowSource());
                        assertEquals(32697,last("ltf_takeoff").getInt("packet"));
                        assertEquals(3575,last("ltf_takeoff").getLong("receivedMs")-6896053);
                        assertEquals(32696,last("ltf_takeoff").getInt("referencePacket"));
                        assertTrue(last("ltf_takeoff").getDouble("sidewaysM")>=1.0);
                    }
                    if(duration==3000 && i>=6 && i<9) assertEquals(-1,video.recordingId(arrivals[i]));
                }
            }
            assertEquals(duration==5000?"DOUBLE_TAP":"speed",sample.windowSource());
            assertEquals(duration==5000?6896053:arrivals[9],video.recordingId(arrivals[9]));
        }
    }

    @Test public void disabledSpeedCannotExtendOrTakeOverAnyShutterHold() {
        var p=new LtfBurstPolicy(-1,6000,6000,0,1.5,2000);
        assertNull(p.fix(1000,1000,1,true,40,0,false));
        p.tap(1100,1100);
        assertNull(p.fix(7000,7000,2,true,40,0,false));
        assertEquals("tap",p.latest().trigger()); assertEquals(7100,p.latest().until());
        p.ride(7050,27050,2L);
        assertEquals("wave",p.latest().trigger()); assertEquals(27050,p.latest().until());
    }

    @Test public void aimEntryUsesConfiguredHoldAndNoRepeatedStationaryBurst() {
        LtfBurstPolicy longEntry=new LtfBurstPolicy(8,6000,6000,1250,1.5,2000);
        assertEquals(2250,longEntry.fix(1000,1000,1,true,0,1.5,false).until());
        assertNull(longEntry.fix(4000,4000,2,true,0,1,false));
        assertNull(longEntry.fix(4010,4010,3,true,0,2,false));
        assertEquals(5270,longEntry.fix(4020,4020,4,true,0,0,false).until());
    }

    @Test public void phoneTapPendingAtStopCannotReopenShutter() throws Exception {
        shutter.queuePhoneTap(now);shutter.finish();
        assertEquals("session_ended",last("ltf_snap_input").getString("outcome"));
        assertTrue(wire.isEmpty());
    }
}
