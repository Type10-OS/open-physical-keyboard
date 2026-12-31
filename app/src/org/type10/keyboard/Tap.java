// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.view.KeyEvent;

import java.util.Set;

/** Finds the key that was pressed and let go, with no other key in between. */
final class Tap {
    /** The others move the focus, leave the page or never reach an app. */
    private static final Set<String> KEYS = Set.of("shift_left", "shift_right", "alt", "sym", "fn");

    private final Keys mKeys;
    private int mDown = -1;

    Tap(Keys keys) {
        mKeys = keys;
    }

    /** The name of the key, or null. A key that has another function already keeps to it. */
    String key(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                mDown = event.getScanCode();
            }
            return null;
        }
        boolean tap = event.getAction() == KeyEvent.ACTION_UP && event.getScanCode() == mDown
                && !event.isCanceled();
        mDown = -1;
        String key = tap ? mKeys.phone().nameOf(event.getKeyCode(), event.getScanCode()) : null;
        if (key == null) {
            return null;
        }
        if (Phone.isLetter(key)) {
            return event.hasNoModifiers() ? key : null;
        }
        return KEYS.contains(key) && !isChanged(mKeys, key) ? key : null;
    }

    /** Whether a key other than a letter has a function of its own or is another key. */
    static boolean isChanged(Keys keys, String key) {
        String own = keys.defaultOf(key);
        if (own != null && !own.equals(keys.worksAs(key))) {
            return true;
        }
        for (Press press : Press.values()) {
            if (keys.action(key, press) != null) {
                return true;
            }
        }
        return false;
    }
}
