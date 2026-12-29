package au.com.gildo.fm;
import java.nio.file.*;
import java.io.*;
import javax.xml.parsers.*;
import org.xml.sax.InputSource;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.*;
import static org.junit.Assert.*;

public class LtfKmlTest {
    @Rule public TemporaryFolder folder=new TemporaryFolder();

    @Test public void zoomMarkersSurviveSimultaneousRideAndZoomEventsAndOldLogs() throws Exception {
        var doc=export("""
            {"event":"ltf_start","elapsedMs":0}
            {"event":"gpf_raw","packet":10,"latitude":-28,"longitude":153}
            {"event":"gpf_fast_direction","packet":10,"direction":"ACW","timer":"zoom","groundKmh":16}
            {"event":"gpf_raw","packet":11,"latitude":-28,"longitude":153}
            {"event":"gpf_fast_direction","packet":11,"direction":"ACW","timer":"pan","zoomRenewed":true,"groundKmh":16}
            """);
        var names=doc.getDocumentElement().getTextContent();
        assertTrue(names.contains("Zoom trigger #10"));
        assertTrue(names.contains("Zoom trigger #11"));
    }

    @Test public void pairsOnlyTheOpeningTapAndFirstConfirmedStartEvenWhenFixChanges() throws Exception {
        Document doc=export("""
            {"event":"ltf_start","wallTimeMs":1700000000000,"elapsedMs":100}
            {"event":"gpf_raw","packet":42,"latitude":-28,"longitude":153}
            {"event":"gpf_accepted","packet":42}
            {"event":"ltf_lora_event","eventType":"SINGLE_TAP","outcome":"takeoff","receivedMs":200,"eventNumber":9}
            {"event":"ltf_takeoff","source":"SINGLE_TAP","opened":true,"waveWindowId":1,"receivedMs":200,"packet":42}
            {"event":"ltf_lora_event","eventType":"SINGLE_TAP","outcome":"duplicate","receivedMs":205,"eventNumber":9}
            {"event":"ltf_lora_event","eventType":"DOUBLE_TAP","outcome":"takeoff","receivedMs":210,"eventNumber":10}
            {"event":"ltf_takeoff","source":"DOUBLE_TAP","opened":false,"waveWindowId":1,"receivedMs":210,"packet":42}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":43,"sentMs":215,"waveWindowId":1,"aimLatitude":-27,"aimLongitude":152}
            {"event":"ltf_pan_start_ack","mode":"HS","packet":43,"replyMs":566}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":44,"sentMs":600,"waveWindowId":1,"speedReason":"range restart","aimLatitude":-27,"aimLongitude":152}
            {"event":"ltf_pan_start_ack","mode":"HS","packet":44,"replyMs":630}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":45,"sentMs":640,"waveWindowId":1,"aimLatitude":-27,"aimLongitude":152}
            """);
        var taps=markers(doc,"Heltec taps received");
        var starts=markers(doc,"HS starts acknowledged");
        assertEquals(2,taps.getLength()); assertEquals(2,starts.getLength());
        var tap=(Element)taps.item(0); var hs=(Element)starts.item(0);
        assertEquals("Single tap 9 · GPS #42 · HS +366 ms",field(tap,"name"));
        assertEquals("HS start confirmed · GPS #43 · Single tap 9 +366 ms",field(hs,"name"));
        assertEquals("2023-11-14T22:13:20.100Z",field(tap,"when"));
        assertEquals("2023-11-14T22:13:20.466Z",field(hs,"when"));
        assertEquals("153.000000000,-28.000000000",field(tap,"coordinates"));
        assertEquals("152.000000000,-27.000000000",field(hs,"coordinates"));
        assertEquals("Double tap 10 · GPS #42",field((Element)taps.item(1),"name"));
        assertTrue(field((Element)taps.item(1),"description").contains("already open"));
        assertEquals("HS start confirmed · GPS #44",field((Element)starts.item(1),"name"));
    }

