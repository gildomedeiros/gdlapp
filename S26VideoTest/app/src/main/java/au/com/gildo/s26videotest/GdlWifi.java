package au.com.gildo.s26videotest;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Handler;
import java.io.IOException;
import java.net.Inet4Address;

final class GdlWifi {
    private static final int REQUEST_TIMEOUT_MS = 45_000;
    private final ConnectivityManager manager;
    private final Handler worker;
    private final Runnable changed;
    private ConnectivityManager.NetworkCallback callback;
    private volatile Network network;
    private boolean connecting;
    private String status = "Disconnected";

    GdlWifi(ConnectivityManager manager, Handler worker, Runnable changed) {
        this.manager = manager;
        this.worker = worker;
        this.changed = changed;
    }

    boolean connecting() { return connecting; }
    boolean connected() { return network != null; }
    String status() { return status; }

    Network route() throws IOException {
        Network selected = network;
        if (selected == null) throw new IOException("Connect to the GDL hotspot first");
        return selected;
    }

    void request(HotspotSettings settings, String security) {
        release();
        String ssid = settings.name();
        try {
            WifiNetworkSpecifier.Builder wifi = new WifiNetworkSpecifier.Builder().setSsid(ssid);
            if ("WPA2".equals(security)) wifi.setWpa2Passphrase(settings.password());
            else if ("WPA3".equals(security)) wifi.setWpa3Passphrase(settings.password());
            NetworkRequest request = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(wifi.build()).build();
            callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onLinkPropertiesChanged(Network available, LinkProperties properties) {
                    if (callback != this || available.equals(network)) return;
                    boolean ipv4 = properties.getLinkAddresses().stream()
                            .anyMatch(address -> address.getAddress() instanceof Inet4Address);
                    if (!ipv4) return;
                    network = available;
                    update(false, "Connected · " + ssid);
                }

                @Override public void onLost(Network lost) {
                    if (callback != this || !lost.equals(network)) return;
                    network = null;
                    update(false, "Connection lost · " + ssid);
                }

                @Override public void onUnavailable() {
                    if (callback != this) return;
                    callback = null;
                    network = null;
                    update(false, "Unavailable or denied · " + ssid);
                }
            };
            update(true, "Connecting · " + ssid);
            manager.requestNetwork(request, callback, worker, REQUEST_TIMEOUT_MS);
        } catch (SecurityException failure) {
            release();
            update(false, "Wi-Fi permission required");
        } catch (IllegalArgumentException failure) {
            release();
            update(false, "Check the hotspot name and password");
        } catch (RuntimeException failure) {
            release();
            update(false, "Wi-Fi connection request failed");
        }
    }

    void release() {
        ConnectivityManager.NetworkCallback previous = callback;
        callback = null;
        network = null;
        connecting = false;
        status = "Disconnected";
        if (previous != null) try {
            manager.unregisterNetworkCallback(previous);
        } catch (IllegalArgumentException ignored) {
            // A timed-out request may already have been removed by Android.
        }
    }

    private void update(boolean pending, String description) {
        connecting = pending;
        status = description;
        changed.run();
    }
}

