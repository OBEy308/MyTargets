# Auflagenwahl bei mehreren Auflagen im Bild — Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Sieht der Scan mehrere gelbe Scheiben, wählt er die gemeinte Auflage selbst, wenn sie eindeutig mittig liegt. Sonst tippt der Nutzer sie im Foto an, und der Scan läuft mit dieser Vorgabe noch einmal.

**Architecture:**
- Eine reine Funktion `FaceChoice` (ohne OpenCV) entscheidet zwischen „gewählt“ und „offen“ und löst eine Vorgabe in eine Scheibe auf.
- `OpenCvFaceRegistrar` ruft sie auf. Nach einer Wahl klassifiziert er die Farben mit dem Bezug der gewählten Scheibe neu. Bei offener Wahl liefert er `FACE_MISMATCH` mit Kandidaten.
- Vorgabe und Kandidaten laufen durch `DetectionRequest` und `DetectionResult` bis in die App. Dort zeigt `EndScanFlow` einen Auswahldialog und hält das Kamera-Original, bis gewählt oder abgebrochen ist.

**Tech Stack:** Kotlin, OpenCV 4 (Java-Binding), JUnit 4 + Truth (`detection`), JUnit 4 (`app`), MaterialDialogs, Gradle.

**Spec:** `docs/design/2026-11-25-face-choice-design.md` (vom Nutzer am 2026-11-25 freigegeben)

## Global Constraints

- Die Regel greift nur bei `layout.faceCount == 1`. Bei mehr erwarteten Auflagen bleibt alles wie heute.
- Automatisch gewählt wird die mittigste Scheibe A genau dann, wenn `centre(B) − centre(A) ≥ 0.17` gilt und A nicht herausragt.
  - `centre` ist der Abstand zur Mitte des Arbeitsbilds, geteilt durch dessen halbe Diagonale.
  - „Herausragen“ heißt: Der Mittelpunkt liegt näher an einem Bildrand als der Radius.
- Die Vorgabe trifft eine Scheibe, wenn ihr Abstand zum Mittelpunkt höchstens 1.5 × Radius ist. Gesucht wird unter allen gemessenen Scheiben (`DiscSearch.measured`), bei mehreren gilt die nächste. Trifft sie keine, ist das Ergebnis `FACE_NOT_FOUND`. Die Vorgabe wird auch bei nur einer gezählten Scheibe geprüft.
- Vorgabe und Kandidaten sind relativ zum Foto nach der EXIF-Drehung: x / Breite, y / Höhe. Der Kandidaten-Radius ist relativ zur Bildbreite.
- Kandidaten sind alle gezählten Scheiben, auch herausragende.
- Das Zählen (`YellowDiscs.find`, zwei Durchgänge) bleibt unverändert. Neu klassifiziert wird erst nach der Wahl, und nur wenn die gewählte Scheibe nicht die größte ist.
- Der zweite Scan liest das Kamera-Original, nicht die 2048-px-Kopie an der Passe.
- Die offene Auswahl übersteht Drehen und Prozesstod über den *pending scan*.
- Leitsatz aus 8b: lieber nichts eintragen als etwas Falsches.
- Texte gibt es deutsch und englisch. Der Dialogtitel lautet „Mehrere Auflagen im Bild – tippe die gemeinte an.“
- `JAVA_HOME=C:/Users/olive/jdks/jdk-17.0.20.1+1` für jeden Gradle-Aufruf.

## Review Focus

