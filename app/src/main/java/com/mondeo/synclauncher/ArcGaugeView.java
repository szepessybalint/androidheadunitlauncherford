package com.mondeo.synclauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import java.util.Locale;

/**
 * OEM factory cluster style 240-degree circular arc gauge rendered at 60 FPS
 * using a frame-rate-independent critically-damped spring-damper for the arc
 * and stabilized tabular numerals (~14 Hz readout cadence) for crisp legibility.
 */
public class ArcGaugeView extends View {
    private static final float START_ANGLE = 150f;
    private static final float SWEEP_ANGLE = 240f;
    private static final long NUMBER_UPDATE_MS = 70L; // ~14 Hz OEM readout stability

    public static final int STYLE_RPM = 0;
    public static final int STYLE_BOOST = 1;
    public static final int STYLE_OIL = 2;
    public static final int STYLE_TORQUE = 3;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint minorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zeroTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final RectF zoneRect = new RectF();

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
    private int accentColor = 0xFF3D8BFD;
    private boolean lightMode = false;

    // Critically-damped spring state
    private float targetVal = Float.NaN;
    private float displayVal = Float.NaN;
    private float velocity = 0f;
    private long lastFrameMs = 0L;
    private boolean animating = false;

    // Stabilized digital readout state
    private String cachedNumStr = "—";
    private long lastNumUpdateMs = 0L;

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

        tipGlowPaint.setStyle(Paint.Style.FILL);
        tipGlowPaint.setColor(0xFFFFFFFF);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        tickPaint.setColor(0x55FFFFFF);

        minorTickPaint.setStyle(Paint.Style.STROKE);
        minorTickPaint.setStrokeCap(Paint.Cap.ROUND);
        minorTickPaint.setColor(0x26FFFFFF);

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
        valuePaint.setFontFeatureSettings("tnum");

