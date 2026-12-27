package com.mondeo.synclauncher;

import android.content.Context;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-speed OBD2 client (v2.4) tuned for Ossuret S6 (QF001 / ROCO K706),
 * OBD|| / OBDII / YMOBD B02-V adapters (Classic RFCOMM + BLE GATT), and
 * Ford Mondeo MK4 (ISO 15765-4 CAN 11/500, PCM 7E0 -> 7E8).
 */
public final class Elm327Client {
    private static final long RECONNECT_DELAY_MS = 3000L;
    private static final long LOCKED_RECONNECT_DELAY_MS = 1500L;
    private static final long KEEPALIVE_INTERVAL_MS = 450L; // ~2 Hz background monitoring behind CarPlay
    private static final long IGNITION_WAIT_MS = 1500L;
    private static final int MAX_SILENT_COMMANDS = 8;
    private static final Pattern VOLT_PATTERN = Pattern.compile("(\\d{1,2}(?:\\.\\d{1,2})?)");

    public interface Callback {
        void onStateChanged(boolean connected, String statusLabel);
        void onReading(Reading reading);
    }

    public static final class RawDtc {
        public final String code;
        public final boolean pending;

        public RawDtc(String code, boolean pending) {
            this.code = code;
            this.pending = pending;
        }
    }

    public static final class DtcScanResult {
        public final boolean success;
        public final boolean milOn;
        public final int ecuReportedCount;
        public final List<RawDtc> codes;
        public final String message;

        public DtcScanResult(boolean success, boolean milOn, int ecuReportedCount,
                             List<RawDtc> codes, String message) {
            this.success = success;
            this.milOn = milOn;
            this.ecuReportedCount = ecuReportedCount;
            this.codes = codes != null ? codes : new ArrayList<>();
            this.message = message != null ? message : "";
        }
    }

    public interface DtcScanCallback {
        void onResult(DtcScanResult result);
    }

    public interface DtcClearCallback {
        void onResult(boolean success, String message);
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
        public float ecuVolts = Float.NaN;
        public float railPressureBar = Float.NaN;
        public float mafGs = Float.NaN;
        public float egrPct = Float.NaN;
        public float egrErrPct = Float.NaN;
        public float engineLoadPct = Float.NaN;
        public float intakeTempC = Float.NaN;
        public float throttlePct = Float.NaN;
        public float fuelPct = Float.NaN;
        public String protocol = "";
        public String adapterName = "";
        public String transportLabel = "";
        public String oilSourceLabel = "";
        public boolean hasPhysicalOilSensor = false;
        public boolean ecuAwake = false;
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
    private final Object wakeLock = new Object();

    private volatile boolean running = false;
    private volatile boolean highSpeedMode = true;
    private volatile boolean healthTestFastRail = false;
    private volatile boolean rescanOilRequested = false;
    private volatile boolean forceActiveScanNext = false;
    private volatile DtcScanCallback pendingDtcScanCallback = null;
    private volatile DtcClearCallback pendingDtcClearCallback = null;
    private volatile ObdTransport.Link activeLink = null;
    private Thread workerThread = null;

    // Auto-probed state & diagnostics
    private volatile String adapterName = "";
    private volatile String adapterMac = "";
    private volatile String transportLabel = "";
    private volatile String adapterFirmware = "";
    private volatile String protocolName = "";
    private volatile String fastTimeoutHex = "19";
    private volatile boolean useDirectHeader7E0 = false;
    private volatile boolean useRxFilter7E8 = false;
    private volatile boolean useFrameCount1 = false;
    private volatile boolean batchRpmMap = false;
    private volatile boolean batchSpdLoadThr = false;
    private volatile boolean hasRailPid23 = false;
    private volatile boolean hasRailPid22 = false;
    private volatile boolean hasMafPid10 = false;
    private volatile boolean hasEgrPid2C = false;
    private volatile boolean hasEcuVoltPid42 = false;
    private volatile String pedalPid = "11";
    private volatile boolean hasAtat2 = false;
    private volatile boolean ecuAwake = false;
    private volatile int lastCandidateCount = 0;
    private volatile String lastTransportLog = "";
    private volatile boolean lastAnySocketAccepted = false;

    private volatile OilProbeCandidate activeOilSensor = null;
    private volatile String lastPidDiagLog = "Még nincs futtatva szkennelés.";

    // Thermal oil model state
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
        return ObdDiscovery.hasConnectPermission(context);
    }

    public boolean isRunning() {
        return running;
    }

    public void setHighSpeedMode(boolean highSpeed) {
        this.highSpeedMode = highSpeed;
        if (highSpeed) {
            wakeWorker();
        }
    }

    public void setHealthTestFastRail(boolean active) {
        this.healthTestFastRail = active;
        if (active) {
            wakeWorker();
        }
    }

    public void requestRescanOil() {
        this.rescanOilRequested = true;
        wakeWorker();
    }

    public void requestDtcScan(DtcScanCallback cb) {
        if (cb == null) return;
        if (!running || activeLink == null) {
            cb.onResult(new DtcScanResult(false, false, 0, null,
                    "Nincs aktív OBD2 kapcsolat. Kapcsold rá a gyújtást és várd meg az adapter csatlakozását!"));
            return;
        }
        this.pendingDtcScanCallback = cb;
        wakeWorker();
    }

    public void requestDtcClear(DtcClearCallback cb) {
        if (cb == null) return;
        if (!running || activeLink == null) {
            cb.onResult(false, "Nincs aktív OBD2 kapcsolat — nem lehet hibakódot törölni.");
            return;
        }
        this.pendingDtcClearCallback = cb;
        wakeWorker();
    }

    public void triggerReconnect(boolean activeScan) {
        this.forceActiveScanNext = activeScan;
        closeLinkQuietly();
        wakeWorker();
    }

    private void wakeWorker() {
        synchronized (wakeLock) {
            wakeLock.notifyAll();
        }
    }

