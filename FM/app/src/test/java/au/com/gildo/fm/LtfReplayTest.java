package au.com.gildo.fm;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class LtfReplayTest {
    private static SessionArchive.Entry file(String name,String contents) {
        return new SessionArchive.Entry(name,()->new ByteArrayInputStream(contents.getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void legacyInputsUseReceiptIntervalsAndIgnorePublishedCommands() throws Exception {
        var source = file("LTF-old.jsonl", """
            {"event":"ltf_start","run":"old","elapsedMs":1000,"signedLeadM":-2}
            {"event":"gpf_raw","packet":21,"receivedMs":1300,"latitude":-28,"longitude":153.001}
            {"event":"ltf_pan_start_sent","packet":21,"elapsedMs":1350}
            {"event":"gpf_raw","packet":22,"receivedMs":1820,"latitude":-28,"longitude":153.001}
            """);
        var replayOutput = file("Replay-LTF-old.jsonl", """
            {"event":"ltf_start","run":"output","elapsedMs":1000}
            {"event":"gpf_raw","packet":1,"receivedMs":1001,"latitude":-28,"longitude":153.001}
            """);
        var runs = LtfReplay.load(List.of(replayOutput,source),()->true,(e,f)->{});
        assertEquals(1,runs.size());
        var run=runs.get(0);
        assertEquals(-1,run.side().intValue());
        assertNull(run.geometry());
        var feed=new LtfReplay(run,10_000);
        var gps=new Gpf(new GoTo.Point(-28,153,2),0,2000,5,50,12,2,()->1,(e,f)->{});
        feed.read(10_299,gps);
        assertNull(gps.fresh(10_299));
        feed.read(10_300,gps);
        assertEquals(21,gps.fresh(10_300).packet());
        feed.read(10_900,gps);
        assertEquals(22,gps.fresh(10_900).packet());
        assertEquals(10_820,gps.fresh(10_900).received());
        assertFalse(feed.finished(10_900));
        assertTrue(feed.finished(11_070));
    }

    @Test public void recordedSenderTimeAndSourceResetReachGpf() throws Exception {
        var source = file("LTF-new.jsonl", """
            {"event":"ltf_start","run":"new","elapsedMs":1000,"initialSide":1}
            {"event":"gpf_raw","packet":21,"receivedMs":1300,"senderMs":500,"latitude":-28,"longitude":153.001}
            {"event":"gpf_raw","packet":22,"receivedMs":1800,"senderMs":1500,"latitude":-28,"longitude":153.00104}
            {"event":"gpf_reset","elapsedMs":2300}
            {"event":"gpf_raw","packet":1,"receivedMs":2400,"senderMs":600,"latitude":-28,"longitude":153.00104}
            {"event":"ltf_input_end","elapsedMs":3300}
            """);
        var run=LtfReplay.load(List.of(source),()->true,(e,f)->{}).get(0);
        var events=new ArrayList<String>();
        GoTo.Trace trace=(event,fields)->events.add(event);
        var feed=new LtfReplay(run,10_000);
        var gps=new Gpf(new GoTo.Point(-28,153,2),0,2000,5,50,12,2,()->1,trace);
        feed.read(10_801,gps);
        assertTrue(gps.fresh(10_801).riding());
        feed.read(11_500,gps);
        assertEquals(1,gps.fresh(11_500).packet());
        assertFalse(gps.inWaveWindow(11_500,60_000));
        assertFalse(feed.finished(11_500));
        assertTrue(feed.finished(12_300));
        assertFalse(events.contains("gpf_rejected_jump"));
    }
}
