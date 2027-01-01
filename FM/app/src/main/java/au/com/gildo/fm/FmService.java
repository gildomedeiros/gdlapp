package au.com.gildo.fm;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class FmService extends Service {
    static final int HS_GAP_WARNING=22, TILT_DISABLE=23, LIVE_TILT_SPEED=24, LIVE_GPS_HOLD=25,
        LIVE_PAN_LEAD=26, SIMULATOR_SHOT_WIDTH=27, LIVE_MIN_RANGE=36, MANUAL_CAMERA=37,
        LIVE_PAN_SPEED_MULTIPLIER=38, CANON_POLL_SECONDS=39, VIDEO_INPUT=40, LIVE_GPS_JUMP_KMH=41,
        WAVE_RIDE_THRESHOLD_KMH=42, CANON_RIDE_OFF_MIN=43, CANON_FHD_MIN=44, CANON_HEAT_MIN=45, MANUAL_RECORDING_RESOLUTION=46, PR_DISTANCE=47, PR_DELAY=48,
        PR_WAVE_WINDOW=49, LIVE_GPS_REVERSAL_TOLERANCE=50, GPG2_FIRST=51, GPG2_LAST=56;
    static final int LTF_LEAD=57, LTF_TOLERANCE=58, LTF_WINDOW=59, LTF_OPPOSITE_ZOOM=60, LTF_AWAY_TOLERANCE=61,
        LTF_WAVE_KMH=62, LTF_GPS_AGE=63, LTF_FIRST_HS=64, LTF_RESTART_KMH=65, LTF_RESTART_MULT=66, LTF_TILT_TOLERANCE=67, LTF_USE_LEAD=68, LTF_WAVE_LEAD=69, LTF_GOTOF_COOLDOWN=70, LTF_BURST_SPEED=71, LTF_BURST_HOLD=72, LTF_SNAP_HOLD=73, LTF_ENTRY_HOLD=74, LTF_HS_KICKOFF=75, LTF_VIDEO_TAKEOFF=76, LTF_FREEZE_GPS=77, LTF_TAP_ARM=78, LTF_TAP_DISTANCE=79, LTF_RIDE_PAN=80, LTF_GOTO_OPPOSITE=81, LTF_PRESERVE_GOTO_LEAD=82,
        LTF_INTRO=83, LTF_END_SPEED=84, LTF_END_HOLD=85, LTF_POST_RIDE=86,
        LTF_OPPOSITE_GOTOF_ANY=87, LTF_OPPOSITE_HS_ANY=88, LTF_SAME_GOTOF_ANY=89,
        LTF_SAME_HS_ANY=90, LTF_HOLD_ANY=91, LTF_OPPOSITE_GOTOF_TAP=92,
        LTF_OPPOSITE_HS_TAP=93, LTF_SAME_GOTOF_TAP=94, LTF_SAME_HS_TAP=95,
        LTF_HOLD_TAP=96, LTF_OPPOSITE_GOTOF_RANGE=97, LTF_OPPOSITE_HS_RANGE=98,
        LTF_SAME_GOTOF_RANGE=99, LTF_SAME_HS_RANGE=100, LTF_HOLD_RANGE=101,
        LTF_SAME_GOTOF_REF=102, LTF_SAME_HS_REF=103, LTF_HOLD_REF=104, LTF_TAP_WAVE_KMH=105,
        LTF_POST_AIM_HOLD=106, LTF_SIM_DISTANCE=107, LTF_SIM_DURATION=108;
    static final String[] KEYS={"GPS IP","GPS port","Listen port","GPS max age (ms)",
        "GTi IP","GTi port","Canon IP","Canon port","Mount latitude","Mount longitude",
        "Pivot elevation (m)","Target elevation (m)","Reference bearing","Reference elevation",
        "Reference pan count","Reference tilt count","Pan sign","Tilt sign",
        "Landmark latitude","Landmark longitude","Landmark elevation (m)","Calibration basis","HS gap warning (m)",
        "Disable tilt motor","Live slow tilt speed (× sidereal)","Live GPS small-step hold (fixes)",
        "Live pan lead (m)","Simulator horizontal shot width (m)",
        "Video clip limit (minutes, 0 = continuous)","Canon zoom mode","Canon frame width (m)","Canon wide frame factor",
        "Canon zoom bands (JSON)","Canon zoom mapping (JSON)","Canon zoom scales","Canon zoom scale interval (s)","Minimum surfer-to-mount distance (m)","Manual camera",
        "Live pan speed multiplier","Canon SX polling interval (s)","Video input","Live GPS jump cutoff (km/h)",
        "Wave ride speed threshold (km/h)","Canon ride OFF delay (minutes)","Canon Full HD interval (minutes)",
        "Canon heat cooldown (minutes)","Manual recording resolution","PR distance (m)","PR delay (s)",
        "PR wave ride window (s)","Live GPS Rule 1 reversal tolerance (m)",
        "GPG2 pan radius (m)","GPG2 tilt tolerance (deg)","GPG2 wave lead (m)",
        "GPG2 wave ride speed threshold (km/h)","GPG2 reversal cooldown (s)","GPG2 GPS jump cutoff (km/h)",
        "LTF lead distance (m)","LTF pan aim tolerance (m)","LTF wave window duration (s)","LTF opposite-ride zoom factor","LTF away-side tolerance factor",
        "LTF wave ride speed threshold (km/h)","LTF GPS max age (ms)","LTF first HS pan speed on speed takeoff (× sidereal)","LTF range-based HS speed (km/h at the surfer)","LTF range-based HS speed multiplier","LTF tilt tolerance (deg)","LTF enable lead before takeoff","LTF enable lead after takeoff","LTF GOTOF cooldown (s)","LTF burst start speed (km/h)","LTF speed-triggered burst hold (s)","LTF snap on burst hold (s)","LTF aim-entry burst hold (s)","LTF HS kickoff period (s)","LTF start recording only at takeoff or tap","LTF freeze GPS coordinates","LTF tap armed duration (s)","LTF tap takeoff distance (m)","Pan after takeoff","GOTOF ride direction","LTF preserve lead across GOTOF resets",
        "LTF intro distance (m)","LTF end of wave ride speed threshold (km/h)","LTF end of wave ride hold (s)","LTF post wave ride no lead duration (s)",
        "LTF opposite GOTOF takeoff any direction", "LTF opposite HS takeoff any direction",
        "LTF same GOTOF takeoff any direction", "LTF same HS takeoff any direction",
        "LTF Hold pan takeoff any direction", "LTF opposite GOTOF tap rule",
        "LTF opposite HS tap rule", "LTF same GOTOF tap rule",
        "LTF same HS tap rule", "LTF Hold pan tap rule",
        "LTF opposite GOTOF tap range rule", "LTF opposite HS tap range rule",
        "LTF same GOTOF tap range rule", "LTF same HS tap range rule",
        "LTF Hold pan tap range rule", "LTF same GOTOF tap X reference",
        "LTF same HS tap X reference", "LTF Hold pan tap X reference",
        "LTF wave ride speed threshold after tap (km/h)", "LTF post wave ride aim burst hold (s)",
        "LTF simulation movement distance (m)", "LTF simulation duration (s)"};
    static final String[] DEFAULTS={"192.168.4.1","5006","5005","2000","192.168.4.2","11880",
        "192.168.4.4","8080","","","3","1","","","","","1","-1","","","2","","30",
        "false",Integer.toString(LiveTracking.DEFAULT_TILT_SPEED),
        Integer.toString(LiveGpsFilter.DEFAULT_HOLD_FIXES),
        Integer.toString(LiveGpsFilter.DEFAULT_PAN_LEAD_M),Integer.toString(LiveFraming.DEFAULT_SHOT_WIDTH_M),
        "20","bands","40","1.648",CameraSettings.DEFAULT_BANDS,ZoomMapping.DEFAULT,"[1.0]","10","5","false","1.1","2",VideoInput.CANON.label,
        Integer.toString(LiveGpsFilter.DEFAULT_JUMP_CUTOFF_KMH),Integer.toString(LiveGpsFilter.DEFAULT_WAVE_RIDE_THRESHOLD_KMH),"1","3","10","0","6","30",
        "60",Double.toString(LiveGpsFilter.DEFAULT_REVERSAL_TOLERANCE_M),"7","0.5","5","12","3","30","15","1.5","60","0.7","1.5","12","2000","800","9","1.1","0.5","true","1","2","-1","6","6","0","3","0","0","5","1.0","HS_SAME","0","0","50","4","2","30",
        "1", "1", "1", "1", "1",
        "M5", "M5", "X", "X", "X",
        "R1", "R1", "R1", "R1", "R1",
        "AUTO", "AUTO", "AUTO", "9", "1", "50", "300"};

    private static final String CHANNEL="fm_connected";
    static final String REPLAY_URI="replayCsvUri";
    private static final int NOTIFICATION=101;
    private static final String STOP="au.com.gildo.fm.STOP";
    private static final String LAST_CALIBRATION_ERROR="lastCalibrationError";
    private static final String REPLAY_STOP_COLUMN="wait for moto full stop";
    private static final String REPLAY_STOP_MOTOR_COLUMN="stop motor";
    private static final String HS_SPEED_UP_COLUMN="speed up";
    private static final long REPLAY_STOP_TIMEOUT_MS=30_000,REPLAY_STOP_POLL_MS=100;
    private static final String REPORT_DIRECTORY=Environment.DIRECTORY_DOWNLOADS+"/FM/reports";
    static final String HS_SPEED_SHORTFALL="Speed shortfall · ";
    private static final String REPLAY_MOTION_PENDING="Total distance displaced · —\nAverage speed · —";
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService surferFiles=Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService settingsWatcher=Executors.newSingleThreadScheduledExecutor();
    private final Object settingsIo=new Object();
    private final LandmarkCalibration.Session calibrationSession=new LandmarkCalibration.Session();
    private volatile long settingsRevision;
    private volatile boolean settingsLoaded;
    private volatile SettingsFile.LastLoad lastSettingsLoad;
    private volatile String settingsFileStatus="";
    private volatile boolean settingsFolderNeedsLink;
    boolean settingsFolderNeedsLink() {
        return settingsFolderNeedsLink || settingsFileStatus.startsWith("Settings file error");
    }
    long settingsRevision() { return settingsRevision; }
    String settingsFileStatus() { return settingsFileStatus; }
    String settingsVersionLabel() {
        if(!settingsLoaded) return "Loading…";
        SettingsFile.LastLoad load=lastSettingsLoad;
        if(load==null) return "File not loaded";
        String version=load.labelAt(SystemClock.elapsedRealtime());
        return settingsFileStatus.startsWith("Settings file error")?version+" (reload failed)":version;
    }

    private void recordSettingsLoad(SettingsFile.Snapshot snapshot,byte[] contents) {
        if(!snapshot.hotspot().equals(hotspot)) {
            hotspot=snapshot.hotspot();
            hotspot.cache(prefs);
        }
        lastSettingsLoad=new SettingsFile.LastLoad(snapshot.displayVersion(),SystemClock.elapsedRealtime(),contents);
        main.post(this::publish);
    }
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<ReplayRowReport> replayReports=new ArrayList<>();
    private final Connection binder=new Connection();
    private SharedPreferences prefs;
    private ConnectivityManager network;
    private GdlWifi gdl;
    private volatile HotspotSettings hotspot;
    HotspotSettings hotspot() { return hotspot; }
    private final StartupWifi startupWifi=new StartupWifi();
    private DeviceDiscovery.Link deviceLink(String host) throws IOException {
        return DeviceDiscovery.selectLink(network,gdl.route(),host);
    }

    void connectGdl(String name,String security,String password) {
        if(!canConnectHotspot()) return;
        startupWifi.request();
        gtiConnection=null;
        resultText="Connecting to "+name;
        gdl.request(name,security,password);
        publish();
        refreshNotification();
    }

    void gdlPermissionDenied() { gdl.fail("Permission denied"); }

    private void gdlChanged(boolean available) {
        if(destroyed || stopWhenIdle) return;
        boolean waiting=startupWifi.requesting;
        startupWifi.networkChanged(available);
        if(!available) {
            if(gdl.requested()) gtiExchangeFailed=true;
            if(waiting) resultText="Hotspot Wi-Fi · "+gdl.flag().label();
            else if(resultText.equals("Finding Canon SX…")) resultText="Canon SX discovery stopped · Hotspot Wi-Fi disconnected";
        }
        discoverGdlIfReady();
        publish();
        refreshNotification();
    }

    private void discoverGdlIfReady() {
        if(!startupWifi.takeDiscovery(ready())) return;
        long route=startupWifi.routeRevision();
        begin("Hotspot connected · Discovering GTi");
        worker.execute(()->{
            resetGps();
            String mountResult=connectMount(MountConnect.HOTSPOT,route);
            finish(mountResult);
            main.post(()->{
                if(startupWifi.startCanon(route,motionAllowed() && camera!=null && !manualCamera()))
                    runCanonDiscovery(route,mountResult);
                publish();
            });
        });
    }

    String discoveryProgress() { return motionAllowed()?startupWifi.progress():""; }
    void hideDiscovery() { startupWifi.hideProgress(); }

    boolean canConnectDevice() { return ready() && startupWifi.canSearchDevice(); }
    boolean canConnectMount() { return ready() && startupWifi.canSearchMount(); }

    void connectCanon() {
        if(!canConnectDevice() || camera==null || manualCamera()) return;
        startupWifi.startDeviceSearch(false);
        resultText="Finding Canon SX…";
        runCanonDiscovery(startupWifi.routeRevision(),null);
        publish();
    }

    private void runCanonDiscovery(long route,String mountResult) {
        camera.execute(()->{
            String outcome;
            try {
                outcome=findCanon(route);
            } catch(Exception failure) {
                if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
                outcome="Canon SX discovery · "+Objects.toString(failure.getMessage(),failure.getClass().getSimpleName());
            }
            String message=outcome;
            main.post(()->{
                if(canSearchCanon(route) && !message.isEmpty()) {
                    if(mountResult==null && resultText.equals("Finding Canon SX…")) resultText=message;
                    else if(resultText.equals(mountResult)) resultText=mountResult+"\n"+message;
                } else if(startupWifi.findingCanon(route) && manualCamera() && resultText.equals("Finding Canon SX…")) {
                    resultText="Manual camera";
                }
                startupWifi.finishDiscovery(route);
                publish();
            });
        });
    }

    private String findCanon(long revision) throws Exception {
        String[] before=SettingsFile.cached(prefs);
        CameraSettings canon=new CameraSettings(before);
        if(canon.manual || !canSearchCanon(revision)) return "";
        List<DeviceDiscovery.Device> found=scanCanon(canon,revision);
        if(!canSearchCanon(revision)) return "";
        if(found.isEmpty()) return "Canon SX not found";
        if(found.size()>1) return "Several cameras found · Choose one in Discover Canon SX";
        String address=found.get(0).address();
        if(!address.equals(canon.cameraHost)) {
            synchronized(settingsIo) {
                SettingsFile.Snapshot disk=readCurrentSettings();
                SettingsFile.requireUnchanged(before,disk.values(),6,7,MANUAL_CAMERA);
                if(!canSearchCanon(revision)) return "";
                String[] values=disk.values().clone();
                values[6]=address;
                storeSettings(disk.withValues(values),false);
                applySavedSettingsWhenIdle();
            }
        }
        return "Canon SX found · "+address;
    }

    private List<DeviceDiscovery.Device> scanCanon(CameraSettings requested,long revision) throws Exception {
        try {
            var found=DeviceDiscovery.find(network,gdl.route(),false,requested.cameraHost,requested.cameraPort,()->canSearchCanon(revision));
            if(canSearchCanon(revision)) camera.discoveryResult(!found.isEmpty(),found.isEmpty()?"Canon SX not found":found.get(0).address());
            return found;
        } catch(Exception failure) {
            if(canSearchCanon(revision)) camera.discoveryResult(false,Objects.toString(failure.getMessage(),"Discovery failed"));
            throw failure;
        }
    }

    private boolean canSearchCanon(long route) {
        return motionAllowed() && startupWifi.findingCanon(route) && !manualCamera();
    }
    private volatile CameraZoomReader camera;
    private volatile CameraSettings cameraSettings;
    private volatile VideoInput activeVideoInput;
    private LocalVideo localVideo;
    private long localVideoLaunched=-1;
    private Runnable onCameraReleased;
    private int videoRotation;
    private int videoClipMinutes;
    private volatile long cameraSession=-1;
    private volatile CanonRideFeed cameraRide;
    private volatile CameraPosition cameraPosition;

    record CameraPosition(GoTo.Point mount,GoTo.Point surfer,long freshAt,double maxAgeMs,
                                  long wideUntil,double wideFactor) {
        CameraPosition(GoTo.Point mount,GoTo.Point surfer,long freshAt,double maxAgeMs) {
            this(mount,surfer,freshAt,maxAgeMs,-1,1);
        }
        static CameraPosition fromLtf(GoTo.Point pivot,Gpf.Fix fix,double maxAge,long wideUntil,double wideFactor) {
            return fix==null ? null : new CameraPosition(pivot,fix.raw(),fix.received(),maxAge,wideUntil,wideFactor);
        }
        static ZoomPlan.Input zoomInput(CameraPosition p,long session,long now) {
            return zoomInput(p,session,now,false);
        }
        static ZoomPlan.Input zoomInput(CameraPosition p,long session,long now,boolean liveLtf) {
            if(p==null) return new ZoomPlan.Input(Double.NaN,0,false,session,1,liveLtf);
            long age=Math.max(0,now-p.freshAt);
            double range=Geo.distance(p.mount.lat(),p.mount.lon(),p.surfer.lat(),p.surfer.lon());
            return new ZoomPlan.Input(range,age,age<=p.maxAgeMs,session,now<p.wideUntil?p.wideFactor:1,liveLtf);
        }
    }
    private PowerManager.WakeLock wake;
    private Listener listener;
    private boolean foreground,busy,linkingSettings;
    private volatile boolean stopWhenIdle;
    private MountConnection lastMovingMount;
    private String gpsText="GPS waiting for receiver", resultText="Starting FM";
    private String liveGpsRuleText="";
    private String replayMotionText=REPLAY_MOTION_PENDING;
    private Long replayDurationMs,replayFirstStartMs;
    private HsReport hsReport;
    private boolean hsCanCancel;
    private volatile boolean hsCancelled;
    private LiveGpsSource liveGps;
    private boolean calibrating;
    private volatile TargetElevationCheck.Reading sightReading;
    private volatile String sightError;
    String sightError() { return sightError; }
    TargetElevationCheck.Reading sightReading() { return sightReading; }
    TargetElevationCheck.Confirmation confirmedSightReading() {
        String[] current=settings;
        return current==null?null:calibrationSession.checkedElevation(current);
    }

    boolean canAdjustTarget() {
        String[] values=settings;
        return ready() && values!=null && gtiConnection!=null && calibrationSession.reasonFor(values)==null;
    }

    private String targetSetupBlock(String[] values) {
        if(BuildConfig.TARGET_ELEVATION_SIGHT_CHECK) return calibrationSession.surferSetupBlock(values);
        return calibrationSession.reasonFor(values)==null?"":"Calibrate here before aiming at the surfer.";
    }
    boolean surferSetupReady() { return settings!=null && targetSetupBlock(settings).isEmpty(); }

    private volatile GpsCoordinateCapture coordinateCapture;
    private GpsCoordinateCapture.Target lastCaptureTarget;
    private volatile String captureProgress="";
    boolean capturing(GpsCoordinateCapture.Target target) {
        GpsCoordinateCapture capture=coordinateCapture;
        return capture!=null && capture.target==target;
    }
    String captureProgress(GpsCoordinateCapture.Target target) { return target==lastCaptureTarget?captureProgress:""; }
    void cancelGpsCapture() {
        GpsCoordinateCapture capture=coordinateCapture;
        if(capture!=null) capture.cancel();
    }
    private volatile long liveStopRequested=-1;
    private volatile boolean liveStopConfirmed;
    private final Queue<GpsPadEvent> gpsPadEvents=new ConcurrentLinkedQueue<>();
    private Trace gpsPadLog;
    private final LiveGpsSource idleSimulatorGps=new LiveGpsSource(0);
    private LiveGpsFilter idleSimulatorFilter;
    private volatile GpsPadSimulator gpsPad;
    private GpsPadSimulator workerGpsPad;
    private GpsPadSimulator.Playback workerPlayback;
    private List<GoTo.Point> preparedSurferFixes;
    private String preparedFixFile=SurferFixFile.LOCATION;
    private boolean preparingSurferFixes;
    private String surferFileStatus="Save selected modes or load the existing file before Apply.";
    private DatagramSocket gps;
    private InetSocketAddress receiver;
    private DeviceDiscovery.Link gpsLink;
    private LoRaTelemetry.Tracker tracker=new LoRaTelemetry.Tracker();
    private record MapGps(GoTo.Point point,long at,String simulatorId) {}
    private record MapPan(LiveTrackingKml.CameraHeading heading,String state) {}
    private volatile MapGps mapGps;
    private volatile ConnectionFlag.GpsReading gpsFlagReading;
    private volatile MapPan mapPan=new MapPan(null,"Awaiting encoder");
    private LoRaTelemetry latest;
    private Long latestGpsTap;
    private SurferModes.Mode latestGpsMode;
    private volatile long lastReceiverMs=-1;
    private volatile SurferBattery surferBattery=SurferBattery.UNAVAILABLE;
    private long received, lastHello=-5000;
    private volatile String landmarkRangeBlock="";
    String landmarkRangeBlock() { return landmarkRangeBlock; }
    private volatile String[] settings;
    private String workerReferenceIssue;
    private volatile MountConnection gtiConnection;
    private volatile boolean destroyed;
    private long lastGpsUi;
    record Saved(GoTo.Point point,long sequence,long captured,String attempt) {}
    private record GpsSnapshot(LoRaTelemetry fix,long receivedAt,long ageMs) {}
    private record LiveGpsPacket(String line,LoRaTelemetry fix,long receivedAt,String rejection,
                                 String simulatorId,Long lastTap,boolean firstPlaybackFix,SurferModes.Mode mode,Long deviceId) {
        boolean simulated() { return simulatorId!=null; }
    }
    private record GpsPadEvent(String name,long at,String simulatorId,Object[] fields) {
        void write(Trace trace) {
            if(trace!=null) trace.axisEvent(0,name,at,fields);
        }
    }
    record ReplayRowReport(int viewpoint,String callTime,Long sincePreviousCallMs,String stopMotor,long csvDelayMs,Long actualWaitMs,
                           Long callToRequiredStartsMs,Long stopCheckWaitMs,Long rowToBothStoppedMs,String details) {}
    record HsRow(int viewpoint,boolean observed,boolean distanceGapOverLimit,String[] cells,String details) {}
    record HsReport(String summary,List<HsRow> rows,Double gapWarningM) {}
    private record Viewpoint(GoTo.Point point,long delayMs,boolean waitForStop,boolean stopMotor,HighSpeedReplay.SpeedUp speedUp,int row) {}
    private record ReplayStart(GoTo.Reference reference,long measuredStartMs) {}
    private record StopCheck(long elapsedMs,long completedAtMs,String failure) {
        boolean stopped() { return failure==null; }
        String report() {
            return stopped() ? "Both motors reported stopped after "+elapsedMs+" ms." :
                "Motor stop check failed after "+elapsedMs+" ms. "+failure;
        }
    }
    private record HsTiming(GoTo.PanTiming timing,String issue) {
        GoTo.PanTiming require(String axis) throws IOException {
            if(timing==null) throw new IOException("HS "+axis+" setup unavailable. Tap Connect GTi. "+issue);
            return timing;
        }
    }

    private record MountConnection(InetSocketAddress endpoint,DeviceDiscovery.Link link,GoTo.MountSetup setup,
                                   HsTiming pan,HsTiming tilt) {
        GoTo client(GoTo.Trace trace) { return new GoTo(link::udp,endpoint,trace); }
        GoTo.PanTiming requireHsTiming() throws IOException { return pan.require("pan"); }
    }

    interface Listener { void changed(); }
    final class Connection extends Binder { FmService service() { return FmService.this; } }
    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public void onCreate() {
        super.onCreate();
        prefs=getSharedPreferences("fm",MODE_PRIVATE);
        hotspot=HotspotSettings.cached(prefs);
        network=getSystemService(ConnectivityManager.class);
        gdl=new GdlWifi(network,main,this::gdlChanged);
        wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"FM:ConnectedDevices");
        NotificationChannel channel=new NotificationChannel(CHANNEL,"FM connection",NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if(intent!=null && STOP.equals(intent.getAction())) {
            requestStopFm();
            return START_NOT_STICKY;
        }
        if(stopWhenIdle || destroyed) return START_NOT_STICKY;
        if(!foreground) {
            if(Build.VERSION.SDK_INT>=29)
                startForeground(NOTIFICATION,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(NOTIFICATION,notification());
            foreground=true;
            wake.acquire();
            startupWifi.starting=true;
            resultText="Loading FM settings";
            publish(); refreshNotification();
            worker.execute(this::startMonitoring);
        }
        return START_NOT_STICKY;
    }

    private void startMonitoring() {
        String[] values=SettingsFile.cached(prefs);
        String settingsStatus,settingsLocation=null;
        prefs.edit().remove(LAST_CALIBRATION_ERROR).apply();
        try {
            SettingsFile.Loaded stored=SettingsFile.read(this,prefs);
            if(stored!=null) {
                SettingsFile.Snapshot snapshot=stored.snapshot();
                values=snapshot.values();
                byte[] contents=stored.contents();
                if(calibrationSession.reconcile(values)) contents=SettingsFile.write(this,prefs,snapshot);
                recordSettingsLoad(snapshot,contents);
                settingsLocation=stored.location();
                settingsStatus="FM active · Settings loaded from "+settingsLocation;
                if(!stored.warning().isEmpty()) settingsStatus+="\n"+stored.warning();
                if(!SettingsFile.LOCATION.equals(settingsLocation))
                    settingsStatus+="\nUse Link FM settings folder to load "+SettingsFile.LOCATION+".";
            } else {
                calibrationSession.reconcile(values);
                SettingsFile.Snapshot created=new SettingsFile.Snapshot(values,"",hotspot);
                recordSettingsLoad(created,SettingsFile.write(this,prefs,created));
                settingsLocation=SettingsFile.LOCATION;
                settingsStatus="FM active · Settings created at "+settingsLocation;
            }
        } catch(Exception e) { settingsStatus="Settings file unavailable: "+e.getMessage()+" · Using cached settings"; }
        settingsFolderNeedsLink=!SettingsFile.LOCATION.equals(settingsLocation);
        calibrationSession.reconcile(values);
        SettingsFile.cache(prefs,values);
        apply(values);
        configureCamera(values);
        settingsLoaded=true;
        main.post(this::publish);
        settingsWatcher.scheduleWithFixedDelay(this::checkSettingsFile,1,2,TimeUnit.SECONDS);

        // Publishing a startup record makes the public folder available before any attempt.
        String startup=settingsStatus+"\n"+publishStartupLog(settingsStatus,settingsLocation,values);
        if(!motionAllowed()) return;
        main.post(()->{
            if(startupWifi.useOriginalRoute() && motionAllowed()) {
                resultText="Finding GTi on local Wi-Fi";
                publish(); refreshNotification();
            }
        });
        String mountStatus=startupWifi.useOriginalRoute()?connectMount(MountConnect.STARTUP,startupWifi.routeRevision()):"";
        if(destroyed) return;
        worker.scheduleWithFixedDelay(this::readGps,0,75,TimeUnit.MILLISECONDS);
        main.post(()->{
            startupWifi.starting=false;
            if(!motionAllowed()) return;
            if(startupWifi.useOriginalRoute()) resultText=mountStatus+"\n"+startup;
            else gtiConnection=null;
            discoverGdlIfReady();
            publish(); refreshNotification();
        });
    }

    private String publishStartupLog(String settingsStatus,String settingsLocation,String[] values) {
        String id=UUID.randomUUID().toString().substring(0,12);
        try {
            Trace log=new Trace(this,"FM-session-"+id+".jsonl",id);
            try(log) {
                log.event("service_started","wallTimeMs",System.currentTimeMillis(),
                    "build",BuildConfig.VERSION_NAME,"settingsStatus",settingsStatus,"logsDirectory",AttemptDownload.DIRECTORY,
                    "settingsLocation",settingsLocation,"canonZoomScales",values[CameraSettings.SCALES],
                    "manualCamera",Boolean.parseBoolean(values[MANUAL_CAMERA]),"mountCoordinates",MountCoordinates.format(values));
            }
            if(log.downloadError!=null)
                return "Could not create "+AttemptDownload.DIRECTORY+": "+log.downloadError;
            return "Logs: "+AttemptDownload.DIRECTORY;
        } catch(IOException e) {
            return "Could not save the FM startup log: "+e.getMessage();
        }
    }

    private Notification notification() {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,FmService.class).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        String summary=stopWhenIdle?resultText():(busy || startupWifi.starting || startupWifi.requesting)?resultText:"Receiving GPS · Tap to open FM";
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("FM is running").setContentText(summary.split("\n",2)[0])
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(new Notification.Action.Builder(null,"Stop FM",stop).build()).build();
    }
    private void refreshNotification() {
        if(foreground) getSystemService(NotificationManager.class).notify(NOTIFICATION,notification());
    }
    boolean stopping() { return stopWhenIdle; }
    private boolean finishingLocalVideo;
    private boolean motionAllowed() { return !destroyed && !stopWhenIdle; }

    void requestStopFm() {
        if(stopWhenIdle || destroyed) return;
        stopWhenIdle=true;
        var burst=ltfPhotos;
        if(burst!=null) burst.cancel();
        boolean tracking=liveGps!=null;
        if(tracking) stopLiveTracking();
        else if(ltg2Running) endCameraSession();
        else if(replayingSession) stopSessionReplay();
        hsCancelled=true;
        cancelGpsCapture();
        if(camera!=null) camera.cancelOneShotZoom();
        resultText="Waiting for full stop";
        publish();
        refreshNotification();
        worker.execute(()->finishShutdown(tracking));
    }

    private GoTo shutdownClient(MountConnection mount,GoTo.Trace trace) {
        // Resolve the Wi-Fi route for each retry so reconnecting can confirm a lost Stop reply.
        return new GoTo(()->{
            try { return mount.link().udp(); }
            catch(IOException unavailable) { return deviceLink(mount.endpoint().getHostString()).udp(); }
        },mount.endpoint(),trace,
            LiveTracking.RETAINED_REPLY_PORTS);
    }

    private void finishShutdown(boolean tracking) {
        MountConnection mount=lastMovingMount!=null?lastMovingMount:gtiConnection;
        if(mount!=null && !(tracking && liveStopConfirmed)) {
            String id=UUID.randomUUID().toString().substring(0,12);
            Trace log=null;
            try { log=new Trace(this,"FM-stop-"+id+".jsonl",id); }
            catch(IOException error) { android.util.Log.w("FM","Stop log unavailable",error); }
            try {
                GoTo.Trace trace=log==null?(name,fields)->android.util.Log.d("FM",name):log;
                if(!LiveTracking.awaitFullStop(shutdownClient(mount,trace),()->!destroyed)) return;
            } catch(InterruptedException e) {
                Thread.currentThread().interrupt();
                if(!destroyed) worker.execute(()->finishShutdown(false));
                return;
            } finally {
                if(log!=null) try {log.close();} catch(IOException e){android.util.Log.w("FM","Stop log",e);}
            }
        }
        main.post(()->{
            if(destroyed) return;
            resultText=mount==null?"FM stopped · GTi disconnected":"FM stopped · Both motors stopped";
            LocalVideo recorder=localVideo;
            localVideo=null;
            if(recorder==null) stopMonitoring();
            else {
                finishingLocalVideo=true;
                publish();
                recorder.close(()->main.post(this::stopMonitoring));
            }
        });
    }

    private boolean cameraShutdownQueued;
    private void closeCameraAndWifi() {
        if(cameraShutdownQueued) return;
        cameraShutdownQueued=true;
        if(camera==null) gdl.release();
        else camera.close(()->main.post(gdl::release));
    }

    private void stopMonitoring() {
        closeCameraAndWifi();
        foreground=false;
        destroyed=true;
        gtiConnection=null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        publish();
    }
    @Override public void onDestroy() {
        destroyed=true;
        var burst=ltfPhotos;
        if(burst==null) closeCameraAndWifi();
        else {
            burst.cancel();
            // Keep the mount route available until SNAP release and motor cleanup finish.
            worker.execute(()->main.post(this::closeCameraAndWifi));
        }
        settingsWatcher.shutdown(); // Finish any accepted file save.
        cancelGpsCapture();
        cameraSession=-1;
        if(localVideo!=null) { localVideo.close(()->{}); localVideo=null; }
        gtiConnection=null;
        stopGpsSimulator();
        worker.execute(()->{
            drainGpsPadEvents(null);
            resetGps();
        });
        worker.shutdown();
        surferFiles.shutdown();
        if(wake.isHeld()) wake.release();
        listener=null;
        super.onDestroy();
    }
    void attach(Listener next) { listener=next; publish(); }
    void detach(Listener previous) { if(listener==previous) listener=null; }
    private void publish() { if(listener!=null) listener.changed(); }
    String gpsText() { return gpsText; }
    String liveGpsRuleText() { return liveGpsRuleText; }
    private volatile boolean gtiExchangeFailed;

    VideoInput dashboardVideoInput() {
        return cameraSettings==null?VideoInput.parse(prefs.getString(KEYS[VIDEO_INPUT],DEFAULTS[VIDEO_INPUT])):videoInput();
    }

    ConnectionFlag connectionFlag(ConnectionFlag.Channel channel) {
        if(channel==ConnectionFlag.Channel.VIDEO_INPUT) {
            CameraSettings configured=cameraSettings;
            VideoInput source=dashboardVideoInput();
            if(configured==null) return source.flag(ConnectionFlag.pending("Loading settings"));
            if(source!=VideoInput.CANON) return source.flag(localRecordingFlag(source));
            if(configured.manual) return source.flag(ConnectionFlag.pending("Manual camera"));
            if(configured.cameraHost.isEmpty()) return source.flag(ConnectionFlag.failed("No Canon IP configured"));
            CameraZoomReader reader=camera;
            return source.flag(reader==null?ConnectionFlag.pending("Waiting for camera"):reader.flags.link);
        }
        if(channel==ConnectionFlag.Channel.GDL) return gdl.flag();
        if(channel==ConnectionFlag.Channel.SURFER_BATTERY)
            return (gpsPad==null?surferBattery:SurferBattery.UNAVAILABLE).flag(GoTo.now());
        if(channel==ConnectionFlag.Channel.TARGET_ELEVATION) {
            String[] values=settings;
            if(values==null) return ConnectionFlag.pending("Loading settings");
            if(calibrationSession.reasonFor(values)!=null) return ConnectionFlag.failed("Calibrate here first");
            var checked=calibrationSession.checkedElevation(values);
            if(checked==null) return ConnectionFlag.failed(Boolean.parseBoolean(values[MANUAL_CAMERA])?"Confirm target elevation":"Sight check required");
            return ConnectionFlag.good(checked.description());
        }
        if(channel==ConnectionFlag.Channel.CALIBRATION) {
            String why=calibrationSession.reason();
            return why==null?ConnectionFlag.good("Calibrated"):ConnectionFlag.failed("Required · "+why);
        }
        String[] saved=settings;
        if(saved==null) return ConnectionFlag.pending("Starting");
        if(channel==ConnectionFlag.Channel.GPS) {
            GpsPadSimulator simulator=gpsPad;
            try {
                return ConnectionFlag.gps(GoTo.now(),lastReceiverMs,gpsFlagReading,number(saved,3),
                    simulator==null?null:simulator.id);
            } catch(IllegalArgumentException invalid) { return ConnectionFlag.failed("Invalid GPS age setting"); }
        }
        if(channel==ConnectionFlag.Channel.GTI) {
            if(gtiConnection==null) return ConnectionFlag.failed("Disconnected");
            return gtiExchangeFailed?ConnectionFlag.failed("Last exchange failed"):ConnectionFlag.good("Last reply OK");
        }
        VideoInput source=videoInput();
        var burst=ltfPhotos;
        if(channel==ConnectionFlag.Channel.RECORDING && burst!=null) return burst.status();
        if(channel==ConnectionFlag.Channel.RECORDING && source!=VideoInput.CANON) return localRecordingFlag(source);
        if(source==VideoInput.PHONE) return ConnectionFlag.idle("Phone video");
        if(manualCamera()) return ConnectionFlag.pending("Manual camera");
        CameraZoomReader reader=camera;
        if(reader==null) return ConnectionFlag.pending("Starting");
        CameraFlags flags=reader.flags;
        return switch(channel) {
            case CANON -> flags.link;
            case RECORDING -> reader.recordingFlag();
            case EVENTS -> flags.events;
            case ZOOM -> flags.zoom;
            default -> throw new AssertionError(channel);
        };
    }

    private ConnectionFlag localRecordingFlag(VideoInput source) {
        if(cameraSession>=0 && localVideoLaunched!=cameraSession) return ConnectionFlag.pending("Waiting for camera permission");
        LocalVideo recorder=localVideo;
        return recorder==null?ConnectionFlag.idle(source.label+" · Idle"):recorder.status(source);
    }

    String gtiStatus() {
        MountConnection mounted=gtiConnection;
        return mounted==null ? "GTi disconnected" :
            "GTi connected · "+mounted.endpoint().getHostString()+":"+mounted.endpoint().getPort();
    }
    String resultText() {
        if(stopWhenIdle && !destroyed) {
            return finishingLocalVideo?"Finishing video recording":"Waiting for full stop";
        }
        if(liveGps!=null && liveStopRequested>=0) return liveStopConfirmed?"Both motors stopped":"Waiting for full stop";
        return resultText;
    }
    List<ReplayRowReport> replayReports() { return Collections.unmodifiableList(replayReports); }
    String replayMotionText() { return replayMotionText; }
    Long replayDurationMs() { return replayDurationMs; }
    Long replayFirstStartMs() { return replayFirstStartMs; }
    HsReport hsReport() { return hsReport; }
    boolean canCancelHs() { return hsCanCancel&&!hsCancelled; }
    void cancelHs() {
        if(!canCancelHs()) return;
        hsCancelled=true;
        publish();
    }
    boolean canStopLiveTracking() { return liveGps!=null&&liveStopRequested<0; }
    double liveOffsetM() { return liveGps==null?0:liveGps.offsetM(); }

    boolean gpsSimulatorActive() { return gpsPad!=null; }
    long realFixAgeMs() {
        MapGps fix=mapGps;
        return fix==null || fix.simulatorId()!=null ? -1 : Math.max(0,GoTo.now()-fix.at());
    }

    SurferModes.Mode continuousSurferMode() {
        GpsPadSimulator selected=gpsPad;
        return selected==null?null:selected.mode();
    }

    void selectContinuousSurferMode(SurferModes.Mode mode) {
        GpsPadSimulator selected=gpsPad;
        if(selected==null||(!ready()&&!canStopLiveTracking())) return;
        long selectedAt=GoTo.now();
        String[] saved=SettingsFile.cached(prefs);
        double bearing=mode==null?90:surferBearing(saved);
        long limitMs=mode==null||mode==SurferModes.Mode.SITTING?0:
            SurferModes.continuousDurationMs(prefs.getString(mode.durationPreference(),SurferModes.DEFAULT_CONTINUOUS_SECONDS));
        if(selected.selectMode(mode,bearing,selectedAt,limitMs)&&mode==null)
            queueGpsPadEvent("gps_simulator_mode_cleared",selected);
        publish();
    }

    private static double surferBearing(String[] saved) {
        try {
            return Geo.wrap(Geo.bearing(number(saved,MountCoordinates.LATITUDE),
                number(saved,MountCoordinates.LONGITUDE),number(saved,LandmarkCalibration.LANDMARK_LAT),
                number(saved,LandmarkCalibration.LANDMARK_LON))+90);
        } catch(IllegalArgumentException unavailable) {
            return 90;
        }
    }

    boolean preparingSurferFixes() { return preparingSurferFixes; }
    boolean canApplySurferModes() { return gpsPad!=null && preparedSurferFixes!=null && (ready()||canStopLiveTracking()); }
    String surferFileStatus() { return surferFileStatus; }
    String surferPlaybackStatus() {
        GpsPadSimulator source=gpsPad;
        return source==null?"":source.playbackStatus();
    }

    void invalidateSurferPreparation() {
        if(preparedSurferFixes==null) return;
        preparedSurferFixes=null;
        surferFileStatus="Modes changed. Save or load the file before Apply.";
        publish();
    }

    enum SimulatorFile { SAVE_CSV, LOAD_CSV, LOAD_KML }

    int simulatorRateHz() { return prefs.getInt(GpsPadSimulator.RATE_PREF,GpsPadSimulator.DEFAULT_RATE_HZ); }

    void setSimulatorRate(int hz) {
        GpsPadSimulator selected=gpsPad;
        if(selected==null || hz==simulatorRateHz()) return;
        selected.setRateHz(hz);
        prefs.edit().putInt(GpsPadSimulator.RATE_PREF,hz).apply();
        queueGpsPadEvent("gps_simulator_rate_changed",selected,"rawFixesPerSecond",hz);
        publish();
    }

    void prepareSurferModes(List<SurferModes.Mode> modes,int rideSeconds,SimulatorFile action,Uri file,String name) {
        if(gpsPad==null||preparingSurferFixes||(!ready()&&!canStopLiveTracking())) return;
        preparingSurferFixes=true;
        preparedSurferFixes=null;
        boolean load=action!=SimulatorFile.SAVE_CSV;
        String source=action==SimulatorFile.LOAD_KML?name:SurferFixFile.LOCATION;
        int hz=simulatorRateHz();
        surferFileStatus=(load?"Loading ":"Saving ")+source;
        publish();
        String[] saved=SettingsFile.cached(prefs);
        surferFiles.execute(()->{
            try {
                List<GoTo.Point> fixes;
                if(action==SimulatorFile.LOAD_KML) {
                    try(InputStream input=getContentResolver().openInputStream(file)) {
                        if(input==null) throw new IOException("Could not open "+source);
                        fixes=LoRaTesterKml.read(input);
                    }
                } else if(load) fixes=SurferFixFile.load(this,prefs);
                else {
                    var landmark=new GoTo.Point(number(saved,LandmarkCalibration.LANDMARK_LAT),
                        number(saved,LandmarkCalibration.LANDMARK_LON),Double.NaN);
                    if(!Geo.valid(landmark.lat(),landmark.lon())) throw new IOException("Save valid landmark coordinates");
                    fixes=SurferModes.generate(landmark,surferBearing(saved),modes,rideSeconds,hz);
                    SurferFixFile.save(this,prefs,fixes);
                    if(modes.contains(SurferModes.Mode.RIDING))
                        prefs.edit().putInt(SurferModes.RIDE_SECONDS_PREF,rideSeconds).apply();
                }
                main.post(()->finishSurferPreparation(fixes,source,(load?"Loaded ":"Saved ")+source+" · "+fixes.size()+" fixes ready"));
            } catch(IOException|RuntimeException failure) {
                main.post(()->finishSurferPreparation(null,source,(load?"Could not load":"Could not save")+" · "+failure.getMessage()));
            }
        });
    }

    private void finishSurferPreparation(List<GoTo.Point> fixes,String source,String status) {
        if(destroyed) return;
        preparedSurferFixes=fixes;
        preparedFixFile=source;
        preparingSurferFixes=false;
        surferFileStatus=status;
        publish();
    }

    void applySurferModes() {
        long pressedAt=GoTo.now();
        if(!canApplySurferModes()) return;
        GpsPadSimulator selected=gpsPad;
        var playback=selected.apply(preparedSurferFixes,pressedAt,canStopLiveTracking());
        queueGpsPadEvent("gps_simulator_apply",selected,"playback",playback.number(),"pressMs",pressedAt,
            "fixCount",playback.fixes().size(),"file",preparedFixFile,"measurePan",playback.measurePan(),"rawFixesPerSecond",simulatorRateHz(),
            "scheduledDurationMs",(playback.fixes().size()-1L)*1000/simulatorRateHz());
        publish();
    }

    void toggleGpsSimulator() {
        if(!ready()&&!canStopLiveTracking()) return;
        if(gpsPad==null) {
            String[] saved=SettingsFile.cached(prefs);
            try {
                double lat=number(saved,LandmarkCalibration.LANDMARK_LAT);
                double lon=number(saved,LandmarkCalibration.LANDMARK_LON);
                GpsPadSimulator simulator=new GpsPadSimulator(lat,lon);
                simulator.setRateHz(simulatorRateHz());
                queueGpsPadEvent("gps_simulator_started",simulator,"latitude",lat,"longitude",lon,"rawFixesPerSecond",simulatorRateHz(),
                    "build",BuildConfig.VERSION_NAME,"wallTimeMs",System.currentTimeMillis());
                gpsPad=simulator;
            } catch(IllegalArgumentException e) {
                updateResult("Save the landmark coordinates before starting GP Simulator");
                return;
            }
        } else stopGpsSimulator();
        gpsText=gpsPad==null?"Waiting for LoRa GPS":"Waiting for the first simulated GPS fix";
        liveGpsRuleText="";
        publish();
    }

    void moveGpsSimulator(GpsPadSimulator.Move move,double metres) {
        GpsPadSimulator selected=gpsPad;
        if(selected==null) return;
        GpsPadSimulator.Tap tap=selected.move(move,metres);
        queueGpsPadEvent("gps_simulator_tap",selected,"tap",tap.number(),"direction",move.name(),
            "offsetM",metres,"latitude",tap.position().lat(),"longitude",tap.position().lon());
    }

    private void stopGpsSimulator() {
        GpsPadSimulator selected=gpsPad;
        if(selected==null) return;
        queueGpsPadEvent("gps_simulator_stopped",selected);
        gpsPad=null;
    }

    private void queueGpsPadEvent(String event,GpsPadSimulator simulator,Object... data) {
        Object[] fields=Arrays.copyOf(data,data.length+2);
        fields[data.length]="simulatorRun";
        fields[data.length+1]=simulator.id;
        gpsPadEvents.add(new GpsPadEvent(event,GoTo.now(),simulator.id,fields));
    }

    private void drainGpsPadEvents(Trace liveLog) {
        for(GpsPadEvent event;(event=gpsPadEvents.poll())!=null;) {
            try {
                if(event.name().equals("gps_simulator_started"))
                    gpsPadLog=new Trace(this,"FM-simulator-"+event.simulatorId()+".jsonl",event.simulatorId());
                event.write(gpsPadLog);
                if(event.name().equals("gps_simulator_stopped")&&gpsPadLog!=null) {
                    Trace completed=gpsPadLog;
                    gpsPadLog=null;
                    completed.close();
                    if(completed.downloadError!=null) updateResult("GP Simulator log · "+completed.downloadError);
                }
            } catch(IOException|RuntimeException failure) {
                updateResult("GP Simulator log · "+failure.getMessage());
            }
            event.write(liveLog);
        }
    }

    void offsetSurferPosition(double stepM) {
        if(!canStopLiveTracking()||gpsPad!=null) return;
        liveGps.advance(GoTo.now(),stepM);
        publish();
    }

    void stopLiveTracking() {
        if(!canStopLiveTracking()) return;
        liveStopRequested=GoTo.now();
        endCameraSession();
        resultText="Waiting for full stop";
        publish();
        refreshNotification();
    }

    boolean calibrating() { return calibrating; }
    String calibrationError() { return prefs.getString(LAST_CALIBRATION_ERROR,""); }
    boolean stopped() { return destroyed; }
    private boolean serviceIdle() { return foreground && motionAllowed() && !busy && !linkingSettings; }
    boolean ready() { return startupWifi.canUseMount(serviceIdle()); }
    boolean canConnectHotspot() { return startupWifi.canRequest(serviceIdle()); }
    boolean settingsLoaded() { return settingsLoaded; }
    boolean linkingSettingsFolder() { return linkingSettings; }
    boolean settingsEditable() {
        return foreground && motionAllowed() && !calibrating && !replayingSession && !ltg2Running && !ltfRunning && SettingsAutosave.editable(settingsLoaded(),liveGps!=null,liveStopConfirmed);
    }
    private void begin(String message) { busy=true; resultText=message; publish(); refreshNotification(); }
    private void finish(String message) { finish(message,null); }

    private void finish(String message,String calibrationFailure) {
        main.post(()->{
            resultText=message; busy=false;
            if(calibrationFailure!=null) {
                calibrating=false;
                prefs.edit().putString(LAST_CALIBRATION_ERROR,calibrationFailure).apply();
            }
            discoverGdlIfReady();
            publish(); refreshNotification();
        });
    }
    private void reportReplayRow(ReplayRowReport row) {
        main.post(()->{
            replayReports.add(row);
            resultText=row.details();
            publish();
            refreshNotification();
        });
    }

    private void updateResult(String message) { main.post(()->{resultText=message;publish();refreshNotification();}); }
    private void publishGps(String value,GpsPadSimulator source) {
        main.post(()->{
            if(gpsPad!=source) return;
            gpsText=value;
            publish();
        });
    }

    void linkSettingsFolder(Uri tree,int flags,Runnable refreshForm) {
        if(!settingsEditable() || linkingSettings) return;
        linkingSettings=true;
        setSettingsFileStatus("Reading "+SettingsFile.LOCATION);
        settingsWatcher.execute(()->{
            try {
                synchronized(settingsIo) {
                    SettingsFile.Loaded loaded=SettingsFile.linkFolder(this,prefs,tree,flags);
                    settingsFolderNeedsLink=false;
                    SettingsFile.Snapshot snapshot=loaded.snapshot();
                    String[] values=snapshot.values();
                    byte[] contents=loaded.contents();
                    if(calibrationSession.reconcile(values)) contents=SettingsFile.write(this,prefs,snapshot);
                    reconcileSightReading(values);
                    SettingsFile.cache(prefs,values);
                    configureCamera(values);
                    settingsRevision++;
                    applySavedSettingsWhenIdle();
                    recordSettingsLoad(snapshot,contents);
                    String status="Loaded "+SettingsFile.LOCATION;
                    if(!loaded.warning().isEmpty()) status+="\n"+loaded.warning();
                    String coordinates=MountCoordinates.format(values);
                    if(!coordinates.isEmpty()) status+="\nMount coordinates · "+coordinates;
                    if(!LandmarkCalibration.hasReference(values)) {
                        prefs.edit().remove(LAST_CALIBRATION_ERROR).apply();
                        status+="\nCentre the landmark and tap Calibrate here.";
                    }
                    setSettingsFileStatus(status);
                }
            } catch(Exception e) {
                setSettingsFileStatus("Could not link settings folder: "+e.getMessage());
            } finally {
                main.post(()->{
                    linkingSettings=false;
                    refreshForm.run();
                    discoverGdlIfReady();
                    publish();
                });
            }
        });
    }

    void releaseOldReplayFile(String previous) {
        // An active replay keeps its grant until the mount worker finishes reading it.
        worker.execute(()->main.post(()->{
            if(previous.equals(prefs.getString(REPLAY_URI,""))) return;
            try { getContentResolver().releasePersistableUriPermission(Uri.parse(previous),Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch(SecurityException ignored) { }
        }));
    }

    void saveEdit(SettingsAutosave.Edit edit, Consumer<String> completed) {
        if(!settingsEditable()) {
            completed.accept("Settings are unavailable");
            return;
        }
        settingsWatcher.execute(()->{
            String error=null;
            try {
                synchronized(settingsIo) {
                    SettingsFile.Snapshot disk=readCurrentSettings();
                    String[] values=disk.values().clone();
                    edit.apply(values);
                    LandmarkCalibration.clearStaleReference(disk.values(),values);
                    storeSettings(disk.withValues(values),false);
                    applySavedSettingsWhenIdle();
                }
            } catch(Exception e) {
                error=Objects.toString(e.getMessage(),e.getClass().getSimpleName());
            }
            String result=error;
            main.post(()->completed.accept(result));
        });
    }

    void connectGti() {
        if(!canConnectMount()) return;
        startupWifi.startDeviceSearch(true);
        long route=startupWifi.routeRevision();
        begin("Finding GTi…");
        worker.execute(()->{
            String message=connectMount(MountConnect.BUTTON,route);
            main.post(()->startupWifi.finishDiscovery(route));
            finish(message);
        });
    }

    private enum MountConnect { STARTUP, HOTSPOT, BUTTON }

    private boolean sameConnectRoute(MountConnect trigger,long route) {
        return trigger==MountConnect.STARTUP?startupWifi.useOriginalRoute():route==startupWifi.routeRevision();
    }

    private void requireConnectRoute(MountConnect trigger,long route) throws IOException {
        if(!motionAllowed()) throw new IOException("FM stopped before connecting to GTi");
        if(!sameConnectRoute(trigger,route)) throw new IOException("Wi-Fi changed while finding GTi");
    }

    private String connectMount(MountConnect trigger,long route) {
        gtiConnection=null;
        String id=UUID.randomUUID().toString().substring(0,12);
        String name="FM-"+id+".jsonl";
        String message;
        Trace trace=null;
        try(Trace log=new Trace(this,name,id)) {
            trace=log;
            prefs.edit().putString("lastLog",name).apply();
            log.event("gti_connect_attempt","wallTimeMs",System.currentTimeMillis(),"host",settings[4],"port",settings[5],
                "trigger",trigger.name().toLowerCase(java.util.Locale.ROOT));
            try {
                requireConnectRoute(trigger,route);
                DeviceDiscovery.Link link=deviceLink(settings[4]);
                DeviceDiscovery.Device discovered=DeviceDiscovery.findStartupMount(link,settings[4],port(5),
                    ()->motionAllowed() && sameConnectRoute(trigger,route));
                requireConnectRoute(trigger,route);
                SettingsFile.requireUnchanged(settings,SettingsFile.cached(prefs),4,5);
                log.event(trigger==MountConnect.BUTTON?"gti_button_discovery":"gti_startup_discovery",
                    "address",discovered.address(),"identity",discovered.identity());
                String[] candidate=!settings[4].equals(discovered.address())?settings.clone():null;
                if(candidate!=null) candidate[4]=discovered.address();
                String[] selectedEndpoint=candidate==null?settings:candidate;
                InetSocketAddress target=new InetSocketAddress(InetAddress.getByName(discovered.address()),port(5));
                GoTo client=new GoTo(()->{ requireConnectRoute(trigger,route); return link.udp(); },target,log);
                GoTo.MountSetup setup=client.connect(()->{
                    requireConnectRoute(trigger,route);
                    rememberDiscoveredEndpoint(candidate,log);
                    invalidateReferenceForInitialization(settings,log);
                });
                requireConnectRoute(trigger,route);
                rememberDiscoveredEndpoint(candidate,log);
                HsTiming pan=readHsTiming(client,1,log);
                HsTiming tilt=readHsTiming(client,2,log);
                requireConnectRoute(trigger,route);
                SettingsFile.requireUnchanged(selectedEndpoint,SettingsFile.cached(prefs),4,5);
                gtiExchangeFailed=false;
                gtiConnection=new MountConnection(target,link,setup,pan,tilt);
                log.event("gti_connected","panCpr",setup.panCpr(),"tiltCpr",setup.tiltCpr(),
                    "panFirmware",setup.panFirmware(),"tiltFirmware",setup.tiltFirmware());
                message=LandmarkCalibration.hasReference(settings)?"GTi connected":
                    "GTi connected. Centre the landmark and tap Calibrate here.";
                if(pan.issue()!=null) message+="\nHS pan setup unavailable · "+pan.issue();
                if(tilt.issue()!=null) message+="\nHS tilt setup unavailable · "+tilt.issue();
            } catch(Exception failure) {
                if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
                log.event("gti_connect_failed","reason",failure.toString());
                message="GTi connection failed: "+Objects.toString(failure.getMessage(),failure.getClass().getSimpleName());
            }
            message+="\nAttempt "+id+" · "+log.location();
            log.event("gti_connect_result","display",message);
        } catch(IOException failure) {
            message=gtiStatus()+" · Connection log unavailable: "+failure.getMessage();
        }
        return message+(trace==null?"":trace.downloadWarning());
    }

    private static HsTiming readHsTiming(GoTo client,int axis,Trace log) {
        String name=axis==1?"pan":"tilt";
        try {
            GoTo.PanTiming timing=client.readHighSpeedTiming(axis);
            log.event("hs_"+name+"_timing_cached","axis",axis,"timerHz",timing.frequency(),"highSpeedRatio",timing.ratio());
            return new HsTiming(timing,null);
        } catch(IOException failure) {
            log.event("hs_"+name+"_setup_issue","axis",axis,"reason",failure.getMessage());
            return new HsTiming(null,failure.getMessage());
        }
    }

    private void rememberDiscoveredEndpoint(String[] candidate,Trace log) throws IOException {
        if(candidate==null||candidate[4].equals(settings[4])) return;
        boolean cleared=LandmarkCalibration.clearStaleReference(settings,candidate);
        try { persistSettings(candidate,4,5); }
        catch(Exception failure) { throw new IOException("Could not save discovered GTi address "+candidate[4]+": "+
            failure.getMessage(),failure); }
        log.event("gti_discovered_endpoint_saved","address",candidate[4],"referenceCleared",cleared);
    }

    void discover(boolean mount,String[] values,java.util.function.Consumer<List<DeviceDiscovery.Device>> done) {
        if(!ready()) return;
        if(!mount) {
            if(!canConnectDevice() || camera==null || manualCamera()) return;
            startupWifi.startDeviceSearch(false);
            long revision=startupWifi.routeRevision();
            resultText="Finding Canon SX…";
            publish();
            camera.execute(()->{
                try {
                    CameraSettings requested=new CameraSettings(values);
                    List<DeviceDiscovery.Device> found=scanCanon(requested,revision);
                    main.post(()->{
                        if(!startupWifi.findingCanon(revision)) return;
                        startupWifi.finishDiscovery(revision);
                        if(ready() && resultText.equals("Finding Canon SX…")) {
                            resultText=found.isEmpty()?"No camera found":"Select a discovered camera";
                            done.accept(found);
                        }
                        publish();
                    });
                } catch(Exception failure) {
                    main.post(()->{
                        if(!startupWifi.findingCanon(revision)) return;
                        startupWifi.finishDiscovery(revision);
                        if(resultText.equals("Finding Canon SX…")) resultText="Camera discovery: "+failure.getMessage();
                        publish();
                    });
                }
            });
            return;
        }
        begin("Discovering GTi");
        worker.execute(()->{
            String[] before=settings;
            try {
                settings=values;
                int host=mount?4:6;
                List<DeviceDiscovery.Device> found=DeviceDiscovery.find(network,gdl.route(),mount,values[host],port(host+1),this::motionAllowed);
                finish(found.isEmpty()?"No device found":"Select a discovered device");
                main.post(()->done.accept(found));
            } catch(Exception e) { finish("Discovery: "+e.getMessage()); }
            finally { settings=before; }
        });
    }

    void captureGpsCoordinates(GpsCoordinateCapture.Target target,long press,long wallTime,Consumer<GpsCoordinateCapture.Result> done) {
        if(!ready()) return;
        GpsCoordinateCapture capture=new GpsCoordinateCapture(press,target);
        coordinateCapture=capture;
        lastCaptureTarget=target;
        captureProgress="Waiting for fresh LoRa GPS · 0/10";
        String moveReport=resultText;
        begin("Capturing "+target.name+" from LoRa");
        worker.execute(()->{
            String id=UUID.randomUUID().toString().substring(0,12);
            String name="FM-"+target.name+"-"+id+".jsonl";
            Trace trace=null;
            String warning="";
            try {
                trace=new Trace(this,name,id);
                prefs.edit().putString("lastLog",name).apply();
            } catch(IOException|RuntimeException error) {
                warning="\nCapture log unavailable · "+error.getMessage();
            }
            GoTo.Trace log=trace!=null?trace:(event,fields)->android.util.Log.w("FM",event+" "+Arrays.toString(fields));
            boolean simulator=gpsPad!=null;
            log.event(target.name+"_capture_pressed","pressMs",press,"wallTimeMs",wallTime,"build",BuildConfig.VERSION_NAME,
                "gpsSource",simulator?"Simulator":"LoRa","maxGpsAgeMs",settings[3],
                "previousCoordinates",MountCoordinates.format(settings,target.lat,target.lon));
            GpsCoordinateCapture.Result result;
            if(simulator) {
                String why="Select Use LoRa GPS to capture the "+target.name;
                log.event(target.name+"_capture_result","outcome","blocked","reason",why);
                result=new GpsCoordinateCapture.Result(null,why);
            } else {
                selectGpsSource(null);
                result=capture.run(settings,collect->readReceiverGps(GoTo.now(),packet->{
                    log.event(target.name+"_receiver_packet","line",packet.line(),"receivedMs",packet.receivedAt(),
                        "accepted",packet.rejection()==null,"reason",packet.rejection(),"deviceId",packet.deviceId());
                    if(packet.rejection()==null) collect.accept(new GpsCoordinateCapture.Reading(packet.fix(),packet.receivedAt()));
                }),GoTo::now,()->Thread.sleep(100),next->persistSettings(next,target.lat,target.lon),status->{
                    captureProgress=status;
                    main.post(this::publish);
                },log);
            }
            if(trace!=null) {
                try {
                    trace.close();
                    warning="\nLog · "+trace.location()+trace.downloadWarning();
                } catch(IOException|RuntimeException error) {
                    warning="\nCould not publish capture log · "+error.getMessage();
                }
            }
            GpsCoordinateCapture.Result display=new GpsCoordinateCapture.Result(result.coordinates(),result.message()+warning);
            main.post(()->{
                coordinateCapture=null;
                captureProgress=display.message();
                done.accept(display);
            });
            finish(moveReport);
        });
    }

    void calibrateHere(String[] values,String mountInput,String landmarkInput) {
        if(!ready()) return;
        calibrating=true;
        begin("Calibrating at landmark");
        worker.execute(()->{
            String id=UUID.randomUUID().toString().substring(0,12);
            String name="FM-"+id+".jsonl";
            String display;
            String failure="";
            boolean saved=false;
            Trace trace=null;
            try(Trace log=new Trace(this,name,id)) {
                trace=log;
                prefs.edit().putString("lastLog",name).apply();
                log.event("calibration_attempt","wallTimeMs",System.currentTimeMillis(),"build",BuildConfig.VERSION_NAME,
                    "settings",new JSONArray(Arrays.asList(values)));
                try {
                    MountCoordinates.apply(mountInput,values);
                    MountCoordinates.apply(landmarkInput,values,LandmarkCalibration.LANDMARK_LAT,
                        LandmarkCalibration.LANDMARK_LON,LandmarkCalibration.COORDINATES);
                    if(values[MountCoordinates.LATITUDE].isEmpty())
                        throw new IllegalArgumentException("Paste the Mount coordinates pair in Settings, then tap Calibrate here");
                    if(values[LandmarkCalibration.LANDMARK_LAT].isEmpty())
                        throw new IllegalArgumentException("Enter Landmark coordinates, then tap Calibrate here");
                    log.event("calibration_inputs","settings",new JSONArray(Arrays.asList(values)));
                    LandmarkCalibration calibration=captureLandmark(values,log);
                    synchronized(settingsIo) {
                        SettingsFile.Snapshot disk=readCurrentSettings();
                        if(!LandmarkCalibration.basis(values).equals(LandmarkCalibration.basis(disk.values())))
                            throw new IOException("Mount or landmark changed during calibration");
                        String[] merged=SettingsFile.mergeEdit(settings,values,disk.values());
                        if(!LandmarkCalibration.basis(values).equals(LandmarkCalibration.basis(merged))
                            || !LandmarkCalibration.hasReference(merged))
                            throw new IOException("Mount or landmark changed during calibration");
                        storeSettings(disk.withValues(merged),true);
                        apply(merged);
                    }
                    mapPan=new MapPan(new LiveTrackingKml.CameraHeading(calibration.bearing(),Integer.parseInt(values[14]),GoTo.now()),"Stopped");
                    saved=true;
                    log.event("calibration_saved","bearing",calibration.bearing(),"elevation",calibration.elevation(),
                        "panCount",values[LandmarkCalibration.PAN_COUNT],"tiltCount",values[LandmarkCalibration.TILT_COUNT]);
                    display="Landmark calibrated and saved · "+LandmarkCalibration.describe(values);
                } catch(Exception e) {
                    log.event("calibration_failed","reason",e.toString());
                    failure=Objects.toString(e.getMessage(),e.getClass().getSimpleName());
                    display="Calibration failed: "+failure;
                }
                display+="\nAttempt "+id+" · "+log.location();
                log.event("calibration_result","display",display);
            } catch(IOException e) {
                String logIssue="Calibration log unavailable: "+e.getMessage();
                if(!saved && failure.isEmpty()) failure=logIssue;
                display=saved ? "Landmark calibrated and saved\n"+logIssue :
                    "Calibration failed: "+failure;
            }
            finish(display+(trace==null?"":trace.downloadWarning()),failure);
        });
    }

    private void reconcileSightReading(String[] values) {
        calibrationSession.checkTargetValue(values);
        var reading=sightReading;
        if(calibrationSession.reasonFor(values)!=null || (reading!=null && !sameSightHeight(reading,values))) sightReading=null;
    }

    private static boolean sameSightHeight(TargetElevationCheck.Reading reading,String[] values) {
        try { return reading!=null && reading.saved()==Double.parseDouble(values[TargetElevationCheck.TARGET]); }
        catch(NumberFormatException invalid) { return false; }
    }

    void adjustTarget(TargetElevationCheck.Action action,double range,double enteredTarget) {
        if(!canAdjustTarget()) return;
        TargetElevationCheck.Reading previous=sightReading;
        sightError=null;
        begin("Adjust target elevation · "+action);
        worker.execute(()->{
            String id=UUID.randomUUID().toString().substring(0,12);
            String result;
            try(Trace log=new Trace(this,"FM-elevation-"+id+".jsonl",id)) {
                try {
                    result=performElevationAction(action,range,enteredTarget,previous,log);
                } catch(Exception e) {
                    log.event("target_elevation_failed","action",action.name(),"reason",e.toString());
                    throw e;
                }
            } catch(Exception e) {
                result="Target elevation check · "+Objects.toString(e.getMessage(),e.toString());
                sightError=result;
            }
            finish(result);
        });
    }

    private String performElevationAction(TargetElevationCheck.Action action,double range,double enteredTarget,
                                          TargetElevationCheck.Reading previous,Trace log) throws Exception {
        String[] values=SettingsFile.cached(prefs);
        apply(values);
        // The field is captured at the button press. Never slew to a different value after autosave.
        if(action==TargetElevationCheck.Action.AIM && enteredTarget!=number(values,TargetElevationCheck.TARGET))
            throw new IOException("Target elevation changed. Check the field and tap Aim at distance again.");
        if(action==TargetElevationCheck.Action.ACCEPT_SAVED) {
            double saved=number(values,TargetElevationCheck.TARGET);
            synchronized(settingsIo) {
                String[] current=readCurrentSettings().values();
                if(!motionAllowed() || gtiConnection==null || saved!=number(current,TargetElevationCheck.TARGET))
                    throw new IOException("Setup changed. Check the saved elevation again.");
                var accepted=TargetElevationCheck.Confirmation.withoutSightCheck(saved);
                calibrationSession.verifiedElevation(current,accepted);
                sightReading=null;
                apply(current);
                log.event("target_elevation_accepted_without_sight","savedM",saved,"manualCamera",true);
                return "Target elevation · "+accepted.description();
            }
        }
        var mount=connectedMount();
        return runSightCheck(action,range,previous,mount.client(log),mount.setup());
    }

    String runSightCheck(TargetElevationCheck.Action action,double range,TargetElevationCheck.Reading previous,
                         GoTo gt,GoTo.MountSetup setup) throws Exception {
        var ref=reference();
        var log=gt.trace;
        double saved=number(TargetElevationCheck.TARGET);
        boolean fixedTilt=tiltDisabled(settings);
        boolean aim=action==TargetElevationCheck.Action.AIM;
        boolean measure=action==TargetElevationCheck.Action.MEASURE;
        boolean atDistance=aim || measure;
        if(fixedTilt && aim) throw new IOException("Enable the tilt motor to aim, or use Measure at distance.");
        if(fixedTilt && (action==TargetElevationCheck.Action.TILT_UP || action==TargetElevationCheck.Action.TILT_DOWN))
            throw new IOException("Tilt nudges require tilt to be enabled");
        int panCpr=setup.panCpr(),tiltCpr=setup.tiltCpr();
        if(!motionAllowed()) throw new IOException("FM stopping");
        boolean pan=action==TargetElevationCheck.Action.PAN_LEFT || action==TargetElevationCheck.Action.PAN_RIGHT;
        if(atDistance && (!Double.isFinite(range) || range<=0))
            throw new IllegalArgumentException("Enter a positive horizontal distance");
        if(!pan && !atDistance &&
                (previous==null || previous!=sightReading || previous.range()!=range || previous.saved()!=saved))
            throw new IOException("Tap Measure at distance again");

        if(action==TargetElevationCheck.Action.SAVE) {
            log.event("target_elevation_action","action",action.name(),"fixedTilt",fixedTilt,"rangeM",range,"savedM",saved);
            var snapshot=TargetElevationCheck.snapshot(gt,ref,tiltCpr,range);
            return confirmTargetElevation(action,previous,snapshot,log);
        }

        var enc=TargetElevationCheck.readStopped(gt);
        log.event("target_elevation_action","action",action.name(),"fixedTilt",fixedTilt,"rangeM",range,"savedM",saved,
            "panCount",enc.pan(),"tiltCount",enc.tilt());
        if(!motionAllowed()) throw new IOException("FM stopping");
        if(!pan && !atDistance) {
            TargetElevationCheck.requireSamePointing(previous,enc,panCpr,tiltCpr);
            if(action==TargetElevationCheck.Action.KEEP)
                return confirmTargetElevation(action,previous,previous.keepSaved(),log);
        }
        calibrationSession.beginSightCheck();
        sightReading=null;
        if(atDistance) {
            var virtual=Geo.destination(ref.pivot(),GoTo.panHeading(enc.pan(),ref,panCpr),range);
            log.event("target_elevation_virtual_fix","latitude",virtual.lat(),"longitude",virtual.lon(),"rangeM",range);
            if(camera!=null && !manualCamera() && motionAllowed()) camera.zoomOnce("Target elevation check",GoTo.now(),range);
        }
        GoTo.Encoders stopped;
        if(measure) {
            // Measure uses the original stopped encoders and never commands a motor.
            stopped=enc;
        } else {
            int axis=pan?1:2,from=pan?enc.pan():enc.tilt(),cpr=pan?panCpr:tiltCpr;
            int goal;
            if(aim) {
                double angle=Geo.elevation(range,ref.pivot().elevation(),saved);
                goal=GoTo.tiltTarget(angle,ref,tiltCpr);
                log.event("target_elevation_aim","source","target","rangeM",range,"targetM",saved,
                    "tiltDeg",angle,"fromCount",from,"targetCount",goal);
            } else {
                goal=TargetElevationCheck.requestedCount(action,fixedTilt,ref,from,cpr,range);
            }
            TargetElevationCheck.move(gt,axis,from,goal,cpr,this::motionAllowed);
            stopped=gt.captureReference();
        }
        mapPan=new MapPan(new LiveTrackingKml.CameraHeading(GoTo.panHeading(stopped.pan(),ref,panCpr),
            stopped.pan(),GoTo.now()),"Stopped");
        synchronized(settingsIo) {
            String[] latest=SettingsFile.cached(prefs);
            if(calibrationSession.reasonFor(latest)!=null || fixedTilt!=tiltDisabled(latest)
                    || saved!=number(latest,TargetElevationCheck.TARGET))
                throw new IOException("Setup changed. Tap Measure at distance again.");
            if(!pan) sightReading=TargetElevationCheck.measure(stopped,ref,tiltCpr,range,saved);
            if(!pan) log.event("target_elevation_measured","savedM",saved,"proposedM",sightReading.proposed(),
                "rangeM",range,"panCount",stopped.pan(),"tiltCount",stopped.tilt());
            return pan?"Pan stopped · Enter the distance and choose Measure or Aim":sightReading.description();
        }
    }

    private String confirmTargetElevation(TargetElevationCheck.Action action,TargetElevationCheck.Reading previous,
                                          TargetElevationCheck.Confirmation confirmed,GoTo.Trace log) throws Exception {
        synchronized(settingsIo) {
            var disk=readCurrentSettings();
            String[] merged=disk.values().clone();
            if(previous!=sightReading || calibrationSession.reasonFor(merged)!=null
                    || !sameSightHeight(previous,merged) || !motionAllowed())
                throw new IOException("Setup changed. Tap Measure at distance again.");
            if(action==TargetElevationCheck.Action.SAVE) {
                merged[TargetElevationCheck.TARGET]=LiveGpsSource.formatMetres(confirmed.height());
                storeSettings(disk.withValues(merged),false);
            }
            calibrationSession.verifiedElevation(merged,confirmed);
            sightReading=null;
            apply(merged);
        }
        log.event(action==TargetElevationCheck.Action.KEEP?"target_elevation_kept":"target_elevation_saved",
            "previousM",previous.saved(),"proposedM",previous.proposed(),"savedM",confirmed.height(),"checkedRangeM",confirmed.range());
        return "Confirmed target elevation · "+confirmed.description();
    }

    private LandmarkCalibration captureLandmark(String[] values,Trace log) throws IOException {
        String[] before=settings;
        settings=values;
        try {
            GoTo.Point pivot=point(MountCoordinates.LATITUDE,MountCoordinates.LONGITUDE,LandmarkCalibration.PIVOT_ELEVATION);
            GoTo.Point landmark=point(LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,
                LandmarkCalibration.LANDMARK_HEIGHT);
            LandmarkCalibration calibration=LandmarkCalibration.calculate(pivot,landmark);
            if(Math.abs(number(16))!=1||Math.abs(number(17))!=1)
                throw new IllegalArgumentException("Set the pan and tilt signs to 1 or -1 in Landmark calibration");
            GoTo.Encoders encoders=connectedMount().client(log).captureReference();
            calibration.saveReference(values,encoders);
            return calibration;
        } finally { settings=before; }
    }

    private void invalidateReferenceForInitialization(String[] before,Trace log) throws IOException {
        calibrationSession.require("GTi axis needs initialization");
        if(!LandmarkCalibration.hasReference(before)) return;
        String[] cleared=before.clone();
        LandmarkCalibration.clearReference(cleared);
        try {
            persistSettings(cleared);
        } catch(Exception e) {
            throw new IOException("Could not clear the previous calibration before initializing the GTi",e);
        }
        System.arraycopy(cleared,0,before,0,cleared.length);
        log.event("reference_cleared","reason","GTi axis requires initialization");
    }

    private GoTo.Point point(int lat,int lon,int height) {
        return new GoTo.Point(number(lat),number(lon),number(height));
    }

    private void persistSettings(String[] values,int... protectedFields) throws Exception {
        synchronized(settingsIo) {
            SettingsFile.Snapshot disk=readCurrentSettings();
            SettingsFile.requireUnchanged(settings,disk.values(),protectedFields);
            String[] merged=SettingsFile.mergeEdit(settings,values,disk.values());
            storeSettings(disk.withValues(merged),false);
            apply(merged);
        }
    }

    private SettingsFile.Snapshot readCurrentSettings() throws Exception {
        byte[] bytes=SettingsFile.contents(this,prefs);
        String[] cached=SettingsFile.cached(prefs);
        return bytes==null?new SettingsFile.Snapshot(cached,"",hotspot):
            SettingsFile.fromDocument(SettingsFile.parseDocument(bytes),cached);
    }

    private void storeSettings(SettingsFile.Snapshot snapshot,boolean captured) throws Exception {
        String[] values=snapshot.values();
        hsGapWarningM(values);
        validateLiveSettings(values);
        new CameraSettings(values);
        String why=captured?null:calibrationSession.reasonFor(values);
        if(why!=null) LandmarkCalibration.clearReference(values);
        byte[] contents=SettingsFile.write(this,prefs,snapshot);
        if(captured || why!=null) sightReading=null;
        reconcileSightReading(values);
        if(captured) calibrationSession.captured(values);
        else if(why!=null) calibrationSession.require(why);
        SettingsFile.cache(prefs,values);
        configureCamera(values);
        settingsRevision++;
        if(settingsFileStatus.startsWith("Settings file error")) setSettingsFileStatus("Saved "+SettingsFile.LOCATION);
        recordSettingsLoad(snapshot,contents);
    }

    private void applySavedSettingsWhenIdle() {
        // Only the mount worker may replace the settings used by its current operation.
        if(!motionAllowed()) return;
        try {
            worker.execute(()->{
                if(!motionAllowed()) return;
                apply(SettingsFile.cached(prefs));
                main.post(this::publish);
            });
        } catch(RejectedExecutionException stopped) {
            if(!destroyed) throw stopped;
        }
    }

    private void apply(String[] values) {
        if(settings==null || !Arrays.equals(Arrays.copyOf(settings,3),Arrays.copyOf(values,3))) resetGps();
        if(settings==null||!settings[4].equals(values[4])||!settings[5].equals(values[5])) gtiConnection=null;
        if(settings!=null && !LandmarkCalibration.basis(settings).equals(LandmarkCalibration.basis(values)))
            mapPan=new MapPan(null,"Awaiting encoder");
        if(settings!=null) {
            for(int key:new int[]{MountCoordinates.LATITUDE,MountCoordinates.LONGITUDE,3,
                LIVE_GPS_HOLD,LIVE_PAN_LEAD,LIVE_GPS_JUMP_KMH,LIVE_GPS_REVERSAL_TOLERANCE}) {
                if(!settings[key].equals(values[key])) { idleSimulatorFilter=null; break; }
            }
        }
        settings=values;
        workerReferenceIssue=calibrationSession.reasonFor(values);
        landmarkRangeBlock=MountCoordinates.liveStartBlock(values);
    }

    private void checkSettingsFile() {
        if(destroyed || stopWhenIdle) return;
        try {
            synchronized(settingsIo) {
                byte[] bytes=SettingsFile.contents(this,prefs);
                if(bytes==null) throw new FileNotFoundException(SettingsFile.LOCATION);
                SettingsFile.LastLoad last=lastSettingsLoad;
                if(last!=null && last.matches(bytes) && !settingsFileStatus.startsWith("Settings file error")) return;
                String[] before=SettingsFile.cached(prefs);
                SettingsFile.Snapshot snapshot=SettingsFile.fromDocument(SettingsFile.parseDocument(bytes),before);
                String[] loaded=snapshot.values();
                if(calibrationSession.reconcile(loaded)) bytes=SettingsFile.write(this,prefs,snapshot);
                reconcileSightReading(loaded);
                boolean changed=!Arrays.equals(before,loaded);
                if(changed) {
                    SettingsFile.cache(prefs,loaded);
                    configureCamera(loaded);
                    settingsRevision++;
                    applySavedSettingsWhenIdle();
                }
                recordSettingsLoad(snapshot,bytes);
                if(!changed && settingsFileStatus.isEmpty()) return;
            }
            setSettingsFileStatus("Reloaded "+SettingsFile.LOCATION);
        } catch(Exception error) {
            if(!destroyed) setSettingsFileStatus("Settings file error · "+error.getMessage());
        }
    }

    private void setSettingsFileStatus(String message) {
        if(settingsFileStatus.equals(message)) return;
        settingsFileStatus=message;
        main.post(()->{if(!destroyed) publish();});
    }

    private void configureCamera(String[] values) {
        CameraSettings current=cameraSettings;
        try {
            CameraSettings next=new CameraSettings(values);
            if(current==null||!current.cameraHost.equals(next.cameraHost)||current.cameraPort!=next.cameraPort||
                !current.values.equals(next.values)) cameraSettings=next;
        } catch(IllegalArgumentException failure) {
            android.util.Log.w("FM","Invalid Canon settings. Using defaults.",failure);
            cameraSettings=new CameraSettings(withCameraDisabled(DEFAULTS));
        }
        if(camera==null&&!destroyed)
            camera=new CameraZoomReader(()->cameraSettings,this::videoInput,this::cameraNetwork,this::cameraInput,()->cameraRide,()->ltfPhotoOwner,()->ltfPhotos,new CameraLog(this),
                ()->main.post(()->{if(!destroyed) publish();}));
        else if(camera!=null && current!=null && current.pollIntervalMs!=cameraSettings.pollIntervalMs)
            camera.setPollInterval(cameraSettings.pollIntervalMs);
    }

    private static String[] withCameraDisabled(String[] values) {
        String[] disabled=values.clone();
        disabled[6]="";
        return disabled;
    }

    private Network cameraNetwork() {
        CameraSettings current=cameraSettings;
        if(current==null||current.cameraHost.isEmpty()) return null;
        if(manualCamera()) return null;
        try { return deviceLink(current.cameraHost).network(); }
        catch(IOException|RuntimeException failure) { return null; }
    }

    private ZoomPlan.Input cameraInput() {
        long session=cameraSession;
        CameraPosition position=cameraPosition;
        return CameraPosition.zoomInput(position,session,GoTo.now(),ltfRunning && !ltfReplayRunning);
    }

    private synchronized void endCameraSession() {
        long session=cameraSession;
        if(session<0) return;
        VideoInput ended=activeVideoInput;
        cameraSession=-1;
        cameraRide=null;
        cameraPosition=null;
        Runnable released=onCameraReleased;
        onCameraReleased=null;
        activeVideoInput=null;
        if(session==ltfPhotoOwner) {
            var burst=ltfPhotos;
            if(burst!=null) burst.cancel();
            if(released!=null) released.run();
        } else if(ended==VideoInput.CANON && camera!=null) {
            camera.stopRecording(session,released);
        } else if(ended!=VideoInput.CANON && localVideo!=null) {
            localVideo.stop(session,()->{
                if(released!=null) released.run();
                main.post(()->{
                    if(cameraSession<0 && foreground && !destroyed && Build.VERSION.SDK_INT>=30)
                        startForeground(NOTIFICATION,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                });
            });
        } else if(released!=null) released.run();
    }

    private volatile boolean replayingSession,cancelSessionReplay;
    private volatile LiveMapFrame sessionFrame;
    boolean canReplaySession(){return settingsLoaded && ready();}
    boolean replayingSession(){return replayingSession;}
    private boolean replayActive(){return replayingSession && !cancelSessionReplay && motionAllowed();}
    void stopSessionReplay() {
        cancelSessionReplay=true;
        endCameraSession();
        updateResult("Stopping replay · waiting for full stop");
    }

    String replaySetupBlock() {
        if(gtiConnection==null) return "Connect GTi before Replay session.";
        String[] saved=settings;
        if(saved==null || calibrationSession.reasonFor(saved)!=null)
            return "Centre the landmark and tap Calibrate here before Replay session.";
        return "";
    }

    private void saveReplayGeometry(SessionArchive.Geometry geometry,String[] sessionSettings,Trace log) throws Exception {
        geometry.validateRange();
        synchronized(settingsIo) {
            if(!replayActive()) throw new InterruptedIOException("Replay stopped");
            var disk=readCurrentSettings();
            SettingsFile.requireUnchanged(sessionSettings,disk.values(),4,5,16,17);
            var values=disk.values().clone();
            geometry.overwrite(values);
            if(!Arrays.equals(values,disk.values())) {
                storeSettings(disk.withValues(values),false);
                apply(values);
                main.post(this::publish);
            }
            log.event("replay_geometry_applied","mountLatitude",geometry.mount().lat(),"mountLongitude",geometry.mount().lon(),
                "pivotElevationM",geometry.mount().elevation(),"landmarkLatitude",geometry.landmark().lat(),
                "landmarkLongitude",geometry.landmark().lon(),"landmarkElevationM",geometry.landmark().elevation(),
                "savedTo",SettingsFile.LOCATION);
        }
    }
    private final class ReplayCamera implements SessionPlayer.Camera,AutoCloseable {
        final CountDownLatch released=new CountDownLatch(1);
        final String[] values;
        final GoTo.Point mount;
        final int rotation;
        final GoTo.Trace log;
        final double maxAge;
        long session=-1;
        ConnectionFlag lastRecording,lastZoomFlag;
        CameraZoomReader.MapZoom lastZoom;

        ReplayCamera(String[] values,GoTo.Point mount,int rotation,GoTo.Trace log) {
            this.values=values; this.mount=mount; this.rotation=rotation; this.log=log;
            maxAge=number(values,3);
        }

        public CanonRideFeed start(long press) {
            synchronized(FmService.this) {
                if(!replayActive()) return null;
                session=press;
                log.event("replay_camera_session","trackingPressMs",press,"videoInput",values[VIDEO_INPUT],
                    "manualCamera",values[MANUAL_CAMERA],"zoomMode",values[CameraSettings.FIRST+1]);
                return beginCameraSession(values,press,rotation,false,released::countDown);
            }
        }
        public void position(LiveGpsFilter.Snapshot fix) {
            synchronized(FmService.this) {
                if(session>=0 && cameraSession==session)
                    cameraPosition=fix==null?null:new CameraPosition(mount,fix.fix().target(),fix.freshAt(),maxAge);
            }
        }
        public CameraZoomReader.MapZoom zoom(Long latestPublishedFix) {
            CameraZoomReader reader=camera;
            var zoom=reader==null?null:reader.cachedMapZoom(cameraSettings);
            var recording=connectionFlag(ConnectionFlag.Channel.RECORDING);
            var zoomFlag=connectionFlag(ConnectionFlag.Channel.ZOOM);
            if(!Objects.equals(zoom,lastZoom) || !recording.equals(lastRecording) || !zoomFlag.equals(lastZoomFlag)) {
                log.event("replay_camera_observation","trackingPressMs",session,"latestPublishedFix",latestPublishedFix,
                    "recording",recording.label(),"zoomStatus",zoomFlag.label(),"opticalZoomX",zoom==null?null:zoom.optical(),
                    "zoomFresh",zoom!=null && zoom.fresh());
                lastZoom=zoom; lastRecording=recording; lastZoomFlag=zoomFlag;
            }
            return zoom;
        }
        public void stop() {
            synchronized(FmService.this) {
                if(session<0 || cameraSession!=session) return;
                try { endCameraSession(); }
                catch(RuntimeException failure) { released.countDown(); throw failure; }
            }
        }
        @Override public void close() throws InterruptedException {
            if(session<0) return;
            SessionPlayer.finishLocalClip(VideoInput.parse(values[VIDEO_INPUT]),released,FmService.this::motionAllowed,
                ()->updateResult("Replay · finishing local video"));
            log.event("replay_camera_session_end","trackingPressMs",session,"released",released.getCount()==0,
                "waitForCanon",false,"recordingStatus",connectionFlag(ConnectionFlag.Channel.RECORDING).label());
        }
    }

    void replaySession(Uri folder,int rotation) {
        if(!canReplaySession()) return;
        String block=replaySetupBlock();
        if(!block.isEmpty()) { updateResult(block); return; }
        String[] current=settings.clone();
        replayingSession=true;cancelSessionReplay=false;
        begin("Replay session · reading folder");
        worker.execute(()->{
            String id=UUID.randomUUID().toString().substring(0,12),name="FM-Replay-session-"+id+".jsonl";
            String result;
            int completed=0,failed=0;
            try {
                validateLiveSettings(current);
                Trace trace=new Trace(this,name,id);
                try(trace) {
                    prefs.edit().putString("lastLog",name).apply();
                    trace.event("replay_session_start","build",BuildConfig.VERSION_NAME,"folder",folder.getLastPathSegment(),
                        "pace","recorded GPS time","hardware","real GTi","videoInput",current[VIDEO_INPUT],"camera","live controls");
                    List<SessionArchive.Entry> files=ReplayFolder.files(getContentResolver(),folder,this::replayActive,trace);
                    List<SessionArchive.Run> runs=SessionArchive.load(files,this::replayActive,trace);
                    trace.event("replay_inventory","files",files.size(),"eligibleRuns",runs.size());
                    apply(current);
                    var connected=connectedMount();
                    var calibrated=reference(); // Physical landmark counts stay fixed across the archived coordinate systems.
                    var setup=connected.setup();
                    var panTiming=connected.requireHsTiming();
                    Integer tiltPeriod=null;
                    if(!tiltDisabled(current)) try {
                        var timing=connected.tilt().require("tilt");
                        tiltPeriod=new GoTo.PanTiming(timing.frequency(),1).period(
                            LiveTracking.tiltSpeed(number(current,LIVE_TILT_SPEED))*setup.tiltCpr()/GoTo.SIDEREAL_DAY_SECONDS);
                    } catch(IOException unavailable) { trace.event("replay_tilt_setup_failed","reason",unavailable.getMessage()); }
                    for(int n=0;n<runs.size() && replayActive();n++) {
                        SessionArchive.Run run=runs.get(n);
                        String label="Replay "+(n+1)+"/"+runs.size()+" · "+run.path;
                        GoTo.Point mount=run.geometry.mount(),landmark=run.geometry.landmark();
                        trace.event("replay_run_start","sourceRun",run.id,"file",run.path,"index",n+1,"sourceWallMs",run.wall,
                            "rawCount",run.raw.size(),"durationMs",run.duration(),"geometrySource",run.geometrySource,
                            "mountLatitude",mount.lat(),"mountLongitude",mount.lon(),"pivotElevationM",mount.elevation(),
                            "landmarkLatitude",landmark.lat(),"landmarkLongitude",landmark.lon(),"landmarkElevationM",landmark.elevation());
                        GoTo.Trace scoped=(event,fields)->{
                            Object[] tagged=Arrays.copyOf(fields,fields.length+2);
                            tagged[fields.length]="sourceRun";tagged[fields.length+1]=run.id;
                            // Wire exchanges reflect the connected mount and update its connection flag.
                            if(event.equals("replay_stopping")) updateResult("Replay · waiting for full stop");
                            if(event.equals("replay_full_stop") && Boolean.TRUE.equals(fields[1])) lastMovingMount=null;
                            synchronized(trace) {
                                trace.event(event.startsWith("replay_") || event.startsWith("gti_")?event:"replay_"+event,tagged);
                            }
                        };
                        try {
                            var gt=shutdownClient(connected,scoped);
                            if(!gt.readMotionStatus().stopped())
                                throw new IOException("Wait for both GTi axes to stop before replay");
                            saveReplayGeometry(run.geometry,current,trace);
                            if(!replayActive()) break;
                            var drive=new SessionPlayer.Drive(gt,calibrated,setup.panCpr(),setup.tiltCpr(),panTiming,tiltPeriod);
                            try(var replayCamera=new ReplayCamera(current,mount,rotation,scoped)) {
                                SessionPlayer.play(run,current,drive,replayCamera,scoped,this::replayActive,()->!destroyed,(packet,count,pan,videoInput,frame)->{
                                    sessionFrame=frame;
                                    updateResult(label+"\nGPS "+count+"/"+run.raw.size()+(packet==null?"":" · #"+packet)+" · Pan "+pan+" · "+videoInput);
                                },GoTo::now,Thread::sleep);
                            }
                            if(replayActive()) completed++;
                        } catch(IOException|IllegalArgumentException err) {
                            failed++;scoped.event("replay_run_failed","reason",err.toString());
                            throw new IOException("Replay halted in "+run.path+" · "+err.getMessage(),err);
                        }
                    }
                    result=!replayActive()?"Replay stopped":runs.isEmpty()?"No Live Tracking runs with raw GPS and geometry":
                        "Replay complete · "+completed+" of "+runs.size()+" runs"+(failed>0?" · "+failed+" failed":"");
                    trace.event("replay_session_end","result",result);
                }
                result+="\n"+trace.location()+trace.downloadWarning();
            } catch(Exception e) {
                result=(replayActive()?"Replay session failed · "+e.getMessage():"Replay stopped")+"\n"+name;
                if(e instanceof InterruptedException) Thread.currentThread().interrupt();
            } finally {
                sessionFrame=null;
                replayingSession=false;
            }
            if(!stopWhenIdle && !destroyed) finish(result);
        });
    }

    LiveMapFrame liveMapFrame() {
        if(replayingSession) return sessionFrame;
        String[] saved=settings;
        if(saved==null) return null;
        MapGps gps=mapGps;
        MapPan pan=mapPan;
        CameraSettings canon=cameraSettings;
        CameraZoomReader reader=camera;
        CameraZoomReader.MapZoom zoom=reader==null?null:reader.cachedMapZoom(canon);
        long now=GoTo.now();
        double ageLimit;
        try { ageLimit=number(saved,3); } catch(IllegalArgumentException ignored) { ageLimit=0; }
        return new LiveMapFrame(MountCoordinates.point(saved,MountCoordinates.LATITUDE),
            MountCoordinates.point(saved,LandmarkCalibration.LANDMARK_LAT),gps==null?null:gps.point(),
            gps!=null && now-gps.at()<=ageLimit,pan.heading()==null?null:pan.heading().bearingDeg(),
            pan.heading()!=null && now-pan.heading().sampledAt()<=ageLimit,liveGps!=null && liveStopRequested>=0?resultText():pan.state(),
            zoom==null?null:zoom.optical(),zoom!=null && zoom.fresh(),canon==null?Double.NaN:canon.wideFrameFactor);
    }

    private VideoInput videoInput() {
        VideoInput active=activeVideoInput;
        CameraSettings current=cameraSettings;
        return active!=null?active:current==null?VideoInput.CANON:current.videoInput;
    }

    boolean manualCamera() { return videoInput()==VideoInput.PHONE || (cameraSettings!=null && cameraSettings.manual); }
    String cameraStatus() {
        if(videoInput()==VideoInput.PHONE) return "Phone video";
        return manualCamera()?"Manual camera":camera==null?"Canon waiting for FM settings":camera.status();
    }

    void cameraPreview(java.util.function.BiConsumer<android.graphics.Bitmap,String> result) {
        if(camera==null) result.accept(null,"Canon waiting for FM settings");
        else camera.requestPreview(this::cameraNetwork,(image,error)->main.post(()->result.accept(image,error)));
    }

    private void resetGps() {
        if(gps!=null) gps.close();
        lastReceiverMs=-1;
        surferBattery=SurferBattery.UNAVAILABLE;
        gpsFlagReading=null;
        mapGps=null;
        gps=null; latest=null; latestGpsTap=null; latestGpsMode=null;
        idleSimulatorFilter=null;
        tracker=new LoRaTelemetry.Tracker(); lastHello=-5000;
    }
    private boolean selectGpsSource(GpsPadSimulator source) {
        if(workerGpsPad==source) return false;
        resetGps();
        workerGpsPad=source;
        workerPlayback=null;
        lastGpsUi=GoTo.now()-300;
        return true;
    }

    private void readGps() {
        if(!motionAllowed()) return;
        drainGpsPadEvents(null);
        GpsPadSimulator source=gpsPad;
        selectGpsSource(source);
        readGps(source,source==null?null:this::processIdleSimulatorGps,null);
    }

    private void processIdleSimulatorGps(LiveGpsPacket raw) {
        if(raw.rejection()!=null) return;
        GoTo.Point mount;
        try {
            mount=new GoTo.Point(number(MountCoordinates.LATITUDE),number(MountCoordinates.LONGITUDE),0);
            if(!Geo.valid(mount.lat(),mount.lon())) return;
            if(idleSimulatorFilter==null)
                idleSimulatorFilter=new LiveGpsFilter(mount,liveGpsHold(settings),number(3),
                    livePanLead(settings),liveJumpCutoff(settings),
                    reversalTolerance(settings),(event,fields)->{});
        } catch(IllegalArgumentException unavailable) {
            return;
        }
        LiveGpsFilter filter=idleSimulatorFilter;
        if(raw.firstPlaybackFix()) filter.resetInput();
        LiveGpsFilter.Snapshot before=filter.latest();
        filter.accept(idleSimulatorGps.toFilterInput(raw.fix(),raw.receivedAt(),mount,0,true),GoTo.now());
        LiveGpsFilter.Snapshot after=filter.latest();
        if(after!=null&&(before==null||after.revision()!=before.revision())) writeSimulatorPublication(raw,after,null);
    }

    private void readGps(GpsPadSimulator source,Consumer<LiveGpsPacket> observe,Trace liveLog) {
        if(settings==null) return;
        long time=GoTo.now();
        try {
            if(source==null) readReceiverGps(time,observe);
            else {
                GpsPadSimulator.Sample sample=source.poll(time);
                if(sample!=null) {
                    workerPlayback=sample.playback();
                    if(sample.modeStart()!=null) logSimulatorModeStart(source,sample,time,liveLog);
                    acceptGpsLine(sample.line(),time,source.id,sample.lastTap(),sample.firstPlaybackFix(),sample.mode(),observe);
                    if(sample.firstPlaybackFix() || (sample.playbackFix()>0 && sample.playbackFix()==sample.playback().fixes().size()))
                        queueGpsPadEvent("gps_simulator_playback_fix",source,"playback",sample.playback().number(),
                            "fixIndex",sample.playbackFix(),"fixReceivedMs",time);
                }
            }
            if(time-lastGpsUi>=300) {
                lastGpsUi=time;
                String status=latest==null?(source==null?"GPS waiting for a valid packet":"Waiting for the first simulated GPS fix"):
                    (source==null?"Received GPS #":"Simulated GPS #")+latest.sequence+" · "+(GoTo.now()-received)
                        +" ms since receipt\n"+MountCoordinates.format(latest.lat,latest.lon);
                publishGps(status,source);
            }
        } catch(Exception e) {
            resetGps();
            if(GoTo.now()-lastGpsUi>=1000) {
                lastGpsUi=GoTo.now();
                publishGps("GPS: "+e.getMessage(),source);
            }
        }
    }

    private void logSimulatorModeStart(GpsPadSimulator source,GpsPadSimulator.Sample sample,long time,Trace liveLog) {
        SurferModes.Mode mode=sample.mode();
        GpsPadSimulator.ModeStart start=sample.modeStart();
        Long selectedAt=start.selectedAt();
        SurferModes.Mode timedOut=start.timedOutMode();
        Object[] fields={"simulatorRun",source.id,"surferMode",mode.name(),"modeNumber",mode.number,
            "modeLabel",mode.label,"startedAt",Instant.now().toString(),"firstFixMs",time,
            "startReason",timedOut==null?"selected":"time_limit",
            "selectedMs",selectedAt,"selectionToFirstFixMs",selectedAt==null?null:time-selectedAt,
            "timedOutMode",timedOut==null?null:timedOut.name(),
            "timedOutModeNumber",timedOut==null?null:timedOut.number,
            "modeLimitMs",start.limitMs()==0?null:start.limitMs()};
        var event=new GpsPadEvent("gps_simulator_mode_started",time,source.id,fields);
        if(gpsPadLog!=null&&gpsPadLog.id.equals(source.id)) event.write(gpsPadLog);
        event.write(liveLog);
    }

    private final LoRaEvents receiverEvents=new LoRaEvents();
    // Only the receiver/tracking worker reads or replaces this live-session listener.
    private LoRaEvents.Listener liveLtfEvents;

    private void readReceiverGps(long time,Consumer<LiveGpsPacket> observe) throws IOException {
        if(gps!=null && gdl.requested()) {
            Network selected=gdl.route();
            if(!Objects.equals(gpsLink.network(),selected)) resetGps();
        }
        if(gps==null) {
            receiver=endpoint(0,1);
            gpsLink=deviceLink(settings[0]);
            gps=gpsLink.udp(port(2));
            gps.setSoTimeout(3);
        }
        if(lastHello<0 || time-lastHello>=ConnectionFlag.HELLO_INTERVAL_MS) {
            byte[] hello="HELLO".getBytes(StandardCharsets.US_ASCII);
            gps.send(new DatagramPacket(hello,hello.length,receiver));
            lastHello=time;
        }
        for(int i=0;i<32;i++) {
            byte[] bytes=new byte[2048];
            DatagramPacket p=new DatagramPacket(bytes,bytes.length);
            try { gps.receive(p); } catch(SocketTimeoutException ignored) { break; }
            if(!receiver.equals(p.getSocketAddress()) || p.getLength()==0) continue;
            lastReceiverMs=GoTo.now();
            for(String line:new String(bytes,0,p.getLength(),StandardCharsets.US_ASCII).split("\n")) {
                long at=GoTo.now();
                if(!receiverEvents.dispatch(line,at,liveLtfEvents))
                    acceptGpsLine(line,at,null,null,false,null,observe);
            }
        }
    }

    private void acceptGpsLine(String line,long at,String simulatorId,Long lastTap,boolean firstPlaybackFix,
                               SurferModes.Mode mode,Consumer<LiveGpsPacket> observe) {
        String[] fields=line.trim().split(",",-1);
        if(simulatorId==null) surferBattery=surferBattery.update(fields,at);
        LoRaTelemetry fix;
        try { fix=LoRaTelemetry.parse(fields); }
        catch(IllegalArgumentException rejected) {
            int sats=LoRaTelemetry.noFixSatellites(fields);
            if(sats>=0) gpsFlagReading=new ConnectionFlag.GpsReading(-1,at,sats,simulatorId);
            if(observe!=null && !line.trim().isEmpty())
                observe.accept(new LiveGpsPacket(line,null,at,rejected.getMessage(),simulatorId,lastTap,firstPlaybackFix,mode,LoRaTelemetry.deviceId(fields)));
            return;
        }
        boolean duplicate=tracker.lastSequence()==fix.sequence;
        boolean accepted=tracker.accept(fix,at);
        if(accepted) {
            latest=fix;
            mapGps=new MapGps(new GoTo.Point(fix.lat,fix.lon,0),at,simulatorId);
            gpsFlagReading=new ConnectionFlag.GpsReading(fix.sequence,at,fix.satellites,simulatorId);
            latestGpsTap=lastTap;
            latestGpsMode=mode;
            received=at;
        }
        if(observe!=null) observe.accept(new LiveGpsPacket(line,fix,at,
            accepted?null:duplicate?"Duplicate GPS sequence":"Out-of-order GPS packet",simulatorId,lastTap,firstPlaybackFix,mode,fix.deviceId));
    }
    Saved loadSaved() {
        try {
            JSONObject j=new JSONObject(prefs.getString("saved",""));
            return new Saved(new GoTo.Point(j.getDouble("latitude"),j.getDouble("longitude"),j.getDouble("elevation")),
                j.getLong("sequence"),j.getLong("captured"),j.getString("attempt"));
        } catch(JSONException e) { return null; }
    }
    private void save(GoTo.Point point,LoRaTelemetry fix,String id,Trace trace) throws Exception {
        long at=System.currentTimeMillis();
        JSONObject j=new JSONObject();
        j.put("latitude",point.lat()); j.put("longitude",point.lon()); j.put("elevation",point.elevation());
        j.put("sequence",fix.sequence); j.put("captured",at); j.put("attempt",id);
        if(!prefs.edit().putString("saved",j.toString()).commit()) throw new IOException("Could not save start position");
        trace.event("saved_position","position",j);
        main.post(this::publish);
    }
    void launch(String action,Uri file,String[] values) { launch(action,file,values,false); }

    void launchHs(Uri file,String[] values) {
        launch("Replay viewpoints (HS)",file,values,true);
    }

    static boolean tiltDisabled(String[] values) {
        String flag=values[TILT_DISABLE];
        if("false".equalsIgnoreCase(flag)) return false;
        if("true".equalsIgnoreCase(flag)) return true;
        throw new IllegalArgumentException("Disable tilt motor must be true or false");
    }

    static boolean ltfSetting(int index) { return index >= LTF_LEAD && index <= LTF_SIM_DURATION; }

    static String ltfSettingsBlock(String[] values) {
        try {
            for(int i=LTF_LEAD;i<=LTF_GOTOF_COOLDOWN;i++) validateLtfField(values,i);
            validateLtfField(values,LTF_HS_KICKOFF);
            validateLtfField(values,LTF_VIDEO_TAKEOFF);
            validateLtfField(values,LTF_FREEZE_GPS);
            validateLtfField(values,LTF_TAP_ARM);
            validateLtfField(values,LTF_TAP_DISTANCE);
            validateLtfField(values,LTF_RIDE_PAN);
            validateLtfField(values,LTF_GOTO_OPPOSITE);
            validateLtfField(values,LTF_SIM_DISTANCE);
            validateLtfField(values,LTF_SIM_DURATION);
            for(int i=LTF_PRESERVE_GOTO_LEAD;i<=LTF_TAP_WAVE_KMH;i++) validateLtfField(values,i);
            if(!Double.isFinite(number(values,LTF_AWAY_TOLERANCE)*number(values,LTF_TOLERANCE)))
                return KEYS[LTF_AWAY_TOLERANCE]+" must yield a finite tolerance";
            return "";
        } catch(IllegalArgumentException invalid) { return invalid.getMessage(); }
    }

    static String burstSettingsBlock(String[] values) {
        try {
            validateLtfField(values,LTF_BURST_SPEED);
            validateLtfField(values,LTF_BURST_HOLD);
            validateLtfField(values,LTF_SNAP_HOLD);
            validateLtfField(values,LTF_ENTRY_HOLD);
            validateLtfField(values,LTF_POST_AIM_HOLD);
            return "";
        } catch(IllegalArgumentException invalid) { return invalid.getMessage(); }
    }
    private static void validateLtfField(String[] values,int index) {
        if(index>=LTF_OPPOSITE_GOTOF_ANY && index<=LTF_HOLD_REF) {
            LtfRulePair.validate(values,index);
            return;
        }
        if(index==LTF_RIDE_PAN) {
            try { Gpf.RidePan.valueOf(values[index]); }
            catch(IllegalArgumentException invalid) { throw new IllegalArgumentException(KEYS[index]+" must be HS_SAME, HS_OPPOSITE, GOTOF or HOLD"); }
            return;
        }
        if(index==LTF_PRESERVE_GOTO_LEAD || index==LTF_GOTO_OPPOSITE || index==LTF_WAVE_LEAD || index==LTF_VIDEO_TAKEOFF || index==LTF_FREEZE_GPS) {
            if(!"0".equals(values[index]) && !"1".equals(values[index]))
                throw new IllegalArgumentException(KEYS[index]+" must be 0 or 1");
            return;
        }
        if(index==LTF_USE_LEAD) {
            if(!"true".equalsIgnoreCase(values[index]) && !"false".equalsIgnoreCase(values[index]))
                throw new IllegalArgumentException(KEYS[index]+" must be true or false");
            return;
        }
        double n=number(values,index);
        switch(index) {
            case LTF_HS_KICKOFF,LTF_POST_RIDE -> {
                if(n<0 || n*1000>Integer.MAX_VALUE) throw new IllegalArgumentException(KEYS[index]+" must fit in non-negative milliseconds");
            }
            case LTF_BURST_SPEED -> { if(n!=-1 && n<=0) throw new IllegalArgumentException(KEYS[index]+" must be -1 (off) or positive"); }
            case LTF_SIM_DISTANCE,LTF_TAP_DISTANCE -> { if(n<=0) throw new IllegalArgumentException(KEYS[index]+" must be positive"); }
            case LTF_END_HOLD,LTF_TAP_ARM,LTF_BURST_HOLD,LTF_SNAP_HOLD,LTF_ENTRY_HOLD,LTF_POST_AIM_HOLD,LTF_SIM_DURATION -> {
                if((index==LTF_ENTRY_HOLD || index==LTF_POST_AIM_HOLD) && n==0) return;
                if(n*1000<1 || n*1000>Integer.MAX_VALUE) throw new IllegalArgumentException(KEYS[index]+" must fit in positive milliseconds");
            }
            case LTF_INTRO,LTF_END_SPEED,LTF_LEAD -> { if(n<0) throw new IllegalArgumentException(KEYS[index]+" must be non-negative"); }
            case LTF_GOTOF_COOLDOWN -> gotoCooldownMs(values);
            case LTF_TOLERANCE,LTF_WINDOW -> recoverySetting(values,index);
            case LTF_WAVE_KMH,LTF_TAP_WAVE_KMH,LTF_TILT_TOLERANCE -> {
                if(n<0) throw new IllegalArgumentException(KEYS[index]+" must be non-negative");
            }
            case LTF_FIRST_HS -> {
                if(n!=0 && (n<GoTo.MIN_HS_SIDEREAL || n>GoTo.MAX_HS_SIDEREAL))
                    throw new IllegalArgumentException(KEYS[index]+" must be 0 for range-based speed or between 128 and 800");
            }
            case LTF_GPS_AGE -> {
                if(n<1 || n>Integer.MAX_VALUE || n!=Math.rint(n))
                    throw new IllegalArgumentException(KEYS[index]+" must be a positive whole number of milliseconds in range");
            }
            case LTF_RESTART_KMH,LTF_RESTART_MULT -> {
                if(n<=0) throw new IllegalArgumentException(KEYS[index]+" must be positive");
            }
            case LTF_OPPOSITE_ZOOM -> {
                if(n<=0 || n>1) throw new IllegalArgumentException(KEYS[index]+" must be above 0 and at most 1");
            }
            case LTF_AWAY_TOLERANCE -> {
                if(n<1) throw new IllegalArgumentException(KEYS[index]+" must be at least 1");
            }
        }
    }

    static long gotoCooldownMs(String[] values) {
        double ms=number(values,LTF_GOTOF_COOLDOWN)*1000;
        if(ms<0 || ms>=Long.MAX_VALUE)
            throw new IllegalArgumentException(KEYS[LTF_GOTOF_COOLDOWN]+" must be non-negative and fit in milliseconds");
        return Math.round(ms);
    }

    static void validateLiveSettings(String[] values) {
        gpg2Config(values);
        tiltDisabled(values);
        LiveTracking.tiltSpeed(number(values,LIVE_TILT_SPEED));
        livePanSpeedMultiplier(values);
        recoverySetting(values,PR_DISTANCE);
        recoverySetting(values,PR_DELAY);
        recoverySetting(values,PR_WAVE_WINDOW);
        liveGpsHold(values);
        liveJumpCutoff(values);
        waveRideThreshold(values);
        reversalTolerance(values);
        livePanLead(values);
        simulatorShotWidth(values);
        if(number(values,LIVE_MIN_RANGE)<0) throw new IllegalArgumentException(KEYS[LIVE_MIN_RANGE]+" must be non-negative");
    }

    static double recoverySetting(String[] values,int index) {
        double value=number(values,index);
        if(value<=0 || (index!=PR_DISTANCE && value*1000>Long.MAX_VALUE))
            throw new IllegalArgumentException(KEYS[index]+" must be a positive duration or distance in range");
        return value;
    }

    private static double livePanSpeedMultiplier(String[] values) {
        double multiplier=number(values,LIVE_PAN_SPEED_MULTIPLIER);
        if(multiplier<=0) throw new IllegalArgumentException(KEYS[LIVE_PAN_SPEED_MULTIPLIER]+" must be positive");
        return multiplier;
    }

    private static double livePanLead(String[] values) {
        double lead=number(values,LIVE_PAN_LEAD);
        if(lead<0) throw new IllegalArgumentException(KEYS[LIVE_PAN_LEAD]+" must be non-negative");
        return lead;
    }

    private static double liveJumpCutoff(String[] values) {
        double cutoff=number(values,LIVE_GPS_JUMP_KMH);
        if(cutoff<=0) throw new IllegalArgumentException(KEYS[LIVE_GPS_JUMP_KMH]+" must be positive");
        return cutoff;
    }

    private static double waveRideThreshold(String[] values) {
        double threshold=number(values,WAVE_RIDE_THRESHOLD_KMH);
        if(threshold<0) throw new IllegalArgumentException(KEYS[WAVE_RIDE_THRESHOLD_KMH]+" must be non-negative");
        return threshold;
    }

    private static double simulatorShotWidth(String[] values) {
        double width=number(values,SIMULATOR_SHOT_WIDTH);
        if(width<=0) throw new IllegalArgumentException(KEYS[SIMULATOR_SHOT_WIDTH]+" must be positive");
        return width;
    }

    private static int liveGpsHold(String[] values) {
        double count=number(values,LIVE_GPS_HOLD);
        if(count<0||count>Integer.MAX_VALUE||count!=Math.rint(count))
            throw new IllegalArgumentException(KEYS[LIVE_GPS_HOLD]+" must be a non-negative whole number");
        return (int)count;
    }

    static double reversalTolerance(String[] values) {
        double metres=number(values,LIVE_GPS_REVERSAL_TOLERANCE);
        if(metres<0) throw new IllegalArgumentException(KEYS[LIVE_GPS_REVERSAL_TOLERANCE]+" must be non-negative");
        return metres;
    }

    synchronized void launchLiveTracking(String[] values,long press,Instant pressedAt,int rotation,boolean requestingPermission) {
        if(!ready()) return;
        String block=MountCoordinates.liveStartBlock(values);
        if(!block.isEmpty()) { resultText=block; publish(); return; }
        block=targetSetupBlock(values);
        if(!block.isEmpty()) { resultText=block; publish(); return; }
        liveStopConfirmed=false;
        liveStopRequested=-1;
        mapPan=new MapPan(mapPan.heading(),"Waiting for GP target");
        LiveGpsSource source=new LiveGpsSource(press);
        liveGps=source;
        liveGpsRuleText="";
        begin("Live Tracking · Preparing");
        beginCameraSession(values,press,rotation,requestingPermission,null);
        worker.execute(()->runLiveTracking(values,press,pressedAt,source));
    }

    private synchronized CanonRideFeed beginCameraSession(String[] values,long press,int rotation,boolean requestingPermission,Runnable released) {
        return beginCameraSession(values,press,rotation,requestingPermission,released,null,false);
    }

    private synchronized CanonRideFeed beginCameraSession(String[] values,long press,int rotation,boolean requestingPermission,
                                                         Runnable released,LtfSnapShutter photos,boolean takeoffOnly) {
        onCameraReleased=released;
        cameraPosition=null;
        if(photos!=null) { ltfPhotoOwner=press; ltfPhotos=photos; }
        activeVideoInput=VideoInput.parse(values[VIDEO_INPUT]);
        videoRotation=rotation;
        videoClipMinutes=CameraSettings.clipLimitMinutes(values);
        cameraRide=photos==null && activeVideoInput==VideoInput.CANON && !manualCamera() ? new CanonRideFeed(press,takeoffOnly) : null;
        cameraSession=press;
        if(photos==null && activeVideoInput!=VideoInput.CANON && !requestingPermission) startLocalVideo(press);
        if(camera!=null && activeVideoInput!=VideoInput.PHONE) camera.startTracking(press);
        return cameraRide;
    }

    boolean awaitingVideoPermission(long press) {
        return cameraSession==press && press>=0 && press!=ltfPhotoOwner && videoInput()!=VideoInput.CANON && localVideoLaunched!=press;
    }

    synchronized void startLocalVideo(long press) {
        if(!awaitingVideoPermission(press)) return;
        if(localVideo==null) localVideo=new LocalVideo(this,()->main.post(this::publish));
        localVideoLaunched=press;
        boolean cameraAllowed=checkSelfPermission(android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean audio=checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED;
        String blocked=cameraAllowed?null:"Camera permission denied";
        if(videoInput()==VideoInput.HDMI && !HdmiCapture.attached(this)) blocked="No USB HDMI capture adapter connected";
        if(blocked==null && Build.VERSION.SDK_INT>=30) {
            int types=ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE | ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            if(audio) types|=ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            try { startForeground(NOTIFICATION,notification(),types); }
            catch(RuntimeException failure) { blocked="Camera service unavailable · "+failure.getMessage(); }
        }
        localVideo.start(press,videoInput(),videoRotation,audio,videoClipMinutes,blocked);
    }

    private volatile boolean ltfRunning, ltfStop, ltfReplayRunning;
    private volatile long ltfPhotoOwner=-1;
    private String ltfPhotoWarning="";
    private volatile LtfSnapShutter ltfPhotos;
    private volatile LtfLeadControls ltfControls;
    private volatile LtfInputWake ltfInputWake;
    private LtfLeadSaves ltfLeadSaves;
    boolean canRequestLtfSnap() {
        return ltfRunning && ltfActive() && !ltfReplayRunning && ltfPhotos!=null && ltfController!=null;
    }
    synchronized void requestLtfSnap() {
        var shutter=ltfPhotos;
        if(shutter!=null && canRequestLtfSnap()) {
            shutter.queuePhoneTap(GoTo.now());
            if(ltfInputWake!=null) ltfInputWake.wake();
        }
    }
    boolean ltfPendingTilt() { var c=ltfController; return c!=null && c.pendingTilt(); }
    boolean ltfHasTilt() { var c=ltfController; return c!=null && c.hasTilt(); }
    boolean ltfCanNudgeTilt() { var c=ltfController; return !ltfStop && c!=null && c.canNudgeTilt(); }
    String ltfTiltMessage() { var c=ltfController; return c==null?"":c.tiltMessage(); }
    synchronized void nudgeLtfTilt(int sign) {
        var c=ltfController;
        if(ltfRunning && !ltfReplayRunning && !ltfStop && c!=null) c.nudgeTilt(sign,GoTo.now());
    }

    private volatile Ltf ltfController;
    private volatile LtfSimulation ltfSimulation;
    LtfSimulation ltfSimulation() {
        return ltfRunning && !ltfReplayRunning && !ltfStop && gpsPad==null?ltfSimulation:null;
    }
    private Void saveSimulationSetting(int index,double value) throws Exception {
        synchronized(settingsIo) {
            var disk=readCurrentSettings();
            var next=disk.values().clone();
            next[index]=java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
            validateLtfField(next,index);
            storeSettings(disk.withValues(next),false);
            var current=settings.clone();
            current[index]=next[index];
            settings=current;
        }
        main.post(this::publish);
        return null;
    }
    private volatile LtfStages liveStages;
    boolean canSkipLtfIntro() {
        var stages=liveStages;
        return stages!=null && !ltfStop && stages.intro();
    }
    synchronized void skipLtfIntro() {
        var stages=liveStages;
        if(stages!=null && !ltfStop && stages.requestSkip() && ltfInputWake!=null) ltfInputWake.wake();
    }
    String ltfZeroLeadStage() {
        var stages=liveStages;
        if(stages==null) return null;
        return switch(stages.stage()) {
            case "S00" -> "Intro";
            case "S06" -> "Post-ride";
            case "SIM" -> "Simulation";
            default -> null;
        };
    }
    private volatile LtfRunMarkers ltfMarkers;
    boolean canMarkLtfRun() { return ltfMarkers!=null && ltfRunning && !ltfStop && !ltfReplayRunning; }
    LtfRunMarkers.Draft beginLtfMarker() {
        var markers=ltfMarkers;
        return markers!=null && canMarkLtfRun()?markers.begin(GoTo.now(),System.currentTimeMillis()):null;
    }
    Ltf.Dashboard liveLtfCounts() {
        var controller=ltfController;
        return controller!=null && ltfRunning && !ltfReplayRunning?controller.dashboard():null;
    }
    Gpf.AimOptions ltfActiveOptions() {
        Ltf controller=ltfController;
        return controller==null?null:controller.activeOptions();
    }
    boolean ltfWaveWindowOpen() { var c=ltfController; return c!=null && c.waveWindowOpen(); }
    boolean ltfRunning() { return ltfRunning; }
    boolean ltfReplayRunning() { return ltfReplayRunning; }
    Gpf.AimOptions ltfOptions() { var c=ltfControls; return c==null || ltfStop?null:c.get(); }

    synchronized CameraSettings liveLtfZoomSettings() {
        return ltfRunning && !ltfReplayRunning && !ltfStop && ltfLeadSaves!=null ? cameraSettings : null;
    }

    synchronized void stepLtfZoomScale(int slot,int slots,int direction) {
        if(liveLtfZoomSettings()==null) return;
        long session=cameraSession;
        ltfLeadSaves.submitZoom(slot,direction,GoTo.now(),()->{
            synchronized(settingsIo) {
                var disk=readCurrentSettings();
                String[] values=disk.values().clone();
                String previous=values[CameraSettings.SCALES];
                String scales=ZoomPlan.stepScale(previous,slot,slots,direction);
                if(previous.equals(scales)) return null; // An earlier queued tap already reached the limit.
                values[CameraSettings.SCALES]=scales;
                storeSettings(disk.withValues(values),false);
                if(camera!=null) camera.refreshLtfZoom(session,cameraSettings);
                return scales;
            }
        });
    }

    synchronized void editLtfLead(String action) {
        if(!ltfRunning || ltfStop || ltfController==null || ltfControls==null) return;
        long at=GoTo.now();
        ltfControls.edit(action,at,ltfController.freshPacket(at));
        if(ltfLeadSaves!=null) ltfLeadSaves.submit(action,ltfControls.get());
    }

    synchronized void toggleLtf(String[] values,int side,int rotation) { toggleLtf(values,side,rotation,LtfCaptureMode.VIDEO); }
    synchronized void toggleLtf(String[] values,int side,int rotation,LtfCaptureMode capture) {
        if(ltfRunning) {
            ltfStop=true;
            endCameraSession();
            updateResult("LTF · Waiting for full stop");
            return;
        }
        if(!ready() || Math.abs(side)!=1) return;
        String block=MountCoordinates.liveStartBlock(values);
        if(block.isEmpty()) block=targetSetupBlock(values);
        if(block.isEmpty()) block=ltfSettingsBlock(values);
        if(capture!=LtfCaptureMode.VIDEO && block.isEmpty()) block=burstSettingsBlock(values);
        if(!block.isEmpty()) { updateResult(block); return; }
        ltfStop=false;
        ltfRunning=true;
        begin("LTF · Preparing");
        worker.execute(()->runLtf(values,side,rotation,null,capture));
    }

    synchronized void replayLtf(Uri folder,int rotation) {
        if(!canReplaySession()) return;
        String block=replaySetupBlock();
        if(block.isEmpty()) block=ltfSettingsBlock(settings);
        if(!block.isEmpty()) { updateResult(block); return; }
        String[] values=settings.clone();
        ltfStop=false;
        ltfRunning=ltfReplayRunning=true;
        begin("Replay session LTF · Reading folder");
        worker.execute(()->runLtf(values,1,rotation,folder,LtfCaptureMode.VIDEO));
    }

    private boolean ltfActive() {
        return !ltfStop && motionAllowed() && !Thread.currentThread().isInterrupted();
    }

    private void runLtf(String[] values,int side,int rotation,Uri folder,LtfCaptureMode capture) {
        String id=UUID.randomUUID().toString().substring(0,12);
        String name=(folder==null?"LTF-":"Replay-LTF-")+id+".jsonl";
        String outcome="Stopped", kmlStatus="";
        ltfPhotoWarning="";
        try(Trace log=new Trace(this,name,id,AttemptDownload.DIRECTORY+"/LTF")) {
            try {
                prefs.edit().putString("lastLog",name).apply();
                if(!ltfActive()) return;
                apply(values);
                var connection=connectedMount();
                var setup=connection.setup();
                var ref=reference();
                // Resolve the current Wi-Fi route to this calibrated GTi for every exchange, including Stop and status.
                var endpoint=connection.endpoint();
                var mount=Ltf.connection(()->deviceLink(endpoint.getHostString()).udp(),endpoint,log);
                GoTo.PanTiming timing=null;
                try {
                    timing=connection.requireHsTiming();
                } catch(IOException | IllegalArgumentException failure) {
                    log.event("ltf_hs_timing_failed","reason",failure.toString());
                }
                Integer tiltPeriod=null;
                if(!tiltDisabled(values)) try {
                    var tiltTiming=connection.tilt().require("tilt");
                    tiltPeriod=new GoTo.PanTiming(tiltTiming.frequency(),1).period(
                        LiveTracking.tiltSpeed(number(values,LIVE_TILT_SPEED))*setup.tiltCpr()/GoTo.SIDEREAL_DAY_SECONDS);
                } catch(IOException | IllegalArgumentException failure) {
                    log.event("ltf_tilt_setup_failed","reason",failure.toString());
                }
                if(folder==null) {
                    runLtfSource(values,rotation,log,setup,ref,mount,timing,tiltPeriod,null,side,capture);
                } else {
                    var files=ReplayFolder.files(getContentResolver(),folder,this::ltfActive,log);
                    var runs=LtfReplay.load(files,this::ltfActive,log);
                    int completed=0;
                    for(var run:runs) {
                        if(!ltfActive()) break;
                        var pointing=run.geometry()==null?ref:run.geometry().pointing(ref);
                        log.event("ltf_replay_source","sourceRun",run.id(),"file",run.path(),"inputs",run.count(),
                            "geometry",run.geometry()==null?"current calibration":"recorded geometry");
                        updateResult("Replay session LTF · "+run.path());
                        runLtfSource(values,rotation,log,setup,pointing,mount,timing,tiltPeriod,run,run.side()==null?side:run.side(),LtfCaptureMode.VIDEO);
                        if(ltfActive()) completed++;
                    }
                    outcome=runs.isEmpty()?"No usable LTF logs. Choose the LTF log folder.":
                        (ltfActive()?"Replay complete":"Replay stopped")+" · "+completed+" of "+runs.size()+" runs";
                }
                outcome+="\n"+log.location()+log.downloadWarning();
            } finally {
                String kmlName=name.substring(0,name.length()-6)+".kml";
                String dir=AttemptDownload.DIRECTORY+"/LTF/kml";
                try {
                    log.out.flush();
                    saveKml(kmlName,dir,out->LtfKml.write(log.local,out,kmlName));
                    log.event("ltf_kml_saved","path",dir+"/"+kmlName);
                    kmlStatus="\n"+dir+"/"+kmlName;
                } catch(IOException | RuntimeException exportFailure) {
                    log.event("ltf_kml_failed","reason",exportFailure.toString());
                    kmlStatus="\nKML export failed: "+exportFailure.getMessage();
                }
            }
        } catch(InterruptedIOException failure) {
            outcome=ltfActive()?failure.getMessage():"Replay stopped";
        } catch(IOException | RuntimeException failure) {
            outcome=Objects.toString(failure.getMessage(),failure.getClass().getSimpleName());
        } catch(InterruptedException failure) {
            Thread.currentThread().interrupt();
            outcome="Tracking interrupted";
        } finally {
            ltfReplayRunning=false;
            ltfRunning=false;
            finish("LTF · "+outcome+(ltfPhotoWarning.isEmpty()?"":"\n"+ltfPhotoWarning)+kmlStatus);
        }
    }

    private void runLtfSource(String[] setupValues,int rotation,Trace log,GoTo.MountSetup setup,GoTo.Reference ref,
                              GoTo mount,GoTo.PanTiming timing,Integer tiltPeriod,LtfReplay.Run run,int side,LtfCaptureMode capture)
            throws InterruptedException {
        String[] values=setupValues.clone();
        var savedLead=SettingsFile.cached(prefs);
        values[LTF_LEAD]=savedLead[LTF_LEAD];
        values[LTF_USE_LEAD]=savedLead[LTF_USE_LEAD];
        values[LTF_WAVE_LEAD]=savedLead[LTF_WAVE_LEAD];
        double lead=number(values,LTF_LEAD), tolerance=number(values,LTF_TOLERANCE), age=number(values,LTF_GPS_AGE);
        var speeds=new Ltf.Speeds(number(values,LTF_FIRST_HS),number(values,LTF_RESTART_KMH),number(values,LTF_RESTART_MULT));
        double awayFactor=number(values,LTF_AWAY_TOLERANCE), tiltToleranceDeg=number(values,LTF_TILT_TOLERANCE);
        long window=Math.max(1,Math.round(number(values,LTF_WINDOW)*1000));
        long session=GoTo.now();
        // A replay folder can contain several runs. Reload the most recently persisted lead choices.
        boolean useLead=Boolean.parseBoolean(savedLead[LTF_USE_LEAD]);
        boolean waveLead="1".equals(values[LTF_WAVE_LEAD]);
        long gotoCooldownMs=gotoCooldownMs(values);
        var ridePan=run==null?Gpf.RidePan.valueOf(values[LTF_RIDE_PAN]):Gpf.RidePan.HS_SAME;
        boolean preserveGotoLead=run==null && "1".equals(values[LTF_PRESERVE_GOTO_LEAD]);
        boolean oppositeGoto=run==null && "1".equals(values[LTF_GOTO_OPPOSITE]);
        var controls=new LtfLeadControls(side,lead,useLead,waveLead,ridePan,oppositeGoto,session);
        var stageConfig=new LtfStages.Config(number(values,LTF_INTRO),number(values,LTF_END_SPEED),
            Math.round(1000*number(values,LTF_END_HOLD)),Math.round(1000*number(values,LTF_POST_RIDE)));
        var stages=run==null?new LtfStages(stageConfig,session,log,controls,()->main.post(this::publish)):null;
        var gps=new Gpf(ref.pivot(),tiltDisabled(values)?ref.pivot().elevation():number(values,11),
            age,number(values,LIVE_MIN_RANGE),liveJumpCutoff(values),number(values,LTF_WAVE_KMH),
            ()->controls.get().side(),log);
        gps.liveStages(stages);
        if(run==null) gps.configureRules(LtfRulePair.read(values));
        double tapWaveKmh=number(values,run==null?LTF_TAP_WAVE_KMH:LTF_WAVE_KMH);
        gps.configureTap(Math.round(1000*number(values,LTF_TAP_ARM)),number(values,LTF_TAP_DISTANCE),tapWaveKmh);
        double wideFactor=number(values,LTF_OPPOSITE_ZOOM);
        boolean freezeLiveGps=run==null && "1".equals(values[LTF_FREEZE_GPS]);
        var feed=run==null?null:new LtfReplay(run,session);
        var markers=run==null?new LtfRunMarkers():null;
        var released=new CountDownLatch(1);
        boolean photos=capture==LtfCaptureMode.SNAP_ON_GTI;
        LtfSnapShutter burst=photos?new LtfSnapShutter(mount,new LtfBurstPolicy(number(values,LTF_BURST_SPEED),
            Math.round(1000*number(values,LTF_BURST_HOLD)),Math.round(1000*number(values,LTF_SNAP_HOLD)),
            Math.round(1000*number(values,LTF_ENTRY_HOLD)),tolerance,(long)age),owner->{
                CameraZoomReader reader=camera;
                if(reader!=null) reader.resumePhotoZoom(owner);
            }):null;
        long postAimHoldMs=photos && stages!=null?Math.round(1000*number(values,LTF_POST_AIM_HOLD)):0;
        if(postAimHoldMs>0 && stageConfig.postMs()>0) burst.enablePostAim(stages,postAimHoldMs,tolerance);
        boolean takeoffOnly=run==null && !photos && "1".equals(values[LTF_VIDEO_TAKEOFF])
            && VideoInput.parse(values[VIDEO_INPUT])==VideoInput.CANON && !manualCamera();
        GoTo.Point landmark=run!=null && run.geometry()!=null?run.geometry().landmark():reportPosition(values,18,19,20);
        log.event(run==null?"ltf_start":"ltf_replay_start","build",BuildConfig.VERSION_NAME,
            "wallTimeMs",System.currentTimeMillis(),"settings",new JSONArray(Arrays.asList(values)),
            "cameraSessionMs",session,"freezeLiveGpsCoordinates",freezeLiveGps,"recordOnlyAtTakeoff",takeoffOnly,"recordOnlyAtTakeoffOrTap",takeoffOnly,
            "introDistanceM",stageConfig.introM(),"postRideMs",stageConfig.postMs(),"endSpeedKmh",stageConfig.endKmh(),
            "endSlowMs",stageConfig.slowMs(),"liveStageRules",stages!=null,"tapTakeoffDistanceM",number(values,LTF_TAP_DISTANCE),
            "tapArmedMs",Math.round(1000*number(values,LTF_TAP_ARM)),"tapHsStartDistanceM",number(values,LTF_TAP_DISTANCE),"hsKickoffMs",run==null?Math.round(1000*number(values,LTF_HS_KICKOFF)):0,
            "captureMode",photos?"snap_on_gti":"video","burstStartKmh",photos?number(values,LTF_BURST_SPEED):null,
            "burstHoldMs",photos?Math.round(number(values,LTF_BURST_HOLD)*1000):null,
            "snapOnBurstHoldMs",photos?Math.round(number(values,LTF_SNAP_HOLD)*1000):null,
            "aimEntryBurstHoldMs",photos?Math.round(number(values,LTF_ENTRY_HOLD)*1000):null,
            "postRideAimBurstHoldMs",photos?postAimHoldMs:null,
            "ridePan",ridePan.name(),"gotoOpposite",oppositeGoto,"rideBranch",controls.get().branch(),"preserveLeadAcrossGotoResets",preserveGotoLead,
            "oppositeGotofTakeoffAnyDirection","1".equals(values[LTF_OPPOSITE_GOTOF_ANY]),"oppositeHsTakeoffAnyDirection","1".equals(values[LTF_OPPOSITE_HS_ANY]),
            "sameGotofTakeoffAnyDirection","1".equals(values[LTF_SAME_GOTOF_ANY]),"sameHsTakeoffAnyDirection","1".equals(values[LTF_SAME_HS_ANY]),
            "holdPanTakeoffAnyDirection","1".equals(values[LTF_HOLD_ANY]),
            "anyDirection",gps.rulesFor(controls.get()).anyDirection(),"takeoffSettings",gps.ruleSummary(controls.get()),
            "leadDistanceM",lead,"useLead",useLead,"enableLeadAfterTakeoff",waveLead,"initialSide",side,"toleranceM",tolerance,"awayToleranceFactor",awayFactor,"windowMs",window,
            "waveThresholdKmh",number(values,LTF_WAVE_KMH),"tapWaveThresholdKmh",tapWaveKmh,
            "oppositeZoomFactor",wideFactor,"gpsMaxAgeMs",age,
            "gotoTrigger","reference_displacement","gotoCooldownMs",gotoCooldownMs,"tiltToleranceDeg",tiltToleranceDeg,"firstHsSidereal",speeds.first(),
            "speedTakeoffHsMode",speeds.usesRange(false)?"range-based":"fixed","restartGroundKmh",speeds.baseline(),"restartMultiplier",speeds.multiplier(),
            "mountLatitude",ref.pivot().lat(),"mountLongitude",ref.pivot().lon(),
            "landmarkLatitude",landmark==null?null:landmark.lat(),"landmarkLongitude",landmark==null?null:landmark.lon(),
            "panCpr",setup.panCpr(),"referenceBearingDeg",ref.bearing());
        var saves=new LtfLeadSaves((action,choice)->{
            synchronized(settingsIo) {
                var disk=readCurrentSettings();
                var next=disk.values().clone();
                LtfLeadSaves.patch(next,action,choice);
                storeSettings(disk.withValues(next),false);
            }
        },this::setSettingsFileStatus);
        String snapPendingKey=photos?"ltfSnapPending/"+mount.endpoint.getHostString()+"/"+mount.endpoint.getPort():null;
        LtfInputWake inputWake=run==null?new LtfInputWake(log):null;
        var simulation=run!=null?null:new LtfSimulation(ref.pivot(),number(values,LIVE_MIN_RANGE),log,
            number(values,LTF_SIM_DISTANCE),Math.round(1000*number(values,LTF_SIM_DURATION)),speeds,
            (index,value)->saves.submitSimulation(index,value,()->saveSimulationSetting(index,value)),inputWake::wake);
        boolean snapArmed=false;
        try {
            if(stages!=null) {
                log.stageTrace=new LtfStageTrace(stages,controls,System.currentTimeMillis()-(GoTo.now()-session));
                liveStages=stages;
                stages.start();
            }
            if(burst!=null) {
                boolean priorUnconfirmed=prefs.getBoolean(snapPendingKey,false);
                // Persist once before any ON. A killed process cannot run shutter cleanup.
                snapArmed=prefs.edit().putBoolean(snapPendingKey,true).commit();
                if(!snapArmed) log.event("ltf_snap_recovery_marker_failed","reason","Storage unavailable");
                if(priorUnconfirmed || !snapArmed) burst.recoverPreviousSession();
                if(run==null && ltfActive()) {
                    main.post(()->android.widget.Toast.makeText(this,
                        "Initiating burst mode test. Watch for a photo on the camera.",android.widget.Toast.LENGTH_LONG).show());
                    burst.queueStartupTest();
                }
            }
            try {
                synchronized(this) {
                    if(ltfActive()) beginCameraSession(values,session,rotation,false,released::countDown,burst,takeoffOnly);
                    else released.countDown();
                }
            } catch(RuntimeException failure) {
                log.event("ltf_camera_start_failed","reason",failure.toString());
                released.countDown();
            }
            Ltf controller=new Ltf(mount,setup,ref,gps,()->ltfActive() && (feed==null || !feed.finished(GoTo.now())),
                controls,timing,speeds,window,tolerance,awayFactor,tiltPeriod,tiltToleranceDeg,gotoCooldownMs,preserveGotoLead);
            if(burst!=null) {
                long[] generation={gps.generation()};
                gps.observePhotos((f,kmh)->{
                    if(generation[0]!=gps.generation()) { burst.resetGpsDemand(GoTo.now()); generation[0]=gps.generation(); }
                    long now=GoTo.now();
                    burst.fix(now,f,kmh,controller.realPhotoGap(f),gps.effectivePanWindow(now,window),log);
                });
            }
            if(simulation!=null) {
                simulation.calibration(point(LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,
                    LandmarkCalibration.LANDMARK_HEIGHT),number(values,TargetElevationCheck.TARGET));
                controller.simulation(simulation);
            }
            if(run==null) controller.setKickoffMs(Math.round(1000*number(values,LTF_HS_KICKOFF)));
            if(run==null && tiltPeriod!=null) controller.enableTiltAdjustment(new LtfTiltAdjustment((previous,result)->{
                synchronized(settingsIo) {
                    var disk=readCurrentSettings();
                    var next=disk.values().clone();
                    var liveFix=gps.trackingFix(GoTo.now());
                    if(!ltfActive() || gpsPad!=null || liveFix==null || !liveFix.inRange()
                        || tiltDisabled(next) || !targetSetupBlock(next).isEmpty()
                        || Double.compare(number(next,TargetElevationCheck.TARGET),previous)!=0)
                        throw new IOException("Live GPS or confirmed setup changed");
                    next[TargetElevationCheck.TARGET]=LiveGpsSource.formatMetres(result.height());
                    storeSettings(disk.withValues(next),false);
                    calibrationSession.verifiedElevation(next,result);
                    // Keep the live mount setup stable. Only the measured height changes here.
                    var current=settings.clone();
                    current[TargetElevationCheck.TARGET]=next[TargetElevationCheck.TARGET];
                    settings=current;
                    main.post(this::publish);
                }
            },()->gpsPad==null && ltfActive(),()->main.post(this::publish),saves.executor()));
            if(run==null) liveLtfEvents=(line,at,event,outcome)->{
                if(ltfActive() && LtfSnapShutter.receiverEvent(log,burst,gps,line,at,event,outcome))
                    main.post(this::publish);
            };
            synchronized(this) { ltfController=controller; ltfSimulation=simulation; ltfControls=controls; ltfLeadSaves=saves; ltfMarkers=markers; }
            main.post(this::publish);
            Runnable readFixes=()->{
                if(feed==null) {
                    GpsPadSimulator selected=gpsPad;
                    if(selectGpsSource(selected)) {
                        log.event("gpf_reset");
                        gps.reset();
                    }
                    readGps(selected,raw->{
                        if(raw.firstPlaybackFix()) {
                            log.event("gpf_reset");
                            gps.reset();
                        }
                        // Simulator samples carry placeholder radio readings.
                        gps.observeLive(raw.simulatorId()==null ? raw.line() : null,raw.fix(),raw.receivedAt(),
                            raw.rejection(),freezeLiveGps && selected==null,raw.deviceId(),GoTo.now());
                    },log);
                } else feed.read(GoTo.now(),gps);
                long now=GoTo.now();
                gps.advance(now);
                var fix=gps.fresh(now);
                if(burst!=null) burst.syncRide(now,gps.rideUntil(),fix==null?null:fix.packet());
            };
            if(inputWake!=null) {
                controller.idleWait((ms,reply)->gpsPad==null && inputWake.await(FmService.this.gps,ms,reply),readFixes);
                ltfInputWake=inputWake;
            }
            if(burst!=null) controller.enableSnap(burst,readFixes);
            controller.run(()->!destroyed,()->{
                    if(markers!=null) markers.drain(log);
                    controls.drain(log);
                    saves.drain(log);
                    readFixes.run();
                    long now=GoTo.now();
                    var fix=gps.trackingFix(now);
                    if(gps.simulating() && fix!=null)
                        fix=new Gpf.Fix(fix.packet(),now,fix.raw(),true,false); // stationary target remains valid until exit
                    synchronized(this) {
                        if(cameraSession!=session) return;
                        long wideUntil=gps.oppositeZoomUntil(window);
                        boolean wide=now<wideUntil;
                        cameraPosition=CameraPosition.fromLtf(ref.pivot(),fix,age,wideUntil,wideFactor);
                        if(cameraRide!=null) {
                            long videoUntil=gps.videoUntil(now);
                            if(takeoffOnly && cameraRide.videoWindow(gps.videoWindowId(),videoUntil,now)) {
                                long clip=cameraRide.recordingId(now);
                                log.event("ltf_video_window","request",clip>=0?"start":"stop","cameraSessionMs",session,
                                    "clipSessionMs",clip,"videoWindowId",gps.videoWindowId(),"waveWindowId",gps.windowId(),"untilMs",videoUntil,"armed",gps.tapArmed(now),"atMs",now);
                                if(camera!=null) camera.recordingWindowChanged(cameraRide);
                            }
                            Boolean riding=(wide || (takeoffOnly && now<videoUntil))?Boolean.TRUE:(fix==null?null:fix.riding());
                            long validUntil=fix==null?now:fix.received()+(long)age;
                            if(takeoffOnly) validUntil=Math.max(validUntil,videoUntil);
                            cameraRide.publish(riding,now,wide?Math.max(wideUntil,validUntil):validUntil,
                                fix==null?null:fix.packet());
                        }
                    }
                },this::updateResult);
            if(!destroyed) lastMovingMount=null;
        } finally {
            try {
                if(simulation!=null) simulation.close();
                synchronized(this) { ltfInputWake=null; liveStages=null; ltfSimulation=null; }
                if(inputWake!=null) inputWake.close();
                liveLtfEvents=null;
                if(burst!=null) burst.cancel();
                if(markers!=null) {
                    markers.close();
                    markers.drain(log);
                }
                synchronized(this) { ltfControls=null; ltfController=null; ltfLeadSaves=null; ltfMarkers=null; }
                saves.finish(log);
                controls.drain(log);
                try {
                    synchronized(this) {
                        if(cameraSession==session) endCameraSession();
                        else released.countDown();
                    }
                } catch(RuntimeException failure) {
                    log.event("ltf_camera_stop_failed","reason",failure.toString());
                    released.countDown();
                }
                if(burst!=null) {
                    try {
                        burst.finish();
                        if(snapArmed && burst.released()) prefs.edit().remove(snapPendingKey).apply();
                        ltfPhotoWarning=burst.cleanupWarning();
                    } finally { ltfPhotos=null; }
                } else SessionPlayer.finishLocalClip(VideoInput.parse(values[VIDEO_INPUT]),released,this::motionAllowed,
                    ()->updateResult("LTF · Finishing local video"));
            } finally {
                if(stages!=null) {
                    stages.finish(GoTo.now());
                    log.stageTrace=null;
                }
            }
        }
    }

    private volatile boolean ltg2Running, ltg2Stop, ltg2ReplayRunning;

    boolean ltg2Running() { return ltg2Running; }
    boolean ltg2ReplayRunning() { return ltg2ReplayRunning; }

    synchronized void toggleLtg2(String[] values,int rotation) {
        if(ltg2Running) {
            ltg2Stop=true;
            endCameraSession();
            updateResult("LTG2 · Waiting for full stop");
            return;
        }
        if(!ready()) return;
        String block=MountCoordinates.liveStartBlock(values);
        if(block.isEmpty()) block=targetSetupBlock(values);
        if(!block.isEmpty()) { updateResult(block); return; }
        ltg2Stop=false;
        ltg2Running=true;
        begin("LTG2 · Preparing");
        worker.execute(()->runLtg2(values,null,rotation));
    }

    synchronized void replayLtg2(Uri folder,int rotation) {
        if(!canReplaySession()) return;
        String block=replaySetupBlock();
        if(!block.isEmpty()) { updateResult(block); return; }
        String[] values=settings.clone();
        ltg2Stop=false;
        ltg2Running=true;
        ltg2ReplayRunning=true;
        begin("Replay session LTG2 · Reading folder");
        worker.execute(()->runLtg2(values,folder,rotation));
    }

    private boolean ltg2Active() {
        return !ltg2Stop && motionAllowed() && !Thread.currentThread().isInterrupted();
    }

    private void runLtg2(String[] values,Uri folder,int rotation) {
        String id=UUID.randomUUID().toString().substring(0,12);
        String directory=AttemptDownload.DIRECTORY+"/LTG2";
        String name="LTG2-"+id+".jsonl";
        String outcome="Stopped";
        try(Trace gpsLog=new Trace(this,"GPG2-"+id+".jsonl",id,directory);
            Trace motionLog=new Trace(this,name,id,directory)) {
            prefs.edit().putString("lastLog",name).apply();
            if(!ltg2Active()) return;
            apply(values);
            Gpg2.Config config=gpg2Config(values);
            GoTo.Reference pointing=reference();
            MountConnection connected=connectedMount();
            GoTo mount=connected.client(motionLog);
            GoTo stopper=shutdownClient(connected,motionLog);
            boolean tiltEnabled=!tiltDisabled(values);
            gpsLog.event("gpg2_settings","panRadiusM",config.radius(),"tiltToleranceDeg",config.tiltTolerance(),
                "leadM",config.lead(),"waveThresholdKmh",config.waveThreshold(),
                "cooldownMs",config.cooldownMs(),"jumpCutoffKmh",config.jumpCutoff());
            motionLog.event("ltg2_start","build",BuildConfig.VERSION_NAME,"wallTimeMs",System.currentTimeMillis(),
                "tiltEnabled",tiltEnabled,"mountLat",pointing.pivot().lat(),"mountLon",pointing.pivot().lon());
            if(folder==null) {
                Gpg2 gps=new Gpg2(config,pointing.pivot(),number(11),number(3),number(LIVE_MIN_RANGE),gpsLog);
                runLtg2Source(mount,stopper,connected.setup(),pointing,gps,tiltEnabled,this::ltg2Active,()->{
                    GpsPadSimulator selected=gpsPad;
                    if(selectGpsSource(selected)) gps.reset();
                    readGps(selected,raw->{
                        if(raw.firstPlaybackFix()) gps.reset();
                        gps.observe(raw.fix(),raw.receivedAt(),raw.rejection(),raw.deviceId());
                    },null);
                },motionLog,values,rotation);
            } else {
                var files=ReplayFolder.files(getContentResolver(),folder,this::ltg2Active,gpsLog);
                var runs=SessionArchive.load(files,this::ltg2Active,gpsLog);
                int completed=0;
                for(var run:runs) {
                    if(!ltg2Active()) break;
                    run.geometry.validateRange();
                    var ref=run.geometry.pointing(pointing);
                    var gps=new Gpg2(config,ref.pivot(),number(11),number(3),number(LIVE_MIN_RANGE),gpsLog);
                    long start=GoTo.now();
                    var feed=new Ltg2ReplayFeed(run,start,gps,gpsLog);
                    motionLog.event("ltg2_replay_start","sourceRun",run.id,"file",run.path,"rawFixes",run.raw.size(),
                        "durationMs",run.duration(),"mountLat",ref.pivot().lat(),"mountLon",ref.pivot().lon(),
                        "referenceBearingDeg",ref.bearing(),"referenceElevationDeg",ref.elevation());
                    updateResult("Replay session LTG2 · "+run.path);
                    runLtg2Source(mount,stopper,connected.setup(),ref,gps,tiltEnabled,
                        ()->ltg2Active() && !feed.finished(GoTo.now()),()->feed.read(GoTo.now()),motionLog,values,rotation);
                    if(ltg2Active()) {
                        completed++;
                        motionLog.event("ltg2_replay_end","sourceRun",run.id,"delivered",feed.delivered());
                    }
                }
                outcome=runs.isEmpty()?"No normal LT logs with raw GPS fixes and mount/landmark geometry. Choose the folder containing the original FM JSONL logs.":
                    (ltg2Active()?"Replay complete":"Replay stopped")+" · "+completed+" of "+runs.size()+" runs";
            }
            outcome+="\n"+motionLog.location()+motionLog.downloadWarning()+gpsLog.downloadWarning();
        } catch(IOException|RuntimeException failure) {
            outcome=failure.getMessage();
        } catch(InterruptedException failure) {
            Thread.currentThread().interrupt();
            outcome="Tracking interrupted";
        } finally {
            ltg2ReplayRunning=false;
            ltg2Running=false;
            finish("LTG2 · "+outcome);
        }
    }

    private void runLtg2Source(GoTo mount,GoTo stopper,GoTo.MountSetup setup,GoTo.Reference ref,Gpg2 gps,
                               boolean tiltEnabled,java.util.function.BooleanSupplier active,Runnable readGps,
                               Trace motionLog,String[] values,int rotation) throws InterruptedException {
        long session=GoTo.now();
        var released=new java.util.concurrent.CountDownLatch(1);
        double maxAge=number(values,3);
        try {
            synchronized(this) {
                if(active.getAsBoolean()) {
                    try {
                        beginCameraSession(values,session,rotation,false,released::countDown);
                    } catch(RuntimeException failure) {
                        motionLog.event("ltg2_camera_start_failed","reason",failure.toString());
                        released.countDown();
                    }
                } else released.countDown();
            }
            Ltg2.run(mount,stopper,setup,ref,gps,tiltEnabled,active,()->!destroyed,()->{
                readGps.run();
                long now=GoTo.now();
                var fix=gps.cameraFix(now);
                synchronized(this) {
                    if(cameraSession!=session) return;
                    cameraPosition=fix==null?null:new CameraPosition(ref.pivot(),fix.point(),fix.received(),maxAge);
                    CanonRideFeed ride=cameraRide;
                    if(ride!=null) ride.publish(fix==null?null:fix.riding(),now,
                        fix==null?now:fix.received()+(long)maxAge,fix==null?null:fix.packet());
                }
            },this::updateResult,motionLog);
        } finally {
            synchronized(this) {
                if(cameraSession==session) try {
                    endCameraSession();
                } catch(RuntimeException failure) {
                    motionLog.event("ltg2_camera_stop_failed","reason",failure.toString());
                    released.countDown();
                }
            }
            if(!destroyed) lastMovingMount=null;
            SessionPlayer.finishLocalClip(VideoInput.parse(values[VIDEO_INPUT]),released,this::motionAllowed,
                ()->updateResult("LTG2 · Finishing local video"));
        }
    }

    private static Gpg2.Config gpg2Config(String[] values) {
        double[] fields=new double[GPG2_LAST-GPG2_FIRST+1];
        for(int index=GPG2_FIRST;index<=GPG2_LAST;index++) {
            fields[index-GPG2_FIRST]=number(values,index);
            if(fields[index-GPG2_FIRST]<0) throw new IllegalArgumentException(KEYS[index]+" must be non-negative");
        }
        if(fields[4]*1000>=Long.MAX_VALUE || fields[5]<=0)
            throw new IllegalArgumentException("Invalid GPG2 cooldown or GPS jump cutoff");
        return new Gpg2.Config(fields[0],fields[1],fields[2],fields[3],Math.round(fields[4]*1000),fields[5]);
    }

    private boolean liveActive() { return liveStopRequested<0&&!destroyed&&!Thread.currentThread().isInterrupted(); }

    private void runLiveTracking(String[] values,long press,Instant pressedAt,LiveGpsSource source) {
        String id=UUID.randomUUID().toString().substring(0,12);
        String name="FM-"+id+".jsonl";
        String result=null;
        Trace trace=null;
        LiveTrackingKml report=new LiveTrackingKml();
        KmlPublication kml=null;
        try {
            Trace log=new Trace(this,name,id);
            trace=log;
            try(log) {
                prefs.edit().putString("lastLog",name).apply();
                GpsPadSimulator simulator=gpsPad;
                log.event("run_start","button","Live Tracking","build",BuildConfig.VERSION_NAME,
                    "pressMs",press,"workerStartedMs",GoTo.now(),"wallTimeMs",pressedAt.toEpochMilli(),
                    "settings",new JSONArray(Arrays.asList(values)),"simulationOffsetM",0,
                    "gpsSource",simulator==null?"LoRa":"Simulator",
                    "simulatorRun",simulator==null?null:simulator.id);
                try { result=trackLive(values,press,log,source,report); }
                finally { endCameraSession(); }
                drainGpsPadEvents(log);
                drainLiveOffsets(source,report,log);
                kml=publishLiveTrackingKml(values,id,pressedAt,press,result,report,log);
                log.event("live_report","path",kml.failure()==null?kml.path():null,"failure",kml.failure(),
                    "rawGpsFixes",report.rawFixes.size(),"publishedGpsFixes",report.publishedFixes.size(),
                    "offsetPresses",report.changes.size(),"publishMs",kml.elapsedMs(),
                    "lastCameraHeadingDeg",report.cameraHeading==null?null:report.cameraHeading.bearingDeg(),
                    "lastCameraPanCount",report.cameraHeading==null?null:report.cameraHeading.count(),
                    "lastCameraSampleMs",report.cameraHeading==null?null:report.cameraHeading.sampledAt());
            }
        } catch(IOException|RuntimeException failure) {
            result=(result==null?"Live Tracking":result)+"\nLog issue · "+failure.getMessage();
        }
        if(kml==null) {
            drainLiveOffsets(source,report,null);
            kml=publishLiveTrackingKml(values,id,pressedAt,press,result,report,trace);
        }
        endCameraSession();
        main.post(()->liveGps=null);
        finish(result+(trace==null?"":"\nAttempt "+id+" · "+trace.location()+trace.downloadWarning())+kml.status());
    }

    private static void drainLiveOffsets(LiveGpsSource source,LiveTrackingKml report,Trace log) {
        for(LiveGpsSource.Change change;(change=source.nextChange())!=null;) {
            report.changes.add(change);
            if(log!=null) log.event("live_offset_pressed","pressMs",change.pressedAt(),
                "pressNumber",change.pressNumber(),"stepM",change.stepM(),"offsetM",change.offsetM());
        }
    }

    private LiveGpsSource.Fix processLiveGps(LiveGpsPacket raw,LiveGpsSource source,LiveGpsFilter filter,
                                       GoTo.Point mount,double elevation,LiveTrackingKml report,Trace log) {
        LoRaTelemetry packet=raw.fix();
        LoRaTelemetry.RawFix position=packet==null?LoRaTelemetry.rawFix(raw.line()):
            new LoRaTelemetry.RawFix(packet.sequence,packet.senderMs,packet.lat,packet.lon);
        LiveGpsSource.Fix input=raw.rejection()==null?
            source.toFilterInput(packet,raw.receivedAt(),mount,elevation,raw.simulated()):null;
        drainLiveOffsets(source,report,log);
        if(!raw.simulated()) {
            GoTo.Point candidate=input==null?null:input.target();
            log.event("live_gps_raw_fix","packet",position==null?null:position.sequence(),
                "senderMs",position==null?null:position.senderMs(),"receivedMs",raw.receivedAt(),
                "latitude",position==null?null:position.lat(),"longitude",position==null?null:position.lon(),
                "receiverAccepted",raw.rejection()==null,"rejection",raw.rejection(),"rawRecord",raw.line(),"deviceId",raw.deviceId(),
                "gpsSource","LoRa","offsetM",input==null?null:input.offsetM(),
                "offsetPressNumber",input==null?null:input.offsetPressNumber(),
                "candidateLatitude",candidate==null?null:candidate.lat(),"candidateLongitude",candidate==null?null:candidate.lon());
        }
        LiveGpsFilter.Snapshot before=filter.latest();
        boolean allowed=input!=null && filter.accept(input,GoTo.now());
        String rejection=input!=null && !allowed ? filter.currentRule().summary() : raw.rejection();
        if(position!=null) report.rawFixes.add(new LiveTrackingKml.Raw(position,raw.receivedAt(),rejection,raw.simulated()));
        if(input==null) {
            filter.reject(position==null?null:position.sequence(),raw.rejection());
            return null;
        }

        if(!allowed) return null;
        report.fixes.add(input);
        LiveGpsFilter.Snapshot after=filter.latest();
        if(after==null||after==before) return input;
        boolean newPosition=before==null||after.revision()!=before.revision();
        if(newPosition) {
            report.publishedFixes.add(after);
            if(raw.simulated()) writeSimulatorPublication(raw,after,log.id);
        } else if(raw.simulated()) return input;
        writeGpsPublication(log,newPosition?"live_gps_published_fix":"live_gps_published_refresh",raw,after,null);
        return input;
    }

    private void writeSimulatorPublication(LiveGpsPacket raw,LiveGpsFilter.Snapshot after,String liveRun) {
        if(gpsPadLog!=null&&gpsPadLog.id.equals(raw.simulatorId()))
            writeGpsPublication(gpsPadLog,"gps_simulator_published_fix",raw,after,liveRun);
    }

    private static void writeGpsPublication(Trace log,String event,LiveGpsPacket raw,
                                            LiveGpsFilter.Snapshot after,String liveRun) {
        GoTo.Point published=after.fix().target(), panTarget=after.panTarget();
        log.event(event,"sourcePacket",after.fix().packet().sequence,"inputPacket",raw.fix().sequence,
            "sourceReceivedMs",after.fix().receivedAt(),"latitude",published.lat(),"longitude",published.lon(),
            "panLeadM",after.panLeadM(),"panTargetLatitude",panTarget.lat(),"panTargetLongitude",panTarget.lon(),
            "direction",after.direction().name(),"state",after.state().name(),"positionRevision",after.revision(),
            "gpsSource",after.fix().simulated()?"Simulator":"LoRa","simulatorRun",raw.simulatorId(),
            "surferMode",raw.mode()==null?null:raw.mode().name(),"lastTap",raw.lastTap(),"liveRun",liveRun,
            "publishedMs",after.publishedAt(),"freshMs",after.freshAt(),"ageMs",after.ageMs(GoTo.now()),
            "ruleIds",new JSONArray(after.rules()),"offsetM",after.fix().offsetM(),
            "offsetPressNumber",after.fix().offsetPressNumber());
    }

    private String trackLive(String[] values,long press,Trace log,LiveGpsSource source,LiveTrackingKml report) {
        GoTo mount=null;
        LiveFraming framing=null;
        boolean readyToTrack=false;
        String reason="Stop requested", stop="GTi session unavailable";
        try {
            String block=MountCoordinates.liveStartBlock(values);
            if(!block.isEmpty()) throw new IllegalArgumentException(block);
            block=targetSetupBlock(values);
            if(!block.isEmpty()) throw new IllegalArgumentException(block);
            apply(values);
            MountConnection connected=connectedMount();
            mount=new GoTo(connected.link()::udp,connected.endpoint(),log,LiveTracking.RETAINED_REPLY_PORTS);
            GoTo.Reference pointing=reference();
            boolean disableTilt=tiltDisabled(values);
            double tiltSpeed=LiveTracking.tiltSpeed(number(values,LIVE_TILT_SPEED));
            double elevation=disableTilt?Double.NaN:number(11);
            double maximumGpsAge=number(3);
            GoTo.MountSetup setup=connected.setup();
            int panCpr=setup.panCpr(), tiltCpr=setup.tiltCpr();
            GoTo.PanTiming panTiming=connected.requireHsTiming();
            Integer tiltPeriod=null;
            if(!disableTilt) try {
                GoTo.PanTiming timing=connected.tilt().require("tilt");
                tiltPeriod=new GoTo.PanTiming(timing.frequency(),1).period(tiltSpeed*tiltCpr/GoTo.SIDEREAL_DAY_SECONDS);
            } catch(IOException failure) {
                log.event("live_tilt_setup_failed","reason",failure.getMessage());
            }
            int holdCount=liveGpsHold(values);
            double cutoff=liveJumpCutoff(values);
            double reversalTolerance=reversalTolerance(values);
            double minimumRange=number(values,LIVE_MIN_RANGE);
            double panSpeedMultiplier=livePanSpeedMultiplier(values);
            double lead=livePanLead(values), shotWidth=simulatorShotWidth(values);
            LiveFraming framingReport=new LiveFraming(pointing.pivot(),shotWidth,maximumGpsAge,press);
            framing=framingReport;
            log.event("live_tracking_ready","initialPanSpeed",GoTo.MAX_HS_SIDEREAL,"restartSpeedSource","surfer-to-mount distance",
                "panSpeedMultiplier",panSpeedMultiplier,"tiltDisabled",disableTilt,"tiltSpeed",tiltSpeed,
                "tiltPeriod",tiltPeriod,"maxGpsAgeMs",maximumGpsAge,"gpsSmallStepHold",holdCount,
                "reversalToleranceM",reversalTolerance,
                "gpsJumpCutoffKmh",cutoff,"panLeadM",lead,"simulatorShotWidthM",shotWidth,"minimumSurferRangeM",minimumRange);
            LiveTracking controller=new LiveTracking(mount,panCpr,panTiming,tiltPeriod,disableTilt,panSpeedMultiplier,this::liveActive,this::updateResult);
            readyToTrack=true;
            idleSimulatorFilter=null;
            LiveGpsFilter filter=new LiveGpsFilter(pointing.pivot(),holdCount,maximumGpsAge,lead,cutoff,reversalTolerance,
                (event,fields)->{if(workerGpsPad==null || event.equals("live_gps_jump_rejected")) log.event(event,fields);});
            LiveRangeGate rangeGate=new LiveRangeGate(pointing.pivot(),minimumRange);
            LiveSpeedReport speedReport=new LiveSpeedReport(pointing.pivot(),panCpr,pointing.panSign(),
                maximumGpsAge,controller.panFeedback,waveRideThreshold(values));
            PositionRecovery recovery=new PositionRecovery(mount,pointing,panCpr,maximumGpsAge,
                recoverySetting(values,PR_DISTANCE),recoverySetting(values,PR_DELAY),recoverySetting(values,PR_WAVE_WINDOW),this::liveActive);
            CanonRideFeed ride=cameraRide;
            if(ride!=null && ride.session==press) speedReport.rideFeed(ride);
            Consumer<LiveGpsPacket> observe=packet->{
                if(packet.firstPlaybackFix()) {
                    filter.resetInput();
                    speedReport.resetGps();
                    recovery.resetSource();
                }
                if(packet.rejection()==null) {
                    LoRaTelemetry raw=packet.fix();
                    framingReport.fix(packet.mode(),new GoTo.Point(raw.lat,raw.lon,elevation),packet.receivedAt());
                }
                LiveGpsSource.Fix accepted=processLiveGps(packet,source,filter,pointing.pivot(),elevation,report,log);
                if(accepted!=null) {
                    rangeGate.observe(accepted);
                    recovery.observe(accepted,rangeGate.inside(),controller.lastPanSample());
                    speedReport.fix(accepted);
                }
                if(cameraSession==press && !cameraSettings.cameraHost.isEmpty()) {
                    LiveGpsFilter.Snapshot published=filter.latest();
                    cameraPosition=published==null?null:
                        new CameraPosition(pointing.pivot(),published.fix().target(),published.freshAt(),maximumGpsAge);
                }
            };
            GpsPadSimulator initialGpsSource=gpsPad;
            selectGpsSource(initialGpsSource);
            if(latest!=null && GoTo.now()-received<=maximumGpsAge)
                observe.accept(new LiveGpsPacket(null,latest,received,null,initialGpsSource==null?null:initialGpsSource.id,
                    latestGpsTap,false,latestGpsMode,latest.deviceId));

            long selectedRevision=0;
            LiveTracking.Targets targets=null;
            String previousAvailability=null;
            LiveGpsFilter.RuleStatus previousRule=null;
            while(liveActive()) {
                drainGpsPadEvents(log);
                drainLiveOffsets(source,report,log);
                GpsPadSimulator selectedGpsSource=gpsPad;
                if(selectGpsSource(selectedGpsSource)) {
                    framingReport.endTakeoff(GoTo.now());
                    filter.resetInput();
                    speedReport.resetGps();
                    recovery.resetSource();
                    targets=null;
                    rangeGate.reset();
                    selectedRevision=0;
                    previousRule=null;
                    previousAvailability=null;
                    log.event("live_gps_source_changed","gpsSource",selectedGpsSource==null?"LoRa":"Simulator",
                        "simulatorRun",selectedGpsSource==null?null:selectedGpsSource.id);
                }
                readGps(selectedGpsSource,observe,log);
                long now=GoTo.now();
                filter.expire(now);
                LiveGpsFilter.RuleStatus rule=filter.currentRule();
                if(!rule.equals(previousRule)) {
                    previousRule=rule;
                    main.post(()->{
                        if(liveGps==source&&gpsPad==selectedGpsSource&&canStopLiveTracking()) {
                            liveGpsRuleText=rule.displayText();
                            publish();
                        }
                    });
                }
                LiveGpsFilter.Snapshot fix=filter.latest();
                Long age=fix==null?null:fix.ageMs(now);
                boolean usable=age!=null&&age<=maximumGpsAge;
                boolean holdForRange=rangeGate.inside() || (usable && !rangeGate.allows(fix));
                String availability;
                if(holdForRange) availability="Surfer too close · waiting for an in-range fix";
                else availability=fix==null?"Waiting for GP target":usable?"GP target available":"GP target is stale";
                if(!availability.equals(previousAvailability)) {
                    log.event("live_gps_availability","usable",usable,"reason",availability,
                        "rawRangeM",latest==null?null:Geo.distance(pointing.pivot().lat(),pointing.pivot().lon(),latest.lat,latest.lon),
                        "minimumSurferRangeM",minimumRange,
                        "packet",fix==null?null:fix.fix().packet().sequence,"positionRevision",fix==null?null:fix.revision(),
                        "rawReceiptMs",latest==null?null:received,"ageMs",age);
                    updateResult("Live Tracking · "+availability);
                    previousAvailability=availability;
                }
                if(usable&&fix.revision()!=selectedRevision) {
                    selectedRevision=fix.revision();
                    targets=null;
                    LiveGpsSource.Fix published=fix.fix();
                    try {
                        AimAtSurfer.Target pan=AimAtSurfer.target(fix.panTarget(),pointing,panCpr);
                        double surferRange=Geo.distance(pointing.pivot().lat(),pointing.pivot().lon(),published.target().lat(),published.target().lon());
                        AimAtSurfer.Target tilt=disableTilt?null:AimAtSurfer.tiltTarget(elevation,pointing,pan.rangeM(),tiltCpr);
                        int direction=pointing.panSign()*(fix.direction()==LiveGpsSource.Direction.CLOCKWISE?1:-1);
                        targets=new LiveTracking.Targets(published.packet().sequence,fix.revision(),
                            pan.count(),tilt==null?null:tilt.count(),direction,surferRange);
                        log.event("live_gps_consumed","packet",published.packet().sequence,
                            "positionRevision",fix.revision(),"latitude",published.target().lat(),
                            "longitude",published.target().lon(),"direction",fix.direction().name(),"ageMs",age,
                            "panLeadM",fix.panLeadM(),"panTargetLatitude",fix.panTarget().lat(),
                            "panTargetLongitude",fix.panTarget().lon());
                        log.event("live_target","packet",published.packet().sequence,"positionRevision",fix.revision(),
                            "direction",fix.direction().name(),"panCount",pan.count(),"tiltCount",tilt==null?null:tilt.count(),
                            "bearingDeg",pan.angleDeg(),"elevationDeg",tilt==null?null:tilt.angleDeg(),"rangeM",pan.rangeM(),
                            "offsetM",published.offsetM(),"panLeadM",fix.panLeadM());
                    } catch(IllegalArgumentException failure) {
                        log.event("live_target_unusable","packet",published.packet().sequence,"reason",failure.getMessage());
                    }
                }
                long priorReply=controller.lastPanStartReply();
                boolean inRange=usable && rangeGate.allows(fix);
                speedReport.report(GoTo.now(),log);
                boolean recovering=recovery.ownsMount();
                recovery.track(controller,speedReport,fix,inRange?targets:null,holdForRange);
                if(recovering!=recovery.ownsMount()) updateResult(recovery.ownsMount()
                    ?"Position Recovery · aiming at surfer":"Live Tracking · Position Recovery complete");
                long reply=controller.lastPanStartReply();
                if(reply!=priorReply && selectedGpsSource!=null && selectedGpsSource.recordFirstReply(workerPlayback,reply)) {
                    long applied=workerPlayback.pressedAt();
                    Object[] timing={"playback",workerPlayback.number(),"pressMs",applied,"replyMs",reply,"elapsedMsToReply",reply-applied};
                    queueGpsPadEvent("gps_simulator_first_pan_start_reply",selectedGpsSource,timing);
                }
                GoTo.PanSample sample=recovery.latestSample(controller.lastPanSample());
                if(sample!=null&&(report.cameraHeading==null||sample.timeMs()!=report.cameraHeading.sampledAt())) {
                    double bearing=GoTo.panHeading(sample.count(),pointing,panCpr);
                    report.cameraHeading=new LiveTrackingKml.CameraHeading(bearing,sample.count(),sample.timeMs());
                    framingReport.sample(bearing,sample.timeMs());
                }
                MapPan previousPan=mapPan;
                LiveTrackingKml.CameraHeading heading=report.cameraHeading!=null?report.cameraHeading:previousPan.heading();
                String panState=recovery.ownsMount()?"Position Recovery":controller.panState();
                if(previousPan.heading()!=heading || !previousPan.state().equals(panState))
                    mapPan=new MapPan(heading,panState);
                if(liveActive()) Thread.sleep(LiveTracking.POLL_MS);
            }
        } catch(InterruptedException failure) {
            Thread.currentThread().interrupt();
            reason="Worker interrupted";
        } catch(IOException|RuntimeException failure) {
            reason=failure.getMessage();
            log.event("live_tracking_issue","reason",reason);
        } finally {
            if(framing!=null) framing.endTakeoff(liveStopRequested<0?GoTo.now():liveStopRequested);
            if(mount!=null&&(readyToTrack||liveStopRequested>=0)) {
                log.event("live_stop_requested","pressMs",liveStopRequested<0?null:liveStopRequested,"reason",reason);
                if(liveStopRequested<0) {
                    liveStopRequested=GoTo.now();
                    main.post(this::publish);
                }
                MountConnection active=lastMovingMount!=null?lastMovingMount:gtiConnection;
                GoTo stopper=active==null?mount:shutdownClient(active,log);
                while(!destroyed && !liveStopConfirmed) {
                    try {
                        liveStopConfirmed=LiveTracking.awaitFullStop(stopper,()->!destroyed);
                    } catch(InterruptedException interrupted) {
                        log.event("live_stop_unconfirmed","reason","Stop check interrupted");
                    }
                }
                if(liveStopConfirmed) lastMovingMount=null;
                stop=liveStopConfirmed?"Both motors stopped":"Full stop unconfirmed";
                main.post(this::publish);
                log.event("live_full_stop_result","confirmed",liveStopConfirmed,"elapsedMs",GoTo.now()-liveStopRequested);
                mapPan=new MapPan(mapPan.heading(),stop);
            }
        }
        Long firstStart=log.firstStartMs==null?null:log.firstStartMs-press;
        log.event("live_tracking_result","outcome",reason,"stop",stop,"durationMs",GoTo.now()-press,
            "buttonToFirstStartReplyMs",firstStart);
        String result=withFirstStart("Live Tracking · "+reason+"\n"+stop,firstStart);
        if(framing==null||!framing.sawTakeoff()) return result;
        log.event("live_takeoff_framing","shotWidthM",framing.shotWidthM,"takeoffMs",framing.takeoffMs(),
            "observedMs",framing.observedMs(),"estimatedOutsideMs",framing.observedMs()==0?null:framing.outsideMs());
        return result+"\n"+framing.summary();
    }

    void launchAim(String[] values) {
        if(!ready()) return;
        String block=targetSetupBlock(values);
        if(!block.isEmpty()) { resultText=block; publish(); return; }
        long press=GoTo.now();
        Instant pressedAt=Instant.now();
        begin("Aim at Surfer HS in progress");
        worker.execute(()->runAim(values,press,pressedAt));
    }

    private void runAim(String[] values,long press,Instant pressedAt) {
        AimAtSurfer.Attempt aim=new AimAtSurfer.Attempt(press,this::updateResult);
        String id=UUID.randomUUID().toString().substring(0,12);
        String name="FM-"+id+".jsonl";
        Trace log;
        try {
            log=aim.time(AimAtSurfer.Stage.LOG,()->new Trace(this,name,id));
        } catch(IOException|RuntimeException failure) {
            aim.fail("Aim blocked",failure);
            KmlPublication kml=publishAimKml(values,id,pressedAt,null,aim,null);
            finish(aim.summary()+aim.timing(GoTo.now()-press)+"\nAttempt "+id+kml.status());
            return;
        }

        aim.log=(event,fields)->log.axisEvent(1,event,GoTo.now(),fields);
        AimAtSurfer.Attempt tilt=new AimAtSurfer.Attempt(press,AimAtSurfer.Axis.TILT,this::updateResult);
        tilt.log=(event,fields)->log.axisEvent(2,event,GoTo.now(),fields);
        aim.tilt=tilt;
        prefs.edit().putString("lastLog",name).apply();
        log.event("run_start","button","Aim at Surfer HS","sequence","AIM-NEXT","pressMs",press,"workerStartedMs",aim.worker,
            "workerDelayMs",aim.worker-press,"wallTimeMs",System.currentTimeMillis(),"build",BuildConfig.VERSION_NAME,
            "logOpenMs",aim.elapsed.get(AimAtSurfer.Stage.LOG),"settings",new JSONArray(Arrays.asList(values)));
        LoRaTelemetry selectedFix=null;
        try {
            apply(values);
            GpsSnapshot snapshot=aim.time(AimAtSurfer.Stage.GPS,()->usableGps(press,log));
            selectedFix=snapshot.fix();
            aim.packet=selectedFix.sequence;
            aim.ageAtSelection=snapshot.ageMs();
            aim.fixReceived=snapshot.receivedAt();
            MountConnection connected=aim.time(AimAtSurfer.Stage.DRIVER,this::connectedMount);
            int cpr=connected.setup().panCpr();
            aim.panCpr=cpr;
            GoTo.Point fix=new GoTo.Point(selectedFix.lat,selectedFix.lon,Double.NaN);
            int tiltCpr=connected.setup().tiltCpr();
            aim.time(AimAtSurfer.Stage.TARGET,()->{
                aim.reference=reference();
                aim.target=AimAtSurfer.target(fix,aim.reference,cpr);
                return null;
            });
            if(camera!=null && motionAllowed()) camera.zoomOnce("Aim at Surfer HS",press,aim.target.rangeM());
            if(tiltDisabled(values)) tilt.skip("Tilt disabled");
            else prepareTiltTarget(tilt, values, aim, connected.setup());
            log.axisEvent(1,"aim_target",GoTo.now(),"panCount",aim.target.count(),"bearing",aim.target.angleDeg(),
                "rangeM",aim.target.rangeM(),"panCpr",cpr,"panFirmware",connected.setup().panFirmware());
            updateResult(String.format(Locale.US,"Aim at Surfer HS · GPS #%d · Range %.2f m",aim.packet,aim.target.rangeM()));
            GoTo.PanTiming timing=aim.time(AimAtSurfer.Stage.TIMING,connected::requireHsTiming);
            GoTo mount=new GoTo(connected.link()::udp,connected.endpoint(),aim::mountEvent,true);
            AimAtSurfer.run(aim,mount,timing,cpr,tiltCpr,this::motionAllowed);
        } catch(IOException|RuntimeException failure) {
            aim.fail("Aim blocked",failure);
        }

        if(tilt.phaseStarted==null&&tilt.issue==null)
            tilt.skip(aim.issue==null?"Pan did not reach tilt dispatch":aim.issue);
        tilt.event("aim_tilt_result","outcome",tilt.outcome,"issue",tilt.issue,
            "targetCount",tilt.target==null?null:tilt.target.count(),"baseline",tilt.baseline,
            "mode",tilt.gotoMode,"direction",tilt.direction,"dispatchMs",tilt.phaseStarted,
            "finishedMs",tilt.phaseFinished,"dispatchDurationMs",AimAtSurfer.Attempt.since(tilt.phaseFinished,tilt.phaseStarted),
            "startSentMs",tilt.startSent,"startAckMs",tilt.startAck,
            "buttonToTiltStartReplyMs",AimAtSurfer.Attempt.since(tilt.startAck,press),
            "panStopAckToTiltStartReplyMs",AimAtSurfer.Attempt.since(tilt.startAck,aim.stopAck),
            "finalPosition",tilt.startSent==null?null:"Unconfirmed");
        log.event("aim_result","outcome",aim.outcome,"issue",aim.issue,"startSentMs",aim.startSent,
            "startAckMs",aim.startAck,"buttonToFirstStartReplyMs",AimAtSurfer.Attempt.since(aim.firstStartReply(),press),
            "firstMotionMs",aim.firstMotion,"crossingMs",aim.crossing,"crossingCount",aim.crossing==null?null:aim.lastSampleCount,
            "stopDecisionMs",aim.stopDecision,"stopSentMs",aim.stopSent,"stopAckMs",aim.stopAck,"stoppedMs",aim.stopped,
            "encoderPolls",aim.encoderPolls,"stopStatusPolls",aim.statusPolls,"finalCount",aim.finalCount,
            "errorCounts",aim.errorCounts,"coastCounts",aim.coastCounts,"finalGapM",aim.finalGapM,
            "tiltOutcome",tilt.outcome,"tiltIssue",tilt.issue,"tiltStartAckMs",tilt.startAck,
            "display",aim.summary()+aim.timing(null));
        aim.log=null;
        long publishStart=GoTo.now();
        boolean logFinalized=false;
        try {
            log.close();
            logFinalized=true;
            if(log.download!=null&&log.downloadError==null)
                aim.elapsed.put(AimAtSurfer.Stage.PUBLISH,GoTo.now()-publishStart);
        } catch(IOException|RuntimeException failure) {
            aim.addIssue("Log finalization",failure);
        }
        KmlPublication kml=publishAimKml(values,id,pressedAt,selectedFix,aim,log);
        if(logFinalized) {
            try {
                log.appendAimPublication(aim.elapsed.get(AimAtSurfer.Stage.PUBLISH),GoTo.now()-press,kml);
            } catch(IOException|RuntimeException|JSONException failure) {
                aim.addIssue("Log publication details",failure);
            }
        }
        finish(aim.summary()+aim.timing(GoTo.now()-press)+"\nAttempt "+id+" · "+log.location()
            +log.downloadWarning()+kml.status());
    }

    private static void prepareTiltTarget(AimAtSurfer.Attempt tilt, String[] values, AimAtSurfer.Attempt aim,
                                          GoTo.MountSetup setup) {
        tilt.fixReceived=aim.fixReceived;
        tilt.packet=aim.packet;
        try {
            tilt.time(AimAtSurfer.Stage.TARGET,()->{
                tilt.targetElevationM=number(values,11);
                tilt.target=AimAtSurfer.tiltTarget(tilt.targetElevationM,aim.reference,aim.target.rangeM(),setup.tiltCpr());
                return null;
            });
            tilt.event("aim_tilt_target","tiltCount",tilt.target.count(),"elevationDeg",tilt.target.angleDeg(),
                "targetElevationM",tilt.targetElevationM,"rangeM",tilt.target.rangeM(),
                "tiltCpr",setup.tiltCpr(),"tiltFirmware",setup.tiltFirmware(),"packet",tilt.packet);
        } catch(IOException|RuntimeException failure) {
            tilt.fail("Blocked before Start",failure);
        }
    }

    private void launch(String action,Uri file,String[] values,boolean hs) {
        if(!ready()) return;
        long press=GoTo.now();
        hsCancelled=false;
        if(file!=null&&!hs) {
            replayReports.clear();
            replayMotionText=REPLAY_MOTION_PENDING;
            replayDurationMs=null;
            replayFirstStartMs=null;
        }
        begin(action+" in progress");
        worker.execute(()->{
            apply(values);
            String id=UUID.randomUUID().toString().substring(0,12);
            String name="FM-"+id+".jsonl";
            String status;
            Trace trace=null;
            List<HsRow> hsRows=hs?new ArrayList<>():null;
            Double gapWarningM=null;
            try(Trace log=new Trace(this,name,id)) {
                trace=log;
                prefs.edit().putString("lastLog",name).apply();
                log.event("run_start","button",action,"pressMs",press,"wallTimeMs",System.currentTimeMillis(),
                    "workerDelayMs",GoTo.now()-press,"build",BuildConfig.VERSION_NAME,"settings",new JSONArray(Arrays.asList(values)));
                List<ReplayKml.Viewpoint> reportPoints=file==null?null:new ArrayList<>();
                try {
                    if(hs) {
                        gapWarningM=hsGapWarningM(values);
                        status=replayHighSpeed(file,gapWarningM,log,reportPoints,hsRows);
                    } else if(file!=null) status=replay(file,log,reportPoints);
                    else if(action.equals("Go to landmark")) {
                        MountConnection mount=connectedMount();
                        GoTo.Reference ref=reference();
                        GoTo.Point landmark=point(LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,
                            LandmarkCalibration.LANDMARK_HEIGHT);
                        status=mount.client(log).goToPosition(mount.setup(),landmark,ref,this::motionAllowed,
                            press,tiltDisabled(settings)).report();
                    }
                    else if(action.equals("GoToMe")) status=goToMe(press,log);
                    else status=goHome(press,log);
                } catch(Exception e) {
                    status="Blocked or failed: "+e.getMessage();
                    log.event("failure","reason",e.toString());
                }
                Long firstStart=log.firstStartMs==null?null:log.firstStartMs-press;
                status=withFirstStart(status,firstStart);
                if(reportPoints!=null) status+=publishReplayKml(log,status,reportPoints,hs);
                status+="\nAttempt "+id+" · "+log.location();
                log.event("run_result","display",status,"totalMs",GoTo.now()-press,"buttonToFirstStartReplyMs",
                    firstStart==null?JSONObject.NULL:firstStart);
            } catch(Exception e) {
                Long received=trace==null||trace.firstStartMs==null?null:trace.firstStartMs-press;
                status=withFirstStart("Log unavailable: "+e.getMessage(),received);
            }
            Long firstStart=trace==null||trace.firstStartMs==null?null:trace.firstStartMs-press;
            String display=status+(trace==null?"":trace.downloadWarning());
            if(hs) {
                HsReport report=new HsReport(display,Collections.unmodifiableList(hsRows),gapWarningM);
                main.post(()->hsReport=report);
            } else if(file!=null) main.post(()->replayFirstStartMs=firstStart);
            finish(display);
        });
    }
    private static String withFirstStart(String status,Long elapsed) {
        int firstLine=status.indexOf('\n');
        String timing="\nButton to first successful Start reply · "+elapsedLabel(elapsed);
        if(firstLine<0) return status+timing;
        return status.substring(0,firstLine)+timing+status.substring(firstLine);
    }

    private GpsSnapshot usableGps(long press,Trace log) throws IOException {
        GpsPadSimulator source=gpsPad;
        if(selectGpsSource(source)) readGps(source,source==null?null:this::processIdleSimulatorGps,null);
        LoRaTelemetry fix=latest;
        if(fix==null) throw new IOException("No valid GPS fix");
        long fixReceived=received;
        long age=GoTo.now()-fixReceived;
        if(age>number(3)) {
            if(log!=null) log.event("gps_stale","sequence",fix.sequence,"receivedMs",fixReceived,"ageMs",age);
            throw new IOException("GPS fix is stale ("+age+" ms)");
        }
        if(log!=null) {
            log.fixReceived=fixReceived;
            log.event("gps_selected","packet",new JSONObject(fix.fields()),"gpsSource",source==null?"LoRa":"Simulator",
                "receivedMs",fixReceived,"ageMs",age,
                "ageAtPressMs",press>=fixReceived?press-fixReceived:JSONObject.NULL);
        }
        return new GpsSnapshot(fix,fixReceived,age);
    }

    private String goToMe(long press,Trace log) throws Exception {
        String block=targetSetupBlock(settings);
        if(!block.isEmpty()) throw new IOException(block);
        MountConnection connected=connectedMount();
        GoTo.Reference reference=reference();
        GpsSnapshot snapshot=usableGps(press,log);
        LoRaTelemetry fix=snapshot.fix();
        GoTo.Point surfer=new GoTo.Point(fix.lat,fix.lon,number(11));
        save(surfer,fix,log.id,log);
        if(camera!=null && motionAllowed()) camera.zoomOnce("GoToMe",press,
            Geo.distance(reference.pivot().lat(),reference.pivot().lon(),surfer.lat(),surfer.lon()));
        return connected.client(log).goToPosition(connected.setup(),surfer,reference,
            ()->motionAllowed() && GoTo.now()-snapshot.receivedAt()<=number(3),press,tiltDisabled(settings)).report()
            +"\nGPS #"+fix.sequence+" · "+snapshot.ageMs()+" ms at selection";
    }

    private String goHome(long press,Trace log) throws Exception {
        MountConnection connected=connectedMount();
        GoTo.Reference reference=reference();
        Saved saved=loadSaved();
        if(saved==null) throw new IOException("No saved start position");
        log.event("saved_target","sourceAttempt",saved.attempt,"sequence",saved.sequence,
            "captureAgeMs",System.currentTimeMillis()-saved.captured);
        return connected.client(log).goToPosition(connected.setup(),saved.point,reference,this::motionAllowed,press,tiltDisabled(settings)).report()
            +"\nSaved GPS #"+saved.sequence+" · source "+saved.attempt;
    }

    private String replay(Uri uri,Trace log,List<ReplayKml.Viewpoint> reportPoints) throws Exception {
        List<Viewpoint> points=readFile(uri);
        List<GoTo.Point> targets=new ArrayList<>(points.size());
        for(Viewpoint vp:points) targets.add(vp.point);
        log.event("replay_file","uri",uri.toString(),"viewpoints",points.size());
        updateResult("Viewpoints loaded: "+points.size());
        DateTimeFormatter callClock=DateTimeFormatter.ofPattern("HH:mm:ss.SSS",Locale.US)
            .withZone(ZoneId.systemDefault());
        ReplayStart start=lineUpFirstViewpoint(points.get(0),log);
        GoTo.Reference ref=start.reference();
        long origin=start.measuredStartMs();
        long wallOrigin=System.currentTimeMillis()-(GoTo.now()-origin);
        log.event("replay_measured_start","startMs",origin,"wallTimeMs",wallOrigin);
        long previousResult=origin;
        Long previousCall=null;
        int attempted=0,acknowledged=0,blocked=0,stopsConfirmed=0,stopFailures=0;
        StringJoiner outcomes=new StringJoiner("\n\n");
        for(Viewpoint vp:points) {
            if(!motionAllowed()) throw new IOException("Replay closed");
            long rowStarted=GoTo.now();
            int index=attempted+1;
            log.attempt=log.id+"-"+index;
            String dispatchReport=null;
            GoTo client=null;
            long waitFrom=previousResult;
            String stopMotorState=vp.stopMotor?"Not sent":"Off";
            Long stopMotorMs=null;
            if(vp.stopMotor) {
                Long stopStarted=null;
                try {
                    client=connectedMount().client(log);
                    stopStarted=GoTo.now();
                    waitFrom=client.stopBothMotors();
                    stopMotorState="Acknowledged";
                    stopMotorMs=waitFrom-stopStarted;
                } catch(IOException|RuntimeException e) {
                    if(stopStarted!=null) {
                        stopMotorState="Failed";
                        stopMotorMs=GoTo.now()-stopStarted;
                    }
                    dispatchReport="Blocked before Start · Stop both motors failed · "+
                        Objects.toString(e.getMessage(),e.getClass().getSimpleName());
                }
                log.event("replay_stop_motor","row",vp.row,"result",stopMotorState,"durationMs",stopMotorMs,
                    "reason",dispatchReport);
            }

            StopCheck stop=null;
            if(dispatchReport==null && vp.waitForStop) {
                updateResult("Replay "+index+" / "+points.size()+" · Waiting for both motors to stop before GoTo");
                try {
                    if(client==null) client=connectedMount().client(log);
                    stop=checkReplayStop(client,log,"beforeGoTo");
                    if(stop.stopped()) {
                        stopsConfirmed++;
                        waitFrom=stop.completedAtMs();
                    } else {
                        stopFailures++;
                        dispatchReport="Blocked before Start · "+stop.report();
                    }
                } catch(IOException|RuntimeException e) {
                    stopFailures++;
                    dispatchReport="Blocked before Start · Could not check motor stop · "+
                        Objects.toString(e.getMessage(),e.getClass().getSimpleName());
                }
            }

            Long due=null,begin=null,waited=null;
            if(dispatchReport==null) {
                due=waitFrom+vp.delayMs;
                waitUntil(due);
                if(!motionAllowed()) throw new IOException("Replay closed");
                begin=GoTo.now();
                waited=begin-waitFrom;
            }
            attempted++;
            log.event("viewpoint","row",vp.row,"delayMs",vp.delayMs,"waitFromMs",begin==null?null:waitFrom,
                "waitedMs",waited,"scheduledMs",due,"dispatchMs",begin,"lagMs",begin==null?null:begin-due,
                "waitForStop",vp.waitForStop,"stopMotor",vp.stopMotor,
                "latitude",vp.point.lat(),"longitude",vp.point.lon(),"elevation",vp.point.elevation());
            updateResult("Replay "+index+" / "+points.size());

            Long callMs=null,requiredStartsAcknowledgedAtMs=null;
            if(dispatchReport==null) {
                try {
                    MountConnection connected=connectedMount();
                    if(client==null) client=connected.client(log);
                    callMs=GoTo.now();
                    GoTo.PositionResult position=client.goToPosition(connected.setup(),vp.point,ref,this::motionAllowed,begin,tiltDisabled(settings));
                    dispatchReport=position.report();
                    requiredStartsAcknowledgedAtMs=position.requiredStartsAcknowledgedAtMs();
                } catch(Exception e) {
                    dispatchReport="Blocked before Start · "+Objects.toString(e.getMessage(),e.getClass().getSimpleName());
                }
            }
            boolean startAcknowledged=requiredStartsAcknowledgedAtMs!=null;
            if(startAcknowledged) acknowledged++;
            else if(dispatchReport.startsWith("Blocked before Start")) blocked++;
            previousResult=GoTo.now();
            Long callWallTimeMs=null,sinceReplayStartMs=null,sincePreviousCallMs=null;
            String callTiming="GoToPosition call was not made";
            String callTime="—";
            if(callMs!=null) {
                sinceReplayStartMs=callMs-origin;
                callWallTimeMs=wallOrigin+sinceReplayStartMs;
                sincePreviousCallMs=previousCall==null?null:callMs-previousCall;
                previousCall=callMs;
                callTime=callClock.format(Instant.ofEpochMilli(callWallTimeMs));
                callTiming="GoToPosition "+callTime+
                    " · +"+sinceReplayStartMs+" ms from replay start · Since previous call "+
                    (sincePreviousCallMs==null?"—":sincePreviousCallMs+" ms");
            }
            Long callToRequiredStartsMs=startAcknowledged?requiredStartsAcknowledgedAtMs-callMs:null;
            Long stopCheckWaitMs=stop==null?null:stop.elapsedMs();
            Long rowToBothStoppedMs=stop!=null&&stop.stopped()?stop.completedAtMs()-rowStarted:null;
            String stopMotorReport=stopMotorMs==null?stopMotorState:stopMotorState+" · "+stopMotorMs+" ms";
            String stopCheckReport=vp.waitForStop?"Not run":"Off";
            if(stop!=null) stopCheckReport=stop.stopped()?stop.report():"Failed after "+stop.elapsedMs()+" ms";
            String rowReport=String.format(Locale.US,
                "Viewpoint %d / %d · CSV row %d\n%s\nStop motor · %s\nPre-GoTo stop check · %s"+
                "\nCSV delay %d ms · Actual wait %s\n%s",
                index,points.size(),vp.row,callTiming,stopMotorReport,stopCheckReport,vp.delayMs,
                waited==null?"—":waited+" ms",dispatchReport);
            String outcome=replayOutcomeLine(index,dispatchReport);
            if(vp.stopMotor) outcome+="\nStop motor · "+stopMotorReport;
            if(vp.waitForStop) outcome+="\nPre-GoTo stop check · "+stopCheckReport;
            outcomes.add(outcome+"\nCSV row "+vp.row+" · "+callTiming);
            log.event("viewpoint_result","row",vp.row,"callMs",callMs,"callWallTimeMs",callWallTimeMs,
                "sinceReplayStartMs",sinceReplayStartMs,"sincePreviousCallMs",sincePreviousCallMs,
                "stopMotorResult",stopMotorState,"stopMotorMs",stopMotorMs,
                "callToBothStartsMs",tiltDisabled(settings)?null:callToRequiredStartsMs,
                "callToRequiredStartsMs",callToRequiredStartsMs,"stopCheckWaitMs",stopCheckWaitMs,"rowToBothStoppedMs",rowToBothStoppedMs,
                "outcome",outcome,"display",rowReport);
            reportPoints.add(new ReplayKml.Viewpoint(index,vp.row,vp.point,startAcknowledged,rowReport));
            reportReplayRow(new ReplayRowReport(index,callTime,sincePreviousCallMs,stopMotorReport,vp.delayMs,waited,callToRequiredStartsMs,
                stopCheckWaitMs,rowToBothStoppedMs,rowReport));
        }
        log.attempt=null;
        int startIssues=attempted-acknowledged-blocked;
        long duration=previousResult-origin;
        double pathLength=successfulReplayPathLength(reportPoints);
        Double averageSpeedKmh=averageReplaySpeedKmh(pathLength,duration);
        String motionSummary=String.format(Locale.US,"Total distance displaced · %.2f m across successful GoTo targets",pathLength)
            +"\nAverage speed · "+(averageSpeedKmh==null?"—":String.format(Locale.US,"%.2f km/h",averageSpeedKmh));
        main.post(()->{
            replayDurationMs=duration;
            replayMotionText=motionSummary;
        });
        Geo.FarthestPair farthest=Geo.farthestPair(targets);
        String spacing=farthest==null?"":String.format(Locale.US,
            "\nFarthest viewpoints · %.2f m between viewpoints %d and %d",
            farthest.metres(),farthest.firstIndex()+1,farthest.secondIndex()+1);
        log.event("replay_summary","attempted",attempted,"completed",acknowledged,
            "blockedBeforeStart",blocked,"startIssues",startIssues,"stopsConfirmed",stopsConfirmed,
            "stopCheckFailures",stopFailures,"remaining",points.size()-attempted,
            "durationMs",duration,"successfulTargetPathM",pathLength,"averageSpeedKmh",averageSpeedKmh,
            "averageSpeedMps",averageSpeedKmh==null?null:averageSpeedKmh/3.6,
            "farthestDistanceM",farthest==null?null:farthest.metres(),
            "farthestViewpointA",farthest==null?null:farthest.firstIndex()+1,
            "farthestViewpointB",farthest==null?null:farthest.secondIndex()+1);
        String stopSummary=stopsConfirmed+stopFailures==0?"":"\nPre-GoTo stops confirmed "+stopsConfirmed+" · Stop check failures "+stopFailures;
        return "Replay complete · "+attempted+" of "+points.size()+" viewpoints attempted · "+duration+" ms"+
            "\nStart acknowledged "+acknowledged+" · Blocked before Start "+blocked+" · Start issues "+startIssues+
            stopSummary+"\n"+motionSummary+spacing+"\n\n"+outcomes;
    }

    private String replayHighSpeed(Uri uri,double gapWarningM,Trace log,List<ReplayKml.Viewpoint> reportPoints,
                                   List<HsRow> rows) throws IOException {
        List<Viewpoint> views=readFile(uri);
        log.event("hs_replay_file","uri",uri.toString(),"viewpoints",views.size(),
            "timing","cumulative CSV delay_ms","csvStopFlagsApplied",false,"distanceGapLimitM",gapWarningM);
        MountConnection connected=connectedMount();
        GoTo.Reference ref=reference();
        List<HighSpeedReplay.TimedPoint> targets=new ArrayList<>(views.size());
        for(Viewpoint view:views) targets.add(new HighSpeedReplay.TimedPoint(view.point(),view.delayMs()));
        HighSpeedReplay.Plan plan=HighSpeedReplay.plan(targets,ref,connected.setup().panCpr());
        HighSpeedReplay.Result result=null;
        String failure=null;
        try {
            logHsPlan(plan,views,log);
            GoTo client=connected.client(log);
            GoTo.PanTiming timing=connected.requireHsTiming();
            int period=client.highSpeedPanPeriod(timing,plan.countsPerSecond());
            HighSpeedReplay.SpeedUp[] speedUps=new HighSpeedReplay.SpeedUp[views.size()];
            for(int i=0;i<views.size();i++) speedUps[i]=views.get(i).speedUp();
            lineUpFirstViewpoint(views.get(0),log);
            if(!motionAllowed()) throw new IOException("HS replay closed");
            updateResult("Starting HS pan");
            main.post(()->{ hsCanCancel=true; publish(); });
            result=HighSpeedReplay.goToPositionHS(client,plan,timing,period,speedUps,
                ()->motionAllowed()&&!hsCancelled,this::readGps,this::showHsProgress,log);
        } catch(IOException|RuntimeException e) {
            failure=Objects.toString(e.getMessage(),e.getClass().getSimpleName());
        } finally {
            main.post(()->{ hsCanCancel=false; publish(); });
        }
        if(result==null) {
            result=new HighSpeedReplay.Result(views.size());
            result.reason=failure;
        }
        String report=hsReportText(plan,views,result,reportPoints,rows,gapWarningM,log);
        if(result.measuredSpeedSegments>0)
            report+="\nHS speed measurements logged · "+result.measuredSpeedSegments;
        return report;
    }

    private void showHsProgress(HighSpeedReplay.Progress progress) {
        String lead=progress.lead()>0?"Pan ahead":progress.lead()<0?"Pan behind":"Pan on target";
        updateResult("HS replay · "+progress.observed()+" of "+progress.total()+" checkpoints observed"+
            "\nSimulated surfer · Viewpoint "+progress.simulatedRow()+" · "+lead+
            "\nElapsed "+elapsedLabel(progress.elapsedMs())+" · Next checkpoint due "+elapsedLabel(progress.nextDueMs()));
    }

    private static void logHsPlan(HighSpeedReplay.Plan plan,List<Viewpoint> views,Trace log) {
        log.event("hs_replay_plan","paceKmh",plan.targetPaceKmh(),"pathM",plan.last().distanceM(),
            "durationMs",plan.last().dueMs(),"panDirection",plan.direction(),
            "requestedCountsPerSecond",plan.checkpoints().get(0).requiredCountsPerSecond(),
            "fixedCountsPerSecond",plan.countsPerSecond(),"speedCeilingApplied",plan.ceilingApplied());
        for(int i=0;i<views.size();i++) {
            HighSpeedReplay.Checkpoint point=plan.checkpoints().get(i);
            log.event("hs_viewpoint_plan","viewpoint",i+1,"row",views.get(i).row(),"rangeM",point.rangeM(),
                "distanceM",point.distanceM(),"delayMs",views.get(i).delayMs(),"dueMs",point.dueMs(),
                "targetPaceKmh",point.targetPaceKmh(),"targetCount",point.count(),
                "requiredCountsPerSecond",point.requiredCountsPerSecond(),"matchedPaceKmh",point.matchedPaceKmh(plan.countsPerSecond()),
                "speedUp",views.get(i).speedUp().requested(),
                "speedUpMultiplier",views.get(i).speedUp().matchCheckpoint()?null:views.get(i).speedUp().multiplier(),
                "latitude",point.point().lat(),"longitude",point.point().lon(),"elevation",point.point().elevation());
        }
    }

    private static String hsReportText(HighSpeedReplay.Plan plan,List<Viewpoint> views,HighSpeedReplay.Result run,
                                       List<ReplayKml.Viewpoint> reportPoints,List<HsRow> rows,double gapWarningM,Trace log) {
        DateTimeFormatter clock=DateTimeFormatter.ofPattern("HH:mm:ss.SSS",Locale.US).withZone(ZoneId.systemDefault());
        int seen=0,shortfallCount=0;
        double nearest=Double.POSITIVE_INFINITY,distance=0;
        Long previous=null;
        String finalTiming="—";
        String gapWarning=hsGapWarningLabel(gapWarningM);
        for(int i=0;i<views.size();i++) {
            HighSpeedReplay.Checkpoint checkpoint=plan.checkpoints().get(i);
            nearest=Math.min(nearest,checkpoint.rangeM());
            HighSpeedReplay.Observation observation=run.observed[i];
            double rate=observation==null?plan.countsPerSecond():observation.rate();
            if(checkpoint.requiredCountsPerSecond()-rate>1e-6) shortfallCount++;
            Long elapsed=observation==null?null:observation.elapsedMs();
            Long gap=elapsed==null||previous==null?null:elapsed-previous;
            long due=checkpoint.dueMs();
            Long timingError=elapsed==null?null:elapsed-due;
            String timing=timingError==null?"—":timingError==0?"On time":
                elapsedLabel(Math.abs(timingError))+(timingError<0?" early":" late");
            if(i==views.size()-1&&run.reachedLast) finalTiming=timing;
            String observed=elapsed==null?"—":clock.format(Instant.ofEpochMilli(observation.wallTimeMs()))+
                "\n+"+elapsedLabel(elapsed);
            boolean seenHere=observation!=null;
            String outcome=seenHere?(i==0?"Lined up":"Observed"):"Unobserved";
            if(seenHere) {
                seen++;
                previous=elapsed;
                distance=checkpoint.distanceM();
            }
            String range=String.format(Locale.US,"%.2f m",checkpoint.rangeM());
            Double distanceGapM=run.distanceGapsM[i];
            boolean distanceGapOverLimit=distanceGapM!=null&&distanceGapM>gapWarningM;
            String distanceGap=distanceGapM==null?"—":String.format(Locale.US,"%.2f m",distanceGapM);
            Double matchedPace=checkpoint.matchedPaceKmh(rate);
            String matched=paceLabel(matchedPace);
            String targetPace=paceLabel(checkpoint.targetPaceKmh());
            String details=String.format(Locale.US,
                "Viewpoint %d · CSV row %d · %s\n%.8f, %.8f · Elevation %.2f m"+
                "\nGap to target at due time · %s%s\nMount range · %s\nTarget pace · %s\nMatched pace · %s\nCSV delay · %s"+
                 "\nExpected · %s\nObserved · %s\nGap · %s%s\nLead / lag · %s"+
                "\nRequired %.2f counts/s · Commanded %.2f counts/s\nTarget count %d · Observed %s",
                i+1,views.get(i).row(),outcome,checkpoint.point().lat(),checkpoint.point().lon(),checkpoint.point().elevation(),
                distanceGap,distanceGapOverLimit?" · Over "+gapWarning:"",range,targetPace,matched,
                elapsedLabel(views.get(i).delayMs()),elapsedLabel(due),observed,elapsedLabel(gap),
                gap!=null&&gap==0?" · Shared sample":"",timing,checkpoint.requiredCountsPerSecond(),rate,
                checkpoint.count(),observation==null?"—":Integer.toString(observation.count()));
            rows.add(new HsRow(i+1,seenHere,distanceGapOverLimit,
                new String[]{(i+1)+" / "+views.get(i).row(),distanceGap,range,targetPace,matched,
                elapsedLabel(due),observed,elapsedLabel(gap),timing,outcome},details));
            reportPoints.add(new ReplayKml.Viewpoint(i+1,views.get(i).row(),views.get(i).point(),seenHere,details));
            log.event("hs_viewpoint_result","viewpoint",i+1,"row",views.get(i).row(),"expectedMs",due,
                "observedMs",elapsed,"sincePreviousCheckpointMs",gap,"timingErrorMs",timingError,
                "distanceGapM",distanceGapM,"distanceGapLimitM",gapWarningM,
                "distanceGapOverLimit",distanceGapM==null?null:distanceGapOverLimit,
                "observedCount",observation==null?null:observation.count(),"commandedCountsPerSecond",rate,
                "delayMs",views.get(i).delayMs(),"targetPaceKmh",checkpoint.targetPaceKmh(),"matchedPaceKmh",matchedPace,"outcome",outcome);
        }
        Double average=distance>0&&previous!=null?averageReplaySpeedKmh(distance,previous):null;
        Long startReply=run.startAckMs==null?null:run.startAckMs-run.startMs;
        Long settle=run.stoppedMs==null?null:run.stoppedMs-run.stopSentMs;
        Long total=run.stoppedMs==null?null:run.stoppedMs-run.startMs;
        Integer finalError=run.finalCount==null?null:GoTo.delta(run.finalCount,plan.last().count());
        Integer coast=run.finalCount==null||run.lastSampleCount==null?null:
            plan.direction()*GoTo.delta(run.finalCount,run.lastSampleCount);
        log.event("hs_replay_summary","outcome",run.outcome(),"checkpointsObserved",seen,"checkpointsTotal",views.size(),
            "plannedDistanceM",plan.last().distanceM(),"observedDistanceM",distance,"averageSpeedKmh",average,
            "plannedDurationMs",plan.last().dueMs(),"targetPaceKmh",plan.targetPaceKmh(),"distanceGapLimitM",gapWarningM,
            "startToLastObservedMs",previous,"startReplyMs",startReply,"stopToStoppedMs",settle,
            "startToStoppedMs",total,"lastCheckpointTiming",finalTiming,"finalErrorCounts",finalError,"coastCounts",coast,
            "speedCeilingApplied",plan.ceilingApplied(),"viewpointsBelowRidePace",shortfallCount);
        String speedWarning="";
        if(shortfallCount>0) {
            String capped=plan.ceilingApplied()?String.format(Locale.US,
                "Capped at %d×. Viewpoint 1 matches %s. ",GoTo.MAX_HS_SIDEREAL,
                paceLabel(plan.checkpoints().get(0).matchedPaceKmh(plan.countsPerSecond()))):"";
            speedWarning=String.format(Locale.US,"\n%s%sBelow the CSV target pace at %d of %d viewpoints.",
                HS_SPEED_SHORTFALL,capped,shortfallCount,views.size());
        }
        String stopTime=settle==null?"Full stop unconfirmed":elapsedLabel(settle)+" to full stop";
        return String.format(Locale.US,
            "%s%s\n%s · %d of %d checkpoints observed\n%s · Nearest range %.2f m"+
            "\nRoute · %.2f m planned · %.2f m observed\nPlanned duration · %s\nTime to last observed checkpoint · %s"+
            "\nGap warning · Over %s"+
            "\nMeasured HS Start to reply · %s\nStop · %s · %s\nTotal replay time · %s"+
            "\nLast viewpoint · %s · Final error %s · Coast %s",
            run.outcome(),speedWarning,run.reachedLast?"Final checkpoint observed":"Incomplete pass",seen,views.size(),
            hsPaceLabel(plan.targetPaceKmh(),average),nearest,plan.last().distanceM(),distance,
            elapsedLabel(plan.last().dueMs()),elapsedLabel(previous),gapWarning,
            elapsedLabel(startReply),run.stopReply,run.stopSentMs==null?"—":stopTime,elapsedLabel(total),
            finalTiming,countsLabel(finalError),countsLabel(coast));
    }

    static double hsGapWarningM(String[] values) {
        try {
            double metres=Double.parseDouble(values[HS_GAP_WARNING]);
            if(Double.isFinite(metres)&&metres>=0) return metres;
        } catch(NumberFormatException ignored) {}
        throw new IllegalArgumentException(KEYS[HS_GAP_WARNING]+" must be a non-negative number");
    }

    static String hsGapWarningLabel(double metres) {
        return BigDecimal.valueOf(metres).stripTrailingZeros().toPlainString()+" m";
    }

    static String hsPaceLabel(double target,Double observed) {
        String measured=observed==null?"—":String.format(Locale.US,"%.2f",observed);
        return String.format(Locale.US,"Pace [target, observed] · [%.2f, %s] km/h",target,measured);
    }

    private static String paceLabel(Double value) {
        return value==null?"—":String.format(Locale.US,"%.2f km/h",value);
    }
    private static String countsLabel(Integer value) { return value==null?"—":value+" counts"; }
    static String elapsedLabel(Long value) { return value==null?"—":value+" ms"; }

    private ReplayStart lineUpFirstViewpoint(Viewpoint first,Trace log) throws IOException {
        updateResult("Lining up viewpoint 1");
        long started=GoTo.now();
        log.attempt=log.id+"-line-up";
        log.event("replay_line_up_start","row",first.row,"latitude",first.point.lat(),
            "longitude",first.point.lon(),"elevation",first.point.elevation());
        try {
            if(!motionAllowed()) throw new IOException("Replay closed");
            MountConnection connected=connectedMount();
            GoTo.Reference ref=reference();
            GoTo client=connected.client(log);
            long callMs=GoTo.now();
            GoTo.PositionResult position=client.goToPosition(connected.setup(),first.point,ref,this::motionAllowed,callMs,tiltDisabled(settings));
            log.event("replay_line_up_goto","callMs",callMs,
                "bothStartsAcknowledgedAtMs",tiltDisabled(settings)?null:position.requiredStartsAcknowledgedAtMs(),
                "requiredStartsAcknowledgedAtMs",position.requiredStartsAcknowledgedAtMs(),"display",position.report());
            if(position.requiredStartsAcknowledgedAtMs()==null)
                throw new IOException(position.report().split("\nTarget ",2)[0]);

            StopCheck stop=checkReplayStop(client,log,"lineUp");
            if(!stop.stopped()) throw new IOException(stop.report());
            log.event("replay_line_up_result","result","stopped","stoppedAtMs",stop.completedAtMs(),
                "durationMs",stop.completedAtMs()-started);
            return new ReplayStart(ref,stop.completedAtMs());
        } catch(IOException|RuntimeException e) {
            String reason=Objects.toString(e.getMessage(),e.getClass().getSimpleName());
            log.event("replay_line_up_result","result","failed","reason",reason,"durationMs",GoTo.now()-started);
            throw new IOException("Viewpoint 1 line-up failed · "+reason,e);
        } finally {
            log.attempt=null;
        }
    }

    static Double averageReplaySpeedKmh(double distanceMetres,long durationMs) {
        return durationMs>0?distanceMetres*3_600.0/durationMs:null;
    }

    static double successfulReplayPathLength(List<ReplayKml.Viewpoint> points) {
        List<GoTo.Point> successful=new ArrayList<>();
        for(ReplayKml.Viewpoint point:points)
            if(point.succeeded()) successful.add(point.point());
        return Geo.pathLength(successful);
    }

    private record KmlPublication(String path,String failure,long elapsedMs) {
        String status() {
            return failure==null?"\nKML report · "+path:"\nKML report could not be saved · "+failure;
        }
    }

    private KmlPublication publishLiveTrackingKml(String[] values,String id,Instant pressedAt,long press,
                                                  String result,LiveTrackingKml report,Trace log) {
        long start=GoTo.now();
        String filename="FM-"+id+".kml";
        String path=REPORT_DIRECTORY+"/"+filename;
        try {
            GoTo.Point mount=reportPosition(values,MountCoordinates.LATITUDE,MountCoordinates.LONGITUDE,
                LandmarkCalibration.PIVOT_ELEVATION);
            GoTo.Point landmark=reportPosition(values,LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,
                LandmarkCalibration.LANDMARK_HEIGHT);
            String summary="FM "+BuildConfig.VERSION_NAME+" · Attempt "+id+"\n"+result
                +"\nElapsed · "+(start-press)+" ms";
            if(log!=null) summary+="\nJSONL log · "+log.location();
            String details=summary;
            saveKml(filename,out->report.write(out,id,details,pressedAt,press,mount,landmark));
            return new KmlPublication(path,null,GoTo.now()-start);
        } catch(IOException|RuntimeException failure) {
            return new KmlPublication(path,Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()),
                GoTo.now()-start);
        }
    }

    private KmlPublication publishAimKml(String[] values,String id,Instant pressedAt,LoRaTelemetry fix,
                                         AimAtSurfer.Attempt aim,Trace log) {
        long start=GoTo.now();
        String filename="FM-"+id+".kml";
        String path=REPORT_DIRECTORY+"/"+filename;
        try {
            GoTo.Point mount=reportPosition(values,MountCoordinates.LATITUDE,MountCoordinates.LONGITUDE,
                LandmarkCalibration.PIVOT_ELEVATION);
            GoTo.Point landmark=reportPosition(values,LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,
                LandmarkCalibration.LANDMARK_HEIGHT);
            String summary="FM "+BuildConfig.VERSION_NAME+" · Attempt "+id+"\nPress time (UTC) · "+pressedAt
                +"\n"+aim.summary()+aim.timing(start-aim.press).replace("Button to result · ","Button to report ready · ");
            if(log!=null) summary+="\nJSONL log · "+log.location()+log.downloadWarning();
            String details=summary;
            saveKml(filename,out->AimKml.write(out,id,details,mount,landmark,fix,aim));
            return new KmlPublication(path,null,GoTo.now()-start);
        } catch(IOException|RuntimeException failure) {
            return new KmlPublication(path,Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()),
                GoTo.now()-start);
        }
    }

    private String publishReplayKml(Trace log,String status,List<ReplayKml.Viewpoint> points,boolean hs) {
        String filename="FM-"+log.id+".kml";
        String path=REPORT_DIRECTORY+"/"+filename;
        try {
            GoTo.Point mount=reportPosition(settings,MountCoordinates.LATITUDE,MountCoordinates.LONGITUDE,
                LandmarkCalibration.PIVOT_ELEVATION);
            GoTo.Point landmark=reportPosition(settings,LandmarkCalibration.LANDMARK_LAT,LandmarkCalibration.LANDMARK_LON,
                LandmarkCalibration.LANDMARK_HEIGHT);
            String summary="FM "+BuildConfig.VERSION_NAME+"\n"+status.split("\n\n",2)[0]+"\nLog "+log.location();
            saveKml(filename,out->ReplayKml.write(out,log.id,summary,mount,landmark,points,hs));
            log.event("replay_kml_saved","path",path,"placemarks",points.size()+(mount==null?0:1)+(landmark==null?0:1),
                "mountIncluded",mount!=null,"landmarkIncluded",landmark!=null);
            return "\nKML report · "+path;
        } catch(IOException|RuntimeException e) {
            log.event("replay_kml_failed","path",path,"reason",e.toString());
            return "\nKML report could not be saved · "+e.getMessage();
        }
    }

    private interface KmlContent { void write(Writer out) throws IOException; }

    private void saveKml(String filename,KmlContent content) throws IOException {
        saveKml(filename,REPORT_DIRECTORY,content);
    }

    private void saveKml(String filename,String directory,KmlContent content) throws IOException {
        File local=File.createTempFile("FM-report-",".kml",getCacheDir());
        AttemptDownload download=null;
        try {
            try(Writer out=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(local),StandardCharsets.UTF_8))) {
                content.write(out);
            }
            download=AttemptDownload.create(this,filename,directory,Kml.MIME_TYPE);
            download.publish(local);
        } catch(IOException|RuntimeException failure) {
            if(download!=null) download.abandon();
            throw failure;
        } finally {
            local.delete();
        }
    }

    private static GoTo.Point reportPosition(String[] values,int latitude,int longitude,int elevation) {
        double lat,lon;
        try {
            lat=number(values,latitude);
            lon=number(values,longitude);
        } catch(IllegalArgumentException e) {
            return null;
        }
        if(!Geo.valid(lat,lon)) return null;

        double height;
        try { height=number(values,elevation); }
        catch(IllegalArgumentException e) { height=Double.NaN; }
        return new GoTo.Point(lat,lon,height);
    }

    private void waitUntil(long due) {
        while(motionAllowed() && GoTo.now()<due) {
            readGps();
            SystemClock.sleep(Math.min(75,Math.max(0,due-GoTo.now())));
        }
    }

    private StopCheck checkReplayStop(GoTo client,Trace log,String phase) {
        long started=GoTo.now(),deadline=started+REPLAY_STOP_TIMEOUT_MS;
        int polls=0;
        String failure="Timed out waiting for both motors to stop";
        log.event("replay_stop_check_start","phase",phase,"timeoutMs",REPLAY_STOP_TIMEOUT_MS,
            "pollIntervalMs",REPLAY_STOP_POLL_MS);
        try {
            while(motionAllowed() && GoTo.now()<deadline) {
                GoTo.MotionStatus status=client.readMotionStatus();
                log.event("replay_stop_poll","poll",++polls,"panMoving",status.panMoving(),"tiltMoving",status.tiltMoving());
                if(status.stopped()) {
                    failure=null;
                    break;
                }
                waitUntil(Math.min(deadline,GoTo.now()+REPLAY_STOP_POLL_MS));
            }
            if(!motionAllowed()) failure="Replay closed";
        } catch(IOException e) {
            failure=e.getMessage();
        }
        long finishedAt=GoTo.now();
        StopCheck result=new StopCheck(finishedAt-started,finishedAt,failure);
        log.event("replay_stop_result","stopped",result.stopped(),"elapsedWaitMs",result.elapsedMs,
            "polls",polls,"failure",result.failure);
        return result;
    }

    static String replayOutcomeLine(int index,String dispatchReport) {
        String prefix="Viewpoint "+index+" — ";
        if(dispatchReport.startsWith("GoTo sent · pan Start acknowledged"))
            return prefix+"Pan Start acknowledged. Tilt disabled. Arrival unverified.";
        if(dispatchReport.startsWith("GoTo sent"))
            return prefix+"Start acknowledged. Pan and tilt both replied successfully. Arrival unverified.";
        if(dispatchReport.equals("Blocked before Start · Axis 1 is already moving"))
            return prefix+"Blocked before Start. Pan was still moving. FM sent no GoTo for this viewpoint.";
        if(dispatchReport.equals("Blocked before Start · Axis 2 is already moving"))
            return prefix+"Blocked before Start. Tilt was still moving. FM sent no GoTo for this viewpoint.";
        if(dispatchReport.startsWith("Blocked before Start"))
            return prefix+dispatchReport;
        String[] lines=dispatchReport.split("\n",3);
        return prefix+lines[0]+(lines.length>1?" · "+lines[1]:"");
    }

    private List<Viewpoint> readFile(Uri uri) throws IOException {
        ArrayList<Viewpoint> points=new ArrayList<>();
        try(InputStream raw=openReplayCsv(uri)) {

            try(BufferedReader in=new BufferedReader(new InputStreamReader(raw,StandardCharsets.UTF_8))) {
                int row=0;
                String line;
                while((line=in.readLine())!=null) {
                    row++;
                    line=line.trim();
                    if(row==1) line=line.replaceFirst("^\ufeff","");
                    if(line.isEmpty()) continue;
                    if(row==1&&line.startsWith("latitude,longitude")) {
                        String[] header=line.split(",",-1);
                        if(header.length>=4&&header[3].trim().equalsIgnoreCase("elapsed_ms"))
                            throw new IOException("CSV uses elapsed_ms at file row 1. Use delay_ms for the wait before each viewpoint.");
                        if(header.length>=5&&!header[4].trim().equalsIgnoreCase(REPLAY_STOP_COLUMN))
                            throw new IOException("CSV column 5 must be "+REPLAY_STOP_COLUMN+" at file row 1.");
                        if(header.length>=6&&!header[5].trim().equalsIgnoreCase(REPLAY_STOP_MOTOR_COLUMN))
                            throw new IOException("CSV column 6 must be "+REPLAY_STOP_MOTOR_COLUMN+" at file row 1.");
                        if(header.length>7||header.length==7&&!header[6].trim().equalsIgnoreCase(HS_SPEED_UP_COLUMN))
                            throw new IOException("CSV column 7 must be "+HS_SPEED_UP_COLUMN+" at file row 1.");
                        continue;
                    }
                    try {
                        String[] f=line.split(",",-1);
                        if(f.length<2||f.length>7||points.size()>=10000) throw new IllegalArgumentException();
                        double lat=Double.parseDouble(f[0]), lon=Double.parseDouble(f[1]);
                        double elevation=f.length>=3&&!f[2].trim().isEmpty()?Double.parseDouble(f[2]):number(11);
                        long delayMs=f.length>=4&&!f[3].trim().isEmpty()?Long.parseLong(f[3].trim()):0;
                        if(!Geo.valid(lat,lon)||!Double.isFinite(elevation)||delayMs<0||delayMs>3600000)
                            throw new IllegalArgumentException();
                        boolean waitForStop=readReplayFlag(f,4,REPLAY_STOP_COLUMN,row);
                        boolean stopMotor=readReplayFlag(f,5,REPLAY_STOP_MOTOR_COLUMN,row);
                        HighSpeedReplay.SpeedUp speedUp=readSpeedUp(f,row);
                        points.add(new Viewpoint(new GoTo.Point(lat,lon,elevation),delayMs,waitForStop,stopMotor,speedUp,row));
                    } catch(RuntimeException e) { throw new IOException("Invalid viewpoint at file row "+row,e); }
                }
            }
        }
        if(points.isEmpty()) throw new IOException("No viewpoints in file");
        return points;
    }

    private static HighSpeedReplay.SpeedUp readSpeedUp(String[] fields,int row) throws IOException {
        try { return HighSpeedReplay.SpeedUp.parse(fields.length>6?fields[6]:""); }
        catch(IllegalArgumentException e) {
            throw new IOException("Invalid "+HS_SPEED_UP_COLUMN+" at file row "+row+". "+e.getMessage()+".",e);
        }
    }

    private static boolean readReplayFlag(String[] fields,int index,String name,int row) throws IOException {
        String value=index<fields.length?fields[index].trim():"";
        if(value.isEmpty()||value.equals("0")) return false;
        if(value.equals("1")) return true;
        throw new IOException("Invalid "+name+" at file row "+row+". Use 0 or 1.");
    }
    private InputStream openReplayCsv(Uri uri) throws IOException {
        try {
            InputStream input=getContentResolver().openInputStream(uri);
            if(input!=null) return input;
        } catch(FileNotFoundException|SecurityException e) {
            throw new IOException("Cannot open the saved replay CSV. Choose it again in Report.",e);
        }
        throw new IOException("Cannot open the saved replay CSV. Choose it again in Report.");
    }

    private MountConnection connectedMount() throws IOException {
        MountConnection connected=gtiConnection;
        if(connected==null) throw new IOException("Tap Connect GTi before calibrating or aiming");
        InetSocketAddress target=endpoint(4,5);
        if(!connected.endpoint().equals(target))
            throw new IOException("Save the GTi endpoint, then tap Connect GTi");
        try {
            DeviceDiscovery.Link link=deviceLink(settings[4]);
            if(connected.link().equals(link)) return connected;
        } catch(IOException|RuntimeException e) {
            gtiConnection=null;
            throw new IOException("GTi network unavailable. Rejoin its Wi-Fi and tap Connect GTi",e);
        }
        gtiConnection=null;
        throw new IOException("GTi network changed. Tap Connect GTi again");
    }

    private GoTo.Reference reference() {
        if(workerReferenceIssue!=null)
            throw new IllegalArgumentException(LandmarkCalibration.requiredMessage(calibrationError()));
        GoTo.Point pivot=point(MountCoordinates.LATITUDE,MountCoordinates.LONGITUDE,LandmarkCalibration.PIVOT_ELEVATION);
        double bearing=number(12), elevation=number(13);
        int pan=count(14), tilt=count(15);
        double ps=number(16),ts=number(17);
        if(!Geo.valid(pivot.lat(),pivot.lon())||bearing<0||bearing>=360||Math.abs(elevation)>90||
            Math.abs(ps)!=1||Math.abs(ts)!=1)
            throw new IllegalArgumentException("Invalid mount location, calibration or axis signs");
        return new GoTo.Reference(pivot,bearing,elevation,pan,tilt,(int)ps,(int)ts);
    }
    private int count(int index) {
        double v=number(index);
        if(v<0||v>0xffffff||v!=Math.rint(v)) throw new IllegalArgumentException("Invalid "+KEYS[index]);
        return (int)v;
    }
    private double number(int index) { return number(settings,index); }

    private static double number(String[] values,int index) {
        try {
            double value=Double.parseDouble(values[index]);
            if(Double.isFinite(value)) return value;
        } catch(NumberFormatException ignored) {}
        throw new IllegalArgumentException("Enter a valid "+KEYS[index]);
    }
    static void validateEditedField(String[] values,int index) {
        if(index>=LTF_OPPOSITE_GOTOF_ANY && index<=LTF_SIM_DURATION) { validateLtfField(values,index); return; }
        if(index>=GPG2_FIRST && index<=GPG2_LAST) gpg2Config(values);
        switch(index) {
            case 0,4 -> {
                if(!DeviceDiscovery.ipv4(values[index])) throw new IllegalArgumentException("Invalid "+KEYS[index]);
            }
            case 1,2,5 -> port(values,index);
            case 3,10,11,20 -> number(values,index);
            case LTF_FIRST_HS,LTF_BURST_SPEED,LTF_BURST_HOLD,LTF_SNAP_HOLD,LTF_ENTRY_HOLD,LTF_HS_KICKOFF,LTF_VIDEO_TAKEOFF,LTF_FREEZE_GPS,LTF_TAP_ARM,LTF_TAP_DISTANCE,LTF_RIDE_PAN,LTF_GOTO_OPPOSITE,LTF_PRESERVE_GOTO_LEAD,LTF_INTRO,LTF_END_SPEED,LTF_END_HOLD,LTF_POST_RIDE -> validateLtfField(values,index);
            case PR_DISTANCE,PR_DELAY,PR_WAVE_WINDOW -> recoverySetting(values,index);
            case LIVE_GPS_REVERSAL_TOLERANCE -> reversalTolerance(values);
            case LIVE_GPS_JUMP_KMH -> liveJumpCutoff(values);
            case WAVE_RIDE_THRESHOLD_KMH -> waveRideThreshold(values);
            case 16,17 -> {
                if(Math.abs(number(values,index))!=1) throw new IllegalArgumentException(KEYS[index]+" must be 1 or -1");
            }
        }
    }

    private int port(int index) { return port(settings,index); }

    private static int port(String[] values,int index) {
        double n=number(values,index);
        if(n<1||n>65535||n!=Math.rint(n)) throw new IllegalArgumentException("Invalid "+KEYS[index]);
        return (int)n;
    }
    private InetSocketAddress endpoint(int host,int port) throws IOException {
        if(!DeviceDiscovery.ipv4(settings[host])) throw new IOException("Invalid "+KEYS[host]);
        return new InetSocketAddress(InetAddress.getByName(settings[host]),port(port));
    }
    private final class Trace implements GoTo.Trace,Closeable {
        final BufferedWriter out;
        final File local;
        final AttemptDownload download;
        final String directory;
        final String id;
        String attempt;
        long fixReceived=-1;
        Long firstStartMs;
        LtfStageTrace stageTrace;
        IOException error;
        long dropped;
        String downloadError;
        Trace(Context context,String name,String id) throws IOException {
            this(context,name,id,AttemptDownload.DIRECTORY);
        }

        Trace(Context context,String name,String id,String directory) throws IOException {
            this.id=id;
            this.directory=directory;
            local=new File(context.getFilesDir(),name);
            out=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(local),StandardCharsets.UTF_8),65536);
            AttemptDownload destination=null;
            try { destination=AttemptDownload.create(context,name,directory,"application/x-ndjson"); }
            catch(IOException|RuntimeException e) {
                downloadError=e.toString();
                event("downloads_log_unavailable","reason",downloadError);
            }
            download=destination;
        }

        String location() {
            return (download==null?"":directory+"/")+local.getName();
        }

        String downloadWarning() {
            return downloadError==null?"":"\nCould not save log to Downloads. Use Save a copy of the last log. "+downloadError;
        }

        @Override public void event(String name,Object... fields) {
            axisEvent(0,name,GoTo.now(),fields);
        }

        void axisEvent(int axis,String name,long at,Object... fields) {
            if ((name.equals("gti_rx") && gtiExchangeFailed) || (name.equals("gti_exchange_failed") && !gtiExchangeFailed)) {
                gtiExchangeFailed=name.equals("gti_exchange_failed");
                main.post(FmService.this::publish);
            }
            if(name.equals("gti_tx") && fields.length>=4 && (":J1\r".equals(fields[3]) || ":J2\r".equals(fields[3])))
                lastMovingMount=gtiConnection;
            if(name.equals("start_acknowledged")) {
                long reply=(Long)fields[3];
                if(firstStartMs==null||reply<firstStartMs) firstStartMs=reply;
            }
            try {
                out.write(eventRow(axis,name,at,fields).toString());
                out.newLine();
            } catch(JSONException|IOException failure) {
                dropped++;
                if(failure instanceof IOException io) error=io;
            }
        }

        private JSONObject eventRow(int axis,String name,long at,Object[] fields) throws JSONException {
            JSONObject row=new JSONObject();
            row.put("event",name); row.put("elapsedMs",at); row.put("run",id);
            row.put("attempt",attempt==null?id:attempt);
            for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
            if(axis!=0) row.put("axis",axis);
            if(stageTrace!=null) stageTrace.tag(row,name,at);
            if(name.equals("start_requested")&&fixReceived>=0) row.put("gpsAgeMs",at-fixReceived);
            return row;
        }

        void appendAimPublication(Long publishMs,long resultMs,KmlPublication kml) throws IOException,JSONException {
            JSONObject row=new JSONObject();
            row.put("event","aim_publication");
            row.put("run",id);
            row.put("attempt",id);
            row.put("elapsedMs",GoTo.now());
            row.put("logPublishMs",publishMs==null?JSONObject.NULL:publishMs);
            row.put("buttonToResultMs",resultMs);
            row.put("kmlPath",kml.failure()==null?kml.path():JSONObject.NULL);
            row.put("kmlError",kml.failure()==null?JSONObject.NULL:kml.failure());
            row.put("kmlPublishMs",kml.elapsedMs());
            appendPublished(row.toString()+"\n");
        }

        private void appendPublished(String lines) throws IOException {
            byte[] bytes=lines.getBytes(StandardCharsets.UTF_8);
            try(FileOutputStream output=new FileOutputStream(local,true)) { output.write(bytes); }
            if(download!=null&&downloadError==null) download.append(bytes);
        }

        @Override public void close() throws IOException {
            try {
                if(dropped>0) event("log_events_dropped","count",dropped);
                out.close();
                if(error!=null) throw error;
            } catch(IOException e) {
                if(download!=null) download.abandon();
                throw e;
            }
            if(download!=null) {
                try { download.publish(local); }
                catch(IOException|RuntimeException e) {
                    downloadError=e.toString();
                    download.abandon();
                }
            }
        }
    }
}





