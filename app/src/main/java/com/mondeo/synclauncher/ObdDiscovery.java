package com.mondeo.synclauncher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-source OBD2 adapter discovery for Ossuret S6 (QF001 / ROCO K706) head units.
 * Discovers OBD|| / OBDII / YMOBD B02-V adapters from:
 *   1) Saved MAC address
 *   2) QF001 external Bluetooth property (persist.sys.qf.bt.obd.devices / sys.qf.bt.obd.devices)
 *   3) Android bonded devices (including unnamed/non-audio devices & pipe-char names like "OBD||")
 *   4) Concurrent Classic Discovery + BLE active scan
 */
public final class ObdDiscovery {
    public static final String PROP_QF_OBD_PERSIST = "persist.sys.qf.bt.obd.devices";
    public static final String PROP_QF_OBD_SYS = "sys.qf.bt.obd.devices";

    private static final Pattern MAC_COLON_PATTERN =
            Pattern.compile("([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})");
    private static final Pattern MAC_BARE_PATTERN =
            Pattern.compile("(?<![0-9A-Fa-f])([0-9A-Fa-f]{12})(?![0-9A-Fa-f])");

    private static final String[] OBD_KEYWORDS = {
            "ymobd", "ymiot", "b02", "obd", "elm", "v-link", "vlink", "vgate",
            "viecar", "konnwei", "carista", "ios-vlink", "icar", "foxwell",
            "ancel", "scan", "chx", "cbt", "obdll"
    };

    public static final class Candidate {
        public final BluetoothDevice device;
        public final String address;
        public final String name;
        public final String sourceTag;
        public final boolean isBleHint;
        public final int score;

        Candidate(BluetoothDevice device, String address, String name, String sourceTag, boolean isBleHint, int score) {
            this.device = device;
            this.address = address;
            this.name = name;
            this.sourceTag = sourceTag;
            this.isBleHint = isBleHint;
            this.score = score;
        }
    }

    private ObdDiscovery() {
    }

