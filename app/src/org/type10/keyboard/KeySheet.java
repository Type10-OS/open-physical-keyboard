// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.preference.ListPreference;
import androidx.preference.Preference;

import com.android.settingslib.widget.FooterPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The functions of one key, over the overview or, for a letter held there, the home screen. */
public class KeySheet extends BottomSheetDialogFragment {
    /** Result for the page below, when a function has changed. */
    static final String CHANGED = "changed";

    private static final String KEY = "key", ASSIGN = "assign";

    /** With a press to assign, the sheet closes once that is done; otherwise it is null. */
    static KeySheet of(String key, Press assign) {
        Bundle arguments = new Bundle();
        arguments.putString(KEY, key);
        arguments.putSerializable(ASSIGN, assign);
        KeySheet sheet = new KeySheet();
        sheet.setArguments(arguments);
        return sheet;
    }

    private String key() {
        return requireArguments().getString(KEY);
    }

    private Press assign() {
        return requireArguments().getSerializable(ASSIGN, Press.class);
    }

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        BottomSheetDialog dialog = new BottomSheetDialog(requireContext(), R.style.Theme_Sheet);
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        Tap tap = new Tap(AndroidKeys.get(requireContext()));
        dialog.setOnKeyListener((d, code, event) -> {
            String key = tap.key(event);
            if (key != null && assign() == null && !key.equals(key())) {
                requireArguments().putString(KEY, key);
                showKey(requireView());
            }
            return false;
        });
        return dialog;
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle state) {
        return inflater.inflate(R.layout.sheet, container, false);
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        if (savedInstanceState == null) {
            getChildFragmentManager().beginTransaction().replace(R.id.page, new Page()).commitNow();
        }
        showKey(view);
    }

    private void showKey(View view) {
        String key = key();
        ((ImageView) view.findViewById(R.id.key)).setImageDrawable(
                new Face.Cap(requireContext(), Face.of(requireContext(), key)));
        ((TextView) view.findViewById(R.id.title)).setText(Names.key(requireContext(), key));
        ((TextView) view.findViewById(R.id.where)).setText(
                Phone.isLetter(key) ? R.string.letters_where
                        : key.equals("space") ? R.string.space_where : R.string.other_keys_where);
        if (getChildFragmentManager().findFragmentById(R.id.page) instanceof Page page) {
            page.show();
        }
    }

    @Override
    public void onDismiss(DialogInterface dialog) {
        super.onDismiss(dialog);
        if (getActivity() instanceof EditKey activity && !activity.isChangingConfigurations()) {
            activity.finish();
        }
    }

    public static class Page extends SettingsBasePreferenceFragment {
        private static final int SUGGESTIONS = 3;

        private Keys mKeys;
        private Looks mLooks;
        private ActivityResultLauncher<Intent> mChoose;
        /** Apps for the letter in mSuggestedFor, best first. */
        private List<Action.App> mSuggestions = List.of();
        private String mSuggestedFor;
        /** The press that the page for choosing was opened for. */
        private Press mChosen;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mKeys = AndroidKeys.get(requireContext());
            mLooks = new Looks(requireContext());
            mChoose = registerForActivityResult(new StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK) {
                    changed(mChosen == sheet().assign() ? mChosen : null);
                }
            });
            setPreferencesFromResource(R.xml.key, rootKey);
            findPreference("works_as").setOnPreferenceChangeListener((preference, value) -> {
                worksAs((String) value);
                return false;
            });
            findPreference("reset").setOnPreferenceClickListener(preference -> {
                mKeys.reset(sheet().key());
                changed(null);
                return true;
            });
            for (Press press : Press.values()) {
                findPreference(press.name()).setOnPreferenceClickListener(preference -> {
                    choose(press);
                    return true;
                });
            }
        }

        @Override
        public void onResume() {
            super.onResume();
            show();
        }

        private KeySheet sheet() {
            return (KeySheet) requireParentFragment();
        }

        private void choose(Press press) {
            mChosen = press;
            mChoose.launch(Choose.intent(requireContext(), sheet().key(), press));
        }

        private void worksAs(String as) {
            String key = sheet().key();
            if (as.equals("ptt")) {
                mChosen = null;
                mChoose.launch(Choose.intent(requireContext(), key, null));
            } else if (!as.equals(mKeys.worksAs(key))) {
                mKeys.setWorksAs(key, as, null);
                changed(null);
            }
        }

        /** After every change. A press that was to be assigned is done now. */
        private void changed(Press assigned) {
            if (!isAdded()) {
                return;
            }
            KeySheet sheet = sheet();
            String key = sheet.key();
            sheet.getParentFragmentManager().setFragmentResult(CHANGED, Bundle.EMPTY);
            Action action = assigned == null ? null : mKeys.action(key, assigned);
            if (action == null) {
                show();
                return;
            }
            Context context = requireContext().getApplicationContext();
            Runnable done = () -> {
                CharSequence label = mLooks.get(action).label();
                String text = !(action instanceof Action.App) ? context.getString(
                        R.string.press_and_action,
                        Names.keyAndPress(context, key, assigned), label)
                        : context.getString(assigned == Press.LONG ? R.string.set_long
                                : R.string.set_short, key, label);
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
                if (sheet.isAdded()) {
                    sheet.dismissAllowingStateLoss();
                }
            };
            if (!mLooks.load(List.of(action), done)) {
                done.run();
            }
        }

        /** Shows the key, as soon as the names and pictures of its functions are there. */
        void show() {
            if (!isAdded()) {
                return;
            }
            String key = sheet().key();
            if (Phone.isLetter(key) && !key.equals(mSuggestedFor)) {
                suggest(key);
            }
            Set<Action> actions = new HashSet<>();
            for (Press press : Press.values()) {
                actions.add(mKeys.action(key, press));
            }
            actions.add(Looks.pttApp(mKeys, key));
            actions.remove(null);
            if (!mLooks.load(actions, this::show)) {
                draw(key);
            }
        }

        private void draw(String key) {
            boolean itself = mKeys.defaultOf(key) == null
                    || mKeys.defaultOf(key).equals(mKeys.worksAs(key));
            for (Press press : Press.values()) {
                Action action = mKeys.action(key, press);
                LinePreference line = findPreference(press.name());
                line.setVisible(action != null || itself && mKeys.canSet(key, press));
                line.setIcon(action == null ? null : mLooks.get(action).icon(requireContext()));
                line.setSummary(action == null ? getString(R.string.not_set)
                        : mLooks.get(action).label());
                line.setRemove(getString(R.string.remove, line.getSummary(),
                        Names.keyAndPress(requireContext(), key, press)),
                        action == null ? null : () -> remove(key, press));
            }
            findPreference("reset").setVisible(mKeys.canReset(key) && !Phone.isLetter(key));
            drawWorksAs(key);
            drawNotes(key);
            drawSuggestions(key);
        }

        private void remove(String key, Press press) {
            mKeys.set(key, press, null);
            changed(null);
            Messages.removed(sheet().requireView(), mKeys, () -> changed(null));
        }

        private void drawWorksAs(String key) {
            ListPreference list = findPreference("works_as");
            List<String> values = mKeys.choices(key).stream()
                    .filter(as -> mKeys.canWorkAs(key, as) || as.equals(mKeys.worksAs(key)))
                    .toList();
            list.setVisible(!values.isEmpty());
            if (values.isEmpty()) {
                return;
            }
            String own = mKeys.defaultOf(key);
            list.setEntries(values.stream().map(as -> as.equals(own)
                    ? getString(R.string.works_as_default, Names.worksAs(requireContext(), as))
                    : Names.worksAs(requireContext(), as)).toArray(String[]::new));
            list.setEntryValues(values.toArray(String[]::new));
            String as = mKeys.worksAs(key);
            list.setValue(as);
            Action.App app = Looks.pttApp(mKeys, key);
            list.setSummary(app == null ? Names.worksAs(requireContext(), as)
                    : getString(R.string.works_as_app, getString(R.string.as_ptt),
                            mLooks.get(app).label()));
            // The only choice is what the key is already.
            list.setEnabled(values.size() > 1);
        }

        private void drawNotes(String key) {
            List<String> notes = new ArrayList<>();
            String as = mKeys.worksAs(key);
            String own = mKeys.defaultOf(key);
            if (key.equals("space")) {
                notes.add(getString(R.string.note_space));
            } else if (own != null && own.equals(as)) {
                boolean free = mKeys.canSet(key, Press.LONG);
                if (free && own.equals("shift")) {
                    notes.add(getString(R.string.note_shift));
                } else if (free && (own.equals("alt") || own.equals("sym"))) {
                    notes.add(getString(R.string.note_symbols));
                }
            } else if (as != null) {
                int note = switch (as) {
                    case "ctrl" -> R.string.note_ctrl;
                    case "action" -> R.string.note_action;
                    case "shortcut" -> R.string.note_shortcut;
                    case "ptt" -> R.string.note_ptt;
                    default -> 0;
                };
                if (note != 0) {
                    notes.add(getString(note));
                }
            }
            if (key.equals("fn") && KeyboardSettings.fnSwitches()) {
                notes.add(getString(R.string.note_fn));
            } else if (key.equals("side") && KeyboardSettings.sideSwitches()) {
                notes.add(getString(R.string.note_side));
            }
            if (own != null && !mKeys.canRemap()) {
                notes.add(getString(R.string.note_user));
            } else if (own != null && mKeys.choices(key).stream()
                    .anyMatch(choice -> !mKeys.canWorkAs(key, choice))) {
                notes.add(getString(R.string.note_last, Names.worksAs(requireContext(), as)));
            }
            FooterPreference note = findPreference("note");
            note.setIconVisibility(View.GONE);
            note.setVisible(!notes.isEmpty());
            note.setTitle(String.join("\n", notes));
        }

        /** The press that a suggestion is for, or null if both are set. */
        private Press suggestedPress(String key) {
            if (!Phone.isLetter(key)) {
                return null;
            }
            Press assign = sheet().assign();
            return assign != null ? assign : mKeys.action(key, Press.SHORT) == null ? Press.SHORT
                    : mKeys.action(key, Press.LONG) == null ? Press.LONG : null;
        }

        private void suggest(String key) {
            mSuggestedFor = key;
            mSuggestions = List.of();
            Context context = requireContext();
            Looks.BACKGROUND.execute(() -> {
                String letter = key.toLowerCase(Locale.ROOT);
                List<Action.App> first = new ArrayList<>();
                List<Action.App> other = new ArrayList<>();
                for (Apps.App app : Apps.list(context)) {
                    if (app.label().toLowerCase(Locale.ROOT).startsWith(letter)) {
                        first.add(app.action());
                    } else if (Search.matches(letter, app.label())) {
                        other.add(app.action());
                    }
                }
                first.addAll(other);
                // Two more, because those that the key has already are left out.
                List<Action.App> best = List.copyOf(
                        first.subList(0, Math.min(SUGGESTIONS + 2, first.size())));
                Looks.MAIN.post(() -> {
                    Runnable done = () -> {
                        if (isAdded() && key.equals(sheet().key())) {
                            mSuggestions = best;
                            drawSuggestions(key);
                        }
                    };
                    if (!mLooks.load(best, done)) {
                        done.run();
                    }
                });
            });
        }

        private void drawSuggestions(String key) {
            Press press = suggestedPress(key);
            Preference group = findPreference("suggestions");
            List<Action.App> apps = mSuggestions.stream()
                    .filter(app -> !app.equals(mKeys.action(key, Press.SHORT))
                            && !app.equals(mKeys.action(key, Press.LONG)))
                    .limit(SUGGESTIONS).toList();
            group.setVisible(press != null && !apps.isEmpty());
            if (!group.isVisible()) {
                return;
            }
            group.setTitle(press == Press.LONG ? R.string.suggestions_long
                    : R.string.suggestions_short);
            List<TilesPreference.Tile> tiles = new ArrayList<>();
            for (Action.App app : apps) {
                Looks.Look look = mLooks.get(app);
                tiles.add(new TilesPreference.Tile(look.label(), look.icon(requireContext()),
                        () -> {
                            mKeys.set(key, press, app);
                            changed(sheet().assign());
                        }));
            }
            Looks.Look all = Looks.all(requireContext());
            tiles.add(new TilesPreference.Tile(all.label(), all.icon(requireContext()),
                    () -> choose(press)));
            // Enter then takes the first.
            ((TilesPreference) findPreference("tiles")).setTiles(tiles, sheet().assign() != null);
        }
    }
}
