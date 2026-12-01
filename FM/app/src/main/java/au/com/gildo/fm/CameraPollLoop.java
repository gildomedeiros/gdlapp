package au.com.gildo.fm;
import java.util.concurrent.*;
/** Single-flight polling that never runs on the mount executor or the UI thread. */
final class CameraPollLoop implements AutoCloseable {
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(r->new Thread(r,"fm-camera"));
    private final Runnable read,recordingCheck;
    private ScheduledFuture<?> polling,recordingWatch;
    private long lastCompletedNanos;

    CameraPollLoop(Runnable read,long delayMs,Runnable recordingCheck){
        this.read=read;
        this.recordingCheck=recordingCheck;
        worker.execute(()->schedulePolling(delayMs));
    }
    void setInterval(long delayMs){worker.execute(()->schedulePolling(delayMs));}
    private void schedulePolling(long delayMs){
        if(polling!=null) polling.cancel(false);
        long firstDelay=lastCompletedNanos==0?0:Math.max(0,
            delayMs-TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-lastCompletedNanos));
        polling=worker.scheduleWithFixedDelay(()->{
            try { read.run(); }
            finally { lastCompletedNanos=System.nanoTime(); }
        },firstDelay,delayMs,TimeUnit.MILLISECONDS);
        if(recordingWatch!=null) recordingWatch.cancel(false);
        recordingWatch=delayMs>2000?worker.scheduleWithFixedDelay(recordingCheck,2000,2000,TimeUnit.MILLISECONDS):null;
    }
    void execute(Runnable work){worker.execute(work);}
    void after(Runnable work,long delayMs){worker.schedule(work,delayMs,TimeUnit.MILLISECONDS);}
    public void close(){worker.shutdownNow();}
}
