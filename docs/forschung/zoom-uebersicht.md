# Live-Übersicht bei starkem Fotozoom

**Experimenteller Bericht · Google Pixel 9 Pro · 27. Dezember 2026**

Projekt camera-app · [Zoom-Übersicht #380](https://github.com/falkloewert/camera-app/issues/380) · [Wärme #382](https://github.com/falkloewert/camera-app/issues/382) · [Dev-Versuch #383](https://github.com/falkloewert/camera-app/pull/383)

## 1. Kurzfassung

Kann eine Kamera bei 30× ein entferntes Motiv groß zeigen, in einer Ecke gleichzeitig die Umgebung live darstellen und beim Antippen sofort ein Foto in gewohnter Qualität aufnehmen?

**Auf dem getesteten Pixel gelang die Live-Übersicht. Die Kombination aus flüssiger Orientierung, freiem Auslösen und nachweislich gleichwertigen Fotos ist noch offen.** Am besten funktionierte ein Wechsel zwischen drei engen und einem weiteren Vorschaubild. Das Foto erhielt einen eigenen Auftrag bei vollem Zoom.

| Frage | Befund | Konsequenz |
|---|---|---|
| Zwei unabhängige Bildwinkel gleichzeitig? | Die geprüften parallelen Ausgänge lieferten denselben engen Ausschnitt, zu wenig Umgebung oder kein Bild. | Die bestehende Konfiguration nicht erneut als Lösung vorschlagen. |
| Erst beim Auslösen auf 30× wechseln? | Drei von drei vergleichbaren Sofortaufnahmen einer Szene waren deutlich zu dunkel. Mit Wartezeit kam das Startsignal am Schriftmotiv 716 ms später als regulär. | Diesen Wechsel vermeiden. |
| Echte 12×-Übersicht bei 30×? | Im festen Versuch 22,1 Bilder/s im Sucher und 7,4 in der Ecke, einschließlich dreier Fotos. Bei wenig Licht nur 11,6 und 3,9. | Technisch möglich. Die Bewegung wirkte im Gebrauch zu ruckelig. |
| Leidet das Foto? | Im letzten Vergleich blieben Auflösung und HDR-Daten erhalten. An zwei Kanten war kein einheitlicher Nachteil erkennbar. Der Autofokus gab widersprüchliche Hinweise. | Gleichwertigkeit ist nicht belegt. |
| Ist der Versuch alltagstauglich? | Die Test-App sperrte den Auslöser wiederholt. | Keine Freigabe. Gezielte Messungen haben Vorrang. |

**Einstieg für die Fortsetzung.** Abschnitt 9 erklärt die Auslösesperre, Abschnitt 11 enthält den nächsten Versuchsplan. Abschnitte 12 bis 14 sichern Testbefehle, Codefassungen und Daten. Die drei Versuchsbranches bleiben von der normalen App getrennt.

**Fortsetzung.** Die gezielten Folgeversuche vom 31. Dezember 2026 stehen in Abschnitt 15.

**Datenbasis.** Eine Gerätekonfiguration, [54 protokollierte Aufnahmevorgänge](zoom-uebersicht-aufnahmen.csv) einschließlich Vorlauf und Ausschlüssen, [acht abgeschlossene Vorschau-Messfenster](zoom-uebersicht-vorschau.csv), ein privates Referenzvideo und die Rückmeldung eines Testers. Die Aufnahmen verteilen sich auf verschiedene Fragen und sind keine 54 unabhängigen Qualitätsvergleiche.

## 2. Zielbild und Referenzvideo

Bei 30× reicht eine kleine Handbewegung, um das Motiv zu verlieren. Die Übersicht soll zeigen, in welcher Richtung es weitergeht. Ein eingefrorenes Bild verfehlt das Ziel besonders dann, wenn sich das Motiv selbst bewegt.

### Beobachtung im Video

Die private Bildschirmaufnahme dauert rund 23,85 s und hat 960 × 2142 Pixel. Die folgenden Zeitpunkte bezeichnen betrachtete Einzelbilder. Das Video ist aus Datenschutzgründen nicht Bestandteil des Berichts.

| Zeitpunkt | Sichtbarer Befund |
|---|---|
| 0 s und 2 s | Bei 1× und etwa 5,8× fehlt das Fenster. |
| 3,36 bis 3,68 s | Die Anzeige steigt von 14× über 15× auf 16×. In diesen Stichproben ist das Fenster noch nicht sichtbar. |
| 3,85 bis 4,02 s | Bei 17× erscheint oben rechts ein weiter gefasstes Bild. Das gelbe Rechteck füllt einen großen Teil davon. |
| 6 s und 8 s | Bei 30× ist das Rechteck deutlich kleiner. Es steht zunächst nahe der Mitte und dann weiter rechts. |
| 12 s und 20 s | Bei weiter angezeigten 30× steht es erst links oben, später nahe der rechten unteren Ecke. Auch der Hintergrund verändert sich. |
| 22 s | Der Rahmen steht weit rechts. Die sichtbare Umgebung hat sich mit dem Schwenk verschoben. |

**Geometrische Schätzung.** Bei 30× ist das Rechteck etwa 40 % so breit wie das Fenster. Bei gleichem Seitenverhältnis und idealer Abbildung ergeben 30 × 0,40 ungefähr 12× für die Übersicht. Das passt auch ungefähr zum Bild bei 17×. Der Wert ist eine Arbeitshypothese. Stabilisierung, Beschnitt und gerundete Anzeigen begrenzen die Genauigkeit.

### Warum kann der Rahmen wandern?

[Google beschreibt für das Pixel 7 Pro](https://blog.google/products-and-platforms/devices/pixel/super-res-zoom-google-pixel/) eine Orientierungskarte ab 15× und die Stabilisierung des Motivs. Ein plausibles Beispiel ist ein kleiner Schwenk nach rechts. Hält der große Sucher das Motiv kurz ruhig, verschiebt sich dessen Position im weiteren Bild nach links. Ein beweglicher Rahmen kann diesen Versatz anzeigen.

Das Video belegt die relative Bewegung. Es verrät weder die interne Bildquelle noch den Stabilisierungsalgorithmus, die echte Bildrate des Fensters oder die Zeit vom Antippen bis zur Belichtung. Die genaue Einblendschwelle lässt sich beim schnellen Zoomen ebenfalls nicht ablesen. Ein beweglicher Rahmen allein würde unsere Aufnahme nicht stabilisieren.

## 3. Gerät, Software und Messverfahren

CameraX übernimmt in der normalen App einen Teil der Kamerasteuerung. Über Androids Schnittstelle Camera2 konnten wir die einzelnen Bilder der Vorschau gezielt anfordern. JPEG_R ist hier das Fotoformat für Ultra HDR. Eine Zusatzebene beschreibt, wie die Helligkeit des Grundbilds für HDR angepasst werden kann.

| Bestandteil | Versuchsbedingungen |
|---|---|
| Gerät | Ein Google Pixel 9 Pro, Android 17 / API 37 laut Projektstand. Rückkamera, Hochformat. Firmwarestand und Version der Google-Kamera fehlen. |
| App | Kotlin und Jetpack Compose, CameraX 1.7.0, direkte Camera2-Versuche. Projekt ab API 31, kompiliert mit SDK 36. Der direkte HDR-Test setzt API 34 und passende Kameraausgänge voraus. |
| Foto | 4:3, kein Blitz, kein Nachtmodus im Messweg. Angefordert wurden volle Standardgröße und Ultra HDR. Die untersuchten Dateien hatten 4080 × 3072 Pixel, rund 12,5 MP. Ein 50-MP-Modus wurde nicht geprüft. |
| Vorschau | In den isolierten Versuchen 1600 × 1200, bei zwei direkten Ausgängen zusätzlich 640 × 480. Hauptansicht 30×, Übersicht 12×. |
| Optik | Logische Rückkamera 0. Bei 30× meist Eintrag 4 mit 17,906 mm. Eintrag 6 meldete dieselbe Brennweite. Eintrag 2 meldete 6,9 mm. Diese Nummern gelten nur für das Testgerät. |
| Vergleich | Die isolierte Test-App nutzte für die CameraX-Kontrolle den Fotoweg der App über `BoundUseCases.bindPhoto`. Der direkte Versuch nutzte Camera2. Die spätere App „Zoom Dev“ hatte eine zusätzliche Auslöseprüfung. |

### Was wurde gezählt?

- **Bildrate** ist die Anzahl der Aktualisierungen einer Vorschau geteilt durch die Dauer des Messfensters. Gezählt wurden Rückmeldungen der Bildflächen. Das ist keine Messung der Displayfrequenz oder der Verzögerung einer Handbewegung.
- **Startzeit** reicht vom simulierten Auslösen bis zum Eintreffen von `onCaptureStarted`. Bei CameraX umfasst sie gegebenenfalls den Zoomwechsel. Bei Camera2 beginnt sie direkt vor dem Fotoauftrag. Zeit vor einem gesperrten Knopf fehlt vollständig.
- **Speichern** endet bei CameraX mit der Speichermeldung. Bei Camera2 wurde gemessen, wann die Bilddaten im Speicher ankamen. Die Endpunkte unterscheiden sich.
- **Helligkeit** ist der mittlere Grauwert des ausgerichteten JPEG-Grundbilds, verkleinert auf 768 × 1024 mit Lanczos. 0 bedeutet Schwarz, 255 Weiß. Der Wert beschreibt weder die Beleuchtungsstärke noch die HDR-Wiedergabe.

Die Auswertung verwendet überwiegend den Median, also den mittleren Wert sortierter Beobachtungen. Bei gerader Anzahl zählt das Mittel der beiden mittleren Werte. Die Versuchsanordnung war explorativ. Es gab weder eine vorab definierte Gleichwertigkeitsgrenze noch eine verblindete Bewertung.

## 4. Parallele Ausgänge und ihre Grenzen

### CameraX mit zweiter Vorschau

Der [ursprüngliche Geräteversuch](https://github.com/falkloewert/camera-app/issues/380#issuecomment-8108738394) wies der zweiten Vorschau gezielt das Teleobjektiv zu. Der Hauptsucher konnte zunächst normal zoomen. Mit Ultra HDR legte CameraX beide Vorschauen intern zusammen. Ohne Ultra HDR erhielt die Ecke einen eigenen Ausgang. Bei 30× zeigte er trotzdem denselben engen Bildwinkel.

Um das zu prüfen, wurde auf dem [alten Messbranch](https://github.com/falkloewert/camera-app/commit/10a1d81f56c916e639c702e1b32b83b3da74da2f) Ultra HDR für diesen Bindungsversuch ausdrücklich abgeschaltet. **Diesen Branch nicht mergen.** Der Verzicht auf HDR löste das Problem nicht und würde die Qualitätsanforderung verletzen.

### Camera2 mit getrennten Einstellungen

Das Pixel meldete, dass sich der Zoom pro physischer Kamera anfordern lässt. Die Kamera akzeptierte die geprüften Sitzungen mit 30× für die logische Rückkamera und angeforderten 1× für den physischen Ausgang. Entscheidend war, welcher Bildausschnitt tatsächlich ankam.

| Lauf | Zweiter Ausgang | Dauer | Updates groß / klein | Gemeldeter physischer Ausschnitt |
|---|---|---:|---:|---|
| P1 | Tele 6 mit HDR-Ausgang | 1615 ms | 47 / 0 | 606 × 455, keine sichtbaren Bilder |
| P1 | Hauptkamera 2 mit HDR-Ausgang | 1604 ms | 38 / 40 | 137 × 103 von 4080 × 3072 |
| P2 | Aktives Tele 4 mit HDR-Ausgang | 1646 ms | 49 / 49 | 606 × 455 von 4032 × 3024 |
| P2 | Aktives Tele 4 ohne Fotoausgang | 1645 ms | 48 / 48 | 606 × 455 von 4032 × 3024 |

Die Ausschnittmaße beschreiben die gemeldete Sensorregion. Das kleine Ausgabebild hatte weiterhin 640 × 480 Pixel. „Mit HDR-Ausgang“ bezeichnet die konfigurierte Sitzung. In diesen vier Fenstern wurde kein Foto angefordert.

**Schlussfolgerung.** Zwei flüssige Bilder können beide zu eng sein. Selbst die Angabe 1× am physischen Ausgang bewies keinen größeren Bildwinkel. Die automatische Objektivwahl nach Bildwinkel traf zuerst Eintrag 6, aktiv war 4. Auch die Korrektur der Auswahl und das Entfernen des Fotoausgangs halfen nicht.

[Android erläutert die Zuordnung zwischen logischen und physischen Kameras](https://source.android.com/docs/core/camera/multi-camera). Für [gemischte Kameraaufträge](https://developer.android.com/reference/android/hardware/camera2/CameraDevice#createCaptureRequest(int,%20java.util.Set%3Cjava.lang.String%3E)) ist das Verhalten geräteabhängig. Dieser Versuch schließt die geprüften Kombinationen auf diesem Pixel aus. Für andere Geräte bleibt ein eigener Bildwinkeltest sinnvoll.

## 5. Eine Vorschau und ein Zoomwechsel beim Auslösen

Die Kamera lieferte vor dem Foto 12×. Der große Sucher zeigte die Mitte um den Faktor 2,5 vergrößert. Von 1600 × 1200 blieben dafür 640 × 480 echte Vorschaupixel. Für die Ecke wurde höchstens eine Kopie von 240 × 320 Pixeln pro 80 ms erzeugt. Für das Foto forderte CameraX immer 30× an. Keine Variante speicherte einen Ausschnitt der Vorschau als Foto.

| Variante | Ablauf |
|---|---|
| A · Kontrolle | Durchgehend 30× während der Vorbereitung und Aufnahme. |
| B · sofort | Von 12× auf 30× wechseln und nach der ersten neuen 30×-Bestätigung auslösen. |
| C · warten | Wie B, nach der Bestätigung zusätzlich 500 ms warten. |

B und C entfernten die kleine Ansicht beim Wechsel und kehrten erst nach dem Speichern zu 12× zurück. Die Rückkehrzeit bezeichnet die Bestätigung von 12×. Bis zum nächsten Bild in der Ecke konnte noch Zeit vergehen.

### Vorläufe V0 und V1

V0 speicherte nach 556 ms, lieferte aber keine gültige Startzeit. Der Test brach ab. Der Wert −1 im Protokoll bedeutet „fehlt“. In V1 erreichten A und B die Startmeldung nach 172 und 419 ms, die Speichermeldung nach 502 und 690 ms. B brauchte 236 ms für den Wechsel und insgesamt 937 ms bis zurück auf 12×. Vorher wurden in rund 1,2 s 30 große und 13 kleine Aktualisierungen gezählt.

Beide Fotos hatten 4080 × 3072 Pixel und eine lesbare HDR-Ebene mit 1020 × 768 Pixeln. Die Kantenbreiten von 22,71 und 27,67 Pixeln wirkten zunächst verdächtig. Schwaches Licht, veränderter Ausschnitt, nur ein Paar und der Abbruch bei Wärmestufe 1 erlauben keine Aussage über einen Schärfeverlust.

### Reihe E · Heller und dunkler Bildbereich

Von zwölf Fotos in der Reihenfolge `ABCCBABACBCA` zeigten nur die ersten acht dieselbe Szene. Die übrigen vier sind in der CSV markiert. Alle zwölf hatten die volle Auflösung und eine lesbare HDR-Zusatzebene. Die glatte Fläche eignet sich für die Helligkeit, kaum für die Schärfe. Die Tabelle zeigt Mediane.

| Messwert | A · 3 Fotos | B · 3 Fotos | C · 2 Fotos |
|---|---:|---:|---:|
| Startsignal | 141 ms | 390 ms | 894 ms |
| Speichermeldung | 446 ms | 690 ms | 1192,5 ms |
| Belichtungszeit im Foto | 30 ms | 10 ms | 30 ms |
| ISO im Foto | 254 | 69 | 230 |
| Grauwert | 189,8 | 66,6 | 188,4 |

**Alle drei B-Fotos waren zu dunkel.** Einmal meldete die Vorschau sogar eine eingeregelte Belichtung. Die Werte im Foto lagen noch nahe an denen der weiteren Ansicht. Das bestätigte 30×-Signal allein war als Auslösekriterium untauglich.

## 6. Schärfe am Schriftmotiv und der Preis des Wartens

Die nächsten Versuche betrachteten eine unbewegte Verpackung mit Schrift und einer klaren waagerechten Kante. Das Gerät stand fest und war vom Ladekabel getrennt. S1 nutzte `ACBAACCABCCA`, S2 anschließend `CAACCAAC`. Die zweite Reihe ließ die bereits auffällige Sofortvariante weg.

| Messwert, beide Reihen | A · 9 Fotos | B · 2 Fotos | C · 9 Fotos |
|---|---:|---:|---:|
| Zoomwechsel, Median | entfällt | 227,5 ms | 232 ms |
| Startsignal, Median | 142 ms | 387 ms | 858 ms |
| Startsignal, Spanne | 116–160 ms | 376–398 ms | 850–918 ms |
| Speichermeldung, Median | 431 ms | 676,5 ms | 1169 ms |
| Zurück auf 12× ab Auslösen | entfällt | 912 ms | 1423 ms |
| Grauwert, Median | 141,0 | 129,6 | 141,0 |
| Kantenbreite, Median | 37,71 px | 41,96 px | 36,73 px |
| Kantenbreite, Spanne | 34,23–42,96 px | 41,57–42,35 px | 35,39–39,47 px |

### Wie wurde die Schärfe gemessen?

An einer scharfen Kante wechselt die Helligkeit auf kurzer Strecke. Gemessen wurde die Breite von 10 bis 90 % des lokalen Kontrasts. Ein kleinerer Wert bedeutet einen steileren Übergang. Der ursprüngliche Test für senkrechte Kanten fand hier keine geeigneten Stellen. Deshalb wurde eine waagerechte Kante gewählt.

Im ausgerichteten Original lag der Messbereich zwischen (240, 2400) und (2800, 3400). In 80 Streifen von je 32 Pixeln wurde der Übergang separat gesucht. Zuerst zählte der Median pro Bild, dann der Median der Bilder je Variante. Die 80 Streifen eines Fotos sind keine 80 unabhängigen Versuche.

Der geschätzte Versatz zur eigenen Vorschau betrug höchstens 0,56 % der Breite und 0 % der Höhe. Alle 20 Fotos enthielten die volle Auflösung und eine lesbare HDR-Zusatzebene. Die Vorschau bestätigte 30× bei allen 20 Aufnahmen. Eine separate Zoomrückmeldung zum Foto fehlte. Auch in S2 allein lagen die Kantenbreiten von A und C nah beieinander, bei 37,68 und 36,74 Pixeln. In S1 waren zwei A-Fotos ebenfalls dunkler.

**Einordnung.** Die Wartezeit half bei der Belichtung in E. Am Schriftmotiv war bei C kein systematischer Schärfenachteil erkennbar. Ein Schärfegewinn ist daraus ebenfalls nicht ableitbar. Das Startsignal kam gegenüber A im Median **716 ms später**. Eine fehlende Szene aus der Bewegung lässt sich durch spätere Bildqualität nicht zurückholen. Deshalb wird der Wechsel beim Auslösen verworfen.

## 7. Der erste brauchbare Live-Weg

Eine logische Kamera bekam vier wiederkehrende Vorschauaufträge. Drei lieferten den engen Sucher, einer die weitere Ecke. Camera2 nennt das `setRepeatingBurst`. Ein Foto erhielt einen eigenen 30×-Auftrag mit voller JPEG_R-Ausgabe. Dafür war kein vorbereitender Wechsel von 12× auf 30× mit fester Wartezeit mehr nötig.

| Auftrag | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 |
|---|---|---|---|---|---|---|---|---|
| Sucher | 30× | 30× | 30× | – | 30× | 30× | 30× | – |
| Ecke | – | – | – | 12× | – | – | – | 12× |

**Beide Bilder sind live und zeitversetzt.** Bei gleichmäßiger Lieferung entsteht im Sucher nach jedem dritten Bild ein längerer Abstand. Die mittlere Bildrate allein beschreibt das Ruckeln deshalb nur unvollständig.

| Messfenster | Zeit | Updates groß / klein | Bilder/s groß / klein | Längste Lücke der Ecke |
|---|---:|---:|---:|---:|
| P2 · ohne Foto | 1,637 s | 36 / 12 | 22,0 / 7,3 | 164 ms |
| H · nur großer Sucher, 4 Fotos | 8,501 s | 247 / – | 29,1 / – | entfällt |
| M · wenig Licht, Bewegung, 3 Fotos | 6,225 s | 72 / 24 | 11,6 / 3,9 | 351 ms |
| F · festes Motiv, 3 Fotos | 6,213 s | 137 / 46 | 22,1 / 7,4 | 152 ms |

Die Lücke ist der größte Abstand einschließlich der Zeit vom Messanfang bis zum ersten und vom letzten Bild bis zum Messende. H mit Übersicht brach ab und hat keine vollständige Ratenmessung. Licht, Motiv und Aufnahmezeitpunkte unterschieden sich. Die Tabelle liefert keine isolierte Kostenmessung pro zusätzlichem Bild.

### Zeigt die Ecke wirklich mehr?

Bei 30× gegenüber 12× sollte die Mitte der Übersicht mit 40 % der Breite und Höhe zum großen Bild passen. Das entspricht 16 % ihrer Fläche. Ein Vergleich der Kantenstrukturen ergab in P2 für Anfang und Ende Ähnlichkeitswerte von 0,85 und 0,75. Mit dem ganzen kleinen Bild waren es jeweils nur etwa 0,15. In F ergaben sich rund 0,81 und 0,87 gegenüber 0,39 und 0,41.

Die Werte sind Korrelationskoeffizienten nach Verschiebungsausgleich. Ein Wert nahe 1 bedeutet hier eine ähnliche Kantenstruktur. Die Stichproben und die sichtbare Bewegung stützen den größeren Bildwinkel. Sie belegen keine fortlaufend exakte Ausrichtung beim Schwenken.

### Warum gerade sieben Bilder pro Sekunde?

Die Aufteilung 3 zu 1 sollte dem großen Bild Vorrang geben. Von knapp 30 Aktualisierungen pro Sekunde blieb so ungefähr ein Viertel für die Ecke. Die Zahl ist eine Folge dieser ersten Wahl. Wo die Obergrenze des Pixels liegt, wurde nicht gemessen.

## 8. Fotos mit laufender Übersicht

### Drei Reihen mit unterschiedlichen Grenzen

**H · Früher Direktvergleich.** Vier Camera2-Aufnahmen ohne Übersicht (D) und danach drei mit Übersicht (L). Startsignal bei D nach 118–136 ms, bei L nach 129–223 ms. Alle sieben meldeten 30× auf dem Tele und lieferten 4080 × 3072 Pixel mit lesbarer HDR-Zusatzebene (1020 × 768 Pixel). Das Motiv verschob sich, vor dem achten Foto endete die Reihe bei Wärmestufe 1. Kein belastbarer Schärfevergleich.

**M · Bewegung und wenig Licht.** Drei L-Fotos mit 30×, voller Auflösung, HDR-Zusatzebene und Startsignal nach 230–405 ms. Danach drei CameraX-Kontrollen A mit 146–153 ms. Zwischen den Serien wechselte der Bildinhalt deutlich. Die Beobachtung zählt für die Vorschau und dokumentiert eine Belastungssituation. Helligkeit und Schärfe der Varianten lassen sich hier nicht vergleichen.

**F · Festes Motiv.** Zuerst drei L-Fotos, danach drei A-Fotos auf demselben dunklen Streifen vor hellem Hintergrund. Alle sechs mit 17,906 mm, etwa 30 ms Belichtungszeit, 4080 × 3072 Pixeln und dekodierbarer HDR-Zusatzebene von 1020 × 768 Pixeln.

| F · Werte je Foto in Aufnahmereihenfolge | A · CameraX | L · Camera2 mit Ecke |
|---|---|---|
| Startsignal in ms | 151 / 128 / 125 | 202 / 117 / 225 |
| Grauwert | 176,3 / 175,1 / 172,0 | 176,4 / 175,8 / 175,1 |
| Linke Kante in px | 33,71 / 28,80 / 30,46 | 29,85 / 26,32 / 29,35 |
| Rechte Kante in px | 21,78 / 20,41 / 19,59 | 22,28 / 19,81 / 20,93 |
| Fokusmeldung | 3× gefunden vor dem Foto | 3× nicht gefunden beim Foto |

Zwischen den Serien lag der Streifen um rund 7,5 % der Bildbreite und 2,5 % der Höhe versetzt. Die Ursache ist unbekannt. Die Auswertung verschob den Messbereich relativ zum ersten A-Bild entsprechend. An derselben Motivstelle war eine Kante im Median etwas schmaler und die andere etwas breiter. Die Spannen überlappen sich. Zwei Kanten sagen wenig über feine Schrift, Rauschen, bewegte Motive oder HDR-Wiedergabe aus.

**Was der Vergleich offenlässt.** Die Startmediane 128 und 202 ms liegen 74 ms auseinander. Verschiedene Schnittstellen, feste Reihenfolge und je drei Fotos erlauben keine Zuordnung dieses Unterschieds allein zur Übersicht. In H bestätigten alle drei L-Fotos den Fokus, in M lief die Suche, in F fehlte die Bestätigung. Bei A lag nur die Vorschau vor. Die Meldungen sind ein Anlass für eine kontrollierte Wiederholung. Sie beweisen weder drei unscharfe Fotos noch einen durch die Übersicht verursachten Fokusfehler.

## 9. Warum „Zoom Dev“ den Auslöser sperrte

Die isolierten Messungen lösten zu vorgesehenen Zeitpunkten aus. Der spätere Dev-Bildschirm prüfte zusätzlich, ob der Nutzer überhaupt auslösen durfte. **Diese zusätzliche Regel erklärt, warum sich die Kamera im Alltag langsamer anfühlte, als die Startzeiten erwarten ließen.**

### Was auf dem Gerät lief

Eigene Dev-Installation und eigenes Album „Zoom Dev“. Im Fotomodus mit Rückkamera und ohne aktives Projekt führte der Weg über das Zahnrad → „Live zoom test“ → „Start“. Eigene Sitzung mit 5× bis 30×, Start bei 30×. Zoomstufen, Rad und Zwei-Finger-Zoom, Fokus per Tipp. Übersicht oben links ab 15×, unter 14× wieder aus. Dazwischen bleibt der vorherige Zustand erhalten. Der gelbe Rahmen ist immer mittig und hat pro Achse den Anteil 12 geteilt durch den aktuellen Zoom. Bei 15× sind das 80 %, bei 30× 40 %.

Der Bildschirm speichert laut Code die unveränderten JPEG_R-Daten als `FK_ZOOM_IMG_…jpg`. In diesem Test gibt es keinen beweglichen Rahmen, keine eigene zusätzliche Stabilisierung und keine Übernahme aller normalen Fotoeinstellungen. Aus den dokumentierten Versuchen mit dem Dev-Auslöser ließ sich kein gespeichertes Vergleichsfoto verifizieren. Die sechs Fotos aus F gehören zur isolierten Test-App.

### Welche Bedingungen galten?

1. Nur ein aktuelles Ergebnis der großen Ansicht konnte freigeben. Die letzte Bestätigung durfte höchstens 300 ms alt sein. Beim Zoomen oder Wechsel des Fokuspunkts begann die Prüfung neu.
2. Der Fokus musste gefunden oder erfolgreich verriegelt sein. Beim Tippen auf ein Detail versuchte die Kamera gezielt zu fokussieren und kehrte gewöhnlich nach 3,5 s zum kontinuierlichen Fokus zurück.
3. Die Belichtungsautomatik musste „eingeregelt“ oder „Blitz erforderlich“ melden. Während der Suche akzeptierte die spätere Version auch mindestens fünf Messungen über mindestens 250 ms, mit höchstens 180 ms Abstand und höchstens 5 % Abweichung von Belichtungszeit und ISO gegenüber dem Anfangswert.
4. Der gemeldete Zoom musste hinreichend nahe am angeforderten liegen. Das Pixel meldete beispielsweise 14,985366× bei gewünschten 15×. Dieser konkrete Wert lag bereits innerhalb der alten Toleranz von 0,02×. Die letzte Version erlaubt 1 % Abweichung. Dass Rundung die Beschwerden verursachte, ist nicht belegt.

### Aussage der Meldung und Nutzerurteil

„Waiting for exposure“ war ein Sammelhinweis. Bei bestätigtem Fokus konnte auch eine fehlende Zoomfreigabe dorthin führen. Die Meldung besagt nicht, dass dem Foto Licht fehlt. Die Kamera kann noch nachregeln, obwohl das Bild gut aussieht. Die App verwarf den Tipp bei fehlender Freigabe. Sie stellte ihn nicht in eine Warteschlange.

**Praxisergebnis.** Der Tester wollte den Moment selbst bestimmen. Häufige Sperren, ruckelige Bewegung, der starre Rahmen und der separate Einstieg machten den täglichen Versuch unattraktiv. Eine Auswahl nur aus freigegebenen Aufnahmen wäre zudem eine verzerrte Stichprobe für die Frage, was bei beliebigem Auslösen passiert.

## 10. Wärme, Zuverlässigkeit und Aufwand

### Beobachtungen zu #382

| Situation | Was Android meldete |
|---|---|
| V1 · Gerät am Ladekabel, etwa 6 % Akku | Nach dem zweiten Foto Stufe 1, Abbruch. |
| E · ohne Ladekabel | Alle zwölf Fotomesspunkte auf Stufe 0. |
| S1 und S2 · ohne Ladekabel | Bei allen 20 Fotomesspunkten Stufe 0, rund zehn Sekunden nach der letzten Aufnahme Stufe 1. |
| H · direkte Camera2-Aufträge | Nach vier D- und drei L-Fotos Stufe 1. Der zweite Teil endete vorzeitig. |
| M und F · kurze Durchgänge | Stufe 0 an den protokollierten Messpunkten. |
| Zoom Dev · Start bei Stufe 1 | Das Fenster blieb aus. Der Sucher lief. Nach Zurück war die normale Kamera wieder gebunden. |
| Zoom Dev · Start bei Stufe 0 | Fenster bei 30× sichtbar, bei 10× weg, bei 15× wieder da. |

[Androids Wärmestatus](https://developer.android.com/reference/android/os/PowerManager#THERMAL_STATUS_LIGHT) ist eine Systembewertung. Stufe 0 bedeutet keine gemeldete Drosselung, Stufe 1 leichte Drosselung. Die Werte sind keine Temperatur in Grad. Aufladen, Bildschirmhelligkeit, vorherige Kameratests, Rechenarbeit, Dateitransfer und Abkühlzeit waren nicht unabhängig kontrolliert. **Der zusätzliche Stromverbrauch und der Wärmeanteil der Übersicht sind unbekannt.**

Die Mess-App brach bei Wärme ab. Zoom Dev stellt ab Stufe 1 die zusätzlichen Vorschauaufträge für den Rest der Testsitzung ein. Dasselbe ist bei fehlendem Bildnachschub vorgesehen. Der Code prüft ungefähr alle 100 ms, toleriert anfangs zwei Sekunden und später etwa 500 ms ohne neue Ecke. Ein Start im warmen Zustand wurde beobachtet. Ein lückenloser Übergang beim Erwärmen mitten in einer Aufnahme und das Abschalten bei einem künstlich blockierten Bildstrom wurden nicht verifiziert.

### Weitere Fehler und ihre Behebung

Beim ersten Start aus den Einstellungen meldete der Test die Wärmeüberwachung doppelt an. Ein einmaliger Start nach Verfügbarkeit beider Bildflächen behob den Fehler. Hinweise mit unleserlichem Kontrast erhielten helle Schrift. Nach dem Wechsel in die Testansicht und zurück meldete die normale Kamera wieder eine Bindung ohne Kamerafehler. Bei einer fehlerhaften Sitzung ist die Rückkehr zur normalen Kamera der vorgesehene Ausweg.

### Kosten und Grenzen der Planung

Für den Versuch wurde keine zusätzliche kostenpflichtige Komponente benötigt. Die ursprüngliche Schätzung von zwei bis vier Stunden für die Machbarkeit und ein bis drei Arbeitstagen für den Fotoeinbau ging von einer einfachen Vorschau aus. Sie ist für den eigenen Kameraweg mit Stabilisierung, Wärmebehandlung und vollständiger Funktionsprüfung keine belastbare Planung. Arbeitszeit und Energiebedarf wurden nicht separat erfasst.

## 11. Nächste Versuche und Entscheidungskriterien

**Vorschlag für eine neue Untersuchung.** Keine weitere mehrtägige Nutzung des separaten Testbildschirms einplanen. Den Auslöser bei betriebsbereiter Kamera unabhängig von Fokus- und Belichtungsstatus annehmen. Die Automatik arbeitet weiter. Fehlende Bestätigungen, verpasste Tipps und tatsächliche Aufnahmefehler werden mitgezählt. Eine laufende Speicherung und echte Kamerafehler müssen weiterhin sicher behandelt werden. Die Sperre ist im vorliegenden Build noch aktiv.

### Schritt 1 · Wirkung der Übersicht isolieren

Auf demselben Gerät D und L mit identischen Camera2-Fotoaufträgen vergleichen. A als zusätzliche Referenz für die normale App einbeziehen. Kurze Blöcke in wechselnder Reihenfolge aufnehmen, etwa D–L–L–D und L–D–D–L. Mit festem Stativ und konstantem Licht beginnen. Dann nacheinander den Hintergrund heller machen, zwischen nah und fern wechseln, ein bewegtes Motiv verfolgen und aus der Hand schwenken.

Je Kameraweg und Szene zunächst zehn Versuche anstreben. Die Zahl ist ein Vorschlag für die Fehlersuche. Für seltene Ausfälle sind wesentlich mehr Wiederholungen nötig. Alle Tipps protokollieren, auch wenn keine Datei entsteht. Gleiche Motivausschnitte ohne Variantenbeschriftung beurteilen. Auflösung, HDR-Ebene, Detail, Rauschen, Helligkeit und sichtbare Fehlfokussierung getrennt auswerten. Vorher festlegen, welche Abweichung die Wiederholungen der Kontrolle selbst haben.

### Schritt 2 · Flüssigkeit messen

| Vorschaufolge | Rechnerisch bei 30 Bildern/s insgesamt | Stand |
|---|---|---|
| 3 groß, 1 klein | 22,5 und 7,5 Bilder/s | Als einzige Aufteilung gemessen |
| 2 groß, 1 klein | 20 und 10 Bilder/s | Offen |
| 1 groß, 1 klein | 15 und 15 Bilder/s | Offen |
| 30 groß und 15 klein | Mindestens 45 echte Aktualisierungen/s bei getrennter Zuteilung | Fähigkeit der Sitzung mit HDR ungeklärt |

Neben dem Mittelwert die längste Lücke und das 95. Perzentil der Bildabstände beider Ansichten messen. Licht und Schwenk wiederholen. Um Auslösezeit sauber zu trennen, Tipp, Auftragsübergabe, Sensorzeit und Dateiabschluss erfassen. Zeitbasen vorher abgleichen oder einen sichtbaren Zeitgeber mitfotografieren.

### Schritt 3 · Dynamischen Rahmen getrennt testen

Zuerst bei ruhender Kamera die Kanten beider Ansichten abgleichen. Dann bei gleichmäßigem Schwenk mit Zeitstempeln bestimmen, wo der enge Ausschnitt im weiteren Bild liegt. Bewegungsdaten können die Lage zwischen zwei Bildern schätzen. Ein bewegtes Motiv erhält dadurch keine neuen Bildinformationen. Gegenprobe mit festem Hintergrund und bewegtem Vordergrund. Den Versatz des Rahmens zur tatsächlichen Ansicht am Bildrand messen. Keine künstliche Bewegung ohne nachgewiesenen Versatz.

### Schritt 4 · Wärme und Freigabe

Kalte Starts mit identischer Helligkeit, gleicher Umgebung, gleichem Ladezustand und ohne Ladekabel vergleichen. Getrennte Läufe mit A, D und L, Abkühlpausen sowie Beobachtung nach dem Schließen vorsehen. Bei Wärme die Zusatzlast stoppen. Prüfen, ob ein begonnenes Foto erhalten bleibt. Erst bei verlässlichem Auslösen, brauchbarer Bewegung und unveränderter Fotoqualität den normalen Fotomodus erproben. Video bleibt eine eigene Untersuchung.

## 12. Reproduktion auf einem Testgerät

Die Kommandos gelten für die isolierte Testfassung. Sie starten echte Kameraaufnahmen. Nur am freigegebenen Gerät, mit unkritischem Motiv, geschlossenen anderen Kamera-Apps und ausreichend freiem Speicher ausführen. Im Projekt für das Pixel die reservierte `agent-adb`-Sitzung und für Android-Builds den Build-PC verwenden. Keine Alltags-App löschen oder zurücksetzen.

### Testfassung bauen

Für reproduzierbare Ergebnisse den [Messstand 55316c4fb](https://github.com/falkloewert/camera-app/tree/55316c4fb2ad1f6377d4954bbf72d0d1cd2a4d33) separat auschecken. Der Projektbefehl baut den Branchkopf. Den ausgegebenen Commit vor dem Vergleich prüfen.

```sh
./scripts/pc-check.sh chore/380-zoom-probe \
  :core-camera:assembleDebugAndroidTest \
  :core-camera:testDebugUnitTest :core-camera:lintDebug
```

Die Android-Test-APK aus `core-camera/build/outputs/apk/androidTest/debug/` installieren. Das Testpaket hat eine eigene ID. Richtige Geräteauswahl, Kameraerlaubnis und Android-Wärmestufe 0 prüfen. Die folgenden Beispiele setzen genau ein ausgewähltes Gerät voraus.

```sh
pkg=de.falkloewert.cameraapp.core.camera.zoomprobe380.test
runner="$pkg/androidx.test.runner.AndroidJUnitRunner"
base=de.falkloewert.cameraapp.core.camera

adb shell am instrument -w -e class "$base.ZoomProbeTest" \
  -e zoomProbe yes -e order ABCCBABACBCA "$runner"
adb logcat -d -s Zoom380:I
```

Für S1 und S2 die Reihenfolgen aus Abschnitt 6 einsetzen. Für den direkten Kontrollweg D `single-hdr` statt `burst-hdr` wählen. Reihe F bestand aus folgendem Lauf und anschließend `ZoomProbeTest` mit `-e order AAA`.

```sh
adb shell am instrument -w -e class "$base.DirectZoomProbeTest" \
  -e liveProbe yes -e cases burst-hdr -e shots 3 -e ms 6200 "$runner"
adb logcat -d -s Direct380:I
```

Für P1 und P2 ohne Fotos `-e shots 0 -e ms 1600` verwenden. Testfälle sind `tele-hdr`, `main-hdr`, `tele-none` und `burst-hdr`. Bei mehreren Tele-Einträgen mit `-e teleId` die tatsächlich aktive Kennung des Geräts angeben. Vor einer Übertragung auf andere Geräte 30×, Bildgrößen, HDR und Objektivwahl prüfen. Ein übersprungener Test ist kein Nachweis.

### Ergebnisse sichern und kontrollieren

Die isolierte App schreibt in private Unterverzeichnisse von `cache/probe-*` und `cache/live-*`. Nur das zum Lauf gehörende Verzeichnis lokal auswerten. CameraX liefert JPG/PNG-Paare und Logausgaben, Camera2 zusätzlich `result.txt` und Vorschaupaare von Anfang und Ende. Private Bilder nach der Auswertung entfernen. Die Installationsdatei aus einem normalen Dev-Build kann eine bestehende Dev-App ersetzen. Die separate App „Zoom Dev“ entsteht auf dem Dev-Branch ausschließlich mit `-PzoomTrial`.

## 13. Datenanhang und Auswertung

[Aufnahmen als CSV](zoom-uebersicht-aufnahmen.csv) und [Vorschau als CSV](zoom-uebersicht-vorschau.csv) verwenden Kommas als Feldtrenner und Punkte als Dezimalzeichen. Leere Felder bedeuten „nicht erhoben, nicht anwendbar oder nicht verlässlich erhalten“. Null ist ein Messwert. Die Dateien enthalten ausgewählte Protokollfelder und lokal ermittelte Bildkennzahlen. Sie enthalten keine Bilder, persönlichen Pfade oder Geräte-Seriennummern.

| Reihe | Zahl | Verwendung |
|---|---:|---|
| V0 / V1 | 1 + 2 | Ungültiger Startwert und erstes unvollständiges Paar |
| E | 12 | 8 für Helligkeit, 4 nach Motivwechsel ausgeschlossen |
| S1 / S2 | 12 + 8 | Schrift und waagerechte Kante |
| H | 7 | Abbruch bei Wärme, Bewegung |
| M | 6 | Wenig Licht und Motivwechsel zwischen L und A |
| F | 6 | Festes Motiv mit zwei senkrechten Kanten |
| Gesamt | 54 | Davon 8 + 20 + 6 für drei verschiedene Motivvergleiche |

### Spalten und Bezugsgrößen

- `series`, `variant` und `idx` bilden den Schlüssel. Der Index beginnt je Lauf bei 0. Die Zeilenfolge bewahrt die zeitliche Reihenfolge. A, B, C stehen für CameraX aus Abschnitt 5. D bezeichnet Camera2 ohne Ecke, L den Wechsel 3 zu 1. `analysis` benennt den Auswertungszweck oder Ausschlussgrund.
- `main_updates` und `thumb_updates` der Aufnahmetabelle zählen die Vorbereitung von rund 1,2 s. Die Vorschautabelle misst eigene Zeitfenster mit `duration_ms`, `main_updates`, `corner_updates` und `max_gap_ms`. `physical_id` ist der gewünschte zusätzliche Ausgang, `active_id` die gemeldete aktive physische Kamera der Hauptansicht. Die `crop`-Maße gelten für den Zusatzausgang. Bei H fehlt die abgebrochene zweite Vorschauzeile.
- `switch_ms`, `start_ms`, `save_ms`, `return_ms` und `received_ms` sind jeweils Zeiten ab Auslösen. Sie werden nicht addiert. `thermal` gibt die Wärmestufe am jeweiligen Messpunkt an.
- `metadata` gilt für `zoom`, `af`, `ae`, `iso` und `exposure_ns`. Bei `preview` zählt die letzte Vorschau vor dem Fotoauftrag, bei `still` die Rückmeldung zum Foto selbst. `exif_ms` und `exif_iso` stammen aus der Datei. Die Einheiten Nanosekunden und Millisekunden unterscheiden sich um den Faktor eine Million.
- `gray` ist der mittlere Grauwert. `edge1_px` bezeichnet je nach Motiv die Pilotkante, die waagerechte oder die linke Kante. `edge2_px` ist die rechte Kante in F. Nur innerhalb derselben Szene und Messmethode vergleichen. Bei F ergibt die rechte Kontrollkante aus den gerundeten Einzelwerten 20,41 px. Die ursprüngliche Tabelle rundete den Zwischenwert 20,415 auf 20,42 px.

## 14. Quellen und Übergabe

### Wo liegen Code und Messverfahren?

| Fester Stand | Inhalt und Geltung |
|---|---|
| [Projektbasis 7a07d7b26](https://github.com/falkloewert/camera-app/tree/7a07d7b2676b521e5f68c3e7d6d191425e5577db) | Ausgangspunkt der Dev-Abzweigung. |
| [CameraX mit HDR-Konfiguration](https://github.com/falkloewert/camera-app/tree/56325be842bfdbaf46fcf60250ed1e6e4a81857b) und [ohne HDR](https://github.com/falkloewert/camera-app/tree/10a1d81f56c916e639c702e1b32b83b3da74da2f) | `feat/zoom-uebersicht`. Enthält Messcode. Nicht übernehmen. |
| [Umschaltversuch](https://github.com/falkloewert/camera-app/blob/55316c4fb2ad1f6377d4954bbf72d0d1cd2a4d33/docs/zoom-probe-380.md) und [direkter Versuch](https://github.com/falkloewert/camera-app/blob/55316c4fb2ad1f6377d4954bbf72d0d1cd2a4d33/docs/zoom-live-380.md) | `chore/380-zoom-probe`. [Gerätetests im Quellcode](https://github.com/falkloewert/camera-app/tree/55316c4fb2ad1f6377d4954bbf72d0d1cd2a4d33/core-camera/src/androidTest/java/de/falkloewert/cameraapp/core/camera). Isoliert lassen. |
| [Zoom Dev, letzter geprüfter Stand](https://github.com/falkloewert/camera-app/tree/eb06076e03cd29557e5e10c6f6c52cf224a1b90b/app-v2/src/debug/java/de/falkloewert/cameraapp/v2) | `feat/380-dev`. Separates Paket `de.falkloewert.cameraapp.v2.debug.zoom`. Letzte Installation mit identischer Prüfsumme bestätigt. Keine Freigabe für die normale App. |

### Nachrechnen

Die [Auswertung im Messbranch](https://github.com/falkloewert/camera-app/blob/55316c4fb2ad1f6377d4954bbf72d0d1cd2a4d33/scripts/zoom-probe.py) benötigt Python, NumPy und Pillow. Für die passenden CameraX-Bildpaare aus S1 und S2 gilt folgender Aufruf. Bei anderen Motiven die Koordinaten neu wählen.

```sh
python3 scripts/zoom-probe.py VERZEICHNIS --horizontal 240 2400 2800 3400
```

Für F wurde der Bildversatz mit `shift` gegen das erste A-Foto bei 360 × 480 Pixeln geschätzt. Die Routine korreliert Kanten im zentralen Bereich und berücksichtigt nur Verschiebungen. Nach Umrechnung auf das ausgerichtete Original wurde das Rechteck (240, 360) bis (1750, 1560) pro Foto verschoben. `edge_width` misst den Abfall von 90 auf 10 %. Die rechte Kante wurde gespiegelt. Für den Bildwinkelvergleich wurde dasselbe Verfahren `shift` auf das ganze Übersichtsbild und auf dessen mittlere 40 % je Achse angewendet. Das sind ergänzende Auswertungsschritte außerhalb des Standardaufrufs. Die HDR-Prüfung suchte Metadaten und dekodierte das zweite JPEG. Eine Prüfung der vollständigen HDR-Darstellung steht aus.

[Androids Kamerastatus](https://developer.android.com/reference/android/hardware/camera2/CameraMetadata#CONTROL_AF_STATE_PASSIVE_UNFOCUSED) unterscheidet beim Autofokus unter anderem 1 für laufende passive Suche, 2 für passiv gefunden, 4 für erfolgreich verriegelt und 6 für passiv nicht gefunden. Bei der [Belichtungsmessung](https://developer.android.com/reference/android/hardware/camera2/CaptureResult#CONTROL_AE_STATE) stehen 1 für Suche und 2 für eingeregelt.

### Nachweisgrenze

Im Messprojekt bestanden 296 JVM-Tests. Lint meldete 0 Fehler und 10 Warnungen. Am letzten Dev-Stand bestanden 1089 JVM-Tests, darunter 398 in der App, und die Rust-Prüfung. Lint meldete 0 Fehler und 13 Warnungen. Der allgemeine Emulator-Rundgang bestand vor den letzten Anpassungen an Hinweisen, Belichtung und Zoomtoleranz. Keine dieser Prüfungen garantiert Fotoqualität. Die CSV-Dateien erlauben, Kennzahlen nachzurechnen. Die privaten Originalbilder stehen für eine unabhängige Neuauswertung nicht zur Verfügung.

**Übergabe.** Zuerst Abschnitt 11 mit identischem Fotoweg und frei bedienbarem Auslöser prüfen. Keine Standbildlösung, kein Verzicht auf Ultra HDR, kein Rückgriff auf den alten Messbranch als Produktcode. Weder die neue Aufteilung noch eine dynamische Stabilisierung oder eine Aufhebung der Sperre sind durch diesen Bericht umgesetzt.

## 15. Gezielte Folgeversuche am 31. Dezember 2026

Fortsetzung von Abschnitt 11 auf demselben Pixel 9 Pro (Android 17 / API 37), ohne neue Alltags-Test-App. Die Geräteläufe gingen über die reservierte `agent-adb`-Sitzung. Isolierte Test-APK (`de.falkloewert.cameraapp.core.camera.zoomprobe380.test`) und getrennt „Zoom Dev“ (`de.falkloewert.cameraapp.v2.debug.zoom`) wurden weiter benutzt. Neue Versuchszweige: [chore/380-zoom-followup](https://github.com/falkloewert/camera-app/tree/chore/380-zoom-followup) (Stand `b817d0650`) und [feat/380-dev-unlocked](https://github.com/falkloewert/camera-app/tree/feat/380-dev-unlocked) (Stand `672be4516`). Kein Produktcode; nichts davon ist in die normale App übernommen.

### Auslösesperre und Tippzählung

In `feat/380-dev-unlocked` nimmt der Auslöser Tipps an, sobald die Kamerasitzung betriebsbereit ist. Fokusstatus, Belichtungsstatus und eine alte Zoombestätigung sperren ihn nicht mehr. Während einer laufenden Aufnahme oder Speicherung bleibt der Knopf anklickbar und zählt den Tipp als `dropped`; nur ein laufender Speichervorgang und echte Kamerafehler verhindern eine Aufnahme.

Am Pixel mit der neuen Test-App bei Wärmestufe 1 (Übersicht deshalb aus), ohne Neustart zwischen den Schritten:

| Messung | Ergebnis |
|---|---|
| Tipps gesamt | 9 |
| Gespeichert | 5 |
| Als beschäftigt verworfen (`drops`) | 4 (3 während des Speicherns, 1 zwischen Aufnahmeende und Speichermeldung) |
| Fehler (`errors`) | 0 |
| Annahme mit `ready=false` | 5 von 5, darunter nach Fokus-Tipp (AF `1` Suche) und unmittelbar nach Zoomwechsel |
| Startsignal | 128–233 ms |
| Speichern bis zur Meldecallback | 364–492 ms |
| Dateien | 5, je 2,25–4,38 MB im Album „Zoom Dev“ |

Ein vorheriger Lauf mit dem älteren Testbuild zeigte dasselbe Annahmeverhalten; dort wurden 4 Tipps während der Speicherung von der deaktivierten Schaltfläche verschluckt und nicht gezählt. Beide Läufe belegen: Die alte Fokus-/Belichtungs-/Zoom-Sperre ist raus, und verpasste Tipps werden jetzt protokolliert. Die Übersicht selbst war im neuen Lauf wegen Wärmestufe 1 aus; ihr Verhalten bei Stufe 0 war bereits in Abschnitt 9/10 beschrieben.

### Fotoqualität A/D/L

Je zehn Fotos in einem Lauf: A über den normalen CameraX-Fotoweg der Test-APK, D und L über dieselben Camera2-Fotoaufträge (`TEMPLATE_STILL_CAPTURE`, 30×, volle Größe, `JPEG_R`, sonst gleiche Kontrolle). D/L wechselten in kurzen Blöcken in der Folge `DLLDLDDLDLLDLDDLDLLD`. Das Gerät stand auf einem wechselnd beschrifteten Bildschirm; der Bildinhalt änderte sich zwischen den Aufnahmen. Deshalb eignet sich dieser Lauf für technische Kennwerte und inhaltsgleiche Paare, aber nicht für einen Schärfevergleich über alle Bilder.

| Messwert, Median | A · CameraX | D · Camera2 ohne Ecke | L · Camera2 mit Ecke (3:1) |
|---|---:|---:|---:|
| Aufnahmen | 10 | 10 | 10 |
| Auflösung | 4080 × 3072 | 4080 × 3072 | 4080 × 3072 |
| Ultra-HDR-Zusatzebene | 1020 × 768, alle lesbar | 1020 × 768, alle lesbar | 1020 × 768, alle lesbar |
| Mittlerer Grauwert (0–255) | 204,1 | 204,5 | 204,5 |
| Dateigröße | 3,93 MB | 3,87 MB | 3,88 MB |
| Startsignal | 134 ms (124–174) | 124 ms (114–253) | 206 ms (111–255) |
| Speichern / Daten im Speicher | 434 ms (414–508) | 362 ms (339–485) | 450 ms (324–490) |
| AF-Meldung | 2 (Vorschau) | 1 bei einem, sonst 2 | 2 bei allen |
| AE-Meldung | 2 (Vorschau) | 1 bei allen | 1 bei allen |
| Wärmestufe | 0 | 0 | 0 |

A und D/L benutzen verschiedene Endpunkte: Bei A endet die Zeit mit der Speichermeldung, bei D/L mit den Bilddaten im Speicher. Start- und Speicherzeiten sind daher nicht direkt gegeneinander zu addieren. Auffällig ist nur der spätere Start von L gegenüber D (Median +82 ms), ähnlich dem früheren Unterschied in F. Die AE-Meldung `1` im Camera2-Fotoergebnis sagt hier nicht allein „zu dunkel“; Helligkeit, Belichtungszeit und HDR-Ebene waren vergleichbar. D und L bestätigten 30× und das Teleobjektiv mit 17,906 mm; die physikalisch aktive Kennung war 4.

Für Schärfe wurden nur inhaltsgleiche Paare nach Kantenkorrelation verglichen (Paarnamen = Dateinummern). Bei D/L: `3D/4L` (Korrelation 0,923; Laplacian 5,3 gegen 5,7 → Faktor 1,07; Gradient 1,12 gegen 1,13 → 1,01), `16D/18L` (6,0 gegen 6,7 → 1,10; 1,12 gegen 1,13 → 1,01), `16D/17L` (5,0 gegen 5,9 → 1,17; 1,12 gegen 1,13 → 1,00). Auf passenden Ausschnitten mit A lag der Gradient ebenfalls bei 1,11–1,13; die Laplacian-Werte streuten je nach Ausschnitt. **Ergebnis:** Auflösung, Ultra HDR und Helligkeit blieben erhalten, L zeigt in den geprüften Paaren keinen Schärfenachteil gegenüber D oder A. Wegen nur drei D/L-Paaren, wechselndem Bildinhalt und fehlendem festen Stativmotiv ist das kein Gleichwertigkeitsbeweis.

### Flüssigere Bildraten-Aufteilung

Im selben Messaufbau mit HDR-Fotoausgang (`JPEG_R`), Vorschau 1600 × 1200 und Ecke 640 × 480. Ohne manuelle Belichtung wählte die Automatik bei dunklem Motiv 66 ms und begrenzte die Rate auf etwa 15 Bilder/s. Für die Aufteilungsmessung deshalb feste Belichtung 8 ms, ISO 397, damit die Sensorrate nicht von der Belichtungszeit begrenzt wird. Messfenster je 4,001–4,002 s, keine Aufnahmefehler, Wärmestufe 0.

| Folge | Groß / Ecke (Aktualisierungen/s) | Längste Lücke ms (groß / klein) | 95. Perzentil ms (groß / klein) |
|---|---:|---:|---:|
| 3 groß, 1 klein | 22,25 / 7,50 | 115 / 218 | 68 / 152 |
| 2 groß, 1 klein | 20,00 / 10,00 | 82 / 118 | 67 / 117 |
| 1 groß, 1 klein | 15,00 / 15,00 | 84 / 68 | 68 / 67 |
| Beide Ausgänge je Bild (gleicher Ausschnitt) | 30,00 / 30,00 | 35 / 35 | 34 / 34 |

Die Aufteilungen treffen die rechnerischen Anteile bei 30 Bildern/s insgesamt. Die Ecke wird von 7,5 auf 10 bzw. 15 Bilder/s flüssiger, der große Sucher fällt dafür auf 20 bzw. 15 Bilder/s. Die Längste Lücke der Ecke sinkt von 218 über 118 auf 68 ms. „Beide Ausgänge je Bild“ liefert zwar 60 Bildflächen-Aktualisierungen/s, aber denselben Ausschnitt und ist keine Übersicht mit zwei Bildwinkeln.

Mit `CONTROL_AE_TARGET_FPS_RANGE = 60–60` blieben `3:1` bei 22,50/7,50 und die gleichzeitige Ausgabe bei 30/30 Aktualisierungen/s; keine Fehler, aber auch keine Erhöhung. **>30 fps mit HDR-Ausgang ist in dieser Sitzungskonfiguration nicht erreichbar**; die Sitzung bleibt bei 30 Gesamtupdates/s. Andere Auflösungen oder ein Betrieb ohne HDR wurden nicht geprüft, kommen für die geforderte Ultra-HDR-Fotofunktion aber nur als eigene Variante infrage.

### Dynamischer Rahmen

Bei ruhender Kamera wurden sechs Paare aus 30×-Sucher und 12×-Ecke mit Zeitstempeln aufgenommen und die mittleren 40 % je Achse der Ecke mit dem Sucher verglichen. Nach dem Einregeln von Belichtung und Fokus (Paar 5) lag die Kantenkorrelation nach Verschiebungsausgleich bei 0,80; mit dem ganzen Eckenbild bei etwa 0. Die früheren Paare 3 und 4 lagen wegen der noch laufenden Einregelung bei 0,44 und 0,62. Die geometrische Erwartung „30×-Ausschnitt entspricht ungefähr den mittleren 40 % der 12×-Ansicht“ wird damit im Ruhezustand erneut gestützt. **Ein dynamischer Rahmen wurde nicht geprüft:** Ein gleichmäßiger Schwenk war in diesem Lauf nicht fernsteuerbar, und eine künstliche Bewegung ohne nachgewiesenen Versatz wurde bewusst nicht simuliert. Schwenk mit Zeitstempeln, Gegenprobe mit festem Hintergrund und bewegtem Vordergrund sowie der Rahmenversatz zur tatsächlichen Ansicht bleiben offen und brauchen einen manuellen oder motorisierten Schwenk.

### Wärme (#382) und begonnenes Foto

Je ein 60-Sekunden-Lauf mit normaler Bildschirmhelligkeit (automatische Helligkeit wiederhergestellt), gleicher Umgebung, ohne Ladekabel, Wärmestufe 0 zu Beginn und am Ende. A war der CameraX-Fotoweg mit Vorschau bei 30×, D der Camera2-Hauptausgang ohne Ecke, L der Camera2-Weg mit 3:1-Aufteilung. Die Läufe waren nacheinander, der Akkustand war daher nicht exakt gleich (34→33, 33, 32 %).

| Messwert | A · CameraX | D · Camera2 | L · Camera2 3:1 |
|---|---:|---:|---:|
| Akkutemperatur Beginn → Ende | 37,1 → 37,0 °C | 37,2 → 36,8 °C | 37,0 → 36,8 °C |
| Thermal-Headroom Beginn → Ende | 0,709 → 0,738 | 0,712 → 0,730 | 0,709 → 0,729 |
| Thermal-Headroom Maximum | 0,741 | 0,730 | 0,731 |
| Wärmestufe an allen Messpunkten | 0 | 0 | 0 |
| Vorschau-Aktualisierungen/s | 16,3 | 16,3 (nur groß) | 12,6 groß + 4,2 Ecke = 16,8 |
| Akkustrom (Stichproben) | nicht erhoben | im Mittel −1,00 A | im Mittel −1,00 A |

Die Vorschau lief in diesen Läufen belichtungsbedingt mit etwa 15–17 Aktualisierungen/s, nicht mit 30. D und L erzeugten in 60 s praktisch die gleiche Gesamtzahl an Bildflächen-Aktualisierungen und ähnlichen Strom; ein klarer Mehrverbrauch der Ecke war nicht messbar. Die Headroom-Zunahme war bei A etwas höher als bei D und L; das ist bei kurzen Läufen, wechselndem Motiv und nicht exakt gleichem Akkustand aber keine belastbare Zuordnung. Wärmestufe 1 wurde in keinem der drei Läufe erreicht, die automatische Abschaltung der Zusatzlast wurde also nicht ausgelöst. Frühere Beobachtungen zu Stufe 1 und zum Start bei Wärme gelten weiter.

**Begonnenes Foto beim Stoppen der Zusatzlast.** Lauf L, Foto nach 3 s; unmittelbar in `onCaptureStarted` wurde die wiederkehrende Anfrage auf den Hauptausgang allein umgestellt, also die Eckenanfragen gestoppt. Das Foto kam vollständig an: 4080 × 3072 Pixel, lesbare HDR-Zusatzebene 1020 × 768, 3,45 MB, mittlerer Grauwert 54,7. Der Test meldete `saved=yes`, `overviewStopped=true`, keine Fehler. Der Mechanismus schützt ein laufendes Foto also auch bei diesem simulierten Wärmestopp; ein echter Stufenwechsel mitten in der Aufnahme am Pixel wurde in diesem Lauf nicht beobachtet.

### Spuren und offene Punkte

Die isolierten Tests stehen in `core-camera/src/androidTest/.../ZoomFollowupTest.kt` (`quality`, `splits`, `align`, `heat`) und `ZoomProbeTest#heatPreview`; die lokale Auswertung in `scripts/zoom-followup.py`. Builds auf dem PC: `core-camera` 296 JVM-Tests bestanden, Lint 0 Fehler / 10 Warnungen; `feat/380-dev-unlocked` `:app-v2:testDebugUnitTest` 398 Tests bestanden, Lint 0 Fehler / 15 Warnungen. Alle Test-APKs und Test-Caches am Pixel wurden nach der Auswertung entfernt, die Bildschirmhelligkeit wieder auf die normalen Einstellungen zurückgesetzt.

**Offen:** ein sauberer A/D/L-Schärfevergleich auf festem Stativmotiv mit konstantem Licht; Bedingungen mit hellem Hintergrund, nah/fern, bewegtem Motiv und Freihandschwenk; die Frage, ob sich die 30-Bilder/s-Grenze der HDR-Sitzung durch eine andere Ausgangskonfiguration anheben lässt; der dynamische Rahmen mit echtem Schwenk samt Gegenprobe; längere Wärmeläufe bis zur Stufe 1 mit echtem Stopp während einer Aufnahme und eine Einordnung im Rahmen der allgemeinen Hitzeschutz-Tabelle (#382). Für die normale App ist weiterhin nichts freigegeben.

**Nächste Schritte in Reihenfolge.** (1) Festen Aufbau mit Stativ und unverändertem Motiv herstellen und A/D/L je zehnmal aufnehmen; Schärfe, Rauschen, Helligkeit und Ultra HDR sauber vergleichen, ohne wechselnden Bildinhalt. (2) Im bestehenden Zoom-Dev-Versuch (`feat/380-dev-unlocked`) den entsperrten Auslöser mit der 2:1-Aufteilung (20/10 Bilder/s) zusammen erproben, zuerst bei normalem Licht, dann bei Bewegung und wenig Licht. (3) Einen echten Schwenk mit festem Hintergrund und bewegtem Vordergrund mit Zeitstempeln aufnehmen und den Rahmenversatz messen; erst danach einen dynamischen Rahmen bauen. (4) Einen längeren Wärmelauf bis Stufe 1 und einen echten Thermalstopp während einer laufenden Aufnahme prüfen; danach die Werte in die Hitzeschutz-Tabelle für #382 übernehmen. (5) Erst nach diesen Punkten über den Einbau in den normalen Fotomodus entscheiden; die Versuchszweige bleiben bis dahin getrennt.
