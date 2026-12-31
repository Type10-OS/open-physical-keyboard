// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/** Texts and pictures of keys, presses and functions. The names are those of the file. */
final class Names {
    /** A picture or, if there is none, a short text stands on the key. */
    record Name(String name, int label, int icon) {}

    /** An action; its group is the heading above it. */
    record Function(String name, int group, int label, int summary, int icon) {}

    static final List<Name> KEYS = List.of(
            new Name("shift_left", R.string.key_shift_left, R.drawable.ic_key_shift),
            new Name("shift_right", R.string.key_shift_right, R.drawable.ic_key_shift),
            new Name("alt", R.string.key_alt, 0),
            new Name("sym", R.string.key_sym, 0),
            new Name("fn", R.string.key_fn, 0),
            new Name("recents", R.string.key_recents, R.drawable.ic_recents),
            new Name("home", R.string.key_home, R.drawable.ic_home),
            new Name("back", R.string.key_back, R.drawable.ic_back),
            new Name("space", R.string.key_space, R.drawable.ic_key_space),
            new Name("side", R.string.key_side, R.drawable.ic_key_side),
            new Name("side2", R.string.key_side2, R.drawable.ic_key_side));

    static final List<Name> WORKS_AS = List.of(
            new Name("shift", R.string.as_shift, R.drawable.ic_key_shift),
            new Name("ctrl", R.string.as_ctrl, 0),
            new Name("alt", R.string.as_alt, 0),
            new Name("sym", R.string.as_sym, 0),
            new Name("fn", R.string.as_fn, 0),
            new Name("tab", R.string.as_tab, 0),
            new Name("esc", R.string.as_esc, 0),
            new Name("home", R.string.as_home, R.drawable.ic_home),
            new Name("back", R.string.as_back, R.drawable.ic_back),
            new Name("recents", R.string.as_recents, R.drawable.ic_recents),
            new Name("action", R.string.as_action, 0),
            new Name("play_pause", R.string.as_play_pause, R.drawable.ic_play_pause),
            new Name("shortcut", R.string.as_shortcut, 0),
            new Name("ptt", R.string.as_ptt, 0),
            new Name("none", R.string.as_none, 0),
            new Name("side", R.string.key_side, R.drawable.ic_key_side),
            new Name("side2", R.string.key_side2, R.drawable.ic_key_side));

    static final List<Function> ACTIONS = List.of(
            new Function("torch", R.string.group_phone, R.string.do_torch, 0,
                    R.drawable.ic_flashlight),
            new Function("lock", R.string.group_phone, R.string.do_lock, 0, R.drawable.ic_lock),
            new Function("screenshot", R.string.group_phone, R.string.do_screenshot, 0,
                    R.drawable.ic_screenshot),
            new Function("record", R.string.group_phone, R.string.do_record, 0,
                    R.drawable.ic_record),
            new Function("notifications", R.string.group_phone, R.string.do_notifications, 0,
                    R.drawable.ic_notifications),
            new Function("silent", R.string.group_sound, R.string.do_silent, 0,
                    R.drawable.ic_silent),
            new Function("vibrate", R.string.group_sound, R.string.do_vibrate, 0,
                    R.drawable.ic_vibrate),
            new Function("play_pause", R.string.group_sound, R.string.do_play_pause, 0,
                    R.drawable.ic_play_pause),
            new Function("next", R.string.group_sound, R.string.do_next, 0, R.drawable.ic_next),
            new Function("answer", R.string.group_calls, R.string.do_answer, 0,
                    R.drawable.ic_call),
            new Function("call", R.string.group_calls, R.string.do_call, 0, R.drawable.ic_call),
            new Function("photo", R.string.group_calls, R.string.do_photo, 0,
                    R.drawable.ic_photo),
            new Function("call_or_photo", R.string.group_calls, R.string.do_call_or_photo,
                    R.string.do_call_or_photo_summary, R.drawable.ic_photo),
            new Function("emergency", R.string.group_calls, R.string.do_emergency,
                    R.string.do_emergency_summary, R.drawable.ic_emergency),
            new Function("home", R.string.group_keys, R.string.do_home, 0, R.drawable.ic_home),
            new Function("back", R.string.group_keys, R.string.do_back, 0, R.drawable.ic_back),
            new Function("recents", R.string.group_keys, R.string.do_recents, 0,
                    R.drawable.ic_recents));

    private Names() {}

    /** All keys that can have a function: the letters, then those that the phone has. */
    static List<String> all(Phone phone) {
        List<String> all = new ArrayList<>();
        for (char letter = 'A'; letter <= 'Z'; letter++) {
            all.add(String.valueOf(letter));
        }
        for (Name key : KEYS) {
            if (phone.has(key.name)) {
                all.add(key.name);
            }
        }
        return all;
    }

    /** Null for a name that this version does not know. */
    static Name find(List<Name> list, String name) {
        return list.stream().filter(n -> n.name.equals(name)).findFirst().orElse(null);
    }

    static Function action(String name) {
        return ACTIONS.stream().filter(f -> f.name.equals(name)).findFirst().orElse(null);
    }

    /** "M key", "Right Shift key" */
    static String key(Context context, String key) {
        Name name = find(KEYS, key);
        return name == null ? context.getString(R.string.key_letter, key)
                : context.getString(name.label);
    }

    static String worksAs(Context context, String as) {
        Name name = find(WORKS_AS, as);
        return name == null ? as : context.getString(name.label);
    }

    static int press(Press press) {
        return switch (press) {
            case SHORT -> R.string.press_short;
            case PRESS -> R.string.press_press;
            case LONG -> R.string.press_long;
            case DOUBLE -> R.string.press_double;
        };
    }

    /** "Programmable key, long press" */
    static String keyAndPress(Context context, String key, Press press) {
        return context.getString(R.string.key_and_press, key(context, key),
                context.getString(press(press)).toLowerCase(
                        context.getResources().getConfiguration().getLocales().get(0)));
    }
}
