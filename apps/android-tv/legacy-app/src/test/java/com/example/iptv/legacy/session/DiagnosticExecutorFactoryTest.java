package com.example.iptv.legacy.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class DiagnosticExecutorFactoryTest {
    @Test
    public void keepsOnlyLatestWaitingDiagnostic() throws Exception {
        ExecutorService executor = DiagnosticExecutorFactory.create();
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch releaseFirst = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(2);
        final List<Integer> executed = Collections.synchronizedList(new ArrayList<Integer>());

        executor.execute(task(1, executed, firstStarted, releaseFirst, finished));
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
        executor.execute(task(2, executed, null, null, finished));
        executor.execute(task(3, executed, null, null, finished));
        releaseFirst.countDown();

        assertTrue(finished.await(2, TimeUnit.SECONDS));
        executor.shutdownNow();
        assertEquals(Arrays.asList(1, 3), executed);
    }

    private static Runnable task(final int value, final List<Integer> executed,
                                 final CountDownLatch started,
                                 final CountDownLatch release,
                                 final CountDownLatch finished) {
        return new Runnable() {
            @Override
            public void run() {
                executed.add(Integer.valueOf(value));
                if (started != null) {
                    started.countDown();
                }
                if (release != null) {
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                }
                finished.countDown();
            }
        };
    }
}
