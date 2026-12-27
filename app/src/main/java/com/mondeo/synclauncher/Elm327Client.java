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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-speed direct Bluetooth Classic RFCOMM SPP ELM327 / YMOBD B02-V client
 * tuned for Ford Mondeo MK4 (ISO 15765-4 CAN 11/500, PCM 7E0 -> 7E8).
 *
 * Key optimizations:
 *   - Blocking stream read with watchdog (0 ms polling jitter, 0 ms loop sleep)
 *   - Fast CAN protocol lock (ATSP6) + PCM addressing (ATSH7E0 / ATCRA7E8)
 *   - Auto-calibrated ATAT2 + lowest stable ATST + single-frame "1" count suffix
 *   - Single-CAN-frame multi-PID TLV batching (010C0B and 010D04<pedal>)
 *   - Deep Ford Mode 22 Oil Temp / CHT scanner (2203F3, 221310, 221313, 22F45C,
 *     015C, 220050, 221154, 220334, 22051D + custom PID)
 *   - First-order dynamic thermal oil model fallback for TDCi ECUs without EOT sensor
 *   - Persistent background keepalive (1.2 s) for instant resume when reopening screen
 */
public final class Elm327Client {
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final long RECONNECT_DELAY_MS = 3000L;
    private static final long KEEPALIVE_INTERVAL_MS = 1200L;
    private static final Pattern VOLT_PATTERN = Pattern.compile("(\\d{1,2}(?:\\.\\d{1,2})?)");

    private static final String[] OBD_NAME_KEYWORDS = {
            "ymobd", "ymiot", "b02", "obd", "elm", "v-link", "vlink", "vgate",
            "viecar", "konnwei", "carista", "ios-vlink", "icar", "foxwell", "ancel", "scan"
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
        public String adapterName = "";
        public String oilSourceLabel = "";
        public boolean hasPhysicalOilSensor = false;
        public float sampleHz = 0f;
        public float avgRttMs = 0f;
    }

    private static final class OilProbeCandidate {
        final String cmd;
        final String prefix;
        final String label;
        final boolean isMode22;
        final boolean checkPlausibility;
        final int decoderKind; // 0=1B (A-40), 1=2B/100-40 or 1B, 2=signed16/64 (CHT)

        OilProbeCandidate(String cmd, String prefix, String label, boolean isMode22,
                          boolean checkPlausibility, int decoderKind) {
            this.cmd = cmd;
            this.prefix = prefix;
            this.label = label;
            this.isMode22 = isMode22;
            this.checkPlausibility = checkPlausibility;
            this.decoderKind = decoderKind;
        }
    }

    private static final OilProbeCandidate[] OIL_CANDIDATES = {
            new OilProbeCandidate("2203F3", "6203F3", "OBD (2203F3)", true, false, 0),
            new OilProbeCandidate("221310", "621310", "OBD (221310)", true, false, 1),
            new OilProbeCandidate("221313", "621313", "OBD (221313)", true, false, 0),
            new OilProbeCandidate("22F45C", "62F45C", "OBD (22F45C)", true, false, 0),
            new OilProbeCandidate("015C",   "415C",   "OBD (015C)",   false, false, 0),
            new OilProbeCandidate("220050", "620050", "OBD (220050)", true, true, 0),
            new OilProbeCandidate("221154", "621154", "OBD (221154)", true, true, 0),
            new OilProbeCandidate("220334", "620334", "CHT szenzor",  true, false, 2),
            new OilProbeCandidate("22051D", "62051D", "CHT szenzor",  true, false, 0)
    };

    private final Context appContext;
    private final Callback callback;
    private final Object keepaliveLock = new Object();

    private volatile boolean running = false;
    private volatile boolean highSpeedMode = true;
    private volatile boolean rescanOilRequested = false;
    private volatile BluetoothSocket activeSocket = null;
    private volatile long readDeadlineMs = Long.MAX_VALUE;
    private Thread workerThread = null;
    private ScheduledExecutorService watchdogExec = null;

    // Auto-probed capabilities
    private volatile String adapterName = "";
    private volatile String adapterFirmware = "";
    private volatile String protocolName = "";
    private volatile String fastTimeoutHex = "19";
    private volatile boolean useDirectHeader7E0 = false;
    private volatile boolean useRxFilter7E8 = false;
    private volatile boolean useFrameCount1 = false;
    private volatile boolean batchRpmMap = false;
    private volatile boolean batchSpdLoadThr = false;
    private volatile String pedalPid = "11"; // "5A", "11", or "49"
    private volatile boolean hasAtat2 = false;

