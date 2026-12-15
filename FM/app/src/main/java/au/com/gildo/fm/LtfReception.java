package au.com.gildo.fm;

/** Diagnostic fields for one gpf_raw row. Never supplies a position to the tracker. */
record LtfReception(Long packet, Long senderMs, Integer rssi, Double snr,
                    Integer satellites, Double hdop, Long missed) {
    private static final LtfReception EMPTY = new LtfReception(null,null,null,null,null,null,null);

    static LtfReception read(String line, LoRaTelemetry fix) {
        if (fix != null) {
            // Replay and simulator fixes use synthetic signal values.
            if (line == null) return new LtfReception(fix.sequence,fix.senderMs,null,null,null,null,null);
            return new LtfReception(fix.sequence,fix.senderMs,fix.rssi,fix.snr,fix.satellites,fix.hdop,fix.missed);
        }
        if (line == null) return EMPTY;
        String[] f = line.trim().split(",",-1);
        // Read each available value independently, even if the position parser rejected a field.
        boolean noFix = LoRaTelemetry.isNoFixRecord(f);
        if (!noFix && !LoRaTelemetry.isGpsRecord(f)) return EMPTY;
        int signal = noFix ? 6 : 8;
        return new LtfReception(LoRaTelemetry.optionalCounter(f[2]), LoRaTelemetry.optionalCounter(f[3]),
            integer(f[signal],-32768,32767), decimal(f[signal+1],-128,127),
            integer(f[noFix ? 4 : 6],0,Integer.MAX_VALUE), noFix ? null : decimal(f[7],0,Double.MAX_VALUE),
            LoRaTelemetry.optionalCounter(f[signal+2]));
    }

    private static Integer integer(String text, int min, int max) {
        try {
            int value = Integer.parseInt(text);
            return value >= min && value <= max ? value : null;
        } catch (NumberFormatException invalid) { return null; }
    }

    private static Double decimal(String text, double min, double max) {
        try {
            double value = Double.parseDouble(text);
            return value >= min && value <= max ? value : null;
        } catch (NumberFormatException invalid) { return null; }
    }
}
