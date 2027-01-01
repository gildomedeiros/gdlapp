package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Live calibration. Only the tracking worker edits the path or changes the motor target. */
final class LtfSimulation {
    enum Action { ENABLE, EXIT, OUT, IN, CW, ACW, HOME, TILT, APPLY_TILT, CANCEL_TILT, HS }
    record Command(Action action,double value,long session) {}
    record Step(double cw,double out,double range) {}
    record State(long session,long until,double home,List<Step> path,String pan,double gap,String message,
                 LtfElevations saved,LtfElevations calculated) {
        boolean active() { return until>=0; }
        Step last() { return path.get(path.size()-1); }
    }
    interface Save { void setting(int index,double value); }
    private final ConcurrentLinkedQueue<Command> commands=new ConcurrentLinkedQueue<>();
    private final Runnable wake;
    private final Save save;
    private final GoTo.Point pivot;
    private final GoTo.Trace log;
    private final long duration;
    private final double minimum;
    private volatile double distance;
    private volatile Ltf.Speeds speeds;
    private long serial,until=-1,sequence;
    private double homeBearing,homeRange;
    private Gpf.Fix home;
    private volatile Gpf.Fix target;
    private final ArrayList<Step> steps=new ArrayList<>();
    private List<Step> path=List.of();
    private String message="";
    private double landmarkRange=Double.NaN;
    private Integer tiltCount;
    private LtfElevations saved=LtfElevations.UNKNOWN,calculated=LtfElevations.UNKNOWN;
    private volatile State state=new State(0,-1,0,List.of(),"",Double.NaN,"",saved,calculated);
    private boolean closed;
    int testSide;
    boolean hold;

    LtfSimulation(GoTo.Point pivot,double minimum,GoTo.Trace log,double distance,long duration,
                  Ltf.Speeds speeds,Save save,Runnable wake) {
        this.pivot=pivot;
        this.minimum=Math.max(.1,minimum);
        this.log=log;
        this.distance=distance;
        this.duration=duration;
        this.speeds=speeds;
        this.save=save;
        this.wake=wake;
    }
    void calibration(GoTo.Point landmark,double targetHeight) {
        landmarkRange=Geo.distance(pivot.lat(),pivot.lon(),landmark.lat(),landmark.lon());
        saved=new LtfElevations(pivot.elevation(),landmark.elevation(),targetHeight);
    }
    void tiltReading(Integer count) {
        tiltCount=count;
        if(count==null) calculated=LtfElevations.UNKNOWN;
    }
    void updateElevations(GoTo.Reference ref,int cpr,double targetHeight) {
        if(saved.target()!=targetHeight) saved=new LtfElevations(pivot.elevation(),saved.landmark(),targetHeight);
        if(tiltCount!=null && active()) calculated=saved.estimates(ref,tiltCount,cpr,landmarkRange,
            Geo.distance(pivot.lat(),pivot.lon(),target.raw().lat(),target.raw().lon()));
    }
    State state() { return state; }
    double distance() { return distance; }
    Ltf.Speeds speeds() { return speeds; }
    boolean active() { return target!=null; }
    long until() { return until; }
    Gpf.Fix target() { return target; }
    void request(Action action,double value) {
        commands.add(new Command(action,value,state.session()));
        wake.run();
    }
    // Queue persistence immediately, even if Stop LTF is the next UI event.
    synchronized void multiplier(double value) {
        if(closed || !active() || !Double.isFinite(value) || value<=0 || value==speeds.multiplier()) return;
        speeds=new Ltf.Speeds(speeds.first(),speeds.baseline(),value);
        save.setting(FmService.LTF_RESTART_MULT,value);
        wake.run();
    }
    synchronized void close() { closed=true; }
    // A Heltec tap or source change can arrive while the Enable press awaits the worker.
    void cancelPending() { commands.clear(); }
    Command poll() {
        Command c;
        while((c=commands.poll())!=null) if(c.session()==serial) return c;
        return null;
    }
    void status(String pan,double gap) {
        state=new State(serial,until,homeRange,path,pan,gap,message,saved,calculated);
    }
    void message(String text) { message=text; }
    boolean start(Gpf.Fix real,long now) {
        if(real==null || !real.inRange()) {
            message="Waiting for a fresh GPS fix in range. Try again.";
            status("",Double.NaN);
            return false;
        }
        var p=real.raw();
        homeRange=Geo.distance(pivot.lat(),pivot.lon(),p.lat(),p.lon());
        homeBearing=Geo.bearing(pivot.lat(),pivot.lon(),p.lat(),p.lon());
        home=real;
        serial++;
        until=now+duration;
        log.event("ltf_sim_start","homePacket",real.packet(),"atMs",now,"untilMs",until,
            "homeRangeM",homeRange,"homeBearing",homeBearing,"latitude",p.lat(),"longitude",p.lon(),
            "multiplier",speeds.multiplier(),"stepM",distance);
        move(Action.HOME,0,now);
        return true;
    }
    void exit(long now,String reason) {
        if(!active()) return;
        log.event("ltf_sim_exit","atMs",now,"reason",reason,"homePacket",home.packet(),"steps",steps.size()-1);
        serial++;
        tiltReading(null);
        target=home=null;
        steps.clear();
        path=List.of();
        until=-1;
        homeRange=0;
        testSide=0;
        hold=false;
        message="";
        status("",Double.NaN);
    }
    boolean move(Action action,double metres,long now) {
        double x=0,y=0;
        if(action!=Action.HOME) {
            if(!(metres>0) || !Double.isFinite(metres)) return false;
            var last=steps.get(steps.size()-1);
            x=last.cw(); y=last.out();
            switch(action) {
                case OUT -> y+=metres;
                case IN -> y-=metres;
                case CW -> x+=metres;
                case ACW -> x-=metres;
                default -> throw new IllegalArgumentException("Unknown direction");
            }
        }
        double along=homeRange+y, range=Math.hypot(x,along);
        if(along<=0 || range<minimum || !(range<Math.PI*Geo.EARTH_RADIUS_M)) {
            message="Move rejected · stay beyond the pivot and outside the minimum range.";
            log.event("ltf_sim_rejected","action",action.name(),"distanceM",metres,"minimumM",minimum);
            return false;
        }
        var point=x==0 && y==0 ? home.raw() : Geo.destination(pivot,homeBearing+Math.toDegrees(Math.atan2(x,along)),range);
        if(action!=Action.HOME && distance!=metres) {
            distance=metres;
            save.setting(FmService.LTF_SIM_DISTANCE,distance);
        }
        tiltReading(null);
        steps.add(new Step(x,y,range));
        path=List.copyOf(steps);
        target=new Gpf.Fix(--sequence,now,new GoTo.Point(point.lat(),point.lon(),home.raw().elevation()),true,false);
        hold=false;
        testSide=0;
        message="";
        log.event("ltf_sim_target","atMs",now,"homePacket",home.packet(),"step",steps.size()-1,
            "simPacket",sequence,"direction",action.name(),"distanceM",metres,"cwM",x,"outM",y,
            "rangeM",range,"latitude",point.lat(),"longitude",point.lon(),"leadM",0);
        status("Target selected",Double.NaN);
        return true;
    }
}
