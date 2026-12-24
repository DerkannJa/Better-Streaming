# Better Streaming

Android-App: eine Oberfläche für alle Streamingdienste, mit YouTube-Steuerung wie früher.
Fernseher einmal wählen, danach geht jedes Video dorthin. Auf dem Handy spielt nie etwas ersatzweise ab.

Ziele: Fire TV und Chromecast.

## Stand 0.3
- YouTube: Seite in der App und Teilen-Ziel, Warteschlange, Steuerung. Läuft über das inoffizielle Lounge-Protokoll.
- Multishare: dasselbe Video auf mehreren Geräten, einmaliger Abgleich der Stelle kurz nach dem Start. „Dieses Handy“ folgt dem Fernseher laufend (YouTube-Einbettung).
- Filme & Serien: eine Suche über Crunchyroll, Netflix, Disney+, Twitch und MagentaTV (inoffizielle JustWatch-Schnittstelle). Öffnet am Fire TV per ADB; am Handy nur nach ausdrücklichem Tipp.
- Konto am Chromecast: Ein Chromecast hat kein eigenes YouTube-Konto. Für ihn schickt die App die Anmeldung aus ihrer YouTube-Seite mit, nur an www.youtube.com, damit Premium gilt. Fire TV und Smart-TVs nutzen das dort angemeldete Konto. Bestätigt YouTube das Konto nicht, startet dort nichts; einen Rückfall ohne Konto gibt es bewusst nicht.
- Praxistest bestanden: Fire TV Stick (nach einmaliger Kopplung per TV-Code), Chromecast, Multishare. Offen: Premium am Chromecast, Filme & Serien per ADB.
- Selbst-Update: Jeder Push auf `main` mit Codeänderung wird geprüft, signiert und als Release veröffentlicht. Die App sucht beim Öffnen, beim Runterziehen, alle sechs Stunden und beim Verlassen. Sie fragt, ob sie sofort aktualisieren soll; sonst installiert sie, sobald sie nicht mehr offen ist. Von Hand: Cast-Symbol, „Nach Updates suchen“. Verlangt Android eine Bestätigung, kommt eine Meldung.

## Signatur
Das Secret `SIGNING_KEY` enthält `<Passwort>:<Base64 des PKCS12-Schlüssels>`. Ohne Secret wird nichts veröffentlicht. Geht der Schlüssel verloren, muss die App einmal neu installiert werden.

## Befehle
- Alles prüfen: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- Ohne App am TV testen: `./gradlew :core:run --args="<TV-Code> <Link> <Link>"`
  (TV-Code: YouTube am Fernseher > Einstellungen > Mit TV-Code verknüpfen)
