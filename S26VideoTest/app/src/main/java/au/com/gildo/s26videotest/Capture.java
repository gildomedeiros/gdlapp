package au.com.gildo.s26videotest;

import android.annotation.SuppressLint;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.usb.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Range;
import android.view.Surface;
import com.serenegiant.opengl.renderer.RendererHolder;
import com.serenegiant.opengl.renderer.RendererHolderCallback;
import com.serenegiant.usb.*;
import com.serenegiant.utils.UVCUtils;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.function.Consumer;

final class Capture implements USBMonitor.OnDeviceConnectListener {
    private static final int DISPLAY = 1, ENCODER = 2;
    private static final String FOLDER = "Movies/S26 Video Test";

    record Mode(int type, int width, int height, int fps, int interval) {
        double rate() { return interval > 0 ? 10_000_000.0 / interval : fps; }
        @Override public String toString() {
            String format = switch (type) {
                case -1 -> "Rear";
                case UVCCamera.UVC_VS_FRAME_MJPEG -> "MJPEG";
                case UVCCamera.UVC_VS_FRAME_UNCOMPRESSED -> "YUY2";
                default -> "UVC type " + type;
            };
            String speed = Math.abs(rate() - fps) > 0.009
                    ? String.format(Locale.US, "%.2f fps", rate()) : fps + " fps";
            return format + " " + width + "×" + height + " @ " + speed;
        }
    }

    record State(boolean hdmi, List<Mode> modes, Mode defaultMode, String status,
                 boolean hasSurface, boolean recording, boolean canRecord,
                 Uri lastClip, int width, int height) {}

    private final Context context;
    private final Handler worker;
    private final Consumer<State> observer;
    private final java.util.function.BiConsumer<String, Boolean> clipFinished;
    private final UsbManager usb;
    private final File logFile;
    private final DownloadLog downloadLog;
    private boolean publicLogUnavailable;
    private boolean hdmi, closed;
    private USBMonitor monitor;
    private UsbDevice device;
    private UVCCamera uvc;
    private CameraDevice rear;
    private CameraCaptureSession session;
    private Surface screen;
    private Stream stream;
    private List<Mode> modes = List.of();
    private String detection = "Not scanned", usbPermission = "Not requested", cameraPermission = "Not checked";
    private String connection = "Not opened", error = "", saved = "None this session";
    private Uri lastClip, pendingClip;
    private MediaRecorder recorder;
    private String pendingPath;
    private Runnable recordTimeout;
    private long recordStartFrames, recordStart, recordDeadline;

    private final class Stream implements RendererHolderCallback {
        final Mode mode;
        final boolean usbInput;
        final long start = SystemClock.elapsedRealtime();
        RendererHolder renderer;
        volatile SurfaceTexture texture;
        volatile long frames, first, last, timestamp, firstTimestamp, minGap = Long.MAX_VALUE, maxGap;
        volatile long renderCallbacks, zeroTimestamps, repeatedTimestamps;
        volatile boolean active = true;
        boolean opened, firstReported, stalled;
        long nextStats = 5;

        Stream(Mode mode, boolean usbInput) {
            this.mode = mode;
            this.usbInput = usbInput;
        }

        void prepare() {
            renderer = new RendererHolder(mode.width, mode.height, this);
            texture = renderer.getPrimarySurfaceTexture();
            texture.setDefaultBufferSize(mode.width, mode.height);
            renderer.addSlaveSurface(DISPLAY, screen, true);
        }

        @Override public void onPrimarySurfaceCreate(Surface surface) {}
        @Override public void onPrimarySurfaceDestroy() {}
        @Override public void onFrameAvailable() {
            SurfaceTexture input = texture;
            if (!active || input == null) return;
            renderCallbacks++;
            long next = input.getTimestamp();
            if (next <= 0) {
                zeroTimestamps++;
                return;
            }
            if (next == timestamp) {
                repeatedTimestamps++;
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (frames == 0) {
                first = now;
                firstTimestamp = next;
            } else if (next > timestamp) {
                minGap = Math.min(minGap, next - timestamp);
                maxGap = Math.max(maxGap, next - timestamp);
            }
            timestamp = next;
            last = now;
            frames++;
            if (frames == 1) worker.post(() -> {
                if (stream == this) sample(this);
            });
        }

        String stats() {
            long count = frames;
            long span = last - first;
            return String.format(Locale.US,
                    "frames_received=%d first_frame_ms=%d idle_ms=%d avg_fps=%.2f min_gap_ms=%.2f max_gap_ms=%.2f render_callbacks=%d zero_ts=%d repeat_ts=%d",
                    count, count == 0 ? -1 : first - start, elapsed(count == 0 ? start : last),
                    count > 1 && span > 0 ? (count - 1) * 1000.0 / span : 0,
                    minGap == Long.MAX_VALUE ? 0 : minGap / 1e6, maxGap / 1e6, renderCallbacks, zeroTimestamps, repeatedTimestamps);
        }
    }

