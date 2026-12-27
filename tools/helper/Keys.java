/* Follows the key helper of Tellyscope (GPL-3.0), https://github.com/man15h/tellyscope. */
package com.zsk.zcleaner.helper;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Sends the remote's keys. It runs on the TV for as long as the remote is open, because "input keyevent" starts a whole
 * new program for each key, which takes over a second on a slow TV. It deletes its own file, prints "ready", and then
 * reads one line at a time: a key code, or "t" and a text. It answers 1 when the TV took it, else 0.
 */
public final class Keys {
    private static final int WAIT_FOR_FINISH = 2;
    private static Object manager;
    private static Method inject;

    public static void main(String[] args) throws Exception {
        new File(args[0]).delete();
        try { // Android 14 and later
            Class<?> global = Class.forName("android.hardware.input.InputManagerGlobal");
            manager = global.getDeclaredMethod("getInstance").invoke(null);
            inject = global.getMethod("injectInputEvent", InputEvent.class, int.class);
        } catch (ClassNotFoundException e) {
            Class<?> old = Class.forName("android.hardware.input.InputManager");
            manager = old.getDeclaredMethod("getInstance").invoke(null);
            inject = old.getMethod("injectInputEvent", InputEvent.class, int.class);
        }
        KeyCharacterMap map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        say("ready");
        for (String line; (line = in.readLine()) != null; ) {
            boolean ok;
            try {
                if (line.startsWith("t")) {
                    KeyEvent[] all = map.getEvents(line.substring(1).toCharArray());
                    ok = all != null;
                    if (ok) for (KeyEvent e : all) ok &= send(KeyEvent.changeTimeRepeat(e, SystemClock.uptimeMillis(), 0));
                } else {
                    int code = Integer.parseInt(line.trim());
                    long now = SystemClock.uptimeMillis();
                    ok = send(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
                        & send(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
                }
            } catch (Exception e) {
                ok = false;
            }
            say(ok ? "1" : "0");
        }
    }

    private static boolean send(KeyEvent e) throws Exception {
        return (Boolean) inject.invoke(manager, e, WAIT_FOR_FINISH);
    }

    private static void say(String s) {
        System.out.print(s + "\n");
        System.out.flush();
    }
}
