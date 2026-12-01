package au.com.gildo.s26videotest;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class CanonRecorder {
    private static final String RECORD = "/shooting/control/recbutton";
    private static final long RETRY_MS = 3000;
    private static final int MAX_STOP_ATTEMPTS = 5;

    record State(String message, String address, int port, boolean discovering,
                 boolean canRecord, boolean canStop, boolean busy,
                 String wifiStatus, boolean wifiConnected, boolean wifiConnecting) {}
    private record Target(CanonDiscovery.Link link, CanonDiscovery.Device device, int port) {}
    private final ConnectivityManager networks;
    private final GdlWifi wifi;
    private Consumer<List<CanonDiscovery.Device>> afterConnect;
    private final SharedPreferences prefs;
    private final Handler worker;
    private final Consumer<State> observer;
    private final BiConsumer<String, String> log;
    private final BiConsumer<String, Boolean> clipFinished;
    private final ExecutorService discovery = Executors.newSingleThreadExecutor();
    private Future<?> search;
    private int generation, port, stopAttempts;
    private String address, message = "Connect to the GDL hotspot to find the camera.";
    private Target recording;
    private boolean starting, stopPending, stopUnconfirmed, closing;
    private long started, deadline;
    private Runnable shutdown;

    CanonRecorder(Context context, Handler worker, Consumer<State> observer, BiConsumer<String, String> log,
                  BiConsumer<String, Boolean> clipFinished) {
        networks = context.getSystemService(ConnectivityManager.class);
        prefs = context.getSharedPreferences("canon", Context.MODE_PRIVATE);
        address = prefs.getString("address", "");
        port = prefs.getInt("port", 8080);
        if (!address.isEmpty()) message = "Saved camera · " + address + ":" + port;
        this.worker = worker;
        this.observer = observer;
        this.log = log;
        this.clipFinished = clipFinished;
        wifi = new GdlWifi(networks, worker, this::wifiChanged);
    }

    void show() { publish(); }

    void connectHotspot(HotspotSettings settings, String security, Consumer<List<CanonDiscovery.Device>> result) {
        if (closing || wifi.connecting() || wifi.connected()) return;
        afterConnect = result;
        log.accept("canon_wifi_requested", "ssid=" + settings.name());
        wifi.request(settings, security);
    }

    void disconnectHotspot() {
        if (recording != null || starting) return;
        afterConnect = null;
        cancelDiscovery();
        wifi.release();
        log.accept("canon_wifi_released", "");
        publish();
    }

    private void wifiChanged() {
        log.accept("canon_wifi_state", wifi.status());
        if (wifi.connected()) {
            Consumer<List<CanonDiscovery.Device>> result = afterConnect;
            afterConnect = null;
            if (recording != null && stopUnconfirmed && !closing) stop("hotspot reconnected");
            else if (result != null && !closing) find(address, port, false, result);
        } else if (!wifi.connecting()) {
            afterConnect = null;
            cancelDiscovery();
            clipFinished.accept("hotspot disconnected", false);
            if (recording != null && !stopUnconfirmed) stop("hotspot disconnected");
        }
        publish();
    }

    void find(String host, int requestedPort, boolean direct,
              Consumer<List<CanonDiscovery.Device>> result) {
        if (recording != null || closing || search != null || !wifi.connected()) return;
        int attempt = ++generation;
        message = direct ? "Checking camera at " + host : "Discovering PowerShot SX on local Wi-Fi…";
        log.accept("canon_discovery_start", "saved=" + host + " port=" + requestedPort + " direct=" + direct);
        search = discovery.submit(() -> {
            try {
                CanonDiscovery.Link link = CanonDiscovery.selectLink(networks, wifi.route(), host);
                List<CanonDiscovery.Device> found = direct
                        ? List.of(CanonDiscovery.identify(link, host, requestedPort))
                        : CanonDiscovery.find(link, host, requestedPort, () -> !Thread.currentThread().isInterrupted());
                worker.post(() -> {
                    if (attempt != generation || closing) return;
                    search = null;
                    message = found.isEmpty() ? "No PowerShot SX responded" : "Select a discovered camera";
                    log.accept("canon_discovery_result", "link=" + link.local().getHostAddress() + "/"
                            + link.prefix() + " matches=" + found);
                    publish();
                    result.accept(found);
                });
            } catch (Exception failure) {
                worker.post(() -> {
                    if (attempt != generation || closing) return;
                    search = null;
                    message = "Discovery failed · " + failure.getMessage();
                    log.accept("canon_discovery_error", failure.toString());
                    publish();
                });
            }
        });
        publish();
    }

    void cancelDiscovery() {
        if (search == null) return;
        generation++;
        search.cancel(true);
        search = null;
        message = "Discovery cancelled";
        log.accept("canon_discovery_cancelled", "");
        publish();
    }

    void select(CanonDiscovery.Device device, int selectedPort) {
        if (recording != null || closing) return;
        address = device.address();
        port = selectedPort;
        prefs.edit().putString("address", address).putInt("port", port).apply();
        message = "Ready · " + device.label() + ":" + port;
        log.accept("canon_selected", device.label() + ":" + port);
        publish();
    }

    boolean clipRunning() { return recording != null && !stopPending && !stopUnconfirmed; }

    void start(long limitMs) {
        if (closing || search != null || recording != null || address.isEmpty() || !wifi.connected()) {
            publish();
            return;
        }
        starting = true;
        message = "Starting Canon recording…";
        publish();
        try {
            CanonDiscovery.Link link = CanonDiscovery.selectLink(networks, wifi.route(), address);
            CanonDiscovery.Device device = CanonDiscovery.identify(link, address, port);
            Target target = new Target(link, device, port);
            started = SystemClock.elapsedRealtime();
            deadline = started + limitMs;
            log.accept("canon_record_requested", "target=" + device.label() + ":" + port + " limit_ms=" + limitMs);
            try {
                try {
                    send(target, RECORD, "start");
                } catch (HttpError error) {
                    if (error.code != 503 || !error.detail.equalsIgnoreCase("Mode not supported")) throw error;
                    send(target, "/shooting/control/moviemode", "on");
                    started = SystemClock.elapsedRealtime();
                    deadline = started + limitMs;
                    send(target, RECORD, "start");
                }
            } catch (IOException error) {
                if (error instanceof StartUnconfirmed) {
                    recording = target;
                    log.accept("canon_start_unconfirmed", error.toString());
                    stop("unconfirmed Record command");
                    return;
                }
                throw error;
            }
            recording = target;
            log.accept("canon_record_acknowledged", "destination=camera_SD_card");
            tick(target);
        } catch (IOException | RuntimeException error) {
            message = "Canon Record failed · " + error.getMessage();
            log.accept("canon_record_error", error.toString());
            publish();
        } finally {
            starting = false;
            publish();
        }
    }

    private void tick(Target target) {
        if (recording != target || stopPending || stopUnconfirmed) return;
        long remaining = deadline - SystemClock.elapsedRealtime();
        if (remaining <= 0) {
            stop(ClipCycle.LIMIT_REACHED);
            return;
        }
        message = "Recording on camera SD card · " + Capture.formatTime(remaining) + " remaining";
        publish();
        worker.postDelayed(() -> tick(target), Math.min(1000, remaining));
    }

    void stop(String reason) {
        if (recording == null || stopPending) return;
        stopPending = true;
        stopUnconfirmed = false;
        stopAttempts = 0;
        message = "Stopping Canon · " + reason;
        log.accept("canon_stop_requested", "reason=" + reason + " elapsed_ms=" + (SystemClock.elapsedRealtime() - started));
        publish();
        attemptStop(reason);
    }

    private void attemptStop(String reason) {
        stopAttempts++;
        try {
            try {
                Network route = wifi.route();
                if (!route.equals(recording.link().network())) {
                    CanonDiscovery.Link newLink = CanonDiscovery.selectLink(networks, route, recording.device().address());
                    CanonDiscovery.Device device = CanonDiscovery.identify(newLink, recording.device().address(), recording.port());
                    if (!device.identity().equals(recording.device().identity()))
                        throw new IOException("The camera identity changed after reconnecting");
                    recording = new Target(newLink, device, recording.port());
                }
                send(recording, RECORD, "stop");
            } catch (HttpError error) {
                if (error.code != 400 || !error.detail.equalsIgnoreCase("Invalid parameter")) throw error;
                log.accept("canon_stop_already_idle", error.toString());
            }
            recording = null;
            stopPending = false;
            message = "Canon stopped · " + reason + ". Check the camera SD card.";
            log.accept("canon_stop_acknowledged", "reason=" + reason + " destination=camera_SD_card");
            publish();
            clipFinished.accept(reason, true);
            finishClose();
        } catch (IOException | RuntimeException failure) {
            log.accept("canon_stop_error", "attempt=" + stopAttempts + " " + failure);
            if (stopAttempts < MAX_STOP_ATTEMPTS) {
                message = "Canon Stop unconfirmed · retrying (" + stopAttempts + "/" + MAX_STOP_ATTEMPTS + ")";
                publish();
                worker.postDelayed(() -> attemptStop(reason), RETRY_MS);
            } else {
                stopPending = false;
                stopUnconfirmed = true;
                message = "Canon Stop unconfirmed · tap Stop again or stop on the camera.";
                publish();
                clipFinished.accept("Canon Stop unconfirmed", false);
                finishClose();
            }
        }
    }

    void close(Runnable done) {
        closing = true;
        shutdown = done;
        cancelDiscovery();
        discovery.shutdownNow();
        if (recording != null) stop("app closed");
        else finishClose();
    }

    private void finishClose() {
        if (shutdown != null) {
            wifi.release();
            shutdown.run();
        }
    }

    private void publish() {
        observer.accept(new State(message, address, port, search != null,
                wifi.connected() && !starting && recording == null && search == null && !address.isEmpty(),
                recording != null && !stopPending, starting || recording != null,
                wifi.status(), wifi.connected(), wifi.connecting()));
    }

    private void send(Target target, String endpoint, String action) throws IOException {
        URL url = new URL("http://" + target.device().address() + ":" + target.port() + "/ccapi/ver100" + endpoint);
        HttpURLConnection connection = (HttpURLConnection) target.link().network().openConnection(url, Proxy.NO_PROXY);
        byte[] body = ("{\"action\":\"" + action + "\"}").getBytes(StandardCharsets.UTF_8);
        long request = SystemClock.elapsedRealtime();
        boolean bodyAttempted = false;
        try {
            connection.setConnectTimeout(2000);
            connection.setReadTimeout(2500);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setFixedLengthStreamingMode(body.length);
            connection.setDoOutput(true);
            try (OutputStream output = connection.getOutputStream()) {
                bodyAttempted = true;
                output.write(body);
            }
            int code = connection.getResponseCode();
            log.accept("canon_http", "endpoint=" + endpoint + " action=" + action + " status=" + code
                    + " elapsed_ms=" + (SystemClock.elapsedRealtime() - request));
            if (code < 200 || code >= 300) throw new HttpError(code, readDetail(connection.getErrorStream()));
        } catch (IOException error) {
            if ("start".equals(action) && bodyAttempted && !(error instanceof HttpError))
                throw new StartUnconfirmed(error);
            throw error;
        } finally {
            connection.disconnect();
        }
    }

    private static String readDetail(InputStream input) {
        if (input == null) return "";
        try (input) {
            byte[] bytes = new byte[2048];
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            for (int read; body.size() < 4096 && (read = input.read(bytes)) >= 0; )
                body.write(bytes, 0, read);
            return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8)).optString("message").trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static final class StartUnconfirmed extends IOException {
        StartUnconfirmed(IOException cause) { super(cause); }
    }

    private static final class HttpError extends IOException {
        final int code;
        final String detail;
        HttpError(int code, String detail) {
            super("HTTP " + code + (detail.isEmpty() ? "" : " · " + detail));
            this.code = code;
            this.detail = detail;
        }
    }
}





