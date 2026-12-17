package dji.v5.ux.sample.showcase.defaultlayout.aiming;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/** Receives Loko Ground fixes, battery readings and gestures. This class has no DJI or flight-control interface. */
public final class LoRaTargetLocationSource {
    private final Context context;
    private final BiConsumer<String, String> diagnostic;
    // CAM3 v2.5: Full records bypass the coordinate-free minimal diagnostic path.
    private final FullSessionLog fullLog;
    private volatile LoRaInput input;
    private Run current;
    private static final class Run {
        volatile boolean running = true;
        volatile DatagramSocket socket;
    }
    public LoRaTargetLocationSource(Context context, BiConsumer<String, String> diagnostic, FullSessionLog fullLog) {
        this.context = context.getApplicationContext(); this.diagnostic = diagnostic; this.fullLog = fullLog;
        input = new LoRaInput(diagnostic, fullLog);
    }
    public synchronized void start() {
        if (current != null) return;
        input = new LoRaInput(diagnostic, fullLog);
        Run run = new Run(); current = run;
        Thread thread = new Thread(() -> receive(run), "cam3-lora-wifi");
        thread.setDaemon(true); thread.start();
    }
    public synchronized void stop() {
        Run run = current; current = null;
        if (run != null) { run.running = false; if (run.socket != null) run.socket.close(); }
        input.disconnected("LoRa monitoring stopped");
    }
    public AimingSession.Fix getLatestFix() { return input.currentFix(); }
    public LoRaTelemetry.Tap getLatestTap() { return input.latestTap(); }
    LoRaInput tapInput() { return input; }
    public String signalSummary() { return input.signalSummary(); }
    public String batterySummary() { return input.batterySummary(); }
    public String details() { return input.details(); }

    private synchronized boolean live(Run run) { return current == run && run.running; }
    private synchronized void connection(Run run, String value) {
        if (live(run)) input.disconnected(value);
    }
    private Network wifiNetwork() {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return network;
        }
        return null;
    }
    private void receive(Run run) {
        WifiManager.WifiLock lock = null;
        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            lock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "cam3:lora"); lock.acquire();
            InetAddress receiver = InetAddress.getByName("192.168.4.1");
            byte[] buffer = new byte[65535];
            while (live(run)) {
                Network network = wifiNetwork();
                if (network == null) {
                    connection(run, "Connect phone Wi-Fi to GDL_LORA");
                    Thread.sleep(500); continue;
                }
                try (DatagramSocket socket = new DatagramSocket(null)) {
                    run.socket = socket;
                    network.bindSocket(socket);
                    socket.bind(new InetSocketAddress(5005)); socket.setSoTimeout(500);
                    connection(run, "Waiting for Loko Ground on GDL_LORA");
                    diagnostic.accept("lora_connected", "Wi-Fi socket ready; receive=5005 control=5006");
                    long helloAt = -1;
                    while (live(run) && network.equals(wifiNetwork())) {
                        long now = SystemClock.elapsedRealtime();
                        if (helloAt < 0 || now - helloAt >= 5000) {
                            byte[] hello = "HELLO".getBytes(StandardCharsets.US_ASCII);
                            socket.send(new DatagramPacket(hello, hello.length, receiver, 5006)); helloAt = now;
                        }
                        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                        try { socket.receive(packet); } catch (SocketTimeoutException timeout) { continue; }
                        long receivedAt = SystemClock.elapsedRealtime();
                        if (!receiver.equals(packet.getAddress()) || packet.getPort() != 5006) continue;
                        // CAM3 v2.5: Preserve exact trusted-endpoint datagrams, including malformed records.
                        if (fullLog.enabled()) fullLog.record("lora_datagram", "receivedAtMs", receivedAt,
                                "byteCount", packet.getLength(), "rawBase64",
                                android.util.Base64.encodeToString(buffer, 0, packet.getLength(), android.util.Base64.NO_WRAP));
                        String message = new String(buffer, 0, packet.getLength(), StandardCharsets.US_ASCII);
                        handle(run, message, receivedAt);
                    }
                } catch (java.io.IOException error) {
                    if (live(run)) {
                        connection(run, "LoRa Wi-Fi unavailable; retrying (close lora_tester)");
                        diagnostic.accept("lora_connection_error", error.getClass().getSimpleName());
                        Thread.sleep(1000);
                    }
                } finally { run.socket = null; }
                connection(run, "LoRa Wi-Fi disconnected; reconnecting");
            }
        } catch (Exception error) {
            connection(run, "LoRa unavailable: " + error.getClass().getSimpleName());
            diagnostic.accept("lora_error", error.getClass().getSimpleName());
        } finally {
            if (lock != null && lock.isHeld()) lock.release();
            synchronized (this) { if (current == run) current = null; }
        }
    }
    private synchronized void handle(Run run, String message, long receivedAt) {
        if (live(run)) input.receive(message, receivedAt);
    }
}
