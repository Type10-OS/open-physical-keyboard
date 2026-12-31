// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.hardware.input.InputManager;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** The places of the keys, from the overlay of the phone. */
record Rows(List<List<Key>> rows, List<String> above) {
    /** The name is null for Enter and Backspace, which cannot be changed. */
    record Key(int scanCode, String name, float width) {}

    /** Linux key codes from KEY_Q, KEY_A and KEY_Z on, and Android's names of these places. */
    private static final int[] FIRST = {16, 30, 44};
    private static final String[] LETTERS = {"QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"};

    static Rows of(Context context, Phone phone) {
        InputManager input = context.getSystemService(InputManager.class);
        int keyboard = keyboard(input);
        List<List<Key>> rows = new ArrayList<>();
        List<String> above = new ArrayList<>(phone.keys());
        try {
            for (String item : context.getResources().getStringArray(R.array.opk_rows)) {
                List<Key> row = new ArrayList<>();
                for (String place : item.trim().split("\\s+")) {
                    String[] parts = place.split("\\*");
                    int scanCode = Integer.parseInt(parts[0]);
                    String name = phone.nameOf(letter(input, keyboard, scanCode), scanCode);
                    row.add(new Key(scanCode, name,
                            parts.length > 1 ? Float.parseFloat(parts[1]) : 1));
                    above.remove(name);
                }
                rows.add(row);
            }
        } catch (NumberFormatException e) {
            Log.e(KeyboardSettings.TAG, "Unusable opk_rows", e);
            return new Rows(List.of(), List.of());
        }
        return new Rows(rows, above);
    }

    private static int keyboard(InputManager input) {
        for (int id : input.getInputDeviceIds()) {
            InputDevice device = input.getInputDevice(id);
            if (device != null && !device.isExternal() && !device.isVirtual()
                    && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
                return id;
            }
        }
        return -1;
    }

    /** The key code of a letter in the active layout, which can swap letters. */
    private static int letter(InputManager input, int keyboard, int scanCode) {
        for (int row = 0; row < FIRST.length; row++) {
            int column = scanCode - FIRST[row];
            if (column >= 0 && column < LETTERS[row].length()) {
                int place = KeyEvent.KEYCODE_A + LETTERS[row].charAt(column) - 'A';
                int code = keyboard < 0 ? place
                        : input.getKeyCodeForKeyLocation(keyboard, place);
                return code == KeyEvent.KEYCODE_UNKNOWN ? place : code;
            }
        }
        return KeyEvent.KEYCODE_UNKNOWN;
    }
}
