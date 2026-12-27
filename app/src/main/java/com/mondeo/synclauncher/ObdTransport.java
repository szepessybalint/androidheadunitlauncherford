package com.mondeo.synclauncher;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Multi-transport OBD2 connector supporting:
 *   0: Classic Secure SPP (00001101-...)
 *   1: Classic Insecure SPP (00001101-...)
 *   2: Classic Raw RFCOMM Channel 1 (reflection fallback)
 *   3: Classic Raw RFCOMM Channel 2 (reflection fallback)
 *   4: BLE GATT Transparent UART (auto-discovers 18F0/2AF0-2AF1, FFE0/FFE1, FFF0/FFF1, or any Notify+Write pair)
 *
 * Uses a non-destructive PromptStreamReader so command timeouts return partial text
 * without killing the Bluetooth socket/GATT link.
 */
public final class ObdTransport {
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB");

    private static final long CONNECT_TIMEOUT_MS = 7000L;
    private static final long FAST_SINGLE_CONNECT_TIMEOUT_MS = 4500L;
    private static final long CHANNEL_SETTLE_MS = 400L;

    public interface Link {
        String sendCommand(String cmd, long timeoutMs) throws IOException;
        void writeRaw(String raw) throws IOException;
        String getLabel();
        int getChannelIndex();
        float getAvgRttMs();
        void close();
    }

    public static final class OpenResult {
        public final Link link;
        public final boolean anySocketAccepted;
        public final String lastAttemptLog;

        OpenResult(Link link, boolean anySocketAccepted, String lastAttemptLog) {
            this.link = link;
            this.anySocketAccepted = anySocketAccepted;
            this.lastAttemptLog = lastAttemptLog;
        }
    }

    /**
     * Thread-safe, zero-sleep prompt reader. Commands wait on bufLock until '>' arrives
     * or timeoutMs elapses; timeout NEVER closes the underlying link!
     */
    private static final class PromptStreamReader {
        private final Object lock = new Object();
        private final StringBuilder buf = new StringBuilder(128);
        private volatile boolean dead = false;
        private volatile IOException ioError = null;
        private volatile float avgRttMs = 0f;

        void appendBytes(byte[] data, int len) {
            synchronized (lock) {
                for (int i = 0; i < len; i++) {
                    buf.append((char) (data[i] & 0x7F));
                }
                lock.notifyAll();
            }
        }

        void markDead(IOException err) {
            synchronized (lock) {
                dead = true;
                ioError = err;
                lock.notifyAll();
            }
        }

        void clearBuffer() {
            synchronized (lock) {
                buf.setLength(0);
            }
        }

        String waitForPrompt(long startMs, long timeoutMs) throws IOException {
            long deadline = startMs + timeoutMs;
            synchronized (lock) {
                while (true) {
                    int promptIdx = buf.indexOf(">");
                    if (promptIdx >= 0) {
                        String resp = buf.substring(0, promptIdx);
                        buf.delete(0, promptIdx + 1);
                        long rtt = SystemClock.elapsedRealtime() - startMs;
                        if (rtt > 0 && rtt < 1500) {
                            avgRttMs = avgRttMs == 0f ? rtt : (avgRttMs * 0.8f + rtt * 0.2f);
                        }
                        return resp;
                    }
                    if (dead) {
                        if (buf.length() > 0) {
                            String partial = buf.toString();
                            buf.setLength(0);
                            return partial;
                        }
                        throw ioError != null ? ioError : new IOException("OBD2 link closed");
                    }
                    long rem = deadline - SystemClock.elapsedRealtime();
                    if (rem <= 0) {
                        if (buf.length() > 0) {
                            String partial = buf.toString();
                            buf.setLength(0);
                            return partial;
                        }
                        return null;
                    }
                    try {
                        lock.wait(rem);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted");
                    }
                }
            }
        }

        float getAvgRttMs() {
            return avgRttMs;
        }
    }

    /** Classic RFCOMM SPP / Channel 1 / Channel 2 transport. */
    private static final class ClassicLink implements Link {
        private final BluetoothSocket socket;
        private final InputStream in;
        private final OutputStream out;
        private final PromptStreamReader reader = new PromptStreamReader();
        private final Thread readerThread;
        private final String label;
        private final int channelIdx;
        private volatile boolean closed = false;

        ClassicLink(BluetoothSocket socket, String label, int channelIdx) throws IOException {
            this.socket = socket;
            this.in = socket.getInputStream();
            this.out = socket.getOutputStream();
            this.label = label;
            this.channelIdx = channelIdx;
            this.readerThread = new Thread(this::readLoop, "obd-rfcomm-rx");
            this.readerThread.setDaemon(true);
            this.readerThread.start();
        }

