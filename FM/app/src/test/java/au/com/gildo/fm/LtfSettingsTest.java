package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfSettingsTest {
    @Test public void badLtfFieldsDoNotBlockSharedSettingsLoadSaveOrLtReplay() throws Exception {
        for (int i=FmService.LTF_LEAD;i<=FmService.LTF_RESTART_MULT;i++) {
            String key=FmService.KEYS[i];
            for (Object bad:new Object[]{"bad",JSONObject.NULL,new JSONObject(),false}) {
                JSONObject file=new JSONObject().put(key,bad);
                var snapshot=SettingsFile.readSnapshot(file,FmService.DEFAULTS.clone());
                FmService.validateLiveSettings(snapshot.values()); // Same validator used by normal LT replay.
                var saved=snapshot.document().getJSONObject("settings");
                assertEquals(bad.toString(),saved.get(key).toString());
                assertTrue(FmService.ltfSettingsBlock(snapshot.values()).contains(key));
            }
        }
    }

    @Test public void badLtfDraftDoesNotPreventLtActionAndCanBeCorrected() {
        String[] s=FmService.DEFAULTS.clone();
        new SettingsAutosave.Edit(FmService.LTF_AWAY_TOLERANCE,"0.8").apply(s);
        FmService.validateLiveSettings(s);
        assertTrue(FmService.ltfSettingsBlock(s).contains("away-side"));
        new SettingsAutosave.Edit(FmService.LTF_AWAY_TOLERANCE,"1.5").apply(s);
        assertEquals("",FmService.ltfSettingsBlock(s));
    }

    @Test public void upgradePreservesSavedLeadAndUsesIndependentLtfDefaults() throws Exception {
        String[] s=FmService.DEFAULTS.clone();
        assertEquals("15",s[FmService.LTF_LEAD]);
        var fields=new JSONObject().put("LTF lead distance (m)","2")
            .put("Wave ride speed threshold (km/h)","8").put("GPS max age (ms)","4500");
        var existing=SettingsFile.decode(fields,s);
        SettingsFile.upgradeSettingsFields(fields,existing);
        assertEquals("2",fields.getString("LTF lead distance (m)"));
        assertEquals("12",fields.getString("LTF wave ride speed threshold (km/h)"));
        assertEquals("2000",fields.getString("LTF GPS max age (ms)"));
        assertEquals("8",fields.getString("Wave ride speed threshold (km/h)"));
    }

    @Test public void validateLtfRelationshipsAtLaunchAndKeepLtValidation() {
        String[] s=FmService.DEFAULTS.clone();
        assertEquals("",FmService.ltfSettingsBlock(s));
        s[FmService.LTF_TOLERANCE]=s[FmService.LTF_LEAD];
        assertTrue(FmService.ltfSettingsBlock(s).contains("smaller"));
        s[FmService.LTF_TOLERANCE]="1.5"; s[FmService.LTF_AWAY_TOLERANCE]="1.7e308";
        assertTrue(FmService.ltfSettingsBlock(s).contains("finite"));
        s[FmService.LTF_AWAY_TOLERANCE]="1.5"; s[FmService.LTF_OPPOSITE_ZOOM]="1.1";
        assertTrue(FmService.ltfSettingsBlock(s).contains("zoom"));
        s[FmService.LIVE_GPS_HOLD]="-1";
        assertThrows(IllegalArgumentException.class,()->FmService.validateLiveSettings(s));
    }
}
