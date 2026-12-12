package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** The GPS clock keeps running while the mount worker waits for a GTi reply. */
final class ReplayGpsFeed implements AutoCloseable {
    record Batch(Long packet, int delivered, GoTo.Point position, long receivedAt,
                 LiveGpsFilter.Snapshot published, List<LiveGpsSource.Fix> accepted) {}

    private final SessionArchive.Run run;
    private final long start, origin;
    private final double elevation;
    private final LiveGpsFilter gp;
    private final LiveGpsSource source;
    private final GoTo.Trace log;
    private final LongSupplier clock;
    private final BooleanSupplier active;
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
    private final ArrayList<LiveGpsSource.Fix> pending=new ArrayList<>();
    private int index;
    private long latestAt=-1;
    private Long packet;
    private GoTo.Point position;
    private boolean closed;
    private RuntimeException failure;

    ReplayGpsFeed(SessionArchive.Run run,long start,double elevation,LiveGpsFilter gp,GoTo.Trace log,
                  LongSupplier clock,BooleanSupplier active) {
        this.run=run; this.start=start; origin=run.origin(); this.elevation=elevation;
        this.gp=gp; this.log=log; this.clock=clock; this.active=active;
        source=new LiveGpsSource(start);
    }

    synchronized void start() { schedule(); }

    private void schedule() {
        if(closed || index>=run.raw.size() || !active.getAsBoolean()) return;
        long due=start+(run.raw.get(index).time()-origin);
        timer.schedule(this::onTimer,Math.max(0,due-clock.getAsLong()),TimeUnit.MILLISECONDS);
    }

    private synchronized void onTimer() {
        if(closed) return;
        try {
            deliverDue(clock.getAsLong());
            schedule();
        } catch(RuntimeException e) { failure=e; }
    }

    private void deliverDue(long now) {
        while(index<run.raw.size() && active.getAsBoolean()) {
            var raw=run.raw.get(index);
            long offset=raw.time()-origin, received=start+offset;
            if(received>now) break;
            index++;
            packet=raw.id();
            gp.expire(received);
            log.event("replay_raw_fix","packet",packet,"sourceReceivedMs",raw.time(),"scheduledOffsetMs",offset,
                "deliveredOffsetMs",clock.getAsLong()-start,"senderMs",raw.sender(),"latitude",raw.lat(),
                "longitude",raw.lon(),"deviceId",raw.deviceId(),"receiverAccepted",raw.gps()!=null,"rejection",raw.rejection(),
                "sourceWallMs",run.wall+(raw.time()-run.press));
            if(raw.gps()==null) { gp.reject(packet,raw.rejection()); continue; }
            var fix=source.toFilterInput(raw.gps(),received,run.geometry.mount(),elevation,true);
            position=fix.raw(); latestAt=received;
            var before=gp.latest();
            if(!gp.accept(fix,received)) continue;
            pending.add(fix);
            var published=gp.latest();
            if(published!=null && (before==null || published.revision()!=before.revision())) {
                log.event("replay_gp_published_fix","packet",published.fix().packet().sequence,
                    "revision",published.revision(),"latitude",published.fix().target().lat(),"longitude",published.fix().target().lon(),
                    "direction",published.direction().name(),"panLeadM",published.panLeadM(),"scheduledOffsetMs",offset);
            }
        }
    }

    synchronized Batch read(long now) {
        if(failure!=null) throw failure;
        deliverDue(now);
        gp.expire(now);
        var fixes=new ArrayList<>(pending);
        pending.clear();
        return new Batch(packet,index,position,latestAt,gp.latest(),fixes);
    }

    synchronized int delivered() { return index; }
    @Override public synchronized void close() { closed=true; timer.shutdownNow(); }
}
