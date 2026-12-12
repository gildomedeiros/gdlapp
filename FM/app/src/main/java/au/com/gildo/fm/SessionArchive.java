package au.com.gildo.fm;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Reads raw receiver events once. Historical tracking decisions are never input. */
final class SessionArchive {
    interface Open { InputStream open() throws IOException; }
    record Entry(String path, Open input) {}
    record Geometry(GoTo.Point mount, GoTo.Point landmark) {
        private static GoTo.Point point(String lat,String lon,String height) {
            var p=new GoTo.Point(Double.parseDouble(lat),Double.parseDouble(lon),Double.parseDouble(height));
            if(!Geo.valid(p.lat(),p.lon()) || !Double.isFinite(p.elevation())) throw new IllegalArgumentException("Invalid geometry");
            return p;
        }
        void validateRange() throws IOException {
            double range=Geo.distance(mount.lat(),mount.lon(),landmark.lat(),landmark.lon());
            if(!Double.isFinite(range) || range<0.1 || range>2000) throw new IOException("Recorded landmark range outside 0.1–2000 m");
        }

        void overwrite(String[] values) {
            values[MountCoordinates.LATITUDE]=Double.toString(mount.lat());
            values[MountCoordinates.LONGITUDE]=Double.toString(mount.lon());
            values[LandmarkCalibration.PIVOT_ELEVATION]=Double.toString(mount.elevation());
            values[LandmarkCalibration.LANDMARK_LAT]=Double.toString(landmark.lat());
            values[LandmarkCalibration.LANDMARK_LON]=Double.toString(landmark.lon());
            values[LandmarkCalibration.LANDMARK_HEIGHT]=Double.toString(landmark.elevation());
        }

        GoTo.Reference pointing(GoTo.Reference calibrated) {
            var angles=LandmarkCalibration.calculate(mount,landmark);
            return new GoTo.Reference(mount,angles.bearing(),angles.elevation(),calibrated.pan(),calibrated.tilt(),
                calibrated.panSign(),calibrated.tiltSign());
        }

