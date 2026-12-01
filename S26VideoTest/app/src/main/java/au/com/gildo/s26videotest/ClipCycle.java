package au.com.gildo.s26videotest;

import android.os.Handler;
import android.os.SystemClock;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owns restart timing on the same worker that opens and closes each clip. */
final class ClipCycle {
    static final String LIMIT_REACHED = "time limit reached";
    record State(boolean active, long restartInMs) {}

    private final Handler worker;
    private final Consumer<State> observer;
    private final BiConsumer<String, String> log;
    private final Runnable resume = this::checkRestart;
    private BooleanSupplier startClip;
    private long delay, restartAt;
    private int clips;
    private String input;

    ClipCycle(Handler worker, Consumer<State> observer, BiConsumer<String, String> log) {
        this.worker = worker;
        this.observer = observer;
        this.log = log;
    }

    void start(String source, long limit, long restartDelay, BooleanSupplier start) {
        if (startClip != null) return;
        startClip = start;
        input = source;
        delay = restartDelay;
        clips = 0;
        event("cycle_started", "limit_ms=" + limit + " delay_ms=" + delay);
        openClip();
    }

    private void openClip() {
        restartAt = 0;
        clips++;
        observer.accept(new State(true, -1));
        event("cycle_clip_requested", "clip=" + clips);
        if (startClip.getAsBoolean()) event("cycle_clip_started", "clip=" + clips);
        else cancel("clip could not start");
    }

    void clipFinished(String reason, boolean success) {
        if (startClip == null) return;
        event("cycle_clip_finished", "clip=" + clips + " success=" + success + " reason=" + reason);
        if (!success || !LIMIT_REACHED.equals(reason)) {
            cancel(reason);
            return;
        }
        restartAt = SystemClock.elapsedRealtime() + delay;
        event("cycle_delay_started", "completed_clip=" + clips + " delay_ms=" + delay
                + " restart_elapsed_ms=" + restartAt);
        observer.accept(new State(true, delay));
        worker.postDelayed(resume, Math.min(delay, 1000));
    }

    private void checkRestart() {
        if (startClip == null) return;
        long remaining = restartAt - SystemClock.elapsedRealtime();
        if (remaining <= 0) {
            event("cycle_delay_finished", "next_clip=" + (clips + 1) + " late_ms=" + -remaining);
            openClip();
        } else {
            observer.accept(new State(true, remaining));
            worker.postDelayed(resume, Math.min(remaining, 1000));
        }
    }

    void cancel(String reason) {
        if (startClip == null) return;
        if (restartAt != 0) event("cycle_delay_cancelled", "reason=" + reason + " next_clip=" + (clips + 1));
        startClip = null;
        restartAt = 0;
        worker.removeCallbacks(resume);
        event("cycle_stopped", "reason=" + reason + " clips_requested=" + clips);
        observer.accept(new State(false, -1));
    }

    private void event(String name, String details) {
        log.accept(name, "input=" + input + " " + details);
    }
}
