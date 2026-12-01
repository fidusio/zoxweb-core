package org.zoxweb.shared.util;

/**
 * Callback through which a long-running operation (a transfer, a copy, a
 * batch job) reports its progress to an observer.
 * <p>
 * There is one callback, {@link #update(Number, Number)}, called as the work
 * advances. Each call is self-contained, it carries both where the operation
 * stands and where it is going:
 * <ul>
 * <li>{@code current} is the running amount of work done since the operation
 * started. Progress is reported cumulatively: the value is the total done so
 * far, not the increment since the previous call, so the observer keeps no
 * sum of its own.</li>
 * <li>{@code max} is the overall amount of work expected, the value
 * {@code current} reaches on completion. It is the same on every call of one
 * operation. When the operation does not know it, {@code max} is negative,
 * {@code -1} by convention.</li>
 * </ul>
 * The count starts at zero: with a known max the completion ratio is simply
 * {@code current / max}, and the operation is complete when {@code current}
 * reaches {@code max}. With an unknown max only the amount done can be shown.
 * <p>
 * The unit of work (bytes, records, steps) is defined by the reporting
 * operation; {@code current} and {@code max} are always expressed in the same
 * unit.
 * <p>
 * The callback is invoked on the thread that performs the operation, so an
 * implementation must return quickly and hand any slow work (a UI refresh, a
 * log write) to another thread.
 * <p>
 * The interface has a single method, it can be written as a lambda:
 * <pre>{@code
 * ProgressMonitor<Long> monitor = (current, max) ->
 *         System.out.println(max > 0 ? (current * 100 / max) + "%" : current + " bytes");
 * }</pre>
 *
 * @param <T> the numeric type the amount of work is counted in, for instance
 *            {@link Long} for a byte count
 */
public interface ProgressMonitor<T extends Number> {

    /**
     * Reports the progress of the operation.
     * <p>
     * {@code current} is the running total, not a delta: successive calls
     * carry non-decreasing values that go from zero toward {@code max}.
     *
     * @param current the amount of work completed so far, since the start of
     *                the operation
     * @param max     the overall amount of work expected for the whole
     *                operation, negative ({@code -1}) if it is unknown
     */
    void update(T current, T max);

}
