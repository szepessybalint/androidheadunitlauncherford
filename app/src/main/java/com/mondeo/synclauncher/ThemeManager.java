package com.mondeo.synclauncher;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * Manages the 3 factory Ford accent color themes (#19) and headlight-triggered
 * night anti-glare contrast softening on Ossuret S6 / QF001 head units.
 */
public final class ThemeManager {
    public static final class Palette {
        public final String key;
        public final int accent;
        public final int primary;
        public final int glow;

        Palette(String key, int accent, int primary, int glow) {
            this.key = key;
            this.accent = accent;
            this.primary = primary;
            this.glow = glow;
        }
    }

    public static final Palette BLUE = new Palette(Prefs.THEME_BLUE, 0xFF3D8BFD, 0xFF2B6FD6, 0xFF0B1420);
    public static final Palette CYAN = new Palette(Prefs.THEME_CYAN, 0xFF00C8E6, 0xFF0097B2, 0xFF061A22);
    public static final Palette RED  = new Palette(Prefs.THEME_RED,  0xFFFF4F2E, 0xFFD9381E, 0xFF200B09);

    private ThemeManager() {
    }

    public static Palette getPalette(Context context) {
        String key = Prefs.getAccentTheme(context);
        if (Prefs.THEME_CYAN.equals(key)) return CYAN;
        if (Prefs.THEME_RED.equals(key)) return RED;
        return BLUE;
    }

    public static boolean isNightToneActive(Context context, boolean headlightsOn) {
        return headlightsOn && Prefs.isHeadlightNightTone(context);
    }

    public static void applyToActivity(MainActivity activity, boolean headlightsOn) {
        Palette p = getPalette(activity);

        // Aspect box background radial glow
        View aspectBox = activity.findViewById(R.id.aspect_box);
        if (aspectBox != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            bg.setColors(new int[]{p.glow, 0xFF000000});
            bg.setGradientCenter(0.5f, 0.0f);
            bg.setGradientRadius(dp(activity, 760));
            aspectBox.setBackground(bg);
        }

        // Dock indicators
        int[] indIds = {
                R.id.dock_ind_carplay, R.id.dock_ind_radio, R.id.dock_ind_vehicle,
                R.id.dock_ind_nav, R.id.dock_ind_settings
        };
        for (int id : indIds) {
            View v = activity.findViewById(id);
            if (v != null) {
                v.setBackgroundColor(p.accent);
            }
        }

        // Dock BT tint updated if BT on
        ImageView bt = activity.findViewById(R.id.iv_dock_bt);
        if (bt != null && bt.getTag() instanceof Boolean && (Boolean) bt.getTag()) {
            bt.setColorFilter(p.accent);
        }

        // Accent text kickers
        int[] kickerIds = {R.id.tv_wveh_kicker, R.id.tv_diag_kicker};
        for (int id : kickerIds) {
            TextView tv = activity.findViewById(id);
            if (tv != null) {
                tv.setTextColor(p.accent);
            }
        }

        // Primary rounded pill buttons
        tintRoundedButton(activity.findViewById(R.id.btn_carplay_start), p.primary, dp(activity, 24));
        tintRoundedButton(activity.findViewById(R.id.btn_radio_play), p.accent, dp(activity, 32));
        tintRoundedButton(activity.findViewById(R.id.btn_update_check), p.primary, dp(activity, 20));
        tintRoundedButton(activity.findViewById(R.id.btn_update_download), p.accent, dp(activity, 20));
        tintRoundedButton(activity.findViewById(R.id.btn_diag_scan), p.primary, dp(activity, 18));
        tintRoundedButton(activity.findViewById(R.id.btn_diag_test_start), p.primary, dp(activity, 18));
        tintRoundedButton(activity.findViewById(R.id.btn_maint_oil_now), p.primary, dp(activity, 18));

        // Custom views
        ArcGaugeView gRpm = activity.findViewById(R.id.gauge_rpm);
        ArcGaugeView gBoost = activity.findViewById(R.id.gauge_boost);
        ArcGaugeView gOil = activity.findViewById(R.id.gauge_oil);
        if (gRpm != null) gRpm.setAccentColor(p.accent);
        if (gBoost != null) gBoost.setAccentColor(p.accent);
        if (gOil != null) gOil.setAccentColor(p.accent);

        RadioRulerView ruler = activity.findViewById(R.id.radio_ruler);
        if (ruler != null) ruler.setAccentColor(p.accent);

        // Headlight-triggered night contrast softening veil
        View nightVeil = activity.findViewById(R.id.night_dim_overlay);
        if (nightVeil != null) {
            nightVeil.setVisibility(isNightToneActive(activity, headlightsOn) ? View.VISIBLE : View.GONE);
        }
    }

    public static void tintRoundedButton(View v, int fillColor, float radiusPx) {
        if (v == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(fillColor);
        v.setBackground(gd);
    }

    private static int dp(Context ctx, int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, ctx.getResources().getDisplayMetrics()));
    }
}
