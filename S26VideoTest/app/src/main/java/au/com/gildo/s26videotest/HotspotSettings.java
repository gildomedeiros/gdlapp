package au.com.gildo.s26videotest;

import android.content.SharedPreferences;


import java.nio.charset.StandardCharsets;

/** File-backed connection credentials, kept separate from the settings arrays used in run logs. */
record HotspotSettings(String name,String password) {
    static final String NAME_KEY="Wi-Fi hotspot name", PASSWORD_KEY="Wi-Fi hotspot password";
    static final HotspotSettings DEFAULT=new HotspotSettings("GDL_LORA","gdl12345");

    HotspotSettings {
        if(name.isEmpty() || name.getBytes(StandardCharsets.UTF_8).length>32)
            throw new IllegalArgumentException("Wi-Fi hotspot name must be 1–32 UTF-8 bytes");
        if(!password.isEmpty() && !password.matches("[ -~]{8,63}"))
            throw new IllegalArgumentException("Use an 8–63 character printable ASCII Wi-Fi password or leave it empty for an open network");
    }

    static HotspotSettings cached(SharedPreferences prefs) {
        return new HotspotSettings(prefs.getString(NAME_KEY,DEFAULT.name),prefs.getString(PASSWORD_KEY,DEFAULT.password));
    }

    void cache(SharedPreferences prefs) {
        prefs.edit().putString(NAME_KEY,name).putString(PASSWORD_KEY,password).apply();
    }

    @Override public String toString() { return name; }
}

