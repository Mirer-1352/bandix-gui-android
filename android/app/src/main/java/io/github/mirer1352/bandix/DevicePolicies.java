package io.github.mirer1352.bandix;

import android.app.AlertDialog;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

final class DevicePolicies {
    private static final long KIB = 1024;
    private static final long MIB = KIB * KIB;
    private static final String[] PERIOD_NAMES = {"每分钟", "每小时", "每天", "每周", "每月", "累计"};
    private static final String[] PERIOD_KEYS = BandixClient.QUOTA_PERIODS;
    private static final String[] DAYS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    record Snapshot(List<JSONObject> schedules, List<JSONObject> quotas, boolean supportsDirectional) {
        List<JSONObject> rules(String mac) {
            List<JSONObject> matching = new ArrayList<>();
            for (JSONObject rule : schedules) {
                if (mac.equals(MainActivity.mac(rule))) matching.add(rule);
            }
            return matching;
        }

        JSONObject quota(String mac) {
            for (JSONObject quota : quotas) {
                if (mac.equals(MainActivity.mac(quota))) return quota;
            }
            return null;
        }

        String limitSummary(String mac, TrafficUnit units) {
            List<JSONObject> rules = rules(mac);
            if (rules.isEmpty()) return "WAN 限速 · 无分时规则";
            List<String> descriptions = new ArrayList<>();
            for (JSONObject rule : rules) descriptions.add(scheduleLabel(rule, units));
            return "WAN 限速（" + rules.size() + " 条）\n" + String.join("\n", descriptions);
        }

        String quotaSummary(String mac, TrafficUnit units) {
            JSONObject quota = quota(mac);
            if (quota == null) return "WAN 配额 · 未设置";
            if (!"directional".equals(quota.optString("mode"))) return quotaStatus("WAN 合计配额", quota, units);
            return quotaStatus("WAN 下载配额", quota.optJSONObject("download"), units) + "\n"
                    + quotaStatus("WAN 上传配额", quota.optJSONObject("upload"), units);
        }
    }

    static Snapshot read(BandixClient server) throws Exception {
        JSONObject schedule = server.data(BandixClient.SCHEDULE);
        JSONObject quotas = server.data(BandixClient.QUOTAS);
        return new Snapshot(MainActivity.objects(schedule.getJSONArray("limits")),
                MainActivity.objects(quotas.getJSONArray("quotas")), quotas.optBoolean("supports_quota_modes"));
    }

    private final MainActivity activity;
    private final BandixClient server;
    private final String mac, name;
    private final Runnable changed;
    private AlertDialog dialog;
    private LinearLayout content;
    private boolean writing;
    private BandixClient.GlobalPolicy global;

    DevicePolicies(MainActivity activity, BandixClient server, String mac, String name, Runnable changed) {
        this.activity = activity;
        this.server = server;
        this.mac = mac;
        this.name = name;
        this.changed = changed;
    }

    void show() {
        content = activity.form();
        dialog = activity.dialog("配置 · " + name, content).setNegativeButton("关闭", null).show();
        global = activity.globalPolicy();
        reload();
    }

    private void reload() {
        if (!dialog.isShowing()) return;
        content.removeAllViews();
        activity.detail(content, mac + "\n限速和配额应用于该设备的 WAN 流量。");
        activity.detail(content, "正在读取设备策略");
        activity.run(() -> read(server), policy -> {
            if (dialog.isShowing()) render(policy);
        }, error -> {
            if (!dialog.isShowing()) return;
            content.removeAllViews();
            renderGlobal();
            activity.detail(content, "读取策略失败 · " + MainActivity.message(error));
            content.addView(activity.button("重试", this::reload));
            content.addView(activity.button("重命名设备", this::rename));
        });
    }

    private void render(Snapshot state) {
        content.removeAllViews();
        activity.detail(content, mac + "\n限速和配额应用于该设备的 WAN 流量。");
        renderGlobal();
        activity.detail(content, "分时限速");
        List<JSONObject> rules = state.rules(mac);
        if (rules.isEmpty()) activity.detail(content, "暂无规则");
        for (JSONObject rule : rules) {
            activity.detail(content, scheduleLabel(rule, activity.trafficUnit()));
            content.addView(activity.button("删除这条限速规则", () -> confirm("删除这条限速规则？", () ->
                    server.deleteLimit(rule.getString("id")))));
        }
        content.addView(activity.button("添加限速规则", this::addSchedule));
        activity.detail(content, state.quotaSummary(mac, activity.trafficUnit()));
        JSONObject quota = state.quota(mac);
        content.addView(activity.button("配置配额", () -> chooseQuota(state, quota)));
        if (quota != null) content.addView(activity.button("删除配额", () -> confirm("删除该设备的流量配额？", () ->
                server.deleteQuota(mac))));
        content.addView(activity.button("重命名设备", this::rename));
    }

