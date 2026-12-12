package au.com.gildo.fm;

import java.util.Locale;

/** Last surfer voltage from the live Loko receiver, independent of GPS fix validity. */
record SurferBattery(int millivolts, long receivedAt) {
    static final SurferBattery UNAVAILABLE = new SurferBattery(0, -1);
    private static final int LOW_MV = 3500;

    SurferBattery update(String[] fields, long now) {
        int fieldsWithoutBattery;
        if (LoRaTelemetry.isGpsRecord(fields)) {
            fieldsWithoutBattery = 11;
        } else if (LoRaTelemetry.isNoFixRecord(fields)) {
            fieldsWithoutBattery = 9;
        } else {
            return this;
        }
        if (fields.length == fieldsWithoutBattery) return UNAVAILABLE;
        try {
            int reading = Integer.parseInt(fields[fields.length - 1]);
            return reading > 0 ? new SurferBattery(reading, now) : UNAVAILABLE;
        } catch (NumberFormatException invalid) {
            return UNAVAILABLE;
        }
    }

    ConnectionFlag flag(long now) {
        if (millivolts == 0 || now - receivedAt > ConnectionFlag.RECEIVER_WINDOW_MS)
            return ConnectionFlag.idle("Unavailable");
        String voltage = String.format(Locale.US, "%.3f V", millivolts / 1000.0);
        return millivolts < LOW_MV ? ConnectionFlag.failed("Low · " + voltage) : ConnectionFlag.good(voltage);
    }
}