        private void readLoop() {
            byte[] chunk = new byte[256];
            try {
                while (!closed) {
                    int n = in.read(chunk);
                    if (n < 0) {
                        reader.markDead(new IOException("RFCOMM EOF"));
                        break;
                    }
                    if (n > 0) {
                        reader.appendBytes(chunk, n);
                    }
                }
            } catch (IOException e) {
                reader.markDead(e);
            }
        }

        @Override
        public void writeRaw(String raw) throws IOException {
            out.write(raw.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        @Override
        public String sendCommand(String cmd, long timeoutMs) throws IOException {
            if (closed) throw new IOException("Closed");
            reader.clearBuffer();
            long t0 = SystemClock.elapsedRealtime();
            writeRaw(cmd + "\r");
            return reader.waitForPrompt(t0, timeoutMs);
        }

        @Override
        public String getLabel() {
            return label;
        }

        @Override
        public int getChannelIndex() {
            return channelIdx;
        }

        @Override
        public float getAvgRttMs() {
            return reader.getAvgRttMs();
        }

        @Override
        public void close() {
            closed = true;
            reader.markDead(new IOException("Closed"));
            try {
                in.close();
            } catch (IOException ignored) {
            }
            try {
                out.close();
            } catch (IOException ignored) {
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            readerThread.interrupt();
        }
    }

    /** BLE GATT Transparent UART transport (YMOBD B02-V BLE, Vgate, ELM327 BLE). */
    @SuppressLint("MissingPermission")
    private static final class BleGattLink implements Link {
        private final PromptStreamReader reader = new PromptStreamReader();
        private final Object txLock = new Object();
        private volatile BluetoothGatt gatt;
        private volatile BluetoothGattCharacteristic writeChar;
        private volatile BluetoothGattCharacteristic notifyChar;
        private volatile CountDownLatch writeAckLatch;
        private volatile int negotiatedPayloadSize = 20;
        private volatile boolean closed = false;
        private String label = "BLE-GATT";

        static BleGattLink connect(Context context, BluetoothDevice device, long timeoutMs) {
            BleGattLink link = new BleGattLink();
            CountDownLatch readyLatch = new CountDownLatch(1);
            boolean[] readyOk = {false};

            BluetoothGattCallback cb = new BluetoothGattCallback() {
                @Override
                public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        try {
                            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                            g.requestMtu(185);
                        } catch (Throwable ignored) {
                            g.discoverServices();
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        link.reader.markDead(new IOException("BLE disconnected"));
                        readyLatch.countDown();
                    }
                }

                @Override
                public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
                    if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                        link.negotiatedPayloadSize = Math.min(180, mtu - 3);
                    }
                    try {
                        g.discoverServices();
                    } catch (Throwable ignored) {
                        readyLatch.countDown();
                    }
                }

                @Override
                public void onServicesDiscovered(BluetoothGatt g, int status) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        readyLatch.countDown();
                        return;
                    }
                    if (!link.selectUartCharacteristics(g)) {
                        readyLatch.countDown();
                        return;
                    }
                    try {
                        g.setCharacteristicNotification(link.notifyChar, true);
                        BluetoothGattDescriptor cccd = link.notifyChar.getDescriptor(CCCD_UUID);
                        if (cccd != null) {
                            int props = link.notifyChar.getProperties();
                            byte[] val = (props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                    : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
                            if (Build.VERSION.SDK_INT >= 33) {
                                g.writeDescriptor(cccd, val);
                            } else {
                                cccd.setValue(val);
                                g.writeDescriptor(cccd);
                            }
                            return; // Wait for onDescriptorWrite
                        }
                    } catch (Throwable ignored) {
                    }
                    readyOk[0] = true;
                    readyLatch.countDown();
                }

                @Override
                public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
                    readyOk[0] = (status == BluetoothGatt.GATT_SUCCESS);
                    readyLatch.countDown();
                }

                @Override
                @SuppressWarnings("deprecation")
                public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                    byte[] val = c.getValue();
                    if (val != null && val.length > 0) {
                        link.reader.appendBytes(val, val.length);
                    }
                }

