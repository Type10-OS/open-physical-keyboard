// SPDX-License-Identifier: MIT

//! Cursor mode: a finger moving on the surface presses the arrow keys of a
//! virtual keyboard, one press per step of travel.
//!
//! Android keeps modifiers per input device, so while Shift is held on the keyboard, this one
//! presses its own: from the first arrow until after the key on the keyboard is released.
//!
//! It has no centre key: Android would take it for a D-pad, which restarts activities and lets
//! arrows move the focus out of the text field.

use super::*;

const KEY_LEFTSHIFT: u16 = 42;
const KEY_RIGHTSHIFT: u16 = 54;
/// Arrow keys for negative and positive travel along X and Y.
const ARROWS: [[u16; 2]; 2] = [[105, 106], [103, 108]];

/// Travel per line, in characters.
const LINE: f64 = 1.75;
/// A swipe is vertical if it covers this many times more height than width.
const VERTICAL_BIAS: f64 = 1.5;
/// Surface units across the current direction, with no arrow in between, that
/// turn a swipe from horizontal to vertical or back.
const TURN: f64 = 100.0;
/// Finger speeds in surface units per second between which the gain rises from
/// 1 to its maximum.
const SPEEDS: (f64, f64) = (600.0, 3000.0);
const MAX_GAIN: f64 = 2.5;
/// The speed is measured over this time: short, so that the gain ends as the finger slows.
const SPEED_TIME: Micros = 40_000;
/// Presses per frame (10 ms). More would queue up in Android.
const MAX_PRESSES: f64 = 2.0;

pub fn create_keyboard() -> io::Result<File> {
    let mut keys = ARROWS.concat();
    keys.push(KEY_LEFTSHIFT);
    create_device("opk-cursor", 2, None, &keys, &[], None)
}

/// The movement of the finger that has become a swipe.
struct Swipe {
    /// 0 while it moves the cursor along the line, 1 between lines.
    axis: usize,
    /// Travel since the last arrow, along the axis and across it.
    along: f64,
    across: f64,
}

pub struct Cursor<W> {
    pub out: Output<W>,
    pub settings: Settings,
    finger: Option<Finger>,
    swipe: Option<Swipe>,
    /// The Shift keys held on the keyboard, and whether ours is.
    held: Vec<u16>,
    shift: bool,
    /// Ignores the surface until the finger is lifted.
    done: bool,
}

impl<W: Write> Cursor<W> {
    pub fn new(out: W, settings: Settings) -> Self {
        Cursor {
            out: Output::new(out),
            settings,
            finger: None,
            swipe: None,
            held: Vec::new(),
            shift: false,
            done: false,
        }
    }

    pub fn busy(&self) -> bool {
        self.swipe.is_some() || self.done
    }

    /// Handles one event from the keys. Every press except Shift ends the swipe.
    pub fn key_event(&mut self, event: &Event) -> io::Result<()> {
        let shift = matches!(event.code, KEY_LEFTSHIFT | KEY_RIGHTSHIFT);
        match (event.kind, event.code, event.value) {
            (EV_SYN, SYN_DROPPED, _) => {
                self.held.clear();
                self.release();
            }
            (EV_KEY, code, 0) if shift => {
                self.held.retain(|&held| held != code);
                // The finger often lifts a moment later. Another arrow without
                // Shift would drop the selection.
                self.done |= self.swipe.is_some();
            }
            (EV_KEY, code, 1) if shift => {
                self.held.push(code);
                // Pressing the key may have moved the finger on it.
                if self.swipe.is_none() {
                    self.finger = None;
                }
            }
            (EV_KEY, _, 1..) if !shift => self.release(),
            _ => {}
        }
        if self.held.is_empty() {
            self.set_shift(event.time, false)?;
        }
        Ok(())
    }

    pub fn release(&mut self) {
        self.finger = None;
        self.swipe = None;
    }

    /// Events were lost and the lift may be among them: stops waiting for it.
    pub fn forget_lift(&mut self) {
        self.done = false;
    }

    fn set_shift(&mut self, time: Micros, down: bool) -> io::Result<()> {
        if self.shift != down {
            self.shift = down;
            self.out.frame(time, &[(EV_KEY, KEY_LEFTSHIFT, down.into())])?;
        }
        Ok(())
    }

    /// Handles one frame of the surface.
    pub fn frame(&mut self, time: Micros, contacts: &[Point]) -> io::Result<()> {
        let last = self.finger.as_ref().map(Finger::at);
        let contact = surface::nearest(contacts, last);
        self.done &= contact.is_some();
        let Some(at) = contact.filter(|_| !self.done) else {
            self.release();
            return Ok(());
        };
        let Some(finger) =
            self.finger.as_mut().filter(|finger| distance(finger.at(), at) <= MAX_STEP)
        else {
            self.release();
            self.finger = Some(Finger::new(time, at));
            return Ok(());
        };
        let from = finger.at();
        finger.move_to(time, at);
        if self.swipe.is_some() {
            let speed = speed(finger);
            return self.advance(time, (at.0 - from.0, at.1 - from.1), speed);
        }
        let moved = (at.0 - finger.origin.0, at.1 - finger.origin.1);
        if moved.0.abs().max(moved.1.abs()) < self.settings.travel {
            return Ok(());
        }
        let steep = f64::from(moved.1.abs()) > f64::from(moved.0.abs()) * VERTICAL_BIAS;
        self.swipe = Some(Swipe { axis: steep.into(), along: 0.0, across: 0.0 });
        // The travel so far counts, without gain.
        self.advance(time, moved, [0.0; 2])
    }

    /// Adds movement to the swipe and presses the arrows it is due.
    fn advance(&mut self, time: Micros, moved: Point, speed: [f64; 2]) -> io::Result<()> {
        let Some(swipe) = &mut self.swipe else { return Ok(()) };
        let moved = [f64::from(moved.0), f64::from(moved.1)];
        let fast = ((speed[swipe.axis] - SPEEDS.0) / (SPEEDS.1 - SPEEDS.0)).clamp(0.0, 1.0);
        swipe.along += moved[swipe.axis] * (1.0 + (MAX_GAIN - 1.0) * fast);
        swipe.across += moved[1 - swipe.axis];

        let step = f64::from(self.settings.cursor_step) * [1.0, LINE][swipe.axis];
        let presses = (swipe.along / step).trunc();
        if presses == 0.0 {
            if swipe.across.abs() >= TURN {
                *swipe = Swipe { axis: 1 - swipe.axis, along: 0.0, across: 0.0 };
            }
            return Ok(());
        }
        swipe.along -= presses * step;
        swipe.across = 0.0;
        let arrow = ARROWS[swipe.axis][usize::from(presses > 0.0)];
        self.set_shift(time, !self.held.is_empty())?;
        for _ in 0..presses.abs().min(MAX_PRESSES) as usize {
            self.out.frame(time, &[(EV_KEY, arrow, 1)])?;
            self.out.frame(time, &[(EV_KEY, arrow, 0)])?;
        }
        Ok(())
    }
}

/// Speed along X and Y in surface units per second.
fn speed(finger: &Finger) -> [f64; 2] {
    let (end, at) = finger.trail[finger.trail.len() - 1];
    let recent = finger.trail.iter().find(|point| point.0 >= end - SPEED_TIME);
    let &(start, from) = recent.unwrap_or(&finger.trail[0]);
    let seconds = (end - start).max(1) as f64 / 1e6;
    [at.0 - from.0, at.1 - from.1].map(|travel| f64::from(travel.abs()) / seconds)
}

#[cfg(test)]
mod tests;
