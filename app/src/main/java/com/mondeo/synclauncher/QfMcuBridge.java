package com.mondeo.synclauncher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Hardware radio bridge for Ossuret S6 (QF001 / ROCO K706, Unisoc UIS7862).
 * Talks to android.qf.mcu.IMcuManager ("mcu_service") via Binder reflection
 * and reads SystemProperties without requiring root. All calls fail safely
 * on non-QF devices.
 */
public final class QfMcuBridge {
    public static final String QF_RADIO_PKG = "com.android.fmradio.ext";
    public static final String QF_RADIO_ACTIVITY = "com.android.fmradio.FmMainActivity";

    public static final String ACTION_QF_UPDATE = "com.qf.radio.update_action";
    public static final String EXTRA_FREQ = "com.qf.radio.update_action_freq_key";
    public static final String EXTRA_BAND = "com.qf.radio.update_action_band_key";
    public static final String EXTRA_PRESET = "com.qf.radio.update_action_preset_key";
    public static final String EXTRA_SEARCHING = "com.qf.radio.update_action_searching_key";
    public static final String EXTRA_NAME = "com.qf.radio.update_action_name_key";

    public static final String CMD_SET_FREQ = "ailit.set.radio.frequency";
    public static final String CMD_NEXT = "/customize/radio/next";
    public static final String CMD_PREV = "/customize/radio/pre";
    public static final String CMD_SEEK_UP = "/customize/radio/seek_up";
    public static final String CMD_SEEK_DOWN = "/customize/radio/seek_down";
    public static final String CMD_BAND = "/customize/radio/band";
    public static final String CMD_CLOSE = "/customize/radio/close";
    public static final String CMD_SET_LAUNCHER = "com.qf.action.SET_LAUNCHER";

    private static final String MCU_SERVICE = "mcu_service";
    private static final String IFACE_MANAGER = "android.qf.mcu.IMcuManager";
    private static final String IFACE_LISTENER = "android.qf.mcu.IMcuListener";
    private static final int TX_ON_INFO = 1;
    private static final int TX_REGISTER = 2;
    private static final int TX_SEND = 29;

    private static final int CMD_HANDBRAKE = 35;
    private static final int CMD_BATTERY = 41;
    private static final int CMD_TUNER_INFO = 176;
    private static final int CMD_PRESET_LIST = 177;
    private static final int CMD_RDS_INFO = 179;
    private static final int CMD_RDS_INDICATE = 180;
    private static final int CMD_RDS_PS = 182;
    private static final int CMD_RDS_TEXT = 183;

    private static final byte CMD_SET_TUNER = (byte) 0xA0;

    public interface Listener {
        default void onTunerFlags(boolean searching, boolean stereo, boolean loc) {}
        default void onTunerPresetState(int band, int presetIdx, int freqInt, int[] presets) {}
        default void onRdsFlags(boolean af, boolean ta) {}
        default void onRdsActive(boolean active) {}
        default void onRdsPs(String ps) {}
        default void onRdsText(String rt) {}
        default void onBatteryVoltage(float volts) {}
        default void onHandbrake(boolean engaged) {}
    }

    private static QfMcuBridge instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private volatile IBinder mcuBinder = null;
    private volatile float lastBatteryVolts = Float.NaN;
    private volatile Boolean lastHandbrake = null;
    private boolean started = false;
    private long retryDelayMs = 2000L;

    private final IBinder.DeathRecipient deathRecipient = () -> {
        mcuBinder = null;
        scheduleRetry();
    };

