# Passe scannen: Foto um Foto mit der Kamera-App — Design

Datum: 2026-12-09
Status: Design, noch nicht umgesetzt
Basis: Branch `plan/multi-photo-scan` (`3ac2d9d8`), Handtest dort noch offen
Vorgänger: `2026-12-03-multi-photo-scan-design.md` (mehrere Fotos je Passe,
Dialog „Foto N aufgenommen“), `2026-09-24-app-integration-scan-design.md` (8b)

## Ziel und Anlass

Seit dem Mehrfoto-Scan öffnet „Passe scannen“ die Kamera-App für jedes Foto
einzeln (`EasyImage.openCameraForImage`, also `ACTION_IMAGE_CAPTURE`). Pro
Foto heißt das: Kamera startet, Auslösen, Häkchen in der Kamera, zurück in die
App, Dialog „Noch ein Foto / Auswerten / Verwerfen“. Am 8.12.2026 (erstes
Training mit dem Mehrfoto-Scan) hat das an der Scheibe so lange gedauert, dass
der Schütze für die letzten neun Passen nur noch fotografiert hat, „um den
Trainingsablauf der anderen Schützen nicht zu verzögern“.

Außerdem hat der Schütze zu jeder gescannten Passe **zusätzlich** zwei bis drei
Fotos mit der normalen Kamera gemacht, nur für den Korpus: die Fotos der App
landen nicht in der Galerie und sind verkleinert (rund 0,7 MB statt 3 MB, ohne
die Kameradaten, die `register.py` aus EXIF liest).

Ziel: **Eine Fotoserie je Passe, ohne Zwischenschritt.** Kamera öffnen, Foto
um Foto auslösen, zurück in die App, die App wertet aus. Die Fotos sind
dieselben Kamerafotos wie bisher die Korpusfotos und bleiben in der Galerie.

Ergebnis des Mehrfoto-Scans am 8.12.: 32 von 32 Pfeilen bei einem Fehlfund
(9 Passen, ohne Korrektur). Die Auswertung selbst bleibt deshalb unverändert.

## Ziele, Nicht-Ziele, Anti-Ziele

Ziele
- Kein Tipp in der App zwischen zwei Fotos derselben Passe.
- Die Kamera-App läuft im normalen Fotomodus (kein Häkchen pro Foto).
- Die Scan-Fotos sind die Korpusfotos: volle Auflösung, EXIF, in der Galerie.
- Alles ab „Auswerten“ bleibt wie im Mehrfoto-Scan (Mittel der Heatmaps,
  Auflagenwahl, Meldungen, Rückgängig, Abbrechen).

Nicht-Ziele
- Pfeile schon in der Kameravorschau markieren (Live-Overlay). Das braucht
  eine eigene Kameraansicht und ist ein eigenes Projekt; zuerst eine Messung,
  wie schnell und gut die Erkennung auf Vorschaubildern ist (Nutzer,
  2026-12-09).
- Die Zählregel (Pfeile je Passe als Obergrenze statt Soll, kein Auffüllen mit
  schwachen Funden). Eigene Änderung nach dem Handtest des Mehrfoto-Scans.
- Eine Zuordnung Galeriefoto → Passe in der Datenbank. Für den Korpus reicht
  die Zuordnung über die Uhrzeit wie bisher.

Anti-Ziele (wäre ein Fehlschlag, auch wenn es technisch läuft)
- Ein Galeriefoto wird gelöscht, verschoben oder verändert.
- Ein Foto von vor dem Scan wird mit ausgewertet.
- Der Scan bleibt hängen oder verlangt Tipps, während das Handy in der Tasche
  steckt.

## Ansätze

- **A. Eigene Kameraansicht in der App** (CameraX, Auslöser, Zähler,
  „Auswerten“). Am schnellsten, Grundlage für ein späteres Live-Overlay; aber
  am meisten Arbeit, eine neue Bibliothek, und die Bilder kommen nicht aus der
  Samsung-Bildverarbeitung, auf deren Fotos das Modell trainiert ist.
- **B. Die Kamera-App frei benutzen** und danach die neuen Fotos aus der
  Galerie holen. Fast so wenige Handgriffe wie A, die Fotos sind genau die
  bisherigen Korpusfotos, mittlerer Aufwand. Braucht die Erlaubnis, Fotos zu
  lesen; die Zuordnung läuft über die Aufnahmezeit.
