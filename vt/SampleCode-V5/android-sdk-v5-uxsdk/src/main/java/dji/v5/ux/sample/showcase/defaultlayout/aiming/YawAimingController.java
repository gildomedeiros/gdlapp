package dji.v5.ux.sample.showcase.defaultlayout.aiming;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
// CAM3 v2.1: Local diagnostics and user-selected export destination; no flight API involved.
import android.net.Uri;
import android.util.Log;
import java.io.File;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import dji.sdk.keyvalue.value.flightcontroller.*;
import dji.v5.common.callback.CommonCallbacks;
import dji.v5.common.error.IDJIError;
import dji.v5.manager.aircraft.virtualstick.*;
import dji.v5.manager.interfaces.IVirtualStickManager;

/**
 * CAM3 v2.0: One process-scoped controller prevents Activity recreation creating competing owners.
 * The single fixed-delay worker monitors readiness and runs the state machine. It never replays
 * a saved flight command. Android/DJI callbacks only publish data or latch cancellation.
 */
public final class YawAimingController implements AimingSession.Port {
    public interface Observer { void onState(AimingSession.State state, String reason, boolean canStart,
                                             AimingSession.Fix fix, long now); }
    // CAM3 v2.2: Details are a snapshot, so opening the UI never queries flight APIs.
    private volatile String readinessDetails = "Waiting for telemetry";
    public String readinessDetails() { return readinessDetails; }
    private final AtomicLong stateSequence = new AtomicLong();
    // CAM3 v2.2: Ignore delivery from detached registrations; no SDK session token is implied.
    private final AtomicLong listenerGeneration = new AtomicLong();
    private VirtualStickStateListener registeredListener;
    private volatile double lastCommandRate;
    private long commandSession = -1;
    // CAM3 v2.3: Distinguish last command from active sending; recovery time is a UI snapshot.
    private long lastCommandAt;
    private volatile long recoveryRemaining;
    public long recoveryRemainingMs() { return recoveryRemaining; }
    private static YawAimingController instance;
    public static synchronized YawAimingController getInstance(Context context) {
        if (instance == null) instance = new YawAimingController(context.getApplicationContext());
        return instance;
    }
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "cam3-yaw-control"); thread.setDaemon(true); return thread;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicLong intent = new AtomicLong();
    private final PhoneTargetLocationSource phone;
    private final LoRaTargetLocationSource lora;
    private volatile boolean usePhone;
    private long submittedCycle=-1;
    private long lastTranslationAt=-1;
    // VT 3.6: Keep the existing two-second braking allowance, scoped to actual retreat submissions.
    private long lastRetreatTranslationAt=-1, lastRetreatSession=-1;
    private double lastRetreatSpeed;
    private double lastSubmittedForward,lastSubmittedRight;
    private volatile WaveLinePositioning positioningConfig;
    @Override public WaveLinePositioning positioningSettings(){return positioningConfig;}
    @Override public LoRaInput tapInput(){return usePhone || !foreground || yielding ? null : lora.tapInput();}
    @Override public void tapDecision(TapPositioning.Decision decision) {
        decision.record(fullLog,session.sessionId(),session.cycleId);
    }
    private volatile ComeToMeSettings movementConfig=ComeToMeSettings.defaults();
    // VT 3.5: Separate persisted retreat controls; existing movement preferences are untouched.
    private volatile RetreatSettings retreatConfig=RetreatSettings.defaults();
    @Override public RetreatSettings retreatSettings() { return retreatConfig; }
    @Override public void retreatEvent(String event,String reason) {
        RetreatLog.record(fullLog,session,now(),event,reason,submittedCycle,lastSubmittedForward);
        // One structured full-log event, plus coordinate-free minimal diagnostics (no duplicate full event).
        if(MinimalLogPolicy.keep(event,reason)) logger.event(event,"session="+session.sessionId()+" reason="+reason);
    }
    private volatile String movementScreen="Come to me: waiting for Start",movementDetails="",aimingScreen="";
    private final FullLogOpenPolicy fullLogOpening=new FullLogOpenPolicy();
    private volatile boolean fullLogWanted=true;
    public boolean fullLogRequested(){return fullLogWanted;}
    public AimingSession.Fix waveLineMapFix(){return getTargetFix();}
    private volatile String heightScreen="Height: —";
    public String heightScreen() { return heightScreen; }
    public String movementScreen() { return movementScreen; }
    public String movementDetails() { return movementDetails; }
    public String aimingScreen() { return aimingScreen; }
    public ComeToMeSettings movementSettings() { return movementConfig; }

    public void waveLineTask(java.util.concurrent.Callable<String> task,java.util.function.Consumer<String> success,java.util.function.Consumer<String> failure) {
        executor.execute(()->{
            try {if(!canSelectGpsSource())throw new IllegalStateException("Stop automatic control before wave line setup");
                SharedConfigStorage.ensure40(appContext);String result=task.call();main.post(()->success.accept(result));
            }catch(Exception e){main.post(()->failure.accept(e.getMessage()==null?e.toString():e.getMessage()));}
        });
    }
    public void captureWaveLine(java.util.function.Consumer<String> progress,java.util.function.Consumer<WaveLineCapture.Point> done,
            java.util.function.Consumer<String> error,java.util.function.BooleanSupplier cancelled) {
        executor.execute(()->{
            if(!canSelectGpsSource()||!foreground||usePhone){main.post(()->error.accept("Capture requires stopped control, foreground screen, and LoRa GPS selected"));return;}
            WaveLineCapture capture=new WaveLineCapture(now());
            Runnable poll=new Runnable(){public void run(){
                if(cancelled.getAsBoolean())return;
                if(!canSelectGpsSource()||!foreground||usePhone){main.post(()->error.accept("Capture cancelled: control/source/screen changed"));return;}
                try {WaveLineCapture.Point point=capture.observe(lora.getLatestFix(),now());
                    if(point!=null){main.post(()->done.accept(point));return;}
                    main.post(()->progress.accept(capture.status));executor.schedule(this,500,TimeUnit.MILLISECONDS);
                }catch(Exception e){main.post(()->error.accept(e.getMessage()));}
            }};poll.run();
        });
    }
    public boolean usesPhoneGps() { return usePhone; }
    public boolean canSelectGpsSource() {
        AimingSession.State s = session.state();
        return s == AimingSession.State.OFF || s == AimingSession.State.STOPPED;
    }
    public void selectPhoneGps(boolean selected) {
        executor.execute(() -> {
            if (!canSelectGpsSource() || selected == usePhone) return;
            phone.stop(); lora.stop(); usePhone = selected;
            session.surferYaw.reset(); // VT 3.0: No cross-source direction commitment.
            diagnostic("target_source", selected ? "phone" : "lora_wifi");
            if (foreground) startTargetSource();
        });
    }
    private void startTargetSource() { if (usePhone) phone.start(); else lora.start(); }
    private AimingSession.Fix getTargetFix() { return usePhone ? phone.getLatestFix() : lora.getLatestFix(); }
    public String targetSummary(AimingSession.Fix fix, long at) {
        String source = usePhone ? "Phone GPS" : "LoRa GPS";
        String battery = usePhone ? "" : " · " + lora.batterySummary();
        if (fix == null) return source + " unavailable" + battery + " - see Details";
        return String.format(java.util.Locale.US, "%s - %.1f s old", source, Math.max(0, at - fix.time) / 1000.0)
                + battery + " - Gimbal distance tilt" + (usePhone ? "" : "\n" + lora.signalSummary());
    }
    private final VtCameraControl camera;
    private final AircraftAimingTelemetry aircraft;
    private final AimingSession session;
    private final IVirtualStickManager sdk = VirtualStickManager.getInstance();
    private volatile AimingSession.Authority authority = new AimingSession.Authority(AimingSession.Owner.UNKNOWN, false, false);
    private volatile Observer observer;
    private volatile boolean foreground, yielding;
    private boolean listening;
    private long lastRender;
    // CAM3 v2.1: Logging owns a separate bounded writer, never a flight-command sender.
    private final AimingDiagnosticLogger logger;
    // CAM3 v2.5: Independent asynchronous full session logger; no control authority or SDK calls.
    private final FullSessionLog fullLog;
    public boolean fullLogEnabled() { return fullLog.enabled(); }
    public boolean fullLogBusy() { return fullLog.busy(); }
    public String loggingStatus() { return fullLog.status(); }
    public void setFullLogEnabled(boolean enabled) {
        fullLogWanted=enabled;
        executor.execute(()->{
            fullLogOpening.request(enabled);
            if(!enabled)fullLog.disable("user_off");else ensureFullLogOpen();
            diagnostic("logging_mode",enabled?"Full requested":"Minimal requested");
        });
    }
    private void ensureFullLogOpen() {
        boolean permission=android.os.Build.VERSION.SDK_INT>=29 || appContext.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED;
        if(fullLogOpening.shouldOpen(foreground,permission,fullLog.enabled(),fullLog.busy())) {
            fullLog.enable();fullLog.record("capture_source","source",usePhone?"phone":"lora_wifi");
        }
    }
    private final Context appContext;
    private long lastDiagnostic;
    private final VirtualStickStateListener stateListener = new VirtualStickStateListener() {
        @Override public void onVirtualStickStateUpdate(VirtualStickState value) {
            AimingSession.Authority old = authority;
            FlightControlAuthority owner = value.getCurrentFlightControlAuthorityOwner();
            AimingSession.Owner mapped = owner == FlightControlAuthority.MSDK ? AimingSession.Owner.MSDK
                    : owner == FlightControlAuthority.RC ? AimingSession.Owner.RC
                    // CAM3 v2.2: Missing owner is unavailable evidence, not a known competing owner.
                    : owner == null || owner == FlightControlAuthority.UNKNOWN ? AimingSession.Owner.UNKNOWN : AimingSession.Owner.OTHER;
            // CAM3 v2.2: Preserve each callback, including identical values, with arrival sequence/time.
            long sequence = stateSequence.incrementAndGet();
            authority = new AimingSession.Authority(mapped, value.isVirtualStickEnable(), value.isVirtualStickAdvancedModeEnabled(), sequence, now());
            // CAM3 v2.1: Observed ownership is logged separately from enable/disable callbacks.
            String observed = "owner=" + mapped + " enabled=" + value.isVirtualStickEnable()
                    + " advanced=" + value.isVirtualStickAdvancedModeEnabled();
            // CAM3 v2.2: Latch transient contradictory callbacks, including UNKNOWN-to-RC during Start.
            boolean running = session.state() == AimingSession.State.STARTING || session.state() == AimingSession.State.AIMING
                    || session.state() == AimingSession.State.PAUSED; // CAM3 v2.3: takeover cancels paused recovery too.
            if ((running && (mapped == AimingSession.Owner.RC || mapped == AimingSession.Owner.OTHER))
                    // CAM3 v2.3: A transient disabled/advanced-off callback permanently cancels an activated pause.
                    || (running && session.hasActivated() && (!value.isVirtualStickEnable() || !value.isVirtualStickAdvancedModeEnabled()))
                    || (old.owner == AimingSession.Owner.MSDK && (mapped != AimingSession.Owner.MSDK
                    || !value.isVirtualStickEnable() || (old.advanced && !value.isVirtualStickAdvancedModeEnabled())))) {
                // CAM3 v2.2: A subsequent positive callback cannot erase a reported handover.
                if (running && mapped != AimingSession.Owner.MSDK) yielding = true;
                interruptAiming();
            }
            // CAM3 v2.1: Latch any cancellation before queuing diagnostic output.
            diagnostic("authority_observed", "sequence=" + sequence + " " + observed);
        }
        @Override public void onChangeReasonUpdate(FlightControlAuthorityChangeReason reason) {
            // CAM3 v2.1: Record DJI's exact takeover reason instead of only the generic UI label.
            if (reason != FlightControlAuthorityChangeReason.MSDK_REQUEST) {
                // Do not compete with RTH/pilot while a matching state update is still in transit.
                yielding = true;
                // CAM3 v2.2: Explain specific aircraft operations when DJI supplies the reason.
                interruptAiming(reason.name().contains("GO_HOME") ? "returning_home"
                        : reason.name().contains("LANDING") ? "landing" : "takeover");
            }
            // CAM3 v2.1: Logging follows the existing immediate takeover latch.
            // CAM3 v2.2: Log every reason callback, even repeated reasons.
            diagnostic("authority_reason", String.valueOf(reason));
        }
    };
    private YawAimingController(Context context) {
        // CAM3 v2.1: Files are private to cam3 until the user selects an export destination.
        appContext = context.getApplicationContext();
        logger = new AimingDiagnosticLogger(new File(context.getFilesDir(), "aiming-logs"),
                line -> Log.i("CAM3_AIMING", line));
        fullLog = new FullSessionLog(name -> FullLogStorage.open(appContext, name), error -> {
            logger.event("full_log_error", error);
            main.post(() -> android.widget.Toast.makeText(appContext, error, android.widget.Toast.LENGTH_LONG).show());
        }, installedVersion(appContext));
        phone = new PhoneTargetLocationSource(context, fullLog, this::diagnostic);
        lora = new LoRaTargetLocationSource(context, this::diagnostic, fullLog);
        // CAM3 v2.1: Capture individual read failures/recovery, in addition to periodic field snapshots.
        // CAM3 v2.3: Named telemetry callbacks either latch a pause or permanently cancel recovery.
        aircraft = new AircraftAimingTelemetry(this::telemetryEvent,
                (field, detail) -> diagnostic("telemetry_" + field, detail));
        camera=new VtCameraControl(appContext,executor,this::now,fullLog);
        session = new AimingSession(this);
        // VT 4.0: movement tuning is authoritative JSON, loaded before Start.
        executor.scheduleWithFixedDelay(this::tick, 0, 100, TimeUnit.MILLISECONDS);
    }
    public void resume(Observer callback) {
        // CAM3 v2.1: Record screen lifecycle independently from aiming activation.
        diagnostic("screen", "resume");
        observer = callback; foreground = true;
        executor.execute(() -> {
            fullLogOpening.foregroundEntered();
            ensureFullLogOpen();
            try {
                // CAM3 v2.2: A failed registration must not claim monitoring is active.
                if (!listening) {
                    long generation = listenerGeneration.incrementAndGet();
                    registeredListener = new VirtualStickStateListener() {
                        @Override public void onVirtualStickStateUpdate(VirtualStickState value) {
                            if (listenerGeneration.get() == generation) stateListener.onVirtualStickStateUpdate(value);
                        }
                        @Override public void onChangeReasonUpdate(FlightControlAuthorityChangeReason reason) {
                            if (listenerGeneration.get() == generation) stateListener.onChangeReasonUpdate(reason);
                        }
                    };
                    sdk.setVirtualStickStateListener(registeredListener); listening = true;
                    diagnostic("listener", "registered generation=" + generation);
                }
                if (foreground) {
                    aircraft.start(); startTargetSource();
                }
            } catch (RuntimeException ex) { session.stopAiming("sdk_error"); }
        });
    }
    public void pause(Observer callback) {
        // An old Activity's onDestroy must not detach a newer foreground Activity.
        if (observer != callback) return;
        foreground = false; observer = null;
        stopAiming("screen_closed");
        // CAM3 v2.5: End full capture after source shutdown on screen exit; normal aiming cancellation stays intact.
        executor.execute(() -> { phone.stop(); lora.stop(); aircraft.stop(); camera.clear(); session.surferYaw.reset(); fullLog.disable("screen_closed"); });
    }
    // VT 3.7: Copy configurations before committing the selected folder; keep legacy files untouched.
    public void selectConfigurationFolder(android.net.Uri uri,java.util.function.Consumer<String> feedback) {
        executor.execute(()->{
            String result;
            if(!canSelectGpsSource())result="Stop automatic control before changing the configuration folder.";
            else try {SharedConfigStorage.select(appContext,uri);result="Configuration folder ready. Existing files preserved. Changes apply on next Start.";diagnostic("configuration_folder",uri.toString());}
            catch(Exception e){result="Folder setup failed; existing configuration remains active. "+e.getMessage();diagnostic("configuration_folder_error",e.toString());}
            final String message=result;main.post(()->feedback.accept(message));
        });
    }
    public void startAiming() { startAiming(message->main.post(()->android.widget.Toast.makeText(appContext,message,android.widget.Toast.LENGTH_LONG).show())); }
    // VT 3.8: All JSON files load atomically before requesting aircraft control; errors block Start.
    public void startAiming(java.util.function.Consumer<String> configurationError) {
        // CAM3 v2.1: Record explicit user intent, including attempts rejected by the prerequisites.
        diagnostic("user_start", "requested");
        long request = intent.incrementAndGet();
        executor.execute(() -> {
            if (foreground && listening && intent.get() == request) {
                yielding = false;
                if(canSelectGpsSource()) {
                    try {
                        SharedConfigStorage.ensure40(appContext);
                        boolean created=SharedConfigStorage.ensureRetreat(appContext);
                        if(created)diagnostic("retreat_config_created","Default vt_retreat_settings.json created; existing JSON files preserved");
                        VtSessionConfig loaded=VtSessionConfig.load40(name->SharedConfigStorage.read(appContext,name));
                        // Disk access may take time; STOP/screen loss during it must still veto Start.
                        if(!foreground||!listening||intent.get()!=request)return;
                        retreatConfig=loaded.retreat;session.rotationCurve=loaded.rotation;
                        session.configuredYawOffset=loaded.appliedYawOffset;
                        movementConfig=loaded.movement;positioningConfig=loaded.positioning;
                        fullLog.record("vt40_configuration","nextSession",session.sessionId()+1,"effectiveSettingsJson",loaded.settingsJson,"effectiveWaveLinesJson",loaded.waveLinesJson);
                        camera.prepareConfiguration(loaded,SharedConfigStorage.folder(appContext));
                        fullLog.record("retreat_settings_config","nextSession",session.sessionId()+1,"source","shared_folder",
                            "configPath",SharedConfigStorage.folder(appContext),"effectiveJson",loaded.retreatJson);
                        fullLog.record("rotation_speed_config","nextSession",session.sessionId()+1,"source","shared_folder",
                            "configPath",SharedConfigStorage.folder(appContext),"fileContents",loaded.rotationJson,"validationError","none",
                            "maxYawRate",movementConfig.maxYawRate,"acceleration",movementConfig.yawAcceleration);
                    } catch(Exception invalid) {
                        String detail=invalid.getMessage()==null?invalid.toString():invalid.getMessage();
                        String message=(detail.startsWith("Cannot start:")||detail.startsWith("Wave line setup required:"))?detail:"Cannot start: "+detail;
                        diagnostic("configuration_start_blocked",message);
                        main.post(()->configurationError.accept(message));return;
                    }
                }
                session.startAiming();
            }
        });
    }
    public void stopAiming(String reason) {
        intent.incrementAndGet();
        session.cancelImmediately();
        // CAM3 v2.1: Cancellation is latched before any diagnostic work.
        diagnostic("stop_request", "reason=" + reason);
        executor.execute(() -> session.stopAiming(reason));
    }
    // CAM3 v2.2: Acknowledge every STOP on the UI after processing the cancellation.
    public void stopFromUser(java.util.function.Consumer<AimingSession.State> feedback) {
        stopAiming("user_stop");
        executor.execute(() -> {
            AimingSession.State state = session.state();
            diagnostic("stop_feedback", "state=" + state);
            main.post(() -> feedback.accept(state));
        });
    }
    private void interruptAiming() {
        // CAM3 v2.2: Telemetry/pilot stop retains its generic reason; SDK reasons can be specific.
        interruptAiming("takeover");
    }
    // CAM3 v2.3: Latch before logging; a short stick movement must reset the neutral timer.
    private void telemetryEvent(String reason, boolean permanent) {
        if (permanent) interruptAiming(reason);
        else if (session.state() == AimingSession.State.STARTING || session.state() == AimingSession.State.AIMING
                || session.state() == AimingSession.State.PAUSED) session.pauseImmediately(reason);
        diagnostic("input_event", "reason=" + reason + " action=" + (permanent ? "stop" : "pause"));
    }
    private void interruptAiming(String reason) {
        intent.incrementAndGet();
        session.cancelImmediately();
        executor.execute(() -> {
            // Expected ownership changes during our own release must preserve the original stop reason.
            if (session.state() == AimingSession.State.STARTING || session.state() == AimingSession.State.AIMING
                    || session.state() == AimingSession.State.PAUSED) // CAM3 v2.3: never revive a cancelled pause.
                session.stopAiming(reason);
        });
    }
    private void tick() {
        ensureFullLogOpen();
        try {
            AimingSession.Inputs observed=null;
            if (foreground) {
                aircraft.poll(); camera.poll(now()); observed=inputs();
            }
            session.tick();
            if(foreground && observed!=null) camera.update(session,session.controlInputs(observed,now()),now(),
                    !yielding && session.maySendYaw() && session.commandEligible(),movementConfig);
            if(foreground && observed!=null) recordAimingCycle(observed); // CAM3 v2.7: Every foreground cycle, not only changed summaries.
            // CAM3 v2.1: Sample diagnostics at most twice per second; file I/O stays on the logger worker.
            if (now() - lastDiagnostic >= 500) {
                lastDiagnostic = now();
                recordDiagnostics();
            }
            if (!foreground && (session.state() == AimingSession.State.OFF || session.state() == AimingSession.State.STOPPED)
                    && listening) {
                // CAM3 v2.2: Invalidate delivery before removing this registration.
                listenerGeneration.incrementAndGet();
                sdk.removeVirtualStickStateListener(registeredListener); listening = false;
                authority = new AimingSession.Authority(AimingSession.Owner.UNKNOWN, false, false);
            }
            if (foreground && now() - lastRender >= 250) {
                lastRender = now();
                Observer target = observer;
                AimingSession.State state = session.state();
                // CAM3 v2.3: Main-thread rendering uses a worker-produced recovery snapshot.
                heightScreen=aircraft.height(now()).display();
                recoveryRemaining = session.recoveryRemainingMs();
                movementDetails=session.movement.details();
                movementScreen=session.movement.summary();
                String retreatStatus=session.retreat.summary(now());
                if(!retreatStatus.isEmpty()) { movementScreen=retreatStatus; movementDetails+="\n"+retreatStatus; }
                if(state==AimingSession.State.OFF || state==AimingSession.State.STOPPED)
                    movementScreen="VT 4.0.10 · JSON configuration loads on Start";
                if(state==AimingSession.State.PAUSED) movementScreen="Come to me: PAUSED — "+session.reason();
                aimingScreen=state==AimingSession.State.AIMING
                        ? (session.movement.returning() ? "Aiming: holding return heading"
                        : session.movement.approaching() && !session.movement.presetApproach() ? "Aiming: holding approach heading"
                        : session.surferYaw.blocked ? "Aiming: reverse blocked - "+session.surferYaw.remainingMs+" ms"
                        : session.surferYaw.requestedDirection==0 ? "Aiming: aligned with surfer"
                        : "Aiming: "+(session.movement.riding ? "riding - " : "")+"rotating "
                            +SurferYawController.directionName(session.surferYaw.requestedDirection)+" toward surfer") : "";
                // VT 3.1: Retained yaw is independent of the paused movement status.
                if(session.cycleRetainedTarget) aimingScreen+=" - last known GPS target";
                // CAM3 v2.2: Listener availability is also required for user-visible readiness.
                boolean ready = listening && session.canStart();
                String reason = session.reason();
                if (state == AimingSession.State.OFF || state == AimingSession.State.STOPPED) {
                    String invalid = inputs().validate(now());
                    if (invalid != null) reason = invalid;
                    else if(startProblem()!=null) reason=startProblem();
                    else if (!ready) reason = "authority";
                }
                final String message = reason;
                AimingSession.Fix fix = getTargetFix();
                main.post(() -> {
                    if (foreground && target != null && target == observer) target.onState(state, message, ready, fix, now());
                });
            }
        } catch (RuntimeException ex) { session.stopAiming("sdk_error"); }
    }
    @Override public String startProblem() { return camera.recordingProblem(now()); }
    public long sessionId() { return session.sessionId(); }
    @Override public long now() { return SystemClock.elapsedRealtime(); }
    @Override public AimingSession.Inputs inputs() {
        long at=now();
        boolean translating=session!=null && session.state()==AimingSession.State.AIMING
                && lastTranslationAt>=0 && at>=lastTranslationAt && at-lastTranslationAt<2000;
        double recentRetreat=session!=null && lastRetreatSession==session.sessionId() && lastRetreatTranslationAt>=0 && at>=lastRetreatTranslationAt && at-lastRetreatTranslationAt<2000
                ? lastRetreatSpeed : 0;
        double movementSpeed=session!=null && session.state()==AimingSession.State.AIMING
                ? session.movement.settings().maxMovementSpeed : movementConfig.maxMovementSpeed;
        return aircraft.getSnapshot(getTargetFix(),translating,movementSpeed,recentRetreat);
    }
    @Override public AimingSession.Authority authority() {
        // CAM3 v2.2: Preserve raw observation identity; takeover is a separate cancellation latch.
        return authority;
    }
    // CAM3 v2.2: Keep reported owner separate from an urgent control-loss reason.
    @Override public boolean controlLost() { return yielding; }
    // CAM3 v2.1: Include operation/session and SDK error code, while preserving callback dispatch order.
    private CommonCallbacks.CompletionCallback callback(String operation, AimingSession.Completion completion) {
        long token = session.sessionId();
        return new CommonCallbacks.CompletionCallback() {
            @Override public void onSuccess() {
                diagnostic("sdk_callback", "operation=" + operation + " session=" + token + " success=true");
                // CAM3 v2.2: Distinguish SDK arrival time from executor processing time.
                executor.execute(() -> {
                    diagnostic("sdk_callback_processed", "operation=" + operation + " session=" + token + " success=true");
                    completion.complete(true);
                });
            }
            @Override public void onFailure(IDJIError error) {
                diagnostic("sdk_callback", "operation=" + operation + " session=" + token
                        + " success=false error=" + (error == null ? "unknown" : error.errorCode()));
                // CAM3 v2.2: Failed requests also retain processing order for diagnosis.
                executor.execute(() -> {
                    diagnostic("sdk_callback_processed", "operation=" + operation + " session=" + token + " success=false");
                    completion.complete(false);
                });
            }
        };
    }
    // CAM3 v2.1: Log authority requests; do not interpret their callbacks as physical aircraft response.
    @Override public void enable(AimingSession.Completion completion) {
        diagnostic("enable_request", "session=" + session.sessionId()); sdk.enableVirtualStick(callback("enable", completion));
    }
    @Override public void advanced() {
        diagnostic("advanced_request", "session=" + session.sessionId()); sdk.setVirtualStickAdvancedModeEnabled(true);
    }
    @Override public void disable(AimingSession.Completion completion) {
        diagnostic("disable_request", "session=" + session.sessionId()); sdk.disableVirtualStick(callback("disable", completion));
    }
    // CAM3 v2.1: Diagnostics failures are isolated from the existing control-loop exception/stop handler.
    @Override public void diagnostic(String event, String detail) {
        // CAM3 v2.5: Full sessions receive all diagnostics; minimal files omit routine traffic.
        try { fullLog.record(event, "detail", detail); if (MinimalLogPolicy.keep(event, detail)) logger.event(event, detail); } catch (RuntimeException ignored) { }
    }
    private void logChanged(String event, String signature, String detail, long repeatMs) {
        // CAM3 v2.5: Full summaries retain their sampling cadence; no periodic summaries in minimal mode.
        try { fullLog.record(event, "detail", detail); if (MinimalLogPolicy.keep(event, detail)) logger.changed(event, signature, detail, repeatMs); } catch (RuntimeException ignored) { }
    }
    private void recordDiagnostics() {
        try {
            AimingSession.State state = session.state();
            if (!foreground && state != AimingSession.State.STOPPING
                    && state != AimingSession.State.RELEASE_UNCONFIRMED) return;
            long at = now();
            AircraftAimingTelemetry.DiagnosticSnapshot telemetry = aircraft.diagnostics(at, getTargetFix());
            AimingSession.Inputs in = telemetry.inputs;
            AimingSession.Fix fix = in.target;
            String reason = in.validate(at);
            String gate = "session=" + session.sessionId() + " state=" + state + " stopReason=" + session.reason()
                    + " inputProblem=" + reason + " canStart=" + session.canStart()
                    + " owner=" + authority().owner + " stateSequence=" + authority.sequence
                    // CAM3 v2.3: This value is historical, not evidence of ongoing commands.
                    + " listenerGeneration=" + listenerGeneration.get() + " lastSubmittedYawRate=" + lastCommandRate
                    + " sending=" + session.maySendYaw();
            double separation = fix == null ? Double.NaN : YawAimingMath.distance(in.lat, in.lon, fix.lat, fix.lon);
            String quality = " source=" + (usePhone ? "phone" : "lora_wifi") + " accuracyGate=bypassed targetAccuracyM=" + (fix == null ? "unavailable" : fix.accuracy)
                    + " separationM=" + (Double.isFinite(separation) ? String.valueOf(Math.round(separation)) : "unavailable");
            String signature = gate + telemetry.signature + quality;
            String detail = gate + " " + telemetry.detail + quality
                    + " targetAgeMs=" + (fix == null ? -1 : at - fix.time)
                    + " lastCommandAgeMs=" + (lastCommandAt == 0 ? -1 : at - lastCommandAt)
                    + " recoveryRemainingMs=" + session.recoveryRemainingMs(); // CAM3 v2.3: trace recovery progress.
            logChanged("readiness", signature, detail, 5000);
            // CAM3 v2.2: Independently assess phone quality even when aircraft mode is rejected.
            readinessDetails = aircraft.blockers(at) + "\n" + phoneDetails(in, at)
                    + "\nRecording prerequisite: " + (startProblem()==null ? "recording confirmed" : startProblem())
                    + "\nControl: " + authority.owner + " (state callbacks: " + stateSequence.get() + ")"
                    + "\n" + (listening ? "Monitoring control changes" : "Control listener unavailable")
                    + "\nSession: " + state + " — " + session.reason()
                    + (state == AimingSession.State.PAUSED ? "\nRecovery remaining: " + session.recoveryRemainingMs() + " ms" : "");
            logChanged("blockers", readinessDetails, readinessDetails, 5000);
        } catch (RuntimeException ignored) { /* Logging cannot cancel or keep aiming alive. */ }
    }
    // CAM3 v2.2: Report accuracy and separation separately, without exposing coordinates.
    private String phoneDetails(AimingSession.Inputs in, long now) {
        AimingSession.Fix f = in.target;
        if (f == null) return (usePhone ? "Phone GPS unavailable; check precise location permission" : "LoRa GPS unavailable\n" + lora.details());
        String age = now < f.time || now - f.time > 3000 ? "STALE" : "fresh";
        double distance = YawAimingMath.distance(in.lat, in.lon, f.lat, f.lon);
        // CAM3 v2.7: Report distance without the removed minimum gate.
        return String.format(java.util.Locale.US, "%s: %s; accuracy gate bypassed%nReported accuracy: %s%nDistance: %s; no minimum-distance pause",
                usePhone ? "Phone GPS" : "LoRa GPS", age,
                Double.isFinite(f.accuracy) ? String.format(java.util.Locale.US, "%.1f m (informational)",f.accuracy) : "unavailable",
                Double.isFinite(distance) ? String.format(java.util.Locale.US,"%.1f m",distance) : "unavailable")
                + (usePhone ? "" : "\n" + lora.details());
    }
    // CAM3 v2.7: Immutable scalar snapshot for reconstruction; no disk work or extra SDK queries here.
    private void recordAimingCycle(AimingSession.Inputs observed) {
        try {
            long at=now();
            AimingCycleLog.record(fullLog,session,observed,at,usePhone,submittedCycle,lastCommandRate);
            MovementCycleLog.record(fullLog,session,at,submittedCycle,lastSubmittedForward,lastSubmittedRight);
            RetreatLog.record(fullLog,session,at,"retreat_cycle",session.retreat.reason,submittedCycle,lastSubmittedForward);
            aircraft.recordAngles(fullLog,session.sessionId(),session.cycleId,at);
        } catch(RuntimeException ignored) { /* Logging cannot change a steering decision. */ }
    }
    public void exportLog(Uri destination, AimingDiagnosticLogger.Result result) {
        // CAM3 v2.1: ContentResolver access and copying run on the logger worker, never on the UI/control thread.
        logger.export(() -> appContext.getContentResolver().openOutputStream(destination, "wt"), result);
    }
    private static String installedVersion(android.content.Context context) {
        try{return context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException e){return "unknown";}
    }
    @Override public void journeyOutcome(ComeToMeController.JourneyOutcome o) {
        fullLog.record("journey_outcome","session",session.sessionId(),"journeyId",o.id,
            "outcome",o.outcome,"reason",o.cause,"lastBlockReason",o.lastBlock,"elapsedMs",o.elapsedMs,
            "capturedSurferLatitude",o.surferLat,"capturedSurferLongitude",o.surferLon,
            "destinationLatitude",o.targetLat,"destinationLongitude",o.targetLon);
    }
    @Override public void sendYaw(double rate) { sendMotion(rate,0); }
    @Override public void sendMotion(double rate,double forward) {sendMotion(rate,forward,0);}
    @Override public void sendMotion(double rate,double forward,double right) {
        AimingSession.Authority a = authority();
        // CAM3 v2.2: Normal zero-yaw ticks use the same grant rule; cleanup zero needs observed MSDK.
        boolean active = foreground && !yielding && session.maySendYaw() && session.commandEligible();
        // CAM3 v2.3: A paused live session can submit one zero using its confirmed enable/advanced state.
        boolean neutral = rate == 0 && forward == 0 && right == 0 && !yielding && (session.maySendPauseNeutral()
                || (a.owner == AimingSession.Owner.MSDK && a.enabled && a.advanced));
        if (!active && !neutral) return;
        // CAM3 v2.7: Retain ownership gates; permit only the opt-in bounded speed increase.
        // VT 3.5: Revalidate the selected translation owner immediately before SDK submission.
        if((forward!=0 || right!=0) && (!active || !session.permitsMotion(inputs(),now(),forward,right))) {forward=0;right=0;}
        // Callback cancellation can arrive during the final position read.
        if((rate!=0 || forward!=0 || right!=0) && (!foreground || yielding || !session.maySendYaw() || !session.commandEligible())) return;
        if(!Double.isFinite(rate) || Math.abs(rate)>session.movement.settings().maxYawRate) throw new IllegalArgumentException("Configured yaw limit");
        sdk.sendVirtualStickAdvancedParam(AimingMotionCommand.build(rate,forward,right));
        lastSubmittedForward=forward;lastSubmittedRight=right;
        if(forward!=0||right!=0) lastTranslationAt=now();
        if(forward<0 && session.retreat.active) {
            lastRetreatTranslationAt=lastTranslationAt;lastRetreatSpeed=-forward;lastRetreatSession=session.sessionId();
        }
        submittedCycle=session.cycleId;
        // CAM3 v2.5: Log actual submissions after the unchanged flight-control call.
        fullLog.record("yaw_command", "submittedForwardMps", forward, "submittedRightMps", right, "submittedYawRate", rate, "session", session.sessionId(), "cycleId", session.cycleId); // CAM3 v2.7: Join submissions to decisions.
        // CAM3 v2.2: First submission is an event; subsequent rates use the bounded summary cadence.
        lastCommandRate = rate;
        lastCommandAt = now(); // CAM3 v2.3: Timestamp actual API submission, never fabricate a zero.
        if (active && commandSession != session.sessionId()) {
            commandSession = session.sessionId();
            diagnostic("first_command", "session=" + commandSession + " submittedYawRate=" + rate);
        }
    }
    public static VirtualStickFlightControlParam buildYawOnlyCommand(double rate) {
        return YawOnlyCommand.build(rate);
    }
}
