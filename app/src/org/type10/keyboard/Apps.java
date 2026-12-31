// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.database.Cursor;
import android.net.Uri;
import android.os.RemoteException;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.Log;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The apps that open from a launcher, also those of the work profile. */
final class Apps {
    /** Offered by the launcher, see patches/packages/apps/Launcher3. */
    private static final Uri TRUST = Uri.parse("content://com.android.launcher3.trust/apps");
    private static final String PACKAGE = "package", HIDDEN = "hidden", PROTECTED = "protected";

    record App(Action.App action, String label, LauncherActivityInfo info) {}

    private Apps() {}

    /** All that can be chosen, sorted by name. Not for the main thread. */
    static List<App> list(Context context) {
        LauncherApps launcher = context.getSystemService(LauncherApps.class);
        Set<String> hidden = marked(context, HIDDEN);
        List<App> apps = new ArrayList<>();
        for (boolean work : new boolean[] {false, true}) {
            UserHandle user = user(context, work);
            if (user == null) {
                continue;
            }
            for (LauncherActivityInfo info : launcher.getActivityList(null, user)) {
                if (hidden == null || !hidden.contains(info.getComponentName().getPackageName())) {
                    apps.add(new App(new Action.App(
                            info.getComponentName().flattenToShortString(), work),
                            info.getLabel().toString(), info));
                }
            }
        }
        apps.sort(Comparator.comparing(App::label, Collator.getInstance()));
        return apps;
    }

    /**
     * The activity, or the first of the app if an update has renamed it, or if only the package is
     * given. Null if the app or its profile is gone.
     */
    static LauncherActivityInfo find(Context context, Action.App app) {
        UserHandle user = user(context, app.work());
        if (user == null) {
            return null;
        }
        ComponentName name = ComponentName.unflattenFromString(app.component());
        List<LauncherActivityInfo> activities =
                context.getSystemService(LauncherApps.class).getActivityList(
                        name != null ? name.getPackageName() : app.component(), user);
        for (LauncherActivityInfo activity : activities) {
            if (activity.getComponentName().equals(name)) {
                return activity;
            }
        }
        return activities.isEmpty() ? null : activities.get(0);
    }

    /** The user of this process or its work profile, which may be missing. */
    private static UserHandle user(Context context, boolean work) {
        if (!work) {
            return context.getUser();
        }
        UserManager users = context.getSystemService(UserManager.class);
        for (UserHandle profile : users.getUserProfiles()) {
            if (users.isManagedProfile(profile.getIdentifier())) {
                return profile;
            }
        }
        return null;
    }

    /** Apps for which the launcher asks for the PIN. Null if it has such a list but fails. */
    static Set<String> protectedApps(Context context) {
        return marked(context, PROTECTED);
    }

    private static Set<String> marked(Context context, String column) {
        Set<String> apps = new HashSet<>();
        if (context.getPackageManager().resolveContentProvider(TRUST.getAuthority(), 0) == null) {
            return apps;
        }
        try (ContentProviderClient launcher =
                context.getContentResolver().acquireUnstableContentProviderClient(TRUST);
                Cursor rows = launcher == null
                        ? null : launcher.query(TRUST, null, null, null, null)) {
            if (rows == null) {
                return null;
            }
            int name = rows.getColumnIndexOrThrow(PACKAGE);
            int mark = rows.getColumnIndexOrThrow(column);
            while (rows.moveToNext()) {
                if (rows.getInt(mark) != 0) {
                    apps.add(rows.getString(name));
                }
            }
            return apps;
        } catch (RemoteException | RuntimeException e) {
            Log.w(KeyboardSettings.TAG, "No answer from the launcher", e);
            return null;
        }
    }
}
