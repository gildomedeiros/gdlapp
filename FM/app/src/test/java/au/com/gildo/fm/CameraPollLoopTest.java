package au.com.gildo.fm;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class CameraPollLoopTest {
    @Test public void commandsRunBetweenPollsAndShorterIntervalTakesEffectWithoutRestart() throws Exception {
        CountDownLatch firstRead=new CountDownLatch(1);
        CountDownLatch nextRead=new CountDownLatch(1);
        CountDownLatch command=new CountDownLatch(1);
        AtomicInteger reads=new AtomicInteger();
        try(CameraPollLoop loop=new CameraPollLoop(()->{
            if(reads.incrementAndGet()==1) firstRead.countDown();
            else nextRead.countDown();
        },60_000,()->{})) {
            assertTrue(firstRead.await(3,TimeUnit.SECONDS));
            loop.execute(command::countDown);
            assertTrue(command.await(3,TimeUnit.SECONDS));
            assertEquals(1,reads.get());
            loop.setInterval(100);
            assertTrue(nextRead.await(3,TimeUnit.SECONDS));
        }
    }
}
