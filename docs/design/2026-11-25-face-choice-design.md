# Auflagenwahl bei mehreren Auflagen im Bild — Design

Datum: 2026-11-25
Status: Design, noch nicht umgesetzt
Basis: Branch `corpus/series-2026-11` (`063bc7fc`), darunter der ganze 8b-Stapel
Vorgänger: `2026-09-24-app-integration-scan-design.md` (8b: Scan aus der Eingabe,
Meldungen, Leitsatz), `2026-09-23-registration-roll-anchor-design.md`

## Ziel und Anlass

Der Scan gibt heute auf, sobald er mehr gelbe Scheiben sieht, als die Auflage
haben soll (`OpenCvFaceRegistrar.kt:88`, Meldung „Foto passt nicht zur Auflage“).
In der Halle ist das der Normalfall, nicht die Ausnahme: Nachbarauflagen hängen
im Bild, saubere Auflagen liegen am Boden, eine Dreifachauflage hängt daneben.
In der Hallenserie vom November ging so jedes sechste Foto verloren (16 von
107), am 11.11. waren es 13 von 24. Kein Modell-Training hilft dagegen, weil der
Scan abbricht, bevor ein Pfeil gesucht wird.

Ziel: **Bei mehreren Auflagen im Bild wählt die App die gemeinte selbst, wenn
das eindeutig ist, und fragt sonst nach: Die Schützin oder der Schütze tippt
die gemeinte Auflage im Foto an.** (Entscheidung des Nutzers, Variante C.)

## Ziele, Nicht-Ziele, Anti-Ziele

- **Ziel:** Hallenfotos mit Nachbarauflagen werden gescannt. Wo die App unsicher
  ist, kostet es einen Tipp statt eines neuen Fotos.
- **Ziel:** Gemessen an der Sammlung, nicht geraten (Abschnitt *Messung*).
- **Nicht-Ziel:** Dreifachauflagen scannen. `ScanSupport` bietet den Scan nur
  für einfache Auflagen an; die Regel greift nur, wenn genau eine Auflage
  erwartet wird (`layout.faceCount == 1`). Bei mehr erwarteten Auflagen bleibt
  alles wie heute.
- **Nicht-Ziel:** Die Dreifachauflage daneben als solche erkennen. Sie fällt
  unter „nicht eindeutig“ und wird gefragt.
- **Anti-Ziel:** Eine still falsch gewählte Auflage. Der Leitsatz aus 8b gilt:
  lieber nichts eintragen als etwas Falsches. Lieber einmal zu oft fragen.

## Messung an der Sammlung (2026-11-25)

Ein Wegwerf-Lauf hat für jedes Korpusfoto die Scheibensuche der App genau wie
der Registrierer gerechnet (zwei Durchgänge, `YellowDiscs.find`) und bei mehr
als einer gezählten Scheibe ausgegeben: Radius, Abstand zur Bildmitte (geteilt
durch die halbe Bilddiagonale) und welche Scheibe die Wahrheit aus dem Sidecar
trifft.

- 24 Fotos haben mehr als eine gezählte Scheibe, 20 davon mit Wahrheit.
- **Größte Scheibe nehmen:** falsch bei allen 13 vom 11.11. (die Auflagen am
  Boden sind näher an der Kamera, also größer).
- **Mittigste Scheibe nehmen:** richtig bei 19 von 20. Falsch bei
  `2026-09-29_bedeckt_frontal_16`: Die Dreifachauflage daneben liegt bei 0.18,
  die gemeinte bei 0.25.
- **Abstand der mittigsten zur zweitmittigsten Scheibe:** bei den drei
  Dreifachauflagen-Fotos vom 29.9. 0.07, 0.09 und 0.12; bei allen übrigen 17
  mindestens 0.23 (kleinster: `2026-11-11_halle_frontal_14`). Dazwischen liegt
  eine klare Lücke.
