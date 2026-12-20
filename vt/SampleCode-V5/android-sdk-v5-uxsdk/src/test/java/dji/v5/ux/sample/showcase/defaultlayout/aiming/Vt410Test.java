package dji.v5.ux.sample.showcase.defaultlayout.aiming;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Real Loko wire records through the production session and route planner, with a simulated command port. */
public final class Vt410Test {
    private static final double DEG=ComeToMeTest.DEG;
    private static int checks;
    static void check(boolean pass,String message) {
        checks++;
        if(!pass)throw new AssertionError(message);
    }
    static void near(double expected,double value,String what) {
        check(Math.abs(expected-value)<.00001,what+" expected "+expected+" got "+value);
    }
    static void configs(Path assets)throws Exception {
        String raw=Files.readString(assets.resolve("vt_settings.json"));
        VtSettingsConfig defaults=VtSettingsConfig.parse(raw,RetreatSettings.defaults());
        check(defaults.mode.equals("diagonal"),"new folder default");
        near(15,defaults.positioningAngleStepDegrees,"default step");
        near(.3,defaults.tapArrivalSpeedPerMetre,"default tap arrival");
        JsonObject o=JsonParser.parseString(raw).getAsJsonObject();
        o.remove("positioningAngleStepDegrees");
        o.remove("tapArrivalSpeedPerMetre");
        o.addProperty("mode","front");
        VtSettingsConfig old=VtSettingsConfig.parse(o.toString(),RetreatSettings.defaults());
        check(old.mode.equals("front"),"keep existing mode");
        near(15,old.positioningAngleStepDegrees,"missing step");
        near(.3,old.tapArrivalSpeedPerMetre,"missing tap arrival");
        o.addProperty("positioningAngleStepDegrees",10);
        near(10,VtSettingsConfig.parse(o.toString(),RetreatSettings.defaults()).positioningAngleStepDegrees,"explicit 10 preserved");
        for(String value:new String[]{"0","-1","0.41","null","true","\"0.3\"","1e400"}) {
            o.add("tapArrivalSpeedPerMetre",JsonParser.parseString(value));
            try { VtSettingsConfig.parse(o.toString(),RetreatSettings.defaults());throw new AssertionError(value); }
            catch(IllegalArgumentException expected){checks++;}
        }
        o.addProperty("tapArrivalSpeedPerMetre",.25);
        for(String value:new String[]{"0","-3","80.1","null","true","\"5\"","1e400"}) {
            o.add("positioningAngleStepDegrees",JsonParser.parseString(value));
            try { VtSettingsConfig.parse(o.toString(),RetreatSettings.defaults());throw new AssertionError(value); }
            catch(IllegalArgumentException expected){checks++;}
        }
        o.addProperty("mode","diagonal");
        o.addProperty("positioningAngleStepDegrees",12.5);
        o.addProperty("waveLineId","beach");
        WaveLineLibrary.Profile beach=new WaveLineLibrary.Profile("beach","Beach",shore(),"manual","2026-12-17",0,0,0,0);
        String library=new WaveLineLibrary(List.of(beach)).json();
        VtSessionConfig config=VtSessionConfig.load40(file->file.equals("vt_settings.json")?o.toString():
            file.equals("vt_wave_lines.json")?library:Files.readString(assets.resolve(file)));
        near(12.5,config.positioning.positioningAngleStepDegrees,"load custom step");
        near(12.5,config.positioning.withAngle(-55).positioningAngleStepDegrees,"preserve step on replan");
        near(.25,config.positioning.withAngle(-55).tapArrivalSpeedPerMetre,"preserve custom tap slope");
    }

