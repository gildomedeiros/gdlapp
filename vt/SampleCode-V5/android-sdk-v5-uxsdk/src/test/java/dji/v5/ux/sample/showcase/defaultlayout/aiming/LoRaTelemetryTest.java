package dji.v5.ux.sample.showcase.defaultlayout.aiming;
public final class LoRaTelemetryTest {
    static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
    static LoRaTelemetry packet(long seq,long ms){return LoRaTelemetry.parse("RX,GPS,"+seq+","+ms+",-28.08159,153.39186,23,0.6,-107,7.7,0,1,4219");}
    static AimingSession.Inputs input(double accuracy,long fixTime){return new AimingSession.Inputs(new AimingSession.Fix(0.001,0,accuracy,fixTime),0,0,90,10000,null,true);}
    private static void lokoGround() throws Exception {
        String gps = "RX,GPS,42,22142,-28.07945,153.40157,18,0.7,-92,7.5,0";
        String noFix = "RAW,NOFIX,42,22400,0,379,-89,8.0,0";
        String tap = "RX,EVENT,SINGLE_TAP,3,113659244,7,22500";
        String doubleTap = "RX,EVENT,DOUBLE_TAP,3,113659244,8,4294967295";
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        FullSessionLog log = new FullSessionLog(name -> output, error -> { throw new AssertionError(error); });
        java.util.List<String> diagnostics = new java.util.ArrayList<>();
        LoRaInput input = new LoRaInput((type, detail) -> diagnostics.add(type), log);
        log.enable();

        input.receive(noFix + ",3,3490\r\n" + tap + "\n", 1000);
        check(input.currentFix() == null && input.details().contains("3.490 V"), "Battery before first fix");
        LoRaTelemetry.Tap first = input.latestTap();
        check(first.gesture == LoRaTelemetry.Gesture.SINGLE_TAP && first.eventNumber == 7, "Tap during NOFIX");
        input.receive(gps + ",1,4219", 1500);
        AimingSession.Fix fix = input.currentFix();
        check(fix.sequence == 42 && fix.time == 1500 && fix.sampleTime == 22142
                && fix.lat == -28.07945 && fix.lon == 153.40157, "Original GPS identity, times and position");
        check(input.batterySummary().contains("4.219 V"), "GPS battery");
        for (int i = 1; i < 6; i++) input.receive(tap, 1500 + i);
        check(input.latestTap() == first && input.currentFix() == fix, "Tap retries leave GPS and gesture intact");

        for (String bad : new String[]{gps, gps + ",4219", noFix, noFix + ",4218",
                gps + ",1,4219,0", noFix + ",3,3490,0", "RAW,NOFIX,42,0,x,379,-89,8.0,0,3,0",
                "RX,EVENT,SINGLE_TAP,1,7,8,4294967296", "RX,EVENT,DOUBLE_TAP,-1,1,2,3",
                "RX,EVENT,DOUBLE_TAP,1,-1,2,3", "RX,EVENT,SINGLE_TAP,1,7,4294967296,0",
                "RX,EVENT,SINGLE_TAP,1,2,3", "RX,EVENT,UNKNOWN,1,7,8,9"}) {
            int before = diagnostics.size();
            input.receive(bad, 1600);
            check(diagnostics.size() == before + 1 && diagnostics.get(before).equals("lora_rejected"),
                    "Expected rejection for " + bad);
        }
        check(input.currentFix() == fix && input.latestTap() == first
                && input.batterySummary().contains("4.219 V"), "Invalid records do not replace valid data");

        input.receive(noFix + ",1,0\nRX,EVENT,broken\n" + doubleTap, 2000);
        check(input.currentFix() == null && input.batterySummary().contains("Unavailable"),
                "NOFIX suppresses live target, zero battery unavailable");
        LoRaTelemetry.Tap second = input.latestTap();
        check(second.gesture == LoRaTelemetry.Gesture.DOUBLE_TAP && second.senderMs == 4294967295L,
                "Double tap follows malformed line, uint32 maximum accepted");
        input.receive(gps + ",1,4219\n" + tap, 2200);
        check(input.currentFix() == null && input.latestTap() == second, "Retries cannot revive NOFIX or replay taps");
        input.receive("RX,GPS,43,23142,-28.07946,153.40158,18,0.7,-92,7.5,0,1,0", 2500);
        check(input.currentFix().sequence == 43 && input.currentFix().time == 2500
                && input.batterySummary().contains("Unavailable"), "Fresh GPS restores aiming input even at zero mV");
        input.receive("RX,EVENT,SINGLE_TAP,3,113659245,7,1\nRX,EVENT,SINGLE_TAP,2,113659245,7,1", 2600);
        check(input.latestTap().deviceId == 2 && input.currentFix().time == 2500, "New device and boot identities");
        input.disconnected("Disconnected");
        input.receive(tap, 2700);
        check(input.currentFix() == null && input.latestTap() == null, "Reconnect preserves retry history");

        log.disable("finished");
        log.shutdown();
        check(log.awaitClosed(), "Log drain");
        String events = output.toString("UTF-8");
        check(events.split("\"event\":\"lora_tap\"", -1).length - 1 == 4, "One record per logical tap");
        check(events.contains("\"lastFixAtMs\":1500") && events.contains("\"batteryMv\":3490")
                && events.contains("\"batteryMv\":4219"), "Original fix timestamp and both voltages logged");
        check(!diagnostics.contains("lora_gap"), "NOFIX and taps do not advance GPS sequence");
    }

