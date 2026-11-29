package org.zoxweb.shared.util;

/**
 * Contract for a closeable resource that records when it was last used, so an
 * idle one can be detected and reclaimed.
 * <p>
 * The owner of the resource calls {@link #updateUsage()} on every meaningful
 * activity (a read, a completed write, ...). A watchdog then compares
 * {@link #lastUsage()} with the current time and, once the idle period exceeds
 * its limit, {@link #close() closes} the resource.
 * <p>
 * The usage value is an opaque {@code long} owned by the implementation. The
 * convention, followed by the NIO protocol handlers, is a timestamp in
 * milliseconds as returned by {@link System#currentTimeMillis()}; an
 * implementation is free to use another monotonic measure (a counter, a byte
 * total) as long as its readers agree on the unit.
 * <p>
 * Implementations are typically updated by worker threads and read by a
 * scheduler thread, so the stored value must be safely published (atomic or
 * volatile).
 * <p>
 * The interface also inherits {@link IsExpired}, letting an implementation
 * expose an explicit expiry state alongside the idle measurement, and
 * {@link AutoCloseable}, the action taken on the resource once it is deemed
 * idle or expired.
 */
public interface UsageTracker
        extends IsExpired, AutoCloseable {

    /**
     * Returns the most recently recorded usage value without modifying it.
     *
     * @return the last usage value, by convention the time in milliseconds of
     * the last recorded activity
     */
    long lastUsage();


    /**
     * Records activity now, using the implementation's own notion of the
     * current usage value, by convention the current time in milliseconds.
     *
     * @return the usage value after the update
     */
    long updateUsage();


    /**
     * Records activity with a caller-supplied usage value, replacing the
     * stored one. Useful when the caller already holds the timestamp of the
     * activity or needs to set a specific value.
     *
     * @param value the usage value to record, in the implementation's unit
     * @return the usage value after the update
     */
    long updateUsage(long value);

}
