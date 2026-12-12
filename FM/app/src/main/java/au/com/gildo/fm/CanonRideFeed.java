package au.com.gildo.fm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** One session's GP observations. No camera requests or logging on the GPS worker. */
final class CanonRideFeed {
    record Change(Boolean riding, long time, Long fix) {}
    final long session;
    private final ArrayDeque<Change> changes = new ArrayDeque<>();
    private Boolean latest;
    private long validUntil;
    private final boolean takeoffOnly;
    private long videoWindow=-1, clip=-1, clipUntil=-1;
    CanonRideFeed(long session) { this(session,false); }
    CanonRideFeed(long session,boolean takeoffOnly) {
        this.session=session;
        this.takeoffOnly=takeoffOnly;
    }

    // A new window gets a distinct recording owner. A delayed Stop must finish before its successor starts.
    synchronized boolean videoWindow(long window,long until,long now) {
        if(!takeoffOnly) return false;
        if(until<=now) {
            boolean wasOpen=clip>=0;
            clip=-1;
            return wasOpen;
        }
        boolean opened=clip<0 || window!=videoWindow;
        if(opened) clip=now;
        videoWindow=window;
        clipUntil=until;
        return opened;
    }

    synchronized long recordingId(long now) {
        if(!takeoffOnly) return session;
        return now<clipUntil?clip:-1;
    }

    synchronized void publish(Boolean riding, long now, long expiry, Long fix) {
        expire(now);
        validUntil = expiry;
        change(riding, now, fix);
    }

    private void expire(long now) {
        if (latest != null && now > validUntil) change(null, validUntil + 1, null);
    }

    private void change(Boolean value, long now, Long fix) {
        if (Objects.equals(value, latest)) return;
        latest = value;
        changes.add(new Change(value, now, fix));
    }

    synchronized List<Change> drain(long now) {
        expire(now);
        var result = new ArrayList<>(changes);
        changes.clear();
        return result;
    }

    synchronized boolean confirmedOff(long now) {
        expire(now);
        return Boolean.FALSE.equals(latest);
    }
}
