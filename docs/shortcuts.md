<!-- SPDX-License-Identifier: MIT -->
# Shortcuts

This document describes the interfaces between the app, the key handler and the home app, for launcher and ROM developers.

| Part | Where | Purpose |
|---|---|---|
| App | `app/` | Stores the user's shortcuts and runs every action |
| Key handler | `handler/`, in the system process | Recognises presses of the keys that have a function |
| Home app | Launcher3 with `patches/`, or another launcher | Handles letters on the home screen |

The system process knows which keys have a function, but not what the function is. The home app learns which letter opens which app, but not the names or numbers of contacts.

## Rules

| Case | What happens |
|---|---|
| Press | On release. If a double press is set, after 0.3 seconds without a second one |
| Long press | At the time of *Touch & hold delay*. A letter on the home screen vibrates then and acts on release |
| Double press | When the key goes down again within 0.3 seconds |
| Another key goes down | A press that is not complete is dropped, one that waits for a second runs at once |
| Home, Back, Recents, space bar, side keys | What has no function goes back to Android, a long press 0.4 seconds later than before |
| Shift, Alt, Sym, Fn | When set to work as another key, they lose their own function. When an action is set, a tap runs the action, but holding the key together with another still works as before, because Android registers this before the key handler. At least one key always remains for each of Shift, Alt, Home and Back |
| Space bar | Only without modifiers, without TalkBack, and where a window takes no keys as input |
| Shortcut key | While held, for up to 10 seconds, letters run their shortcuts in every app |
| Lock screen | Torch, lock, screenshot, notifications, sound, Home, Back, Recents, calls, photo, emergency dialler and push-to-talk. Nothing opens behind it |
| Display off | Side keys only: torch, sound and push-to-talk. Other keys are ignored because they can be pressed by accident in a pocket |
| Before the first unlock | Nothing: the list is still encrypted |

*Answer* and *end* do nothing while the proximity sensor is covered, nor for 3 seconds after a call was answered. Android itself refuses to end an emergency call. A contact is called only if the user chose so and allowed it, and its number is neither an emergency number nor has `*` or `#`. Otherwise the number is shown.

## Table

The app writes the setting `opk_keys` in `Settings.Secure` for each user, and the key handler reads it. It is empty if nothing is set. Other apps can read it too, so it says nothing about the functions.

```
1;249=pLr;251=m;54=pd;57=pdrs
```

First the version, then up to 16 key codes of Linux with flags. A table with anything unknown is ignored as a whole.

| Flag | Meaning |
|---|---|
| `p`, `l`, `d` | A press, long press, double press has a function |
| `t` | Push-to-talk |
| `P`, `L`, `D`, `T` | The same, also with the display off |
| `m` | Shortcut key |
| `r` | Android gets what has no function |
| `s` | Only outside text |

## Provider

`content://org.opk.keyboard.shortcuts` answers the current home app, the system and the app itself. Others get a `SecurityException`. Call it with an unstable client, off the main thread, and go on if it fails.

| Call | Result |
|---|---|
| `query(/letters)` | One row for each letter and press: `letter` ("M"), `long` (0, 1), `component` (null if it opens no app), `work` (0, 1). Extras: `enabled`, and `search` if a letter without a shortcut searches the apps |
| `call("run", "M.short")`, `"M.long"` | Runs a shortcut. Returns null at once |
| `call("run", "249.press")`, `.long`, `.double`, `.down`, `.up` | The same for the key handler, with the key code. Ignored if the home app calls it |

Observers of `/letters` are notified of changes. The app handles the lock screen, protected apps and apps that are no longer installed.

A home app that opens shortcuts declares the meta-data `org.opk.keyboard.letters` in its manifest. It can start the activity action `org.opk.keyboard.EDIT` with the extras `key` ("M") and `long` (boolean), to let the user choose a function for a letter that has none.

## Broadcasts

| Action | From, to | Permission of the sender |
|---|---|---|
| `org.opk.keyboard.TORCH` | App to key handler: switches the torch, which goes out when the process that lit it ends | `INJECT_EVENTS` |
| `com.android.systemui.screencapture.toggle_recording` | App to SystemUI: shows the recording bar or stops a recording | `STATUS_BAR_SERVICE` |
| Those of `opk_ptt_intents` | App to the app chosen for push-to-talk | none |
| Without action, to a receiver of `opk_extra_actions` | App to the phone's own app | `INJECT_EVENTS` |

`content://com.android.launcher3.trust/apps` tells callers with `WRITE_SECURE_SETTINGS` which apps the launcher protects: rows `package`, `hidden`, `protected`. If the launcher has it but does not answer, no app is opened. If it does not exist, no app counts as protected.

## File

The app stores the shortcuts as JSON in `files/shortcuts.json`. Backups and exports use the same format. Android includes the file in cloud backups only if they are encrypted, and in transfers to another device.

```json
{
  "format": "open-physical-keyboard",
  "version": 1,
  "letters": true,
  "free_letter": "none",
  "contacts": "show",
  "keys": {
    "M": {
      "short": {"app": "org.example.mail/.Main"},
      "long": {"app": "org.example.chat/.Main", "work": true}
    },
    "A": {"long": {"contact": "Alex Example", "number": "555 0100"}},
    "side": {"press": {"do": "torch"}, "double": {"do": "call_or_photo"}},
    "fn": {"as": "shortcut"},
    "sym": {"as": "ptt", "app": "org.example.radio"},
    "shift_right": {"as": "ctrl"}
  }
}
```

| Name | Values |
|---|---|
| Keys | `A` to `Z`, `shift_left`, `shift_right`, `alt`, `sym`, `fn`, `home`, `back`, `recents`, `space`, `side`, `side2` |
| Presses | Letters: `short`, `long`. Others: `press`, `long`, `double`; Home and Back without `press`, the space bar without `long` |
| `do` | `torch`, `lock`, `screenshot`, `record`, `notifications`, `silent`, `vibrate`, `play_pause`, `next`, `answer`, `call` (answer or end), `photo`, `call_or_photo`, `emergency`, `home`, `back`, `recents`, and `extra:` with a receiver of the phone |
| `as` | `shortcut`, `ptt`, and in exports `shift`, `ctrl`, `alt`, `sym`, `tab`, `esc`, `home`, `back`, `recents`, `action`, `play_pause`, `none`, which Android stores itself for all users |
| `free_letter`; `contacts` | `none`, `search`; `show`, `call` |

The whole file is checked before an import changes anything. Files can be up to 256 KB. Keys and functions that the phone lacks are skipped, `contacts` is always set to `show`, and files with a newer version are rejected.
