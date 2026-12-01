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
    CanonRideFeed(long session) { this.session = session; }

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