    public static void main(String[] args) throws Exception {
        lokoGround();
        check(packet(1,500).snr==7.7,"Decimal SNR");
        check(packet(1,500).deviceId==1 && packet(1,500).batteryMv==4219,"GPS metadata");
        LoRaTelemetry.Tracker t=new LoRaTelemetry.Tracker();
        check(t.accept(packet(100,50000),1000),"First");
        check(!t.accept(packet(100,50000),2000),"Repeat ignored");
        check(!t.accept(packet(99,49500),2100),"Older ignored");
        check(t.accept(packet(104,52000),3000)&&t.gaps==3,"Gap counts without replay");
        check(!t.accept(packet(105,52000),3500),"Frozen sender time ignored");
        check(!t.accept(packet(1,500),4000),"Restart pending");
        check(!t.accept(packet(1,500),4100),"Restart duplicate ignored");
        check(!t.accept(packet(2,1000),4500),"Restart needs third sample");
        check(t.accept(packet(3,1500),5000)&&t.restarts==1,"Confirmed restarted stream");
        LoRaTelemetry.Tracker wrap=new LoRaTelemetry.Tracker();
        wrap.accept(packet(4294967295L,4294967200L),1000);
        check(wrap.accept(packet(0,400),1500),"Unsigned counters wrap");
        for(String bad:new String[]{"GDL_LILYGO_READY","RAW,NOFIX,1,500", "RX,GPS,1,500,NaN,1,8,1,-90,2,0,1,4219","RX,GPS,1,500,91,1,8,1,-90,2,0,1,4219","RX,GPS,1,500,1,1,8,1,-90,NaN,0,1,4219","RX,GPS,1,500,1,1,0,1,-90,2,0,1,4219"}){
            boolean rejected=false;try{LoRaTelemetry.parse(bad);}catch(IllegalArgumentException e){rejected=true;}check(rejected,"Bad input must not produce target");
        }
        for(double accuracy:new double[]{Double.NaN,0,50,Double.POSITIVE_INFINITY})check(input(accuracy,10000).validate(10000)==null,"Accuracy does not gate either source");
        check("stale_gps".equals(input(Double.NaN,6999).validate(10000)),"Freshness still enforced without accuracy");
        check(input(Double.NaN,7000).validate(10000)==null,"Three second boundary unchanged");
        AimingSession.Inputs near=new AimingSession.Inputs(new AimingSession.Fix(0,0,Double.NaN,10000),0,0,90,10000,null,true);
        // CAM3 v2.7: Coincident coordinates are allowed; aiming sends zero instead of pausing.
        check(near.validate(10000)==null,"No minimum-distance gate");
        AimingSession.Inputs invalid=new AimingSession.Inputs(new AimingSession.Fix(Double.NaN,0,Double.NaN,10000),0,0,90,10000,null,true);
        check("gps_quality".equals(invalid.validate(10000)),"Invalid coordinates rejected");
        // Feed accepted radio positions through the actual existing state machine.
        AimingSessionTest.Fake f=new AimingSessionTest.Fake();f.aiming();
        long last=f.time;
        f.time+=3001;f.input=f.data(f.time,last,null,true);f.core.tick();
        check(f.core.state()==AimingSession.State.PAUSED,"LoRa outage pauses existing aiming");
        // VT 3.1: GPS-only pause resumes on the first valid fix, without another dwell.
        f.advance(100);check(f.core.state()==AimingSession.State.AIMING,"Fresh GPS resumes immediately");
        System.out.println("PASS: Loko Ground mixed datagrams, tap retries, NOFIX, voltage, logs, GPS counters and pause/recovery");
    }
}
