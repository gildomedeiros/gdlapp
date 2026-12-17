package dji.v5.ux.sample.showcase.defaultlayout.aiming;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;

/** One Loko Ground monitoring run. The Wi-Fi receiver writes, UI and aiming read snapshots. */
final class LoRaInput {
    private final BiConsumer<String, String> diagnostic;
    private final FullSessionLog fullLog;
    private final LoRaTelemetry.Tracker tracker = new LoRaTelemetry.Tracker();
    private final Set<String> seenTaps = new HashSet<>();
    // The Details snapshot alone would lose two distinct taps in one datagram.
    // Keep the fix that was available when each event arrived, including NOFIX.
    static final class ReceivedTap {
        final LoRaTelemetry.Tap tap;
        final long at, fixDevice, generation;
        final AimingSession.Fix fix;
        ReceivedTap(LoRaTelemetry.Tap tap,long at,AimingSession.Fix fix,long fixDevice,long generation) {
            this.tap=tap; this.at=at; this.fix=fix; this.fixDevice=fixDevice; this.generation=generation;
        }
    }
    private final ArrayDeque<ReceivedTap> taps = new ArrayDeque<>();
    private boolean tapOverflow;
    private long generation, fixDevice=-1;
    synchronized long drainTaps(ArrayDeque<ReceivedTap> out) {
        while (!taps.isEmpty()) out.addLast(taps.removeFirst());
        tapOverflow=false;
        return generation;
    }

    private synchronized void invalidateFix() {
        if (currentFix!=null) generation++;
        currentFix=null;
    }

    private volatile AimingSession.Fix currentFix;
    private AimingSession.Fix lastKnownFix;
    private volatile LoRaTelemetry.Tap latestTap;
    private volatile String voltage = "Unavailable";
    private volatile String status = "Connect phone Wi-Fi to GDL_LORA";
    private volatile String metrics = "";
    private volatile String signal = "";

    LoRaInput(BiConsumer<String, String> diagnostic, FullSessionLog fullLog) {
        this.diagnostic = diagnostic;
        this.fullLog = fullLog;
    }

    AimingSession.Fix currentFix() { return currentFix; }
    LoRaTelemetry.Tap latestTap() { return latestTap; }
    String signalSummary() { return signal; }
    String batterySummary() { return "Surfer battery: " + voltage; }

    String details() {
        LoRaTelemetry.Tap tap = latestTap;
        String gesture = tap == null ? "" : "\nLast gesture: "
                + (tap.gesture == LoRaTelemetry.Gesture.SINGLE_TAP ? "Single tap" : "Double tap")
                + " #" + tap.eventNumber;
        return status + "\n" + batterySummary() + gesture + (metrics.isEmpty() ? "" : "\n" + metrics);
    }

    void disconnected(String reason) {
        invalidateFix();
        lastKnownFix = null;
        voltage = "Unavailable";
        latestTap = null;
        signal = "";
        metrics = "";
        if (!status.equals(reason)) diagnostic.accept("lora_connection", reason);
        status = reason;
    }

    void receive(String datagram, long receivedAt) {
        for (String raw : datagram.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            try {
                if (line.equals("GDL_LILYGO_READY")) {
                    status = "Loko Ground connected";
                } else if (line.startsWith("RAW,NOFIX,")) {
                    noFix(LoRaTelemetry.NoFix.parse(line), receivedAt);
                } else if (line.startsWith("RX,EVENT,")) {
                    tap(LoRaTelemetry.Tap.parse(line), receivedAt);
                } else {
                    gps(LoRaTelemetry.parse(line), receivedAt);
                }
            } catch (IllegalArgumentException invalid) {
                // A malformed line must neither leak raw fields nor suppress the next record.
                diagnostic.accept("lora_rejected", invalid instanceof NumberFormatException
                        ? "Invalid numeric field; fix age unchanged" : invalid.getMessage());
            }
        }
    }

    private void updateBattery(long mv) {
        voltage = mv == 0 ? "Unavailable" : String.format(Locale.US, "%.3f V", mv / 1000.0);
    }

