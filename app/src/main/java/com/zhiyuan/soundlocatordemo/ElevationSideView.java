package com.zhiyuan.soundlocatordemo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * 俯仰角 (侧视) 半圆视图
 * 参考 MATLAB 声源定位系统界面设计：
 * - 带细边框的纯白矩形画布
 * - 右向半圆弧 (-90° 脚下 ~ 0° 水平 ~ +90° 头顶)
 * - 原点黑色 '+' 十字标记与 30° 间隔灰色虚线
 * - 蓝色指向射线与半圆弧上的蓝色圆点标记
 */
public class ElevationSideView extends View {

    private Paint titlePaint;
    private Paint boxBgPaint;
    private Paint boxBorderPaint;
    private Paint arcPaint;
    private Paint dashedLinePaint;
    private Paint originCrossPaint;
    private Paint labelPaint;
    private Paint pointerLinePaint;
    private Paint pointerDotFillPaint;
    private Paint pointerDotStrokePaint;

    private final RectF arcRect = new RectF();

    private float elevation = 0f;
    private boolean hasSound = false;

    public ElevationSideView(Context context) {
        super(context);
        init();
    }

    public ElevationSideView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public ElevationSideView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private float dp(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private float sp(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, value, getResources().getDisplayMetrics());
    }

    private void init() {
        titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(0xFF1A1A1A);
        titlePaint.setTextSize(sp(15));
        titlePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titlePaint.setTextAlign(Paint.Align.CENTER);

        boxBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boxBgPaint.setColor(0xFFFFFFFF);
        boxBgPaint.setStyle(Paint.Style.FILL);

        boxBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boxBorderPaint.setColor(0xFF4A4A4A);
        boxBorderPaint.setStyle(Paint.Style.STROKE);
        boxBorderPaint.setStrokeWidth(dp(1));

        arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        arcPaint.setColor(0xFF111111);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(dp(1.8f));

        dashedLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dashedLinePaint.setColor(0xFF8C8C8C);
        dashedLinePaint.setStyle(Paint.Style.STROKE);
        dashedLinePaint.setStrokeWidth(dp(0.9f));
        dashedLinePaint.setPathEffect(new DashPathEffect(new float[]{dp(2), dp(3)}, 0));

        originCrossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        originCrossPaint.setColor(0xFF111111);
        originCrossPaint.setStyle(Paint.Style.STROKE);
        originCrossPaint.setStrokeWidth(dp(2f));

        labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        labelPaint.setColor(0xFF222222);
        labelPaint.setTextSize(sp(10.5f));
        labelPaint.setTextAlign(Paint.Align.CENTER);

        pointerLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        pointerLinePaint.setColor(0xFF0072BD);
        pointerLinePaint.setStrokeWidth(dp(3.5f));
        pointerLinePaint.setStrokeCap(Paint.Cap.ROUND);

        pointerDotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        pointerDotFillPaint.setColor(0xFF0072BD);
        pointerDotFillPaint.setStyle(Paint.Style.FILL);

        pointerDotStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        pointerDotStrokePaint.setColor(0xFF1A1A1A);
        pointerDotStrokePaint.setStyle(Paint.Style.STROKE);
        pointerDotStrokePaint.setStrokeWidth(dp(1.4f));
    }

