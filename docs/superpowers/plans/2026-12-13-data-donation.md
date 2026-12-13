# Datenspende Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ein Menüpunkt „Daten spenden“ lädt eine gesäuberte Sicherungs-ZIP per HTTP PUT auf eine widerrufbare OpenCloud-Datei-Ablage; Scan-Kopien behalten künftig die Kamera-Metadaten ohne GPS.

**Architecture:** Neues Paket `features/settings/donation/` mit drei Teilen. `DonationPackage` baut die ZIP aus einer gesäuberten Kopie der Datenbank. `DonationUpload` schickt sie per OkHttp. `DonationPreference` zeigt Dialog, Fortschritt und Ergebnis. Unabhängig davon kopiert `EndPhotoStore.store` ausgewählte EXIF-Felder in die Kopie.

**Tech Stack:** Kotlin, AndroidX Preference, Room/SQLite, OkHttp 4.12.0 (schon in der App), androidx.exifinterface, JUnit4 + MockWebServer (neu, nur Test), Instrumented Tests auf dem S25.

**Spec:** `docs/design/2026-12-13-data-donation-design.md`

## Global Constraints

- Branch `feature/data-donation` (von `plan/burst-scan`). Nichts pushen.
- `BuildConfig.DONATION_URL` und `BuildConfig.DONATION_PASSWORD` kommen aus `gradle-local.properties` (`DONATION_URL`, `DONATION_PASSWORD`). Fehlen sie, sind sie `""`. Die Werte nie ins Repo, in Logs oder in Tests schreiben.
- `DONATION_ADMIN_*` aus `gradle-local.properties` kommt NICHT in die App.
- Der Menüpunkt ist unsichtbar, wenn `DONATION_URL` leer ist.
- Weder GPS noch `Training.location` verlassen das Gerät. In der Spende gilt: `Training.archerSignatureId` und `witnessSignatureId` sind NULL, die Tabelle `Signature` ist leer.
- Die Spende ändert nichts an `database.db` und nichts an den Bildern auf dem Gerät.
- Dateiname: `mytargets-<8 Zeichen Kennung>-<yyyyMMdd-HHmmss>.zip`. Die Kennung kommt aus der Zufalls-UUID pro Installation, Schlüssel `donation_install_id` in den Default-SharedPreferences.
- Auth: Basic `public:<DONATION_PASSWORD>`, Methode PUT, URL `DONATION_URL + Dateiname`.
- Texte auf Deutsch (`values-de`) und Englisch (`values`), Schlüssel mit Präfix `donation_`.
- Commits enden mit `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- Kein Netz oder Server antwortet 401/404 (Link widerrufen): Es erscheint eine verständliche Fehlermeldung mit „Erneut versuchen“, kein Absturz. Test in Task 2: `uploadReportsRevokedLink`.
- Großer Bestand (Hunderte Passenfotos, ZIP > 100 MB): Upload aus einer Datei streamen, nicht in den Speicher laden; Zeitlimit für das Schreiben großzügig (5 min). Test in Task 2: `uploadStreamsFromFile` prüft den Body anhand der Dateilänge.
- Ein Bild aus `imageDAO` fehlt auf der Platte: Die ZIP wird trotzdem gebaut (wie `BackupUtils`). Test in Task 2: `packageSkipsMissingImages`.
- Drehen oder Verlassen des Bildschirms während des Uploads: kein Absturz durch ein abgelöstes Fragment. Die Arbeit läuft im `lifecycleScope` des Fragments, UI-Updates nur bei `isAdded`. Handtest in Task 3.
- Die Temp-ZIP und die DB-Kopie bleiben nicht im Cache liegen, weder nach Erfolg noch nach Fehler. Test in Task 2: `packageCleansUp`.

---

### Task 1: Kamera-Metadaten in Scan-Kopien

**Files:**
- Modify: `app/src/main/java/de/dreier/mytargets/features/detection/EndPhotoStore.kt` (`store`)
- Test: `app/src/androidTest/java/de/dreier/mytargets/features/detection/EndPhotoStoreDeviceTest.kt`

**Interfaces:**
- Produces: `EndPhotoStore.CARRIED_EXIF_TAGS: List<String>` = `TAG_FOCAL_LENGTH_IN_35MM_FILM, TAG_FOCAL_LENGTH, TAG_MAKE, TAG_MODEL, TAG_DATETIME_ORIGINAL, TAG_OFFSET_TIME_ORIGINAL`.

- [ ] **Step 1: Failing device test** `storeCarriesCameraExifButNoLocation`. Das Original ist ein JPEG, das der Test selbst schreibt, mit `FocalLengthIn35mmFilm=24`, `FocalLength="5400/1000"`, `Make="TestMake"`, `Model="TestModel"`, `DateTimeOriginal`, GPS-Breite/Länge über `setLatLong(52.0, 9.0)` und `Orientation=ROTATE_90`. Nach `store` gilt für die Kopie: Brennweite 24, Make und Model übernommen, `latLong == null`, Orientierung `NORMAL`.
- [ ] **Step 2: Run** `./gradlew :app:connectedDevDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.dreier.mytargets.features.detection.EndPhotoStoreDeviceTest`. Erwartet: FAIL bei der Brennweite.
- [ ] **Step 3: Implement.** Nach dem Schreiben der Kopie in `store` die Kopie mit `ExifInterface(file.path)` öffnen, jedes vorhandene Feld aus `CARRIED_EXIF_TAGS` vom Original setzen, `TAG_ORIENTATION` auf `NORMAL` setzen und `saveAttributes()` aufrufen. Schlägt das fehl, die Kopie trotzdem behalten: Timber-Warnung, kein Throw. Fehlende Metadaten dürfen den Scan nicht verhindern.
- [ ] **Step 4: Run** wie Step 2, dazu den Rest von `EndPhotoStoreDeviceTest`. Erwartet: PASS.
- [ ] **Step 5: Commit** `app: scan copies keep focal length and camera, never the location`.

### Task 2: Paket und Upload

**Files:**
- Modify: `app/build.gradle` (zwei `buildConfigField "String"` in `defaultConfig`, gelesen mit `project.findProperty("DONATION_URL") ?: ""`, String-Escaping beachten: das Passwort enthält `&`, `]`, `~`, `` ` ``; `testImplementation "com.squareup.okhttp3:mockwebserver:4.12.0"` über `libs.versions.toml`)
- Create: `app/src/main/java/de/dreier/mytargets/features/settings/donation/DonationPackage.kt`
- Create: `app/src/main/java/de/dreier/mytargets/features/settings/donation/DonationUpload.kt`
- Test: `app/src/test/java/de/dreier/mytargets/features/settings/donation/DonationUploadTest.kt`
- Test: `app/src/androidTest/java/de/dreier/mytargets/features/settings/donation/DonationPackageDeviceTest.kt`