    private void renderGlobal() {
        boolean exempt = global != null && global.macs().contains(mac);
        Button shortcut = activity.button(exempt ? "已在全局限速白名单" : "加入全局限速白名单", () -> {
            if (writing) return;
            writing = true;
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            Button action = (Button) content.findViewWithTag("exempt");
            action.setEnabled(false);
            activity.run(() -> {
                BandixClient.GlobalPolicy latest = server.globalLimits();
                if (!latest.macs().contains(mac)) server.setExempt(mac, true);
                return server.globalLimits();
            }, policy -> {
                finishWrite();
                global = policy;
                activity.updateGlobal(policy, server);
                if (dialog.isShowing()) action.setText("已在全局限速白名单");
            }, error -> {
                finishWrite();
                if (!dialog.isShowing()) return;
                action.setEnabled(true);
                activity.notice("操作失败 · " + MainActivity.message(error));
            });
        });
        shortcut.setTag("exempt");
        shortcut.setEnabled(!exempt);
        content.addView(shortcut);
    }

    private static String scheduleLabel(JSONObject rule, TrafficUnit units) {
        JSONObject slot = rule.optJSONObject("time_slot");
        String timing = "";
        if (slot != null) {
            List<String> days = new ArrayList<>();
            JSONArray selected = slot.optJSONArray("days");
            if (selected != null) {
                for (int i = 0; i < selected.length(); i++) {
                    int day = selected.optInt(i);
                    if (day >= 1 && day <= DAYS.length) days.add(DAYS[day - 1]);
                }
            }
            timing = (days.size() == DAYS.length ? "每天" : String.join("、", days))
                    + "  " + slot.optString("start") + "–" + slot.optString("end") + "\n";
        }
        return timing + "↓ " + limitLabel(rule.optLong("wan_rx_rate_limit"), units)
                + "  ↑ " + limitLabel(rule.optLong("wan_tx_rate_limit"), units);
    }

    private static String limitLabel(long value, TrafficUnit units) {
        return value == 0 ? "不限速" : units.rate(value);
    }

    private static String quotaStatus(String title, JSONObject status, TrafficUnit units) {
        if (status == null) return title + " · 未设置";
        List<String> active = new ArrayList<>();
        for (int i = 0; i < PERIOD_KEYS.length; i++) {
            String key = PERIOD_KEYS[i];
            long limit = status.optLong(key + "_bytes");
            if (limit > 0) active.add(PERIOD_NAMES[i] + " " + units.volume(status.optLong(key + "_used_bytes"))
                    + " / " + units.volume(limit));
        }
        return title + (status.optBoolean("blocked") ? " · 已超限" : "")
                + (active.isEmpty() ? " · 不限额" : "\n" + String.join(" · ", active));
    }

    private void addSchedule() {
        LinearLayout form = activity.form();
        EditText start = field(form, "开始时间（HH:mm）", "00:00", false);
        EditText end = field(form, "结束时间（HH:mm）", "23:59", false);
        EditText down = field(form, "下载限速（KiB/s）", "", true);
        EditText up = field(form, "上传限速（KiB/s）", "", true);
        activity.detail(form, "0 表示该方向不限速。时间以 Bandix 服务端为准。");
        CheckBox[] weekdays = new CheckBox[DAYS.length];
        for (int i = 0; i < DAYS.length; i++) {
            CheckBox day = new CheckBox(activity);
            day.setText(DAYS[i]);
            day.setChecked(true);
            weekdays[i] = day;
            form.addView(day);
        }
        editor("添加分时限速", form, () -> {
            String from = clockTime(start);
            String to = clockTime(end);
            long rx = number(down, KIB);
            long tx = number(up, KIB);
            if (rx == 0 && tx == 0) throw new IllegalArgumentException("至少填写一个方向的限速");
            JSONArray days = new JSONArray();
            for (int i = 0; i < weekdays.length; i++) if (weekdays[i].isChecked()) days.put(i + 1);
            if (days.length() == 0) throw new IllegalArgumentException("请至少选择一天");
            return () -> server.addLimit(mac, from, to, days, rx, tx);
        });
    }

    private void chooseQuota(Snapshot state, JSONObject quota) {
        if (!state.supportsDirectional()) {
            editQuota(false, quota);
            return;
        }
        int selected = quota != null && "directional".equals(quota.optString("mode")) ? 1 : 0;
        new AlertDialog.Builder(activity).setTitle("配额模式")
                .setSingleChoiceItems(new String[] {"上传下载合计", "上传下载分别限制"}, selected, (chooser, which) -> {
                    chooser.dismiss();
                    editQuota(which == 1, quota);
                }).setNegativeButton("取消", null).show();
    }

