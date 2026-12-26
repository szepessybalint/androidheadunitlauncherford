package com.mondeo.synclauncher;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standalone Bluetooth Classic RFCOMM SPP ELM327 OBD2 client.
 * Zero external dependencies. Supports standard Mode 01 PIDs and
 * Ford Mondeo MK4 Mode 22 oil temperature fallback (22F45C / 221310).
 */
public final class Elm327Client {
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final long CMD_TIMEOUT_MS = 2500L;
    private static final long OIL_RETRY_INTERVAL_MS = 30_000L;
    private static final long RECONNECT_DELAY_MS = 4000L;
    private static final Pattern VOLT_PATTERN = Pattern.compile("(\\d{1,2}(?:\\.\\d{1,2})?)");

    private static final String[] OBD_NAME_KEYWORDS = {
            "obd", "elm", "v-link", "vlink", "vgate", "viecar",
            "konnwei", "carista", "ios-vlink", "icar", "foxwell", "ancel", "scan"
    };

    public interface Callback {
        void onStateChanged(boolean connected, String statusLabel);
        void onReading(Reading reading);
    }

    public static final class Reading {
        public float rpm = Float.NaN;
        public float boostBar = Float.NaN;
        public float mapKpa = Float.NaN;
        public float baroKpa = 101.3f;
        public float oilTempC = Float.NaN;
        public float coolantTempC = Float.NaN;
        public float speedKmh = Float.NaN;
        public float batteryVolts = Float.NaN;
        public float engineLoadPct = Float.NaN;
        public float intakeTempC = Float.NaN;
        public float throttlePct = Float.NaN;
        public float fuelPct = Float.NaN;
        public String protocol = "";
        public String oilPidUsed = "";
    }

    private final Context appContext;
    private final Callback callback;

    private volatile boolean running = false;
    private volatile BluetoothSocket activeSocket = null;
    private Thread workerThread = null;

    // Oil PID cascade state: 0 = 015C, 1 = 22F45C, 2 = 221310, 3 = unsupported (wait)
    private int oilPidMode = 0;
    private int oilFailCount = 0;
    private long oilRetryAtMs = 0L;

    public Elm327Client(Context context, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.callback = callback;
    }

    public static boolean hasBtConnectPermission(Context context) {
        if (Build.VERSION.SDK_INT < 31) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isLikelyObdDeviceName(String name) {
        if (name == null) {
            return false;
        }
        String low = name.toLowerCase(Locale.ROOT);
        for (String kw : OBD_NAME_KEYWORDS) {
            if (low.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        workerThread = new Thread(this::runLoop, "elm327-client");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    public synchronized void stop() {
        running = false;
        closeSocketQuietly();
        Thread t = workerThread;
        workerThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private void closeSocketQuietly() {
        BluetoothSocket s = activeSocket;
        activeSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private BluetoothDevice resolveTargetDevice() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled() || !hasBtConnectPermission(appContext)) {
            return null;
        }
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) {
                return null;
            }
            String preferredAddr = Prefs.getObdBtAddress(appContext);
            if (!preferredAddr.isEmpty()) {
                for (BluetoothDevice d : bonded) {
                    if (preferredAddr.equalsIgnoreCase(d.getAddress())) {
                        return d;
                    }
                }
            }
            for (BluetoothDevice d : bonded) {
                if (isLikelyObdDeviceName(safeDeviceName(d))) {
                    return d;
                }
            }
        } catch (SecurityException ignored) {
        }
        return null;
    }

    private static String safeDeviceName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return (n != null && !n.trim().isEmpty()) ? n.trim() : d.getAddress();
        } catch (SecurityException e) {
            return "OBD2";
        }
    }

