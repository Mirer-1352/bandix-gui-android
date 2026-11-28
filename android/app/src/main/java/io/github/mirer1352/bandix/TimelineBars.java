package io.github.mirer1352.bandix;

import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class TimelineBars extends View {
    private static final int[] GRID_MULTIPLIERS = {1, 2, 5};
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MM-dd");
    private static final DateTimeFormatter HOUR_ONLY = DateTimeFormatter.ofPattern("HH'时'");
    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");
    private final MainActivity activity;
    private final List<TrafficTimeline.Series> series;
    private final long start, end, first, step;
    private final boolean lan, upload;
    private final int muted, grid, edge, axisHeight, rowHeight, rowCount;
    private final TrafficUnit units;
    private final TimelineScale scale;
    private final Map<Long, Double> totals = new HashMap<>();
    private final double peak;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect clip = new Rect();
    private final DateTimeFormatter dayLabel;
    private final ZoneId zone = ZoneId.systemDefault();
    private int clickedRow;

    TimelineBars(MainActivity activity, List<TrafficTimeline.Series> series, long start, long end, long step,
                 boolean lan, boolean upload, boolean dark, int muted, int grid, TrafficUnit units, TimelineScale scale) {
        super(activity);
        this.activity = activity;
        this.series = series;
        this.start = start;
        this.end = end;
        this.step = step;
        this.lan = lan;
        this.upload = upload;
        this.muted = muted;
        this.grid = grid;
        this.units = units;
        this.scale = scale;
        this.edge = dark ? 0xff1c292c : 0xffffffff;
        first = TimelineHistory.floor(start, step);
        paint.setTextSize(11 * getResources().getDisplayMetrics().scaledDensity);
        axisHeight = Math.max(activity.dp(27), (int) Math.ceil(paint.getFontSpacing()) + activity.dp(9));
        rowHeight = Math.max(activity.dp(34), (int) Math.ceil(2 * paint.getFontSpacing()) + activity.dp(4));
        rowCount = (int) Math.min((0x00ffffff - axisHeight) / rowHeight, (end - 1 - first) / step + 1);
        double maximum = 0;
        long visibleEnd = first + rowCount * step;
        for (TrafficTimeline.Series item : series) {
            for (var entry : item.buckets().entrySet()) {
                long time = entry.getKey();
                long bytes = entry.getValue().bytes(lan, upload);
                if (time >= first && time < visibleEnd && TimelineScale.includes(bytes)) {
                    maximum = Math.max(maximum, totals.merge(time, (double) bytes, Double::sum));
                }
            }
        }
        peak = maximum;
        dayLabel = DateTimeFormatter.ofPattern(end - start > 365 * TimelineHistory.DAY ? "yyyy-MM-dd" : "MM-dd")
                .withZone(ZoneOffset.UTC);
        setOnClickListener(view -> { if (clickedRow >= 0) showBreakdown(clickedRow); });
        setContentDescription("设备用量时间线，" + rowCount + " 个时段");
    }

    void attach(LinearLayout parent) {
        for (int index = 0; index < series.size(); index += 2) {
            LinearLayout legend = new LinearLayout(activity);
            legend.addView(legendEntry(series.get(index)), new LinearLayout.LayoutParams(0, -2, 1));
            if (index + 1 < series.size()) {
                legend.addView(legendEntry(series.get(index + 1)), new LinearLayout.LayoutParams(0, -2, 1));
            }
            parent.addView(legend);
        }
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = activity.dp(8);
        parent.addView(this, size);
    }

    private LinearLayout legendEntry(TrafficTimeline.Series item) {
        LinearLayout legend = new LinearLayout(activity);
        legend.setGravity(Gravity.CENTER_VERTICAL);
        legend.setPadding(0, 0, activity.dp(8), 0);
        View square = new View(activity);
        GradientDrawable swatch = new GradientDrawable();
        swatch.setColor(item.color());
        swatch.setCornerRadius(activity.dp(3));
        square.setBackground(swatch);
        legend.addView(square, new LinearLayout.LayoutParams(activity.dp(12), activity.dp(12)));
        TextView label = activity.text(legend, item.name() + (item.missing() ? " · 不可用" : ""), 12, muted);
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setPadding(activity.dp(5), activity.dp(3), 0, activity.dp(3));
        return legend;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), axisHeight + rowHeight * rowCount);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.getClipBounds(clip);
        int begin = Math.max(0, (clip.top - axisHeight) / rowHeight);
        int finish = Math.min(rowCount, Math.max(0, (clip.bottom - axisHeight) / rowHeight + 1));
        float height = activity.dp(16);
        String widestTime = step == TimelineHistory.DAY && end - start > 365 * TimelineHistory.DAY ? "0000-00-00" : "00:00";
        float left = Math.max(paint.measureText(widestTime), paint.measureText("00时")) + activity.dp(8);
        float right = getWidth() - activity.dp(2);
        if (right <= left) return;
        drawGrid(canvas, left, right, begin, finish);

        for (int row = begin; row < finish; row++) {
            long start = first + row * step;
            float center = axisHeight + (row + 0.5f) * rowHeight;
            float top = center - height / 2;
            float bottom = center + height / 2;
            double total = totals.getOrDefault(start, 0.0);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(muted);
            drawRowTime(canvas, start, row, center);

            if (total > 0) {
                float x = left;
                float width = (right - left) * (float) scale.position(total, peak);
                double cumulative = 0;
                for (TrafficTimeline.Series item : series) {
                    long volume = item.bytes(start, lan, upload);
                    if (!TimelineScale.includes(volume)) continue;
                    cumulative += volume;
                    float next = left + (float) (width * cumulative / total);
                    paint.setColor(item.color());
                    canvas.drawRect(x, top, next, bottom, paint);
                    if (x > left && next - x >= 2) {
                        paint.setColor(edge);
                        canvas.drawLine(x, top, x, bottom, paint);
                    }
                    x = next;
                }
            }
        }
    }

    private void drawGrid(Canvas canvas, float left, float right, int begin, int finish) {
        float width = right - left;
        String zero = units.volume(0);
        String highest = units.volume(peak);
        float bottom = axisHeight + finish * rowHeight;
        paint.setStrokeWidth(Math.max(1, getResources().getDisplayMetrics().density));
        drawTick(canvas, left, bottom, zero, Paint.Align.LEFT);
        drawTick(canvas, right, bottom, peak > 0 ? highest : "", Paint.Align.RIGHT);
        float previousEdge = left + paint.measureText(zero) + activity.dp(6);
        float finalEdge = right - paint.measureText(highest) - activity.dp(6);
        for (double decade = TimelineScale.BYTES_PER_MIB; decade < peak; decade *= 10) {
            for (int multiplier : GRID_MULTIPLIERS) {
                double value = decade * multiplier;
                if (value >= peak) break;
                float x = left + (float) (width * scale.position(value, peak));
                String label = units.volume(value);
                float half = paint.measureText(label) / 2;
                if (x - half < previousEdge || x + half > finalEdge) continue;
                drawTick(canvas, x, bottom, label, Paint.Align.CENTER);
                previousEdge = x + half + activity.dp(6);
            }
        }
        paint.setColor(grid);
        for (int row = begin; row <= finish; row++) {
            float y = axisHeight + row * rowHeight;
            canvas.drawLine(left, y, right, y, paint);
        }
    }

    private void drawTick(Canvas canvas, float x, float bottom, String label, Paint.Align alignment) {
        paint.setColor(grid);
        canvas.drawLine(x, Math.max(axisHeight, clip.top), x, bottom, paint);
        paint.setColor(muted);
        paint.setTextAlign(alignment);
        canvas.drawText(label, x, axisHeight - activity.dp(7), paint);
    }

    private void drawRowTime(Canvas canvas, long time, int row, float center) {
        Instant instant = Instant.ofEpochMilli(time);
        float baseline = center - (paint.ascent() + paint.descent()) / 2;
        if (step == TimelineHistory.DAY) {
            canvas.drawText(dayLabel.format(instant), 0, baseline, paint);
            return;
        }
        ZonedDateTime local = instant.atZone(zone);
        String hour = (local.getMinute() == 0 ? HOUR_ONLY : HOUR_MINUTE).format(local);
        boolean newDate = row == 0 || !local.toLocalDate().equals(instant.minusMillis(step).atZone(zone).toLocalDate());
        float offset = newDate ? paint.getFontSpacing() / 2 : 0;
        if (newDate) canvas.drawText(SHORT_DATE.format(local), 0, baseline - offset, paint);
        canvas.drawText(hour, 0, baseline + offset, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            int y = (int) event.getY() - axisHeight;
            clickedRow = y < 0 ? -1 : Math.min(rowCount - 1, y / rowHeight);
        }
        return super.onTouchEvent(event);
    }

    private void showBreakdown(int row) {
        long time = first + row * step;
        double total = totals.getOrDefault(time, 0.0);
        LinearLayout lines = activity.form();
        DateTimeFormatter range = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
        activity.detail(lines, range.format(Instant.ofEpochMilli(Math.max(time, start))) + " – "
                + range.format(Instant.ofEpochMilli(Math.min(time + step, end))));
        activity.detail(lines, "合计 " + units.volume(total) + (upload ? " 上传" : " 下载"));
        if (total == 0) activity.detail(lines, "该时段没有达到 1 MiB 的设备用量");
        NumberFormat percent = NumberFormat.getPercentInstance();
        percent.setMaximumFractionDigits(1);
        for (TrafficTimeline.Series item : series) {
            long bytes = item.bytes(time, lan, upload);
            if (!item.missing() && !TimelineScale.includes(bytes)) continue;
            String detail = item.missing() ? "读取失败" :
                    units.volume(bytes) + " · " + percent.format(bytes / total);
            activity.detail(lines, item.name() + "  " + detail);
        }
        activity.dialog("时段明细", lines).setPositiveButton("关闭", null).show();
    }
}
