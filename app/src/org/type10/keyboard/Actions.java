// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import static org.type10.keyboard.KeyboardSettings.TAG;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.telecom.TelecomManager;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.widget.Toast;

import java.util.Set;
import java.util.regex.Pattern;

/** Does what a key is set to, on a thread of its own. */
final class Actions {
    /** Opens the page for a key: to choose something, or because an app is missing. */
    static final String EDIT = "org.opk.keyboard.EDIT";

    /** Received by the key handler: the light goes out when the process that lit it ends. */
    private static final String TORCH = "org.opk.keyboard.TORCH";

    /** A number without codes: those with * or # can change settings of the line. */
    private static final Pattern PLAIN_NUMBER = Pattern.compile("\\+?[0-9 ()./-]+");

    /** Answering must not turn into hanging up when somebody presses too often. */
    private static final long AFTER_ANSWER_MILLIS = 3000;
    /** How long the sensor may take to answer, and how often it is asked. */
    private static final long PROXIMITY_MILLIS = 500;
    private static final int PROXIMITY_ATTEMPTS = 2;
    /** The threshold that Android's own policy uses. */
    private static final float NEAR_CENTIMETRES = 5;

    private final Context mContext;
    private final Keys mKeys;
    private final Handler mHandler;
    private long mAnswered = -AFTER_ANSWER_MILLIS;

    Actions(Context context, Keys keys) {
        mContext = context;
        mKeys = keys;
        HandlerThread thread = new HandlerThread("actions");
        thread.start();
        mHandler = new Handler(thread.getLooper());
    }

    /**
     * Runs what a press is set to.
     *
     * @param press key and press, such as {@code M.long} or {@code 249.press}
     * @param fromHandler whether the key handler asks, which cannot know if a letter has a function
     */
    void post(String press, boolean fromHandler) {
        mHandler.post(() -> guard(() -> run(press, fromHandler)));
    }

