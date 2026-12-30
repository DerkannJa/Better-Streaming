# Better Streaming

Android-App: eine Oberfläche für alle Streamingdienste, mit YouTube-Steuerung wie früher.
Fernseher einmal wählen, danach geht jedes Video dorthin. Auf dem Handy spielt nur etwas, wenn du es selbst als Gerät wählst.

Ziele: Fire TV, Chromecast und LG.

## Stand 0.3
- YouTube: Seite in der App und Teilen-Ziel, Warteschlange, Steuerung. Läuft über das inoffizielle Lounge-Protokoll.
- Multishare: dasselbe Video auf mehreren Geräten, einmaliger Abgleich der Stelle kurz nach dem Start. „Dieses Handy“ folgt dem Fernseher laufend (YouTube-Einbettung).
- Filme & Serien: eine Suche über Crunchyroll, Netflix, Disney+, Twitch und MagentaTV (inoffizielle JustWatch-Schnittstelle), dazu Neues, Beliebtes und „Was schauen wir?“ nur aus den eigenen Diensten. Öffnet am Fire TV per ADB, am LG über webOS. Ein Chromecast nimmt diese Dienste nur von ihrer eigenen App an: Dann geht die App am Handy auf, verbunden wird dort über das Cast-Symbol; eine Folge startet am Handy nur nach ausdrücklichem Tipp. Fehlt ein Titel, stehen dort die anderen Anbieter mit Preisen, der günstigste zuerst. Ein Tipp auf den gelben IMDb-Wert öffnet die Seite des Titels im Web-Tab.
- Weiterschauen: angefangene Folgen von Crunchyroll und Netflix, ein Tipp startet sie am Fernseher. Quelle sind die Verlaufsseiten der Dienste (keine offizielle Schnittstelle), gelesen in unsichtbaren WebViews mit eigener Anmeldung. Verweigert Netflix die Abfrage (403), zählt die angezeigte Liste; Folge und Stelle kommen dann vom Titel selbst. Gespeichert werden nur die Listen. Am echten Konto und am Fernseher noch ungeprüft.
- Für später: gemerkte Titel werden alle zwölf Stunden und beim Öffnen der Seite geprüft. Meldung, wenn ein Titel bei einem eigenen Dienst auftaucht, dort in höchstens 14 Tagen endet, eine neue Folge hat oder den Wunschpreis erreicht. Folgen- und Enddaten kommen von JustWatch und fehlen dort teils oder kommen spät. Die Android-Sicherung enthält nur diese Liste.
- Web: beliebige Webseiten in der App (auch per „Teilen“ aus TikTok, X usw.). Gefundene Videos (MP4, WebM, HLS) gehen an Chromecast (Standard-Player), Fire TV (über VLC, per ADB) und LG (webOS-Mediaplayer). Das Handy holt das Video und reicht es im WLAN weiter, muss also an und im WLAN bleiben. Kein Umgehen von Kopierschutz.
- MyAnimeList: offizielle Schnittstelle, Anmeldung auf deren Seite in der App mit eigener Client ID (aus Opera heraus endete sie nach „Allow“ mit 400). „Schaue ich“ ansehen, Folge eintragen, Anime hinzufügen. 
- Alle Abschnitte unter „Filme & Serien“ sind zugeklappt und merken sich, was offen war; Meldungen klappen den passenden auf.
- Crunchyroll-Abgleich: trägt gesehene Folgen alle drei Stunden und beim Öffnen von selbst bei MyAnimeList ein, egal auf welchem Gerät sie liefen. Quelle ist der Verlauf auf crunchyroll.com (keine offizielle Schnittstelle), gelesen in einer unsichtbaren WebView mit eigener Anmeldung; der Zugangsschlüssel bleibt in der Seite. Liest beim ersten Mal den ganzen Verlauf, danach in 20er-Schritten bis zum letzten Abgleich. Lehnt MyAnimeList eine Serie ab, läuft der Rest weiter und sie steht mit Grund, Folge und Zeitraum unter „Übersprungen“; bei Bremsen setzt er nach 15 Minuten fort. Trägt Beginn und Ende aus dem Verlauf ein, auch über Geschätztes hinweg; es zählt der früheste belegte Tag aller übernommenen Accounts. Abgeschlossenes lässt sich in der App bewerten. Zählt nur hoch, verteilt durchgezählte Staffeln auf die Teile bei MyAnimeList (z. B. 86 Folge 12 = Teil 2 Folge 1), fasst Sprachfassungen zusammen, fragt bei unklaren Staffeln und zeigt beim ersten Mal eine Vorschau. Ein weiterer Account lässt sich einmalig übernehmen (eigenes WebView-Profil, danach geleert). Filme werden nicht abgeglichen. Bisher nur mit nachgebauter Seite geprüft.
- Webvideos sind bisher nur mit nachgebauten Gegenstellen geprüft.
- Geräteauswahl: zeigt nur, was an ist, der Rest steht eingeklappt darunter. Chromecast: laut eigener Meldung (HDMI-CEC). Fire TV: per ADB, falls schon freigegeben, sonst zählt Erreichbarkeit. Andere Fernseher: Erreichbarkeit. Am Gerät noch ungeprüft.
- „Dieses Handy“ als Gerät: YouTube läuft auf der YouTube-Seite in der App (mit dem dort angemeldeten Konto), lässt sich nach unten ziehen und spielt dann als Fenster über allen Tabs weiter; wählt man währenddessen einen Fernseher, läuft es dort an derselben Stelle weiter. Sponsoren werden wie am Fernseher übersprungen. Webvideos in einem eigenen Player, andere Dienste öffnen ihre App. Gilt nie über einen Neustart hinaus. Am Gerät noch ungeprüft.
- Standardgeräte (Stern in der Auswahl): Was einmal gewählt wurde, bekommt den Stern von selbst. Beim Öffnen wählt sich das einzige eingeschaltete Standardgerät selbst; bei keinem oder mehreren fragt die App beim ersten Abspielen. Eine Wahl von Hand gilt, bis die App 15 Minuten weg war; läuft schon etwas, wechselt nichts. Am Gerät noch ungeprüft. Fremde Geräte lassen sich über den Stift ausblenden.
- Werbeblocker im Web-Tab: Adresslisten von HaGeZi (Pop-Up Ads, Light), täglich geladen; dazu gesperrte Werbefenster und Weiterleitungen, solange kein sichtbarer Link angetippt wurde. Je Seite über den Schild abschaltbar.
- YouTube-Links aus anderen Apps öffnen sich hier, nach einmaliger Freigabe in Android (Anleitung in der Geräteauswahl).
- Crunchyroll am Handy: probiert die Links, die die installierte App laut Android annimmt (`crunchyroll://episode/…`, `crunchyroll://watch/…`, Webadresse). Nie mit CLEAR_TASK, sonst beginnt sie von vorn; jeder Link trägt einen einmaligen Zusatz, sonst holt Android sie nur nach vorn. Die App nimmt den Link nur bei offenem Profil an (von Luka bestätigt, 30.12.2026). Deshalb tippt die Bedienungshilfe `ProfileHelper` (nur Paket Crunchyroll, nur nach einem Start aus dieser App) das Profil an und schickt den Link danach noch einmal. Ohne sie bietet eine Meldung „Noch einmal“ und „Anderer Weg“ an, höchstens einmal je halbe Stunde ohne Start. Die Profilauswahl fragt „Wer möchte Crunchyroll nutzen?“, darunter Bild und Name je Profil. Ein Link mit Profilangabe ist nicht bekannt. Von Luka am Handy bestätigt (30.12.2026): Profil wird gewählt, die Folge startet. Nur der Hauptschalter der Bedienungshilfe zählt, „Verknüpfung“ ist bloß das schwebende Symbol.
- Web-Tab: Ladebalken ab dem Antippen, Abbruch nach 30 Sekunden mit „Noch einmal laden“, eigene Seiten in der Schnellauswahl.
- Teilen: Links aus YouTube und den fünf Diensten.
- Steuerung bei YouTube: Sperrbildschirm mit Lautstärke, Warteschlange (nur was über die App vorgemerkt wurde), Tempo, Untertitel, Einschlaftimer, Sponsorblöcke (SponsorBlock, gefragt wird nur mit dem Anfang der Prüfsumme).
- Ist am Fire TV der Launcher Projectivy installiert, meldet die App neue Versionen und installiert sie auf Knopfdruck (GitHub-Releases von `spocky/miproja1`).
- Zeitstrahl zum Ziehen: bei Webvideos am Chromecast und Fire TV, sonst überall dort, wo die App am Fire TV Länge und Springen anbietet (Helfer fragt Androids Mediensitzungen ab).
- Fernbedienung für den Fire TV per ADB, Widget und zwei Schnellkacheln. Tasten drückt ein kleiner Helfer (`app/src/tv`), der auf dem Fire TV läuft, solange die Verbindung steht; startet er nicht, geht es langsamer über `input`.
- Läuft am Fire TV Netflix, Crunchyroll, Disney+, Twitch oder MagentaTV, erscheinen eine Leiste und eine Steuerung auf dem Sperrbildschirm. Titel und Stelle nur, wenn die App sie an Android meldet. Spulen und Pfeile lassen sich gedrückt halten; bei Crunchyroll tippt der Helfer dann schnell, weil es nur 10-Sekunden-Sprünge kennt.
- Weiterschauen bei Crunchyroll: Hast du in der Staffel schon spätere Folgen gesehen als die vorgeschlagene, geht es nach der weitesten weiter.
- Am Gerät noch ungeprüft: LG-Start, Fire-TV-Fernbedienung, Sperrbildschirm, Widget, Kacheln, Tempo, Untertitel, Warteschlange ändern, Sponsorblöcke.
- Konto am Chromecast: Ein Chromecast hat kein eigenes YouTube-Konto. Für ihn schickt die App die Anmeldung aus ihrer YouTube-Seite mit, nur an www.youtube.com, damit Premium gilt. Fire TV und Smart-TVs nutzen das dort angemeldete Konto. Bestätigt YouTube das Konto nicht, startet dort nichts; einen Rückfall ohne Konto gibt es bewusst nicht.
- Praxistest bestanden: Fire TV Stick (nach einmaliger Kopplung per TV-Code), Chromecast, Multishare. Mehrere Videos am Chromecast mit Premium-Konto liefen ohne Werbung. Fire TV per ADB (29.12.2026): alle Dienste öffnen; Netflix startet aus „Weiterschauen“ die richtige Folge, Titel aus der Suche öffnen bei Netflix und Disney+. Crunchyroll startet Folgen aus „Weiterschauen“. Offen: Rückfrage beim Update; ob Crunchyroll bei pausierter Folge jetzt immer wechselt; ob Serien aus der Suche an der eigenen Stelle weitergehen.
- Selbst-Update: Jeder Push auf `main` mit Codeänderung wird geprüft, signiert und als Release veröffentlicht. Die App sucht beim Öffnen, beim Runterziehen, alle sechs Stunden und beim Verlassen. Sie fragt, ob sie sofort aktualisieren soll; sonst installiert sie, sobald sie nicht mehr offen ist. Von Hand: Cast-Symbol, „Nach Updates suchen“. Verlangt Android eine Bestätigung, kommt eine Meldung.