    // Discovered oil sensor
    private volatile OilProbeCandidate activeOilSensor = null;
    private volatile String customOilPidActive = "";
    private volatile String lastPidDiagLog = "Még nincs futtatva szkennelés.";

    // Thermal oil model state (used only when no physical sensor & OIL_MODE_AUTO)
    private float modelOilC = Float.NaN;
    private long modelLastMs = 0L;

    // Rolling throughput metrics
    private volatile float currentHz = 0f;
    private volatile float currentRttMs = 0f;
    private long hzWindowStartMs = 0L;
    private int hzSampleCount = 0;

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

    public void setHighSpeedMode(boolean highSpeed) {
        this.highSpeedMode = highSpeed;
        if (highSpeed) {
            synchronized (keepaliveLock) {
                keepaliveLock.notifyAll();
            }
        }
    }

    public void requestRescanOil() {
        this.rescanOilRequested = true;
        synchronized (keepaliveLock) {
            keepaliveLock.notifyAll();
        }
    }

    public String getDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Adapter: ").append(adapterName.isEmpty() ? "—" : adapterName).append('\n');
        sb.append("Firmware (ATI): ").append(adapterFirmware.isEmpty() ? "—" : adapterFirmware).append('\n');
        sb.append("Protokoll: ").append(protocolName.isEmpty() ? "—" : protocolName).append('\n');
        sb.append("Címzés: ")
                .append(useDirectHeader7E0 ? "7E0" : "Auto")
                .append(useRxFilter7E8 ? " / CRA 7E8" : "")
                .append('\n');
        sb.append("Gyorsítás: ")
                .append(hasAtat2 ? "ATAT2 " : "")
                .append("ATST").append(fastTimeoutHex)
                .append(useFrameCount1 ? " +1" : "")
                .append(batchRpmMap ? " • Batch(RPM+MAP)" : "")
                .append(batchSpdLoadThr ? " • Batch(SPD+LOAD+PED)" : "")
                .append('\n');
        sb.append("Gázpedál/fojtószelep PID: 01").append(pedalPid).append('\n');
        sb.append(String.format(Locale.US, "Mintavétel: %.1f Hz  |  RTT: %.0f ms\n", currentHz, currentRttMs));
        OilProbeCandidate oil = activeOilSensor;
        if (oil != null) {
            sb.append("Olajhő forrás: ").append(oil.label).append(" (élő fizikai szenzor)\n");
        } else if (Prefs.OIL_MODE_SENSOR_ONLY.equals(Prefs.getOilMode(appContext))) {
            sb.append("Olajhő forrás: Nincs fizikai szenzor (csak szenzor mód)\n");
        } else {
            sb.append("Olajhő forrás: Dinamikus motorhő modell (nincs EOT PID)\n");
        }
        sb.append("\n--- Mode 22 / EOT szkennelés ---\n");
        sb.append(lastPidDiagLog);
        return sb.toString();
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        watchdogExec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "elm327-watchdog");
            t.setDaemon(true);
            return t;
        });
        watchdogExec.scheduleWithFixedDelay(() -> {
            if (!running) return;
            long dl = readDeadlineMs;
            if (dl < Long.MAX_VALUE && SystemClock.elapsedRealtime() > dl) {
                readDeadlineMs = Long.MAX_VALUE;
                closeSocketQuietly();
            }
        }, 400L, 400L, TimeUnit.MILLISECONDS);

        workerThread = new Thread(this::runLoop, "elm327-ymobd");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    public synchronized void stop() {
        running = false;
        readDeadlineMs = Long.MAX_VALUE;
        synchronized (keepaliveLock) {
            keepaliveLock.notifyAll();
        }
        closeSocketQuietly();
        if (watchdogExec != null) {
            watchdogExec.shutdownNow();
            watchdogExec = null;
        }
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
            // Prefer YMOBD / B02 first
            for (BluetoothDevice d : bonded) {
                String n = safeDeviceName(d).toLowerCase(Locale.ROOT);
                if (n.contains("ymobd") || n.contains("b02") || n.contains("ymiot")) {
                    return d;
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
                currentHz = 0f;
                callback.onStateChanged(false, "Nincs párosított OBD2 adapter");
                sleepInterruptible(RECONNECT_DELAY_MS);
                continue;
            }

            String devName = safeDeviceName(device);
            adapterName = devName;
            callback.onStateChanged(false, "Kapcsolódás: " + devName);

            BluetoothSocket socket = null;
            try {
                socket = openSocket(device);
                if (socket == null || !running) {
                    closeSocketQuietly();
                    sleepInterruptible(RECONNECT_DELAY_MS);
                    continue;
                }
                activeSocket = socket;
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();

                if (!initAndProbeAdapter(in, out)) {
                    callback.onStateChanged(false, "Adapter init hiba: " + devName);
                    closeSocketQuietly();
                    sleepInterruptible(RECONNECT_DELAY_MS);
                    continue;
                }

                Reading reading = new Reading();
                reading.adapterName = devName;
                reading.protocol = protocolName;
                modelOilC = Float.NaN;
                modelLastMs = 0L;
                hzWindowStartMs = SystemClock.elapsedRealtime();
                hzSampleCount = 0;

                // One-time deep oil/thermal discovery (temporarily relaxes ATST)
                discoverOilSensor(in, out, reading);
                callback.onStateChanged(true, devName);

                pollLoop(in, out, reading);
            } catch (IOException | SecurityException e) {
                currentHz = 0f;
                if (running) {
                    callback.onStateChanged(false, "OBD2 megszakadt: " + devName);
                }
            } finally {
                readDeadlineMs = Long.MAX_VALUE;
                closeSocketQuietly();
            }

            if (running) {
                sleepInterruptible(RECONNECT_DELAY_MS);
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

        // 1) Standard RFCOMM SPP
        BluetoothSocket sock = null;
        try {
            sock = device.createRfcommSocketToServiceRecord(SPP_UUID);
            activeSocket = sock;
            readDeadlineMs = SystemClock.elapsedRealtime() + 8000L;
            sock.connect();
            readDeadlineMs = Long.MAX_VALUE;
            return sock;
        } catch (IOException e) {
            readDeadlineMs = Long.MAX_VALUE;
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

        // 2) Fallback: insecure RFCOMM SPP (compatible with ELM327 / YMOBD dual-mode clones)
        sock = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
        activeSocket = sock;
        readDeadlineMs = SystemClock.elapsedRealtime() + 8000L;
        sock.connect();
        readDeadlineMs = Long.MAX_VALUE;
        return sock;
    }

    private boolean initAndProbeAdapter(InputStream in, OutputStream out) throws IOException {
        // Reset & minimal framing
        sendCommand(in, out, "ATZ", 3000L);
        sleepQuietly(150L);
        String e0 = sendCommand(in, out, "ATE0", 1500L);
        if (e0 == null) {
            return false;
        }
        sendCommand(in, out, "ATL0", 1000L);
        sendCommand(in, out, "ATS0", 1000L);
        sendCommand(in, out, "ATH0", 1000L);

        String ati = sendCommand(in, out, "ATI", 1000L);
        adapterFirmware = ati != null ? cleanSingleLine(ati, 28) : "ELM327";

        // Fast lock to Ford Mondeo MK4 CAN 11-bit 500 kbps (ATSP6)
        boolean protoOk = false;
        sendCommand(in, out, "ATSP6", 1000L);
        String rpmTest = sendCommand(in, out, "010C", 2500L);
        if (hasValidHex(rpmTest, "410C")) {
            protoOk = true;
            protocolName = "CAN 11/500 (SP6)";
        } else {
            sendCommand(in, out, "ATSP0", 1000L);
            String sup = sendCommand(in, out, "0100", 4000L);
            if (sup != null && (hasValidHex(sup, "4100") || hasValidHex(sendCommand(in, out, "010C", 2500L), "410C"))) {
                protoOk = true;
                String dp = sendCommand(in, out, "ATDP", 1000L);
                protocolName = dp != null ? cleanSingleLine(dp.replace("AUTO,", ""), 24) : "AUTO";
            }
        }
        if (!protoOk) {
            return false;
        }

        // Direct Ford PCM addressing (7E0 -> 7E8) for fast Mode 22 & zero duplicate replies
        useDirectHeader7E0 = false;
        useRxFilter7E8 = false;
        String shResp = sendCommand(in, out, "ATSH7E0", 1000L);
        if (shResp != null && !shResp.contains("?")) {
            String craResp = sendCommand(in, out, "ATCRA7E8", 1000L);
            if (craResp != null && !craResp.contains("?")) {
                String check = sendCommand(in, out, "010C", 1500L);
                if (hasValidHex(check, "410C")) {
                    useDirectHeader7E0 = true;
                    useRxFilter7E8 = true;
                } else {
                    sendCommand(in, out, "ATCRA", 800L);
                }
            }
            if (!useDirectHeader7E0) {
                String check2 = sendCommand(in, out, "010C", 1500L);
                if (hasValidHex(check2, "410C")) {
                    useDirectHeader7E0 = true;
                } else {
                    sendCommand(in, out, "ATDF", 800L);
                }
            }
        }

        // Aggressive adaptive timing + lowest stable ATST
        String atat = sendCommand(in, out, "ATAT2", 800L);
        hasAtat2 = atat != null && !atat.contains("?");

        String[] timeoutCandidates = {"0C", "12", "19"}; // 48ms, 72ms, 100ms
        fastTimeoutHex = "19";
        for (String hex : timeoutCandidates) {
            sendCommand(in, out, "ATST" + hex, 800L);
            String t1 = sendCommand(in, out, "010C", 1200L);
            String t2 = sendCommand(in, out, "010C", 1200L);
            if (hasValidHex(t1, "410C") && hasValidHex(t2, "410C")) {
                fastTimeoutHex = hex;
                break;
            }
        }
        sendCommand(in, out, "ATST" + fastTimeoutHex, 800L);

        // Response-count suffix "1" probe (returns immediately after 1 CAN frame)
        String fc1 = sendCommand(in, out, "010C1", 1200L);
        useFrameCount1 = fc1 != null && !fc1.contains("?") && hasValidHex(fc1, "410C");

        // Pedal / throttle PID probe (diesel TDCi prefers 015A or 0149 over intake flap 0111)
        pedalPid = "11";
        String[] pedalCandidates = {"5A", "11", "49"};
        for (String pid : pedalCandidates) {
            String cmd = useFrameCount1 ? ("01" + pid + "1") : ("01" + pid);
            String r = sendCommand(in, out, cmd, 1200L);
            if (hasValidHex(r, "41" + pid)) {
                pedalPid = pid;
                break;
            }
        }

        // Single-CAN-frame multi-PID batch probes (<= 7 bytes payload = 1 CAN frame)
        Reading testR = new Reading();
        String batch1Cmd = useFrameCount1 ? "010C0B1" : "010C0B";
        String b1 = sendCommand(in, out, batch1Cmd, 1200L);
        if (b1 != null && !b1.contains("?")) {
            decodeMode01Response(b1, testR);
            batchRpmMap = !Float.isNaN(testR.rpm) && !Float.isNaN(testR.mapKpa);
        } else {
            batchRpmMap = false;
        }

        Reading testR2 = new Reading();
        String batch2Base = "010D04" + pedalPid;
        String batch2Cmd = useFrameCount1 ? (batch2Base + "1") : batch2Base;
        String b2 = sendCommand(in, out, batch2Cmd, 1200L);
        if (b2 != null && !b2.contains("?")) {
            decodeMode01Response(b2, testR2);
            batchSpdLoadThr = !Float.isNaN(testR2.speedKmh) && !Float.isNaN(testR2.engineLoadPct);
        } else {
            batchSpdLoadThr = false;
        }

        return true;
    }

    private void discoverOilSensor(InputStream in, OutputStream out, Reading reading) throws IOException {
        activeOilSensor = null;
        customOilPidActive = "";
        StringBuilder log = new StringBuilder();

        // Relax timeout temporarily for UDS Mode 22 queries
        sendCommand(in, out, "ATST1E", 800L);
        if (!useDirectHeader7E0) {
            sendCommand(in, out, "ATSH7E0", 800L);
        }

        // Grab coolant first for plausibility check on ambiguous PIDs
        String cltResp = sendCommand(in, out, "0105", 1500L);
        if (cltResp != null) {
            decodeMode01Response(cltResp, reading);
        }
        String iatResp = sendCommand(in, out, "010F", 1500L);
        if (iatResp != null) {
            decodeMode01Response(iatResp, reading);
        }

        // 1) Optional user custom Mode 22 PID
        String customPid = Prefs.getCustomOilPid(appContext);
        if (customPid.length() == 6 && (customPid.startsWith("22") || customPid.startsWith("01"))) {
            String prefix = (customPid.startsWith("22") ? "62" : "41") + customPid.substring(2);
            String raw = sendCommand(in, out, customPid, 1800L);
            float val = decodeOilCandidate(raw, prefix, customPid.startsWith("22") ? 1 : 0);
            log.append(customPid).append(" (egyedi): ").append(shortRaw(raw));
            if (!Float.isNaN(val) && val >= -30f && val <= 165f) {
                OilProbeCandidate custom = new OilProbeCandidate(
                        customPid, prefix, "Egyedi (" + customPid + ")", customPid.startsWith("22"), false,
                        customPid.startsWith("22") ? 1 : 0);
                activeOilSensor = custom;
                customOilPidActive = customPid;
                reading.oilTempC = val;
                reading.hasPhysicalOilSensor = true;
                reading.oilSourceLabel = custom.label;
                log.append("  => OK ").append(Math.round(val)).append("°C\n");
            } else {
                log.append('\n');
            }
        }

        // 2) Verified Ford PCM 7E0 + SAE Oil / CHT candidates
        if (activeOilSensor == null) {
            for (OilProbeCandidate cand : OIL_CANDIDATES) {
                String raw = sendCommand(in, out, cand.cmd, 1500L);
                float val = decodeOilCandidate(raw, cand.prefix, cand.decoderKind);
                boolean ok = !Float.isNaN(val) && val >= -30f && val <= 165f;
                if (ok && cand.checkPlausibility && !Float.isNaN(reading.coolantTempC)) {
                    ok = (val >= reading.coolantTempC - 35f && val <= reading.coolantTempC + 50f);
                }
                log.append(cand.cmd).append(": ").append(shortRaw(raw));
                if (ok) {
                    activeOilSensor = cand;
                    reading.oilTempC = val;
                    reading.hasPhysicalOilSensor = true;
                    reading.oilSourceLabel = cand.label;
                    log.append("  => OK ").append(Math.round(val)).append("°C\n");
                    break;
                } else {
                    log.append('\n');
                }
            }
        }

        if (!useDirectHeader7E0) {
            sendCommand(in, out, "ATDF", 800L);
        }
        sendCommand(in, out, "ATST" + fastTimeoutHex, 800L);

        if (activeOilSensor == null) {
            reading.hasPhysicalOilSensor = false;
            reading.oilSourceLabel = Prefs.OIL_MODE_SENSOR_ONLY.equals(Prefs.getOilMode(appContext))
                    ? "Nincs szenzor" : "Motorhő modell";
            updateThermalModel(reading);
        }
        lastPidDiagLog = log.toString().trim();
    }

    private void pollLoop(InputStream in, OutputStream out, Reading r) throws IOException {
        int slot = 0;
        int slowIdx = 0;
        int baroRotation = 0;
        int consecutiveFailures = 0;

        String suffix = useFrameCount1 ? "1" : "";
        String cmdRpmMap = "010C0B" + suffix;
        String cmdSpdLoadPed = "010D04" + pedalPid + suffix;
        String cmdRpm = "010C" + suffix;
        String cmdMap = "010B" + suffix;
        String cmdSpd = "010D" + suffix;
        String cmdLoad = "0104" + suffix;
        String cmdPed = "01" + pedalPid + suffix;

        while (running) {
            if (rescanOilRequested) {
                rescanOilRequested = false;
                discoverOilSensor(in, out, r);
                callback.onReading(copyReading(r));
            }

            if (!highSpeedMode) {
                // Background keepalive: keep socket warm, poll RPM+MAP & thermal every 1.2 s
                boolean ok = pollFastRpmMap(in, out, r, cmdRpmMap, cmdRpm, cmdMap);
                if (ok) {
                    consecutiveFailures = 0;
                    pollSlowCoolantOrOil(in, out, r, (slowIdx++ % 2) == 0);
                    updateThermalModel(r);
                    callback.onReading(copyReading(r));
                } else {
                    consecutiveFailures++;
                    if (consecutiveFailures >= 6) {
                        throw new IOException("Keepalive lost");
                    }
                }
                sleepInterruptible(KEEPALIVE_INTERVAL_MS);
                continue;
            }

            // Full-speed 8-slot priority schedule (0 ms sleep between commands!)
            boolean anyOk = false;
            switch (slot % 8) {
                case 0:
                case 1:
                case 3:
                case 4:
                case 6:
                    anyOk = pollFastRpmMap(in, out, r, cmdRpmMap, cmdRpm, cmdMap);
                    break;
                case 2:
                case 5:
                    anyOk = pollFastSpdLoadPed(in, out, r, cmdSpdLoadPed, cmdSpd, cmdLoad, cmdPed);
                    break;
                case 7:
                    anyOk = pollSlowSlot(in, out, r, slowIdx++, baroRotation);
                    if (slowIdx % 6 == 0) baroRotation++;
                    break;
            }

            if (anyOk) {
                consecutiveFailures = 0;
                updateThermalModel(r);
                recordSampleRate();
                r.sampleHz = currentHz;
                r.avgRttMs = currentRttMs;
                callback.onReading(copyReading(r));
            } else {
                consecutiveFailures++;
                if (consecutiveFailures >= 12) {
                    throw new IOException("Too many consecutive OBD2 errors");
                }
            }

            slot++;
        }
    }

    private boolean pollFastRpmMap(InputStream in, OutputStream out, Reading r,
                                   String cmdBatch, String cmdRpm, String cmdMap) throws IOException {
        if (batchRpmMap) {
            String resp = sendCommand(in, out, cmdBatch, 900L);
            if (resp != null && decodeMode01Response(resp, r)) {
                return true;
            }
            // One failed batch falls back gracefully next cycle if unsupported
            return false;
        }
        String r1 = sendCommand(in, out, cmdRpm, 900L);
        boolean ok1 = r1 != null && decodeMode01Response(r1, r);
        if (ok1 && highSpeedMode) {
            recordSampleRate();
            r.sampleHz = currentHz;
            r.avgRttMs = currentRttMs;
            callback.onReading(copyReading(r));
        }
        String r2 = sendCommand(in, out, cmdMap, 900L);
        boolean ok2 = r2 != null && decodeMode01Response(r2, r);
        return ok1 || ok2;
    }

    private boolean pollFastSpdLoadPed(InputStream in, OutputStream out, Reading r,
                                       String cmdBatch, String cmdSpd, String cmdLoad, String cmdPed) throws IOException {
        if (batchSpdLoadThr) {
            String resp = sendCommand(in, out, cmdBatch, 900L);
            return resp != null && decodeMode01Response(resp, r);
        }
        boolean ok1 = decodeIfNonNull(sendCommand(in, out, cmdSpd, 900L), r);
        boolean ok2 = decodeIfNonNull(sendCommand(in, out, cmdLoad, 900L), r);
        boolean ok3 = decodeIfNonNull(sendCommand(in, out, cmdPed, 900L), r);
        return ok1 || ok2 || ok3;
    }

    private boolean pollSlowSlot(InputStream in, OutputStream out, Reading r, int slowIdx, int baroRot) throws IOException {
        int step = slowIdx % 6;
        if (step == 0 || step == 2) {
            return pollSlowCoolantOrOil(in, out, r, step == 0);
        }
        if (step == 1) {
            return decodeIfNonNull(sendCommand(in, out, useFrameCount1 ? "01051" : "0105", 1000L), r);
        }
        if (step == 3) {
            return decodeIfNonNull(sendCommand(in, out, useFrameCount1 ? "010F1" : "010F", 1000L), r);
        }
        if (step == 4) {
            return decodeIfNonNull(sendCommand(in, out, useFrameCount1 ? "012F1" : "012F", 1000L), r);
        }
        // step == 5: ATRV battery volts, or Baro every 6th rotation
        if (baroRot % 6 == 1) {
            return decodeIfNonNull(sendCommand(in, out, useFrameCount1 ? "01331" : "0133", 1000L), r);
        }
        String resp = sendCommand(in, out, "ATRV", 1000L);
        if (resp != null) {
            float v = parseVoltage(resp);
            if (!Float.isNaN(v)) {
                r.batteryVolts = v;
                return true;
            }
        }
        return false;
    }

    private boolean pollSlowCoolantOrOil(InputStream in, OutputStream out, Reading r, boolean preferOil) throws IOException {
        OilProbeCandidate oil = activeOilSensor;
        if (preferOil && oil != null) {
            if (oil.isMode22 && !useDirectHeader7E0) {
                sendCommand(in, out, "ATSH7E0", 600L);
            }
            String raw = sendCommand(in, out, oil.cmd, 1100L);
            if (oil.isMode22 && !useDirectHeader7E0) {
                sendCommand(in, out, "ATDF", 600L);
            }
            float val = decodeOilCandidate(raw, oil.prefix, oil.decoderKind);
            if (!Float.isNaN(val) && val >= -30f && val <= 165f) {
                r.oilTempC = val;
                r.hasPhysicalOilSensor = true;
                r.oilSourceLabel = oil.label;
                return true;
            }
            return false;
        }
        return decodeIfNonNull(sendCommand(in, out, useFrameCount1 ? "01051" : "0105", 1000L), r);
    }

    private void updateThermalModel(Reading r) {
        if (activeOilSensor != null) {
            r.hasPhysicalOilSensor = true;
            r.oilSourceLabel = activeOilSensor.label;
            return;
        }
        if (Prefs.OIL_MODE_SENSOR_ONLY.equals(Prefs.getOilMode(appContext))) {
            r.oilTempC = Float.NaN;
            r.hasPhysicalOilSensor = false;
            r.oilSourceLabel = "Nincs szenzor";
            return;
        }
        if (Float.isNaN(r.coolantTempC)) {
            return;
        }

        long now = SystemClock.elapsedRealtime();
        if (Float.isNaN(modelOilC)) {
            if (r.coolantTempC >= 78f) {
                modelOilC = r.coolantTempC - 2.0f;
            } else {
                float amb = !Float.isNaN(r.intakeTempC) ? Math.max(-15f, r.intakeTempC - 3f) : 20f;
                modelOilC = Math.min(r.coolantTempC, amb);
            }
            modelLastMs = now;
            r.oilTempC = modelOilC;
            r.hasPhysicalOilSensor = false;
            r.oilSourceLabel = "Motorhő modell";
            return;
        }

        float dt = (now - modelLastMs) / 1000.0f;
        if (dt < 0.25f) {
            return;
        }
        dt = Math.min(dt, 5.0f);
        modelLastMs = now;

        float rpmRatio = Float.isNaN(r.rpm) ? 0.15f : clamp(r.rpm / 5000f, 0f, 1f);
        float loadRatio = Float.isNaN(r.engineLoadPct) ? 0.20f : clamp(r.engineLoadPct / 100f, 0f, 1f);
        float boostPos = Float.isNaN(r.boostBar) ? 0f : Math.max(0f, r.boostBar);

        float targetEq = r.coolantTempC + 1.5f + (rpmRatio * 6.0f) + (loadRatio * 7.5f) + (boostPos * 3.5f);
        targetEq = Math.min(128f, targetEq);

        float tau = (targetEq >= modelOilC) ? (165f / (0.6f + 0.9f * rpmRatio)) : 210f;
        float alpha = clamp(dt / Math.max(20f, tau), 0f, 1f);
        modelOilC += (targetEq - modelOilC) * alpha;

        r.oilTempC = modelOilC;
        r.hasPhysicalOilSensor = false;
        r.oilSourceLabel = "Motorhő modell";
    }

    private boolean decodeIfNonNull(String raw, Reading r) {
        return raw != null && decodeMode01Response(raw, r);
    }

    /**
     * Splits multi-line responses before TLV-decoding Mode 01 payloads so duplicate
     * ECU frames never concatenate or corrupt byte offsets.
     */
    private boolean decodeMode01Response(String raw, Reading r) {
        if (raw == null) return false;
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.contains("UNABLE TO CONNECT") || upper.contains("BUS INIT") || upper.contains("STOPPED")) {
            return false;
        }

        boolean decodedAny = false;
        String[] lines = upper.split("[\\r\\n]+");
        for (String line : lines) {
            String hex = stripHex(line);
            int start = hex.indexOf("41");
            if (start < 0 || hex.length() < start + 4) {
                continue;
            }
            int pos = start + 2;
            while (pos + 2 <= hex.length()) {
                String pid = hex.substring(pos, pos + 2);
                pos += 2;
                try {
                    if (pid.equals("0C")) {
                        if (pos + 4 > hex.length()) break;
                        int val = Integer.parseInt(hex.substring(pos, pos + 4), 16);
                        pos += 4;
                        float rpm = val / 4.0f;
                        if (rpm >= 0f && rpm <= 8500f) {
                            r.rpm = rpm;
                            decodedAny = true;
                        }
                    } else if (pid.equals("0B")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.mapKpa = a;
                        r.boostBar = (a - r.baroKpa) / 100.0f;
                        decodedAny = true;
                    } else if (pid.equals("0D")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.speedKmh = a;
                        decodedAny = true;
                    } else if (pid.equals("04")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.engineLoadPct = (a * 100.0f) / 255.0f;
                        decodedAny = true;
                    } else if (pid.equals("05")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        float c = a - 40.0f;
                        if (c >= -40f && c <= 160f) {
                            r.coolantTempC = c;
                            decodedAny = true;
                        }
                    } else if (pid.equals("0F")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        float c = a - 40.0f;
                        if (c >= -40f && c <= 140f) {
                            r.intakeTempC = c;
                            decodedAny = true;
                        }
                    } else if (pid.equals("11") || pid.equals("5A")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.throttlePct = (a * 100.0f) / 255.0f;
                        decodedAny = true;
                    } else if (pid.equals("49")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.throttlePct = clamp(((a - 36f) * 100f) / 170f, 0f, 100f);
                        decodedAny = true;
                    } else if (pid.equals("2F")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.fuelPct = (a * 100.0f) / 255.0f;
                        decodedAny = true;
                    } else if (pid.equals("33")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        if (a >= 75 && a <= 115) {
                            r.baroKpa = a;
                            decodedAny = true;
                        }
                    } else if (pid.equals("5C")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        if (a > 0 && a < 255) {
                            r.oilTempC = a - 40.0f;
                            decodedAny = true;
                        }
                    } else {
                        break; // Unknown PID -> stop this line safely
                    }
                } catch (NumberFormatException e) {
                    break;
                }
            }
            if (decodedAny) {
                break; // First valid ECU line wins
            }
        }
        return decodedAny;
    }

    private static float decodeOilCandidate(String raw, String prefix, int decoderKind) {
        if (raw == null) return Float.NaN;
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.contains("NO DATA") || upper.contains("ERROR") || upper.contains("7F22") || upper.contains("7F 22")) {
            return Float.NaN;
        }
        String[] lines = upper.split("[\\r\\n]+");
        String pUp = prefix.toUpperCase(Locale.ROOT);
        for (String line : lines) {
            String hex = stripHex(line);
            int idx = hex.indexOf(pUp);
            if (idx < 0) continue;
            String data = hex.substring(idx + pUp.length());
            try {
                if (decoderKind == 0 && data.length() >= 2) {
                    int a = Integer.parseInt(data.substring(0, 2), 16);
                    if (a > 0 && a < 255) {
                        return a - 40.0f;
                    }
                } else if (decoderKind == 1) {
                    if (data.length() >= 4) {
                        int v = Integer.parseInt(data.substring(0, 4), 16);
                        if (v != 0 && v != 0xFFFF) {
                            return (v / 100.0f) - 40.0f;
                        }
                    } else if (data.length() >= 2) {
                        int a = Integer.parseInt(data.substring(0, 2), 16);
                        if (a > 0 && a < 255) {
                            return a - 40.0f;
                        }
                    }
                } else if (decoderKind == 2 && data.length() >= 4) {
                    int v = Integer.parseInt(data.substring(0, 4), 16);
                    if (v != 0 && v != 0xFFFF) {
                        if (v > 32767) v -= 65536;
                        return v / 64.0f;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Float.NaN;
    }

    /**
     * Zero-sleep blocking RFCOMM read guarded by readDeadlineMs watchdog.
     * Immediately wakes on Bluetooth 5.1 packet arrival until '>' prompt.
     */
    private String sendCommand(InputStream in, OutputStream out, String cmd, long timeoutMs) throws IOException {
        if (!running) {
            return null;
        }
        // Drain any stale leftover bytes
        while (in.available() > 0) {
            if (in.read() < 0) break;
        }

        long t0 = SystemClock.elapsedRealtime();
        readDeadlineMs = t0 + timeoutMs;

        out.write((cmd + "\r").getBytes(StandardCharsets.US_ASCII));
        out.flush();

        StringBuilder sb = new StringBuilder(64);
        byte[] buf = new byte[128];
        try {
            while (running) {
                int n = in.read(buf);
                if (n < 0) {
                    throw new IOException("OBD2 stream EOF");
                }
                for (int i = 0; i < n; i++) {
                    char c = (char) (buf[i] & 0x7F);
                    if (c == '>') {
                        long rtt = SystemClock.elapsedRealtime() - t0;
                        if (rtt > 0 && rtt < 1500) {
                            currentRttMs = currentRttMs == 0f ? rtt : (currentRttMs * 0.8f + rtt * 0.2f);
                        }
                        return sb.toString();
                    }
                    sb.append(c);
                }
            }
        } catch (IOException e) {
            // If deadline fired, propagate timeout as null or socket disconnect
            if (!running) {
                return null;
            }
            throw e;
        } finally {
            readDeadlineMs = Long.MAX_VALUE;
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private void recordSampleRate() {
        long now = SystemClock.elapsedRealtime();
        hzSampleCount++;
        long elapsed = now - hzWindowStartMs;
        if (elapsed >= 1000L) {
            currentHz = (hzSampleCount * 1000.0f) / elapsed;
            hzWindowStartMs = now;
            hzSampleCount = 0;
        }
    }

    private static boolean hasValidHex(String raw, String prefix) {
        if (raw == null) return false;
        String up = raw.toUpperCase(Locale.ROOT);
        if (up.contains("NO DATA") || up.contains("ERROR") || up.contains("UNABLE TO CONNECT")) {
            return false;
        }
        return stripHex(up).contains(prefix.toUpperCase(Locale.ROOT));
    }

    private static String stripHex(String raw) {
        String up = raw.replace("SEARCHING...", "")
                .replace("SEARCHING", "")
                .replace("NO DATA", "")
                .replace("STOPPED", "");
        StringBuilder sb = new StringBuilder(up.length());
        for (int i = 0; i < up.length(); i++) {
            char c = up.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F')) {
                sb.append(c);
            }
        }
        return sb.toString();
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

    private static String cleanSingleLine(String raw, int maxLen) {
        String s = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    private static String shortRaw(String raw) {
        if (raw == null) return "timeout";
        String s = cleanSingleLine(raw, 28);
        return s.isEmpty() ? "üres" : s;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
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
        c.adapterName = s.adapterName;
        c.oilSourceLabel = s.oilSourceLabel;
        c.hasPhysicalOilSensor = s.hasPhysicalOilSensor;
        c.sampleHz = s.sampleHz;
        c.avgRttMs = s.avgRttMs;
        return c;
    }

    private void sleepInterruptible(long ms) {
        synchronized (keepaliveLock) {
            if (!running) return;
            try {
                keepaliveLock.wait(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
