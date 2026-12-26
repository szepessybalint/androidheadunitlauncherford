# Mondeo SYNC Launcher v2.0 (Ossuret S6 / Ford Mondeo MK4)

CarPlay-ihletésű, letisztult Android kezdőképernyő (launcher) Ossuret S6 (6/64 GB) fejegységre, a saját **Ford logóddal** (alkalmazásikon, oldalsáv és indítóanimáció), beépített **Rádió** és **Telefon** felülettel, **képernyőarány-beállítással**, valamint **beépített internetes frissítővel (OTA)**.

## 1. Fő funkciók (v2.0)

- **Saját Ford logó** mindenhol: alkalmazásikon (adaptív, torzításmentes), bal oldali dokk és indítóanimáció (`ford_logo.webp`).
- **Bal oldali dokk**: élő óra, Bluetooth állapotjelző, Ford logó, gyorsindítók (*CarPlay*, *Rádió*, *Telefon*, *Navigáció*) és alul *Kezdőlap / Alkalmazások* váltó.
- **Kezdőlap**: kiemelt **CarPlay / Android Auto** kártya (ZLink / CarLink / AutoKit automatikus felismeréssel), élő **Rádió widget**, valamint **DSP**, **Torque** és **Navigáció** gyorsindítók.
- **Lapozható Alkalmazások rács**: vízszintesen lapozható oldalak (`5×2`, kisebb nézetben `4×2`), az összes telepített alkalmazással.
- **Saját Rádió felület**: FM/AM váltás, érintős/húzható frekvenciaskála, RDS/STEREO/TA jelzők, `P1–P6` memóriahelyek (hosszú nyomásra mentés névvel), médiavezérlő gombok (`KEYCODE_MEDIA_*`) és gyors gomb a gyári rádió app elindításához.
- **Saját Telefon felület**: Bluetooth állapotjelző, *Kedvencek / Legutóbbiak / Névjegyek* fülek, gyors névjegy hozzáadás/szerkesztés (`+` gomb), opcionális rendszer-névjegy/híváslista szinkronizálás és kerekített tárcsázó.
- **Képernyőarányok**: élőben állítható *Képarány* (`Automatikus / 16:9 / 16:10 / 5:3 / 4:3`), *Felület mérete* (`Kicsi / Normál / Nagy`) és *Szélek igazítása* (`0–48 dp`).
- **Beépített OTA frissítő (`Beállítások → Frissítés`)**: egyszer kell USB-ről feltenni a `v2.0`-t, utána bármelyik új verzió egy gombnyomással letölthető és telepíthető internetről vagy helyi Wi-Fi-ről.
- **Fényerő vezérlés eltávolítva**: a fejegység saját fényszóró-érzékelése (ILL) végzi.

## 2. Első telepítés (v1.0 frissítése v2.0-ra)

1. Másold a `dist/MondeoSyncLauncher-v2.0.apk` fájlt egy **USB pendrive**-ra.
2. Nyisd meg a fejegység **Fájlkezelő**jével és telepítsd.
   - Mivel ugyanazzal az aláírókulccsal (`app/release.jks`) készült, mint a `v1.0`, **simán felülfrissíti** az előző verziót.
3. Ha a rendszer kéri, válaszd alapértelmezett kezdőképernyőnek: **Mondeo SYNC**.

## 3. Belső frissítés használata (`Beállítások → Frissítés`)

A frissítő háromféle forrást támogat — a **Frissítési forrás** sorra koppintva adhatod meg:

### A) GitHub Releases *(alapértelmezett, ingyenes internetes tárhely)*
1. A repó már előre be van állítva az alkalmazásban: `szepessybalint/androidheadunitlauncherford`
2. Minden új verzióhoz készíts egy **Release**-t (tag pl. `v2.1`), és töltsd fel hozzá a `MondeoSyncLauncher-v2.1.apk` fájlt.
3. A fejegységen a **Frissítési forrás** mezőben már alapértelmezettként szerepel:
   `szepessybalint/androidheadunitlauncherford`
4. Innentől elég a **Frissítés keresése → Letöltés és telepítés** gombra koppintani!

### B) Saját webszerver / raw GitHub (`version.json` + `.apk`)
Tegyél fel egy `version.json` fájlt az APK mellé:
```json
{
  "versionCode": 3,
  "versionName": "2.1",
  "apkUrl": "MondeoSyncLauncher-v2.1.apk",
  "notes": "Rövid leírás a változásokról"
}
```
A fejegységen add meg a `version.json` teljes linkjét (pl. `https://sajatdomain.hu/version.json`). Relatív `apkUrl` esetén ugyanabból a mappából tölti le az APK-t.

### C) Helyi Wi-Fi (otthon laptopról, tárhely nélkül)
1. A laptopon futtasd a projekt mappában:
   ```bash
   python tools/serve_update.py
   ```
2. A konzol kiírja a címet (pl. `http://192.168.1.25:8000/version.json`).
3. Ha a fejegység ugyanarra a Wi-Fi-re (vagy telefon hotspotra) csatlakozik, írd be ezt a címet a **Frissítési forrás** mezőbe, és frissíts vezeték nélkül!

> **Fontos:** Minden jövőbeli APK-t **ugyanazzal az `app/release.jks` kulccsal** kell aláírni, különben az Android nem engedi felülfrissíteni a telepített verziót! A `versionCode` értékét minden új kiadásnál növeld eggyel (`app/build.gradle`).
> Első frissítéskor az Android kérni fogja a **„Telepítés ismeretlen forrásból”** engedélyt a Mondeo SYNC alkalmazás számára — ezután automatikusan elindul a telepítő.

## 4. Csempék átrendelése
- Bármely csempén (CarPlay, DSP, Torque, Navigáció) vagy a dokk ikonjain **hosszan nyomva** megnyílik az alkalmazásválasztó.
- A **Beállítások → Alkalmazások** részben szintén módosítható minden hozzárendelés, beleértve a **Háttér Rádió** és **Bluetooth Telefon** appokat is.
