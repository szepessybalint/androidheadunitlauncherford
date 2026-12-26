# Mondeo SYNC Launcher v2.1 (Ossuret S6 / Ford Mondeo MK4)

CarPlay-ihletésű, letisztult Android kezdőképernyő (launcher) **Ossuret S6 (6/64 GB, QF001 / ROCO K706, UIS7862)** fejegységre, a saját **Ford logóddal** (alkalmazásikon, oldalsáv és indítóanimáció), **valódi hardveres Rádió integrációval**, **képernyőarány-beállítással**, valamint **beépített GitHub OTA frissítővel**.

## 1. Fő funkciók (v2.1)

- **Saját Ford logó** mindenhol: alkalmazásikon (adaptív, torzításmentes), bal oldali dokk és indítóanimáció.
- **Bal oldali dokk**: élő óra, Bluetooth állapotjelző, Ford logó, 4 gyorsindító (*CarPlay*, *Rádió*, *Navigáció*, *Beállítások*) és alul *Kezdőlap / Alkalmazások* váltó.
- **Kezdőlap**: kiemelt **CarPlay / Android Auto** kártya (ZLink / CarLink / AutoKit automatikus felismeréssel), élő **Rádió widget**, valamint **DSP**, **Torque** és **Navigáció** gyorsindítók.
- **Valódi Ossuret S6 / QF001 Rádió integráció (`com.android.fmradio.ext` + `mcu_service`)**:
  - Valós frekvenciahangolás (`ailit.set.radio.frequency` + MCU `0xA0` parancs), `FM / AM` váltás, `Seek` keresés és `Auto Scan`.
  - Élő **RDS állomásnév / szöveg**, `STEREO / TA / RDS` jelzők és **Tuner: Aktív / Készenlét** visszajelzés közvetlenül az MCU Binder-ből (root nélkül!).
  - `P1–P6` memóriahelyek (hosszú nyomásra mentés — automatikusan felkínálja az aktuális RDS nevet!).
  - Automatikus háttér-ébresztés: ha a rádió készenlétben van, indításkor bekapcsolja a gyári FM audio csatornát és azonnal visszalép a Mondeo SYNC felületre.
- **Külön Telefon alkalmazás eltávolítva** (CarPlay-en belül használva sokkal kényelmesebb).
- **Lapozható Alkalmazások rács**: vízszintes lapozás (`5×2`, kisebb nézetben `4×2`), az összes telepített alkalmazással.
- **Képernyőarányok**: élőben állítható *Képarány* (`Automatikus / 16:9 / 16:10 / 5:3 / 4:3`), *Felület mérete* (`Kicsi / Normál / Nagy`) és *Szélek igazítása* (`0–48 dp`).
- **Beépített OTA frissítő (`Beállítások → Frissítés`)**: alapértelmezettként a `szepessybalint/androidheadunitlauncherford` GitHub repóra állítva.

## 2. Frissítés v2.1-re

- Ha már telepítve van a **v2.0**, egyszerűen nyisd meg a fejegységen (Wi-Fi / hotspot mellett):
  **Beállítások → Frissítés → Frissítés keresése → Letöltés és telepítés**!
- Új telepítéshez töltsd le a `MondeoSyncLauncher-v2.1.apk` fájlt a GitHub Releases oldaláról:
  `https://github.com/szepessybalint/androidheadunitlauncherford/releases/latest`

> **Tipp:** Állítsd be a **Mondeo SYNC**-et alapértelmezett kezdőképernyőnek (**Beállítások → Rendszer → Alapértelmezett kezdőképernyő** — ez a gomb QF001 fejegységen a gyári `com.qf.action.SET_LAUNCHER` üzenetet is elküldi).
> **Fontos:** Minden későbbi APK-t ugyanazzal a helyi `app/release.jks` kulccsal kell aláírni (ez nincs feltöltve a nyilvános repóra!).

## 3. Helyi Wi-Fi frissítő tesztelés
```bash
python tools/serve_update.py
```
Majd írd be a konzolon megjelenő `http://<IP>:8000/version.json` címet a **Beállítások → Frissítés → Frissítési forrás** mezőbe.
