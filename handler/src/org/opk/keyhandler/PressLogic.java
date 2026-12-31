// SPDX-License-Identifier: MIT

package org.opk.keyhandler;

import static org.opk.keyhandler.KeyFilter.LETTER;
import static org.opk.keyhandler.KeyTable.DOUBLE;
import static org.opk.keyhandler.KeyTable.GIVE_BACK;
import static org.opk.keyhandler.KeyTable.LONG;
import static org.opk.keyhandler.KeyTable.PRESS;
import static org.opk.keyhandler.KeyTable.SHORTCUT;
import static org.opk.keyhandler.KeyTable.TALK;

/**
 * Tells press, long press and double press apart. Runs on one thread, and goes by the times of the
 * keys, so it is right even if that thread is late.
 */
final class PressLogic {
    /** How long a second press may take to come. */
    static final long DOUBLE_MILLIS = 300;

    interface Effects {
        /** Calls {@link #onTimer} at a time. Replaces the timer before, 0 only stops that. */
        void setTimer(long time);

        /** Runs what a key is set to: {@code 249.press}, {@code M.long}, {@code 251.down}. */
        void run(String press);

        /** A long press is recognised. */
        void vibrate();

        /** Gives a key to Android after all. */
        void inject(boolean down, int scanCode, int keyCode, long downTime, boolean canceled);
    }

    private enum Stage {
        /** Nothing, or the rest of the press has no meaning. */
        IDLE,
        HELD,
        /** Released once. A second press can come. */
        RELEASED,
        /** Android has got the press and still needs the release. */
        GIVEN_BACK,
    }

    private final Effects mEffects;
    private long mHoldMillis = 400;

    private Stage mStage = Stage.IDLE;
    private int mScanCode;
    private int mKeyCode;
    private int mFlags;
    private long mDownTime;

    /** The key for push-to-talk that is held, or 0. */
    private int mTalking;

    PressLogic(Effects effects) {
        mEffects = effects;
    }

    void onDown(int scanCode, int keyCode, int flags, long time) {
        boolean second = mStage == Stage.RELEASED && scanCode == mScanCode
                && time - mDownTime <= DOUBLE_MILLIS;
        if (!second) {
            onOther();
            endGivenBack();
        }
        if ((flags & TALK) != 0) {
            stopTalking();
            mTalking = scanCode;
            mEffects.run(scanCode + ".down");
        } else if (second) {
            mEffects.setTimer(0);
            mStage = Stage.IDLE;
            mEffects.run(name() + ".double");
        } else if ((flags & SHORTCUT) == 0) {
            mStage = Stage.HELD;
            mScanCode = scanCode;
            mKeyCode = keyCode;
            mFlags = flags;
            mDownTime = time;
            if ((flags & (LONG | GIVE_BACK)) != 0) {
                mEffects.setTimer(time + mHoldMillis);
            }
        }
    }

    void onUp(int scanCode, long time) {
        if (scanCode == mTalking) {
            stopTalking();
        } else if (scanCode != mScanCode) {
            return;
        } else if (mStage == Stage.GIVEN_BACK) {
            mStage = Stage.IDLE;
            mEffects.inject(false, mScanCode, mKeyCode, mDownTime, false);
        } else if (mStage == Stage.HELD) {
            mEffects.setTimer(0);
            if ((mFlags & DOUBLE) != 0) {
                // From here on the time of the release counts.
                mStage = Stage.RELEASED;
                mDownTime = time;
                mEffects.setTimer(time + DOUBLE_MILLIS);
            } else {
                press();
            }
        }
    }

    /** The key is not held any more, but the user has not released it. */
    void onCancel(int scanCode) {
        if (scanCode == mTalking) {
            stopTalking();
        } else if (scanCode == mScanCode) {
            endGivenBack();
            onOther();
        }
    }

    void onTimer() {
        if (mStage == Stage.RELEASED) {
            press();
        } else if (mStage == Stage.HELD && (mFlags & LONG) != 0) {
            mStage = Stage.IDLE;
            if ((mFlags & LETTER) == 0) {
                // Whether a letter has a function is only known to the app.
                mEffects.vibrate();
            }
            mEffects.run(name() + ".long");
        } else if (mStage == Stage.HELD) {
            mStage = Stage.GIVEN_BACK;
            mEffects.inject(true, mScanCode, mKeyCode, mDownTime, false);
        }
    }

    /** Another key goes down. A press that is complete runs now, one that is not is dropped. */
    void onOther() {
        if (mStage == Stage.RELEASED) {
            mEffects.setTimer(0);
            press();
        } else if (mStage == Stage.HELD) {
            mEffects.setTimer(0);
            mStage = Stage.IDLE;
        }
    }

    /** Another table, user or keyboard: whatever is held has no meaning any more. */
    void reset(long holdMillis) {
        mHoldMillis = holdMillis;
        mEffects.setTimer(0);
        stopTalking();
        endGivenBack();
        mStage = Stage.IDLE;
    }

    /** The release that belongs to it will not be recognised any more. */
    private void endGivenBack() {
        if (mStage == Stage.GIVEN_BACK) {
            mStage = Stage.IDLE;
            mEffects.inject(false, mScanCode, mKeyCode, mDownTime, true);
        }
    }

    private void press() {
        mStage = Stage.IDLE;
        if ((mFlags & PRESS) != 0) {
            mEffects.run(name() + ((mFlags & LETTER) != 0 ? ".short" : ".press"));
        } else if ((mFlags & GIVE_BACK) != 0) {
            mEffects.inject(true, mScanCode, mKeyCode, mDownTime, false);
            mEffects.inject(false, mScanCode, mKeyCode, mDownTime, false);
        }
    }

    private void stopTalking() {
        if (mTalking != 0) {
            mEffects.run(mTalking + ".up");
            mTalking = 0;
        }
    }

    /** Letters go by what is printed, since a layout can swap them. */
    private String name() {
        return (mFlags & LETTER) != 0
                ? String.valueOf((char) ('A' + mKeyCode - 29))
                : String.valueOf(mScanCode);
    }
}