1. **Ein Tipp knapp außerhalb aller Kreise, auf einer nicht gezählten Scheibe.** Er muss diese Scheibe registrieren (Task 2, Test `aHintFindsADiscTheCountLeftOut`).
2. **Drehen des Handys bei offener Auswahl.** Die Auswahl muss wieder erscheinen, und das Original darf nicht gelöscht sein (Task 6, `PendingScan`-Roundtrip sowie Handtest in Task 8).
3. **„Abbrechen“ in der Auswahl.** Das Original wird gelöscht, der *pending scan* geleert, und es kommt die Meldung „passt nicht zur Auflage“ wie heute (Task 6).
4. **Die Passe auf dem Schirm wechselt, während die Auswahl offen ist.** Dann gilt die `endId`-Prüfung von 8b wie beim ersten Scan; keine Treffer landen in der falschen Passe (Task 6, Prüfung beim zweiten `execute`).
5. **Querformat-Fotos.** Vorgabe und Kandidaten sind relativ. Der Dialog muss Tipps über das Seitenverhältnis des angezeigten Bilds zurückrechnen, nicht über das der View (Task 7, Test `aTapInTheLetterboxIsNoTap`).

---

### Task 1: `FaceChoice`, die Regel ohne OpenCV

**Files:**
- Create: `detection/src/main/java/de/dreier/mytargets/detection/registration/FaceChoice.kt`
- Test: `detection/src/test/java/de/dreier/mytargets/detection/registration/FaceChoiceTest.kt`

**Interfaces:**
- Consumes: `Disc(centre: Vec2, radius: Double, transitionPoints: Int, clean: Boolean)` aus `YellowDiscs.kt`
- Produces:
  ```kotlin
  object FaceChoice {
      const val MIN_LEAD = 0.17      // Mitte der gemessenen Lücke 0.12..0.23 (Design, "Messung")
      const val HINT_REACH = 1.5
      sealed interface Choice { class Chosen(val disc: Disc) : Choice; data object Open : Choice }
      /** [counted] has at least two discs; width/height of the working image. */
      fun choose(counted: List<Disc>, width: Int, height: Int): Choice
      /** [hint] in working pixels; null when no disc of [measured] reaches it. */
      fun byHint(measured: List<Disc>, hint: Vec2): Disc?
      fun sticksOut(disc: Disc, width: Int, height: Int): Boolean
  }
  ```

- [ ] **Step 1: Write the failing tests** in `FaceChoiceTest`. Das Bild ist 900 × 1600, die halbe Diagonale also 917.9.
  - `aClearlyCentralDiscIsChosen`: Scheiben bei (450, 800) r 40 und (100, 1500) r 60 → `Chosen`, und zwar die bei (450, 800).
  - `twoDiscsAlmostAsCentralAreOpen`: (450, 700) r 40 und (300, 900) r 35 → `Open`.
  - `aLeadJustOverTheLimitIsChosen`: A in der Mitte, B mit `centre(B) = 0.171` → `Chosen`.
  - `aLeadJustUnderTheLimitIsOpen`: A in der Mitte, B mit `centre(B) = 0.169` → `Open`.
  - `aCentralDiscThatSticksOutIsOpen`: A bei (30, 800) r 42 ist allein auf der linken Seite mittigste, B bei (890, 100) → `Open`. Konstruktion: A liegt mittiger als B um mindestens 0.17.
  - `theLargestDiscDoesNotWinByItsSize`: der Fall vom 11.11. — (494, 750) r 39.5 und (115, 1518) r 65.5 → `Chosen` mit (494, 750).
  - `aHintInsideOneAndAHalfRadiiFindsTheDisc`: Vorgabe 1.4 r vom Mittelpunkt → die Scheibe. Vorgabe 1.6 r → `null`.
  - `aHintBetweenTwoDiscsTakesTheNearer`.

- [ ] **Step 2: Run them, expect FAIL (unresolved reference `FaceChoice`)**
  Run: `./gradlew :detection:testDevDebugUnitTest --tests '*FaceChoiceTest*'`

- [ ] **Step 3: Implement `FaceChoice`** with exactly the rule from the Global Constraints. `choose` sorts by `centre`, compares A and B, and checks `sticksOut(A)`.

- [ ] **Step 4: Run the tests, expect PASS**

- [ ] **Step 5: Commit**: `detection: the face choice rule, without OpenCV`

### Task 2: Registrierer mit Wahl, Vorgabe, Kandidaten und neuem Farbbezug

