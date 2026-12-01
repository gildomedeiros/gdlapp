package au.com.gildo.fm;

import java.util.function.BooleanSupplier;

/** One deadline per local clip. Stop can arrive from the UI while the worker saves the MP4. */
final class VideoClipTimer implements Runnable {
    interface Schedule { void after(Runnable task,long delayMs); }

    private final int minutes;
    private final BooleanSupplier sessionActive, saveClip;
    private final Runnable nextClip;
    private boolean armed;

    VideoClipTimer(int minutes,BooleanSupplier sessionActive,BooleanSupplier saveClip,Runnable nextClip) {
        this.minutes=minutes;
        this.sessionActive=sessionActive;
        this.saveClip=saveClip;
        this.nextClip=nextClip;
    }

    void started(Schedule schedule) {
        if(armed || minutes==0) return;
        armed=true;
        schedule.after(this,minutes*60_000L);
    }

    void cancel() { armed=false; }

    @Override public void run() {
        if(!armed) return;
        armed=false;
        if(sessionActive.getAsBoolean() && saveClip.getAsBoolean() && sessionActive.getAsBoolean()) nextClip.run();
    }
}
