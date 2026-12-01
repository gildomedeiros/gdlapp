package au.com.gildo.fm;

import java.util.LinkedHashMap;
import java.util.Map;

final class CameraSettings {
    static final int FIRST=29, BANDS=FIRST+4, MAPPING=FIRST+5, SCALES=FIRST+6, LAST=FIRST+7;
    static final String DEFAULT_BANDS="{\"bufferMetres\":1,\"bands\":[{\"maxDistanceMetres\":60,\"zoomX\":1},{\"maxDistanceMetres\":70,\"zoomX\":1.5},{\"maxDistanceMetres\":80,\"zoomX\":2},{\"maxDistanceMetres\":90,\"zoomX\":2.5},{\"maxDistanceMetres\":100,\"zoomX\":3},{\"maxDistanceMetres\":110,\"zoomX\":3.5},{\"maxDistanceMetres\":120,\"zoomX\":4},{\"maxDistanceMetres\":130,\"zoomX\":4.5},{\"maxDistanceMetres\":140,\"zoomX\":5},{\"maxDistanceMetres\":150,\"zoomX\":5.5},{\"maxDistanceMetres\":160,\"zoomX\":6},{\"maxDistanceMetres\":170,\"zoomX\":6.5},{\"maxDistanceMetres\":180,\"zoomX\":7},{\"maxDistanceMetres\":190,\"zoomX\":7.5},{\"maxDistanceMetres\":200,\"zoomX\":8},{\"maxDistanceMetres\":210,\"zoomX\":8.5},{\"maxDistanceMetres\":220,\"zoomX\":9},{\"maxDistanceMetres\":230,\"zoomX\":9.5},{\"maxDistanceMetres\":240,\"zoomX\":10},{\"maxDistanceMetres\":250,\"zoomX\":10.5},{\"maxDistanceMetres\":260,\"zoomX\":11},{\"maxDistanceMetres\":270,\"zoomX\":11.5},{\"maxDistanceMetres\":null,\"zoomX\":12}]}";

    final String cameraHost, zoomMode;
    final int cameraPort, maxRecordingMinutes;
    final long pollIntervalMs, rideOffMs, fullHdMs, heatCooldownMs;
    final boolean autoZoom, manual, manualResolution;
    final VideoInput videoInput;
    final double desiredFrameWidthMetres, wideFrameFactor, zoomSwitchSeconds;
    final double[] zoomMultipliers;
    final ZoomBands zoomBands;
    final ZoomMapping zoomMapping;
    final Map<String,String> values=new LinkedHashMap<>();

    CameraSettings(String[] settings) {
        videoInput=VideoInput.parse(settings[FmService.VIDEO_INPUT]);
        values.put("Video input",videoInput.label);
        String flag=settings[FmService.MANUAL_CAMERA];
        if(!"true".equalsIgnoreCase(flag)&&!"false".equalsIgnoreCase(flag))
            throw new IllegalArgumentException("Manual camera must be true or false");
        manual=Boolean.parseBoolean(flag);
        values.put("Manual camera",Boolean.toString(manual));
        cameraHost=settings[6].trim();
        if(!cameraHost.isEmpty() && !cameraHost.matches("[a-zA-Z0-9.-]+"))
            throw new IllegalArgumentException("Enter a Canon IPv4 address or hostname");
        cameraPort=(int)number(settings[7],"Canon port",1,65535,true);
        String pollKey=FmService.KEYS[FmService.CANON_POLL_SECONDS];
        pollIntervalMs=Math.round(1000*number(settings[FmService.CANON_POLL_SECONDS],pollKey,0.1,3600,false));
        values.put(pollKey,settings[FmService.CANON_POLL_SECONDS]);
        for(int i=FIRST;i<=LAST;i++) values.put(FmService.KEYS[i],settings[i]);
        rideOffMs=duration(settings,FmService.CANON_RIDE_OFF_MIN);
        fullHdMs=duration(settings,FmService.CANON_FHD_MIN);
        heatCooldownMs=duration(settings,FmService.CANON_HEAT_MIN);
        manualResolution=manualResolution(settings[FmService.MANUAL_RECORDING_RESOLUTION]);
        maxRecordingMinutes=clipLimitMinutes(settings);
        zoomMode=settings[FIRST+1].trim().toLowerCase(java.util.Locale.ROOT);
        if(!java.util.Set.of("off","bands","auto-fit").contains(zoomMode))
            throw new IllegalArgumentException("Canon zoom mode must be off, bands or auto-fit");
        autoZoom=!zoomMode.equals("off");
        desiredFrameWidthMetres=number(settings[FIRST+2],"Canon frame width",1,10000,false);
        wideFrameFactor=number(settings[FIRST+3],"Canon wide frame factor",.01,10,false);
        zoomBands=new ZoomBands(settings[BANDS]);
        zoomMapping=new ZoomMapping(settings[MAPPING]);
        zoomMultipliers=ZoomPlan.parse(settings[SCALES],true);
        zoomSwitchSeconds=number(settings[FIRST+7],"Canon zoom scale interval",2,3600,false);
        values.put("maxRecordingMinutes",settings[FIRST]);
        values.put("zoomBands",settings[BANDS]);
        values.put("zoomMapping",settings[MAPPING]);
        values.put("zoom_scales",settings[SCALES]);
    }

    private long duration(String[] settings,int index) {
        String key=FmService.KEYS[index];
        values.put(key,settings[index]);
        return Math.max(1,Math.round(number(settings[index],key,0.001,1440,false)*60000));
    }

    static boolean manualResolution(String value) {
        return switch(value.trim()) {
            case "0" -> false;
            case "1" -> true;
            default -> throw new IllegalArgumentException("Manual recording resolution must be 0 (Auto) or 1 (Manual)");
        };
    }

    static int clipLimitMinutes(String[] settings) {
        return (int)number(settings[FIRST],"Video clip limit (minutes)",0,1440,true);
    }

    private static double number(String text,String label,double min,double max,boolean integer) {
        double value;
        try { value=Double.parseDouble(text); }
        catch(NumberFormatException failure) { value=Double.NaN; }
        if(!Double.isFinite(value)||value<min||value>max||(integer&&value!=Math.rint(value)))
            throw new IllegalArgumentException(label+" must be between "+min+" and "+max);
        return value;
    }
}