**Files:**
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/registration/Registration.kt`: `RegistrationRequest`, `RegistrationOutcome.Failed`, neue Klasse `FaceCandidate`
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/registration/OpenCvFaceRegistrar.kt:66-96`
- Modify: `detection/src/test/java/de/dreier/mytargets/detection/registration/SyntheticFace.kt`: neue Funktion `faces`
- Test: `detection/src/test/java/de/dreier/mytargets/detection/registration/OpenCvFaceRegistrarTest.kt`

**Interfaces:**
- Consumes: `FaceChoice` aus Task 1
- Produces:
  ```kotlin
  data class FaceCandidate(val centre: Vec2, val radius: Double)     // relativ, siehe Global Constraints
  class RegistrationRequest(val layout: FaceLayout, val transitions: List<RingTransition>, val faceHint: Vec2? = null)
  class RegistrationOutcome.Failed(val failure: DetectionFailure, val detail: String,
                                   val candidates: List<FaceCandidate> = emptyList())
  // Registered gets: val chosenAmong: Int = 1   (counted discs the face was chosen from; 1 = no choice)
  // test helper
  fun SyntheticFace.faces(width: Int, height: Int, centres: List<Vec2>, spotRadiusPx: Double = 200.0): Mat
  ```

- [ ] **Step 1: Write the failing tests** in `OpenCvFaceRegistrarTest`:
  - `threeFacesAreAMismatch` wird zu `threeFacesTakeTheMiddleOne`: `threeFaces()` registriert, `imagedCentre` liegt innerhalb von 5 px an (800, 300).
  - `twoFacesEquallyCentralAreOpenWithTwoCandidates`: `faces(1600, 600, [(500,300), (1100,300)], 150)` → `Failed(FACE_MISMATCH)` mit 2 Kandidaten. Deren relative Mittelpunkte liegen auf 0.01 genau bei (0.3125, 0.5) und (0.6875, 0.5).
  - `aHintChoosesEachOfTheTwo`: dasselbe Bild mit `faceHint` (0.3125, 0.5) bzw. (0.6875, 0.5) → `Registered`, `imagedCentre` auf 5 px genau bei (500, 300) bzw. (1100, 300).
  - `aHintIntoNothingIsFaceNotFound`: Vorgabe (0.5, 0.1) → `FACE_NOT_FOUND`.
  - `aHintIsCheckedWithASingleFace`: ein Gesicht bei (800, 600) auf 1600 × 1200, Vorgabe (0.1, 0.1) → `FACE_NOT_FOUND`.
  - `aHintFindsADiscTheCountLeftOut`: `faces` auf 1600 × 800 mit Auflagenradius 300 bei (450, 400) und 140 bei (1250, 400) (Gold-Verhältnis 0.47, also nicht gezählt). Ohne Vorgabe registriert das große mit `chosenAmong == 1`. Mit Vorgabe (1250/1600, 0.5) → `Registered` an (1250, 400) auf 5 px. Findet `YellowDiscs` die kleine Scheibe in `measured` gar nicht, die Maße größer wählen, das Verhältnis unter 0.5 halten.
  - `threeFacesTakeTheMiddleOne` prüft zusätzlich `chosenAmong == 3`.
  - Die bestehenden Tests für ein Gesicht bleiben grün.

- [ ] **Step 2: Run them, expect FAIL** (fehlender Parameter `faceHint` bzw. falsche Ergebnisse)
  Run: `./gradlew :detection:testDevDebugUnitTest --tests '*OpenCvFaceRegistrarTest*'`

