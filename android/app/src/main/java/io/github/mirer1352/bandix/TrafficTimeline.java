package io.github.mirer1352.bandix;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

final class TrafficTimeline {
    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter RANGE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZONE);
    private static final int[] COLORS = {0xff679f91, 0xff9b84bc, 0xffbda264, 0xff7396bc, 0xffbd807d, 0xff869b68,
            0xffb08ca2, 0xff729eaf, 0xffbd986f, 0xff8d8bb7, 0xff8a9f82, 0xffbb858d};
    private final MainActivity activity;
    private final SharedPreferences preferences;
    private final Runnable changed;
    private final TimelineHistory history;
    private final Set<String> selected = new LinkedHashSet<>();
    private Map<String, String> names = new HashMap<>();
    private BandixClient server;
    private long start, end, step, loadedAt;
    private volatile long revision;
    private boolean selectionSaved, upload, loading;
    private List<Series> series = new ArrayList<>();
    private int failures;
    private String problem;

    record Series(String mac, String name, int color, Map<Long, TimelineHistory.Volume> buckets,
                  boolean cached, boolean missing) {
        long bytes(long time, boolean lan, boolean upload) {
            TimelineHistory.Volume volume = buckets.get(time);
            return volume == null ? 0 : volume.bytes(lan, upload);
        }
    }

    private record Snapshot(Map<String, String> names, Set<String> selected, List<Series> series,
                            int failures, String problem) {}

    TrafficTimeline(MainActivity activity, SharedPreferences preferences, Runnable changed) {
        this.activity = activity;
        this.preferences = preferences;
        this.changed = changed;
        this.history = TimelineHistory.get(activity);
        end = preferences.getLong("timelineEnd", System.currentTimeMillis());
        start = preferences.getLong("timelineStart", end - TimelineHistory.DAY);
        step = preferences.getLong("timelineStep", TimelineHistory.HOUR);
        upload = preferences.getBoolean("timelineUpload", false);
    }

    void prepare(BandixClient next, boolean force) {
        if (server == null || !server.address().equals(next.address())) {
            attach(next);
        } else {
            server = next;
        }
        if (force || (!loading && System.currentTimeMillis() - loadedAt >= 60_000L)) load(force);
    }

    private void attach(BandixClient next) {
        suspend();
        server = next;
        names = new HashMap<>();
        selected.clear();
        selectionSaved = false;
        failures = 0;
        problem = null;
        series = new ArrayList<>();
        loadedAt = 0;
        if (!next.address().equals(preferences.getString("timelineServer", ""))) return;
        try {
            JSONArray catalog = new JSONArray(preferences.getString("timelineNames", "[]"));
            for (int i = 0; i < catalog.length(); i++) {
                JSONArray row = catalog.getJSONArray(i);
                names.put(row.getString(0), row.getString(1));
            }
            String saved = preferences.getString("timelineDevices", null);
            if (saved != null) {
                JSONArray values = new JSONArray(saved);
                for (int i = 0; i < values.length(); i++) selected.add(values.getString(i));
                selectionSaved = true;
            }
        } catch (org.json.JSONException ignored) {
            selected.clear();
            selectionSaved = false;
        }
    }

    void suspend() {
        revision++;
        loading = false;
    }

    private void load(boolean force) {
        if (server == null) return;
        long ticket = ++revision;
        BandixClient endpoint = server;
        long first = start, last = end, grain = step;
        Map<String, String> catalog = new HashMap<>(names);
        Set<String> choice = new LinkedHashSet<>(selected);
        boolean useDefault = !selectionSaved;
        loading = true;
        failures = 0;
        problem = null;
        if (!force) series = new ArrayList<>();
        changed.run();
        activity.run(() -> fetch(endpoint, first, last, grain, catalog, choice, useDefault, force,
                () -> revision == ticket), result -> {
            if (revision != ticket) return;
            loading = false;
            names = result.names();
            if (selectionSaved || !result.selected().isEmpty()) {
                selected.clear();
                selected.addAll(result.selected());
                selectionSaved = true;
            }
            series = result.series();
            failures = result.failures();
            problem = result.problem();
            loadedAt = System.currentTimeMillis();
            save();
            changed.run();
        }, error -> {
            if (revision != ticket) return;
            loading = false;
            problem = MainActivity.message(error);
            changed.run();
        });
    }

    private Snapshot fetch(BandixClient endpoint, long first, long last, long grain, Map<String, String> catalog,
                           Set<String> choice, boolean useDefault, boolean force, Supplier<Boolean> current) {
        String error = null;
        try {
            for (JSONObject device : MainActivity.objects(endpoint.devices())) {
                String mac = MainActivity.mac(device);
                if (BandixClient.validMac(mac)) catalog.put(mac, MainActivity.deviceName(device));
            }
        } catch (Exception failure) {
            if (catalog.isEmpty()) error = MainActivity.message(failure);
        }
        if (useDefault && !catalog.isEmpty() && current.get()) {
            try {
                JSONArray ranking = endpoint.ranking("all", first, last).getJSONArray("r");
                for (JSONObject row : MainActivity.objects(ranking)) {
                    String mac = MainActivity.mac(row);
                    if (!BandixClient.validMac(mac)) continue;
                    catalog.putIfAbsent(mac, MainActivity.deviceName(row));
                    choice.add(mac);
                    if (choice.size() == 3) break;
                }
            } catch (Exception ignored) {
                // A device catalog still lets the user select a timeline.
            }
            if (choice.isEmpty()) catalog.keySet().stream().sorted().limit(3).forEach(choice::add);
        }
        for (String mac : choice) catalog.putIfAbsent(mac, mac);
        List<String> order = new ArrayList<>(choice);
        order.sort(Comparator.naturalOrder());
        List<Series> values = new ArrayList<>();
        int missing = 0;
        for (String mac : order) {
            if (!current.get() || Thread.currentThread().isInterrupted()) break;
            int color = color(values.size());
            String label = catalog.get(mac);
            try {
                TimelineHistory.Result result = history.load(endpoint, mac, first, last, grain, force);
                values.add(new Series(mac, label, color, result.buckets(), result.stale(), false));
            } catch (Exception failure) {
                missing++;
                error = MainActivity.message(failure);
                values.add(new Series(mac, label, color, Collections.emptyMap(), false, true));
            }
        }
        return new Snapshot(catalog, choice, values, missing, error);
    }

    private static int color(int index) {
        if (index < COLORS.length) return COLORS[index];
        float hue = (float) ((index * 137.508) % 360);
        return android.graphics.Color.HSVToColor(new float[]{hue, 0.35f, index % 2 == 0 ? 0.75f : 0.60f});
    }

    private void save() {
        var edit = preferences.edit().putLong("timelineStart", start).putLong("timelineEnd", end)
                .putLong("timelineStep", step).putBoolean("timelineUpload", upload);
        if (server != null) {
            JSONArray catalog = new JSONArray();
            for (var entry : names.entrySet()) catalog.put(new JSONArray().put(entry.getKey()).put(entry.getValue()));
            edit.putString("timelineServer", server.address()).putString("timelineNames", catalog.toString());
            if (selectionSaved) edit.putString("timelineDevices", new JSONArray(selected).toString());
            else edit.remove("timelineDevices");
        }
        edit.apply();
    }

    void render(LinearLayout body, boolean lan, boolean dark, int ink, int muted, int grid,
                TrafficUnit units, TimelineScale scale) {
        LinearLayout controls = activity.card(body);
        activity.text(controls, RANGE_FORMAT.format(Instant.ofEpochMilli(start)) + "  至  "
                + RANGE_FORMAT.format(Instant.ofEpochMilli(end)), 14, ink);
        LinearLayout dates = new LinearLayout(activity);
        addAction(dates, "起始", () -> chooseDate(true));
        addAction(dates, "结束", () -> chooseDate(false));
        addAction(dates, "快捷范围", this::chooseRange);
        controls.addView(dates);

        LinearLayout options = new LinearLayout(activity);
        addAction(options, "设备" + (selected.isEmpty() ? "" : " · " + selected.size()), () -> chooseDevices(lan));
        addAction(options, step == TimelineHistory.DAY ? "按天" : "按小时", this::chooseGrain);
        addAction(options, upload ? "上传" : "下载", this::chooseDirection);
        controls.addView(options);
        controls.addView(activity.button("刷新时间线", () -> load(true)));

        LinearLayout graph = activity.card(body);
        activity.text(graph, (lan ? "LAN" : "WAN") + " " + (upload ? "上传" : "下载") + "时间线", 19, ink);
        if (loading) activity.detail(graph, "正在读取历史用量");
        if (problem != null) activity.detail(graph, (failures > 0 ? failures + " 台设备读取失败 · " : "") + problem);
        if (series.isEmpty()) {
            if (!loading && problem == null) activity.detail(graph, "请选择要比较的设备");
            return;
        }
        long cached = series.stream().filter(Series::cached).count();
        if (cached != 0) activity.detail(graph, cached + " 台设备使用上次查询的缓存");
        activity.detail(graph, (step == TimelineHistory.DAY ? "UTC 日分组 · " : "")
                + "对数刻度 · 单设备不足 1 MiB 省略");
        new TimelineBars(activity, series, start, end, step, lan, upload, dark, muted, grid, units, scale).attach(graph);
    }

    private void addAction(LinearLayout row, String label, Runnable action) {
        row.addView(activity.button(label, action), new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void chooseRange() {
        activity.choose("时间线范围", new String[]{"过去 24 小时", "过去 7 天", "过去 30 天"}, -1, index -> {
            long[] days = {1, 7, 30};
            end = System.currentTimeMillis();
            start = end - days[index] * TimelineHistory.DAY;
            save();
            load(false);
        });
    }

    private void chooseGrain() {
        activity.choose("数据粒度", new String[]{"按小时", "按天"}, step == TimelineHistory.DAY ? 1 : 0, index -> {
            step = index == 0 ? TimelineHistory.HOUR : TimelineHistory.DAY;
            save();
            load(false);
        });
    }

    private void chooseDirection() {
        activity.choose("流量方向", new String[]{"下载", "上传"}, upload ? 1 : 0, index -> {
            upload = index == 1;
            save();
            changed.run();
        });
    }

    private void chooseDevices(boolean lan) {
        if (server == null) return;
        BandixClient endpoint = server;
        long first = start, last = end;
        String network = lan ? "lan" : "wan";
        AlertDialog waiting = new AlertDialog.Builder(activity).setTitle("选择设备")
                .setMessage("正在读取所选区间的设备用量")
                .setNegativeButton("取消", null).show();
        activity.run(() -> endpoint.ranking(network, first, last).getJSONArray("r"), ranking -> {
            if (!waiting.isShowing()) return;
            waiting.dismiss();
            showDevicePicker(ranking);
        }, error -> {
            if (!waiting.isShowing()) return;
            waiting.dismiss();
            showDevicePicker(null);
        });
    }

    private void showDevicePicker(JSONArray ranking) {
        Map<String, String> catalog = new HashMap<>(names);
        Map<String, Long> usage = new HashMap<>();
        for (JSONObject row : MainActivity.objects(ranking)) {
            String mac = MainActivity.mac(row);
            if (!BandixClient.validMac(mac)) continue;
            catalog.putIfAbsent(mac, MainActivity.deviceName(row));
            usage.put(mac, row.optLong("t_b"));
        }
        List<String> options = new ArrayList<>(catalog.keySet());
        options.sort(Comparator.comparingLong((String mac) -> usage.getOrDefault(mac, 0L)).reversed()
                .thenComparing(catalog::get, String.CASE_INSENSITIVE_ORDER).thenComparing(Comparator.naturalOrder()));
        if (options.isEmpty()) {
            activity.notice(loading ? "正在读取设备列表" : "暂无可选设备");
            return;
        }
        String[] labels = new String[options.size()];
        boolean[] checked = new boolean[options.size()];
        for (int i = 0; i < options.size(); i++) {
            String mac = options.get(i);
            labels[i] = catalog.get(mac) + "\n" + mac
                    + (ranking == null ? "" : "  ·  " + activity.trafficUnit().volume(usage.getOrDefault(mac, 0L)));
            checked[i] = selected.contains(mac);
        }
        AlertDialog picker = new AlertDialog.Builder(activity)
                .setTitle(ranking == null ? "选择设备 · 用量暂不可用" : "选择设备 · 按总用量排序")
                .setMultiChoiceItems(labels, checked, (dialog, index, value) -> {
                    checked[index] = value;
                    ((AlertDialog) dialog).getButton(AlertDialog.BUTTON_NEUTRAL)
                            .setText(allChecked(checked) ? "清空" : "全选");
                })
                .setNeutralButton("全选", null)
                .setNegativeButton("取消", null).setPositiveButton("应用", (dialog, which) -> {
                    names.putAll(catalog);
                    selected.clear();
                    for (int i = 0; i < options.size(); i++) if (checked[i]) selected.add(options.get(i));
                    selectionSaved = true;
                    save();
                    load(false);
                }).show();
        var selectAll = picker.getButton(AlertDialog.BUTTON_NEUTRAL);
        selectAll.setText(allChecked(checked) ? "清空" : "全选");
        selectAll.setOnClickListener(view -> {
            boolean check = !allChecked(checked);
            Arrays.fill(checked, check);
            for (int i = 0; i < checked.length; i++) picker.getListView().setItemChecked(i, check);
            selectAll.setText(check ? "清空" : "全选");
        });
    }

    private static boolean allChecked(boolean[] checked) {
        for (boolean value : checked) if (!value) return false;
        return true;
    }

    private void chooseDate(boolean beginning) {
        LocalDateTime initial = LocalDateTime.ofInstant(Instant.ofEpochMilli(beginning ? start : end), ZONE);
        DatePickerDialog calendar = new DatePickerDialog(activity, (picker, year, month, day) -> {
            LocalDate date = LocalDate.of(year, month + 1, day);
            new TimePickerDialog(activity, (clock, hour, minute) -> {
                long instant = date.atTime(hour, minute).atZone(ZONE).toInstant().toEpochMilli();
                if (instant < 0 || (beginning && instant >= end) || (!beginning && instant <= start)) {
                    activity.notice("请选择有效的起止时间，开始时间须早于结束时间");
                    return;
                }
                if (beginning) start = instant;
                else end = instant;
                save();
                load(false);
            }, initial.getHour(), initial.getMinute(), true).show();
        }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        calendar.getDatePicker().setMinDate(0);
        calendar.show();
    }
}