    @Test public void keepsNofixTapsAndDoesNotLinkAcrossSpeedWindowsOrReplaySources() throws Exception {
        Document doc=export("""
            {"event":"ltf_start","wallTimeMs":1700000000000,"elapsedMs":0}
            {"event":"gpf_raw","packet":1,"latitude":2,"longitude":3}
            {"event":"gpf_accepted","packet":1}
            {"event":"ltf_lora_event","eventType":"DOUBLE_TAP","outcome":"takeoff","receivedMs":3000,"eventNumber":7}
            {"event":"ltf_takeoff","source":"DOUBLE_TAP","opened":true,"waveWindowId":1,"receivedMs":3000}
            {"event":"ltf_takeoff","source":"speed","opened":true,"waveWindowId":2,"receivedMs":40000}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":2,"sentMs":40100,"waveWindowId":2,"aimLatitude":2,"aimLongitude":3}
            {"event":"ltf_pan_start_ack","mode":"HS","packet":2,"replyMs":40130}
            {"event":"ltf_lora_event","eventType":"SINGLE_TAP","outcome":"takeoff","receivedMs":50000,"eventNumber":8}
            {"event":"ltf_takeoff","source":"SINGLE_TAP","opened":true,"waveWindowId":3,"receivedMs":50000}
            {"event":"ltf_replay_source","sourceRun":"second"}
            {"event":"ltf_replay_start","elapsedMs":60000,"wallTimeMs":1700000060000}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":2,"sentMs":60100,"waveWindowId":3,"aimLatitude":2,"aimLongitude":3}
            {"event":"ltf_pan_start_ack","mode":"HS","packet":2,"replyMs":60150}
            """);
        var taps=markers(doc,"Heltec taps received"); var starts=markers(doc,"HS starts acknowledged");
        assertEquals(2,taps.getLength()); assertEquals(2,starts.getLength());
        var tap=(Element)taps.item(0);
        assertEquals("Double tap 7 · GPS fix unavailable",field(tap,"name"));
        assertEquals(0,tap.getElementsByTagName("Point").getLength());
        assertTrue(field(tap,"description").contains("No linked HS start confirmed"));
        assertEquals("HS start confirmed · GPS #2",field((Element)starts.item(0),"name"));
        assertEquals("HS start confirmed · GPS #2 [second]",field((Element)starts.item(1),"name"));
    }

    @Test public void armedTapKeepsItsOriginalPositionAndTimeUntilConfirmedHs() throws Exception {
        var doc=export("""
            {"event":"ltf_start","wallTimeMs":1700000000000,"elapsedMs":100}
            {"event":"gpf_raw","packet":42,"latitude":-28,"longitude":153}
            {"event":"gpf_accepted","packet":42}
            {"event":"ltf_lora_event","eventType":"DOUBLE_TAP","outcome":"armed","receivedMs":200,"eventNumber":38}
            {"event":"ltf_tap_armed","source":"DOUBLE_TAP","receivedMs":200,"packet":42}
            {"event":"ltf_takeoff","source":"DOUBLE_TAP","opened":true,"waveWindowId":1,"tapReceivedMs":200,"receivedMs":3300,"packet":48}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":48,"sentMs":3350,"waveWindowId":1,"aimLatitude":-27,"aimLongitude":152}
            {"event":"ltf_pan_start_ack","mode":"HS","packet":48,"replyMs":3400}
            """);
        var tap=(Element)markers(doc,"Heltec taps received").item(0);
        assertEquals("Double tap 38 · GPS #42 · HS +3200 ms",field(tap,"name"));
        assertEquals("HS start confirmed · GPS #48 · Double tap 38 +3200 ms",
            field((Element)markers(doc,"HS starts acknowledged").item(0),"name"));
    }

    private Document export(String rows) throws Exception {
        var f=folder.newFile("LTF.jsonl"); Files.write(f.toPath(),rows.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var out=new StringWriter(); LtfKml.write(f,out,"LTF");
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new InputSource(new StringReader(out.toString())));
    }

