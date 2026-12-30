# Mondeo SYNC Launcher (v3.3)

Gyári hatású, CarPlay-ihlette Android fejegység launcher **Ford Mondeo MK4 (2.0 TDCi, DPF nélkül)** és **Ossuret S6 (6GB/64GB, QF001 / ROCO K706, UIS7862)** készülékekhez.

## Újdonságok a v3.3-ban

- **CarPlay bal oldalsávjába integrált lebegő kijelzők (3 külön ablak — a térkép és a 3 középső ikon 100%-ban szabad!):**
  - **Felső üres hely (óra/`4G` alatt):** kompakt **`⌂ SYNC`** visszalépő gomb a Mondeo SYNC Launcherbe.
  - **Alsó üres hely (3. ikon alatt):** élő mini adatkártya (arany **Olaj**, cián **Hűtővíz**, **Turbónyomás**, **Akkufeszültség**). Érintésre nyílik az **Osztott nézet**, onnan a **`⛶ Teljes`** műszerfal.
  - **Hosszan nyomva (0,4 mp) finomhangolható pozíció** közvetlenül a ZLink felett (megjegyzi, és a Beállításokban visszaállítható).
- **Szigorúan CSAK ZLink felett jelenik meg:** a **Használati hozzáférés** (`PACKAGE_USAGE_STATS`) engedéllyel pontosan figyeli az előtérben lévő alkalmazást, így bármilyen más appnál (Beállítások, DSP, Rádió, YouTube stb.) azonnal eltűnik.
- **Automatikus nappali/éjszakai CarPlay stílus:** fényszórójelre vált világos és sötét tejüveg panel között (Beállítások: `Auto (fény)` / `Sötét` / `Világos`).

## Korábbi újdonságok (v3.2)

- **CarPlay-en belüli „Mondeo Teljesítmény” felület (kapcsolható a Beállításokban!):**
  - **Beállítások → Rendszer → Teljesítmény panel kirajzolása CarPlay felett** kapcsoló + **Előnézet** gomb.
  - **3 mód ZLink / CarPlay felett** (érintés-átengedő, nem lop fókuszt és hangot):
    1. **Kompakt gomb:** függőlegesen elhúzható mini-sáv (`⚡ Teljesítmény | 92°C | 89°C | +1.28 bar | ⌂`).
    2. **Osztott nézet:** jobb 43%-on élő **LE/kW**, **Nm**, **Turbónyomás**, **Fordulat**, arany **OLAJ**, cián **HŰTŐVÍZ**, **Rail nyomás**, **0–100** és **80–120 km/h**, miközben bal oldalon tovább fut a Waze / Spotify.
    3. **Teljes ablak:** a CarPlay bal oldali iOS oldalsávja megmarad, mellette 3 nagy 60 FPS körív-műszer (**LE**, **Nm**, **bar**) + 6 alsó kártya.
  - **Azonnali `⌂ Launcher` visszalépő gomb** mindhárom módban.
  - **BootReceiver:** automatikusan elindítja a telemetria szolgáltatást indításkor és OTA frissítés után is.

## Korábbi újdonságok (v3.1)

- **Áttervezett, jól áttekinthető Jármű állapot kártya a főképernyőn:**
  - Tiszta 2×2-es elrendezés: **OLAJ** (borostyán/arany színkód, olajkanna ikon és bal oldali színjelző sáv) és **HŰTŐVÍZ** (ciánkék színkód, hőmérő/hullám ikon és bal oldali színjelző sáv) — vezetés közben is első pillantásra egyértelmű!
  - Nagy, kontrasztos **Turbónyomás (`bar`)** és **Rail nyomás (`bar`)** kijelzők alul.
  - Élő **akkufeszültség** pill a kártya jobb felső sarkában (felesleges `2.0 TDCi` felirat és olajcsere-visszajelző nélkül).

## Főbb funkciók (v3.0+)