    Capture(Context context, Handler worker, Consumer<State> observer,
            java.util.function.BiConsumer<String, Boolean> clipFinished) {
        this.context = context.getApplicationContext();
        this.worker = worker;
        this.observer = observer;
        this.clipFinished = clipFinished;
        usb = context.getSystemService(UsbManager.class);
        logFile = new File(context.getFilesDir(), "video-" + System.currentTimeMillis() + ".log");
        downloadLog = new DownloadLog(this.context);
        UVCUtils.init(this.context);
        worker.post(() -> log("session_start", "model=" + Build.MODEL + " device=" + Build.DEVICE
                + " os=" + Build.VERSION.RELEASE + " api=" + Build.VERSION.SDK_INT
                + " abi=" + Arrays.toString(Build.SUPPORTED_ABIS) + " uvc=1.0.13"
                + " usb_host=" + context.getPackageManager().hasSystemFeature("android.hardware.usb.host")));
    }

    void selectInput(boolean useUsb) {
        stopPreview("input changed");
        closeUsb();
        hdmi = useUsb;
        detection = "Not scanned";
        usbPermission = "Not requested";
        connection = "Not opened";
        error = "";
        log("input_selected", useUsb ? "hdmi" : "rear");
        publish();
    }

    void setPreviewSurface(Surface surface) {
        if (surface == null) stopPreview("display surface destroyed");
        screen = surface;
        log("display_surface", surface == null ? "destroyed" : "ready");
        publish();
    }

    void cameraPermissionRequested() {
        cameraPermission = "Requested";
        log("camera_permission", "requested");
        publish();
    }

    void cameraPermission(boolean granted) {
        cameraPermission = granted ? "Granted" : "Denied";
        if (!granted) error = "Camera permission denied";
        log("camera_permission", cameraPermission);
        publish();
    }

    void scanUsb() {
        if (!hdmi || closed || recorder != null) return;
        error = "";
        if (usb == null) {
            detection = "USB host unavailable";
            fail("usb_scan", detection);
            return;
        }
        List<UsbDevice> video = new ArrayList<>();
        Collection<UsbDevice> attached = usb.getDeviceList().values();
        for (UsbDevice candidate : attached) {
            boolean isVideo = candidate.getDeviceClass() == UsbConstants.USB_CLASS_VIDEO;
            log("usb_device", describe(candidate) + " device_class=" + candidate.getDeviceClass());
            for (int i = 0; i < candidate.getInterfaceCount(); i++) {
                UsbInterface intf = candidate.getInterface(i);
                isVideo |= intf.getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO;
                StringBuilder endpoints = new StringBuilder();
                for (int j = 0; j < intf.getEndpointCount(); j++) {
                    UsbEndpoint ep = intf.getEndpoint(j);
                    endpoints.append(String.format(Locale.US, " addr=0x%02x type=%d max_packet=%d interval=%d",
                            ep.getAddress(), ep.getType(), ep.getMaxPacketSize(), ep.getInterval()));
                }
                log("usb_interface", "id=" + intf.getId() + " alt=" + intf.getAlternateSetting()
                        + " class=" + intf.getInterfaceClass() + "/" + intf.getInterfaceSubclass()
                        + "/" + intf.getInterfaceProtocol() + endpoints);
            }
            if (isVideo) video.add(candidate);
        }
        log("usb_scan", "total=" + attached.size() + " video=" + video.size());
        if (video.size() != 1) {
            stopPreview("USB rescan");
            closeUsb();
            detection = video.isEmpty() ? "No USB video adapter detected" : "Multiple USB video adapters detected";
            usbPermission = "Not requested";
            connection = "Not opened";
            fail("usb_detection", detection);
            return;
        }
        UsbDevice found = video.get(0);
        detection = describe(found);
        if (found.equals(device) && uvc != null) {
            publish();
            return;
        }
        stopPreview("USB rescan");
        closeUsb();
        device = found;
        connection = "Not opened";
        usbPermission = usb.hasPermission(found) ? "Granted" : "Requested";
        log("usb_permission", usbPermission + " " + describe(found));
        try {
            monitor = new USBMonitor(context, this, worker);
            monitor.register();
            monitor.requestPermission(found);
        } catch (RuntimeException | LinkageError failure) {
            closeUsb();
            fail("usb_permission_request", failure.toString());
        }
        publish();
    }

