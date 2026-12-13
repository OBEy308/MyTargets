# Mehrere Fotos je Passe beim Scan — Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** „Passe scannen“ nimmt ein bis sechs Fotos auf. Erst nach „Auswerten“ registriert die App jedes Foto, mittelt die Heatmaps aller registrierten Fotos und sucht die Spitzen im Mittel. Das Handy bleibt dabei wach, damit die Auswertung in der Tasche zu Ende läuft.

**Architecture:**
- `LearnedArrowDetector` bekommt `analyseViews`/`detectViews`. Die Funktionen registrieren, entzerren und rechnen Foto für Foto, summieren die Heatmaps und führen danach die heutige Spitzensuche und Platzierung auf dem Mittel aus. `analyse` für ein Foto nutzt dieselben Bausteine.
- `EndPhotoScanner` nimmt eine Liste von Dateien und dekodiert jedes Foto erst, wenn es an der Reihe ist.
- In der App wird `PendingScan` zur Liste. `EndScanFlow` öffnet die Kamera in einer Schleife und hängt jedes Foto sofort an die Passe. Ein Dialog fragt nach jedem Foto, wie es weitergeht. Für die Auswertung nimmt die App einen Wake Lock.

**Tech Stack:** Kotlin, OpenCV 4 DNN (`detection`), JUnit 4 + Truth, Android (`EasyImage`, MaterialDialogs, `PowerManager`), Gradle.

**Spec:** `docs/design/2026-12-03-multi-photo-scan-design.md`, vom Nutzer am 2026-12-03 freigegeben, auf Branch `design/multi-photo-scan` (c9c0f5d8).

## Global Constraints

- Höchstens **6** Fotos je Scan (`MAX_PHOTOS = 6`). Beim sechsten Foto bietet der Dialog nur noch „Auswerten“ und „Verwerfen“.
- Gemittelt wird die Heatmap (Wahrscheinlichkeiten, wie `forward` sie liefert): Summe geteilt durch die Zahl der **registrierten** Fotos. Danach unverändert `HeatmapPeaks.find(mean, meta.stride, meta.kernel, meta.threshold)`, `take(expectedShots)` und `LearnedSelection.place`.
- Die Schwelle bleibt `meta.threshold` (0,08 bei r6). Es gibt keine eigene Schwelle für das Mittel.
- Bei mehreren Fotos kommt `DetectionResult.face` vom ersten registrierten Foto, und `faceConfidence` ist das Minimum über die registrierten Fotos.
- Registriert mindestens ein Foto, werden die übrigen ohne Rückfrage weggelassen. Registriert keines, öffnet sich die Auflagenwahl für das **erste** Foto mit `FACE_MISMATCH` und Kandidaten. Der Tipp gilt als `faceHint` nur für dieses Foto.
- Nie mehr als ein dekodiertes Vollfoto gleichzeitig im Speicher.
- Jedes Foto wird gleich nach der Aufnahme als 2048-px-Kopie an die Passe gehängt (`EndPhotoStore` + `EndImage`).
- Wake Lock: `PARTIAL_WAKE_LOCK`, Tag `"MyTargets:scan"`, `acquire(60_000L)`, Freigabe in `finally`. Im Manifest steht `android.permission.WAKE_LOCK`. Kein Dienst, kein WorkManager.
- Meldungen bleiben wie heute: Sie erscheinen sofort, auch bei ausgeschaltetem Bildschirm (Nutzer, 2026-12-03). Bei mehr als einem Foto nennen sie die Fotos, zum Beispiel „6 Pfeile aus 3 Fotos erkannt“ oder „… aus 2 von 3 Fotos“. Bei einem Foto bleibt der heutige Text.
- Mit genau einem Foto ändern sich Ergebnis, Meldungen, Auflagenwahl und Rückgängig nicht.
- Texte gibt es deutsch (`values-de`) und englisch (`values`).
- Die Korpus-Passen werden so gebildet: gleiches Datum (`imageName.take(10)`) und gleiche Liste der Wahrheitspositionen (der `endKey` aus `RollAnchorCorpusRun`). Es zählen nur Gruppen mit mindestens zwei Ansichten. Die Ansichten einer Passe teilen ihre Wahrheit, siehe `finalize_series.py`. Halb gezogene Passen haben verschiedene Listen und fallen damit von selbst heraus. *Eigene Entscheidung:* Das ersetzt das `prepare.py`-Kriterium aus dem Design mit derselben Wirkung, ohne neue Felder im Loader.
- `JAVA_HOME=C:/Users/olive/jdks/jdk-17.0.20.1+1` gilt für jeden Gradle-Aufruf. Branch `plan/multi-photo-scan` auf `design/multi-photo-scan`, ohne PR.