- [ ] **Step 3: Implement** in `registerWorkingImage`, in dieser Reihenfolge:
  1. Zählen wie heute.
  2. Gibt es eine Vorgabe: `FaceChoice.byHint(discs.measured, hint in Arbeitspixeln)`. Ergebnis `null` → `FACE_NOT_FOUND`, Detail „the hint reaches no disc“.
  3. Ohne Vorgabe, bei `faceCount == 1` und mehr als einer gezählten Scheibe: `FaceChoice.choose`. Ist die Wahl `Open` → `FACE_MISMATCH` mit allen gezählten Scheiben als Kandidaten (relativ).
  4. Bei `faceCount != 1` gilt der heutige Zahlenvergleich unverändert.
  5. Ist die gewählte Scheibe nicht die größte gezählte: `ColourClassifier.discReference(hsv, classes, chosen.centre, chosen.radius)` und neu klassifizieren. Ist der Bezug `null`, bleiben die Klassen.
  6. Die Ringsuche ab der gewählten Scheibe statt `counted.maxBy { radius }`.

  Die Vorgabe wird mit `hint.x * scale.width`, `hint.y * scale.height` in Arbeitspixel umgerechnet. Der Pixelzentrums-Versatz ist bei 1.5 Radien Reichweite vernachlässigbar.

- [ ] **Step 4: Run the registrar tests and the whole `detection` unit suite (ohne Korpus), expect PASS**
  Run: `./gradlew :detection:testDevDebugUnitTest`

- [ ] **Step 5: Commit**: `detection: the registrar chooses among several faces or offers them`

### Task 3: Durchreichen durch beide Finder