- **C. Heutige Schleife ohne Dialog** (Kamera öffnet nach jedem Foto sofort
  wieder, Zurück = fertig). Kleinste Änderung, aber Kamerastart und Häkchen pro
  Foto bleiben, und die Fotos müssten zusätzlich in die Galerie.

**Gewählt: B** (Nutzer, 2026-12-09). A kommt gegebenenfalls später mit dem
Live-Overlay.

## Entscheidungen

1. **Die Kamera-App wird im freien Fotomodus geöffnet:**
   `MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA` mit `startActivityForResult`
   und eigenem Request-Code. Ihr Ergebnis (meist `RESULT_CANCELED`) wird nicht
   gelesen. **Als Rückkehr gilt das nächste `onResume` der Activity, nachdem
   die Kamera geöffnet wurde**, nicht `onActivityResult`: läuft die Kamera-App
   in einer eigenen Task, kann Android das Ergebnis sofort liefern, bevor ein
   Foto existiert. Ein frühes Ergebnis wird ignoriert. (Eigene Entscheidung nach
   der Prüfung.) Der Plan beginnt mit einem kurzen Versuch auf dem S25, der das
   prüft: öffnet die Samsung-Kamera im Fotomodus, wann kommt das Ergebnis, kommt
   `onResume` erst mit Zurück. Fällt der Versuch anders aus, wird dieses Design
   angepasst, bevor weitergebaut wird.
2. **Welche Fotos zum Scan gehören:** alle Bilder in `MediaStore.Images`
   (extern), deren `DATE_TAKEN` zwischen `startedAt − 2 s` und dem Zeitpunkt
   der Rückkehr liegt, mit `RELATIVE_PATH` unter `DCIM/` (ab API 29; darunter
   der Pfad aus `DATA`), auf API 29+ mit `IS_PENDING = 0`, sortiert nach
   `DATE_TAKEN`. Fehlt `DATE_TAKEN`, zählt `DATE_ADDED` (Sekunden). `startedAt`
   ist die Uhrzeit direkt vor dem Öffnen der Kamera. Screenshots und
   Downloads fallen über den Ordner heraus.
3. **Warten, bis die Kamera fertig geschrieben hat.** Die Kamera-App schreibt
   das letzte Foto unter Umständen erst nach der Rückkehr fertig, auch wenn die
   ersten schon da sind. Die Abfrage wird alle 0,5 s wiederholt, bis im
   Fenster keine Zeile mehr `IS_PENDING = 1` hat **und** sich die Zahl der
   Fotos 1 s lang nicht geändert hat, höchstens 3 s lang; dann gilt, was da
   ist. (Eigene Entscheidung nach der Prüfung: das zuletzt ausgelöste Foto ist
   oft der nachgebesserte Blickwinkel.) Die Abfrage läuft auf
   `Dispatchers.IO`.
4. **Galeriefotos werden nie angefasst.** Jedes gefundene Foto wird über
   seine Content-URI in den Cache der App kopiert; die Kopie ist das
   „Original“ des `PendingPhoto` wie heute die EasyImage-Datei. Danach läuft
   alles wie im Mehrfoto-Scan: 2048-px-Kopie an die Passe hängen
   (`EndPhotoStore`, `EndImage`), auswerten, die Cache-Kopien löschen.
5. **Kein Dialog nach der Kamera.** Mindestens ein Foto gefunden:
   `capturing = false`, die Auswertung startet sofort mit dem sperrenden Dialog
   „Werte N Fotos aus …“ und „Abbrechen“ wie heute. Kein Foto gefunden: der
   Scan endet mit dem Hinweis „Kein neues Foto gefunden“ (neuer Text). Es gibt
   kein „Verwerfen“ mehr: wer nicht scannen will, macht kein Foto. Kein Foto
   führt **nicht** automatisch in den Rückweg; der Scan endet einfach, und der
   Schütze kann ihn neu starten.
