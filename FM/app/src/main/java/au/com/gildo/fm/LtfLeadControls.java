package au.com.gildo.fm;

import java.util.ArrayDeque;

/** Run-local selections. Only the worker writes to the session trace. */
final class LtfLeadControls implements Ltf.Selection {
    private volatile Gpf.AimOptions selected;
    private Gpf.AimOptions underway;
    private boolean underwayRide;
    private final long origin;
    private final ArrayDeque<Edit> edits=new ArrayDeque<>();
    private record Edit(long time,Long packet,String action,Gpf.AimOptions before,Gpf.AimOptions after,Gpf.AimOptions active,boolean pending) {}
    LtfLeadControls(int side,double lead,long origin) {
        this(side,lead,true,origin);
    }
    LtfLeadControls(int side,double lead,boolean enabled,long origin) {
        this(side,lead,enabled,true,origin);
    }
    LtfLeadControls(int side,double lead,boolean enabled,boolean afterTakeoff,long origin) {
        this(side,lead,enabled,afterTakeoff,Gpf.RidePan.HS_SAME,false,origin);
    }
    LtfLeadControls(int side,double lead,boolean enabled,boolean afterTakeoff,Gpf.RidePan pan,boolean opposite,long origin) {
        selected=new Gpf.AimOptions(side,enabled,lead,0,afterTakeoff,pan,opposite);
        this.origin=origin;
    }
    public Gpf.AimOptions get() { return selected; }
    public synchronized boolean latch(Gpf.AimOptions options) {
        return latch(options,options,false);
    }
    public synchronized boolean latch(Gpf.AimOptions options,Gpf.AimOptions applied,boolean ride) {
        if (!selected.equals(options)) return false;
        underwayRide=ride;
        underway=applied;
        return true;
    }
    public synchronized void release() { underway=null; }
    synchronized void edit(String action,long time,Long packet) {
        var old=selected;
        int side=old.side(); boolean use=old.useLead(), after=old.leadAfterTakeoff(); double metres=old.leadM();
        Gpf.RidePan pan=old.ridePan();
        boolean opposite=old.oppositeGoto();
        switch(action) {
            case "increase" -> metres+=1;
            case "decrease" -> metres=Math.max(0,metres-1);
            case "enable" -> use=true;
            case "disable" -> use=false;
            case "enable after takeoff" -> after=true;
            case "disable after takeoff" -> after=false;
            case "switch side" -> side=-side;
            case "GOTOF opposite" -> opposite=true;
            case "GOTOF same" -> opposite=false;
            default -> pan=Gpf.RidePan.valueOf(action);
        }
        var next=new Gpf.AimOptions(side,use,metres,old.revision()+1,after,pan,opposite);
        edits.add(new Edit(time,packet,action,old,next,underway,underway!=null && !underway.sameAim(next.forMove(underwayRide))));
        selected=next;
    }
    void drain(GoTo.Trace trace) {
        for (;;) {
            Edit e;
            synchronized(this) { e=edits.poll(); }
            if(e==null)return;
            var b=e.before; var a=e.after; var m=e.active;
            trace.event("ltf_lead_change","tapMs",e.time,"changeElapsedMs",e.time-origin,"packet",e.packet,
                "action",e.action,"oldBranch",b.branch(),"branch",a.branch(),"oldRidePan",b.ridePan().name(),
                "ridePan",a.ridePan().name(),"previousGotoOpposite",b.oppositeGoto(),"gotoOpposite",a.oppositeGoto(),"selectionId",a.revision(),"previousLeadM",b.leadM(),"selectedLeadM",a.leadM(),
                "previousEnableLeadAfterTakeoff",b.leadAfterTakeoff(),"enableLeadAfterTakeoff",a.leadAfterTakeoff(),
                "previousUseLead",b.useLead(),"useLead",a.useLead(),"previousSide",b.side(),"side",a.side(),
                "previousSignedLeadM",b.side()*b.appliedM(),"signedLeadM",a.side()*a.appliedM(),
                "panUnderway",m!=null,"activeSignedLeadM",m==null?null:m.side()*m.appliedM(),
                "pending",e.pending);
        }
    }
}
