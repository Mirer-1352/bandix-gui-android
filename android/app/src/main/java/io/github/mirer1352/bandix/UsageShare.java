package io.github.mirer1352.bandix;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

final class UsageShare extends View {
    private float download, upload;
    private final int grid, downColor, upColor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    UsageShare(Context context, double download, double upload, int grid, int downColor, int upColor) {
        super(context);
        this.grid = grid;
        this.downColor = downColor;
        this.upColor = upColor;
        setFractions(download, upload);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setFractions(double download, double upload) {
        float down = (float) Math.max(0, Math.min(1, download));
        float up = (float) Math.max(0, Math.min(1, upload));
        if (this.download == down && this.upload == up) return;
        this.download = down;
        this.upload = up;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float density = getResources().getDisplayMetrics().density;
        float radius = 6 * density;
        float width = getWidth();
        float height = getHeight();
        RectF rect = new RectF(0, 0, width, height);
        Path mask = new Path();
        mask.addRoundRect(rect, radius, radius, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(mask);
        paint.setColor(grid);
        paint.setAlpha(58);
        canvas.drawRect(rect, paint);
        paint.setColor(downColor);
        paint.setAlpha(48);
        canvas.drawRect(0, 0, width * download, height, paint);
        if (upload > 0) {
            float rightStart = width * (1 - upload);
            canvas.clipRect(rightStart, 0, width, height);
            paint.setColor(upColor);
            paint.setAlpha(29);
            canvas.drawRect(rightStart, 0, width, height, paint);
            paint.setAlpha(95);
            paint.setStrokeWidth(Math.max(1, density));
            for (float x = rightStart - height; x < width; x += 6 * density) {
                canvas.drawLine(x, height, x + height, 0, paint);
            }
        }
        canvas.restore();
    }
}
