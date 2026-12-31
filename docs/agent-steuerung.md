# Agenten-Steuerung (`:app-v2`, #151)

Coding-Agenten steuern die App per adb und lesen ihren Zustand als JSON, statt jeden Schritt per Tippen, `uiautomator dump` und Screenshot zu machen. Die Befehle rufen dieselben Funktionen wie die Knöpfe auf und gehen nur, wenn der Knopf gerade da ist.

**Am Pixel nur über die `agent-adb`-Hülle:** `scripts/kamera` und alle adb-Befehle laufen nur innerhalb einer Sitzung (`agent-adb start "<Zweck>"` … `agent-adb end "<Satz>"`). Rohes `adb`, ein anderes adb-Binary oder ein eigener adb-Server (`adb -P <port>`, z. B. 5038) sind tabu: sie umgehen Warteschlange, Blase und Pause/Stopp der App und kollidieren mit anderen Agenten. Meldet ein Befehl Exit 4 „screen held by …“, hilft `agent-adb wait` (Bash-Timeout 600000 ms).

## Freischalten

**Dev-App (`de.falkloewert.cameraapp.v2.debug`): ab Werk an** (#188). Entwickler-Bereich und Schalter sind nach der Installation an, kein Freischalten nötig. Hat jemand den Schalter ausgemacht oder den Bereich ausgeblendet, bleibt das gespeichert, bis zur nächsten Neuinstallation.

**Release-App: aus**, einmal am Gerät freischalten, nur durch einen Menschen:

1. In der Kamera oben rechts auf **?** tippen (Seite „Info & Hilfe“).
2. **7-mal auf „Version“ tippen.** Ab dem ersten Tipp sagt die App, wie oft noch.
3. Im neuen Bereich **Entwickler** den Schalter **Agenten-Steuerung** einschalten.

Ausschalten: Schalter aus, oder „Entwickler-Bereich ausblenden“ (schaltet beides aus). Der Zustand liegt in eigenen SharedPreferences `developer`, nicht in der Filmchen-Sicherung: nach einer Neuinstallation gilt wieder der Standard des Builds (`agent_control_default` in `res/values/bools.xml`, Debug überschreibt in `src/debug`).

Antwortet die App mit `"fehler":"entwickler-aus"`, sagt der Agent dem Nutzer, dass er erst diese drei Schritte machen muss. Ein Agent schaltet die Steuerung nie selbst per Tippen frei.

## Aufruf

**Kurzform (docker01, empfohlen):** [`scripts/kamera`](../scripts/kamera) baut den Broadcast, gibt nur das JSON aus (eine Zeile) und endet mit Exit 0 (ok), 1 (abgelehnt), 2 (kam nicht an) oder 3 (adb-Fehler). Ist die App nicht offen, startet es sie und wiederholt den Befehl. `warte` geht hier auch über 9 s (mehrere Broadcasts).

```bash
scripts/kamera status frei letztes          # nur diese Felder
scripts/kamera modus nacht
scripts/kamera dual wechseln mal=10 abstand=150
scripts/kamera ausloesen && scripts/kamera warte frei max=20000
```

Paket per `KAMERA_PAKET` (Standard Dev-App), Gerät per `ANDROID_SERIAL`.

**Langform:**

```bash
adb shell am broadcast --include-stopped-packages \
  -n de.falkloewert.cameraapp.v2.debug/de.falkloewert.cameraapp.v2.agent.AgentSteuerung --es cmd modus --es wert nacht
```

Ausgabe: `Broadcast completed: result=-1, data="{"ok":true}"`.

- `result=-1`: ausgeführt. `result=1`: abgelehnt, `data` sagt warum.
- **Fehlt `data`, kam der Befehl nicht an** (Tippfehler im Komponentennamen, alte App ohne Empfänger). `result=0` heißt nie „ok“.
- Nur mit `-n` (kein Intent-Filter). `--include-stopped-packages` braucht es nach `am force-stop` und nach der Installation vor dem ersten Start, sonst stellt Android nichts zu.
- Die App muss im Vordergrund sein, sonst `app-nicht-offen` mit dem `am start`-Befehl als Hinweis.
- Nach einem Befehl baut die Kamera oft neu auf (Modus, Linse, Dual): `warte` (unten) statt `status` in einer Schleife, erst dann auslösen.

## Befehle

| `cmd` | `wert` | wirkt wie | geht nur, wenn |
|---|---|---|---|
| `status` | – | – | immer (App offen) |
| `modus` | `foto` `nacht` `video` `zeitlupe` `zeitraffer` | Foto/Video-Umschalter (falls andere Welt), dann Tipp in der Moduswahl | Umschalter bzw. Moduswahl sichtbar (keine Aufnahme, kein Nachtfoto), Kamera kann den Modus |
| `dual` | `an` `aus` `wechseln` | Dual-Schalter der Leiste (`wechseln` = ein Tipp darauf) | Dual-Knopf in der Leiste da |
| `timer` | `0` `3` `5` `10` | Timer-Knopf der Leiste | kein Countdown/Aufnahme |
| `licht` | `an` `aus` `wechseln` | Licht-Knopf der Leiste (Blitz, Lampe oder Ringlicht, `licht.art` im Status) | Knopf da; im Modus Nacht gesperrt |
| `nachtautomatik` | `an` `aus` `wechseln` | Mond mit A in der Leiste; teilt sich die Wahl mit dem Blitz | Knopf da (Lichtsensor, Linse kann Nacht); in Dual gesperrt |
| `raster` | `an` `aus` `wechseln` | Raster hinter dem Pfeil der Leiste | kein Countdown/Aufnahme/Nachtfoto |
| `zoom` | eine der `zoomstufen` aus dem Status, z. B. `0.5` `2.0` | Zoom-Stufe über dem Auslöser | Stufen da (nicht während eines Nachtfotos) |
| `pause` | `an` `aus` `wechseln` | Pause-Knopf; `aus` mit gesetztem Pause-Timer startet dessen Countdown (`countdown` im Status, `pausiert` bleibt bis zum Ende `true`); im Countdown gilt die Pause als aus: `aus` lässt ihn laufen, `an` und `wechseln` brechen ab wie ein Tipp | laufende Aufnahme in Video, Dual-Video oder Zeitraffer |
| `pausetimer` | `0` `3` `5` `10` | Pause-Timer der Leiste (#197) | pausierte Aufnahme, kein Countdown |
| `staerke` | einer der `staerke.werte`, z. B. `4` `8` (Zeitlupe) im Zeitraffer auch `auto` (Tempo folgt aus beiden Zeiten, #377) | Stufen-Pille „Geschwindigkeit“ über dem Auslöser (ohne das Blatt zu öffnen) | Zeitlupe/Zeitraffer, vor der Aufnahme, kein Countdown |
| `aufnahmedauer` | Sekunden, eine Stufe des Rads von `60` bis `86400`, oder `unbegrenzt` (nicht bei `staerke auto`) | Kachel „Record for“ (#219): der Zeitraffer stoppt danach von selbst; ersetzt `videolaenge` | Zeitraffer, vor der Aufnahme, kein Countdown |
| `videolaenge` | Sekunden, eine Stufe des Rads von `3` bis `300`, oder `unbegrenzt` (nicht bei `staerke auto`) | Kachel „Video length“ (#219): stoppt, sobald das Video so lang ist; ersetzt `aufnahmedauer` | wie `aufnahmedauer` |
| `helligkeit` | Stufe `helligkeit.min` bis `helligkeit.max`, `0` = neutral | Helligkeits-Schieber am Fokus-Ring (ohne Tipp in den Sucher) | Feld `helligkeit` nicht `null` (nicht in der Nacht-Sitzung) |
| `warm` | `-1` (kalt) bis `1` (warm) | Warm/Kalt-Schieber | Feld `warm` nicht `null` (nicht in Nacht, Dual, Zeitlupe) |
| `zuruecksetzen` | – | Verstellt-Hinweis: Helligkeit und Warm auf neutral | immer (nichts verstellt: ok, ohne Wirkung) |
| `seitenverhaeltnis` | `4:3` `16:9` | Zeile im Einstellungs-Blatt (ohne es zu öffnen) | Zeile in `einstellungen` |
| `fotoaufloesung` | z. B. `12mp` `8mp` | Zeile im Reiter Pro (#225) | Zeile in `einstellungen` (Foto) |
| `aufloesung` | z. B. `fhd` `uhd` | Zeile im Einstellungs-Blatt | Zeile in `einstellungen` (Video, Zeitraffer, nicht während der Aufnahme) |
| `filmchen` | `aus` `an` (das letzte, sonst neu) `neu` oder ein offenes Filmchen (Ordner) | Filmchen-Kapsel und -Blatt: Ziel der nächsten Aufnahme | Filmchen-Knopf da. Umbenennen, Löschen, Editor bleiben bei Menschen |
| `kamera` | `hinten` `vorne` | Kamera-wechseln-Knopf, beim Filmen der oben in der Leiste (#195) | Knopf aktiv (gleiche Linse: nichts zu tun, ok) |
| `foto` | – | Foto-Knopf beim Filmen rechts neben dem Auslöser (#195); die Aufnahme läuft weiter, auch pausiert | `foto` im Status `true` (Video oder Dual-Video läuft) |
| `ausloesen` | – | Auslöser (Foto, Video Start/Stopp, Countdown oder laufendes Nachtfoto abbrechen) | Auslöser aktiv (`bereit`) |
| `seite` | `hilfe` `galerie` `filmchen-liste` `kamera` | „?“, Vorschaubild, dort Reiter „Filmchen“ bzw. Zurück | (`galerie` öffnet nach einem Filmchen-Clip dessen Editor) von der Kamera-Seite, „?“ bzw. Vorschaubild sichtbar (nicht bei Aufnahme, Countdown, Nachtfoto) |
| `warte` | – | – | immer (App offen), siehe unten |

Alle Befehle außer `status`, `seite` und `warte` gehen nur auf der Kamera-Seite. Gleicher Modus, gleiche Linse, `an` bei schon an: ok, ohne Wirkung.

### Abdeckung (#191)

Jedes Bedienelement der Landkarte (`enum class Control` in `ControlMap.kt`) braucht einen Befehl oder einen Eintrag „noch nicht“ mit Grund in `AgentCoverageTest`, sonst ist der Build rot. Ohne eigenen Befehl: die Blase (Aussehen, das prüft ein Screenshot), der Einstellungs-Knopf (seine Zeilen haben Befehle) und der Hinweis „Kein Ton“ (Recht per `pm grant`).

### Serien-Tipps (#188)

Schnelles Tippen nachstellen, ohne die Latenz von adb pro Tipp: jeder Befehl mit `--ei mal <n> --ei abstand <ms>`.

```bash
adb shell am broadcast -n de.falkloewert.cameraapp.v2.debug/de.falkloewert.cameraapp.v2.agent.AgentSteuerung \
  --es cmd dual --es wert wechseln --ei mal 10 --ei abstand 150
```

Antwort nach dem letzten Tipp: `{"ok":true,"mal":10,"angenommen":8,"verschluckt":2,"status":{…}}`. Verschluckt heißt: der Knopf war nicht da, die Kamera hat abgelehnt, oder (bei `wechseln`) der Tipp hat nichts geändert. Während die Kamera bindet, zählen Tipps (seit #283). Grenzen: `mal` 1–50, `abstand` 0–2000 ms, zusammen höchstens 9000 ms (sonst `ungueltig`). Danach `warte`, der Status direkt nach dem letzten Tipp zeigt oft noch `BINDING`.

### Warten (#188)

```bash
… --es cmd warte --es auf bereit --ei max 5000
… --es cmd warte --es auf frei --ei max 9000
```

`auf bereit`: Auslöser aktiv. `auf frei` (#191): nichts läuft mehr, Moduswahl, Umschalter und Leiste sind wieder da. Nach einem Nachtfoto `frei` nehmen: `bereit` ist dort sofort wieder wahr, obwohl die Bedienung noch 6–10 s fehlt.

Antwortet, sobald erreicht (`{"ok":true,"gewartet":420,"status":{…}}`), sonst nach `max` ms mit `"fehler":"zeitueberschreitung"` und dem Status. `max` 0–9000, Standard 5000; für länger `warte` mehrmals.

## Status

```json
{"ok":true,"seite":"kamera","modus":"foto","welt":"foto","dual":false,"kamera":"hinten","timer":0,"pausetimer":null,"licht":{"art":"blitz","an":false},"nachtautomatik":false,"raster":false,"zoom":1.0,"zoomstufen":[0.5,1.0,2.0,5.0],"staerke":null,"laenge":null,"helligkeit":{"wert":0,"min":-12,"max":12},"warm":0.0,"einstellungen":{"seitenverhaeltnis":{"wert":"4:3","werte":["4:3","16:9"]}},"nachtaktiv":false,"nachtsekunden":null,"letztes":null,"countdown":null,"aufnahme":false,"pausiert":false,"foto":null,"beschaeftigt":[],"fortschritt":null,"frei":true,"bereit":true,"bindung":"BOUND","kamerafehler":null,"ablehnung":null,"filmchen":null}
```

| Feld | Werte |
|---|---|
| `seite` | `kamera` `hilfe` `galerie` `filmchen-liste` `filmchen-editor` `berechtigung` |
| `modus` | wie bei `modus`; Dual ist kein Modus, sondern `dual` |
| `welt` | `foto` `video` |
| `dual` | `true` `false` |
| `kamera` | `hinten` `vorne` (in Dual die Kamera im großen Bild) |
| `timer` | Sekunden, `0` = aus, `null`, solange der Timer-Knopf fehlt (Aufnahme, Countdown, Nachtfoto) |
| `pausetimer` | Sekunden, `0` = aus, `null` außerhalb einer pausierten Aufnahme und im Countdown |
| `licht` | `{"art":…,"an":…}` mit `art` `blitz`, `lampe` oder `ring`, `null`, solange der Knopf fehlt |
| `nachtautomatik`, `raster` | `true` `false`, `null`, solange der Knopf fehlt (Nacht-Automatik: auch ohne Lichtsensor) |
| `zoom` | Zoom der Kamera (zwei Nachkommastellen) |
| `zoomstufen` | die festen Stufen über dem Auslöser, Werte für `zoom` (Zwischenwerte des Rads gehen nur per Finger); leer, solange sie fehlen |
| `staerke` | `{"wert":8,"werte":[4,8]}` in Zeitlupe/Zeitraffer vor der Aufnahme, sonst `null`; im Zeitraffer dazu `auto` (`true`: `wert` ist gerechnet, z. B. `16.8`) |
| `laenge` | `{"aufnahmedauer":300.0,"videolaenge":10.0,"gesetzt":"aufnahmedauer"}` in Sekunden, `gesetzt` nennt die eingestellte, die andere ist gerechnet, bei Tempo `auto` steht dort `beide`; ohne Grenze alles `null`; außerhalb des Zeitraffers und während der Aufnahme ist `laenge` selbst `null` |
| `helligkeit` | `{"wert","min","max"}` in Stufen, `null`, wo die Sitzung keine Belichtungskorrektur hat (Nacht) |
| `warm` | `-1` bis `1`, `null`, wo die Sitzung keinen Weißabgleich verschiebt |
| `einstellungen` | Zeilen des Einstellungs-Blatts mit `wert` und `werte`, `null`, solange es gesperrt ist oder nichts hat |
| `nachtaktiv` | die gebundene Foto-Sitzung läuft Nacht: das nächste Foto wird ein Nachtfoto (Mond auf dem Auslöser) |
| `nachtsekunden` | Schätzung der Kamera für ein Nachtfoto jetzt, wie in der Nacht-Pille, sonst `null` |
| `letztes` | Ergebnis der letzten Aufnahme: `{"ok":true,"art":"foto","uri":"content://…","filmchen":…,"abbruch":null,"nr":4}` oder `{"ok":false,"fehler":{"code","text"},"nr":5}`; `nr` zählt hoch. `abbruch`: Video früh beendet, aber gespeichert |
| `countdown` | Restsekunden oder `null` |
| `aufnahme`, `pausiert` | laufende Video-Aufnahme |
| `foto` | Foto-Knopf beim Filmen: `true` tippbar, `false` grau (Linsenwechsel bindet, Aufnahme endet), `null` nicht da |
| `beschaeftigt` | was gerade läuft: `nachtfoto` `speichern` `countdown` `aufnahme`; `[]` = nichts |
| `fortschritt` | Fortschritt des Nachtfotos in Prozent, `null`, solange die Kamera keinen meldet oder kein Nachtfoto läuft |
| `frei` | nichts läuft, Bedienung wieder da (Ziel von `warte auf frei`) |
| `bereit` | Auslöser aktiv: Kamera gebunden, keine Aufnahme wird gerade beendet. Bleibt während eines Nachtfotos wahr (ein Tipp auf `ausloesen` bricht es ohne Speichern ab), sonst `frei` nehmen |
| `bindung` | `UNBOUND` `BINDING` `BOUND` `UNAVAILABLE` (gebunden, aber die Kamera meldet einen Fehler) `FAILED` (Binden gescheitert) |
| `kamerafehler` | `{"code":"CAMERA_ERROR","text":…}` solange `UNAVAILABLE`, sonst `null`. Codes: `CameraErrorCode` in core-camera (z. B. `CAMERA_IN_USE`, `MAX_CAMERAS_IN_USE`, `CAMERA_FATAL_ERROR`) |
| `ablehnung` | letzte abgelehnte Aktion der Kamera `{"code":"NOT_READY","text":"recording running","nr":3}` oder `null`; `nr` zählt hoch, so erkennt man eine neue |
| `filmchen` | Ordner des Aufnahme-Ziels (z. B. `2026-12-07`, bei `neu` der Ordner, den es bekommt) oder `null` (aus) |

## Fehler

| `fehler` | Bedeutung |
|---|---|
| `entwickler-aus` | Schalter aus oder Bereich nicht freigeschaltet. Nutzer bitten, freizuschalten (oben). |
| `app-nicht-offen` | Keine Activity im Vordergrund. `am start -n de.falkloewert.cameraapp.v2.debug/de.falkloewert.cameraapp.v2.MainActivity` (Release-App: Package ohne `.debug`). |
| `nicht-verfuegbar` | Der Knopf ist gerade nicht da, `grund` sagt welcher. Nichts wurde geändert. |
| `abgelehnt` | Die Kamera hat die Aktion abgelehnt (z. B. während ein Foto gespeichert wird). Bei `modus` kann der Foto/Video-Umschalter schon gewechselt haben: `status` lesen. |
| `ungueltig` | `mal`, `abstand` oder `max` außerhalb der Grenzen. |
| `zeitueberschreitung` | `warte`: Bedingung nicht erreicht, `status` zeigt warum (z. B. `kamerafehler`). |
| `intern` | Fehler in der App, `grund` nennt die Exception. Bitte als Issue melden. |
| `unbekannt` | Befehl oder Wert unbekannt; `befehle` bzw. `werte` listen die gültigen. |

Jeder Befehl steht im logcat unter dem Tag `AgentSteuerung` (im Debug-Build auch in `files/logs/app.log`, #140).

## Sicherheit

- Der Empfänger ist exportiert, aber mit `android:permission="android.permission.DUMP"` geschützt. DUMP hat die adb-Shell; normale Apps bekommen sie nicht (Schutzstufe signature|privileged|development, nur per `pm grant` über adb). Einige vorinstallierte System-Apps haben sie, dafür sperrt zusätzlich der Schalter.
- Solange der Schalter aus ist, antwortet der Empfänger nur `entwickler-aus` und tut nichts. In der Dev-App ist er ab Werk an (#188, Falk 2026-12-16), in der Release-App aus: dort erreicht ihn auch nur die adb-Shell, Nutzer mit eigenen Agenten können ihn selbst einschalten.

## Grenzen

- Die Befehle prüfen dieselben Bedingungen wie die Oberfläche (`CameraScreenState`: `modeBarVisible`, `worldSwitchVisible`, `showHelp`, `rail`, `canSwitchLens`, `shutterEnabled`, `zoomChips`, `showPause`). Offene Blätter (Einstellungen, Filmchen-Karte) sperren sie nicht: dahinter ginge ein Tipp nicht, ein Befehl schon. Es entsteht trotzdem kein Zustand, den ein Tipp nicht erreicht.
- Die Steuerung umgeht die Tipp-Erkennung. Ein kaputter Knopf fällt damit nicht auf, ein paar echte Tap-Tests bleiben im Prüfpfad ([`.agents/skills/test-camera-app.md`](../.agents/skills/test-camera-app.md) §3b).