**Interfaces:**
- Produces: `object DonationPackage { fun build(context: Context, database: AppDatabase, cacheDir: File): File }` liefert die ZIP im `cacheDir`. Den Aufräumschritt übernimmt der Aufrufer, siehe `DonationUpload.donate`.
- Produces: `object DonationUpload { fun fileName(installId: String, now: java.time.LocalDateTime): String; fun installId(prefs: SharedPreferences): String; fun upload(client: OkHttpClient, baseUrl: String, password: String, name: String, zip: File): Result }` mit `sealed interface Result { object Done; data class Failed(val httpCode: Int?, val message: String) }`.
- Produces: `suspend fun donate(context: Context): DonationUpload.Result` in `DonationUpload.kt`, auf `Dispatchers.IO`. Baut das Paket, lädt es hoch und löscht die ZIP in `finally`.

- [ ] **Step 1: Failing unit tests** in `DonationUploadTest`:
  - `fileNameHasIdAndTimestamp`: `fileName("a1b2c3d4", LocalDateTime.of(2026,12,13,15,4,5)) == "mytargets-a1b2c3d4-20261213-150405.zip"`.
  - `uploadPutsWithBasicAuth`: MockWebServer antwortet 201. Request-Methode `PUT`, Pfad `/drop/mytargets-x.zip`, `Authorization == Credentials.basic("public", "p&]~`")`, Ergebnis `Done`.
  - `uploadReportsRevokedLink`: Server antwortet 401 bzw. 404, Ergebnis `Failed(401, …)` bzw. `Failed(404, …)`.
  - `uploadReportsNoNetwork`: Server ist heruntergefahren, Ergebnis `Failed(null, …)`.
  - `uploadStreamsFromFile`: eine 5-MB-Temp-Datei, `bodySize` am Server == Dateilänge.
- [ ] **Step 2: Run** `./gradlew :app:testDevDebugUnitTest --tests '*DonationUploadTest*'`. Erwartet: FAIL, nicht kompiliert.
- [ ] **Step 3: Implement `DonationUpload`.** `installId` erzeugt eine UUID, nimmt die ersten 8 Zeichen ohne Bindestriche und speichert sie unter `donation_install_id`. Der Body ist `zip.asRequestBody("application/zip".toMediaType())`. Ein 2xx-Code ist `Done`, jeder andere Code `Failed(code, …)`, eine `IOException` `Failed(null, …)`.
- [ ] **Step 4: Run** wie Step 2. Erwartet: PASS.
- [ ] **Step 5: Failing device tests** in `DonationPackageDeviceTest`, gegen eine In-Memory-Datenbank oder eine Temp-Datenbank mit einem Training (`location="Hannover"`, Unterschrift-IDs gesetzt), einer `Signature`-Zeile und zwei Bilddateien, von denen eine fehlt:
  - `packageStripsLocationAndSignatures`: In der ZIP gibt es `/data.db`. Darin ist `location` leer oder NULL, beide Unterschrift-IDs sind NULL, `Signature` hat 0 Zeilen.
  - `packageLeavesDeviceDataUntouched`: Die Original-DB hat danach weiter `location="Hannover"` und eine Signature.
  - `packageSkipsMissingImages`: Die ZIP enthält das vorhandene Bild und kein Eintrag für das fehlende.
  - `packageCleansUp`: Nach `build` liegt im `cacheDir` nur die ZIP, keine DB-Kopie.
