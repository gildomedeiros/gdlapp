package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class VideoClipTimerTest {
    private final List<String> events=new ArrayList<>();
    private boolean active=true, saveSucceeds=true, stopDuringSave=false;
    private Runnable due;
    private long delayMs;
    private int deadlines;

    private boolean save() {
        events.add("save");
        if(stopDuringSave) active=false;
        return saveSucceeds;
    }

    private VideoClipTimer timer(int minutes) {
        return new VideoClipTimer(minutes,()->active,this::save,()->events.add("start"));
    }

    private void schedule(Runnable task,long delay) {
        deadlines++;
        due=task;
        delayMs=delay;
    }

    @Test public void everyStartedClipGetsItsFullLimitAndSavesBeforeRestart() {
        VideoClipTimer timer=timer(20);
        for(int clip=1;clip<=3;clip++) {
            timer.started(this::schedule);
            timer.started(this::schedule);
            assertEquals(clip,deadlines);
            assertEquals(1_200_000L,delayMs);
            due.run();
            due.run();
        }
        assertEquals(List.of("save","start","save","start","save","start"),events);
    }

    @Test public void zeroKeepsContinuousRecording() {
        VideoClipTimer timer=timer(0);
        timer.started(this::schedule);
        assertNull(due);
        timer.run();
        assertTrue(events.isEmpty());
    }

    @Test public void customDurationIsMeasuredFromRecorderStart() {
        VideoClipTimer timer=timer(7);
        assertNull(due);
        timer.started(this::schedule);
        assertEquals(420_000L,delayMs);
    }

    @Test public void stopBeforeDeadlineLeavesSavingToTheStopHandler() {
        VideoClipTimer timer=timer(1);
        timer.started(this::schedule);
        active=false;
        due.run();
        assertTrue(events.isEmpty());
    }

    @Test public void cancellingTheDeadlineMakesAnAlreadyQueuedCallbackHarmless() {
        VideoClipTimer timer=timer(1);
        timer.started(this::schedule);
        timer.cancel();
        due.run();
        assertTrue(events.isEmpty());
    }

    @Test public void stopDuringSaveFinishesThatFileOnly() {
        stopDuringSave=true;
        VideoClipTimer timer=timer(1);
        timer.started(this::schedule);
        due.run();
        assertEquals(List.of("save"),events);
    }

    @Test public void failedSaveEndsRotation() {
        saveSucceeds=false;
        VideoClipTimer timer=timer(1);
        timer.started(this::schedule);
        due.run();
        assertEquals(List.of("save"),events);
    }
}
