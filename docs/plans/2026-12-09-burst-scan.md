# Passe scannen: Foto um Foto mit der Kamera-App — Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** „Passe scannen“ öffnet die Kamera-App im freien Fotomodus. Nach der Rückkehr holt die App alle seither aufgenommenen DCIM-Fotos aus der Galerie, kopiert sie und wertet sie ohne Zwischendialog aus. Ohne Foto-Erlaubnis bleibt der heutige Ablauf.

**Architecture:**
- Neue Datei `NewPhotos.kt` mit Schnittstelle, `GalleryPhoto`, der reinen Auswahl (`selectScanPhotos`) und dem Warten auf fertige Fotos (`awaitScanPhotos`). Dazu `MediaStoreNewPhotos.kt` als echte Galerie.
- `PendingScan` bekommt `startedAt`. `EndScanFlow` kennt dann zwei Modi: frei (`startedAt != null`) und die heutige Schleife (`startedAt == null`, unverändert).
- Welcher Modus gilt, entscheidet die reine Funktion `scanMode(...)`. Die Rückkehr erkennt `resume()` aus `onResume`, nicht `onActivityResult`.

**Tech Stack:** Kotlin, Android `MediaStore`/`ContentResolver`, Coroutines, MaterialDialogs, JUnit 4 + Truth, Espresso-Intents (androidTest).

**Spec:** `docs/design/2026-12-09-burst-scan-design.md`, vom Nutzer am 2026-12-09 freigegeben, Branch `design/burst-scan` (3de4b82a).

## Global Constraints

- Kamera-Intent: `MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA`, `startActivityForResult` mit `REQUEST_STILL_CAMERA = 4711` (*eigene Wahl*; darf mit keinem Request-Code von EasyImage oder `GALLERY_REQUEST_CODE` kollidieren). Das Ergebnis wird nicht gelesen.
- Zeitfenster: `DATE_TAKEN` in `[startedAt − 2000 ms, returnedAt]`. Fehlt `DATE_TAKEN`, gilt `DATE_ADDED × 1000`. Nur `RELATIVE_PATH` unter `DCIM/` (API 29+), darunter `DATA` mit `/DCIM/`.
- Warten: alle 500 ms abfragen. Fertig, wenn keine Zeile im Fenster mehr `pending` ist **und** sich die Zahl 1000 ms lang nicht geändert hat. Spätestens nach 3000 ms gilt, was nicht `pending` ist.
- Höchstens `PendingScan.MAX_PHOTOS = 6`. Sind es mehr, zählen die **letzten** sechs nach `takenAt`.
- Galeriefotos werden nur gelesen, nie gelöscht oder verändert. Der Scan arbeitet auf Kopien in `File(cacheDir, "scan")`, die er nach dem Lauf wie heute die Originale löscht.
- Erlaubnis: API 33+ `READ_MEDIA_IMAGES` plus `READ_MEDIA_VISUAL_USER_SELECTED` im Manifest (damit Teilzugriff erkennbar ist), darunter `READ_EXTERNAL_STORAGE` (schon da, `maxSdkVersion 32`). Request-Code `PermissionUtils.REQUEST_PHOTOS = 1004`.
- Nach einer Verweigerung wird nie wieder gefragt: `SettingsManager.scanPhotosDeclined = true`. Die Erlaubnis wird vor jedem Scan geprüft; ist sie da, gilt der freie Modus wieder.
- Teilzugriff (Android 14+) gilt wie verweigert. Einmal je Prozess kommt der Hinweis „Für den schnellen Scan „Alle Fotos“ erlauben“.
- Kein Foto gefunden: Hinweis „Kein neues Foto gefunden“, `pending = null`, kein Wechsel in die Schleife.
- Ab dem Einsammeln läuft alles wie im Mehrfoto-Scan: `attachMissing`, `startRun`, Auflagenwahl, Meldungen, Rückgängig.
- Texte deutsch (`values-de`) und englisch (`values`).
- `JAVA_HOME=C:/Users/olive/jdks/jdk-17.0.20.1+1` gilt für jeden Gradle-Aufruf. Branch `plan/burst-scan` auf `design/burst-scan`, ohne PR.
- Connected-Tests deinstallieren `de.dreier.mytargets.debug` samt Daten. Vorher sichern mit `adb exec-out run-as de.dreier.mytargets.debug tar cf - databases files > ../MyTargets-learn/debug-app-backup-<datum>.tar` (Git Bash: `MSYS_NO_PATHCONV=1`) und danach zurückspielen. Die Trainingsdaten des Nutzers liegen dort.

