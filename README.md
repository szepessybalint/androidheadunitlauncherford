# Mondeo SYNC Launcher v2.3 (Ossuret S6 / Ford Mondeo MK4)

CarPlay-ihletésű, letisztult Android kezdőképernyő (launcher) **Ossuret S6 (6/64 GB, QF001 / ROCO K706, UIS7862)** fejegységre, a saját **Ford logóddal**, **valódi hardveres Rádió integrációval**, **nagysebességű YMOBD B02-V közvetlen OBD2 műszerfallal (60 FPS gyári műszercsoport-hatás)**, **képernyőarány-beállítással**, valamint **beépített GitHub OTA frissítővel**.

## 1. Újdonságok a v2.3-ban

- **Dedicated YMOBD B02-V nagysebességű közvetlen OBD2 motor** (Torque AIDL nélkül!):
  - **0 ms alvás / blokkoló Bluetooth RFCOMM olvasás** watchdog időzítéssel.
  - **Automatikus CAN 11/500 zárolás (`ATSP6`)**, közvetlen **Ford PCM `7E0 → 7E8` címzés** (`ATSH7E0` + `ATCRA7E8`).
  - **Automatikus gyorsítás-kalibrálás:** `ATAT2`, legkisebb stabil `ATST` (`0C / 12 / 19`), `1`-es válaszdarab-szuffix (`010C1`) és **single-CAN-frame multi-PID batching** (`010C0B` = RPM+Boost egyetlen CAN keretben, `010D04<pedál>` = Sebesség+Terhelés+Gázpedál egyetlen keretben!).
  - **Háttérben élő kapcsolat (keepalive):** más képernyőkre váltva is életben tartja az adaptert (1.2 s), így visszatérve **0 ms** alatt újra teljes sebességgel streamel!
- **Ford Mondeo MK4 mély olajhőmérséklet / CHT szkenner + dinamikus motorhő modell:**
  - Automatikusan végigpróbálja a valódi Ford `7E0` Mode 22 PID-eket: **`2203F3`**, **`221310`**, **`221313`**, **`22F45C`**, **`015C`**, **`220050`**, **`221154`**, hengerfej-hőmérséklet **`220334`** / **`22051D`**, plusz támogat egyedi 6 karakteres Mode 22 PID-et is.
  - Ha a Mondeo MK4 motorvezérlődön (`SID206` / `DCM3.5` TDCi) fizikailag nincs olajhőfok-szenzor, automatikusan átvált egy **dinamikus motorhő modellre** (vízhő + fordulat + terhelés + turbónyomás alapú tehetetlenségi számítás), vagy kikapcsolható a *Csak fizikai szenzor* opcióval!
- **60 FPS gyári műszercsoport hatás (`ArcGaugeView`):**
  - Kritikusan csillapított **rugó-csillapító (spring-damper)** animáció a köríveken, apró osztásjelekkel és fehér vezetőpöttyel.
  - **Stabilizált táblázatos számjegyek (`tnum`)** ~14 Hz-es emberi szemnek kellemes frissítéssel és `RPM` kerekítéssel, hogy alapjáraton se ugráljanak a számok.
  - Élő **`Hz` és adapter kijelzés** a fejlécben (pl. `YMOBD B02-V • 26 Hz`).
- **Beépített `PID Diagnosztika & Sebesség` ablak:** kiírja az adapter firmware-ét (`ATI`), protokollt, aktív gyorsításokat, valós `Hz` / `ms` értéket és az összes olajhő PID nyers HEX válaszát!

## 2. Frissítés v2.3-re

- Ha már telepítve van a **v2.0 / v2.1 / v2.2**, nyisd meg a fejegységen (Wi-Fi / hotspot mellett):
  **Beállítások → Frissítés → Frissítés keresése → Letöltés és telepítés**!
- Új telepítéshez töltsd le a `MondeoSyncLauncher-v2.3.apk` fájlt a GitHub Releases oldaláról:
  `https://github.com/szepessybalint/androidheadunitlauncherford/releases/latest`

> **Tipp:** Ha meg szeretnéd nézni, hogy a te Mondeo MK4 motorod melyik Mode 22 olajhő PID-re válaszol, nyomd meg a **Jármű adatok → Diagnosztika** gombot csatlakozás után!
> **Fontos:** Minden későbbi APK-t ugyanazzal a helyi `app/release.jks` kulccsal kell aláírni (ez nincs feltöltve a nyilvános repóra!).