        static Geometry header(JSONArray s) throws Exception {
            return new Geometry(point(s.getString(8),s.getString(9),s.getString(10)),
                point(s.getString(18),s.getString(19),s.getString(20)));
        }
        static GoTo.Point setting(JSONObject s,String position,String height) throws Exception {
            String[] xy=s.getString(position).split(",");
            return point(xy[0].trim(),xy[1].trim(),s.getString(height));
        }
        static Geometry settings(JSONObject doc) throws Exception {
            JSONObject s=doc.getJSONObject("settings");
            return new Geometry(setting(s,"Mount coordinates","Pivot elevation (m)"),
                                setting(s,"Landmark coordinates","Landmark elevation (m)"));
        }
    }
    record Raw(long time,Long id,LoRaTelemetry gps,String rejection,Double lat,Double lon,Long sender,Long deviceId) {}
    static final class Run {
        final String path,id;
        final long wall,press;
        final List<Raw> raw=new ArrayList<>();
        String geometrySource;
        Geometry geometry;
        long stop=-1;
        Run(String path,JSONObject header) throws Exception {
            this.path=path; id=header.getString("run");wall=header.getLong("wallTimeMs");press=header.getLong("pressMs");
            try {geometry=Geometry.header(header.getJSONArray("settings")); geometrySource="run_start";} catch(Exception missing) { /* try folder settings */ }
        }
        long origin(){return Math.min(press,raw.get(0).time());}
        long duration(){return Math.max(stop,raw.get(raw.size()-1).time())-origin();}
    }
    private static String parent(String path){int i=path.lastIndexOf('/'); return i<0?"":path.substring(0,i);}
    private static BufferedReader reader(Entry e) throws IOException {
        InputStream in=e.input.open();
        if(in==null) throw new IOException("Cannot open "+e.path);
        return new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8),65536);
    }
    private static Raw raw(JSONObject e) throws Exception {
        long at=e.getLong("receivedMs");
        Long id=e.isNull("packet")?null:e.getLong("packet");
        Long deviceId=LoRaTelemetry.optionalCounter(e.optString("deviceId",""));
        Long sender=e.isNull("senderMs")?null:e.getLong("senderMs");
        Double lat=e.isNull("latitude")?null:e.getDouble("latitude"),lon=e.isNull("longitude")?null:e.getDouble("longitude");
        if(!e.getBoolean("receiverAccepted"))
            return new Raw(at,id,null,e.optString("rejection","Receiver rejected"),lat,lon,sender,deviceId);
        if(id==null||sender==null||lat==null||lon==null) throw new IOException("Incomplete accepted GPS record");
        LoRaTelemetry packet=LoRaTelemetry.parse("RX,GPS,"+id+","+sender+","+lat+","+lon+",1,0,0,0,0");
        return new Raw(at,id,packet,null,lat,lon,sender,deviceId);
    }
    static List<Run> load(List<Entry> entries,BooleanSupplier active,GoTo.Trace log) throws IOException {
        Map<String,Run> runs=new LinkedHashMap<>();
        Map<String,Geometry> defaults=new HashMap<>();
        for(Entry file:entries) {
            if(!active.getAsBoolean()) throw new InterruptedIOException("Replay stopped");
            String path=file.path(), base=path.substring(path.lastIndexOf('/')+1);
            String result="Supporting file";
            int bad=0;
            try {
                if(base.equalsIgnoreCase("FM-settings.json")) {
                    try(var r=reader(file)) {
                        StringBuilder s=new StringBuilder();String line;
                        while((line=r.readLine())!=null) s.append(line);
                        defaults.put(parent(path),Geometry.settings(new JSONObject(s.toString())));
                        result="Geometry fallback";
                    }
                } else if(base.toLowerCase(Locale.ROOT).endsWith(".jsonl")) {
                    Run run=null;
                    try(var r=reader(file)) {
                        String line;
                        while((line=r.readLine())!=null) {
                            if(!active.getAsBoolean()) throw new InterruptedIOException("Replay stopped");
                            if(!(line.contains("\"run_start\"")||line.contains("\"live_gps_raw_fix\"")||
                                 line.contains("\"live_stop_requested\""))) continue;
                            try {
                                JSONObject e=new JSONObject(line);
                                switch(e.getString("event")) {
                                    case "run_start" -> {if("Live Tracking".equals(e.optString("button"))) run=new Run(path,e);}
                                    case "live_gps_raw_fix" -> {if(run!=null&&run.id.equals(e.optString("run"))) run.raw.add(raw(e));}
                                    case "live_stop_requested" -> {if(run!=null&&run.id.equals(e.optString("run"))) run.stop=e.optLong("pressMs",e.optLong("elapsedMs",-1));}
                                }
                            } catch(Exception malformed){bad++;}
                        }
                    }
                    if(run!=null && !run.raw.isEmpty()) {
                        Run old=runs.get(run.id);
                        if(old==null || run.raw.size()>old.raw.size()){
                            runs.put(run.id,run);
                            result=old==null?"Live Tracking":"Longer copy replaces "+old.path;
                        } else result="Duplicate of "+old.path;
                    } else if(run!=null) result="No raw GPS events";
                }
            } catch(InterruptedIOException e) {throw e;}
              catch(Exception failure){result="Unreadable: "+failure.getMessage();}
            log.event("replay_file","file",path,"result",result,"malformedEvents",bad);
        }
        List<Run> ordered=new ArrayList<>();
        for(Run run:runs.values()) {
            String dir=parent(run.path);
            if(run.geometry==null) {
                while(!defaults.containsKey(dir)&&!dir.isEmpty()) dir=parent(dir);
                run.geometry=defaults.get(dir);
                run.geometrySource=(dir.isEmpty()?"":dir+"/")+"FM-settings.json";
            }
            if(run.geometry==null){log.event("replay_run_skipped","sourceRun",run.id,"file",run.path,"reason","Missing mount or landmark");continue;}
            run.raw.sort(Comparator.comparingLong(Raw::time));
            ordered.add(run);
        }
        ordered.sort(Comparator.comparingLong((Run r)->r.wall).thenComparing(r->r.path));
        return ordered;
    }
}
