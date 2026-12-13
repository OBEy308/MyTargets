# Plan 3d: Gelernter Pfeilfinder hinter `ArrowDetector` — Design

Datum: 2026-09-17
Status: Design, abgestimmt; gegengelesen am 17.9. gegen Code, Korpus-Repo und `runs/r4` (Entscheidungen 4 und 5, Vorverkleinerung, Paritätstest); Plan: `docs/plans/2026-09-17-detection-learned-arrows.md`
Basis: Master `e1dc042b` (Befunde des PoC bis zur Telefonmessung), Korpus `e4fb964` (Lauf r4, `export_onnx.py`)
Vorgänger: `2026-09-15-learned-selection-findings.md`, `2026-09-17-learned-finder-app-path.md`

## Ziel

Das Heatmap-Modell des PoC (Lauf r4: 71 % der schrägen Pfeile bei 1,06
Fehlfunden je Ansicht, 63 % bei 0,64, Ring 92 % richtig) wird zu einer zweiten
Implementierung der `ArrowDetector`-Schnittstelle in `:detection`, gemessen
mit demselben Korpuslauf und denselben Kennzahlen wie der klassische Finder.
Der klassische Finder bleibt daneben bestehen. Der Einbau in die App
(Schritt 8 der Haupt-Spec) ist nicht Teil dieses Plans; er bekommt hier nur
die Schnittstelle, die er braucht.

## Entscheidungen

Abgestimmt am 17.9.2026:

1. **Gewichte im Korpus-Repo, per Build-Property.** Wie `DETECTION_CORPUS_DIR`
   heute; keine Binärdatei in der Historie der App, die private Herkunft
   (Korpus mit GPS-Daten) bleibt privat.
2. **Eigene Klasse, klassischer Finder bleibt daneben.** Kein Mischbetrieb:
   Die Heatmap-Spitzen laufen nicht durch Schaftlauf oder
   `CandidateSelection`, damit die Korpuszahl der App die des PoC bleibt.
3. **Laufzeit OpenCV DNN**, das im ausgelieferten AAR steckt (Befund vom
   17.9.); keine neue Abhängigkeit. `:detection` darf dafür `org.opencv.dnn`
   importieren.
