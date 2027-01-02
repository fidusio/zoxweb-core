package org.zoxweb.server.net;

import org.junit.jupiter.api.Test;
import org.zoxweb.shared.util.UsageTracker;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

public class IOTimeoutTest {

    private static final long DURATION = 200;
    // long enough for the check to have run at least twice
    private static final long SETTLE = 4 * DURATION;

    static class Tracker implements UsageTracker {
        final AtomicLong usage = new AtomicLong(System.currentTimeMillis());
        final AtomicInteger closeCount = new AtomicInteger();

        @Override
        public long lastUsage() {
            return usage.get();
        }

        @Override
        public long updateUsage() {
            return updateUsage(System.currentTimeMillis());
        }

        @Override
        public long updateUsage(long value) {
            usage.set(value);
            return value;
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
        }
    }

    private static boolean waitForClose(Tracker t, long maxMillis) throws InterruptedException {
        long end = System.currentTimeMillis() + maxMillis;
        while (t.closeCount.get() == 0 && System.currentTimeMillis() < end)
            Thread.sleep(20);
        return t.closeCount.get() > 0;
    }

    @Test
    public void idleTrackerIsClosed() throws InterruptedException {
        Tracker t = new Tracker();
        IOTimeout iot = new IOTimeout(DURATION, t);
        assertTrue(waitForClose(t, 10 * DURATION), "idle tracker was not closed");
        assertFalse(iot.isCancelled());
    }

    @Test
    public void cancelLeavesTrackersOpen() throws InterruptedException {
        Tracker t = new Tracker();
        IOTimeout iot = new IOTimeout(DURATION, t);
        assertFalse(iot.isCancelled());

        assertTrue(iot.cancel());
        assertTrue(iot.isCancelled());
        assertTrue(iot.trackers().length == 0, "trackers not forgotten");
        // second call is harmless
        assertTrue(iot.cancel());

        Thread.sleep(SETTLE);
        assertEquals(0, t.closeCount.get(), "cancelled timeout closed the tracker");
    }

    @Test
    public void closeAfterCancelDoesNothing() {
        Tracker t = new Tracker();
        IOTimeout iot = new IOTimeout(DURATION, t);
        iot.cancel();
        iot.close();
        assertEquals(0, t.closeCount.get(), "close after cancel closed the tracker");
    }

    @Test
    public void addAfterCancelIsRefused() throws InterruptedException {
        IOTimeout iot = new IOTimeout(DURATION, new Tracker());
        iot.cancel();

        Tracker late = new Tracker();
        iot.addUsageTracker(late);
        assertTrue(iot.trackers().length == 0, "tracker added after cancel");

        Thread.sleep(SETTLE);
        assertEquals(0, late.closeCount.get(), "tracker added after cancel was closed");
    }

    @Test
    public void cancelWithoutTrackers() {
        // no tracker: the timer never started
        IOTimeout iot = new IOTimeout(DURATION);
        assertTrue(iot.cancel());
        assertTrue(iot.isCancelled());
    }

    @Test
    public void cancelAfterCloseIsHarmless() {
        Tracker t = new Tracker();
        IOTimeout iot = new IOTimeout(DURATION, t);
        iot.close();
        assertEquals(1, t.closeCount.get());

        assertTrue(iot.cancel());
        assertTrue(iot.isCancelled());
        assertEquals(1, t.closeCount.get(), "tracker closed twice");
    }
}