    public String getDiagnosticsText() {
        String qfProp = ObdDiscovery.readQfObdProp();
        StringBuilder sb = new StringBuilder();
        sb.append("Adapter: ").append(adapterName.isEmpty() ? "—" : adapterName);
        if (!adapterMac.isEmpty()) sb.append(" (").append(adapterMac).append(')');
        sb.append('\n');
        String savedMac = ObdDiscovery.normalizeMac(Prefs.getObdBtAddress(appContext));
        boolean locked = Prefs.isObdMacLocked(appContext) && savedMac != null;
        sb.append("Fix MAC zárolás: ").append(locked ? ("AKTÍV (" + savedMac + ")") : "KI (automatikus)").append('\n');
        sb.append("Kapcsolat: ").append(transportLabel.isEmpty() ? "Nincs" : transportLabel).append('\n');
        sb.append("Firmware (ATI): ").append(adapterFirmware.isEmpty() ? "—" : adapterFirmware).append('\n');
        sb.append("Protokoll: ").append(protocolName.isEmpty() ? "—" : protocolName).append('\n');
        sb.append("Motorvezérlő (ECU): ").append(ecuAwake ? "Ébren" : "Alszik / gyújtásra vár").append('\n');
        sb.append("Talált jelöltek: ").append(lastCandidateCount)
                .append("  |  QF-BT prop: ").append(qfProp.isEmpty() ? "üres" : qfProp).append('\n');
        if (!lastTransportLog.isEmpty()) {
            sb.append("Csatorna próba: ").append(lastTransportLog).append('\n');
        }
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
        sb.append("2.0 TDCi PID: ")
                .append(hasRailPid23 ? "Rail(23)✓ " : (hasRailPid22 ? "Rail(22)✓ " : "Rail(—) "))
                .append(hasMafPid10 ? "MAF(10)✓ " : "MAF(—) ")
                .append(hasEgrPid2C ? "EGR(2C)✓ " : "EGR(—) ")
                .append(hasEcuVoltPid42 ? "PCM-V(42)✓" : "PCM-V(—)")
                .append('\n');
        sb.append("Gázpedál/fojtószelep PID: 01").append(pedalPid).append('\n');
        sb.append(String.format(Locale.US, "Mintavétel: %.1f Hz  |  RTT: %.0f ms\n", currentHz, currentRttMs));

        OilProbeCandidate oil = activeOilSensor;
        if (oil != null) {
            sb.append("Olajhő forrás: ").append(oil.label).append(" (fizikai szenzor)\n");
        } else if (Prefs.OIL_MODE_SENSOR_ONLY.equals(Prefs.getOilMode(appContext))) {
            sb.append("Olajhő forrás: Nincs fizikai szenzor\n");
        } else {
            sb.append("Olajhő forrás: Dinamikus motorhő modell\n");
        }

        if (lastAnySocketAccepted && transportLabel.isEmpty()) {
            sb.append("\n⚠ Tipp (Ossuret S6 / QF001): A Bluetooth csatorna kinyílt, de az adapter nem válaszolt. ");
            sb.append("Kapcsold ki ideiglenesen a telefonodon a vezeték nélküli Android Auto-t/CarPlay-t, vagy húzd ki és dugd vissza az OBD|| adaptert.\n");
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
        workerThread = new Thread(this::runLoop, "elm327-v30");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    public synchronized void stop() {
        running = false;
        wakeWorker();
        closeLinkQuietly();
        Thread t = workerThread;
        workerThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private void closeLinkQuietly() {
        ObdTransport.Link l = activeLink;
        activeLink = null;
        if (l != null) {
            l.close();
        }
    }

    private void runLoop() {
        int failedRounds = 0;

        while (running) {
            if (!ObdDiscovery.hasConnectPermission(appContext)) {
                callback.onStateChanged(false, "Bluetooth engedély szükséges");
                sleepInterruptible(RECONNECT_DELAY_MS);
                continue;
            }

            boolean btOn = ObdDiscovery.ensureBluetoothEnabled(appContext, 5000L);
            if (!btOn) {
                callback.onStateChanged(false, "Kapcsold be a Bluetooth-t");
                sleepInterruptible(RECONNECT_DELAY_MS);
                continue;
            }

            String lockedMac = ObdDiscovery.normalizeMac(Prefs.getObdBtAddress(appContext));
            boolean macLocked = Prefs.isObdMacLocked(appContext) && lockedMac != null;

            boolean allowLiveScan = !macLocked && (forceActiveScanNext || failedRounds >= 1);
            forceActiveScanNext = false;

            if (allowLiveScan) {
                callback.onStateChanged(false, "OBD2 adapter keresése…");
            }
            List<ObdDiscovery.Candidate> candidates = ObdDiscovery.collectCandidates(appContext, allowLiveScan);
            lastCandidateCount = candidates.size();

            if (candidates.isEmpty()) {
                failedRounds++;
                transportLabel = "";
                callback.onStateChanged(false, macLocked
                        ? "Fix MAC nem elérhető (" + lockedMac + ")"
                        : "Nincs OBD2 adapter — érintsd meg");
                sleepInterruptible(macLocked ? LOCKED_RECONNECT_DELAY_MS : RECONNECT_DELAY_MS);
                continue;
            }

            ObdTransport.Link opened = null;
            ObdDiscovery.Candidate chosen = null;
            boolean anyAccepted = false;
            StringBuilder aggLog = new StringBuilder();

            for (ObdDiscovery.Candidate cand : candidates) {
                if (!running) break;
                adapterName = cand.name;
                adapterMac = cand.address;
                callback.onStateChanged(false, macLocked
                        ? "Fix MAC kapcsolódás: " + cand.name
                        : "Kapcsolódás: " + cand.name + " [" + cand.sourceTag + "]");

                int prefCh = cand.address.equalsIgnoreCase(Prefs.getObdBtAddress(appContext))
                        ? Prefs.getObdTransportChannel(appContext)
                        : -1;
                boolean fastSingleOnly = macLocked && prefCh >= 0 && (failedRounds % 3 != 2);
                ObdTransport.OpenResult res = ObdTransport.openVerified(appContext, cand, prefCh, fastSingleOnly);
                if (res.anySocketAccepted) anyAccepted = true;
                if (aggLog.length() > 0) aggLog.append(" | ");
                aggLog.append(cand.name).append("{").append(res.lastAttemptLog).append("}");

                if (res.link != null) {
                    opened = res.link;
                    chosen = cand;
                    break;
                }
            }

            lastAnySocketAccepted = anyAccepted;
            lastTransportLog = aggLog.toString();

            if (opened == null || chosen == null || !running) {
                failedRounds++;
                transportLabel = "";
                currentHz = 0f;
                if (anyAccepted) {
                    callback.onStateChanged(false, macLocked
                            ? "Fix MAC néma (" + adapterName + ")"
                            : "OBD adapter néma — Diagnosztika");
                } else {
                    callback.onStateChanged(false, macLocked
                            ? "Fix MAC várakozás: " + adapterName
                            : "OBD adapter nem érhető el");
                }
                sleepInterruptible(macLocked ? LOCKED_RECONNECT_DELAY_MS : RECONNECT_DELAY_MS);
                continue;
            }

            // Verified live ELM327 adapter! Save MAC & name if not strictly locked
            failedRounds = 0;
            activeLink = opened;
            adapterName = chosen.name;
            adapterMac = chosen.address;
            transportLabel = opened.getLabel();
            ecuAwake = false;
            if (!macLocked) {
                Prefs.setObdBtAddress(appContext, chosen.address);
                Prefs.setObdBtName(appContext, chosen.name);
            }

            try {
                runSession(opened, chosen.name);
            } catch (IOException e) {
                currentHz = 0f;
                ecuAwake = false;
                transportLabel = "";
                if (running) {
                    callback.onStateChanged(false, "Kapcsolat megszakadt: " + chosen.name);
                }
            } finally {
                closeLinkQuietly();
                transportLabel = "";
                ecuAwake = false;
            }

            if (running) {
                sleepInterruptible(RECONNECT_DELAY_MS);
            }
        }
    }

    private void runSession(ObdTransport.Link link, String devName) throws IOException {
        link.sendCommand("ATL0", 1000L);
        link.sendCommand("ATS0", 1000L);
        link.sendCommand("ATH0", 1000L);

        String ati = link.sendCommand("ATI", 1200L);
        adapterFirmware = ati != null ? cleanSingleLine(ati, 28) : "ELM327";

        Reading reading = new Reading();
        reading.adapterName = devName;
        reading.transportLabel = link.getLabel();

        // Read adapter supply voltage immediately (works even with ignition OFF!)
        String vResp = link.sendCommand("ATRV", 1200L);
        if (vResp != null) {
            float v = parseVoltage(vResp);
            if (!Float.isNaN(v)) {
                reading.batteryVolts = v;
            }
        }

        // Report CONNECTED right away so UI knows the adapter is alive!
        callback.onStateChanged(true, devName + " • Gyújtásra vár");
        callback.onReading(copyReading(reading));

        modelOilC = Float.NaN;
        modelLastMs = 0L;
        hzWindowStartMs = SystemClock.elapsedRealtime();
        hzSampleCount = 0;

        int silentCount = 0;
        int slot = 0;
        int slowIdx = 0;
        int baroRotation = 0;
        boolean ecuCalibrated = false;

        // Main loop: stays alive seamlessly during ignition-off / ACC mode!
        while (running) {
            // Execute any serialized DTC scan/clear request immediately on worker thread
            DtcScanCallback scanCb = pendingDtcScanCallback;
            if (scanCb != null) {
                pendingDtcScanCallback = null;
                if (!ecuCalibrated && probeEcuProtocol(link)) {
                    ecuAwake = true;
                    reading.ecuAwake = true;
                    reading.protocol = protocolName;
                    calibrateFastCan(link);
                    discoverOilSensor(link, reading);
                    ecuCalibrated = true;
                }
                if (!ecuCalibrated) {
                    scanCb.onResult(new DtcScanResult(false, false, 0, null,
                            "A motorvezérlő nem válaszolt. Add rá a gyújtást (II. fokozat) és próbáld újra!"));
                } else {
                    try {
                        scanCb.onResult(executeDtcScan(link));
                    } catch (IOException e) {
                        scanCb.onResult(new DtcScanResult(false, false, 0, null,
                                "Kommunikációs hiba olvasás közben: " + e.getMessage()));
                        throw e;
                    }
                }
                continue;
            }

            DtcClearCallback clearCb = pendingDtcClearCallback;
            if (clearCb != null) {
                pendingDtcClearCallback = null;
                if (!ecuCalibrated && probeEcuProtocol(link)) {
                    ecuAwake = true;
                    reading.ecuAwake = true;
                    reading.protocol = protocolName;
                    calibrateFastCan(link);
                    ecuCalibrated = true;
                }
                if (!ecuCalibrated) {
                    clearCb.onResult(false, "A motorvezérlő nem érhető el — add rá a gyújtást és próbáld újra!");
                } else {
                    try {
                        clearCb.onResult(executeDtcClear(link), "Hibakódok törölve (Mode 04 elküldve).");
                    } catch (IOException e) {
                        clearCb.onResult(false, "Kommunikációs hiba törlés közben.");
                        throw e;
                    }
                }
                continue;
            }

            if (!ecuCalibrated) {
                boolean awake = probeEcuProtocol(link);
                if (awake) {
                    ecuAwake = true;
                    reading.ecuAwake = true;
                    reading.protocol = protocolName;
                    calibrateFastCan(link);
                    discoverOilSensor(link, reading);
                    ecuCalibrated = true;
                    callback.onStateChanged(true, devName);
                    callback.onReading(copyReading(reading));
                } else {
                    // ECU asleep (key in ACC / off): keep adapter alive & read voltage gently
                    String atr = link.sendCommand("ATRV", 1200L);
                    if (atr == null) {
                        silentCount++;
                        if (silentCount >= MAX_SILENT_COMMANDS) {
                            throw new IOException("Adapter silent during ignition wait");
                        }
                    } else {
                        silentCount = 0;
                        float v = parseVoltage(atr);
                        if (!Float.isNaN(v)) {
                            reading.batteryVolts = v;
                        }
                    }
                    reading.ecuAwake = false;
                    callback.onStateChanged(true, devName + " • Gyújtásra vár");
                    callback.onReading(copyReading(reading));
                    sleepInterruptible(IGNITION_WAIT_MS);
                    continue;
                }
            }

            if (rescanOilRequested) {
                rescanOilRequested = false;
                discoverOilSensor(link, reading);
                callback.onReading(copyReading(reading));
            }

            String suffix = useFrameCount1 ? "1" : "";
            String cmdRpmMap = "010C0B" + suffix;
            String cmdSpdLoadPed = "010D04" + pedalPid + suffix;
            String cmdRpm = "010C" + suffix;
            String cmdMap = "010B" + suffix;
            String cmdSpd = "010D" + suffix;
            String cmdLoad = "0104" + suffix;
            String cmdPed = "01" + pedalPid + suffix;

            if (!highSpeedMode) {
                boolean gotAny = pollFastRpmMap(link, reading, cmdRpmMap, cmdRpm, cmdMap);
                if (gotAny) {
                    silentCount = 0;
                    int bgStep = slowIdx++ % 4;
                    if (bgStep == 0) {
                        String spd = link.sendCommand(cmdSpd, 800L);
                        if (spd != null) decodeMode01Response(spd, reading);
                    } else if (bgStep == 1) {
                        pollSlowCoolantOrOil(link, reading, false);
                    } else if (bgStep == 2) {
                        pollSlowCoolantOrOil(link, reading, true);
                    } else {
                        String v = link.sendCommand("ATRV", 900L);
                        if (v != null) {
                            float bv = parseVoltage(v);
                            if (!Float.isNaN(bv)) reading.batteryVolts = bv;
                        }
                    }
                    updateThermalModel(reading);
                    callback.onReading(copyReading(reading));
                } else {
                    // Check if adapter itself is still alive via ATRV
                    String v = link.sendCommand("ATRV", 1000L);
                    if (v == null) {
                        silentCount++;
                        if (silentCount >= MAX_SILENT_COMMANDS) throw new IOException("Keepalive lost");
                    } else {
                        silentCount = 0;
                        float bv = parseVoltage(v);
                        if (!Float.isNaN(bv)) reading.batteryVolts = bv;
                        ecuCalibrated = false;
                        ecuAwake = false;
                        reading.ecuAwake = false;
                        reading.rpm = 0f;
                        reading.speedKmh = 0f;
                        reading.engineLoadPct = 0f;
                        reading.boostBar = Float.NaN;
                        callback.onReading(copyReading(reading));
                    }
                }
                sleepInterruptible(KEEPALIVE_INTERVAL_MS);
                continue;
            }

            // Full-speed 8-slot priority schedule tuned for Mondeo MK4 2.0 TDCi
            boolean anyOk = false;
            boolean anyNonNullReply = false;
            switch (slot % 8) {
                case 0:
                case 3:
                case 6: {
                    int res = pollFastRpmMapWithAlive(link, reading, cmdRpmMap, cmdRpm, cmdMap);
                    anyNonNullReply = (res >= 0);
                    anyOk = (res > 0);
                    break;
                }
                case 1: {
                    if (hasRailPid23 || hasRailPid22) {
                        String rCmd = (hasRailPid23 ? "0123" : "0122") + suffix;
                        String resp = link.sendCommand(rCmd, 900L);
                        anyNonNullReply = (resp != null);
                        anyOk = resp != null && decodeMode01Response(resp, reading);
                    } else {
                        int res = pollFastRpmMapWithAlive(link, reading, cmdRpmMap, cmdRpm, cmdMap);
                        anyNonNullReply = (res >= 0);
                        anyOk = (res > 0);
                    }
                    break;
                }
                case 4: {
                    if (healthTestFastRail && (hasRailPid23 || hasRailPid22)) {
                        String rCmd = (hasRailPid23 ? "0123" : "0122") + suffix;
                        String resp = link.sendCommand(rCmd, 900L);
                        anyNonNullReply = (resp != null);
                        anyOk = resp != null && decodeMode01Response(resp, reading);
                    } else if ((slot / 8) % 2 == 0 && hasMafPid10) {
                        String resp = link.sendCommand("0110" + suffix, 900L);
                        anyNonNullReply = (resp != null);
                        anyOk = resp != null && decodeMode01Response(resp, reading);
                    } else {
                        int res = pollFastRpmMapWithAlive(link, reading, cmdRpmMap, cmdRpm, cmdMap);
                        anyNonNullReply = (res >= 0);
                        anyOk = (res > 0);
                    }
                    break;
                }
                case 2:
                case 5: {
                    int res = pollFastSpdLoadPedWithAlive(link, reading, cmdSpdLoadPed, cmdSpd, cmdLoad, cmdPed);
                    anyNonNullReply = (res >= 0);
                    anyOk = (res > 0);
                    break;
                }
                case 7: {
                    int res = pollSlowSlotWithAlive(link, reading, slowIdx++, baroRotation);
                    if (slowIdx % 8 == 0) baroRotation++;
                    anyNonNullReply = (res >= 0);
                    anyOk = (res > 0);
                    break;
                }
            }

            if (anyNonNullReply) {
                silentCount = 0;
            } else {
                silentCount++;
                if (silentCount >= MAX_SILENT_COMMANDS) {
                    throw new IOException("Too many silent replies from adapter");
                }
            }

            if (anyOk) {
                updateThermalModel(reading);
                recordSampleRate();
                reading.sampleHz = currentHz;
                reading.avgRttMs = link.getAvgRttMs();
                callback.onReading(copyReading(reading));
            } else if (slot % 16 == 15) {
                // ECU probably went to sleep (key turned off): revert cleanly to wait state
                ecuCalibrated = false;
                ecuAwake = false;
                reading.ecuAwake = false;
                reading.rpm = 0f;
                reading.speedKmh = 0f;
                reading.engineLoadPct = 0f;
                reading.boostBar = Float.NaN;
                currentHz = 0f;
                callback.onStateChanged(true, devName + " • Gyújtásra vár");
                callback.onReading(copyReading(reading));
            }

            slot++;
        }
    }

    private boolean probeEcuProtocol(ObdTransport.Link link) throws IOException {
        // Fast CAN 11/500 lock first (Ford Mondeo MK4)
        link.sendCommand("ATSP6", 1000L);
        String rpmTest = link.sendCommand("010C", 2000L);
        if (hasValidHex(rpmTest, "410C")) {
            protocolName = "CAN 11/500 (SP6)";
            return true;
        }
        // Fallback: auto protocol search
        link.sendCommand("ATSP0", 1000L);
        String sup = link.sendCommand("0100", 5000L);
        if (sup != null && (hasValidHex(sup, "4100") || hasValidHex(link.sendCommand("010C", 2500L), "410C"))) {
            String dp = link.sendCommand("ATDP", 1000L);
            protocolName = dp != null ? cleanSingleLine(dp.replace("AUTO,", ""), 24) : "AUTO";
            return true;
        }
        return false;
    }

    private void calibrateFastCan(ObdTransport.Link link) throws IOException {
        // Direct Ford PCM addressing (7E0 -> 7E8)
        useDirectHeader7E0 = false;
        useRxFilter7E8 = false;
        String shResp = link.sendCommand("ATSH7E0", 1000L);
        if (shResp != null && !shResp.contains("?")) {
            String craResp = link.sendCommand("ATCRA7E8", 1000L);
            if (craResp != null && !craResp.contains("?")) {
                if (hasValidHex(link.sendCommand("010C", 1500L), "410C")) {
                    useDirectHeader7E0 = true;
                    useRxFilter7E8 = true;
                } else {
                    link.sendCommand("ATCRA", 800L);
                }
            }
            if (!useDirectHeader7E0) {
                if (hasValidHex(link.sendCommand("010C", 1500L), "410C")) {
                    useDirectHeader7E0 = true;
                } else {
                    link.sendCommand("ATDF", 800L);
                }
            }
        }

        // Aggressive adaptive timing + lowest stable ATST
        String atat = link.sendCommand("ATAT2", 800L);
        hasAtat2 = atat != null && !atat.contains("?");

        String[] timeoutCandidates = {"0C", "12", "19"};
        fastTimeoutHex = "19";
        for (String hex : timeoutCandidates) {
            link.sendCommand("ATST" + hex, 800L);
            String t1 = link.sendCommand("010C", 1200L);
            String t2 = link.sendCommand("010C", 1200L);
            if (hasValidHex(t1, "410C") && hasValidHex(t2, "410C")) {
                fastTimeoutHex = hex;
                break;
            }
        }
        link.sendCommand("ATST" + fastTimeoutHex, 800L);

        // Response-count suffix "1" probe
        String fc1 = link.sendCommand("010C1", 1200L);
        useFrameCount1 = fc1 != null && !fc1.contains("?") && hasValidHex(fc1, "410C");

        // Pedal / throttle PID probe (diesel TDCi prefers 015A or 0149 over intake flap 0111)
        pedalPid = "11";
        for (String pid : new String[]{"5A", "11", "49"}) {
            String cmd = useFrameCount1 ? ("01" + pid + "1") : ("01" + pid);
            if (hasValidHex(link.sendCommand(cmd, 1200L), "41" + pid)) {
                pedalPid = pid;
                break;
            }
        }

        // Single-CAN-frame multi-PID batch probes
        Reading testR = new Reading();
        String b1 = link.sendCommand(useFrameCount1 ? "010C0B1" : "010C0B", 1200L);
        if (b1 != null && !b1.contains("?")) {
            decodeMode01Response(b1, testR);
            batchRpmMap = !Float.isNaN(testR.rpm) && !Float.isNaN(testR.mapKpa);
        } else {
            batchRpmMap = false;
        }

        Reading testR2 = new Reading();
        String b2 = link.sendCommand("010D04" + pedalPid + (useFrameCount1 ? "1" : ""), 1200L);
        if (b2 != null && !b2.contains("?")) {
            decodeMode01Response(b2, testR2);
            batchSpdLoadThr = !Float.isNaN(testR2.speedKmh) && !Float.isNaN(testR2.engineLoadPct);
        } else {
            batchSpdLoadThr = false;
        }

        // Probe 2.0 TDCi extended PIDs (Common-Rail pressure, MAF, EGR, PCM Voltage)
        String sfx = useFrameCount1 ? "1" : "";
        hasRailPid23 = hasValidHex(link.sendCommand("0123" + sfx, 1100L), "4123");
        hasRailPid22 = !hasRailPid23 && hasValidHex(link.sendCommand("0122" + sfx, 1100L), "4122");
        hasMafPid10 = hasValidHex(link.sendCommand("0110" + sfx, 1100L), "4110");
        hasEgrPid2C = hasValidHex(link.sendCommand("012C" + sfx, 1100L), "412C");
        hasEcuVoltPid42 = hasValidHex(link.sendCommand("0142" + sfx, 1100L), "4142");
    }

    private void discoverOilSensor(ObdTransport.Link link, Reading reading) throws IOException {
        activeOilSensor = null;
        StringBuilder log = new StringBuilder();

        link.sendCommand("ATST1E", 800L);
        if (!useDirectHeader7E0) {
            link.sendCommand("ATSH7E0", 800L);
        }

        String cltResp = link.sendCommand("0105", 1500L);
        if (cltResp != null) decodeMode01Response(cltResp, reading);
        String iatResp = link.sendCommand("010F", 1500L);
        if (iatResp != null) decodeMode01Response(iatResp, reading);

        String customPid = Prefs.getCustomOilPid(appContext);
        if (customPid.length() == 6 && (customPid.startsWith("22") || customPid.startsWith("01"))) {
            String prefix = (customPid.startsWith("22") ? "62" : "41") + customPid.substring(2);
            String raw = link.sendCommand(customPid, 1800L);
            float val = decodeOilCandidate(raw, prefix, customPid.startsWith("22") ? 1 : 0);
            log.append(customPid).append(" (egyedi): ").append(shortRaw(raw));
            if (!Float.isNaN(val) && val >= -30f && val <= 165f) {
                OilProbeCandidate custom = new OilProbeCandidate(
                        customPid, prefix, "Egyedi (" + customPid + ")", customPid.startsWith("22"), false,
                        customPid.startsWith("22") ? 1 : 0);
                activeOilSensor = custom;
                reading.oilTempC = val;
                reading.hasPhysicalOilSensor = true;
                reading.oilSourceLabel = custom.label;
                log.append("  => OK ").append(Math.round(val)).append("°C\n");
            } else {
                log.append('\n');
            }
        }

        if (activeOilSensor == null) {
            for (OilProbeCandidate cand : OIL_CANDIDATES) {
                String raw = link.sendCommand(cand.cmd, 1500L);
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
            link.sendCommand("ATDF", 800L);
        }
        link.sendCommand("ATST" + fastTimeoutHex, 800L);

        if (activeOilSensor == null) {
            reading.hasPhysicalOilSensor = false;
            reading.oilSourceLabel = Prefs.OIL_MODE_SENSOR_ONLY.equals(Prefs.getOilMode(appContext))
                    ? "Nincs szenzor" : "Motorhő modell";
            updateThermalModel(reading);
        }
        lastPidDiagLog = log.toString().trim();
    }

    private boolean pollFastRpmMap(ObdTransport.Link link, Reading r,
                                   String cmdBatch, String cmdRpm, String cmdMap) throws IOException {
        return pollFastRpmMapWithAlive(link, r, cmdBatch, cmdRpm, cmdMap) > 0;
    }

    /** Returns -1 = silent/null, 0 = adapter answered (e.g. NO DATA), 1 = decoded PID */
    private int pollFastRpmMapWithAlive(ObdTransport.Link link, Reading r,
                                        String cmdBatch, String cmdRpm, String cmdMap) throws IOException {
        if (batchRpmMap) {
            String resp = link.sendCommand(cmdBatch, 900L);
            if (resp == null) return -1;
            return decodeMode01Response(resp, r) ? 1 : 0;
        }
        String r1 = link.sendCommand(cmdRpm, 900L);
        if (r1 == null) return -1;
        boolean ok1 = decodeMode01Response(r1, r);
        if (ok1 && highSpeedMode) {
            recordSampleRate();
            r.sampleHz = currentHz;
            r.avgRttMs = link.getAvgRttMs();
            callback.onReading(copyReading(r));
        }
        String r2 = link.sendCommand(cmdMap, 900L);
        boolean ok2 = r2 != null && decodeMode01Response(r2, r);
        return (ok1 || ok2) ? 1 : 0;
    }

    private int pollFastSpdLoadPedWithAlive(ObdTransport.Link link, Reading r,
                                            String cmdBatch, String cmdSpd, String cmdLoad, String cmdPed) throws IOException {
        if (batchSpdLoadThr) {
            String resp = link.sendCommand(cmdBatch, 900L);
            if (resp == null) return -1;
            return decodeMode01Response(resp, r) ? 1 : 0;
        }
        String s1 = link.sendCommand(cmdSpd, 900L);
        String s2 = link.sendCommand(cmdLoad, 900L);
        String s3 = link.sendCommand(cmdPed, 900L);
        if (s1 == null && s2 == null && s3 == null) return -1;
        boolean ok = (s1 != null && decodeMode01Response(s1, r))
                | (s2 != null && decodeMode01Response(s2, r))
                | (s3 != null && decodeMode01Response(s3, r));
        return ok ? 1 : 0;
    }

    private int pollSlowSlotWithAlive(ObdTransport.Link link, Reading r, int slowIdx, int baroRot) throws IOException {
        int step = slowIdx % 8;
        if (step == 0 || step == 2) {
            return pollSlowCoolantOrOil(link, r, step == 0);
        }
        String sfx = useFrameCount1 ? "1" : "";
        String cmd;
        if (step == 1) cmd = "0105" + sfx;
        else if (step == 3) cmd = "010F" + sfx;
        else if (step == 4) {
            if (hasEgrPid2C) {
                String e1 = link.sendCommand("012C" + sfx, 950L);
                String e2 = link.sendCommand("012D" + sfx, 950L);
                if (e1 == null && e2 == null) return -1;
                boolean ok = (e1 != null && decodeMode01Response(e1, r))
                        | (e2 != null && decodeMode01Response(e2, r));
                return ok ? 1 : 0;
            }
            cmd = "012F" + sfx;
        } else if (step == 5) {
            if (hasMafPid10) cmd = "0110" + sfx;
            else cmd = "012F" + sfx;
        } else if (step == 6) {
            if (baroRot % 5 == 1) cmd = "0133" + sfx;
            else cmd = "012F" + sfx;
        } else {
            if (hasEcuVoltPid42 && (baroRot % 2 == 0)) {
                String resp = link.sendCommand("0142" + sfx, 950L);
                if (resp != null && decodeMode01Response(resp, r)) {
                    return 1;
                }
            }
            String resp = link.sendCommand("ATRV", 1000L);
            if (resp == null) return -1;
            float v = parseVoltage(resp);
            if (!Float.isNaN(v)) {
                r.batteryVolts = v;
                return 1;
            }
            return 0;
        }
        String resp = link.sendCommand(cmd, 1000L);
        if (resp == null) return -1;
        return decodeMode01Response(resp, r) ? 1 : 0;
    }

    private DtcScanResult executeDtcScan(ObdTransport.Link link) throws IOException {
        link.sendCommand("ATAT1", 800L);
        link.sendCommand("ATST64", 800L);
        link.sendCommand("ATCRA", 800L);
        link.sendCommand("ATH0", 800L);

        boolean milOn = false;
        int ecuReported = 0;
        LinkedHashMap<String, Boolean> codeMap = new LinkedHashMap<>();

        try {
            link.sendCommand("ATSH7E0", 800L);
            String stResp = link.sendCommand("0101", 1800L);
            if (stResp != null) {
                String hex = stripHex(stResp.toUpperCase(Locale.ROOT));
                int idx = hex.indexOf("4101");
                if (idx >= 0 && hex.length() >= idx + 6) {
                    int b0 = Integer.parseInt(hex.substring(idx + 4, idx + 6), 16);
                    milOn = (b0 & 0x80) != 0;
                    ecuReported = b0 & 0x7F;
                }
            }

            boolean isCan = protocolName.toUpperCase(Locale.ROOT).contains("CAN");
            // Stored DTCs (Mode 03 -> 43) direct PCM + functional
            parseDtcResponseInto(link.sendCommand("03", 2500L), "43", isCan, false, codeMap);
            // Pending DTCs (Mode 07 -> 47) direct PCM
            parseDtcResponseInto(link.sendCommand("07", 2500L), "47", isCan, true, codeMap);

            // Functional query to catch additional emissions/TCM modules
            link.sendCommand("ATDF", 800L);
            parseDtcResponseInto(link.sendCommand("03", 2500L), "43", isCan, false, codeMap);
            parseDtcResponseInto(link.sendCommand("07", 2500L), "47", isCan, true, codeMap);
        } finally {
            restoreFastCanState(link);
        }

        List<RawDtc> list = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : codeMap.entrySet()) {
            list.add(new RawDtc(e.getKey(), Boolean.TRUE.equals(e.getValue())));
        }
        String msg = list.isEmpty()
                ? "A motorvezérlő hibamentes."
                : String.format(Locale.US, "%d hibakód beolvasva.", list.size());
        return new DtcScanResult(true, milOn, ecuReported, list, msg);
    }

    private boolean executeDtcClear(ObdTransport.Link link) throws IOException {
        link.sendCommand("ATAT1", 800L);
        link.sendCommand("ATST64", 800L);
        link.sendCommand("ATCRA", 800L);
        boolean ok = false;
        try {
            link.sendCommand("ATDF", 800L);
            String r1 = link.sendCommand("04", 2500L);
            if (r1 != null && (stripHex(r1.toUpperCase(Locale.ROOT)).contains("44")
                    || r1.toUpperCase(Locale.ROOT).contains("OK"))) {
                ok = true;
            }
            link.sendCommand("ATSH7E0", 800L);
            String r2 = link.sendCommand("04", 2500L);
            if (r2 != null && (stripHex(r2.toUpperCase(Locale.ROOT)).contains("44")
                    || r2.toUpperCase(Locale.ROOT).contains("OK"))) {
                ok = true;
            }
        } finally {
            restoreFastCanState(link);
        }
        return ok;
    }

    private void restoreFastCanState(ObdTransport.Link link) throws IOException {
        link.sendCommand(useDirectHeader7E0 ? "ATSH7E0" : "ATDF", 800L);
        link.sendCommand(useRxFilter7E8 ? "ATCRA7E8" : "ATCRA", 800L);
        link.sendCommand(hasAtat2 ? "ATAT2" : "ATAT1", 800L);
        link.sendCommand("ATST" + fastTimeoutHex, 800L);
    }

    private static void parseDtcResponseInto(String raw, String svcPrefix, boolean isCan,
                                             boolean pending, Map<String, Boolean> out) {
        if (raw == null) return;
        String up = raw.toUpperCase(Locale.ROOT);
        if (up.contains("NO DATA") || up.contains("UNABLE TO CONNECT") || up.contains("STOPPED")) {
            return;
        }
        String[] rawLines = up.split("[\\r\\n]+");
        StringBuilder multiframe = new StringBuilder();
        boolean sawIsoTpFrames = false;

        for (String ln : rawLines) {
            String t = ln.trim();
            if (t.isEmpty() || t.startsWith("SEARCHING") || t.startsWith("OK")) continue;
            // Handle ISO 15765-4 multi-frame indexed lines: "0: 43 03 02 99 ..." / "1: 04 90 ..."
            if (t.length() >= 2 && t.charAt(1) == ':' && Character.isDigit(t.charAt(0))) {
                sawIsoTpFrames = true;
                multiframe.append(stripHex(t.substring(2)));
                continue;
            }
            // Also handle pure hex length line before frame 0: e.g. "00A"
            if (t.length() == 3 && stripHex(t).length() == 3 && rawLines.length > 1) {
                sawIsoTpFrames = true;
                continue;
            }
            if (!sawIsoTpFrames) {
                decodeDtcHexSegment(stripHex(t), svcPrefix, isCan, pending, out);
            }
        }
        if (sawIsoTpFrames && multiframe.length() > 0) {
            decodeDtcHexSegment(multiframe.toString(), svcPrefix, true, pending, out);
        }
    }

    private static void decodeDtcHexSegment(String hex, String svcPrefix, boolean isCan,
                                            boolean pending, Map<String, Boolean> out) {
        int idx = hex.indexOf(svcPrefix);
        if (idx < 0 || idx + 2 > hex.length()) return;
        String payload = hex.substring(idx + svcPrefix.length());
        // Check if payload starts with 1-byte DTC count (CAN ISO 15765-4 standard)
        if (isCan || (payload.length() % 4 == 2)) {
            if (payload.length() < 2) return;
            payload = payload.substring(2);
        }
        for (int i = 0; i + 4 <= payload.length(); i += 4) {
            try {
                int w = Integer.parseInt(payload.substring(i, i + 4), 16);
                if (w == 0x0000 || w == 0xFFFF) continue;
                char sys = "PCBU".charAt((w >> 14) & 0x03);
                int digit2 = (w >> 12) & 0x03;
                int rest = w & 0x0FFF;
                String code = String.format(Locale.ROOT, "%c%d%03X", sys, digit2, rest);
                if (!out.containsKey(code) || !pending) {
                    out.put(code, pending);
                }
            } catch (NumberFormatException ignored) {
                break;
            }
        }
    }

    private int pollSlowCoolantOrOil(ObdTransport.Link link, Reading r, boolean preferOil) throws IOException {
        OilProbeCandidate oil = activeOilSensor;
        if (preferOil && oil != null) {
            if (oil.isMode22 && !useDirectHeader7E0) link.sendCommand("ATSH7E0", 600L);
            String raw = link.sendCommand(oil.cmd, 1100L);
            if (oil.isMode22 && !useDirectHeader7E0) link.sendCommand("ATDF", 600L);
            if (raw == null) return -1;
            float val = decodeOilCandidate(raw, oil.prefix, oil.decoderKind);
            if (!Float.isNaN(val) && val >= -30f && val <= 165f) {
                r.oilTempC = val;
                r.hasPhysicalOilSensor = true;
                r.oilSourceLabel = oil.label;
                return 1;
            }
            return 0;
        }
        String resp = link.sendCommand(useFrameCount1 ? "01051" : "0105", 1000L);
        if (resp == null) return -1;
        return decodeMode01Response(resp, r) ? 1 : 0;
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
                    } else if (pid.equals("10")) {
                        if (pos + 4 > hex.length()) break;
                        int val = Integer.parseInt(hex.substring(pos, pos + 4), 16);
                        pos += 4;
                        float maf = val / 100.0f;
                        if (maf >= 0f && maf <= 500f) {
                            r.mafGs = maf;
                            decodedAny = true;
                        }
                    } else if (pid.equals("22")) {
                        if (pos + 4 > hex.length()) break;
                        int val = Integer.parseInt(hex.substring(pos, pos + 4), 16);
                        pos += 4;
                        float bar = val * 0.00079f;
                        if (bar >= 0f && bar <= 3000f) {
                            r.railPressureBar = bar;
                            decodedAny = true;
                        }
                    } else if (pid.equals("23")) {
                        if (pos + 4 > hex.length()) break;
                        int val = Integer.parseInt(hex.substring(pos, pos + 4), 16);
                        pos += 4;
                        float bar = val * 0.1f;
                        if (bar >= 0f && bar <= 2800f) {
                            r.railPressureBar = bar;
                            decodedAny = true;
                        }
                    } else if (pid.equals("2C")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.egrPct = (a * 100.0f) / 255.0f;
                        decodedAny = true;
                    } else if (pid.equals("2D")) {
                        if (pos + 2 > hex.length()) break;
                        int a = Integer.parseInt(hex.substring(pos, pos + 2), 16);
                        pos += 2;
                        r.egrErrPct = ((a - 128) * 100.0f) / 128.0f;
                        decodedAny = true;
                    } else if (pid.equals("42")) {
                        if (pos + 4 > hex.length()) break;
                        int val = Integer.parseInt(hex.substring(pos, pos + 4), 16);
                        pos += 4;
                        float v = val / 1000.0f;
                        if (v >= 5.0f && v <= 20.0f) {
                            r.ecuVolts = v;
                            if (Float.isNaN(r.batteryVolts)) {
                                r.batteryVolts = v;
                            }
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
                        break;
                    }
                } catch (NumberFormatException e) {
                    break;
                }
            }
            if (decodedAny) {
                break;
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
                    if (a > 0 && a < 255) return a - 40.0f;
                } else if (decoderKind == 1) {
                    if (data.length() >= 4) {
                        int v = Integer.parseInt(data.substring(0, 4), 16);
                        if (v != 0 && v != 0xFFFF) return (v / 100.0f) - 40.0f;
                    } else if (data.length() >= 2) {
                        int a = Integer.parseInt(data.substring(0, 2), 16);
                        if (a > 0 && a < 255) return a - 40.0f;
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
                if (v >= 5.0f && v <= 20.0f) return v;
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
        c.ecuVolts = s.ecuVolts;
        c.railPressureBar = s.railPressureBar;
        c.mafGs = s.mafGs;
        c.egrPct = s.egrPct;
        c.egrErrPct = s.egrErrPct;
        c.engineLoadPct = s.engineLoadPct;
        c.intakeTempC = s.intakeTempC;
        c.throttlePct = s.throttlePct;
        c.fuelPct = s.fuelPct;
        c.protocol = s.protocol;
        c.adapterName = s.adapterName;
        c.transportLabel = s.transportLabel;
        c.oilSourceLabel = s.oilSourceLabel;
        c.hasPhysicalOilSensor = s.hasPhysicalOilSensor;
        c.ecuAwake = s.ecuAwake;
        c.sampleHz = s.sampleHz;
        c.avgRttMs = s.avgRttMs;
        return c;
    }

    private void sleepInterruptible(long ms) {
        synchronized (wakeLock) {
            if (!running) return;
            try {
                wakeLock.wait(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