- `2026-09-29_bedeckt_leicht-schraeg_09`: Die gemeinte Scheibe ist gar nicht
  unter den gezählten; die beiden gezählten liegen mit dem Mittelpunkt am
  linken Bildrand (x = 0 und 9 px bei Radius 42 und 44).

Mit der Regel unten: 17 Fotos automatisch richtig, 3 gefragt, keins falsch
gewählt; `leicht-schraeg_09` wird gefragt.

## Ansätze

1. **Mitte mit Abstand, sonst fragen** (gewählt). Automatisch nur, wenn die
   mittigste Scheibe deutlich mittiger liegt als die zweitmittigste und nicht
   aus dem Bild ragt; sonst Auswahl durch Antippen. Eine Regel mit einer
   Konstante, die in einer gemessenen Lücke liegt.
2. **Formel aus Mitte und Größe.** Hätte alle 20 automatisch richtig gewählt,
   wäre aber an genau diesen 20 Fotos eingestellt; bei einer neuen Hallenlage
   wählt sie womöglich still falsch. Verworfen wegen des Anti-Ziels.
3. **Nur eine Meldung** („gemeinte Auflage mittig fotografieren“). Billig, aber
   kostet bei jedem Zweifel ein neues Foto. Verworfen, der Nutzer will
   antippen.

Der Nutzer hat Ansatz 1 gewählt.

## Die Regel

Gilt nur bei `layout.faceCount == 1` und mehr als einer gezählten Scheibe
(`discs.counted`, nach dem zweiten Durchgang).

Für jede gezählte Scheibe:
- `centre` = Abstand ihres Mittelpunkts zur Bildmitte, geteilt durch die halbe
  Diagonale des Arbeitsbilds (0 = Mitte, 1 = Ecke);
- `ragtHeraus` = ihr Mittelpunkt liegt näher an einem Bildrand als ihr Radius.

Die Scheiben nach `centre` sortiert: A die mittigste, B die zweitmittigste.
**Automatisch gewählt wird A genau dann, wenn `centre(B) − centre(A) ≥ 0.17`
und A nicht herausragt.** Sonst ist die Wahl offen und die App fragt.

0.17 liegt in der Mitte der gemessenen Lücke (0.12 bis 0.23). Die Konstante
steht mit dieser Herkunft im Code.

Herausragende Scheiben werden nie automatisch gewählt, beim Antippen aber
angeboten.

## Mit Vorgabe: die angetippte Auflage

Hat der Nutzer eine Auflage angetippt, läuft die Erkennung noch einmal mit
einer **Vorgabe**: einem Punkt im Foto. Der Registrierer nimmt dann die
Scheibe, deren Kreis den Punkt enthält (Abstand ≤ 1.5 × Radius, die nächste,
falls mehrere). Gesucht wird dabei unter **allen gemessenen Scheiben**
(`discs.measured` nach dem Zusammenlegen), nicht nur unter den gezählten. So
findet ein Tipp auch eine Auflage, die das Zählen aussortiert hat: eine, die
kleiner als halb so groß wie die größte ist, oder ein ausgeschossenes Gold
neben einer sauberen Scheibe (`leicht-schraeg_09`). Liegt keine Scheibe so
nah, ist das Ergebnis `FACE_NOT_FOUND`. Auch bei nur einer gezählten Scheibe
wird die Vorgabe geprüft. *(Eigene Entscheidung nach der Prüfung.)*

**Farbbezug nach der Wahl.** Heute nimmt der zweite Klassifizierungsdurchgang
seinen Farbbezug von der größten gezählten Scheibe. Am 11.11. ist das die
Auflage am Boden. Das Zählen bleibt so, wie es ist; daran hängt die gemessene
Lücke. Ist aber eine andere Scheibe gewählt (automatisch oder per Vorgabe),
wird vor der Ringsuche **noch einmal mit dem Farbbezug der gewählten Scheibe**
klassifiziert. Die Ringsuche arbeitet dann auf Farben, die zur gemeinten
Auflage passen. Ist die gewählte die größte, ändert sich nichts.
*(Eigene Entscheidung.)*

