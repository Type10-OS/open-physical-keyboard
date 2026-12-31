// SPDX-License-Identifier: MIT

//! The key surface: puts its frames together and gives each touch to a mode.
//!
//! There are two modes: one by default, one while the side key is held or after a tap on
//! Fn. A touch gets its mode when it becomes a swipe and keeps it until the finger
//! lifts. Fn cannot be held for this: the surface reports nothing meanwhile.
//!
//! Fingers also slide on the keys while typing. A finger that is on the keys within
//! `Settings::pause` after a key press does nothing until it is lifted, unless the side key is
//! held.

use super::*;
use cursor::Cursor;
use trackpad::Trackpad;

/// What a finger on the surface does. The values are those of the settings.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Mode {
    Off = 0,
    Scroll = 1,
    Cursor = 2,
    Trackpad = 3,
}

impl Mode {
    pub const ALL: [Mode; 4] = [Mode::Off, Mode::Scroll, Mode::Cursor, Mode::Trackpad];
}

/// Keys that type nothing by themselves and start no pause, as Fn: Ctrl, Shift, Alt, Meta, Home,
/// Back and Recents. `Phone::quiet_keys` has those with other codes.
const NOT_TYPING: [u16; 12] = [29, 42, 54, 56, 97, 100, 102, 125, 126, 158, 172, 580];
/// Fn held for longer is not a tap.
const FN_TAP: Micros = 500_000;
/// In trackpad mode, touches that land this close to the right edge scroll.
const STRIP_MM: i32 = 6;

pub struct Surface<W> {
    settings: Settings,
    /// The virtual devices, once a mode needs them.
    pub scroll: Option<Touch<W>>,
    pub cursor: Option<Cursor<W>>,
    pub trackpad: Option<Trackpad<W>>,
    /// The mode of the current touch, and when and where that landed.
    mode: Mode,
    landed: Option<(Micros, Point)>,
    /// When the pause after the last key press ends.
    paused_until: Micros,
    /// Whether the side key is down.
    side: bool,
    /// Whether Fn has switched to the second mode.
    switched: bool,
    /// When Fn went down, if no other key was pressed since.
    fn_down: Option<Micros>,
    /// Whether a text field has the focus.
    pub text_field: bool,
    /// Whether a screen reader takes touches as its own gestures.
    pub exploring: bool,
    /// See `app_columns`.
    pub app: Option<Point>,
    /// Text cursor and pointer do nothing while the display is off: Android would
    /// switch it on.
    pub display_on: bool,
    /// Contacts of the frame being read.
    contacts: Vec<Point>,
    x: Option<i32>,
    y: Option<i32>,
    /// Whether events were lost from the frame being read.
    dropped: bool,
}

impl Surface<File> {
    /// Creates the virtual devices of the modes in use beforehand, because Android takes a
    /// while to open them.
    pub fn set_up(&mut self) -> io::Result<()> {
        let settings = self.settings;
        let trackpad = settings.uses(Mode::Trackpad);
        // Kept once created.
        if self.scroll.is_none() && (settings.uses(Mode::Scroll) || trackpad) {
            let screen = create_touchscreen(&settings.phone)?;
            self.scroll = Some(Touch::new(screen, wheel::create()?, settings));
        }
        if self.cursor.is_none() && settings.uses(Mode::Cursor) {
            self.cursor = Some(Cursor::new(cursor::create_keyboard()?, settings));
        }
        if self.trackpad.is_none() && trackpad {
            self.trackpad = Some(Trackpad::new(trackpad::create(&settings.phone)?, settings));
        }
        // Removes the pointer and its page in Android's settings.
        if self.trackpad.is_some() && !trackpad && !self.busy() {
            self.trackpad = None;
        }
        Ok(())
    }
}

impl<W: Write> Surface<W> {
    pub fn new(settings: Settings) -> Self {
        Surface {
            settings,
            scroll: None,
            cursor: None,
            trackpad: None,
            mode: Mode::Off,
            landed: None,
            paused_until: 0,
            side: false,
            switched: false,
            fn_down: None,
            text_field: false,
            exploring: false,
            app: None,
            display_on: true,
            contacts: Vec::new(),
            x: None,
            y: None,
            dropped: false,
        }
    }

