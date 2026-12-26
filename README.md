# Mondeo SYNC Launcher v2.2 (Ossuret S6 / Ford Mondeo MK4)

CarPlay-ihletésű, letisztult Android kezdőképernyő (launcher) **Ossuret S6 (6/64 GB, QF001 / ROCO K706, UIS7862)** fejegységre, a saját **Ford logóddal**, **valódi hardveres Rádió integrációval**, **élő Jármű adatok műszerfallal (olajhőmérséklet, fordulatszám, turbónyomás)**, **képernyőarány-beállítással**, valamint **beépített GitHub OTA frissítővel**.

## 1. Fő funkciók (v2.2)

- **ÚJ — Jármű adatok / Műszerfal képernyő (`Jármű`):**
  - 3 nagy köríves műszer: **Fordulatszám (`RPM`)**, **Turbónyomás (`bar`, csúcsérték-tartással)** és **Olajhőmérséklet (`°C`, hideg/üzemi/forró színzónákkal)**.
  - 8 kompakt telemetria kártya: **Hűtővíz (`°C`)**, **Sebesség (`km/h`)**, **Akkufeszültség (`V`)**, **Motorterhelés (`%` + `MAP kPa`)**, **Szívólevegő (`IAT °C`)**, **Fojtószelep (`%`)**, **Üzemanyag / Hatótáv** és **Jármű állapot (kézifék / ajtók)**.
  - **4 adatforrás (root nélkül, választható a `Forrás / OBD` gombbal):**
    1. **Torque Pro háttérszolgáltatás (`ITorqueService` AIDL)** — ütközésmentesen működik együtt a futó Torque Pro-val, és automatikusan felismeri az extra Ford PID-eket is!
    2. **Közvetlen Bluetooth ELM327 OBD2** — külön app nélkül is csatlakozik a párosított adapterhez (`OBD` / `ELM` / `Vgate` / `V-LINK`).
    3. **Ossuret S6 / QF001 gyári MCU & CAN-busz** — akkufeszültség és kézifék közvetlenül az `mcu_service`-ből, plusz `com.qf.vehicle.action.DATA_SHARE` CAN adatok.
    4. **Demó mód** — élő szimuláció álló motorral a műszerek teszteléséhez.
- **Saját Ford logó** mindenhol: alkalmazásikon, bal oldali dokk és indítóanimáció.
- **Bal oldali dokk**: élő óra, Bluetooth állapotjelző, Ford logó, 5 gyorsindító (*CarPlay*, *Rádió*, *Jármű*, *Navigáció*, *Beállítások*) és alul *Kezdőlap / Alkalmazások* váltó.
- **Valódi Ossuret S6 / QF001 Rádió integráció (`com.android.fmradio.ext` + `mcu_service`)**: élő RDS/STEREO/TA, valós hangolás és P1–P6 memória.
- **Képernyőarányok**: élőben állítható *Képarány* (`Automatikus / 16:9 / 16:10 / 5:3 / 4:3`), *Felület mérete* (`Kicsi / Normál / Nagy`) és *Szélek igazítása* (`0–48 dp`).
- **Beépített OTA frissítő (`Beállítások → Frissítés`)**: alapértelmezettként a `szepessybalint/androidheadunitlauncherford` GitHub repóra állítva.

## 2. Ford Mondeo MK4 olajhőmérséklet tipp (Torque Pro)

Sok Mondeo MK4 motorvezérlő nem adja ki az olajhőmérsékletet a sima `015C` szabványon, hanem **Ford Mode 22** PID-et használ. Ha Torque Pro-t használsz:

1. **Torque → Beállítások**
2. **Extra PID-ek / érzékelők kezelése (Manage extra PIDs/Sensors)**
3. **Menü (`⋮`) → Előre definiált készlet hozzáadása (Add predefined set)**
4. Válaszd a **„Ford (Incl PowerStroke)”** készletet!

Ezután a **Mondeo SYNC** automatikusan felismeri és megjeleníti az olajhőfokot.

## 3. Frissítés v2.2-re

- Ha már telepítve van a **v2.0** vagy **v2.1**, nyisd meg a fejegységen (Wi-Fi / hotspot mellett):
  **Beállítások → Frissítés → Frissítés keresése → Letöltés és telepítés**!
- Új telepítéshez töltsd le a `MondeoSyncLauncher-v2.2.apk` fájlt a GitHub Releases oldaláról:
  `https://github.com/szepessybalint/androidheadunitlauncherford/releases/latest`

> **Fontos:** Minden későbbi APK-t ugyanazzal a helyi `app/release.jks` kulccsal kell aláírni (ez nincs feltöltve a nyilvános repóra!).
