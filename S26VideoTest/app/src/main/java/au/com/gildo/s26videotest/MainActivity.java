package au.com.gildo.s26videotest;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.*;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int CAMERA_PERMISSION = 1;
    private static final int OPEN_LOG = 2;
    private static final int WIFI_PERMISSION = 3;
    private final HandlerThread captureThread = new HandlerThread("video-test");
    private Handler worker;
    private Capture capture;
    private ClipCycle cycle;
    private ClipCycle.State cycleState = new ClipCycle.State(false, -1);
    private CanonRecorder canon;
    private CanonRecorder.State canonState;
    private android.content.SharedPreferences limits, hotspotPrefs;
    private Runnable pendingCameraPicker;
    private int selectedInput;
    private TextView canonPicture;
    private TextureView preview;
    private FrameLayout picture;
    private Spinner input, mode;
    private Button scan, start, record, stop, play, limit, findCanon, canonAddress, hotspotButton;
    private TextView status;
    private Surface previewSurface;
    private List<Capture.Mode> modes = List.of();
    private boolean hdmi;
    private boolean permissionPending;
    private boolean paused;
    private boolean playing;
    private Capture.State latest;
    private AlertDialog playerDialog;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        captureThread.start();
        worker = new Handler(captureThread.getLooper());
        limits = getSharedPreferences("recording_limits", MODE_PRIVATE);
        hotspotPrefs = getSharedPreferences("hotspot", MODE_PRIVATE);
        makeLayout();
        cycle = new ClipCycle(worker, state -> runOnUiThread(() -> {
            cycleState = state;
            renderCurrentInput();
        }), (event, details) -> capture.log(event, details));
        capture = new Capture(this, worker, state -> runOnUiThread(() -> render(state)), cycle::clipFinished);
        canon = new CanonRecorder(this, worker, state -> runOnUiThread(() -> {
            canonState = state;
            if (isCanon() && !isDestroyed()) renderCanon();
        }), capture::log, cycle::clipFinished);
        worker.post(() -> {
            capture.selectInput(false);
            canon.show();
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void makeLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(0xff141719);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        picture = new FrameLayout(this);
        picture.setBackgroundColor(Color.BLACK);
        preview = new TextureView(this);
        picture.addView(preview, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        canonPicture = new TextView(this);
        canonPicture.setText("PowerShot SX\nVideos save to the camera SD card");
        canonPicture.setGravity(Gravity.CENTER);
        canonPicture.setTextSize(18);
        canonPicture.setVisibility(android.view.View.GONE);
        picture.addView(canonPicture, new FrameLayout.LayoutParams(-1, -1));
        picture.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> fitPreview());
        root.addView(picture, new LinearLayout.LayoutParams(0, -1, 1));

        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(6), dp(12), dp(8));
        scroll.addView(panel);
        root.addView(scroll, new LinearLayout.LayoutParams(dp(320), -1));

        TextView title = new TextView(this);
        title.setText("S26 Video Test");
        title.setTextSize(20);
        panel.addView(title);
        input = new Spinner(this);
        input.setAdapter(adapter(List.of("Phone rear camera", "HDMI via USB", "Canon PowerShot SX via Wi-Fi")));
        panel.addView(input, new LinearLayout.LayoutParams(-1, dp(44)));
        mode = new Spinner(this);
        panel.addView(mode, new LinearLayout.LayoutParams(-1, dp(44)));
        mode.setVisibility(android.view.View.GONE);
        LinearLayout controls = row(panel);
        scan = button(controls, "Scan USB", () -> withPermission(() -> capture.scanUsb()));
        start = button(controls, "Open preview", this::openPreview);
        scan.setVisibility(android.view.View.GONE);
        hotspotButton = button(row(panel), "Connect GDL_LORA", this::chooseHotspot);
        show(hotspotButton, false);
        LinearLayout network = row(panel);
        findCanon = button(network, "Discover SX", this::findCanon);
        canonAddress = button(network, "Camera address", this::editCanonAddress);
        findCanon.setVisibility(android.view.View.GONE);
        canonAddress.setVisibility(android.view.View.GONE);
        limit = button(row(panel), "", this::editLimit);
        updateLimitText();
        LinearLayout recording = row(panel);
        record = button(recording, "Record", this::recordSelected);
        stop = button(recording, "Stop recording", this::stopSelected);
        LinearLayout results = row(panel);
        play = button(results, "Play last MP4", this::playLast);
        button(results, "Share log", () -> worker.post(() -> {
            String log = capture.readLog();
            runOnUiThread(() -> shareLog(log));
        }));
        button(row(panel), "Open log folder", this::openLogFolder);
        status = new TextView(this);
        status.setTextSize(13);
        status.setTextIsSelectable(true);
        panel.addView(status);
        record.setEnabled(false);
        stop.setEnabled(false);
        play.setEnabled(false);
        start.setEnabled(false);

        input.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                if (selectedInput == position) return;
                selectedInput = position;
                hdmi = position == 1;
                boolean wifi = isCanon();
                start.setEnabled(false);
                record.setEnabled(false);
                stop.setEnabled(false);
                status.setText("");
                show(mode, hdmi);
                show(scan, hdmi);
                show(start, !wifi);
                show(findCanon, wifi);
                show(hotspotButton, wifi);
                if (!wifi) pendingCameraPicker = null;
                show(canonAddress, wifi);
                show(play, !wifi);
                show(canonPicture, wifi);
                preview.setAlpha(wifi ? 0f : 1f);
                updateLimitText();
                boolean usb = hdmi;
                worker.post(() -> {
                    if (!wifi) canon.disconnectHotspot();
                    capture.selectInput(usb);
                    if (wifi) canon.show();
                });
                if (usb && hasPermission()) withPermission(() -> capture.scanUsb());
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
                previewSurface = new Surface(texture);
                Surface surface = previewSurface;
                worker.post(() -> capture.setPreviewSurface(surface));
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {}
            @Override public void onSurfaceTextureUpdated(SurfaceTexture t) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                Surface old = previewSurface;
                previewSurface = null;
                worker.post(() -> {
                    capture.setPreviewSurface(null);
                    if (old != null) old.release();
                    texture.release();
                });
                return false;
            }
        });
        setContentView(root);
    }

    private LinearLayout row(LinearLayout panel) {
        LinearLayout row = new LinearLayout(this);
        panel.addView(row);
        return row;
    }

    private Button button(LinearLayout row, String text, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setOnClickListener(view -> action.run());
        row.addView(button, new LinearLayout.LayoutParams(0, dp(46), 1));
        return button;
    }

    private ArrayAdapter<?> adapter(List<?> values) {
        ArrayAdapter<?> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return adapter;
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void withPermission(Runnable action) {
        if (hasPermission()) {
            worker.post(() -> {
                capture.cameraPermission(true);
                action.run();
            });
        } else if (!permissionPending) {
            permissionPending = true;
            worker.post(() -> capture.cameraPermissionRequested());
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == WIFI_PERMISSION) {
            if (isCanon() && hasWifiPermission()) showHotspotDialog();
            else if (isCanon()) Toast.makeText(this, "Allow Wi-Fi access to connect to the hotspot", Toast.LENGTH_LONG).show();
            return;
        }
        if (request != CAMERA_PERMISSION) return;
        permissionPending = false;
        if (isCanon()) return;
        if (hasPermission()) {
            if (hdmi) withPermission(() -> capture.scanUsb());
            else openPreview();
        } else {
            worker.post(() -> capture.cameraPermission(false));
        }
    }

    private void openPreview() {
        Capture.Mode selected = mode.getSelectedItem() instanceof Capture.Mode value ? value : null;
        boolean usb = hdmi;
        withPermission(() -> {
            if (usb && selected != null) capture.openUsbPreview(selected);
            if (!usb) capture.openRearPreview();
        });
    }

    private void render(Capture.State state) {
        if (isDestroyed() || isCanon() || state.hdmi() != hdmi) return;
        latest = state;
        if (!modes.equals(state.modes())) {
            modes = state.modes();
            mode.setAdapter(adapter(modes.isEmpty() ? List.of("Scan USB to list modes") : modes));
            if (!modes.isEmpty()) mode.setSelection(modes.indexOf(state.defaultMode()));
        }
        status.setText(state.status() + cycleStatus());
        boolean idle = !cycleState.active() && !state.recording() && !playing;
        input.setEnabled(idle);
        limit.setEnabled(idle);
        mode.setEnabled(idle && !modes.isEmpty());
        scan.setEnabled(idle);
        start.setEnabled(state.hasSurface() && idle && (!hdmi || !modes.isEmpty()));
        record.setEnabled(state.canRecord() && idle);
        stop.setEnabled(cycleState.active() || state.recording());
        play.setEnabled(state.lastClip() != null && idle);
        fitPreview();
    }

    private static void show(android.view.View view, boolean visible) {
        view.setVisibility(visible ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private boolean isCanon() { return selectedInput == 2; }

    private long limitMs() {
        return limits.getLong("input_" + selectedInput, 300_000);
    }

    private void renderCurrentInput() {
        if (isDestroyed()) return;
        if (isCanon()) renderCanon();
        else if (latest != null) render(latest);
    }

    private String cycleStatus() {
        return cycleState.active() && cycleState.restartInMs() >= 0
                ? "\nNext clip in " + Capture.formatTime(cycleState.restartInMs()) : "";
    }

    private long delayMs() {
        return limits.getLong("delay_" + selectedInput, 60_000);
    }

    private String inputName() {
        return switch (selectedInput) {
            case 1 -> "hdmi";
            case 2 -> "canon_wifi";
            default -> "phone_rear";
        };
    }

    private void updateLimitText() {
        limit.setText("Clip " + Capture.formatTime(limitMs()) + " · Wait " + Capture.formatTime(delayMs()));
    }

    private EditText durationField(LinearLayout fields, String label, long millis) {
        TextView title = new TextView(this);
        title.setText(label);
        fields.addView(title);
        EditText value = new EditText(this);
        value.setSingleLine();
        value.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        value.setText(java.math.BigDecimal.valueOf(millis / 60_000.0).stripTrailingZeros().toPlainString());
        fields.addView(value);
        return value;
    }

    private Long parseMinutes(EditText field, double minimum) {
        try {
            double minutes = Double.parseDouble(field.getText().toString().trim());
            if (!(minutes >= minimum && minutes <= 1440)) throw new NumberFormatException();
            return Math.round(minutes * 60_000);
        } catch (NumberFormatException error) {
            field.setError("Enter " + (minimum == 0 ? "0" : "0.1") + " to 1440 minutes");
            return null;
        }
    }

    private void editLimit() {
        int source = selectedInput;
        String name = inputName();
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), 0);
        EditText clip = durationField(fields, "Clip length (minutes)", limitMs());
        EditText delay = durationField(fields, "Restart delay (minutes)", delayMs());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Recording cycle").setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Long clipMs = parseMinutes(clip, 0.1);
            Long wait = parseMinutes(delay, 0);
            if (clipMs == null || wait == null) return;
            limits.edit().putLong("input_" + source, clipMs).putLong("delay_" + source, wait).apply();
            worker.post(() -> capture.log("cycle_settings_saved", "input=" + name
                    + " limit_ms=" + clipMs + " delay_ms=" + wait));
            updateLimitText();
            dialog.dismiss();
        });
    }

    private void recordSelected() {
        long cap = limitMs(), wait = delayMs();
        boolean wifi = isCanon();
        String name = inputName();
        cycleState = new ClipCycle.State(true, -1);
        renderCurrentInput();
        worker.post(() -> cycle.start(name, cap, wait, () -> {
            if (wifi) {
                canon.start(cap);
                return canon.clipRunning();
            }
            capture.record(cap);
            return capture.clipRunning();
        }));
    }

    private void stopSelected() {
        boolean wifi = isCanon();
        String name = inputName();
        stop.setEnabled(false);
        worker.post(() -> {
            capture.log("cycle_stop_pressed", "input=" + name);
            cycle.cancel("manual stop");
            if (wifi) canon.stop("manual stop");
            else capture.stopRecording("manual stop");
        });
    }

    private boolean hasWifiPermission() {
        String required = android.os.Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
        return checkSelfPermission(required) == PackageManager.PERMISSION_GRANTED;
    }

    private void chooseHotspot() {
        if (canonState == null) return;
        if (canonState.wifiConnected() || canonState.wifiConnecting()) {
            worker.post(canon::disconnectHotspot);
            return;
        }
        if (hasWifiPermission()) showHotspotDialog();
        else requestPermissions(android.os.Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}
                : new String[]{Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION},
                WIFI_PERMISSION);
    }

    private void showHotspotDialog() {
        HotspotSettings current = HotspotSettings.cached(hotspotPrefs);
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(4), dp(20), 0);
        EditText ssid = new EditText(this);
        ssid.setSingleLine();
        ssid.setHint("Hotspot Wi-Fi name");
        ssid.setText(current.name());
        fields.addView(ssid);
        List<String> choices = List.of("WPA2", "WPA3", "Open network");
        Spinner security = new Spinner(this);
        security.setAdapter(adapter(choices));
        fields.addView(security);
        EditText password = new EditText(this);
        password.setSingleLine();
        password.setHint("Hotspot Wi-Fi password");
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setText(current.password());
        fields.addView(password);
        security.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                show(password, position != 2);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        int saved = choices.indexOf(hotspotPrefs.getString("security", current.password().isEmpty() ? "Open network" : "WPA2"));
        security.setSelection(Math.max(0, saved));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Connect to hotspot")
                .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Connect", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String protection = choices.get(security.getSelectedItemPosition());
            String name = ssid.getText().toString();
            String pass = "Open network".equals(protection) ? "" : password.getText().toString();
            int nameBytes = name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (nameBytes < 1 || nameBytes > 32) {
                ssid.setError("Enter a 1–32 byte Wi-Fi name");
                return;
            }
            if (!"Open network".equals(protection) && !pass.matches("[ -~]{8,63}")) {
                password.setError("Enter the 8–63 character Wi-Fi password");
                return;
            }
            HotspotSettings selected = new HotspotSettings(name, pass);
            selected.cache(hotspotPrefs);
            hotspotPrefs.edit().putString("security", protection).apply();
            dialog.dismiss();
            worker.post(() -> canon.connectHotspot(selected, protection, this::presentCameras));
        });
    }

    private void findCanon() {
        CanonRecorder.State state = canonState;
        if (state == null) return;
        if (state.discovering()) worker.post(canon::cancelDiscovery);
        else runCanonDiscovery(state.address(), state.port(), false);
    }

    private void editCanonAddress() {
        CanonRecorder.State state = canonState;
        if (state == null) return;
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), 0, dp(20), 0);
        EditText host = new EditText(this);
        host.setSingleLine(true);
        host.setHint("Camera IPv4 address");
        host.setText(state.address());
        fields.addView(host);
        EditText port = new EditText(this);
        port.setHint("CCAPI port");
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        port.setText(Integer.toString(state.port()));
        fields.addView(port);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Camera address")
                .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Check camera", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String address = host.getText().toString().trim();
            if (!CanonDiscovery.ipv4(address)) {
                host.setError("Enter a camera IPv4 address");
                return;
            }
            int number;
            try {
                number = Integer.parseInt(port.getText().toString());
                if (number < 1 || number > 65535) throw new NumberFormatException();
            } catch (NumberFormatException error) {
                port.setError("Enter a port from 1 to 65535");
                return;
            }
            dialog.dismiss();
            runCanonDiscovery(address, number, true);
        });
    }

    private void runCanonDiscovery(String address, int port, boolean direct) {
        worker.post(() -> canon.find(address, port, direct, found -> presentCameras(found, port)));
    }

    private void presentCameras(List<CanonDiscovery.Device> found) {
        runOnUiThread(() -> {
            if (canonState != null) presentCameras(found, canonState.port());
        });
    }

    private void presentCameras(List<CanonDiscovery.Device> found, int port) {
        runOnUiThread(() -> {
            if (!isCanon() || isDestroyed() || found.isEmpty()) return;
            Runnable showPicker = () -> {
                if (!isCanon() || isDestroyed() || canonState == null || !canonState.wifiConnected()) return;
                String[] labels = found.stream().map(CanonDiscovery.Device::label).toArray(String[]::new);
                new AlertDialog.Builder(this).setTitle("Select PowerShot SX").setItems(labels,
                        (dialog, index) -> worker.post(() -> canon.select(found.get(index), port)))
                        .setNegativeButton("Cancel", null).show();
            };
            if (paused) pendingCameraPicker = showPicker;
            else showPicker.run();
        });
    }

    private void renderCanon() {
        if (canonState == null) return;
        var state = canonState;
        status.setText("Hotspot  " + state.wifiStatus() + "\n" + state.message() + cycleStatus());
        boolean idle = !cycleState.active() && !state.busy();
        input.setEnabled(idle);
        record.setEnabled(state.canRecord() && idle);
        stop.setEnabled(cycleState.active() || state.canStop());
        limit.setEnabled(idle);
        findCanon.setText(state.discovering() ? "Cancel search" : "Discover SX");
        findCanon.setEnabled(state.wifiConnected() && idle);
        canonAddress.setEnabled(state.wifiConnected() && idle && !state.discovering());
        hotspotButton.setEnabled(idle || !state.wifiConnected() && !state.wifiConnecting());
        hotspotButton.setText(state.wifiConnecting() ? "Cancel connection"
                : state.wifiConnected() ? "Disconnect hotspot" : "Connect " + HotspotSettings.cached(hotspotPrefs).name());
    }

    private void fitPreview() {
        if (picture.getWidth() == 0 || picture.getHeight() == 0) return;
        int width = picture.getWidth(), height = picture.getHeight();
        double aspect = latest != null && latest.width() > 0
                ? (double) latest.width() / latest.height() : 16.0 / 9;
        if ((double) width / height > aspect) width = Math.max(1, (int) (height * aspect));
        else height = Math.max(1, (int) (width / aspect));
        var layout = (FrameLayout.LayoutParams) preview.getLayoutParams();
        if (layout.width != width || layout.height != height) {
            layout.width = width;
            layout.height = height;
            preview.setLayoutParams(layout);
        }
    }

    private void playLast() {
        Uri clip = latest == null ? null : latest.lastClip();
        if (clip == null || playing) return;
        playing = true;
        render(latest);
        worker.post(() -> {
            capture.stopPreview("playback");
            runOnUiThread(() -> {
                if (paused || isDestroyed()) {
                    playing = false;
                    return;
                }
                showPlayer(clip);
            });
        });
    }

    private void showPlayer(Uri clip) {
        VideoView video = new VideoView(this);
        FrameLayout container = new FrameLayout(this);
        container.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        playerDialog = new AlertDialog.Builder(this).setView(container)
                .setPositiveButton("Close", null).create();
        playerDialog.setOnDismissListener(dialog -> {
            video.stopPlayback();
            playerDialog = null;
            playing = false;
            if (latest != null) render(latest);
        });
        MediaController controls = new MediaController(this);
        video.setMediaController(controls);
        video.setOnPreparedListener(player -> {
            String details = "duration_ms=" + player.getDuration() + " width=" + player.getVideoWidth()
                    + " height=" + player.getVideoHeight();
            worker.post(() -> capture.playbackEvent("playback_prepared", details));
        });
        video.setOnInfoListener((player, what, extra) -> {
            if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START)
                worker.post(() -> capture.playbackEvent("playback_first_frame", ""));
            return false;
        });
        video.setOnErrorListener((player, what, extra) -> {
            worker.post(() -> capture.playbackError(what, extra));
            Toast.makeText(this, "MP4 playback failed", Toast.LENGTH_LONG).show();
            return true;
        });
        playerDialog.show();
        playerDialog.getWindow().setLayout(-1, -1);
        video.setVideoURI(clip);
        video.start();
    }

    private void openLogFolder() {
        Uri folder = android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:" + DownloadLog.DIRECTORY);
        Intent files = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, folder);
        try {
            startActivityForResult(files, OPEN_LOG);
        } catch (android.content.ActivityNotFoundException unavailable) {
            Toast.makeText(this, "Logs are in Downloads / S26 Video Test / logs", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != OPEN_LOG || result != RESULT_OK || data == null || data.getData() == null) return;
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(data.getData(), "text/plain")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (android.content.ActivityNotFoundException unavailable) {
            Toast.makeText(this, "Open the JSONL file from My Files or use Share log", Toast.LENGTH_LONG).show();
        }
    }

    private void shareLog(String log) {
        if (isDestroyed()) return;
        try {
            java.io.File folder = new java.io.File(getCacheDir(), "diagnostics");
            java.nio.file.Files.createDirectories(folder.toPath());
            java.io.File file = new java.io.File(folder, "S26-Video-Test.log.txt");
            java.nio.file.Files.write(file.toPath(), log.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Uri attachment = androidx.core.content.FileProvider.getUriForFile(this,
                    getPackageName() + ".diagnostics", file);
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "S26 Video Test diagnostics");
            send.putExtra(Intent.EXTRA_STREAM, attachment);
            send.setClipData(android.content.ClipData.newRawUri("Diagnostics", attachment));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share diagnostics"));
        } catch (java.io.IOException | IllegalArgumentException failure) {
            android.util.Log.e("S26VideoTest", "Could not share log", failure);
            Toast.makeText(this, "Could not attach diagnostic log", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onStart() {
        super.onStart();
        paused = false;
        if (pendingCameraPicker != null) {
            Runnable picker = pendingCameraPicker;
            pendingCameraPicker = null;
            picker.run();
        }
    }

    @Override protected void onStop() {
        super.onStop();
        paused = true;
        if (playerDialog != null) playerDialog.dismiss();
        worker.post(() -> {
            cycle.cancel("app backgrounded");
            canon.cancelDiscovery();
            canon.stop("app backgrounded");
            capture.stopPreview("app backgrounded");
        });
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        worker.post(() -> {
            cycle.cancel("app closed");
            capture.close();
            canon.close(captureThread::quitSafely);
        });
    }
}








