// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.SearchView;

import java.util.Locale;
import java.util.function.Consumer;

/** The search in the bar of a page. */
final class Search {
    private final MenuItem mItem;
    private final SearchView mView;

    /** Passes on every change; the text is empty while the search is closed. */
    Search(Context context, Menu menu, Consumer<String> changed, Runnable enter) {
        mView = new SearchView(context);
        mView.setMaxWidth(Integer.MAX_VALUE);
        mView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextChange(String text) {
                changed.accept(text.trim().toLowerCase(Locale.getDefault()));
                return true;
            }

            @Override
            public boolean onQueryTextSubmit(String text) {
                enter.run();
                return true;
            }
        });
        mItem = menu.add(R.string.search).setIcon(R.drawable.ic_search).setActionView(mView)
                .setShowAsActionFlags(MenuItem.SHOW_AS_ACTION_ALWAYS
                        | MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW);
    }

    boolean isOpen() {
        return mItem.isActionViewExpanded();
    }

    /** Opens the search with the first character, for a page on which typing searches. */
    void start(int character) {
        mItem.expandActionView();
        mView.setQuery(String.valueOf((char) character), false);
    }

    /** Whether one of the texts has a word that begins with what was typed. */
    static boolean matches(String typed, CharSequence... texts) {
        for (CharSequence text : texts) {
            if (text != null && (" " + text.toString().toLowerCase(Locale.getDefault()))
                    .contains(" " + typed)) {
                return true;
            }
        }
        return false;
    }
}