## Review Focus

1. **Die Kamera-App ist beim Zurückkommen noch nicht fertig.** Das letzte Foto fehlt in der ersten Abfrage oder ist noch `pending`. Erwartet: Es wird mit ausgewertet (Task 2, `aLatePhotoIsWaitedFor`).
2. **Ein Foto von kurz vor dem Scan**, älter als 2 s, zum Beispiel das letzte Foto der vorigen Passe. Erwartet: Es wird nicht genommen (Task 2, `aPhotoFromBeforeTheScanIsLeftOut`).
3. **Zweimal hintereinander scannen.** Die Fotos des ersten Scans liegen noch im Fenster des zweiten, wenn dieser innerhalb von 2 s startet. Erwartet: Der zweite nimmt nur Fotos ab seinem eigenen `startedAt − 2 s`. Das ist hingenommen und durch die Fenstergrenze abgedeckt (Task 2, Fenstergrenze).
4. **Rotation oder Prozesstod, während die Kamera offen ist.** Erwartet: Nach der Rückkehr wird genau einmal eingesammelt, nicht doppelt und nicht gar nicht (Task 5, `aRecreatedActivityCollectsOnce`).
5. **Ein Galeriefoto lässt sich nicht kopieren**, etwa weil es gelöscht wurde oder die URI ungültig ist. Erwartet: Es wird weggelassen, die übrigen zählen, und ohne lesbare Kopie gilt „Kein neues Foto gefunden“ (Task 5, `anUncopyablePhotoIsLeftOut`).

---

### Task 1: Versuch auf dem S25 (Tor für alles Weitere)

Ein Wegwerf-Versuch, der nicht committet wird. Er klärt zwei Fragen: Kommt die App erst mit Zurück wieder nach vorn, und wann stehen die Fotos fertig im `MediaStore`? Der Nutzer muss dafür am Handy sein.

**Files:**
- Create (nicht committen): `app/src/androidTest/java/de/dreier/mytargets/spike/StillCameraSpikeTest.kt`

- [ ] **Step 1: Write the spike test.** Er startet eine leere `ComponentActivity` (`ActivityScenario`), ruft `startActivityForResult(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 4711)` auf und loggt unter dem Tag `SPIKE` mit `SystemClock.elapsedRealtime()`: Start, jedes `onPause`/`onResume` (über `ActivityLifecycleCallbacks`) und `onActivityResult` mit `resultCode`. Ab dem ersten `onResume` nach dem Start fragt er 4 s lang alle 250 ms `MediaStore.Images` mit `DATE_TAKEN >= start − 2000` ab und loggt je Zeile `DISPLAY_NAME`, `DATE_TAKEN`, `IS_PENDING`, `RELATIVE_PATH` und `MIME_TYPE`. Er wartet höchstens 5 min auf die Rückkehr.
- [ ] **Step 2: Run with the user.** Sichern (siehe Global Constraints), dann `adb shell pm grant de.dreier.mytargets.debug android.permission.READ_MEDIA_IMAGES` nach der Installation und `./gradlew :app:connectedDevDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.dreier.mytargets.spike.StillCameraSpikeTest`. Der Nutzer macht 3 Fotos schnell hintereinander und drückt Zurück. Mitlesen mit `adb logcat -s SPIKE`.
- [ ] **Step 3: Decide.** Weiter nur, wenn (a) `onResume` erst nach Zurück kommt, (b) alle 3 Fotos spätestens 3 s nach diesem `onResume` ohne `IS_PENDING` dastehen und (c) `RELATIVE_PATH` mit `DCIM/` beginnt sowie `MIME_TYPE` `image/jpeg` ist. Kommt `onActivityResult` vor dem Zurück, ist das in Ordnung, weil das Design es ignoriert. Weicht etwas ab: anhalten, dem Nutzer berichten und das Design anpassen.
- [ ] **Step 4: Record.** Die Messwerte kommen als „Nachtrag 2026-12-xx: Versuch auf dem S25“ ans Ende des Designs. Den Spike-Test löschen, die App-Daten zurückspielen.