                @Override
                public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
                    if (value != null && value.length > 0) {
                        link.reader.appendBytes(value, value.length);
                    }
                }

                @Override
                public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                    CountDownLatch l = link.writeAckLatch;
                    if (l != null) l.countDown();
                }
            };

            try {
                link.gatt = device.connectGatt(context.getApplicationContext(), false, cb, BluetoothDevice.TRANSPORT_LE);
                if (link.gatt == null) {
                    return null;
                }
                boolean finished = readyLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
                if (!finished || !readyOk[0] || link.writeChar == null || link.notifyChar == null) {
                    link.close();
                    return null;
                }
                return link;
            } catch (Throwable e) {
                link.close();
                return null;
            }
        }

        private boolean selectUartCharacteristics(BluetoothGatt g) {
            List<BluetoothGattService> services = g.getServices();
            if (services == null || services.isEmpty()) return false;

            // Preferred known OBD2 BLE service UUID prefixes
            String[] preferred = {"000018f0", "0000ffe0", "0000fff0", "e7810a71"};
            for (String pref : preferred) {
                for (BluetoothGattService svc : services) {
                    String su = svc.getUuid().toString().toLowerCase();
                    if (su.startsWith(pref)) {
                        if (pickPairFromService(svc)) {
                            label = "BLE-" + pref.substring(Math.max(0, pref.length() - 4)).toUpperCase();
                            return true;
                        }
                    }
                }
            }

            // Fallback: any non-standard service containing Write + Notify characteristics
            for (BluetoothGattService svc : services) {
                String su = svc.getUuid().toString().toLowerCase();
                if (su.startsWith("00001800") || su.startsWith("00001801") || su.startsWith("0000180a")) {
                    continue;
                }
                if (pickPairFromService(svc)) {
                    label = "BLE-UART";
                    return true;
                }
            }
            return false;
        }

        private boolean pickPairFromService(BluetoothGattService svc) {
            BluetoothGattCharacteristic w = null;
            BluetoothGattCharacteristic n = null;
            for (BluetoothGattCharacteristic ch : svc.getCharacteristics()) {
                int p = ch.getProperties();
                boolean canWrite = (p & (BluetoothGattCharacteristic.PROPERTY_WRITE
                        | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0;
                boolean canNotify = (p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                        | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0;
                if (canWrite && w == null) w = ch;
                if (canNotify && n == null) n = ch;
            }
            if (w != null && n != null) {
                writeChar = w;
                notifyChar = n;
                return true;
            }
            return false;
        }

        @Override
        public void writeRaw(String raw) throws IOException {
            BluetoothGatt g = gatt;
            BluetoothGattCharacteristic wc = writeChar;
            if (closed || g == null || wc == null) {
                throw new IOException("BLE closed");
            }
            byte[] bytes = raw.getBytes(StandardCharsets.US_ASCII);
            int writeType = (wc.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
            int maxChunk = Math.max(20, negotiatedPayloadSize);

            synchronized (txLock) {
                for (int off = 0; off < bytes.length; off += maxChunk) {
                    byte[] chunk = Arrays.copyOfRange(bytes, off, Math.min(bytes.length, off + maxChunk));
                    CountDownLatch latch = new CountDownLatch(1);
                    writeAckLatch = latch;
                    boolean sent;
                    if (Build.VERSION.SDK_INT >= 33) {
                        int res = g.writeCharacteristic(wc, chunk, writeType);
                        sent = (res == 0);
                    } else {
                        wc.setWriteType(writeType);
                        wc.setValue(chunk);
                        sent = g.writeCharacteristic(wc);
                    }
                    if (!sent) {
                        throw new IOException("BLE write failed");
                    }
                    try {
                        latch.await(1000L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("BLE write interrupted");
                    } finally {
                        writeAckLatch = null;
                    }
                }
            }
        }

        @Override
        public String sendCommand(String cmd, long timeoutMs) throws IOException {
            if (closed) throw new IOException("BLE closed");
            reader.clearBuffer();
            long t0 = SystemClock.elapsedRealtime();
            writeRaw(cmd + "\r");
            return reader.waitForPrompt(t0, timeoutMs);
        }

        @Override
        public String getLabel() {
            return label;
        }

        @Override
        public int getChannelIndex() {
            return 4;
        }

        @Override
        public float getAvgRttMs() {
            return reader.getAvgRttMs();
        }

        @Override
        public void close() {
            closed = true;
            reader.markDead(new IOException("BLE closed"));
            BluetoothGatt g = gatt;
            gatt = null;
            if (g != null) {
                try {
                    g.disconnect();
                } catch (Throwable ignored) {
                }
                try {
                    g.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private ObdTransport() {
    }

    @SuppressLint("MissingPermission")
    public static OpenResult openVerified(Context context, ObdDiscovery.Candidate candidate, int preferredChannel) {
        return openVerified(context, candidate, preferredChannel, false);
    }

    @SuppressLint("MissingPermission")
    public static OpenResult openVerified(Context context, ObdDiscovery.Candidate candidate,
                                          int preferredChannel, boolean fastSingleChannelOnly) {
        BluetoothDevice device = candidate.device;
        BluetoothAdapter adapter = ObdDiscovery.getAdapter(context);

        List<Integer> order = new ArrayList<>();
        if (fastSingleChannelOnly && preferredChannel >= 0 && preferredChannel <= 4) {
            order.add(preferredChannel);
        } else {
            if (preferredChannel >= 0 && preferredChannel <= 4) {
                order.add(preferredChannel);
            }
            int[] defaults = candidate.isBleHint ? new int[]{4, 0, 1, 2, 3} : new int[]{0, 1, 2, 3, 4};
            for (int ch : defaults) {
                if (!order.contains(ch)) order.add(ch);
            }
        }
        long connectTimeout = fastSingleChannelOnly ? FAST_SINGLE_CONNECT_TIMEOUT_MS : CONNECT_TIMEOUT_MS;

        boolean anyAccepted = false;
        StringBuilder log = new StringBuilder();

        for (int idx = 0; idx < order.size(); idx++) {
            if (Thread.currentThread().isInterrupted()) break;
            if (idx > 0) {
                sleepQuietly(CHANNEL_SETTLE_MS);
            }
            int ch = order.get(idx);
            try {
                if (adapter != null && adapter.isDiscovering()) adapter.cancelDiscovery();
            } catch (Throwable ignored) {
            }

            Link link = null;
            String chName = channelName(ch);
            try {
                if (ch == 4) {
                    link = BleGattLink.connect(context, device, connectTimeout);
                } else {
                    BluetoothSocket sock = createClassicSocket(device, ch);
                    if (sock != null && connectSocketWithTimeout(sock, connectTimeout)) {
                        link = new ClassicLink(sock, chName, ch);
                    }
                }
            } catch (Throwable e) {
                log.append(chName).append(":hiba ");
            }

            if (link == null) {
                log.append(chName).append(":nem ");
                continue;
            }

            anyAccepted = true;
            if (verifyAndWakeElm(link)) {
                Prefs.setObdTransportChannel(context, ch);
                return new OpenResult(link, true, log.append(chName).append(":OK").toString());
            } else {
                log.append(chName).append(":néma ");
                link.close();
            }
        }

        return new OpenResult(null, anyAccepted, log.toString().trim());
    }

    private static String channelName(int ch) {
        switch (ch) {
            case 0: return "SPP";
            case 1: return "SPP-Insec";
            case 2: return "RFCOMM-1";
            case 3: return "RFCOMM-2";
            case 4: return "BLE-GATT";
            default: return "CH" + ch;
        }
    }

    @SuppressLint("MissingPermission")
    private static BluetoothSocket createClassicSocket(BluetoothDevice device, int ch) {
        try {
            switch (ch) {
                case 0:
                    return device.createRfcommSocketToServiceRecord(SPP_UUID);
                case 1:
                    return device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                case 2: {
                    Method m = device.getClass().getMethod("createRfcommSocket", int.class);
                    return (BluetoothSocket) m.invoke(device, 1);
                }
                case 3: {
                    Method m = device.getClass().getMethod("createRfcommSocket", int.class);
                    return (BluetoothSocket) m.invoke(device, 2);
                }
                default:
                    return null;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressLint("MissingPermission")
    private static boolean connectSocketWithTimeout(BluetoothSocket sock, long timeoutMs) {
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(timeoutMs);
                sock.close();
            } catch (InterruptedException ignored) {
                // Connect completed before timeout
            } catch (Throwable ignored) {
            }
        }, "obd-connect-wd");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            sock.connect();
            watchdog.interrupt();
            if (sock.isConnected()) {
                return true;
            }
            try {
                sock.close();
            } catch (IOException ignored) {
            }
            return false;
        } catch (Throwable e) {
            watchdog.interrupt();
            try {
                sock.close();
            } catch (IOException ignored) {
            }
            return false;
        }
    }

    /**
     * Wakes the adapter (useful for sleeping YMOBD B02-V / QF001 goc_spp links)
     * and verifies ANY real ELM327 answer on ATZ / ATE0 without closing on timeout.
     */
    private static boolean verifyAndWakeElm(Link link) {
        try {
            link.writeRaw("\r");
            sleepQuietly(400L);

            String atz = link.sendCommand("ATZ", 2500L);
            sleepQuietly(750L);
            if (isElmReply(atz)) {
                link.sendCommand("ATE0", 1500L);
                return true;
            }

            for (int attempt = 0; attempt < 2; attempt++) {
                String e0 = link.sendCommand("ATE0", 1800L);
                if (isElmReply(e0)) {
                    return true;
                }
                sleepQuietly(350L);
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    private static boolean isElmReply(String resp) {
        if (resp == null) return false;
        String up = resp.trim().toUpperCase();
        return !up.isEmpty() && (up.contains("OK") || up.contains("ELM") || up.contains("ATE0") || up.contains("?"));
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
