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
    public JSONObject call(String method,String path,JSONObject body,BooleanSupplier allowed) throws Exception {
        Network n=route.get();
        if(n==null) throw new IOException("Waiting for Canon Wi-Fi");
        HttpURLConnection c=(HttpURLConnection)n.openConnection(new URL(base+path));
        try {
            c.setConnectTimeout(1200); c.setReadTimeout(1500);
            c.setUseCaches(false); c.setInstanceFollowRedirects(false); c.setRequestMethod(method);
            if(!allowed.getAsBoolean()) throw new IOException("Burst request expired");
            if(body!=null) {
                byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true); c.setFixedLengthStreamingMode(bytes.length);
                c.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=c.getOutputStream()) {
                    if(!allowed.getAsBoolean()) throw new IOException("Burst request expired");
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
            if(code!=200) throw new IOException(method+" "+path+" · HTTP "+code+" "+result);
            return result.trim().isEmpty()?new JSONObject():new JSONObject(result);
        } finally { c.disconnect(); }
    }
}
