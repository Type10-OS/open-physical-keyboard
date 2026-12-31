// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The keys of this phone, see res/values/config.xml, and what can be set for each. */
final class Phone {
    /** All names that the file can have, besides A to Z. */
    static final Set<String> NAMES = Set.of("shift_left", "shift_right", "alt", "sym", "fn",
            "home", "back", "recents", "space", "side", "side2");

    /** What a key can work as, in the order of the page. Each key also keeps its own function. */
    private static final List<String> WORKS_AS = List.of("shift", "ctrl", "alt", "sym", "tab",
            "esc", "home", "back", "recents", "action", "play_pause", "shortcut", "ptt", "none");

    private final Map<String, Integer> mScanCodes = new LinkedHashMap<>();
    private final Set<String> mSideKeys;

    /**
     * @param keys scan code and name, such as {@code 249=side}
     * @param sideKeys names of the keys that are not on the keyboard
     */
    Phone(String[] keys, String[] sideKeys) {
        for (String key : keys) {
            String[] parts = key.split("=", 2);
            if (parts.length != 2 || !NAMES.contains(parts[1])) {
                throw new IllegalArgumentException("opk_keys: " + key);
            }
            mScanCodes.put(parts[1], Integer.valueOf(parts[0]));
        }
        mSideKeys = Set.of(sideKeys);
    }

    static boolean isLetter(String key) {
        return key.length() == 1 && key.charAt(0) >= 'A' && key.charAt(0) <= 'Z';
    }

    /** All keys but the letters, in the order of the phone. */
    List<String> keys() {
        return Collections.unmodifiableList(new ArrayList<>(mScanCodes.keySet()));
    }

    boolean has(String key) {
        return isLetter(key) || mScanCodes.containsKey(key);
    }

    /** Whether the key is not on the keyboard, so that it can work with the display off. */
    boolean isSide(String key) {
        return mSideKeys.contains(key);
    }

    int scanCode(String key) {
        return mScanCodes.get(key);
    }

    /** The key with a scan code, or null. */
    String withScanCode(int scanCode) {
        for (Map.Entry<String, Integer> key : mScanCodes.entrySet()) {
            if (key.getValue() == scanCode) {
                return key.getKey();
            }
        }
        return null;
    }

    /** The key of a {@link android.view.KeyEvent}, or null. Letters go by what is printed. */
    String nameOf(int keyCode, int scanCode) {
        // KEYCODE_A to KEYCODE_Z
        return keyCode >= 29 && keyCode <= 54
                ? String.valueOf((char) ('A' + keyCode - 29))
                : withScanCode(scanCode);
    }

    /** The presses that can have an action. */
    static List<Press> presses(String key) {
        if (isLetter(key)) {
            return List.of(Press.SHORT, Press.LONG);
        }
        return switch (key) {
            // The press stays: a way out of apps must remain.
            case "home", "back" -> List.of(Press.LONG, Press.DOUBLE);
            case "space" -> List.of(Press.PRESS, Press.DOUBLE);
            default -> List.of(Press.PRESS, Press.LONG, Press.DOUBLE);
        };
    }

    /** What a key is if nothing is changed. Null for keys that cannot work as another. */
    String defaultOf(String key) {
        if (isLetter(key) || key.equals("space")) {
            return null;
        }
        return key.startsWith("shift_") ? "shift" : key;
    }

    /** What a key can work as, its own function first. */
    List<String> choices(String key) {
        String own = defaultOf(key);
        if (own == null) {
            return List.of();
        }
        List<String> choices = new ArrayList<>();
        choices.add(own);
        // Android combines keys of one input device only, and replaces only keys of a keyboard.
        for (String as : isSide(key) ? List.of("shortcut", "ptt") : WORKS_AS) {
            if (!as.equals(own)) {
                choices.add(as);
            }
        }
        return choices;
    }
}