    static WaveLineGeometry shore(){return new WaveLineGeometry(0,-50*DEG,0,50*DEG,"leftOfAToB");}
    static final class Pilot implements AimingSession.Port {
        long time=10000,seq;
        double angle=35,radius=36,surferNorth,forward,right;
        String problem;
        final WaveLinePositioning preset;
        final FullSessionLog log;
        final LoRaInput input;
        final AimingSession core=new AimingSession(this);
        final ComeToMeController m=core.movement;
        final List<TapPositioning.Decision> decisions=new ArrayList<>();
        final List<ComeToMeController.JourneyOutcome> outcomes=new ArrayList<>();
        AimingSession.Authority authority=new AimingSession.Authority(AimingSession.Owner.RC,false,false);
        AimingSession.Completion enable;
        Pilot(){this("diagonal",10,35,null);}
        Pilot(String mode,double step,double start,Path output) {
            this(mode,step,start,output,23,60,.3);
        }
        Pilot(String mode,double step,double start,Path output,double minimum,double firstRadius,double slope) {
            angle=start;
            preset=new WaveLinePositioning(shore(),"beach",mode,"left",3,minimum,start,5,0,299,2,step,slope);
            log=new FullSessionLog(name->Files.newOutputStream(output.resolve("vt410-log.jsonl")),
                    error->{throw new AssertionError(error);},"4.0.10-test");
            if(output!=null)log.enable();
            input=new LoRaInput((a,b)->{},log);
            core.configuredYawOffset=-4;
            gps();
            // First hover establishes the boundary well behind the later filming point.
            radius=firstRadius;
            core.startAiming();enable.complete(true);
            authority=new AimingSession.Authority(AimingSession.Owner.MSDK,true,false);core.tick();
            authority=new AimingSession.Authority(AimingSession.Owner.MSDK,true,true);core.tick();
            radius=36;
            advance(200);
            check(core.state()==AimingSession.State.AIMING,"activated");
        }
        public void journeyOutcome(ComeToMeController.JourneyOutcome o){outcomes.add(o);}
        public void tapDecision(TapPositioning.Decision d){decisions.add(d);d.record(log,core.sessionId(),core.cycleId);}
        public LoRaInput tapInput(){return input;}
        public WaveLinePositioning positioningSettings(){return preset;}
        public ComeToMeSettings movementSettings(){
            return new ComeToMeSettings(true,36,150,8,.1,1000,60000,5,2000,-25,-10,15,8,4,300,10);
        }
        public RetreatSettings retreatSettings(){
            boolean enabled=preset.retreatRadius>0;
            return new RetreatSettings(enabled,enabled?preset.retreatRadius:23,1000,2,1000);
        }
        public long now(){return time;}
        public AimingSession.Inputs inputs(){
            double a=Math.toRadians(angle);
            return new AimingSession.Inputs(input.currentFix(),-radius*Math.cos(a)*DEG,
                radius*Math.sin(a)*DEG,0,time,problem,true);
        }
        public AimingSession.Authority authority(){return authority;}
        public void enable(AimingSession.Completion callback){enable=callback;}
        public void disable(AimingSession.Completion callback){callback.complete(true);}
        public void advanced(){}
        public void sendYaw(double y){forward=right=0;}
        public void sendMotion(double yaw,double f,double r){forward=f;right=r;}
        void gps(){input.receive("RX,GPS,"+(++seq)+","+time+","+(surferNorth*DEG)+",0,18,0.7,-92,7.5,0,1,4219",time);}
        void advance(int ms){
            while(ms>0){int dt=Math.min(100,ms);time+=dt;ms-=dt;gps();core.tick();}
        }
        void tap(String type,int id){input.receive(packet(type,1,7,id),time);core.tick();}
        void single(int id){tap("SINGLE_TAP",id);}
        void twice(int id){tap("DOUBLE_TAP",id);}
        String packet(String type,int device,int boot,int id){
            return "RX,EVENT,"+type+","+device+","+boot+","+id+","+time;
        }
        void target(double expected){near(expected,m.positioning.angleDegrees,"target at "+time);}
        TapPositioning.Decision last(){return decisions.get(decisions.size()-1);}
    }