Die Vorgabe wird **relativ zum Foto** angegeben (x / Breite, y / Höhe, nach der
EXIF-Drehung), nicht in Pixeln. So bleibt sie richtig, egal in welcher Größe
die App das Foto dekodiert (`DecodeReduction`) und wie stark der Registrierer
verkleinert.

## Schnittstelle (Modul `detection`)

- `RegistrationRequest` bekommt `faceHint: Vec2? = null` (relativ, siehe oben).
  `DetectionRequest` bekommt dasselbe Feld und reicht es durch.
- Ist die Wahl offen, liefert der Registrierer weiter `FACE_MISMATCH`, jetzt mit
  den Kandidaten: `RegistrationOutcome.Failed` bekommt
  `candidates: List<FaceCandidate> = emptyList()`, und `DetectionResult` reicht
  sie als `faceCandidates` weiter.
- `FaceCandidate(centre: Vec2, radius: Double)`: relativ zum Foto wie die Vorgabe,
  der Radius relativ zur Bildbreite. Angeboten werden alle gezählten Scheiben,
  auch herausragende.
- `FACE_MISMATCH` ohne Kandidaten bleibt möglich: bei mehr erwarteten Auflagen
  als heute, wie bisher.
- Automatisch gewählt oder per Vorgabe: Danach läuft alles wie heute mit genau
  dieser einen Scheibe (Ringsuche, Verfeinerung, Roll-Anker).

## Ablauf in der App

```
Foto -> Scan -> FACE_MISMATCH mit Kandidaten?
                 nein: wie heute
                 ja:   Auswahl anzeigen
                         Tipp auf eine Auflage -> Scan mit Vorgabe -> wie heute
                         Abbrechen             -> Meldung wie heute (Foto bleibt an der Passe)
```

**Die Auswahl:** ein Dialog über der Passeneingabe mit dem Foto, eingepasst in
den Dialog, und einem Kreis um jede Kandidatenscheibe. Darüber steht: „Mehrere
Auflagen im Bild – tippe die gemeinte an.“ Ein Tipp zählt für den Kandidaten,
in dessen Kreis er fällt (bei Überlappung der nächste Mittelpunkt). Ein Tipp
daneben geht als Vorgabe an seiner Stelle durch: Vielleicht liegt dort eine
Auflage, die das Zählen aussortiert hat. Dazu gibt es einen Knopf „Abbrechen“.

```
┌─────────────────────────────────┐
│ Mehrere Auflagen im Bild –      │
│ tippe die gemeinte an.          │
│  ┌───────────────────────────┐  │
│  │        ( ◎ )              │  │
│  │                           │  │
│  │  (◎)                      │  │
│  │                     ( ◎ ) │  │
│  └───────────────────────────┘  │
│                      ABBRECHEN  │
└─────────────────────────────────┘
```

- Der zweite Scan zeigt denselben Fortschrittsdialog mit „Abbrechen“ wie der
  erste.
- **Er liest das Kamera-Original, nicht die Kopie an der Passe.** Die Kopie
  (2048 px, ohne EXIF) hätte andere Pixel als der erste Scan und alle Pins,
  und ohne EXIF fehlt die Brennweite. Deshalb bleibt das Original erhalten,
  solange die Auswahl offen ist. Gelöscht wird es erst nach dem zweiten Scan
  oder bei „Abbrechen“. Heute löscht `EndScanFlow.execute` es im `finally`,
  sobald der Lauf fertig ist. Bei offener Auswahl gilt der Lauf noch nicht als
  fertig. Die Ablage an der Passe geschieht wie heute einmal beim ersten Scan.
  *(Eigene Entscheidung nach der Prüfung.)*
