package com.gdl.loratester;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

final class SessionLog implements AutoCloseable {
    final String name, kmlName;
    private final KmlLog kml;
    private final Map<String,KmlLog> deviceKml = new LinkedHashMap<>();
    private final Context context;
    private final String stem;
    private final String source;
    private final FileOutputStream stream;
    private final ParcelFileDescriptor descriptor;
    private long record=0;
    SessionLog(Context context) throws IOException {
        this(context,"lora");
    }
    SessionLog(Context context,String source) throws IOException {
        this.source=source;
        this.context=context;
        stem="lora_tester_"+source+"_"+DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss_SSS").format(LocalDateTime.now())+"_"+UUID.randomUUID().toString().substring(0,8);
        name=stem+".jsonl";
        ContentValues values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        values.put(MediaStore.MediaColumns.MIME_TYPE,"application/x-ndjson");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/lora_tester/");
        Uri uri=context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
        if(uri==null) throw new IOException("Cannot create Downloads/lora_tester log");
        descriptor=context.getContentResolver().openFileDescriptor(uri,"w");
        if(descriptor==null) throw new IOException("Cannot open session log");
        stream=new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
        try {
            kml=source.equals("lora_wifi")?null:new KmlLog(context,stem,source);
            kmlName=kml==null?"":kml.name;
        }
        catch(Exception e) { stream.close();throw e; }
    }
    JSONObject entry(String kind,long wall,long monotonic) {
        JSONObject obj=new JSONObject();
        put(obj,"record",++record); put(obj,"kind",kind);
        put(obj,"source",source);
        put(obj,"phone_timestamp",Instant.ofEpochMilli(wall).toString());
        put(obj,"phone_epoch_ms",wall); put(obj,"elapsed_realtime_ns",monotonic);
        return obj;
    }
    static void put(JSONObject object,String key,Object value) {
        if(value instanceof Double && !Double.isFinite((Double)value))value=value.toString();
        if(value instanceof Float && !Float.isFinite((Float)value))value=value.toString();
        try { object.put(key,value); } catch(Exception e) { throw new IllegalArgumentException(e); }
    }
    void write(JSONObject obj) throws IOException {
        try {
            stream.write((obj.toString()+"\n").getBytes(StandardCharsets.UTF_8));
            stream.flush();stream.getFD().sync();
            if(kml!=null) {
                kml.write(obj);
            } else if(obj.has("device_id") && !obj.optString("classification").equals("duplicate_tap")) {
                String id=obj.optString("device_id");
                KmlLog device=deviceKml.get(id);
                if(device==null) {
                    device=new KmlLog(context,stem+"_device-"+id,source);
                    deviceKml.put(id,device);
                }
                device.write(obj);
            } else if(obj.optString("kind").startsWith("wifi_") && !obj.optString("kind").equals("wifi_hello_sent")
                    || obj.optString("classification").equals("receiver_status")) {
                for(KmlLog device : deviceKml.values()) device.write(obj);
            }
        }
        catch(IOException e) { throw new IllegalStateException("Log write failed; capture stopped",e); }
    }
    String wifiFiles() {
        StringJoiner files=new StringJoiner("\n");
        for(KmlLog device : deviceKml.values()) files.add(device.name);
        files.add("Session JSONL: "+name);
        return "Downloads/lora_tester/\n"+files;
    }
    void event(String kind,String detail) throws IOException {
        JSONObject obj=entry(kind,System.currentTimeMillis(),SystemClock.elapsedRealtimeNanos());
        put(obj,"detail",detail); write(obj); sync();
    }
    void raw(byte[] bytes,int size,long chunk,long wall,long mono) throws IOException {
        JSONObject obj=entry("usb_chunk",wall,mono);
        put(obj,"chunk",chunk); put(obj,"byte_count",size);
        put(obj,"raw_base64",Base64.encodeToString(bytes,0,size,Base64.NO_WRAP));
        put(obj,"text",new String(bytes,0,size,StandardCharsets.UTF_8)); write(obj);
    }
    void sync() throws IOException {
        try { stream.flush(); stream.getFD().sync(); }
        catch(IOException e) { throw new IllegalStateException("Log storage failed; capture stopped",e); }
    }
    public void close() throws IOException {
        try { sync(); } finally {
            try { stream.close(); } finally {
                if(kml!=null) kml.close();
                IOException failure=null;
                for(KmlLog device : deviceKml.values()) {
                    try { device.close(); } catch(IOException e) {
                        if(failure==null) failure=e;
                        else failure.addSuppressed(e);
                    }
                }
                if(failure!=null) throw failure;
            }
        }
    }
}
