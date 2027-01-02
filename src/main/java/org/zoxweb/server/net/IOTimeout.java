package org.zoxweb.server.net;

import org.zoxweb.server.logging.LogWrapper;
import org.zoxweb.server.task.TaskUtil;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.util.Appointment;
import org.zoxweb.shared.util.Cancellable;
import org.zoxweb.shared.util.UsageTracker;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Idle circuit breaker for one or more {@link UsageTracker}s. Every {@code duration} it looks
 * at the trackers: if any of them was used within the last {@code duration} it waits another
 * {@code duration}, otherwise it closes all of them.
 * <p>
 * The timer starts with the first tracker, in the constructor or in a later
 * {@link #addUsageTracker(UsageTracker...)}. Trackers can be added and removed at any time,
 * from any thread.
 * <p>
 * Two ways to end it: {@link #close()} stops the timer and closes every tracker,
 * {@link #cancel()} stops the timer and leaves the trackers open.
 */
public class IOTimeout implements Runnable, AutoCloseable, Cancellable {
    public static final LogWrapper log = new LogWrapper(IOTimeout.class).setEnabled(false);
    protected final long duration;
    protected volatile Appointment timeout = null;
    // read by the scheduler while workers may add or remove
    private final Set<UsageTracker> trackers = new CopyOnWriteArraySet<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    /**
     * @param duration the idle period in millis, also the interval between two checks
     * @param uTracker the trackers to watch, possibly none: the timer then starts with the
     *                 first {@link #addUsageTracker(UsageTracker...)}
     */
    public IOTimeout(long duration, UsageTracker... uTracker) {
        this.duration = duration;
        addUsageTracker(uTracker);
    }

    /**
     * The check, called by the scheduler every {@code duration}: waits another
     * {@code duration} if any tracker was used within the last one, otherwise closes this
     * timeout and with it every tracker. The close therefore happens between one and two
     * periods after the last usage.
     */
    public void run() {
        Appointment t = timeout;
        // nothing to watch: the last tracker was removed, the timer is already stopped
        if (t == null || closed.get() || trackers.isEmpty())
            return;

        for (UsageTracker tracker : trackers) {
            if (System.currentTimeMillis() - tracker.lastUsage() < t.getDelayInMillis()) {
                // refused if the appointment was closed in the meantime
                t.reset(false);
                return;
            }
        }
        if (log.isEnabled()) log.getLogger().info("timed out, closing " + trackers.size() + " tracker(s).");
        close();
    }

    /**
     * Add trackers to watch; nulls are skipped. Starts the timer if it is not running yet.
     * Nothing is added once this timeout is closed or cancelled.
     *
     * @param toAdd the trackers
     */
    public void addUsageTracker(UsageTracker... toAdd) {
        if (toAdd == null)
            return;
        // the monitor is for two adders only: the timer is started once
        synchronized (this) {
            if (closed.get() || isCancelled())
                return;
            for (UsageTracker tracker : toAdd) {
                if (tracker != null)
                    trackers.add(tracker);
            }
            if (timeout == null && !trackers.isEmpty())
                timeout = TaskUtil.defaultTaskScheduler().queue(duration, this);
        }
        // close() ran while this add was in progress: it may have missed the timer or the trackers
        if (closed.get()) {
            SharedIOUtil.close(timeout);
            SharedIOUtil.close(toAdd);
        }
    }

    /**
     * Stop watching trackers; nulls and unknown trackers are skipped. A removed tracker is not
     * closed and is no longer closed by this timeout. When the last tracker is removed the
     * timer is stopped; a later {@link #addUsageTracker(UsageTracker...)} starts a new one.
     *
     * @param toRemove the trackers
     * @return true if at least one tracker was removed
     */
    public boolean removeUsageTracker(UsageTracker... toRemove) {
        if (toRemove == null)
            return false;
        boolean ret = false;
        // same monitor as the add: the timer is stopped and started by one thread at a time
        synchronized (this) {
            for (UsageTracker tracker : toRemove) {
                if (tracker != null && trackers.remove(tracker))
                    ret = true;
            }
            if (trackers.isEmpty() && timeout != null && !closed.get()) {
                SharedIOUtil.close(timeout);
                timeout = null;
            }
        }
        return ret;
    }

    /**
     * Cancels the timer and closes every tracker. Safe to call more than once, and from a
     * tracker's own close. Does nothing once this timeout is cancelled.
     */
    @Override
    public void close() {
        if (!isCancelled() && closed.compareAndSet(false, true)) {
            SharedIOUtil.close(timeout);
            SharedIOUtil.close(trackers.toArray(new UsageTracker[0]));
        }
    }

    /**
     * Stops the timer and forgets the trackers without closing them: they stay open and are
     * no longer watched. After it {@link #close()} does nothing and
     * {@link #addUsageTracker(UsageTracker...)} adds nothing. Safe to call more than once.
     *
     * @return always true
     */
    @Override
    public synchronized boolean cancel() {
        if(cancelled.compareAndSet(false, true)) {

            if (timeout != null) {
                timeout.cancel();
            }

            trackers.clear();
        }
        return true;

    }

    /**
     * @return true once {@link #cancel()} was called
     */
    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    public UsageTracker[] trackers() {
        return trackers.toArray(new UsageTracker[0]);
    }
}
