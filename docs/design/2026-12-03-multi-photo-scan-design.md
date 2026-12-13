# Mehrere Fotos je Passe beim Scan — Design

Datum: 2026-12-03
Status: Design, noch nicht umgesetzt
Basis: Branch `corpus/series-2026-12` (`6393dccb`), darunter `model/r6-all-2026-11`,
`design/face-choice` und der ganze 8b-Stapel
Vorgänger: `2026-09-24-app-integration-scan-design.md` (8b: Scan aus der Eingabe,
Meldungen, Leitsatz), `2026-11-25-face-choice-design.md` (Auflagenwahl),
`2026-09-17-learned-arrow-detector-design.md` (Nachtrag 2026-12-03: die Messung)

## Ziel und Anlass

Heute nimmt „Passe scannen“ genau ein Foto. Von einer Kameraposition aus
verdecken sich Pfeile gegenseitig, und Schäfte oder Befiederungen sehen für
das Modell manchmal wie Spitzen aus. Eine Spitze sitzt aber aus jedem
Blickwinkel an derselben Stelle der Auflage, ein Schaft wandert mit. Mittelt
man die Heatmaps (das Bild, in dem das Modell für jeden Punkt der entzerrten
Auflage angibt, wie sehr er nach Spitze aussieht) über mehrere Fotos derselben
Passe, bleibt, was überall nach Spitze aussieht.

Gemessen am 2026-12-03 mit `learn/fuse.py` auf den drei Hallenserien, die r6
nicht kennt (27.11., 1.12., 2.12.: 44 Passen, 89 Ansichten, 214 Pfeile), jede
Ansicht mit der **Registrierung der App** entzerrt:

| Verfahren | Schwelle | gefunden | Fehlfunde je Passe |
|---|---|---|---|
| eine Ansicht (heute) | 0,08 | 77,3 % | 0,94 |
| eine Ansicht | 0,12 | 71,2 % | 0,53 |
| Heatmaps gemittelt | 0,08 | **82,7 %** | **0,55** |

Bei gleich vielen Fehlfunden rund elf Punkte mehr gefundene Pfeile.

**Der Ablauf des Schützen** (vom Nutzer so beschrieben): Passe schießen, an
der Scheibe beliebig viele Fotos aufnehmen, Handy einstecken, Pfeile ziehen,
zurück zur Schießlinie. Die Auswertung läuft also, während das Handy in der
Tasche steckt; an der Schießlinie soll das Ergebnis eingetragen sein. Die
Rechenzeit stört dabei kaum, ein angehaltener Lauf schon.

## Ziele, Nicht-Ziele, Anti-Ziele

**Ziele**
- Aus „Passe scannen“ heraus ein oder mehrere Fotos aufnehmen; ausgewertet wird
  erst, wenn der Schütze „Auswerten“ wählt.
- Die Heatmaps aller registrierten Fotos werden gemittelt, die Spitzen im
  Mittel gesucht.
- Die Auswertung läuft auch bei ausgeschaltetem Bildschirm zu Ende.
- Mit genau einem Foto verhält sich alles wie heute (Ergebnis, Meldungen,
  Auflagenwahl, Rückgängig).

**Nicht-Ziele**
- Eigene Kamera-Ansicht in der App (Ansatz B unten); erst wenn die vielen
  Tipps an der Scheibe stören.
- Hinweise beim Fotografieren („weiter seitlich“).
- Fotos aus der Galerie nachträglich zu einer Passe hinzufügen und neu
  auswerten.
- Mehrspot-Auflagen; `ScanSupport` bleibt, wie es ist.
- Ein neues Modell oder eine neue Schwelle.

**Anti-Ziele** (wäre ein Fehlschlag, auch wenn es technisch läuft)
- Mehr falsche Einträge als heute. Leitsatz aus 8b: **Bei Unsicherheit lieber
  nichts eintragen als etwas Falsches.**
