package betterstreaming.tv;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Läuft auf dem Fire TV, solange die Verbindung steht, und drückt Tasten ohne Wartezeit. Der Befehl „input“ startet
 * dafür jedes Mal ein eigenes Programm. Je Zeile eine Tastennummer, davor „+“ für gedrückt halten, „*“ für schnell
 * hintereinander tippen und „-“ für loslassen. „?“ nennt je Player App, Zustand, Stelle, Länge (ms) und was er kann,
 * „=App:ms“ springt. „>App,App“ spielt weiter und „|App,App“ hält an, Teile des Namens genügen: 2 = war schon so,
 * 1 = geschickt, 0 = kein passender Player. „)App,App“ nächstes und „(App,App“ voriges Video, „~ms:App,App“ springt. Sonst Antwort 1 oder 0; Ende der Eingabe beendet es.
 */
public final class Keys {
    private static final long LONGEST = 40_000; // falls das Loslassen nie ankommt
    private static Thread held;
    private static MediaSessionManager sessions;

    public static void main(String[] args) throws Exception {
        Class<?> type;
        try { type = Class.forName("android.hardware.input.InputManagerGlobal"); } // ab Android 14
        catch (ClassNotFoundException e) { type = Class.forName("android.hardware.input.InputManager"); }
        Object manager = type.getMethod("getInstance").invoke(null);
        Method inject = type.getMethod("injectInputEvent", InputEvent.class, int.class);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("bereit");
        for (String line; (line = in.readLine()) != null; ) {
            boolean ok = false;
            try {
                line = line.trim();
                if (line.equals("?")) { System.out.println(playing()); continue; }
                if (line.startsWith("=")) { System.out.println(seek(line.substring(1)) ? "1" : "0"); continue; }
                if (line.startsWith(">") || line.startsWith("|")) { System.out.println(set(line.substring(1).split(","), line.startsWith(">"))); continue; }
                if (line.startsWith(")") || line.startsWith("(") || line.startsWith("~")) { System.out.println(move(line.charAt(0), line.substring(1)) ? "1" : "0"); continue; }
                release();
                char first = line.isEmpty() ? ' ' : line.charAt(0);
                boolean plain = Character.isDigit(first);
                int code = Integer.parseInt(plain ? line : line.substring(1));
                if (plain) ok = tap(manager, inject, code);
                else {
                    ok = true;
                    if (first != '-') { held = new Thread(() -> hold(manager, inject, code, first == '*')); held.start(); }
                }
            } catch (Throwable e) { System.err.println(e); }
            System.out.println(ok ? "1" : "0");
        }
        release();
        System.exit(0);
    }

    private static List<MediaController> players() throws Exception {
        if (sessions == null) {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            Class<?> type = Class.forName("android.app.ActivityThread");
            Context context = (Context) type.getMethod("getSystemContext").invoke(type.getMethod("systemMain").invoke(null));
            sessions = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
        }
        return sessions.getActiveSessions(null);
    }

    private static String playing() throws Exception {
        StringBuilder all = new StringBuilder(":");
        for (MediaController c : players()) {
            PlaybackState s = c.getPlaybackState();
            if (s == null) continue;
            long at = s.getPosition();
            if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0) at += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
            MediaMetadata m = c.getMetadata();
            long length = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            all.append(c.getPackageName()).append(',').append(s.getState()).append(',').append(at).append(',').append(length).append(',').append(s.getActions()).append(';');
        }
        return all.toString();
    }

    private static boolean seek(String wish) throws Exception {
        int split = wish.indexOf(':');
        for (MediaController c : players()) {
            PlaybackState s = c.getPlaybackState();
            if (!c.getPackageName().equals(wish.substring(0, split)) || s == null || (s.getActions() & PlaybackState.ACTION_SEEK_TO) == 0) continue;
            c.getTransportControls().seekTo(Long.parseLong(wish.substring(split + 1)));
            return true;
        }
        return false;
    }

    /** Anders als die Wiedergabetaste schaltet das nicht um: Doppelt geschickt schadet es nicht. */
    private static int set(String[] apps, boolean play) throws Exception {
        for (MediaController c : players()) {
            PlaybackState s = c.getPlaybackState();
            boolean mine = false;
            for (String app : apps) mine |= c.getPackageName().contains(app);
            if (!mine || s == null) continue;
            int now = s.getState();
            if (play ? now == PlaybackState.STATE_PLAYING || now == PlaybackState.STATE_BUFFERING : now == PlaybackState.STATE_PAUSED) return 2;
            if ((s.getActions() & ((play ? PlaybackState.ACTION_PLAY : PlaybackState.ACTION_PAUSE) | PlaybackState.ACTION_PLAY_PAUSE)) == 0) continue;
            if (play) c.getTransportControls().play(); else c.getTransportControls().pause();
            return 1;
        }
        return 0;
    }

    /** Nur wenn der Player es selbst anbietet; sonst geht der Befehl den Umweg über das Internet. */
    private static boolean move(char how, String wish) throws Exception {
        int split = how == '~' ? wish.indexOf(':') : -1;
        long need = how == '~' ? PlaybackState.ACTION_SEEK_TO : how == ')' ? PlaybackState.ACTION_SKIP_TO_NEXT : PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        for (MediaController c : players()) {
            PlaybackState s = c.getPlaybackState();
            boolean mine = false;
            for (String app : wish.substring(split + 1).split(",")) mine |= c.getPackageName().contains(app);
            if (!mine || s == null || (s.getActions() & need) == 0) continue;
            if (how == '~') c.getTransportControls().seekTo(Long.parseLong(wish.substring(0, split)));
            else if (how == ')') c.getTransportControls().skipToNext();
            else c.getTransportControls().skipToPrevious();
            return true;
        }
        return false;
    }

    private static void release() throws InterruptedException {
        if (held != null) { held.interrupt(); held.join(); held = null; }
    }

    private static void hold(Object manager, Method inject, int code, boolean taps) {
        long start = SystemClock.uptimeMillis();
        try {
            try {
                for (int n = 0; SystemClock.uptimeMillis() - start < LONGEST; n++) {
                    if (taps) { tap(manager, inject, code); Thread.sleep(n < 10 ? 160 : 90); }
                    else { press(manager, inject, KeyEvent.ACTION_DOWN, code, start, n); Thread.sleep(n == 0 ? 400 : 50); }
                }
            } catch (InterruptedException e) { /* losgelassen */ }
            if (!taps) press(manager, inject, KeyEvent.ACTION_UP, code, start, 0);
        } catch (Exception e) { System.err.println(e); }
    }

    private static boolean tap(Object manager, Method inject, int code) throws Exception {
        long now = SystemClock.uptimeMillis();
        return press(manager, inject, KeyEvent.ACTION_DOWN, code, now, 0) & press(manager, inject, KeyEvent.ACTION_UP, code, now, 0);
    }

    private static boolean press(Object manager, Method inject, int action, int code, long down, int repeat) throws Exception {
        KeyEvent event = new KeyEvent(down, SystemClock.uptimeMillis(), action, code, repeat, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, repeat == 1 ? KeyEvent.FLAG_LONG_PRESS : 0, InputDevice.SOURCE_KEYBOARD);
        return (Boolean) inject.invoke(manager, event, 0);
    }
}
