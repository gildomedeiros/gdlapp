package au.com.gildo.fm;

import java.util.EnumMap;
import static au.com.gildo.fm.FmService.*;

/** One file-only configuration for each mirrored pair. Resolve against the live mode per fix. */
enum LtfRulePair {
    OPPOSITE_GOTOF("GRP1", LTF_OPPOSITE_GOTOF_ANY, LTF_OPPOSITE_GOTOF_TAP, LTF_OPPOSITE_GOTOF_RANGE, -1),
    OPPOSITE_HS("GRP1", LTF_OPPOSITE_HS_ANY, LTF_OPPOSITE_HS_TAP, LTF_OPPOSITE_HS_RANGE, -1),
    SAME_GOTOF("GRP2", LTF_SAME_GOTOF_ANY, LTF_SAME_GOTOF_TAP, LTF_SAME_GOTOF_RANGE, LTF_SAME_GOTOF_REF),
    SAME_HS("GRP2", LTF_SAME_HS_ANY, LTF_SAME_HS_TAP, LTF_SAME_HS_RANGE, LTF_SAME_HS_REF),
    HOLD("GRP3", LTF_HOLD_ANY, LTF_HOLD_TAP, LTF_HOLD_RANGE, LTF_HOLD_REF);

    final String group;
    final int speed, tap, range, reference;

    LtfRulePair(String group,int speed,int tap,int range,int reference) {
        this.group=group;
        this.speed=speed;
        this.tap=tap;
        this.range=range;
        this.reference=reference;
    }

    static LtfRulePair of(Gpf.AimOptions selected) {
        return switch(selected.ridePan()) {
            case HS_SAME -> SAME_HS;
            case HS_OPPOSITE -> OPPOSITE_HS;
            case GOTOF -> selected.oppositeGoto()?OPPOSITE_GOTOF:SAME_GOTOF;
            case HOLD -> HOLD;
        };
    }

    enum Reference { AUTO, CW, ACW }
    record Settings(LtfTapRules.Rule rule,boolean closerOnly,Reference reference,boolean anyDirection) {
        // Recorded playback uses the original tap test and directional speed checks.
        static final Settings LEGACY=new Settings(LtfTapRules.Rule.S,true,Reference.AUTO,false);

        int testSide(Gpf.AimOptions selected) {
            if(rule==LtfTapRules.Rule.S) return selected.side();
            if(rule==LtfTapRules.Rule.X && reference!=Reference.AUTO) return reference==Reference.CW?-1:1;
            return selected.rideSide();
        }

        String referenceName(Gpf.AimOptions selected) {
            return switch(rule) {
                case S -> "furthest from pivot";
                case M1 -> "extreme offset from held aim";
                case M2, M3 -> "held aim";
                case M4 -> "previous fix";
                case M5, X -> testSide(selected)>0?"most ACW bearing":"most CW bearing";
            };
        }
    }

    static EnumMap<LtfRulePair,Settings> read(String[] values) {
        var result=new EnumMap<LtfRulePair,Settings>(LtfRulePair.class);
        for(var pair:values()) {
            var rule=LtfTapRules.Rule.valueOf(values[pair.tap]);
            var ref=pair.reference<0?Reference.AUTO:Reference.valueOf(values[pair.reference]);
            result.put(pair,new Settings(rule,rule==LtfTapRules.Rule.S || "R2".equals(values[pair.range]),
                ref,"1".equals(values[pair.speed])));
        }
        return result;
    }

    static void validate(String[] values,int index) {
        for(var pair:values()) {
            if(index==pair.speed) { require(values,index,"0","1"); return; }
            if(index==pair.range) { require(values,index,"R1","R2"); return; }
            if(index==pair.reference) { require(values,index,"AUTO","CW","ACW"); return; }
            if(index==pair.tap) {
                if(pair.reference<0) require(values,index,"M1","M2","M3","M4","M5");
                else require(values,index,"S","M1","M2","M3","M4","X");
                return;
            }
        }
        throw new IllegalArgumentException("Unknown takeoff setting "+index);
    }

    private static void require(String[] values,int index,String... allowed) {
        for(String choice:allowed) if(choice.equals(values[index])) return;
        throw new IllegalArgumentException(KEYS[index]+" must be one of "+String.join(", ",allowed));
    }
}
