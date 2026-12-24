# Better Streaming

Android-App: eine Oberfläche für alle Streamingdienste, mit YouTube-Steuerung wie früher.
Fernseher einmal wählen, danach geht jedes Video dorthin. Auf dem Handy spielt nie etwas ersatzweise ab.

Ziele: Fire TV und Chromecast.

## Stand 0.2-test
- YouTube: Seite in der App und Teilen-Ziel, Warteschlange, Steuerung. Läuft über das inoffizielle Lounge-Protokoll.
- Multishare: dasselbe Video auf mehreren Geräten, einmaliger Abgleich der Stelle kurz nach dem Start.
- Filme & Serien: eine Suche über Crunchyroll, Netflix, Disney+, Twitch und MagentaTV (inoffizielle JustWatch-Schnittstelle). Öffnet am Fire TV per ADB; am Handy nur nach ausdrücklichem Tipp.
- Noch nicht geprüft: echte Fernseher, Google-Anmeldung in der WebView, ADB am Fire TV.
- Offen: fester Signaturschlüssel, Selbst-Update.

## Befehle
- Alles prüfen: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- Ohne App am TV testen: `./gradlew :core:run --args="<TV-Code> <Link> <Link>"`
  (TV-Code: YouTube am Fernseher > Einstellungen > Mit TV-Code verknüpfen)
