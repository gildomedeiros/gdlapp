package au.com.gildo.fm;

import org.junit.Test;
import java.util.Locale;
import static org.junit.Assert.*;

public class Gpg2Test {
    private static final GoTo.Point PIVOT=new GoTo.Point(0,0,3);

    private static Gpg2 filter() {
        return new Gpg2(new Gpg2.Config(7,.5,5,12,3000,30),PIVOT,0,2000,5,(name,fields)->{});
    }

    private static void fix(Gpg2 gps,long time,double lat,double lon) {
        gps.observe(LoRaTelemetry.parse(String.format(Locale.ROOT,
            "RX,GPS,%d,%d,%.8f,%.8f,10,0.6,-70,10,0",time,time,lat,lon)),time,null);
    }

    @Test public void cooldownNeedsAnOutsideFixAndUsesTheLatestTarget() {
        Gpg2 gps=filter();
        fix(gps,1000,.001,0);
        assertNull(gps.evaluate(1000,0,0,false));
        assertEquals(1,gps.evaluate(1000,-10,0,false).panDirection());
        gps.started(1);
        assertNull(gps.evaluate(1100,10,0,false));
        fix(gps,3000,.001,0);
        assertNull(gps.evaluate(4099,10,0,false));
        fix(gps,4100,.001,0);
        assertEquals(4100,gps.evaluate(4100,10,0,false).packet());
        assertNull(gps.evaluate(6101,10,0,false));
    }

    @Test public void straightApproachUsesTiltAndWaveLeadAndRejectsJump() {
        Gpg2 gps=filter();
        fix(gps,1000,.001,0);
        fix(gps,2000,.00096,0);
        Gpg2.Target target=gps.evaluate(2000,0,0,true);
        assertEquals(0,target.panDirection());
        assertTrue(target.tilt());
        assertTrue(target.point().lat()<.00096); // Wave lead moves south along the approach.
        fix(gps,3000,.02,0);
        assertEquals(2000,gps.evaluate(3000,0,0,true).packet());
        assertNull(gps.evaluate(3000,0,0,false));
    }

    @Test public void waveLeadPreservesElevationAndAllowsPanStart() throws Exception {
        double targetElevation=1.25;
        var gps=new Gpg2(new Gpg2.Config(2,.5,5,7,2000,30),PIVOT,targetElevation,2000,5,(name,fields)->{});
        fix(gps,1000,.001,0);
        fix(gps,1500,.001,.00001);
        var target=gps.evaluate(1500,-2,0,false);
        assertNotNull(target);
        assertEquals(1,target.panDirection());
        assertEquals(targetElevation,target.point().elevation(),0);
        assertTrue(target.point().lon()>.00001);
        var commands=new java.util.ArrayList<String>();
        var mount=new GoTo(new GoTo.Model() {
            public long time() { return 1500; }
            public String reply(String command,long at) {
                commands.add(command);
                return switch(command) {
                    case "j1" -> GoTo.encode(0);
                    case "f1" -> "001";
                    default -> "";
                };
            }
        },(name,fields)->{});
        var setup=new GoTo.MountSetup(2073600,2073600,"","");
        var ref=new GoTo.Reference(PIVOT,-2,0,0,0,1,1);
        var result=mount.goToPositionAxes(setup,target.point(),ref,()->true,1500,true,false,target.packet());
        assertNotNull(result.requiredStartsAcknowledgedAtMs());
        assertTrue(commands.contains("J1"));
        assertFalse(commands.contains("J2"));
    }
}
