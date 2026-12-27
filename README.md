# Mondeo SYNC Launcher v2.4 (Ossuret S6 / Ford Mondeo MK4)

CarPlay-ihletésű, letisztult Android kezdőképernyő (launcher) **Ossuret S6 (6/64 GB, QF001 / ROCO K706, UIS7862)** fejegységre, a saját **Ford logóddal**, **valódi hardveres Rádió integrációval**, **több-protokollos `OBD||` / `YMOBD B02-V` nagysebességű OBD2 műszerfallal (Classic RFCOMM + BLE GATT)**, **képernyőarány-beállítással**, valamint **beépített GitHub OTA frissítővel**.

## 1. Újdonságok a v2.4-ben (`OBD||` / `OBDII` kapcsolódási javítás)

- **Miért nem írja ki az adapter, hogy „Connected”?**
  Az OBD2 adaptereknél (`OBD||`, `OBDII`, `YMOBD B02-V`) teljesen normális, hogy a rendszer Bluetooth menüjében csak **„Párosítva”** (nem pedig *„Csatlakozva”*) jelenik meg — nincs hang/telefon profiljuk, az adatkapcsolatot magának az alkalmazásnak kell megnyitnia.
- **4-forrásos automatikus `OBD||` / `YMOBD B02-V` felismerés (`ObdDiscovery`):**
  1. Mentett MAC cím (`adapter.getRemoteDevice`).
  2. **Ossuret S6 / QF001 gyári Bluetooth prop** (`persist.sys.qf.bt.obd.devices` / `sys.qf.bt.obd.devices`) — megtalálja a gyári `com.qf.bluetooth` alkalmazásban párosított adaptert is!
  3. Android párosított lista (helyesen felismeri a **`OBD||`**, **`OBDII`**, **`OBD-II`**, **`YMOBD`**, **`B02`** neveket és a névtelen/nem-hang eszközöket is).
  4. **Élő Classic + BLE keresés** (`OBD beállítás → OBD2 adapter keresése → Élő keresés indítása`) + kézi MAC cím megadás.
- **5-csatornás szállítás (`ObdTransport`):**
  Automatikusan végigpróbálja és megjegyzi a működő csatornát: **Secure SPP → Insecure SPP → Raw RFCOMM 1 → Raw RFCOMM 2 → BLE GATT UART (`18F0` / `FFE0` / `FFF0`)**.
- **Automatikus Bluetooth jogosultságkérés** a *Jármű adatok* képernyő megnyitásakor (Android 12/13 `BLUETOOTH_CONNECT` + `BLUETOOTH_SCAN`).
- **Gyújtás-nélküli / ACC tűrés:** ha az adapter már áram alatt van, de a motorvezérlő még alszik, nem bontja le a kapcsolatot, hanem *„Gyújtásra vár”* állapotban mutatja a feszültséget (`ATRV`), és gyújtásra azonnal indul a nagysebességű mérés.
- **60 FPS gyári műszercsoport + Ford Mondeo MK4 Mode 22 olajhő/CHT szkenner + motorhő modell** (minden v2.3 sebességoptimalizálással).

## 2. Frissítés v2.4-re

- **Belső frissítővel (ajánlott):** a fejegységen (Wi-Fi / hotspot mellett):
  **Beállítások → Frissítés → Frissítés keresése → Letöltés és telepítés**!
- Új telepítéshez: `https://github.com/szepessybalint/androidheadunitlauncherford/releases/latest`

> **Tipp (Ossuret S6 / QF001):** ha a `Diagnosztika` ablakban azt látod, hogy a Bluetooth csatorna kinyílt, de az adapter *néma*, kapcsold ki ideiglenesen a telefonodon a vezeték nélküli Android Auto-t/CarPlay-t (a QF001 külső BT modulja megosztozik a telefon és az OBD között), vagy húzd ki és dugd vissza az `OBD||` adaptert.
> **Fontos:** Minden későbbi APK-t ugyanazzal a helyi `app/release.jks` kulccsal kell aláírni (ez nincs feltöltve a nyilvános repóra!).
