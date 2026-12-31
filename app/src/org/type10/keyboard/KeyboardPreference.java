// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.util.AttributeSet;

import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import java.util.Map;
import java.util.function.Consumer;

/** The drawn keyboard at the top of the overview. */
public class KeyboardPreference extends Preference {
    private Rows mRows;
    private Consumer<String> mClicked;
    private Map<String, KeyboardView.State> mStates;

    public KeyboardPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayoutResource(R.layout.keyboard);
    }

    void show(Rows rows, Consumer<String> clicked, Map<String, KeyboardView.State> states) {
        mRows = rows;
        mClicked = clicked;
        mStates = states;
        notifyChanged();
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        if (mRows != null) {
            KeyboardView keyboard = (KeyboardView) holder.itemView;
            keyboard.setRows(mRows, mClicked);
            keyboard.setStates(mStates);
        }
    }
}
