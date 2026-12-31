// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;

import com.google.android.material.snackbar.Snackbar;

/** A short message at the bottom of a page, with a way back. */
final class Messages {
    private Messages() {}

    static void removed(View page, Keys keys, Runnable undone) {
        Context context = new ContextThemeWrapper(page.getContext(),
                com.google.android.material.R.style.Theme_Material3_DayNight);
        Snackbar.make(context, page, context.getString(R.string.removed), Snackbar.LENGTH_LONG)
                .setBackgroundTint(context.getColor(com.android.settingslib.widget.theme.R.color
                        .settingslib_materialColorSurfaceInverse))
                .setTextColor(context.getColor(com.android.settingslib.widget.theme.R.color
                        .settingslib_materialColorOnSurfaceInverse))
                .setActionTextColor(context.getColor(com.android.settingslib.widget.theme.R.color
                        .settingslib_materialColorPrimaryInverse))
                .setAction(R.string.undo, view -> {
                    if (keys.canUndo()) {
                        keys.undo();
                        undone.run();
                    }
                }).show();
    }
}
