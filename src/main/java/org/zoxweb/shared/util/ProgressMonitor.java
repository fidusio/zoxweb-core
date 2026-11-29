package org.zoxweb.shared.util;

/**
 * Callback through which a long-running operation (a transfer, a copy, a
 * batch job) reports its progress to an observer.
 * <p>
 * Progress is reported cumulatively: each call carries the running amount of
 * work done since the operation started, not the increment since the previous
 * call. The observer needs no state of its own; with a known total, the
 * completion ratio is simply {@code current / total}.
 * <p>
 * The unit of work (bytes, records, steps) is defined by the reporting
 * operation; {@code current} and {@code total} are always expressed in the
 * same unit.
 */
public interface ProgressMonitor {

    /**
     * Reports progress when the overall amount of work is unknown.
     * <p>
     * Equivalent to {@link #update(long, long) update(current, -1)}.
     *
     * @param current the amount of work completed so far, since the start of
     *                the operation
     */
    default void update(long current){
        update(current, -1);
    }

    /**
     * Reports progress along with the overall amount of work expected.
     *
     * @param delta the amount of work since last update
     * @param total   the overall amount of work expected for the whole
     *                operation, or {@code -1} if it is unknown
     */
    void update(long delta, long total);
}
