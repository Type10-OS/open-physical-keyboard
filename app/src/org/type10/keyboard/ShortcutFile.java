// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import org.type10.keyboard.Keys.BadFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The format of the list, of its backup and of exports, see docs/shortcuts.md. An export also has
 * what Android stores itself: the keys that work as another key.
 */
final class ShortcutFile {
    private static final String FORMAT = "open-physical-keyboard";
    private static final int VERSION = 1;

    /** Far more than all keys can use. */
    static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_OBJECTS = 1000;
    private static final int MAX_NAME = 200;

    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z0-9_.]{1,250}");
    private static final Pattern COMPONENT = Pattern.compile("[A-Za-z0-9_.]{1,250}/[\\w.$]{1,500}");

    /**
     * What a file has.
     *
     * @param worksAs keys that Android makes another key
     * @param leftOut entries that this version does not know
     */
    record Content(Shortcuts shortcuts, Map<String, String> worksAs, int leftOut) {}

    static byte[] write(Shortcuts shortcuts, Map<String, String> worksAs) {
        try {
            Map<String, JSONObject> keys = new TreeMap<>();
            shortcuts.actions().forEach((key, presses) -> keys.put(key, write(presses)));
            for (Map.Entry<String, String> key : worksAs.entrySet()) {
                keys.put(key.getKey(), new JSONObject().put("as", key.getValue()));
            }
            for (String key : shortcuts.shortcutKeys()) {
                keys.put(key, new JSONObject().put("as", "shortcut"));
            }
            for (Map.Entry<String, String> key : shortcuts.ptt().entrySet()) {
                keys.put(key.getKey(),
                        new JSONObject().put("as", "ptt").put("app", key.getValue()));
            }
            return new JSONObject()
                    .put("format", FORMAT)
                    .put("version", VERSION)
                    .put("letters", shortcuts.letters())
                    .put("free_letter", shortcuts.search() ? "search" : "none")
                    .put("contacts", shortcuts.call() ? "call" : "show")
                    .put("keys", new JSONObject(keys))
                    .toString(2).getBytes(StandardCharsets.UTF_8);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONObject write(Map<Press, Action> presses) {
        JSONObject object = new JSONObject();
        presses.forEach((press, action) -> {
            try {
                object.put(press.id, write(action));
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        });
        return object;
    }

    private static JSONObject write(Action action) throws JSONException {
        JSONObject object = new JSONObject();
        if (action instanceof Action.App app) {
            object.put("app", app.component());
            return app.work() ? object.put("work", true) : object;
        } else if (action instanceof Action.Contact contact) {
            return object.put("contact", contact.name()).put("number", contact.number());
        } else {
            return object.put("do", ((Action.Do) action).name());
        }
    }

    static Content read(byte[] file) throws BadFile {
        String text = new String(file, StandardCharsets.UTF_8);
        // The parser goes one call deeper for each of these, so it must not get too many.
        if (file.length > MAX_BYTES
                || text.chars().filter(c -> c == '{' || c == '[').count() > MAX_OBJECTS) {
            throw new BadFile("too large", false);
        }
        try {
            JSONObject root = new JSONObject(text);
            if (!FORMAT.equals(root.getString("format")) || root.getInt("version") < 1) {
                throw new BadFile("another format", false);
            }
            if (root.getInt("version") > VERSION) {
                throw new BadFile("version " + root.getInt("version"), true);
            }
            return new Reader().read(root);
        } catch (JSONException e) {
            // Without the cause: its message has the whole text, and this one is logged.
            throw new BadFile("damaged", false);
        }
    }

    private static final class Reader {
        private Shortcuts mShortcuts;
        private final Map<String, String> mWorksAs = new TreeMap<>();
        private int mLeftOut;

        Content read(JSONObject root) throws JSONException {
            mShortcuts = Shortcuts.EMPTY.withOptions(root.optBoolean("letters", true),
                    root.optString("free_letter").equals("search"),
                    root.optString("contacts").equals("call"));
            JSONObject keys = root.getJSONObject("keys");
            for (Iterator<String> names = keys.keys(); names.hasNext(); ) {
                String key = names.next();
                JSONObject value = keys.getJSONObject(key);
                if (!Phone.isLetter(key) && !Phone.NAMES.contains(key)) {
                    mLeftOut += value.has("as") ? 1 : value.length();
                } else if (value.has("as")) {
                    readWorksAs(key, value);
                } else {
                    readActions(key, value);
                }
            }
            return new Content(mShortcuts, mWorksAs, mLeftOut);
        }

        private void readWorksAs(String key, JSONObject value) throws JSONException {
            String as = value.getString("as");
            if (Phone.isLetter(key) || key.equals("space")) {
                mLeftOut++;
            } else if (as.equals("shortcut")) {
                mShortcuts = mShortcuts.withShortcutKey(key);
            } else if (as.equals("ptt")) {
                mShortcuts = mShortcuts.withPtt(key, match(PACKAGE, value.getString("app")));
            } else {
                mWorksAs.put(key, as);
            }
        }

        private void readActions(String key, JSONObject value) throws JSONException {
            int known = 0;
            for (Press press : Phone.presses(key)) {
                if (value.has(press.id)) {
                    known++;
                    Action action = readAction(value.getJSONObject(press.id));
                    if (action != null && fits(action, press)) {
                        mShortcuts = mShortcuts.with(key, press, action);
                    } else {
                        mLeftOut++;
                    }
                }
            }
            mLeftOut += value.length() - known;
        }

        private static Action readAction(JSONObject value) throws JSONException {
            if (value.has("app")) {
                return new Action.App(match(COMPONENT, value.getString("app")),
                        value.optBoolean("work"));
            } else if (value.has("number")) {
                String number = value.getString("number");
                String name = value.optString("contact", number);
                if (number.isBlank() || Math.max(number.length(), name.length()) > MAX_NAME) {
                    throw new JSONException("number");
                }
                return new Action.Contact(name, number);
            } else {
                String name = value.optString("do");
                if (name.startsWith(Action.EXTRA)) {
                    match(COMPONENT, name.substring(Action.EXTRA.length()));
                    return new Action.Do(name);
                }
                return SystemAction.of(name) != null ? new Action.Do(name) : null;
            }
        }

        private static String match(Pattern pattern, String text) throws JSONException {
            if (!pattern.matcher(text).matches()) {
                throw new JSONException("name");
            }
            return text;
        }
    }

    /** Contacts need a deliberate press. */
    static boolean fits(Action action, Press press) {
        return !(action instanceof Action.Contact) || press == Press.LONG || press == Press.DOUBLE;
    }

    private ShortcutFile() {}
}
