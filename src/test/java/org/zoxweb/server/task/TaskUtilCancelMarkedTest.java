package org.zoxweb.server.task;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests TaskUtil.cancelMarked on the default task processor and the default task scheduler.
 */
public class TaskUtilCancelMarkedTest {

    private static final long LONG_DELAY = 60;

    private static void waitForIdle() throws InterruptedException {
        TaskProcessor tp = TaskUtil.defaultTaskProcessor();
        long deadline = System.currentTimeMillis() + 5000;
        while ((tp.isBusy() || tp.availableExecutorThreads() != tp.workersThreadCapacity()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }

    /**
     * Occupy every worker of the default task processor until the returned latch is released,
     * then queue one unmarked task: the dispatcher takes it out of the queue while it waits for a worker.
     */
    private static CountDownLatch holdAllWorkers() throws InterruptedException {
        TaskProcessor tp = TaskUtil.defaultTaskProcessor();
        waitForIdle();
        int workers = tp.workersThreadCapacity();
        CountDownLatch started = new CountDownLatch(workers);
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < workers; i++) {
            tp.execute(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
            });
        }
        if (!started.await(5, TimeUnit.SECONDS)) {
            release.countDown();
            fail("workers did not start");
        }
        tp.execute(() -> {
        });
        return release;
    }

    @Test
    public void noMatch() {
        assertEquals(0, TaskUtil.cancelMarked(null));
        assertEquals(0, TaskUtil.cancelMarked(""));
        assertEquals(0, TaskUtil.cancelMarked("unknown-marker"));
    }

    @Test
    public void cancelsScheduledTasks() {
        AtomicInteger ran = new AtomicInteger();
        for (int i = 0; i < 3; i++)
            TaskUtil.scheduleWithMarker((Runnable) ran::incrementAndGet, LONG_DELAY, TimeUnit.SECONDS, "sched-A");
        TaskUtil.scheduleWithMarker((Runnable) ran::incrementAndGet, LONG_DELAY, TimeUnit.SECONDS, "sched-B");

        int pending = TaskUtil.defaultTaskScheduler().pendingTasks();
        assertEquals(3, TaskUtil.cancelMarked("sched-A"));
        assertEquals(pending - 3, TaskUtil.defaultTaskScheduler().pendingTasks());
        // nothing left with that marker
        assertEquals(0, TaskUtil.cancelMarked("sched-A"));

        // the other marker was not touched
        assertEquals(1, TaskUtil.cancelMarked("sched-B"));
        assertEquals(0, ran.get());
    }

    @Test
    public void cancelsTasksWaitingInTheProcessor() throws Exception {
        CountDownLatch release = holdAllWorkers();
        AtomicInteger ranA = new AtomicInteger();
        AtomicInteger ranB = new AtomicInteger();
        List<Future<Integer>> marked = new ArrayList<>();
        List<Future<Integer>> others = new ArrayList<>();
        int cancelled;
        try {
            for (int i = 0; i < 3; i++)
                marked.add(TaskUtil.submitWithMarker(ranA::incrementAndGet, "pool-A"));
            for (int i = 0; i < 2; i++)
                others.add(TaskUtil.submitWithMarker(ranB::incrementAndGet, "pool-B"));
            cancelled = TaskUtil.cancelMarked("pool-A");
        } finally {
            release.countDown();
        }

        assertEquals(3, cancelled);
        for (Future<Integer> f : marked) {
            assertTrue(f.isCancelled());
            assertThrows(CancellationException.class, f::get);
        }
        for (Future<Integer> f : others) {
            assertNotNull(f.get(5, TimeUnit.SECONDS));
            assertFalse(f.isCancelled());
        }
        waitForIdle();
        assertEquals(0, ranA.get());
        assertEquals(2, ranB.get());
        assertEquals(TaskUtil.defaultTaskProcessor().workersThreadCapacity(), TaskUtil.defaultTaskProcessor().availableExecutorThreads());
    }

    @Test
    public void cancelsInSchedulerAndProcessorTogether() throws Exception {
        CountDownLatch release = holdAllWorkers();
        AtomicInteger ran = new AtomicInteger();
        List<Future<Integer>> inPool = new ArrayList<>();
        int cancelled;
        try {
            // 1 still waiting for its delay in the scheduler, 2 waiting for a worker in the processor
            TaskUtil.scheduleWithMarker((Runnable) ran::incrementAndGet, LONG_DELAY, TimeUnit.SECONDS, "both");
            for (int i = 0; i < 2; i++)
                inPool.add(TaskUtil.submitWithMarker(ran::incrementAndGet, "both"));
            cancelled = TaskUtil.cancelMarked("both");
        } finally {
            release.countDown();
        }

        assertEquals(3, cancelled);
        for (Future<Integer> f : inPool)
            assertThrows(CancellationException.class, f::get);
        waitForIdle();
        assertEquals(0, ran.get());
    }
}