## Review Focus

1. **Das zweite Foto zeigt eine Nachbarauflage**, und die Registrierung merkt es nicht. Die Spitzen landen dann verschoben im Mittel. Das Design akzeptiert dieses Risiko. Kein Test, nur Handtest Punkt 6 (Task 7).
2. **Prozesstod oder Drehen zwischen zwei Fotos** (Kamera offen, Dialog offen). Danach müssen die schon aufgenommenen Fotos noch da sein und der Dialog wieder erscheinen. Test: `PendingScanTest.capturingWithPhotosSurvivesTheBundle` (Task 5) und Handtest Punkt 4.
3. **Abbruch in der Kamera beim zweiten Foto.** Das erste Foto darf nicht verloren gehen, der Dialog erscheint wieder. Handtest Punkt 3 (Task 7), Logik in Task 6.
4. **Alle Fotos unlesbar oder keines registriert.** Dann kommt die heutige Meldung, kein Absturz und kein leeres Mittel (Division durch 0). Test: `noRegisteredViewGivesTheFirstFailure` (Task 1) und `allPhotosUnreadableGivePhotoUnreadable` (Task 3).
5. **Der Wake Lock bleibt hängen**, wenn die Auswertung abgebrochen wird, die Activity stirbt oder eine Ausnahme fliegt. Die Freigabe muss in `finally` stehen, die 60-s-Grenze fängt den Rest ab. Prüfung im Review von Task 6 und im Handtest Punkt 5.

---

### Task 1: Mehrere Ansichten im Detektor

