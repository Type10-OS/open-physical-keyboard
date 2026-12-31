<!-- SPDX-License-Identifier: MIT -->
# A new phone

Copy `example/titan2elite` to `device/VENDOR/PHONE/keyboard`, change the values, and inherit its `keyboard.mk` from the product makefile. No code changes are needed.

## 1. Find the values

```sh
adb shell getevent -p     # names of the devices, key codes, ranges of the axes
adb shell getevent -l     # what a key or a touch sends
```

Key codes are those of the Linux kernel, in decimal. All properties are read-only and belong in `PRODUCT_SYSTEM_EXT_PROPERTIES`. What is not marked as optional is needed for swipes only.

| Property | Meaning |
|---|---|
| `ro.opk.input.keyboard` | Name of the keyboard. Also needed for the timeout of the key light |
| `ro.opk.input.touchpad` | Name of the touch surface. Leave it out if the phone has none; the settings for swipes are then hidden |
| `ro.opk.input.side_keys` | Name of the device of the key that switches the mode while held. Optional |
| `ro.opk.input.touchscreen` | Name of the display's touchscreen, so that a touch stops a fling. Optional |
| `ro.opk.key.side` | Code of the key that switches while held. Optional |
| `ro.opk.key.fn` | Code of Fn. Optional |
| `ro.opk.key.quiet` | Up to eight codes, separated by commas, of other keys that type nothing, such as Sym. The codes of Ctrl, Shift, Alt, Meta, Home, Back and Recents are known. Optional |
| `ro.opk.display.width` | Pixels of the display, in its natural orientation |
| `ro.opk.display.height` | The same from top to bottom |
| `ro.opk.touchpad.width` | Units of the surface from left to right. Optional; defaults to the width of the display in pixels |
| `ro.opk.touchpad.height` | Units of the surface from top to bottom |
| `ro.opk.touchpad.units_per_mm` | Its resolution |
| `ro.sf.lcd_density` | Android's own property for the density of the display. The daemon reads it |
| `ro.opk.backlight.node` | File that takes the level of the key light, 0 for off. Leave it out if there is none; the settings for the light are then hidden |
| `ro.opk.backlight.max` | Its greatest level. Optional: 100 |
| `ro.opk.backlight.min` | The least level that lights the keys. Optional: 1 |
| `ro.opk.backlight.dimmest` | The level with the darkest display. Optional: a fifth of the greatest |

## 2. Provide the files

| File | Purpose |
|---|---|
| `KEYBOARD.kl`, `KEYBOARD.kcm`, `KEYBOARD.idc` | Android's [key layout](https://source.android.com/docs/core/interaction/input/key-layout-files), [characters](https://source.android.com/docs/core/interaction/input/key-character-map-files) and [configuration](https://source.android.com/docs/core/interaction/input/input-device-configuration-files) of the keyboard, named after its device |
| `excluded-input-devices.xml` | Hides the surface from Android, which would treat it as a second touchscreen. Only `/system/etc` and `/vendor/etc` are read |
| `sepolicy/genfs_contexts` | Labels the file of the light `opk_backlight_sysfs`. Use the real path below `/sys/devices`, not a link. If the policy of the vendor labels the same path, the two collide |
| `layout/` | Optional. Android picks a key layout by the language of the input method, and its layouts replace whole keys, so symbols that only the `.kcm` file has disappear. A layout with the vendor and product ID of the keyboard wins for every language. *Physical keyboard* then lists only the layouts declared there |

The daemon runs as `uhid`, and opens `/dev/input/event*` and `/dev/uinput`. `opkd.rc` names the groups that own them in AOSP and on MediaTek phones; a vendor that changes the owner needs another line in an init file of the phone.

### Keys with a function

Shift, Alt, Sym, Fn, Home, Back, Recents, the space bar and side keys can have a function of their own, and letters can open apps, see [shortcuts.md](shortcuts.md). The phone says which keys it has, in an overlay of `app/res/values`:

