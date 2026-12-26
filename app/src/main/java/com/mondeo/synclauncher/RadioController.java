package com.mondeo.synclauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.media.AudioManager;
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

public class RadioController {
    private final MainActivity activity;
    private final AudioManager audioManager;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private String band;
    private float freqFm;
    private int freqAm;
    private boolean playing = true;
    private boolean fav;
    private boolean scanning = false;

    // Dashboard widget views
    private TextView tvWKicker;
    private TextView tvWFreq;
    private TextView tvWUnit;
    private TextView tvWStation;
    private ImageButton btnWPlay;

    // Radio screen views
    private TextView segFm;
    private TextView segAm;
    private ImageButton btnFav;
    private TextView tvFreqBig;
    private TextView tvUnitBig;
    private TextView tvStation;
    private TextView tvRds;
    private TextView chipStereo;
    private TextView chipRds;
    private RadioRulerView ruler;
    private ImageButton btnPlay;
    private View btnScan;
    private TextView tvScan;
    private LinearLayout presetsRow;

    private final Runnable scanTick = new Runnable() {
        @Override
        public void run() {
            if (!scanning || !"FM".equals(band)) {
                stopScan();
                return;
            }
            float next = Math.round((freqFm + 0.1f) * 10f) / 10f;
            if (next > 108.0f) {
                next = 87.5f;
            }
            setFreq(next);
            if (isPresetFreq(next)) {
                stopScan();
                return;
            }
            handler.postDelayed(this, 35L);
        }
    };

    public RadioController(MainActivity activity) {
        this.activity = activity;
        this.audioManager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        this.band = Prefs.getRadioBand(activity);
        this.freqFm = Prefs.getRadioFreqFm(activity);
        this.freqAm = Prefs.getRadioFreqAm(activity);
        this.fav = Prefs.isRadioFav(activity);
    }

    public void bindViews(View root) {
        tvWKicker = root.findViewById(R.id.tv_wradio_kicker);
        tvWFreq = root.findViewById(R.id.tv_wradio_freq);
        tvWUnit = root.findViewById(R.id.tv_wradio_unit);
        tvWStation = root.findViewById(R.id.tv_wradio_station);
        btnWPlay = root.findViewById(R.id.btn_wradio_play);

        root.findViewById(R.id.dash_radio_card).setOnClickListener(v -> activity.showScreen(MainActivity.SCREEN_RADIO));
        root.findViewById(R.id.btn_wradio_prev).setOnClickListener(v -> {
            stepPreset(-1);
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        });
        btnWPlay.setOnClickListener(v -> togglePlay());
        root.findViewById(R.id.btn_wradio_next).setOnClickListener(v -> {
            stepPreset(1);
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
        });

        segFm = root.findViewById(R.id.seg_band_fm);
        segAm = root.findViewById(R.id.seg_band_am);
        btnFav = root.findViewById(R.id.btn_radio_fav);
        tvFreqBig = root.findViewById(R.id.tv_radio_freq_big);
        tvUnitBig = root.findViewById(R.id.tv_radio_unit_big);
        tvStation = root.findViewById(R.id.tv_radio_station);
        tvRds = root.findViewById(R.id.tv_radio_rds);
        chipStereo = root.findViewById(R.id.chip_stereo);
        chipRds = root.findViewById(R.id.chip_rds);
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

        segFm.setOnClickListener(v -> {
            stopScan();
            band = "FM";
            Prefs.setRadioBand(activity, band);
            refresh();
        });
        segAm.setOnClickListener(v -> {
            stopScan();
            band = "AM";
            Prefs.setRadioBand(activity, band);
            refresh();
        });

        btnFav.setOnClickListener(v -> {
            fav = !fav;
            Prefs.setRadioFav(activity, fav);
            refresh();
        });

        ruler.setOnTuneListener(f -> {
            stopScan();
            setFreq(f);
        });

        root.findViewById(R.id.btn_radio_seek_down).setOnClickListener(v -> {
            stepPreset(-1);
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        });
        root.findViewById(R.id.btn_radio_step_down).setOnClickListener(v -> {
            stopScan();
            if ("FM".equals(band)) {
                setFreq(freqFm - 0.1f);
            } else {
                setFreq(freqAm - 9);
            }
        });
        btnPlay.setOnClickListener(v -> togglePlay());
        root.findViewById(R.id.btn_radio_step_up).setOnClickListener(v -> {
            stopScan();
            if ("FM".equals(band)) {
                setFreq(freqFm + 0.1f);
            } else {
                setFreq(freqAm + 9);
            }
        });
        root.findViewById(R.id.btn_radio_seek_up).setOnClickListener(v -> {
            stepPreset(1);
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
        });

        btnScan.setOnClickListener(v -> {
            if (scanning) {
                stopScan();
            } else if (!"FM".equals(band)) {
                Toast.makeText(activity, R.string.radio_fm_only_scan, Toast.LENGTH_SHORT).show();
            } else {
                scanning = true;
                tvScan.setText(R.string.radio_scan_stop);
                btnScan.setBackgroundResource(R.drawable.v2_pill_primary);
                handler.postDelayed(scanTick, 35L);
            }
        });

        refresh();
    }

