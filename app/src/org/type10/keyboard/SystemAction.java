// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import java.util.Locale;

/**
 * The actions that open neither an app nor a contact, in the order of the page, and when they may
 * run.
 */
enum SystemAction {
    TORCH(true, true),
    LOCK(true, false),
    SCREENSHOT(true, false),
    RECORD(false, false),
    NOTIFICATIONS(true, false),
    SILENT(true, true),
    VIBRATE(true, true),
    PLAY_PAUSE(true, true),
    NEXT(true, true),
    ANSWER(true, false),
    CALL(true, false),
    PHOTO(true, false),
    CALL_OR_PHOTO(true, false),
    EMERGENCY(true, false),
    HOME(true, false),
    BACK(true, false),
    RECENTS(true, false);

    /** Its name in the file and in {@link Action.Do}. */
    final String id = name().toLowerCase(Locale.ROOT);

    final boolean whenLocked;

    /** With the display off. Only side keys can do that: other keys get pressed in a pocket. */
    final boolean whenDark;

    SystemAction(boolean whenLocked, boolean whenDark) {
        this.whenLocked = whenLocked;
        this.whenDark = whenDark;
    }

    static SystemAction of(String id) {
        for (SystemAction action : values()) {
            if (action.id.equals(id)) {
                return action;
            }
        }
        return null;
    }
}