6. **Obergrenze bleibt 6.** Bei mehr Fotos werden die **letzten** sechs
   genommen (die späteren Blickwinkel sind die, die der Schütze nachgebessert
   hat; eigene Entscheidung), und die Meldung nennt es: „… aus 6 Fotos (die
   letzten 6 von 8)“ oder ähnlich, dem Bauenden überlassen.
7. **Erlaubnis Fotos lesen:** ab API 33 `READ_MEDIA_IMAGES`, darunter das
   schon deklarierte `READ_EXTERNAL_STORAGE` (`maxSdkVersion 32`). Gefragt wird
   beim ersten Scan, nach der Kamera-Berechtigung von heute und vor dem Öffnen
   der Kamera, mit einem Satz Erklärung („Damit die App die Fotos findet, die
   du gleich aufnimmst“). Die Kamera-Berechtigung bleibt, weil der Rückweg
   (Entscheidung 8) sie braucht. **Verweigert der Schütze, wird nicht wieder
   gefragt:** ein gespeichertes Merkmal (SharedPreferences) schickt jeden
   weiteren Scan still in den Rückweg, ohne Dialog an der Scheibe. Vor jedem
   Scan prüft die App die Erlaubnis trotzdem; ist sie inzwischen in den
   Systemeinstellungen erteilt, gilt der freie Modus wieder. (Eigene
   Entscheidung nach der Prüfung.)
8. **Rückweg ist der heutige Ablauf.** Ohne Erlaubnis, mit nur teilweisem
   Zugriff (Android 14+: nur `READ_MEDIA_VISUAL_USER_SELECTED`, dann sind neue
   Fotos unsichtbar) oder ohne App für `INTENT_ACTION_STILL_IMAGE_CAMERA`
   läuft der Scan genau wie im Mehrfoto-Scan (Kamera je Foto, Dialog). Bei
   teilweisem Zugriff einmal je App-Start der Hinweis, dass „Alle Fotos“
   nötig ist. Der bestehende Code bleibt dafür erhalten und getestet.
9. **Prozesstod während die Kamera offen ist:** `PendingScan` trägt
   `startedAt` (im Bundle). Kommt die Activity neu und steht ein Scan mit
   `capturing = true`, `startedAt != null` und ohne Fotos an, gilt das als
   Rückkehr: Abfrage nach Entscheidung 2, dann weiter nach 5.
10. **Fremde Fotos im Zeitfenster** (der Schütze fotografiert zwischendurch
    etwas anderes) werden mit ausgewertet. Eines ohne Auflage registriert
    nicht und wird wie ein unlesbares Foto weggelassen
    (Mehrfoto-Entscheidung 9, `EndPhotoScanner`). Kein Auswahl-Dialog.

## Zustand

```kotlin
data class PendingScan(
    val endId: Long,
    val photos: List<PendingPhoto>,
    val capturing: Boolean,
    val startedAt: Long? = null,   // neu: gesetzt im freien Modus, null im Rückweg
    val candidates: List<FaceCandidate>? = null,
    val faceHint: Vec2? = null,
    val hintIndex: Int? = null
)
```

`startedAt` kommt in `toBundle()` / `fromBundle()`. Im freien Modus ist
`photos` leer, bis die Abfrage nach der Rückkehr gelaufen ist; dann werden alle
gefundenen Fotos auf einmal angehängt und abgelegt.

## Ablauf

1. **Menüpunkt „Passe scannen“**, Rückfrage bei vorhandenen Treffern und
   Kamera-Berechtigung wie heute, dann die Foto-Erlaubnis (Entscheidung 7).
   Fehlt sie oder ist sie nur teilweise da: Rückweg (Entscheidung 8).
2. `PendingScan(endId, photos = [], capturing = true, startedAt = now)`,
   Kamera im freien Modus öffnen. Keine App dafür: `startedAt = null`,
   Rückweg.
3. **Rückkehr** (`onActivityResult` mit dem eigenen Request-Code, oder
   Entscheidung 9): Abfrage (Entscheidungen 2, 3, 6), Kopien in den Cache
   (Entscheidung 4), als `PendingPhoto` anhängen und ablegen wie heute.
4. Fotos da: `capturing = false`, Auswertung wie im Mehrfoto-Scan. Keine Fotos:
   Hinweis, `pending = null`.

## Schnittstelle

