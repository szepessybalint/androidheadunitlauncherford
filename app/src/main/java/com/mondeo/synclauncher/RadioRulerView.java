package com.mondeo.synclauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

public class RadioRulerView extends View {
    public interface OnTuneListener {
        void onTunePreview(float freq);
        void onTuneCommit(float freq);
    }

    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needleHeadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path headPath = new Path();

    private boolean isFm = true;
    private float currentFreq = 94.8f;
    private float padX;
    private OnTuneListener listener;

    public RadioRulerView(Context context) {
        super(context);
        init(context);
    }

    public RadioRulerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public RadioRulerView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        padX = dp(context, 18f);

        tickPaint.setStrokeCap(Paint.Cap.BUTT);

        textPaint.setColor(Color.parseColor("#8E8E93"));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 11f, context.getResources().getDisplayMetrics()));

        needlePaint.setColor(Color.parseColor("#3D8BFD"));
        needlePaint.setStrokeWidth(dp(context, 2.5f));

        needleHeadPaint.setColor(Color.parseColor("#3D8BFD"));
        needleHeadPaint.setStyle(Paint.Style.FILL);
    }

    private static float dp(Context c, float val) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, c.getResources().getDisplayMetrics());
    }

    public void setOnTuneListener(OnTuneListener l) {
        this.listener = l;
    }

    public void setAccentColor(int color) {
        needlePaint.setColor(color);
        needleHeadPaint.setColor(color);
        invalidate();
    }

    public void setState(boolean isFm, float freq) {
        this.isFm = isFm;
        this.currentFreq = freq;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= padX * 2f || h <= 0f) {
            return;
        }

        float min = isFm ? 87.5f : 522f;
        float max = isFm ? 108.0f : 1629f;
        float usable = w - padX * 2f;

        if (isFm) {
            for (int i = 0; i <= 205; i++) {
                float f = 87.5f + i * 0.1f;
                int tenths = Math.round(f * 10f);
                boolean isWhole = tenths % 10 == 0;
                boolean isHalf = tenths % 5 == 0;
                boolean isLabel = isWhole && (Math.round(f) % 2 == 0);

                float x = padX + ((f - min) / (max - min)) * usable;
                float tickH = isWhole ? h * 0.34f : (isHalf ? h * 0.22f : h * 0.12f);
                tickPaint.setColor(isWhole ? 0x94FFFFFF : (isHalf ? 0x57FFFFFF : 0x29FFFFFF));
                tickPaint.setStrokeWidth(isWhole ? dp(getContext(), 1.3f) : dp(getContext(), 1f));
                canvas.drawLine(x, h, x, h - tickH, tickPaint);

                if (isLabel) {
                    canvas.drawText(String.valueOf(Math.round(f)), x, h - h * 0.44f, textPaint);
                }
            }
        } else {
            for (int f = 522; f <= 1629; f += 9) {
                int idx = (f - 522) / 9;
                boolean isMajor = idx % 20 == 0;
                boolean isMed = idx % 10 == 0;
                float x = padX + ((f - min) / (max - min)) * usable;
                float tickH = isMajor ? h * 0.34f : (isMed ? h * 0.22f : h * 0.12f);
                tickPaint.setColor(isMajor ? 0x94FFFFFF : 0x38FFFFFF);
                tickPaint.setStrokeWidth(isMajor ? dp(getContext(), 1.3f) : dp(getContext(), 1f));
                canvas.drawLine(x, h, x, h - tickH, tickPaint);
                if (isMajor) {
                    canvas.drawText(String.valueOf(f), x, h - h * 0.44f, textPaint);
                }
            }
        }

        float clamped = Math.max(min, Math.min(max, currentFreq));
        float curX = padX + ((clamped - min) / (max - min)) * usable;
        canvas.drawLine(curX, 0f, curX, h, needlePaint);

        float tri = dp(getContext(), 6f);
        headPath.reset();
        headPath.moveTo(curX - tri, 0f);
        headPath.lineTo(curX + tri, 0f);
        headPath.lineTo(curX, dp(getContext(), 8f));
        headPath.close();
        canvas.drawPath(headPath, needleHeadPaint);
    }

    private float calcFreq(float x) {
        float w = getWidth();
        float usable = Math.max(1f, w - padX * 2f);
        float ratio = (x - padX) / usable;
        if (ratio < 0f) ratio = 0f;
        if (ratio > 1f) ratio = 1f;

        float min = isFm ? 87.5f : 522f;
        float max = isFm ? 108.0f : 1629f;
        float val = min + ratio * (max - min);
        if (isFm) {
            return Math.round(val * 10f) / 10f;
        }
        return 522 + Math.round((val - 522f) / 9f) * 9;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            float val = calcFreq(event.getX());
            currentFreq = val;
            invalidate();
            if (listener != null) {
                listener.onTunePreview(val);
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            float val = calcFreq(event.getX());
            currentFreq = val;
            invalidate();
            if (listener != null) {
                listener.onTuneCommit(val);
            }
            return true;
        }
        return super.onTouchEvent(event);
    }
}
