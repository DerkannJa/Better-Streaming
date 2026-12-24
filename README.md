# Glotze

Android-App: eine Oberfläche für alle Streamingdienste, mit YouTube-Steuerung wie früher.
Fernseher einmal wählen, danach geht jedes Video dorthin. Auf dem Handy spielt nie etwas ersatzweise ab.

Ziele: Fire TV und Chromecast.

## Stand 0.1-test
- `core`: YouTube-Fernsteuerung (Lounge-Protokoll, inoffiziell), Gerätesuche per DIAL, Chromecast-Start. Tests gegen nachgebaute Gegenstellen; Verbindungsaufbau und Befehle auch gegen den echten YouTube-Server geprüft.
- `app`: YouTube-Seite mit abgefangenen Videos, Teilen-Ziel, Gerätewahl, Warteschlange, Steuerung.
- Noch nicht geprüft: echter Fire TV / Chromecast, Google-Anmeldung in der WebView.
- Offen: Dienste-Suche und Starten der anderen Apps am Fernseher, Selbst-Update, fester Signaturschlüssel.

## Befehle
- Alles prüfen: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- Ohne App am TV testen: `./gradlew :core:run --args="<TV-Code> <Link> <Link>"`
  (TV-Code: YouTube am Fernseher > Einstellungen > Mit TV-Code verknüpfen)