    private void noFix(LoRaTelemetry.NoFix packet, long receivedAt) {
        // Explicit loss still reaches VT immediately. Preserve the original fix and its age.
        invalidateFix();
        updateBattery(packet.batteryMv);
        status = "LoRa transmitter has no GPS fix";
        signal = "";
        metrics = lastKnownFix == null ? "" : "Last GPS sequence: " + lastKnownFix.sequence;
        if (fullLog.enabled()) {
            fullLog.record("lora_no_fix", "receivedAtMs", receivedAt, "sequence", packet.sequence,
                    "senderMs", packet.senderMs, "deviceId", packet.deviceId, "batteryMv", packet.batteryMv,
                    "lastFixAtMs", lastKnownFix == null ? null : lastKnownFix.time);
        } else {
            diagnostic.accept("lora_no_fix", "Target unavailable");
        }
    }

    private void tap(LoRaTelemetry.Tap tap, long receivedAt) {
        if (!seenTaps.add(tap.identity())) return;
        latestTap = tap;
        fullLog.record("lora_tap", "receivedAtMs", receivedAt, "gesture", tap.gesture.name(),
                "deviceId", tap.deviceId, "bootId", tap.bootId,
                "eventNumber", tap.eventNumber, "senderMs", tap.senderMs);
        synchronized (this) {
            if (tapOverflow) return;
            if (taps.size()<32) {
                taps.addLast(new ReceivedTap(tap,receivedAt,currentFix,fixDevice,generation));
                return;
            }
            // Drop the entire burst rather than acting on an incomplete pair.
            taps.clear();
            tapOverflow=true;
            generation++;
        }
        diagnostic.accept("lora_rejected","Tap buffer overflow");
    }

    private void gps(LoRaTelemetry packet, long receivedAt) {
        long prior = tracker.lastSequence();
        long gapsBefore = tracker.gaps;
        long restartsBefore = tracker.restarts;
        boolean accepted = tracker.accept(packet, receivedAt);
        if (accepted) {
            lastKnownFix = new AimingSession.Fix(packet.lat, packet.lon, Double.NaN, receivedAt,
                    packet.sequence, packet.senderMs);
            synchronized (this) {
                if (fixDevice!=packet.deviceId || tracker.restarts!=restartsBefore
                        || currentFix!=null && receivedAt-currentFix.time>3000) generation++;
                fixDevice=packet.deviceId;
                currentFix=lastKnownFix;
            }
            updateBattery(packet.batteryMv);
            signal = String.format(Locale.US, "RSSI %d; SNR %.1f", packet.rssi, packet.snr);
            status = "Receiving LoRa GPS";
        }
        long missing = tracker.gaps - gapsBefore;
        if (missing > 0) diagnostic.accept("lora_gap", "previous=" + prior + " received=" + packet.sequence
                + " missing=" + missing + " firstMissing=" + ((prior + 1) & 0xffffffffL)
                + " lastMissing=" + ((packet.sequence - 1) & 0xffffffffL));
        if (tracker.restarts != restartsBefore) diagnostic.accept("lora_restart", "sequence=" + packet.sequence);
        fullLog.record("lora_packet", "receivedAtMs", receivedAt, "sequence", packet.sequence,
                "senderMs", packet.senderMs, "latitude", packet.lat, "longitude", packet.lon,
                "satellites", packet.satellites, "hdop", packet.hdop, "rssi", packet.rssi, "snr", packet.snr,
                "receiverMissed", packet.missed, "deviceId", packet.deviceId, "batteryMv", packet.batteryMv,
                "accepted", accepted, "missingBefore", missing);
        if (currentFix != null) metrics = String.format(Locale.US,
                "RSSI %d dBm; SNR %.1f dB; satellites %d; HDOP %.2f%nSequence %d; gaps %d; repeats %d; older %d; restarts %d",
                packet.rssi, packet.snr, packet.satellites, packet.hdop, packet.sequence, tracker.gaps,
                tracker.repeats, tracker.older, tracker.restarts);
    }
}
