// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import java.util.List;

/** Apps side by side: suggestions for a letter, and the way to all of them. */
public class TilesPreference extends Preference {
    record Tile(CharSequence label, Drawable icon, Runnable clicked) {}

    private List<Tile> mTiles = List.of();
    private boolean mFocus;

    public TilesPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayoutResource(R.layout.tiles);
    }

    /** With focus, the first can be taken with Enter at once. */
    void setTiles(List<Tile> tiles, boolean focus) {
        mTiles = tiles;
        mFocus = focus;
        notifyChanged();
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        ViewGroup row = (ViewGroup) holder.itemView;
        row.removeAllViews();
        int size = Math.round(36 * getContext().getResources().getDisplayMetrics().density);
        for (Tile tile : mTiles) {
            TextView view = (TextView) LayoutInflater.from(getContext())
                    .inflate(R.layout.tile, row, false);
            view.setText(tile.label);
            tile.icon.setBounds(0, 0, size, size);
            view.setCompoundDrawables(null, tile.icon, null, null);
            view.setOnClickListener(v -> tile.clicked.run());
            row.addView(view);
        }
        if (mFocus && row.getChildCount() > 0) {
            mFocus = false;
            row.post(row.getChildAt(0)::requestFocus);
        }
    }
}
