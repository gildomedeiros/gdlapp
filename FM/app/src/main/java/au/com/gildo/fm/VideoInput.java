package au.com.gildo.fm;

enum VideoInput {
    CANON("canon", "Canon"), PHONE("phone video", "Phone video"), HDMI("hdmi input", "HDMI input");

    final String label;
    final String displayName;
    VideoInput(String label,String displayName) { this.label=label; this.displayName=displayName; }

    ConnectionFlag flag(ConnectionFlag evidence) {
        if(evidence.level()==ConnectionFlag.Level.IDLE)
            return ConnectionFlag.pending(displayName+" · "+(this==CANON?"Waiting for camera":"Awaiting capture"));
        String detail=evidence.label();
        String prefix=label+" · ";
        if(detail.startsWith(prefix)) detail=detail.substring(prefix.length());
        return new ConnectionFlag(evidence.level(),displayName+" · "+detail);
    }

    long canonRecordingSession(long trackingPress) { return this==CANON?trackingPress:-1; }
    boolean recordsLocally() { return this==PHONE || this==HDMI; }
    boolean usesCanonControls() { return this!=PHONE; }

    static VideoInput parse(String value) {
        for(VideoInput input:values()) if(input.label.equalsIgnoreCase(value.trim())) return input;
        throw new IllegalArgumentException("Video input must be canon, phone video or hdmi input");
    }
}
