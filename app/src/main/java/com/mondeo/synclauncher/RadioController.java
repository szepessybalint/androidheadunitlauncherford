package com.mondeo.synclauncher;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.Locale;

public class RadioController implements QfMcuBridge.Listener {
    private static final long STATUS_POLL_MS = 1500L;
    private static final long DRAG_THROTTLE_MS = 200L;

    private final MainActivity activity;
    private final AudioManager audioManager;
    private final QfMcuBridge qfBridge;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isQfUnit = false;
    private boolean qfReceiverRegistered = false;

    private String band;
    private int qfBandIndex = 0; // 0..2 = FM1..3, 3..4 = AM1..2
    private float freqFm;
    private int freqAm;
    private boolean playing = false;
    private boolean fav;
    private boolean scanning = false;
    private boolean stereoFlag = false;
    private boolean rdsActiveFlag = false;
    private boolean taFlag = false;
    private String liveRdsPs = "";
    private String liveRdsRt = "";
    private String lastBroadcastName = "";
    private long lastDragTuneMs = 0L;

    // Dashboard widget views
    private TextView tvWKicker;
    private TextView tvWFreq;
    private TextView tvWUnit;
    private TextView tvWStation;
    private ImageButton btnWPlay;

    // Radio screen views
    private View dotTunerStatus;
    private TextView tvTunerStatus;
    private TextView segFm;
    private TextView segAm;
    private ImageButton btnFav;
    private TextView tvFreqBig;
    private TextView tvUnitBig;
    private TextView tvStation;
    private TextView tvRds;
    private TextView chipStereo;
    private TextView chipRds;
    private TextView chipTa;
    private RadioRulerView ruler;
    private ImageButton btnPlay;
    private View btnScan;
    private TextView tvScan;
    private LinearLayout presetsRow;

