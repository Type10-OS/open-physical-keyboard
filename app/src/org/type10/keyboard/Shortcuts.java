// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Everything the user has set, except the keys that Android makes another key. Immutable.
 *
 * @param letters the switch for the letters
 * @param search whether a free letter on the home screen searches the apps
 * @param call whether contacts are called at once
 * @param actions by key and press
 * @param shortcutKeys keys that run the shortcuts of letters in every app while held
 * @param ptt keys for push-to-talk, with the package of the app
 */
record Shortcuts(boolean letters, boolean search, boolean call,
        Map<String, Map<Press, Action>> actions, Set<String> shortcutKeys,
        Map<String, String> ptt) {
    static final Shortcuts EMPTY =
            new Shortcuts(true, false, false, Map.of(), Set.of(), Map.of());

    Shortcuts {
        Map<String, Map<Press, Action>> copy = new TreeMap<>();
        actions.forEach((key, presses) -> {
            if (!presses.isEmpty()) {
                copy.put(key, Collections.unmodifiableMap(new EnumMap<>(presses)));
            }
        });
        actions = Collections.unmodifiableMap(copy);
        shortcutKeys = Collections.unmodifiableSet(new TreeSet<>(shortcutKeys));
        ptt = Collections.unmodifiableMap(new TreeMap<>(ptt));
    }

    Action action(String key, Press press) {
        return actions.getOrDefault(key, Map.of()).get(press);
    }

    boolean hasActions(String key) {
        return actions.containsKey(key);
    }

    Shortcuts withOptions(boolean letters, boolean search, boolean call) {
        return new Shortcuts(letters, search, call, actions, shortcutKeys, ptt);
    }

    /** With an action, or without one if it is null. A key that has one is nothing else. */
    Shortcuts with(String key, Press press, Action action) {
        Shortcuts base = action != null && !hasActions(key) ? without(key) : this;
        Map<Press, Action> presses = new EnumMap<>(Press.class);
        presses.putAll(base.actions.getOrDefault(key, Map.of()));
        if (action != null) {
            presses.put(press, action);
        } else {
            presses.remove(press);
        }
        Map<String, Map<Press, Action>> all = new TreeMap<>(base.actions);
        all.put(key, presses);
        return new Shortcuts(letters, search, call, all, base.shortcutKeys, base.ptt);
    }

    Shortcuts withShortcutKey(String key) {
        Shortcuts base = without(key);
        Set<String> keys = new TreeSet<>(base.shortcutKeys);
        keys.add(key);
        return new Shortcuts(letters, search, call, base.actions, keys, base.ptt);
    }

    Shortcuts withPtt(String key, String app) {
        Shortcuts base = without(key);
        Map<String, String> keys = new TreeMap<>(base.ptt);
        keys.put(key, app);
        return new Shortcuts(letters, search, call, base.actions, base.shortcutKeys, keys);
    }

    Shortcuts without(String key) {
        Map<String, Map<Press, Action>> all = new TreeMap<>(actions);
        all.remove(key);
        Set<String> shortcuts = new TreeSet<>(shortcutKeys);
        shortcuts.remove(key);
        Map<String, String> talk = new TreeMap<>(ptt);
        talk.remove(key);
        return new Shortcuts(letters, search, call, all, shortcuts, talk);
    }

    int count() {
        int count = shortcutKeys.size() + ptt.size();
        for (Map<Press, Action> presses : actions.values()) {
            count += presses.size();
        }
        return count;
    }

    boolean hasContacts() {
        for (Map<Press, Action> presses : actions.values()) {
            for (Action action : presses.values()) {
                if (action instanceof Action.Contact) {
                    return true;
                }
            }
        }
        return false;
    }
}