    private static String field(Element e,String tag) { return e.getElementsByTagName(tag).item(0).getTextContent(); }

    private static NodeList markers(Document doc,String folder) {
        NodeList folders=doc.getElementsByTagName("Folder");
        for(int i=0;i<folders.getLength();i++) {
            var f=(Element)folders.item(i);
            if(field(f,"name").equals(folder)) return f.getElementsByTagName("Placemark");
        }
        throw new AssertionError("Missing folder "+folder);
    }

    @Test public void exportsMeasuredHeadingCrossedFixAndEventsWithoutConnectingResetTracks() throws Exception {
        File f=folder.newFile("LTF-example.jsonl");
        Files.write(f.toPath(),"""
            {"event":"ltf_start","mountLatitude":-28,"mountLongitude":153,"landmarkLatitude":-27.999,"landmarkLongitude":153}
            {"event":"gpf_raw","packet":1,"receivedMs":0,"latitude":-28,"longitude":153.001}
            {"event":"gpf_accepted","packet":1}
            {"event":"gpf_raw","packet":99,"receivedMs":250,"rejection":"NOFIX","satellites":0,"rssi":-99,"snr":-2,"missed":1}
            {"event":"gpf_raw","packet":2,"receivedMs":500,"latitude":-28.00001,"longitude":153.001}
            {"event":"gpf_fast_direction","packet":2,"timer":"zoom","direction":"CW","groundKmh":13}
            {"event":"gpf_accepted","packet":2}
            {"event":"gpf_raw","packet":3,"receivedMs":1000,"latitude":-28,"longitude":153.001}
            {"event":"gpf_accepted","packet":3}
            {"event":"ltf_pan_start_sent","mode":"HS","packet":2,"aimLatitude":-28.001,"aimLongitude":153.01,"encoderCount":10,"surferRangeM":100,"headingDeg":90,"signedLeadM":15}
            {"event":"ltf_pan_sample","packet":3,"reason":"HS crossing","encoderCount":21,"target":20,"surferRangeM":100,"headingDeg":90,"aimBearingDeg":89,"signedLeadM":15}
            {"event":"gpf_reset"}
            {"event":"gpf_raw","packet":4,"receivedMs":2000,"latitude":-27,"longitude":153}
            {"event":"gpf_accepted","packet":4}
            {"event":"gpf_raw","packet":5,"receivedMs":2500,"latitude":-27.01,"longitude":153}
            {"event":"gpf_accepted","packet":5}
            """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringWriter out=new StringWriter();LtfKml.write(f,out,"LTF-example");
        var doc=DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new InputSource(new StringReader(out.toString())));
        NodeList ps=doc.getElementsByTagName("Placemark");int raw=0,paths=0;boolean heading=false;
        for(int i=0;i<ps.getLength();i++) {
            var p=(Element)ps.item(i);String label=p.getElementsByTagName("name").item(0).getTextContent();
            if(label.startsWith("Raw GPS #"))raw++;
            if(label.equals("Accepted GPS path")) {
                String[] points=p.getElementsByTagName("coordinates").item(0).getTextContent().trim().split(" +");
                assertEquals(paths++==0?3:2,points.length);
            }
            if(label.equals("HS crossing #3 camera")) {
                heading=true;
                String end=p.getElementsByTagName("coordinates").item(0).getTextContent().split(" ")[1];
                assertTrue(Double.parseDouble(end.split(",")[0])>153);
                assertEquals(-28,Double.parseDouble(end.split(",")[1]),.000001);
            }
        }
        assertTrue(heading);assertEquals(5,raw);assertEquals(2,paths);
        for(String label:new String[]{"Mount","Landmark","GPS bounce #3","Zoom trigger #2","HS crossing #3 crossed target","HS Start sent #2 aim"})
            assertTrue(label,out.toString().contains("<name>"+label+"</name>"));
    }
}