- **Die Auswahl übersteht das Drehen des Handys.** Die Eingabe-Activity wird
  beim Drehen neu erzeugt. Der *pending scan* in `outState` bekommt deshalb
  für die offene Auswahl die Kandidaten dazu (je drei Zahlen). Nach dem
  Neuaufbau erscheint die Auswahl wieder, ohne neuen Scan. Das Original liegt
  ja noch. *(Eigene Entscheidung.)*
- Eintragen, Rückfrage bei vorhandenen Treffern, Rückgängig, `endId`-Prüfung:
  unverändert aus 8b.
- Liefert auch der Scan mit Vorgabe `FACE_NOT_FOUND`, kommt die Meldung dafür
  wie heute.
- Nach Prozesstod hilft derselbe Weg: Mit dem gespeicherten *pending scan*
  samt Kandidaten erscheint die Auswahl wieder.

## Tests

- **Einheit (`detection`):** synthetische Bilder mit zwei Scheiben.
  - Eindeutig mittig: automatisch gewählt.
  - Abstand unter 0.17: `FACE_MISMATCH` mit zwei Kandidaten.
  - Mit Vorgabe auf jede der beiden: jeweils deren Mittelpunkt.
  - Vorgabe ins Leere: `FACE_NOT_FOUND`.
  - Mittigste ragt heraus: gefragt.
- **Korpus (`RegistrationCorpusRun` oder ein eigener Lauf):** bei jedem
  Korpusfoto mit mehreren Scheiben und Wahrheit ist die automatische Wahl
  entweder die Wahrheit oder offen. Nie eine andere Scheibe; das ist eine harte
  Prüfung. Zusätzlich: Mit der Vorgabe auf die Wahrheit registriert jedes
  dieser Fotos mit einem Fehler im selben Rahmen wie die übrigen. Das gilt
  auch für `leicht-schraeg_09`, dessen Scheibe nicht gezählt wird.
- **App, Zustand:** Die offene Auswahl übersteht Neuaufbau, und das Original
  wird bei offener Auswahl nicht gelöscht, wohl aber nach „Abbrechen“.
- **Das Foto mit drei Auflagen** (`a6_x99999_multiple_targets`): Die Prüfung
  „muss `FACE_MISMATCH` sein“ wird ersetzt. Die gemeinte Auflage liegt dort mit
  Abstand 0.49 klar in der Mitte; künftig wird sie gewählt, und die Prüfung
  verlangt das.
- **Pins:** Fotos, die heute an `FACE_MISMATCH` scheitern, registrieren
  künftig. Die Pins von `ArrowCorpusRun`, `LearnedArrowCorpusRun` und
  `RollAnchorCorpusRun` werden neu gesetzt, mit Begründung im Commit.
- **App:** `ScanApplication` bekommt den neuen Fall (Kandidaten → Auswahl),
  rein als Funktion getestet wie bisher. Der Dialog selbst wird von Hand am
  Handy getestet: ein Hallenfoto mit Nachbarauflage, eins mit Dreifachauflage
  daneben.

## Dem Bauenden überlassen

- Wo genau die Regel sitzt (im Registrierer oder in einer kleinen eigenen
  Funktion, die er aufruft). Sie soll ohne OpenCV testbar sein.
- Das Layout des Dialogs, die Kreisfarbe, Texte im Detail (deutsch und
  englisch).
- Ob die Korpusprüfung ein eigener Lauf wird oder in `RegistrationCorpusRun`
  steht.

## Offene Risiken

- Die Lücke zwischen 0.12 und 0.23 stammt aus 20 Fotos aus zwei Hallen-
  bzw. Platzlagen. Neue Lagen können darunter fallen. Dann fragt die App
  öfter; falsch wählt sie nur, wenn eine falsche Scheibe deutlich mittiger
  liegt als die gemeinte. Das prüft der Korpuslauf bei jeder neuen Serie.
- Die Ringsuche ab der gewählten Scheibe kann von einer dicht danebenliegenden
  Nachbarauflage gestört werden. `register.py` registriert die 13 Fotos vom
  11.11. mit Handvorgabe sauber; für die App zeigt es erst der Korpuslauf.