| Resource | Contents |
|---|---|
| `opk_keys` | Key code and name of each key besides the letters, such as `249=side`. The file lists the names |
| `opk_side_keys` | Names of the keys that are not on the keyboard. They also work with the display off, and cannot be made another key |
| `opk_extra_actions` | Optional. Receivers of the phone's own apps, offered as actions with their label and icon |
| `opk_rows` | Optional: the drawing of the keyboard in the settings, in `rows.xml`. One item per row, the key codes from left to right, a wide key with its width in keys, such as `57*4`. A key that is in no row stands above them |
| `opk_ptt_intents` | Optional. What an app for push-to-talk gets |

- **Key layout.** To work as another key, Fn needs the line `key CODE FUNCTION` in the `.kl` file. This does not affect the daemon, which reads the key codes from the kernel.
- **Key handler.** `opk-key-handler` recognises presses of these keys, and of letters while a shortcut key is held. LineageOS loads it if its lists `config_deviceKeyHandlerLibs` and `config_deviceKeyHandlerClasses` name it. An overlay replaces the whole list, so it must repeat LineageOS' own entry. Other ROMs must load the class `org.opk.keyhandler.KeyHandler` and pass key events to it. Letters on the home screen and keys that work as another key do not need the handler.

`logcat -s OpkKeyHandler` is empty unless there is a problem. If the handler cannot be loaded, `WindowManager` logs a warning and all keys keep their normal functions.

If a function makes typing impossible, `adb shell settings delete secure opk_keys` turns off the functions run by the key handler at once, until a setting is changed. The handler also ignores all keys between a restart and the first unlock.

## Patches

| Patch | Without it |
|---|---|
| `frameworks/base` 0001 | Text fields are not recognised: a swipe there can end the typing |
| `frameworks/base` 0002 | Text boxes of several lines scroll too fast |
| `frameworks/base` 0003 | **Required.** The keys stay dark, text cursor and trackpad do nothing, and TalkBack takes swipes as its gestures |
| `frameworks/base` 0004 | Beside an app that does not fill the display, swipes reach nothing |
| `frameworks/native` 0001 | **Required with 0001 or 0003.** The wheel scrolls the text field instead of the page |
| `frameworks/base` 0005 | LineageOS' own actions for Back, Recents and side keys run in addition to the shortcuts |
| `frameworks/base` 0006 | Sym opens Android's list of keyboards in text fields, whatever it is set to |
| `frameworks/base` 0007 | No action for screen recording. It also needs `new_screen_record_toolbar`, which is on in `cp2a` |
| `packages/apps/Launcher3` 0001 | Swiping down on the home screen always opens the notification shade |
| `packages/apps/Launcher3` 0002 | No letters on the home screen |
| `packages/apps/Launcher3` 0003 | **Required with LineageOS' protected apps.** A shortcut outside the home screen opens them without the PIN |

They set four properties, which another framework can set in their place:

| Property | Value |
|---|---|
| `sys.opk.display_brightness` | 0 to 1, or -1 while the display is off or the phone is asleep |
| `sys.opk.text_field` | 1 while a text field has the focus, 2 while something takes keys but no text, such as a terminal, else 0 |
| `sys.opk.touch_exploration` | 1 while a screen reader takes touches as gestures, else 0 |
| `sys.opk.app_columns` | First column of the app in front and the one after its last, such as `203 878`. Empty if it fills the display |

Only the key handler depends on LineageOS. The daemon itself needs only system properties, the log and these four values.

## Check

`logcat -s opkd` shows the start, each device that opens, is missing or fails, and why the daemon stopped. It never says which keys are pressed. A device that is missing or fails is tried again after 1 second, then after twice as long each time, up to 64. The virtual devices, `opk-touchscreen`, `opk-wheel`, `opk-cursor` and `opk-trackpad`, appear once the surface is open.

## Limits

- The surface lies below the display and is as wide.
- It reports its contacts by protocol A (`SYN_MT_REPORT`). Protocol B, with slots, is not supported yet.
- One finger is used. Others are ignored.
- Distances were chosen for about 16 pixels per millimetre, a display of 400 pixels per inch.
