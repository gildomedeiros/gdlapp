package com.gdl.loratester;

import java.io.ByteArrayOutputStream;
import java.util.function.BiConsumer;

final class Telemetry {
    final String kind;
    final long sequence, senderMs, receiverMissed;
    final double lat, lon, hdop;
    final int sats, rssi;
    final Long batteryMv;
    final long deviceId;
    final double snr;

    private Telemetry(String[] f) {
        kind = "GPS";
        sequence = unsigned(f[2]); senderMs = unsigned(f[3]);
        lat = number(f[4]); lon = number(f[5]);
        sats = Integer.parseInt(f[6]); hdop = number(f[7]);
        rssi = Integer.parseInt(f[8]); snr = number(f[9]); receiverMissed = unsigned(f[10]);
        deviceId = f.length == 13 ? unsigned(f[11]) : -1;
        batteryMv = batteryField(f, f.length == 13 ? 13 : 12);
        if (Math.abs(lat)>90 || Math.abs(lon)>180 || sats<0 || hdop<0 || rssi<-32768 || rssi>32767 || snr<-128 || snr>127)
            throw new IllegalArgumentException("Out-of-range telemetry");
    }
    static Telemetry parse(String line) {
        String[] f = line.split(",", -1);
        if ((f.length != 11 && f.length != 12 && f.length != 13) || !f[0].equals("RX") || !f[1].equals("GPS"))
            throw new IllegalArgumentException("Unrecognised or malformed reading");
        return new Telemetry(f);
    }
    static Long noFixBatteryMv(String line) {
        NoFix packet = NoFix.parse(line);
        return packet == null ? null : packet.batteryMv();
    }

    record NoFix(long sequence, long senderMs, long deviceId, Long batteryMv) {
        static NoFix parse(String line) {
            if (!line.startsWith("RAW,NOFIX,")) return null;
            String[] f = line.split(",", -1);
            if (f.length < 9 || f.length > 11) return null;
            return new NoFix(unsigned(f[2]), unsigned(f[3]), f.length == 11 ? unsigned(f[9]) : -1,
                    batteryField(f, f.length == 11 ? 11 : 10));
        }
    }

    private static Long batteryField(String[] fields, int fieldCount) {
        if (fields.length != fieldCount) return null;
        try {
            return unsigned(fields[fieldCount - 1]);
        } catch (IllegalArgumentException malformedBattery) {
            return null;
        }
    }

    record TapId(long deviceId, long bootId, long eventNumber) {}

    record Tap(String type, TapId id, long senderMs) {
        static Tap parse(String line) {
            String[] fields = line.split(",", -1);
            if (fields.length != 7 || !fields[0].equals("RX") || !fields[1].equals("EVENT")
                    || !(fields[2].equals("SINGLE_TAP") || fields[2].equals("DOUBLE_TAP")))
                throw new IllegalArgumentException("Unrecognised or malformed tap");

            long eventNumber = unsigned(fields[5]);
            if (eventNumber == 0) throw new IllegalArgumentException("Event numbering starts at 1");
            return new Tap(fields[2], new TapId(unsigned(fields[3]), unsigned(fields[4]), eventNumber),
                    unsigned(fields[6]));
        }
    }

    private static long unsigned(String s) {
        if (!s.matches("[0-9]+")) throw new IllegalArgumentException("Invalid integer");
        long n=Long.parseLong(s);
        if(n>4294967295L) throw new IllegalArgumentException("Integer exceeds sender range");
        return n;
    }
    private static double number(String s) {
        double n=Double.parseDouble(s);
        if(!Double.isFinite(n)) throw new IllegalArgumentException("Non-finite number");
        return n;
    }
    static final class Sequences {
        long high=-1, sender=-1, gaps=0, repeats=0, backwards=0, resets=0;
        String accept(Telemetry t) { return accept(t.sequence,t.senderMs); }

        String accept(long sequence,long senderMs) {
            if(high<0) { high=sequence; sender=senderMs; return "first"; }
            if(senderMs<sender && sequence<=high) {
                resets++; high=sequence; sender=senderMs; return "possible_restart_wrap_or_old_packet";
            }
            if(sequence==high) { repeats++; sender=Math.max(sender,senderMs); return "repeated_sequence"; }
            if(sequence<high) { backwards++; return "older_sequence"; }
            long missed=sequence-high-1;
            gaps+=missed; high=sequence; sender=senderMs;
            return missed>0 ? "sequence_gap:"+missed : "next";
        }
        void boundary() { high=-1; sender=-1; }
    }
    static final class Framer {
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private boolean fragmented;
        void feed(byte[] data, int length, BiConsumer<byte[],String> output) {
            for(int i=0;i<length;i++) {
                bytes.write(data[i]);
                if(data[i]=='\n') { output.accept(bytes.toByteArray(),fragmented?"fragment_end":"line"); bytes.reset(); fragmented=false; }
                else if(bytes.size()>=8192) { output.accept(bytes.toByteArray(),"oversized_fragment"); bytes.reset(); fragmented=true; }
            }
        }
        void finish(BiConsumer<byte[],String> output) {
            if(bytes.size()>0) output.accept(bytes.toByteArray(),"partial_line");
            bytes.reset(); fragmented=false;
        }
    }
}
