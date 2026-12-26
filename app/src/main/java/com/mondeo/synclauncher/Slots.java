package com.mondeo.synclauncher;

public final class Slots {
    public static final String CARPLAY = "carplay";
    public static final String RADIO = "radio";
    public static final String DSP = "dsp";
    public static final String TORQUE = "torque";
    public static final String NAV = "nav";
    public static final String PHONE = "phone";

    public static final class SlotDef {
        public final String key;
        public final int titleRes;
        public final String[] packages;
        public final String[] keywords;
        public final String[] wholeWords;

        public SlotDef(String key, int titleRes, String[] packages, String[] keywords, String[] wholeWords) {
            this.key = key;
            this.titleRes = titleRes;
            this.packages = packages;
            this.keywords = keywords;
            this.wholeWords = wholeWords;
        }
    }

    public static final SlotDef[] ALL = new SlotDef[]{
            new SlotDef(
                    CARPLAY,
                    R.string.tile_carplay_title,
                    new String[]{
                            "com.zjinnova.zlink",
                            "com.syu.carlink",
                            "com.autokit.autokit",
                            "cn.manstep.phonemirrorBox"
                    },
                    new String[]{"zlink", "carplay", "carlink", "autokit", "android auto"},
                    new String[]{}
            ),
            new SlotDef(
                    DSP,
                    R.string.tile_dsp_title,
                    new String[]{
                            "com.syu.eq",
                            "com.syu.dsp",
                            "com.ts.dsp"
                    },
                    new String[]{"dsp", "equalizer", "hangszin", "hangbeall", "sound"},
                    new String[]{"eq"}
            ),
            new SlotDef(
                    TORQUE,
                    R.string.tile_torque_title,
                    new String[]{
                            "org.prowl.torque",
                            "org.prowl.torquefree"
                    },
                    new String[]{"torque", "car scanner", "obd"},
                    new String[]{}
            ),
            new SlotDef(
                    NAV,
                    R.string.tile_nav_title,
                    new String[]{
                            "com.google.android.apps.maps",
                            "com.waze"
                    },
                    new String[]{"maps", "terkep", "waze", "navi"},
                    new String[]{}
            ),
            new SlotDef(
                    RADIO,
                    R.string.tile_radio_title,
                    new String[]{
                            "com.syu.radio",
                            "com.android.fmradio",
                            "com.microntek.radio",
                            "com.spreadtrum.fmradio",
                            "com.ts.radio"
                    },
                    new String[]{"radio", "fm"},
                    new String[]{}
            ),
            new SlotDef(
                    PHONE,
                    R.string.tile_phone_title,
                    new String[]{
                            "com.syu.bt",
                            "com.android.dialer"
                    },
                    new String[]{"bluetooth", "telefon", "phone"},
                    new String[]{"bt"}
            )
    };

    private Slots() {
    }

    public static SlotDef byKey(String key) {
        for (SlotDef def : ALL) {
            if (def.key.equals(key)) {
                return def;
            }
        }
        return null;
    }
}