```bash
git add docs/design/2026-12-09-burst-scan-design.md
git commit -m "docs: burst scan, S25 spike results"
```

### Task 2: Auswahl und Warten (reine Logik)

**Files:**
- Create: `app/src/main/java/de/dreier/mytargets/features/training/input/NewPhotos.kt`
- Test: `app/src/test/java/de/dreier/mytargets/features/training/input/NewPhotosTest.kt`

**Interfaces:**
- Produces:
  - `data class GalleryPhoto(val id: Long, val takenAt: Long, val displayName: String, val pending: Boolean)`. *Eigene Abweichung vom Design:* `id` statt `Uri`, damit die Logik ohne Android testbar ist. Die URI entsteht in Task 3 aus `id`.
  - `interface NewPhotos { suspend fun takenBetween(from: Long, to: Long): List<GalleryPhoto>; suspend fun copyTo(photo: GalleryPhoto, dir: File): File? }`
  - `data class ScanPhotos(val photos: List<GalleryPhoto>, val taken: Int)`: `photos` hat höchstens 6 Einträge, älteste zuerst; `taken` zählt alle fertigen im Fenster.
  - `fun selectScanPhotos(found: List<GalleryPhoto>, startedAt: Long, returnedAt: Long): ScanPhotos`
  - `suspend fun awaitScanPhotos(source: NewPhotos, startedAt: Long, returnedAt: Long, now: () -> Long, sleep: suspend (Long) -> Unit): ScanPhotos`
  - Konstanten im `companion`-losen Top-Level: `LEAD_MS = 2000L`, `POLL_MS = 500L`, `STABLE_MS = 1000L`, `MAX_WAIT_MS = 3000L`.

- [ ] **Step 1: Write the failing tests** (JUnit 4 + Truth, `runBlocking`, eine Fake-`NewPhotos`, die je Abfrage die nächste Liste aus einer Folge liefert, und eine Fake-Uhr, die `sleep` vorstellt):
  - `aPhotoFromBeforeTheScanIsLeftOut`: `startedAt = 10_000`; Fotos bei 7_999, 8_000 und 12_000. Erwartet: `photos.map { it.takenAt } == [8_000, 12_000]`.
  - `aPhotoAfterTheReturnIsLeftOut`: `returnedAt = 20_000`; Foto bei 20_001 fehlt, Foto bei 20_000 ist dabei.
  - `moreThanSixKeepTheLastSix`: 8 Fotos bei 11_000..18_000. Erwartet: `taken == 8` und `photos.first().takenAt == 13_000`.
  - `pendingPhotosAreNotTaken`: Ein Foto mit `pending = true` ist nicht in `photos` und nicht in `taken`.
  - `aLatePhotoIsWaitedFor`: Folge: Abfrage 1 liefert 2 fertige und 1 `pending`, Abfrage 2 liefert 3 fertige, danach immer 3 fertige. Erwartet: 3 Fotos, und die Gesamtwartezeit ist `>= STABLE_MS`.
  - `aPhotoThatAppearsLateIsWaitedFor`: Folge [2 fertige], [3 fertige], [3], [3], [3]. Erwartet: 3 Fotos.
  - `nothingFoundGivesUpAfterThreeSeconds`: Die Fake-Galerie liefert immer leer. Erwartet: `photos` leer, und die Fake-Uhr steht bei `>= MAX_WAIT_MS` und `< MAX_WAIT_MS + POLL_MS`.
  - `aStillPendingPhotoIsDroppedAtTheLimit`: Die Fake-Galerie liefert immer 1 fertiges und 1 `pending`. Erwartet: nach `MAX_WAIT_MS` 1 Foto.
