// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_INTENT_ACTION;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_INTENT_TARGET_CLASS;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_INTENT_TARGET_PACKAGE;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_KEY;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_KEYWORDS;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_SUMMARY_ON;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_TITLE;
import static android.provider.SearchIndexablesContract.INDEXABLES_RAW_COLUMNS;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.provider.SearchIndexablesProvider;

/** Lists the pages in the Settings search, which leaves out pages of other apps. */
public class SearchProvider extends SearchIndexablesProvider {
    /** One intent filter of each page, see AndroidManifest.xml. */
    private static final String OVERVIEW =
            "org.lineageos.settings.device.ADVANCED_KEYBOARD_SETTINGS";
    private static final String SWIPES =
            "android.service.quicksettings.action.QS_TILE_PREFERENCES";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryXmlResources(String[] projection) {
        return null;
    }

    @Override
    public Cursor queryRawData(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(INDEXABLES_RAW_COLUMNS);
        cursor.addRow(row("overview", R.string.overview, R.string.overview_summary,
                R.array.overview_keywords, OVERVIEW, Overview.class));
        if (KeyboardSettings.has("input.touchpad") || KeyboardSettings.has("backlight.node")) {
            cursor.addRow(row("keyboard_settings", R.string.title, R.string.summary,
                    R.array.keywords, SWIPES, KeyboardSettings.class));
        }
        return cursor;
    }

    private Object[] row(String key, int title, int summary, int keywords, String action,
            Class<?> page) {
        Context context = getContext();
        Object[] row = new Object[INDEXABLES_RAW_COLUMNS.length];
        row[COLUMN_INDEX_RAW_KEY] = key;
        row[COLUMN_INDEX_RAW_TITLE] = context.getString(title);
        row[COLUMN_INDEX_RAW_SUMMARY_ON] = context.getString(summary);
        row[COLUMN_INDEX_RAW_KEYWORDS] =
                String.join(", ", context.getResources().getStringArray(keywords));
        row[COLUMN_INDEX_RAW_INTENT_ACTION] = action;
        row[COLUMN_INDEX_RAW_INTENT_TARGET_PACKAGE] = context.getPackageName();
        row[COLUMN_INDEX_RAW_INTENT_TARGET_CLASS] = page.getName();
        return row;
    }

    @Override
    public Cursor queryNonIndexableKeys(String[] projection) {
        return null;
    }
}
