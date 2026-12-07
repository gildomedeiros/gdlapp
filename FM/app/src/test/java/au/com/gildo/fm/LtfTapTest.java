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
    private final LoRaEvents receiver=new LoRaEvents();
    private final LoRaEvents.Listener live=(line,t,event,outcome)->
        LtfSnapShutter.receiverEvent(trace,shutter,line,t,event,outcome);

    private JSONObject last(String event) {
        for(int i=log.size()-1;i>=0;i--) if(log.get(i).optString("event").equals(event)) return log.get(i);
        throw new AssertionError("Missing "+event);
    }

    private void fix(double speed,double gap) {
        shutter.fix(now,new Gpf.Fix(99,now,null,true,false),speed,gap,false,trace);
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
        receiver.dispatch(tap,now,(l,t,e,o)->LtfSnapShutter.receiverEvent(trace,null,l,t,e,o));
        assertEquals("photo_mode_inactive",last("ltf_lora_event").getString("outcome"));
        receiver.dispatch(tap,now,live);shutter.pressIfDue();
        assertTrue(wire.isEmpty());assertNull(policy.latest());
        receiver.dispatch("RX,EVENT,SINGLE_TAP,2,2,2,9",now,live);shutter.pressIfDue();
        assertEquals(List.of("O11"),wire);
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