    private void runLoop() {
        while (running) {
            BluetoothDevice device = resolveTargetDevice();
            if (device == null) {
                callback.onStateChanged(false, "Nincs párosított OBD2 adapter");
                sleepQuietly(RECONNECT_DELAY_MS);
                continue;
            }

            String devName = safeDeviceName(device);
            callback.onStateChanged(false, "Kapcsolódás: " + devName);

            BluetoothSocket socket = null;
            try {
                socket = openSocket(device);
                if (socket == null || !running) {
                    closeSocketQuietly();
                    sleepQuietly(RECONNECT_DELAY_MS);
                    continue;
                }
                activeSocket = socket;
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();

                if (!initAdapter(in, out)) {
                    callback.onStateChanged(false, "ELM327 init hiba: " + devName);
                    closeSocketQuietly();
                    sleepQuietly(RECONNECT_DELAY_MS);
                    continue;
                }

                Reading reading = new Reading();
                String proto = sendCommand(in, out, "ATDP", 1500L);
                if (proto != null) {
                    reading.protocol = cleanProtocol(proto);
                }
                oilPidMode = 0;
                oilFailCount = 0;
                oilRetryAtMs = 0L;

                callback.onStateChanged(true, "OBD2: " + devName);
                pollLoop(in, out, reading);
            } catch (IOException | SecurityException e) {
                if (running) {
                    callback.onStateChanged(false, "OBD2 megszakadt: " + devName);
                }
            } finally {
                closeSocketQuietly();
            }

            if (running) {
                sleepQuietly(RECONNECT_DELAY_MS);
            }
        }
    }