    private final BroadcastReceiver qfRadioReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !QfMcuBridge.ACTION_QF_UPDATE.equals(intent.getAction())) {
                return;
            }
            int freqInt = intent.getIntExtra(QfMcuBridge.EXTRA_FREQ, -1);
            int bandIdx = intent.getIntExtra(QfMcuBridge.EXTRA_BAND, qfBandIndex);
            boolean isSearching = intent.getBooleanExtra(QfMcuBridge.EXTRA_SEARCHING, false);
            String name = intent.getStringExtra(QfMcuBridge.EXTRA_NAME);

            if (freqInt > 0) {
                applyHardwareFrequency(bandIdx, freqInt, name);
            }
            scanning = isSearching;
            playing = QfMcuBridge.isRadioAlive();
            refresh();
        }
    };

    private final Runnable statusPoll = new Runnable() {
        @Override
        public void run() {
            if (isQfUnit) {
                boolean alive = QfMcuBridge.isRadioAlive();
                if (alive != playing) {
                    playing = alive;
                    refresh();
                }
            }
            handler.postDelayed(this, STATUS_POLL_MS);
        }
    };

    private final Runnable simScanTick = new Runnable() {
        @Override
        public void run() {
            if (!scanning || !"FM".equals(band)) {
                stopScanLocal();
                return;
            }
            float next = Math.round((freqFm + 0.1f) * 10f) / 10f;
            if (next > 108.0f) {
                next = 87.5f;
            }
            freqFm = next;
            Prefs.setRadioFreqFm(activity, freqFm);
            refresh();
            if (isPresetFreq(next)) {
                stopScanLocal();
                return;
            }
            handler.postDelayed(this, 35L);
        }
    };

    public RadioController(MainActivity activity) {
        this.activity = activity;
        this.audioManager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        this.qfBridge = QfMcuBridge.getInstance(activity);
        this.isQfUnit = QfMcuBridge.isQfRadioInstalled(activity);

        this.band = Prefs.getRadioBand(activity);
        this.freqFm = Prefs.getRadioFreqFm(activity);
        this.freqAm = Prefs.getRadioFreqAm(activity);
        this.fav = Prefs.isRadioFav(activity);
        this.playing = isQfUnit ? QfMcuBridge.isRadioAlive() : false;
    }

    public void bindViews(View root) {
        tvWKicker = root.findViewById(R.id.tv_wradio_kicker);
        tvWFreq = root.findViewById(R.id.tv_wradio_freq);
        tvWUnit = root.findViewById(R.id.tv_wradio_unit);
        tvWStation = root.findViewById(R.id.tv_wradio_station);
        btnWPlay = root.findViewById(R.id.btn_wradio_play);

        root.findViewById(R.id.dash_radio_card).setOnClickListener(v -> activity.showScreen(MainActivity.SCREEN_RADIO));
        root.findViewById(R.id.btn_wradio_prev).setOnClickListener(v -> stepPreset(-1));
        btnWPlay.setOnClickListener(v -> togglePlay());
        root.findViewById(R.id.btn_wradio_next).setOnClickListener(v -> stepPreset(1));

        dotTunerStatus = root.findViewById(R.id.dot_tuner_status);
        tvTunerStatus = root.findViewById(R.id.tv_tuner_status);
        segFm = root.findViewById(R.id.seg_band_fm);
        segAm = root.findViewById(R.id.seg_band_am);
        btnFav = root.findViewById(R.id.btn_radio_fav);
        tvFreqBig = root.findViewById(R.id.tv_radio_freq_big);
        tvUnitBig = root.findViewById(R.id.tv_radio_unit_big);
        tvStation = root.findViewById(R.id.tv_radio_station);
        tvRds = root.findViewById(R.id.tv_radio_rds);
        chipStereo = root.findViewById(R.id.chip_stereo);
        chipRds = root.findViewById(R.id.chip_rds);
        chipTa = root.findViewById(R.id.chip_ta);
        ruler = root.findViewById(R.id.radio_ruler);
        btnPlay = root.findViewById(R.id.btn_radio_play);
        btnScan = root.findViewById(R.id.btn_radio_scan);
        tvScan = root.findViewById(R.id.tv_radio_scan);
        presetsRow = root.findViewById(R.id.radio_presets_row);

        View btnStock = root.findViewById(R.id.btn_radio_stock);
        btnStock.setOnClickListener(v -> AppResolver.launchSlotOrPick(activity, Slots.RADIO, activity::refreshDynamicLabels));
        btnStock.setOnLongClickListener(v -> {
            AppPickerDialog.show(activity, Slots.RADIO, activity::refreshDynamicLabels);
            return true;
        });

        segFm.setOnClickListener(v -> switchBand("FM"));
        segAm.setOnClickListener(v -> switchBand("AM"));

        btnFav.setOnClickListener(v -> {
            fav = !fav;
            Prefs.setRadioFav(activity, fav);
            refresh();
        });

        ruler.setOnTuneListener(new RadioRulerView.OnTuneListener() {
            @Override
            public void onTunePreview(float freq) {
                stopScanIfNeeded();
                updateLocalFreq(freq);
                long now = SystemClock.uptimeMillis();
                if (now - lastDragTuneMs >= DRAG_THROTTLE_MS) {
                    lastDragTuneMs = now;
                    tuneHardwareNow();
                }
            }

            @Override
            public void onTuneCommit(float freq) {
                stopScanIfNeeded();
                updateLocalFreq(freq);
                tuneHardwareWithWake();
            }
        });

        root.findViewById(R.id.btn_radio_seek_down).setOnClickListener(v -> seekHardware(true));
        root.findViewById(R.id.btn_radio_step_down).setOnClickListener(v -> stepFine(true));
        btnPlay.setOnClickListener(v -> togglePlay());
        root.findViewById(R.id.btn_radio_step_up).setOnClickListener(v -> stepFine(false));
        root.findViewById(R.id.btn_radio_seek_up).setOnClickListener(v -> seekHardware(false));

        btnScan.setOnClickListener(v -> toggleScan());

        if (isQfUnit) {
            qfBridge.addListener(this);
            qfBridge.start();
        }
        registerQfReceiver();
        refresh();
    }

    public void onResume() {
        isQfUnit = QfMcuBridge.isQfRadioInstalled(activity);
        if (isQfUnit) {
            playing = QfMcuBridge.isRadioAlive();
            qfBridge.addListener(this);
            qfBridge.start();
        }
        registerQfReceiver();
        handler.removeCallbacks(statusPoll);
        handler.postDelayed(statusPoll, STATUS_POLL_MS);
        refresh();
    }

    public void onPause() {
        handler.removeCallbacks(statusPoll);
    }

    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        qfBridge.removeListener(this);
        unregisterQfReceiver();
    }

    private void registerQfReceiver() {
        if (qfReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(QfMcuBridge.ACTION_QF_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(qfRadioReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            activity.registerReceiver(qfRadioReceiver, filter);
        }
        qfReceiverRegistered = true;
    }

    private void unregisterQfReceiver() {
        if (!qfReceiverRegistered) {
            return;
        }
        try {
            activity.unregisterReceiver(qfRadioReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        qfReceiverRegistered = false;
    }

    /* ===== QF001 MCU Callbacks ===== */
    @Override
    public void onTunerFlags(boolean searching, boolean stereo, boolean loc) {
        this.scanning = searching;
        this.stereoFlag = stereo;
        this.playing = QfMcuBridge.isRadioAlive();
        refresh();
    }

    @Override
    public void onTunerPresetState(int bandIdx, int presetIdx, int freqInt, int[] presets) {
        if (freqInt > 0) {
            applyHardwareFrequency(bandIdx, freqInt, null);
        }
        this.playing = QfMcuBridge.isRadioAlive();
        refresh();
    }

    @Override
    public void onRdsFlags(boolean af, boolean ta) {
        this.taFlag = ta;
        refresh();
    }

    @Override
    public void onRdsActive(boolean active) {
        this.rdsActiveFlag = active;
        if (!active) {
            liveRdsPs = "";
            liveRdsRt = "";
        }
        refresh();
    }

    @Override
    public void onRdsPs(String ps) {
        this.liveRdsPs = ps != null ? ps : "";
        this.rdsActiveFlag = true;
        refresh();
    }

    @Override
    public void onRdsText(String rt) {
        this.liveRdsRt = rt != null ? rt : "";
        this.rdsActiveFlag = true;
        refresh();
    }

    private void applyHardwareFrequency(int bandIdx, int freqInt, String bcastName) {
        this.qfBandIndex = bandIdx;
        boolean hwFm = bandIdx <= 2;
        if (hwFm) {
            float mhz = Math.round((freqInt / 100.0f) * 10f) / 10f;
            if (mhz >= 87.5f && mhz <= 108.0f) {
                if (Math.abs(mhz - freqFm) >= 0.05f) {
                    liveRdsPs = "";
                    liveRdsRt = "";
                }
                band = "FM";
                freqFm = mhz;
                Prefs.setRadioBand(activity, band);
                Prefs.setRadioFreqFm(activity, freqFm);
            }
        } else {
            if (freqInt >= 522 && freqInt <= 1629) {
                if (freqInt != freqAm) {
                    liveRdsPs = "";
                    liveRdsRt = "";
                }
                band = "AM";
                freqAm = freqInt;
                Prefs.setRadioBand(activity, band);
                Prefs.setRadioFreqAm(activity, freqAm);
            }
        }
        if (bcastName != null && !bcastName.trim().isEmpty()) {
            lastBroadcastName = bcastName.trim();
        }
    }

    /* ===== Hardware Control Actions ===== */
    private void wakeAndRun(Runnable cmd) {
        if (!isQfUnit) {
            if (cmd != null) cmd.run();
            return;
        }
        if (QfMcuBridge.isRadioAlive()) {
            playing = true;
            if (cmd != null) cmd.run();
            refresh();
            return;
        }

        // Launch stock QF radio to switch hardware audio mux ON, then return cleanly to launcher
        Intent wake = new Intent();
        wake.setComponent(new ComponentName(QfMcuBridge.QF_RADIO_PKG, QfMcuBridge.QF_RADIO_ACTIVITY));
        wake.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            activity.startActivity(wake);
        } catch (RuntimeException e) {
            Toast.makeText(activity, R.string.app_launch_error, Toast.LENGTH_SHORT).show();
            return;
        }

        handler.postDelayed(() -> {
            Intent back = new Intent(activity, MainActivity.class);
            back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            try {
                activity.startActivity(back);
            } catch (RuntimeException ignored) {
            }
        }, 450L);

        handler.postDelayed(() -> {
            playing = QfMcuBridge.isRadioAlive();
            if (cmd != null) {
                cmd.run();
            }
            refresh();
        }, 650L);
    }

    private void switchBand(String newBand) {
        stopScanIfNeeded();
        band = newBand;
        qfBandIndex = "FM".equals(newBand) ? 0 : 3;
        liveRdsPs = "";
        liveRdsRt = "";
        lastBroadcastName = "";
        Prefs.setRadioBand(activity, band);
        refresh();

        if (isQfUnit && QfMcuBridge.isRadioAlive()) {
            qfBridge.sendBand(qfBandIndex);
            tuneHardwareNow();
        }
    }

    private void togglePlay() {
        stopScanIfNeeded();
        if (isQfUnit) {
            if (QfMcuBridge.isRadioAlive()) {
                activity.sendBroadcast(new Intent(QfMcuBridge.CMD_CLOSE));
                playing = false;
                refresh();
            } else {
                wakeAndRun(this::tuneHardwareNow);
            }
        } else {
            playing = !playing;
            dispatchFallbackMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            refresh();
        }
    }

    private void updateLocalFreq(float val) {
        if ("FM".equals(band)) {
            float mhz = Math.round(Math.max(87.5f, Math.min(108.0f, val)) * 10f) / 10f;
            if (Math.abs(mhz - freqFm) >= 0.05f) {
                liveRdsPs = "";
                liveRdsRt = "";
                lastBroadcastName = "";
            }
            freqFm = mhz;
            Prefs.setRadioFreqFm(activity, freqFm);
        } else {
            int snapped = 522 + Math.round((Math.max(522f, Math.min(1629f, val)) - 522f) / 9f) * 9;
            int khz = Math.max(522, Math.min(1629, snapped));
            if (khz != freqAm) {
                liveRdsPs = "";
                liveRdsRt = "";
                lastBroadcastName = "";
            }
            freqAm = khz;
            Prefs.setRadioFreqAm(activity, freqAm);
        }
        refresh();
    }

    private void tuneHardwareNow() {
        if (!isQfUnit) {
            return;
        }
        boolean isFm = "FM".equals(band);
        Intent intent = new Intent(QfMcuBridge.CMD_SET_FREQ);
        intent.putExtra("band", isFm ? "fm" : "am");
        intent.putExtra("freq", isFm ? freqFm : (float) freqAm);
        activity.sendBroadcast(intent);

        int freqInt = isFm ? Math.round(freqFm * 100f) : freqAm;
        qfBridge.sendTune(freqInt);
    }

    private void tuneHardwareWithWake() {
        if (!isQfUnit) {
            return;
        }
        wakeAndRun(this::tuneHardwareNow);
    }

    private void stepFine(boolean down) {
        stopScanIfNeeded();
        if ("FM".equals(band)) {
            updateLocalFreq(freqFm + (down ? -0.1f : 0.1f));
        } else {
            updateLocalFreq(freqAm + (down ? -9 : 9));
        }
        if (isQfUnit) {
            wakeAndRun(() -> {
                tuneHardwareNow();
                qfBridge.sendFine(down);
            });
        }
    }

    private void seekHardware(boolean down) {
        stopScanIfNeeded();
        if (isQfUnit) {
            wakeAndRun(() -> {
                activity.sendBroadcast(new Intent(down ? QfMcuBridge.CMD_SEEK_DOWN : QfMcuBridge.CMD_SEEK_UP));
                qfBridge.sendSeek(down);
            });
        } else {
            dispatchFallbackMediaKey(down ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : KeyEvent.KEYCODE_MEDIA_NEXT);
        }
    }

    private void stepPreset(int dir) {
        stopScanIfNeeded();
        if ("AM".equals(band)) {
            updateLocalFreq(freqAm + dir * 9);
            tuneHardwareWithWake();
            return;
        }
        float[] freqs = new float[6];
        for (int i = 0; i < 6; i++) {
            freqs[i] = Prefs.getPresetFreq(activity, i);
        }
        Arrays.sort(freqs);
        float target;
        if (dir > 0) {
            target = Math.min(108.0f, freqFm + 1.0f);
            for (float f : freqs) {
                if (f > freqFm + 0.05f) {
                    target = f;
                    break;
                }
            }
        } else {
            target = Math.max(87.5f, freqFm - 1.0f);
            for (int i = freqs.length - 1; i >= 0; i--) {
                if (freqs[i] < freqFm - 0.05f) {
                    target = freqs[i];
                    break;
                }
            }
        }
        updateLocalFreq(target);
        if (isQfUnit) {
            tuneHardwareWithWake();
        } else {
            dispatchFallbackMediaKey(dir > 0 ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }
    }

    private void toggleScan() {
        if (isQfUnit) {
            if (scanning) {
                scanning = false;
                qfBridge.sendStopScan();
                refresh();
            } else {
                scanning = true;
                refresh();
                wakeAndRun(qfBridge::sendAutoScan);
            }
            return;
        }

        if (scanning) {
            stopScanLocal();
        } else if (!"FM".equals(band)) {
            Toast.makeText(activity, R.string.radio_fm_only_scan, Toast.LENGTH_SHORT).show();
        } else {
            scanning = true;
            refresh();
            handler.postDelayed(simScanTick, 35L);
        }
    }

    private void stopScanIfNeeded() {
        if (!scanning) {
            return;
        }
        if (isQfUnit) {
            scanning = false;
            qfBridge.sendStopScan();
        } else {
            stopScanLocal();
        }
    }

    private void stopScanLocal() {
        scanning = false;
        handler.removeCallbacks(simScanTick);
        refresh();
    }

    private void dispatchFallbackMediaKey(int keyCode) {
        long now = SystemClock.uptimeMillis();
        AppResolver.AppEntry radioEntry = AppResolver.resolve(activity, Slots.RADIO);
        if (radioEntry != null) {
            String pkg = radioEntry.component.getPackageName();
            for (int act : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                Intent mb = new Intent(Intent.ACTION_MEDIA_BUTTON);
                mb.setPackage(pkg);
                mb.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, act, keyCode, 0));
                activity.sendBroadcast(mb);
            }
        }
        if (audioManager != null) {
            audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        }
    }

    private boolean isPresetFreq(float f) {
        for (int i = 0; i < 6; i++) {
            if (Math.abs(Prefs.getPresetFreq(activity, i) - f) < 0.05f) {
                return true;
            }
        }
        return false;
    }

    private String resolveStationName(boolean isFm, float f) {
        if (!liveRdsPs.isEmpty()) {
            return liveRdsPs;
        }
        if (!lastBroadcastName.isEmpty()) {
            return lastBroadcastName;
        }
        if (!isFm) {
            return "AM " + Math.round(f) + " kHz";
        }
        int freqInt = Math.round(f * 100f);
        if (isQfUnit) {
            String dbName = QfMcuBridge.querySavedStationName(activity, freqInt);
            if (dbName != null && !dbName.isEmpty()) {
                return dbName;
            }
        }
        for (int i = 0; i < 6; i++) {
            float pf = Prefs.getPresetFreq(activity, i);
            if (Math.abs(pf - f) < 0.05f) {
                String name = Prefs.getPresetName(activity, i);
                if (name != null && !name.trim().isEmpty()) {
                    return name.trim();
                }
            }
        }
        return String.format(Locale.US, "FM %.1f MHz", f);
    }

    public void refresh() {
        boolean isFm = "FM".equals(band);
        float curF = isFm ? freqFm : freqAm;
        String freqStr = isFm ? String.format(Locale.US, "%.1f", freqFm) : String.valueOf(freqAm);
        String unit = isFm ? "MHz" : "kHz";
        String stationName = resolveStationName(isFm, curF);

        int playIconRes = playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow;

        // Dashboard widget
        tvWKicker.setText("RÁDIÓ · " + band);
        tvWFreq.setText(freqStr);
        tvWUnit.setText(unit);
        tvWStation.setText(stationName);
        btnWPlay.setImageResource(playIconRes);

        // Tuner status pill
        if (dotTunerStatus != null && tvTunerStatus != null) {
            boolean active = playing;
            dotTunerStatus.setBackgroundResource(active ? R.drawable.v2_dot_green : R.drawable.v2_dot_gray);
            tvTunerStatus.setText(active ? R.string.radio_tuner_active : R.string.radio_tuner_standby);
            tvTunerStatus.setTextColor(activity.getColor(active ? R.color.v2_green : R.color.v2_text_sec));
        }

        // Radio screen
        tvFreqBig.setText(freqStr);
        tvUnitBig.setText(unit);
        tvStation.setText(stationName);
        if (!liveRdsRt.isEmpty()) {
            tvRds.setText("RDS: " + liveRdsRt);
        } else if (isFm) {
            tvRds.setText("RDS: " + stationName);
        } else {
            tvRds.setText("AM sáv – nincs RDS");
        }
        btnPlay.setImageResource(playIconRes);

        tvScan.setText(scanning ? R.string.radio_scan_stop : R.string.radio_scan);
        btnScan.setBackgroundResource(scanning ? R.drawable.v2_pill_primary : R.drawable.v2_pill_dark);

        segFm.setBackgroundResource(isFm ? R.drawable.v2_seg_item_active : 0);
        segFm.setTextColor(activity.getColor(isFm ? R.color.v2_text : R.color.v2_text_sec));
        segAm.setBackgroundResource(isFm ? 0 : R.drawable.v2_seg_item_active);
        segAm.setTextColor(activity.getColor(isFm ? R.color.v2_text_sec : R.color.v2_text));

        boolean stereoLit = isFm && (stereoFlag || !isQfUnit);
        boolean rdsLit = isFm && (rdsActiveFlag || !isQfUnit);
        chipStereo.setBackgroundResource(stereoLit ? R.drawable.v2_chip_lit_bg : R.drawable.v2_chip_bg);
        chipStereo.setTextColor(activity.getColor(stereoLit ? R.color.v2_accent : R.color.v2_text_sec));
        chipRds.setBackgroundResource(rdsLit ? R.drawable.v2_chip_lit_bg : R.drawable.v2_chip_bg);
        chipRds.setTextColor(activity.getColor(rdsLit ? R.color.v2_accent : R.color.v2_text_sec));
        if (chipTa != null) {
            chipTa.setBackgroundResource(taFlag ? R.drawable.v2_chip_lit_bg : R.drawable.v2_chip_bg);
            chipTa.setTextColor(activity.getColor(taFlag ? R.color.v2_accent : R.color.v2_text_sec));
        }

        btnFav.setImageResource(fav ? R.drawable.ic_star : R.drawable.ic_star_border);
        btnFav.setColorFilter(activity.getColor(fav ? R.color.v2_yellow : R.color.v2_text_sec));

        ruler.setState(isFm, curF);
        buildPresets(isFm);
    }

    private void buildPresets(boolean isFm) {
        presetsRow.removeAllViews();
        int gapPx = activity.dp(8);

        for (int i = 0; i < 6; i++) {
            final int idx = i;
            float pf = Prefs.getPresetFreq(activity, idx);
            String pName = Prefs.getPresetName(activity, idx);
            boolean active = isFm && Math.abs(pf - freqFm) < 0.05f;

            LinearLayout btn = new LinearLayout(activity);
            btn.setOrientation(LinearLayout.VERTICAL);
            btn.setGravity(android.view.Gravity.CENTER);
            btn.setClickable(true);
            btn.setFocusable(true);
            btn.setBackgroundResource(active ? R.drawable.v2_preset_active_bg : R.drawable.v2_preset_bg);
            int padV = activity.dp(6);
            int padH = activity.dp(4);
            btn.setPadding(padH, padV, padH, padV);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 5) {
                lp.rightMargin = gapPx;
            }
            btn.setLayoutParams(lp);

            TextView tvSlot = new TextView(activity);
            tvSlot.setText("P" + (i + 1));
            tvSlot.setTextSize(10f);
            tvSlot.setTextColor(activity.getColor(R.color.v2_text_sec));

            TextView tvFreq = new TextView(activity);
            tvFreq.setText(String.format(Locale.US, "%.1f", pf));
            tvFreq.setTextSize(14f);
            tvFreq.setTypeface(tvFreq.getTypeface(), android.graphics.Typeface.BOLD);
            tvFreq.setTextColor(activity.getColor(R.color.v2_text));

            TextView tvLbl = new TextView(activity);
            tvLbl.setText((pName != null && !pName.isEmpty()) ? pName : "—");
            tvLbl.setTextSize(10f);
            tvLbl.setSingleLine(true);
            tvLbl.setTextColor(activity.getColor(R.color.v2_text_sec));

            btn.addView(tvSlot);
            btn.addView(tvFreq);
            btn.addView(tvLbl);

            btn.setOnClickListener(v -> {
                stopScanIfNeeded();
                band = "FM";
                Prefs.setRadioBand(activity, band);
                updateLocalFreq(Prefs.getPresetFreq(activity, idx));
                tuneHardwareWithWake();
            });

            btn.setOnLongClickListener(v -> {
                showSavePresetDialog(idx);
                return true;
            });

            presetsRow.addView(btn);
        }
    }

    private void showSavePresetDialog(int index) {
        if (!"FM".equals(band)) {
            Toast.makeText(activity, R.string.radio_fm_only_scan, Toast.LENGTH_SHORT).show();
            return;
        }
        final float targetFreq = freqFm;
        final EditText input = new EditText(activity);
        input.setHint(R.string.radio_preset_name_hint);
        String defaultName = !liveRdsPs.isEmpty() ? liveRdsPs : Prefs.getPresetName(activity, index);
        input.setText(defaultName);
        input.setTextColor(activity.getColor(R.color.v2_text));
        input.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        int p = activity.dp(16);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(activity.getString(R.string.radio_preset_dialog_title, index + 1))
                .setView(input)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    String name = input.getText().toString().trim();
                    Prefs.setPreset(activity, index, targetFreq, name);
                    String fStr = String.format(Locale.US, "%.1f", targetFreq);
                    Toast.makeText(activity,
                            activity.getString(R.string.radio_saved_format, index + 1, fStr),
                            Toast.LENGTH_SHORT).show();
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