    public static boolean hasConnectPermission(Context context) {
        if (Build.VERSION.SDK_INT < 31) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasScanPermission(Context context) {
        if (Build.VERSION.SDK_INT >= 31) {
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                    == PackageManager.PERMISSION_GRANTED
                    && hasConnectPermission(context);
        }
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static String[] getMissingPermissions(Context context) {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN);
            }
        } else {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED
                    && context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
        }
        return missing.toArray(new String[0]);
    }

    public static BluetoothAdapter getAdapter(Context context) {
        try {
            BluetoothManager mgr = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            if (mgr != null && mgr.getAdapter() != null) {
                return mgr.getAdapter();
            }
        } catch (Throwable ignored) {
        }
        return BluetoothAdapter.getDefaultAdapter();
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    public static boolean ensureBluetoothEnabled(Context context, long waitMs) {
        BluetoothAdapter adapter = getAdapter(context);
        if (adapter == null) {
            return false;
        }
        if (adapter.isEnabled()) {
            return true;
        }
        if (!hasConnectPermission(context)) {
            return false;
        }
        try {
            adapter.enable();
        } catch (Throwable ignored) {
        }
        long deadline = SystemClock.elapsedRealtime() + waitMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (adapter.isEnabled()) {
                try {
                    Thread.sleep(800L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return true;
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return adapter.isEnabled();
            }
        }
        return adapter.isEnabled();
    }

    /**
     * Normalizes device names so "OBD||", "OBDII", fullwidth "ＯＢＤⅡ", "OBD-II" all match cleanly.
     */
    public static String normalizeName(String raw) {
        if (raw == null) {
            return "";
        }
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        return nfkc.toLowerCase(Locale.ROOT)
                .replace('|', 'i')
                .replace('l', 'l')
                .replace('!', 'i')
                .replaceAll("[\\s_\\-]+", "");
    }

    public static boolean isObdName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return false;
        }
        String low = name.toLowerCase(Locale.ROOT);
        String norm = normalizeName(name);
        for (String kw : OBD_KEYWORDS) {
            if (low.contains(kw) || norm.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static int scoreName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return 10;
        }
        String norm = normalizeName(name);
        if (norm.contains("ymobd") || norm.contains("b02") || norm.contains("ymiot")) {
            return 100;
        }
        if (norm.contains("obdii") || norm.contains("obd2") || norm.contains("obd")) {
            return 90;
        }
        if (norm.contains("elm327") || norm.contains("elm") || norm.contains("vgate") || norm.contains("vlink")) {
            return 85;
        }
        if (isObdName(name)) {
            return 75;
        }
        return 5;
    }

    public static String readQfObdProp() {
        String p1 = QfMcuBridge.getProp(PROP_QF_OBD_PERSIST, "");
        String p2 = QfMcuBridge.getProp(PROP_QF_OBD_SYS, "");
        if (p1 == null) p1 = "";
        if (p2 == null) p2 = "";
        String combined = (p1 + "," + p2).trim();
        return combined.equals(",") ? "" : combined;
    }

    public static String normalizeMac(String raw) {
        if (raw == null) return null;
        String hex = raw.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
        if (hex.length() != 12) return null;
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(hex, i, i + 2);
        }
        return sb.toString();
    }

    public static List<String> extractMacs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        Matcher mc = MAC_COLON_PATTERN.matcher(raw);
        while (mc.find()) {
            String m = normalizeMac(mc.group(1));
            if (m != null && !out.contains(m)) out.add(m);
        }
        Matcher mb = MAC_BARE_PATTERN.matcher(raw);
        while (mb.find()) {
            String m = normalizeMac(mb.group(1));
            if (m != null && !out.contains(m)) out.add(m);
        }
        return out;
    }

    @SuppressLint("MissingPermission")
    public static String safeDeviceName(BluetoothDevice d) {
        if (d == null) return "";
        try {
            String n = d.getName();
            return n != null ? n.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    @SuppressLint("MissingPermission")
    public static boolean isBleOnlyDevice(BluetoothDevice d) {
        if (d == null) return false;
        try {
            return d.getType() == BluetoothDevice.DEVICE_TYPE_LE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    private static boolean isExcludedMajorClass(BluetoothDevice d) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            if (bc == null) return false;
            int major = bc.getMajorDeviceClass();
            return major == BluetoothClass.Device.Major.PHONE
                    || major == BluetoothClass.Device.Major.AUDIO_VIDEO
                    || major == BluetoothClass.Device.Major.WEARABLE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Collects deduplicated OBD2 candidates from all 4 sources in priority order.
     * Note: If allowLiveScan is true, blocks up to ~5.5 s running Classic + BLE discovery.
     */
    @SuppressLint("MissingPermission")
    public static List<Candidate> collectCandidates(Context context, boolean allowLiveScan) {
        BluetoothAdapter adapter = getAdapter(context);
        if (adapter == null || !hasConnectPermission(context)) {
            return Collections.emptyList();
        }
        Map<String, Candidate> byMac = new LinkedHashMap<>();

        // 1) Saved MAC address (if Fixed-MAC lock is enabled, return ONLY this device!)
        String savedMac = normalizeMac(Prefs.getObdBtAddress(context));
        if (savedMac != null) {
            boolean locked = Prefs.isObdMacLocked(context);
            try {
                BluetoothDevice dev = adapter.getRemoteDevice(savedMac);
                String name = safeDeviceName(dev);
                if (name.isEmpty()) {
                    name = Prefs.getObdBtName(context);
                }
                if (name.isEmpty()) {
                    name = savedMac;
                }
                Candidate saved = new Candidate(dev, savedMac, name,
                        locked ? "Fix MAC" : "Mentett", isBleOnlyDevice(dev), 120);
                if (locked) {
                    return Collections.singletonList(saved);
                }
                byMac.put(savedMac, saved);
            } catch (Throwable ignored) {
                if (locked) {
                    return Collections.emptyList();
                }
            }
        }

        // 2) QF001 external Bluetooth property (paired in stock com.qf.bluetooth app)
        for (String mac : extractMacs(readQfObdProp())) {
            if (byMac.containsKey(mac)) continue;
            try {
                BluetoothDevice dev = adapter.getRemoteDevice(mac);
                String name = safeDeviceName(dev);
                if (name.isEmpty()) name = "OBD (" + mac.substring(9) + ")";
                byMac.put(mac, new Candidate(dev, mac, name, "QF-BT", isBleOnlyDevice(dev), 110));
            } catch (Throwable ignored) {
            }
        }

        // 3) Android bonded devices (OBD-matching names first, then non-phone/audio fallback)
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                List<Candidate> obdBonded = new ArrayList<>();
                List<Candidate> otherBonded = new ArrayList<>();
                for (BluetoothDevice dev : bonded) {
                    String mac = normalizeMac(dev.getAddress());
                    if (mac == null || byMac.containsKey(mac)) continue;
                    String name = safeDeviceName(dev);
                    int score = scoreName(name);
                    String disp = name.isEmpty() ? mac : name;
                    Candidate c = new Candidate(dev, mac, disp, "Párosított", isBleOnlyDevice(dev), score);
                    if (isObdName(name)) {
                        obdBonded.add(c);
                    } else if (!isExcludedMajorClass(dev)) {
                        otherBonded.add(c);
                    }
                }
                obdBonded.sort((a, b) -> Integer.compare(b.score, a.score));
                for (Candidate c : obdBonded) byMac.put(c.address, c);
                for (Candidate c : otherBonded) byMac.put(c.address, c);
            }
        } catch (Throwable ignored) {
        }

        // 4) Optional live Classic + BLE scan
        if (allowLiveScan && hasScanPermission(context)) {
            List<Candidate> live = scanNearby(context, 5500L);
            for (Candidate c : live) {
                if (!byMac.containsKey(c.address)) {
                    byMac.put(c.address, c);
                }
            }
        }

        return new ArrayList<>(byMac.values());
    }

    /**
     * Runs concurrent Classic Bluetooth Discovery + BLE Scan for up to durationMs.
     * Finishes early if a high-confidence OBD|| / OBDII / YMOBD device is spotted.
     * Must NOT be called on the main thread.
     */
    @SuppressLint("MissingPermission")
    public static List<Candidate> scanNearby(Context context, long durationMs) {
        BluetoothAdapter adapter = getAdapter(context);
        if (adapter == null || !adapter.isEnabled() || !hasScanPermission(context)) {
            return Collections.emptyList();
        }

        final Map<String, Candidate> found = new LinkedHashMap<>();
        final Object lock = new Object();
        final long[] firstObdFoundMs = {0L};

        BroadcastReceiver classicRx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (dev == null) return;
                String mac = normalizeMac(dev.getAddress());
                if (mac == null) return;
                String name = safeDeviceName(dev);
                if (name.isEmpty()) {
                    String extra = intent.getStringExtra(BluetoothDevice.EXTRA_NAME);
                    if (extra != null) name = extra.trim();
                }
                if (isExcludedMajorClass(dev) && !isObdName(name)) return;
                int score = scoreName(name);
                boolean isObd = isObdName(name);
                String disp = name.isEmpty() ? mac : name;
                synchronized (lock) {
                    if (!found.containsKey(mac) || (score > found.get(mac).score)) {
                        found.put(mac, new Candidate(dev, mac, disp, "Közelben", isBleOnlyDevice(dev), score));
                    }
                    if (isObd && firstObdFoundMs[0] == 0L) {
                        firstObdFoundMs[0] = SystemClock.elapsedRealtime();
                    }
                }
            }
        };

        BluetoothLeScanner leScanner = null;
        ScanCallback bleCb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (result == null || result.getDevice() == null) return;
                BluetoothDevice dev = result.getDevice();
                String mac = normalizeMac(dev.getAddress());
                if (mac == null) return;
                String name = safeDeviceName(dev);
                if (name.isEmpty() && result.getScanRecord() != null) {
                    String rn = result.getScanRecord().getDeviceName();
                    if (rn != null) name = rn.trim();
                }
                if (name.isEmpty() && !isObdName(name)) {
                    return; // Skip anonymous BLE beacons to keep list clean
                }
                int score = scoreName(name);
                boolean isObd = isObdName(name);
                synchronized (lock) {
                    Candidate prev = found.get(mac);
                    if (prev == null || score > prev.score) {
                        found.put(mac, new Candidate(dev, mac, name, "BLE", true, score));
                    }
                    if (isObd && firstObdFoundMs[0] == 0L) {
                        firstObdFoundMs[0] = SystemClock.elapsedRealtime();
                    }
                }
            }
        };

        boolean rxRegistered = false;
        try {
            IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            if (Build.VERSION.SDK_INT >= 33) {
                context.getApplicationContext().registerReceiver(classicRx, f, Context.RECEIVER_EXPORTED);
            } else {
                context.getApplicationContext().registerReceiver(classicRx, f);
            }
            rxRegistered = true;
        } catch (Throwable ignored) {
        }

        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
            adapter.startDiscovery();
        } catch (Throwable ignored) {
        }

        try {
            leScanner = adapter.getBluetoothLeScanner();
            if (leScanner != null) {
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build();
                leScanner.startScan(null, settings, bleCb);
            }
        } catch (Throwable ignored) {
            leScanner = null;
        }

        long start = SystemClock.elapsedRealtime();
        while (SystemClock.elapsedRealtime() - start < durationMs) {
            if (Thread.currentThread().isInterrupted()) break;
            synchronized (lock) {
                if (firstObdFoundMs[0] > 0L && SystemClock.elapsedRealtime() - firstObdFoundMs[0] >= 1500L) {
                    break;
                }
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        try {
            if (leScanner != null) leScanner.stopScan(bleCb);
        } catch (Throwable ignored) {
        }
        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
        } catch (Throwable ignored) {
        }
        if (rxRegistered) {
            try {
                context.getApplicationContext().unregisterReceiver(classicRx);
            } catch (Throwable ignored) {
            }
        }

        List<Candidate> result;
        synchronized (lock) {
            result = new ArrayList<>(found.values());
        }
        result.sort((a, b) -> Integer.compare(b.score, a.score));
        return result;
    }
}
