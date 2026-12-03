package au.com.gildo.fm;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class CameraSettingsFileTest {
    @org.junit.Test public void manualRecordingResolutionDefaultsToAutoAndRoundTripsAsNumber() throws Exception {
        String key="Manual recording resolution";
        String[] values=SettingsFile.decode(new org.json.JSONObject(),FmService.DEFAULTS.clone());
        org.junit.Assert.assertFalse(new CameraSettings(values).manualResolution);
        org.json.JSONObject manual=new org.json.JSONObject().put(key,1);
        values=SettingsFile.decode(manual,values);
        org.junit.Assert.assertTrue(new CameraSettings(values).manualResolution);
        org.junit.Assert.assertEquals(1,SettingsFile.settingsDocument(values).getJSONObject("settings").get(key));
        try {
            SettingsFile.decode(manual.put(key,2),values);
            org.junit.Assert.fail("Expected invalid resolution mode");
        } catch(IllegalArgumentException expected) {
            org.junit.Assert.assertTrue(expected.getMessage().contains(key));
        }
    }
    private final String[] defaults=FmService.DEFAULTS.clone();
    private final String bandsKey=FmService.KEYS[CameraSettings.BANDS];
    private final String mappingKey=FmService.KEYS[CameraSettings.MAPPING];
    private final String scalesKey=FmService.KEYS[CameraSettings.SCALES];

    @Test public void sxPollIntervalDefaultsToTwoSecondsAndRoundTripsSeparatelyFromZoomScaleInterval() throws Exception {
        String key="Canon SX polling interval (s)";
        JSONObject fields=new JSONObject();
        String[] initial=SettingsFile.decode(fields,defaults);
        assertEquals(2000,new CameraSettings(initial).pollIntervalMs);
        SettingsFile.upgradeSettingsFields(fields,initial);
        assertEquals(2,fields.getDouble(key),0);
        fields.put(key,6.5);
        String[] changed=SettingsFile.decode(fields,defaults);
        assertEquals(6500,new CameraSettings(changed).pollIntervalMs);
        assertEquals(10,new CameraSettings(changed).zoomSwitchSeconds,0);
        assertEquals(6.5,SettingsFile.settingsDocument(changed).getJSONObject("settings").getDouble(key),0);
        fields.put(key,0);
        assertThrows(IllegalArgumentException.class,()->SettingsFile.decode(fields,defaults));
    }

    @Test public void fieldDefaultsAndNewRecordingTimersRoundTripWithoutOverwritingSavedValues() throws Exception {
        JSONObject fields=new JSONObject();
        String[] loaded=SettingsFile.decode(fields,defaults);
        SettingsFile.upgradeSettingsFields(fields,loaded);
        CameraSettings camera=new CameraSettings(loaded);
        assertEquals(60_000,camera.rideOffMs);
        assertEquals(180_000,camera.fullHdMs);
        assertEquals(600_000,camera.heatCooldownMs);
        assertEquals("192.168.4.2",loaded[4]);
        assertEquals("192.168.4.4",camera.cameraHost);
        assertEquals("8",loaded[FmService.LIVE_GPS_HOLD]);
        assertEquals("13",loaded[FmService.LIVE_PAN_LEAD]);
        assertEquals("6",loaded[FmService.PR_DISTANCE]);
        assertEquals("1.1",loaded[FmService.LIVE_PAN_SPEED_MULTIPLIER]);
        assertEquals("",loaded[MountCoordinates.LATITUDE]);
        assertEquals("",loaded[LandmarkCalibration.LANDMARK_LAT]);
        fields.put(FmService.KEYS[FmService.CANON_FHD_MIN],"4.5");
        fields.put(FmService.KEYS[FmService.LIVE_PAN_LEAD],"35");
        fields.put(FmService.KEYS[FmService.PR_DISTANCE],"5");
        String[] edited=SettingsFile.decode(fields,defaults);
        assertEquals(270_000,new CameraSettings(edited).fullHdMs);
        assertEquals("35",edited[FmService.LIVE_PAN_LEAD]);
        assertEquals("5",edited[FmService.PR_DISTANCE]);
        fields.put(FmService.KEYS[FmService.CANON_FHD_MIN],"0");
        assertThrows(IllegalArgumentException.class,()->SettingsFile.decode(fields,defaults));
    }

    @Test public void upgradesMissingAndQuotedCameraFieldsOnce() throws Exception {
        JSONObject fields=new JSONObject();
        fields.put("Canon clip limit (minutes)","3");
        fields.put("other","preserved");
        fields.put(mappingKey,defaults[CameraSettings.MAPPING]);
        fields.put(scalesKey,"1.5,2");
        String[] loaded=SettingsFile.decode(fields,defaults);
        assertTrue(SettingsFile.upgradeSettingsFields(fields,loaded));
        assertEquals(23,fields.getJSONObject(bandsKey).getJSONArray("bands").length());
        assertEquals(102,fields.getJSONArray(mappingKey).length());
        assertEquals(1.5,fields.getJSONArray(scalesKey).getDouble(0),0);
        assertEquals("3",fields.getString("Canon clip limit (minutes)"));
        assertEquals("preserved",fields.getString("other"));
        assertFalse(SettingsFile.upgradeSettingsFields(fields,SettingsFile.decode(fields,defaults)));
    }

    @Test public void tiltDisableDefaultsOffAndRoundTripsAsBoolean() throws Exception {
        JSONObject old=new JSONObject().put("Live HS pan speed (× sidereal)",200);
        String[] migrated=SettingsFile.decode(old,defaults);
        assertFalse(FmService.tiltDisabled(migrated));
        SettingsFile.upgradeSettingsFields(old,migrated);
        assertFalse(old.has("Live HS pan speed (× sidereal)"));
        assertEquals(Boolean.FALSE,old.get("tilt-disable"));
        old.put("tilt-disable",true);
        String[] enabled=SettingsFile.decode(old,defaults);
        assertTrue(FmService.tiltDisabled(enabled));
        assertEquals(Boolean.TRUE,SettingsFile.settingsDocument(enabled).getJSONObject("settings").get("tilt-disable"));
    }

    @Test public void livePanMultiplierMigratesAndRoundTrips() throws Exception {
        String key="Live pan speed multiplier";
        JSONObject fields=new JSONObject();
        SettingsFile.upgradeSettingsFields(fields,SettingsFile.decode(fields,defaults));
        assertEquals("1.1",fields.getString(key));
        fields.put(key,1.3);
        String[] settings=SettingsFile.decode(fields,defaults);
        assertEquals(1.3,SettingsFile.settingsDocument(settings).getJSONObject("settings").getDouble(key),0);
        for(String invalid : new String[]{"0","-1","NaN","Infinity"}) {
            fields.put(key,invalid);
            assertThrows(IllegalArgumentException.class,()->SettingsFile.decode(fields,defaults));
        }
    }

    @Test public void externalZoomScaleSurvivesConcurrentChangeToAnotherField() throws Exception {
        JSONObject fields=SettingsFile.settingsDocument(defaults).getJSONObject("settings");
        fields.put(scalesKey,new JSONArray("[1.2]"));
        String[] disk=SettingsFile.decode(fields,defaults);
        String[] edit=defaults.clone();
        edit[FmService.LIVE_MIN_RANGE]="7";
        String[] merged=SettingsFile.mergeEdit(defaults,edit,disk);
        assertEquals("7",merged[FmService.LIVE_MIN_RANGE]);
        assertEquals(1.2,new CameraSettings(merged).zoomMultipliers[0],0);
    }

    @Test public void manualCameraDefaultsOffAndRoundTripsAsBoolean() throws Exception {
        JSONObject fields=SettingsFile.settingsDocument(defaults).getJSONObject("settings");
        assertEquals(Boolean.FALSE,fields.get("Manual camera"));
        fields.put("Manual camera",true);
        assertTrue(new CameraSettings(SettingsFile.decode(fields,defaults)).manual);
        fields.put("Manual camera","maybe");
        try {
            SettingsFile.decode(fields,defaults);
            fail("Invalid external edit was accepted");
        } catch(IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("Manual camera")); }
    }

    @Test public void handEditedFileWinsAndSavesAsEditableTables() throws Exception {
        JSONObject fields=SettingsFile.settingsDocument(defaults).getJSONObject("settings");
        fields.getJSONObject(bandsKey).put("bufferMetres",2);
        fields.getJSONArray(mappingKey).getJSONObject(1).put("ccapiValue",2);
        fields.put(scalesKey,new JSONArray("[1.5]"));
        fields.put("Canon clip limit (minutes)",7);
        String[] loaded=SettingsFile.decode(fields,defaults);
        JSONObject saved=SettingsFile.settingsDocument(loaded).getJSONObject("settings");
        assertEquals(2,saved.getJSONObject(bandsKey).getInt("bufferMetres"));
        assertEquals(2,saved.getJSONArray(mappingKey).getJSONObject(1).getInt("ccapiValue"));
        assertEquals(1.5,saved.getJSONArray(scalesKey).getDouble(0),0);
        assertEquals(7,saved.getInt("Canon clip limit (minutes)"));
    }
}
