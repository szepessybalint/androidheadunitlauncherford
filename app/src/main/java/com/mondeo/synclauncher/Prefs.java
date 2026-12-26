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

    public static final String VEH_SOURCE_AUTO = "auto";
    public static final String VEH_SOURCE_TORQUE = "torque";
    public static final String VEH_SOURCE_ELM = "elm";
    public static final String VEH_SOURCE_DEMO = "demo";
    private static final String KEY_VEH_SOURCE = "veh_source";
    private static final String KEY_OBD_BT_ADDR = "obd_bt_addr";
    private static final String KEY_OBD_BT_NAME = "obd_bt_name";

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
        return get(context).getString(KEY_VEH_SOURCE, VEH_SOURCE_AUTO);
    }

    public static void setVehicleSource(Context context, String source) {
        get(context).edit().putString(KEY_VEH_SOURCE, source != null ? source : VEH_SOURCE_AUTO).apply();
    }

    public static String getObdBtAddress(Context context) {
        return get(context).getString(KEY_OBD_BT_ADDR, "");
    }

    public static void setObdBtAddress(Context context, String address) {
        get(context).edit().putString(KEY_OBD_BT_ADDR, address != null ? address.trim() : "").apply();
    }

    public static String getObdBtName(Context context) {
        return get(context).getString(KEY_OBD_BT_NAME, "");
    }

    public static void setObdBtName(Context context, String name) {
        get(context).edit().putString(KEY_OBD_BT_NAME, name != null ? name.trim() : "").apply();
    }
}