    public void setElevation(float elevation, boolean hasSound) {
        this.elevation = Math.max(-90f, Math.min(90f, elevation));
        this.hasSound = hasSound;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;

        float padLeft = getPaddingLeft();
        float padTop = getPaddingTop();
        float padRight = getPaddingRight();
        float padBottom = getPaddingBottom();

        float availW = width - padLeft - padRight;
        float availH = height - padTop - padBottom;

        float minDim = Math.min(availW, availH);
        float scale = Math.max(0.75f, Math.min(1.25f, minDim / dp(280)));
        titlePaint.setTextSize(sp(14.5f * scale));
        labelPaint.setTextSize(sp(10.5f * scale));

        float titleSpace = dp(26 * scale);
        float boxMargin = dp(8 * scale);

        float plotAvailH = availH - titleSpace - boxMargin;
        float plotAvailW = availW - boxMargin * 2f;
        float boxSize = Math.min(plotAvailW, plotAvailH);
        if (boxSize <= dp(60)) return;

        float boxLeft = padLeft + (availW - boxSize) / 2f;
        float boxTop = padTop + titleSpace + (plotAvailH - boxSize) / 2f;
        float boxRight = boxLeft + boxSize;
        float boxBottom = boxTop + boxSize;

        // 1. 顶部标题 "俯仰角 (侧视)"
        float titleY = boxTop - dp(8 * scale);
        titleY = Math.max(padTop + titlePaint.getTextSize(), titleY);
        canvas.drawText("俯仰角 (侧视)", boxLeft + boxSize / 2f, titleY, titlePaint);

        // 2. 纯白矩形框与细边框
        canvas.drawRect(boxLeft, boxTop, boxRight, boxBottom, boxBgPaint);
        canvas.drawRect(boxLeft, boxTop, boxRight, boxBottom, boxBorderPaint);

        // 3. 半圆几何参数 (原点靠中略偏左，保证右侧 "0° (水平)" 完整显示)
        float cx = boxLeft + boxSize * 0.44f;
        float cy = boxTop + boxSize * 0.50f;
        float radius = boxSize * 0.34f;

        // 4. 灰色虚线径向刻度 (-90°, -60°, -30°, 0°, 30°, 60°, 90°)
        int[] angles = {-90, -60, -30, 0, 30, 60, 90};
        for (int deg : angles) {
            double rad = Math.toRadians(deg);
            float ex = (float) (cx + radius * Math.cos(rad));
            float ey = (float) (cy - radius * Math.sin(rad));
            canvas.drawLine(cx, cy, ex, ey, dashedLinePaint);
        }

        // 5. 黑色实线右向半圆弧 (-90° ~ +90°)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        canvas.drawArc(arcRect, -90f, 180f, false, arcPaint);

        // 6. 原点黑色 '+' 十字标记
        float crossHalf = dp(6.5f * scale);
        canvas.drawLine(cx - crossHalf, cy, cx + crossHalf, cy, originCrossPaint);
        canvas.drawLine(cx, cy - crossHalf, cx, cy + crossHalf, originCrossPaint);

        // 7. 角度标注
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float textCenterOffset = -(fm.ascent + fm.descent) / 2f;
        float lineHeight = fm.descent - fm.ascent;

        // 顶部: 90° (头顶) 与 90°
        labelPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("90°", cx, cy - radius - dp(6 * scale), labelPaint);
        canvas.drawText("90° (头顶)", cx, cy - radius - dp(6 * scale) - lineHeight - dp(2 * scale), labelPaint);

        // 底部: -90° 与 -90° (脚下)
        canvas.drawText("-90°", cx, cy + radius + lineHeight + dp(2 * scale), labelPaint);
        canvas.drawText("-90° (脚下)", cx, cy + radius + lineHeight * 2f + dp(4 * scale), labelPaint);

        // 0° (水平) 位于半圆右侧
        labelPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("0° (水平)", cx + radius + dp(5 * scale), cy + textCenterOffset, labelPaint);

        // 60°, 30°, -30°, -60°
        int[] midAngles = {60, 30, -30, -60};
        float midLabelR = radius + dp(12 * scale);
        for (int deg : midAngles) {
            double rad = Math.toRadians(deg);
            float lx = (float) (cx + midLabelR * Math.cos(rad));
            float ly = (float) (cy - midLabelR * Math.sin(rad)) + textCenterOffset;
            labelPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(deg + "°", lx, ly, labelPaint);
        }

        // 8. 俯仰角蓝色指向射线与圆点
        if (hasSound) {
            double rad = Math.toRadians(elevation);
            float targetX = (float) (cx + radius * Math.cos(rad));
            float targetY = (float) (cy - radius * Math.sin(rad));

            canvas.drawLine(cx, cy, targetX, targetY, pointerLinePaint);

            float dotRadius = dp(6.5f * scale);
            canvas.drawCircle(targetX, targetY, dotRadius, pointerDotFillPaint);
            canvas.drawCircle(targetX, targetY, dotRadius, pointerDotStrokePaint);
        }
    }
}
