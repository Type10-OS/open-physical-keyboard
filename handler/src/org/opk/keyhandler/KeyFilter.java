// SPDX-License-Identifier: MIT

package org.opk.keyhandler;

import static org.opk.keyhandler.KeyTable.DARK_SHIFT;
import static org.opk.keyhandler.KeyTable.DOUBLE;
import static org.opk.keyhandler.KeyTable.GIVE_BACK;
import static org.opk.keyhandler.KeyTable.LONG;
import static org.opk.keyhandler.KeyTable.NOT_IN_TEXT;
import static org.opk.keyhandler.KeyTable.PRESS;
import static org.opk.keyhandler.KeyTable.SHORTCUT;
import static org.opk.keyhandler.KeyTable.TALK;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Decides which keys Android and the apps do not get, and reports those. Runs on the threads that
 * carry every key of the phone, so for most keys it only looks up numbers. For a key that has a
 * function it also asks for the state of the phone, and sends one message. It never waits.
 *
 * <p>Android asks twice about a key that it was not denied: on the thread that reads keys and on
 * the one that dispatches them, which can be several keys behind. The decision is made once, when
 * the key goes down, and kept with that time. Only the first of the two threads changes anything.
 */
final class KeyFilter {
    /** Set in the flags of a letter that was pressed with the shortcut key. */
    static final int LETTER = 1 << 7;

    /** Something else goes down. */
    static final int OTHER = 0;
    static final int DOWN = 1;
    static final int UP = 2;
    /** Android ends the press itself, for example because the keyboard is switched off. */
    static final int CANCEL = 3;

    /** If its release gets lost, the shortcut key must not block typing for long. */
    static final long SHORTCUT_MILLIS = 10_000;

    /** Linux has no more key codes. */
    private static final int SCAN_CODES = 0x300;
    private static final int KEYCODE_A = 29;
    private static final int KEYCODE_Z = 54;

    /** What the decision needs to know about the phone. Asked only for keys of the table. */
    interface State {
        boolean isDisplayOn();

        /** Whether keys enter no text now, and no screen reader needs them. */
        boolean isOutsideText();
    }

    /** Takes a report to another thread. */
    interface Reports {
        /**
         * @param what {@link #OTHER}, {@link #DOWN}, {@link #UP} or {@link #CANCEL}
         * @param flags of {@link KeyTable} that apply now, or {@link #LETTER}, for {@link #DOWN}
         */
        void send(int what, int scanCode, int keyCode, int flags, long time);
    }

    private final State mState;
    private final Reports mReports;

    /** For each scan code the time when it went down, times two, plus one if it was taken. */
    private final AtomicLongArray mDecisions = new AtomicLongArray(SCAN_CODES);

    private volatile KeyTable mTable = KeyTable.EMPTY;
    /** When the shortcut key went down, or 0. */
    private volatile long mShortcutDown;
    /** Whether a key was reported since the last {@link #OTHER}. */
    private volatile boolean mReported;

    KeyFilter(State state, Reports reports) {
        mState = state;
        mReports = reports;
    }

    /** Keys that are held keep their decision. */
    void setTable(KeyTable table) {
        mTable = table;
        mShortcutDown = 0;
    }

    /**
     * Whether a key is taken from Android and the apps.
     *
     * @param repeated whether the key is held and Android repeats it
     * @param modifiers whether Shift, Alt or another such key is held
     * @param canceled whether a release is none by the user
     * @param downTime when the key went down
     * @param time now, for a release
     */
    boolean take(boolean down, boolean repeated, int scanCode, int keyCode, boolean modifiers,
            boolean canceled, long downTime, long time) {
        if (scanCode <= 0 || scanCode >= SCAN_CODES) {
            return false;
        }
        long decision = mDecisions.get(scanCode);
        // An older press was decided too, and not taken: otherwise Android would not ask again.
        boolean decided = decision >> 1 >= downTime;
        boolean taken = decision == (downTime << 1 | 1);
        if (!down) {
            if (taken) {
                release(canceled ? CANCEL : UP, scanCode, keyCode, downTime, time);
            }
        } else if (!decided && !repeated) {
            taken = press(mTable.flags(scanCode), scanCode, keyCode, modifiers, downTime);
            mDecisions.set(scanCode, downTime << 1 | (taken ? 1 : 0));
            if (!taken && mReported) {
                mReported = false;
                mReports.send(OTHER, 0, 0, 0, downTime);
            }
        }
        return taken;
    }

    private boolean press(int flags, int scanCode, int keyCode, boolean modifiers, long time) {
        if (flags == 0) {
            if (mShortcutDown == 0 || time - mShortcutDown >= SHORTCUT_MILLIS
                    || keyCode < KEYCODE_A || keyCode > KEYCODE_Z) {
                return false;
            }
            report(scanCode, keyCode, LETTER | PRESS | LONG, time);
            return true;
        }
        if (!mState.isDisplayOn()) {
            // Without anything for this state the key wakes the phone, or does what it did before.
            flags = flags & (GIVE_BACK | NOT_IN_TEXT) | flags >> DARK_SHIFT;
        }
        if ((flags & (PRESS | LONG | DOUBLE | SHORTCUT | TALK)) == 0
                || ((flags & NOT_IN_TEXT) != 0 && (modifiers || !mState.isOutsideText()))) {
            return false;
        }
        report(scanCode, keyCode, flags & (1 << DARK_SHIFT) - 1, time);
        if ((flags & SHORTCUT) != 0) {
            mShortcutDown = time;
        }
        return true;
    }

    private void report(int scanCode, int keyCode, int flags, long time) {
        mReported = true;
        mReports.send(DOWN, scanCode, keyCode, flags, time);
    }

    private void release(int what, int scanCode, int keyCode, long downTime, long time) {
        if (downTime == mShortcutDown) {
            mShortcutDown = 0;
        }
        mReports.send(what, scanCode, keyCode, 0, time);
    }
}
