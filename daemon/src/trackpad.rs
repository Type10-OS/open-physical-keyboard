// SPDX-License-Identifier: MIT

//! Trackpad mode: the surface as a trackpad for one finger.
//!
//! The virtual device is a touchpad to Android, which moves the pointer. Taps are decided here
//! and sent as its button, because Android's tap to click does not know about the keys. A tap
//! clicks; a tap and then a touch hold the button until the finger lifts.
//!
//! A tap is short, does not move, and does not follow a key press unless the pointer has moved
//! since.

use super::*;

const BTN_LEFT: u16 = 0x110;
const BTN_TOOL_FINGER: u16 = 0x145;
const BTN_TOOL_DOUBLETAP: u16 = 0x14d;
const INPUT_PROP_POINTER: i32 = 0;

/// Travel at which a finger starts to move the pointer and can no longer tap.
const MIN_MOVE: i32 = 12;
/// How long a tap lasts. Shorter touches are fingers that miss a key while typing.
const TAP: RangeInclusive<Micros> = 40_000..=200_000;
/// No taps for this long after a key press, unless the pointer was moved since.
const TYPING: Micros = 1_500_000;
/// Travel that shows the pointer is meant, more than accidental movement while typing.
const MEANT: i32 = 100;
/// How long the button stays down after a tap for a touch that holds it.
const AGAIN: Micros = 180_000;
/// A click, and the time between the two of a double tap. Android ignores the
/// second if it comes sooner than 40 ms after the first.
const CLICK: Micros = 50_000;

pub fn create(phone: &Phone) -> io::Result<File> {
    // Android takes a finger that lands within 8 mm of the left, right or lower edge for a
    // palm. That is much of a surface this small, so the axes extend beyond it.
    let unit = phone.units_per_mm;
    let margin = 8 * unit + unit / 2;
    let axes = [
        (ABS_MT_SLOT, 0, 1, 0),
        (ABS_MT_TRACKING_ID, 0, 0x7fff, 0),
        (ABS_MT_TOOL_TYPE, 0, MT_TOOL_PALM, 0),
        (ABS_MT_POSITION_X, -margin, phone.display.0 - 1 + margin, unit),
        (ABS_MT_POSITION_Y, 0, phone.surface_height - 1 + margin, unit),
    ];
    let keys = [BTN_LEFT, BTN_TOUCH, BTN_TOOL_FINGER, BTN_TOOL_DOUBLETAP];
    create_device("opk-trackpad", 3, Some(INPUT_PROP_POINTER), &keys, &axes, None)
}

/// The finger on the surface.
struct Contact {
    landed: Micros,
    origin: Point,
    at: Point,
    /// Whether Android sees it. It does once the finger has moved.
    shown: bool,
    can_tap: bool,
    /// Whether it landed while the button was down after a tap. With dragging it holds
    /// the button; either way a tap then clicks a second time.
    holds: bool,
}

pub struct Trackpad<W> {
    pub out: Output<W>,
    pub settings: Settings,
    finger: Option<Contact>,
    last_id: i32,
    pressed: bool,
    /// When the button goes down or up next, in order.
    button: Vec<(Micros, bool)>,
    no_tap_until: Micros,
    /// Whether the finger on the surface is one that was let go of, or that landed in
    /// another mode. It cannot tap.
    pub stale: bool,
}

impl<W: Write> Trackpad<W> {
    pub fn new(out: W, settings: Settings) -> Self {
        Trackpad {
            out: Output::new(out),
            settings,
            finger: None,
            last_id: 0,
            pressed: false,
            button: Vec::new(),
            no_tap_until: 0,
            stale: false,
        }
    }

    pub fn busy(&self) -> bool {
        self.finger.as_ref().is_some_and(|finger| finger.shown || finger.holds)
    }

    /// The finger that presses a key is on the surface before the key goes down.
    pub fn key_event(&mut self, event: &Event) -> io::Result<()> {
        // Lost events are most likely key presses.
        let lost = (event.kind, event.code) == (EV_SYN, SYN_DROPPED);
        if lost || event.kind == EV_KEY && event.value != 0 {
            self.no_tap_until = event.time + TYPING;
            self.release(event.time)?;
        }
        Ok(())
    }

