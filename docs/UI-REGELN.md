# UI-Regeln: Bedienung und Aussehen

> **Pflichtlektüre vor jeder Änderung an der Oberfläche.** Teil A sagt, *wo* etwas hinkommt und *wie* es sich verhält, Teil B, *wie* es aussieht. Maße und Einzelheiten: [`DESIGN-SYSTEM.md`](DESIGN-SYSTEM.md). Welcher Modus was zeigt: `ControlMap` (Tabelle dort in §6.5a).
> **Passt etwas Neues in keine Regel, erfindet der Agent keinen neuen Platz und kein neues Bedienelement, sondern fragt Falk.**
> Von Falk bestätigt am 2026-12-26. Änderungen an den Regeln vorher mit Falk abstimmen.

# Teil A: Bedienung (UX)

## A1. Wohin kommt etwas Neues?

Von oben nach unten durchgehen, die erste passende Zeile gilt.

| Frage | Platz | Heute dort |
|---|---|---|
| Gehört es zu **einem Ding im Bild**? | direkt an dieses Ding | Griff und Look an der Dual-Blase, Helligkeit und Warm/Kalt am Fokus-Ring (dort kommt nichts mehr dazu) |
| Ist es eine **eigene Art aufzunehmen** (anderer Ablauf, anderes Ergebnis)? | **Moduswahl** unten | Astro, Nacht, Foto, Pano & 360°, Video, Zeitlupe, Zeitraffer |
| Ist es ein **Schalter, den man von Aufnahme zu Aufnahme umlegt**? | **Leiste oben rechts** | Licht, Auto-Nacht (nur Foto), Dual, Projekt; hinter dem Pfeil Timer, Raster. Beim Filmen: Kamerawechsel, in der Pause Pause-Timer |
| **Verstellt** man es beim Blick aufs Bild, oft neu? | **Regler-Blatt** unten rechts | Helligkeit, Weißabgleich, Nacht, Geschwindigkeit (später Fokus, ISO, Verschlusszeit) |
| Stellt man es **einmal ein** und lässt es so? | **Einstellungs-Blatt** (Zahnrad unten links), auch wenn es für Foto und Video gilt | Seitenverhältnis, Auflösung, Looks der Blase (später Bildrate, Stabilisierung, GPS) |
| Betrifft es eine **fertige Aufnahme**? | **Galerie**, im Betrachter unten; Seltenes ins ⋮ | Teilen, Bearbeiten, Löschen |
| Betrifft es ein **Stück im Projekt**? | **Werkzeugleiste im Editor** | Teilen, Tempo, Ton, Stabilisieren |
| Betrifft es **die App selbst**? | **Info & Hilfe** („?“) | Hilfe, Update, Fehler melden, Lizenzen |
| Ist es nur eine **Anzeige**, nichts zum Bedienen? | **Kopfband**, Info-Chip direkt rechts neben dem „?“. Nur echte Werte (`4K`), keine Zustände wie „GPS an“ | Video-Auflösung (später Bildrate) |

- **Ein Bedienelement hat genau einen Platz.** Zwei Ausnahmen, beide immer mit demselben Wert: Helligkeit und Warm/Kalt (Fokus-Ring und Regler-Blatt), Nacht und Astro (Moduswahl, Nacht-Stufen; Auto-Nacht auch in der Leiste). Weitere gibt es nicht.
- **Leiste, sichtbar oder hinter dem Pfeil?** Sichtbar ist, was man ständig braucht. Der Rest liegt hinter dem Pfeil. Ist dort etwas eingeschaltet, das die nächste Aufnahme verändert (Timer), bleibt es auch zugeklappt sichtbar.
- **Leiste ist voll:** höchstens fünf Knöpfe sichtbar. Ein sechster kommt hinter den Pfeil oder ersetzt einen.
- **Einstellungs-Blatt, Allgemein oder Pro?** Allgemein: versteht jeder ohne Erklärung. Pro: der Rest. Reiter gibt es erst, wenn in beiden etwas steht.
- **Unten rechts ist ein Platz für das, was der Modus zu regeln hat:** Regler-Symbol, Nacht-Pille, Stärke-Pille oder Pano-Pille. Die Pille zeigt den aktuellen Wert. Ein Tipp öffnet immer das Regler-Blatt an der passenden Kachel, nie etwas anderes.