    private BluetoothSocket openSocket(BluetoothDevice device) throws IOException, SecurityException {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && adapter.isDiscovering()) {
                adapter.cancelDiscovery();
            }
        } catch (SecurityException ignored) {
        }

        // 1) Standard secure RFCOMM SPP
        BluetoothSocket sock = null;
        try {
            sock = device.createRfcommSocketToServiceRecord(SPP_UUID);
            activeSocket = sock;
            sock.connect();
            return sock;
        } catch (IOException e) {
            if (sock != null) {
                try {
                    sock.close();
                } catch (IOException ignored) {
                }
            }
        }

        if (!running) {
            return null;
        }

        // 2) Fallback: insecure RFCOMM SPP (needed by many ELM327 v1.5 clones)
        sock = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
        activeSocket = sock;
        sock.connect();
        return sock;
    }

    private boolean initAdapter(InputStream in, OutputStream out) throws IOException {
        sendCommand(in, out, "ATZ", 3000L);
        sleepQuietly(250L);
        String e0 = sendCommand(in, out, "ATE0", 1500L);
        if (e0 == null) {
            return false;
        }
        sendCommand(in, out, "ATL0", 1200L);
        sendCommand(in, out, "ATS0", 1200L);
        sendCommand(in, out, "ATH0", 1200L);
        sendCommand(in, out, "ATSP0", 1500L);
        return true;
    }

    private void pollLoop(InputStream in, OutputStream out, Reading r) throws IOException {
        int cycle = 0;
        int slowIdx = 0;
        int consecutiveFailures = 0;

        while (running) {
            boolean anyOk = false;

            // Fast high-rate PIDs
            int[] rpmBytes = queryPid(in, out, "010C", "410C", 2);
            if (rpmBytes != null) {
                r.rpm = ((rpmBytes[0] << 8) | rpmBytes[1]) / 4.0f;
                anyOk = true;
            }

            int[] mapBytes = queryPid(in, out, "010B", "410B", 1);
            if (mapBytes != null) {
                r.mapKpa = mapBytes[0];
                r.boostBar = (r.mapKpa - r.baroKpa) / 100.0f;
                anyOk = true;
            }

            int[] spdBytes = queryPid(in, out, "010D", "410D", 1);
            if (spdBytes != null) {
                r.speedKmh = spdBytes[0];
                anyOk = true;
            }

            int[] loadBytes = queryPid(in, out, "0104", "4104", 1);
            if (loadBytes != null) {
                r.engineLoadPct = (loadBytes[0] * 100.0f) / 255.0f;
                anyOk = true;
            }

            // Interleave 1 slow PID every 3rd cycle so fast needles stay fluid
            if (cycle % 3 == 0) {
                switch (slowIdx % 7) {
                    case 0: {
                        int[] clt = queryPid(in, out, "0105", "4105", 1);
                        if (clt != null) {
                            r.coolantTempC = clt[0] - 40.0f;
                            anyOk = true;
                        }
                        break;
                    }
                    case 1:
                        if (pollOilTemp(in, out, r)) {
                            anyOk = true;
                        }
                        break;
                    case 2: {
                        int[] iat = queryPid(in, out, "010F", "410F", 1);
                        if (iat != null) {
                            r.intakeTempC = iat[0] - 40.0f;
                            anyOk = true;
                        }
                        break;
                    }
                    case 3: {
                        int[] thr = queryPid(in, out, "0111", "4111", 1);
                        if (thr != null) {
                            r.throttlePct = (thr[0] * 100.0f) / 255.0f;
                            anyOk = true;
                        }
                        break;
                    }
                    case 4: {
                        int[] fuel = queryPid(in, out, "012F", "412F", 1);
                        if (fuel != null) {
                            r.fuelPct = (fuel[0] * 100.0f) / 255.0f;
                            anyOk = true;
                        }
                        break;
                    }
                    case 5: {
                        int[] baro = queryPid(in, out, "0133", "4133", 1);
                        if (baro != null && baro[0] >= 75 && baro[0] <= 115) {
                            r.baroKpa = baro[0];
                            anyOk = true;
                        }
                        break;
                    }
                    case 6: {
                        String resp = sendCommand(in, out, "ATRV", 1500L);
                        if (resp != null) {
                            float v = parseVoltage(resp);
                            if (!Float.isNaN(v)) {
                                r.batteryVolts = v;
                                anyOk = true;
                            }
                        }
                        break;
                    }
                }
                slowIdx++;
            }

            if (anyOk) {
                consecutiveFailures = 0;
                callback.onReading(copyReading(r));
            } else {
                consecutiveFailures++;
                if (consecutiveFailures >= 8) {
                    throw new IOException("No valid OBD2 replies");
                }
            }

            cycle++;
            sleepQuietly(40L);
        }
    }

    private boolean pollOilTemp(InputStream in, OutputStream out, Reading r) throws IOException {
        long now = SystemClock.elapsedRealtime();
        if (oilPidMode == 3) {
            if (now < oilRetryAtMs) {
                return false;
            }
            oilPidMode = 0;
            oilFailCount = 0;
        }

        if (oilPidMode == 0) {
            int[] b = queryPid(in, out, "015C", "415C", 1);
            if (b != null) {
                float c = b[0] - 40.0f;
                if (c >= -30f && c <= 180f) {
                    r.oilTempC = c;
                    r.oilPidUsed = "015C";
                    oilFailCount = 0;
                    return true;
                }
            }
            advanceOilFallback();
            return false;
        }

        if (oilPidMode == 1) {
            int[] b = queryPid(in, out, "22F45C", "62F45C", 1);
            if (b != null) {
                float c = b[0] - 40.0f;
                if (c >= -30f && c <= 180f) {
                    r.oilTempC = c;
                    r.oilPidUsed = "22F45C";
                    oilFailCount = 0;
                    return true;
                }
            }
            advanceOilFallback();
            return false;
        }

        // Ford Mode 22 221310 (common Duratorq/EcoBoost EOT PID)
        String raw = sendCommand(in, out, "221310", CMD_TIMEOUT_MS);
        if (raw != null) {
            String hex = stripResponse(raw);
            int idx = hex.indexOf("621310");
            if (idx >= 0) {
                String data = hex.substring(idx + 6);
                if (data.length() >= 4) {
                    try {
                        int val = Integer.parseInt(data.substring(0, 4), 16);
                        if (val > 32767) val -= 65536;
                        float c = val * 0.01f;
                        if (c >= -30f && c <= 170f) {
                            r.oilTempC = c;
                            r.oilPidUsed = "221310";
                            oilFailCount = 0;
                            return true;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                } else if (data.length() >= 2) {
                    try {
                        int a = Integer.parseInt(data.substring(0, 2), 16);
                        float c = a - 40.0f;
                        if (c >= -30f && c <= 180f) {
                            r.oilTempC = c;
                            r.oilPidUsed = "221310";
                            oilFailCount = 0;
                            return true;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        advanceOilFallback();
        return false;
    }

    private void advanceOilFallback() {
        oilFailCount++;
        if (oilFailCount >= 2) {
            oilFailCount = 0;
            oilPidMode++;
            if (oilPidMode >= 3) {
                oilPidMode = 3;
                oilRetryAtMs = SystemClock.elapsedRealtime() + OIL_RETRY_INTERVAL_MS;
            }
        }
    }

    private int[] queryPid(InputStream in, OutputStream out, String cmd, String prefix, int byteCount) throws IOException {
        String raw = sendCommand(in, out, cmd, CMD_TIMEOUT_MS);
        if (raw == null) {
            return null;
        }
        return parseHexBytes(raw, prefix, byteCount);
    }

    private String sendCommand(InputStream in, OutputStream out, String cmd, long timeoutMs) throws IOException {
        if (!running) {
            return null;
        }
        // Drain any stale bytes
        while (in.available() > 0) {
            if (in.read() < 0) break;
        }
        byte[] payload = (cmd + "\r").getBytes(StandardCharsets.US_ASCII);
        out.write(payload);
        out.flush();

        StringBuilder sb = new StringBuilder();
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        byte[] buf = new byte[128];

        while (running && SystemClock.elapsedRealtime() < deadline) {
            int avail = in.available();
            if (avail > 0) {
                int n = in.read(buf, 0, Math.min(avail, buf.length));
                if (n < 0) {
                    throw new IOException("ELM327 stream EOF");
                }
                for (int i = 0; i < n; i++) {
                    char c = (char) (buf[i] & 0x7F);
                    if (c == '>') {
                        return sb.toString();
                    }
                    sb.append(c);
                }
            } else {
                sleepQuietly(15L);
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static String stripResponse(String raw) {
        String up = raw.toUpperCase(Locale.ROOT)
                .replace("SEARCHING...", "")
                .replace("SEARCHING", "")
                .replace("NO DATA", "")
                .replace("STOPPED", "")
                .replace("UNABLE TO CONNECT", "")
                .replace("BUS INIT: ...ERROR", "");
        StringBuilder hex = new StringBuilder(up.length());
        for (int i = 0; i < up.length(); i++) {
            char c = up.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F')) {
                hex.append(c);
            }
        }
        return hex.toString();
    }

    private static int[] parseHexBytes(String raw, String prefix, int count) {
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.contains("NO DATA") || upper.contains("UNABLE TO CONNECT") || upper.contains("ERROR")) {
            return null;
        }
        String hex = stripResponse(upper);
        int idx = hex.indexOf(prefix.toUpperCase(Locale.ROOT));
        if (idx < 0) {
            return null;
        }
        int dataStart = idx + prefix.length();
        if (hex.length() < dataStart + count * 2) {
            return null;
        }
        int[] out = new int[count];
        try {
            for (int i = 0; i < count; i++) {
                out[i] = Integer.parseInt(hex.substring(dataStart + i * 2, dataStart + i * 2 + 2), 16);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static float parseVoltage(String raw) {
        Matcher m = VOLT_PATTERN.matcher(raw);
        if (m.find()) {
            try {
                float v = Float.parseFloat(m.group(1));
                if (v >= 5.0f && v <= 20.0f) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Float.NaN;
    }

    private static String cleanProtocol(String raw) {
        String cleaned = raw.replace("AUTO,", "").replace("\r", " ").replace("\n", " ").trim();
        return cleaned.length() > 24 ? cleaned.substring(0, 24) : cleaned;
    }

    private static Reading copyReading(Reading s) {
        Reading c = new Reading();
        c.rpm = s.rpm;
        c.boostBar = s.boostBar;
        c.mapKpa = s.mapKpa;
        c.baroKpa = s.baroKpa;
        c.oilTempC = s.oilTempC;
        c.coolantTempC = s.coolantTempC;
        c.speedKmh = s.speedKmh;
        c.batteryVolts = s.batteryVolts;
        c.engineLoadPct = s.engineLoadPct;
        c.intakeTempC = s.intakeTempC;
        c.throttlePct = s.throttlePct;
        c.fuelPct = s.fuelPct;
        c.protocol = s.protocol;
        c.oilPidUsed = s.oilPidUsed;
        return c;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
