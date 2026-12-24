# LG Remote

Android-Fernbedienung für den **LG OLED G4** mit gerootetem webOS und
[Modern-LG-Hub](https://github.com/paulhoehne2006-a11y/Modern-LG-Hub). Spricht direkt
mit dem Hub auf dem Fernseher (`http://<tv-ip>:8080`), ohne Cloud. Nur der Mauszeiger braucht eine
einmalige Kopplung am TV, nur Gemini nutzt die Google-Cloud.

<p>
  <img src="docs/screenshots/remote_netflix.png" width="200" alt="Fernbedienung" />
  <img src="docs/screenshots/remote_pc_dpad.png" width="200" alt="Steuerkreuz am PC-Eingang" />
  <img src="docs/screenshots/apps.png" width="200" alt="Apps" />
  <img src="docs/screenshots/smarthome.png" width="200" alt="Smart Home" />
  <img src="docs/screenshots/smarthome_light.png" width="200" alt="Helligkeit und Farbe" />
</p>

## Funktionen

**Fernbedienung**
- Wischfeld: ein Schritt pro ~36 dp, achsenstabil (keine Doppelschritte bei schrägem Wischen),
  weit wischen und Finger liegen lassen = Dauerscrollen, Tippen = OK
- Alternativ klassisches Steuerkreuz (Halten wiederholt) oder Mauszeiger (webOS Magic Remote)
- Schnellschalter: Audioausgabe Denon ⇄ TV (lange drücken für alle Ausgänge), Display aus/an
  (Audio läuft weiter), PC (HDMI 1), Bildmodus
- Lautstärke über die Tasten des Handys oder −/+ (Halten wiederholt; beim Loslassen stoppt der TV sofort), Texteingabe mit der Handytastatur (live ins Suchfeld),
  Ziffern, Farb- und Medientasten
- Einschalten per Wake-on-LAN (die MAC lernt die App vom Hub, sobald der TV einmal an war; auch mit VPN)
- Hoch- und Querformat, große Schrift, eigene Anzeige für jeden Zustand (erster Start, TV aus, Hub nicht erreichbar, Token falsch)

**Weitere Bereiche**
- **Apps** – alle Apps und HDMI-Eingänge mit echten Icons vom Fernseher
- **Smart Home** – WiZ-Lampen und Tapo-Steckdosen, lokal über den Hub, nach Räumen sortiert; Lampen mit Helligkeit, Farbe, Sättigung und Weißlicht (lange drücken oder Regler-Symbol)
- **Zuhause** – Live-Kamera und Zustand des Echo Show (GeminiShowApp: Sprache, WLAN, Speicher, Lampen, Musik, Timer) und des Fernsehers auf einen Blick. Einmal den Code eintippen, der auf dem Echo Show unter *System → Handy-App* steht. Wecker und Timer des Echo Show lassen sich dort stellen und löschen. Unterwegs über ein VPN ins Heimnetz
- **Gemini** – Befehle per Text oder Sprache („Display aus, Musik soll weiterlaufen“)

**System-Integration (One UI)**
- Schnelleinstellungs-Kachel öffnet die Mini-Fernbedienung; 2×2-Widget mit vier frei belegbaren Tasten
  (Aktionen direkt, die Taste „Remote“ öffnet die Mini-Fernbedienung, der Kopf die App)
- Weitere Widgets (alle zeichnen sofort aus dem Zwischenspeicher und fragen den Hub nur im Heimnetz):
  - **Smart Home** (2×2): Lampen und Steckdosen als Kacheln, ein Tipp schaltet; zeigt Lampenfarbe und
    Helligkeit. Welche Geräte in welcher Reihenfolge: *Einstellungen → Smart-Home-Widget*
  - **Smart-Home-Raum** (2×2): die Geräte eines Raums plus Knopf „alles an/aus“; Raum beim Platzieren wählen
  - **Smart-Home-Gerät** (1×1): eine Lampe oder Steckdose; Gerät beim Platzieren wählen
  - **LG OLED Medien** (4×1): leiser, stumm, lauter, Play/Pause, Ein/Aus und Lautstärkeanzeige
- Updates in der App: **Einstellungen → App → Nach Updates suchen** (prüft beim Start höchstens alle 6 h
  von selbst); lädt die APK aus dem Release `latest` und übergibt sie an den Android-Installer.
  Fehlt die Freigabe „Unbekannte Apps installieren“, führt **Erlauben** direkt zum Schalter; bei Samsung
  muss dafür eventuell die *Automatische Sperre* kurz aus sein
- Optionale *Live-Steuerung*: Steuerung im Sperrbildschirm / in der Now Bar, die Medienlautstärke
  regelt den TV; fragt den TV nur im Heimnetz (WLAN/Ethernet) ab und seltener, solange er aus ist
- App-Verknüpfungen und Ziel für *Modi und Routinen*
  (Intent `com.modernlghub.remote.action.SHORTCUT`, Extra `action` = `screen_off` (Display aus/an),
  `pc`, `audio_toggle`, `power` (umschalten), `power_on`, `power_off`, `mute`, `play_pause`, `home`,
  `netflix`, `youtube`, `spotify`, `overlay`)

## Einrichtung

1. Modern-LG-Hub auf dem Fernseher starten (`gemini-tv-controller/server.py`).
2. APK aus den [Releases](../../releases/tag/latest) installieren.
3. App öffnen → **Einstellungen** → *Im WLAN suchen* (oder IP von Hand eintragen).

### Kennwort für den Fernseher

Mit `GEMINI_TOKEN` auf dem Fernseher nimmt der Hub nur noch Geräte an, die diesen Token kennen (ab Hub 2.6.0,
mindestens 20 Zeichen). Hat der Echo Show denselben Token (`TV_HUB_TOKEN`), holt ihn die App von dort, sobald unter
**Zuhause** der Code eingegeben ist. Sonst trägst du ihn in den Einstellungen ein.

Code und Token gehen unverschlüsselt durchs WLAN, und in einem fremden WLAN kann irgendein Gerät die Adresse des
Fernsehers haben. Deshalb lässt sich die App vorher beweisen, wer antwortet (`data/Proof.kt`): Sie stellt eine zufällige
Frage, die nur beantworten kann, wer den Schlüssel kennt. Den Schlüssel des Echo Show lernt sie bei der ersten Antwort
auf den Code, deshalb den Code nur zu Hause oder über das eigene VPN eingeben. Wer im eigenen WLAN mitlesen kann, sieht
beides trotzdem.

## Bauen

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Bildschirmfotos in `docs/screenshots/` neu erzeugen (JVM, ohne Gerät):

```bash
./gradlew testDebugUnitTest --tests '*ScreenshotTest*' -Pscreenshots
```

JDK 21 und Android SDK 35. Jeder Push baut in GitHub Actions eine APK (Artefakt);
Pushes auf `main` aktualisieren zusätzlich das Release `latest` (`LG-Remote.apk` + `version.json`
für die Update-Prüfung der App).

### Fester Signierschlüssel (für Updates in der App)

Android installiert ein Update nur über die vorhandene App, wenn beide mit demselben Schlüssel
signiert sind. Die CI signiert mit dem Schlüssel aus zwei Repository-Secrets
(*Settings → Secrets and variables → Actions*):

| Secret | Inhalt |
| --- | --- |
| `RELEASE_KEYSTORE_B64` | Keystore (PKCS12, Alias `lgremote`) als Base64 |
| `RELEASE_KEYSTORE_PASSWORD` | Passwort von Keystore und Schlüssel |

Fehlen sie (Forks, lokale Builds), wird wie früher mit einem wechselnden Debug-Schlüssel signiert –
dann muss die App vor jedem Update deinstalliert werden. Den Keystore sicher aufbewahren: ohne ihn
lassen sich keine Updates mehr über die installierte App spielen.

## Aufbau

| Pfad | Inhalt |
| --- | --- |
| `data/TvRepository.kt` | Zustand des Fernsehers, Polling bei sichtbarer UI oder aktiver Live-Steuerung, geordnete Tasten-Queue, Wake-on-LAN, Hub-Suche |
| `data/HubApi.kt` | HTTP zum Hub mit eigenen Timeouts pro Aufruf |
| `data/EchoReminderClient.kt` | Echo Show im WLAN (Port 8765) und Erinnerungen über ntfy |
| `data/Proof.kt` | Prüft, wer antwortet, bevor Code oder Token gesendet werden |
| `data/WebOsPointerClient.kt` | Mauszeiger über webOS SSAP (`wss://tv:3001`), Kopplung wird gespeichert |
| `ui/screens/` | Fernbedienung, Apps, Smart Home, Gemini, Einstellungen |
| `system/` | Mini-Fernbedienung, Kachel, Widget, Verknüpfungen, Live-Steuerung |

`app/src/main/assets/webos_pairing.json` stammt aus [lgtv2](https://github.com/hobbyquaker/lgtv2) (MIT).