- Fragen an den Schützen, während das Handy in der Tasche steckt, wo sie sich
  vermeiden lassen.
- Ein verlorenes Foto: jedes aufgenommene Foto hängt danach an der Passe,
  unabhängig vom Erkennungserfolg (wie 8b).

## Ansätze

**A. System-Kamera mehrmals hintereinander (gewählt).** Nach jedem Foto fragt
ein kleiner Dialog „Noch ein Foto“ oder „Auswerten“. Wenig neuer Code, der
bewährte Weg über `EasyImage` bleibt, keine neue Bibliothek. Preis: je Foto
öffnet sich die Kamera neu und will eine Bestätigung (auf dem S25 drei Tipps
je Foto).

**B. Eigene Kamera-Ansicht (CameraX).** Ein Tipp je Foto, „Fertig“ am Ende,
später Hinweise im Sucher möglich. Deutlich mehr Arbeit, eine neue Bibliothek,
Gerätevielfalt testen. Zurückgestellt, bis A im Training zeigt, ob die Tipps
stören.

**Verworfen:** jedes Foto sofort einzeln auswerten und die Funde vereinigen.
Gemessen 80,4 % bei 0,89 Fehlfunden je Passe, also schlechter als das Mittel
der Heatmaps; außerdem widerspricht es „erst nach den Fotos auswerten“.
„Nur Funde aus zwei Fotos“ verliert zu viele Pfeile (71,5 %).

Der Nutzer hat A gewählt (2026-12-03).

## Entscheidungen

1. **Beliebig viele Fotos, mit einer Obergrenze von 6.** (Vorschlag, eigene
   Entscheidung.) Der Nutzer will „beliebig viele“; eine Grenze schützt
   Speicher und Zeit (je Foto rund 2,7 s auf dem S25), sechs liegt weit über
   den zwei bis drei, die der Schütze am 1./2.12. gemacht hat. Beim sechsten
   Foto gibt es nur noch „Auswerten“.
2. **Nach jedem Foto ein Dialog, nicht abbrechbar durch Danebentippen:**
   Titel „Foto N aufgenommen“, Knöpfe „Noch ein Foto“, „Auswerten“ und
   „Verwerfen“. „Verwerfen“ beendet den Scan ohne Auswertung; die bis dahin
   aufgenommenen Fotos hängen schon an der Passe (Entscheidung 3) und bleiben
   dort, nur die Originale werden gelöscht. Bricht der Schütze die Kamera
   selbst ab (Zurück in der Kamera-App), erscheint derselbe Dialog für die
   schon vorhandenen Fotos; war es das erste, endet der Scan wie heute.
3. **Erst ablegen, dann weiter.** Jedes Foto wird gleich nach der Aufnahme als
   2048-px-Kopie an die Passe gehängt (`EndPhotoStore`, `EndImage`), wie
   8b-Entscheidung 5, nicht erst beim Auswerten. Ein Absturz oder Abbruch
   kostet so kein Foto.
4. **Die Auswertung hält das Handy wach.** Während der Lauf rechnet, hält die
   App einen `PARTIAL_WAKE_LOCK` mit Zeitgrenze (Vorschlag: 60 s; danach gibt
   Android ihn frei, der Lauf rechnet weiter, sobald das Handy wieder wach
   ist). Dafür kommt `android.permission.WAKE_LOCK` ins Manifest (normale
   Berechtigung, keine Rückfrage). Kein Vordergrunddienst, kein WorkManager:
   der Lauf bleibt wie in 8b an die Activity gebunden und wiederholbar
   (8b-Entscheidung 4). Der Bildschirm darf ausgehen; die Activity wird dabei
   gestoppt, nicht zerstört, und `lifecycleScope` läuft weiter.