    /// Applies the settings from the next swipe on.
    pub fn set(&mut self, settings: Settings) {
        self.settings = settings;
        self.switched &= settings.fn_key;
        self.scroll.iter_mut().for_each(|scroll| scroll.settings = settings);
        self.cursor.iter_mut().for_each(|cursor| cursor.settings = settings);
        self.trackpad.iter_mut().for_each(|trackpad| trackpad.settings = settings);
    }

    /// Whether the devices have to be read.
    pub fn in_use(&self) -> bool {
        self.settings.mode != Mode::Off || self.settings.second != Mode::Off || self.busy()
    }

    /// Whether no finger is down.
    pub fn idle(&self) -> bool {
        self.landed.is_none()
    }

    /// Whether the current touch has become a swipe.
    pub fn busy(&self) -> bool {
        match self.mode {
            Mode::Off => false,
            Mode::Scroll => self.scroll.as_ref().is_some_and(Touch::swiping),
            Mode::Cursor => self.cursor.as_ref().is_some_and(Cursor::busy),
            Mode::Trackpad => self.trackpad.as_ref().is_some_and(Trackpad::busy),
        }
    }

    /// The mode the user chose for now.
    fn chosen(&self) -> Mode {
        if self.side != self.switched { self.settings.second } else { self.settings.mode }
    }

    /// The mode of a touch that landed at `at`.
    fn mode_at(&self, at: Point) -> Mode {
        let phone = self.settings.phone;
        let strip = phone.display.0 - STRIP_MM * phone.units_per_mm;
        match self.chosen() {
            Mode::Trackpad if at.0 >= strip => Mode::Scroll,
            Mode::Cursor | Mode::Trackpad if !self.display_on => Mode::Off,
            mode => mode,
        }
    }

    /// Whether the wheel scrolls: a touch could end the typing, or be a gesture of the screen
    /// reader.
    fn by_wheel(&self) -> bool {
        self.text_field || self.exploring
    }

    /// Handles one event from the keys at the side.
    pub fn side_event(&mut self, event: &Event) {
        match (event.kind, event.code) {
            (EV_KEY, code) if code == self.settings.phone.side_key => self.side = event.value != 0,
            (EV_SYN, SYN_DROPPED) => self.side = false,
            _ => {}
        }
    }

    /// Handles one event from the keyboard.
    pub fn key_event(&mut self, event: &Event) -> io::Result<()> {
        let is_fn = event.kind == EV_KEY && event.code == self.settings.phone.fn_key;
        match (event.kind, event.code, event.value) {
            (_, _, 1) if is_fn => self.fn_down = Some(event.time),
            (_, _, 0) if is_fn => {
                let tap = self.fn_down.take().is_some_and(|down| event.time - down < FN_TAP);
                self.switched ^= tap && self.settings.fn_key;
            }
            (EV_KEY, _, 1) | (EV_SYN, SYN_DROPPED, _) => self.fn_down = None,
            _ => {}
        }
        // Lost events are most likely key presses.
        let lost = (event.kind, event.code) == (EV_SYN, SYN_DROPPED);
        let quiet = NOT_TYPING.iter().chain(&self.settings.phone.quiet_keys);
        let typing = !is_fn && !quiet.into_iter().any(|&code| code == event.code);
        let typed = event.kind == EV_KEY && event.value != 0 && typing;
        if (lost || typed) && self.settings.pause > 0 {
            self.paused_until = event.time + self.settings.pause;
        }
        self.scroll.iter_mut().try_for_each(|scroll| scroll.key_event(event))?;
        self.cursor.iter_mut().try_for_each(|cursor| cursor.key_event(event))?;
        self.trackpad.iter_mut().try_for_each(|trackpad| trackpad.key_event(event))
    }

    /// Handles one event from the surface.
    pub fn surface_event(&mut self, event: &Event) -> io::Result<()> {
        let phone = &self.settings.phone;
        match (event.kind, event.code) {
            (EV_ABS, ABS_MT_POSITION_X) => self.x = Some(phone.on_display(event.value)),
            (EV_ABS, ABS_MT_POSITION_Y) => self.y = Some(phone.on_display(event.value)),
            (EV_SYN, SYN_MT_REPORT) => self.contacts.extend(self.x.take().zip(self.y.take())),
            (EV_SYN, SYN_DROPPED) => {
                // The finger may have been lifted meanwhile. Every frame lists all
                // contacts, so tracking can start again with the next whole one.
                self.dropped = true;
                self.landed = None;
                self.release(event.time)?;
                self.cursor.iter_mut().for_each(Cursor::forget_lift);
            }
            (EV_SYN, SYN_REPORT) => {
                let contacts = std::mem::take(&mut self.contacts);
                if !std::mem::take(&mut self.dropped) {
                    self.frame(event.time, contacts)?;
                }
            }
            _ => {}
        }
        Ok(())
    }