4. **Überschuss wird nach Wert gekürzt, nicht verworfen.** Liegen mehr
   Spitzen über der Schwelle als `expectedShots`, bleiben die höchsten, ohne
   Lückenregel. So wurde der PoC gemessen; eine Lückenregel auf dem
   Heatmap-Wert (wie die 0,15-Lücke der `CandidateSelection`, Haupt-Spec „im
   Zweifel nichts schreiben") würde die Korpuszahl verändern. Sie bleibt
   Schritt 8 vorbehalten; der Bericht dieses Plans liefert die Werte, an denen
   sie zu prüfen wäre.
5. **Normierung und Sigmoid stehen im ONNX-Graphen**, nicht im Kotlin-Code.
   `export_onnx.py` exportiert ein Hüllmodul `(x − mean)/std → UNet →
   Sigmoid` für ein RGB-Bild `x` in [0, 1]; die App liefert genau das
   (`blobFromImage` mit Skalierung 1/255, die Division steht nicht noch einmal
   im Graphen) und liest Wahrscheinlichkeiten. Das nimmt zwei Fehlerquellen aus der Parität
   (Kanalreihenfolge, Division je Kanal auf dem 4D-Blob, die die Java-API
   nicht bequem kann) und hält die Beilage klein. Abgestimmt am 17.9. nach dem
   Gegenlesen, zusammen mit 4.

## Architektur und Datenfluss

Neue Klasse `LearnedArrowDetector` im Paket `de.dreier.mytargets.detection.arrows`,
implementiert `ArrowDetector`. Konstruktor: `FaceRegistrar` (Standard
`OpenCvFaceRegistrar`, wie beim klassischen), ein `ArrowModel` (Gewichte und
Beilage, siehe *Ablageformat*) und `winograd: Boolean = true`. Das Netz wird im
Konstruktor einmal gelesen (`Dnn.readNetFromONNX`), `enableWinograd` gesetzt,
und lebt so lange wie die Instanz.

Ablauf je Foto in `analyse(image, request, debug)`, analog zum klassischen:

1. **Registrierung** wie heute über den `FaceRegistrar`; `Failed` wird wie
   heute zu `DetectionResult.failed`.
2. **Entzerrung fest auf die Modellgröße:** `FaceWarp.warp(image,
   imageToTarget, edge = model.inputSize)`. Vorher wird das Original **mit
   derselben Regel wie `prepare.py`** verkleinert: die längste Bildseite auf
   `preShrinkMaxSide` (2000 px) mit `INTER_AREA`, die Homographie entsprechend
   skaliert. Die Auflage spannt danach meist noch 1000 bis 1500 px, der
   bilineare Warp tastet also rund 2× unter; genau diese Pixel hat das Modell
   gesehen, und der Vorhersageschritt in `train.py` (`augment` bei 768 = 768)
   ist eine Identität, das Modell sah exakt das PNG aus `prepare.py`. Eine
   Verkleinerung „auf etwa Zielgröße" gäbe schärfere Bilder mit weniger
   Aliasing, also andere Eingaben. Die 2000 ist eine Trainingskonstante und
   steht in der Beilage. Der Rahmen ist derselbe wie im PoC: ±1,1
   Auflageneinheiten je Achse, Pixelabbildung `k·(t + EXTENT) − 0,5`, geprüft
   am 17.9. (`face_to_px` in `prepare.py` gegen `FaceWarp.pixelOf`).
3. **Eingabe:** `Dnn.blobFromImage` mit Skalierung 1/255, Mittelwert 0,
   `swapRB = true` (BGR nach RGB). Normierung und Sigmoid stehen im Graphen
   (Entscheidung 5); der Zeittest mit seiner Näherung einer Standardabweichung
   für alle Kanäle bleibt davon unberührt, er lädt sein eigenes Modell.
4. **Vorwärtslauf:** `net.setInput`, `net.forward()`, Ausgabe
   `1 × 2 × H/2 × W/2` Wahrscheinlichkeiten; Kanal 0 ist die Spitzen-Heatmap
   (Kanal 1, der Schaft, wird nicht benutzt).
5. **Spitzen:** `HeatmapPeaks.find(heat, stride = 2, kernel = 5, threshold,
   maxCount = request.expectedShots)`: lokale Maxima (Wert gleich dem Maximum
   im 5×5-Fenster und mindestens Schwelle), Subpixel-Schwerpunkt über das
   3×3-Fenster, Rückgabe `(u, v, wert)` in Eingabepixeln, nach Wert absteigend,
   auf `maxCount` gekürzt. Das ist `peaks()` aus `train.py`, Zeile für Zeile.
6. **Rückrechnung** aus Eingabepixeln in Auflagenkoordinaten (Umkehrung der
   Abbildung aus Schritt 2), Spot-Zuordnung über `SpotMapping` wie heute,
   Ausgabe `DetectedShot(faceIndex, x, y, confidence = Heatmap-Wert)`,
   `faceConfidence` wie beim klassischen aus den Ringresiduen der
   Registrierung. **Spitzen außerhalb jeder Auflage** (im Randband ab Radius 1
   oder daneben) haben in Schritt 5 einen der `expectedShots` Plätze belegt,
   wie im PoC, und fallen hier weg; sie werden in `LearnedAnalysis` als
   verworfen geführt und im Debug-Bild gezeigt. `SelectionReason`:
   `COMPLETE`, wenn nach der Zuordnung `expectedShots` Spitzen übrig sind,
   sonst `FEWER_THAN_EXPECTED`; `SPOT_OVERFLOW`, wenn ein Spot mehr Spitzen als
   `maxArrowsPerSpot` bekäme (die überzähligen mit dem kleinsten Wert fallen
   weg; auf den WA-Full-Auflagen des Korpus ist `maxArrowsPerSpot` gleich
   `expectedShots`, der Fall ist dort nicht erreichbar). `AMBIGUOUS_SURPLUS`
   kommt nicht vor: In `peaks()` gilt erst die Schwelle, dann die Kürzung auf
   die Höchstzahl nach Wert, ohne Lückenprüfung (Entscheidung 4); ein neuer
   Grund wird nicht eingeführt.

`analyse` liefert ein `LearnedAnalysis` mit Registrierung, Heatmap-Spitzen,
Ausgabe und Zeiten je Stufe (Registrierung, Warp, Netz, Spitzen), so dass der
Korpuslauf und der spätere Debug-Bildschirm dieselben Daten sehen wie beim
klassischen Finder.

**Debug-Bilder** über `DebugSink`, im Stil von `ArrowDebugImages`: die
Heatmap als rotes Glühen über dem entzerrten Bild, die angenommenen Spitzen
grün, die unter der Höchstzahl weggefallenen gelb, die außerhalb der Auflage
verworfenen grau.

**Was bewusst wegbleibt:** Mischbetrieb mit dem klassischen Finder,
Schaftrichtung und Nocke (die Heatmap gibt nur die Spitze; die App braucht
für `Shot` nur x, y), eine dynamische Eingabegröße (der ONNX-Export ist fest,
je Größe ein Modell), eine eigene Schwellenwahl zur Laufzeit.

## Trainings- und Asset-Kette

**Das ausgelieferte Modell trainiert auf allen Ansichten.** `train.py` bekommt
einen Modus `--all`: kein Fold, alle Ansichten mit Wahrheit im Training,
Konfiguration von r4 (768 px, Ausschnitte 512 px, 60 Epochen), Ausgabe
`model_all.pt` und `args.json`, keine Schwellenwahl (sie fiele auf
Trainingsansichten). Rund 40 Minuten auf der CPU dieses Rechners (r4: 34 s je
Epoche auf vier Fünfteln der Daten).

**`export_onnx.py`** exportiert das Hüllmodul mit Normierung und Sigmoid
(Entscheidung 5) und schreibt auf Wunsch (`--peaks <ansicht>…`) für benannte
Ansichten die Spitzen aus dem **exportierten ONNX über `cv2.dnn`** auf dem
PNG aus `prepare.py` nach `parity/<name>.json`. Das ist die Referenz des
Paritätstests; `evaluate.py` taugt dafür nicht, es liest zurückgehaltene
Heatmaps aus `detections.json`, und ein `--all`-Lauf hat keine.

**Güte und Messung sind getrennt.** Ein Modell auf allen Daten hat keine
zurückgehaltenen Ansichten mehr; der Korpuslauf der App misst es auf seinen
Trainingsfotos. Seine Zahl ist eine **Obergrenze und eine Regressionswache**
(die Kette Warp, Normierung, Netz, Spitzen funktioniert, und nichts wird
später schlechter), keine Schätzung der Güte auf neuen Fotos. Die
Güte-Schätzung bleibt die Kreuzvalidierung des PoC (r4: 71 % bei 1,06,
63 % bei 0,64). Beides steht so im Bericht und über den Pins.

**Schwelle:** der Median der fünf FP-begrenzten Fold-Schwellen von r4
(0,12, 0,12, 0,10, 0,12, 0,12), also **0,12**. Sie wird nicht auf den
Trainingsfotos gewählt, weil das die Fehlfunde unterschätzen würde.

**Ablageformat** im Korpus-Repo, `models/arrows/<name>/` (erster Name
`r4-all-2026-09`):

```
model.onnx    fp16, feste Eingabe 768 x 768 RGB in [0,1], Normierung und
              Sigmoid im Graphen, aus export_onnx.py
model.json    {
                "inputSize": 768, "stride": 2, "kernel": 5,
                "preShrinkMaxSide": 2000,
                "threshold": 0.12,
                "training": "runs/all-2026-09-17", "corpus": "Korpus-Commit des Trainings",
                "thresholdFrom": "median of r4 FP-limited fold thresholds",
                "crossValidation": {"oblique": "71.3 % at 1.06 FP/view", "fpLimited": "63.3 % at 0.64"}
              }
parity/       Referenzspitzen je Ansicht für den Paritätstest, aus export_onnx.py --peaks
```

`ArrowModel.load(dir)` in `:detection` liest Gewichte und Beilage; die
Beilage ist die einzige Quelle für Größe, Vorverkleinerung und Schwelle,
nichts davon steht im Kotlin-Code. Die ImageNet-Werte stehen nur noch in
`export_onnx.py`, wo sie in den Graphen wandern.

**Auffinden:** Gradle-Property `DETECTION_MODEL_DIR` in
`gradle-local.properties` (Beispiel in `gradle-local.properties.example`,
Abschnitt in `BUILDING.md`), an den Test als System-Property
`detection.model.dir` durchgereicht wie `detection.corpus.dir`. Fehlt sie oder
die Datei, wird der gelernte Korpuslauf **übersprungen** (Assume), nicht rot.

**App-Seite** (Schritt 8, nicht hier): Die App kopiert `model.onnx` und
`model.json` beim Build aus `DETECTION_MODEL_DIR` in ihre Assets und baut
daraus ein `ArrowModel`; `LearnedArrowDetector` nimmt Bytes oder Pfad, keinen
Android-Asset-Namen.

## Messung und Tests

- **`LearnedArrowCorpusRun`** neben `ArrowCorpusRun`, derselbe Bericht
  (`detection.report.dir`), dieselben Kennzahlen aus `:detection-corpus`
  (Treffer innerhalb 0,05 Radien plus Toleranz, global nächste Paare zuerst,
  Wahrheit je Ansicht aus `tipPx`), eigene `ArrowPins` mit Vermerk
  „Trainingsfotos, Obergrenze". Der klassische Lauf und seine Pins bleiben
  unverändert. Gemeinsamer Code (Korpus laden, Anfrage bauen, Bericht
  schreiben) wird aus `ArrowCorpusRun` in eine Hilfsklasse gezogen, nur so weit
  es beide brauchen. Zwei Abweichungen zum PoC nennt der Bericht im Kopf:
  Der Ansichtensatz ist nicht derselbe (der PoC lässt die frontalen Ansichten
  mit übernommener Wahrheit ohne `tipPx` weg, der Korpuslauf misst sie gegen
  die geteilte Wahrheit; der Bericht nennt die Zahl der Ansichten), und
  Spitzen außerhalb der Auflage zählte `metrics.evaluate` im PoC als
  Fehlfund, während sie den App-Bericht nie erreichen. Die Fehlfundzahl der
  App kann deshalb unter der des PoC liegen.
- **Paritätstest gegen den PoC:** Für zwei Korpusansichten (eine schräge, eine
  frontale) liegt im Modellordner `parity/<name>.json` mit den Spitzen aus
  `export_onnx.py --peaks` (dasselbe ONNX, `cv2.dnn`, PNG aus `prepare.py`).
  Der Test **speist die Sidecar-Homographie über einen Stub-`FaceRegistrar`
  ein**, statt zu registrieren: Der PoC rendert mit `registration.imageToTarget`
  aus dem Sidecar, die App registriert selbst, und die 0,01 Radien, auf die
  beide übereinstimmen, sind bei 768 px rund 3,5 px, siebenmal die Toleranz.
  Mit der Homographie des PoC muss der Kotlin-Weg dieselben Spitzen auf 0,5
  Eingabepixel und denselben Wert auf 0,01 liefern (fp16 gegen fp32 verschiebt
  Logits um höchstens 0,007, bei p ≈ 0,12 also den Wert um rund 0,0007). Das
  verankert Vorverkleinerung, Warp, Netz und Maxima in einem Test; die
  Registrierung misst der Korpuslauf.
- **Reine JVM-Tests** für `HeatmapPeaks` mit synthetischen Heatmaps: Schwelle,
  Kern, Höchstzahl, Subpixel-Schwerpunkt, Sortierung, zwei Spitzen im
  Abstand unter dem Kern verschmelzen zu einer (der bekannte Fall der dichten
  Gruppe).
- **`ArrowModel`-Tests:** Beilage lesen, fehlende Felder benannt abgelehnt,
  Größe des ONNX gegen `inputSize` geprüft (der Export ist fest, ein
  512-px-Modell mit 768 in der Beilage wird beim ersten Vorwärtslauf benannt
  abgelehnt).
- **`OpenCvImportRuleTest`** lernt `org.opencv.dnn` als drittes erlaubtes
  Paket, nur für das Paket `arrows`.
- **Der Zeittest** `LearnedFinderTimingTest` vom 17.9. bleibt, wie er ist.

## Fehlerfälle

- Modell nicht lesbar (Datei fehlt, ONNX-Import schlägt fehl): Ausnahme beim
  Konstruieren mit Pfad und OpenCV-Meldung; die App entscheidet später, ob sie
  auf den klassischen Finder zurückfällt. Kein stilles Weiterlaufen.
- Registrierung fehlgeschlagen: wie heute.
- Keine Spitze über der Schwelle: leere Liste, `FEWER_THAN_EXPECTED`; kein
  Fehlschlag.
- Speicher: nicht in `:detection` behandelt; die App setzt `winograd = false`
  auf Geräten mit wenig Speicher (Befund vom 17.9.: rund 700 gegen 400 MB).
  Die Java-Klasse `Net` hat kein `release`; der native Speicher geht erst im
  Finalizer frei. Wer die Instanz loslässt, bekommt die 700 MB nicht sofort
  zurück; für Schritt 8 heißt das eine Instanz je Prozess, nicht je Foto.

## Risiken

- **OpenCV 4.9 (JVM-Tests) gegen 4.14 (App):** Der ONNX-Import des
  Desktop-Jars ist ungeprüft; die App-Version ist geprüft. Erste Aufgabe des
  Plans ist ein Rauchtest, der das Modell im Desktop-Jar lädt und einen
  Vorwärtslauf macht. Schlägt er fehl, ist der Ausweg ein Desktop-Jar 4.14
  (`org.openpnp:opencv` gibt es bis 4.9; Alternative `org.bytedeco:opencv`
  oder das offizielle Java-Paket), zu entscheiden dann.
- **Parität der Entzerrung:** Beide Seiten warpen bilinear; der Unterschied
  läge allein in der Vorverkleinerung, und die übernimmt Schritt 2 mit der
  Regel von `prepare.py` (längste Seite 2000 px, `INTER_AREA`). Bleibt der
  Paritätstest trotzdem über 0,5 px, ist als Nächstes die Rundung der
  verkleinerten Bildgröße (`round` in Python gegen Kotlin) und die
  Skalierung der Homographie zu vergleichen, nicht der Warp.
- **Trainingsfotos im Korpuslauf:** die Zahl liest sich besser als die Güte
  ist. Deshalb der Vermerk in Bericht und Pins und die Kreuzvalidierungszahl
  daneben.
- **Fold-Schwelle auf dem All-Modell:** Ein Modell auf mehr Daten kann
  schärfere Heatmaps geben, dann ist 0,12 zu vorsichtig oder zu großzügig. Die
  Fehlfundrate des Korpuslaufs zeigt die Richtung; eine Korrektur wäre eine
  neue Beilage, keine Codeänderung.

## Was nicht Teil dieses Plans ist

Der Einbau in die App (Kamera, Assets, Anzeige, Korrektur), der Roll-Anker im
Registrar (Voraussetzung für die Gruppenanzeige, eigener Plan), ein kleineres
Rückgrat, Copy-Paste-Augmentierung und neue Fotos, die Trennung dichter
Gruppen.

## Nachtrag 2026-09-17: umgesetzt und gemessen

Plan `docs/plans/2026-09-17-detection-learned-arrows.md`. Der Rauchtest im
Desktop-Jar 4.9 lief im ersten Anlauf grün: der fp16-Export lädt und rechnet,
Ausgabe 1×2×384×384. Der Paritätstest hält auf beiden Ansichten gegen das
ausgelieferte Modell innerhalb der Schranken 0,5 px und 0,01; fein gemessen
gegen Fold 3 von r4 waren es 0,0069 px und 0,0023. Modell `r4-all-2026-09`
(60 Epochen auf 100 Ansichten mit 574 Pfeilen; die Beilage nennt Korpus-Commit
5dcc2e6, der Modellordner selbst liegt im Korpus als Commit c6aa504),
Schwelle 0,12.

Korpuslauf, schräge Gruppe (70 Fotos, 401 gelistete Treffer, Trainingsfotos,
Obergrenze): 264 gefunden (65,8 %), 11 Fehlfunde (0,157 je Ansicht), Ring
98,2 % (166/169), Fehler Median 0,0044, p95 0,0155. Frontal: 41,0 % bei 0,289
Fehlfunden je Ansicht. Der klassische Finder auf demselben Umfang: 95 von 401
gefunden bei 53 Fehlfunden. Kreuzvalidierung des PoC daneben: 71,3 % bei 1,06
und 63,3 % bei 0,64. Von 108 Fotos im Umfang registrieren 103; die fünf
FACE_NOT_FOUND (vier davon schräg) sind dieselben wie im klassischen Lauf,
ohne diese vier liegt die schräge Rate bei 69,8 %. Zeiten je Foto auf dem PC:
Registrierung 643 ms (einschließlich der Stufenbilder 1 bis 3), Warp 3,3 ms,
Netz 324 ms, Spitzen 0,1 ms.

Die 65,8 % liegen unter der Erwartung des Plans von deutlich über 71,3 %, aber
diese Marke ist die Kreuzvalidierung mit den F1-Schwellen; die ausgelieferte
Schwelle 0,12 gehört zur FP-begrenzten Kreuzvalidierung mit 63,3 % bei 0,64
Fehlfunden je Ansicht, und dieser Lauf liegt darüber, bei einem Fünftel der
Fehlfunde. Dass die Kette stimmt, zeigen der Paritätstest und die Stichprobe
der Stufenbilder: das Leuchten sitzt auf den Spitzen, die grünen Ringe liegen
in den cyanfarbenen Budgets. Der Rest des Abstands zu einer Obergrenze auf
Trainingsfotos entsteht vor dem Netz: vier schräge Registrierungen scheitern,
der Roll des Registrars kostet rund 3 Punkte (gemessen am 17.9.,
`docs/design/2026-09-16-roll-in-the-measurement.md`), und das Budget-Matching
des Korpus ist strenger als der Pixelradius des PoC. Auf der Fehlfundseite
sieht 0,12 richtig aus: 0,157 je Ansicht schräg gegen 53 Fehlfunde des
klassischen Finders. Die nicht gefundenen Pfeile entstehen laut Bericht fast
nur daraus, dass gar kein Kandidat über der Schwelle steht: die Auswahl
verliert genau einen der 265 schrägen Kandidaten im Budget, und fast jedes
Foto endet auf FEWER_THAN_EXPECTED. Wie weit die Heatmap-Werte an diesen
Stellen unter 0,12 liegen, zeigt der Bericht nicht, denn unterhalb der
Schwelle entsteht kein Kandidat. Die besten Fehlfunde liegen dagegen dicht über der Schwelle (0,125
bis 0,174), eine niedrigere Schwelle kauft Treffer also mit Fehlfunden. Für
Schritt 8 heißt das: 0,12 behalten und zuerst den Registrar angehen.

## Nachtrag 2026-09-21: die ersten ungesehenen Fotos

Die Serie vom 17.9.2026 (23 Fotos, zehn Passen auf 25 m, Korpus-Commit
ac64539) kam nach dem Training von `r4-all-2026-09` in den Korpus. Ihre Fotos
sind damit die ersten im Korpuslauf, die das Modell nicht gesehen hat. Gemessen
mit derselben Schwelle 0,12:

| Gruppe | Ansichten | gefunden | Rate | Fehlfunde je Ansicht |
|---|---|---|---|---|
| schräg, ungesehen (16 bis 22 Grad) | 8 | 23 / 44 | 52,3 % | 0,25 |
| schräg, Trainingsfotos | 70 | 264 / 401 | 65,8 % | 0,16 |
| frontal, ungesehen | 15 | 44 / 82 | 53,7 % | 0,67 |
| frontal, Trainingsfotos | 38 | 89 / 217 | 41,0 % | 0,29 |

Eine der acht schrägen Ansichten (`leicht-schraeg_07`) registriert nicht; auf
den sieben registrierten sind es 23 von 38, also 60,5 %. Das liegt nahe an den
63,3 % der FP-begrenzten Kreuzvalidierung und bestätigt sie im Rahmen dessen,
was acht Ansichten hergeben. Der klassische Finder kommt auf denselben acht
Ansichten auf 12 von 44. Auffällig ist die frontale Gruppe: die Rate liegt
über der der Trainingsfotos, die Fehlfunde aber auch. Sie häufen sich nicht
in einzelnen Fotos: zehn der 15 Ansichten haben einen oder zwei, quer durch
helle und dämmrige Aufnahmen.
Die Serie hat keine stark schräge Ansicht; über 30 Grad sagt sie nichts.

Die Pins in `LearnedArrowCorpusRun` und `ArrowCorpusRun` stehen jetzt auf 78
Fotos und 445 Treffern. Das Vorwort des gelernten Berichts nennt weiter alle
Fotos Trainingsfotos; für diese 23 stimmt das nicht mehr, bis ein neues Modell
sie einschließt.


## Nachtrag 2026-09-27: der Scan auf dem Platz

Die Serie vom 27.9.2026 (9 Fotos, vier Passen auf 25 m, sonnig, die Scheibe im
Schatten des Vordachs, Korpus-Commit c8d8bbb) ist die zweite, die das Modell
nicht gesehen hat, und die erste, zu der es einen Scan in der App gibt: jede
Passe wurde zusätzlich mit der App fotografiert, deren Ergebnis unkorrigiert
unter `annotation.app` (`kind: "scan"`) steht.

| Gruppe | Ansichten | gefunden | Rate | Fehlfunde je Ansicht |
|---|---|---|---|---|
| schräg, ungesehen (16 bis 23 Grad) | 3 | 10 / 18 | 55,6 % | 0,33 |
| frontal, ungesehen (4 bis 12 Grad) | 6 | 22 / 36 | 61,1 % | 0,17 |
| Scan in der App, eigene Fotos | 4 | 12 / 24 | 50,0 % | 0,25 |

Der Korpuslauf und der Scan sehen verschiedene Fotos derselben Passen; die
Wahrheit der Passe gilt für beide. Der Scan liegt damit im Band des
Korpuslaufs. Seine verpassten Pfeile verteilen sich über alle Ringe vom X bis
zur 5. Sein einziger Fehlfund liegt 0,1 Radien neben dem X-Pfeil der Passe
`g02`, dessen Spitze im ausgerissenen Gold steckt; vermutlich derselbe Pfeil,
falsch verortet. Zusammen mit dem 17.9. stehen die ungesehenen schrägen
Ansichten bei 33 von 62 (53,2 %), der klassische Finder auf den drei neuen bei
3 von 18. Die Pins stehen jetzt auf 81 Fotos und 463 Treffern.

Für die App heißt das: rund die Hälfte der Pfeile kommt aus dem Scan, der Rest
muss von Hand dazu. Das spricht dafür, die Foto-Korrekturebene (8c) früh
anzugehen: über sie wird eine gescannte Passe vollständig.

## Nachtrag 2026-09-30: 30 m, Dämmerung und Blitz

Die Serie vom 29.9.2026 (28 Fotos, 13 Passen, Korpus-Commit 77b200d) ist die
dritte, die das Modell nicht gesehen hat, und die erste auf 30 m: 8 Passen auf
30 m auf einer 80-cm-Auflage mit intaktem Gold, 2 auf 25 m auf einer Auflage mit
bis ins Stroh ausgeschossenem Gold, 2 auf 20 m auf der 40-cm-Hallenauflage in
der Dämmerung und eine Passe mit Blitz. Zwei Pfeile der ersten 20-m-Passe sind
Fehlschüsse und stehen nicht unter `shots`; es bleiben 164 Treffer in 28
Ansichten.

| Gruppe | Ansichten | gefunden | Rate | Fehlfunde je Ansicht |
|---|---|---|---|---|
| 30 m, schräg (15 bis 26 Grad) | 7 | 23 / 42 | 54,8 % | 0,14 |
| 30 m, frontal | 10 | 26 / 60 | 43,3 % | 0,30 |
| 25 m, ausgeschossenes Gold | 4 | 9 / 24 | 37,5 % | 0,50 |
| 20 m, 40 cm, Dämmerung | 5 | 3 / 26 | 11,5 % | 0,40 |
| Blitz, 20 m, 40 cm | 2 | 6 / 12 | 50,0 % | 3,00 |
| Scan in der App, eigene Fotos | 11 | 28 / 64 | 43,8 % | 0,27 |

Auf 30 m hält das Modell das Band der beiden früheren Serien. Einbrüche haben
vor allem einen Grund vor dem Modell: die Registrierung der App nimmt drei der
zehn schrägen Ansichten nicht an. Die schräge 25-m-Ansicht findet keine gelbe
Scheibe, weil das Gold fast ganz Stroh ist (`register.py` braucht dort die
neue Handvorgabe `--disc`); zwei schräge und zwei frontale 20-m-Ansichten
enden in FACE_MISMATCH, weil die senkrechte Dreifachauflage neben der
40-cm-Auflage zwei bis vier gelbe Scheiben ins Bild bringt. Das dürfte auch
erklären, warum der Scan in der App in der zweiten 20-m-Passe nichts fand. Der
Blitz erzeugt Fehlfunde (sechs in zwei Ansichten), findet aber die Hälfte.

Zusammen mit dem 17.9. und 27.9. stehen die ungesehenen schrägen Ansichten bei
56 von 120 (46,7 %), der klassische Finder auf den zehn neuen bei 12 von 58.
Die Pins stehen jetzt auf 91 Fotos und 521 Treffern, davon 21 Fotos gemessen,
70 obere Schranke.

Für die App heißt das: eine zweite Auflage im Bild darf den Scan nicht
abbrechen lassen. Die Registrierung sollte die Scheibe wählen, die der Runde
entspricht (Größe, Lage in der Bildmitte), statt bei mehreren gelben Scheiben
aufzugeben; und ein ausgeschossenes Gold braucht einen Weg über die äußeren
Ringe, wenn die Mitte keinen Halt mehr gibt.

## Nachtrag 2026-10-08: Halle, zerschossene Auflagen

Die Serie vom 6. und 7.10.2026 (23 Fotos, 18 Passen, Korpus-Commit 4aa486d) ist
die erste aus der Halle: 18 m, Kunstlicht, je drei Pfeile auf 40-cm-Auflagen,
die stark zerschossen sind. Alle 23 Ansichten sind frontal (1 bis 12 Grad), die
Serie ändert die schräge Gruppe und damit die Pins des Finders nicht. Das Modell
hat sie nicht gesehen.

| Gruppe | Ansichten | gefunden | Rate | Fehlfunde je Ansicht |
|---|---|---|---|---|
| 6.10., Nachbarauflage im Bild | 4 | 0 / 12 | 0 % | 0 |
| 6.10., Gold in Fetzen | 11 | 12 / 33 | 36,4 % | 1,91 |
| 7.10., stark beschossen | 8 | 6 / 24 | 25,0 % | 2,13 |
| Scan in der App, eigene Fotos | 17 | 11 / 51 | 21,6 % | 1,76 |
| klassischer Finder, alle | 23 | 7 / 69 | 10,1 % | 1,13 |

Zwei Dinge sind neu. Erstens die Fehlfunde: auf den 19 Ansichten mit der
richtigen Auflage stehen 38 Fehlfunde gegen 18 Treffer, rund zwei je Ansicht,
wo die frontalen Ansichten bisher bei 0,3 bis 0,7 lagen. Im Scan der App
sitzen die Fehlfunde, über die entzerrten Fotos gelegt, auf alten
Einschusslöchern, und dieselben Löcher kehren über mehrere Passen an derselben
Stelle wieder; für den Korpuslauf ist das nicht einzeln nachgesehen, das Bild
der Zahlen ist dasselbe. Die Trainingsfotos zeigen überwiegend 80-cm-Auflagen
im Freien; eine so zerschossene 40-cm-Auflage mit nur drei Pfeilen kommt darin
nicht vor.

Zweitens die Registrierung: in den ersten vier Ansichten des 6.10. ragt unten
rechts eine saubere, um 45 Grad gedreht hängende Nachbarauflage ins Bild. Die
Registrierung der App meldet `registered`, nimmt aber deren Gold (Fehler 2,8
bis 2,9 Radien gegen die Wahrheit), und der Finder sucht auf der falschen
Scheibe. Zu den drei Passen dieser Fotos hat der Scan in der App keinen Treffer
gespeichert. `register.py` fällt in drei der vier Fotos auf dieselbe Auflage
herein und braucht `--disc`. Anders als bei FACE_MISMATCH am 29.9. gibt es hier
keine Fehlermeldung, der Fehler ist still.

Für das Nachtraining heißt das: zerschossene Auflagen mit wenigen Pfeilen
gehören in die Trainingsmenge, dazu als Gegenprobe ein Foto derselben Auflage
ohne Pfeile. Für die App: die Wahl der Auflage bei mehreren gelben Scheiben
(Nachtrag vom 30.9.) muss auch den Fall abdecken, dass die fremde Scheibe die
sauberere ist; Lage zur Bildmitte und Vollständigkeit der Ringe unterscheiden
die beiden hier eindeutig.

## Nachtrag 2026-11-24: Halle im November, ohne App-Daten

Die Serie vom November 2026 (107 Fotos an vier Tagen, 59 Passen, Korpus-Commit 1ee81fe, 3 bis 6 Pfeile
je Passe) stammt aus derselben Halle wie die vom Oktober: 18 m, Kunstlicht,
40-cm-Auflagen. In der App wurde an diesen Tagen nichts erfasst, es gibt also
keinen Scan-Vergleich, nur den Korpuslauf. Bis auf eine Ansicht (22.11.,
15,7 Grad) sind alle frontal, die schräge Gruppe wächst um diese eine Ansicht,
deren Auflage die Registrierung nicht findet (`FACE_NOT_FOUND`); die Pins des
Finders bleiben in der Sache gleich. Das Modell hat die Serie nicht gesehen.

| Gruppe | registrierte Ansichten | gefunden | Rate | Fehlfunde je Ansicht |
|---|---|---|---|---|
| 8.11., zerschossene Auflage | 10 | 6 / 32 | 19 % | 2,6 |
| 8.11., frische Auflage ab 16:34 | 7 | 11 / 21 | 52 % | 0,9 |
| 11.11., mäßig beschossen | 11 | 17 / 53 | 32 % | 2,5 |
| 15.11., stark beschossen | 40 | 62 / 180 | 34 % | 2,9 |
| 22.11., Gold in Fetzen | 21 | 40 / 86 | 47 % | 2,2 |
| alle | 89 | 136 / 372 | 36,6 % | 2,5 |
| klassischer Finder, alle | 89 | 32 / 372 | 8,6 % | 1,8 |

Das Bild vom Oktober bestätigt sich mit mehr Pfeilen: auf zerschossenen
40-cm-Auflagen stehen rund zweieinhalb Fehlfunde je Ansicht. Neu ist das
Gegenstück: auf der frischen Auflage des 8.11. findet derselbe Finder die
Hälfte der Pfeile bei unter einem Fehlfund je Ansicht. Für das Nachtraining
sind die zerschossenen Hallenauflagen damit der dringendste Fall.

Die Registrierung (unverändert seit Oktober) nimmt diesmal keine falsche
Auflage: 18 der 107 Ansichten registriert sie nicht, und zwar dort, wo eine
zweite Auflage ganz im Bild liegt; im Oktober war die Nachbarauflage am
Bildrand angeschnitten und wurde still genommen. Auf 13 Fotos des 11.11. liegen saubere Auflagen unten im Bild am Boden,
dazu 8.11. `frontal_20` (zerschossene Nachbarauflage am Rand) und zwei des
15.11.; die App meldet dort `FACE_MISMATCH` (zwei oder drei gelbe Scheiben).
15.11. `frontal_40` (Gold zerschossen) und die schräge Ansicht des 22.11.
enden in `FACE_NOT_FOUND`.
Alle 89 registrierten Ansichten liegen bei höchstens 0,0065 Radien
Registrierungsfehler. Für den Nutzer heißt das: kein falsches Ergebnis, aber
auch keines. Die Wahl der Scheibe (Größe, Lage zur Bildmitte, Vollständigkeit
der Ringe) bleibt die offene Aufgabe aus dem Oktober-Nachtrag.

## Nachtrag 2026-11-30: erster Hallentest von r6 mit App-Scan

Am 27.11.2026 wurde in derselben Halle jede Passe mit der App gescannt, mit dem
Modell r6-all-2026-11 (Branch `model/r6-all-2026-11`), und nichts korrigiert;
dazu je Passe ein oder zwei Kamerafotos (12 Fotos, 8 Passen, Korpus-Commit
6065cd5, alle frontal, 3 bis 8 Grad). Das Modell hat die Serie nicht gesehen
(trainiert auf dem Korpus 9e8e325). Die stark beschossene Auflage mit
zerschossenem Gold ist der Fall, der im November-Nachtrag als dringendster
stand.

| Messung | gefunden | Rate | Fehlfunde |
|---|---|---|---|
| Scan in der App, je Passe | 35 / 47 | 74 % | 1 (ein Pfeil doppelt) |
| davon Passen mit 6 Pfeilen in der Runde | 32 / 42 | 76 % | 1 |
| Korpuslauf, je Kamerafoto | 55 / 70 | 79 % | 6 auf 12 Ansichten (0,5 je Ansicht) |

Zum Vergleich der Hallen-Scan vom Oktober mit r4: 11 von 51, 30 Treffer auf
alten Löchern; im November-Korpuslauf r4 36,6 % bei 2,5 Fehlfunden je Ansicht.
Die erste Passe lag in einer Runde mit 3 Pfeilen je Passe und konnte nur drei
ihrer fünf Pfeile tragen. Übersehen werden vor allem Spitzen dicht beieinander
im zerschossenen Gold (X, 9, 9, 10) und Pfeile weit außen (Ringe 2 bis 6, 8).
Alle 12 Ansichten registrieren die gemeinte Auflage, obwohl links eine
Nachbarauflage angeschnitten ist; die Pins ändern sich nur in den Zählungen
(RealCorpusTest 323/316/7, FootPoint 307, Roll 262 Ansichten/240 verankert,
Spreizungen unverändert), die schräge Gruppe bleibt, wie sie war.

## Nachtrag 2026-12-03: Hallenserien vom 1. und 2.12., mehrere Fotos je Passe

Am 1. und 2.12.2026 wurde wieder jede Passe in der App mit r6 gescannt und
nicht korrigiert, diesmal **jede Passe aus zwei bis drei Positionen**
fotografiert (77 Fotos, 36 Passen, Korpus-Commit 67f56e3, 0,9 bis 18,7 Grad,
zwei Ansichten leicht schräg). r6 hat beide Tage nicht gesehen.

| Messung | gefunden | Fehlfunde |
|---|---|---|
| Scan in der App, 1.12. | 34 / 47 | 5, meist auf Schäften |
| Scan in der App, 2.12. | 100 / 120 | 2 |
| Korpuslauf je Kamerafoto, 1.12. | 82 / 100 | 4 auf 17 Ansichten |
| Korpuslauf je Kamerafoto, 2.12. | 204 / 264 | 12 auf 60 Ansichten |

Alle 77 Ansichten registrieren die gemeinte Auflage; die Pins ändern sich nur
in den Zählungen (RealCorpusTest 401/393/8, FootPoint 384, Roll 339
Ansichten/317 verankert bei unveränderten Spreizungen 5,1 und 4,6 Grad); die
schräge Gruppe wächst um die zwei leicht schrägen Ansichten auf 94 Fotos.

**Mehrere Fotos je Passe.** Weil jede Ansicht in denselben Auflagenrahmen
entzerrt wird, lassen sich die Heatmaps des Modells über die Ansichten einer
Passe mitteln, bevor die Spitzen gesucht werden: eine Spitze liegt aus jeder
Kameraposition an derselben Stelle, ein Schaft oder eine Befiederung wandert
mit. Gemessen mit `learn/fuse.py` im Korpus auf den drei Serien, die r6 nicht
kennt (27.11., 1.12., 2.12.: 44 Passen, 89 Ansichten, 39 Passen mit zwei oder
mehr, 214 Pfeile), je Passe gegen die Wahrheit der Passe. Die Ansichten sind
dabei **mit der Registrierung der App** entzerrt (`learned-homographies.json`,
das `LearnedArrowCorpusRun` jetzt mitschreibt), Rollanker eingeschlossen:

| Verfahren | Schwelle | gefunden | Fehlfunde je Passe |
|---|---|---|---|
| eine Ansicht (heute) | 0,08 | 77,3 % | 0,94 |
| eine Ansicht | 0,12 | 71,2 % | 0,53 |
| Heatmaps gemittelt | 0,08 | **82,7 %** | **0,55** |
| Heatmaps gemittelt | 0,12 | 76,2 % | 0,25 |
| Vereinigung der Funde | 0,08 | 80,4 % | 0,89 |
| nur Funde aus zwei Ansichten | 0,08 | 71,5 % | 0,45 |

Bei gleich vielen Fehlfunden findet das Mittel rund elf Punkte mehr als eine
Ansicht, bei gleicher Trefferquote mit einem Viertel der Fehlfunde. Mit den
Homographien aus den Sidecars statt denen der App sind es 81,8 % bei 0,45
Fehlfunden; die Registrierung der App kostet also fast nichts. Die Zahlen hier
zählen Fehlfunde anders als der Korpuslauf (jeder Peak über der Schwelle bis
zur Pfeilzahl, auch außerhalb der Auflage); verglichen wird nur innerhalb
derselben Tabelle. Offen für die App: der Ablauf mit einem zweiten Foto, die
doppelte Rechenzeit, und was geschieht, wenn eine Aufnahme nicht registriert.

## Nachtrag 2026-12-09: Hallenserie vom 8.12., erster Mehrfoto-Scan

Am 8.12.2026 lief zum ersten Mal der Mehrfoto-Scan aus
`docs/design/2026-12-03-multi-photo-scan-design.md` im Training: zwei App-Fotos
je Passe, die Heatmaps gemittelt, r6, nicht korrigiert. Dazu jede Passe aus
zwei bis drei Positionen mit der Kamera (38 Fotos, 18 Passen, Korpus-Commit
4ab3579, 0,6 bis 16,9 Grad, eine Ansicht leicht schräg). Neun Passen stehen in
der App, neun hat der Schütze nur fotografiert, um den Ablauf nicht
aufzuhalten. r6 hat die Serie nicht gesehen.

| Messung | gefunden | Fehlfunde |
|---|---|---|
| Mehrfoto-Scan in der App (9 Passen) | 32 / 32 | 1 |
| Korpuslauf je Kamerafoto | 115 / 128 | 5 auf 38 Ansichten |
| `MultiViewCorpusRun`, eine Ansicht (18 Passen) | 54 / 60 (90,0 %) | 0,13 je Passe |
| `MultiViewCorpusRun`, Heatmaps gemittelt | 56 / 60 (93,3 %) | 0,17 je Passe |

Der eine Fehlfund der App: in einer Runde mit 6 Pfeilen hat der Schütze 5
geschossen, und die Auswahl füllt den sechsten Platz mit einem alten Loch,
weil sie immer so viele Peaks nimmt, wie die Runde Pfeile hat
(`peaks.take(expectedShots)`). Umgekehrt steckten in einer nur fotografierten
Passe vier Pfeile in einer Runde mit drei; der Scan hätte einen davon
stillschweigend weggelassen. Die Pfeilzahl der Runde als Obergrenze statt als
Soll zu behandeln, ist als eigene Änderung vorgesehen.

Alle 38 Ansichten registrieren die gemeinte Auflage; die Pins ändern sich nur
in den Zählungen (RealCorpusTest 439/431/8, FootPoint 422, Roll 377
Ansichten/355 verankert bei unveränderten Spreizungen 5,1 und 4,6 Grad); die
schräge Gruppe wächst um die eine leicht schräge Ansicht auf 95 Fotos und
539 Treffer, 392 gefunden bei 15 Fehlfunden. `MultiViewCorpusRun` zählt den
8.12. zu den ungesehenen Hallenserien; über alle vier (57 Passen, 122
Ansichten, 247 Pfeile) findet eine Ansicht 81,6 % bei 0,20 Fehlfunden je
Passe, das Mittel 87,0 % bei 0,14.

## Nachtrag 2026-12-13: Hallenserie vom 11.12., erster Foto-um-Foto-Scan

Am 11.12.2026 lief zum ersten Mal der Foto-um-Foto-Scan aus
`docs/design/2026-12-09-burst-scan-design.md` (Branch `plan/burst-scan`) im
Training: freie Kamera-App, zwei bis drei Fotos je Passe, die App wertet Kopien
davon aus, die Heatmaps gemittelt, r6, nicht korrigiert. Die Kamerafotos sind
damit zugleich die Scan-Fotos (57 Fotos, 20 Passen zu 3 Pfeilen, Korpus-Commit
c2a73b5, 2,0 bis 30,4 Grad, 25 Ansichten schräg). r6 hat die Serie nicht
gesehen.

| Messung | gefunden | Fehlfunde |
|---|---|---|
| Foto-um-Foto-Scan in der App (20 Passen) | 55 / 60 | 2 |
| Korpuslauf je Kamerafoto | 153 / 171 | 3 auf 57 Ansichten |
| `MultiViewCorpusRun`, eine Ansicht | 53,18 / 60 (88,6 %) | 0,09 je Passe |
| `MultiViewCorpusRun`, Heatmaps gemittelt | 55 / 60 (91,7 %) | 0,10 je Passe |

Verfehlt: drei Pfeile im Schwarz (Ring 4; beim einen nachgeprüften liegt der
Peak in der gemittelten Heatmap genau an der Schwelle 0,08) und einer von zwei Pfeilen, die
etwa 8 mm nebeneinander im Gold stecken; dort zeigt keine einzelne Ansicht
einen zweiten Peak, das Netz verschmilzt die beiden Spitzen. Beides ist
Lernstoff für ein Nachtraining.

Die zwei Fehlfunde stammen aus einer Passe: die Ansicht
`2026-12-11_halle_frontal_26` ist um 7,7 Grad verdreht entzerrt. Der Roll-Anker
misst genau das, aber mit Stärke 1,35 unter `MIN_STRENGTH` 2,0, und wendet es
deshalb nicht an. In der gemittelten Heatmap werden aus einem Pfeil zwei Peaks
etwa 8 mm auseinander, der Doppelpeak nimmt einen der drei Plätze, und der
schwache 4er fällt heraus. Die Schwelle zu senken scheidet aus: schon knapp
unter 2,0 verankert der Anker eine Ansicht vom 15.9. falsch (Spreizung 6 bis 10
Grad). In 4 der 20 Passen vom 11.12. liegt eine nicht verankerte Ansicht 4,5
bis 8 Grad gegen die verankerten; nur in der einen kostete das einen Pfeil.
Eine Ausrichtung nicht verankerter Ansichten an den verankerten vor dem
Mitteln ist als mögliche eigene Änderung notiert, nicht begonnen.

Ein Grenzfall der Wertung, vom Schützen bemerkt: ein Pfeil auf der Linie 8/7,
alle drei Ansichten setzen die Spitze übereinstimmend bei Radius 0,311 bis
0,323; mit 5 mm Pfeildurchmesser zählt bis etwa 0,315 die 8. Die Abweichung
von rund 2 mm liegt in der Messgenauigkeit.

Alle 57 Ansichten registrieren die gemeinte Auflage; die Pins ändern sich nur
in den Zählungen (RealCorpusTest 496/488/8, FootPoint 479, Roll 434
Ansichten/397 verankert bei unveränderten Spreizungen 5,1 und 4,6 Grad); die
schräge Gruppe wächst auf 120 Fotos und 614 Treffer, 459 gefunden bei 15
Fehlfunden. `MultiViewCorpusRun` zählt den 11.12. zu den ungesehenen
Hallenserien: über alle fünf eine Ansicht 83,0 % bei 0,18 Fehlfunden je Passe,
gemittelt 87,9 % bei 0,13.
