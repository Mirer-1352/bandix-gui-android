package io.github.mirer1352.bandix;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class TrafficChart extends View {
    static final long LIVE_WINDOW = 3_600_000L;
    private record Point(long time, long down, long up) {}
    private List<Point> points;
    private long start;
    private long end;
    private final boolean speed;
    private final int ink, grid, downColor, upColor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    static TrafficChart live(Context context, JSONArray rows, boolean lan, int ink, int grid, int down, int up) {
        TrafficChart chart = new TrafficChart(context, java.util.Collections.emptyList(), 0, 1, true, ink, grid, down, up);
        chart.updateLive(rows, lan);
        return chart;
    }

    void updateLive(JSONArray rows, boolean lan) {
        List<Point> points = new ArrayList<>();
        int field = lan ? 3 : 5;
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.optJSONArray(i);
            if (row != null && row.length() > field + 1 && row.optLong(0) > 0) {
                points.add(new Point(row.optLong(0), row.optLong(field), row.optLong(field + 1)));
            }
        }
        points.sort(Comparator.comparingLong(Point::time));
        end = points.isEmpty() ? 1 : points.get(points.size() - 1).time;
        start = end - LIVE_WINDOW;
        int first = 0;
        while (first < points.size() && points.get(first).time < start) first++;
        this.points = points.subList(first, points.size());
        invalidate();
    }

    long liveCoverage() {
        return points.isEmpty() ? 0 : points.get(points.size() - 1).time - points.get(0).time;
    }

    static TrafficChart history(Context context, JSONArray rows, boolean lan, long start, long end,
                                int ink, int grid, int down, int up) {
        List<Point> points = new ArrayList<>();
        String prefix = lan ? "l_" : "w_";
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            long time = row.optLong("start", row.optLong("ts_ms", row.optLong("end")));
            if (time > 0) points.add(new Point(Math.max(start, Math.min(end, time)),
                    row.optLong(prefix + "rx_b"), row.optLong(prefix + "tx_b")));
        }
        points.sort(Comparator.comparingLong(Point::time));
        return new TrafficChart(context, points, start, end, false, ink, grid, down, up);
    }

    private TrafficChart(Context context, List<Point> points, long start, long end, boolean speed,
                         int ink, int grid, int downColor, int upColor) {
        super(context);
        this.points = points;
        this.start = start;
        this.end = Math.max(start + 1, end);
        this.speed = speed;
        this.ink = ink;
        this.grid = grid;
        this.downColor = downColor;
        this.upColor = upColor;
        setContentDescription(speed ? "实时下载与上传曲线" : "历史下载与上传用量曲线");
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = getResources().getDisplayMetrics().density;
        paint.setTextSize(11 * scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ink);
        if (points.isEmpty()) {
            canvas.drawText("暂无采样", 0, getHeight() * 0.5f, paint);
            return;
        }

        long max = 1;
        for (Point point : points) max = Math.max(max, Math.max(point.down, point.up));
        String peak = MainActivity.bytes(max) + (speed ? "/s" : "");
        float left = Math.max(46 * scale, paint.measureText(peak) + 7 * scale);
        float right = getWidth() - 3 * scale;
        float top = 12 * scale;
        float bottom = getHeight() - 24 * scale;
        if (right <= left || bottom <= top) return;

        for (int i = 0; i <= 2; i++) {
            float y = top + (bottom - top) * i / 2;
            paint.setColor(grid);
            paint.setStrokeWidth(scale);
            canvas.drawLine(left, y, right, y, paint);
            paint.setColor(ink);
            String value = MainActivity.bytes(Math.round(max * (1 - i / 2.0))) + (speed ? "/s" : "");
            canvas.drawText(value, 0, y + 3 * scale, paint);
        }

        DateTimeFormatter axis = DateTimeFormatter.ofPattern(!speed && end - start > 86_400_000L ? "MM-dd" : "HH:mm")
                .withZone(ZoneId.systemDefault());
        for (int i = 0; i <= 2; i++) {
            long time = start + (end - start) * i / 2;
            String label = axis.format(Instant.ofEpochMilli(time));
            float x = left + (right - left) * i / 2;
            canvas.drawText(label, Math.max(0, Math.min(right - paint.measureText(label), x - paint.measureText(label) / 2)),
                    bottom + 17 * scale, paint);
        }
        drawSeries(canvas, left, right, top, bottom, max, true, scale);
        drawSeries(canvas, left, right, top, bottom, max, false, scale);
    }

    private void drawSeries(Canvas canvas, float left, float right, float top, float bottom, long max,
                            boolean download, float scale) {
        paint.setColor(download ? downColor : upColor);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * scale);
        Path line = new Path();
        for (int i = 0; i < points.size(); i++) {
            Point point = points.get(i);
            float x = left + (right - left) * (point.time - start) / (end - start);
            float y = bottom - (bottom - top) * (download ? point.down : point.up) / max;
            if (i == 0) line.moveTo(x, y);
            else line.lineTo(x, y);
            if (points.size() == 1) canvas.drawCircle(x, y, 2 * scale, paint);
        }
        canvas.drawPath(line, paint);
    }
}
