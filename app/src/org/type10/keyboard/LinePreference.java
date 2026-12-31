// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

/** A line for something that is set, with a cross that removes it. */
public class LinePreference extends Preference {
    private CharSequence mSpoken;
    private Runnable mRemove;

    public LinePreference(Context context) {
        this(context, null);
    }

    public LinePreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWidgetLayoutResource(R.layout.remove);
    }

    /** Without an action there is nothing to remove, and no cross. */
    void setRemove(CharSequence spoken, Runnable remove) {
        mSpoken = spoken;
        mRemove = remove;
        notifyChanged();
    }

    /** The key and, if there is one, the picture of what it does. */
    void setIcons(Drawable key, Drawable function) {
        float density = getContext().getResources().getDisplayMetrics().density;
        if (function == null) {
            // As high as the place for icons, so that it is not scaled.
            int space = (Math.round(40 * density) - key.getIntrinsicHeight()) / 2;
            setIcon(new InsetDrawable(key, 0, space, 0, space));
            return;
        }
        int icon = Math.round(36 * density);
        LayerDrawable both = new LayerDrawable(new Drawable[] {key, function});
        both.setLayerGravity(0, Gravity.START | Gravity.CENTER_VERTICAL);
        both.setLayerSize(0, key.getIntrinsicWidth(), key.getIntrinsicHeight());
        both.setLayerGravity(1, Gravity.START | Gravity.CENTER_VERTICAL);
        both.setLayerSize(1, icon, icon);
        both.setLayerInsetStart(1, key.getIntrinsicWidth() + Math.round(12 * density));
        setIcon(both);
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        ImageView icon = (ImageView) holder.findViewById(android.R.id.icon);
        // The style has room for one picture only.
        icon.setAdjustViewBounds(true);
        ViewGroup.LayoutParams params = icon.getLayoutParams();
        params.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        icon.setLayoutParams(params);
        ((LinearLayout) icon.getParent()).setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        View remove = holder.findViewById(R.id.remove);
        remove.setVisibility(mRemove == null ? View.GONE : View.VISIBLE);
        remove.setContentDescription(mSpoken);
        remove.setOnClickListener(mRemove == null ? null : view -> mRemove.run());
    }
}