**Files:**
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/arrows/LearnedArrowDetector.kt`
- Create: `detection/src/main/java/de/dreier/mytargets/detection/arrows/MultiView.kt`
- Test: `detection/src/test/java/de/dreier/mytargets/detection/arrows/LearnedMultiViewTest.kt`, Helfer `SequenceRegistrar.kt` daneben

**Interfaces:**
- Produces (in `MultiView.kt`):
  ```kotlin
  class DecodedView(val image: Mat, val intrinsics: CameraIntrinsics)   // the detector releases image
  class ViewInput(val faceHint: Vec2? = null, val open: () -> DecodedView?)  // null = unreadable
  sealed interface ViewOutcome {
      data object Unreadable : ViewOutcome
      class NotRegistered(val registration: RegistrationOutcome.Failed) : ViewOutcome
      class Registered(val registration: RegistrationOutcome.Registered, val imageWidth: Int, val imageHeight: Int) : ViewOutcome
  }
  class MultiViewAnalysis(val views: List<ViewOutcome>, val analysed: LearnedAnalysis.Analysed?)  // analysed == null: none registered
  class MultiViewResult(val result: DetectionResult, val viewsUsed: Int, val viewsTaken: Int, val failedView: Int?, val allUnreadable: Boolean)
  ```
- Produces (in `LearnedArrowDetector`):
  - `fun analyseViews(views: List<ViewInput>, template: DetectionRequest, debug: DebugSink = DebugSink.NONE): MultiViewAnalysis`. Jede Ansicht läuft mit `template.copy(intrinsics = decoded.intrinsics, faceHint = input.faceHint)`. Die Registrierung im Ergebnis `analysed` ist die des ersten registrierten Fotos.
  - `fun detectViews(views: List<ViewInput>, template: DetectionRequest, debug: DebugSink = DebugSink.NONE): MultiViewResult`.
    - `viewsUsed` = registrierte Fotos, `viewsTaken` = `views.size`.
    - Wenn keines registriert: `result = DetectionResult.failed(...)` mit dem ersten `FACE_MISMATCH`, das Kandidaten hat, und `failedView` = dessen Index. Gibt es das nicht, das erste `NotRegistered`. Sind alle unlesbar: `FACE_NOT_FOUND`, `failedView = null`, `allUnreadable = true`.
- `analyse(image, request)` und `detect` bleiben öffentlich unverändert und rechnen intern über dieselben privaten Schritte: `heatOf(image, request): Pair<RegistrationOutcome, Heatmap?>` und `select(heat, registration, request)`.

- [ ] **Step 1: Write the failing tests** in `LearnedMultiViewTest`. Modell und synthetische Fotos wie in `LearnedArrowDetectorTest` (`SyntheticCamera(30.0, 650.0, Vec2(1000.0, 750.0))`, drei Pfeile).
  - `oneViewEqualsAnalyse`: Bei einem Foto gilt `analyseViews(...).analysed!!.peaks == analyse(...).peaks` (Werte auf 1e-6), und die `accepted`-Positionen sind gleich.
  - `twoIdenticalViewsGiveTheSamePeaks`: Zweimal dasselbe Foto (zwei `open`, die je eine Kopie liefern) ergibt dieselben Peaks wie ein Foto.
  - `anUnregisteredViewStaysOutOfTheMean`: `SequenceRegistrar(listOf(null, Failed(FACE_NOT_FOUND)))` delegiert bei `null` an `OpenCvFaceRegistrar`. Zwei gleiche Fotos ergeben dieselben Peaks wie eines; `views[1]` ist `NotRegistered`; `detectViews(...).viewsUsed == 1` und `viewsTaken == 2`.
  - `anUnreadableViewStaysOutOfTheMean`: `open = { null }` an zweiter Stelle ergibt `views[1] == Unreadable` und dieselben Peaks wie ein Foto.
  - `noRegisteredViewGivesTheFirstFailure`: Zwei Fotos, `SequenceRegistrar(Failed(FACE_NOT_FOUND), Failed(FACE_MISMATCH, twoCandidates))`. Erwartet: `result.failure == FACE_MISMATCH`, `failedView == 1`, `analysed == null`. Alle `open = { null }` ergeben `allUnreadable == true`.
  - `eachViewGetsItsOwnHint`: Ein `RecordingRegistrar` sieht `faceHint` `Vec2(0.3, 0.5)` nur beim Foto mit dem Hinweis, beim anderen `null`.
  - `everyImageIsReleased`: Nach `analyseViews` gilt `image.empty()` für alle geöffneten Mats, auch wenn eine Ansicht nicht registriert.
  - `facesConfidenceIsTheMinimum`: Bei zwei registrierten Fotos ist `result.faceConfidence` das Minimum aus zwei `detect`-Läufen für je ein Foto.

- [ ] **Step 2: Run them, expect compile errors.** `./gradlew :detection:testDevDebugUnitTest --tests '*LearnedMultiViewTest*'`

- [ ] **Step 3: Implement.**
  - `heatOf`/`select` aus dem heutigen `analyse` herauslösen.
  - `analyseViews` öffnet die Ansichten nacheinander und gibt `image` in `finally` frei, bevor die nächste geöffnet wird. Die Heatmaps wandern in eine `FloatArray`-Summe, danach `Heatmap(w, h, sum / n)`.
  - Die Zeiten in `LearnedTimings` sind Summen über die Ansichten.
  - Debug-Bilder werden nur bei genau einer Ansicht gezeigt (wie heute).

- [ ] **Step 4: Run the new tests and the whole module.** `./gradlew :detection:testDevDebugUnitTest --tests '*Learned*'`. Erwartet: alles grün, auch `LearnedParityTest` und `LearnedArrowDetectorTest` unverändert.

- [ ] **Step 5: Commit.** `detection: several photographs of one end, heatmaps averaged`

### Task 2: Korpus-Lauf mit mehreren Ansichten

**Files:**
- Create: `detection/src/test/java/de/dreier/mytargets/detection/arrows/MultiViewCorpusRun.kt`
- Modify: `detection/src/test/java/de/dreier/mytargets/detection/registration/RollAnchorCorpusRun.kt` (zieht `endKey` in ein gemeinsames `internal object CorpusEnds` in `detection/src/test/.../arrows/CorpusEnds.kt`, damit beide Läufe es nutzen)

**Interfaces:**
- Consumes: `analyseViews` aus Task 1, `CorpusLoader`, `CorpusPhotos`, `ShotMatching.match(entry, records)`, `ArrowCorpusRuns.record(candidate)`.
- Produces: `CorpusEnds.groups(entries: List<CorpusEntry>): List<List<CorpusEntry>>`, nur Gruppen ab zwei Ansichten, sortiert nach dem ersten `imageName`. Außerdem den Bericht `multi-view.md` im `detection.report.dir`.

- [ ] **Step 1: Write the run** wie `LearnedArrowCorpusRun` (gleiche `@Before`-Prüfungen, gleicher Eintragsfilter: im Umfang, mit Positionen). Je Passe:
  - **einzeln:** jede Ansicht mit `analyse` gegen `ShotMatching.match(view, ...)`. Gezählt werden gefunden, Fehlfunde und erwartet, gemittelt über die Ansichten der Passe (wie `fuse.py` „single“).
  - **gemittelt:** `analyseViews` über alle Ansichten, gematcht gegen die erste Ansicht. Die Positionen sind geteilt. Eine Passe ohne registrierte Ansicht zählt mit 0 gefunden.
  - Der Bericht listet je Passe die Zahl der Ansichten und beide Ergebnisse. Darunter stehen die Summen, einmal über alle Passen und einmal nur über `2026-11-27`, `2026-12-01` und `2026-12-02`. Dazu kommen `fuse.py`s Zahlen zum Vergleich (82,7 % / 0,55 bzw. einzeln 77,3 % / 0,94).

- [ ] **Step 2: Assertions.**
  - `MultiPins(ends, views, listed, matchedSingle, fpSingle, matchedMean, fpMean)` wird nach dem ersten Lauf aus dem Bericht festgelegt, wie `ArrowPins`. Kommentar mit Datum und den Zahlen.
  - Unabhängig von den Pins gilt auf den drei Hallenserien: `matchedMean / listed > matchedSingle / listedSingle` und `fpMean / ends <= fpSingle / ends + 0.05`. Trifft das nicht zu, **anhalten und melden**, nicht die Schwelle anpassen.

- [ ] **Step 3: Run.** `./gradlew -PDETECTION_CORPUS_DIR=../MyTargets-corpus :detection:testDevDebugUnitTest --tests '*MultiViewCorpusRun*' --tests '*RollAnchorCorpusRun*'`. Der Lauf dauert etwa 12 Minuten. Im ersten Lauf scheitern nur die Pins; sie werden aus `multi-view.md` übernommen, dann noch einmal laufen lassen, bis alles grün ist.

- [ ] **Step 4: Commit.** `detection: corpus run for several photographs per end`

### Task 3: Scanner und Ergebnis für mehrere Fotos

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/detection/EndPhotoScanner.kt`, `ScanOutcome.kt`, `ScanApplication.kt`, `ModelLoading.kt` (`LoadedDetector.detector` wird `LearnedArrowDetector` statt `ArrowDetector`)
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-de/strings.xml`
- Test: `app/src/test/java/de/dreier/mytargets/features/detection/ScanApplicationTest.kt`, `ScanOutcomeTest.kt`

**Interfaces:**
- Produces:
  - `suspend fun scan(photos: List<File>, target: Target, shotsPerEnd: Int, faceHint: Vec2? = null, hintIndex: Int? = null): ScanOutcome`. Die heutige Ein-Foto-Signatur wird entfernt, Aufrufer übergeben `listOf(file)`. `require(photos.isNotEmpty())`.
  - `ScanOutcome.Detected(result, modelName, viewsUsed: Int = 1, viewsTaken: Int = 1, failedView: Int? = null)`.
  - `ScanMessage.Complete(found, views: Views? = null)`, `Fewer(found, expected, views: Views? = null)`, `Uncertain(sure, reason, views: Views? = null)` mit `data class Views(val used: Int, val taken: Int)`. Ist `null`, wenn `viewsTaken == 1`.
  - `ScanMessage.ChooseFace(candidates, view: Int = 0)`, damit die Auswahl das richtige Foto zeigt.
- Dekodieren: `ViewInput { try { PhotoInput.read(file).let { DecodedView(it.image, it.intrinsics) } } catch (e: PhotoUnreadableException) { null } }`. Eine andere Ausnahme beim Dekodieren gilt wie heute als `ScanFailed`. `allUnreadable` wird zu `PhotoUnreadable`.

- [ ] **Step 1: Failing tests** in `ScanApplicationTest`:
  - `severalPhotosNameTheViews`: `Detected(..., viewsUsed = 3, viewsTaken = 3)` mit sechs Treffern ergibt `Complete(6, Views(3, 3))`.
  - `leftOutPhotosAreCounted`: `viewsUsed = 2, viewsTaken = 3` ergibt `Views(2, 3)`.
  - `onePhotoKeepsTodaysMessage`: `Views` ist `null`.
  - `chooseFaceCarriesTheView`: `FACE_MISMATCH` mit Kandidaten und `failedView = 2` ergibt `ChooseFace(candidates, 2)`.
- [ ] **Step 2: Failing test** in `ScanOutcomeTest` (oder einem neuen `EndPhotoScannerTest` mit einem `DetectorHolder` aus einem Stub, wie `DetectorHolderTest`): `allPhotosUnreadableGivePhotoUnreadable` mit zwei leeren Dateien.
- [ ] **Step 3: Implement.** Texte (englisch / deutsch):
  - `scan_complete_views`: „%1$d arrows detected in %2$d photos“ / „%1$d Pfeile aus %2$d Fotos erkannt“
  - `scan_complete_views_partial`: „%1$d arrows detected in %2$d of %3$d photos“ / „%1$d Pfeile aus %2$d von %3$d Fotos erkannt“
  - Bei `Fewer`/`Uncertain` wird „ (aus N Fotos)“ bzw. „ (aus N von M Fotos)“ angehängt, über `scan_views_suffix`/`scan_views_suffix_partial`.
  - Den Wortlaut darf der Bauende glätten.
- [ ] **Step 4: Run.** `./gradlew :app:testDevDebugUnitTest --tests '*ScanApplicationTest*' --tests '*ScanOutcomeTest*'`. Danach muss `./gradlew :app:compileDevDebugKotlin` grün sein; `EndScanFlow` ruft vorerst `scan(listOf(original), ...)` auf.
- [ ] **Step 5: Commit.** `app: the scanner takes several photographs`

### Task 4: Geräte-Test der Ein-Foto-Gleichheit

**Files:**
- Modify: `app/src/androidTest/java/de/dreier/mytargets/features/detection/EndPhotoScannerDeviceTest.kt` (6 Fälle vom 2026-11-26)

- [ ] **Step 1:** Einen Fall ergänzen: `scan(listOf(f, f))` auf demselben Korpusfoto liefert dieselben Treffer wie `scan(listOf(f))` (Positionen auf 1e-4) und `viewsUsed == 2`.
- [ ] **Step 2: Run on the S25.** `./gradlew :app:connectedDevDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.dreier.mytargets.features.detection.EndPhotoScannerDeviceTest`. Erwartet: 7/7 grün. Die Laufzeit für zwei Fotos ins Commit schreiben.
- [ ] **Step 3: Commit.** `test: two identical photographs on the device give one photograph's shots`