    private final Binder listenerBinder = new Binder() {
        {
            attachInterface(null, IFACE_LISTENER);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code != TX_ON_INFO) {
                try {
                    return super.onTransact(code, data, reply, flags);
                } catch (Throwable t) {
                    return false;
                }
            }
            byte[] msg = null;
            try {
                data.enforceInterface(IFACE_LISTENER);
                msg = data.createByteArray();
            } catch (Throwable ignored) {
            }
            if (reply != null) {
                reply.writeNoException();
            }
            if (msg != null && msg.length > 0) {
                final byte[] packet = msg;
                mainHandler.post(() -> dispatchPacket(packet));
            }
            return true;
        }
    };

    public static synchronized QfMcuBridge getInstance(Context context) {
        if (instance == null) {
            instance = new QfMcuBridge(context.getApplicationContext());
        }
        return instance;
    }

    private QfMcuBridge(Context appContext) {
        this.appContext = appContext;
    }

    public float getLastBatteryVolts() {
        return lastBatteryVolts;
    }

    public Boolean getLastHandbrake() {
        return lastHandbrake;
    }

    public void addListener(Listener l) {
        if (l != null) {
            listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        if (l != null) {
            listeners.remove(l);
        }
    }

    public void start() {
        if (Float.isNaN(lastBatteryVolts)) {
            String rawV = getProp("sys.qf.update_battery_power", "");
            if (rawV != null && !rawV.trim().isEmpty()) {
                try {
                    float v = Integer.parseInt(rawV.trim()) / 10.0f;
                    if (v >= 5.0f && v <= 20.0f) {
                        lastBatteryVolts = v;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (started) {
            return;
        }
        started = true;
        registerBinder();
    }

    public static String getProp(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object res = get.invoke(null, key, def);
            return res instanceof String ? (String) res : def;
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static boolean isQfRadioInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(QF_RADIO_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    public static boolean isRadioAlive() {
        return "true".equalsIgnoreCase(getProp("sys.qf.radio.status", "false"));
    }

    private IBinder getServiceBinder() {
        IBinder b = mcuBinder;
        if (b != null && b.pingBinder()) {
            return b;
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method m = sm.getMethod("getService", String.class);
            Object res = m.invoke(null, MCU_SERVICE);
            if (res instanceof IBinder) {
                return (IBinder) res;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void registerBinder() {
        IBinder binder = getServiceBinder();
        if (binder == null) {
            scheduleRetry();
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_MANAGER);
            data.writeStrongBinder(listenerBinder);
            data.writeString(appContext.getPackageName());
            binder.transact(TX_REGISTER, data, reply, 0);
            reply.readException();
            binder.linkToDeath(deathRecipient, 0);
            mcuBinder = binder;
            retryDelayMs = 2000L;
        } catch (Throwable ignored) {
            scheduleRetry();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void scheduleRetry() {
        if (!started) {
            return;
        }
        long delay = retryDelayMs;
        retryDelayMs = Math.min(60_000L, retryDelayMs * 2L);
        mainHandler.postDelayed(this::registerBinder, delay);
    }

    private void dispatchPacket(byte[] m) {
        int cmd = m[0] & 0xFF;
        try {
            switch (cmd) {
                case CMD_HANDBRAKE:
                    if (m.length > 1) {
                        boolean hb = (m[1] & 0xFF) == 1;
                        lastHandbrake = hb;
                        for (Listener l : listeners) {
                            l.onHandbrake(hb);
                        }
                    }
                    break;
                case CMD_BATTERY:
                    if (m.length > 1) {
                        float v = (m[1] & 0xFF) / 10.0f;
                        if (v >= 5.0f && v <= 20.0f) {
                            lastBatteryVolts = v;
                            for (Listener l : listeners) {
                                l.onBatteryVoltage(v);
                            }
                        }
                    }
                    break;
                case CMD_TUNER_INFO:
                    if (m.length > 1) {
                        int b = m[1] & 0xFF;
                        boolean searching = ((b & 1) != 0) || ((b & 8) != 0);
                        boolean stereo = (b & 16) != 0;
                        boolean loc = (b & 32) != 0;
                        for (Listener l : listeners) {
                            l.onTunerFlags(searching, stereo, loc);
                        }
                    }
                    break;
                case CMD_PRESET_LIST:
                    if (m.length >= 5) {
                        int band = m[1] & 0xFF;
                        int presetIdx = m[2] & 0xFF;
                        int freq = ((m[3] & 0xFF) << 8) | (m[4] & 0xFF);
                        int[] presets = null;
                        if (m.length >= 17) {
                            presets = new int[6];
                            for (int i = 0; i < 6; i++) {
                                int off = 5 + i * 2;
                                presets[i] = ((m[off] & 0xFF) << 8) | (m[off + 1] & 0xFF);
                            }
                        }
                        for (Listener l : listeners) {
                            l.onTunerPresetState(band, presetIdx, freq, presets);
                        }
                    }
                    break;
                case CMD_RDS_INFO:
                    if (m.length > 1) {
                        int b = m[1] & 0xFF;
                        boolean af = (b & 1) != 0;
                        boolean ta = (b & 2) != 0;
                        for (Listener l : listeners) {
                            l.onRdsFlags(af, ta);
                        }
                    }
                    break;
                case CMD_RDS_INDICATE:
                    if (m.length > 1) {
                        boolean rdsActive = (m[1] & 4) != 0;
                        for (Listener l : listeners) {
                            l.onRdsActive(rdsActive);
                        }
                    }
                    break;
                case CMD_RDS_PS:
                    if (m.length >= 9) {
                        String ps = decodeRdsName(m, 1, 8);
                        if (ps != null) {
                            for (Listener l : listeners) {
                                l.onRdsPs(ps);
                            }
                        }
                    }
                    break;
                case CMD_RDS_TEXT:
                    if (m.length > 3) {
                        String rt = decodeRdsText(m, 1, m.length - 3);
                        if (rt != null) {
                            for (Listener l : listeners) {
                                l.onRdsText(rt);
                            }
                        }
                    }
                    break;
                default:
                    break;
            }
        } catch (Throwable ignored) {
        }
    }

    private static String decodeRdsName(byte[] buf, int off, int len) {
        for (int i = off; i < off + len; i++) {
            byte b = buf[i];
            if (b == ',' || b == '#') {
                return null;
            }
        }
        String raw = new String(buf, off, len, StandardCharsets.ISO_8859_1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= ' ') {
                sb.append(c);
            }
        }
        String trimmed = sb.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String decodeRdsText(byte[] buf, int off, int len) {
        if (len <= 0) {
            return null;
        }
        String raw = new String(buf, off, len, StandardCharsets.ISO_8859_1);
        StringBuilder sb = new StringBuilder();
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < ' ') c = ' ';
            if (c == ' ') {
                if (!prevSpace) {
                    sb.append(c);
                    prevSpace = true;
                }
            } else {
                sb.append(c);
                prevSpace = false;
            }
        }
        String trimmed = sb.toString().trim();
        return trimmed.length() >= 2 ? trimmed : null;
    }

    private boolean sendTunerPayload(byte[] payload) {
        IBinder binder = getServiceBinder();
        if (binder == null) {
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_MANAGER);
            data.writeByte(CMD_SET_TUNER);
            data.writeByteArray(payload);
            data.writeInt(payload.length);
            binder.transact(TX_SEND, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Tunes exact frequency (FM in 10 kHz e.g. 9480 = 94.8 MHz; AM in kHz e.g. 540). */
    public boolean sendTune(int freqInt) {
        return sendTunerPayload(new byte[]{
                0x00,
                (byte) ((freqInt >> 8) & 0xFF),
                (byte) (freqInt & 0xFF)
        });
    }

    public boolean sendSeek(boolean down) {
        return sendTunerPayload(new byte[]{down ? (byte) 0x02 : (byte) 0x01, 0x00, 0x00});
    }

    public boolean sendFine(boolean down) {
        return sendTunerPayload(new byte[]{down ? (byte) 0x04 : (byte) 0x03, 0x00, 0x00});
    }

    public boolean sendBand(int band) {
        return sendTunerPayload(new byte[]{0x06, (byte) band, 0x00});
    }

    public boolean sendAutoScan() {
        return sendTunerPayload(new byte[]{0x08, 0x00, 0x00});
    }

    public boolean sendStopScan() {
        return sendTunerPayload(new byte[]{0x0C, 0x00, 0x00});
    }

    public boolean sendNextPreset() {
        return sendTunerPayload(new byte[]{0x0E, 0x00, 0x00});
    }

    public boolean sendPrevPreset() {
        return sendTunerPayload(new byte[]{0x0F, 0x00, 0x00});
    }

    /** Queries the stock QF radio database for a saved station name or RDS PS. */
    public static String querySavedStationName(Context context, int freqInt) {
        try (Cursor c = context.getContentResolver().query(
                Uri.parse("content://" + QF_RADIO_PKG + "/station"),
                new String[]{"station_name", "program_service"},
                "frequency = ?",
                new String[]{String.valueOf(freqInt)},
                null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) {
                    return name.trim();
                }
                String ps = c.getString(1);
                if (ps != null && !ps.trim().isEmpty()) {
                    return ps.trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