    private void editQuota(boolean directional, JSONObject quota) {
        LinearLayout form = activity.form();
        activity.detail(form, "单位 MiB。留空或输入 0 表示该周期不限额。");
        EditText[] combined = null, upload = null, download = null;
        if (directional) {
            download = quotaFields(form, "下载", quota == null ? null : quota.optJSONObject("download"));
            upload = quotaFields(form, "上传", quota == null ? null : quota.optJSONObject("upload"));
        } else {
            combined = quotaFields(form, "上传下载合计", quota);
        }
        EditText[] combinedInputs = combined, uploadInputs = upload, downloadInputs = download;
        editor("配置 WAN 配额", form, () -> {
            long[] combinedLimits = limits(combinedInputs);
            long[] uploadLimits = limits(uploadInputs);
            long[] downloadLimits = limits(downloadInputs);
            return () -> server.saveQuota(mac, directional, combinedLimits, uploadLimits, downloadLimits);
        });
    }

    private EditText[] quotaFields(LinearLayout form, String title, JSONObject state) {
        activity.detail(form, title);
        EditText[] fields = new EditText[PERIOD_KEYS.length];
        for (int i = 0; i < fields.length; i++) {
            long current = state == null ? 0 : state.optLong(PERIOD_KEYS[i] + "_bytes");
            String value = current == 0 ? "" : BigDecimal.valueOf(current).divide(BigDecimal.valueOf(MIB))
                    .stripTrailingZeros().toPlainString();
            fields[i] = field(form, PERIOD_NAMES[i] + "（MiB）", value, true);
        }
        return fields;
    }

    private static long[] limits(EditText[] fields) {
        if (fields == null) return null;
        long[] limits = new long[PERIOD_KEYS.length];
        for (int i = 0; i < PERIOD_KEYS.length; i++) {
            limits[i] = number(fields[i], MIB);
        }
        return limits;
    }

    private void rename() {
        LinearLayout form = activity.form();
        EditText nameInput = field(form, "设备名称", name, false);
        editor("重命名设备", form, () -> {
            String value = nameInput.getText().toString().trim();
            JSONObject body = new JSONObject().put("mac", mac).put("hostname", value);
            return () -> server.request("POST", "/api/traffic/bindings", body);
        });
    }

    private EditText field(LinearLayout form, String label, String value, boolean decimal) {
        TextView caption = activity.detail(form, label);
        EditText input = activity.input(label);
        input.setId(android.view.View.generateViewId());
        caption.setLabelFor(input.getId());
        if (decimal) input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(value);
        form.addView(input);
        return input;
    }

    private static String clockTime(EditText input) {
        String value = input.getText().toString().trim();
        if (!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
            throw new IllegalArgumentException("请按 HH:mm 输入有效的 24 小时时间");
        }
        return value;
    }

    static long number(EditText input, long unit) {
        String value = input.getText().toString().trim().replace(',', '.');
        if (value.isEmpty()) return 0;
        try {
            BigDecimal amount = new BigDecimal(value);
            if (amount.signum() < 0) throw new NumberFormatException();
            return amount.multiply(BigDecimal.valueOf(unit)).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException | NumberFormatException error) {
            throw new IllegalArgumentException(input.getHint() + "必须是有效的非负数");
        }
    }

    private void editor(String title, LinearLayout form, MainActivity.Request<MainActivity.Request<Object>> prepare) {
        TextView error = activity.detail(form, "");
        AlertDialog editor = activity.dialog(title, form).setNegativeButton("取消", null)
                .setPositiveButton("保存", null).show();
        Button save = editor.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(view -> {
            if (writing) return;
            try {
                MainActivity.Request<Object> action = prepare.execute();
                save.setEnabled(false);
                editor.setCancelable(false);
                editor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                error.setText("正在保存");
                write(action, editor::dismiss, failure -> {
                    error.setText(MainActivity.message(failure));
                    save.setEnabled(true);
                    editor.setCancelable(true);
                    editor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                });
            } catch (Exception invalid) {
                error.setText(MainActivity.message(invalid));
            }
        });
    }

    private void confirm(String message, MainActivity.Request<Object> action) {
        new AlertDialog.Builder(activity).setMessage(message).setNegativeButton("取消", null)
                .setPositiveButton("删除", (confirmation, which) -> {
                    content.removeAllViews();
                    activity.detail(content, "正在删除");
                    write(action, () -> {}, failure -> {
                        if (!dialog.isShowing()) return;
                        activity.notice("删除失败 · " + MainActivity.message(failure));
                        reload();
                    });
                }).show();
    }

    private void write(MainActivity.Request<Object> action, Runnable success, java.util.function.Consumer<Exception> failure) {
        if (writing) return;
        writing = true;
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        dialog.setCancelable(false);
        activity.run(action, result -> {
            finishWrite();
            success.run();
            changed.run();
            reload();
        }, error -> {
            finishWrite();
            failure.accept(error);
        });
    }

    private void finishWrite() {
        writing = false;
        if (dialog.isShowing()) {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
            dialog.setCancelable(true);
        }
    }
}
