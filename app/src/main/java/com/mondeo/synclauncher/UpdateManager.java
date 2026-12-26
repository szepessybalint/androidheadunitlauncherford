package com.mondeo.synclauncher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class UpdateManager {
    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int MAX_REDIRECTS = 5;
    private static final long MIN_APK_BYTES = 15_000L;
    private static final Pattern GITHUB_SHORTHAND = Pattern.compile("^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$");
    private static final Pattern GITHUB_URL = Pattern.compile("^https?://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)/?$");

    public static final class UpdateInfo {
        public final boolean isNewer;
        public final int versionCode;
        public final String versionName;
        public final String apkUrl;
        public final String notes;

        public UpdateInfo(boolean isNewer, int versionCode, String versionName, String apkUrl, String notes) {
            this.isNewer = isNewer;
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.notes = notes;
        }
    }

    public interface CheckCallback {
        void onResult(UpdateInfo info);
        void onError(String message);
    }

    public interface DownloadCallback {
        void onProgress(long downloaded, long total);
        void onComplete(File apkFile);
        void onError(String message);
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean pendingInstallOnResume = false;
    private volatile boolean busy = false;

    public UpdateManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public boolean isBusy() {
        return busy;
    }

    public boolean consumePendingInstallOnResume() {
        if (pendingInstallOnResume) {
            pendingInstallOnResume = false;
            return true;
        }
        return false;
    }

    public static int getCurrentVersionCode(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                return (int) pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 1;
        }
    }

    public static String getCurrentVersionName(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "1.0";
        } catch (PackageManager.NameNotFoundException e) {
            return "1.0";
        }
    }

    public static boolean isDirectApkUrl(String rawUrl) {
        if (rawUrl == null) {
            return false;
        }
        String trimmed = rawUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) {
            lower = lower.substring(0, q);
        }
        int h = lower.indexOf('#');
        if (h >= 0) {
            lower = lower.substring(0, h);
        }
        return lower.endsWith(".apk");
    }

    public static String normalizeManifestUrl(String input) {
        if (input == null) {
            return "";
        }
        String s = input.trim();
        Matcher sh = GITHUB_SHORTHAND.matcher(s);
        if (sh.matches()) {
            return "https://api.github.com/repos/" + sh.group(1) + "/" + sh.group(2) + "/releases/latest";
        }
        Matcher gh = GITHUB_URL.matcher(s);
        if (gh.matches()) {
            String repo = gh.group(2);
            if (repo.endsWith(".git")) {
                repo = repo.substring(0, repo.length() - 4);
            }
            return "https://api.github.com/repos/" + gh.group(1) + "/" + repo + "/releases/latest";
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "https://" + s;
        }
        return s;
    }

    public void checkForUpdate(String rawInput, CheckCallback callback) {
        if (busy) {
            return;
        }
        String trimmed = rawInput != null ? rawInput.trim() : "";
        if (trimmed.isEmpty()) {
            callback.onError(appContext.getString(R.string.settings_update_no_url));
            return;
        }

        if (isDirectApkUrl(trimmed)) {
            String url = normalizeManifestUrl(trimmed);
            callback.onResult(new UpdateInfo(true, 0, "APK", url, "Közvetlen APK fájl letöltése."));
            return;
        }

        final String manifestUrl = normalizeManifestUrl(trimmed);
        final int curCode = getCurrentVersionCode(appContext);
        final String curName = getCurrentVersionName(appContext);

        busy = true;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = openWithRedirects(manifestUrl, curName);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("Szerver hiba: HTTP " + code);
                }
                String finalUrl = conn.getURL().toString();
                String body = readStreamToString(conn.getInputStream());
                JSONObject json = new JSONObject(body);

                UpdateInfo info = parseManifest(json, finalUrl, curCode, curName);
                if (info.apkUrl == null || info.apkUrl.isEmpty()) {
                    throw new IOException("Nem található APK letöltési link a válaszban.");
                }
                mainHandler.post(() -> {
                    busy = false;
                    callback.onResult(info);
                });
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "Hálózati hiba.";
                mainHandler.post(() -> {
                    busy = false;
                    callback.onError("Nem sikerült ellenőrizni: " + msg);
                });
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }, "UpdateCheck").start();
    }

    private UpdateInfo parseManifest(JSONObject json, String manifestUrl, int curCode, String curName) throws Exception {
        // GitHub Releases API format
        if (json.has("tag_name") || json.has("assets")) {
            String tag = json.optString("tag_name", "").trim();
            String verName = stripLeadingV(tag);
            String notes = json.optString("body", "").trim();
            String apkUrl = null;
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url", "");
                        break;
                    }
                }
            }
            boolean newer = compareVersionStrings(verName, curName) > 0;
            return new UpdateInfo(newer, 0, verName.isEmpty() ? tag : verName, apkUrl, notes);
        }

        // Custom version.json format
        int remoteCode = json.optInt("versionCode", 0);
        String remoteName = stripLeadingV(json.optString("versionName", ""));
        String rawApk = json.optString("apkUrl", "").trim();
        String notes = json.optString("notes", "").trim();

        String resolvedApk = "";
        if (!rawApk.isEmpty()) {
            resolvedApk = new URL(new URL(manifestUrl), rawApk).toString();
        }

        boolean newer;
        if (remoteCode > 0) {
            newer = remoteCode > curCode;
        } else {
            newer = compareVersionStrings(remoteName, curName) > 0;
        }
        String displayVer = !remoteName.isEmpty()
                ? remoteName
                : (remoteCode > 0 ? String.valueOf(remoteCode) : "?");
        return new UpdateInfo(newer, remoteCode, displayVer, resolvedApk, notes);
    }

    public void downloadApk(String apkUrl, DownloadCallback callback) {
        if (busy) {
            return;
        }
        final String curName = getCurrentVersionName(appContext);
        final String finalUrl = normalizeManifestUrl(apkUrl);
        busy = true;

        new Thread(() -> {
            HttpURLConnection conn = null;
            File dir = new File(appContext.getCacheDir(), "updates");
            File partFile = new File(dir, "update.apk.part");
            File outFile = new File(dir, "update.apk");

            try {
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("Nem sikerült létrehozni az átmeneti mappát.");
                }
                if (partFile.exists()) {
                    partFile.delete();
                }

                conn = openWithRedirects(finalUrl, curName);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("Letöltési hiba: HTTP " + code);
                }

                long total = conn.getContentLengthLong();
                long downloaded = 0L;
                long lastNotify = 0L;

                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(partFile)) {
                    byte[] buf = new byte[16 * 1024];
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        out.write(buf, 0, read);
                        downloaded += read;
                        long now = System.currentTimeMillis();
                        if (now - lastNotify >= 100L) {
                            lastNotify = now;
                            final long d = downloaded;
                            final long t = total;
                            mainHandler.post(() -> callback.onProgress(d, t));
                        }
                    }
                    out.flush();
                }

                if (!isValidApk(partFile)) {
                    partFile.delete();
                    throw new IOException("A letöltött fájl nem érvényes APK csomag. Ellenőrizd a linket!");
                }

                if (outFile.exists()) {
                    outFile.delete();
                }
                if (!partFile.renameTo(outFile)) {
                    throw new IOException("Nem sikerült elmenteni a letöltött APK fájlt.");
                }

                final long finalDownloaded = downloaded;
                mainHandler.post(() -> {
                    busy = false;
                    callback.onProgress(finalDownloaded, total > 0 ? total : finalDownloaded);
                    callback.onComplete(outFile);
                });
            } catch (Exception e) {
                if (partFile.exists()) {
                    partFile.delete();
                }
                String msg = e.getMessage() != null ? e.getMessage() : "Letöltési hiba.";
                mainHandler.post(() -> {
                    busy = false;
                    callback.onError(msg);
                });
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }, "UpdateDownload").start();
    }

    public boolean promptInstall(Activity activity) {
        File outFile = new File(new File(appContext.getCacheDir(), "updates"), "update.apk");
        if (!outFile.exists()) {
            Toast.makeText(activity, "Nincs letöltött frissítés.", Toast.LENGTH_SHORT).show();
            return false;
        }

        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallOnResume = true;
            Toast.makeText(activity, "Engedélyezd az alkalmazás-telepítést, majd lépj vissza!", Toast.LENGTH_LONG).show();
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            perm.setData(Uri.parse("package:" + activity.getPackageName()));
            try {
                activity.startActivity(perm);
            } catch (ActivityNotFoundException e) {
                pendingInstallOnResume = false;
                Toast.makeText(activity, "Nem sikerült megnyitni a telepítési engedélyt.", Toast.LENGTH_SHORT).show();
            }
            return false;
        }

        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(ApkFileProvider.UPDATE_APK_URI, "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(install);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, "Nem sikerült elindítani a telepítőt.", Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private static HttpURLConnection openWithRedirects(String startUrl, String curVersionName) throws IOException {
        String current = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL url = new URL(current);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "MondeoSyncLauncher/" + curVersionName);
            conn.setRequestProperty("Accept", "*/*");

            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("Hibás átirányítás (HTTP " + code + ").");
                }
                current = new URL(url, loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Túl sok átirányítás a szerveren.");
    }

    private static String readStreamToString(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            total += n;
            if (total > 2 * 1024 * 1024) {
                throw new IOException("Túl nagy válasz méret.");
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static boolean isValidApk(File file) {
        if (!file.exists() || file.length() < MIN_APK_BYTES) {
            return false;
        }
        byte[] magic = new byte[4];
        try (FileInputStream fis = new FileInputStream(file)) {
            if (fis.read(magic) != 4) {
                return false;
            }
            return (magic[0] & 0xFF) == 0x50
                    && (magic[1] & 0xFF) == 0x4B
                    && (magic[2] & 0xFF) == 0x03
                    && (magic[3] & 0xFF) == 0x04;
        } catch (IOException e) {
            return false;
        }
    }

    private static String stripLeadingV(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if ((t.startsWith("v") || t.startsWith("V")) && t.length() > 1) {
            return t.substring(1).trim();
        }
        return t;
    }

    private static int compareVersionStrings(String a, String b) {
        if (a == null || a.isEmpty()) return -1;
        if (b == null || b.isEmpty()) return 1;
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = (i < pa.length && !pa[i].isEmpty()) ? safeInt(pa[i]) : 0;
            int vb = (i < pb.length && !pb[i].isEmpty()) ? safeInt(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int safeInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