- [ ] **Step 2: Run, expect compile errors.** `./gradlew :app:testDevDebugUnitTest --tests '*NewPhotosTest*'`
- [ ] **Step 3: Implement** `selectScanPhotos` (filtern, nach `takenAt` sortieren, `takeLast(MAX_PHOTOS)`) und `awaitScanPhotos`. Letzteres fragt sofort ab, dann alle `POLL_MS`. Es merkt sich die Zeit der letzten Änderung der Zahl fertiger Fotos im Fenster und hört auf, wenn keine Zeile im Fenster `pending` ist, die Zahl `> 0` ist und seit `STABLE_MS` gleich blieb, oder spätestens bei `MAX_WAIT_MS`. Die Abfrage reicht immer `takenBetween(startedAt − LEAD_MS, returnedAt)`.
- [ ] **Step 4: Run, expect green.** Gleicher Befehl.
- [ ] **Step 5: Commit.** `git commit -m "app: choose and wait for the photos of a burst scan"`

### Task 3: Galerie aus dem MediaStore und Erlaubnis

**Files:**
- Create: `app/src/main/java/de/dreier/mytargets/features/training/input/MediaStoreNewPhotos.kt`
- Modify: `app/src/main/AndroidManifest.xml` (zwei Berechtigungen)
- Modify: `app/src/main/java/de/dreier/mytargets/utils/PermissionUtils.kt`
- Test: `app/src/androidTest/java/de/dreier/mytargets/features/training/input/MediaStoreNewPhotosTest.kt`

**Interfaces:**
- Consumes: `NewPhotos`, `GalleryPhoto` (Task 2).
- Produces:
  - `class MediaStoreNewPhotos(context: Context) : NewPhotos`. Fragt auf `Dispatchers.IO` ab. `copyTo` öffnet `ContentUris.withAppendedId(EXTERNAL_CONTENT_URI, id)` und schreibt nach `File(dir, "burst-${id}.jpg")`. Bei `IOException`, `SecurityException` oder `FileNotFoundException` gibt es `null` zurück und löscht die halbe Datei.
  - `enum class PhotoAccess { FULL, PARTIAL, NONE }`
  - `PermissionUtils.photoAccess(context): PhotoAccess`, `PermissionUtils.requestPhotos(activity)`, `const val REQUEST_PHOTOS = 1004`. Ab API 34 gilt `PARTIAL`, wenn nur `READ_MEDIA_VISUAL_USER_SELECTED` erteilt ist. Ab API 33 fragt `requestPhotos` nach `arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)`, darunter nach `READ_EXTERNAL_STORAGE`.

