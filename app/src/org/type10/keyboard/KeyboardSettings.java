// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.os.Bundle;
import android.os.SystemProperties;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.android.settingslib.widget.SliderPreference;

/** Settings of opkd, and one of the launcher. All are system properties. */
public class KeyboardSettings extends CollapsingToolbarBaseActivity {
    static final String TAG = "OpenPhysicalKeyboard";

    /** A property with a whole number; on and off are 1 and 0. */
    record Setting(String key, int min, int max, int defaultValue) {
        /** The value the daemon uses: the default if the property is unset or unusable. */
        int read() {
            try {
                int value = Integer.parseInt(SystemProperties.get(key));
                return value >= min && value <= max ? value : defaultValue;
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
    }

    /** What swiping does, and what it does while the side key is held. */
    private static final int SCROLL = 1, CURSOR = 2, TRACKPAD = 3;
    private static final Setting MODE = new Setting("persist.opk.touchpad", 0, TRACKPAD, SCROLL);
    private static final Setting SECOND =
            new Setting("persist.opk.touchpad.second", 0, TRACKPAD, CURSOR);
    private static final Setting FN = new Setting("persist.opk.touchpad.fn", 0, 1, 0);

    /** The tile switches it too. */
    static final Setting BACKLIGHT = new Setting("persist.opk.backlight", 0, 1, 1);

    /**
     * The table of Settings::read in daemon/src/main.rs, plus the launcher's setting and without
     * the display width, which belongs to the ROM.
     */
    private static final Setting[] SETTINGS = {
        MODE,
        SECOND,
        FN,
        new Setting("persist.opk.swipe.speed", 50, 200, 100),
        new Setting("persist.opk.swipe.sideways", 0, 1, 1),
        new Setting("persist.opk.swipe.reverse", 0, 1, 0),
        // Read by StatusBarTouchController in Launcher3, not by the daemon.
        new Setting("persist.opk.swipe.shade", 0, 1, 0),
        new Setting("persist.opk.swipe.travel", 16, 60, 24),
        new Setting("persist.opk.swipe.pause", 0, 1000, 0),
        new Setting("persist.opk.cursor.step", 24, 120, 40),
        new Setting("persist.opk.trackpad.drag", 0, 1, 1),
        BACKLIGHT,
        new Setting("persist.opk.backlight.level", 10, 100, 100),
        new Setting("persist.opk.backlight.dim", 0, 1, 1),
        new Setting("persist.opk.backlight.turn_off", 0, 1, 1),
        new Setting("persist.opk.backlight.timeout", 0, 600, 0),
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new Page())
                    .commit();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(R.string.reset).setOnMenuItemClickListener(this::reset);
        return true;
    }

    private boolean reset(MenuItem item) {
        for (Setting setting : SETTINGS) {
            write(setting.key, "");
        }
        if (getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame)
                instanceof Page page) {
            page.showValues();
        }
        return true;
    }

    /** Whether the phone has a part. Its makefile says so, see docs/port.md. */
    static boolean has(String part) {
        return !SystemProperties.get("ro.opk." + part).isEmpty();
    }

    /** Whether a tap on Fn switches the swipe action, whatever else the key does. */
    static boolean fnSwitches() {
        return has("input.touchpad") && has("key.fn") && FN.read() == 1;
    }

    /** The same for holding the side key. */
    static boolean sideSwitches() {
        return has("input.touchpad") && has("key.side") && SECOND.read() != MODE.read();
    }

    static boolean write(String key, String value) {
        try {
            SystemProperties.set(key, value);
            return true;
        } catch (RuntimeException e) {
            Log.e(TAG, "Cannot set " + key, e);
            return false;
        }
    }

    public static class Page extends SettingsBasePreferenceFragment {
        private static final long REFRESH_MILLIS = 1000;

        /** Shows changes by adb and the tile: properties have no change callback. */
        private final Runnable mRefresh = new Runnable() {
            @Override
            public void run() {
                showValues();
                getListView().postDelayed(this, REFRESH_MILLIS);
            }
        };

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            setPreferencesFromResource(R.xml.keyboard_settings, rootKey);
            for (String category : new String[] {"gestures", "scrolling", "cursor_touchpad"}) {
                findPreference(category).setVisible(has("input.touchpad"));
            }
            findPreference(SECOND.key).setVisible(has("key.side") || has("key.fn"));
            findPreference(FN.key).setVisible(has("key.fn"));
            findPreference("backlight").setVisible(has("backlight.node"));
            for (Setting setting : SETTINGS) {
                Preference preference = findPreference(setting.key);
                preference.setOnPreferenceChangeListener(this::onChange);
                if (preference instanceof SliderPreference slider) {
                    slider.setLabelFormater(value -> label(slider, value));
                }
            }
        }

        @Override
        public void onResume() {
            super.onResume();
            mRefresh.run();
        }

        @Override
        public void onPause() {
            getListView().removeCallbacks(mRefresh);
            super.onPause();
        }

        private boolean onChange(Preference preference, Object value) {
            String text = value instanceof Boolean on ? (on ? "1" : "0") : value.toString();
            boolean written = write(preference.getKey(), text);
            showValues();
            return written;
        }

        void showValues() {
            for (Setting setting : SETTINGS) {
                Preference preference = findPreference(setting.key);
                int value = setting.read();
                if (preference instanceof TwoStatePreference toggle) {
                    toggle.setChecked(value == 1);
                } else if (preference instanceof ListPreference list) {
                    list.setValue(String.valueOf(value));
                    CharSequence step = list.getEntry();
                    list.setSummary(step != null ? step : getString(R.string.custom, value));
                } else if (preference instanceof SliderPreference slider) {
                    // The slider only accepts its own steps, adb any number.
                    int step = slider.getSliderIncrement();
                    slider.setValue(setting.min
                            + Math.round((value - setting.min) / (float) step) * step);
                    slider.setSummary(label(slider, value));
                }
            }
            TwoStatePreference reverse = findPreference("persist.opk.swipe.reverse");
            findPreference("persist.opk.swipe.shade").setSummary(
                    reverse.isChecked() ? R.string.shade_summary_reverse : R.string.shade_summary);

            // The edge of the trackpad scrolls.
            findPreference("scrolling").setEnabled(uses(SCROLL) || uses(TRACKPAD));
            findPreference("persist.opk.cursor.step").setEnabled(uses(CURSOR));
            findPreference("touchpad_gestures").setEnabled(uses(TRACKPAD));
            findPreference("persist.opk.trackpad.drag").setEnabled(uses(TRACKPAD));
        }

        private static boolean uses(int mode) {
            return MODE.read() == mode || SECOND.read() == mode;
        }

        private String label(SliderPreference slider, float value) {
            return slider.getKey().equals("persist.opk.swipe.speed")
                    ? getString(R.string.speed_value, value / 100)
                    : getString(R.string.brightness_value, (int) value);
        }
    }
}
