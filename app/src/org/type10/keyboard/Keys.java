// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What the keys do: the list of the user, and the keys that Android makes another key. A change is
 * saved, and passed to the key handler, Android and the home app, before the call returns. There is
 * one instance per process, see {@link AndroidKeys#get}.
 */
final class Keys {
    /** Keys that lose their function when they get an action. The others give back what is free. */
    private static final Set<String> GIVES_UP =
            Set.of("shift_left", "shift_right", "alt", "sym", "fn");

    /** What at least one key must always be, so that typing and a way out of apps remain. */
    private static final List<String> KEPT = List.of("shift", "alt", "home", "back");

    /** What the list needs from Android. */
    interface Android {
        /** The keys that work as another key, by name. */
        Map<String, String> readWorksAs();

        /** Takes effect a little later. */
        void setWorksAs(String key, String as);

        /** Whether the user may change what a key works as, which holds for all users. */
        boolean mayRemap();

        /** Passes the table to the key handler. Null if nothing is set. */
        void writeTable(String table);

        void onLettersChanged();

        /** Names of the actions that work on this phone. */
        List<String> actions();

        void warn(String message, Exception e);
    }

    /**
     * A file that was read and checked, see {@link #read}.
     *
     * @param shortcuts number of entries in the file
     * @param leftOut how many of them this phone or version lacks
     */
    record Import(Shortcuts content, Map<String, String> worksAs, int shortcuts, int leftOut) {
        boolean contacts() {
            return content.hasContacts();
        }
    }

    /** The file is damaged, has another format, or a newer version. */
    static final class BadFile extends IOException {
        final boolean newer;

        BadFile(String message, boolean newer) {
            super(message);
            this.newer = newer;
        }
    }

    private record State(Shortcuts shortcuts, Map<String, String> worksAs) {}

    private final File mFile;
    private final Phone mPhone;
    private final Android mAndroid;
    private State mState;
    private State mBefore;

    Keys(File file, Phone phone, Android android) {
        mFile = file;
        mPhone = phone;
        mAndroid = android;
        mState = new State(load(), android.readWorksAs());
    }

    Phone phone() {
        return mPhone;
    }

    /** Reads again what Android stores: its own settings can change that too. */
    synchronized void refresh() {
        mState = new State(mState.shortcuts, mAndroid.readWorksAs());
    }

    synchronized Shortcuts shortcuts() {
        return mState.shortcuts;
    }

    boolean letters() {
        return shortcuts().letters();
    }

    boolean search() {
        return shortcuts().search();
    }

    boolean call() {
        return shortcuts().call();
    }

    synchronized void setLetters(boolean on) {
        change(mState.shortcuts.withOptions(on, search(), call()));
    }

    synchronized void setSearch(boolean on) {
        change(mState.shortcuts.withOptions(letters(), on, call()));
    }

    synchronized void setCall(boolean on) {
        change(mState.shortcuts.withOptions(letters(), search(), on));
    }

    Action action(String key, Press press) {
        return shortcuts().action(key, press);
    }

    synchronized boolean canSet(String key, Press press) {
        return mPhone.has(key) && Phone.presses(key).contains(press)
                && keepsAll(withAction(key, press, new Action.Do(SystemAction.TORCH.id)));
    }

    synchronized void set(String key, Press press, Action action) {
        require(action == null || (canSet(key, press) && ShortcutFile.fits(action, press)), key);
        change(withAction(key, press, action));
    }

    synchronized String worksAs(String key) {
        if (mState.shortcuts.shortcutKeys().contains(key)) {
            return "shortcut";
        }
        return mState.shortcuts.ptt().containsKey(key)
                ? "ptt"
                : mState.worksAs.getOrDefault(key, defaultOf(key));
    }

    String defaultOf(String key) {
        return mPhone.defaultOf(key);
    }

    List<String> choices(String key) {
        return mPhone.choices(key);
    }

    boolean canRemap() {
        return mAndroid.mayRemap();
    }

    synchronized boolean canWorkAs(String key, String as) {
        if (!mPhone.has(key) || !choices(key).contains(as)) {
            return false;
        }
        State next = withWorksAs(key, as, "");
        boolean remaps = isRemap(key, as)
                || (as.equals(defaultOf(key)) && mState.worksAs.containsKey(key));
        return (canRemap() || !remaps) && keepsAll(next);
    }

    synchronized void setWorksAs(String key, String as, String pttPackage) {
        require(canWorkAs(key, as) && as.equals("ptt") == (pttPackage != null), key);
        change(withWorksAs(key, as, pttPackage));
    }

    String pttPackage(String key) {
        return shortcuts().ptt().get(key);
    }

    List<String> actions() {
        return mAndroid.actions();
    }

    boolean hasContacts() {
        return shortcuts().hasContacts();
    }

    /**
     * Whether the key can get its own function back. Not if nothing is changed, if another key
     * would then be missing, or if the change belongs to the main user.
     */
    synchronized boolean canReset(String key) {
        State next = reset(mState, key);
        return !next.equals(mState) && keepsAll(next);
    }

    synchronized void reset(String key) {
        require(canReset(key), key);
        change(reset(mState, key));
    }

    synchronized void resetAll() {
        change(new State(Shortcuts.EMPTY.withOptions(letters(), search(), call()),
                canRemap() ? Map.of() : mState.worksAs));
    }

    synchronized boolean canUndo() {
        return mBefore != null;
    }

    /** Goes back to the state before the last change. */
    synchronized void undo() {
        if (mBefore != null) {
            // What the keys work as may have been changed by the main user since then.
            apply(canRemap() ? mBefore : new State(mBefore.shortcuts, mState.worksAs));
            mBefore = null;
        }
    }

    synchronized void forgetUndo() {
        mBefore = null;
    }

    void exportTo(OutputStream out) throws IOException {
        State state;
        synchronized (this) {
            state = mState;
        }
        // Without the lock: the file can be in a slow place.
        out.write(ShortcutFile.write(state.shortcuts, state.worksAs));
    }

    /** Reads an export and leaves out what this phone lacks. Changes nothing. */
    Import read(InputStream in) throws IOException {
        return check(ShortcutFile.read(in.readNBytes(ShortcutFile.MAX_BYTES + 1)));
    }

    private synchronized Import check(ShortcutFile.Content file) {
        int all = file.shortcuts().count() + file.worksAs().size() + file.leftOut();
        State state = new State(onThisPhone(file.shortcuts()).withOptions(
                file.shortcuts().letters(), file.shortcuts().search(), false), new TreeMap<>());
        if (canRemap()) {
            file.worksAs().forEach((key, as) -> {
                if (isRemap(key, as) && mPhone.has(key) && choices(key).contains(as)) {
                    state.worksAs.put(key, as);
                }
            });
        } else {
            state.worksAs.putAll(mState.worksAs);
        }
        // A file from elsewhere can take the last key of a kind. Then such keys stay what they are.
        State kept = state;
        State before;
        do {
            before = kept;
            for (String function : KEPT) {
                if (!provides(kept, function)) {
                    for (String key : mPhone.keys()) {
                        // A key can also have that function from the main user.
                        if (function.equals(kept.worksAs.getOrDefault(key, defaultOf(key)))
                                || (canRemap() && function.equals(defaultOf(key)))) {
                            kept = reset(kept, key);
                        }
                    }
                }
            }
            // The key that is Back again may have been the only Alt until now.
        } while (!kept.equals(before));
        int left = kept.shortcuts.count() + (canRemap() ? kept.worksAs.size() : 0);
        return new Import(kept.shortcuts, kept.worksAs, all, all - left);
    }

    synchronized void apply(Import file) {
        change(new State(file.content(), file.worksAs()));
    }

    /**
     * Tells the key handler and the home app what is set: after a change or a restore, and when
     * the handler asks for a press that is not set.
     */
    synchronized void announce() {
        mAndroid.writeTable(table(mState.shortcuts));
        mAndroid.onLettersChanged();
    }

    private static void require(boolean allowed, String key) {
        if (!allowed) {
            throw new IllegalArgumentException(key);
        }
    }

    private State withAction(String key, Press press, Action action) {
        return new State(mState.shortcuts.with(key, press, action),
                action != null ? withoutRemap(mState.worksAs, key) : mState.worksAs);
    }

    private State withWorksAs(String key, String as, String pttPackage) {
        Shortcuts shortcuts = switch (as) {
            case "shortcut" -> mState.shortcuts.withShortcutKey(key);
            case "ptt" -> mState.shortcuts.withPtt(key, pttPackage);
            default -> mState.shortcuts.without(key);
        };
        Map<String, String> worksAs = withoutRemap(mState.worksAs, key);
        if (isRemap(key, as)) {
            worksAs = new TreeMap<>(worksAs);
            worksAs.put(key, as);
        }
        return new State(shortcuts, worksAs);
    }

    private State reset(State state, String key) {
        return new State(state.shortcuts.without(key), withoutRemap(state.worksAs, key));
    }

    /** Whether Android makes the key another key, rather than the key handler or nobody. */
    private boolean isRemap(String key, String as) {
        return !as.equals("shortcut") && !as.equals("ptt") && !as.equals(defaultOf(key));
    }

    /** Another user than the main one has to leave the key as it is. */
    private Map<String, String> withoutRemap(Map<String, String> worksAs, String key) {
        if (!worksAs.containsKey(key) || !canRemap()) {
            return worksAs;
        }
        Map<String, String> rest = new TreeMap<>(worksAs);
        rest.remove(key);
        return rest;
    }

    /** Whether a change leaves a key for each function that has one now. */
    private boolean keepsAll(State next) {
        for (String function : KEPT) {
            if (provides(mState, function) && !provides(next, function)) {
                return false;
            }
        }
        return true;
    }

    private boolean provides(State state, String function) {
        for (String key : mPhone.keys()) {
            boolean taken = state.shortcuts.shortcutKeys().contains(key)
                    || state.shortcuts.ptt().containsKey(key)
                    || (GIVES_UP.contains(key) && state.shortcuts.hasActions(key))
                    || state.shortcuts.action(key, Press.PRESS) != null;
            if (!taken && function.equals(state.worksAs.getOrDefault(key, defaultOf(key)))) {
                return true;
            }
        }
        return false;
    }

    /** The table of the key handler, see docs/shortcuts.md. */
    private String table(Shortcuts shortcuts) {
        StringBuilder table = new StringBuilder("1");
        for (String key : mPhone.keys()) {
            String flags = flags(shortcuts, key);
            if (!flags.isEmpty()) {
                table.append(';').append(mPhone.scanCode(key)).append('=').append(flags);
            }
        }
        return table.length() > 1 ? table.toString() : null;
    }

    private String flags(Shortcuts shortcuts, String key) {
        if (shortcuts.shortcutKeys().contains(key)) {
            return shortcuts.letters() ? "m" : "";
        }
        if (shortcuts.ptt().containsKey(key)) {
            return mPhone.isSide(key) ? "T" : "t";
        }
        if (!shortcuts.hasActions(key)) {
            return "";
        }
        StringBuilder flags = new StringBuilder();
        for (Press press : Phone.presses(key)) {
            Action action = shortcuts.action(key, press);
            if (action != null) {
                char flag = press.id.charAt(0);
                flags.append(mPhone.isSide(key) && action.whenDark()
                        ? Character.toUpperCase(flag)
                        : flag);
            }
        }
        if (!GIVES_UP.contains(key)) {
            flags.append('r');
        }
        return key.equals("space") ? flags.append('s').toString() : flags.toString();
    }

    private void change(Shortcuts next) {
        change(new State(next, mState.worksAs));
    }

    private void change(State next) {
        State before = mState;
        apply(next);
        mBefore = before;
    }

    private void apply(State next) {
        State before = mState;
        mState = next;
        // First the list: the handler must not ask for a press that it does not have yet.
        save(next.shortcuts);
        announce();
        for (String key : mPhone.keys()) {
            String as = next.worksAs.getOrDefault(key, defaultOf(key));
            if (as != null && !as.equals(before.worksAs.getOrDefault(key, defaultOf(key)))) {
                mAndroid.setWorksAs(key, as);
            }
        }
    }

    /** Leaves out keys and actions that the phone lacks. Apps may be installed later. */
    private Shortcuts onThisPhone(Shortcuts all) {
        Shortcuts here = all;
        List<String> known = mAndroid.actions();
        for (Map.Entry<String, Map<Press, Action>> key : all.actions().entrySet()) {
            for (Map.Entry<Press, Action> press : key.getValue().entrySet()) {
                if (!mPhone.has(key.getKey()) || (press.getValue() instanceof Action.Do action
                        && !known.contains(action.name()))) {
                    here = here.with(key.getKey(), press.getKey(), null);
                }
            }
        }
        for (String key : all.shortcutKeys()) {
            here = mPhone.has(key) ? here : here.without(key);
        }
        for (String key : all.ptt().keySet()) {
            here = mPhone.has(key) ? here : here.without(key);
        }
        return here;
    }

    private Shortcuts load() {
        try {
            return onThisPhone(ShortcutFile.read(Files.readAllBytes(mFile.toPath())).shortcuts());
        } catch (NoSuchFileException e) {
            return Shortcuts.EMPTY;
        } catch (IOException e) {
            mAndroid.warn("Cannot read the shortcuts", e);
            return Shortcuts.EMPTY;
        }
    }

    private void save(Shortcuts shortcuts) {
        File next = new File(mFile.getPath() + ".new");
        try (FileOutputStream out = new FileOutputStream(next)) {
            out.write(ShortcutFile.write(shortcuts, Map.of()));
            out.getFD().sync();
            Files.move(next.toPath(), mFile.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            mAndroid.warn("Cannot save the shortcuts", e);
        }
    }
}
