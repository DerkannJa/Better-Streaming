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
 * dafür jedes Mal ein eigenes Programm. Je Zeile eine Tastennummer, als Antwort 1 oder 0; Ende der Eingabe beendet es.
 */
public final class Keys {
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
                int code = Integer.parseInt(line.trim());
                ok = press(manager, inject, KeyEvent.ACTION_DOWN, code) & press(manager, inject, KeyEvent.ACTION_UP, code);
            } catch (Exception e) { System.err.println(e); }
            System.out.println(ok ? "1" : "0");
        }
        System.exit(0);
    }

    private static boolean press(Object manager, Method inject, int action, int code) throws Exception {
        long now = SystemClock.uptimeMillis();
        KeyEvent event = new KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        return (Boolean) inject.invoke(manager, event, 0);
    }
}
