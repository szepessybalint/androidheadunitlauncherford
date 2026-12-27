package com.mondeo.synclauncher;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Displays sleek CarPlay-styled floating notification banners on top of ALL apps
 * (including ZLink / CarPlay / Waze) via TYPE_APPLICATION_OVERLAY (#2, #14).
 * Supports live in-place updates for the 30-second Turbo Cooldown countdown.
 */
public final class OverlayAlertManager {
    public static final int SEV_INFO_GREEN = 0;
    public static final int SEV_INFO_ACCENT = 1;
    public static final int SEV_WARN_AMBER = 2;
    public static final int SEV_CRIT_RED = 3;

    public interface InAppFallback {
        void onShow(String tag, int severity, String title, String subtitle, long durationMs);
        void onDismiss(String tag);
    }

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private View overlayView = null;
    private View stripView = null;
    private TextView tvIcon = null;
    private TextView tvTitle = null;
    private TextView tvSub = null;
    private String activeTag = null;
    private InAppFallback inAppFallback = null;

    private final Runnable autoHideRunnable = () -> dismiss(activeTag);

    public OverlayAlertManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
    }

    public void setInAppFallback(InAppFallback fallback) {
        this.inAppFallback = fallback;
    }

    public static boolean canDrawOverlays(Context context) {
        return Settings.canDrawOverlays(context);
    }

    public void showOrUpdateAlert(String tag, int severity, String title, String subtitle, long durationMs) {
        mainHandler.post(() -> {
            if (canDrawOverlays(appContext) && windowManager != null) {
                showSystemOverlay(tag, severity, title, subtitle, durationMs);
            } else if (inAppFallback != null) {
                inAppFallback.onShow(tag, severity, title, subtitle, durationMs);
            } else {
                // Fallback when overlay permission isn't granted and launcher is backgrounded
                Toast.makeText(appContext, title + (subtitle.isEmpty() ? "" : "\n" + subtitle),
                        severity >= SEV_WARN_AMBER ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            }
        });
    }

    public void dismiss(String tag) {
        mainHandler.post(() -> {
            if (tag != null && activeTag != null && !tag.equals(activeTag)) {
                return;
            }
            mainHandler.removeCallbacks(autoHideRunnable);
            removeOverlayView();
            if (inAppFallback != null) {
                inAppFallback.onDismiss(tag);
            }
            activeTag = null;
        });
    }

    public void destroy() {
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(autoHideRunnable);
            removeOverlayView();
            activeTag = null;
        });
    }

    private void showSystemOverlay(String tag, int severity, String title, String subtitle, long durationMs) {
        try {
            int color = resolveColor(severity);
            String iconGlyph = resolveIcon(severity);

            if (overlayView == null) {
                LinearLayout card = new LinearLayout(appContext);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xF0151921);
                bg.setCornerRadius(dp(18));
                bg.setStroke(dp(1), 0x33FFFFFF);
                card.setBackground(bg);
                card.setElevation(dp(12));
                int padH = dp(16);
                int padV = dp(11);
                card.setPadding(padH, padV, padH, padV);

                View strip = new View(appContext);
                GradientDrawable stripBg = new GradientDrawable();
                stripBg.setColor(color);
                stripBg.setCornerRadius(dp(3));
                strip.setBackground(stripBg);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(4), dp(36));
                slp.rightMargin = dp(12);
                strip.setLayoutParams(slp);

                TextView icon = new TextView(appContext);
                icon.setText(iconGlyph);
                icon.setTextSize(20f);
                icon.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(32), dp(32));
                ilp.rightMargin = dp(10);
                icon.setLayoutParams(ilp);

                LinearLayout texts = new LinearLayout(appContext);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView tTitle = new TextView(appContext);
                tTitle.setTextColor(0xFFFFFFFF);
                tTitle.setTextSize(15f);
                tTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                tTitle.setMaxLines(1);
                tTitle.setEllipsize(TextUtils.TruncateAt.END);

                TextView tSub = new TextView(appContext);
                tSub.setTextColor(0xFFD0D4DC);
                tSub.setTextSize(12.5f);
                tSub.setMaxLines(2);
                tSub.setEllipsize(TextUtils.TruncateAt.END);

                texts.addView(tTitle);
                texts.addView(tSub);

                TextView close = new TextView(appContext);
                close.setText("✕");
                close.setTextColor(0xFF8E8E93);
                close.setTextSize(15f);
                close.setPadding(dp(12), dp(4), dp(2), dp(4));
                close.setOnClickListener(v -> dismiss(activeTag));

                card.addView(strip);
                card.addView(icon);
                card.addView(texts);
                card.addView(close);

                card.setOnClickListener(v -> dismiss(activeTag));

                int screenW = appContext.getResources().getDisplayMetrics().widthPixels;
                int bannerW = Math.min(dp(640), Math.max(dp(340), Math.round(screenW * 0.72f)));

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        bannerW,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = dp(16);

                overlayView = card;
                stripView = strip;
                tvIcon = icon;
                tvTitle = tTitle;
                tvSub = tSub;

                windowManager.addView(overlayView, lp);
            }

            if (stripView != null) {
                GradientDrawable sb = new GradientDrawable();
                sb.setColor(color);
                sb.setCornerRadius(dp(3));
                stripView.setBackground(sb);
            }
            if (tvIcon != null) tvIcon.setText(iconGlyph);
            if (tvTitle != null) {
                tvTitle.setText(title);
                tvTitle.setTextColor(severity == SEV_CRIT_RED ? 0xFFFF6961 : 0xFFFFFFFF);
            }
            if (tvSub != null) {
                tvSub.setText(subtitle);
                tvSub.setVisibility(subtitle == null || subtitle.isEmpty() ? View.GONE : View.VISIBLE);
            }

            activeTag = tag;
            mainHandler.removeCallbacks(autoHideRunnable);
            if (durationMs > 0) {
                mainHandler.postDelayed(autoHideRunnable, durationMs);
            }
        } catch (RuntimeException e) {
            removeOverlayView();
            if (inAppFallback != null) {
                inAppFallback.onShow(tag, severity, title, subtitle, durationMs);
            }
        }
    }

    private void removeOverlayView() {
        if (overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (RuntimeException ignored) {
            }
        }
        overlayView = null;
        stripView = null;
        tvIcon = null;
        tvTitle = null;
        tvSub = null;
    }

    public static int resolveColor(int severity) {
        switch (severity) {
            case SEV_INFO_GREEN: return 0xFF30D158;
            case SEV_WARN_AMBER: return 0xFFFFD60A;
            case SEV_CRIT_RED:   return 0xFFFF453A;
            default:             return 0xFF3D8BFD;
        }
    }

    public static String resolveIcon(int severity) {
        switch (severity) {
            case SEV_INFO_GREEN: return "✓";
            case SEV_WARN_AMBER: return "⚠";
            case SEV_CRIT_RED:   return "🔥";
            default:             return "ℹ";
        }
    }

    private int dp(int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, appContext.getResources().getDisplayMetrics()));
    }
}
