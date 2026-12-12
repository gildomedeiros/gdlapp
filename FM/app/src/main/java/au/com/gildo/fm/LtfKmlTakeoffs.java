package au.com.gildo.fm;

import java.io.IOException;
import java.io.Writer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Collects only tap and confirmed-start markers during the KML event scan. */
final class LtfKmlTakeoffs {
    private static final class Tap {
        final String type, label, identity, segment;
        final long received;
        final Instant time;
        long fix=-1, window=-1, delay=-1;
        boolean alreadyOpen;
        GoTo.Point position;

        Tap(JSONObject row, String segment, Instant time) {
            this.segment=segment;
            this.time=time;
            received=row.optLong("receivedMs",-1);
            type=row.optString("eventType");
            label=("SINGLE_TAP".equals(type)?"Single tap ":"Double tap ")+row.optString("eventNumber","?");
            identity="Heltec device "+row.optString("deviceId","?")+" · boot "+row.optString("bootId","?");
        }
    }

    private record Start(String name, String details, GoTo.Point aim, Instant time) {}
    private final List<Tap> taps=new ArrayList<>();
    private final List<Start> starts=new ArrayList<>();
    private Tap pendingInput, armedTap, openingTap;
    private JSONObject sent;
    private Long wallOffset;

    void observe(String event, JSONObject row, String segment, long acceptedId, GoTo.Point acceptedPosition) {
        switch(event) {
            case "ltf_start", "ltf_replay_start", "ltf_replay_source", "gpf_reset" -> {
                pendingInput=armedTap=openingTap=null;
                sent=null;
                if(!event.equals("gpf_reset"))
                    wallOffset=row.has("wallTimeMs") && row.has("elapsedMs")
                        ? row.optLong("wallTimeMs")-row.optLong("elapsedMs") : null;
            }
            case "ltf_lora_event" -> {
                String type=row.optString("eventType");
                String outcome=row.optString("outcome");
                if(!List.of("takeoff","armed","ride_already_open").contains(outcome) ||
                        !("SINGLE_TAP".equals(type) || "DOUBLE_TAP".equals(type))) return;
                pendingInput=new Tap(row,segment,time(row.optLong("receivedMs",-1)));
                taps.add(pendingInput);
            }
            case "ltf_tap_armed" -> {
                if(pendingInput==null || pendingInput.received!=row.optLong("receivedMs",-1)) return;
                armedTap=pendingInput;
                pendingInput=null;
                armedTap.fix=row.optLong("packet",-1);
                if(armedTap.fix>=0 && armedTap.fix==acceptedId) armedTap.position=acceptedPosition;
            }
            case "ltf_tap_expired" -> armedTap=null;
            case "ltf_takeoff" -> {
                boolean opened=row.optBoolean("opened");
                if(opened) {
                    openingTap=null;
                    long origin=row.optLong("tapReceivedMs",row.optLong("armedTapReceivedMs",-1));
                    if(armedTap!=null && armedTap.received==origin) {
                        armedTap.window=row.optLong("waveWindowId",-1);
                        openingTap=armedTap;
                    }
                    armedTap=null;
                }
                if(pendingInput==null || !pendingInput.type.equals(row.optString("source")) ||
                        pendingInput.received!=row.optLong("receivedMs",-1)) return;
                pendingInput.fix=row.optLong("packet",-1);
                if(pendingInput.fix>=0 && pendingInput.fix==acceptedId) pendingInput.position=acceptedPosition;
                pendingInput.window=row.optLong("waveWindowId",-1);
                pendingInput.alreadyOpen=!opened;
                if(opened) openingTap=pendingInput;
                pendingInput=null;
            }
            case "ltf_pan_start_sent" -> sent="HS".equals(row.optString("mode"))?row:null;
            case "ltf_pan_start_ack" -> {
                if("HS".equals(row.optString("mode"))) confirmed(row,segment);
                sent=null;
            }
        }
    }

    private void confirmed(JSONObject ack,String segment) {
        long fix=ack.optLong("packet",-1), reply=ack.optLong("replyMs",-1);
        JSONObject command=sent!=null && fix>=0 && sent.optLong("packet",-1)==fix ? sent : null;
        GoTo.Point aim=command==null?null:LtfKml.point(command,"aimLatitude","aimLongitude");
        String name="HS start confirmed · "+fixLabel(fix);
        String details="GTi acknowledged HS pan Start.";
        if(command!=null) {
            String reason=command.optString("speedReason");
            if(!reason.isEmpty()) details+=" "+reason+".";
            if(openingTap!=null && openingTap.window>=0 && openingTap.window==command.optLong("waveWindowId",-1)
                    && !"range restart".equals(reason) && openingTap.received>=0
                    && command.optLong("sentMs",-1)>=openingTap.received && reply>=command.optLong("sentMs")) {
                openingTap.delay=reply-openingTap.received;
                name+=" · "+openingTap.label+" +"+openingTap.delay+" ms";
                details+=" From "+openingTap.label+" ("+fixLabel(openingTap.fix)+") to GTi acknowledgement: "+openingTap.delay+" ms.";
                openingTap=null;
            }
        }
        if(aim==null) details+=" Commanded aim coordinates unavailable.";
        starts.add(new Start(name+segment,details,aim,time(reply)));
    }

    private Instant time(long elapsed) {
        return wallOffset!=null && elapsed>=0 ? Instant.ofEpochMilli(wallOffset+elapsed) : null;
    }

    private static String fixLabel(long fix) { return fix>=0?"GPS #"+fix:"GPS fix unavailable"; }

    void write(Writer out) throws IOException {
        out.write("<Folder><name>Heltec taps received</name>\n");
        for(Tap tap:taps) {
            String name=tap.label+" · "+fixLabel(tap.fix);
            String details=tap.identity+".";
            if(tap.delay>=0) {
                name+=" · HS +"+tap.delay+" ms";
                details+=" Tap receipt to confirmed HS start: "+tap.delay+" ms.";
            } else details+=tap.alreadyOpen?" Ride window already open.":" No linked HS start confirmed.";
            if(tap.position==null) details+=" Surfer coordinates unavailable at receipt.";
            Kml.placemark(out,name+tap.segment,"heltecTap",tap.position,details,tap.time);
        }
        out.write("</Folder>\n<Folder><name>HS starts acknowledged</name>\n");
        for(Start start:starts)
            Kml.placemark(out,start.name,"hsConfirmed",start.aim,start.details,start.time);
        out.write("</Folder>\n");
    }
}