    public void stopScan() {
        scanning = false;
        handler.removeCallbacks(scanTick);
        if (tvScan != null) {
            tvScan.setText(R.string.radio_scan);
            btnScan.setBackgroundResource(R.drawable.v2_pill_dark);
        }
    }

    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
    }

    private void togglePlay() {
        playing = !playing;
        sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        refresh();
    }

    private void sendMediaKey(int keyCode) {
        if (audioManager == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }

    private void setFreq(float val) {
        if ("FM".equals(band)) {
            freqFm = Math.round(Math.max(87.5f, Math.min(108.0f, val)) * 10f) / 10f;
            Prefs.setRadioFreqFm(activity, freqFm);
        } else {
            int snapped = 531 + Math.round((Math.max(531f, Math.min(1602f, val)) - 531f) / 9f) * 9;
            freqAm = Math.max(531, Math.min(1602, snapped));
            Prefs.setRadioFreqAm(activity, freqAm);
        }
        refresh();
    }

    private void stepPreset(int dir) {
        stopScan();
        if ("AM".equals(band)) {
            setFreq(freqAm + dir * 9);
            return;
        }
        float[] freqs = new float[6];
        for (int i = 0; i < 6; i++) {
            freqs[i] = Prefs.getPresetFreq(activity, i);
        }
        Arrays.sort(freqs);
        if (dir > 0) {
            for (float f : freqs) {
                if (f > freqFm + 0.05f) {
                    setFreq(f);
                    return;
                }
            }
            setFreq(Math.min(108.0f, freqFm + 1.0f));
        } else {
            for (int i = freqs.length - 1; i >= 0; i--) {
                if (freqs[i] < freqFm - 0.05f) {
                    setFreq(freqs[i]);
                    return;
                }
            }
            setFreq(Math.max(87.5f, freqFm - 1.0f));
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

    private String findStationName(boolean isFm, float f) {
        if (!isFm) {
            return "AM " + Math.round(f) + " kHz";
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
        String stationName = findStationName(isFm, curF);

        int playIconRes = playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow;

        // Widget
        tvWKicker.setText("RÁDIÓ · " + band);
        tvWFreq.setText(freqStr);
        tvWUnit.setText(unit);
        tvWStation.setText(stationName);
        btnWPlay.setImageResource(playIconRes);

        // Screen
        tvFreqBig.setText(freqStr);
        tvUnitBig.setText(unit);
        tvStation.setText(stationName);
        tvRds.setText(isFm ? ("RDS: " + stationName) : "AM sáv – nincs RDS");
        btnPlay.setImageResource(playIconRes);

        segFm.setBackgroundResource(isFm ? R.drawable.v2_seg_item_active : 0);
        segFm.setTextColor(activity.getColor(isFm ? R.color.v2_text : R.color.v2_text_sec));
        segAm.setBackgroundResource(isFm ? 0 : R.drawable.v2_seg_item_active);
        segAm.setTextColor(activity.getColor(isFm ? R.color.v2_text_sec : R.color.v2_text));

        chipStereo.setBackgroundResource(isFm ? R.drawable.v2_chip_lit_bg : R.drawable.v2_chip_bg);
        chipStereo.setTextColor(activity.getColor(isFm ? R.color.v2_accent : R.color.v2_text_sec));
        chipRds.setBackgroundResource(isFm ? R.drawable.v2_chip_lit_bg : R.drawable.v2_chip_bg);
        chipRds.setTextColor(activity.getColor(isFm ? R.color.v2_accent : R.color.v2_text_sec));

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
                stopScan();
                band = "FM";
                Prefs.setRadioBand(activity, band);
                setFreq(Prefs.getPresetFreq(activity, idx));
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
        input.setText(Prefs.getPresetName(activity, index));
        input.setTextColor(activity.getColor(R.color.v2_text));
        input.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        int p = activity.dp(16);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(activity.getString(R.string.radio_preset_dialog_title, index + 1))
                .setView(input)
                .setPositiveButton(R.string.phone_save, (d, w) -> {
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