    private static String describe(UsbDevice d) {
        return String.format(Locale.US, "%04x:%04x %s %s device_release=%s node=%s",
                d.getVendorId(), d.getProductId(), d.getManufacturerName(), d.getProductName(),
                d.getVersion(), d.getDeviceName());
    }

    private boolean current(UsbDevice candidate) {
        return hdmi && !closed && device != null && device.equals(candidate);
    }

    @Override public void onAttach(UsbDevice candidate) {
        log("usb_attach", describe(candidate));
    }

    @Override public void onDeviceOpen(UsbDevice candidate, USBMonitor.UsbControlBlock control, boolean first) {
        if (!current(candidate) || uvc != null) return;
        usbPermission = "Granted";
        log("usb_permission", "granted initial_open=" + first);
        cleanup("usb_connection_diagnostics", () -> logUsbConnection(control));
        long start = SystemClock.elapsedRealtime();
        try {
            uvc = new DiagnosticCamera();
            int result = uvc.open(control);
            log("uvc_open", "result=" + result + " elapsed_ms=" + elapsed(start)
                    + " recommended_quirks=" + UVCCamera.getRecommendedPlatformQuirks());
            if (result != 0) throw new IOException("UVC device open returned " + result);
            modes = readModes();
            connection = "USB device open · pick a mode";
            if (modes.isEmpty()) fail("uvc_modes", "Adapter returned no selectable modes");
        } catch (Exception | LinkageError failure) {
            closeUsb();
            connection = "USB device open failed";
            fail("uvc_open", failure.toString());
        }
        publish();
    }

    private static final class DiagnosticCamera extends UVCCamera {
        DiagnosticCamera() {
            super(new UVCParam());
        }

        Integer startWithStatus() throws ReflectiveOperationException {
            // The 1.0.13 public method calls this same JNI entry point and drops its status.
            java.lang.reflect.Method start;
            try {
                start = UVCCamera.class.getDeclaredMethod("nativeStartPreview", long.class);
                start.setAccessible(true);
            } catch (NoSuchMethodException | SecurityException unavailable) {
                startPreview();
                return null;
            }
            return (Integer) start.invoke(this, mNativePtr);
        }
    }

    private void logUsbConnection(USBMonitor.UsbControlBlock control) {
        log("usb_connection", "bus=" + control.getBusNum() + " address=" + control.getDevNum()
                + " descriptor_usb_version=" + control.getUsbVersion());
        try {
            byte[] raw = control.getRawDescriptors();
            StringBuilder hex = new StringBuilder();
            if (raw != null) for (byte value : raw) {
                hex.append(Character.forDigit((value & 0xff) >> 4, 16))
                        .append(Character.forDigit(value & 0xf, 16));
            }
            log("usb_raw_descriptors", "bytes=" + (raw == null ? 0 : raw.length) + " hex=" + hex);
        } catch (RuntimeException unavailable) {
            log("usb_raw_descriptors", "unavailable=" + unavailable);
        }
        File[] nodes = new File("/sys/bus/usb/devices").listFiles();
        if (nodes != null) for (File node : nodes) {
            try {
                int bus = Integer.parseInt(readText(new File(node, "busnum")).trim());
                int address = Integer.parseInt(readText(new File(node, "devnum")).trim());
                if (bus != control.getBusNum() || address != control.getDevNum()) continue;
                String speed = readText(new File(node, "speed")).trim();
                log("usb_negotiated_speed", "mbps=" + speed + " port=" + node.getName());
                return;
            } catch (IOException | NumberFormatException unavailable) {
                // Interface entries and restricted sysfs nodes may not expose these attributes.
            }
        }
        log("usb_negotiated_speed", "unavailable_to_app");
    }