**Files:**
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/ArrowDetector.kt`: `DetectionRequest.faceHint`, `DetectionResult.faceCandidates`, `DetectionResult.failed(failure, candidates)`
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/arrows/LearnedArrowDetector.kt:72,108`
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/arrows/OpenCvArrowDetector.kt:47,86`
- Modify: `detection/src/main/java/de/dreier/mytargets/detection/DetectionRequests.kt`: `waFull(shotsPerEnd, intrinsics, faceHint: Vec2? = null)`
- Test: `detection/src/test/java/de/dreier/mytargets/detection/arrows/OpenCvArrowDetectorTest.kt`, `LearnedArrowDetectorTest.kt`

**Interfaces:**
- Consumes: `RegistrationRequest.faceHint`, `RegistrationOutcome.Failed.candidates` aus Task 2
- Produces:
  ```kotlin
  data class DetectionRequest(..., val intrinsics: CameraIntrinsics, val faceHint: Vec2? = null)
  class DetectionResult(..., val face: DetectedFace?, val faceCandidates: List<FaceCandidate> = emptyList())
  fun DetectionResult.Companion.failed(failure: DetectionFailure, candidates: List<FaceCandidate> = emptyList())
  ```
  `DetectionResult` prüft zusätzlich: Kandidaten gibt es nur bei `failure == FACE_MISMATCH`.

- [ ] **Step 1: Write the failing tests**, je einer pro Finder, mit `StubRegistrar`:
  - `aMismatchCarriesItsCandidates`: Der Stub liefert `Failed(FACE_MISMATCH, "t", [FaceCandidate((0.3,0.5),0.05), FaceCandidate((0.7,0.5),0.05)])`. `detect` liefert `failure == FACE_MISMATCH` und dieselben zwei Kandidaten.
  - `theHintReachesTheRegistrar`: Ein aufzeichnender Stub (neue Testklasse `RecordingRegistrar` neben `StubRegistrar`) bekommt `faceHint == Vec2(0.3, 0.5)`, wenn der Request ihn trägt.

- [ ] **Step 2: Run them, expect FAIL**

- [ ] **Step 3: Implement** the pass-through in both finders.

- [ ] **Step 4: Run the `detection` unit suite, expect PASS**

- [ ] **Step 5: Commit**: `detection: hint and candidates pass through both finders`

### Task 4: Korpus: nie die falsche Scheibe, und die Pins neu

**Files:**
- Modify: `detection/src/test/java/de/dreier/mytargets/detection/registration/RegistrationCorpusRun.kt`
- Modify: `detection/src/test/java/de/dreier/mytargets/detection/registration/RollAnchorCorpusRun.kt`: Pins
- Modify: `detection/src/test/java/de/dreier/mytargets/detection/arrows/ArrowCorpusRun.kt`, `LearnedArrowCorpusRun.kt`: Pins

**Interfaces:**
- Consumes: Tasks 2 und 3

- [ ] **Step 1: Replace the hard check in `RegistrationCorpusRun`.** Statt „`a6_x99999_multiple_targets` muss `FACE_MISMATCH` sein“ prüft der Lauf drei Dinge:
  - **(a)** Jedes Foto mit Referenz, das mit `chosenAmong > 1` registriert, liegt mit `RegistrationError.max` unter 0.05 Spot-Radien an der Referenz. Damit fällt jede Wahl einer anderen Scheibe auf. Das gilt auch für `a6_x99999_multiple_targets`. Fotos mit `chosenAmong == 1` prüft (a) nicht: Dort hat sich nichts geändert, und drei Oktober-Fotos nehmen heute schon still die Nachbarauflage, die als einzige gezählt wird (bekannt, nicht Teil dieser Arbeit).
  - **(b)** Jedes Foto mit Referenz und `FACE_MISMATCH` mit Kandidaten wird ein zweites Mal registriert, mit der Referenzmitte als Vorgabe (`inverse(reference)` von (0, 0), relativ). Es muss registrieren, mit `RegistrationError.max ≤ 0.02`.
  - **(c)** Liste und Zahl der Fotos mit offener Wahl kommen in den Bericht `registration.md`.

  Nach der Messung im Design stehen bei (c) die drei Fotos mit Dreifachauflage vom 29.9. und `2026-09-29_bedeckt_leicht-schraeg_09`.

- [ ] **Step 2: Run the corpus run**
  Run: `./gradlew -PDETECTION_CORPUS_DIR=../MyTargets-corpus :detection:testDevDebugUnitTest --tests '*RegistrationCorpusRun*'`
  Expected: PASS.
  - Fällt ein Foto unter (b) durch, die Schwelle **nicht** lockern. Foto, Fehler und Debug-Bilder melden und anhalten.
  - Fällt ein Foto unter (a) durch, ist das genau das Anti-Ziel. Dann anhalten und melden.

- [ ] **Step 3: Run the pinned corpus tests and re-pin**
  Run: `./gradlew -PDETECTION_CORPUS_DIR=../MyTargets-corpus :detection-corpus:test --rerun-tasks :detection:testDevDebugUnitTest`
  - Fotos, die heute an `FACE_MISMATCH` scheitern, registrieren künftig.
  - `RollPins`, `ArrowPins` (klassisch) und `ArrowPins` (gelernt) auf die neuen Werte setzen. Jeder Pin bekommt einen Kommentar, der die Zunahme mit den neu registrierten Fotos begründet.
  - Fallen Treffer oder Fehlfunde auf den **bisher** registrierten Fotos, ist das ein Fehler, keine Pin-Sache.

- [ ] **Step 4: Run again, expect BUILD SUCCESSFUL**

- [ ] **Step 5: Commit**: `detection: the corpus never takes a wrong disc; pins for the faces now chosen`

### Task 5: `ScanApplication`: Kandidaten führen zur Auswahl

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/detection/ScanApplication.kt`
- Test: `app/src/test/java/de/dreier/mytargets/features/detection/ScanApplicationTest.kt`

**Interfaces:**
- Consumes: `DetectionResult.faceCandidates` aus Task 3
- Produces: `data class ScanMessage.ChooseFace(val candidates: List<FaceCandidate>) : ScanMessage()`

- [ ] **Step 1: Write the failing test** `aMismatchWithCandidatesAsksForTheFace`: `DetectionResult.failed(FACE_MISMATCH, two candidates)` → `ScanReport(null, ScanMessage.ChooseFace(those))`. Der bestehende Test `aFaceThatIsNotFoundOrDoesNotMatchEntersNothing` bleibt: ohne Kandidaten weiter `FaceMismatch`.

