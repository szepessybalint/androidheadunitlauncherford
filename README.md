# Mondeo SYNC Launcher v2.5 (Ossuret S6 / Ford Mondeo MK4)

CarPlay-ihletésű, letisztult Android kezdőképernyő (launcher) **Ossuret S6 (6/64 GB, QF001 / ROCO K706, UIS7862)** fejegységre, a saját **Ford logóddal**, **valódi hardveres Rádió integrációval**, **fix MAC zárolásos `Vgate B22` / `OBD||` nagysebességű OBD2 műszerfallal**, **képernyőarány-beállítással**, valamint **beépített GitHub OTA frissítővel**.

## 1. Újdonságok a v2.5-ben (`🔒 Fix MAC zárolás`)

- **Fix MAC zárolás (`Jármű adatok → OBD beállítás → Fix MAC zárolás`):**
  - Ha kikábelezed és elrejted a **Vgate OBDScan B22** adapteredet a műszerfal alá, 1 érintéssel **rázárolhatod a fejegységet kizárólag annak az egy adapternek a MAC címére**!
  - Zárolt módban **0 mp keresés**, nem vizsgálja a többi párosított eszközt / BLE eszközt, közvetlenül a korábban működő csatornán hívja újra (`4.5 s` timeout, `1.5 s` újrapróbálkozás; minden 3. körben biztonsági tartalékként végigpróbálja a többi csatornát is).
  - Amikor a menüben kiválasztasz egy konkrét adaptert vagy kézzel beírod a MAC címét, a **Fix MAC zárolás** automatikusan bekapcsol!
- **Beépítési tipp (Ford Mondeo MK4 kisajtó mögé):**
  - A **lapos, 90°-os OBD2 hosszabbító / Y-elosztó kábel** (~2 000 – 3 000 Ft) segítségével a gyári kisajtó simán becsukható, a **Vgate OBDScan B22** pedig bent maradhat elrejtve a biztosítéktábla / burkolat mögött. *(Mivel a Vgate adapterek többnyire automatikus alvó/ébredő üzemmódúak, érdemes figyelni, hogy állásnál elalszik-e, vagy ne felejtsd hosszabb állásnál ellenőrizni a nyugalmi feszültséget.)*
- **Minden v2.4 funkció:** automatikus BT jogosultságkérés, QF001 külső BT prop felismerés, 5-csatornás szállítás (`SPP / Insecure SPP / RFCOMM 1-2 / BLE GATT`), gyújtás-várakozás, 60 FPS műszerek és Ford Mondeo MK4 Mode 22 olajhő/CHT szkenner + motorhő modell.

## 2. Frissítés v2.5-re

- **Belső frissítővel (ajánlott):** a fejegységen (Wi-Fi / hotspot mellett):
  **Beállítások → Frissítés → Frissítés keresése → Letöltés és telepítés**!
- Új telepítéshez: `https://github.com/szepessybalint/androidheadunitlauncherford/releases/latest`

> **Fontos:** Minden későbbi APK-t ugyanazzal a helyi `app/release.jks` kulccsal kell aláírni (ez nincs feltöltve a nyilvános repóra!).