    private List<Mode> readModes() {
        Set<Mode> values = new LinkedHashSet<>();
        log("uvc_raw_descriptors", String.valueOf(uvc.getSupportedSize()));
        List<Format> formats = uvc.getSupportedFormatList();
        if (formats != null) for (Format format : formats) {
            if (format.frameDescriptors == null) continue;
            for (Format.Descriptor frame : format.frameDescriptors) {
                if (frame.intervals != null) for (Format.Interval rate : frame.intervals) {
                    if (rate.fps > 0) values.add(new Mode(frame.type, frame.width, frame.height, rate.fps, rate.value));
                }
                if ((frame.intervals == null || frame.intervals.isEmpty()) && frame.fps > 0)
                    values.add(new Mode(frame.type, frame.width, frame.height, frame.fps, frame.frameInterval));
            }
        }
        if (values.isEmpty()) {
            List<Size> sizes = uvc.getSupportedSizeList();
            if (sizes != null) for (Size size : sizes) {
                List<Integer> rates = size.fpsList == null || size.fpsList.isEmpty() ? List.of(size.fps) : size.fpsList;
                for (int fps : rates) if (fps > 0) values.add(new Mode(size.type, size.width, size.height, fps, 0));
            }
        }
        List<Mode> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.comparingInt(Mode::height).reversed()
                .thenComparing(Comparator.comparingInt(Mode::width).reversed())
                .thenComparing(Comparator.comparingDouble(Mode::rate).reversed())
                .thenComparing(Comparator.comparingInt(Mode::type).reversed()));
        log("uvc_modes", "count=" + sorted.size() + " default=" + defaultMode(sorted));
        return List.copyOf(sorted);
    }

    private static Mode defaultMode(List<Mode> values) {
        return values.stream().min(Comparator
                .comparingInt((Mode m) -> m.width == 1920 && m.height == 1080 ? 0 : 1)
                .thenComparingLong(m -> Math.abs((long) m.width * m.height - 1920L * 1080))
                .thenComparingDouble(m -> Math.abs(m.rate() - 30))
                .thenComparingInt(m -> m.type == UVCCamera.UVC_VS_FRAME_MJPEG ? 0 : 1)).orElse(null);
    }

    @Override public void onCancel(UsbDevice candidate) {
        if (!current(candidate)) return;
        usbPermission = "Denied";
        fail("usb_permission", "USB permission denied");
    }

    @Override public void onDetach(UsbDevice candidate) {
        if (!current(candidate)) return;
        log("usb_detach", describe(candidate));
        stopPreview("adapter disconnected");
        closeUsb();
        detection = "Disconnected";
        usbPermission = "No attached adapter";
        connection = "Closed";
        fail("usb_detach", "USB video adapter disconnected");
    }

    @Override public void onDeviceClose(UsbDevice candidate, USBMonitor.UsbControlBlock control) {
        if (current(candidate)) {
            log("usb_control_closed", describe(candidate));
            onDetach(candidate);
        }
    }

    @Override public void onError(UsbDevice candidate, USBMonitor.USBException failure) {
        if (!current(candidate)) return;
        if (usb.hasPermission(candidate)) usbPermission = "Granted";
        fail("usb_monitor", failure.toString());
    }

    void openUsbPreview(Mode mode) {
        if (!hdmi || uvc == null || !modes.contains(mode) || screen == null || recorder != null) return;
        Stream attempt = begin(mode, true);
        try {
            log("uvc_set_mode", "type=" + mode.type + " fps_arg=" + mode.fps + " interval_100ns=" + mode.interval);
            uvc.setPreviewSize(new Size(mode.type, mode.width, mode.height, mode.fps, List.of(mode.fps)));
            connection = "Mode accepted · opening stream";
            log("uvc_mode_accepted", String.valueOf(uvc.getPreviewSize()));
            attempt.prepare();
            uvc.setPreviewDisplay(attempt.renderer.getPrimarySurface());
            Integer nativeStatus = ((DiagnosticCamera) uvc).startWithStatus();
            log("uvc_native_start", "result=" + nativeStatus + " elapsed_ms=" + elapsed(attempt.start));
            if (nativeStatus != null && nativeStatus != 0)
                throw new IOException("Native UVC start returned " + nativeStatus);
            attempt.opened = true;
            connection = "USB start returned · awaiting frames";
            log("uvc_start_returned", "elapsed_ms=" + elapsed(attempt.start));
            publish();
        } catch (Exception | LinkageError failure) {
            streamError(attempt, "uvc_preview", failure.toString());
        }
    }


