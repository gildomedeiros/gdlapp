package au.com.gildo.fm;

import android.net.Network;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.function.*;

/** Canon CCAPI v100 on the selected camera's Wi-Fi route. Never retries a POST implicitly. */
final class LtfCanonPhotoLink implements LtfBurstCamera.Exchange {
    private final Supplier<Network> route;
    private final String base;
    LtfCanonPhotoLink(String host,int port,Supplier<Network> route) {
        base="http://"+host+":"+port+"/ccapi/ver100";
        this.route=route;
    }
    public JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed,Runnable beforeBodyWrite) throws Exception {
        Network n=route.get();
        if(n==null) throw new IOException("Waiting for Canon Wi-Fi");
        return exchange((HttpURLConnection)n.openConnection(new URL(base+path)),method,path,body,allowed,beforeBodyWrite);
    }

    static JSONObject exchange(HttpURLConnection c,String method,String path,JSONObject body,
                               BooleanSupplier allowed,Runnable beforeBodyWrite) throws Exception {
        try {
            c.setConnectTimeout(1200); c.setReadTimeout(1500);
            c.setUseCaches(false); c.setInstanceFollowRedirects(false); c.setRequestMethod(method);
            if(!allowed.getAsBoolean()) throw new IOException("Burst request expired");
            if(body!=null) {
                byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true); c.setFixedLengthStreamingMode(bytes.length);
                c.setRequestProperty("Content-Type","application/json");
                c.connect();
                try(OutputStream out=c.getOutputStream()) {
                    if(!allowed.getAsBoolean()) throw new IOException("Burst request expired");
                    beforeBodyWrite.run();
                    out.write(bytes);
                }
            }
            int code=c.getResponseCode();
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream in=code==200?c.getInputStream():c.getErrorStream()) {
                byte[] buf=new byte[512]; int len;
                while(in!=null && (len=in.read(buf))!=-1) {
                    if(bytes.size()+len>8192) throw new IOException("Canon response too large");
                    bytes.write(buf,0,len);
                }
            }
            String result=bytes.toString("UTF-8");
            if(code!=200) {
                String failure=method+" "+path+" · HTTP "+code+" "+result;
                if(!path.equals(LtfBurstCamera.SHUTTER)) {
                    var error=CameraRecording.HttpError.fromResponse(code,result);
                    if(error.detail.equalsIgnoreCase("Mode not supported"))
                        throw new LtfBurstCamera.SetupRequiresAction("Select a still-photo mode on the Canon. "+failure);
                    if(code==401 || code==403 || code==404 || code==405 || code==501)
                        throw new LtfBurstCamera.SetupRequiresAction(failure);
                }
                throw new IOException(failure);
            }
            return result.trim().isEmpty()?new JSONObject():new JSONObject(result);
        } finally { c.disconnect(); }
    }
}
