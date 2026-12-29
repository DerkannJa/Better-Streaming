package betterstreaming.tv;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Läuft auf dem Fire TV, solange die Verbindung steht, und drückt Tasten ohne Wartezeit. Der Befehl „input“ startet
 * dafür jedes Mal ein eigenes Programm. Je Zeile eine Tastennummer, davor „+“ für gedrückt halten, „*“ für schnell
 * hintereinander tippen und „-“ für loslassen. Antwort 1 oder 0; Ende der Eingabe beendet es.
 */
public final class Keys {
    private static final long LONGEST = 40_000; // falls das Loslassen nie ankommt
    private static Thread held;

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
                release();
                char first = line.isEmpty() ? ' ' : line.charAt(0);
                boolean plain = Character.isDigit(first);
                int code = Integer.parseInt(plain ? line : line.substring(1));
                if (plain) ok = tap(manager, inject, code);
                else {
                    ok = true;
                    if (first != '-') { held = new Thread(() -> hold(manager, inject, code, first == '*')); held.start(); }
                }
            } catch (Exception e) { System.err.println(e); }
            System.out.println(ok ? "1" : "0");
        }
        release();
        System.exit(0);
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
