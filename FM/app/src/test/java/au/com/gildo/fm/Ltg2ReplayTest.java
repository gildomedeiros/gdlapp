package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;

import static org.junit.Assert.*;

public class Ltg2ReplayTest {
    private static final GoTo.Point PIVOT=new GoTo.Point(0,0,0);
    private static final LoRaTelemetry FIRST=LoRaTelemetry.parse("RX,GPS,1,100,0.001,0.001,8,1,-70,1,0");
    private static final LoRaTelemetry SECOND=LoRaTelemetry.parse("RX,GPS,2,600,0.001,0.001,8,1,-70,1,0");

    private static Gpg2 filter() {
        return new Gpg2(new Gpg2.Config(7,.5,5,12,3000,30),PIVOT,0,2000,5,(event,fields)->{});
    }

    @Test public void deliversRecordedFixesInOrderWithoutChangingReceiptTimes() throws Exception {
        var header=new JSONObject().put("run","source").put("wallTimeMs",1).put("pressMs",100);
        var run=new SessionArchive.Run("normal-lt.jsonl",header);
        run.raw.add(new SessionArchive.Raw(200,1L,FIRST,null,FIRST.lat,FIRST.lon,FIRST.senderMs,FIRST.deviceId));
        run.raw.add(new SessionArchive.Raw(700,2L,SECOND,null,SECOND.lat,SECOND.lon,SECOND.senderMs,SECOND.deviceId));
        var gps=filter();
        var feed=new Ltg2ReplayFeed(run,1000,gps,(event,fields)->{});
        feed.read(1099);
        assertEquals(0,feed.delivered());
        feed.read(1500);
        assertEquals(1,feed.delivered());
        feed.read(1800);
        assertTrue(feed.finished(1800));
        var target=gps.evaluate(1800,0,0,false);
        assertEquals(2,target.packet());
        assertEquals(1600,target.received());
    }

    @Test public void missingStatusReplyRetriesAndCanStillStartAGoTo() throws Exception {
        var commands=new ArrayList<String>();
        var events=new ArrayList<String>();
        int[] statusReads={0};
        var go=new GoTo(new GoTo.Model() {
            public String reply(String command,long now) throws IOException {
                commands.add(command);
                if(command.equals("f1") && statusReads[0]++==0) throw new IOException("Lost status reply");
                if(command.startsWith("f")) return "001";
                if(command.startsWith("j")) return GoTo.encode(0);
                return "";
            }
            public long time() { return 1000; }
        },(event,fields)->{});
        var gps=filter();
        gps.observe(FIRST,1000,null);
        var setup=new GoTo.MountSetup(360000,360000,"","");
        var ref=new GoTo.Reference(PIVOT,0,0,0,0,1,1);
        int[] iterations={0};
        Ltg2.run(go,go,setup,ref,gps,false,()->iterations[0]<4 && !commands.contains("J1"),()->true,
            ()->iterations[0]++,status->{},(event,fields)->events.add(event));
        assertTrue(events.contains("ltg2_command_failed"));
        assertTrue(commands.contains("J1"));
    }

    @Test public void panStartsWhileTiltMovesAndLogsBothTargetFixes() throws Exception {
        var commands=new ArrayList<String>();
        var feedback=new ArrayList<String>();
        boolean[] moving=new boolean[2];
        long[] now={1000};
        GoTo.Trace trace=(event,fields)->{
            if(!event.startsWith("ltg2_axis_")) return;
            String motor="";
            long packet=0;
            for(int n=0;n<fields.length;n+=2) {
                if("motor".equals(fields[n])) motor=(String)fields[n+1];
                if("packet".equals(fields[n])) packet=(Long)fields[n+1];
            }
            feedback.add(event+" "+motor+" "+packet);
        };
        var go=new GoTo(new GoTo.Model() {
            public String reply(String command,long time) {
                commands.add(command);
                int axis=command.charAt(1)-'1';
                return switch(command.charAt(0)) {
                    case 'f' -> moving[axis]?"011":"001";
                    case 'j' -> GoTo.encode(0);
                    case 'J' -> { moving[axis]=true; yield ""; }
                    case 'K' -> { moving[axis]=false; yield ""; }
                    default -> "";
                };
            }
            public long time() { return now[0]; }
        },trace);
        var pivot=new GoTo.Point(0,0,3);
        var gps=new Gpg2(new Gpg2.Config(7,.5,5,12,3000,30),pivot,0,2000,5,trace);
        var near=LoRaTelemetry.parse("RX,GPS,10,100,0.001,0,8,1,-70,1,0");
        var lateral=LoRaTelemetry.parse("RX,GPS,11,100000,0.001,0.001,8,1,-70,1,0");
        var setup=new GoTo.MountSetup(360000,360000,"","");
        var ref=new GoTo.Reference(pivot,0,0,0,0,1,1);
        int[] iterations={0};
        Ltg2.run(go,go,setup,ref,gps,true,()->iterations[0]<3 && !commands.contains("J1"),()->true,
            ()->{
                if(iterations[0]==0) gps.observe(near,now[0],null);
                else if(iterations[0]==1) {
                    now[0]+=500;
                    gps.observe(lateral,now[0],null);
                }
                iterations[0]++;
            },status->{},trace);
        assertTrue(commands.contains("J1"));
        assertTrue(commands.indexOf("J2")<commands.indexOf("J1"));
        assertTrue(commands.indexOf("J1")<commands.indexOf("K2"));
        assertEquals(java.util.List.of("ltg2_axis_start_sent tilt 10","ltg2_axis_start_ack tilt 10",
            "ltg2_axis_start_sent pan 11","ltg2_axis_start_ack pan 11","ltg2_axis_stopped pan 11",
            "ltg2_axis_stopped tilt 10"),feedback);
    }
}
