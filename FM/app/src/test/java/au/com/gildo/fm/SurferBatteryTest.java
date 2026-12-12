package au.com.gildo.fm;

import org.junit.Test;
import static org.junit.Assert.*;

public class SurferBatteryTest {
    private static final String GPS = "RX,GPS,42,22142,-28.07945,153.40157,18,0.7,-92,7.5,0";
    private static final String NOFIX = "RAW,NOFIX,15,8217,0,379,-92,7.5,0";

    private static SurferBattery receive(SurferBattery previous, String line, long time) {
        return previous.update(line.split(",", -1), time);
    }

    @Test public void noFixBeforeAnyPositionAndSubsequentGpsBothSupplyVoltage() {
        var battery = receive(SurferBattery.UNAVAILABLE, NOFIX + ",4218", 1000);
        assertEquals(ConnectionFlag.good("4.218 V"), battery.flag(1000));
        assertThrows(IllegalArgumentException.class, () -> LoRaTelemetry.parse(NOFIX + ",4218"));

        battery = receive(battery, GPS + ",4219", 2000);
        assertEquals(ConnectionFlag.good("4.219 V"), battery.flag(2000));
        var position = LoRaTelemetry.parse(GPS + ",4219");
        assertEquals(42, position.sequence);
        assertEquals(-28.07945, position.lat, 0);
        assertEquals(0, position.missed);
    }

    @Test public void taggedPacketsKeepBatteryLastAndReportDeviceIdOnlyAsMetadata() {
        var original = LoRaTelemetry.parse(GPS);
        var tagged = LoRaTelemetry.parse(GPS + ",1,4219");
        assertNull(original.deviceId);
        assertNull(LoRaTelemetry.parse(GPS + ",4219").deviceId);
        assertEquals(Long.valueOf(1), tagged.deviceId);
        assertEquals(1L, tagged.fields().get("deviceId"));
        assertEquals(original.sequence, tagged.sequence);
        assertEquals(original.missed, tagged.missed);
        assertEquals(original.satellites, tagged.satellites);
        assertEquals(ConnectionFlag.good("4.219 V"), receive(SurferBattery.UNAVAILABLE, GPS + ",1,4219", 1000).flag(1000));

        String nofix = "RAW,NOFIX,42,22400,0,379,-89,8.0,0,3,3490";
        assertEquals(Long.valueOf(3), LoRaTelemetry.deviceId(nofix.split(",", -1)));
        assertEquals(0, LoRaTelemetry.noFixSatellites(nofix.split(",", -1)));
        assertThrows(IllegalArgumentException.class, () -> LoRaTelemetry.parse(nofix));
        assertEquals(ConnectionFlag.failed("Low · 3.490 V"), receive(SurferBattery.UNAVAILABLE, nofix, 1100).flag(1100));
        assertNull(LoRaTelemetry.deviceId((NOFIX + ",3490").split(",", -1)));
        assertNull(LoRaTelemetry.deviceId(NOFIX.split(",", -1)));
        assertNull(LoRaTelemetry.parse(GPS + ",invalid,4219").deviceId);
        assertEquals(Long.valueOf(4294967295L), LoRaTelemetry.parse(GPS + ",4294967295,0").deviceId);
        assertEquals(ConnectionFlag.idle("Unavailable"), receive(SurferBattery.UNAVAILABLE, GPS + ",2,0", 1200).flag(1200));
    }

    @Test public void exactLowBoundaryAndUnavailableAreDistinct() {
        for (String record : new String[]{GPS, NOFIX}) {
            var normal = receive(SurferBattery.UNAVAILABLE, record + ",3500", 0);
            assertEquals(ConnectionFlag.good("3.500 V"), normal.flag(0));
            var low = receive(normal, record + ",3499", 100);
            assertEquals(ConnectionFlag.failed("Low · 3.499 V"), low.flag(100));
            for (String suffix : new String[]{",0", ",", ",invalid", ",-1"}) {
                assertEquals(ConnectionFlag.idle("Unavailable"), receive(low, record + suffix, 200).flag(200));
            }
        }
        assertEquals(42, LoRaTelemetry.parse(GPS + ",invalid").sequence);
    }

    @Test public void legacyMissedCounterNeverBecomesAVoltage() {
        var prior = receive(SurferBattery.UNAVAILABLE, GPS + ",4219", 0);
        for (String record : new String[]{GPS, NOFIX}) {
            String legacy = record.substring(0, record.lastIndexOf(',') + 1) + "4200";
            assertEquals(ConnectionFlag.idle("Unavailable"), receive(prior, legacy, 500).flag(500));
        }
        assertEquals(4200, LoRaTelemetry.parse(GPS.substring(0, GPS.lastIndexOf(',') + 1) + "4200").missed);
    }

    @Test public void otherRecordsDoNotChangeVoltageOrRefreshItsAge() {
        var reading = receive(SurferBattery.UNAVAILABLE, NOFIX + ",3600", 250);
        for (String other : new String[]{"", "GDL_LILYGO_READY", "RX,EVENT,SINGLE_TAP,1,7,42,183450",
                GPS + ",1,3600,9", "RAW,NOFIX,1", NOFIX + ",1,3600,9"}) {
            assertSame(reading, receive(reading, other, 2000));
        }
        assertEquals(ConnectionFlag.good("3.600 V"), reading.flag(10250));
        assertEquals(ConnectionFlag.idle("Unavailable"), reading.flag(10251));
    }
}
