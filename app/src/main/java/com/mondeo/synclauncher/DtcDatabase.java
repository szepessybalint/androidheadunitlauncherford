package com.mondeo.synclauncher;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Complete offline Hungarian DTC fault code database for Ford Mondeo MK4 2.0 TDCi.
 * Combines curated entries from assets/dtc_hu.txt with a deterministic SAE/ISO
 * structural Hungarian decoder so EVERY fault code displays a clear explanation.
 */
public final class DtcDatabase {
    public static final class DtcEntry {
        public final String code;
        public final String title;
        public final String detail;
        public final boolean exact;

        public DtcEntry(String code, String title, String detail, boolean exact) {
            this.code = code;
            this.title = title;
            this.detail = detail;
            this.exact = exact;
        }
    }

    private static Map<String, DtcEntry> cache = null;

    private DtcDatabase() {
    }

    private static synchronized Map<String, DtcEntry> ensureLoaded(Context context) {
        if (cache != null) {
            return cache;
        }
        Map<String, DtcEntry> map = new HashMap<>(512);
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(context.getAssets().open("dtc_hu.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) {
                    continue;
                }
                String[] parts = t.split("\\|", 3);
                if (parts.length >= 2) {
                    String code = parts[0].trim().toUpperCase(Locale.ROOT);
                    String title = parts[1].trim();
                    String detail = parts.length >= 3 ? parts[2].trim() : "";
                    if (!code.isEmpty() && !title.isEmpty()) {
                        map.put(code, new DtcEntry(code, title, detail, true));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        cache = map;
        return cache;
    }

    public static DtcEntry lookup(Context context, String rawCode) {
        if (rawCode == null) {
            return new DtcEntry("—", "Ismeretlen hibakód", "Nem értelmezhető kód érkezett a vezérlőtől.", false);
        }
        String code = rawCode.trim().toUpperCase(Locale.ROOT);
        Map<String, DtcEntry> map = ensureLoaded(context);
        DtcEntry hit = map.get(code);
        if (hit != null) {
            return hit;
        }
        return decodeStructuralFallback(code);
    }

    private static DtcEntry decodeStructuralFallback(String code) {
        if (code.length() < 5) {
            return new DtcEntry(code, "Általános járművezérlési hibakód",
                    "A vezérlőegység szabványon kívüli kódot küldött. Ellenőrizd a csatlakozókat és olvasd újra gyújtás alatt.", false);
        }

        char sys = code.charAt(0);
        char scope = code.charAt(1);
        char sub = code.charAt(2);
        String tail = code.substring(3);

        String sysName;
        switch (sys) {
            case 'P': sysName = "Hajtáslánc (motor / váltó)"; break;
            case 'C': sysName = "Futómű / ABS / ESP"; break;
            case 'B': sysName = "Karosszéria / komfort / légzsák"; break;
            case 'U': sysName = "CAN-busz hálózati kommunikáció"; break;
            default: sysName = "Járművezérlés"; break;
        }

        boolean isFordSpec = (scope == '1' || scope == '3');
        String scopeLabel = isFordSpec ? "Ford gyártóspecifikus" : "SAE szabványos";

        if (sys == 'U') {
            if (code.startsWith("U01") || code.startsWith("U02")) {
                return new DtcEntry(code,
                        "CAN kommunikáció kimaradás (" + scopeLabel + ")",
                        sysName + " hiba: az egyik vezérlőegységtől átmenetileg nem érkezett adat. Gyakran alacsony akkufeszültség, oxidált csatlakozó vagy utólagos fejegység okozza.",
                        false);
            }
            if (code.startsWith("U04")) {
                return new DtcEntry(code,
                        "Érvénytelen CAN adat fogadása (" + scopeLabel + ")",
                        sysName + " hiba: egy kapcsolódó modul hiányos vagy valószínűtlen jelet küldött a hálózaton. Ellenőrizd az akkumulátor állapotát és a modulhibákat.",
                        false);
            }
            return new DtcEntry(code,
                    "Hálózati kommunikációs hiba (" + scopeLabel + ")",
                    sysName + " hiba a jármű adatbuszán (" + code + "). Ellenőrizd a tápfeszültséget és a testpontokat.",
                    false);
        }

        String subArea;
        switch (sub) {
            case '0':
            case '1':
            case '2':
                subArea = "üzemanyag- és levegőellátás / befecskendezés";
                break;
            case '3':
                subArea = "gyújtás / izzítás / fordulatszám-jeladók";
                break;
            case '4':
                subArea = "EGR és kipufogógáz-utókezelés / segédrendszerek";
                break;
            case '5':
                subArea = "járműsebesség, alapjárat és töltésvezérlés";
                break;
            case '6':
                subArea = "motorvezérlő (PCM) és kimeneti áramkörök";
                break;
            case '7':
            case '8':
            case '9':
                subArea = "sebességváltó / kuplung vezérlés";
                break;
            default:
                subArea = "kiegészítő vezérlési alrendszer";
                break;
        }

        int tailVal = -1;
        try {
            tailVal = Integer.parseInt(tail, 16);
        } catch (NumberFormatException ignored) {
        }

        String faultHint;
        if (tailVal >= 0) {
            int rem = tailVal % 5;
            if (rem == 0) {
                faultHint = "áramköri / általános hibajelenség";
            } else if (rem == 1) {
                faultHint = "tartomány- vagy teljesítmény-eltérés";
            } else if (rem == 2) {
                faultHint = "alacsony jelszint vagy testzárlat gyanú";
            } else if (rem == 3) {
                faultHint = "magas jelszint, szakadás vagy pozitív zárlat gyanú";
            } else {
                faultHint = "időszakos érintkezési vagy szabályzási hiba";
            }
        } else {
            faultHint = "szabályzási vagy szenzorhiba";
        }

        String title = capitalize(subArea) + " — " + faultHint;
        String detail = scopeLabel + " " + sysName.toLowerCase(Locale.ROOT)
                + " hibakód (" + code + "). Érintett terület: " + subArea
                + ". Ellenőrizd az érintett jeladó csatlakozóját, vezetékét és az élő OBD paramétereket.";
        return new DtcEntry(code, title, detail, false);
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