    private static void guard(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            // An app that has just gone, or a service that refuses. The next press must work.
            Log.w(TAG, "Cannot run a shortcut", e);
        }
    }

    private void run(String call, boolean fromHandler) {
        String[] parts = call.split("\\.", 2);
        String key = Phone.isLetter(parts[0])
                ? parts[0]
                : mKeys.phone().withScanCode(Integer.parseInt(parts[0]));
        if (key == null) {
            mKeys.announce();
        } else if (parts[1].equals("down") || parts[1].equals("up")) {
            talk(key, parts[1].equals("down"));
        } else {
            for (Press press : Phone.presses(key)) {
                if (press.id.equals(parts[1])) {
                    run(key, press, fromHandler);
                }
            }
        }
    }

    private void run(String key, Press press, boolean fromHandler) {
        Action action = mKeys.action(key, press);
        if (Phone.isLetter(key)) {
            if (action == null || !mKeys.letters()) {
                return;
            }
        } else if (action == null) {
            // The table of the handler is older than the list.
            mKeys.announce();
            return;
        }
        if (!mContext.getSystemService(PowerManager.class).isInteractive()
                && !(mKeys.phone().isSide(key) && action.whenDark())) {
            return;
        }
        if (mContext.getSystemService(KeyguardManager.class).isKeyguardLocked()
                && !action.whenLocked()) {
            return;
        }
        if (fromHandler && Phone.isLetter(key) && press == Press.LONG) {
            mContext.getSystemService(Vibrator.class).vibrate(
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH));
        }
        if (action instanceof Action.App app) {
            open(app, key, press);
        } else if (action instanceof Action.Contact contact) {
            show(contact);
        } else if (action instanceof Action.Do system) {
            run(system.name());
        }
    }

    private void open(Action.App app, String key, Press press) {
        LauncherActivityInfo found = Apps.find(mContext, app);
        if (found == null) {
            toast(R.string.not_installed);
            mContext.startActivity(new Intent(EDIT)
                    .setPackage(mContext.getPackageName())
                    .putExtra("key", key)
                    .putExtra("long", press == Press.LONG)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        ComponentName component = found.getComponentName();
        Set<String> locked = Apps.protectedApps(mContext);
        if (locked == null) {
            Log.w(TAG, "Not opened: the app may be protected");
        } else if (locked.contains(component.getPackageName())
                && mContext.getSystemService(KeyguardManager.class).isDeviceSecure()) {
            mContext.startActivity(UnlockActivity.intent(mContext, component, found.getUser())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else {
            launch(mContext, component, found.getUser());
        }
    }

    static void launch(Context context, ComponentName component, UserHandle user) {
        // Android asks about a work profile that is paused.
        context.getSystemService(LauncherApps.class)
                .startMainActivity(component, user, null, null);
    }

    private void show(Action.Contact contact) {
        String number = contact.number();
        boolean call = mKeys.call() && PLAIN_NUMBER.matcher(number).matches()
                && mContext.checkSelfPermission(Manifest.permission.CALL_PHONE)
                        == PackageManager.PERMISSION_GRANTED;
        if (call && isEmergency(mContext, number)) {
            toast(R.string.emergency_shown);
            call = false;
        }
        mContext.startActivity(new Intent(call ? Intent.ACTION_CALL : Intent.ACTION_DIAL,
                Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    static boolean isEmergency(Context context, String number) {
        try {
            return context.getSystemService(TelephonyManager.class)
                    .isEmergencyNumber(PhoneNumberUtils.stripSeparators(number));
        } catch (RuntimeException e) {
            // Unknown is treated as one: the number is then shown.
            Log.w(TAG, "Cannot check a number", e);
            return true;
        }
    }

    private void run(String name) {
        if (name.startsWith(Action.EXTRA)) {
            mContext.sendBroadcast(foreground(new Intent().setComponent(
                    ComponentName.unflattenFromString(name.substring(Action.EXTRA.length())))));
            return;
        }
        switch (SystemAction.of(name)) {
            // The handler lives in the process of Android itself.
            case TORCH -> mContext.sendBroadcast(
                    foreground(new Intent(TORCH).setPackage("android")));
            case LOCK -> press(KeyEvent.KEYCODE_LOCK);
            case SCREENSHOT -> press(KeyEvent.KEYCODE_SCREENSHOT);
            case NOTIFICATIONS -> press(KeyEvent.KEYCODE_NOTIFICATION);
            case HOME -> press(KeyEvent.KEYCODE_HOME);
            case BACK -> press(KeyEvent.KEYCODE_BACK);
            case RECENTS -> press(KeyEvent.KEYCODE_APP_SWITCH);
            case PHOTO -> press(KeyEvent.KEYCODE_CAMERA);
            case PLAY_PAUSE -> pressMedia(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            case NEXT -> pressMedia(KeyEvent.KEYCODE_MEDIA_NEXT);
            case SILENT -> ring(AudioManager.RINGER_MODE_SILENT, R.string.do_silent);
            case VIBRATE -> ring(AudioManager.RINGER_MODE_VIBRATE, R.string.do_vibrate);
            case ANSWER -> ifUncovered(() -> call(false, false), PROXIMITY_ATTEMPTS);
            case CALL -> ifUncovered(() -> call(true, false), PROXIMITY_ATTEMPTS);
            case CALL_OR_PHOTO -> ifUncovered(() -> call(true, true), PROXIMITY_ATTEMPTS);
            case EMERGENCY -> mContext.startActivity(mContext.getSystemService(TelecomManager.class)
                    .createLaunchEmergencyDialerIntent(null)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            case RECORD -> {
                Intent recording = AndroidKeys.recording(mContext);
                if (recording != null) {
                    mContext.sendBroadcast(foreground(recording));
                }
            }
        }
    }

    private static Intent foreground(Intent intent) {
        return intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
    }

    /** Presses a key that Android handles. */
    private void press(int keyCode) {
        InputManager input = mContext.getSystemService(InputManager.class);
        long now = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            input.injectInputEvent(
                    new KeyEvent(now, now, action, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD,
                            0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD),
                    InputManager.INJECT_INPUT_EVENT_MODE_ASYNC);
        }
    }

    /** Through the media session, so it also works with the display off. */
    private void pressMedia(int keyCode) {
        AudioManager audio = mContext.getSystemService(AudioManager.class);
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    }

    /** Sets a ringer mode as the volume panel does, or sound if it is set already. */
    private void ring(int mode, int message) {
        AudioManager audio = mContext.getSystemService(AudioManager.class);
        boolean on = audio.getRingerModeInternal() == mode;
        audio.setRingerModeInternal(on ? AudioManager.RINGER_MODE_NORMAL : mode);
        toast(on ? R.string.sound_on : message);
    }

    /**
     * Runs something unless the phone is in a pocket or at the ear. Without an answer of the sensor
     * nothing happens.
     *
     * @param attempts how often to ask. A sensor that is in use already, as during a call, reports
     *     its state only once, and not to an app that was idle until this press
     */
    private void ifUncovered(Runnable action, int attempts) {
        SensorManager sensors = mContext.getSystemService(SensorManager.class);
        Sensor proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        if (proximity == null) {
            action.run();
            return;
        }
        SensorEventListener listener = new SensorEventListener() {
            private boolean mDone;

            @Override
            public void onSensorChanged(SensorEvent event) {
                if (mDone) {
                    return;
                }
                mDone = true;
                sensors.unregisterListener(this);
                mHandler.removeCallbacksAndMessages(this);
                float distance = event.values[0];
                if (distance >= NEAR_CENTIMETRES || distance >= proximity.getMaximumRange()) {
                    guard(action);
                }
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        sensors.registerListener(listener, proximity, SensorManager.SENSOR_DELAY_NORMAL, mHandler);
        mHandler.postDelayed(() -> {
            sensors.unregisterListener(listener);
            if (attempts > 1) {
                guard(() -> ifUncovered(action, attempts - 1));
            }
        }, listener, PROXIMITY_MILLIS);
    }

    /** Answers a call. Otherwise ends one, or takes a photo if there is none, as asked for. */
    private void call(boolean end, boolean photo) {
        long now = SystemClock.uptimeMillis();
        if (now - mAnswered < AFTER_ANSWER_MILLIS) {
            return;
        }
        TelecomManager telecom = mContext.getSystemService(TelecomManager.class);
        if (telecom.isRinging()) {
            telecom.acceptRingingCall();
            mAnswered = now;
        } else if (end && !telecom.endCall() && photo) {
            press(KeyEvent.KEYCODE_CAMERA);
        }
    }

    private void talk(String key, boolean down) {
        String app = mKeys.pttPackage(key);
        if (app == null) {
            mKeys.announce();
            return;
        }
        for (String pair : mContext.getResources().getStringArray(R.array.opk_ptt_intents)) {
            mContext.sendBroadcast(foreground(
                    new Intent(pair.split(" ")[down ? 0 : 1]).setPackage(app)));
        }
    }

    private void toast(int message) {
        Toast.makeText(mContext, message, Toast.LENGTH_SHORT).show();
    }
}
