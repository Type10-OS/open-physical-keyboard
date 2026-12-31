// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.hardware.input.InputManager;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The part of {@link Keys} that needs Android. */
final class AndroidKeys implements Keys.Android {
    /** Read by the key handler, see docs/shortcuts.md. */
    private static final String TABLE = "opk_keys";

    /** Received by SystemUI, see patches/frameworks/base. */
    private static final String TOGGLE_RECORDING =
            "com.android.systemui.screencapture.toggle_recording";

    /** The key code that a key has by itself. */
    private static final Map<String, Integer> OWN = Map.of(
            "shift_left", KeyEvent.KEYCODE_SHIFT_LEFT,
            "shift_right", KeyEvent.KEYCODE_SHIFT_RIGHT,
            "alt", KeyEvent.KEYCODE_ALT_LEFT,
            "sym", KeyEvent.KEYCODE_SYM,
            "fn", KeyEvent.KEYCODE_FUNCTION,
            "home", KeyEvent.KEYCODE_HOME,
            "back", KeyEvent.KEYCODE_BACK,
            "recents", KeyEvent.KEYCODE_APP_SWITCH);

    /** The key code that makes it another key. */
    private static final Map<String, Integer> OTHER = Map.ofEntries(
            Map.entry("shift", KeyEvent.KEYCODE_SHIFT_LEFT),
            Map.entry("ctrl", KeyEvent.KEYCODE_CTRL_LEFT),
            Map.entry("alt", KeyEvent.KEYCODE_ALT_LEFT),
            Map.entry("sym", KeyEvent.KEYCODE_SYM),
            Map.entry("tab", KeyEvent.KEYCODE_TAB),
            Map.entry("esc", KeyEvent.KEYCODE_ESCAPE),
            Map.entry("home", KeyEvent.KEYCODE_HOME),
            Map.entry("back", KeyEvent.KEYCODE_BACK),
            Map.entry("recents", KeyEvent.KEYCODE_APP_SWITCH),
            Map.entry("action", KeyEvent.KEYCODE_META_LEFT),
            Map.entry("play_pause", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
            Map.entry("none", KeyEvent.KEYCODE_UNKNOWN));

    private static Keys sInstance;

    private final Context mContext;
    private final Phone mPhone;
    private final InputManager mInput;

    private AndroidKeys(Context context) {
        mContext = context;
        Resources resources = context.getResources();
        mPhone = new Phone(resources.getStringArray(R.array.opk_keys),
                resources.getStringArray(R.array.opk_side_keys));
        mInput = context.getSystemService(InputManager.class);
    }

    static synchronized Keys get(Context context) {
        if (sInstance == null) {
            Context app = context.getApplicationContext();
            AndroidKeys android = new AndroidKeys(app);
            sInstance = new Keys(new File(app.getFilesDir(), "shortcuts.json"), android.mPhone,
                    android);
        }
        return sInstance;
    }

    @Override
    public Map<String, String> readWorksAs() {
        Map<Integer, Integer> remapping = mInput.getModifierKeyRemapping();
        Map<String, String> worksAs = new TreeMap<>();
        for (String key : mPhone.keys()) {
            Integer code = OWN.containsKey(key) ? remapping.get(OWN.get(key)) : null;
            if (code != null) {
                String as = nameOf(code);
                if (!as.equals(mPhone.defaultOf(key))) {
                    worksAs.put(key, as);
                }
            }
        }
        return worksAs;
    }

    /** Settings can also choose the right one of a pair. */
    private static String nameOf(int keyCode) {
        int left = switch (keyCode) {
            case KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.KEYCODE_SHIFT_LEFT;
            case KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.KEYCODE_CTRL_LEFT;
            case KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.KEYCODE_ALT_LEFT;
            case KeyEvent.KEYCODE_META_RIGHT -> KeyEvent.KEYCODE_META_LEFT;
            default -> keyCode;
        };
        for (Map.Entry<String, Integer> other : OTHER.entrySet()) {
            if (other.getValue() == left) {
                return other.getKey();
            }
        }
        return "none";
    }

    @Override
    public void setWorksAs(String key, String as) {
        int own = OWN.get(key);
        // The key itself removes the entry.
        mInput.remapModifierKey(own, as.equals(mPhone.defaultOf(key)) ? own : OTHER.get(as));
    }

    @Override
    public boolean mayRemap() {
        return mContext.getSystemService(UserManager.class).isMainUser();
    }

    @Override
    public void writeTable(String table) {
        Settings.Secure.putString(mContext.getContentResolver(), TABLE, table);
    }

    @Override
    public void onLettersChanged() {
        // Otherwise Android tells a home app in the background only after 10 seconds.
        mContext.getContentResolver().notifyChange(ShortcutProvider.LETTERS, null,
                ContentResolver.NOTIFY_NO_DELAY);
    }

    @Override
    public List<String> actions() {
        List<String> actions = new ArrayList<>();
        for (SystemAction action : SystemAction.values()) {
            if (isAvailable(action)) {
                actions.add(action.id);
            }
        }
        PackageManager packages = mContext.getPackageManager();
        for (String name : mContext.getResources().getStringArray(R.array.opk_extra_actions)) {
            try {
                packages.getReceiverInfo(ComponentName.unflattenFromString(name), 0);
                actions.add(Action.EXTRA + name);
            } catch (NameNotFoundException e) {
                Log.w(KeyboardSettings.TAG, "opk_extra_actions: " + name, e);
            }
        }
        return actions;
    }

    private boolean isAvailable(SystemAction action) {
        PackageManager packages = mContext.getPackageManager();
        boolean calls = packages.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_CALLING);
        boolean camera = packages.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY);
        return switch (action) {
            case TORCH -> packages.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH);
            case RECORD -> recording(mContext) != null;
            case ANSWER, CALL, EMERGENCY -> calls;
            case PHOTO -> camera;
            case CALL_OR_PHOTO -> calls && camera;
            default -> true;
        };
    }

    /** What starts and stops a screen recording. Null if SystemUI lacks the patch. */
    static Intent recording(Context context) {
        Intent intent = new Intent(TOGGLE_RECORDING);
        for (ResolveInfo receiver : context.getPackageManager().queryBroadcastReceivers(intent,
                PackageManager.MATCH_SYSTEM_ONLY)) {
            return intent.setClassName(receiver.activityInfo.packageName,
                    receiver.activityInfo.name);
        }
        return null;
    }

    @Override
    public void warn(String message, Exception e) {
        Log.w(KeyboardSettings.TAG, message, e);
    }
}
