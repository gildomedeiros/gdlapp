package au.com.gildo.fm;

import java.util.ArrayDeque;

/** Run-local selections. Only the worker writes to the session trace. */
final class LtfLeadControls implements Ltf.Selection {
    private volatile Gpf.AimOptions selected;
    private Gpf.AimOptions underway;
    private final long origin;
    private final ArrayDeque<Edit> edits=new ArrayDeque<>();
    private record Edit(long time,Long packet,String action,Gpf.AimOptions before,Gpf.AimOptions after,Gpf.AimOptions active) {}
    LtfLeadControls(int side,double lead,long origin) {
        this(side,lead,true,origin);
    }
    LtfLeadControls(int side,double lead,boolean enabled,long origin) {
        selected=new Gpf.AimOptions(side,enabled,lead,0);
        this.origin=origin;
    }
    public Gpf.AimOptions get() { return selected; }
    public synchronized boolean latch(Gpf.AimOptions options) {
        if (!selected.equals(options)) return false;
        underway=options;
        return true;
    }
    public synchronized void release() { underway=null; }
    synchronized void edit(String action,long time,Long packet) {
        var old=selected;
        int side=old.side(); boolean use=old.useLead(); double metres=old.leadM();
        switch(action) {
            case "increase" -> metres+=1;
            case "decrease" -> metres=Math.max(0,metres-1);
            case "enable" -> use=true;
            case "disable" -> use=false;
            case "switch side" -> side=-side;
            default -> throw new IllegalArgumentException(action);
        }
        var next=new Gpf.AimOptions(side,use,metres,old.revision()+1);
        edits.add(new Edit(time,packet,action,old,next,underway));
        selected=next;
    }
    void drain(GoTo.Trace trace) {
        for (;;) {
            Edit e;
            synchronized(this) { e=edits.poll(); }
            if(e==null)return;
            var b=e.before; var a=e.after; var m=e.active;
            trace.event("ltf_lead_change","tapMs",e.time,"changeElapsedMs",e.time-origin,"packet",e.packet,
                "action",e.action,"selectionId",a.revision(),"previousLeadM",b.leadM(),"selectedLeadM",a.leadM(),
                "previousUseLead",b.useLead(),"useLead",a.useLead(),"previousSide",b.side(),"side",a.side(),
                "previousSignedLeadM",b.side()*b.appliedM(),"signedLeadM",a.side()*a.appliedM(),
                "panUnderway",m!=null,"activeSignedLeadM",m==null?null:m.side()*m.appliedM(),
                "pending",m!=null && !m.sameAim(a));
        }
    }
}