## Als Nächstes: andere Dienste an die Geräte schicken
Reihenfolge: Crunchyroll, Netflix, danach Disney+, Twitch, MagentaTV.
1. Fire TV, Crunchyroll: Die TV-App kennt keine Webadressen, nur `crunchyroll://episode/ID` und `crunchyroll://series/ID`; nach der Profilwahl schickt die App den Link noch einmal.
2. Fire TV: prüfen, ob die TV-App Folge, Position und Pause meldet (`dumpsys media_session`). Davon hängen Steuerung und Multishare ab.
3. Auswahl am Handy: Webseite des Dienstes in der App mit eigener Anmeldung und „Weiterschauen“; ein Tipp auf die Folge schickt sie ans Gerät.
4. Chromecast: je Dienst klären, ob sich eine Folge von außen starten lässt. Jeder Dienst hat dort einen eigenen Empfänger mit eigener Anmeldung; der YouTube-Weg ist nicht übertragbar.
5. LG webOS: einmal am Fernseher koppeln und je Dienst prüfen, ob der Titel oder nur die App startet.
6. Multishare: mehrere Fernseher, danach das Handy über die Original-App. Grenze ist die Zahl gleichzeitiger Streams im Tarif.

## Signatur
Das Secret `SIGNING_KEY` enthält `<Passwort>:<Base64 des PKCS12-Schlüssels>`. Ohne Secret wird nichts veröffentlicht. Geht der Schlüssel verloren, muss die App einmal neu installiert werden.

## Befehle
- Alles prüfen: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- Ohne App am TV testen: `./gradlew :core:run --args="<TV-Code> <Link> <Link>"`
  (TV-Code: YouTube am Fernseher > Einstellungen > Mit TV-Code verknüpfen)
