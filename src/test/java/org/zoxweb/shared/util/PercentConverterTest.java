package org.zoxweb.shared.util;

import org.junit.jupiter.api.Test;
import org.zoxweb.shared.data.Range;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class PercentConverterTest
{
    @Test
    public void intTest()
    {
        PercentConverter pv = new PercentConverter(10, 20);
        Range<Integer> range = pv.iRange();
        for(int i = range.getStart() - 10; i <= range.getEnd() + 10; i++)
        {
            System.out.println(range + " Value = " + i + " percents : " + SUS.toCanonicalID(',',  pv.fPercent(i), pv.iPercent(i), pv.lPercent(i)));
        }

        assertEquals(0, pv.iPercent(10));
        assertEquals(50, pv.iPercent(15));
        assertEquals(100, pv.iPercent(20));
        // not clamped
        assertEquals(-100, pv.iPercent(0));
        assertEquals(200, pv.iPercent(30));
    }

    @Test
    public void maxIsAlways100()
    {
        // these maximums gave 99 with the float computation
        long[] maxes = {671089, 671093, 1669245881372L, 3347907401084L, Long.MAX_VALUE};
        for (long max : maxes)
        {
            PercentConverter pv = new PercentConverter(0, max);
            assertEquals(100, pv.iPercent(max), "iPercent max " + max);
            assertEquals(100L, pv.lPercent(max), "lPercent max " + max);
            assertEquals(100d, pv.dPercent((double) max), "dPercent max " + max);
            assertEquals(0, pv.iPercent(0L), "iPercent min " + max);
            // one short of the end is not complete yet; beyond Long.MAX_VALUE / 100
            // the computation is in double and can't tell max - 1 from max
            if (max <= Long.MAX_VALUE / 100)
                assertEquals(99, pv.iPercent(max - 1), "iPercent max - 1 " + max);
        }

        // float and double bounds
        assertEquals(100, new PercentConverter(0f, 671089f).iPercent(671089));
        assertEquals(100, new PercentConverter(0d, 671089d).iPercent(671089));
        assertEquals(100f, new PercentConverter(0f, 671089f).fPercent(671089f));
    }

    @Test
    public void largeLongBounds()
    {
        // both bounds collapse to the same float
        PercentConverter pv = new PercentConverter(10_000_000_000L, 10_000_000_100L);
        assertEquals(0, pv.lPercent(10_000_000_000L));
        assertEquals(37, pv.lPercent(10_000_000_037L));
        assertEquals(100, pv.lPercent(10_000_000_100L));
        assertEquals(10_000_000_000L, pv.lRange().getStart());
        assertEquals(10_000_000_100L, pv.lRange().getEnd());

        // span wider than a long, falls back to double
        pv = new PercentConverter(Long.MIN_VALUE, Long.MAX_VALUE);
        assertEquals(0, pv.lPercent(Long.MIN_VALUE));
        assertEquals(100, pv.lPercent(Long.MAX_VALUE));
        assertEquals(50, pv.lPercent(0L));
    }

    @Test
    public void invalidRange()
    {
        assertThrows(IllegalArgumentException.class, () -> new PercentConverter(10, 10));
        assertThrows(IllegalArgumentException.class, () -> new PercentConverter(20L, 10L));
        assertThrows(IllegalArgumentException.class, () -> new PercentConverter(Float.NaN, 10f));
        assertThrows(IllegalArgumentException.class, () -> new PercentConverter(0d, Double.NaN));
    }
}
