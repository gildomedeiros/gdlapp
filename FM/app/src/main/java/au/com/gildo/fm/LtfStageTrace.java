package au.com.gildo.fm;

import org.json.JSONObject;
import org.json.JSONException;
import java.util.function.Supplier;

/** Adds session context to existing JSONL rows without changing GTi commands or their order. */
final class LtfStageTrace {
    private final LtfStages stages;
    private final Supplier<Gpf.AimOptions> choices;
    private long order, panId, snapId;
    private long panRide;
    private String panStage, snapStage;
    private final long wallStart;

    LtfStageTrace(LtfStages stages,Supplier<Gpf.AimOptions> choices,long wallStart) {
        this.stages=stages;
        this.choices=choices;
        this.wallStart=wallStart;
    }

    void tag(JSONObject row,String name,long at) throws JSONException {
        String stage=stages.stage();
        long elapsed=at-stages.session;
        row.put("sessionElapsedMs",elapsed);
        if(!row.has("wallTimeMs")) row.put("wallTimeMs",wallStart+elapsed);
        row.put("stageId",stage);
        if(stages.subStage()!=null) row.put("subStageId",stages.subStage());
        row.put("logOrder",++order);
        if(!row.has("rideId") && stages.rideId()>0 && (stages.inRide() || stage.equals("S06")))
            row.put("rideId",stages.rideId());
        var selected=choices.get();
        if(stages.inRide()) row.put("branchId",selected.branch());
        // The existing exchange field links raw GTi requests and replies, even on retries.
        if(name.startsWith("gti_")) return;
        if(!row.has("ruleId")) {
            String rule=switch(name) {
                case "ltf_tap_distance" -> switch(row.optString("decision")) {
                    case "takeoff" -> "REF-START";
                    case "furthest from pivot", "advance reference" -> "REF-UPDATE";
                    default -> "REF-WAIT";
                };
                case "ltf_tap_armed" -> "TAP-01";
                case "ltf_tap_expired" -> "TAP-04";
                case "ltf_takeoff" -> row.optBoolean("opened")?"RIDE-OPEN":"speed".equals(row.optString("source"))?"RIDE-RENEW":"WR-06";
                case "ltf_slow_fix","ltf_slow_reset" -> "NEW-02";
                case "ltf_end_qualified" -> "NEW-01";
                default -> stage.equals("S06")?"S06-02":stages.inRide()?selected.branch():stage;
            };
            row.put("ruleId",rule);
        }
        if(name.equals("ltf_pan_start_sent")) {
            panId=order;
            panStage=stage;
            panRide=stages.inRide()?stages.rideId():0;
        }
        if(panId>0 && (name.startsWith("ltf_pan_start") || name.startsWith("ltf_pan_stop")
                || name.equals("gotof_finished") || name.equals("ltf_pan_failure"))) {
            row.put("panRequestId",panId);
            row.put("panRequestStage",panStage);
            if(panRide>0) row.put("panRequestRideId",panRide);
            if(name.equals("ltf_pan_stopped") || name.equals("gotof_finished")) panId=0;
        }
        if(name.equals("ltf_snap_on_request") || name.equals("ltf_snap_off_request")) {
            snapId=order;
            snapStage=stage;
        }
        if(snapId>0 && (name.startsWith("ltf_snap_on_") || name.startsWith("ltf_snap_off_"))) {
            row.put("snapRequestId",snapId);
            row.put("snapRequestStage",snapStage);
            if(!name.endsWith("_request")) snapId=0;
        }
        if(stage.equals("END") || stage.equals("START")) return;
        if(stage.equals("S03") || stage.equals("S04")) {
            row.put("stagePan","DECISION");
            row.put("stageSide",selected.side());
            return;
        }
        var aim=stages.aim(selected,stages.inRide());
        row.put("stagePan",stage.equals("S02")?"ARMED_STOP":stages.inRide()?selected.ridePan().name():"GOTOF");
        row.put("stageSide",aim.side());
        row.put("stageSignedLeadM",aim.side()*aim.appliedM());
    }
}
