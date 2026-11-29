package org.zoxweb.shared.util;

import org.zoxweb.shared.data.Range;

/**
 * Converts a value into its percentage position inside a fixed range
 * {@code [min, max]}: {@code min} maps to 0, {@code max} maps to 100 and the
 * values in between are interpolated linearly.
 * <pre>
 * percent = (value - min) * 100 / (max - min)
 * </pre>
 * Typical use is progress reporting, for example
 * {@code new PercentConverter(0, total).iPercent(current)}.
 * <p>
 * Precision:
 * <ul>
 * <li>A converter created with {@code int} or {@code long} bounds computes the
 * integer results ({@link #iPercent(long)}, {@link #lPercent(long)}) in exact
 * integer arithmetic, whatever the magnitude of the bounds.</li>
 * <li>Everything else is computed in {@code double}.</li>
 * <li>In both cases the bounds are exact: {@code min} always yields 0 and
 * {@code max} always yields 100.</li>
 * </ul>
 * The integer results are truncated toward zero, not rounded: 99.9 is reported
 * as 99, so 100 is reached only when the value reaches {@code max}.
 * <p>
 * Values outside the range are not clamped: a value below {@code min} yields a
 * negative percentage and a value above {@code max} yields more than 100.
 * <p>
 * Instances are immutable and thread safe.
 */
public class PercentConverter
{
    // largest distance from min that can be multiplied by 100 without overflowing a long
    private static final long MAX_EXACT_DISTANCE = Long.MAX_VALUE / 100;

    private final double min;
    private final double max;
    private final long lMin;
    private final long lMax;
    // true if created with integer bounds and the span max - min fits in a long
    private final boolean integral;


    /**
     * Create a converter over an {@code int} range.
     *
     * @param min the value that maps to 0 percent
     * @param max the value that maps to 100 percent
     * @throws IllegalArgumentException if min is not less than max
     */
    public PercentConverter(int min, int max)
    {
        this((long) min, (long) max);
    }

    /**
     * Create a converter over a {@code long} range.
     *
     * @param min the value that maps to 0 percent
     * @param max the value that maps to 100 percent
     * @throws IllegalArgumentException if min is not less than max
     */
    public PercentConverter(long min, long max)
    {
        if (min >= max)
            throw new IllegalArgumentException(min + " >= " + max);
        this.min = (double) min;
        this.max = (double) max;
        this.lMin = min;
        this.lMax = max;
        // max - min overflows when the bounds are further apart than Long.MAX_VALUE
        this.integral = (max - min) > 0;
    }

    /**
     * Create a converter over a {@code float} range.
     *
     * @param min the value that maps to 0 percent
     * @param max the value that maps to 100 percent
     * @throws IllegalArgumentException if min is not less than max, or if either is NaN
     */
    public PercentConverter(float min, float max)
    {
        this((double) min, (double) max);
    }

    /**
     * Create a converter over a {@code double} range.
     *
     * @param min the value that maps to 0 percent
     * @param max the value that maps to 100 percent
     * @throws IllegalArgumentException if min is not less than max, or if either is NaN
     */
    public PercentConverter(double min, double max)
    {
        // written as a negation so that NaN is rejected too
        if (!(min < max))
            throw new IllegalArgumentException(min + " >= " + max);
        this.min = min;
        this.max = max;
        this.lMin = (long) min;
        this.lMax = (long) max;
        this.integral = false;
    }


    /**
     * Convert a value to its percentage, as a {@code float}.
     *
     * @param value to convert
     * @return the percentage, 0 for min and 100 for max, not clamped
     */
    public float fPercent(float value)
    {
        return (float) dPercent((double) value);
    }

    /**
     * Convert a value to its percentage, as an {@code int} truncated toward zero.
     *
     * @param value to convert
     * @return the percentage, 0 for min and 100 for max, not clamped
     */
    public int iPercent(int value)
    {
        return iPercent((long) value);
    }

    /**
     * Convert a value to its percentage, as an {@code int} truncated toward zero.
     * A result outside the {@code int} range is limited to
     * {@link Integer#MIN_VALUE} or {@link Integer#MAX_VALUE}.
     *
     * @param value to convert
     * @return the percentage, 0 for min and 100 for max, not clamped
     */
    public int iPercent(long value)
    {
        long percent = lPercent(value);
        if (percent > Integer.MAX_VALUE)
            return Integer.MAX_VALUE;
        if (percent < Integer.MIN_VALUE)
            return Integer.MIN_VALUE;
        return (int) percent;
    }


    /**
     * Convert a value to its percentage, as a {@code long} truncated toward zero.
     * <p>
     * If the converter was created with {@code int} or {@code long} bounds the
     * result is computed in exact integer arithmetic; otherwise, or if the value
     * is so far from min that the exact computation would overflow, it is
     * computed in {@code double}.
     *
     * @param value to convert
     * @return the percentage, 0 for min and 100 for max, not clamped
     */
    public long lPercent(long value)
    {
        if (integral)
        {
            long distance = value - lMin;
            // the subtraction did not overflow and the multiplication by 100 will not either
            if (((value ^ lMin) & (value ^ distance)) >= 0
                    && distance <= MAX_EXACT_DISTANCE && distance >= -MAX_EXACT_DISTANCE)
                return (distance * 100) / (lMax - lMin);
        }
        return (long) dPercent((double) value);
    }

    /**
     * Convert a value to its percentage, as a {@code long} truncated toward zero.
     *
     * @param value to convert
     * @return the percentage, 0 for min and 100 for max, not clamped
     */
    public long lPercent(int value)
    {
        return lPercent((long) value);
    }

    /**
     * Convert a value to its percentage, in {@code double} precision.
     *
     * @param value to convert
     * @return the percentage, exactly 0 for min and exactly 100 for max, not clamped
     */
    public double dPercent(double value) {
        // the bounds are returned as is, the division below is not guaranteed
        // to produce exactly 100 for value == max
        if (value == max)
            return 100;
        if (value == min)
            return 0;
        return ((value - min) * 100) / (max - min);
    }

    /**
     * @return the range of this converter as floats, both bounds inclusive
     */
    public Range<Float> fRange()
    {
        return new Range<>((float) min, (float) max, Range.Inclusivity.BOTH);
    }

    /**
     * @return the range of this converter as ints, both bounds inclusive;
     * fractional bounds are truncated toward zero
     */
    public Range<Integer> iRange()
    {
        return new Range<>((int) min, (int) max, Range.Inclusivity.BOTH);
    }

    /**
     * @return the range of this converter as longs, both bounds inclusive;
     * fractional bounds are truncated toward zero
     */
    public Range<Long> lRange()
    {
        return new Range<>(lMin, lMax, Range.Inclusivity.BOTH);
    }

}