    @SuppressLint("MissingPermission")
    void openRearPreview() {
        if (hdmi || screen == null || recorder != null) return;
        stopPreview("reopen rear");
        CameraManager cameras = context.getSystemService(CameraManager.class);
        try {
            String id = null;
            CameraCharacteristics info = null;
            for (String candidate : cameras.getCameraIdList()) {
                CameraCharacteristics current = cameras.getCameraCharacteristics(candidate);
                if (Objects.equals(current.get(CameraCharacteristics.LENS_FACING),
                        CameraCharacteristics.LENS_FACING_BACK)) {
                    id = candidate;
                    info = current;
                    break;
                }
            }
            if (info == null) throw new IOException("No rear-facing Camera2 device");
            var config = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (config == null) throw new IOException("No rear Camera2 stream configuration");
            android.util.Size[] sizes = config.getOutputSizes(SurfaceTexture.class);
            if (sizes == null || sizes.length == 0) throw new IOException("No rear preview sizes");
            var size = Arrays.stream(sizes).min(Comparator.comparingLong(
                    s -> Math.abs((long) s.getWidth() * s.getHeight() - 1920L * 1080))).orElseThrow();
            Range<Integer>[] rates = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            Range<Integer> rate = rates == null ? null : Arrays.stream(rates)
                    .min(Comparator.comparingInt((Range<Integer> r) -> Math.abs(30 - r.getUpper()))
                            .thenComparingInt(r -> Math.abs(30 - r.getLower()))).orElse(null);
            log("rear_characteristics", "id=" + id + " sensor_orientation="
                    + info.get(CameraCharacteristics.SENSOR_ORIENTATION) + " fps_ranges=" + Arrays.toString(rates)
                    + " preview_sizes=" + Arrays.toString(sizes));
            Stream attempt = begin(new Mode(-1, size.getWidth(), size.getHeight(),
                    rate == null ? 30 : rate.getUpper(), 0), false);
            attempt.prepare();
            cameras.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    if (stream != attempt) {
                        camera.close();
                        return;
                    }
                    rear = camera;
                    log("rear_camera_opened", "id=" + camera.getId());
                    startRearSession(attempt, camera, rate);
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    streamError(attempt, "rear_disconnect", "Rear camera disconnected");
                }
                @Override public void onError(CameraDevice camera, int code) {
                    camera.close();
                    streamError(attempt, "rear_open", "Camera2 error " + code);
                }
            }, worker);
        } catch (Exception | LinkageError failure) {
            if (stream != null) streamError(stream, "rear_preview", failure.toString());
            else fail("rear_preview", failure.toString());
        }
    }

    @SuppressWarnings("deprecation")
    private void startRearSession(Stream attempt, CameraDevice camera, Range<Integer> rate) {
        try {
            Surface input = attempt.renderer.getPrimarySurface();
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            request.addTarget(input);
            if (rate != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, rate);
            camera.createCaptureSession(List.of(input), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (stream != attempt) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    try {
                        session.setRepeatingRequest(request.build(), null, worker);
                        attempt.opened = true;
                        connection = "Rear stream requested · awaiting frames";
                        log("rear_repeating_started", "fps_range=" + rate + " elapsed_ms=" + elapsed(attempt.start));
                        publish();
                    } catch (CameraAccessException | RuntimeException failure) {
                        streamError(attempt, "rear_repeating", failure.toString());
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    streamError(attempt, "rear_session", "Camera2 session configuration failed");
                }
            }, worker);
        } catch (CameraAccessException | RuntimeException failure) {
            streamError(attempt, "rear_session", failure.toString());
        }
    }

    private Stream begin(Mode mode, boolean usbInput) {
        stopPreview("new preview");
        error = "";
        Stream attempt = new Stream(mode, usbInput);
        stream = attempt;
        connection = "Opening preview";
        log("preview_requested", "input=" + (usbInput ? "hdmi" : "rear") + " mode=" + mode);
        worker.postDelayed(() -> tick(attempt), 1000);
        publish();
        return attempt;
    }

    private static long elapsed(long start) {
        return SystemClock.elapsedRealtime() - start;
    }

    private void tick(Stream attempt) {
        if (stream != attempt) return;
        sample(attempt);
        long seconds = elapsed(attempt.start) / 1000;
        if (seconds >= attempt.nextStats) {
            log("preview_sample", "mode=" + attempt.mode + " " + attempt.stats());
            attempt.nextStats = seconds < 10 ? 10 : seconds + 30;
        }
        worker.postDelayed(() -> tick(attempt), 1000);
    }

    private void sample(Stream attempt) {
        long frames = attempt.frames;
        long idle = elapsed(frames == 0 ? attempt.start : attempt.last);
        if (frames > 0 && !attempt.firstReported) {
            attempt.firstReported = true;
            log("first_frame", "mode=" + attempt.mode + " " + attempt.stats()
                    + " surface_timestamp_ns=" + attempt.firstTimestamp);
        }
        if (idle >= 5000 && !attempt.stalled) {
            attempt.stalled = true;
            if (frames > 0) connection = "Open · frames stalled";
            fail(frames == 0 ? "first_frame_timeout" : "frame_stall",
                    (frames == 0 ? "No first frame" : "No new frames") + " for " + idle + " ms");
        } else if (idle < 5000 && attempt.stalled) {
            attempt.stalled = false;
            error = "";
            log("frames_resumed", attempt.stats());
        }
        if (frames > 0 && !attempt.stalled) connection = "Open · receiving video";
        publish();
    }

    private void streamError(Stream attempt, String stage, String message) {
        if (stream != attempt) return;
        stopPreview(stage);
        connection = "Preview failed";
        fail(stage, message);
    }

    boolean clipRunning() { return recorder != null; }

    void record(long limitMs) {
        Stream active = stream;
        if (active == null || !active.opened || active.frames == 0 || elapsed(active.last) >= 5000 || recorder != null) {
            publish();
            return;
        }
        error = "";
        String filename = (hdmi ? "HDMI-" : "Rear-") + System.currentTimeMillis() + ".mp4";
        pendingPath = FOLDER + "/" + filename;
        Mode mode = active.mode;
        int rate = Math.max(1, (int) Math.round(mode.rate()));
        int bitrate = (int) Math.min(80_000_000L, Math.max(2_000_000L, (long) mode.width * mode.height * rate / 7));
        log("record_requested", "mode=" + mode + " codec=AVC output_fps=" + rate + " bitrate=" + bitrate
                + " path=" + pendingPath + " limit_ms=" + limitMs + " " + active.stats());
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, filename);
            values.put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            pendingClip = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (pendingClip == null) throw new IOException("MediaStore could not allocate output");
            recorder = new MediaRecorder(context);
            recorder.setOnErrorListener((r, what, extra) -> {
                if (recorder != r) return;
                discardRecording();
                fail("recorder_error", "MediaRecorder error " + what + "/" + extra);
                clipFinished.accept("recorder error", false);
            });
            recorder.setOnInfoListener((r, what, extra) -> log("recorder_info", "what=" + what + " extra=" + extra));
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(mode.width, mode.height);
            recorder.setVideoFrameRate(rate);
            recorder.setVideoEncodingBitRate(bitrate);
            try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(pendingClip, "rw")) {
                if (fd == null) throw new IOException("MediaStore output descriptor unavailable");
                recorder.setOutputFile(fd.getFileDescriptor());
                recorder.prepare();
            }
            recorder.start();
            recordStartFrames = active.frames;
            recordStart = SystemClock.elapsedRealtime();
            recordDeadline = recordStart + limitMs;
            recordTimeout = () -> stopRecording(ClipCycle.LIMIT_REACHED);
            worker.postDelayed(recordTimeout, limitMs);
            active.renderer.addSlaveSurface(ENCODER, recorder.getSurface(), true);
            log("record_started", "uri=" + pendingClip + " path=" + pendingPath + " limit_ms=" + limitMs + " " + active.stats());
        } catch (Exception | LinkageError failure) {
            discardRecording();
            fail("record_start", failure.toString());
        }
        publish();
    }

    void stopRecording(String reason) {
        if (recorder == null) return;
        long frames = stream.frames - recordStartFrames;
        String path = pendingPath;
        Uri clip = pendingClip;
        log("record_stop_requested", "reason=" + reason + " frames_during_record=" + frames + " elapsed_ms="
                + elapsed(recordStart) + " path=" + path + " uri=" + clip);
        boolean success = false;
        try {
            stream.renderer.removeSlaveSurface(ENCODER);
            recorder.stop();
            releaseRecorder();
            if (frames <= 0) throw new IOException("No new input frames while recording");
            verifyClip(clip);
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.Video.Media.IS_PENDING, 0);
            if (context.getContentResolver().update(clip, ready, null, null) != 1)
                throw new IOException("Could not publish MP4");
            lastClip = clip;
            saved = path + " · " + reason;
            pendingClip = null;
            pendingPath = null;
            success = true;
            log("mp4_saved", "reason=" + reason + " path=" + path + " uri=" + clip + " frames_during_record=" + frames);
        } catch (Exception | LinkageError failure) {
            discardRecording();
            fail("record_stop", failure.toString());
        }
        publish();
        clipFinished.accept(reason, success);
    }

    private void verifyClip(Uri clip) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(clip, "r")) {
            if (fd == null || fd.getStatSize() == 0) throw new IOException("Empty MP4");
            extractor.setDataSource(fd.getFileDescriptor());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("video/")) continue;
                extractor.selectTrack(i);
                if (extractor.getSampleTime() < 0 || extractor.getSampleSize() <= 0)
                    throw new IOException("MP4 contains no video samples");
                log("mp4_verified", "bytes=" + fd.getStatSize() + " first_sample_us="
                        + extractor.getSampleTime() + " format=" + format);
                return;
            }
            throw new IOException("MP4 contains no video track");
        } finally {
            extractor.release();
        }
    }

    private void releaseRecorder() {
        if (recordTimeout != null) worker.removeCallbacks(recordTimeout);
        recordTimeout = null;
        MediaRecorder current = recorder;
        recorder = null;
        if (current != null) current.release();
    }

    private void discardRecording() {
        if (stream != null && stream.renderer != null)
            cleanup("encoder_surface", () -> stream.renderer.removeSlaveSurface(ENCODER));
        cleanup("recorder_release", this::releaseRecorder);
        if (pendingClip != null) {
            Uri discard = pendingClip;
            log("mp4_discarded", "path=" + pendingPath + " uri=" + discard);
            cleanup("mp4_delete", () -> context.getContentResolver().delete(discard, null, null));
        }
        pendingClip = null;
        pendingPath = null;
    }

    void stopPreview(String reason) {
        Stream old = stream;
        if (old == null) return;
        if (recorder != null) stopRecording(reason);
        else clipFinished.accept(reason, false);
        stream = null;
        old.active = false;
        log("preview_stopped", "reason=" + reason + " mode=" + old.mode + " " + old.stats());
        if (old.usbInput && uvc != null) cleanup("uvc_stop", uvc::stopPreview);
        if (session != null) cleanup("rear_session_close", session::close);
        session = null;
        if (rear != null) cleanup("rear_camera_close", rear::close);
        rear = null;
        if (old.renderer != null) cleanup("renderer_release", old.renderer::release);
        connection = old.usbInput && uvc != null ? "USB device open · preview stopped" : "Preview stopped";
        publish();
    }

    private void closeUsb() {
        device = null;
        if (uvc != null) cleanup("uvc_destroy", uvc::destroy);
        uvc = null;
        if (monitor != null) cleanup("usb_monitor_destroy", monitor::destroy);
        monitor = null;
        modes = List.of();
    }

    private void cleanup(String stage, Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException | LinkageError failure) {
            log("cleanup_error", "stage=" + stage + " " + failure);
        }
    }

    void close() {
        stopPreview("activity closed");
        closeUsb();
        closed = true;
        log("session_end", "");
    }

    void playbackError(int what, int extra) {
        fail("playback_error", "VideoView error " + what + "/" + extra + " uri=" + lastClip);
    }

    private void fail(String stage, String message) {
        error = message;
        log("error", "stage=" + stage + " " + message);
        publish();
    }

    private void publish() {
        if (closed) return;
        Stream active = stream;
        long frames = active == null ? 0 : active.frames;
        StringBuilder status = new StringBuilder("Camera permission  ").append(cameraPermission);
        if (hdmi) status.append("\nAdapter  ").append(detection).append("\nUSB permission  ").append(usbPermission);
        status.append("\nStream  ").append(connection);
        if (active != null) {
            status.append("\nMode  ").append(active.mode);
            status.append("\nFirst frame  ").append(frames == 0 ? (active.stalled ? "Timed out" : "Waiting")
                    : (active.first - active.start) + " ms");
            status.append("    Frames  ").append(frames);
        }
        status.append("\nMP4  ").append(recorder != null ? "Recording · " + formatTime(recordDeadline - SystemClock.elapsedRealtime()) + " remaining" : saved);
        if (!error.isEmpty()) status.append("\nError  ").append(error);
        observer.accept(new State(hdmi, modes, defaultMode(modes), status.toString(), screen != null,
                recorder != null, active != null && active.opened && frames > 0 && !active.stalled,
                lastClip, active == null ? 0 : active.mode.width, active == null ? 0 : active.mode.height));
    }

    private static String readText(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    void playbackEvent(String phase, String details) {
        log(phase, "uri=" + lastClip + " " + details);
    }

    static String formatTime(long millis) {
        long seconds = Math.max(0, (millis + 999) / 1000);
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    void log(String event, String details) {
        byte[] line;
        try {
            org.json.JSONObject row = new org.json.JSONObject();
            row.put("event", event);
            row.put("elapsedMs", SystemClock.elapsedRealtime());
            long wallTime = System.currentTimeMillis();
            row.put("timestamp", java.time.Instant.ofEpochMilli(wallTime).toString());
            row.put("wallTimeMs", wallTime);
            row.put("details", details);
            line = (row.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (org.json.JSONException failure) {
            android.util.Log.e("S26VideoTest", "Encoding diagnostics failed", failure);
            return;
        }
        try {
            Files.write(logFile.toPath(), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) {
            android.util.Log.e("S26VideoTest", "Writing private diagnostics failed", failure);
        }
        if (!publicLogUnavailable) try {
            downloadLog.append(line);
        } catch (IOException | RuntimeException failure) {
            publicLogUnavailable = true;
            android.util.Log.e("S26VideoTest", "Writing Downloads log failed", failure);
        }
    }

    String readLog() {
        if (stream != null) log("share_checkpoint", "mode=" + stream.mode + " " + stream.stats());
        StringBuilder output = new StringBuilder();
        try {
            String entries = readText(logFile);
            output.append(entries);
        } catch (IOException failure) {
            output.append("Diagnostic file unavailable: ").append(failure);
        }
        File[] past = context.getFilesDir().listFiles((dir, name) -> name.startsWith("video-") && name.endsWith(".log"));
        if (past != null) {
            Arrays.sort(past, Comparator.comparing(File::getName).reversed());
            int included = 0;
            for (File previous : past) {
                if (previous.equals(logFile)) continue;
                if (included++ == 2) break;
                try {
                    String contents = readText(previous);
                    output.append("\n--- Prior session ").append(previous.getName()).append(" ---\n");
                    output.append(contents.substring(Math.max(0, contents.length() - 80_000)));
                } catch (IOException failure) {
                    output.append("\nPrior log unavailable: ").append(failure);
                }
            }
        }
        output.append("\n--- Recent app process logcat ---\n");
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder("/system/bin/logcat", "-d", "-t", "2000",
                    "--pid=" + android.os.Process.myPid(), "-v", "threadtime").redirectErrorStream(true).start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                int initial = output.length();
                while ((line = reader.readLine()) != null && output.length() - initial < 160_000)
                    output.append(line).append('\n');
            }
        } catch (IOException failure) {
            output.append("Process logcat unavailable: ").append(failure).append('\n');
        } finally {
            if (process != null) process.destroy();
        }
        return output.toString();
    }
}









