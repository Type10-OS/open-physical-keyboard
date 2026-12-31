<!-- SPDX-License-Identifier: MIT -->
# Settings and behaviour

The settings are under *Settings > System > Keys & gestures*. In LineageOS they also open from *Advanced settings* on the *Physical keyboard* page. The overview shows the keyboard and the function of each key, see [Keys](#keys). *Swipe gestures & backlight* below the drawing opens the settings listed in the next section. This document calls the *Touchpad* mode trackpad and the *Programmable key* side key.

## Swipes and light

The page and `adb shell setprop` change the same system properties. A change applies from the next swipe, or within a quarter of a second for the light, and survives a restart. An unset, malformed or out-of-range value means the default; `setprop NAME ""` restores it.

| Property | Values | Default | Meaning |
|---|---|---|---|
| `persist.opk.touchpad` | 0 to 3 | 1 | What swiping does: 0 nothing, 1 scroll, 2 text cursor, 3 trackpad |
| `persist.opk.touchpad.second` | 0 to 3 | 2 | The same while the side key is held. With 0 for both, the daemon leaves the surface to other tools |
| `persist.opk.touchpad.fn` | 0, 1 | 0 | 1: a tap on Fn switches to the second mode and back |
| `persist.opk.swipe.speed` | 50 to 200 | 100 | Scroll distance in percent of the finger's |
| `persist.opk.swipe.sideways` | 0, 1 | 1 | 0: only up and down, as always in text fields |
| `persist.opk.swipe.reverse` | 0, 1 | 0 | 1: content moves against the finger |
| `persist.opk.swipe.shade` | 0, 1 | 0 | 1: on the home screen, swiping down on the keys opens the notification shade (up with `reverse`). Read by the launcher |
| `persist.opk.swipe.travel` | 16 to 60 | 24 | Pixels before a touch is a swipe |
| `persist.opk.swipe.pause` | 0 to 1000 | 0 | Milliseconds after a key press during which swipes are ignored. 0: no pause |
| `persist.opk.cursor.step` | 24 to 120 | 40 | Pixels per character; a line takes 1.75 times as many |
| `persist.opk.trackpad.drag` | 0, 1 | 1 | Tap, then touch again to drag or long-press; a click then takes 180 ms instead of 50 |
| `persist.opk.backlight` | 0, 1 | 1 | Key light |
| `persist.opk.backlight.level` | 10 to 100 | 100 | Its level in percent. Lit keys never go below the least level of the phone |
| `persist.opk.backlight.dim` | 0, 1 | 1 | The light dims with the display. 0: always at the chosen level |
| `persist.opk.backlight.turn_off` | 0, 1 | 1 | The light turns off with the display. 0: it stays lit, which uses battery, at its dimmest if `dim` is 1 |
| `persist.opk.backlight.timeout` | 0 to 600 | 0 | Seconds after the last key press until the light turns off. 0: never |

Pixels are those of the display, which the surface is as wide as; the numbers were chosen at 16 per millimetre. The minimum of `swipe.travel` is 16 because fingers that rest on or press keys also move a little, and Android ignores the first 15 pixels of a touch at 300 dpi, or up to 23 with a larger display size. At low speeds a swipe needs more travel for the same reason (32 at 50). A swipe that has moved the display by less than 24 pixels is cancelled when the finger lifts or after a quarter of a second, so that it never becomes a tap or long press. In the second case it resumes once the finger has moved on.

`persist.opk.display.width` is not on the page. It is for ROMs that reduce the width of the picture, as `wm size` does, and sets the number of pixel columns in use, centred on the display. Swipes then start within that area.

## Keys

- **Overview.** The drawing shows the function of each key. On a letter, the short press is on the left and the long press on the right. Tapping a key in the drawing, or pressing it on the keyboard, opens its sheet. Home, Back, Recents, the space bar and the side key can only be tapped in the drawing, as can Shift, Alt, Sym and Fn once they have a function. The list below the drawing has one entry per function, with a cross to remove it.
- **Without a drawing** in the phone's configuration, the list also shows keys that have no function yet. Letters are not listed; pressing one opens its sheet.
- **Sheet.** A key either works as another key or runs a function for each press. A choice that would take away the last Shift, Alt, Home or Back is not offered; a note says what to do first. For a letter, up to three apps that begin with it are suggested.
- **Choosing.** Typing searches apps and actions immediately, and Enter selects the first result. Contacts are offered for long and double presses only. They are chosen in Android's contact picker, which gives the app only the name and number of the chosen contact. The app cannot read other contacts and does not notice when a number changes.
- **Undo** in the menu reverts the last step, including *Reset all keys* and *Import*, until the page is closed.
- **Export** saves the key functions, but not the swipe and backlight settings. The file contains the names and numbers of the chosen contacts, and a message says so before the export.

The home app can open the sheet of a letter with the action `org.opk.keyboard.EDIT` and the extras `key`, such as `M`, and `long`, true for the long press. The suggestions are then for that press, and the sheet closes once it is set.

## Modes

- **Side key.** It switches while it is held. The daemon only listens; Android gets every press at once.
- **Fn** switches with a tap. A surface can be silent while a key is held, as on the Titan 2 Elite.
- **Text cursor.** Arrow keys from a virtual keyboard, about 4 characters per centimetre for a slow finger. With Shift held they select.
- **Trackpad.** A tap clicks; a tap and then a touch hold the button. The right 6 mm scroll. Android's touchpad page sets the pointer speed; its tap settings have no effect. A tap within 1.5 seconds after a key press only counts if the pointer has moved 6 mm since.
- There are no two-finger gestures.
- Text cursor and trackpad do nothing while the display is off; the trackpad would switch it on.

## Text fields

A web page may drop its text field when it is touched. While a text field has the focus, swipes therefore turn a virtual wheel, and field and keyboard stay.

- **The content follows the finger** pixel by pixel at the default display size, and in proportion at others. After a flick it runs on as far as after a touch. A finger on the keys or the display, a key press or another focus stops it.
- **Only up and down.** Swiping sideways does nothing, nor does any swipe while the display is turned by 90 degrees.
- **What scrolls** is what the display shows a third from its left and top, as if a mouse were there. On a split screen that is the upper or left app, even if the text field is in the other.
- The right edge of the trackpad and scrolling with the side key work in the same way.
- A swipe that is running when a text field gets the focus goes on. A finger that rests while the focus changes starts anew from where it is.

A text field is one in the focused window that takes input, whether or not a keyboard is on the screen. An app that takes the focus from a field without giving it to anything else can leave this on until the window or the focus changes.

## Screen readers

With touch exploration on, as TalkBack uses it, a swipe on the display is a gesture of the screen reader. Swipes on the keys therefore turn the wheel everywhere, not only in text fields, and the rules above apply.

## Pause after a key press

Fingers also slide on their way to the next key, which can move the page, the text cursor or the pointer. For `swipe.pause` milliseconds after a key press, swipes are therefore ignored in every mode: a finger that is on the keys then, or lands on them, does nothing until it is lifted, even after the pause.

- **A key press ends a running swipe**, also with 0; the finger can then start another.
- **Keys that type nothing**, such as Shift, Alt and Fn, do not start the pause, so Shift selects with the text cursor at once. Nor do Home, Back and Recents, after which people scroll. None of them ends a pause.
- **Holding the side key** skips the pause.
- Taps on the trackpad have a longer rule of their own, see [Modes](#modes).

## Key light

With a `timeout`:

- Any key press lights dark keys at once. In text fields a touch on the keys does too; elsewhere it does not, because swiping to scroll would keep them lit.
- Waking the phone, the display turning on again while it is awake, and a changed setting restart the timeout.
- With `turn_off` at 1 the keys go dark as soon as the phone goes to sleep or the display turns off. They stay dark until the phone wakes, whatever is pressed, also while the always-on display or a notification lights the display. With it at 0 the light can outlast the timeout: while the phone sleeps nothing can turn it off, so it goes out when the phone next wakes up.
- The timeout also works with swiping off. It is ignored while the keyboard cannot be read.

The quick settings tile *Keyboard backlight* switches `persist.opk.backlight`; a long press opens the page. It is not among the default tiles.

## Add a setting

For swipes and light, extend `Settings` in `daemon/src/main.rs`, the table in `KeyboardSettings.java`, `keyboard_settings.xml`, `sepolicy/property_contexts` and the table above; `test/all.sh` compares them. A setting that another program reads gets its own type in `sepolicy/property.te`, as `swipe.shade` does.