5. **Gemittelt wird die Heatmap, nicht die Funde.** Jedes Foto wird einzeln
   registriert, entzerrt und durch das Netz geschickt; die Heatmaps (alle im
   selben Auflagenrahmen, `meta.inputSize` / `meta.stride`) werden summiert
   und durch die Zahl der **registrierten** Fotos geteilt. Danach läuft alles
   wie heute auf dem Mittel: `HeatmapPeaks.find` mit `meta.threshold`,
   `take(expectedShots)`, `LearnedSelection.place`. Ein Foto, das nicht
   registriert, geht nicht ins Mittel ein.
6. **Welches Foto bestimmt die Auflage im Ergebnis.** `DetectionResult.face`
   (Homographie, Bildgröße, Roll) kommt vom ersten registrierten Foto; die
   Treffer liegen in Auflagenkoordinaten und hängen nicht davon ab.
   `faceConfidence` ist das Minimum über die registrierten Fotos (Vorschlag:
   ein schwach registriertes Foto soll das Vertrauen senken, nicht das beste
   es verdecken).
7. **Auflagenwahl nur, wenn kein Foto registriert.** Registriert mindestens
   ein Foto, werden die übrigen ohne Rückfrage weggelassen (Anti-Ziel: keine
   Fragen in der Tasche). Registriert keines und meldet mindestens eines
   `FACE_MISMATCH` mit Kandidaten, öffnet die Auflagenwahl wie heute für das
   **erste** solche Foto; der Tipp gilt als `faceHint` nur für dieses Foto, die
   anderen laufen ohne Hinweis erneut mit. Registriert danach wieder keines,
   gilt die Meldung von heute.
8. **Die Meldung nennt die Zahl der verwendeten Fotos**, wenn es mehr als eins
   waren: „6 Pfeile aus 3 Fotos erkannt“ statt „6 Pfeile erkannt“; wurden
   Fotos weggelassen, „… aus 2 von 3 Fotos“. Bei einem Foto bleibt der Text
   von heute.
9. **Meldungen wie heute, auch in der Tasche** (Nutzer, 2026-12-03:
   „lassen wir erstmal wie es ist“). Endet die Auswertung bei ausgeschaltetem
   Bildschirm, erscheinen Meldung und „Rückgängig“ wie heute sofort und
   laufen ungesehen ab; an der Schießlinie stehen nur die eingetragenen
   Treffer. Ebenso öffnet sich die Auflagenwahl (Entscheidung 7), sobald sie
   fällig ist. Kein aufgehobener Meldungszustand. Aufheben bis zur Rückkehr
   ist eine mögliche spätere Verbesserung.
10. **Schwelle bleibt 0,08.** Gemessen: das Mittel bei 0,08 hat etwa so viele
   Fehlfunde wie heute eine Ansicht bei 0,12, und findet elf Punkte mehr. Eine
   eigene Schwelle für das Mittel ist eine spätere Messung, keine
   Design-Entscheidung.

## Zustand

`PendingScan` trägt statt eines Fotos eine Liste:

```kotlin
data class PendingScan(
    val endId: Long,
    val photos: List<PendingPhoto>,      // in Aufnahmereihenfolge, höchstens 6
    val capturing: Boolean,              // true: Kamera offen oder Dialog „Foto N aufgenommen“
    val candidates: List<FaceCandidate>? = null,
    val faceHint: Vec2? = null,          // gilt für photos[hintIndex]
    val hintIndex: Int? = null
)

data class PendingPhoto(
    val originalPath: String,
    val storedImageName: String?          // gesetzt, sobald die 2048-px-Kopie an der Passe hängt
)
```

`toBundle()` / `fromBundle()` schreiben die Liste als parallele Arrays
(`originalPaths`, `storedImageNames` mit `null` als leerem Eintrag). Ein
`PendingScan` mit `capturing = true` und Kamera offen hat noch keinen Eintrag
für das laufende Foto; das kommt in `onActivityResult` dazu.

Nach einem Prozesstod während `capturing`: Liegt ein Foto vor, erscheint der
Dialog „Foto N aufgenommen“ wieder (er ist nur Anzeige des Zustands); ohne
Foto wird der pending scan verworfen.

