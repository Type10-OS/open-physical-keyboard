// SPDX-License-Identifier: MIT

package org.opk.keyhandler;

import android.Manifest;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.UserManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Slog;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import com.android.internal.os.BackgroundThread;
import com.android.internal.os.DeviceKeyHandler;

import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Recognises presses of the keys that the user gave a function, and tells the app
 * OpenPhysicalKeyboard, which knows the function. LineageOS loads this class into the system
 * process and shows it every key, see docs/port.md.
 */
public class KeyHandler implements DeviceKeyHandler {
    private static final String TAG = "OpkKeyHandler";

    /** The table, written by the app for each user. */
    private static final String TABLE = "opk_keys";
    private static final Uri PROVIDER = Uri.parse("content://org.opk.keyboard.shortcuts");
    private static final String TORCH = "org.opk.keyboard.TORCH";

    private static final int MODIFIERS = KeyEvent.META_SHIFT_ON | KeyEvent.META_ALT_ON
            | KeyEvent.META_CTRL_ON | KeyEvent.META_META_ON | KeyEvent.META_SYM_ON
            | KeyEvent.META_FUNCTION_ON;
    private static final long WAKE_LOCK_MILLIS = 5000;
    private static final int DEFAULT_HOLD_MILLIS = 400;
    private static final int MAX_WAITING_CALLS = 16;
    /** If the app takes longer, the press is dropped: by then the user is doing something else. */
    private static final long MAX_WAITING_MILLIS = 5000;

    private static final int MSG_TIMER = 4;
    private static final int MSG_RESET = 5;

    private final Context mContext;
    private final PowerManager mPower;
    private final InputManager mInput;
    private final PowerManager.WakeLock mWakeLock;
    private final KeyFilter mFilter;

    /** Settings, users and devices, which change rarely. */
    private final Handler mBackground = BackgroundThread.getHandler();

    /** Runs {@link PressLogic}. Starts with the first table. */
    private volatile Handler mPresses;

    /** The devices whose keys count: those built into the phone. Empty until the first table. */
    private volatile int[] mBuiltIn = {};

