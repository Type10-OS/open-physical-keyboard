// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract.CommonDataKinds;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Chooses an app, an action or a contact for a press, or the app of a push-to-talk key. */
public class Choose extends CollapsingToolbarBaseActivity {
    private static final String KEY = "key", PRESS = "press", ACTIONS = "actions";

    private Search mSearch;

    /** Without a press: the app for push-to-talk. */
    static Intent intent(Context context, String key, Press press) {
        return new Intent(context, Choose.class).putExtra(KEY, key).putExtra(PRESS, press);
    }

    private String key() {
        return getIntent().getStringExtra(KEY);
    }

    private Press press() {
        return getIntent().getSerializableExtra(PRESS, Press.class);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(press() == null ? getString(R.string.works_as_app,
                Names.key(this, key()), getString(R.string.as_ptt))
                : Names.keyAndPress(this, key(), press()));
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new Page())
                    .commit();
        }
    }

    private Page page() {
        return (Page) getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        mSearch = new Search(this, menu, text -> page().search(text), () -> page().takeFirst());
        return true;
    }

    /** Typing searches at once. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int character = event.getUnicodeChar();
        if (mSearch != null && !mSearch.isOpen() && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0 && Character.isLetterOrDigit(character)) {
            mSearch.start(character);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    public static class Page extends SettingsBasePreferenceFragment {
        /** What the search looks at, and what a tap does. */
        private record Entry(Preference preference, Runnable clicked) {}

        private final Map<Preference, Boolean> mShown = new HashMap<>();
        private Keys mKeys;
        private List<Entry> mEntries = List.of();
        private Preference mNothing;
        private ActivityResultLauncher<Intent> mActions;
        private ActivityResultLauncher<Intent> mContact;
        private String mText = "";

        private Choose choose() {
            return (Choose) requireActivity();
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            Context context = requireContext();
            mKeys = AndroidKeys.get(context);
            mActions = registerForActivityResult(new StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK) {
                    done();
                }
            });
            mContact = registerForActivityResult(new StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    readContact(result.getData().getData());
                }
            });
            PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
            setPreferenceScreen(screen);
            mNothing = new Preference(context);
            mNothing.setTitle(R.string.nothing_found);
            mNothing.setSelectable(false);
            mNothing.setVisible(false);
            screen.addPreference(mNothing);
            Press press = choose().press();
            if (choose().getIntent().getBooleanExtra(ACTIONS, false)) {
                mEntries = addActions(screen, true);
                return;
            }
            if (press != null) {
                add(screen, getString(R.string.actions), () -> mActions.launch(
                        intent(context, choose().key(), press).putExtra(ACTIONS, true)));
                // A short press of a letter happens by mistake, and must not reach a person.
                Intent contacts =
                        new Intent(Intent.ACTION_PICK, CommonDataKinds.Phone.CONTENT_URI);
                if ((press == Press.LONG || press == Press.DOUBLE)
                        && contacts.resolveActivity(context.getPackageManager()) != null) {
                    add(screen, getString(R.string.contact), () -> mContact.launch(contacts));
                }
            }
            Looks.BACKGROUND.execute(() -> {
                List<Apps.App> apps = Apps.list(context);
                Looks.MAIN.post(() -> {
                    if (isAdded()) {
                        addApps(screen, apps);
                    }
                });
            });
        }

        private void addApps(PreferenceScreen screen, List<Apps.App> apps) {
            List<Entry> entries = new ArrayList<>();
            String key = choose().key();
            PreferenceCategory suggested = Phone.isLetter(key)
                    ? group(screen, getString(R.string.suggestions)) : null;
            PreferenceCategory all = group(screen, getString(R.string.all_apps));
            Map<Preference, Apps.App> icons = new LinkedHashMap<>();
            boolean ptt = choose().press() == null;
            for (Apps.App app : apps) {
                if (ptt && app.action().work()) {
                    // The key handler sends to apps of the user only.
                    continue;
                }
                Runnable choose = () -> set(app.action());
                if (suggested != null && Search.matches(
                        key.toLowerCase(Locale.ROOT), app.label())) {
                    Preference line = add(suggested, app.label(), choose);
                    icons.put(line, app);
                }
                Preference line = add(all, app.label(), choose);
                icons.put(line, app);
                entries.add(new Entry(line, choose));
            }
            if (suggested != null) {
                suggested.setVisible(suggested.getPreferenceCount() > 0);
            }
            if (!ptt) {
                entries.addAll(addActions(screen, false));
            }
            for (int i = 0; i < screen.getPreferenceCount(); i++) {
                mShown.put(screen.getPreference(i), screen.getPreference(i).isVisible());
            }
            mEntries = entries;
            search(mText);
            Context context = requireContext();
            Map<Action, String> keys = keysOfApps();
            Looks.BACKGROUND.execute(() -> icons.forEach((line, app) -> {
                Looks.Look look = Looks.app(context, app.info());
                Looks.MAIN.post(() -> {
                    line.setIcon(look.icon(context));
                    line.setSummary(keys.get(app.action()));
                });
            }));
        }

        /** Where an app is set already: "M key, long press". */
        private Map<Action, String> keysOfApps() {
            Map<Action, String> keys = new HashMap<>();
            for (String key : Names.all(mKeys.phone())) {
                for (Press press : Press.values()) {
                    Action action = mKeys.action(key, press);
                    if (action != null) {
                        keys.putIfAbsent(action, Names.keyAndPress(requireContext(), key, press));
                    }
                }
            }
            return keys;
        }

        /** In groups, or as one group that only the search shows. */
        private List<Entry> addActions(PreferenceScreen screen, boolean groups) {
            List<Entry> entries = new ArrayList<>();
            Map<Integer, PreferenceCategory> categories = new HashMap<>();
            for (String name : mKeys.actions()) {
                Names.Function function = Names.action(name);
                int title = !groups ? R.string.actions
                        : function == null ? R.string.group_more : function.group();
                PreferenceCategory category = categories.computeIfAbsent(title,
                        t -> group(screen, getString(t)));
                category.setVisible(groups);
                Looks.Look look = Looks.function(requireContext(), name);
                Runnable choose = () -> set(new Action.Do(name));
                Preference line = add(category, look.label(), choose);
                line.setIcon(look.icon(requireContext()));
                if (function != null && function.summary() != 0) {
                    line.setSummary(function.summary());
                }
                entries.add(new Entry(line, choose));
            }
            for (PreferenceCategory category : categories.values()) {
                mShown.put(category, category.isVisible());
            }
            return entries;
        }

        private PreferenceCategory group(PreferenceScreen screen, CharSequence title) {
            PreferenceCategory group = new PreferenceCategory(requireContext());
            group.setTitle(title);
            screen.addPreference(group);
            return group;
        }

        private Preference add(PreferenceGroup group, CharSequence title, Runnable clicked) {
            Preference line = new Preference(requireContext());
            line.setTitle(title);
            line.setPersistent(false);
            line.setOnPreferenceClickListener(p -> {
                clicked.run();
                return true;
            });
            group.addPreference(line);
            return line;
        }

        /** Shows the apps and actions that match, or everything as before without a text. */
        void search(String text) {
            mText = text;
            Map<PreferenceGroup, Boolean> found = new HashMap<>();
            for (Entry entry : mEntries) {
                Preference line = entry.preference;
                boolean match = text.isEmpty() || Search.matches(text, line.getTitle());
                line.setVisible(match);
                found.merge(line.getParent(), match, Boolean::logicalOr);
            }
            mShown.forEach((group, shown) -> group.setVisible(text.isEmpty() ? shown
                    : found.getOrDefault(group, false)));
            mNothing.setVisible(!text.isEmpty() && !found.containsValue(true)
                    && !mEntries.isEmpty());
        }

        void takeFirst() {
            for (Entry entry : mEntries) {
                if (!mText.isEmpty() && entry.preference.isVisible()) {
                    entry.clicked.run();
                    return;
                }
            }
        }

        private void set(Action action) {
            Press press = choose().press();
            if (press == null) {
                mKeys.setWorksAs(choose().key(), "ptt", ComponentName.unflattenFromString(
                        ((Action.App) action).component()).getPackageName());
            } else {
                mKeys.set(choose().key(), press, action);
            }
            done();
        }

        private void done() {
            choose().setResult(Activity.RESULT_OK);
            choose().finish();
        }

        /** The page may read the chosen number once, without access to the contacts. */
        private void readContact(Uri uri) {
            Context context = requireContext().getApplicationContext();
            Looks.BACKGROUND.execute(() -> {
                try (Cursor cursor = context.getContentResolver().query(uri,
                        new String[] {CommonDataKinds.Phone.DISPLAY_NAME,
                                CommonDataKinds.Phone.NUMBER}, null, null, null)) {
                    if (cursor == null || !cursor.moveToFirst() || cursor.isNull(1)) {
                        return;
                    }
                    String number = cursor.getString(1);
                    String name = cursor.isNull(0) ? number : cursor.getString(0);
                    boolean emergency = Actions.isEmergency(context, number);
                    Looks.MAIN.post(() -> {
                        if (!isAdded()) {
                            return;
                        }
                        if (emergency && mKeys.call()) {
                            Toast.makeText(context, R.string.emergency_shown, Toast.LENGTH_LONG)
                                    .show();
                        }
                        set(new Action.Contact(name, number));
                    });
                } catch (RuntimeException e) {
                    // Another app answers here. The page stays, so the user can choose again.
                    Log.w(KeyboardSettings.TAG, "Cannot read the contact", e);
                }
            });
        }
    }
}
