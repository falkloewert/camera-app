# Datenmodell
Wächter: `app-v2/src/main/java/de/falkloewert/cameraapp/v2/ControlMap.kt` `feature-filmchen/src/main/java/de/falkloewert/cameraapp/feature/filmchen/FilmchenController.kt` `core-media/src/main/java/de/falkloewert/cameraapp/core/media/filmchen/Filmchen.kt` `app-v2/src/main/java/de/falkloewert/cameraapp/v2/SettingsStore.kt` `core-camera/src/main/java/de/falkloewert/cameraapp/core/camera/CameraUiState.kt`

## Begriffe
- **Modus**: Eintrag der Moduswahl (Foto, Dual-Foto, Video, Dual-Video, Zeitlupe, Zeitraffer). Nicht: Szene, Profil.
- **Welt**: Foto oder Video, der Foto/Video-Schalter wählt sie, jeder Modus gehört genau einer.
- **Dual**: zwei Kameras gleichzeitig, eine füllt das Bild, die andere sitzt in der Blase. Nicht: Selfie-Modus, PiP.
- **Blase**: das kleine Bild der zweiten Kamera im Dual-Modus, sitzt in einer der vier Ecken.
- **Look** (der Blase): Form der Ecken plus Rand an/aus, fest vorgegeben. Nicht: Preset, Stil, Thema.
- **Bedienelement**: ein Knopf oder Regler der Kamera-Seite (z. B. Zoom, Timer, Taschenlampe), je an genau einem Ort.
- **Einstellungs-Blatt**: das Blatt mit den dauerhaften Wünschen (Timer, Seitenverhältnis, Licht, Video-Auflösung) und der Taschenlampe.
- **Filmchen**: gesammelte Clips über Tage, mit Reihenfolge und (ab #89) Schnitten; das Projekt. Nicht: Projekt, Film (der Film ist erst das Export-Ergebnis).
- **Aufnahme-Ziel**: wohin das nächste Video geht, normal oder in ein Filmchen (`FilmchenTarget`). Kein Modus.
- **Clip**: eine Videoaufnahme; im Filmchen ein Eintrag mit MediaStore-URI.
- **Wunsch**: gespeicherte Einstellung, gilt nur dort, wo Kamera und Modus sie können. Nicht: Zustand der Kamera.

## Regeln
- Welche Bedienelemente ein Modus zeigen darf, steht nur in `ControlMap.entries` (ControlMap.kt:62), die Seite zeigt höchstens das (ScreenState.kt:219, Test: ControlMapTest::theMapMatchesWhatTheCameraSessionsCanDo). Die Tabelle in docs/DESIGN-SYSTEM.md wird daraus kopiert (Test: ControlMapTest::designSystemCarriesTheSameTable).
- Ein Bedienelement hat genau einen Ort (`Control.place`, ControlMap.kt:34), kein Element in zwei Orten.
- Der Dual-Modus ist kein eigener Zustand: abgeleitet aus Aufnahmeart plus `dual` (`ScreenMode.of`, ControlMap.kt:19 und ScreenState.kt:217), gespeichert ist nur `CameraUiState.dual` (CameraUiState.kt:108).
- Die Blasen-Ecke lebt nur in `CameraUiState.bubbleCorner` (CameraUiState.kt:110), bleibt nach Dual-Ende erhalten und wird nicht auf Platte gespeichert. Die Seite zeigt sie nur im Dual-Modus (ScreenState.kt:229).
- Die Blasen-Größe (`BubbleSize`: klein, mittel, groß; DualLayout.kt) lebt genauso nur in `CameraUiState.bubbleSize` (CameraUiState.kt:112): nach Dual-Ende erhalten, nicht auf Platte. Pinch auf der Blase stuft sie um, ohne Neustart der Kamera, auch beim Filmen (Test: DualCameraTest::theBubbleResizesLiveAlsoWhileRecordingAndKeepsItsSizeAfterDual).
- Der Look der Blase (`BubbleStyle`: Eckenrundung plus Rand an/aus, 5 feste Looks; DualLayout.kt) lebt genauso nur in `CameraUiState.bubbleStyle` (CameraUiState.kt:114): nach Dual-Ende erhalten, nicht auf Platte, live auch beim Filmen (Test: DualCameraTest::theBubbleChangesItsLookLiveAlsoWhileRecordingAndKeepsItAfterDual). Ob die Blase ausgewählt ist (Griff und Pfeile sichtbar), ist kein Kamera-Zustand, nur `BubbleSelection` (DualBubble.kt) in CameraScreen.kt; war sie beim Aufsetzen des Fingers ausgewählt, fokussiert ein Tipp auf den Sucher nicht, er hebt nur die Auswahl auf.
- Dauerhaft gespeichert sind nur Seitenverhältnis, Licht, Video-Auflösung und Timer (`StoredSettings`, SettingsStore.kt:16, Test: SettingsSheetTest::storeEncodingRoundTripsAndToleratesUnknownValues). Neue Wünsche gehören in `CaptureSettings` (CameraUiState.kt:128) und `encode`/`decode`.
- Die Taschenlampe ist absichtlich nicht dauerhaft: nur `CameraUiState.torch` (CameraUiState.kt:133), Test: SettingsSheetTest::changesAreSavedButNotTheTorch. Während der Aufnahme darf nur sie geändert werden (ScreenState.kt:291).
- Pausieren kann nur eine laufende Video-Aufnahme (normal und Dual), nicht Zeitlupe oder Zeitraffer: Zustand nur `CameraUiState.isPaused` (bleibt beim Linsenwechsel), die Aktion lehnt der Reducer sonst ab (Test: CameraStateReducerTest::onlyARunningVideoRecordingPausesAndResumes). Die Aufnahme-Uhr zählt nur aufgenommene Zeit: `LocalState.recordingPausedAt` hält sie an, beim Fortsetzen rückt `recordingStartedAt` um die Pause vor (Test: CameraViewModelTest::pauseTakesTheThumbnailPlaceAndTheTimerCountsRecordedTimeOnly).
- Der Timer gilt nur für Fotos und liegt nur im lokalen Seitenzustand, nicht in der Kamera (CameraViewModel.kt:56, gespeichert über `StoredSettings.timerSeconds`).
- Ein Filmchen ist ein JSON-Manifest `<filesDir>/filmchen/<Ordner>.json`, der Ordner ist zugleich seine Kennung und der MediaStore-Unterordner `Movies/<Album>/Filmchen/<Ordner>/` (FilmchenStore.kt, FilmchenNaming.kt). Zugehörigkeit eines Clips nur über das Manifest; der Ordner wird beim Start und nach jedem Clip abgeglichen (FilmchenReconciler.kt, Test: FilmchenReconcilerTest, FilmchenControllerTest::clipsOfARecordingTheAppDidNotAddArePickedUpAtStart).
- Das Aufnahme-Ziel lebt nur in `FilmchenTarget` (`target.json`), übersteht den Neustart (Test: FilmchenControllerTest::theTargetSurvivesARestart). Die Kamera kennt nur den Unterordner `CameraUiState.videoFolder` und wendet ihn nur auf `CaptureMode.VIDEO` an (normal und Dual), nicht auf Zeitlupe oder Zeitraffer (CameraXEngine.startRecording).
- Ein gelöschtes Filmchen hat `deletedAt`; seine Clips liegen im Android-Papierkorb (`IS_TRASHED`), nach 30 Tagen entfällt das Manifest (Test: FilmchenControllerTest::theTrashEmptiesAfterThirtyDays). Exportiert = `exportedAt` (ab #90).