    fn frame(&mut self, time: Micros, contacts: Vec<Point>) -> io::Result<()> {
        let resting = self.landed.is_some();
        self.landed = contacts.first().map(|&at| self.landed.unwrap_or((time, at)));
        if let Some((_, at)) = self.landed.filter(|_| !self.busy()) {
            let by_wheel = self.by_wheel();
            if let Some(scroll) = &mut self.scroll {
                scroll.set_by_wheel(by_wheel);
                scroll.screen.app = self.app;
            }
            let mode = self.mode_at(at);
            if mode != self.mode {
                self.release(time)?;
                self.mode = mode;
                self.trackpad.iter_mut().for_each(|trackpad| trackpad.stale |= resting);
            }
        }
        if contacts.is_empty() {
            self.trackpad.iter_mut().for_each(|trackpad| trackpad.stale = false);
        }
        if self.is_paused() {
            return self.release(time);
        }
        match self.mode {
            Mode::Off => Ok(()),
            Mode::Scroll => {
                self.scroll.iter_mut().try_for_each(|s| s.frame(time, contacts.clone()))
            }
            Mode::Cursor => self.cursor.iter_mut().try_for_each(|c| c.frame(time, &contacts)),
            Mode::Trackpad => self.trackpad.iter_mut().try_for_each(|t| t.frame(time, &contacts)),
        }
    }

    /// Whether the touch was on the keys during the pause. One that became a swipe with
    /// the side key goes on without it.
    fn is_paused(&self) -> bool {
        let during = self.landed.is_some_and(|(time, _)| time < self.paused_until);
        during && !self.side && !self.busy()
    }

    /// Ends the current touch in every mode.
    fn release(&mut self, time: Micros) -> io::Result<()> {
        self.scroll.iter_mut().try_for_each(|scroll| scroll.release(time))?;
        self.cursor.iter_mut().for_each(Cursor::release);
        self.trackpad.iter_mut().try_for_each(|trackpad| trackpad.release(time))
    }

    /// Forgets what the devices reported, before they are closed.
    pub fn forget(&mut self) {
        self.scroll.iter_mut().for_each(|scroll| {
            scroll.fingers.clear();
            scroll.wheel.stop();
        });
        // A Shift let go of meanwhile would go unnoticed.
        self.cursor = None;
        (self.landed, self.side, self.switched, self.fn_down) = (None, false, false, None);
    }

    /// Drops the virtual devices after an error.
    pub fn tear_down(&mut self) {
        self.forget();
        (self.scroll, self.trackpad) = (None, None);
    }

    pub fn is_flinging(&self) -> bool {
        self.scroll.as_ref().is_some_and(|scroll| scroll.wheel.deadline().is_some())
    }

    pub fn stop_fling(&mut self) {
        self.scroll.iter_mut().for_each(|scroll| scroll.wheel.stop());
    }

    /// When `expire` has something to do.
    pub fn deadline(&self) -> Option<Micros> {
        let scroll = self.scroll.as_ref().and_then(Touch::deadline);
        let fling = self.scroll.as_ref().and_then(|scroll| scroll.wheel.deadline());
        let trackpad = self.trackpad.as_ref().and_then(Trackpad::deadline);
        scroll.into_iter().chain(fling).chain(trackpad).min()
    }

    /// Does what is due without an event from the surface.
    pub fn expire(&mut self, time: Micros) -> io::Result<()> {
        if !self.by_wheel() {
            // Another window may be there by now.
            self.stop_fling();
        }
        if let Some(scroll) = &mut self.scroll {
            scroll.expire(time)?;
            scroll.wheel.expire(time)?;
        }
        self.trackpad.iter_mut().try_for_each(|trackpad| trackpad.expire(time))
    }
}

/// The contact nearest to `at`. The driver allows two contacts.
pub fn nearest(contacts: &[Point], at: Option<Point>) -> Option<Point> {
    contacts.iter().copied().min_by_key(|&contact| at.map_or(0, |at| distance(contact, at)))
}