- [ ] **Step 6: Run** `./gradlew :app:connectedDevDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.dreier.mytargets.features.settings.donation.DonationPackageDeviceTest`. Erwartet: FAIL.
- [ ] **Step 7: Implement `DonationPackage.build`.** Vor dem Kopieren `database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)")` ausführen. Dann `database.db` in den Cache kopieren, die Kopie mit `SQLiteDatabase.openDatabase` öffnen und darin `UPDATE Training SET location = '', archerSignatureId = NULL, witnessSignatureId = NULL` sowie `DELETE FROM Signature` ausführen und schließen. Danach mit derselben Eintragsstruktur wie `BackupUtils` (`/data.db`, `/<bild>`) zippen und die DB-Kopie in `finally` löschen. Die Bildliste kommt aus `database.imageDAO().loadAllFileNames()`.
- [ ] **Step 8: Run** wie Step 6. Erwartet: PASS.
- [ ] **Step 9: Commit** `app: data donation package and upload`.

### Task 3: Menüpunkt und Ablauf

**Files:**
- Create: `app/src/main/java/de/dreier/mytargets/features/settings/donation/DonationPreference.kt`
- Modify: `app/src/main/res/xml/preferences.xml` (Eintrag `donation` direkt nach dem `backup`-Screen)
- Modify: `app/src/main/java/de/dreier/mytargets/features/settings/MainSettingsFragment.kt` (in `onCreatePreferences`: `findPreference("donation")?.isVisible = BuildConfig.DONATION_URL.isNotEmpty()`, Klick öffnet den Ablauf)
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-de/strings.xml`

**Interfaces:**
- Consumes: `donate(context): DonationUpload.Result` aus Task 2.

- [ ] **Step 1: Texte.** Englisch und Deutsch, Deutsch hier fest:
  - `donation_title` = „Daten spenden“
  - `donation_summary` = „Fotos und Trainings an den Entwickler der Beta senden“
  - `donation_confirm` = „Gesendet werden alle Trainings, Bögen, Pfeile und Passenfotos dieser App, ohne Ort und ohne Unterschriften. Sie gehen an den Entwickler der Beta und helfen, die Pfeilerkennung zu verbessern.“
  - `donation_send` = „Senden“
  - `donation_progress` = „Wird gesendet …“
  - `donation_done` = „Danke! Deine Daten sind angekommen.“
  - `donation_failed` = „Senden hat nicht geklappt. Bitte Internetverbindung prüfen und erneut versuchen.“
  - `donation_link_closed` = „Die Datenspende ist zurzeit geschlossen.“ (bei 401, 403 oder 404)
  - `donation_retry` = „Erneut versuchen“
- [ ] **Step 2: Implement.** Der Ablauf: Bestätigungsdialog, dann ein nicht abbrechbarer Fortschrittsdialog, `lifecycleScope.launch { donate() }`, danach je nach Ergebnis ein Dialog. Bei `Failed` zeigt der Dialog „Erneut versuchen“, das den Ablauf ab dem Senden neu startet. Dialoge nur zeigen, wenn das Fragment `isAdded` ist.
- [ ] **Step 3: Build und Installation** `./gradlew :app:installDevDebug`. Erwartet: BUILD SUCCESSFUL.
- [ ] **Step 4: Handtest auf dem S25.**
  - Einstellungen zeigen „Daten spenden“. Spenden und prüfen, dass die ZIP über `DONATION_ADMIN_URL` (PROPFIND, GET) ankommt.
  - Die geladene `data.db` hat keinen Ort und keine Unterschriften. Nach einem neuen Scan hat die Scan-Kopie eine Brennweite und kein GPS.
  - Im Flugmodus erscheint die Fehlermeldung mit „Erneut versuchen“.
  - Drehen während des Uploads führt zu keinem Absturz.
  - Die Testspende danach über den Admin-Link löschen.
- [ ] **Step 5: Gegenprobe ohne Link.** `DONATION_URL` vorübergehend auskommentieren, `./gradlew :app:assembleDevDebug` ausführen und prüfen, dass `BuildConfig.DONATION_URL == ""` ist. Der Punkt ist unsichtbar, das zeigt ein Blick auf das installierte Build oder die generierte BuildConfig. Danach wieder einkommentieren.
- [ ] **Step 6: Commit** `app: settings entry to donate the app's data to the beta developer`, zusammen mit Entwurf und Plan unter `docs/`.