- [ ] **Step 2: Run, expect FAIL**
  Run: `./gradlew :app:testDevDebugUnitTest --tests '*ScanApplicationTest*'`

- [ ] **Step 3: Implement** the new branch in `applyDetected`, before the plain `FaceMismatch`.

- [ ] **Step 4: Run, expect PASS**

- [ ] **Step 5: Commit**: `app: a mismatch with candidates asks for the face`

### Task 6: `EndScanFlow` und `PendingScan`: Original halten, zweiter Scan mit Vorgabe

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/PendingScan.kt`
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/EndScanFlow.kt` (`resume`, `execute`, `show`, `cancelByUser`)
- Modify: `app/src/main/java/de/dreier/mytargets/features/detection/EndPhotoScanner.kt:40`
- Test: `app/src/test/java/de/dreier/mytargets/features/training/input/PendingScanTest.kt` (neu)

**Interfaces:**
- Consumes: `ScanMessage.ChooseFace` (Task 5), `DetectionRequests.waFull(…, faceHint)` (Task 3), `FaceChooser` (Task 7)
- Produces:
  ```kotlin
  data class PendingScan(val endId: Long, val originalPath: String?, val storedImageName: String?,
                         val candidates: List<FaceCandidate>? = null,   // non-null: the choice is open
                         val faceHint: Vec2? = null)
  // flat form for the Bundle, testable without Android:
  fun PendingScan.candidateValues(): DoubleArray?            // x, y, r per candidate
  fun PendingScan.Companion.candidatesOf(values: DoubleArray?): List<FaceCandidate>?
  suspend fun EndPhotoScanner.scan(photo: File, target: Target, shotsPerEnd: Int, faceHint: Vec2? = null): ScanOutcome
  ```

- [ ] **Step 1: Write the failing test** `PendingScanTest` (reines JVM, ohne `Bundle`): `candidatesOf(p.candidateValues())` ergibt dieselben Kandidaten für 0, 1 und 3 Kandidaten. Für `null` ergibt es `null`.

- [ ] **Step 2: Run, expect FAIL**

- [ ] **Step 3: Implement the state and the flow:**
  - `toBundle`/`fromBundle` speichern `candidateValues()` als `DoubleArray` und die Vorgabe als zwei Doubles.
  - **In `execute`:** Endet der Bericht in `ChooseFace`, gilt der Lauf **nicht** als fertig.
    - `pending = p.copy(candidates = …)`. Das Original bleibt liegen, der Fortschrittsdialog schließt.
    - Danach den Auswahldialog zeigen (Task 7).
  - **In `resume`:** Trägt `pending` Kandidaten, startet kein Scan, sondern der Auswahldialog erscheint. Das deckt Drehen und Prozesstod ab.
  - **Tipp auf eine Auflage:** `pending = p.copy(candidates = null, faceHint = tap)`, dann `resume()`.
    - Der zweite `execute` ruft `scan(…, faceHint)` auf. Die `endId`-Prüfung und das Eintragen laufen unverändert.
    - Die Ablage an der Passe geschieht nicht noch einmal, weil `storedImageName` schon gesetzt ist.
  - **„Abbrechen“ im Auswahldialog:** Original löschen, `pending = null`, `show(ScanMessage.FaceMismatch, targetName)`.

- [ ] **Step 4: Run `:app:testDevDebugUnitTest`, expect PASS; `:app:assembleDevDebug` builds**

- [ ] **Step 5: Commit**: `app: an open face choice keeps the original and survives rotation`

### Task 7: Der Auswahldialog