### Task 5: `PendingScan` als Liste

**Files:**
- Modify: die Datei mit `data class PendingScan` (`app/src/main/java/de/dreier/mytargets/features/training/input/`)
- Test: `app/src/test/java/de/dreier/mytargets/features/training/input/PendingScanTest.kt`

**Interfaces:**
- Produces, wie im Design (Abschnitt Zustand):
  - `PendingScan(endId, photos: List<PendingPhoto>, capturing: Boolean, candidates: List<FaceCandidate>? = null, faceHint: Vec2? = null, hintIndex: Int? = null)`
  - `PendingPhoto(originalPath: String, storedImageName: String?)`
  - `fun withPhoto(path: String): PendingScan`, `fun withStored(path: String, name: String): PendingScan`, `val full: Boolean get() = photos.size >= MAX_PHOTOS`, `companion const val MAX_PHOTOS = 6`
  - Bundle-Schlüssel: `original_paths` (String-Array), `stored_image_names` (String-Array, `""` für null), `capturing`, `hint_index` (fehlt bei null). Die alten Schlüssel `original_path` und `stored_image_name` werden beim Lesen noch angenommen (einzelnes Foto, `capturing = false`), damit ein gespeicherter Zustand aus der Vorversion nach dem Update nicht verloren geht.

- [ ] **Step 1: Failing tests:**
  - `capturingWithPhotosSurvivesTheBundle`: Zwei Fotos, das zweite ohne `storedImageName`, `capturing = true`. Nach dem Bundle-Kreis ist der Zustand gleich.
  - `hintIndexSurvivesTheBundle`
  - `oldSingleKeysAreRead`: Ein Bundle mit `end_id`, `original_path` und `stored_image_name` wird zu einem Foto mit `capturing = false`.
  - `fullAtSix`
  - Die bestehenden Tests werden auf die neue Form umgestellt.
