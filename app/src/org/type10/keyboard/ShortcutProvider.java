// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;

import java.util.ArrayList;

/**
 * Tells the home app which letters open which apps, and runs shortcuts for it and for the key
 * handler, see docs/shortcuts.md. Nobody else may ask: the list says which apps are installed.
 */
public class ShortcutProvider extends ContentProvider {
    static final Uri LETTERS = Uri.parse("content://org.opk.keyboard.shortcuts/letters");

    private Actions mActions;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
            String sortOrder) {
        checkCaller();
        if (!LETTERS.equals(uri)) {
            return null;
        }
        Shortcuts shortcuts = AndroidKeys.get(getContext()).shortcuts();
        MatrixCursor rows =
                new MatrixCursor(new String[] {"letter", "long", "component", "work"});
        if (shortcuts.letters()) {
            shortcuts.actions().forEach((key, presses) -> {
                if (Phone.isLetter(key)) {
                    presses.forEach((press, action) -> {
                        Action.App app = action instanceof Action.App a ? a : null;
                        rows.addRow(new Object[] {key, press == Press.LONG ? 1 : 0,
                                app != null ? app.component() : null,
                                app != null && app.work() ? 1 : 0});
                    });
                }
            });
        }
        Bundle options = new Bundle();
        options.putBoolean("enabled", shortcuts.letters());
        options.putBoolean("search", shortcuts.search());
        rows.setExtras(options);
        return rows;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        checkCaller();
        boolean fromHandler = isSystem(Binder.getCallingUid());
        // The home app has the letters only: other keys can answer calls behind the lock screen.
        if (method.equals("run") && arg != null
                && (fromHandler || Phone.isLetter(arg.split("\\.", 2)[0]))) {
            actions().post(arg, fromHandler);
        }
        return null;
    }

    private synchronized Actions actions() {
        if (mActions == null) {
            Context context = getContext();
            mActions = new Actions(context, AndroidKeys.get(context));
        }
        return mActions;
    }

    private void checkCaller() {
        int uid = Binder.getCallingUid();
        if (uid != Process.myUid() && !isSystem(uid) && uid != homeUid()) {
            throw new SecurityException("Only for the home app");
        }
    }

    private static boolean isSystem(int uid) {
        return UserHandle.getAppId(uid) == Process.SYSTEM_UID;
    }

    private int homeUid() {
        PackageManager packages = getContext().getPackageManager();
        ComponentName home = packages.getHomeActivities(new ArrayList<>());
        try {
            return home != null
                    ? packages.getPackageUid(home.getPackageName(), 0) : Process.INVALID_UID;
        } catch (NameNotFoundException e) {
            return Process.INVALID_UID;
        }
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
