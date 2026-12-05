/*
 * Copyright (c) 2012-2026 XlogistX.IO Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.zoxweb.server.util;

import org.zoxweb.server.task.TaskUtil;
import org.zoxweb.shared.data.VMInfo;
import org.zoxweb.shared.util.*;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Statistics of the running application. There is one carrier for all of it:
 * {@link VMInfo}. Its own fields hold the memory and core figures; everything
 * else is in its properties map ({@link VMInfo#getProperties()}).
 * <ul>
 * <li>{@link #runtime()} takes the snapshot and adds the processor load, the
 * thread count, the uptime and the task processor / scheduler figures to the
 * properties.</li>
 * <li>An application adds its own figures to the same properties, as plain
 * values or as a nested {@link NVGenericMap} of its own.</li>
 * <li>{@link #rows(VMInfo)} turns the object - fields and properties, nothing
 * else - into label / text pairs for showing to a person.</li>
 * </ul>
 * No user interface code; every method can be called from any thread.
 */
public final class AppStatistics {

    /**
     * Property: share of all cores this JVM is using, 0..1, negative when unknown.
     */
    public static final String CPU_LOAD = "cpu_load";
    /**
     * Property: {@link #CPU_LOAD} times the core count, negative when unknown.
     */
    public static final String CORES_IN_USE = "cores_in_use";
    /**
     * Property: live threads in the JVM.
     */
    public static final String THREAD_COUNT = "thread_count";
    /**
     * Property: how long the JVM has been running.
     */
    public static final String UPTIME_MILLIS = "uptime_millis";

    // Labels for figures in nested maps, by "<map name>.<figure name>"
    private static final Map<String, String> LABELS = new ConcurrentHashMap<String, String>();

    private static Map<String, String> labels() {
        if(LABELS.isEmpty()) {
            ServerUtil.LOCK.lock();
            try {
                if(LABELS.isEmpty()) {
                    LABELS.put("task-processor.workers_capacity", "Task workers");
                    LABELS.put("task-processor.workers_available", "Task workers idle");
                    LABELS.put("task-processor.tasks_capacity", "Task queue size");
                    LABELS.put("task-processor.tasks_capacity_threshold", "Task queue threshold");
                    LABELS.put("task-processor.tasks_pending", "Tasks waiting");
                    LABELS.put("task-processor.total_queued", "Tasks queued so far");
                    LABELS.put("task-processor.total_executed", "Tasks run so far");
                    LABELS.put("task-scheduler.pending_tasks", "Scheduled tasks waiting");
                    LABELS.put("task-scheduler.current_wait", "Scheduler waiting for");
                    LABELS.put("task-scheduler.total_queued", "Scheduled tasks queued so far");
                }
            }
            finally {
                ServerUtil.LOCK.unlock();
            }
        }
        return LABELS;
    }


    private AppStatistics() {
    }

    /**
     * A snapshot of the running JVM: {@link RuntimeUtil#vmSnapshot()} (cores
     * and memory in bytes, in the object's own fields) with these added to its
     * properties: {@link #CPU_LOAD}, {@link #CORES_IN_USE},
     * {@link #THREAD_COUNT}, {@link #UPTIME_MILLIS}, and the nested maps
     * {@code task-processor} and {@code task-scheduler} that the default task
     * processor and scheduler report about themselves.
     *
     * @return a fresh object on every call
     */
    public static VMInfo runtime() {
        VMInfo info = RuntimeUtil.vmSnapshot();
        double load = RuntimeUtil.processCpuLoad();
        if (Double.isNaN(load) || load < 0) {
            load = -1;
        }

        NVGenericMap properties = info.getProperties();
        properties.add(new NVDouble(CPU_LOAD, load));
        properties.add(new NVDouble(CORES_IN_USE, load < 0 ? -1 : Math.min(load, 1.0) * info.getCoreCount()));
        properties.add(new NVInt(THREAD_COUNT, ManagementFactory.getThreadMXBean().getThreadCount()));
        properties.add(new NVLong(UPTIME_MILLIS, RuntimeUtil.vmMXBean().getUptime()));
        properties.add(TaskUtil.defaultTaskProcessor().getProperties());
        properties.add(TaskUtil.defaultTaskScheduler().getProperties());
        return info;
    }

    /**
     * Give a figure a plain-English label for {@link #rows(VMInfo)}.
     *
     * @param key   the property name for a top-level property, or
     *              {@code "<map name>.<figure name>"} for one in a nested map
     * @param label what to show instead of the raw name
     */
    public static void setLabel(String key, String label) {
        if (key != null && label != null) {
            labels().put(key, label);
        }
    }

