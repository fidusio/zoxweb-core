package org.zoxweb.server.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.zoxweb.shared.data.VMInfo;
import org.zoxweb.shared.util.GetNameValue;
import org.zoxweb.shared.util.NVDouble;
import org.zoxweb.shared.util.NVGenericMap;
import org.zoxweb.shared.util.NVInt;
import org.zoxweb.shared.util.NVLong;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AppStatisticsTest {

    private static Map<String, String> byLabel(List<GetNameValue<String>> rows) {
        Map<String, String> ret = new LinkedHashMap<String, String>();
        for (GetNameValue<String> row : rows) {
            ret.put(row.getName(), row.getValue());
        }
        return ret;
    }

    @Test
    public void bytesAreShownInTheLargestSensibleUnit() {
        Assertions.assertEquals("0 B", AppStatistics.formatBytes(0));
        Assertions.assertEquals("1023 B", AppStatistics.formatBytes(1023));
        Assertions.assertEquals("1.0 kB", AppStatistics.formatBytes(1024));
        Assertions.assertEquals("1.5 kB", AppStatistics.formatBytes(1536));
        Assertions.assertEquals("12.0 MB", AppStatistics.formatBytes(12L * 1024 * 1024));
        Assertions.assertEquals("1.25 GB", AppStatistics.formatBytes(1280L * 1024 * 1024));
        Assertions.assertEquals("not available", AppStatistics.formatBytes(-1));
    }

    @Test
    public void durationsAreShownInTwoUnitsAtMost() {
        Assertions.assertEquals("0 s", AppStatistics.formatDuration(-5));
        Assertions.assertEquals("42 s", AppStatistics.formatDuration(42999));
        Assertions.assertEquals("3 min 05 s", AppStatistics.formatDuration(185000));
        Assertions.assertEquals("2 h 07 min", AppStatistics.formatDuration((2 * 60 + 7) * 60000L));
        Assertions.assertEquals("3 d 04 h", AppStatistics.formatDuration((3 * 24 + 4) * 3600000L));
    }

    @Test
    public void coresInUseComeFromTheLoadShare() {
        Assertions.assertEquals("0.4 of 8 (5%)", AppStatistics.formatCoresInUse(0.05, 8));
        Assertions.assertEquals("8.0 of 8 (100%)", AppStatistics.formatCoresInUse(1.7, 8));
        Assertions.assertEquals("0.0 of 4 (0%)", AppStatistics.formatCoresInUse(0, 4));
        Assertions.assertEquals("not available", AppStatistics.formatCoresInUse(-1, 8));
        Assertions.assertEquals("not available", AppStatistics.formatCoresInUse(Double.NaN, 8));
    }

    @Test
    public void nestedFiguresGetLabelsAndUnknownOnesAreKept() {
        NVGenericMap map = new NVGenericMap("task-processor");
        map.add(new NVLong("instance_id", 7));
        map.add(new NVInt("tasks_pending", 3));
        map.add(new NVInt("brand_new_figure", 42));

        List<GetNameValue<String>> rows = AppStatistics.rowsOf(map);
        Assertions.assertEquals(2, rows.size(), "the internal id is left out");
        Assertions.assertEquals("Tasks waiting", rows.get(0).getName());
        Assertions.assertEquals("3", rows.get(0).getValue());
        Assertions.assertEquals("Task processor brand new figure", rows.get(1).getName());
        Assertions.assertEquals("42", rows.get(1).getValue());

        Assertions.assertEquals(0, AppStatistics.rowsOf(null).size());

        NVGenericMap scheduler = new NVGenericMap("task-scheduler");
        scheduler.add("current_wait", "-2970W:2D:03:56:32.268");
        Assertions.assertEquals("nothing scheduled",
                byLabel(AppStatistics.rowsOf(scheduler)).get("Scheduler waiting for"));
    }

    @Test
    public void runtimeFillsTheFieldsAndTheProperties() {
        VMInfo info = AppStatistics.runtime();
        Assertions.assertEquals(Runtime.getRuntime().availableProcessors(), info.getCoreCount());
        Assertions.assertTrue(info.getUsedMemory() > 0);
        Assertions.assertTrue(info.getMaxMemory() >= info.getUsedMemory());

        NVGenericMap properties = info.getProperties();
        Assertions.assertNotNull(properties.get(AppStatistics.CPU_LOAD));
        Assertions.assertNotNull(properties.get(AppStatistics.CORES_IN_USE));
        Assertions.assertTrue((Integer) properties.getValue(AppStatistics.THREAD_COUNT) > 0);
        Assertions.assertNotNull(properties.get(AppStatistics.UPTIME_MILLIS));
        Assertions.assertNotNull(((NVGenericMap) properties.get("task-processor")).get("tasks_pending"));
        Assertions.assertNotNull(((NVGenericMap) properties.get("task-scheduler")).get("pending_tasks"));

        List<GetNameValue<String>> rows = AppStatistics.rows(info);
        for (GetNameValue<String> row : rows) {
            Assertions.assertNotNull(row.getValue(), row.getName());
            Assertions.assertFalse(row.getValue().isEmpty(), row.getName());
        }
        for (String name : new String[]{"Memory in use", "Memory limit", "Processor cores",
                "Cores in use by the application", "Threads", "Running for", "Task workers",
                "Tasks waiting", "Scheduled tasks waiting"}) {
            Assertions.assertNotNull(byLabel(rows).get(name), name);
        }
    }

    @Test
    public void rowsAreReadFromTheVMInfoAndItsPropertiesOnly() {
        VMInfo info = new VMInfo();
        info.setCoreCount(4);
        info.setUsedMemory(12L * 1024 * 1024);
        info.setFreeMemory(0);
        info.setTotalMemory(64L * 1024 * 1024);
        info.setMaxMemory(Long.MAX_VALUE);
        info.getProperties().add(new NVDouble(AppStatistics.CPU_LOAD, 0.5));
        info.getProperties().add(new NVDouble(AppStatistics.CORES_IN_USE, 2.0));
        info.getProperties().add(new NVInt(AppStatistics.THREAD_COUNT, 17));
        info.getProperties().add(new NVLong(AppStatistics.UPTIME_MILLIS, 185000));
        info.getProperties().add(new NVInt("something_added_later", 9));

        // An application's own figures: a nested map, two of them labelled
        NVGenericMap app = new NVGenericMap("my-app");
        app.add(new NVInt("open", 3));
        app.add(new NVInt("not_labelled", 1));
        app.add(new NVGenericMap("details")); // deeper maps are not lines
        info.getProperties().add(app);
        AppStatistics.setLabel("my-app.open", "Connections open");
        AppStatistics.setLabel("something_added_later", "Added later");

        List<String> shown = new ArrayList<String>();
        for (GetNameValue<String> row : AppStatistics.rows(info)) {
            shown.add(row.getName() + ": " + row.getValue());
        }
        Assertions.assertEquals(Arrays.asList(
                "Memory in use: 12.0 MB",
                "Memory reserved from the system: 64.0 MB",
                "Memory limit: no limit",
                "Processor cores: 4",
                "Cores in use by the application: 2.0 of 4 (50%)",
                "Threads: 17",
                "Running for: 3 min 05 s",
                "Added later: 9",
                "Connections open: 3",
                "My app not labelled: 1"), shown);
    }
}
