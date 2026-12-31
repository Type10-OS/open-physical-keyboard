// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument;
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument;
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission;
import androidx.preference.ListPreference;
import androidx.preference.PreferenceGroup;
import androidx.preference.TwoStatePreference;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The keyboard, what its keys do, and the way to all other settings of it. */
public class Overview extends CollapsingToolbarBaseActivity {
    /** Page of LineageOS for Home, Back and the programmable key. */
    private static final String BUTTONS = "org.lineageos.lineageparts.BUTTON_SETTINGS";
    /** Declared by a home app that opens letter shortcuts. */
    private static final String LETTERS = "org.opk.keyboard.letters";

    private Search mSearch;
    private Tap mTap;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mTap = new Tap(AndroidKeys.get(this));
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new Page())
                    .commit();
        }
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            AndroidKeys.get(this).forgetUndo();
        }
        super.onDestroy();
    }

    private Page page() {
        return (Page) getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        mSearch = new Search(this, menu, text -> page().search(text), () -> {});
        menu.add(Menu.NONE, R.string.undo, Menu.NONE, R.string.undo);
        menu.add(Menu.NONE, R.string.export, Menu.NONE, R.string.export);
        menu.add(Menu.NONE, R.string.import_, Menu.NONE, R.string.import_);
        menu.add(Menu.NONE, R.string.reset_all, Menu.NONE, R.string.reset_all);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(R.string.undo).setEnabled(AndroidKeys.get(this).canUndo());
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        return page().onMenu(item.getItemId()) || super.onOptionsItemSelected(item);
    }

    /** A key of the keyboard opens its sheet, as in the drawing. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        String key = mTap.key(event);
        if (key != null && (mSearch == null || !mSearch.isOpen())) {
            page().open(key);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    public static class Page extends SettingsBasePreferenceFragment {
        private static final String TYPE = "application/json";

        private final Map<String, LinePreference> mLines = new HashMap<>();
        private final ActivityResultLauncher<String> mExport =
                registerForActivityResult(new CreateDocument(TYPE), this::exportTo);
        // Few providers know the type of the file, so any can be chosen; it is checked when read.
        private final ActivityResultLauncher<String[]> mImport =
                registerForActivityResult(new OpenDocument(), this::readFrom);
        private final ActivityResultLauncher<String> mPermission =
                registerForActivityResult(new RequestPermission(), this::setCall);

        private Keys mKeys;
        private Looks mLooks;
        private Rows mRows;
        private String mText = "";

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mKeys = AndroidKeys.get(requireContext());
            mLooks = new Looks(requireContext());
            setPreferencesFromResource(R.xml.overview, rootKey);
            findPreference("swipes").setIntent(
                    new Intent(requireContext(), KeyboardSettings.class));
            findPreference("home_app").setIntent(new Intent(Settings.ACTION_HOME_SETTINGS));
            findPreference("buttons").setIntent(new Intent(BUTTONS));
            findPreference("letters_switch").setOnPreferenceChangeListener((preference, on) -> {
                mKeys.setLetters((Boolean) on);
                show();
                return true;
            });
            findPreference("free_letter").setOnPreferenceChangeListener((preference, value) -> {
                mKeys.setSearch(value.equals("1"));
                show();
                return true;
            });
            findPreference("contacts").setOnPreferenceChangeListener((preference, value) -> {
                if (value.equals("0")) {
                    setCall(false);
                } else if (requireContext().checkSelfPermission(Manifest.permission.CALL_PHONE)
                        == PackageManager.PERMISSION_GRANTED) {
                    setCall(true);
                } else {
                    mPermission.launch(Manifest.permission.CALL_PHONE);
                }
                return false;
            });
        }

        @Override
        public void onViewCreated(View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            getParentFragmentManager().setFragmentResultListener(KeySheet.CHANGED,
                    getViewLifecycleOwner(), (request, result) -> show());
        }

        @Override
        public void onResume() {
            super.onResume();
            // Another layout, other apps or another home app may be in use since the last time.
            mKeys.refresh();
            mLooks.clear();
            mRows = Rows.of(requireContext(), mKeys.phone());
            show();
        }

        void open(String key) {
            if (getParentFragmentManager().findFragmentByTag("sheet") == null) {
                KeySheet.of(key, null).show(getParentFragmentManager(), "sheet");
            }
        }

        private void setCall(boolean on) {
            mKeys.setCall(on);
            show();
        }

        /** Shows everything, as soon as the names and pictures of the functions are there. */
        private void show() {
            if (!isResumed()) {
                // onResume shows it.
                return;
            }
            Set<Action> actions = new HashSet<>();
            for (String key : Names.all(mKeys.phone())) {
                for (Press press : Press.values()) {
                    actions.add(mKeys.action(key, press));
                }
                actions.add(Looks.pttApp(mKeys, key));
            }
            actions.remove(null);
            if (!mLooks.load(actions, this::show)) {
                draw();
            }
        }

        private void draw() {
            drawKeyboard();
            drawLines();
            ((TwoStatePreference) findPreference("letters_switch")).setChecked(mKeys.letters());
            String shortcut = Names.all(mKeys.phone()).stream()
                    .filter(key -> "shortcut".equals(mKeys.worksAs(key))).findFirst().orElse(null);
            findPreference("letters_switch").setSummary(shortcut == null ? null : getString(
                    R.string.letters_anywhere, Names.key(requireContext(), shortcut)));
            showChoice("free_letter", mKeys.search());
            showChoice("contacts", mKeys.call());
            drawVisible();
        }

        private void showChoice(String name, boolean second) {
            ListPreference list = findPreference(name);
            list.setValue(second ? "1" : "0");
            list.setSummary(list.getEntry());
        }

        private void drawKeyboard() {
            Map<String, KeyboardView.State> states = new HashMap<>();
            for (String key : Names.all(mKeys.phone())) {
                states.put(key, state(key));
            }
            ((KeyboardPreference) findPreference("keyboard")).show(mRows, this::open, states);
        }

        private KeyboardView.State state(String key) {
            List<Drawable> icons = new ArrayList<>();
            List<String> spoken = new ArrayList<>();
            spoken.add(Names.key(requireContext(), key));
            for (Press press : Press.values()) {
                Action action = mKeys.action(key, press);
                if (action != null) {
                    icons.add(mLooks.get(action).icon(requireContext()));
                    spoken.add(getString(R.string.press_and_action,
                            getString(Names.press(press)), mLooks.get(action).label()));
                } else if (Phone.isLetter(key) && (press == Press.SHORT || press == Press.LONG)) {
                    // Keeps the place, so that left is always the short press.
                    icons.add(null);
                }
            }
            boolean set = spoken.size() > 1;
            String as = mKeys.worksAs(key);
            boolean changed = as != null && !as.equals(mKeys.defaultOf(key));
            if (changed) {
                spoken.add(getString(R.string.press_and_action, getString(R.string.works_as),
                        Names.worksAs(requireContext(), as)));
            } else if (!set) {
                spoken.add(getString(R.string.not_set));
            }
            Face face = changed ? Face.ofFunction(requireContext(), key, as)
                    : mRows.above().contains(key) && key.equals("side")
                            ? Face.text(getString(R.string.programmable))
                    : Face.of(requireContext(), key);
            return new KeyboardView.State(face, set || changed, icons, String.join(". ", spoken));
        }

        /**
         * One line for each function that is set; without a drawing also for each key that has
         * none. Lines that stay are kept, for the focus.
         */
        private void drawLines() {
            Set<String> gone = new HashSet<>(mLines.keySet());
            int order = 0;
            for (String key : Names.all(mKeys.phone())) {
                if (mRows.rows().isEmpty() && !Phone.isLetter(key) && !Tap.isChanged(mKeys, key)) {
                    line(key, key, ++order, Names.key(requireContext(), key),
                            getString(R.string.not_set), null, null, null);
                    gone.remove(key);
                    continue;
                }
                String as = mKeys.worksAs(key);
                String own = mKeys.defaultOf(key);
                if (own != null && !own.equals(as)) {
                    Action.App app = Looks.pttApp(mKeys, key);
                    String title = app == null ? Names.worksAs(requireContext(), as)
                            : getString(R.string.works_as_app, getString(R.string.as_ptt),
                                    mLooks.get(app).label());
                    String name = Names.key(requireContext(), key);
                    LinePreference line = line(key, key, ++order, title, name, name, null,
                            mKeys.canReset(key) ? () -> mKeys.reset(key) : null);
                    if (as.equals("shortcut")) {
                        line.setSummary(getString(R.string.shortcut_key, name));
                    }
                    gone.remove(key);
                }
                for (Press press : Press.values()) {
                    Action action = mKeys.action(key, press);
                    if (action != null) {
                        String name = key + "." + press;
                        Looks.Look look = mLooks.get(action);
                        String place = Names.keyAndPress(requireContext(), key, press);
                        line(name, key, ++order, look.label(), Phone.isLetter(key)
                                ? getString(Names.press(press)) : place, place,
                                look.icon(requireContext()), () -> mKeys.set(key, press, null));
                        gone.remove(name);
                    }
                }
            }
            for (String name : gone) {
                LinePreference line = mLines.remove(name);
                line.getParent().removePreference(line);
            }
        }

        private LinePreference line(String name, String key, int order, CharSequence title,
                CharSequence summary, String spoken, Drawable icon, Runnable remove) {
            LinePreference line = mLines.get(name);
            if (line == null) {
                line = new LinePreference(requireContext());
                line.setPersistent(false);
                line.setOnPreferenceClickListener(preference -> {
                    open(key);
                    return true;
                });
                mLines.put(name, line);
                line.setOrder(order);
                ((PreferenceGroup) findPreference(Phone.isLetter(key) ? "letters" : "other_keys"))
                        .addPreference(line);
            }
            line.setOrder(order);
            line.setTitle(title);
            line.setSummary(summary);
            line.setIcons(new Face.Cap(requireContext(), Face.of(requireContext(), key)), icon);
            line.setRemove(getString(R.string.remove, title, spoken),
                    remove == null ? null : () -> {
                        remove.run();
                        show();
                        Messages.removed(requireView(), mKeys, this::show);
                    });
            return line;
        }

        void search(String text) {
            mText = text;
            drawVisible();
        }

        /** Hides what does not apply, and in a search all but the lines that match. */
        private void drawVisible() {
            boolean all = mText.isEmpty();
            boolean letters = homeAppHasLetters();
            boolean letterLines = false;
            boolean otherLines = false;
            for (Map.Entry<String, LinePreference> entry : mLines.entrySet()) {
                LinePreference line = entry.getValue();
                String key = entry.getKey().split("\\.")[0];
                boolean match = all || Search.matches(mText, line.getTitle(), line.getSummary(),
                        Names.key(requireContext(), key));
                line.setVisible(match);
                if (Phone.isLetter(key)) {
                    letterLines |= match;
                } else {
                    otherLines |= match;
                }
            }
            boolean buttons = new Intent(BUTTONS)
                    .resolveActivity(requireContext().getPackageManager()) != null;
            findPreference("keyboard").setVisible(all && !mRows.rows().isEmpty());
            findPreference("no_drawing").setVisible(all && mRows.rows().isEmpty());
            findPreference("home_app").setVisible(all && !letters);
            findPreference("swipes").setVisible(all && (KeyboardSettings.has("input.touchpad")
                    || KeyboardSettings.has("backlight.node")));
            findPreference("letters").setVisible(letterLines || all && letters);
            // Without lines the switch only matters if it is off.
            findPreference("letters_switch").setVisible(all && (letterLines || !mKeys.letters()));
            findPreference("letters_empty").setVisible(all && !letterLines && mKeys.letters());
            findPreference("other_keys").setVisible(otherLines || all && buttons);
            findPreference("buttons").setVisible(all && buttons);
            findPreference("options").setVisible(all);
            findPreference("free_letter").setVisible(letters);
            findPreference("nothing_found").setVisible(!all && !letterLines && !otherLines);
        }

        private boolean homeAppHasLetters() {
            ResolveInfo home = requireContext().getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    PackageManager.MATCH_DEFAULT_ONLY | PackageManager.GET_META_DATA);
            if (home == null) {
                return false;
            }
            Bundle activity = home.activityInfo.metaData;
            Bundle application = home.activityInfo.applicationInfo.metaData;
            return activity != null && activity.containsKey(LETTERS)
                    || application != null && application.containsKey(LETTERS);
        }

        boolean onMenu(int item) {
            if (item == R.string.undo) {
                mKeys.undo();
                show();
            } else if (item == R.string.export) {
                if (mKeys.hasContacts()) {
                    new AlertDialog.Builder(requireContext()).setTitle(R.string.export_title)
                            .setMessage(R.string.export_contacts)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.export, (dialog, button) ->
                                    mExport.launch(getString(R.string.export_file)))
                            .show();
                } else {
                    mExport.launch(getString(R.string.export_file));
                }
            } else if (item == R.string.import_) {
                mImport.launch(new String[] {"*/*"});
            } else if (item == R.string.reset_all) {
                new AlertDialog.Builder(requireContext()).setTitle(R.string.reset_all_title)
                        .setMessage(R.string.reset_all_text)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.reset_all_button, (dialog, button) -> {
                            mKeys.resetAll();
                            show();
                        })
                        .show();
            } else {
                return false;
            }
            return true;
        }

        private void exportTo(Uri file) {
            if (file == null) {
                return;
            }
            Context context = requireContext().getApplicationContext();
            Looks.BACKGROUND.execute(() -> {
                try (OutputStream out = context.getContentResolver().openOutputStream(file, "wt")) {
                    mKeys.exportTo(out);
                } catch (IOException | RuntimeException e) {
                    Log.w(KeyboardSettings.TAG, "Export failed", e);
                    Looks.MAIN.post(() -> Toast.makeText(context, R.string.export_failed,
                            Toast.LENGTH_LONG).show());
                }
            });
        }

        private void readFrom(Uri file) {
            if (file == null) {
                return;
            }
            Context context = requireContext().getApplicationContext();
            Looks.BACKGROUND.execute(() -> {
                try (InputStream in = context.getContentResolver().openInputStream(file)) {
                    if (in == null) {
                        throw new FileNotFoundException();
                    }
                    Keys.Import read = mKeys.read(in);
                    Looks.MAIN.post(() -> {
                        if (isAdded()) {
                            ask(read);
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    Log.w(KeyboardSettings.TAG, "Import failed: " + e.getClass().getSimpleName());
                    int message = e instanceof Keys.BadFile bad && bad.newer
                            ? R.string.import_newer : R.string.import_bad;
                    Looks.MAIN.post(() -> Toast.makeText(context, message, Toast.LENGTH_LONG)
                            .show());
                }
            });
        }

        private void ask(Keys.Import file) {
            List<String> text = new ArrayList<>();
            text.add(getResources().getQuantityString(R.plurals.import_count, file.shortcuts(),
                    file.shortcuts()));
            if (file.leftOut() > 0) {
                text.add(getResources().getQuantityString(R.plurals.import_left_out,
                        file.leftOut(), file.leftOut()));
            }
            if (file.contacts()) {
                text.add(getString(R.string.import_contacts));
            }
            new AlertDialog.Builder(requireContext()).setTitle(R.string.import_title)
                    .setMessage(String.join(" ", text))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.import_, (dialog, button) -> {
                        mKeys.apply(file);
                        show();
                    })
                    .show();
        }
    }
}
