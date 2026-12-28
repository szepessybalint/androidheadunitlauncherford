package com.mondeo.synclauncher;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.widget.Toast;

import java.text.Collator;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class AppResolver {
    public static final class AppEntry {
        public final ComponentName component;
        public final String label;
        public final Drawable icon;

        public AppEntry(ComponentName component, String label, Drawable icon) {
            this.component = component;
            this.label = label;
            this.icon = icon;
        }
    }

    private static List<AppEntry> cachedApps = null;

    private AppResolver() {
    }

    public static synchronized void invalidate() {
        cachedApps = null;
    }

    public static synchronized List<AppEntry> getInstalledApps(Context context) {
        if (cachedApps != null) {
            return cachedApps;
        }
        PackageManager pm = context.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(query, 0);
        List<AppEntry> entries = new ArrayList<>(list.size());
        String selfPkg = context.getPackageName();

        for (ResolveInfo ri : list) {
            if (ri.activityInfo == null) {
                continue;
            }
            if (selfPkg.equals(ri.activityInfo.packageName)) {
                continue;
            }
            ComponentName cn = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
            CharSequence rawLabel = ri.loadLabel(pm);
            String label = rawLabel != null ? rawLabel.toString().trim() : ri.activityInfo.packageName;
            Drawable icon = ri.loadIcon(pm);
            entries.add(new AppEntry(cn, label, icon));
        }

        final Collator collator = Collator.getInstance(new Locale("hu", "HU"));
        collator.setStrength(Collator.PRIMARY);
        Collections.sort(entries, (a, b) -> collator.compare(a.label, b.label));

        cachedApps = entries;
        return cachedApps;
    }

    public static AppEntry resolve(Context context, String slotKey) {
        Slots.SlotDef def = Slots.byKey(slotKey);
        if (def == null) {
            return null;
        }
        List<AppEntry> apps = getInstalledApps(context);

        // 1. User manual assignment
        String saved = Prefs.getSlotComponent(context, slotKey);
        if (saved != null && !saved.isEmpty()) {
            ComponentName cn = ComponentName.unflattenFromString(saved);
            if (cn != null) {
                for (AppEntry e : apps) {
                    if (e.component.equals(cn)) {
                        return e;
                    }
                }
            }
        }

        // 2. Candidate package list
        for (String pkg : def.packages) {
            for (AppEntry e : apps) {
                if (e.component.getPackageName().equals(pkg)) {
                    return e;
                }
            }
        }

        // 3. Normalized label keyword / whole word match
        for (AppEntry e : apps) {
            String norm = normalize(e.label);
            for (String kw : def.keywords) {
                if (norm.contains(normalize(kw))) {
                    return e;
                }
            }
            for (String ww : def.wholeWords) {
                Pattern p = Pattern.compile("\\b" + Pattern.quote(normalize(ww)) + "\\b");
                if (p.matcher(norm).find()) {
                    return e;
                }
            }
        }

        return null;
    }

    public static void launchEntry(Context context, AppEntry entry) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setComponent(entry.component);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
            if (svc != null) {
                svc.notifyExternalAppLaunching(isCarPlayPackage(entry.component.getPackageName()));
            }
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, R.string.app_launch_error, Toast.LENGTH_SHORT).show();
        }
    }

    public static boolean isCarPlayPackage(String pkg) {
        if (pkg == null) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("zlink") || lower.contains("carplay") || lower.contains("autokit") || lower.contains("carlink");
    }

    public static void launchSlotOrPick(Context context, String slotKey, Runnable onChanged) {
        AppEntry entry = resolve(context, slotKey);
        if (entry == null) {
            Toast.makeText(context, R.string.app_launch_missing, Toast.LENGTH_SHORT).show();
            AppPickerDialog.show(context, slotKey, onChanged);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setComponent(entry.component);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
            if (svc != null) {
                boolean isCp = Slots.CARPLAY.equals(slotKey) || isCarPlayPackage(entry.component.getPackageName());
                svc.notifyExternalAppLaunching(isCp);
                if (Slots.TORQUE.equals(slotKey)) {
                    svc.pauseForExternalObdApp();
                }
            }
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, R.string.app_launch_error, Toast.LENGTH_SHORT).show();
            AppPickerDialog.show(context, slotKey, onChanged);
        }
    }

    private static String normalize(String input) {
        if (input == null) {
            return "";
        }
        String lower = input.toLowerCase(Locale.ROOT);
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
    }
}