## A2. Welches Bedienelement?

| Was wird gewählt? | Element | Beispiel |
|---|---|---|
| an oder aus, in der Leiste | runder Knopf, an = weiß gefüllt | Dual, Raster |
| an oder aus, im Einstellungs-Blatt | Zeile mit zwei runden Knöpfen, Off · On | später GPS |
| 2 bis 5 feste Stufen, in der Leiste | Knopf wird zur **Kapsel** nach links | Timer 3 · 5 · 10 · aus |
| 2 bis 5 feste Stufen, im Regler-Blatt | **Stufen-Pille** über dem Auslöser (`ChoicePill`) | Nacht, Zeitlupen-Tempo |
| fließender Wert mit neutraler Mitte | **Maßband** über dem Auslöser: rastet bei 0 ein, −/+ für Einzelschritte, Zurücksetzen | Helligkeit, Weißabgleich |
| Wert, den sonst die Automatik wählt | **Maßband**, Zurücksetzen = wieder Automatik | später Fokus, ISO, Verschlusszeit |
| fließender Wert über einen großen Bereich | **Stufen plus Feinrad** (`WheelPill`) | Zoom |
| **mehr als 5 feste Stufen**, im Regler-Blatt oder in der Editor-Leiste | **Stufen plus Stufen-Rad** (`StepWheelPill`): die häufigsten in der Pille (höchstens 6 Plätze) und als große Striche im Rad, die übrigen dort als kleine Striche; es springt von Stufe zu Stufe | Zeitraffer: Tempo, Aufnahmedauer, Videolänge; Tempo eines Stücks im Editor |
| eine Einstellung, 2 bis 5 Werte | **Zeile** mit runden Knöpfen | Auflösung, Seitenverhältnis |
| **viele Möglichkeiten** oder Auswahl plus Stärke (z. B. Filter, #229) | gibt es noch nicht: **Falk fragen** | – |

- **Grauer Ring** um eine Stufe (`WheelCell.ringed`, Falk 2026-12-29) = der Wert, den die Datei von sich aus hat (Tempo wie aufgenommen). Er bleibt stehen, egal was gewählt ist. Kein Warntext, keine gesperrten Stufen daneben.
- **Bereich innerhalb eines Videos:** im Editor zwei Griffe direkt auf dem Film (`SpeedStrip`), das ganze Stück ist zu sehen und die Linie läuft darüber (Falk 2026-12-29: auf einer eigenen Punktzeile war nicht zu erkennen, wo man ist). In der Galerie bleiben die Griffe auf dem festen Punktraster (`RangeRow`).
- Pille, Maßband und Rad stehen immer **am Platz der Zoom-Pille** und ersetzen sie, solange das Blatt offen ist.
- Keine weiteren Schieberegler auf der Kamera-Seite (die zwei am Fokus-Ring sind die Ausnahme), keine Aufklapp-Menüs, keine Häkchen.
- Panorama und 360° sind Aufnahmearten, keine Werte: Sie werden im Regler-Blatt über Kacheln gewählt.
- Jeder Regler hat einen Weg zurück: auf neutral, auf Automatik oder, bei Stufen wie der Geschwindigkeit, auf eine andere Stufe. Wirkt eine Verstellung, zeigt das ein Hinweis oben links.

## A3. Was nicht geht

| Lage | Verhalten |
|---|---|
| Der **Modus** schließt es aus, sichtbarer Knopf der Leiste oder Kachel im Regler-Blatt | **grau an seinem Platz**, nichts rutscht. Ein Tipp sagt in einem Satz, warum |
| Der **Modus** schließt es aus, überall sonst (auch hinter dem Pfeil) | gar nicht da |
| Das **Handy oder die Linse** kann es nicht | gar nicht da. Ausnahme: Kacheln im Regler-Blatt bleiben grau mit Grund („Unavailable on this camera“). Kann nur die Rückkamera Zeitlupe, bleibt „Slo-mo“ im Selfie-Video grau mit Grund |
| **Kurzes Warten**, das von selbst endet (Countdown, Nachtfoto) | unten blass, über dem Bild weg |
| **Aufnahme läuft** | weg, bis auf das, was man beim Filmen braucht: Stopp, Pause, Foto, Licht, Kamerawechsel, Zoom |
| **Geplant**, noch nicht gebaut | nur als graue Kachel im Regler-Blatt oder graue Stufe in dessen Pille („∞“ bei Tempo „Auto“) mit „Coming soon“, sonst nirgends |

## A4. Verhalten

1. **Der Finger gewinnt.** Knöpfe reagieren sofort, die Kamera zieht nach. Bei schnellen Tipps gilt der letzte.
2. **Nichts springt.** Elemente blenden, Plätze bleiben reserviert, nichts verrutscht unter dem Finger.
3. **Der Sucher bleibt frei.** Im Bild steht nur, was gerade hilft, und es geht von selbst wieder.
4. **Auf der Kamera-Seite keine Meldungen für Erfolg,** nur für Fehler. In Galerie und Projekten nur, wenn man sonst nichts sieht oder etwas rückgängig machen kann. Erklärungen gehören in „?“, nicht in Einblendungen.
5. **Rückgängig statt Nachfragen.** Eine Rückfrage kommt nur, wenn etwas endgültig weg ist oder viele Aufnahmen auf einmal betrifft (ganzes Projekt löschen, alle Regler zurücksetzen).
6. **Blätter schließen überall gleich:** Zurück, Tipp daneben, nach unten ziehen. Kein Schließen-Knopf.
7. **Nie zwei Blätter und nie zwei Kapseln zugleich offen.** Eine Kapsel der Leiste darf über dem offenen Regler-Blatt aufgehen; Zurück schließt dann zuerst sie.
8. **Wünsche bleiben gespeichert** (Raster, Timer, Auflösung). Was nur für den Moment gilt, nicht (Taschenlampe, Pause-Timer, Ecke der Blase).
9. **Schließen sich zwei Schalter aus,** schaltet der neue den alten sichtbar ab, ohne Meldung (Blitz und Nacht automatisch).
10. **Aufgenommenes lässt sich retten.** Sobald genug für ein Ergebnis da ist, gibt es Stopp und Speichern, nicht nur Abbrechen (Astro, Panorama). 360° braucht alle Ziele, vorher gibt es kein Ergebnis.

## A5. Gesten

Tipp ins Bild = Fokus · Doppeltipp = Kamera wechseln · zwei Finger = Zoom · Moduswahl und Pillen lassen sich auch ziehen · in der Galerie gedrückt halten = auswählen, nach unten wischen = schließen.

- **Keine Funktion nur über eine Geste.** Es gibt immer auch einen sichtbaren Weg.
- Im Sucher bekommen diese Gesten keine zweite Bedeutung. Ausnahme: Zwei Finger auf der Dual-Blase ändern ihre Größe. In der Galerie zoomt der Doppeltipp, dort gibt es keine Kamera zu wechseln.

## A6. Texte

Englisch, kurz, ohne Fachwort, wo es ein normales gibt. Nur das erste Wort groß („Auto night“). Ein Ding heißt überall gleich:

| In Doku und Issues | In der App |
|---|---|
| Projekt (früher Filmchen) | Project |
| Leiste oben rechts | ohne Namen; Pfeil „More switches“ |
| Regler-Blatt | Adjustments |
| Einstellungs-Blatt | Photo settings, Video settings |
| Stück (im Editor) | piece |
| Film | film |
| Zeitlupe | Slo-mo |

## A7. Prüfliste für jedes neue Bedienelement

1. Kann stattdessen etwas weg oder zusammengelegt werden?
2. Platz nach A1, Element nach A2, dann zuerst in `ControlMap` und die Tabelle in §6.5a.
3. Jeder Modus einmal durch: da, grau (mit Satz) oder nicht da?
4. Was passiert bei Aufnahme, Countdown, Nachtfoto, Dual, quer gehaltenem Handy?
5. Neutral und zurück? Gespeichert oder nur für den Moment?
6. Name für TalkBack, Tippfläche mindestens 48 dp, Agenten-Befehl.

# Teil B: Aussehen (Design)

**Vorbilder:** Google Kamera für alles unten und die Blätter, Snapchat für die Leiste oben rechts und den Editor, Material 3 für alle übrigen Seiten. Nachempfunden, nie kopiert.

**Vorrang:** Auf der Kamera-Seite gelten unsere gemessenen und abgenommenen Maße, auf allen anderen Seiten Material 3.

1. **Schwarz-Weiß, immer dunkel.** Keine Markenfarbe, kein heller Modus, keine Farben vom Handy.
2. **Farbe ist ein Signal:** Rot `#E53935` = Aufnahme, Gelb `#FEE75C` = getroffen oder scharf (Fokus, Wasserwaage, Ziele), Fehlerrot = Fehler und Zurücksetzen. Sonst nichts. Ausnahmen: Randfarben der Blase, Verlauf am Warm/Kalt-Regler, Gelb über fehlenden Stellen in der Pause des Raumscans, die Heatmap eines Scans am PC samt Legende (#428).
3. **An ist reines Weiß** mit dunklem Symbol. Aus ist durchscheinendes Dunkelgrau mit weißem Symbol. Nie ein Rahmen oder eine Farbe für „an“.
4. **Zwei Schwarz-Stufen über dem Bild:** `overlayContainer` hinter Knöpfen und Schrift, `shutterRowScrim` nur für Schatten und Verläufe. Keine eigenen Werte.
5. **Formen:** Knöpfe rund, Stufen als Kapsel, Kacheln und Karten mit runden Ecken aus `CameraAppShapes`, Blätter der Kamera-Seite oben 24 dp.
6. **Größen:** Knopf 48 dp, Symbol 24 dp, Abstände nur 4 · 8 · 16 · 24 · 32 dp.
7. **Schrift:** Roboto Flex. Hervorheben mit SemiBold und Weiß, nicht mit Farbe, Unterstreichung oder Großbuchstaben.
8. **Symbole:** gefüllter Material-Stil, einfarbig. „Aus“ ist dasselbe Symbol durchgestrichen. Text am Knopf nur, wenn das Symbol allein nicht reicht.
9. **Drehen:** Das Layout bleibt stehen, nur die Symbole drehen sich mit.
10. **Bewegung:** Ein- und Ausblenden 250 ms, Antwort auf einen Tipp 80 ms, Auswahl gleitet mit leichter Feder. Wird eine Pille zu einer anderen, verwandelt sie sich (`MorphPill`), sie wird nie ausgetauscht. Alles über `Presence`, `FadeAway`, `MorphPill` und `ChoicePill`, nie ein nacktes `if`. Keine Bewegung nur zur Zierde.
11. **Spürbar:** Vibrieren beim Auslösen, Einrasten und bei jeder Stufe. Beim Filmen nicht für Zoom oder Foto, das Mikrofon hört es.
12. **Bausteine zuerst:** Erst in `:core-ui` nachsehen, dann bauen. Gleiches sieht in Kamera, Panorama, Galerie und Editor gleich aus.
