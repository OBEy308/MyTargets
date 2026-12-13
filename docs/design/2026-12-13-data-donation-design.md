# Datenspende für die Beta-App

Stand 2026-12-13. Kleine Änderung, freigegeben im Gespräch am selben Tag.

## Warum

Bisher stammen alle Fotos im Korpus vom selben Schützen, mit demselben Handy und denselben Pfeilen. Ein paar Vereinsmitglieder sollen die App als Beta testen. Ihre Fotos sind das, was das Modell am meisten weiterbringt: andere Handys, Pfeile, Auflagen, Licht und Fotografierstile. Das Spenden soll für sie so einfach wie möglich sein, also ein Knopf statt Sicherung, Dateimanager und Browser.

## Ziele

- Ein Menüpunkt „Daten spenden“ in den Einstellungen. Er lädt mit einem Tipp und einer Bestätigung die Daten der App auf eine OpenCloud-Datei-Ablage.
- Der Upload-Link lässt sich jederzeit in OpenCloud widerrufen. Danach ist der Upload aus allen ausgelieferten Apps tot.
- Der Link steht nicht im öffentlichen Repo.
- Der Teil lässt sich später mit wenigen Handgriffen ohne Reste entfernen.
- Scan-Kopien behalten künftig Brennweite, Kameramodell und Aufnahmezeit, aber kein GPS. Daraus berechnet der Korpus die Kameradaten.

## Nicht-Ziele

- Keine Konten, keine Anmeldung, kein Upload im Hintergrund, kein automatisches Wiederholen.
- Kein Auswählen einzelner Trainings: Gespendet wird alles, was die Sicherung enthält.
- Kein Löschen oder Nachsehen auf dem Server durch die App. Die Datei-Ablage zeigt nichts an.
- Kamera-Metadaten werden für Scan-Kopien, die schon bestehen, nicht nachgetragen.

## Anti-Ziele

- Es darf kein Ort die App verlassen: weder GPS noch der Ortsname des Trainings.
- Ohne eingetragenen Link darf die App nichts von der Spende zeigen. Builds ohne `DONATION_URL` (Release, fremde Forks) sehen den Menüpunkt nicht.
- Die Spende darf nichts an den Daten auf dem Handy ändern.

## Ansätze

1. **Ohne Code:** Der Tester erstellt eine Sicherung, sucht die ZIP im Dateimanager und lädt sie im Browser über den Link hoch. In der App ändert sich nichts, aber es sind vier Schritte mit Dateisuche.
2. **Knopf „Daten spenden“ mit direktem Upload (gewählt):** ein Tipp, eine Bestätigung. Die App nutzt die Sicherungs-ZIP und OkHttp weiter, beides ist schon in der App.
3. **Teilen-Dialog von Android:** Die App erzeugt die ZIP und öffnet „Teilen“. Auf einen Upload-Link kann man darüber nicht teilen, es bräuchte die OpenCloud-App beim Tester. Verworfen.

Der Nutzer hat Ansatz 2 gewählt, mit Brennweite und ohne GPS.

## Entscheidungen

- **Ort in der App:** Hauptseite der Einstellungen, unter „Sicherung“. Der Eintrag ist nur sichtbar, wenn `BuildConfig.DONATION_URL` nicht leer ist.
- **Bestätigung:** Ein Dialog sagt, was gesendet wird und wohin: alle Trainings, Bögen und Pfeile und die Fotos der Pfeilerkennung, ohne Ort und ohne Unterschriften, an den Entwickler der Beta. Danach laufen Fortschritt, „Danke“ oder eine Fehlermeldung mit „Erneut versuchen“.
- **Inhalt:** aufgebaut wie die ZIP von `BackupUtils.zip`, also `data.db` und die Bilddateien, aber ohne führenden Schrägstrich (Android 14 und neuer lehnen `/data.db` beim Lesen ab). Bilddateien sind nur die Scan-Kopien (`scan-*`), und nur solche ohne GPS-Eintrag. Von Hand angehängte Fotos behalten ihre Kamera-EXIF samt GPS und bleiben auf dem Handy (Nachtrag 13.12. nach einer automatischen Sicherheitsprüfung). `data.db` ist eine Kopie der Datenbank. In ihr sind `Training.location` geleert und die Unterschriften entfernt: `Training.archerSignatureId` und `witnessSignatureId` auf NULL, die Tabelle `Signature` geleert. Die Profildaten liegen in den SharedPreferences und sind ohnehin nicht in der Sicherung.
- **Upload:** HTTP PUT der ZIP an `DONATION_URL + Dateiname` mit Basic-Auth `public:<DONATION_PASSWORD>`. Am 13.12. gegen die echte Ablage geprüft: PROPFIND mit Passwort 207, ohne 401, PUT 201.
- **Dateiname:** `mytargets-<Kennung>-<yyyyMMdd-HHmmss>.zip`. Die Kennung sind die ersten 8 Zeichen einer Zufalls-UUID, einmal pro Installation in den SharedPreferences erzeugt. Kein Name, kein Geräte-Identifier.
- **Link und Passwort:** `DONATION_URL` und `DONATION_PASSWORD` stehen in `gradle-local.properties` (in .gitignore) und kommen als `buildConfigField` in die App. Fehlen sie, ist das Feld leer. Das Passwort steckt damit in der APK. Wer die APK hat, kann es auslesen und hochladen. Der Nutzer nimmt das in Kauf, weil der Link widerrufbar ist.
- **Kamera-Metadaten:** `EndPhotoStore.store` übernimmt aus dem Original die EXIF-Felder `FocalLengthIn35mmFilm`, `FocalLength`, `Make`, `Model`, `DateTimeOriginal` und `OffsetTimeOriginal` in die Kopie. Die Orientierung wird `NORMAL`, weil die Pixel schon aufrecht liegen. Keine GPS-Felder. Das bleibt beim Entfernen der Spende bestehen.

## Entfernen später

Löschen: das Paket `features/settings/donation/`, den Preference-Eintrag in `preferences.xml`, die Texte `donation_*` und die beiden `buildConfigField`-Zeilen. Die Kamera-Metadaten in `EndPhotoStore` bleiben.

## Dem Bauenden überlassen

Aufbau der Klassen, Threading (Coroutine im Fragment-Scope), Wortlaut der Texte (Deutsch und Englisch), Zeitlimits von OkHttp und Tests. Erwartet sind: ein Unit-Test für den Dateinamen, für URL und Header und dafür, dass die Datenbankkopie gesäubert ist und das Original unverändert bleibt; ein Test, dass `EndPhotoStore` die Brennweite übernimmt und kein GPS. Den Upload gegen die echte Ablage prüft ein Handtest auf dem S25.
