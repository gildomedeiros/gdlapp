package au.com.gildo.fm;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.StringJoiner;
import java.util.TreeSet;

/** File presentation order. The UI and tracking logs keep their existing settings indexes. */
final class SettingsFileOrder {
    private static final String[] FIRST = {
        SettingsFile.VERSION_KEY,
        "Live pan lead (m)", "Live pan speed multiplier",
        "Live GPS Rule 1 reversal tolerance (m)", "Live GPS small-step hold (fixes)",
        "Live GPS jump cutoff (km/h)", "GPS max age (ms)",
        "Minimum surfer-to-mount distance (m)",
        "PR distance (m)", "PR delay (s)", "Wave ride speed threshold (km/h)", "PR wave ride window (s)",
        "Pivot elevation (m)", "Target elevation (m)", "Landmark elevation (m)",
        MountCoordinates.KEY, LandmarkCalibration.COORDINATES, "Disable tilt motor", "Live slow tilt speed (× sidereal)",
        "Reference bearing", "Reference elevation", "Reference pan count", "Reference tilt count",
        "Pan sign", "Tilt sign", "HS gap warning (m)"
    };
    private static final List<String> LAST = Arrays.asList(
        "LTF intro distance (m)", "Pan after takeoff", "GOTOF ride direction", "LTF lead distance (m)", "LTF enable lead before takeoff", "LTF enable lead after takeoff", "LTF preserve lead across GOTOF resets", "LTF pan aim tolerance (m)", "LTF GOTOF cooldown (s)", "LTF tilt tolerance (deg)", "LTF wave window duration (s)",
        "LTF opposite-ride zoom factor", "LTF away-side tolerance factor",
        "LTF opposite GOTOF takeoff any direction", "LTF opposite GOTOF tap rule", "LTF opposite GOTOF tap range rule",
        "LTF opposite HS takeoff any direction", "LTF opposite HS tap rule", "LTF opposite HS tap range rule",
        "LTF same GOTOF takeoff any direction", "LTF same GOTOF tap rule", "LTF same GOTOF tap range rule", "LTF same GOTOF tap X reference",
        "LTF same HS takeoff any direction", "LTF same HS tap rule", "LTF same HS tap range rule", "LTF same HS tap X reference",
        "LTF Hold pan takeoff any direction", "LTF Hold pan tap rule", "LTF Hold pan tap range rule", "LTF Hold pan tap X reference",
        "LTF wave ride speed threshold (km/h)", "LTF wave ride speed threshold after tap (km/h)",
        "LTF end of wave ride speed threshold (km/h)", "LTF end of wave ride hold (s)", "LTF post wave ride no lead duration (s)", "LTF post wave ride aim burst hold (s)", "LTF GPS max age (ms)", "LTF first HS pan speed on speed takeoff (× sidereal)", "LTF range-based HS speed (km/h at the surfer)", "LTF range-based HS speed multiplier", "LTF burst start speed (km/h)", "LTF speed-triggered burst hold (s)", "LTF snap on burst hold (s)", "LTF aim-entry burst hold (s)", "LTF HS kickoff period (s)", "LTF tap armed duration (s)", "LTF tap takeoff distance (m)", "LTF start recording only at takeoff", "LTF start recording only at takeoff or tap", "LTF freeze GPS coordinates",
        "LTF simulation movement distance (m)", "LTF simulation duration (s)",
        "Calibration basis", "Canon zoom scales", "Canon zoom bands (JSON)", "Canon zoom mapping (JSON)",
        "GPG2 pan radius (m)", "GPG2 tilt tolerance (deg)", "GPG2 wave lead (m)",
        "GPG2 wave ride speed threshold (km/h)", "GPG2 reversal cooldown (s)", "GPG2 GPS jump cutoff (km/h)");

    static List<String> keys(JSONObject object) {
        List<String> result = new ArrayList<>(object.length());
        for (Iterator<?> it = object.keys(); it.hasNext();) result.add((String)it.next());
        return result;
    }

    static List<String> orderedKeys(JSONObject fields) {
        var order = new LinkedHashSet<>(Arrays.asList(FIRST));
        order.addAll(Arrays.asList(FmService.KEYS));
        order.add(HotspotSettings.NAME_KEY);
        order.add(HotspotSettings.PASSWORD_KEY);
        order.addAll(new TreeSet<>(keys(fields)));
        order.removeAll(LAST);
        order.addAll(LAST);
        order.removeIf(key -> !fields.has(key));
        return new ArrayList<>(order);
    }

    static String format(JSONObject document) throws JSONException {
        var rootKeys = new LinkedHashSet<>(Arrays.asList("schema", "settings"));
        rootKeys.addAll(keys(document));
        var root = new StringJoiner(",\n", "{\n", "\n}\n");
        for (String key : rootKeys) {
            Object value = document.get(key);
            String formatted;
            if ("settings".equals(key)) {
                JSONObject fields = (JSONObject)value;
                var members = new StringJoiner(",\n", "{\n", "\n  }").setEmptyValue("{}");
                for (String field : orderedKeys(fields))
                    members.add("    " + JSONObject.quote(field).replace("\\/", "/") + ": " + formatValue(fields.get(field), "    "));
                formatted = members.toString();
            } else {
                formatted = formatValue(value, "  ");
            }
            root.add("  " + JSONObject.quote(key) + ": " + formatted);
        }
        return root.toString();
    }

    private static String formatValue(Object value, String indent) throws JSONException {
        if (value instanceof JSONObject object) return object.toString(2).replace("\n", "\n" + indent);
        if (value instanceof JSONArray array) return array.toString(2).replace("\n", "\n" + indent);
        if (value instanceof String string) return JSONObject.quote(string);
        if (value instanceof Number number) return JSONObject.numberToString(number);
        return value.toString(); // JSON boolean or null.
    }
}
