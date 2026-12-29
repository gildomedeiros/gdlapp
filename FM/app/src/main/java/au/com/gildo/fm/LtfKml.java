package au.com.gildo.fm;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.*;

/** Export after motor shutdown. Stream the private JSONL so a long ride does not grow the tracking heap. */
final class LtfKml {
    private enum Layer { ROUTE, RAW, MOTOR, EVENTS }
    static void write(File source, Writer out, String name) throws IOException {
        Kml.open(out,name,"LTF GPS inputs, commanded pan targets and measured camera headings. A heading line reaches the surfer's range.");
        Kml.style(out,"raw","ffffaf40");
        Kml.style(out,"event","ff0099ff");
        Kml.style(out,"heltecTap","ff00cc33");
        Kml.style(out,"hsConfirmed","ffff6600");
        Kml.lineStyle(out,"route","ff228855");
        Kml.lineStyle(out,"heading","ffff5500");
        Kml.lineStyle(out,"aim","ff0077cc");
        var takeoffs=new LtfKmlTakeoffs();
        for (Layer layer:Layer.values()) {
            out.write("<Folder><name>"+switch(layer) {
                case ROUTE -> "Mount, landmark and accepted GPS path";
                case RAW -> "Raw GPS fixes";
                case MOTOR -> "Pan starts, aim targets and encoder headings";
                case EVENTS -> "GPS bounces and opposite-direction zoom triggers";
            }+"</name>\n");
            renderLayer(source,out,layer,layer==Layer.EVENTS?takeoffs:null);
            out.write("</Folder>\n");
        }
        takeoffs.write(out);
        Kml.close(out);
    }

    private static void renderLayer(File file,Writer out,Layer layer,LtfKmlTakeoffs takeoffs) throws IOException {
        boolean path=false;
        GoTo.Point pivot=null,raw=null,previous=null,before=null;
        long rawId=-1,acceptedId=-1,rawTime=0,previousTime=0,beforeTime=0;
        String segment="";
        try(var in=Files.newBufferedReader(file.toPath(),StandardCharsets.UTF_8)) {
            String line;
            while((line=in.readLine())!=null) {
                // Skip high-volume protocol messages without parsing their payloads.
                if(line.contains("\"event\":\"gti_")) continue;
                JSONObject j;
                try { j=new JSONObject(line); } catch(JSONException malformed) { continue; }
                String e=j.optString("event");
                if(e.equals("ltf_replay_source")) segment=" ["+j.optString("sourceRun")+"]";
                if(takeoffs!=null) takeoffs.observe(e,j,segment,acceptedId,previous);
                if(e.equals("ltf_start")||e.equals("ltf_replay_start")||e.equals("gpf_reset")||e.equals("ltf_replay_source")) {
                    if(path) { endPath(out); path=false; }
                    raw=previous=before=null; rawId=acceptedId=-1;
                    if(e.equals("gpf_reset")||e.equals("ltf_replay_source")) continue;
                    JSONArray s=j.optJSONArray("settings");
                    pivot=point(j,"mountLatitude","mountLongitude");
                    if(pivot==null) pivot=point(s,8,9);
                    var landmark=point(j,"landmarkLatitude","landmarkLongitude");
                    if(landmark==null) landmark=point(s,18,19);
                    if(layer==Layer.ROUTE) {
                        mark(out,"Mount"+segment,pivot,"Recorded mount position");
                        mark(out,"Landmark"+segment,landmark,"Calibration landmark");
                    }
                    continue;
                }
                long id=j.optLong("packet",-1);
                if(e.equals("gpf_raw")) {
                    rawId=id; raw=point(j,"latitude","longitude");rawTime=j.optLong("receivedMs");
                    if(layer==Layer.RAW && raw!=null)
                        Kml.placemark(out,"Raw GPS #"+id+segment,"raw",raw,"Receipt "+rawTime+" ms"+(j.isNull("rejection")?"":" · "+j.optString("rejection")));
                } else if(e.equals("gpf_accepted") && raw!=null && rawId==id) {
                    if(layer==Layer.ROUTE && previous!=null) {
                        if(!path) {
                            out.write("<Placemark><name>Accepted GPS path"+Kml.escape(segment)+"</name><styleUrl>#route</styleUrl><LineString><coordinates>");
                            coordinate(out,previous);path=true;
                        }
                        coordinate(out,raw);
                    }
                    if(previous==null || !same(previous,raw)) {
                        if(layer==Layer.EVENTS && before!=null && same(before,raw) && rawTime>=beforeTime && rawTime-beforeTime<=5000)
                            mark(out,"GPS bounce #"+id+segment,raw,"Returned to an earlier coordinate within 5 s");
                        before=previous;beforeTime=previousTime;
                    }
                    previous=raw;previousTime=rawTime;acceptedId=id;
                } else if(layer==Layer.EVENTS && e.equals("gpf_fast_direction") && id==rawId
                        && (j.optBoolean("zoomRenewed") || "zoom".equals(j.optString("timer")))) {
                    mark(out,"Zoom trigger #"+id+segment,raw,"Opposite "+j.optString("direction")+" at "+j.optDouble("groundKmh")+" km/h. Optical change is not confirmed by this event.");
                } else if(layer==Layer.MOTOR && pivot!=null) {
                    boolean start=e.equals("ltf_pan_start_sent");
                    if(!start && !e.equals("ltf_pan_sample")) continue;
                    String label=(start?j.optString("mode")+" Start sent":j.optString("reason"))+" #"+id+segment;
                    String details="Encoder "+j.optString("encoderCount")+" · target "+j.optString("target")+" · signed lead "+j.optString("signedLeadM")+" m";
                    var aim=point(j,"aimLatitude","aimLongitude");
                    if(start && aim!=null) {
                        mark(out,label,aim,details);
                        Kml.line(out,label+" aim","aim",pivot,aim,details);
                    }
                    double h=j.optDouble("headingDeg"),r=j.optDouble("surferRangeM");
                    if(Double.isFinite(h)&&Double.isFinite(r)&&r>0) {
                        Kml.line(out,label+" camera","heading",pivot,Geo.destination(pivot,h,r),details+" · measured heading "+h+"°");
                        double a=j.optDouble("aimBearingDeg");
                        if(Double.isFinite(a) && "HS crossing".equals(j.optString("reason")))
                            Kml.line(out,label+" crossed target","aim",pivot,Geo.destination(pivot,a,r),details);
                    }
                }
            }
        }
        if(path) endPath(out);
    }

    static GoTo.Point point(JSONObject j,String lat,String lon) {
        return point(j.optDouble(lat),j.optDouble(lon));
    }
    private static GoTo.Point point(JSONArray a,int lat,int lon) {
        return a==null?null:point(a.optDouble(lat),a.optDouble(lon));
    }
    private static GoTo.Point point(double lat,double lon) {
        return Geo.valid(lat,lon)?new GoTo.Point(lat,lon,Double.NaN):null;
    }
    private static boolean same(GoTo.Point a,GoTo.Point b) { return a.lat()==b.lat() && a.lon()==b.lon(); }
    private static void coordinate(Writer w,GoTo.Point p) throws IOException { w.write(p.lon()+","+p.lat()+" "); }
    private static void endPath(Writer w) throws IOException { w.write("</coordinates></LineString></Placemark>\n"); }
    private static void mark(Writer w,String name,GoTo.Point p,String detail) throws IOException {
        if(p!=null) Kml.placemark(w,name,"event",p,detail);
    }
}