- [ ] **Step 1: Write the failing test** (`GrantPermissionRule` für `READ_MEDIA_IMAGES`, nur ab API 33; das S25 hat API 35+). `aPhotoInDcimIsFoundAndCopied`: Ein 1-KB-JPEG-Byte-Array unter `RELATIVE_PATH = "DCIM/MyTargetsTest/"` mit `DATE_TAKEN = now` einfügen. Erwartet: `takenBetween(now − 2000, now + 1000)` enthält es, und `copyTo` liefert eine Datei mit denselben Bytes. Im `finally` den Eintrag löschen. `aPictureOutsideDcimIsIgnored`: dasselbe unter `Pictures/MyTargetsTest/`, erwartet nicht gefunden.
- [ ] **Step 2: Implement.** `IS_PENDING` wird nur ab API 29 abgefragt, darunter gilt immer `false`. *Eigene Wahl:* `MATCH_INCLUDE_PENDING` über `MediaStore.setIncludePending(uri)` (API 29) beziehungsweise `QUERY_ARG_MATCH_PENDING` (API 30+), damit `pending`-Zeilen überhaupt sichtbar sind.
- [ ] **Step 3: Run on the S25** (vorher sichern): `./gradlew :app:connectedDevDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.dreier.mytargets.features.training.input.MediaStoreNewPhotosTest`. Erwartet: 2/2 grün. Danach zurückspielen.
- [ ] **Step 4: Commit.** `git commit -m "app: read new camera photos from the MediaStore"`

### Task 4: Zustand und Modus

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/PendingScan.kt`
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/EndScanFlow.kt` (nur die Top-Level-Funktionen `resumeStep`, neu `scanMode`)
- Modify: `app/src/main/java/de/dreier/mytargets/features/settings/SettingsManager.kt`
- Test: `app/src/test/java/de/dreier/mytargets/features/training/input/PendingScanTest.kt`, `EndScanFlowStepsTest.kt`

**Interfaces:**
- Consumes: `PhotoAccess` (Task 3).
- Produces:
  - `PendingScan.startedAt: Long? = null` als viertes Feld, vor `candidates`. Bundle-Schlüssel `"started_at"`, nur geschrieben, wenn nicht null.
  - `ResumeStep.COLLECT_PHOTOS`: `resumeStep` liefert es, wenn `capturing && startedAt != null && photos.isEmpty()`, und zwar vor `WAIT_FOR_CAMERA`.
  - `enum class ScanMode { FREE, ASK_PHOTOS, LOOP }`
  - `internal fun scanMode(stillCameraAvailable: Boolean, access: PhotoAccess, declined: Boolean): ScanMode`: ohne Kamera-App `LOOP`; bei `FULL` `FREE`; bei `PARTIAL` `LOOP`; bei `NONE` und `declined` `LOOP`, sonst `ASK_PHOTOS`.
  - `SettingsManager.scanPhotosDeclined: Boolean` in `preferences`, Standard `false`.

- [ ] **Step 1: Write the failing tests.**
  - `PendingScanTest`: `startedAtSurvivesTheBundle` (`PendingScan(1, emptyList(), true, startedAt = 42)` übersteht `toBundle`/`fromBundle` gleich) und `anOldBundleHasNoStartedAt`.
  - `EndScanFlowStepsTest`: `aFreeScanWithoutPhotosCollects` (`resumeStep(PendingScan(1, [], true, startedAt = 5)) == COLLECT_PHOTOS`), `aLoopScanWithoutPhotosWaits` (ohne `startedAt` `WAIT_FOR_CAMERA`), dazu eine Tabelle `scanModeTable` über alle 2 × 3 × 2 Kombinationen mit den Erwartungen von oben.
- [ ] **Step 2: Run, expect failures.** `./gradlew :app:testDevDebugUnitTest --tests '*PendingScanTest*' --tests '*EndScanFlowStepsTest*'`
- [ ] **Step 3: Implement.** Alle bestehenden Aufrufe mit Positionsargumenten nach `capturing` auf benannte Argumente umstellen.
- [ ] **Step 4: Run, expect green.** Gleicher Befehl, dazu `./gradlew :app:compileDevDebugKotlin`.
- [ ] **Step 5: Commit.** `git commit -m "app: a pending scan knows when its free camera started"`

### Task 5: Der freie Modus im Ablauf

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/EndScanFlow.kt`
- Modify: `app/src/main/java/de/dreier/mytargets/features/training/input/InputActivity.kt` (Zeilen um 205–240: `onPause`, `onActivityResult`, `onRequestPermissionsResult`)
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-de/strings.xml`
- Test: `app/src/androidTest/java/de/dreier/mytargets/features/training/input/EndScanFlowTest.kt`