    /// Lets go of the finger and the button. The finger can still move the pointer
    /// later, but not tap.
    pub fn release(&mut self, time: Micros) -> io::Result<()> {
        if let Some(finger) = self.finger.take() {
            self.stale = true;
            self.hide(time, &finger)?;
        }
        self.button.clear();
        self.press(time, false)
    }

    /// Handles one frame of the surface.
    pub fn frame(&mut self, time: Micros, contacts: &[Point]) -> io::Result<()> {
        self.expire(time)?;
        let contact = surface::nearest(contacts, self.finger.as_ref().map(|finger| finger.at));
        let Some(at) = contact else {
            self.stale = false;
            return self.finger.take().map_or(Ok(()), |finger| self.lift(time, &finger));
        };
        if self.finger.as_ref().is_some_and(|finger| distance(finger.at, at) > MAX_STEP) {
            self.release(time)?;
        }
        let Some(finger) = &mut self.finger else {
            let holds = self.pressed && self.button.len() == 1 && !self.stale;
            // Without dragging the button goes up when its click is over.
            if holds && self.settings.drag {
                self.button.clear();
            }
            let can_tap = !self.stale && time >= self.no_tap_until;
            let origin = at;
            self.finger = Some(Contact { landed: time, origin, at, shown: false, can_tap, holds });
            return Ok(());
        };
        finger.at = at;
        if distance(at, finger.origin) >= MEANT {
            self.no_tap_until = 0;
        }
        let start = !finger.shown && distance(at, finger.origin) >= MIN_MOVE;
        if start {
            finger.shown = true;
            // From where it landed, so that no travel is lost.
            let (landed, origin) = (finger.landed.max(time - HISTORY), finger.origin);
            self.last_id = (self.last_id + 1) & 0x7fff;
            self.show(landed, origin)?;
        } else if !finger.shown {
            return Ok(());
        }
        self.show(time, at)
    }

    fn show(&mut self, time: Micros, at: Point) -> io::Result<()> {
        self.out.frame(
            time,
            &[
                (EV_ABS, ABS_MT_SLOT, 0),
                (EV_ABS, ABS_MT_TRACKING_ID, self.last_id),
                (EV_ABS, ABS_MT_TOOL_TYPE, MT_TOOL_FINGER),
                (EV_ABS, ABS_MT_POSITION_X, at.0),
                (EV_ABS, ABS_MT_POSITION_Y, at.1),
                (EV_KEY, BTN_TOUCH, 1),
                (EV_KEY, BTN_TOOL_FINGER, 1),
            ],
        )
    }

    /// Takes the finger off the pad as a palm, which Android never sees as a tap.
    fn hide(&mut self, time: Micros, finger: &Contact) -> io::Result<()> {
        if !finger.shown {
            return Ok(());
        }
        self.out.frame(time - 1000, &[(EV_ABS, ABS_MT_TOOL_TYPE, MT_TOOL_PALM)])?;
        self.out.frame(
            time,
            &[
                (EV_ABS, ABS_MT_TRACKING_ID, -1),
                (EV_KEY, BTN_TOUCH, 0),
                (EV_KEY, BTN_TOOL_FINGER, 0),
            ],
        )
    }

    fn lift(&mut self, time: Micros, finger: &Contact) -> io::Result<()> {
        self.hide(time, finger)?;
        let tap = !finger.shown && TAP.contains(&(time - finger.landed));
        if finger.holds {
            self.button = vec![(time, false)];
            if tap {
                self.button.extend([(time + CLICK, true), (time + 2 * CLICK, false)]);
            }
        } else if tap && finger.can_tap {
            let down = if self.settings.drag { AGAIN } else { CLICK };
            self.button = vec![(time, true), (time + down, false)];
        }
        self.expire(time)
    }

    fn press(&mut self, time: Micros, down: bool) -> io::Result<()> {
        if self.pressed != down {
            self.pressed = down;
            self.out.frame(time, &[(EV_KEY, BTN_LEFT, down.into())])?;
        }
        Ok(())
    }

    pub fn deadline(&self) -> Option<Micros> {
        self.button.first().map(|change| change.0)
    }

    /// Moves the button as far as it is due.
    pub fn expire(&mut self, time: Micros) -> io::Result<()> {
        let due = self.button.iter().take_while(|change| change.0 <= time).count();
        for (at, down) in self.button.drain(..due).collect::<Vec<_>>() {
            self.press(at, down)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests;