- [ ] **Step 2–4:** Tests rot, implementieren, `./gradlew :app:testDevDebugUnitTest --tests '*PendingScanTest*'` grün. `EndScanFlow` kompiliert noch mit `photos.single()`; das ersetzt Task 6.
- [ ] **Step 5: Commit.** `app: a pending scan holds several photographs`

### Task 6: Aufnahmeschleife, Auswerten mit Wake Lock

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/EndScanFlow.kt`, `app/src/main/AndroidManifest.xml`, `strings.xml` (en/de)

**Interfaces:**
- Consumes: Task 3 (`scan(photos, ..., faceHint, hintIndex)`, `ChooseFace.view`), Task 5 (`PendingScan`).
- Ablauf nach Design-Abschnitt „Ablauf“, Punkte 1–4. Festgelegt sind:
  - **`onImagesPicked`:** `pending = p.withPhoto(path)`, danach `attach(original, endId)` im `lifecycleScope`, dann `withStored`. `attach` behält seine heutige Sperre und seinen Namen je Original. Danach `showCaptureDialog()`.
  - **`showCaptureDialog()`:** MaterialDialog, `cancelable(false)`. Titel `scan_photo_taken` („Photo %d taken“ / „Foto %d aufgenommen“). Positiv `scan_evaluate` („Evaluate“ / „Auswerten“), neutral `scan_another_photo` („Another photo“ / „Noch ein Foto“, fehlt bei `full`), negativ `scan_discard` („Discard“ / „Verwerfen“).
    - „Noch ein Foto“ ruft `openCamera()`, ohne den `PendingScan` neu anzulegen.
    - „Auswerten“ setzt `capturing = false` und ruft `resume()`.
    - „Verwerfen“ löscht die Originale, setzt `pending = null` und zeigt den Snackbar-Text `scan_discarded` („%d photos attached to the end, not evaluated“ / „%d Fotos an der Passe abgelegt, nicht ausgewertet“).
  - **`onCanceled`/`onImagePickerError`:** Mit Fotos erscheint der Dialog wieder. Ohne Fotos verhält es sich wie heute.
  - **`resume()`:** Startet nur bei `!capturing && photos.isNotEmpty()`. Bei `capturing && photos.isNotEmpty()` und ohne offenen Dialog zeigt es `showCaptureDialog()` (nach Prozesstod oder Drehen).
  - **`execute`:**
    - Legt Fotos ohne `storedImageName` nach.
    - Fortschrittstext `scan_progress_views` („Evaluating %d photos…“ / „Werte %d Fotos aus …“), bei einem Foto `scan_progress`.
    - Wake Lock: `(activity.getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PARTIAL_WAKE_LOCK, "MyTargets:scan").apply { setReferenceCounted(false); acquire(60_000L) }`, `release()` in `finally`, wenn `isHeld`.
    - Danach werden alle Originale gelöscht.
  - **Auflagenwahl:** `chooser.show(File(photos[choice.view].originalPath), ...)`. Der Tipp setzt `faceHint` und `hintIndex = view`.
  - **Manifest:** `<uses-permission android:name="android.permission.WAKE_LOCK"/>`.

- [ ] **Step 1:** Implementieren. `./gradlew :app:testDevDebugUnitTest :app:assembleDevDebug` muss grün sein. Für `EndScanFlow` gibt es wie bisher keinen Unit-Test; der Ablauf wird in Task 7 von Hand geprüft.
- [ ] **Step 2: Commit.** `app: scan an end from several photographs`

### Task 7: Handtest, Doku, Abschluss

**Files:**
- Modify: `docs/design/2026-12-03-multi-photo-scan-design.md`: Status „umgesetzt“, Nachtrag mit den Zahlen aus Task 2 und Task 4
- Modify: `C:/Users/olive/Obsidian/01 Projects/MyTargets Pfeilerkennung/MyTargets Pfeilerkennung.md` (Stand und Aufgabe „zweites Foto“ abhaken), neu `Handtest Mehrere Fotos.md` daneben (Checkliste, nicht im Repo)

- [ ] **Step 1:** `./gradlew :app:installDevDebug`, dann prüft der Nutzer im Training. Jede Zeile kommt in die Checkliste:
  1. Passe mit 1 Foto: Ergebnis und Meldung wie bisher, „Rückgängig“ geht.
  2. Passe mit 3 Fotos, nach „Auswerten“ Bildschirm sofort aus, Handy in die Tasche. An der Schießlinie sind die Treffer eingetragen, das Foto hängt dreimal an der Passe.
  3. Beim 2. Foto in der Kamera „Zurück“: Der Dialog „Foto 1 aufgenommen“ kommt wieder.
  4. Dialog offen, Handy drehen: Der Dialog kommt wieder, die Fotos sind noch da.
  5. „Abbrechen“ während des Auswertens: nichts eingetragen, Fotos an der Passe.
  6. Ein Foto bewusst schief, sodass die Nachbarauflage mittig ist: Die Meldung nennt „2 von 3 Fotos“, oder die Treffer liegen sichtbar falsch (Risiko 1). Das Ergebnis wird notiert.
  7. „Verwerfen“ nach 2 Fotos: Meldung „2 Fotos an der Passe abgelegt“, nichts eingetragen.
- [ ] **Step 2:** Design-Status und Nachtrag, Vault-Notiz. Commit: `design: several photographs per end implemented; numbers and hand test`
