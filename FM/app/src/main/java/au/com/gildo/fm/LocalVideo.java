package au.com.gildo.fm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.*;
import android.os.*;
import android.util.Size;
import android.view.Surface;
import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

/** Records local MP4 clips on the video worker, keeping the capture input open across clips. */
final class LocalVideo {
    private final Context context;
    private final HandlerThread thread=new HandlerThread("FM video capture");
    private final Handler worker;
    private final CameraLog log;
    private final Runnable changed;
    private volatile long wanted=-1;
    private volatile VideoInput lastInput;
    private volatile ConnectionFlag flag=ConnectionFlag.idle("Idle");
    private Run run;

    LocalVideo(Context context,Runnable changed) {
        this.context=context;
        this.changed=changed;
        log=new CameraLog(context,"FM-Video-");
        thread.start();
        worker=new Handler(thread.getLooper());
    }

    ConnectionFlag status(VideoInput input) { return input==lastInput?flag:ConnectionFlag.idle(input.label+" · Idle"); }
    private void status(ConnectionFlag value) { flag=value; changed.run(); }

    void start(long id,VideoInput input,int rotation,boolean audio,int clipMinutes,String blocked) {
        wanted=id;
        lastInput=input;
        status(ConnectionFlag.pending(input.label+" · Starting"));
        worker.post(()->{
            if(wanted!=id) return;
            run=new Run(id,input,audio,clipMinutes);
            log.record("local_video_requested","trackingPressMs",id,"input",input.label,"clipLimitMinutes",clipMinutes);
            try {
                if(blocked!=null) throw new IOException(blocked);
                if(input==VideoInput.HDMI) {
                    run.hdmi=new HdmiCapture(context,worker,run);
                    run.hdmi.open();
                } else run.openPhone(rotation);
            } catch(Exception | LinkageError e) { run.failed(e.toString()); }
        });
    }

    void stop(long id,Runnable finished) {
        if(wanted==id) wanted=-1;
        worker.post(()->{
            if(run!=null && run.id==id) run.finish(null);
            finished.run();
        });
    }

    void close(Runnable finished) {
        wanted=-1;
        worker.post(()->{
            try { if(run!=null) run.finish(null); }
            finally { thread.quitSafely(); finished.run(); }
        });
    }

    private static int bitrate(int w,int h,int fps) {
        return Math.max(2_000_000, (int)Math.min(60_000_000,(long)w*h*fps/5));
    }

    static boolean encodable(int w,int h,int fps) {
        MediaFormat f=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
        f.setInteger(MediaFormat.KEY_BIT_RATE,bitrate(w,h,fps));
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        return new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(f)!=null;
    }

    private final class Run implements HdmiCapture.Output {
        final long id;
        final VideoInput input;
        final boolean allowAudio;
        private final int clipMinutes;
        private final VideoClipTimer timer;
        private volatile AtomicBoolean clipFrames;
        private volatile long lastFrame;
        private int orientation,width,height,fps,clipNumber;
        private String format="",sound="video only",lastSavedPath="";
        private CameraDevice phone;
        private CameraCaptureSession session;
        private HdmiCapture hdmi;
        private MediaRecorder recorder;
        private Surface sink;
        private VideoFile file;
        private boolean ended,clipFinished;

        Run(long id,VideoInput input,boolean audio,int clipMinutes) {
            this.id=id;
            this.input=input;
            allowAudio=audio;
            this.clipMinutes=clipMinutes;
            timer=new VideoClipTimer(clipMinutes,this::active,this::saveForRollover,this::startNextClip);
        }
        boolean active() { return !ended && wanted==id; }