## Ablauf

1. **Menüpunkt „Passe scannen“**, Rückfrage bei vorhandenen Treffern und
   Kamera-Berechtigung wie heute. `PendingScan(endId, photos = [],
   capturing = true)`, Kamera öffnen.
2. **Foto kommt zurück** (`onImagesPicked`): als `PendingPhoto` anhängen, sofort
   ablegen (Entscheidung 3, auf `Dispatchers.IO`, unter derselben Sperre wie
   heute `attach`), dann der Dialog aus Entscheidung 2.
   - „Noch ein Foto“: Kamera erneut öffnen (bis zur Obergrenze).
   - „Auswerten“: `capturing = false`, weiter mit 3.
   - „Verwerfen“: Originale löschen, pending scan verwerfen, keine Meldung
     außer „N Fotos an der Passe abgelegt“.
3. **Auswerten** (in `resume()` wie heute, sobald `data` da ist und
   `capturing == false`): sperrender Dialog mit „Abbrechen“, Text „Werte N
   Fotos aus …“; Wake Lock nehmen; `endId`-Prüfung; dann
   `EndPhotoScanner.scan(photos, target, shotsPerEnd, faceHint, hintIndex)`;
   Ergebnis anwenden oder melden wie heute (`ScanApplication`), Originale
   löschen, Wake Lock freigeben (in `finally`).
4. **Abbrechen** im Dialog: wie heute; die Fotos bleiben an der Passe.

Rückgängig, Neu-Aufnehmen und die Prüfung „andere Passe auf dem Schirm“ bleiben
unverändert. „Neu aufnehmen“ beginnt einen neuen Scan mit leerer Liste.

## Schnittstelle (Modul `detection`)

`LearnedArrowDetector` bekommt eine Variante für mehrere Fotos, die Stufe für
Stufe dasselbe tut wie `analyse` und nur vor `HeatmapPeaks.find` mittelt:

```kotlin
fun analyseViews(images: List<Mat>, request: MultiViewRequest, debug: DebugSink = DebugSink.NONE): MultiViewAnalysis
```

- Registrieren, entzerren und `forward` **nacheinander je Foto**, das Foto
  danach freigeben: nie mehr als ein volles Foto im Speicher. Die Heatmaps
  werden in einer Summe gesammelt (`meta.inputSize / meta.stride` zum Quadrat
  Gleitkommazahlen, rund 0,6 MB).
- `MultiViewRequest` trägt `layout`, `transitions`, `expectedShots`,
  `maxArrowsPerSpot` und je Foto die Intrinsik sowie den optionalen
  `faceHint`.
- `MultiViewAnalysis` hält je Foto das `RegistrationOutcome`, dazu (wenn
  mindestens eines registriert hat) Peaks, Platzierung und Gründe wie
  `LearnedAnalysis.Analysed`, sowie die Zeiten je Stufe und Foto.
- `detect` für ein Foto bleibt und ist `analyseViews` mit einem Foto im
  Ergebnis gleich (Test).

`EndPhotoScanner.scan` nimmt eine Liste von Dateien; dekodiert wird erst, wenn
das Foto an der Reihe ist (`PhotoInput.read` je Datei). Ein unlesbares Foto
zählt wie ein nicht registriertes; sind alle unlesbar, kommt
`PhotoUnreadable` wie heute. `ScanOutcome.Detected` trägt zusätzlich
`viewsUsed` und `viewsTaken` für die Meldung (Entscheidung 8).

## Tests

- **Detection, Einheit:** `analyseViews` mit einem synthetischen Foto liefert
  dasselbe wie `analyse`; mit zwei identischen Fotos dieselben Peaks; ein
  nicht registrierbares Foto geht nicht ins Mittel ein und verändert die
  Werte nicht.
