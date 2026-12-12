package au.com.gildo.fm;

import org.junit.Test;
import static org.junit.Assert.*;

public class GpsConnectionFlagTest {
    @Test public void receiverTrafficAndGpsFreshnessAreIndependent() {
        var fix=new ConnectionFlag.GpsReading(42,0,18,null);
        assertEquals(ConnectionFlag.failed("No receiver data"),ConnectionFlag.gps(0,-1,null,2000,null));
        assertEquals(ConnectionFlag.pending("Receiver OK · No fresh fix"),ConnectionFlag.gps(0,0,null,2000,null));
        assertEquals(ConnectionFlag.good("GPS OK · Fix #42 · 18 sats"),ConnectionFlag.gps(2000,0,fix,2000,null));
        assertEquals(ConnectionFlag.pending("Receiver OK · No fresh fix · 2 s ago · 18 sats"),
            ConnectionFlag.gps(2500,2500,fix,2000,null));
        assertEquals(ConnectionFlag.failed("No receiver data"),ConnectionFlag.gps(12501,2500,fix,20000,null));
    }

    @Test public void nineSatellitesWarnsAndTenIsGreenOnAFreshFix() {
        for(String suffix:new String[]{"",",4219"}) {
            for(int satellites:new int[]{1,9,10,18}) {
                var fix=LoRaTelemetry.parse("RX,GPS,42,22142,-28.07945,153.40157,"+satellites+",0.7,-92,7.5,0"+suffix);
                assertTrue(new LoRaTelemetry.Tracker().accept(fix,1000));
                var reading=new ConnectionFlag.GpsReading(fix.sequence,1000,fix.satellites,null);
                var flag=ConnectionFlag.gps(1000,1000,reading,2000,null);
                assertEquals(satellites<10?ConnectionFlag.Level.FAILED:ConnectionFlag.Level.GOOD,flag.level());
                assertTrue(flag.label().endsWith("Fix #42 · "+satellites+" sats"));
            }
        }
    }

    @Test public void noFixShowsActualCountAndNeverQualifiesAsAFreshFix() {
        for(String suffix:new String[]{"",",4218"}) {
            for(int count:new int[]{0,9,10}) {
                String line="RAW,NOFIX,15,8217,"+count+",379,-92,7.5,0"+suffix;
                int sats=LoRaTelemetry.noFixSatellites(line.split(",",-1));
                assertEquals(count,sats);
                assertThrows(IllegalArgumentException.class,()->LoRaTelemetry.parse(line));
                var reading=new ConnectionFlag.GpsReading(-1,1000,sats,null);
                var flag=ConnectionFlag.gps(1000,1000,reading,2000,null);
                assertEquals(count<10?ConnectionFlag.Level.FAILED:ConnectionFlag.Level.PENDING,flag.level());
                assertEquals("Receiver OK · No fresh fix · "+count+" sats",flag.label());
                assertEquals(ConnectionFlag.pending("Receiver OK · No fresh fix"),ConnectionFlag.gps(11001,11000,reading,2000,null));
            }
        }
        assertEquals(-1,LoRaTelemetry.noFixSatellites("RAW,NOFIX,15,8217,,379,-92,7.5,0".split(",",-1)));
        assertEquals(-1,LoRaTelemetry.noFixSatellites("RX,EVENT,SINGLE_TAP,1,7,42,183450".split(",",-1)));
        String zero="RX,GPS,42,22142,-28.07945,153.40157,0,0.7,-92,7.5,0,4219";
        assertEquals(0,LoRaTelemetry.noFixSatellites(zero.split(",",-1)));
        assertThrows(IllegalArgumentException.class,()->LoRaTelemetry.parse(zero));
    }

    @Test public void simulatorKeepsItsOwnStatusAndDoesNotReportSyntheticSatellites() {
        var sim=new ConnectionFlag.GpsReading(43,199,1,"pad");
        assertEquals(ConnectionFlag.good("Simulator · Fix #43"),ConnectionFlag.gps(200,-1,sim,2000,"pad"));
        assertEquals(ConnectionFlag.pending("Receiver OK · No fresh fix"),ConnectionFlag.gps(200,200,sim,2000,null));
        var real=new ConnectionFlag.GpsReading(42,198,7,null);
        assertEquals(ConnectionFlag.pending("Simulator · No fresh fix"),ConnectionFlag.gps(200,200,real,2000,"pad"));
    }
}
