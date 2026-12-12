package au.com.gildo.fm;

/** Status of the existing device exchanges displayed on the main screen. */
record ConnectionFlag(Level level, String label) {
    enum Level { IDLE, PENDING, GOOD, FAILED }
    enum Channel {
        GDL("Hotspot Wi-Fi"), GPS("GPS"), SURFER_BATTERY("Surfer battery"), GTI("GTi"), CALIBRATION("Calibration"), TARGET_ELEVATION("Target elevation"), CANON("Canon link"), RECORDING("Recording"),
        EVENTS("Canon events"), ZOOM("Zoom"), VIDEO_INPUT("Video input");

        final String title;
        Channel(String title) { this.title = title; }
    }

    static final long HELLO_INTERVAL_MS=5_000;
    static final long RECEIVER_WINDOW_MS=2*HELLO_INTERVAL_MS;

    record GpsReading(long packet, long receivedMs, int satellites, String simulatorId) {}

    static ConnectionFlag gps(long now,long lastReceiverMs,GpsReading reading,double maxAgeMs,String simulatorId) {
        boolean simulated=simulatorId!=null;
        if(!simulated && (lastReceiverMs<0 || now-lastReceiverMs>RECEIVER_WINDOW_MS))
            return failed("No receiver data");
        if(reading==null || !java.util.Objects.equals(simulatorId,reading.simulatorId()))
            return pending(simulated?"Simulator · No fresh fix":"Receiver OK · No fresh fix");

        long age=now-reading.receivedMs();
        boolean hasFix=reading.packet()>=0;
        boolean fresh=hasFix && age<=maxAgeMs;
        if(simulated) {
            if(fresh) return good("Simulator · Fix #"+reading.packet());
            return pending("Simulator · No fresh fix · "+age/1000+" s ago");
        }

        String label=fresh?"Fix #"+reading.packet():"Receiver OK · No fresh fix";
        if(!fresh && hasFix) label+=" · "+age/1000+" s ago";
        if(fresh || age<=RECEIVER_WINDOW_MS) {
            label+=" · "+reading.satellites()+" sats";
            if(reading.satellites()<10) return failed(label);
        }
        return fresh?good("GPS OK · "+label):pending(label);
    }

    static ConnectionFlag idle(String label) { return new ConnectionFlag(Level.IDLE, label); }
    static ConnectionFlag pending(String label) { return new ConnectionFlag(Level.PENDING, label); }
    static ConnectionFlag good(String label) { return new ConnectionFlag(Level.GOOD, label); }
    static ConnectionFlag failed(String label) { return new ConnectionFlag(Level.FAILED, label); }
}
