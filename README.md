<!-- SPDX-License-Identifier: MIT -->
# Open Physical Keyboard

Swipe gestures, backlight control and shortcuts for Android ROMs on phones with a physical keyboard. It is built into the ROM and cannot be installed as a separate app.

| Part | What it does |
|---|---|
| Swipes | On keyboards whose keys are also a touch surface, swipes scroll, move the text cursor or act as a trackpad. In text fields and with a screen reader they scroll through a virtual wheel, so the text field keeps the focus and TalkBack does not take them as its own gestures |
| Keyboard backlight | Follows the display. Brightness and timeout are adjustable, and a quick settings tile switches it on and off |
| Shortcuts | Letters open apps from the home screen, or from any app while a shortcut key is held. Special keys run actions on a press, long press or double press, or work as another key. No shortcuts are set by default |
| Settings | One entry in Android's settings, included in the settings search. It shows a drawing of the keyboard with the function of each key, and the swipe and backlight options. Options for hardware the phone lacks are hidden |

Everything specific to a phone, such as device names, key codes and sizes, is configured in its device tree. The [example configuration](example/titan2elite/keyboard.mk) is for the Titan 2 Elite.

**Status:** works on the Titan 2 Elite with LineageOS 24.0. Not tested on other phones.

## Requirements

- Android 17. The patches are for LineageOS 24.0; plain AOSP is not tested.
- A ROM built from source: the app must be signed with the platform key, and the daemon needs its own SELinux domain.
- For swipes, a touch surface with its own input device. [docs/port.md](docs/port.md#limits) lists further limits.

## Use in a ROM

1. Add this repository to the manifest, with a fixed revision, at the path `packages/apps/OpenPhysicalKeyboard`.
2. Apply each patch in `patches/` to the source project of the same path. [docs/port.md](docs/port.md#patches) describes what does not work without it.
3. Create a configuration for the phone as in `example/titan2elite`, and inherit its `keyboard.mk` from the product makefile. [docs/port.md](docs/port.md) explains each value.

| Path | Contents |
|---|---|
| `daemon/` | `opkd`, which reads the surface and the keys, creates virtual input devices and sets the light |
| `app/` | Settings pages, tile and shortcuts, package `org.type10.keyboard` |
| `handler/` | Key handler for shortcuts, loaded into the system process by LineageOS |
| `sepolicy/` | SELinux rules |
| `patches/` | Changes to Android and Launcher3 |
| `example/` | Example configuration, for the Titan 2 Elite |
| [docs/settings.md](docs/settings.md) | Every setting, and how swipes and light behave |
| [docs/shortcuts.md](docs/shortcuts.md) | How shortcuts behave, and the interfaces between app, key handler and home app |
| [docs/port.md](docs/port.md) | A new phone, step by step |

## Test

```sh
test/all.sh
```

The tests need Git, Python and Rust with Clippy, but no phone. The Java tests use the compiler and libraries of an Android source tree, set in `ANDROID_BUILD_TOP`, and are skipped without one. The tests feed touches to the daemon and check the input events Android would receive, simulate key presses with a simulated clock, and parse valid and invalid files. They also check that names and numbers used in several places match.

## Contribute

Contributions and forks are welcome. Each commit should cover one subject and explain the reason in its message. Pull requests should state what was tested and on which model. Values in the phone's configuration are preferred to special cases in the code.

Report vulnerabilities privately on GitHub under *Security* > *Report a vulnerability*. The daemon sees every key press but never logs or stores which keys are pressed.

Much of the code and text was written with AI tools.

## Licence

[MIT](LICENSE). `patches/` changes files that Android and LineageOS publish under [Apache-2.0](LICENSES/Apache-2.0.txt), and has the same licence.

Android is a trademark of Google LLC. This project has no connection with Google, LineageOS or Unihertz.