    /**
     * The statistics as a table for a person: one {@link GetNameValue} per line, its
     * name the label and its value the text. Read entirely from {@code info}:
     * its fields first, then every property in the order it was added, a
     * nested map contributing one line per figure. Known figures get a label
     * and a readable format; an unknown one is shown under its own name, so
     * anything added to the object shows up without a change here.
     *
     * @param info the statistics, usually from {@link #runtime()}
     * @return the lines, in display order
     */
    public static List<GetNameValue<String>> rows(VMInfo info) {
        List<GetNameValue<String>> rows = new ArrayList<GetNameValue<String>>();
        long max = info.getMaxMemory();
        int cores = info.getCoreCount();
        rows.add(GetNameValue.create("Memory in use", formatBytes(info.getUsedMemory())));
        rows.add(GetNameValue.create("Memory reserved from the system", formatBytes(info.getTotalMemory())));
        rows.add(GetNameValue.create("Memory limit", max == Long.MAX_VALUE ? "no limit" : formatBytes(max)));
        rows.add(GetNameValue.create("Processor cores", String.valueOf(cores)));

        for (GetNameValue<?> property : info.getProperties().values()) {
            String name = property.getName();
            Object value = property.getValue();
            if (name == null) {
                continue;
            }
            if (property instanceof NVGenericMap) {
                rows.addAll(rowsOf((NVGenericMap) property));
            } else if (CPU_LOAD.equals(name) && value instanceof Number) {
                rows.add(GetNameValue.create("Cores in use by the application",
                        formatCoresInUse(((Number) value).doubleValue(), cores)));
            } else if (CORES_IN_USE.equals(name)) {
                // Shown together with the load, above
                continue;
            } else if (THREAD_COUNT.equals(name)) {
                rows.add(GetNameValue.create("Threads", String.valueOf(value)));
            } else if (UPTIME_MILLIS.equals(name) && value instanceof Number) {
                rows.add(GetNameValue.create("Running for", formatDuration(((Number) value).longValue())));
            } else {
                String label = labels().get(name);
                rows.add(GetNameValue.create(label != null ? label : readable(name), String.valueOf(value)));
            }
        }
        return rows;
    }

    /**
     * One line per figure in a nested properties map, in the map's order.
     * A figure with a label (see {@link #setLabel}) is shown under it; any
     * other under the map's name followed by its own. Internal ids and maps
     * nested deeper are left out.
     *
     * @param properties a nested map, may be null
     * @return the lines, empty for null
     */
    public static List<GetNameValue<String>> rowsOf(NVGenericMap properties) {
        List<GetNameValue<String>> rows = new ArrayList<GetNameValue<String>>();
        if (properties == null) {
            return rows;
        }
        String group = properties.getName() != null ? properties.getName() : "";
        for (GetNameValue<?> figure : properties.values()) {
            String name = figure.getName();
            if (name == null || "instance_id".equals(name) || figure instanceof NVGenericMap) {
                continue;
            }
            String label = labels().get(group + "." + name);
            if (label == null) {
                label = readable(group + " " + name);
            }
            String value = String.valueOf(figure.getValue());
            // With an empty queue the scheduler reports a wait counted from 1970
            if ("current_wait".equals(name) && value.startsWith("-")) {
                value = "nothing scheduled";
            }
            rows.add(GetNameValue.create(label, value));
        }
        return rows;
    }

    /**
     * @param name a property name such as {@code "task-processor new_figure"}
     * @return it as words: {@code "Task processor new figure"}
     */
    public static String readable(String name) {
        String text = name.replace('_', ' ').replace('-', ' ').trim();
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }


    /**
     * @param load  share of all cores in use, 0..1
     * @param cores number of cores
     * @return {@code "0.4 of 8 (5%)"}, or {@code "not available"} for a negative or missing load
     */
    public static String formatCoresInUse(double load, int cores) {
        if (load < 0 || Double.isNaN(load)) {
            return "not available";
        }
        load = Math.min(load, 1.0);
        return String.format(Locale.ROOT, "%.1f of %d (%d%%)", load * cores, cores, Math.round(load * 100));
    }

    /**
     * @param bytes a size in bytes
     * @return {@code "512 B"}, {@code "1.5 kB"}, {@code "12.0 MB"}, {@code "1.25 GB"} (1024-based)
     */
    public static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "not available";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f kB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    /**
     * @param millis a duration in milliseconds
     * @return {@code "42 s"}, {@code "3 min 05 s"}, {@code "2 h 07 min"}, {@code "3 d 04 h"}
     */
    public static String formatDuration(long millis) {
        long s = Math.max(0, millis) / 1000;
        if (s < 60) {
            return s + " s";
        }
        long min = s / 60;
        if (min < 60) {
            return String.format(Locale.ROOT, "%d min %02d s", min, s % 60);
        }
        long h = min / 60;
        if (h < 24) {
            return String.format(Locale.ROOT, "%d h %02d min", h, min % 60);
        }
        return String.format(Locale.ROOT, "%d d %02d h", h / 24, h % 24);
    }
}
