package au.com.gildo.fm;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfSettingsTest {
    @Test public void simulationDefaultsAreAddedToOlderSettingsAndCustomValuesRoundTrip() throws Exception {
        var fields=new JSONObject().put("LTF range-based HS speed multiplier","1.4");
        var v=SettingsFile.decode(fields,FmService.DEFAULTS);
        assertTrue(SettingsFile.upgradeSettingsFields(fields,v));
        assertEquals("50",fields.getString("LTF simulation movement distance (m)"));
        assertEquals("300",fields.getString("LTF simulation duration (s)"));
        assertEquals("1.4",v[FmService.LTF_RESTART_MULT]);
        for(int i:new int[]{FmService.LTF_SIM_DURATION,FmService.LTF_SIM_DISTANCE}) {
            v[i]="0";
            assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(v,i));
            v[i]="25.5";
            FmService.validateEditedField(v,i);
            var doc=SettingsFile.readSnapshot(fields,v).withValues(v).document();
            assertEquals("25.5",SettingsFile.fromDocument(SettingsFile.parseDocument(SettingsFile.encode(doc)),FmService.DEFAULTS).values()[i]);
        }
    }

    @Test public void postAimDefaultsToOneSecondAndOnlyAffectsBurstMode() throws Exception {
        int key=FmService.LTF_POST_AIM_HOLD;
        String name="LTF post wave ride aim burst hold (s)";
        var fields=new JSONObject().put("LTF aim-entry burst hold (s)","2");
        var cached=FmService.DEFAULTS.clone();
        cached[key]="3";
        var values=SettingsFile.decode(fields,cached);
        assertEquals(name,FmService.KEYS[key]);
        assertEquals("1",values[key]);
        assertTrue(SettingsFile.upgradeSettingsFields(fields,values));
        assertEquals("1",fields.getString(name));
        assertEquals("2",values[FmService.LTF_ENTRY_HOLD]);
        for(String value:new String[]{"0","0.5","1","1.25"}) {
            values[key]=value;
            FmService.validateEditedField(values,key);
            assertEquals("",FmService.burstSettingsBlock(values));
            var doc=SettingsFile.readSnapshot(fields,cached).withValues(values).document();
            assertEquals(value,SettingsFile.fromDocument(SettingsFile.parseDocument(SettingsFile.encode(doc)),cached).values()[key]);
        }
        for(String invalid:new String[]{"-1","0.0001","NaN","Infinity","","3000000"}) {
            values[key]=invalid;
            assertEquals("",FmService.ltfSettingsBlock(values));
            assertTrue(FmService.burstSettingsBlock(values).contains(name));
            assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(values,key));
        }
    }

    @Test public void oppositeSpeedFlagsDefaultOnAndPersistIndependently() throws Exception {
        int go=FmService.LTF_OPPOSITE_GOTOF_ANY, hs=FmService.LTF_OPPOSITE_HS_ANY;
        String[] cached=FmService.DEFAULTS.clone();
        cached[go]=cached[hs]="0";
        var fields=new JSONObject().put("Custom field","keep");
        var values=SettingsFile.decode(fields,cached);
        for(var config:LtfRulePair.read(values).values()) assertTrue(config.anyDirection());
        assertTrue(SettingsFile.upgradeSettingsFields(fields,values));
        assertEquals("keep",fields.getString("Custom field"));
        assertEquals("1",fields.get("LTF opposite GOTOF takeoff any direction"));
        assertEquals("1",fields.get("LTF opposite HS takeoff any direction"));
        for(int i:new int[]{go,hs}) {
            var edited=values.clone();
            edited[i]="0";
            FmService.validateEditedField(edited,i);
            var saved=SettingsFile.readSnapshot(fields,values).withValues(edited).document();
            var restored=SettingsFile.fromDocument(SettingsFile.parseDocument(SettingsFile.encode(saved)),values);
            for(var pair:LtfRulePair.values())
                assertEquals(i!=pair.speed,LtfRulePair.read(restored.values()).get(pair).anyDirection());
            for(String bad:new String[]{"-1","2","true","1.0",""}) {
                edited[i]=bad;
                assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(edited,i));
                assertTrue(FmService.ltfSettingsBlock(edited).contains(FmService.KEYS[i]));
            }
        }
    }

    @Test public void preparedSettingsSurviveSaveEditAndReload() throws Exception {
        String supplied=System.getenv("FM_TEST_SETTINGS");
        var file=java.nio.file.Path.of(supplied==null?"../FM-settings.json":supplied);
        var original=SettingsFile.parseDocument(java.nio.file.Files.readAllBytes(file));
        var fields=original.getJSONObject("settings");
        var settings=SettingsFile.fromDocument(original,FmService.DEFAULTS);
        String[] values=settings.values();
        assertEquals("",FmService.ltfSettingsBlock(values));
        assertEquals("",FmService.burstSettingsBlock(values));
        String[] keys={"Pan after takeoff","GOTOF ride direction","LTF enable lead before takeoff",
            "LTF first HS pan speed on speed takeoff (× sidereal)","LTF range-based HS speed (km/h at the surfer)",
            "LTF range-based HS speed multiplier","LTF speed-triggered burst hold (s)","LTF tap takeoff distance (m)",
            "Disable tilt motor","Video clip limit (minutes, 0 = continuous)"};
        byte[] bytes=SettingsFile.encode(settings.document());
        var next=SettingsFile.parseDocument(bytes);
        var saved=next.getJSONObject("settings");
        // A field setup can change after calibration. FM must discard that obsolete reference on load.
        String basis=fields.optString("Calibration basis","");
        boolean stale=!basis.isEmpty() && !basis.equals(LandmarkCalibration.basis(values))
            && java.util.stream.IntStream.rangeClosed(LandmarkCalibration.BEARING,LandmarkCalibration.TILT_COUNT)
                .anyMatch(i->!fields.optString(FmService.KEYS[i],"").isEmpty());
        var referenceKeys=java.util.Set.of("Reference bearing","Reference elevation","Reference pan count",
            "Reference tilt count","Calibration basis");
        for(String k:SettingsFileOrder.keys(fields)) {
            String expected=stale && referenceKeys.contains(k) ? "" : fields.get(k).toString();
            assertEquals(k,expected,saved.get(k).toString());
            assertEquals(k,fields.get(k).getClass(),saved.get(k).getClass());
        }
        for(String k:keys) {
            assertTrue(k,fields.has(k));
            assertEquals(k,fields.get(k),saved.get(k));
        }
        var edits=values.clone();
        var opt=new Gpf.AimOptions(1,false,9,1,true,Gpf.RidePan.GOTOF,true);
        for(String a:new String[]{"disable","enable after takeoff","GOTOF","GOTOF opposite"})
            LtfLeadSaves.patch(edits,a,opt);
        var restored=SettingsFile.fromDocument(settings.withValues(edits).document(),FmService.DEFAULTS).values();
        assertEquals("false",restored[FmService.LTF_USE_LEAD]);
        assertEquals("1",restored[FmService.LTF_WAVE_LEAD]);
        assertEquals("GOTOF",restored[FmService.LTF_RIDE_PAN]);
        assertEquals("1",restored[FmService.LTF_GOTO_OPPOSITE]);
        assertEquals(FmService.KEYS.length,new java.util.HashSet<>(java.util.Arrays.asList(FmService.KEYS)).size());
        System.out.println("Checked settings fields "+fields.length()+" in "+file.getFileName());
    }

    @Test public void firstHsSpeedAcceptsZeroOrFixedRateAndRoundTrips() throws Exception {
        int i=FmService.LTF_FIRST_HS;
        var settings=SettingsFile.readSnapshot(new JSONObject(),FmService.DEFAULTS);
        assertEquals("800",settings.values()[i]);
        for(String value:new String[]{"0","128","425.5","800"}) {
            String[] edited=settings.values().clone();
            new SettingsAutosave.Edit(i,value).apply(edited);
            var saved=SettingsFile.encode(settings.withValues(edited).document());
            var loaded=SettingsFile.fromDocument(SettingsFile.parseDocument(saved),FmService.DEFAULTS);
            assertEquals(value,loaded.values()[i]);
            assertEquals("",FmService.ltfSettingsBlock(loaded.values()));
        }
        for(String bad:new String[]{"-1","0.1","127.99","800.01","NaN","Infinity",""}) {
            String[] edited=settings.values().clone();
            edited[i]=bad;
            assertThrows(IllegalArgumentException.class,()->FmService.validateEditedField(edited,i));
            assertTrue(FmService.ltfSettingsBlock(edited).contains(FmService.KEYS[i]));
        }
    }

    @Test public void stageDefaultsAndValidation() throws Exception {
        var s=SettingsFile.decode(new JSONObject(),FmService.DEFAULTS);
        assertEquals("50",s[FmService.LTF_INTRO]);
        assertEquals("4",s[FmService.LTF_END_SPEED]);
        assertEquals("2",s[FmService.LTF_END_HOLD]);
        assertEquals("30",s[FmService.LTF_POST_RIDE]);
        for(int i=FmService.LTF_INTRO;i<=FmService.LTF_POST_RIDE;i++) {
            String[] changed=s.clone();
            changed[i]="-1";
            assertTrue(FmService.ltfSettingsBlock(changed).contains(FmService.KEYS[i]));
            changed[i]="0";
            assertEquals(i!=FmService.LTF_END_HOLD,FmService.ltfSettingsBlock(changed).isEmpty());
        }
    }

    @Test public void preserveGotoLeadDefaultsOffAndAcceptsOnlyZeroOrOne() throws Exception {
        int i=FmService.LTF_PRESERVE_GOTO_LEAD;
        String key="LTF preserve lead across GOTOF resets";
        assertEquals(key,FmService.KEYS[i]);
        assertEquals("0",FmService.DEFAULTS[i]);
        assertTrue(FmService.ltfSetting(i));
        String[] previous=FmService.DEFAULTS.clone();
        previous[i]="1";
        assertEquals("0",SettingsFile.readSnapshot(new JSONObject(),previous).values()[i]);
        for(Object value:new Object[]{"0",1,"1",true,-1,"2","bad"}) {
            var loaded=SettingsFile.readSnapshot(new JSONObject().put(key,value),previous);
            String v=value.toString();
            assertEquals(v,loaded.values()[i]);
            assertEquals(v,loaded.document().getJSONObject("settings").getString(key));
            assertEquals("0".equals(v)||"1".equals(v),FmService.ltfSettingsBlock(loaded.values()).isEmpty());
        }
    }

    @Test public void gpsFreezeIsOptInAndSurvivesUnrelatedSaves() throws Exception {
        int index=FmService.LTF_FREEZE_GPS;
        String key="LTF freeze GPS coordinates";
        assertEquals(key,FmService.KEYS[index]);
        var prior=FmService.DEFAULTS.clone();
        prior[index]="1";
        assertEquals("0",SettingsFile.readSnapshot(new JSONObject(),prior).values()[index]);
        var loaded=SettingsFile.readSnapshot(new JSONObject().put(key,"1"),FmService.DEFAULTS);
        assertEquals("",FmService.ltfSettingsBlock(loaded.values()));
        var edited=loaded.values().clone();
        edited[FmService.LTF_LEAD]="2";
        assertEquals("1",SettingsFile.fromDocument(loaded.withValues(edited).document(),FmService.DEFAULTS).values()[index]);
        edited[index]="bad";
        assertTrue(FmService.ltfSettingsBlock(edited).contains(key));
        FmService.validateLiveSettings(edited);
    }

    @Test public void badLtfFieldsDoNotBlockSharedSettingsLoadSaveOrLtReplay() throws Exception {
        for (int i=FmService.LTF_LEAD;i<=FmService.LTF_TILT_TOLERANCE;i++) {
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

    @Test public void waveLeadDefaultsToOneAndOnlyBlocksLtfForInvalidValues() throws Exception {
        int i=FmService.LTF_WAVE_LEAD;
        String key=FmService.KEYS[i];
        String[] prior=FmService.DEFAULTS.clone();
        assertEquals("1",prior[i]);
        prior[i]="0";
        var old=SettingsFile.readSnapshot(new JSONObject(),prior);
        assertEquals("1",old.values()[i]);
        assertEquals("1",old.document().getJSONObject("settings").getString(key));
        for(Object value:new Object[]{0,"0",1,"1","2","bad",true,JSONObject.NULL}){
            var loaded=SettingsFile.readSnapshot(new JSONObject().put(key,value),prior);
            assertEquals(value.toString(),loaded.values()[i]);
            assertEquals(value.toString(),loaded.document().getJSONObject("settings").getString(key));
            boolean valid=java.util.List.of("0","1").contains(value.toString());
            assertEquals(valid,FmService.ltfSettingsBlock(loaded.values()).isEmpty());
            FmService.validateLiveSettings(loaded.values());
        }
    }

    @Test public void gotoCooldownDefaultsToTwoAndZeroRestoresLegacyBehaviour() throws Exception {
        int i=FmService.LTF_GOTOF_COOLDOWN;String key=FmService.KEYS[i];
        String[] old=FmService.DEFAULTS.clone();old[i]="0";
        assertEquals(2000,FmService.gotoCooldownMs(SettingsFile.readSnapshot(new JSONObject(),old).values()));
        for(String value:new String[]{"0","0.5","1","2","-1","NaN","1e300","bad"}){
            var loaded=SettingsFile.readSnapshot(new JSONObject().put(key,value),old);
            assertEquals(value,loaded.document().getJSONObject("settings").getString(key));
            FmService.validateLiveSettings(loaded.values());
            boolean valid=java.util.List.of("0","0.5","1","2").contains(value);
            assertEquals(valid,FmService.ltfSettingsBlock(loaded.values()).isEmpty());
            if(valid) assertEquals(Math.round(Double.parseDouble(value)*1000),FmService.gotoCooldownMs(loaded.values()));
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

    @Test public void tiltToleranceIsIndependentAndSaved() throws Exception {
        String[] defaults=FmService.DEFAULTS.clone();
        int index=FmService.LTF_TILT_TOLERANCE;
        String key=FmService.KEYS[index];
        var file=new JSONObject();
        SettingsFile.upgradeSettingsFields(file,defaults);
        assertEquals("0.5",file.getString(key));
        file.put(key,"1.25");
        var s=SettingsFile.readSnapshot(file,defaults);
        assertEquals("",FmService.ltfSettingsBlock(s.values()));
        assertEquals("1.25",s.document().getJSONObject("settings").getString(key));
        s.values()[index]="-0.1";
        assertTrue(FmService.ltfSettingsBlock(s.values()).contains(key));
        FmService.validateLiveSettings(s.values());
    }

    @Test public void leadSelectionsSurviveAFileRoundTripAndZeroDoesNotBlockLaunch() throws Exception {
        var original=new JSONObject().put("LTF lead distance (m)","1").put("Target elevation (m)","3.2");
        var disk=SettingsFile.readSnapshot(original,FmService.DEFAULTS);
        var v=disk.values().clone();
        var c=new LtfLeadControls(-1,1,0);
        var records=new java.util.ArrayList<String>();
        var saves=new LtfLeadSaves((action,o)->LtfLeadSaves.patch(v,action,o),msg->fail(msg));
        for(var act:new String[]{"decrease","disable","switch side"}){c.edit(act,1,1L);saves.submit(act,c.get());}
        saves.finish((event,fields)->records.add(event));
        assertEquals(java.util.List.of("ltf_lead_saved","ltf_lead_saved"),records);
        var doc=disk.withValues(v).document();
        var reloaded=SettingsFile.fromDocument(doc,FmService.DEFAULTS).values();
        assertEquals("3.2",reloaded[11]);assertEquals("",FmService.ltfSettingsBlock(reloaded));
        var restarted=new LtfLeadControls(-1,Double.parseDouble(reloaded[FmService.LTF_LEAD]),Boolean.parseBoolean(reloaded[FmService.LTF_USE_LEAD]),0);
        assertFalse(restarted.get().useLead());assertEquals(0,restarted.get().leadM(),0);
        assertEquals("true",disk.values()[FmService.LTF_USE_LEAD]);
        reloaded[FmService.LTF_USE_LEAD]="bad";
        assertTrue(FmService.ltfSettingsBlock(reloaded).contains("LTF enable lead before takeoff"));FmService.validateLiveSettings(reloaded);
    }

    @Test public void failedZoomSaveIsReportedAndTheNextPressCanStillSave() throws Exception {
        var messages=new java.util.ArrayList<String>();
        var events=new java.util.ArrayList<String>();
        var saves=new LtfLeadSaves((a,o)->fail(a),messages::add);
        saves.submitZoom(0,1,100,()->{throw new java.io.IOException("settings unavailable");});
        saves.submitZoom(0,1,200,()->"[1.9]");
        saves.finish((event,fields)->events.add(event));
        assertEquals(java.util.List.of("ltf_zoom_scale_not_saved","ltf_zoom_scale_saved"),events);
        assertEquals(1,messages.size());
        assertTrue(messages.get(0).contains("settings unavailable"));
    }

    @Test public void waveLeadCheckboxRoundTripsWithoutChangingAnyOtherSetting() throws Exception {
        var disk=SettingsFile.readSnapshot(new JSONObject(),FmService.DEFAULTS);
        var c=new LtfLeadControls(1,7,true,true,0);
        String[] values=disk.values().clone();
        for(boolean enabled:new boolean[]{false,true}){
            var action=enabled?"enable after takeoff":"disable after takeoff";
            c.edit(action,123,7L);LtfLeadSaves.patch(values,action,c.get());
            var loaded=SettingsFile.fromDocument(disk.withValues(values).document(),FmService.DEFAULTS).values();
            assertEquals(enabled?"1":"0",loaded[FmService.LTF_WAVE_LEAD]);
            for(int i=0;i<values.length;i++) if(i!=FmService.LTF_WAVE_LEAD) assertEquals(disk.values()[i],values[i]);
            assertEquals(7,c.get().forMove(false).appliedM(),0);
            assertEquals(enabled?7:0,c.get().forMove(true).appliedM(),0);
        }
    }

    @Test public void savedSharedHeightCannotBypassLandmarkOrPrestartSightCheck() throws Exception {
        String[] v=FmService.DEFAULTS.clone();
        new LandmarkCalibration(90,0).saveReference(v,new GoTo.Encoders(8000,9000));
        var s=new LandmarkCalibration.Session();s.captured(v);
        assertTrue(s.surferSetupBlock(v).contains("confirm"));
        s.verifiedElevation(v,new TargetElevationCheck.Confirmation(Double.parseDouble(v[11]),250));
        assertEquals("",s.surferSetupBlock(v));
        v[11]="2.437";s.checkTargetValue(v);
        assertFalse(s.surferSetupBlock(v).isEmpty());
        s.verifiedElevation(v,new TargetElevationCheck.Confirmation(2.437,250));
        var doc=SettingsFile.readSnapshot(new JSONObject(),v).document();
        String[] next=SettingsFile.fromDocument(doc,FmService.DEFAULTS).values();
        assertEquals("2.437",next[11]);assertEquals("",s.surferSetupBlock(next));
        var restarted=new LandmarkCalibration.Session();assertTrue(restarted.surferSetupBlock(next).contains("Calibrate"));
        restarted.captured(next);assertTrue(restarted.surferSetupBlock(next).contains("confirm"));
    }

    @Test public void takeoffSettingsRoundTripAndOldExplicitBurstSpeedSurvives() throws Exception {
        var legacy=new JSONObject().put("LTF burst start speed (km/h)","8");
        var snap=SettingsFile.readSnapshot(legacy,FmService.DEFAULTS);
        String[] values=snap.values().clone();
        assertEquals("8",values[FmService.LTF_BURST_SPEED]);
        assertEquals("3",values[FmService.LTF_HS_KICKOFF]); assertEquals("0",values[FmService.LTF_VIDEO_TAKEOFF]);
        values[FmService.LTF_HS_KICKOFF]="0"; values[FmService.LTF_VIDEO_TAKEOFF]="1";
        var saved=SettingsFile.fromDocument(snap.withValues(values).document(),FmService.DEFAULTS).values();
        assertEquals("0",saved[FmService.LTF_HS_KICKOFF]); assertEquals("1",saved[FmService.LTF_VIDEO_TAKEOFF]);
        assertEquals("",FmService.ltfSettingsBlock(saved));
        saved[FmService.LTF_VIDEO_TAKEOFF]="2";
        assertFalse(FmService.ltfSettingsBlock(saved).isEmpty());
        FmService.validateLiveSettings(saved);
    }

    @Test public void oldVideoKeySurvivesSavesAndCanBeRemovedManually() throws Exception {
        String old="LTF start recording only at takeoff";
        String key="LTF start recording only at takeoff or tap";
        var fields=new JSONObject().put(old,"1");
        var snapshot=SettingsFile.readSnapshot(fields,FmService.DEFAULTS);
        assertEquals("1",snapshot.values()[FmService.LTF_VIDEO_TAKEOFF]);
        SettingsFile.upgradeSettingsFields(fields,snapshot.values());
        assertEquals("1",fields.getString(key)); assertEquals("1",fields.getString(old));
        fields.put(key,"0");
        var saved=SettingsFile.readSnapshot(fields,FmService.DEFAULTS).document().getJSONObject("settings");
        assertEquals("0",saved.getString(key)); assertEquals("1",saved.getString(old));
        saved.remove(old);
        assertFalse(SettingsFile.readSnapshot(saved,FmService.DEFAULTS).document().getJSONObject("settings").has(old));
    }

    @Test public void validateLtfRelationshipsAtLaunchAndKeepLtValidation() {
        String[] s=FmService.DEFAULTS.clone();
        assertEquals("",FmService.ltfSettingsBlock(s));
        s[FmService.LTF_TOLERANCE]=s[FmService.LTF_LEAD];
        assertEquals("",FmService.ltfSettingsBlock(s));
        s[FmService.LTF_LEAD]="0";
        assertEquals("",FmService.ltfSettingsBlock(s));
        s[FmService.LTF_TOLERANCE]="1.5"; s[FmService.LTF_AWAY_TOLERANCE]="1.7e308";
        assertTrue(FmService.ltfSettingsBlock(s).contains("finite"));
        s[FmService.LTF_AWAY_TOLERANCE]="1.5"; s[FmService.LTF_OPPOSITE_ZOOM]="1.1";
        assertTrue(FmService.ltfSettingsBlock(s).contains("zoom"));
        s[FmService.LIVE_GPS_HOLD]="-1";
        assertThrows(IllegalArgumentException.class,()->FmService.validateLiveSettings(s));
    }
}
