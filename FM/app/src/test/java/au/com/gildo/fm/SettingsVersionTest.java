package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class SettingsVersionTest {
    private final String[] defaults=FmService.DEFAULTS.clone();
    private static final String KEY=SettingsFile.VERSION_KEY;

    private static List<String> writtenFields(byte[] bytes) {
        return Arrays.stream(new String(bytes,StandardCharsets.UTF_8).split("\n"))
            .filter(line -> line.startsWith("    \""))
            .map(line -> line.substring(5,line.indexOf("\": ")))
            .toList();
    }

    @Test public void newFilePutsTakeoffAndGeometryFirstAndLongFieldsLast() throws Exception {
        var snapshot=new SettingsFile.Snapshot(defaults,"003",HotspotSettings.DEFAULT);
        byte[] bytes=SettingsFile.encode(snapshot.document());
        List<String> names=writtenFields(bytes);
        assertEquals(List.of(KEY,"Live pan lead (m)","Live pan speed multiplier",
            "Live GPS Rule 1 reversal tolerance (m)","Live GPS small-step hold (fixes)",
            "Live GPS jump cutoff (km/h)","GPS max age (ms)","Minimum surfer-to-mount distance (m)","PR distance (m)",
            "PR delay (s)","Wave ride speed threshold (km/h)","PR wave ride window (s)","Pivot elevation (m)",
            "Target elevation (m)","Landmark elevation (m)",MountCoordinates.KEY,LandmarkCalibration.COORDINATES),
            names.subList(0,17));
        assertEquals(List.of("Calibration basis","Canon zoom scales","Canon zoom bands (JSON)","Canon zoom mapping (JSON)"),
            names.subList(names.size()-10,names.size()-6));
        assertEquals(List.of("GPG2 pan radius (m)","GPG2 tilt tolerance (deg)","GPG2 wave lead (m)",
            "GPG2 wave ride speed threshold (km/h)","GPG2 reversal cooldown (s)","GPG2 GPS jump cutoff (km/h)"),
            names.subList(names.size()-6,names.size()));
        assertTrue(names.indexOf("HS gap warning (m)")<names.indexOf("GPS IP"));
        assertEquals("003",SettingsFile.parseDocument(bytes).getJSONObject("settings").get(KEY));
    }

    @Test public void upgradeAndAutosavePreserveTypedValuesAndUnknownKeysInTheOrderedFile() throws Exception {
        var legacy=new JSONObject().put("schema",1).put("site","test").put("settings",new JSONObject()
            .put("Canon zoom scales","[1.3]").put("Live pan lead (m)",7.5)
            .put("Live GPS stationary confirmation (ms)",2500).put("Live GPS Rule 3 departure radius (m)",5)
            .put("field note","line one\n\"two\"").put(KEY,"003"));
        var fields=legacy.getJSONObject("settings");
        assertTrue(SettingsFile.upgradeSettingsFields(fields,SettingsFile.decode(fields,defaults)));
        byte[] upgraded=SettingsFile.encode(legacy);
        assertEquals(KEY,writtenFields(upgraded).get(0));
        var loaded=SettingsFile.fromDocument(SettingsFile.parseDocument(upgraded),defaults);
        var edited=loaded.values().clone();
        edited[FmService.PR_DELAY]="35";
        byte[] saved=SettingsFile.encode(loaded.withValues(edited).document());
        var document=SettingsFile.parseDocument(saved);
        var actual=document.getJSONObject("settings");
        assertFalse(actual.has("Live GPS stationary confirmation (ms)"));
        assertFalse(actual.has("Live GPS Rule 3 departure radius (m)"));
        assertEquals("003",actual.get(KEY));
        assertEquals("35",actual.get("PR delay (s)"));
        assertEquals(7.5,actual.get("Live pan lead (m)"));
        assertEquals("test",document.get("site"));
        assertEquals("line one\n\"two\"",actual.get("field note"));
        assertEquals(1.3,actual.getJSONArray("Canon zoom scales").getDouble(0),0);
        for(String table:List.of("Canon zoom bands (JSON)","Canon zoom mapping (JSON)"))
            assertEquals(fields.get(table).toString(),actual.get(table).toString());
        assertArrayEquals(saved,SettingsFile.encode(SettingsFile.fromDocument(document,defaults).document()));
    }

    @Test public void oldFilesGetTheDefaultWaveThresholdAndDecimalEditsRoundTrip() throws Exception {
        String key="Wave ride speed threshold (km/h)";
        JSONObject fields=new JSONObject();
        SettingsFile.upgradeSettingsFields(fields,defaults);
        assertEquals(12.0,fields.getDouble(key),0);
        fields.put(key,14.5);
        var edited=SettingsFile.readSnapshot(fields,defaults);
        assertEquals(14.5,edited.document().getJSONObject("settings").getDouble(key),0);
        for(String invalid:new String[]{"-1","NaN","invalid"}) {
            fields.put(key,invalid);
            assertThrows(IllegalArgumentException.class,()->SettingsFile.readSnapshot(fields,defaults));
        }
    }

    @Test public void ageUsesElapsedTimeSinceAcceptance() {
        var load=new SettingsFile.LastLoad("beach-02",5000,new byte[]{1});
        assertEquals("beach-02 [just now]",load.labelAt(5999));
        assertEquals("beach-02 [1 s ago]",load.labelAt(6000));
        assertEquals("beach-02 [59 s ago]",load.labelAt(64999));
        assertEquals("beach-02 [1 min ago]",load.labelAt(65000));
        assertEquals("beach-02 [2 min ago]",load.labelAt(125000));
        assertEquals("beach-02 [1 h ago]",load.labelAt(3605000));
        assertEquals("beach-02 [1 d ago]",load.labelAt(86405000));
    }

    @Test public void watcherComparesFileContentsEvenWhenTheVersionStaysTheSame() {
        var first=new SettingsFile.LastLoad("beach-02",0,new byte[]{1});
        assertTrue(first.matches(new byte[]{1}));
        assertFalse(first.matches(new byte[]{2}));
        var saved=new SettingsFile.LastLoad(first.version(),120000,new byte[]{2});
        assertTrue(saved.matches(new byte[]{2}));
        assertEquals("beach-02 [2 min ago]",first.labelAt(120000));
        assertEquals("beach-02 [just now]",saved.labelAt(120000));
    }

    @Test public void versionOnlyEditAndRemovalUseTheCurrentFile() throws Exception {
        JSONObject fields=new JSONObject().put(KEY,"beach-01");
        var first=SettingsFile.readSnapshot(fields,defaults);
        fields.put(KEY,"beach-02");
        var next=SettingsFile.readSnapshot(fields,first.values());
        assertArrayEquals(first.values(),next.values());
        assertEquals("beach-02",next.displayVersion());
        fields.remove(KEY);
        assertEquals("Not set",SettingsFile.readSnapshot(fields,next.values()).displayVersion());
    }

    @Test public void upgradeAndAutosaveKeepTheUserLabelAndItsJsonType() throws Exception {
        for(Object label:new Object[]{"001.20",7}) {
            JSONObject fields=new JSONObject().put(KEY,label);
            var disk=SettingsFile.readSnapshot(fields,defaults);
            SettingsFile.upgradeSettingsFields(fields,disk.values());
            assertEquals(label,fields.get(KEY));
            String[] edit=disk.values().clone();
            edit[FmService.LIVE_PAN_SPEED_MULTIPLIER]="1.3";
            var saved=disk.withValues(edit).document().getJSONObject("settings");
            assertEquals(label,saved.get(KEY));
            assertEquals(label.toString(),SettingsFile.readSnapshot(saved,defaults).displayVersion());
        }
    }

    @Test public void oldFilesGetABlankFieldAndRejectedSettingsCannotPublishANewVersion() throws Exception {
        JSONObject fields=new JSONObject();
        SettingsFile.upgradeSettingsFields(fields,defaults);
        assertEquals("",fields.getString(KEY));
        var valid=SettingsFile.readSnapshot(fields,defaults);
        assertEquals("Not set",valid.displayVersion());
        fields.put(KEY,"bad-edit").put("Live pan speed multiplier",-1);
        assertThrows(IllegalArgumentException.class,()->SettingsFile.readSnapshot(fields,valid.values()));
        assertEquals("Not set",valid.displayVersion());
    }
}
