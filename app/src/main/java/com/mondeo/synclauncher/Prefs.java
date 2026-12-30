package com.mondeo.synclauncher;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {
    public static final String PREF_NAME = "mondeo_sync_prefs";
    public static final String DEFAULT_UPDATE_URL = "szepessybalint/androidheadunitlauncherford";

    public static final String ASPECT_AUTO = "auto";
    public static final String SCALE_SMALL = "small";
    public static final String SCALE_NORMAL = "normal";
    public static final String SCALE_LARGE = "large";

    private static final String KEY_SHOW_SPLASH = "show_splash";
    private static final String KEY_FULLSCREEN = "fullscreen";
    private static final String KEY_ASPECT_MODE = "aspect_mode";
    private static final String KEY_UI_SCALE = "ui_scale";
    private static final String KEY_EDGE_PADDING_DP = "edge_padding_dp";

    private static final String KEY_RADIO_BAND = "radio_band";
    private static final String KEY_RADIO_FREQ_FM = "radio_freq_fm";
    private static final String KEY_RADIO_FREQ_AM = "radio_freq_am";
    private static final String KEY_RADIO_FAV = "radio_fav";

    private static final String KEY_UPDATE_URL = "update_url";

    public static final String VEH_SOURCE_OBD = "obd";
    public static final String VEH_SOURCE_DEMO = "demo";
    public static final String OIL_MODE_AUTO = "auto";
    public static final String OIL_MODE_SENSOR_ONLY = "sensor";

    private static final String KEY_VEH_SOURCE = "veh_source";
    private static final String KEY_OBD_BT_ADDR = "obd_bt_addr";
    private static final String KEY_OBD_BT_NAME = "obd_bt_name";
    private static final String KEY_OBD_CHANNEL = "obd_bt_channel";
    private static final String KEY_OBD_MAC_LOCKED = "obd_mac_locked";
    private static final String KEY_OIL_MODE = "oil_mode";
    private static final String KEY_CUSTOM_OIL_PID = "custom_oil_pid";

    // v3.0 Theme & Appearance (#19)
    public static final String THEME_BLUE = "blue";
    public static final String THEME_CYAN = "cyan";
    public static final String THEME_RED = "red";
    private static final String KEY_ACCENT_THEME = "accent_theme";
    private static final String KEY_HEADLIGHT_NIGHT_TONE = "headlight_night_tone";

    // v3.0 Alerts & Turbo Timer (#2, #14)
    private static final String KEY_SMART_ALERTS = "smart_alerts_enabled";
    private static final String KEY_LAST_MAINT_ALERT_DAY = "last_maint_alert_day";

    // v3.2 / v3.3 In-CarPlay Performance HUD Overlay
    public static final String CP_HUD_PILL = "pill";
    public static final String CP_HUD_SPLIT = "split";
    public static final String CP_HUD_FULL = "full";
    public static final String CP_THEME_AUTO = "auto";
    public static final String CP_THEME_DARK = "dark";
    public static final String CP_THEME_LIGHT = "light";
    private static final String KEY_CARPLAY_HUD_ENABLED = "carplay_hud_enabled";
    private static final String KEY_CARPLAY_HUD_MODE = "carplay_hud_mode";
    private static final String KEY_CARPLAY_PILL_Y = "carplay_pill_y";
    private static final String KEY_CARPLAY_HUD_THEME = "carplay_hud_theme";
    private static final String KEY_CARPLAY_HOME_X = "carplay_home_x";
    private static final String KEY_CARPLAY_HOME_Y = "carplay_home_y";
    private static final String KEY_CARPLAY_DATA_X = "carplay_data_x";
    private static final String KEY_CARPLAY_DATA_Y = "carplay_data_y";

    // v3.0 Winter Cranking Battery Health (#15)
    private static final String KEY_LAST_CRANK_MIN_VOLTS = "last_crank_min_volts";
    private static final String KEY_LAST_CRANK_TIME_MS = "last_crank_time_ms";

    // v3.0 Maintenance & Inspection Tracker (#7)
    private static final String KEY_EXAM_EXPIRY_DATE = "maint_exam_expiry_date";
    private static final String KEY_OIL_CHANGE_DATE = "maint_oil_change_date";
    private static final String KEY_OIL_CHANGE_KM = "maint_oil_change_km";
    private static final String KEY_OIL_INTERVAL_KM = "maint_oil_interval_km";
    private static final String KEY_CURRENT_ODO_KM = "maint_current_odo_km";

    private Prefs() {
    }

    public static SharedPreferences get(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static String getSlotComponent(Context context, String slotKey) {
        return get(context).getString("slot_" + slotKey, null);
    }

    public static void setSlotComponent(Context context, String slotKey, String flattened) {
        SharedPreferences.Editor ed = get(context).edit();
        if (flattened == null || flattened.isEmpty()) {
            ed.remove("slot_" + slotKey);
        } else {
            ed.putString("slot_" + slotKey, flattened);
        }
        ed.apply();
    }

    public static boolean isShowSplash(Context context) {
        return get(context).getBoolean(KEY_SHOW_SPLASH, true);
    }

    public static void setShowSplash(Context context, boolean show) {
        get(context).edit().putBoolean(KEY_SHOW_SPLASH, show).apply();
    }

    public static boolean isFullscreen(Context context) {
        return get(context).getBoolean(KEY_FULLSCREEN, true);
    }

    public static void setFullscreen(Context context, boolean fs) {
        get(context).edit().putBoolean(KEY_FULLSCREEN, fs).apply();
    }

    public static String getAspectMode(Context context) {
        return get(context).getString(KEY_ASPECT_MODE, ASPECT_AUTO);
    }

    public static void setAspectMode(Context context, String mode) {
        get(context).edit().putString(KEY_ASPECT_MODE, mode).apply();
    }

    public static String getUiScale(Context context) {
        return get(context).getString(KEY_UI_SCALE, SCALE_NORMAL);
    }

    public static void setUiScale(Context context, String scale) {
        get(context).edit().putString(KEY_UI_SCALE, scale).apply();
    }

    public static float getUiScaleFactor(Context context) {
        String s = getUiScale(context);
        if (SCALE_SMALL.equals(s)) return 0.85f;
        if (SCALE_LARGE.equals(s)) return 1.15f;
        return 1.0f;
    }

    public static int getEdgePaddingDp(Context context) {
        int v = get(context).getInt(KEY_EDGE_PADDING_DP, 0);
        if (v < 0) return 0;
        if (v > 48) return 48;
        return v;
    }

    public static void setEdgePaddingDp(Context context, int dp) {
        int clamped = Math.max(0, Math.min(48, dp));
        get(context).edit().putInt(KEY_EDGE_PADDING_DP, clamped).apply();
    }

    public static String getRadioBand(Context context) {
        return get(context).getString(KEY_RADIO_BAND, "FM");
    }

    public static void setRadioBand(Context context, String band) {
        get(context).edit().putString(KEY_RADIO_BAND, band).apply();
    }

    public static float getRadioFreqFm(Context context) {
        return get(context).getFloat(KEY_RADIO_FREQ_FM, 94.8f);
    }

    public static void setRadioFreqFm(Context context, float freq) {
        get(context).edit().putFloat(KEY_RADIO_FREQ_FM, freq).apply();
    }

    public static int getRadioFreqAm(Context context) {
        return get(context).getInt(KEY_RADIO_FREQ_AM, 540);
    }

    public static void setRadioFreqAm(Context context, int freq) {
        get(context).edit().putInt(KEY_RADIO_FREQ_AM, freq).apply();
    }

    public static boolean isRadioFav(Context context) {
        return get(context).getBoolean(KEY_RADIO_FAV, true);
    }

    public static void setRadioFav(Context context, boolean fav) {
        get(context).edit().putBoolean(KEY_RADIO_FAV, fav).apply();
    }

    private static final float[] DEFAULT_PRESET_FREQS = {94.8f, 105.3f, 89.5f, 96.4f, 100.3f, 103.3f};
    private static final String[] DEFAULT_PRESET_NAMES = {"Petőfi", "Bartók", "", "", "", ""};

    public static float getPresetFreq(Context context, int index) {
        float def = (index >= 0 && index < DEFAULT_PRESET_FREQS.length) ? DEFAULT_PRESET_FREQS[index] : 94.8f;
        return get(context).getFloat("radio_p" + (index + 1) + "_freq", def);
    }

    public static String getPresetName(Context context, int index) {
        String def = (index >= 0 && index < DEFAULT_PRESET_NAMES.length) ? DEFAULT_PRESET_NAMES[index] : "";
        return get(context).getString("radio_p" + (index + 1) + "_name", def);
    }

    public static void setPreset(Context context, int index, float freq, String name) {
        get(context).edit()
                .putFloat("radio_p" + (index + 1) + "_freq", freq)
                .putString("radio_p" + (index + 1) + "_name", name != null ? name : "")
                .apply();
    }

    public static String getUpdateUrl(Context context) {
        String val = get(context).getString(KEY_UPDATE_URL, DEFAULT_UPDATE_URL);
        return (val == null || val.trim().isEmpty()) ? DEFAULT_UPDATE_URL : val.trim();
    }

    public static void setUpdateUrl(Context context, String url) {
        String cleaned = url != null ? url.trim() : "";
        get(context).edit().putString(KEY_UPDATE_URL, cleaned.isEmpty() ? DEFAULT_UPDATE_URL : cleaned).apply();
    }

    public static String getVehicleSource(Context context) {
        String s = get(context).getString(KEY_VEH_SOURCE, VEH_SOURCE_OBD);
        if (VEH_SOURCE_DEMO.equals(s)) {
            return VEH_SOURCE_DEMO;
        }
        // Migrate legacy "auto", "torque", "elm" values to fast direct "obd"
        return VEH_SOURCE_OBD;
    }

    public static void setVehicleSource(Context context, String source) {
        String val = VEH_SOURCE_DEMO.equals(source) ? VEH_SOURCE_DEMO : VEH_SOURCE_OBD;
        get(context).edit().putString(KEY_VEH_SOURCE, val).apply();
    }

    public static String getOilMode(Context context) {
        String m = get(context).getString(KEY_OIL_MODE, OIL_MODE_AUTO);
        return OIL_MODE_SENSOR_ONLY.equals(m) ? OIL_MODE_SENSOR_ONLY : OIL_MODE_AUTO;
    }

    public static void setOilMode(Context context, String mode) {
        String val = OIL_MODE_SENSOR_ONLY.equals(mode) ? OIL_MODE_SENSOR_ONLY : OIL_MODE_AUTO;
        get(context).edit().putString(KEY_OIL_MODE, val).apply();
    }

    public static String getCustomOilPid(Context context) {
        return get(context).getString(KEY_CUSTOM_OIL_PID, "").trim().toUpperCase();
    }

    public static void setCustomOilPid(Context context, String pid) {
        String cleaned = pid == null ? "" : pid.replaceAll("[^0-9A-Fa-f]", "").toUpperCase();
        get(context).edit().putString(KEY_CUSTOM_OIL_PID, cleaned).apply();
    }

    public static String getObdBtAddress(Context context) {
        return get(context).getString(KEY_OBD_BT_ADDR, "");
    }

    public static void setObdBtAddress(Context context, String address) {
        String prev = getObdBtAddress(context);
        String next = address != null ? address.trim() : "";
        SharedPreferences.Editor ed = get(context).edit().putString(KEY_OBD_BT_ADDR, next);
        if (!prev.equalsIgnoreCase(next)) {
            ed.putInt(KEY_OBD_CHANNEL, -1);
        }
        ed.apply();
    }

    public static String getObdBtName(Context context) {
        return get(context).getString(KEY_OBD_BT_NAME, "");
    }

    public static void setObdBtName(Context context, String name) {
        get(context).edit().putString(KEY_OBD_BT_NAME, name != null ? name.trim() : "").apply();
    }

    public static int getObdTransportChannel(Context context) {
        return get(context).getInt(KEY_OBD_CHANNEL, -1);
    }

    public static void setObdTransportChannel(Context context, int channel) {
        get(context).edit().putInt(KEY_OBD_CHANNEL, channel).apply();
    }

    public static boolean isObdMacLocked(Context context) {
        return get(context).getBoolean(KEY_OBD_MAC_LOCKED, false);
    }

    public static void setObdMacLocked(Context context, boolean locked) {
        get(context).edit().putBoolean(KEY_OBD_MAC_LOCKED, locked).apply();
    }

    /* ===== v3.0 Theme & Appearance ===== */
    public static String getAccentTheme(Context context) {
        String val = get(context).getString(KEY_ACCENT_THEME, THEME_BLUE);
        if (THEME_CYAN.equals(val) || THEME_RED.equals(val)) {
            return val;
        }
        return THEME_BLUE;
    }

    public static void setAccentTheme(Context context, String theme) {
        String clean = THEME_CYAN.equals(theme) || THEME_RED.equals(theme) ? theme : THEME_BLUE;
        get(context).edit().putString(KEY_ACCENT_THEME, clean).apply();
    }

    public static boolean isHeadlightNightTone(Context context) {
        return get(context).getBoolean(KEY_HEADLIGHT_NIGHT_TONE, true);
    }

    public static void setHeadlightNightTone(Context context, boolean enabled) {
        get(context).edit().putBoolean(KEY_HEADLIGHT_NIGHT_TONE, enabled).apply();
    }

    /* ===== v3.0 Smart Alerts ===== */
    public static boolean isSmartAlertsEnabled(Context context) {
        return get(context).getBoolean(KEY_SMART_ALERTS, true);
    }

    public static void setSmartAlertsEnabled(Context context, boolean enabled) {
        get(context).edit().putBoolean(KEY_SMART_ALERTS, enabled).apply();
    }

    public static long getLastMaintAlertDay(Context context) {
        return get(context).getLong(KEY_LAST_MAINT_ALERT_DAY, -1L);
    }

    public static void setLastMaintAlertDay(Context context, long epochDay) {
        get(context).edit().putLong(KEY_LAST_MAINT_ALERT_DAY, epochDay).apply();
    }

    /* ===== v3.0 Winter Cranking Battery Health ===== */
    public static float getLastCrankMinVolts(Context context) {
        return get(context).getFloat(KEY_LAST_CRANK_MIN_VOLTS, Float.NaN);
    }

    public static long getLastCrankTimeMs(Context context) {
        return get(context).getLong(KEY_LAST_CRANK_TIME_MS, 0L);
    }

    public static void setLastCrankMinVolts(Context context, float volts, long timestampMs) {
        get(context).edit()
                .putFloat(KEY_LAST_CRANK_MIN_VOLTS, volts)
                .putLong(KEY_LAST_CRANK_TIME_MS, timestampMs)
                .apply();
    }

    /* ===== v3.0 Maintenance & Inspection Tracker ===== */
    public static String getExamExpiryDate(Context context) {
        return get(context).getString(KEY_EXAM_EXPIRY_DATE, "");
    }

    public static void setExamExpiryDate(Context context, String yyyyMmDd) {
        get(context).edit().putString(KEY_EXAM_EXPIRY_DATE, yyyyMmDd != null ? yyyyMmDd.trim() : "").apply();
    }

    public static String getOilChangeDate(Context context) {
        return get(context).getString(KEY_OIL_CHANGE_DATE, "");
    }

    public static void setOilChangeDate(Context context, String yyyyMmDd) {
        get(context).edit().putString(KEY_OIL_CHANGE_DATE, yyyyMmDd != null ? yyyyMmDd.trim() : "").apply();
    }

    public static int getOilChangeKm(Context context) {
        return get(context).getInt(KEY_OIL_CHANGE_KM, 0);
    }

    public static void setOilChangeKm(Context context, int km) {
        get(context).edit().putInt(KEY_OIL_CHANGE_KM, Math.max(0, km)).apply();
    }

    public static int getOilIntervalKm(Context context) {
        int v = get(context).getInt(KEY_OIL_INTERVAL_KM, 10000);
        return Math.max(1000, Math.min(50000, v));
    }

    public static void setOilIntervalKm(Context context, int km) {
        get(context).edit().putInt(KEY_OIL_INTERVAL_KM, Math.max(1000, Math.min(50000, km))).apply();
    }

    public static float getCurrentOdometerKm(Context context) {
        return get(context).getFloat(KEY_CURRENT_ODO_KM, 0f);
    }

    public static void setCurrentOdometerKm(Context context, float km) {
        get(context).edit().putFloat(KEY_CURRENT_ODO_KM, Math.max(0f, km)).apply();
    }

    /* ===== v3.2 In-CarPlay Performance HUD ===== */
    public static boolean isCarplayHudEnabled(Context context) {
        return get(context).getBoolean(KEY_CARPLAY_HUD_ENABLED, true);
    }

    public static void setCarplayHudEnabled(Context context, boolean enabled) {
        get(context).edit().putBoolean(KEY_CARPLAY_HUD_ENABLED, enabled).apply();
    }

    public static String getCarplayHudMode(Context context) {
        String val = get(context).getString(KEY_CARPLAY_HUD_MODE, CP_HUD_PILL);
        return CP_HUD_SPLIT.equals(val) ? CP_HUD_SPLIT : CP_HUD_PILL;
    }

    public static void setCarplayHudMode(Context context, String mode) {
        String clean = CP_HUD_SPLIT.equals(mode) ? CP_HUD_SPLIT : CP_HUD_PILL;
        get(context).edit().putString(KEY_CARPLAY_HUD_MODE, clean).apply();
    }

    public static int getCarplayPillY(Context context) {
        return get(context).getInt(KEY_CARPLAY_PILL_Y, -1);
    }

    public static void setCarplayPillY(Context context, int yPx) {
        get(context).edit().putInt(KEY_CARPLAY_PILL_Y, Math.max(0, yPx)).apply();
    }

    public static String getCarplayHudTheme(Context context) {
        String val = get(context).getString(KEY_CARPLAY_HUD_THEME, CP_THEME_AUTO);
        if (CP_THEME_DARK.equals(val) || CP_THEME_LIGHT.equals(val)) {
            return val;
        }
        return CP_THEME_AUTO;
    }

    public static void setCarplayHudTheme(Context context, String theme) {
        String clean = (CP_THEME_DARK.equals(theme) || CP_THEME_LIGHT.equals(theme)) ? theme : CP_THEME_AUTO;
        get(context).edit().putString(KEY_CARPLAY_HUD_THEME, clean).apply();
    }

    public static int getCarplayHomeX(Context context) {
        return get(context).getInt(KEY_CARPLAY_HOME_X, -1);
    }

    public static int getCarplayHomeY(Context context) {
        return get(context).getInt(KEY_CARPLAY_HOME_Y, -1);
    }

    public static void setCarplayHomePos(Context context, int xPx, int yPx) {
        get(context).edit()
                .putInt(KEY_CARPLAY_HOME_X, Math.max(0, xPx))
                .putInt(KEY_CARPLAY_HOME_Y, Math.max(0, yPx))
                .apply();
    }

    public static int getCarplayDataX(Context context) {
        return get(context).getInt(KEY_CARPLAY_DATA_X, -1);
    }

    public static int getCarplayDataY(Context context) {
        return get(context).getInt(KEY_CARPLAY_DATA_Y, -1);
    }

    public static void setCarplayDataPos(Context context, int xPx, int yPx) {
        get(context).edit()
                .putInt(KEY_CARPLAY_DATA_X, Math.max(0, xPx))
                .putInt(KEY_CARPLAY_DATA_Y, Math.max(0, yPx))
                .apply();
    }

    public static void resetCarplaySlotPositions(Context context) {
        get(context).edit()
                .remove(KEY_CARPLAY_HOME_X)
                .remove(KEY_CARPLAY_HOME_Y)
                .remove(KEY_CARPLAY_DATA_X)
                .remove(KEY_CARPLAY_DATA_Y)
                .apply();
    }
}
