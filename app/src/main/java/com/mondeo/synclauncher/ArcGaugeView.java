package com.mondeo.synclauncher;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import java.util.Locale;

/**
 * CarPlay / Ford-inspired 240-degree circular arc gauge rendered on Canvas.
 * Supports unipolar gauges (RPM, Oil Temp) with optional color zones and
 * bipolar zero-centered gauges (Turbo Boost -0.8..+2.0 bar).
 */
public class ArcGaugeView extends View {
    private static final float START_ANGLE = 150f;
    private static final float SWEEP_ANGLE = 240f;

    public static final int STYLE_RPM = 0;
    public static final int STYLE_BOOST = 1;
    public static final int STYLE_OIL = 2;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zeroTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private String title = "";
    private String unit = "";
    private String subText = "";
    private float minVal = 0f;
    private float maxVal = 100f;
    private float redlineVal = Float.NaN;
    private boolean bipolar = false;
    private int decimals = 0;
    private int styleMode = STYLE_RPM;
    private boolean showPlusSign = false;

    private float targetVal = Float.NaN;
    private float displayVal = Float.NaN;
    private boolean animating = false;

    public ArcGaugeView(Context context) {
        this(context, null);
    }

    public ArcGaugeView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ArcGaugeView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setColor(0xFF232831);

        zonePaint.setStyle(Paint.Style.STROKE);
        zonePaint.setStrokeCap(Paint.Cap.BUTT);
        zonePaint.setColor(0x66FF453A);

        activePaint.setStyle(Paint.Style.STROKE);
        activePaint.setStrokeCap(Paint.Cap.ROUND);
        activePaint.setColor(0xFF3D8BFD);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        tickPaint.setColor(0x45FFFFFF);

        zeroTickPaint.setStyle(Paint.Style.STROKE);
        zeroTickPaint.setStrokeCap(Paint.Cap.ROUND);
        zeroTickPaint.setColor(0xEEFFFFFF);

        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setColor(0xFF8E8E93);
        titlePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titlePaint.setLetterSpacing(0.08f);