    /** Calls the app apart from the keys: it may be slow to start. The thread ends when idle. */
    private final ThreadPoolExecutor mCalls = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(MAX_WAITING_CALLS), task -> new Thread(task, "OpkCalls"),
            new ThreadPoolExecutor.DiscardOldestPolicy());

    /** Only used by {@link #mCalls}. */
    private Torch mTorch;

    /** Called by PhoneWindowManager while the system starts. */
    public KeyHandler(Context context) {
        mContext = context;
        mPower = context.getSystemService(PowerManager.class);
        mInput = context.getSystemService(InputManager.class);
        mWakeLock = mPower.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG);
        mCalls.allowCoreThreadTimeOut(true);
        mFilter = new KeyFilter(new KeyFilter.State() {
            @Override
            public boolean isDisplayOn() {
                return mPower.isInteractive();
            }

            @Override
            public boolean isOutsideText() {
                return SystemProperties.get("sys.opk.text_field").equals("0")
                        && !SystemProperties.get("sys.opk.touch_exploration").equals("1");
            }
        }, this::report);
        mBackground.post(() -> guard(this::start));
    }

    /** An exception on a thread of the system process would end that process. */
    private static void guard(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            Slog.e(TAG, "Keys may have no function", e);
        }
    }

    /** Runs on the threads that carry all keys, see {@link KeyFilter}. */
    @Override
    public KeyEvent handleKeyEvent(KeyEvent event) {
        int device = event.getDeviceId();
        for (int builtIn : mBuiltIn) {
            if (builtIn == device) {
                return mFilter.take(event.getAction() == KeyEvent.ACTION_DOWN,
                        event.getRepeatCount() > 0, event.getScanCode(), event.getKeyCode(),
                        (event.getMetaState() & MODIFIERS) != 0, event.isCanceled(),
                        event.getDownTime(), event.getEventTime()) ? null : event;
            }
        }
        return event;
    }

    private void report(int what, int scanCode, int keyCode, int flags, long time) {
        Handler presses = mPresses;
        if (presses != null) {
            // The queue is in the order of this time, so a timer never overtakes a key before it.
            presses.sendMessageAtTime(
                    presses.obtainMessage(what, scanCode | flags << 16, keyCode), time);
        }
    }

    private void start() {
        ContentObserver settings = new ContentObserver(mBackground) {
            @Override
            public void onChange(boolean selfChange) {
                guard(KeyHandler.this::load);
            }
        };
        for (String name : new String[] {TABLE, Settings.Secure.LONG_PRESS_TIMEOUT}) {
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(name), false, settings, UserHandle.USER_ALL);
        }
        IntentFilter users = new IntentFilter(Intent.ACTION_USER_SWITCHED);
        users.addAction(Intent.ACTION_USER_UNLOCKED);
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                guard(KeyHandler.this::load);
            }
        }, UserHandle.ALL, users, null, mBackground);
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                mCalls.execute(KeyHandler.this::toggleTorch);
            }
        }, UserHandle.ALL, new IntentFilter(TORCH), Manifest.permission.INJECT_EVENTS,
                mBackground, Context.RECEIVER_EXPORTED);
        mInput.registerInputDeviceListener(new InputManager.InputDeviceListener() {
            @Override
            public void onInputDeviceAdded(int device) {
                guard(KeyHandler.this::loadIfDevicesChanged);
            }

            @Override
            public void onInputDeviceRemoved(int device) {
                guard(KeyHandler.this::loadIfDevicesChanged);
            }

            @Override
            public void onInputDeviceChanged(int device) {
                // Another key works as another key, for example. The devices are the same.
            }
        }, mBackground);
        load();
    }

    /** Puts the table of the current user into effect, and drops whatever is held. */
    private void load() {
        int user = ActivityManager.getCurrentUser();
        KeyTable table = readTable(user);
        if (mPresses == null && !table.isEmpty()) {
            HandlerThread thread = new HandlerThread(TAG);
            thread.start();
            mPresses = new Presses(thread.getLooper());
        }
        mFilter.setTable(table);
        if (!table.isEmpty()) {
            // Otherwise it stays, so that the release of a key that is held is still recognised.
            mBuiltIn = builtInDevices();
        }
        if (mPresses != null) {
            int holdMillis = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                    Settings.Secure.LONG_PRESS_TIMEOUT, DEFAULT_HOLD_MILLIS, user);
            mPresses.obtainMessage(MSG_RESET, holdMillis, user).sendToTarget();
        }
    }

    private void loadIfDevicesChanged() {
        if (mBuiltIn.length > 0 && !Arrays.equals(mBuiltIn, builtInDevices())) {
            load();
        }
    }

    private KeyTable readTable(int user) {
        try {
            // Before the first unlock the app cannot run, so the keys stay as they are.
            return mContext.getSystemService(UserManager.class).isUserUnlocked(user)
                    ? KeyTable.parse(Settings.Secure.getStringForUser(
                            mContext.getContentResolver(), TABLE, user))
                    : KeyTable.EMPTY;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Without the table all keys stay as they are", e);
            return KeyTable.EMPTY;
        }
    }

    private int[] builtInDevices() {
        int[] devices = mInput.getInputDeviceIds();
        int count = 0;
        for (int id : devices) {
            InputDevice device = mInput.getInputDevice(id);
            if (device != null && !device.isVirtual() && !device.isExternal()) {
                devices[count++] = id;
            }
        }
        return Arrays.copyOf(devices, count);
    }

    private final class Presses extends Handler implements PressLogic.Effects {
        private final PressLogic mLogic = new PressLogic(this);
        private final Vibrator mVibrator = mContext.getSystemService(Vibrator.class);
        private int mUser;

        Presses(Looper looper) {
            super(looper);
        }

        @Override
        public void handleMessage(Message message) {
            guard(() -> handle(message));
        }

        private void handle(Message message) {
            int scanCode = message.arg1 & 0xffff;
            switch (message.what) {
                case KeyFilter.OTHER -> mLogic.onOther();
                case KeyFilter.DOWN -> {
                    if (!mPower.isInteractive()) {
                        mWakeLock.acquire(WAKE_LOCK_MILLIS);
                    }
                    mLogic.onDown(scanCode, message.arg2, message.arg1 >> 16, message.getWhen());
                }
                case KeyFilter.UP -> mLogic.onUp(scanCode, message.getWhen());
                case KeyFilter.CANCEL -> mLogic.onCancel(scanCode);
                case MSG_TIMER -> mLogic.onTimer();
                case MSG_RESET -> {
                    // The user before still gets the end of push-to-talk.
                    mLogic.reset(message.arg1);
                    mUser = message.arg2;
                }
            }
        }

        @Override
        public void setTimer(long time) {
            removeMessages(MSG_TIMER);
            if (time != 0) {
                sendEmptyMessageAtTime(MSG_TIMER, time);
            }
        }

        @Override
        public void run(String press) {
            int user = mUser;
            long pressed = SystemClock.uptimeMillis();
            mCalls.execute(() -> call(press, user, pressed));
        }

        @Override
        public void vibrate() {
            mVibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH));
        }

        @Override
        public void inject(boolean down, int scanCode, int keyCode, long downTime,
                boolean canceled) {
            mInput.injectInputEvent(new KeyEvent(downTime, SystemClock.uptimeMillis(),
                    down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, scanCode,
                    KeyEvent.FLAG_FROM_SYSTEM | (canceled ? KeyEvent.FLAG_CANCELED : 0),
                    InputDevice.SOURCE_KEYBOARD), InputManager.INJECT_INPUT_EVENT_MODE_ASYNC);
        }
    }

    private void call(String press, int user, long pressed) {
        try (ContentProviderClient app = mContext.createContextAsUser(UserHandle.of(user), 0)
                .getContentResolver().acquireUnstableContentProviderClient(PROVIDER)) {
            if (app == null) {
                Slog.w(TAG, "The app does not start");
            } else if (press.endsWith(".up")
                    || SystemClock.uptimeMillis() - pressed < MAX_WAITING_MILLIS) {
                // Whoever talks has to be able to stop, however late.
                app.call("run", press, null);
            }
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "The app does not answer", e);
        }
    }

    private void toggleTorch() {
        try {
            if (mTorch == null) {
                mTorch = new Torch(mContext.getSystemService(CameraManager.class));
            }
            // Behind the report of the present state, which comes first and in the same queue.
            mCalls.execute(mTorch::toggle);
        } catch (CameraAccessException | RuntimeException e) {
            Slog.w(TAG, "Cannot switch the torch", e);
        }
    }

    /** Here and not in the app, because the light goes out when the process that lit it ends. */
    private final class Torch extends CameraManager.TorchCallback {
        private final CameraManager mCameras;
        private final String mCamera;
        private boolean mOn;

        Torch(CameraManager cameras) throws CameraAccessException {
            mCameras = cameras;
            mCamera = find(cameras);
            cameras.registerTorchCallback(mCalls, this);
        }

        private static String find(CameraManager cameras) throws CameraAccessException {
            for (String camera : cameras.getCameraIdList()) {
                CameraCharacteristics properties = cameras.getCameraCharacteristics(camera);
                Integer facing = properties.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(properties.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))
                        && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return camera;
                }
            }
            throw new IllegalStateException("no torch");
        }

        void toggle() {
            try {
                mCameras.setTorchMode(mCamera, !mOn);
            } catch (CameraAccessException | RuntimeException e) {
                Slog.w(TAG, "Cannot switch the torch", e);
            }
        }

        /** Also called for a change by somebody else, such as the quick settings tile. */
        @Override
        public void onTorchModeChanged(String camera, boolean enabled) {
            if (camera.equals(mCamera)) {
                mOn = enabled;
            }
        }
    }
}