        @SuppressLint("MissingPermission")
        void openPhone(int rotation) throws Exception {
            CameraManager manager=context.getSystemService(CameraManager.class);
            for(String cameraId:manager.getCameraIdList()) {
                CameraCharacteristics info=manager.getCameraCharacteristics(cameraId);
                if(!Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(info.get(CameraCharacteristics.LENS_FACING))) continue;
                StreamConfigurationMap modes=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if(modes==null) continue;
                Size best=null;
                Size[] sizes=modes.getOutputSizes(MediaRecorder.class);
                if(sizes!=null) for(Size size:sizes) {
                    int w=size.getWidth(),h=size.getHeight();
                    if(w>3840 || h>2160 || (best!=null && w*h<=best.getWidth()*best.getHeight())) continue;
                    long duration=modes.getOutputMinFrameDuration(MediaRecorder.class,size);
                    if(duration<=34_000_000 && encodable(w,h,30)) best=size;
                }
                if(best==null) continue;
                Integer sensor=info.get(CameraCharacteristics.SENSOR_ORIENTATION);
                orientation=((sensor==null?0:sensor)-rotation+360)%360;
                prepare(best.getWidth(),best.getHeight(),30);
                manager.openCamera(cameraId,new CameraDevice.StateCallback() {
                    public void onOpened(CameraDevice device) {
                        if(!active()) { device.close(); return; }
                        phone=device;
                        try { configurePhone(); } catch(Exception e) { failed(e.toString()); }
                    }
                    public void onDisconnected(CameraDevice device) { device.close(); failed("Phone camera disconnected"); }
                    public void onError(CameraDevice device,int error) { device.close(); failed("Phone camera error "+error); }
                },worker);
                return;
            }
            throw new IOException("No rear phone camera with a supported recording size");
        }