        valuePaint.setTextAlign(Paint.Align.CENTER);
        valuePaint.setColor(0xFFFFFFFF);
        valuePaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));

        unitPaint.setTextAlign(Paint.Align.CENTER);
        unitPaint.setColor(0xFF8E8E93);
        unitPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setColor(0xFF8E8E93);
        subPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
    }

    public void configure(String title, String unit, float minVal, float maxVal,
                          boolean bipolar, int decimals, int styleMode, float redlineVal, boolean showPlus) {
        this.title = title;
        this.unit = unit;
        this.minVal = minVal;
        this.maxVal = maxVal;
        this.bipolar = bipolar;
        this.decimals = decimals;
        this.styleMode = styleMode;
        this.redlineVal = redlineVal;
        this.showPlusSign = showPlus;
        invalidate();
    }

    public void setValue(float value) {
        if (Float.isNaN(value)) {
            if (!Float.isNaN(targetVal) || !Float.isNaN(displayVal)) {
                targetVal = Float.NaN;
                displayVal = Float.NaN;
                animating = false;
                invalidate();
            }
            return;
        }
        float clamped = Math.max(minVal, Math.min(maxVal, value));
        targetVal = clamped;
        if (Float.isNaN(displayVal)) {
            displayVal = clamped;
            animating = false;
            invalidate();
            return;
        }
        if (Math.abs(displayVal - targetVal) > Math.max(0.004f, (maxVal - minVal) * 0.002f)) {
            if (!animating) {
                animating = true;
                postInvalidateOnAnimation();
            }
        } else {
            displayVal = targetVal;
            invalidate();
        }
    }

    public void setSubText(String text) {
        String safe = text != null ? text : "";
        if (!safe.equals(this.subText)) {
            this.subText = safe;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        if (animating && !Float.isNaN(targetVal) && !Float.isNaN(displayVal)) {
            float diff = targetVal - displayVal;
            float step = diff * 0.28f;
            float epsilon = Math.max(0.004f, (maxVal - minVal) * 0.002f);
            if (Math.abs(diff) <= epsilon) {
                displayVal = targetVal;
                animating = false;
            } else {
                displayVal += step;
                postInvalidateOnAnimation();
            }
        }

        float titleSpace = Math.max(18f, h * 0.13f);
        float bottomSpace = Math.max(18f, h * 0.13f);
        float availW = w - getPaddingLeft() - getPaddingRight();
        float availH = h - getPaddingTop() - getPaddingBottom() - titleSpace - bottomSpace;
        float size = Math.max(60f, Math.min(availW, availH / 0.88f));
        float stroke = Math.max(8f, size * 0.088f);
        float radius = (size - stroke) * 0.5f;

        float cx = w * 0.5f;
        float cy = getPaddingTop() + titleSpace + availH * 0.53f;

        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);

        trackPaint.setStrokeWidth(stroke);
        zonePaint.setStrokeWidth(stroke * 0.42f);
        activePaint.setStrokeWidth(stroke);
        tickPaint.setStrokeWidth(Math.max(1.5f, size * 0.012f));
        zeroTickPaint.setStrokeWidth(Math.max(2.5f, size * 0.018f));

        // 1) Base track
        canvas.drawArc(arcRect, START_ANGLE, SWEEP_ANGLE, false, trackPaint);

        // 2) Redline zone hint for RPM
        if (styleMode == STYLE_RPM && !Float.isNaN(redlineVal) && redlineVal < maxVal) {
            float fracStart = (redlineVal - minVal) / (maxVal - minVal);
            float zStart = START_ANGLE + SWEEP_ANGLE * fracStart;
            float zSweep = SWEEP_ANGLE * (1f - fracStart);
            float inset = stroke * 0.72f;
            RectF zoneRect = new RectF(arcRect.left + inset, arcRect.top + inset,
                    arcRect.right - inset, arcRect.bottom - inset);
            zonePaint.setColor(0x99FF453A);
            canvas.drawArc(zoneRect, zStart, zSweep, false, zonePaint);
        } else if (styleMode == STYLE_OIL) {
            float inset = stroke * 0.72f;
            RectF zoneRect = new RectF(arcRect.left + inset, arcRect.top + inset,
                    arcRect.right - inset, arcRect.bottom - inset);
            float fColdEnd = Math.max(0f, Math.min(1f, (70f - minVal) / (maxVal - minVal)));
            zonePaint.setColor(0x705AC8FA);
            canvas.drawArc(zoneRect, START_ANGLE, SWEEP_ANGLE * fColdEnd, false, zonePaint);
            float fHotStart = Math.max(0f, Math.min(1f, (120f - minVal) / (maxVal - minVal)));
            zonePaint.setColor(0x99FF453A);
            canvas.drawArc(zoneRect, START_ANGLE + SWEEP_ANGLE * fHotStart,
                    SWEEP_ANGLE * (1f - fHotStart), false, zonePaint);
        }

        // 3) Subtle major ticks
        int tickCount = 6;
        float tickOuter = radius - stroke * 0.85f;
        float tickInner = tickOuter - Math.max(5f, size * 0.045f);
        for (int i = 0; i <= tickCount; i++) {
            double rad = Math.toRadians(START_ANGLE + (SWEEP_ANGLE * i) / tickCount);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            canvas.drawLine(cx + cos * tickInner, cy + sin * tickInner,
                    cx + cos * tickOuter, cy + sin * tickOuter, tickPaint);
        }

        // 4) Zero marker for bipolar boost gauge
        float zeroFrac = 0f;
        if (bipolar && minVal < 0f && maxVal > 0f) {
            zeroFrac = (0f - minVal) / (maxVal - minVal);
            double rad = Math.toRadians(START_ANGLE + SWEEP_ANGLE * zeroFrac);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            float zIn = radius - stroke * 0.82f;
            float zOut = radius + stroke * 0.56f;
            canvas.drawLine(cx + cos * zIn, cy + sin * zIn,
                    cx + cos * zOut, cy + sin * zOut, zeroTickPaint);
        }

        // 5) Active arc
        boolean hasValue = !Float.isNaN(displayVal);
        int activeColor = resolveColor(displayVal);
        if (hasValue) {
            activePaint.setColor(activeColor);
            float frac = (displayVal - minVal) / (maxVal - minVal);
            frac = Math.max(0f, Math.min(1f, frac));
            if (bipolar) {
                float delta = frac - zeroFrac;
                if (Math.abs(delta) > 0.005f) {
                    canvas.drawArc(arcRect,
                            START_ANGLE + SWEEP_ANGLE * zeroFrac,
                            SWEEP_ANGLE * delta,
                            false, activePaint);
                }
            } else {
                float sweep = Math.max(1.5f, SWEEP_ANGLE * frac);
                canvas.drawArc(arcRect, START_ANGLE, sweep, false, activePaint);
            }
        }

        // 6) Title at top
        titlePaint.setTextSize(Math.max(10f, h * 0.068f));
        canvas.drawText(title, cx, getPaddingTop() + titleSpace * 0.72f, titlePaint);

        // 7) Digital readout in center
        String numStr;
        if (!hasValue) {
            numStr = "—";
        } else if (decimals <= 0) {
            numStr = String.valueOf(Math.round(displayVal));
        } else {
            String fmt = (showPlusSign && displayVal > 0.005f) ? "+%." + decimals + "f" : "%." + decimals + "f";
            numStr = String.format(Locale.US, fmt, displayVal);
        }

        float valueSize = Math.max(22f, size * (numStr.length() >= 5 ? 0.23f : 0.27f));
        valuePaint.setTextSize(valueSize);
        valuePaint.setColor(hasValue ? 0xFFFFFFFF : 0xFF5A5A60);
        float valueY = cy + valueSize * 0.28f;
        canvas.drawText(numStr, cx, valueY, valuePaint);

        // 8) Unit right below center number
        unitPaint.setTextSize(Math.max(10f, size * 0.095f));
        unitPaint.setColor(hasValue ? activeColor : 0xFF6E6E73);
        canvas.drawText(unit, cx, valueY + Math.max(14f, size * 0.135f), unitPaint);

        // 9) Subtext / peak at bottom
        if (!subText.isEmpty()) {
            subPaint.setTextSize(Math.max(10f, h * 0.064f));
            canvas.drawText(subText, cx, h - getPaddingBottom() - Math.max(4f, bottomSpace * 0.26f), subPaint);
        }
    }

    private int resolveColor(float val) {
        if (Float.isNaN(val)) {
            return 0xFF3D8BFD;
        }
        switch (styleMode) {
            case STYLE_RPM:
                if (!Float.isNaN(redlineVal) && val >= redlineVal) return 0xFFFF453A;
                if (val >= maxVal * 0.65f) return 0xFFFFD60A;
                return 0xFF3D8BFD;
            case STYLE_BOOST:
                if (val < -0.02f) return 0xFF5AC8FA;
                if (val >= 1.5f) return 0xFFFF453A;
                if (val >= 1.15f) return 0xFFFFD60A;
                return 0xFF30D158;
            case STYLE_OIL:
                if (val < 70f) return 0xFF5AC8FA;
                if (val <= 115f) return 0xFF30D158;
                if (val <= 125f) return 0xFFFFD60A;
                return 0xFFFF453A;
            default:
                return 0xFF3D8BFD;
        }
    }
}
