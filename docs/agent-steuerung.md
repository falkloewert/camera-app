# Agenten-Steuerung (`:app-v2`, #151)

Coding-Agenten steuern die App per adb und lesen ihren Zustand als JSON, statt jeden Schritt per Tippen, `uiautomator dump` und Screenshot zu machen. Die Befehle rufen dieselben Funktionen wie die Knöpfe auf und gehen nur, wenn der Knopf gerade da ist.

## Freischalten (einmal am Gerät, nur durch einen Menschen)

1. In der Kamera oben rechts auf **?** tippen (Seite „Info & Hilfe“).
2. **7-mal auf „Version“ tippen.** Ab dem ersten Tipp sagt die App, wie oft noch.
3. Im neuen Bereich **Entwickler** den Schalter **Agenten-Steuerung** einschalten.

Ausschalten: Schalter aus, oder „Entwickler-Bereich ausblenden“ (schaltet beides aus). Der Zustand liegt in eigenen SharedPreferences `developer`, nicht in der Filmchen-Sicherung: nach einer Neuinstallation ist alles wieder aus.

Antwortet die App mit `"fehler":"entwickler-aus"`, sagt der Agent dem Nutzer, dass er erst diese drei Schritte machen muss. Ein Agent schaltet die Steuerung nie selbst per Tippen frei.

## Aufruf

```bash
adb shell am broadcast --include-stopped-packages \
  -n de.falkloewert.cameraapp.v2.debug/de.falkloewert.cameraapp.v2.agent.AgentSteuerung --es cmd modus --es wert nacht
```

Ausgabe: `Broadcast completed: result=-1, data="{"ok":true}"`.

- `result=-1`: ausgeführt. `result=1`: abgelehnt, `data` sagt warum.
- **Fehlt `data`, kam der Befehl nicht an** (Tippfehler im Komponentennamen, alte App ohne Empfänger). `result=0` heißt nie „ok“.
- Nur mit `-n` (kein Intent-Filter). `--include-stopped-packages` braucht es nach `am force-stop` und nach der Installation vor dem ersten Start, sonst stellt Android nichts zu.
- Die App muss im Vordergrund sein, sonst `app-nicht-offen` mit dem `am start`-Befehl als Hinweis.
- Nach einem Befehl baut die Kamera oft neu auf (Modus, Linse, Dual): `status` abfragen, bis `"bereit":true`, erst dann auslösen.

## Befehle

| `cmd` | `wert` | wirkt wie | geht nur, wenn |
|---|---|---|---|
| `status` | – | – | immer (App offen) |
| `modus` | `foto` `nacht` `video` `zeitlupe` `zeitraffer` | Foto/Video-Umschalter (falls andere Welt), dann Tipp in der Moduswahl | Umschalter bzw. Moduswahl sichtbar (keine Aufnahme, kein Nachtfoto), Kamera kann den Modus |
| `dual` | `an` `aus` | Dual-Schalter der Leiste | Dual-Knopf in der Leiste da |
| `timer` | `0` `3` `5` `10` | Timer-Knopf der Leiste | kein Countdown/Aufnahme |
| `kamera` | `hinten` `vorne` | Kamera-wechseln-Knopf | Knopf aktiv (gleiche Linse: nichts zu tun, ok) |
| `ausloesen` | – | Auslöser (Foto, Video Start/Stopp, Countdown abbrechen) | Auslöser aktiv (`bereit`) |
| `seite` | `hilfe` `kamera` | „?“ bzw. Zurück | `hilfe`: Kamera-Seite und „?“ sichtbar (nicht bei Aufnahme, Countdown, Nachtfoto) |

Alle Befehle außer `status` und `seite` gehen nur auf der Kamera-Seite. Gleicher Modus oder gleiche Linse noch einmal: ok, ohne Wirkung.

## Status

```json
{"ok":true,"seite":"kamera","modus":"foto","welt":"foto","dual":false,"kamera":"hinten","timer":0,"countdown":null,"aufnahme":false,"pausiert":false,"bereit":true,"filmchen":null}
```

| Feld | Werte |
|---|---|
| `seite` | `kamera` `hilfe` `filmchen-liste` `filmchen-editor` `berechtigung` |
| `modus` | wie bei `modus`; Dual ist kein Modus, sondern `dual` |
| `welt` | `foto` `video` |
| `dual` | `true` `false` |
| `kamera` | `hinten` `vorne` (in Dual die Kamera im großen Bild) |
| `timer` | Sekunden, `0` = aus, `null`, solange der Timer-Knopf fehlt (Aufnahme, Countdown, Nachtfoto) |
| `countdown` | Restsekunden oder `null` |
| `aufnahme`, `pausiert` | laufende Video-Aufnahme |
| `bereit` | Auslöser aktiv: Kamera gebunden, nichts wird gerade gespeichert |
| `filmchen` | Ordner des Aufnahme-Ziels (z. B. `2026-12-07`) oder `null` |

## Fehler

| `fehler` | Bedeutung |
|---|---|
| `entwickler-aus` | Schalter aus oder Bereich nicht freigeschaltet. Nutzer bitten, freizuschalten (oben). |
| `app-nicht-offen` | Keine Activity im Vordergrund. `am start -n de.falkloewert.cameraapp.v2.debug/de.falkloewert.cameraapp.v2.MainActivity` (Release-App: Package ohne `.debug`). |
| `nicht-verfuegbar` | Der Knopf ist gerade nicht da, `grund` sagt welcher. Nichts wurde geändert. |
| `abgelehnt` | Die Kamera hat die Aktion abgelehnt (z. B. während ein Foto gespeichert wird). Bei `modus` kann der Foto/Video-Umschalter schon gewechselt haben: `status` lesen. |
| `intern` | Fehler in der App, `grund` nennt die Exception. Bitte als Issue melden. |
| `unbekannt` | Befehl oder Wert unbekannt; `befehle` bzw. `werte` listen die gültigen. |

Jeder Befehl steht im logcat unter dem Tag `AgentSteuerung` (im Debug-Build auch in `files/logs/app.log`, #140).

## Sicherheit

- Der Empfänger ist exportiert, aber mit `android:permission="android.permission.DUMP"` geschützt. DUMP hat die adb-Shell; normale Apps bekommen sie nicht (Schutzstufe signature|privileged|development, nur per `pm grant` über adb). Einige vorinstallierte System-Apps haben sie, dafür sperrt zusätzlich der Schalter.
- Solange der Schalter aus ist, antwortet der Empfänger nur `entwickler-aus` und tut nichts.

## Grenzen

- Die Befehle prüfen dieselben Bedingungen wie die Oberfläche (`CameraScreenState`: `modeBarVisible`, `worldSwitchVisible`, `showHelp`, `rail`, `canSwitchLens`, `shutterEnabled`). Offene Blätter (Einstellungen, Filmchen-Karte) sperren sie nicht: dahinter ginge ein Tipp nicht, ein Befehl schon. Es entsteht trotzdem kein Zustand, den ein Tipp nicht erreicht.
- Die Steuerung umgeht die Tipp-Erkennung. Ein kaputter Knopf fällt damit nicht auf, ein paar echte Tap-Tests bleiben im Prüfpfad ([`.agents/skills/test-camera-app.md`](../.agents/skills/test-camera-app.md) §3b).
