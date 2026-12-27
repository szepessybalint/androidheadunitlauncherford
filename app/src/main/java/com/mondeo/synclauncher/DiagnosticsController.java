package com.mondeo.synclauncher;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Dedicated 3-tab screen (SCREEN_DIAG = 5) for:
 *  - Tab 0: Built-in offline Hungarian DTC fault code reader & clearer (#3)
 *  - Tab 1: Interactive 2.0 TDCi Engine Health Test + Cranking Battery Health (#15, #16)
 *  - Tab 2: Maintenance & Technical Inspection Tracker + Auto Odometer (#7)
 */
public final class DiagnosticsController {
    private static final int TAB_DTC = 0;
    private static final int TAB_TEST = 1;
    private static final int TAB_SERVICE = 2;
    private static final long HEALTH_TEST_DURATION_MS = 15_000L;

    private final MainActivity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int activeTab = TAB_DTC;
    private boolean screenActive = false;

    private LinearLayout segTabs;
    private View panelDtc;
    private View panelTest;
    private View panelService;

    // Tab 1: DTC
    private TextView tvDtcSummary;
    private TextView tvDtcMil;
    private Button btnScan;
    private Button btnClear;
    private LinearLayout dtcContainer;
    private boolean dtcBusy = false;

    // Tab 2: 2.0 TDCi Health Test
    private TextView tvTestStatus;
    private ProgressBar progressTest;
    private Button btnTestStart;
    private TextView tvBattBadge;
    private TextView tvBattDesc;
    private TextView tvRailBadge;
    private TextView tvRailDesc;
    private TextView tvMafBadge;
    private TextView tvMafDesc;
    private TextView tvTurboBadge;
    private TextView tvTurboDesc;

    private boolean testRunning = false;
    private long testStartMs = 0L;
    private final List<Float> sampleRail = new ArrayList<>();
    private final List<Float> sampleVolts = new ArrayList<>();
    private final List<Float> sampleMaf = new ArrayList<>();
    private final List<Float> sampleRpm = new ArrayList<>();
    private final List<Float> sampleEgrErr = new ArrayList<>();
    private final List<Float> sampleMap = new ArrayList<>();
    private final List<Float> sampleBaro = new ArrayList<>();
    private final List<Float> sampleCoolant = new ArrayList<>();
    private final List<Float> sampleIat = new ArrayList<>();

    // Tab 3: Service & Inspection
    private TextView tvExamDate;
    private TextView tvExamSub;
    private TextView tvOilRem;
    private TextView tvOilSub;
    private ProgressBar progressOil;
    private TextView tvOdo;

    private VehicleTelemetryService.Snapshot lastSnap = null;

    private final Runnable testTick = new Runnable() {
        @Override
        public void run() {
            if (!testRunning) return;
            long elapsed = System.currentTimeMillis() - testStartMs;
            int pct = (int) Math.min(100, (elapsed * 100L) / HEALTH_TEST_DURATION_MS);
            if (progressTest != null) progressTest.setProgress(pct);
            long remSec = Math.max(0, (HEALTH_TEST_DURATION_MS - elapsed + 999L) / 1000L);
            if (tvTestStatus != null) {
                tvTestStatus.setText("2.0 TDCi vizsgálat folyamatban… (" + remSec + " mp • Rail minták: " + sampleRail.size() + ")");
            }
            if (lastSnap != null) {
                collectHealthSample(lastSnap);
            }
            if (elapsed >= HEALTH_TEST_DURATION_MS) {
                finishHealthTest();
            } else {
                handler.postDelayed(this, 250L);
            }
        }
    };

    public DiagnosticsController(MainActivity activity) {
        this.activity = activity;
    }

    public void bindViews(View root) {
        if (root == null) return;
        segTabs = root.findViewById(R.id.seg_diag_tabs);
        panelDtc = root.findViewById(R.id.diag_panel_dtc);
        panelTest = root.findViewById(R.id.diag_panel_test);
        panelService = root.findViewById(R.id.diag_panel_service);

        View btnBack = root.findViewById(R.id.btn_diag_back);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> activity.showScreen(MainActivity.SCREEN_VEHICLE));
        }

        tvDtcSummary = root.findViewById(R.id.tv_dtc_summary);
        tvDtcMil = root.findViewById(R.id.tv_dtc_mil);
        btnScan = root.findViewById(R.id.btn_diag_scan);
        btnClear = root.findViewById(R.id.btn_diag_clear);
        View btnPidInfo = root.findViewById(R.id.btn_diag_pid_info);
        dtcContainer = root.findViewById(R.id.dtc_list_container);

        if (btnScan != null) btnScan.setOnClickListener(v -> startDtcScan());
        if (btnClear != null) btnClear.setOnClickListener(v -> confirmDtcClear());
        if (btnPidInfo != null) {
            btnPidInfo.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                String msg = svc != null ? svc.getDiagnosticsText() : "A telemetria szolgáltatás még indul…";
                new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("PID Diagnosztika & Sebesség")
                        .setMessage(msg)
                        .setPositiveButton("Olaj újraszkennelés", (d, w) -> {
                            if (svc != null) svc.requestRescanOil();
                            Toast.makeText(activity, "Olaj/CHT PID újraszkennelés indítva…", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("Bezárás", null)
                        .show();
            });
        }

        tvTestStatus = root.findViewById(R.id.tv_test_status);
        progressTest = root.findViewById(R.id.progress_diag_test);
        btnTestStart = root.findViewById(R.id.btn_diag_test_start);
        tvBattBadge = root.findViewById(R.id.tv_test_batt_badge);
        tvBattDesc = root.findViewById(R.id.tv_test_batt_desc);
        tvRailBadge = root.findViewById(R.id.tv_test_rail_badge);
        tvRailDesc = root.findViewById(R.id.tv_test_rail_desc);
        tvMafBadge = root.findViewById(R.id.tv_test_maf_badge);
        tvMafDesc = root.findViewById(R.id.tv_test_maf_desc);
        tvTurboBadge = root.findViewById(R.id.tv_test_turbo_badge);
        tvTurboDesc = root.findViewById(R.id.tv_test_turbo_desc);
        if (btnTestStart != null) btnTestStart.setOnClickListener(v -> startHealthTest());

        tvExamDate = root.findViewById(R.id.tv_maint_exam_date);
        tvExamSub = root.findViewById(R.id.tv_maint_exam_sub);
        tvOilRem = root.findViewById(R.id.tv_maint_oil_rem);
        tvOilSub = root.findViewById(R.id.tv_maint_oil_sub);
        progressOil = root.findViewById(R.id.progress_maint_oil);
        tvOdo = root.findViewById(R.id.tv_maint_odo);

        View btnExamSet = root.findViewById(R.id.btn_maint_exam_set);
        if (btnExamSet != null) btnExamSet.setOnClickListener(v -> pickExamDate());
        View btnOilEdit = root.findViewById(R.id.btn_maint_oil_edit);
        if (btnOilEdit != null) btnOilEdit.setOnClickListener(v -> showOilEditDialog());
        View btnOilNow = root.findViewById(R.id.btn_maint_oil_now);
        if (btnOilNow != null) btnOilNow.setOnClickListener(v -> markOilChangedNow());
        View btnOdoSet = root.findViewById(R.id.btn_maint_odo_set);
        if (btnOdoSet != null) btnOdoSet.setOnClickListener(v -> showOdoEditDialog());

        buildTabs();
        renderDtcEmptyHint();
        refreshServiceUi();
        refreshCrankCardOnly();
    }

    public void setScreenActive(boolean active) {
        this.screenActive = active;
        if (active) {
            refreshServiceUi();
            refreshCrankCardOnly();
        } else if (testRunning) {
            cancelHealthTest();
        }
    }

    public void openTab(int tabIndex) {
        activeTab = tabIndex;
        buildTabs();
        if (panelDtc != null) panelDtc.setVisibility(tabIndex == TAB_DTC ? View.VISIBLE : View.GONE);
        if (panelTest != null) panelTest.setVisibility(tabIndex == TAB_TEST ? View.VISIBLE : View.GONE);
        if (panelService != null) panelService.setVisibility(tabIndex == TAB_SERVICE ? View.VISIBLE : View.GONE);
        if (tabIndex == TAB_SERVICE) refreshServiceUi();
        if (tabIndex == TAB_TEST) refreshCrankCardOnly();
    }

    public void onTelemetrySnapshot(VehicleTelemetryService.Snapshot s) {
        this.lastSnap = s;
        if (!screenActive) return;
        if (testRunning && activeTab == TAB_TEST) {
            collectHealthSample(s);
        } else if (activeTab == TAB_SERVICE) {
            refreshOdoOnly(s.currentOdometerKm);
        }
    }

    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) svc.setHealthTestFastRail(false);
    }

    private void buildTabs() {
        if (segTabs == null) return;
        segTabs.removeAllViews();
        String[] labels = {
                activity.getString(R.string.diag_tab_dtc),
                activity.getString(R.string.diag_tab_test),
                activity.getString(R.string.diag_tab_service)
        };
        for (int i = 0; i < labels.length; i++) {
            final int tab = i;
            TextView tv = new TextView(activity);
            tv.setText(labels[i]);
            tv.setTextSize(12f);
            tv.setTypeface(tv.getTypeface(), Typeface.BOLD);
            tv.setPadding(activity.dp(11), activity.dp(6), activity.dp(11), activity.dp(6));
            tv.setClickable(true);
            tv.setFocusable(true);
            boolean active = (tab == activeTab);
            tv.setBackgroundResource(active ? R.drawable.v2_seg_item_active : 0);
            tv.setTextColor(activity.getColor(active ? R.color.v2_text : R.color.v2_text_sec));
            tv.setOnClickListener(v -> openTab(tab));
            segTabs.addView(tv);
        }
    }

    /* ===== Tab 1: Offline Hungarian DTC Reader / Clearer ===== */
    private void renderDtcEmptyHint() {
        if (dtcContainer == null) return;
        dtcContainer.removeAllViews();
        TextView hint = new TextView(activity);
        hint.setText("Érintsd meg az \"Olvasás\" gombot a tárolt (Mode 03) és függőben lévő (Mode 07) hibakódok beolvasásához.\n\nMinden hibakód teljes magyar leírással és Mondeo MK4 2.0 TDCi tippekkel jelenik meg internetkapcsolat nélkül is.");
        hint.setTextColor(activity.getColor(R.color.v2_text_sec));
        hint.setTextSize(13f);
        hint.setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(16));
        hint.setBackgroundResource(R.drawable.v2_subcard_bg);
        dtcContainer.addView(hint);
    }

    private void startDtcScan() {
        if (dtcBusy) return;
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc == null) {
            Toast.makeText(activity, "OBD2 szolgáltatás még indul…", Toast.LENGTH_SHORT).show();
            return;
        }
        dtcBusy = true;
        if (btnScan != null) btnScan.setEnabled(false);
        if (tvDtcSummary != null) {
            tvDtcSummary.setText("Hibakódok olvasása folyamatban…");
            tvDtcSummary.setTextColor(activity.getColor(R.color.v2_accent));
        }
        svc.requestDtcScan(res -> {
            dtcBusy = false;
            if (btnScan != null) btnScan.setEnabled(true);
            renderDtcResult(res);
        });
    }

    private void renderDtcResult(Elm327Client.DtcScanResult res) {
        if (dtcContainer == null) return;
        dtcContainer.removeAllViews();

        if (!res.success) {
            if (tvDtcSummary != null) {
                tvDtcSummary.setText("Nem sikerült beolvasni");
                tvDtcSummary.setTextColor(activity.getColor(R.color.v2_yellow));
            }
            if (tvDtcMil != null) tvDtcMil.setText(res.message);
            TextView err = new TextView(activity);
            err.setText(res.message);
            err.setTextColor(activity.getColor(R.color.v2_text));
            err.setTextSize(13.5f);
            err.setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(16));
            err.setBackgroundResource(R.drawable.v2_subcard_bg);
            dtcContainer.addView(err);
            return;
        }

        if (res.codes.isEmpty()) {
            if (tvDtcSummary != null) {
                tvDtcSummary.setText("✓ Nincs hibakód — A motorvezérlő hibamentes");
                tvDtcSummary.setTextColor(activity.getColor(R.color.v2_green));
            }
            if (tvDtcMil != null) {
                tvDtcMil.setText("Check Engine (MIL): KI  •  Tárolt: 0  •  Függőben: 0");
            }
            LinearLayout okCard = new LinearLayout(activity);
            okCard.setOrientation(LinearLayout.VERTICAL);
            okCard.setBackgroundResource(R.drawable.v2_subcard_bg);
            int p = activity.dp(18);
            okCard.setPadding(p, p, p, p);
            TextView t = new TextView(activity);
            t.setText("✓ Minden rendben");
            t.setTextColor(activity.getColor(R.color.v2_green));
            t.setTextSize(18f);
            t.setTypeface(t.getTypeface(), Typeface.BOLD);
            TextView sub = new TextView(activity);
            sub.setText("A Mode 03 (tárolt) és Mode 07 (függőben lévő) lekérdezés egyetlen hibakódot sem talált.");
            sub.setTextColor(activity.getColor(R.color.v2_text_sec));
            sub.setTextSize(13f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = activity.dp(4);
            sub.setLayoutParams(slp);
            okCard.addView(t);
            okCard.addView(sub);
            dtcContainer.addView(okCard);
            return;
        }

        int stored = 0, pend = 0;
        for (Elm327Client.RawDtc c : res.codes) {
            if (c.pending) pend++;
            else stored++;
        }
        if (tvDtcSummary != null) {
            tvDtcSummary.setText(String.format(Locale.US, "%d hibakód található", res.codes.size()));
            tvDtcSummary.setTextColor(activity.getColor(stored > 0 ? R.color.v2_red : R.color.v2_yellow));
        }
        if (tvDtcMil != null) {
            tvDtcMil.setText(String.format(Locale.US, "Check Engine (MIL): %s  •  Tárolt: %d  •  Függőben: %d",
                    res.milOn ? "VILÁGÍT" : "KI", stored, pend));
        }

        for (Elm327Client.RawDtc raw : res.codes) {
            DtcDatabase.DtcEntry entry = DtcDatabase.lookup(activity, raw.code);
            dtcContainer.addView(buildDtcCard(entry, raw.pending));
        }
    }

    private View buildDtcCard(DtcDatabase.DtcEntry entry, boolean pending) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.v2_subcard_bg);
        int p = activity.dp(13);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = activity.dp(8);
        card.setLayoutParams(clp);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView codeTv = new TextView(activity);
        codeTv.setText(entry.code);
        codeTv.setTextColor(0xFFFFFFFF);
        codeTv.setTextSize(15f);
        codeTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        GradientDrawable codeBg = new GradientDrawable();
        codeBg.setCornerRadius(activity.dp(8));
        codeBg.setColor(pending ? 0x33FFD60A : 0x33FF453A);
        codeTv.setBackground(codeBg);
        codeTv.setPadding(activity.dp(10), activity.dp(4), activity.dp(10), activity.dp(4));

        TextView titleTv = new TextView(activity);
        titleTv.setText(entry.title);
        titleTv.setTextColor(activity.getColor(R.color.v2_text));
        titleTv.setTextSize(14.5f);
        titleTv.setTypeface(titleTv.getTypeface(), Typeface.BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = activity.dp(10);
        titleTv.setLayoutParams(tlp);

        TextView badge = new TextView(activity);
        badge.setText(pending ? "FÜGGŐBEN" : "TÁROLT");
        badge.setTextColor(activity.getColor(pending ? R.color.v2_yellow : R.color.v2_red));
        badge.setTextSize(10f);
        badge.setTypeface(badge.getTypeface(), Typeface.BOLD);
        badge.setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3));

        top.addView(codeTv);
        top.addView(titleTv);
        top.addView(badge);

        TextView detailTv = new TextView(activity);
        detailTv.setText(entry.detail);
        detailTv.setTextColor(activity.getColor(R.color.v2_text_sec));
        detailTv.setTextSize(12.5f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = activity.dp(6);
        detailTv.setLayoutParams(dlp);

        card.addView(top);
        card.addView(detailTv);
        return card;
    }

    private void confirmDtcClear() {
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Hibakódok törlése (Mode 04)")
                .setMessage("Biztosan törölni szeretnéd a tárolt hibakódokat és eloltod a Check Engine lámpát?\n\nTörlés után gyújtás alatt újraolvassuk a vezérlőt.")
                .setPositiveButton("Törlés", (d, w) -> {
                    VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                    if (svc == null) return;
                    if (tvDtcSummary != null) tvDtcSummary.setText("Hibakódok törlése…");
                    svc.requestDtcClear((ok, msg) -> {
                        Toast.makeText(activity, ok ? msg : "Sikertelen: " + msg, Toast.LENGTH_LONG).show();
                        if (ok) startDtcScan();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /* ===== Tab 2: 2.0 TDCi Health Test & Cranking Battery (#15, #16) ===== */
    private void refreshCrankCardOnly() {
        if (tvBattBadge == null || testRunning) return;
        float crankV = Prefs.getLastCrankMinVolts(activity);
        if (Float.isNaN(crankV)) {
            tvBattBadge.setText("Indításra vár");
            tvBattBadge.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvBattDesc.setText("A következő motorindításkor automatikusan mérjük a téli akkufeszültség-esést.");
        } else if (crankV >= 10.3f) {
            tvBattBadge.setText(String.format(Locale.US, "Kiváló (%.1f V)", crankV));
            tvBattBadge.setTextColor(activity.getColor(R.color.v2_green));
            tvBattDesc.setText("Utolsó indítási mélypont kiváló tartományban (≥ 10.3 V). Indítsd a tesztet a Smart Charge méréshez!");
        } else if (crankV >= 9.6f) {
            tvBattBadge.setText(String.format(Locale.US, "Gyengül (%.1f V)", crankV));
            tvBattBadge.setTextColor(activity.getColor(R.color.v2_yellow));
            tvBattDesc.setText("Az indítási feszültség már kissé esik (9.6–10.2 V). Télen érdemes rátölteni.");
        } else {
            tvBattBadge.setText(String.format(Locale.US, "Gyenge akku (%.1f V)", crankV));
            tvBattBadge.setTextColor(activity.getColor(R.color.v2_red));
            tvBattDesc.setText("Kritikusan alacsony indítási feszültség (< 9.6 V) — akkuteszt / csere javasolt!");
        }
    }

    private void startHealthTest() {
        if (testRunning) {
            cancelHealthTest();
            return;
        }
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc == null) return;

        sampleRail.clear();
        sampleVolts.clear();
        sampleMaf.clear();
        sampleRpm.clear();
        sampleEgrErr.clear();
        sampleMap.clear();
        sampleBaro.clear();
        sampleCoolant.clear();
        sampleIat.clear();

        testRunning = true;
        testStartMs = System.currentTimeMillis();
        svc.setHealthTestFastRail(true);
        if (progressTest != null) {
            progressTest.setVisibility(View.VISIBLE);
            progressTest.setProgress(0);
        }
        if (btnTestStart != null) btnTestStart.setText("Leállítás");
        handler.removeCallbacks(testTick);
        handler.post(testTick);
    }

    private void cancelHealthTest() {
        testRunning = false;
        handler.removeCallbacks(testTick);
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) svc.setHealthTestFastRail(false);
        if (progressTest != null) progressTest.setVisibility(View.GONE);
        if (btnTestStart != null) btnTestStart.setText("Teszt indítása");
        if (tvTestStatus != null) tvTestStatus.setText("Teszt megszakítva.");
    }

    private void collectHealthSample(VehicleTelemetryService.Snapshot s) {
        if (!Float.isNaN(s.railPressureBar)) sampleRail.add(s.railPressureBar);
        if (!Float.isNaN(s.volts)) sampleVolts.add(s.volts);
        if (!Float.isNaN(s.mafGs)) sampleMaf.add(s.mafGs);
        if (!Float.isNaN(s.rpm)) sampleRpm.add(s.rpm);
        if (!Float.isNaN(s.egrErrPct)) sampleEgrErr.add(s.egrErrPct);
        if (!Float.isNaN(s.mapKpa)) sampleMap.add(s.mapKpa);
        if (!Float.isNaN(s.baroKpa)) sampleBaro.add(s.baroKpa);
        if (!Float.isNaN(s.coolantTempC)) sampleCoolant.add(s.coolantTempC);
        if (!Float.isNaN(s.intakeTempC)) sampleIat.add(s.intakeTempC);
    }

    private void finishHealthTest() {
        testRunning = false;
        handler.removeCallbacks(testTick);
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) svc.setHealthTestFastRail(false);
        if (progressTest != null) progressTest.setProgress(100);
        if (btnTestStart != null) btnTestStart.setText("Új teszt");
        if (tvTestStatus != null) tvTestStatus.setText("✓ Vizsgálat kész — 2.0 TDCi kiértékelés frissítve");

        // 1) Battery & Smart Charge
        float vAvg = avg(sampleVolts);
        float crankV = Prefs.getLastCrankMinVolts(activity);
        if (Float.isNaN(vAvg)) {
            tvBattBadge.setText("Nincs feszültség adat");
            tvBattBadge.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvBattDesc.setText("Kapcsolj OBD2 adaptert vagy várj az MCU feszültségre.");
        } else {
            boolean okCharge = (vAvg >= 13.5f && vAvg <= 14.95f);
            boolean warnCharge = (vAvg >= 12.8f && vAvg < 13.5f) || (vAvg > 14.95f && vAvg <= 15.2f);
            String crankTxt = Float.isNaN(crankV) ? "nincs még mérve" : String.format(Locale.US, "%.1f V", crankV);
            tvBattBadge.setText(String.format(Locale.US, "%s (%.2f V)",
                    okCharge ? "Kiváló" : (warnCharge ? "Figyelendő" : "Eltérés!"), vAvg));
            tvBattBadge.setTextColor(activity.getColor(okCharge ? R.color.v2_green
                    : (warnCharge ? R.color.v2_yellow : R.color.v2_red)));
            tvBattDesc.setText("Smart Charge átlag: " + String.format(Locale.US, "%.2f V", vAvg)
                    + "  •  Indítási min: " + crankTxt + "  (normál: 13.6–14.9 V)");
        }

        // 2) Common-Rail stability (SCV / injectors)
        if (sampleRail.size() < 4) {
            tvRailBadge.setText("Nincs Rail PID (0123)");
            tvRailBadge.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvRailDesc.setText("Járó motor és aktív OBD kapcsolat mellett mérhető a Common-Rail nyomásstabilitás.");
        } else {
            float rMin = min(sampleRail), rMax = max(sampleRail), rAvg = avg(sampleRail);
            float halfSwing = (rMax - rMin) * 0.5f;
            boolean okRail = halfSwing <= 20f;
            boolean warnRail = halfSwing <= 38f;
            tvRailBadge.setText(String.format(Locale.US, "%s (±%.0f bar)",
                    okRail ? "Stabil" : (warnRail ? "Enyhe ingadozás" : "Erős ingadozás!"), halfSwing));
            tvRailBadge.setTextColor(activity.getColor(okRail ? R.color.v2_green
                    : (warnRail ? R.color.v2_yellow : R.color.v2_red)));
            tvRailDesc.setText(String.format(Locale.US,
                    "Átlag: %.0f bar (min %.0f / max %.0f bar, %d minta). %s",
                    rAvg, rMin, rMax, sampleRail.size(),
                    okRail ? "Az SCV hozamszelep és a nagynyomású kör stabil."
                            : "Ingadozás esetén ellenőrizd az üzemanyagszűrőt és az SCV szelepet!"));
        }

        // 3) MAF & EGR
        float mafAvg = avg(sampleMaf);
        float egrErrAvg = avgAbs(sampleEgrErr);
        if (Float.isNaN(mafAvg)) {
            tvMafBadge.setText("Nincs MAF adat");
            tvMafBadge.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvMafDesc.setText("A 0110 MAF légtömegmérő adat nem érkezett meg a teszt alatt.");
        } else {
            boolean okMaf = mafAvg >= 5.0f && mafAvg <= 220f && (Float.isNaN(egrErrAvg) || egrErrAvg <= 12f);
            tvMafBadge.setText(String.format(Locale.US, "%s (%.1f g/s)", okMaf ? "Rendben" : "Eltérés", mafAvg));
            tvMafBadge.setTextColor(activity.getColor(okMaf ? R.color.v2_green : R.color.v2_yellow));
            tvMafDesc.setText("Átlag MAF: " + String.format(Locale.US, "%.1f g/s", mafAvg)
                    + (Float.isNaN(egrErrAvg) ? "" : String.format(Locale.US, "  •  EGR eltérés: ±%.1f%%", egrErrAvg))
                    + (okMaf ? " — légellátás életszerű." : " — ellenőrizd a szívócsövet / EGR szelepet."));
        }

        // 4) Turbo / Intercooler & Thermal
        float mapAvg = avg(sampleMap);
        float baroAvg = avg(sampleBaro);
        float cltAvg = avg(sampleCoolant);
        float iatAvg = avg(sampleIat);
        if (Float.isNaN(mapAvg) && Float.isNaN(cltAvg)) {
            tvTurboBadge.setText("Nincs szenzor adat");
            tvTurboBadge.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvTurboDesc.setText("Aktív OBD2 kapcsolat szükséges a turbó- és hőteszthez.");
        } else {
            boolean mapOk = Float.isNaN(mapAvg) || (mapAvg >= 85f && mapAvg <= 265f);
            boolean cltOk = Float.isNaN(cltAvg) || (cltAvg >= 15f && cltAvg <= 105f);
            boolean allOk = mapOk && cltOk;
            tvTurboBadge.setText(allOk ? "Rendben" : "Ellenőrizendő");
            tvTurboBadge.setTextColor(activity.getColor(allOk ? R.color.v2_green : R.color.v2_yellow));
            StringBuilder sb = new StringBuilder();
            if (!Float.isNaN(mapAvg)) {
                float b = Float.isNaN(baroAvg) ? 101.3f : baroAvg;
                sb.append(String.format(Locale.US, "MAP: %.0f kPa (%.2f bar) ", mapAvg, (mapAvg - b) / 100f));
            }
            if (!Float.isNaN(cltAvg)) sb.append(String.format(Locale.US, "• Vízhő: %.0f°C ", cltAvg));
            if (!Float.isNaN(iatAvg)) sb.append(String.format(Locale.US, "• IAT: %.0f°C", iatAvg));
            tvTurboDesc.setText(sb.toString().trim());
        }
    }

    /* ===== Tab 3: Maintenance & Inspection Tracker (#7) ===== */
    public void refreshServiceUi() {
        if (tvExamDate == null) return;

        // 1) Műszaki vizsga
        String examStr = Prefs.getExamExpiryDate(activity);
        if (examStr.isEmpty()) {
            tvExamDate.setText("Nincs megadva");
            tvExamDate.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvExamSub.setText("Állítsd be a forgalmiban szereplő érvényességi dátumot.");
        } else {
            tvExamDate.setText(examStr);
            try {
                long days = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(examStr));
                if (days < 0) {
                    tvExamDate.setTextColor(activity.getColor(R.color.v2_red));
                    tvExamSub.setText("LEJÁRT " + (-days) + " napja!");
                } else if (days <= 30) {
                    tvExamDate.setTextColor(activity.getColor(R.color.v2_yellow));
                    tvExamSub.setText("Figyelem: " + days + " nap múlva lejár!");
                } else {
                    tvExamDate.setTextColor(activity.getColor(R.color.v2_green));
                    tvExamSub.setText("Hátralévő idő: " + days + " nap");
                }
            } catch (Exception e) {
                tvExamDate.setTextColor(activity.getColor(R.color.v2_text));
                tvExamSub.setText("Érvénytelen dátumformátum.");
            }
        }

        // 2) Olajcsere
        String oilDate = Prefs.getOilChangeDate(activity);
        int oilKm = Prefs.getOilChangeKm(activity);
        int interval = Prefs.getOilIntervalKm(activity);
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        float curOdo = svc != null ? svc.getCurrentOdometerKm() : Prefs.getCurrentOdometerKm(activity);

        if (oilKm <= 0 && oilDate.isEmpty()) {
            tvOilRem.setText("Nincs rögzítve");
            tvOilRem.setTextColor(activity.getColor(R.color.v2_text_sec));
            tvOilSub.setText("Periódus: " + fmtKm(interval) + " km — használd a \"Szerkesztés\" vagy \"Most cseréltem\" gombot.");
            if (progressOil != null) progressOil.setProgress(0);
        } else if (oilKm > 0 && curOdo > 0f) {
            int used = Math.max(0, Math.round(curOdo) - oilKm);
            int rem = interval - used;
            int pct = Math.max(0, Math.min(100, (used * 100) / Math.max(1, interval)));
            if (progressOil != null) progressOil.setProgress(pct);
            if (rem < 0) {
                tvOilRem.setText("ESEDÉKES! (" + fmtKm(-rem) + " km túllépés)");
                tvOilRem.setTextColor(activity.getColor(R.color.v2_red));
            } else if (rem <= 800) {
                tvOilRem.setText("Hátralévő: " + fmtKm(rem) + " km");
                tvOilRem.setTextColor(activity.getColor(R.color.v2_yellow));
            } else {
                tvOilRem.setText("Hátralévő: " + fmtKm(rem) + " km");
                tvOilRem.setTextColor(activity.getColor(R.color.v2_green));
            }
            tvOilSub.setText("Utolsó csere: " + (oilDate.isEmpty() ? "—" : oilDate)
                    + " (" + fmtKm(oilKm) + " km)  •  Periódus: " + fmtKm(interval) + " km");
        } else {
            tvOilRem.setText(oilDate.isEmpty() ? (fmtKm(oilKm) + " km-nél") : oilDate);
            tvOilRem.setTextColor(activity.getColor(R.color.v2_text));
            tvOilSub.setText("Add meg alul a jelenlegi km-óra állást a hátralévő km számításához!");
            if (progressOil != null) progressOil.setProgress(0);
        }

        // 3) Odometer
        refreshOdoOnly(curOdo);
    }

    private void refreshOdoOnly(float odoKm) {
        if (tvOdo == null) return;
        if (odoKm <= 0f) {
            tvOdo.setText("Nincs beállítva");
            tvOdo.setTextColor(activity.getColor(R.color.v2_text_sec));
        } else {
            tvOdo.setText(fmtKm(Math.round(odoKm)) + " km");
            tvOdo.setTextColor(activity.getColor(R.color.v2_text));
        }
    }

    private void pickExamDate() {
        Calendar cal = Calendar.getInstance();
        String cur = Prefs.getExamExpiryDate(activity);
        if (!cur.isEmpty()) {
            try {
                LocalDate ld = LocalDate.parse(cur);
                cal.set(ld.getYear(), ld.getMonthValue() - 1, ld.getDayOfMonth());
            } catch (Exception ignored) {
            }
        }
        new DatePickerDialog(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert,
                (view, y, m, d) -> {
                    String iso = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d);
                    Prefs.setExamExpiryDate(activity, iso);
                    refreshServiceUi();
                    Toast.makeText(activity, "Műszaki vizsga mentve: " + iso, Toast.LENGTH_SHORT).show();
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH))
                .show();
    }

    private void markOilChangedNow() {
        String today = LocalDate.now().toString();
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        float curOdo = svc != null ? svc.getCurrentOdometerKm() : Prefs.getCurrentOdometerKm(activity);
        Prefs.setOilChangeDate(activity, today);
        if (curOdo > 0f) {
            Prefs.setOilChangeKm(activity, Math.round(curOdo));
        }
        refreshServiceUi();
        Toast.makeText(activity, "Olajcsere rögzítve: " + today
                + (curOdo > 0f ? (" (" + fmtKm(Math.round(curOdo)) + " km)") : ""), Toast.LENGTH_LONG).show();
    }

    private void showOilEditDialog() {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int p = activity.dp(16);
        form.setPadding(p, p / 2, p, p / 2);

        TextView lDate = new TextView(activity);
        lDate.setText("Olajcsere dátuma (ÉÉÉÉ-HH-NN):");
        lDate.setTextColor(activity.getColor(R.color.v2_text_sec));
        EditText etDate = new EditText(activity);
        etDate.setText(Prefs.getOilChangeDate(activity).isEmpty() ? LocalDate.now().toString() : Prefs.getOilChangeDate(activity));
        etDate.setTextColor(activity.getColor(R.color.v2_text));

        TextView lKm = new TextView(activity);
        lKm.setText("Olajcserekori km-óra állás:");
        lKm.setTextColor(activity.getColor(R.color.v2_text_sec));
        EditText etKm = new EditText(activity);
        etKm.setInputType(InputType.TYPE_CLASS_NUMBER);
        etKm.setText(Prefs.getOilChangeKm(activity) > 0 ? String.valueOf(Prefs.getOilChangeKm(activity)) : "");
        etKm.setTextColor(activity.getColor(R.color.v2_text));

        TextView lInt = new TextView(activity);
        lInt.setText("Csereperiódus (km, pl. 10000):");
        lInt.setTextColor(activity.getColor(R.color.v2_text_sec));
        EditText etInt = new EditText(activity);
        etInt.setInputType(InputType.TYPE_CLASS_NUMBER);
        etInt.setText(String.valueOf(Prefs.getOilIntervalKm(activity)));
        etInt.setTextColor(activity.getColor(R.color.v2_text));

        form.addView(lDate); form.addView(etDate);
        form.addView(lKm);   form.addView(etKm);
        form.addView(lInt);  form.addView(etInt);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Olajcsere adatainak szerkesztése")
                .setView(form)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    Prefs.setOilChangeDate(activity, etDate.getText().toString().trim());
                    try {
                        String ks = etKm.getText().toString().trim();
                        if (!ks.isEmpty()) Prefs.setOilChangeKm(activity, Integer.parseInt(ks));
                    } catch (NumberFormatException ignored) {
                    }
                    try {
                        String is = etInt.getText().toString().trim();
                        if (!is.isEmpty()) Prefs.setOilIntervalKm(activity, Integer.parseInt(is));
                    } catch (NumberFormatException ignored) {
                    }
                    refreshServiceUi();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showOdoEditDialog() {
        EditText et = new EditText(activity);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        float cur = Prefs.getCurrentOdometerKm(activity);
        et.setText(cur > 0f ? String.valueOf(Math.round(cur)) : "");
        et.setHint("pl. 284500");
        et.setTextColor(activity.getColor(R.color.v2_text));
        et.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        int p = activity.dp(16);
        et.setPadding(p, p, p, p);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Jelenlegi km-óra állás")
                .setMessage("Add meg a műszerfalon látható km-állást. Ezután az OBD2 sebességjelből automatikusan növekszik.")
                .setView(et)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    try {
                        float val = Float.parseFloat(et.getText().toString().trim());
                        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                        if (svc != null) svc.setManualOdometerKm(val);
                        else Prefs.setCurrentOdometerKm(activity, val);
                        refreshServiceUi();
                    } catch (NumberFormatException ignored) {
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    public static String fmtKm(int km) {
        return String.format(Locale.US, "%,d", km).replace(',', ' ');
    }

    private static float avg(List<Float> xs) {
        if (xs.isEmpty()) return Float.NaN;
        double sum = 0;
        for (float f : xs) sum += f;
        return (float) (sum / xs.size());
    }

    private static float avgAbs(List<Float> xs) {
        if (xs.isEmpty()) return Float.NaN;
        double sum = 0;
        for (float f : xs) sum += Math.abs(f);
        return (float) (sum / xs.size());
    }

    private static float min(List<Float> xs) {
        float m = Float.MAX_VALUE;
        for (float f : xs) if (f < m) m = f;
        return m;
    }

    private static float max(List<Float> xs) {
        float m = -Float.MAX_VALUE;
        for (float f : xs) if (f > m) m = f;
        return m;
    }
}