    static void singleAndReplacement() {
        Pilot p=new Pilot();
        check(p.m.phase==ComeToMeController.Phase.HOLDING,"start from hold");
        p.single(1);p.angle=38;p.advance(1999);p.target(35);
        check(p.m.taps.pending() && !p.m.approaching(),"no premature move");
        p.advance(1);p.target(45);
        check(p.m.approaching()&&p.m.tapRoute,"first single starts S04");
        near(-4,p.core.appliedYawOffset,"aim stays independent");
        near(35,p.preset.angleDegrees,"session preset immutable");
        long firstRoute=p.m.journeyId;
        p.advance(1000);p.single(2);
        check(p.m.journeyId==firstRoute && p.m.approaching(),"keep current route while pending");
        p.advance(2000);p.target(48);
        check(p.m.journeyId>firstRoute && p.last().cancelledRoute,"replan existing route");
        check(p.outcomes.stream().anyMatch(o->o.cause.equals("tap_reposition")),"cancel logged");
        near(p.time,p.m.destinationFixTime,"new GPS snapshot");
        p.advance(100);
        check(Math.hypot(p.forward,p.right)>0,"new route sent via normal guards");
        p.angle=47;p.advance(100);
        check(!p.m.approaching()&&!p.m.tapRoute,"arrival ends tap braking");
        p.twice(3);p.target(37);
        p.core.stopAiming("user_stop");p.single(4);check(!p.m.taps.pending(),"no stopped tap");
        p.m.start(p.movementSettings(),p.time);p.m.positioning=p.preset;p.target(35);
    }

    static void timing(Path out)throws Exception {
        Pilot p=new Pilot("diagonal",10,35,out);
        String one=p.packet("SINGLE_TAP",1,7,1);
        p.input.receive((one+"\n").repeat(6),p.time);p.core.tick();
        check(p.decisions.size()==1 && p.m.taps.pending(),"retries count once");
        p.advance(1900);p.time+=100;p.gps();p.single(2);p.target(25);
        check(p.last().gesture.equals("PAIRED_SINGLE")&&!p.m.taps.pending(),"2 s inclusive");
        MovementCycleLog.record(p.log,p.core,p.time,p.core.cycleId,p.forward,p.right);
        p.advance(2100);p.target(25);
        p.log.disable("test");
        long deadline=System.currentTimeMillis()+5000;
        while(p.log.busy()&&System.currentTimeMillis()<deadline)Thread.sleep(5);
        check(!p.log.busy(),"log closed");
        p=new Pilot();
        p.input.receive(p.packet("SINGLE_TAP",1,7,11)+"\n"+p.packet("SINGLE_TAP",1,7,12)
            +"\n"+p.packet("SINGLE_TAP",1,7,13),p.time);
        p.core.tick();p.target(25);
        check(p.m.taps.pending(),"third single opens another window");
        p.advance(2000);p.target(45);
        p=new Pilot();
        p.single(1);p.advance(1900);p.time+=101;p.gps();p.single(2);p.target(45);
        p.advance(2000);p.target(45);
        p=new Pilot();
        p.single(1);p.advance(400);p.twice(2);p.target(25);p.advance(2000);p.target(25);
        p=new Pilot();
        p.single(1);p.input.receive(p.packet("SINGLE_TAP",1,8,1),p.time);p.core.tick();
        p.target(35);p.advance(2000);p.target(45);
        p=new Pilot();
        p.input.receive(p.packet("DOUBLE_TAP",3,7,1),p.time);p.core.tick();p.target(35);
        check(p.last().status.equals("ignored"),"ignore other device");
    }

