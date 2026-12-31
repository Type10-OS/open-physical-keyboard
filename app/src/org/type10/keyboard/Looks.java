// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Names and pictures of actions. Those of apps are read on a thread of its own. */
final class Looks {
    record Look(CharSequence label, Bitmap picture) {
        /** A new one each time, because a drawable has only one place. */
        Drawable icon(Context context) {
            return new BitmapDrawable(context.getResources(), picture);
        }
    }

    /** For everything the pages must not do on the main thread. */
    static final ExecutorService BACKGROUND = Executors.newSingleThreadExecutor();
    static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Context mContext;
    private final Map<Action, Look> mLooks = new HashMap<>();

    /** The context decides about the theme, so each page has its own. */
    Looks(Context context) {
        mContext = context;
    }

    /**
     * False if all of them are known. Otherwise reads the others and then runs done on the main
     * thread.
     */
    boolean load(Collection<? extends Action> actions, Runnable done) {
        Set<Action> missing = new HashSet<>(actions);
        missing.removeAll(mLooks.keySet());
        if (missing.isEmpty()) {
            return false;
        }
        BACKGROUND.execute(() -> {
            Map<Action, Look> looks = new HashMap<>();
            for (Action action : missing) {
                looks.put(action, read(mContext, action));
            }
            MAIN.post(() -> {
                mLooks.putAll(looks);
                done.run();
            });
        });
        return true;
    }

    /** Apps may have changed. */
    void clear() {
        mLooks.clear();
    }

    Look get(Action action) {
        return mLooks.get(action);
    }

    /** The app of a push-to-talk key as an action, for its name and picture; or null. */
    static Action.App pttApp(Keys keys, String key) {
        return "ptt".equals(keys.worksAs(key)) && keys.pttPackage(key) != null
                ? new Action.App(keys.pttPackage(key), false) : null;
    }

    private static Look read(Context context, Action action) {
        if (action instanceof Action.App app) {
            LauncherActivityInfo info = Apps.find(context, app);
            return info != null ? app(context, info) : missing(context);
        }
        if (action instanceof Action.Contact contact) {
            return look(context, contact.name(), disc(context, R.drawable.ic_call));
        }
        return function(context, ((Action.Do) action).name());
    }

    static Look function(Context context, String name) {
        Names.Function function = Names.action(name);
        if (function != null) {
            return look(context, context.getString(function.label()),
                    disc(context, function.icon()));
        }
        PackageManager packages = context.getPackageManager();
        ComponentName receiver = name.startsWith(Action.EXTRA) ? ComponentName.unflattenFromString(
                name.substring(Action.EXTRA.length())) : null;
        if (receiver != null) {
            try {
                ActivityInfo info = packages.getReceiverInfo(receiver, 0);
                Drawable icon = info.loadUnbadgedIcon(packages);
                return look(context, info.loadLabel(packages), info.icon == 0 ? icon
                        : disc(context, icon.mutate()));
            } catch (PackageManager.NameNotFoundException e) {
                // Not on this phone.
            }
        }
        return missing(context);
    }

    static Look app(Context context, LauncherActivityInfo info) {
        return look(context, info.getLabel(), info.getBadgedIcon(0));
    }

    private static Look missing(Context context) {
        return look(context, context.getString(R.string.not_installed),
                context.getPackageManager().getDefaultActivityIcon());
    }

    private static Look look(Context context, CharSequence label, Drawable icon) {
        int size = size(context);
        Bitmap picture = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, size, size);
        icon.draw(new Canvas(picture));
        return new Look(label, picture);
    }

    private static int size(Context context) {
        return Math.round(48 * context.getResources().getDisplayMetrics().density);
    }

    /** The list of all apps, which is no action. */
    static Look all(Context context) {
        return look(context, context.getString(R.string.all), disc(context, R.drawable.ic_apps));
    }

    private static Drawable disc(Context context, int icon) {
        return disc(context, context.getDrawable(icon).mutate());
    }

    /** White on a disc, as large as the icon of an app. */
    private static Drawable disc(Context context, Drawable icon) {
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(context.getColor(R.color.action_disc));
        icon.setTint(context.getColor(android.R.color.white));
        LayerDrawable layers = new LayerDrawable(new Drawable[] {disc, icon});
        int size = size(context);
        layers.setLayerSize(0, size, size);
        layers.setLayerSize(1, size * 6 / 10, size * 6 / 10);
        layers.setLayerGravity(1, Gravity.CENTER);
        return layers;
    }
}
