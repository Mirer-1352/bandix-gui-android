package io.github.mirer1352.bandix;

import android.app.AlertDialog;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class GlobalLimits {
    private final MainActivity activity;
    private final BandixClient server;
    private final List<JSONObject> devices;
    private AlertDialog dialog;
    private LinearLayout form;
    private BandixClient.GlobalPolicy policy;
    private boolean busy;

    GlobalLimits(MainActivity activity, BandixClient server, List<JSONObject> devices) {
        this.activity = activity;
        this.server = server;
        this.devices = devices;
    }

    static String rates(BandixClient.GlobalPolicy policy, TrafficUnit units) {
        return "↓ " + displayRate(policy.down(), units) + "  ↑ " + displayRate(policy.up(), units);
    }

    private static String displayRate(long value, TrafficUnit units) {
        return value == 0 ? "不限速" : units.rate(value);
    }

    void show() {
        form = activity.form();
        activity.detail(form, "正在读取全局限速");
        dialog = activity.dialog("全局 WAN 限速", form).setNegativeButton("关闭", null).show();
        read();
    }

    private void read() {
        activity.run(server::globalLimits, this::render, error -> {
            if (!dialog.isShowing()) return;
            form.removeAllViews();
            activity.detail(form, "读取失败 · " + MainActivity.message(error));
            form.addView(activity.button("重试", this::read));
        });
    }

    private void render(BandixClient.GlobalPolicy updated) {
        activity.updateGlobal(updated, server);
        if (!dialog.isShowing()) return;
        policy = updated;
        form.removeAllViews();
        activity.detail(form, (policy.enabled() ? "已启用" : "已关闭") + "   " + rates(policy, activity.trafficUnit()));
        form.addView(activity.button(policy.enabled() ? "关闭全局限速" : "启用全局限速",
                () -> apply(() -> server.setGlobalEnabled(!policy.enabled()))));
        form.addView(activity.button("设置默认上下行限速", this::editRates));
        activity.detail(form, "白名单 · " + policy.macs().size() + " 台设备");
        form.addView(activity.button("添加白名单设备", this::pickDevice));
        for (String mac : policy.macs()) {
            String label = label(mac);
            activity.detail(form, label);
            form.addView(activity.button("移除 " + label, () -> new AlertDialog.Builder(activity)
                    .setMessage("从全局限速白名单移除 " + label + "？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("移除", (prompt, which) -> apply(() -> server.setExempt(mac, false)))
                    .show()));
        }
    }

    private String label(String mac) {
        for (JSONObject device : devices) {
            if (mac.equals(MainActivity.mac(device))) return MainActivity.deviceName(device) + " · " + mac;
        }
        return mac;
    }

    private void pickDevice() {
        if (busy) return;
        List<String> candidates = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (JSONObject device : devices) {
            String mac = MainActivity.mac(device);
            if (BandixClient.validMac(mac) && !policy.macs().contains(mac) && !candidates.contains(mac)) {
                candidates.add(mac);
                labels.add(label(mac));
            }
        }
        new AlertDialog.Builder(activity).setTitle("添加白名单设备")
                .setItems(labels.toArray(new String[0]), (picker, index) ->
                        apply(() -> server.setExempt(candidates.get(index), true)))
                .setNeutralButton("输入 MAC", (picker, which) -> enterMac())
                .setNegativeButton("取消", null).show();
    }

    private void enterMac() {
        LinearLayout fields = activity.form();
        EditText input = activity.input("aa:bb:cc:dd:ee:ff");
        fields.addView(input);
        AlertDialog editor = activity.dialog("添加白名单设备", fields).setNegativeButton("取消", null)
                .setPositiveButton("添加", null).show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String mac = input.getText().toString().trim().toLowerCase(Locale.ROOT);
            if (!BandixClient.validMac(mac)) {
                input.setError("请输入有效的 MAC 地址");
                return;
            }
            editor.dismiss();
            if (!policy.macs().contains(mac)) apply(() -> server.setExempt(mac, true));
        });
    }

    private void editRates() {
        if (busy) return;
        LinearLayout fields = activity.form();
        EditText down = rateInput(fields, "下载限速（KiB/s）", policy.down());
        EditText up = rateInput(fields, "上传限速（KiB/s）", policy.up());
        activity.detail(fields, "0 表示该方向不限速。");
        TextView feedback = activity.detail(fields, "");
        AlertDialog editor = activity.dialog("默认 WAN 限速", fields).setNegativeButton("取消", null)
                .setPositiveButton("保存", null).show();
        Button save = editor.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(view -> {
            final long download;
            final long upload;
            try {
                download = DevicePolicies.number(down, 1024);
                upload = DevicePolicies.number(up, 1024);
            } catch (IllegalArgumentException error) {
                feedback.setText(error.getMessage());
                return;
            }
            editor.dismiss();
            apply(() -> server.saveGlobalRates(download, upload));
        });
    }

    private EditText rateInput(LinearLayout fields, String title, long value) {
        activity.detail(fields, title);
        EditText input = activity.input(title);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(BigDecimal.valueOf(value).divide(BigDecimal.valueOf(1024)).stripTrailingZeros().toPlainString());
        fields.addView(input);
        return input;
    }

    private void apply(MainActivity.Request<Object> write) {
        if (busy || !dialog.isShowing()) return;
        busy = true;
        dialog.setCancelable(false);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        form.removeAllViews();
        activity.detail(form, "正在更新全局限速");
        activity.run(() -> {
            write.execute();
            return null;
        }, result -> {
            unlock();
            read();
        }, error -> {
            unlock();
            if (dialog.isShowing()) {
                activity.notice("更新失败 · " + MainActivity.message(error));
                read();
            }
        });
    }

    private void unlock() {
        busy = false;
        if (!dialog.isShowing()) return;
        dialog.setCancelable(true);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
    }
}
