package au.com.gildo.fm;

import java.util.ArrayDeque;

/** One live run owns its drafts. Only the tracking worker writes the session log. */
final class LtfRunMarkers {
    private record Entry(long at,long wall,String description) {}
    final class Draft {
        private final long at,wall;
        private boolean saved;
        private Draft(long at,long wall) { this.at=at; this.wall=wall; }
        boolean save(String description) {
            synchronized(LtfRunMarkers.this) {
                if(closed || saved || description.trim().isEmpty()) return false;
                entries.addLast(new Entry(at,wall,description));
                saved=true;
                return true;
            }
        }
    }
    private boolean closed;
    private final ArrayDeque<Entry> entries=new ArrayDeque<>();
    synchronized Draft begin(long at,long wall) { return closed?null:new Draft(at,wall); }
    synchronized void close() { closed=true; }

    void drain(GoTo.Trace log) {
        while(true) {
            Entry e;
            synchronized(this) { e=entries.pollFirst(); }
            if(e==null) return;
            log.event("ltf_test_marker","markedAtMs",e.at(),"wallTimeMs",e.wall(),"description",e.description());
        }
    }
}
