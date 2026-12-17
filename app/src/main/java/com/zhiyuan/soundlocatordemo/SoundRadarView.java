package com.zhiyuan.soundlocatordemo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * 方位角 (俯视) 极坐标视图
 * 参考 MATLAB 声源定位系统界面设计：
 * - 0° 在正右方 (东)，逆时针递增：90°(北)、180°(西)、270°(南)
 * - 纯白圆形表盘，同心圆 0.5 / 1，30° 间隔放射网格线
 * - 蓝色指向射线与带黑色描边的蓝色圆点标记
 */
public class SoundRadarView extends View {

    private Paint titlePaint;
    private Paint bgCirclePaint;
    private Paint gridCirclePaint;
    private Paint gridLinePaint;
    private Paint degreeTextPaint;
    private Paint radialTickPaint;
    private Paint cardinalTextPaint;
    private Paint pointerLinePaint;
    private Paint pointerDotFillPaint;
    private Paint pointerDotStrokePaint;
    private Paint centerDotPaint;

    private float azimuth = 0f;
    private boolean hasSound = false;

    public SoundRadarView(Context context) {
        super(context);
        init();
    }

    public SoundRadarView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public SoundRadarView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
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

        bgCirclePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgCirclePaint.setColor(0xFFFFFFFF);
        bgCirclePaint.setStyle(Paint.Style.FILL);

        gridCirclePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        gridCirclePaint.setColor(0xFFD2D8DA);
        gridCirclePaint.setStyle(Paint.Style.STROKE);
        gridCirclePaint.setStrokeWidth(dp(1));

        gridLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        gridLinePaint.setColor(0xFFDFE4E6);
        gridLinePaint.setStyle(Paint.Style.STROKE);
        gridLinePaint.setStrokeWidth(dp(0.9f));

        degreeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        degreeTextPaint.setColor(0xFF222222);
        degreeTextPaint.setTextSize(sp(11));
        degreeTextPaint.setTextAlign(Paint.Align.CENTER);

        radialTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        radialTickPaint.setColor(0xFF333333);
        radialTickPaint.setTextSize(sp(10.5f));
        radialTickPaint.setTextAlign(Paint.Align.LEFT);

        cardinalTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardinalTextPaint.setColor(0xFF248F24);
        cardinalTextPaint.setTextSize(sp(13));
        cardinalTextPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        cardinalTextPaint.setTextAlign(Paint.Align.CENTER);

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

        centerDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        centerDotPaint.setColor(0xFF0072BD);
        centerDotPaint.setStyle(Paint.Style.FILL);
    }

    public void setSoundLocation(float azimuth, boolean hasSound) {
        this.azimuth = azimuth;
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

        // 动态微调字号，保证不同分辨率下不拥挤
        float minDim = Math.min(availW, availH);
        float scale = Math.max(0.75f, Math.min(1.25f, minDim / dp(280)));
        titlePaint.setTextSize(sp(14.5f * scale));
        degreeTextPaint.setTextSize(sp(10.5f * scale));
        radialTickPaint.setTextSize(sp(10f * scale));
        cardinalTextPaint.setTextSize(sp(12.5f * scale));

        float titleHeight = dp(24 * scale);
        float labelMargin = dp(28 * scale);

        float plotAvailH = availH - titleHeight;
        float radius = Math.min(availW / 2f - labelMargin, plotAvailH / 2f - labelMargin);
        if (radius <= dp(20)) return;

        float cx = padLeft + availW / 2f;
        float cy = padTop + titleHeight + plotAvailH / 2f;

        // 1. 顶部标题 "方位角 (俯视)"
        float titleY = cy - radius - dp(24 * scale);
        titleY = Math.max(padTop + titlePaint.getTextSize(), titleY);
        canvas.drawText("方位角 (俯视)", cx, titleY, titlePaint);

        // 2. 纯白圆形表盘背景
        canvas.drawCircle(cx, cy, radius, bgCirclePaint);

        // 3. 30° 间隔放射网格线 (0° ~ 330°)
        for (int deg = 0; deg < 360; deg += 30) {
            double rad = Math.toRadians(deg);
            float ex = (float) (cx + radius * Math.cos(rad));
            float ey = (float) (cy - radius * Math.sin(rad));
            canvas.drawLine(cx, cy, ex, ey, gridLinePaint);
        }

        // 4. 同心圆 (0.5 与 1.0)
        canvas.drawCircle(cx, cy, radius * 0.5f, gridCirclePaint);
        canvas.drawCircle(cx, cy, radius, gridCirclePaint);

        // 5. 径向刻度文字 (0, 0.5, 1) 沿 90° 竖线微偏右
        float tickOffsetX = dp(4 * scale);
        Paint.FontMetrics tickFm = radialTickPaint.getFontMetrics();
        float tickTextCenterOffset = -(tickFm.ascent + tickFm.descent) / 2f;
        canvas.drawText("0", cx - dp(2 * scale), cy + tickTextCenterOffset, radialTickPaint);
        canvas.drawText("0.5", cx + tickOffsetX, cy - radius * 0.5f + dp(10 * scale), radialTickPaint);
        canvas.drawText("1", cx + dp(10 * scale), cy - radius + dp(28 * scale), radialTickPaint);

        // 6. 外圈角度标注 (0° ~ 330°)
        Paint.FontMetrics degFm = degreeTextPaint.getFontMetrics();
        float degCenterOffset = -(degFm.ascent + degFm.descent) / 2f;
        float degRadius = radius + dp(16 * scale);
        for (int deg = 0; deg < 360; deg += 30) {
            double rad = Math.toRadians(deg);
            float lx = (float) (cx + degRadius * Math.cos(rad));
            float ly = (float) (cy - degRadius * Math.sin(rad)) + degCenterOffset;
            canvas.drawText(deg + "°", lx, ly, degreeTextPaint);
        }

        // 7. 绿色方位文字 (北 / 东 / 南 / 西) 位于表盘内缘
        Paint.FontMetrics cardFm = cardinalTextPaint.getFontMetrics();
        float cardCenterOffset = -(cardFm.ascent + cardFm.descent) / 2f;
        float innerInset = dp(13 * scale);
        canvas.drawText("北", cx, cy - radius + innerInset + cardCenterOffset, cardinalTextPaint);
        canvas.drawText("南", cx, cy + radius - innerInset + cardCenterOffset, cardinalTextPaint);
        canvas.drawText("西", cx - radius + innerInset, cy + cardCenterOffset, cardinalTextPaint);
        canvas.drawText("东", cx + radius - innerInset, cy + cardCenterOffset, cardinalTextPaint);

        // 8. 声源指向射线与圆点
        if (hasSound) {
            float normalizedAz = ((azimuth % 360f) + 360f) % 360f;
            double rad = Math.toRadians(normalizedAz);
            float pointerLen = radius * 0.85f;
            float targetX = (float) (cx + pointerLen * Math.cos(rad));
            float targetY = (float) (cy - pointerLen * Math.sin(rad));

            canvas.drawLine(cx, cy, targetX, targetY, pointerLinePaint);
            canvas.drawCircle(cx, cy, dp(2.8f), centerDotPaint);

            float dotRadius = dp(6.5f * scale);
            canvas.drawCircle(targetX, targetY, dotRadius, pointerDotFillPaint);
            canvas.drawCircle(targetX, targetY, dotRadius, pointerDotStrokePaint);
        } else {
            centerDotPaint.setColor(0xFF9AA8AD);
            canvas.drawCircle(cx, cy, dp(3.5f), centerDotPaint);
            centerDotPaint.setColor(0xFF0072BD);
        }
    }
}
