package org.zoxweb.server.task;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class FutureCancelTest {

    private static final int WORKERS = 2;
    private static TaskProcessor tp;

    @BeforeAll
    static void setUp() {
        tp = new TaskProcessor("FCT", 200, WORKERS, Thread.NORM_PRIORITY, false);
    }

    @AfterAll
    static void tearDown() {
        tp.close();
    }

    private static void waitForIdle() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while ((tp.isBusy() || tp.availableExecutorThreads() != WORKERS) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }

    /**
     * Occupy every worker until the returned latch is released.
     */
    private static CountDownLatch holdAllWorkers() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(WORKERS);
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < WORKERS; i++) {
            tp.execute(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
            });
        }
        assertTrue(started.await(5, TimeUnit.SECONDS), "workers did not start");
        return release;
    }

    @Test
    public void getWaitsForResult() throws Exception {
        Future<String> f = tp.submit(() -> {
            Thread.sleep(200);
            return "value";
        });
        assertFalse(f.isDone());
        assertEquals("value", f.get());
        assertFalse(f.isCancelled());
        waitForIdle();
        assertTrue(f.isDone());
    }

    @Test
    public void cancelBeforeStart() throws Exception {
        CountDownLatch release = holdAllWorkers();
        AtomicBoolean ran = new AtomicBoolean(false);
        Future<String> f = tp.submit(() -> {
            ran.set(true);
            return "value";
        });

        assertTrue(f.cancel(false));
        assertTrue(f.isCancelled());
        assertTrue(f.isDone());
        assertFalse(f.cancel(false), "second cancel must fail");
        assertThrows(CancellationException.class, f::get);
        assertThrows(CancellationException.class, () -> f.get(1, TimeUnit.SECONDS));

        release.countDown();
        waitForIdle();
        assertFalse(ran.get(), "cancelled task must not run");
        assertEquals(WORKERS, tp.availableExecutorThreads());
    }

    @Test
    public void cancelWakesWaitingGet() throws Exception {
        CountDownLatch release = holdAllWorkers();
        Future<String> f = tp.submit(() -> "value");
        AtomicBoolean cancelledSeen = new AtomicBoolean(false);
        CountDownLatch waiterDone = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try {
                f.get();
            } catch (CancellationException e) {
                cancelledSeen.set(true);
            } catch (Exception e) {
                e.printStackTrace();
            }
            waiterDone.countDown();
        });
        waiter.start();
        Thread.sleep(200);

        assertTrue(f.cancel(false));
        assertTrue(waiterDone.await(5, TimeUnit.SECONDS), "get() was not woken by cancel");
        assertTrue(cancelledSeen.get());

        release.countDown();
        waitForIdle();
    }

    @Test
    public void cancelWhileRunningFails() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<String> f = tp.submit(() -> {
            started.countDown();
            release.await();
            return "value";
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));

        assertFalse(f.cancel(true));
        assertFalse(f.isCancelled());

        release.countDown();
        assertEquals("value", f.get());
        waitForIdle();
    }

    @Test
    public void cancelAfterDoneFails() throws Exception {
        Future<String> f = tp.submit(() -> "value");
        assertEquals("value", f.get());
        waitForIdle();

        assertFalse(f.cancel(false));
        assertFalse(f.isCancelled());
        assertTrue(f.isDone());
        assertEquals("value", f.get());
    }

    @Test
    public void manyCancelledTasksDoNotLeakWorkers() throws Exception {
        CountDownLatch release = holdAllWorkers();
        AtomicInteger ran = new AtomicInteger();
        int total = 100;
        int cancelled = 0;
        for (int i = 0; i < total; i++) {
            Future<Integer> f = tp.submit(ran::incrementAndGet);
            if (i % 2 == 0 && f.cancel(false))
                cancelled++;
        }
        assertEquals(total / 2, cancelled);

        release.countDown();
        waitForIdle();
        assertEquals(total - cancelled, ran.get());
        assertEquals(WORKERS, tp.availableExecutorThreads());
    }

    @Test
    public void plainTaskExecutorStillRuns() throws Exception {
        CountDownLatch executed = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        TaskExecutor te = new TaskExecutor() {
            public void executeTask(TaskEvent event) {
                executed.countDown();
            }

            public boolean isRunning() {
                return false;
            }

            public void finishTask(TaskEvent event) {
                finished.countDown();
            }
        };
        tp.queueTask(new TaskEvent(this, true, te));
        assertTrue(executed.await(5, TimeUnit.SECONDS));
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        waitForIdle();
    }

    @Test
    public void cancelMarkedCancelsOnlyMatchingTasks() throws Exception {
        CountDownLatch release = holdAllWorkers();
        AtomicInteger ranA = new AtomicInteger();
        AtomicInteger ranB = new AtomicInteger();
        List<Future<Integer>> marked = new ArrayList<>();
        List<Future<Integer>> others = new ArrayList<>();
        // the dispatcher takes the first task out of the queue while it waits for a worker
        tp.execute(() -> {
        });
        for (int i = 0; i < 3; i++)
            marked.add(tp.submitWithMarker(ranA::incrementAndGet, "A"));
        for (int i = 0; i < 2; i++)
            others.add(tp.submitWithMarker(ranB::incrementAndGet, "B"));

        assertEquals(3, tp.cancelMarked("A"));
        // already cancelled, nothing left to cancel
        assertEquals(0, tp.cancelMarked("A"));

        for (Future<Integer> f : marked) {
            assertTrue(f.isCancelled());
            assertThrows(CancellationException.class, f::get);
        }

        release.countDown();
        for (Future<Integer> f : others) {
            assertNotNull(f.get(5, TimeUnit.SECONDS));
            assertFalse(f.isCancelled());
        }
        waitForIdle();
        assertEquals(0, ranA.get());
        assertEquals(2, ranB.get());
        assertEquals(WORKERS, tp.availableExecutorThreads());
    }

    @Test
    public void cancelMarkedWithNoMatch() throws Exception {
        CountDownLatch release = holdAllWorkers();
        Future<String> f = tp.submitWithMarker(() -> "value", "A");
        assertEquals(0, tp.cancelMarked(null));
        assertEquals(0, tp.cancelMarked(""));
        assertEquals(0, tp.cancelMarked("unknown"));
        release.countDown();
        assertEquals("value", f.get(5, TimeUnit.SECONDS));
        waitForIdle();
    }

    @Test
    public void cancelMarkedScheduledTaskHandedToPool() throws Exception {
        TaskSchedulerProcessor tsp = new TaskSchedulerProcessor(tp);
        try {
            CountDownLatch release = holdAllWorkers();
            AtomicBoolean ran = new AtomicBoolean(false);
            Future<String> f;
            int cancelled = 0;
            try {
                // the dispatcher takes the first task out of the queue while it waits for a worker
                tp.execute(() -> {
                });
                f = tsp.scheduleWithMarker(() -> {
                    ran.set(true);
                    return "value";
                }, 0, TimeUnit.MILLISECONDS, "S");

                // the scheduler hands the task to the pool where it waits behind the held workers
                long deadline = System.currentTimeMillis() + 5000;
                while (cancelled == 0 && System.currentTimeMillis() < deadline) {
                    cancelled = tp.cancelMarked("S");
                    if (cancelled == 0)
                        Thread.sleep(10);
                }
            } finally {
                release.countDown();
            }
            assertEquals(1, cancelled);
            assertTrue(f.isCancelled());
            assertThrows(CancellationException.class, f::get);

            waitForIdle();
            assertFalse(ran.get());
            assertEquals(WORKERS, tp.availableExecutorThreads());
        } finally {
            tsp.close();
        }
    }
}