1. **Élő Jármű Állapot kártya a főképernyőn (#1)**
   - A jobb felső sarokban élő **Olaj**, **Hűtővíz**, **Turbónyomás**, **Rail nyomás** és **Akkufeszültség** jelenik meg.
   - A **Rádió** továbbra is egyetlen érintéssel elérhető a bal oldali dokkról.
2. **CarPlay felett is megjelenő okos motor- és töltésriasztások (#2)**
   - Háttérben futó `ForegroundService` (`VehicleTelemetryService`) figyeli az OBD2 adatokat akkor is, amikor a fejegység automatikusan megnyitja a **ZLink (CarPlay)** alkalmazást.
   - Lebegő, CarPlay-stílusú figyelmeztetések minden app felett (`SYSTEM_ALERT_WINDOW`):
     - **Hideg motor magas fordulat** (`< 65 °C` és `> 2900 RPM`)
     - **Motor üzemkész** (egyszer, amikor eléri az üzemi hőfokot)
     - **Túlmelegedés veszély** (`≥ 106 °C` víz / `≥ 126 °C` olaj)
     - **Töltéshiba / generátor** (`< 12.6 V` vagy `> 15.3 V` járó motornál)
3. **Beépített hibakód-olvasó és -törlő teljes magyar leírással (#3)**
   - `Mode 03` (tárolt), `Mode 07` (függőben lévő) és `Mode 04` (törlés) támogatás közvetlen Ford PCM (`7E0`) és funkcionális címzéssel.
   - Offline magyar hibakód-adatbázis (`assets/dtc_hu.txt`) + determinisztikus SAE/ISO magyar dekóder, hogy **minden hibakód** egyértelmű magyar magyarázatot kapjon internet nélkül is.
4. **Szerviz & Műszaki vizsga napló automatikus OBD km-számlálóval (#7)**
   - Műszaki vizsga lejárati dátum, olajcsere dátum + km + csereperiódus rögzítése, `Most cseréltem` gyorsgomb.
   - Automatikus km-óra növelés OBD sebességjel alapján + napi egyszeri figyelmeztetés, ha közeledik a csere vagy a műszaki.
5. **2.0 TDCi Common-Rail nyomás + MAF / EGR élő telemetria (#13)**
   - Élő `0123` Rail nyomás (`bar`), `0110` MAF légtömeg (`g/s`), `012C/012D` EGR parancs és hiba (`%`), valamint `0142` PCM feszültség.
6. **Turbó visszahűtés asszisztens ("Turbo Timer" #14)**
   - Terhelés/boost alapú turbóhő-becslés és megállás után élő **visszaszámláló** banner CarPlay felett.
7. **Téli indítási akkufeszültség-figyelő & Smart Charge monitor (#15)**
   - Indítózáskor rögzíti a legalacsonyabb akkufeszültséget (`< 9.6 V` figyelmeztetéssel) és folyamatosan figyeli a Ford Smart Charge töltést.
8. **Interaktív 2.0 TDCi Motor Egészség Teszt (#16)**
   - 15 másodperces alapjárati vizsgálat: akku & töltés, Common-Rail nyomásstabilitás (`± bar` SCV/porlasztó ellenőrzéshez), MAF/EGR és turbó/hőháztartás zöld/sárga/piros kiértékeléssel.
9. **Gyári Ford színsémák és fényszóróra lágyuló éjszakai tónus (#19)**
   - Választható kiemelőszínek: **SYNC Kék**, **Convers+ Cián**, **Mondeo Piros**.
   - QF001 fényszórójelre (`com.qf.action.headlight_state`) automatikusan lágyítja a kontrasztot éjszaka.

## Telepítés és OTA frissítés

- A **v2.x → v3.0** frissítés közvetlenül a launcher **Beállítások → Frissítés** menüjéből elvégezhető (azonos `release.jks` aláíró kulccsal készül).
- Frissítés után a **Beállítások → Rendszer → Értesítések más appok (CarPlay) felett** sorban érdemes egyszer engedélyezni a megjelenítést más appok felett.
- A fixre szerelt ELM327 v1.5 / Vgate OBDScan B22 adapterhez a **Jármű adatok → OBD beállítás → 🔒 Fix MAC zárolás** opció használható.

## Build (offline portable toolchain)

- Külső függőség nélkül, tiszta Java 17 + Android framework API-kkal (`android.useAndroidX=false`).
- `gradle assembleRelease --offline --no-daemon`
