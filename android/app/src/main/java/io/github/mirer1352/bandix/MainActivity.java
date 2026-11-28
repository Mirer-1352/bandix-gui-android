package io.github.mirer1352.bandix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final long LIVE_REFRESH_MS = 1000;
    private static final String[] SORT_NAMES = {"IP 地址", "实时网速", "用量"};

    private final ExecutorService requests = Executors.newFixedThreadPool(4);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::refreshLive;
    private final Set<String> expanded = new HashSet<>();
    private final Map<String, DeviceSpeed> deviceSpeeds = new HashMap<>();
    private final Map<String, Volume> usage = new HashMap<>();
    private final List<DeviceRow> liveRows = new ArrayList<>();

    private LinearLayout root, controls, body;
    private FrameLayout frame, drawer;
    private OnBackInvokedCallback drawerBack;
    private ScrollView scroll;
    private TextView status;
    private TrafficChart liveChart;
    private LinearLayout liveRatesRow;
    private TextPair liveRates;
    private TextView liveRange;
    private BandixClient client;
    private JSONArray devices = new JSONArray();
    private JSONArray metrics = new JSONArray();
    private TrafficTimeline timeline;
    private DevicePolicies.Snapshot policies;
    private BandixClient.GlobalPolicy global;
    private String liveError, usageError, policyError, globalError;
    private boolean foreground, dark, lan, timelinePage, showDetails, policyLoading, usageLoading, usageReady, globalLoading;
    private int background, surface, ink, muted, accent, upload, grid;
    private long generation, usageStamp, policyStamp, policyRevision, globalStamp, globalRevision;
    private int sort = 2;
    private UsagePeriod period = UsagePeriod.TODAY;
    private long liveDayStart = Long.MIN_VALUE;
    private TrafficUnit units;
    private TimelineScale timelineScale;
    private Volume usageTotal = Volume.ZERO;
    private String settingsDraft;

    private record LiveData(JSONArray devices, JSONArray metrics, String metricError) {}
    private record DeviceSpeed(BandixClient.SpeedSamples samples, String error) {}
    private record TextPair(TextView left, TextView right) {}
    private record UsageRow(UsageShare share, TextPair labels) {}
    private record DeviceRow(JSONObject device, TextView state, TextPair rates, UsageRow usage) {}
    private record Volume(long down, long up) {
        static final Volume ZERO = new Volume(0, 0);
        double total() { return (double) down + up; }
    }

    @Override protected void onCreate(Bundle state) {
        dark = getPreferences(MODE_PRIVATE).getBoolean("dark", true);
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        configureColors();
        String address = getPreferences(MODE_PRIVATE).getString("endpoint", "");
        if (!address.isEmpty()) client = new BandixClient(address);
        lan = getPreferences(MODE_PRIVATE).getBoolean("lan", false);
        showDetails = getPreferences(MODE_PRIVATE).getBoolean("showDetails", false);
        units = getPreferences(MODE_PRIVATE).getBoolean("bitUnits", false) ? TrafficUnit.BIT : TrafficUnit.BYTE;
        try {
            timelineScale = TimelineScale.parse(getPreferences(MODE_PRIVATE).getString("timelineLogBase", "5"));
        } catch (IllegalArgumentException error) {
            timelineScale = TimelineScale.DEFAULT;
        }
        if (state != null) {
            timelinePage = state.getBoolean("timelinePage");
            period = UsagePeriod.values()[state.getInt("usagePeriod")];
            sort = state.getInt("sort", 2);
            restoreSet(state, "expanded", expanded);
        }
        timeline = new TrafficTimeline(this, getPreferences(MODE_PRIVATE), () -> {
            if (foreground && timelinePage) renderBody(true);
        });
        settingsDraft = getIntent().getStringExtra("settingsDraft");
        getIntent().removeExtra("settingsDraft");
        buildScreen();
    }

    private static void restoreSet(Bundle state, String key, Set<String> target) {
        ArrayList<String> previous = state.getStringArrayList(key);
        if (previous != null) target.addAll(previous);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("timelinePage", timelinePage);
        state.putInt("usagePeriod", period.ordinal());
        state.putInt("sort", sort);
        state.putStringArrayList("expanded", new ArrayList<>(expanded));
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        refreshPage();
        if (client != null) timeline.prepare(client, false);
        if (settingsDraft != null) {
            showSettings();
        }
    }

    @Override protected void onStop() {
        foreground = false;
        invalidateRequests();
        deviceSpeeds.clear();
        timeline.suspend();
        super.onStop();
    }

    @Override protected void onDestroy() {
        closeDrawer();
        requests.shutdownNow();
        super.onDestroy();
    }

    private void configureColors() {
        background = dark ? 0xff101719 : 0xffedf3f1;
        surface = dark ? 0xff1c292c : 0xffffffff;
        ink = dark ? 0xffeef7f5 : 0xff172825;
        muted = dark ? 0xffaac0bd : 0xff4a615d;
        accent = dark ? 0xff74e4be : 0xff00664c;
        upload = dark ? 0xff8abaff : 0xff245fa9;
        grid = dark ? 0xff395154 : 0xffcedcda;
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private void buildScreen() {
        frame = new FrameLayout(this);
        root = column();
        root.setBackgroundColor(background);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = android.os.Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout())
                    : insets.getSystemWindowInsets();
            view.setPadding(bars.left + dp(12), bars.top + dp(6), bars.right + dp(12), bars.bottom + dp(4));
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button menu = button("☰", this::openDrawer);
        menu.setContentDescription("打开菜单");
        menu.setTextSize(22);
        header.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = label(timelinePage ? "时间线" : "实时", 26, accent);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);
        status = text(root, client == null ? "设置后端地址以开始" : client.address(), 13, muted);

        controls = column();
        root.addView(controls);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = column();
        body.setPadding(0, dp(4), 0, dp(12));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        renderControls();
        renderBody(false);
    }

    private void switchPage(boolean next) {
        closeDrawer();
        if (timelinePage == next) return;
        timelinePage = next;
        invalidateRequests();
        deviceSpeeds.clear();
        buildScreen();
        refreshPage();
    }

    private void openDrawer() {
        if (drawer != null) return;
        drawer = new FrameLayout(this);
        View scrim = new View(this);
        scrim.setBackgroundColor(0x77000000);
        scrim.setContentDescription("关闭菜单");
        scrim.setOnClickListener(view -> closeDrawer());
        drawer.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout panel = column();
        panel.setBackgroundColor(surface);
        panel.setClickable(true);
        panel.setPadding(root.getPaddingLeft() + dp(8), root.getPaddingTop() + dp(10), dp(16), dp(16));
        int width = dp(Math.min(300, getResources().getConfiguration().screenWidthDp - 48));
        drawer.addView(panel, new FrameLayout.LayoutParams(width, -1, Gravity.START));
        text(panel, "Bandix", 27, accent);
        panel.addView(selection("实时", !timelinePage, () -> switchPage(false)));
        panel.addView(selection("时间线", timelinePage, () -> switchPage(true)));
        panel.addView(button("设置", () -> {
            closeDrawer();
            showSettings();
        }));
        panel.addView(button("关闭菜单", this::closeDrawer));
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        frame.addView(drawer, new FrameLayout.LayoutParams(-1, -1));
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            drawerBack = this::closeDrawer;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY, drawerBack);
        }
    }

    private void closeDrawer() {
        if (drawer == null) return;
        if (android.os.Build.VERSION.SDK_INT >= 33 && drawerBack != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(drawerBack);
            drawerBack = null;
        }
        frame.removeView(drawer);
        drawer = null;
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    @Override public void onBackPressed() {
        if (drawer != null) closeDrawer();
        else super.onBackPressed();
    }

    private void invalidateRequests() {
        generation++;
        handler.removeCallbacks(poll);
        policyLoading = false;
        usageLoading = false;
        globalLoading = false;
        deviceSpeeds.entrySet().removeIf(entry -> entry.getValue() == null);
    }

    private void refreshPage() {
        if (!foreground || client == null) return;
        if (timelinePage) timeline.prepare(client, false);
        else {
            refreshLive();
            for (String mac : expanded) requestDeviceSpeed(mac);
        }
    }

    private void selectNetwork(boolean next) {
        if (lan == next) return;
        lan = next;
        getPreferences(MODE_PRIVATE).edit().putBoolean("lan", lan).apply();
        resetTrafficSelection();
    }

    private void resetTrafficSelection() {
        invalidateRequests();
        usage.clear();
        usageTotal = Volume.ZERO;
        usageStamp = 0;
        usageReady = false;
        usageError = null;
        renderControls();
        renderBody(true);
        refreshPage();
    }

    private void renderControls() {
        controls.removeAllViews();
        LinearLayout networks = card(controls);
        LinearLayout switches = new LinearLayout(this);
        switches.addView(selection("WAN", !lan, () -> selectNetwork(false)), new LinearLayout.LayoutParams(0, -2, 1));
        switches.addView(selection("LAN", lan, () -> selectNetwork(true)), new LinearLayout.LayoutParams(0, -2, 1));
        networks.addView(switches);
    }

    private void liveFilters() {
        LinearLayout filters = card(body);
        LinearLayout row = new LinearLayout(this);
        row.addView(button("排序 · " + SORT_NAMES[sort], () -> choose("设备排序", SORT_NAMES, sort, index -> {
            sort = index;
            renderBody(true);
        })), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button(UsagePeriod.LABELS[period.ordinal()], () -> choose("设备用量周期",
                UsagePeriod.LABELS, period.ordinal(), index -> {
            UsagePeriod selected = UsagePeriod.values()[index];
            if (period == selected) return;
            period = selected;
            liveDayStart = Long.MIN_VALUE;
            resetTrafficSelection();
        })), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button(showDetails ? "收起详情" : "显示详情", () -> {
            showDetails = !showDetails;
            getPreferences(MODE_PRIVATE).edit().putBoolean("showDetails", showDetails).apply();
            if (showDetails) refreshPolicies();
            renderBody(true);
        }), new LinearLayout.LayoutParams(0, -2, 1));
        filters.addView(row);
        LinearLayout policyRow = new LinearLayout(this);
        policyRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout summary = column();
        text(summary, "全局 WAN 限速", 15, ink);
        String information = global == null ? (globalError == null ? "正在读取" : "读取失败 · " + globalError)
                : (global.enabled() ? "已启用" : "已关闭") + " · " + GlobalLimits.rates(global, units)
                + "\n白名单 " + global.macs().size() + " 台";
        text(summary, information, 12, muted);
        policyRow.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
        policyRow.addView(button("全局限速配置", () -> new GlobalLimits(this, client, objects(devices)).show()));
        filters.addView(policyRow);
    }

    private void refreshLive() {
        handler.removeCallbacks(poll);
        if (!foreground || timelinePage || client == null) return;
        long now = System.currentTimeMillis();
        if (period == UsagePeriod.TODAY) {
            long midnight = period.startMillis(now);
            boolean crossedMidnight = liveDayStart != Long.MIN_VALUE && liveDayStart != midnight;
            liveDayStart = midnight;
            if (crossedMidnight) {
                resetTrafficSelection();
                return;
            }
        }
        long started = SystemClock.uptimeMillis();
        long ticket = generation;
        BandixClient server = client;
        run(() -> {
            JSONArray current = server.devices();
            try {
                return new LiveData(current, server.data("/api/traffic/metrics").getJSONArray("metrics"), null);
            } catch (Exception error) {
                return new LiveData(current, new JSONArray(), message(error));
            }
        }, data -> {
            if (!active(ticket)) return;
            devices = data.devices();
            metrics = data.metrics();
            liveError = data.metricError();
            setTextIfChanged(status, server.address());
            updateLiveValues();
            handler.postAtTime(poll, started + LIVE_REFRESH_MS);
        }, error -> {
            if (!active(ticket)) return;
            liveError = message(error);
            status.setText("设备刷新失败 · " + liveError);
            renderBody(true);
            handler.postDelayed(poll, 5000);
        });
        if (period != UsagePeriod.CUMULATIVE && !usageLoading && now - usageStamp >= 30_000L) refreshUsage(ticket);
        if (showDetails && System.currentTimeMillis() - policyStamp >= 30_000L) refreshPolicies();
        if (!globalLoading && System.currentTimeMillis() - globalStamp >= 30_000L) refreshGlobal(ticket);
    }

    private void refreshUsage(long ticket) {
        usageLoading = true;
        long now = System.currentTimeMillis();
        long start = period.startMillis(now);
        long end = Math.max(now, start + 1);
        String network = network();
        BandixClient server = client;
        run(() -> server.ranking(network, start, end), ranking -> {
            if (!active(ticket)) return;
            usage.clear();
            for (JSONObject row : objects(ranking.optJSONArray("r"))) {
                usage.put(mac(row), new Volume(row.optLong("rx_b"), row.optLong("tx_b")));
            }
            usageTotal = new Volume(ranking.optLong("t_rx_b"), ranking.optLong("t_tx_b"));
            usageStamp = end;
            usageReady = true;
            usageLoading = false;
            usageError = null;
            renderBody(true);
        }, error -> {
            if (!active(ticket)) return;
            usageStamp = end;
            usageLoading = false;
            usageError = message(error);
            renderBody(true);
        });
    }

    private void refreshGlobal(long ticket) {
        BandixClient server = client;
        long revision = ++globalRevision;
        globalLoading = true;
        run(server::globalLimits, policy -> {
            if (active(ticket) && revision == globalRevision) updateGlobal(policy, server);
        }, error -> {
            if (!active(ticket) || revision != globalRevision) return;
            globalStamp = System.currentTimeMillis();
            globalLoading = false;
            globalError = message(error);
            renderBody(true);
        });
    }

    BandixClient.GlobalPolicy globalPolicy() {
        return global;
    }

    void updateGlobal(BandixClient.GlobalPolicy policy, BandixClient server) {
        if (client != server) return;
        globalRevision++;
        global = policy;
        globalStamp = System.currentTimeMillis();
        globalLoading = false;
        globalError = null;
        if (foreground && !timelinePage) renderBody(true);
    }

    private void refreshPolicies() {
        if (!foreground || client == null || policyLoading) return;
        policyLoading = true;
        long ticket = generation;
        long revision = ++policyRevision;
        BandixClient server = client;
        run(() -> DevicePolicies.read(server), data -> {
            if (!active(ticket) || revision != policyRevision) return;
            policies = data;
            policyStamp = System.currentTimeMillis();
            policyError = null;
            policyLoading = false;
            renderBody(true);
        }, error -> {
            if (!active(ticket) || revision != policyRevision) return;
            policyStamp = System.currentTimeMillis();
            policyError = message(error);
            policyLoading = false;
            renderBody(true);
        });
    }

    private void requestDeviceSpeed(String mac) {
        if (deviceSpeeds.containsKey(mac) || !foreground || client == null) return;
        deviceSpeeds.put(mac, null);
        long ticket = generation;
        BandixClient server = client;
        run(() -> server.deviceSpeedSamples(mac), result -> {
            if (!keepDeviceSpeed(ticket, mac)) return;
            deviceSpeeds.put(mac, new DeviceSpeed(result, null));
            renderBody(true);
        }, error -> {
            if (!keepDeviceSpeed(ticket, mac)) return;
            deviceSpeeds.put(mac, new DeviceSpeed(null, message(error)));
            renderBody(true);
        });
    }

    private boolean keepDeviceSpeed(long ticket, String mac) {
        if (!active(ticket)) return false;
        if (expanded.contains(mac)) return true;
        deviceSpeeds.remove(mac);
        return false;
    }

    private boolean active(long ticket) {
        return foreground && ticket == generation;
    }

    private String network() {
        return lan ? "lan" : "wan";
    }

    private void renderBody(boolean keepScroll) {
        int position = keepScroll ? scroll.getScrollY() : 0;
        body.removeAllViews();
        if (client == null) {
            LinearLayout empty = card(body);
            empty.addView(button("配置 Bandix 服务", this::showSettings));
        } else if (timelinePage) {
            timeline.render(body, lan, dark, ink, muted, grid, units, timelineScale);
        } else {
            renderLive();
        }
        ScrollView current = scroll;
        current.post(() -> current.scrollTo(0, position));
    }

    private void renderLive() {
        LinearLayout graph = card(body);
        text(graph, network().toUpperCase(Locale.ROOT) + " 实时流量", 19, ink);
        liveRatesRow = new LinearLayout(this);
        liveRates = addSplit(liveRatesRow, 20, accent, upload);
        graph.addView(liveRatesRow);
        liveChart = new TrafficChart(this, TrafficChart.LIVE_WINDOW, muted, grid, accent, upload, units);
        graph.addView(liveChart, new LinearLayout.LayoutParams(-1, dp(150)));
        liveRange = text(graph, "", 12, muted);
        updateLiveChart();
        liveFilters();
        text(body, "设备 · " + devices.length(), 17, ink);
        if (usageError != null) text(body, "区间用量暂不可用 · " + usageError, 13, muted);
        List<JSONObject> rows = sortedDevices();
        liveRows.clear();
        Volume totals = period == UsagePeriod.CUMULATIVE ? cumulativeTotal(rows) : usageTotal;
        for (JSONObject device : rows) renderDevice(device, totals);
    }

    private void updateLiveChart() {
        JSONArray latest = latest(metrics);
        if (latest == null) {
            liveRatesRow.setVisibility(View.GONE);
            liveChart.setVisibility(View.GONE);
            setTextIfChanged(liveRange, liveError == null ? "等待实时采样" : "实时数据暂不可用 · " + liveError);
            return;
        }
        liveRatesRow.setVisibility(View.VISIBLE);
        liveChart.setVisibility(View.VISIBLE);
        int field = lan ? 3 : 5;
        setTextIfChanged(liveRates.left(), "↓ " + units.rate(latest.optLong(field)));
        setTextIfChanged(liveRates.right(), "↑ " + units.rate(latest.optLong(field + 1)));
        liveChart.updateRates(metrics, lan);
        long coverage = liveChart.liveCoverage();
        String range = coverage >= TrafficChart.LIVE_WINDOW - 5000 ? "过去 1 小时" :
                "过去 1 小时 · 已覆盖 " + Math.round(coverage / 60_000.0) + " 分钟";
        setTextIfChanged(liveRange, range + "   ·   绿色下载 / 蓝色上传");
    }

    private List<JSONObject> sortedDevices() {
        List<JSONObject> rows = objects(devices);
        Comparator<JSONObject> order = Comparator.comparingLong(device -> ipOrder(device.optString("ip4")));
        if (sort == 1) order = Comparator.comparingLong(this::deviceSpeed).reversed().thenComparing(order);
        if (sort == 2) order = Comparator.comparingDouble((JSONObject device) -> deviceUsage(device).total())
                .reversed().thenComparing(order);
        rows.sort(order.thenComparing(MainActivity::mac));
        return rows;
    }

    private void updateLiveValues() {
        List<JSONObject> rows = sortedDevices();
        if (rows.size() != liveRows.size()) {
            renderBody(true);
            return;
        }
        for (int index = 0; index < rows.size(); index++) {
            if (!sameDevice(rows.get(index), liveRows.get(index).device())) {
                renderBody(true);
                return;
            }
        }
        updateLiveChart();
        Volume totals = period == UsagePeriod.CUMULATIVE ? cumulativeTotal(rows) : null;
        for (int index = 0; index < rows.size(); index++) {
            updateDevice(liveRows.get(index), rows.get(index), totals);
        }
    }

    private static boolean sameDevice(JSONObject current, JSONObject previous) {
        return mac(current).equals(mac(previous)) && deviceName(current).equals(deviceName(previous))
                && current.optString("ip4").equals(previous.optString("ip4"))
                && current.optString("conn").equals(previous.optString("conn"));
    }

    private void renderDevice(JSONObject device, Volume totals) {
        String mac = mac(device);
        LinearLayout card = card(body);
        LinearLayout headline = new LinearLayout(this);
        headline.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(deviceName(device), 18, ink);
        title.setMaxLines(2);
        headline.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView state = label("", 13, muted);
        state.setPadding(dp(8), dp(3), 0, dp(3));
        headline.addView(state);
        card.addView(headline);
        String address = device.optString("ip4");
        if (!address.isEmpty()) text(card, address, 13, muted);
        LinearLayout speeds = new LinearLayout(this);
        TextPair rates = addSplit(speeds, 15, accent, upload);
        card.addView(speeds);
        DeviceRow row = new DeviceRow(device, state, rates, createUsageRow(card));
        liveRows.add(row);
        updateDevice(row, device, totals);
        if (showDetails) {
            text(card, "MAC  " + device.optString("mac") + "   " + device.optString("conn"), 13, muted);
            if (policyError != null) text(card, "策略刷新失败 · " + policyError, 13, muted);
            if (policies != null) {
                text(card, policies.limitSummary(mac, units), 13, muted);
                text(card, policies.quotaSummary(mac, units), 13, muted);
            } else if (policyError == null) {
                text(card, "正在读取限速和配额", 13, muted);
            }
        }
        if (mac.isEmpty()) return;
        LinearLayout actions = new LinearLayout(this);
        actions.addView(button(expanded.contains(mac) ? "收起曲线" : "展开速率", () -> {
            if (!expanded.remove(mac)) {
                expanded.add(mac);
                requestDeviceSpeed(mac);
            } else if (deviceSpeeds.get(mac) != null) {
                deviceSpeeds.remove(mac);
            }
            renderBody(true);
        }), new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(button("配置", () -> new DevicePolicies(this, client, mac, deviceName(device), () -> {
            policyLoading = false;
            refreshPolicies();
        }).show()), new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(actions);
        if (expanded.contains(mac)) renderDeviceSpeed(card, mac);
    }

    private void updateDevice(DeviceRow row, JSONObject device, Volume totals) {
        String prefix = lan ? "l_" : "w_";
        long last = device.optLong("last");
        if (last < 1_000_000_000_000L) last *= 1000;
        boolean online = last > 0 && System.currentTimeMillis() - last <= 300_000L;
        setTextIfChanged(row.state(), online ? "● 在线" : "○ 离线");
        int stateColor = online ? accent : muted;
        if (row.state().getCurrentTextColor() != stateColor) row.state().setTextColor(stateColor);
        setTextIfChanged(row.rates().left(), "↓ " + units.rate(device.optLong(prefix + "rx_r")));
        setTextIfChanged(row.rates().right(), "↑ " + units.rate(device.optLong(prefix + "tx_r")));
        if (totals != null) updateUsage(row.usage(), deviceUsage(device), totals);
    }

    private static void setTextIfChanged(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private TextPair addSplit(LinearLayout row, int size, int leftColor, int rightColor) {
        TextView start = label("", size, leftColor);
        TextView end = label("", size, rightColor);
        end.setGravity(Gravity.END);
        row.addView(start, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(end, new LinearLayout.LayoutParams(0, -2, 1));
        return new TextPair(start, end);
    }

    private void updateUsage(UsageRow row, Volume volume, Volume totals) {
        String down = "↓ —", up = "↑ —";
        double download = 0, uploadShare = 0;
        if (period == UsagePeriod.CUMULATIVE || usageReady) {
            download = totals.down() > 0 ? (double) volume.down() / totals.down() : 0;
            uploadShare = totals.up() > 0 ? (double) volume.up() / totals.up() : 0;
            NumberFormat percent = NumberFormat.getPercentInstance();
            percent.setMaximumFractionDigits(1);
            down = "↓ " + units.volume(volume.down()) + "  " + percent.format(download);
            up = "↑ " + units.volume(volume.up()) + "  " + percent.format(uploadShare);
        }
        row.share().setFractions(download, uploadShare);
        setTextIfChanged(row.labels().left(), down);
        setTextIfChanged(row.labels().right(), up);
    }

    private UsageRow createUsageRow(LinearLayout card) {
        FrameLayout track = new FrameLayout(this);
        UsageShare share = new UsageShare(this, 0, 0, grid, accent, upload);
        track.addView(share, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout labels = new LinearLayout(this);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        labels.setPadding(dp(8), dp(5), dp(8), dp(5));
        TextPair values = addSplit(labels, 12, ink, ink);
        track.addView(labels, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(4);
        card.addView(track, size);
        return new UsageRow(share, values);
    }

    private void renderDeviceSpeed(LinearLayout card, String mac) {
        DeviceSpeed speed = deviceSpeeds.get(mac);
        if (speed == null) {
            text(card, "正在读取设备速率", 13, muted);
            return;
        }
        if (speed.error() != null) {
            text(card, "设备速率读取失败 · " + speed.error(), 13, muted);
        } else {
            long seconds = speed.samples().retentionSeconds();
            long maxSeconds = TrafficChart.LIVE_WINDOW / 1000;
            seconds = seconds > 0 ? Math.min(seconds, maxSeconds) : maxSeconds;
            String range = seconds == maxSeconds ? "1 小时"
                    : seconds % 60 == 0 ? (seconds / 60) + " 分钟" : seconds + " 秒";
            text(card, "过去 " + range + "速率 · " + network().toUpperCase(Locale.ROOT), 14, ink);
            TrafficChart chart = new TrafficChart(this, seconds * 1000, muted, grid, accent, upload, units);
            chart.updateRates(speed.samples().rows(), lan);
            card.addView(chart, new LinearLayout.LayoutParams(-1, dp(135)));
            text(card, "绿色下载 / 蓝色上传", 12, muted);
        }
        card.addView(button(speed.error() == null ? "刷新速率" : "重试", () -> {
            deviceSpeeds.remove(mac);
            requestDeviceSpeed(mac);
            renderBody(true);
        }));
    }

    private void showSettings() {
        LinearLayout form = form();
        EditText address = input("http://192.168.1.1:8686");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (settingsDraft != null) {
            address.setText(settingsDraft);
            settingsDraft = null;
        } else if (client != null) {
            address.setText(client.address());
        }
        form.addView(address);
        form.addView(button("使用当前网络的网关", () -> fillGateway(address)));
        Switch theme = new Switch(this);
        theme.setText("深色模式");
        theme.setChecked(dark);
        form.addView(theme);
        Button unitsButton = button(unitLabel(), () -> {});
        unitsButton.setOnClickListener(view -> choose("统计单位", new String[]{"字节（B）", "比特（bit）"},
                units == TrafficUnit.BYTE ? 0 : 1, index -> {
            units = index == 0 ? TrafficUnit.BYTE : TrafficUnit.BIT;
            getPreferences(MODE_PRIVATE).edit().putBoolean("bitUnits", units == TrafficUnit.BIT).apply();
            unitsButton.setText(unitLabel());
            renderBody(true);
        }));
        form.addView(unitsButton);
        Button scaleButton = button(scaleLabel(), () -> {});
        scaleButton.setOnClickListener(view -> editTimelineScale(scaleButton));
        form.addView(scaleButton);
        TextView feedback = text(form, "", 13, muted);
        AlertDialog dialog = dialog("设置", form).setNegativeButton("关闭", null)
                .setPositiveButton("验证并保存", null).show();
        theme.setOnCheckedChangeListener((view, checked) -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("dark", checked).apply();
            getIntent().putExtra("settingsDraft", address.getText().toString());
            dialog.dismiss();
            recreate();
        });
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(view -> {
            BandixClient candidate;
            try {
                candidate = new BandixClient(address.getText().toString());
            } catch (IllegalArgumentException error) {
                feedback.setText("请输入有效的 Bandix 服务地址");
                return;
            }
            save.setEnabled(false);
            theme.setEnabled(false);
            feedback.setText("正在验证 " + candidate.address());
            run(candidate::devices, result -> {
                if (!dialog.isShowing()) return;
                boolean different = client == null || !client.address().equals(candidate.address());
                client = candidate;
                getPreferences(MODE_PRIVATE).edit().putString("endpoint", candidate.address()).apply();
                dialog.dismiss();
                if (different) {
                    expanded.clear();
                    deviceSpeeds.clear();
                    policies = null;
                    policyStamp = 0;
                    global = null;
                    globalStamp = 0;
                    globalError = null;
                    devices = result;
                    metrics = new JSONArray();
                    liveError = null;
                    policyError = null;
                }
                status.setText(client.address());
                resetTrafficSelection();
                timeline.prepare(client, false);
            }, error -> {
                if (!dialog.isShowing()) return;
                feedback.setText(message(error));
                save.setEnabled(true);
                theme.setEnabled(true);
            });
        });
    }

    private String unitLabel() {
        return "统计单位 · " + (units == TrafficUnit.BYTE ? "字节" : "比特");
    }

    private String scaleLabel() {
        return "时间线对数底数 · " + java.math.BigDecimal.valueOf(timelineScale.base()).stripTrailingZeros().toPlainString();
    }

    private void editTimelineScale(Button scaleButton) {
        LinearLayout form = form();
        EditText base = input("大于 1 的数字");
        base.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        base.setText(Double.toString(timelineScale.base()));
        form.addView(base);
        detail(form, "底数越大，低用量时段的条形越长。默认值为 5。");
        AlertDialog editor = dialog("时间线对数底数", form).setNegativeButton("取消", null)
                .setPositiveButton("保存", null).show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            TimelineScale updated;
            try {
                updated = TimelineScale.parse(base.getText().toString());
            } catch (IllegalArgumentException error) {
                base.setError("请输入大于 1 的有限数字");
                return;
            }
            timelineScale = updated;
            getPreferences(MODE_PRIVATE).edit().putString("timelineLogBase", Double.toString(updated.base())).apply();
            scaleButton.setText(scaleLabel());
            editor.dismiss();
            renderBody(true);
        });
    }

    TrafficUnit trafficUnit() {
        return units;
    }

    private void fillGateway(EditText address) {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        var network = manager.getActiveNetwork();
        LinkProperties properties = network == null ? null : manager.getLinkProperties(network);
        if (properties != null) {
            for (var route : properties.getRoutes()) {
                if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                    address.setText("http://" + route.getGateway().getHostAddress() + ":8686");
                    return;
                }
            }
        }
        notice("当前网络没有可用的 IPv4 默认网关");
    }

    private long deviceSpeed(JSONObject device) {
        String prefix = lan ? "l_" : "w_";
        return device.optLong(prefix + "rx_r") + device.optLong(prefix + "tx_r");
    }

    private Volume deviceUsage(JSONObject device) {
        String prefix = lan ? "l_" : "w_";
        return period == UsagePeriod.CUMULATIVE ? new Volume(device.optLong(prefix + "rx_b"), device.optLong(prefix + "tx_b"))
                : usage.getOrDefault(mac(device), Volume.ZERO);
    }

    private Volume cumulativeTotal(List<JSONObject> devices) {
        long down = 0, up = 0;
        for (JSONObject device : devices) {
            Volume volume = deviceUsage(device);
            down += volume.down();
            up += volume.up();
        }
        return new Volume(down, up);
    }

    private static long ipOrder(String ip) {
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return Long.MAX_VALUE;
        long result = 0;
        for (String part : parts) {
            try {
                int number = Integer.parseInt(part);
                if (number < 0 || number > 255) return Long.MAX_VALUE;
                result = result * 256 + number;
            } catch (NumberFormatException error) {
                return Long.MAX_VALUE;
            }
        }
        return result;
    }

    private static JSONArray latest(JSONArray rows) {
        JSONArray result = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONArray candidate = rows.optJSONArray(i);
            if (candidate != null && candidate.length() >= 7 && candidate.optLong(0) > 0
                    && (result == null || candidate.optLong(0) > result.optLong(0))) result = candidate;
        }
        return result;
    }

    static List<JSONObject> objects(JSONArray rows) {
        List<JSONObject> objects = new ArrayList<>();
        if (rows == null) return objects;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null) objects.add(row);
        }
        return objects;
    }

    static String mac(JSONObject value) {
        return value.optString("mac").toLowerCase(Locale.ROOT);
    }

    static String deviceName(JSONObject device) {
        String name = device.optString("host");
        if (name.isEmpty()) name = device.optString("ip4");
        return name.isEmpty() ? device.optString("mac") : name;
    }

    @FunctionalInterface interface Request<T> { T execute() throws Exception; }

    <T> void run(Request<T> request, Consumer<T> success, Consumer<Exception> failure) {
        if (requests.isShutdown()) return;
        requests.execute(() -> {
            try {
                T data = request.execute();
                handler.post(() -> { if (!isDestroyed()) success.accept(data); });
            } catch (Exception error) {
                handler.post(() -> { if (!isDestroyed()) failure.accept(error); });
            }
        });
    }

    static String message(Exception error) {
        String description = error.getLocalizedMessage();
        return description == null ? error.getClass().getSimpleName() : description;
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout form() {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(8), dp(20), dp(12));
        return form;
    }

    AlertDialog.Builder dialog(String title, LinearLayout form) {
        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(form);
        return new AlertDialog.Builder(this).setTitle(title).setView(scrollView);
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout card = column();
        card.setBackground(shape(surface));
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.setMargins(0, dp(4), 0, dp(4));
        parent.addView(card, size);
        return card;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(12));
        return shape;
    }

    TextView detail(LinearLayout parent, String value) {
        return text(parent, value, 14, muted);
    }

    TextView text(LinearLayout parent, String value, int size, int color) {
        TextView view = label(value, size, color);
        parent.addView(view);
        return view;
    }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    EditText input(String hint) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint(hint);
        input.setTextColor(ink);
        input.setHintTextColor(muted);
        return input;
    }

    Button button(String label, Runnable action) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(accent);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private Button selection(String title, boolean selected, Runnable action) {
        Button button = button(title, action);
        button.setSelected(selected);
        button.setTextColor(selected ? background : ink);
        button.setBackgroundTintList(ColorStateList.valueOf(selected ? accent : surface));
        button.setBackground(shape(selected ? accent : surface));
        return button;
    }

    void choose(String title, String[] options, int current, Consumer<Integer> selected) {
        new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(options, current, (dialog, choice) -> {
            dialog.dismiss();
            selected.accept(choice);
        }).setNegativeButton("取消", null).show();
    }

    void notice(String message) {
        new AlertDialog.Builder(this).setMessage(message).setPositiveButton("关闭", null).show();
    }
}
