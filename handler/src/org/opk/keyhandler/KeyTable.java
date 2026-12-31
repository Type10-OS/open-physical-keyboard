// SPDX-License-Identifier: MIT

package org.opk.keyhandler;

/**
 * Which keys have a function, but not which one, see docs/shortcuts.md. Written by the app, for
 * example {@code 1;249=pLr;251=m}: the version, then scan codes with flags. Immutable.
 */
final class KeyTable {
    static final int PRESS = 1;
    static final int LONG = 1 << 1;
    static final int DOUBLE = 1 << 2;
    /** Tells an app when it goes down and up. */
    static final int TALK = 1 << 3;
    /** Runs the shortcuts of letters while held. */
    static final int SHORTCUT = 1 << 4;
    /** Android gets the presses that have no function. */
    static final int GIVE_BACK = 1 << 5;
    /** Only where no text is entered. */
    static final int NOT_IN_TEXT = 1 << 6;
    /** Shifts the first four: also with the display off. */
    static final int DARK_SHIFT = 8;

    private static final String FLAGS = "pldtmrs";
    private static final String DARK_FLAGS = "PLDT";
    private static final int VERSION = 1;
    private static final int MAX_KEYS = 16;

    static final KeyTable EMPTY = new KeyTable(new int[0], new int[0]);

    private final int[] mScanCodes;
    private final int[] mFlags;

    private KeyTable(int[] scanCodes, int[] flags) {
        mScanCodes = scanCodes;
        mFlags = flags;
    }

    /** Reads a table. One that is not understood in full is ignored in full. */
    static KeyTable parse(String text) {
        if (text == null || text.isEmpty()) {
            return EMPTY;
        }
        String[] parts = text.split(";", -1);
        int count = parts.length - 1;
        if (!parts[0].equals(String.valueOf(VERSION)) || count < 1 || count > MAX_KEYS) {
            throw new IllegalArgumentException(text);
        }
        int[] scanCodes = new int[count];
        int[] flags = new int[count];
        for (int i = 0; i < count; i++) {
            String[] key = parts[i + 1].split("=", -1);
            if (key.length != 2 || key[1].isEmpty()) {
                throw new IllegalArgumentException(text);
            }
            scanCodes[i] = Integer.parseInt(key[0]);
            for (char c : key[1].toCharArray()) {
                int bit = FLAGS.indexOf(c);
                int dark = DARK_FLAGS.indexOf(c);
                if (bit < 0 && dark < 0) {
                    throw new IllegalArgumentException(text);
                }
                flags[i] |= bit >= 0 ? 1 << bit : (1 << dark) | (1 << dark << DARK_SHIFT);
            }
        }
        return new KeyTable(scanCodes, flags);
    }

    boolean isEmpty() {
        return this == EMPTY;
    }

    /** The flags of a key, or 0. */
    int flags(int scanCode) {
        for (int i = 0; i < mScanCodes.length; i++) {
            if (mScanCodes[i] == scanCode) {
                return mFlags[i];
            }
        }
        return 0;
    }
}
