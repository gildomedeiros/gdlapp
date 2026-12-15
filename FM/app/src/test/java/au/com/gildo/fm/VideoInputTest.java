package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class VideoInputTest {
    @Test public void allInputsUseTheExistingFileSettingForClipDuration() throws Exception {
        String[] defaults=FmService.DEFAULTS.clone();
        assertEquals(20,CameraSettings.clipLimitMinutes(defaults));
        JSONObject settings=SettingsFile.settingsDocument(defaults).getJSONObject("settings");
        for(VideoInput input:VideoInput.values()) {
            settings.put("Video input",input.label);
            for(int limit:new int[]{0,7,20,1440}) {
                settings.put("Video clip limit (minutes, 0 = continuous)",Integer.toString(limit));
                String[] loaded=SettingsFile.decode(settings,defaults);
                assertEquals(limit,CameraSettings.clipLimitMinutes(loaded));
                assertEquals(limit,new CameraSettings(loaded).maxRecordingMinutes);
            }
        }
    }

    @Test public void upgradeDefaultsToCanonAndAllThreeChoicesRoundTrip() throws Exception {
        String[] defaults=FmService.DEFAULTS.clone();
        JSONObject old=SettingsFile.settingsDocument(defaults).getJSONObject("settings");
        old.remove("Video input");
        String[] upgraded=SettingsFile.decode(old,defaults);
        assertTrue(SettingsFile.upgradeSettingsFields(old,upgraded));
        assertEquals("canon",old.getString("Video input"));
        for(VideoInput input:VideoInput.values()) {
            old.put("Video input",input.label);
            String[] loaded=SettingsFile.decode(old,defaults);
            assertEquals(input,new CameraSettings(loaded).videoInput);
            assertEquals(input.label,SettingsFile.settingsDocument(loaded).getJSONObject("settings").getString("Video input"));
        }
    }

    @Test public void onlyCanonStartsItsRecorderAndHdmiRetainsZoom() throws Exception {
        for(VideoInput input:VideoInput.values()) {
            List<String> sent=new ArrayList<>();
            CameraRecording recording=new CameraRecording();
            long session=input.canonRecordingSession(123);
            for(long now:new long[]{0,3000,6000}) {
                recording.update(session,20,()->now,(method,path,body)->{sent.add(path); return "{}";});
            }
            assertEquals(input==VideoInput.CANON?List.of("/shooting/control/recbutton"):List.of(),sent);
            assertEquals(input!=VideoInput.PHONE,input.usesCanonControls());
        }
    }

    @Test(expected=IllegalArgumentException.class)
    public void invalidSourceIsRejected() { VideoInput.parse("USB or Canon"); }

    @Test public void topFlagNamesTheSourceAndShowsOnlyConfirmedInputAsGreen() {
        assertEquals(ConnectionFlag.good("Canon · Reachable"),
            VideoInput.CANON.flag(ConnectionFlag.good("Reachable")));
        assertEquals(ConnectionFlag.pending("Canon · Manual camera"),
            VideoInput.CANON.flag(ConnectionFlag.pending("Manual camera")));
        assertEquals(ConnectionFlag.pending("Phone video · Awaiting capture"),
            VideoInput.PHONE.flag(ConnectionFlag.idle("Saved · previous.mp4")));
        assertEquals(ConnectionFlag.pending("Phone video · Waiting for camera permission"),
            VideoInput.PHONE.flag(ConnectionFlag.pending("Waiting for camera permission")));
        assertEquals(ConnectionFlag.good("HDMI input · 1920×1080 @ 30 fps"),
            VideoInput.HDMI.flag(ConnectionFlag.good("hdmi input · 1920×1080 @ 30 fps")));
        assertEquals(ConnectionFlag.failed("HDMI input · USB capture adapter disconnected"),
            VideoInput.HDMI.flag(ConnectionFlag.failed("hdmi input · USB capture adapter disconnected")));
    }
}