**Interfaces:**
- Consumes: alles aus den Tasks 2 bis 4.
- Produces:
  - `EndScanFlow.newPhotos: (Context) -> NewPhotos` als `@VisibleForTesting internal var` im `companion`, Standard `::MediaStoreNewPhotos`.
  - `EndScanFlow.onPause()` (aus `InputActivity.onPause`) und `EndScanFlow.onPhotosPermissionResult(granted: Boolean)`.
  - Strings `scan_photos_rationale`, `scan_no_new_photo`, `scan_partial_photo_access`, `scan_last_photos` (Format „Die letzten %1$d von %2$d Fotos werden ausgewertet“).

Verhalten. Die Texte und die Feldnamen der Flags legt der Bauende fest.

- `requestCamera()`: Ist die Kamera-Berechtigung da, entscheidet `scanMode(...)`. `stillCameraAvailable` heißt `Intent(INTENT_ACTION_STILL_IMAGE_CAMERA).resolveActivity(packageManager) != null`.
  - `FREE`: `startFree()`.
  - `ASK_PHOTOS`: erst ein Dialog mit `scan_photos_rationale` und „OK“, dann `PermissionUtils.requestPhotos`.
  - `LOOP`: `startScan()` wie heute. Bei `PARTIAL` zeigt die App einmal je Prozess vorher die Snackbar `scan_partial_photo_access`.
- `onPhotosPermissionResult(granted)`: `granted` → `startFree()`. Sonst `scanPhotosDeclined = true` und `startScan()`.
- `startFree()`: `pending = PendingScan(endId, [], capturing = true, startedAt = System.currentTimeMillis())`, `stillCameraOut = true`, Intent starten. Bei `ActivityNotFoundException` `startedAt = null` und weiter mit `openCamera()`.
- `onPause()`: Ist `stillCameraOut` gesetzt, auch `leftForCamera = true`.
- `onActivityResult(REQUEST_STILL_CAMERA, …)`: nur loggen und zurück; das Ergebnis geht nicht an EasyImage.
- `resume()`: Bei `ResumeStep.COLLECT_PHOTOS` gilt `stillCameraOut && !leftForCamera`: Die Kamera ist noch nicht vorn, also warten. Sonst `collect(p)`, genau einmal. Ein Flag `collecting` sperrt wie `attaching`, und beide Kamera-Flags werden zurückgesetzt.
- `collect(p)`: `returnedAt = now`, `awaitScanPhotos(newPhotos(activity), …)`. Jedes Foto per `copyTo(File(cacheDir, "scan"))` kopieren und `null` weglassen.
  - Keine Kopie: Snackbar `scan_no_new_photo`, `pending = null`.
  - Sonst bei `taken > photos.size` ein Toast `scan_last_photos`. Dann `pending = p.copy(photos = kopien.map { PendingPhoto(it.path, null) }, capturing = false)`, `attachMissing` und `resume()`. Daraus folgt `EVALUATE` und `startRun` wie heute.
  - Ist die Activity inzwischen weg, bleiben die Kopien liegen. Der gespeicherte `pending` hat dann noch keine Fotos und sammelt nach dem Neuaufbau wieder ein. Kopien gleichen Namens werden überschrieben, weil der Name aus `id` kommt.