        unitPaint.setTextAlign(Paint.Align.CENTER);
        unitPaint.setColor(0xFF8E8E93);
        unitPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setColor(0xFF8E8E93);
        subPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        subPaint.setFontFeatureSettings("tnum");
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
                velocity = 0f;
                cachedNumStr = "—";
                animating = false;
                invalidate();
            }
            return;
        }
        float clamped = Math.max(minVal, Math.min(maxVal, value));
        targetVal = clamped;
        if (Float.isNaN(displayVal)) {
            displayVal = clamped;
            velocity = 0f;
            cachedNumStr = formatStabilizedNumber(clamped, 0f);
            lastNumUpdateMs = SystemClock.uptimeMillis();
            animating = false;
            invalidate();
            return;
        }
        float eps = Math.max(0.002f, (maxVal - minVal) * 0.001f);
        if (Math.abs(displayVal - targetVal) > eps || Math.abs(velocity) > eps) {
            if (!animating) {
                animating = true;
                lastFrameMs = SystemClock.uptimeMillis();
                postInvalidateOnAnimation();
            }
        }
    }

    public void setAccentColor(int color) {
        if (this.accentColor != color) {
            this.accentColor = color;
            invalidate();
        }
    }

    public void setLightMode(boolean light) {
        if (this.lightMode != light) {
            this.lightMode = light;
            trackPaint.setColor(light ? 0xFFDCE3EC : 0xFF232831);
            tickPaint.setColor(light ? 0x44000000 : 0x55FFFFFF);
            minorTickPaint.setColor(light ? 0x22000000 : 0x26FFFFFF);
            zeroTickPaint.setColor(light ? 0xDD111827 : 0xEEFFFFFF);
            titlePaint.setColor(light ? 0xFF5A6270 : 0xFF8E8E93);
            subPaint.setColor(light ? 0xFF5A6270 : 0xFF8E8E93);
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

        long now = SystemClock.uptimeMillis();
        if (animating && !Float.isNaN(targetVal) && !Float.isNaN(displayVal)) {
            float dt = (lastFrameMs == 0L) ? 0.016f : Math.min(0.05f, Math.max(0.001f, (now - lastFrameMs) / 1000.0f));
            lastFrameMs = now;

            // Critically-damped spring: x'' = w^2 * (target - x) - 2 * w * v
            float omega = (styleMode == STYLE_OIL) ? 8.0f : 15.0f;
            float diff = targetVal - displayVal;
            float accel = (omega * omega * diff) - (2.0f * omega * velocity);
            velocity += accel * dt;
            displayVal += velocity * dt;
            displayVal = Math.max(minVal, Math.min(maxVal, displayVal));

            float eps = Math.max(0.002f, (maxVal - minVal) * 0.0008f);
            if (Math.abs(targetVal - displayVal) <= eps && Math.abs(velocity) <= eps * 8f) {
                displayVal = targetVal;
                velocity = 0f;
                animating = false;
                cachedNumStr = formatStabilizedNumber(displayVal, 0f);
                lastNumUpdateMs = now;
            } else {
                if (now - lastNumUpdateMs >= NUMBER_UPDATE_MS) {
                    cachedNumStr = formatStabilizedNumber(displayVal, velocity);
                    lastNumUpdateMs = now;
                }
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
        tickPaint.setStrokeWidth(Math.max(1.8f, size * 0.013f));
        minorTickPaint.setStrokeWidth(Math.max(1.0f, size * 0.007f));
        zeroTickPaint.setStrokeWidth(Math.max(2.5f, size * 0.018f));

        // 1) Base track
        canvas.drawArc(arcRect, START_ANGLE, SWEEP_ANGLE, false, trackPaint);

        // 2) Colored zone indicators inside track
        float inset = stroke * 0.72f;
        zoneRect.set(arcRect.left + inset, arcRect.top + inset,
                arcRect.right - inset, arcRect.bottom - inset);
        if (styleMode == STYLE_RPM && !Float.isNaN(redlineVal) && redlineVal < maxVal) {
            float fracStart = (redlineVal - minVal) / (maxVal - minVal);
            zonePaint.setColor(0x99FF453A);
            canvas.drawArc(zoneRect, START_ANGLE + SWEEP_ANGLE * fracStart,
                    SWEEP_ANGLE * (1f - fracStart), false, zonePaint);
        } else if (styleMode == STYLE_OIL) {
            float fColdEnd = Math.max(0f, Math.min(1f, (70f - minVal) / (maxVal - minVal)));
            zonePaint.setColor(0x705AC8FA);
            canvas.drawArc(zoneRect, START_ANGLE, SWEEP_ANGLE * fColdEnd, false, zonePaint);
            float fHotStart = Math.max(0f, Math.min(1f, (120f - minVal) / (maxVal - minVal)));
            zonePaint.setColor(0x99FF453A);
            canvas.drawArc(zoneRect, START_ANGLE + SWEEP_ANGLE * fHotStart,
                    SWEEP_ANGLE * (1f - fHotStart), false, zonePaint);
        }

        // 3) OEM major + minor ticks (18 intervals: every 3rd is major)
        int totalTicks = 18;
        float tickOuter = radius - stroke * 0.84f;
        float majorInner = tickOuter - Math.max(6f, size * 0.05f);
        float minorInner = tickOuter - Math.max(3f, size * 0.025f);
        for (int i = 0; i <= totalTicks; i++) {
            double rad = Math.toRadians(START_ANGLE + (SWEEP_ANGLE * i) / totalTicks);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            boolean isMajor = (i % 3 == 0);
            float inner = isMajor ? majorInner : minorInner;
            canvas.drawLine(cx + cos * inner, cy + sin * inner,
                    cx + cos * tickOuter, cy + sin * tickOuter,
                    isMajor ? tickPaint : minorTickPaint);
        }

        // 4) Zero marker for bipolar boost gauge
        float zeroFrac = 0f;
        if (bipolar && minVal < 0f && maxVal > 0f) {
            zeroFrac = (0f - minVal) / (maxVal - minVal);
            double rad = Math.toRadians(START_ANGLE + SWEEP_ANGLE * zeroFrac);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            canvas.drawLine(cx + cos * (radius - stroke * 0.82f), cy + sin * (radius - stroke * 0.82f),
                    cx + cos * (radius + stroke * 0.56f), cy + sin * (radius + stroke * 0.56f),
                    zeroTickPaint);
        }

        // 5) Active arc + crisp leading-edge indicator dot
        boolean hasValue = !Float.isNaN(displayVal);
        int activeColor = resolveColor(displayVal);
        if (hasValue) {
            activePaint.setColor(activeColor);
            float frac = Math.max(0f, Math.min(1f, (displayVal - minVal) / (maxVal - minVal)));
            float endAngle;
            if (bipolar) {
                float delta = frac - zeroFrac;
                if (Math.abs(delta) > 0.005f) {
                    canvas.drawArc(arcRect,
                            START_ANGLE + SWEEP_ANGLE * zeroFrac,
                            SWEEP_ANGLE * delta,
                            false, activePaint);
                }
                endAngle = START_ANGLE + SWEEP_ANGLE * frac;
            } else {
                float sweep = Math.max(1.5f, SWEEP_ANGLE * frac);
                canvas.drawArc(arcRect, START_ANGLE, sweep, false, activePaint);
                endAngle = START_ANGLE + sweep;
            }

            // Leading-edge white center dot for instant peripheral legibility
            double tipRad = Math.toRadians(endAngle);
            float tx = cx + (float) Math.cos(tipRad) * radius;
            float ty = cy + (float) Math.sin(tipRad) * radius;
            tipGlowPaint.setColor(0xDDFFFFFF);
            canvas.drawCircle(tx, ty, Math.max(2.2f, stroke * 0.24f), tipGlowPaint);
        }

        // 6) Title at top
        titlePaint.setTextSize(Math.max(10f, h * 0.068f));
        canvas.drawText(title, cx, getPaddingTop() + titleSpace * 0.72f, titlePaint);

        // 7) Stabilized tabular digital readout in center
        String numStr = hasValue ? cachedNumStr : "—";
        float valueSize = Math.max(22f, size * (numStr.length() >= 5 ? 0.23f : 0.27f));
        valuePaint.setTextSize(valueSize);
        valuePaint.setColor(hasValue ? (lightMode ? 0xFF111827 : 0xFFFFFFFF) : (lightMode ? 0xFF9CA3AF : 0xFF5A5A60));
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

    private String formatStabilizedNumber(float val, float vel) {
        if (Float.isNaN(val)) {
            return "—";
        }
        if (styleMode == STYLE_RPM) {
            int rounded;
            if (val < 1050f && Math.abs(vel) < 45f) {
                rounded = Math.round(val / 5f) * 5;
            } else {
                rounded = Math.round(val / 10f) * 10;
            }
            return String.valueOf(rounded);
        }
        if (styleMode == STYLE_BOOST && Math.abs(val) < 0.015f) {
            return "0.00";
        }
        if (decimals <= 0) {
            return String.valueOf(Math.round(val));
        }
        String fmt = (showPlusSign && val > 0.005f) ? "+%." + decimals + "f" : "%." + decimals + "f";
        return String.format(Locale.US, fmt, val);
    }

    private int resolveColor(float val) {
        if (Float.isNaN(val)) {
            return accentColor;
        }
        switch (styleMode) {
            case STYLE_RPM:
                if (!Float.isNaN(redlineVal) && val >= redlineVal) return 0xFFFF453A;
                if (val >= maxVal * 0.65f) return 0xFFFFD60A;
                return accentColor;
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
            case STYLE_TORQUE:
                if (!Float.isNaN(redlineVal) && val >= redlineVal) return 0xFFFF453A;
                if (val >= maxVal * 0.88f) return 0xFFFFD60A;
                return 0xFF30D158;
            default:
                return accentColor;
        }
    }
}
