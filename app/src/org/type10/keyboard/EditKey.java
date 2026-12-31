// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.res.Resources;
import android.os.Bundle;

import androidx.fragment.app.FragmentActivity;

import com.android.settingslib.widget.SettingsThemeHelper;

/**
 * The sheet of one key over another app. The home app opens it for a letter that is held and free.
 * It changes nothing by itself.
 */
public class EditKey extends FragmentActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String key = getIntent().getStringExtra("key");
        if (key == null || !AndroidKeys.get(this).phone().has(key)) {
            finish();
        } else if (savedInstanceState == null) {
            Press press = !Phone.isLetter(key) ? null
                    : getIntent().getBooleanExtra("long", false) ? Press.LONG : Press.SHORT;
            KeySheet.of(key, press).show(getSupportFragmentManager(), "sheet");
        }
    }

    /** As in CollapsingToolbarBaseActivity, which has a bar and cannot be used here. */
    @Override
    public Resources.Theme getTheme() {
        Resources.Theme theme = super.getTheme();
        if (SettingsThemeHelper.isExpressiveTheme(this)) {
            theme.applyStyle(R.style.Theme_EditKey_Expressive, true);
        }
        return theme;
    }
}