- [ ] **Step 1: Write the failing tests.** In `setUp` der bestehenden Tests `SettingsManager.scanPhotosDeclined = true`, damit sie die Schleife prüfen. Neue Tests in einer eigenen Klasse `BurstScanFlowTest` (gleiche Regeln wie `EndScanFlowTest`, zusätzlich `GrantPermissionRule` für `READ_MEDIA_IMAGES`; `intending(hasAction(INTENT_ACTION_STILL_IMAGE_CAMERA)).respondWith(RESULT_CANCELED)`). Eine Fake-`NewPhotos` liefert Kopien von `corpusPhoto()` (wie in `EndScanFlowTest`):
  - `twoPhotosAreEvaluatedWithoutADialog`: Erwartet 2 `EndImage`s an der Passe, Treffer eingetragen, kein „Noch ein Foto“ auf dem Schirm.
  - `onePhotoIsEvaluated`
  - `eightPhotosEvaluateTheLastSix`: Erwartet 6 `EndImage`s, und die Fake hat die Kopie von `id` 3..8 bekommen.
  - `noPhotoEndsTheScan`: Erwartet keine `EndImage`, alle Treffer `NOTHING_SELECTED` und den Text `scan_no_new_photo` auf dem Schirm.
  - `anUncopyablePhotoIsLeftOut`: `copyTo` liefert für eines von zwei Fotos `null`. Erwartet 1 `EndImage`.
  - `aLatePhotoIsEvaluated`: Die Fake liefert zuerst 1 fertiges und 1 `pending`, dann 2 fertige. Erwartet 2 `EndImage`s.
  - `anEarlyCameraResultDoesNotCollect`: `onActivityResult` kommt, bevor `onPause` gesehen wurde. Erwartet: `takenBetween` wurde nicht aufgerufen, solange die Activity vorn bleibt.
  - `aRecreatedActivityCollectsOnce`: Während die Kamera „offen“ ist, `scenario.recreate()`. Erwartet: `takenBetween`-Aufrufe aus genau einem Einsammeln und genau 2 `EndImage`s.
  - `aDeclinedPermissionIsNotAskedAgain`: Ohne `GrantPermissionRule`, mit `scanPhotosDeclined = true`. Erwartet `intended(hasAction(ACTION_IMAGE_CAPTURE))` und `INTENT_ACTION_STILL_IMAGE_CAMERA` null Mal.
  - `galleryPhotosAreNeverDeleted`: Die Fake merkt sich ihre Quelldateien. Erwartet: Nach dem Lauf existieren alle noch, und `File(cacheDir, "scan")` ist leer.
- [ ] **Step 2: Implement** wie oben beschrieben.
- [ ] **Step 3: Run unit tests and build.** `./gradlew :app:testDevDebugUnitTest :app:assembleDevDebug`, erwartet grün.
- [ ] **Step 4: Run the device tests on the S25** (vorher sichern): `./gradlew :app:connectedDevDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.package=de.dreier.mytargets.features.training.input`. Erwartet: alle grün, auch die bisherigen `EndScanFlowTest`. Danach zurückspielen.
- [ ] **Step 5: Commit.** `git commit -m "app: scan an end photo after photo with the camera app"`

### Task 6: Handtest im Training und Abschluss

- [ ] **Step 1:** `./gradlew :app:installDevDebug` (installiert über die bestehende App, die Daten bleiben). Der Nutzer prüft im Training. Die Checkliste kommt in den Vault als „Handtest Foto um Foto.md“:
  1. Beim ersten Scan wird die Erlaubnis erklärt und erfragt, danach nie wieder.
  2. Die Kamera öffnet im Fotomodus, mehrere Fotos ohne Tipp in der App, Zurück startet die Auswertung.
  3. Auch das zuletzt ausgelöste Foto zählt (Meldung „… aus N Fotos“).
  4. Die Galerie enthält alle Fotos unverändert. Die Korpus-Abholung aus `DCIM/Camera` funktioniert wie bisher.
  5. Kein Foto: Hinweis, nichts eingetragen.
  6. Mehr als 6 Fotos: Hinweis, die letzten 6 werden ausgewertet.
  7. Handy in der Tasche: Die Auswertung läuft zu Ende wie im Mehrfoto-Scan.
- [ ] **Step 2:** Nachtrag ins Design (Status, Messwerte, Abweichungen), Vault-Projektnotiz aktualisieren. Commit `docs: burst scan hand test`.