        private void configurePhone() throws CameraAccessException {
            CaptureRequest.Builder record=phone.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            record.addTarget(sink);
            phone.createCaptureSession(Collections.singletonList(sink),new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession configured) {
                    if(!active()) { configured.close(); return; }
                    session=configured;
                    try {
                        start();
                        configured.setRepeatingRequest(record.build(),new CameraCaptureSession.CaptureCallback() {
                            @Override public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest r,TotalCaptureResult result) { frame(); }
                        },worker);
                    } catch(Exception e) { failed(e.toString()); }
                }
                public void onConfigureFailed(CameraCaptureSession s) { failed("Phone camera rejected the recording configuration"); }
            },worker);
        }

        private AudioDeviceInfo usbAudio() {
            AudioManager audio=context.getSystemService(AudioManager.class);
            for(AudioDeviceInfo device:audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                int type=device.getType();
                if(type==AudioDeviceInfo.TYPE_USB_DEVICE || type==AudioDeviceInfo.TYPE_USB_HEADSET)
                    return device;
            }
            return null;
        }

        @Override public Surface prepare(int width,int height,int fps) throws IOException {
            if(!active()) throw new IOException("Tracking ended");
            this.width=width;
            this.height=height;
            this.fps=fps;
            if(clipMinutes>0) {
                sink=MediaCodec.createPersistentInputSurface();
                if(sink==null) throw new IOException("Could not create a recording surface for timed clips");
            }
            openClip();
            return sink;
        }

        private void openClip() throws IOException {
            clipFinished=false;
            clipNumber++;
            file=new VideoFile(context,input,id);
            sound="video only";
            AudioDeviceInfo usb=input==VideoInput.HDMI && allowAudio && Build.VERSION.SDK_INT>=28?usbAudio():null;
            boolean audio=allowAudio && (input==VideoInput.PHONE || usb!=null);
            if(audio) {
                try { prepareEncoder(true,usb); return; }
                catch(IOException | RuntimeException unavailable) {
                    log.error("local_video_audio_setup_failed",unavailable,"trackingPressMs",id,"input",input.label);
                    if(recorder!=null) { recorder.release(); recorder=null; }
                    sound="video only";
                }
            }
            prepareEncoder(false,null);
        }

        private void prepareEncoder(boolean audio,AudioDeviceInfo usb) throws IOException {
            recorder=Build.VERSION.SDK_INT>=31?new MediaRecorder(context):new MediaRecorder();
            if(audio) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setOutputFile(file.descriptor.getFileDescriptor());
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(width,height);
            recorder.setVideoFrameRate(fps);
            recorder.setVideoEncodingBitRate(bitrate(width,height,fps));
            if(audio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioSamplingRate(48_000);
                recorder.setAudioEncodingBitRate(128_000);
                sound=usb==null?"phone mic":"USB audio";
            }
            recorder.setOrientationHint(orientation);
            recorder.setOnErrorListener((r,what,extra)->{ if(r==recorder) failed("Recorder error "+what+"/"+extra); });
            recorder.setOnInfoListener((r,what,extra)->{
                if(r!=recorder) return;
                if(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                    what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) failed("Recorder limit reached");
            });
            if(clipMinutes>0) recorder.setInputSurface(sink);
            recorder.prepare();
            if(Build.VERSION.SDK_INT>=28 && usb!=null && !recorder.setPreferredDevice(usb)) throw new IOException("USB audio input unavailable");
            if(clipMinutes==0) sink=recorder.getSurface();
            format=width+"×"+height+" @ "+fps+" fps";
        }

        @Override public void start() {
            if(!active()) throw new IllegalStateException("Tracking ended");
            recorder.start();
            clipFrames=new AtomicBoolean();
            lastFrame=SystemClock.elapsedRealtime();
            worker.postDelayed(checkFrames,5000);
            timer.started(worker::postDelayed);
        }

        @Override public void frame() {
            AtomicBoolean frames=clipFrames;
            if(frames==null) return;
            lastFrame=SystemClock.elapsedRealtime();
            if(frames.compareAndSet(false,true)) worker.post(()->{
                if(!active() || frames!=clipFrames) return;
                status(ConnectionFlag.good(input.label+" · "+format));
                log.record("local_video_started","trackingPressMs",id,"input",input.label,"clipNumber",clipNumber,
                    "format",format,"audio",sound,"file","Movies/FM/"+file.name);
            });
        }

        private final Runnable checkFrames=new Runnable() {
            public void run() {
                if(!active()) return;
                if(SystemClock.elapsedRealtime()-lastFrame>=5000) failed("No video frames for 5 seconds");
                else worker.postDelayed(this,1000);
            }
        };

        @Override public void failed(String reason) { if(!ended && run==this) finish(reason==null?"Video input failed":reason); }

        private boolean saveForRollover() {
            status(ConnectionFlag.pending(input.label+" · Switching clips"));
            if(finishClip(null,true)) return true;
            finish(null);
            return false;
        }

        private void startNextClip() {
            try {
                status(ConnectionFlag.pending(input.label+" · Starting next clip"));
                openClip();
                if(active()) start();
            } catch(IOException | RuntimeException e) { failed(e.toString()); }
        }

        private boolean finishClip(String reason,boolean atLimit) {
            clipFinished=true;
            timer.cancel();
            worker.removeCallbacks(timer);
            worker.removeCallbacks(checkFrames);
            AtomicBoolean frames=clipFrames;
            clipFrames=null;
            boolean saved=false;
            try {
                if(frames!=null) {
                    recorder.stop();
                    saved=file.hasVideoSample();
                    if(!saved && reason==null && (atLimit || frames.get())) reason="Clip contains no video frames";
                }
            } catch(RuntimeException e) { if(reason==null) reason="No complete video clip · "+e.getMessage(); }
            try {
                if(recorder!=null) recorder.release();
            } catch(RuntimeException e) { if(reason==null) reason=e.toString(); }
            finally {
                recorder=null;
                if(file!=null) try { file.finish(saved); }
                catch(Exception e) { reason=e.toString(); saved=false; }
            }
            String path=saved?"Movies/FM/"+file.name:"";
            if(saved) lastSavedPath=path;
            file=null;
            log.record("local_video_finished","trackingPressMs",id,"input",input.label,"clipNumber",clipNumber,
                "file",path,"format",format,"clipLimitReached",atLimit,"reason",reason);
            if(reason!=null) status(ConnectionFlag.failed(input.label+" · "+reason));
            else status(ConnectionFlag.idle(lastSavedPath.isEmpty()?"Stopped before first frame":"Saved · "+lastSavedPath));
            return saved && reason==null;
        }

        void finish(String reason) {
            if(ended) return;
            ended=true;
            if(!clipFinished) finishClip(reason,false);
            try {
                if(session!=null) session.close();
                if(phone!=null) phone.close();
                if(hdmi!=null) hdmi.close();
            } catch(RuntimeException e) { status(ConnectionFlag.failed(input.label+" · "+e)); }
            finally {
                run=null;
                if(sink!=null) sink.release();
            }
        }
    }
}
