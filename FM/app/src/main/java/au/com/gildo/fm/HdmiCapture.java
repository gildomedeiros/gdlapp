package au.com.gildo.fm;

import android.content.Context;
import android.hardware.usb.*;
import android.os.Handler;
import android.view.Surface;
import com.serenegiant.opengl.renderer.RendererHolder;
import com.serenegiant.opengl.renderer.RendererHolderCallback;
import com.serenegiant.usb.*;
import com.serenegiant.utils.UVCUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Reads the OTG capture card directly, including on phones that hide USB cameras from Camera2. */
final class HdmiCapture implements USBMonitor.OnDeviceConnectListener {
    interface Output {
        Surface prepare(int width,int height,int fps) throws IOException;
        void start();
        void frame();
        void failed(String reason);
    }

    private final Context context;
    private final Handler worker;
    private final Output output;
    private USBMonitor monitor;
    private UsbDevice selected;
    private UVCCamera camera;
    private RendererHolder renderer;
    private boolean closed;

    HdmiCapture(Context context,Handler worker,Output output) {
        this.context=context;
        this.worker=worker;
        this.output=output;
    }

    static boolean isVideoDevice(UsbDevice device) {
        for(int i=0;i<device.getInterfaceCount();i++)
            if(device.getInterface(i).getInterfaceClass()==UsbConstants.USB_CLASS_VIDEO) return true;
        return false;
    }

    static boolean attached(Context context) {
        UsbManager usb=context.getSystemService(UsbManager.class);
        return usb!=null && usb.getDeviceList().values().stream().anyMatch(HdmiCapture::isVideoDevice);
    }

    void open() throws IOException {
        UsbManager usb=context.getSystemService(UsbManager.class);
        if(usb!=null) for(UsbDevice device:usb.getDeviceList().values()) {
            if(!isVideoDevice(device)) continue;
            if(selected!=null) throw new IOException("Connect one USB video capture device");
            selected=device;
        }
        if(selected==null) throw new IOException("No USB HDMI capture adapter connected");
        UVCUtils.init(context);
        monitor=new USBMonitor(context,this,worker);
        monitor.register();
        monitor.requestPermission(selected);
    }

    private boolean active(UsbDevice device) { return !closed && selected.equals(device); }
    @Override public void onAttach(UsbDevice device) {}
    @Override public void onDeviceOpen(UsbDevice device,USBMonitor.UsbControlBlock control,boolean first) {
        if(!active(device) || camera!=null) return;
        try {
            camera=new UVCCamera(new UVCParam());
            if(camera.open(control)!=0) throw new IOException("USB capture device could not open");
            List<Size> candidates=new ArrayList<>();
            List<Size> modes=camera.getSupportedSizeList();
            if(modes!=null) for(Size mode:modes) {
                if(mode.width>3840 || mode.height>2160 || mode.fps<=0) continue;
                Size candidate=mode.clone();
                if(mode.fpsList!=null) candidate.fps=mode.fpsList.stream().filter(f->f>0 && f<=30)
                    .mapToInt(Integer::intValue).max().orElse(mode.fps);
                if(!LocalVideo.encodable(candidate.width,candidate.height,Math.min(30,candidate.fps))) continue;
                candidates.add(candidate);
            }
            candidates.sort(Comparator.comparingLong(HdmiCapture::score).reversed());
            Size best=null;
            for(Size candidate:candidates) {
                try { camera.setPreviewSize(candidate); best=candidate; break; }
                catch(IllegalArgumentException unsupported) { /* Try the next capture format offered by this adapter. */ }
            }
            if(best==null) throw new IOException("No compatible USB video capture format");
            Surface sink=output.prepare(best.width,best.height,Math.min(30,best.fps));
            renderer=new RendererHolder(best.width,best.height,new RendererHolderCallback() {
                public void onPrimarySurfaceCreate(Surface surface) {}
                public void onPrimarySurfaceDestroy() {}
                public void onFrameAvailable() { output.frame(); }
            });
            renderer.addSlaveSurface(1,sink,true);
            camera.setPreviewDisplay(renderer.getPrimarySurface());
            output.start();
            camera.startPreview();
        } catch(Exception | LinkageError e) { output.failed("HDMI capture: "+e.getMessage()); }
    }

    private static long score(Size size) {
        return (long)size.width*size.height*1000L+Math.min(30,size.fps)*2+(size.type==UVCCamera.UVC_VS_FRAME_MJPEG?1:0);
    }

    @Override public void onCancel(UsbDevice device) { if(active(device)) output.failed("USB capture permission denied"); }
    @Override public void onDetach(UsbDevice device) { if(active(device)) output.failed("USB capture adapter disconnected"); }
    @Override public void onDeviceClose(UsbDevice device,USBMonitor.UsbControlBlock control) { onDetach(device); }
    @Override public void onError(UsbDevice device,USBMonitor.USBException e) { if(active(device)) output.failed(e.getMessage()); }

    void close() {
        closed=true;
        try { if(camera!=null) camera.destroy(); }
        finally {
            try { if(renderer!=null) renderer.release(); }
            finally { if(monitor!=null) monitor.destroy(); }
        }
    }
}