    static void gates() {
        Pilot p=new Pilot();
        p.angle=25;p.advance(200);
        long oldRoute=p.m.journeyId;
        p.single(1);p.advance(2000);p.target(35);
        check(p.last().cancelledRoute && p.m.journeyId>oldRoute && p.m.destinationFixTime==p.time,
            "same angle replaces frozen ordinary route with a fresh fix");
        p=new Pilot();
        p.angle=15;p.advance(200);check(p.m.approaching()&&!p.m.tapRoute,"ordinary S04");
        p.single(1);p.advance(2000);p.target(25);
        check(p.m.approaching(),"replaced ordinary S04 using actual angle");
        p.single(2);p.advance(400);p.surferNorth=3;p.advance(100);
        check(p.m.riding && !p.m.approaching() && !p.m.taps.pending(),"ride preempts route and pending tap");
        p.twice(3);p.target(25);check(p.last().reason.equals("ride"),"ignore riding");
        p.advance(2100);p.target(25);
        check(!p.m.riding && p.m.approaching(),"resume retained target");
        p=new Pilot();
        p.single(1);p.advance(1900);p.radius=20;p.advance(100);
        check(p.core.retreat.active && !p.m.taps.pending(),"retreat overrides expiring tap");
        p.twice(2);p.target(35);
        p.radius=36;p.advance(1000);check(p.core.retreat.cooling(p.time),"retreat cooldown");
        p.twice(3);p.target(35);check(p.last().reason.equals("cooldown"),"ignore cooldown");
        p.advance(1200);p.target(35);
        p=new Pilot();
        p.single(1);p.input.receive("RAW,NOFIX,4,19,0,379,-89,8.0,0,1,3490",p.time);
        p.advance(2100);p.target(35);check(!p.m.taps.pending(),"NOFIX even between ticks");
        p=new Pilot();
        p.single(1);p.problem="pilot_stick";p.advance(100);
        check(p.core.state()==AimingSession.State.PAUSED && !p.m.taps.pending(),"pause flushes pending single");
        p.twice(2);p.target(35);
        p=new Pilot();
        p.single(1);p.core.stopAiming("test");check(!p.m.taps.pending(),"stop cancels pending");
        p=new Pilot("front",10,0,null);p.twice(1);p.target(0);
        check(p.last().reason.equals("diagonal_required"),"front unchanged");
        p=new Pilot("sideways",10,0,null);p.twice(1);p.target(0);
        p=new Pilot("diagonal",12.5,-35,null);p.twice(1);p.target(-47.5);p.twice(2);p.target(-47.5);
        p.angle=-55;p.twice(3);p.target(-67.5);p.angle=-70;p.twice(4);p.target(-80);long journey=p.m.journeyId;
        p.twice(5);p.target(-80);check(p.m.journeyId==journey,"clamp no-op leaves route alone");
        p=new Pilot("diagonal",10,75,null);p.single(1);p.advance(2000);p.target(80);
        check(!p.m.approaching(),"5 degree tolerance preserved");
        p=new Pilot();p.advance(60000);
        check(p.m.returning(),"return under way");p.twice(1);p.target(35);
        check(p.m.returning() && p.last().reason.equals("return"),"return takes priority");
        p=new Pilot();p.single(1);
        for(int i=2;i<=35;i++)p.input.receive(p.packet("SINGLE_TAP",1,7,i),p.time);
        p.advance(2300);p.target(35);
        check(!p.m.taps.pending(),"no partial gesture after queue overflow");
        p=new Pilot();p.m.phase=ComeToMeController.Phase.STOPPED;
        p.twice(1);p.target(35);check(p.last().reason.equals("movement_timeout"),"timeout is latched");
        p=new Pilot();
        p.input.receive("RAW,NOFIX,4,19,0,379,-89,8.0,0,1,3490\n"+p.packet("DOUBLE_TAP",1,7,1),p.time);
        p.advance(100);p.target(35);
        check(p.last().status.equals("ignored"),"fresh fix after tap cannot backfill NOFIX");
        p=new Pilot();p.advance(1000);p.surferNorth=3;p.time+=100;p.gps();p.twice(1);
        p.target(35);check(p.m.riding && p.last().reason.equals("ride"),"same-tick ride wins over double");
        p=new Pilot();p.single(1);p.advance(1900);p.surferNorth=3;p.advance(100);
        p.target(35);check(p.m.riding && !p.m.taps.pending(),"ride wins at exact single deadline");
        p=new Pilot();p.single(1);p.advance(100);p.input.disconnected("lost");p.advance(2100);p.target(35);
        check(!p.m.taps.pending(),"reconnect never replays an unconfirmed tap");
    }
    public static void main(String[] args)throws Exception {
        configs(Path.of(args[0]));
        singleAndReplacement();
        timing(Path.of(args[1]));
        gates();
        System.out.println("PASS: "+checks+" VT 4.0.10 wire, gesture, planning, ride and priority checks");
    }
}