**Files:**
- Create: `app/src/main/java/de/dreier/mytargets/features/detection/FaceChooserView.kt` (View: Bild eingepasst, Kreise, Tipp)
- Create: `app/src/main/java/de/dreier/mytargets/features/detection/FaceChooserGeometry.kt` (reine Rechnung)
- Create: `app/src/main/java/de/dreier/mytargets/features/training/input/FaceChooser.kt` (MaterialDialog mit `customView`)
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-de/strings.xml`
- Test: `app/src/test/java/de/dreier/mytargets/features/detection/FaceChooserGeometryTest.kt`

**Interfaces:**
- Consumes: `FaceCandidate`
- Produces:
  ```kotlin
  object FaceChooserGeometry {
      /** The photo's rectangle inside a view of viewW x viewH, fit-centre. */
      fun fitted(photoW: Int, photoH: Int, viewW: Int, viewH: Int): RectF-like (left, top, width, height as Doubles)
      /** A tap in view pixels -> relative photo point, or null outside the photo (letterbox). */
      fun relativeTap(tapX: Double, tapY: Double, photoW: Int, photoH: Int, viewW: Int, viewH: Int): Vec2?
  }
  class FaceChooser(activity: AppCompatActivity) {
      fun show(photo: File, candidates: List<FaceCandidate>, onChosen: (Vec2) -> Unit, onCancel: () -> Unit)
  }
  ```

- [ ] **Step 1: Write the failing tests** in `FaceChooserGeometryTest`:
  - `aPortraitPhotoInALandscapeViewIsCentredWithBars`: 900 × 1600 in 1000 × 1000 → links 218.75, Breite 562.5, oben 0.
  - `aTapIsMappedBackRelative`: ein Tipp in der Mitte der View → (0.5, 0.5).
  - `aTapInTheLetterboxIsNoTap`: ein Tipp bei x = 100 → `null`.

- [ ] **Step 2: Run, expect FAIL**

- [ ] **Step 3: Implement the geometry, then the view and the dialog:**
  - **Das Bild:** Das Original wird für den Dialog verkleinert dekodiert, lange Kante etwa 1024 px, EXIF-gedreht wie in `PhotoInput`.
  - **Die Kreise:** einer pro Kandidat, um seinen Mittelpunkt mit Radius × angezeigter Breite, in einer gut sichtbaren Farbe.
  - **Der Tipp:** Ein Tipp in der Bildfläche ruft `onChosen(relativeTap)` auf, egal ob er in einem Kreis liegt (Design: ein Tipp daneben geht als Vorgabe durch). Ein Tipp im Rand tut nichts.
  - **Der Dialog:** Titel aus `scan_choose_face`, ein Knopf `android.R.string.cancel`.
  - **Texte:**
    - `scan_choose_face`: deutsch „Mehrere Auflagen im Bild – tippe die gemeinte an.“
    - englisch: „Several target faces in the photo – tap the one you mean.“

- [ ] **Step 4: Run `:app:testDevDebugUnitTest`, expect PASS; `:app:assembleDevDebug` builds**

- [ ] **Step 5: Commit**: `app: the face chooser`

### Task 8: Handtest und Abschluss

**Files:**
- Modify: `docs/design/2026-11-25-face-choice-design.md`: Status „umgesetzt“, Nachtrag mit den Zahlen aus Task 4
- Create: `../Obsidian/01 Projects/MyTargets Pfeilerkennung/Handtest Auflagenwahl.md` (Checkliste, nicht im Repo)

- [ ] **Step 1: Install the build on the phone** (`./gradlew :app:installDevDebug`) und von Hand prüfen. Jede Zeile wird in der Checkliste abgehakt:
  1. Hallenfoto mit Nachbarauflage, gemeinte mittig → kein Dialog, Treffer eingetragen.
  2. Gemeinte Auflage und eine zweite gleich weit von der Mitte → Dialog. Tipp auf die gemeinte → Treffer eingetragen. „Rückgängig“ funktioniert.
  3. Dialog offen, Handy drehen → Dialog erscheint wieder. Tipp → Scan läuft.
  4. Dialog offen, „Abbrechen“ → Meldung „passt nicht zur Auflage“, nichts eingetragen.
  5. Tipp neben alle Kreise ins Leere → Meldung „Auflage nicht gefunden“.

- [ ] **Step 2: Update the design status and append the corpus numbers.** Commit: `design: face choice implemented; numbers and hand test`