- **Korpus (Desktop):** ein Lauf `MultiViewCorpusRun`, der die Passen mit
  mehreren Ansichten aus dem Korpus mit `analyseViews` auswertet und je Passe
  gegen die Wahrheit misst, mit Bericht und Pins wie `LearnedArrowCorpusRun`.
  (Eigene Entscheidungen nach der Prüfung durch den Bauenden:)
  - **Passen bilden** wie `prepare.py`: Ansichten gehören zusammen, wenn sie
    `annotation.end` (innerhalb eines Datums) oder die App-`saveTime` teilen.
    Passen, deren Ansichten verschieden viele Treffer listen (die halb
    gezogenen Passen vom 15.9.), bleiben draußen; ihre Ansichten zeigen nicht
    dieselben Pfeile.
  - **Wahrheit der Passe:** die Treffer der steilsten Ansicht (die, die
    `finalize_series.py` als Wahrheit nimmt), in Auflagenkoordinaten.
  - **App-getreu gemessen:** `LearnedSelection.place`, `HeatmapPeaks` mit dem
    Kern aus der `model.json`, eine Passe ohne registrierte Ansicht zählt mit
    null gefunden. Keine Gleichheit mit `fuse.py` verlangt (dort fehlen
    Platzierung und Kern, und es rechnet fp32); verlangt ist der **Gewinn
    innerhalb desselben Laufs**: das Mittel muss auf den drei Hallenserien,
    die r6 nicht kennt, bei höchstens so vielen Fehlfunden je Passe mehr
    Pfeile finden als jede Einzelansicht derselben Passen. Der Bericht nennt
    beides, einzeln und gemittelt, und `fuse.py`s Zahlen daneben.
  - **Pins** über alle Passen mit mehreren Ansichten; die drei Hallenserien
    stehen im Bericht zusätzlich für sich, weil nur sie vom Training
    unberührt sind.
- **App, Einheit:** `PendingScan` mit Liste überlebt `toBundle`/`fromBundle`;
  Dialogzustände nach Prozesstod.
- **Gerät:** Handtest im Training: drei Passen mit je 1, 2 und 3 Fotos, nach
  „Auswerten“ Bildschirm sofort aus, Handy in die Tasche; an der Schießlinie
  steht das Ergebnis. Dazu einmal „Verwerfen“ nach zwei Fotos, einmal
  Abbrechen in der Kamera beim zweiten Foto.

## Dem Bauenden überlassen

- Branch auf `corpus/series-2026-12`, ohne PR wie der Stapel darunter
  (eigene Entscheidung).

- Wortlaut der Dialoge und Meldungen (Deutsch und Englisch wie die übrigen
  Scan-Texte), solange Entscheidung 2 und 8 erkennbar bleiben.
- Ob die Summe der Heatmaps als `Mat` oder als `FloatArray` geführt wird.
- Wie der Fortschritt im sperrenden Dialog aussieht („Foto 2 von 3“ oder ein
  Balken).
- Die genaue Wake-Lock-Zeitgrenze, solange sie für sechs Fotos mit Laden des
  Modells reicht und endlich ist.

## Offene Risiken

- **Ein Foto registriert die falsche Auflage, ohne es zu merken.** Im Korpus
  ist das bei den 89 Hallenansichten nicht vorgekommen; im Oktober aber schon
  (Nachbarauflage). Ein solches Foto bringt seine Spitzen an falscher Stelle
  ins Mittel und halbiert die echten. Eine Prüfung, ob die Fotos zueinander
  passen, ist für später notiert, nicht Teil dieses Designs.
- **Android hält den Prozess trotz Wake Lock an** (aggressive Hersteller-
  Energiesparmodi). Dann rechnet der Lauf beim nächsten Einschalten weiter;
  der Handtest auf dem S25 zeigt, ob das vorkommt.
- **Die Zahl der Fotos verschiebt die Fehlfunde.** Gemessen wurde mit zwei bis
  drei Fotos je Passe; mit einem Foto ist es der heutige Stand, mit sechs
  ungemessen.
