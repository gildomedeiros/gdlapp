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
    @Test public void exportsMeasuredHeadingCrossedFixAndEventsWithoutConnectingResetTracks() throws Exception {
        File f=folder.newFile("LTF-example.jsonl");
        Files.write(f.toPath(),"""
            {"event":"ltf_start","mountLatitude":-28,"mountLongitude":153,"landmarkLatitude":-27.999,"landmarkLongitude":153}
            {"event":"gpf_raw","packet":1,"receivedMs":0,"latitude":-28,"longitude":153.001}
            {"event":"gpf_accepted","packet":1}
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