Die Galerie-Abfrage steckt hinter einer kleinen Schnittstelle, damit der Ablauf
ohne echte Galerie testbar ist:

```kotlin
interface NewPhotos {
    /** Fotos aus DCIM mit Aufnahmezeit in [from, to], älteste zuerst, auch noch geschriebene. */
    suspend fun takenBetween(from: Long, to: Long): List<GalleryPhoto>
    /** Kopiert das Foto in [dir] und gibt die Datei zurück; null, wenn es nicht lesbar ist. */
    suspend fun copyTo(photo: GalleryPhoto, dir: File): File?
}
data class GalleryPhoto(val uri: Uri, val takenAt: Long, val displayName: String, val pending: Boolean)
```

Die Auswahl (Zeitfenster, Ordner, „die letzten 6“) ist eine reine Funktion
über `List<GalleryPhoto>` und wird einzeln getestet.

## Tests

- Einheitstests: Auswahl (Fenstergrenzen, −2 s Vorlauf, mehr als 6, leere
  Liste, fehlendes `DATE_TAKEN`), `PendingScan`-Bundle mit `startedAt`.
- `EndScanFlowTest` (androidTest) mit einer Fake-`NewPhotos`: freier Modus
  mit 1, 2 und 8 Fotos; keine Fotos; ein letztes Foto, das erst nach der
  Rückkehr fertig wird; frühes Kamera-Ergebnis vor `onResume`; Rückweg bei
  verweigerter Erlaubnis ohne erneute Frage beim nächsten Scan;
  Rückkehr nach Neuaufbau der Activity (Entscheidung 9).
- Handtest auf dem S25: Samsung-Kamera öffnet im Fotomodus, Zurück führt in
  die App, alle Fotos werden gefunden (auch das zuletzt ausgelöste), die
  Galerie behält alle Fotos, Korpus-Abholung wie bisher aus `DCIM/Camera`.

## Dem Bauenden überlassen

- Genaue Texte (Erklärung der Erlaubnis, „Kein neues Foto gefunden“, Hinweis
  bei mehr als 6 Fotos, Hinweis bei teilweisem Zugriff).
- Ob HEIF-Fotos (Samsung-Einstellung „platzsparende Fotos“) gelesen werden:
  ja, wenn `PhotoInput` sie dekodiert und EXIF liest; sonst nur JPEG und ein
  Hinweis. Am S25 sind die Fotos bisher JPEG.
- Wo die Cache-Kopien liegen und wie sie heißen.

## Offene Risiken

- Kamera-Apps anderer Hersteller können `INTENT_ACTION_STILL_IMAGE_CAMERA`
  anders behandeln. Ziel ist das S25; auf anderen Geräten endet ein Scan ohne
  gefundenes Foto mit dem Hinweis (Entscheidung 5), ein automatischer Wechsel
  in den Rückweg ist nicht vorgesehen.
- Die Kamera-App merkt sich den letzten Modus (z. B. Video); dann muss der
  Schütze einmal umstellen.
- Die Uhr: `DATE_TAKEN` kommt aus der Kamera-App, `startedAt` aus der App,
  beide aus derselben Systemuhr. Die 2 s Vorlauf decken Rundungen ab.

## Nachtrag 2026-12-09: Versuch auf dem S25

Wegwerf-Test (nicht committet): `startActivityForResult` mit
`INTENT_ACTION_STILL_IMAGE_CAMERA` aus der App, drei Fotos, dann Zurück.

- Die Samsung-Kamera öffnet im normalen Fotomodus; drei Fotos ohne Häkchen.
- Die App wurde erst mit Zurück wieder `resumed` (11,7 s nach dem Start, nach
  dem dritten Foto). Ein Ergebnis kam vorher nicht an.
- Die erste Abfrage, rund 90 ms nach `onResume`, fand alle drei Fotos fertig:
  `IS_PENDING = 0`, `RELATIVE_PATH = DCIM/Camera/`, `image/jpeg`,
  `DATE_TAKEN` 5,4 / 7,6 / 10,0 s nach `startedAt`. In 4 s kam nichts dazu.
- Damit gelten die Entscheidungen 1 bis 3 wie geschrieben; das Warten aus
  Entscheidung 3 bleibt als Sicherung für langsamere Fälle.
