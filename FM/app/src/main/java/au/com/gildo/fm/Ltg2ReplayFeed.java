package au.com.gildo.fm;

/** Preserves source timestamps even when multiple fixes come due during a GTi exchange. */
final class Ltg2ReplayFeed {
    private final SessionArchive.Run run;
    private final long start, origin, duration;
    private final Gpg2 gps;
    private final GoTo.Trace log;
    private int index;

    Ltg2ReplayFeed(SessionArchive.Run run,long start,Gpg2 gps,GoTo.Trace log) {
        this.run=run;
        this.start=start;
        origin=run.origin();
        duration=run.duration();
        this.gps=gps;
        this.log=log;
    }

    void read(long now) {
        while(index<run.raw.size()) {
            var fix=run.raw.get(index);
            long elapsed=fix.time()-origin;
            long due=start+elapsed;
            if(due>now) return;
            index++;
            log.event("gpg2_replay_fix","sourceRun",run.id,"packet",fix.id(),"sourceReceivedMs",fix.time(),
                "scheduledOffsetMs",elapsed,"deliveredOffsetMs",now-start,"receiverAccepted",fix.gps()!=null,"deviceId",fix.deviceId());
            gps.observe(fix.gps(),due,fix.rejection(),fix.deviceId());
        }
    }

    boolean finished(long now) {
        return index==run.raw.size() && now-start>=duration;
    }

    int delivered() { return index; }
}
