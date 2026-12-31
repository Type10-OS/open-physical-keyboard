// SPDX-License-Identifier: MIT

//! Daemon for a keyboard with a touch surface and a backlight.
//!
//! Reads the raw surface, which Android ignores (excluded-input-devices.xml), and passes swipes
//! on through virtual input devices: a touchscreen (this file), a wheel (`wheel`), arrow keys
//! (`cursor`) or a trackpad (`trackpad`). `surface` chooses between them. The surface is not
//! grabbed, so other readers still work.
//!
//! A touch is only known to be a swipe once it has moved, so its start is written late, with
//! the times at which it happened. Android derives the fling speed from them.
//!
//! Also sets the keyboard backlight from the display brightness, the settings and the time
//! since the last key press. That goes on when an input device fails.
//!
//! Both the user's settings and the description of the phone are system properties, see
//! `Settings`, `Phone`, `Levels` and `Inputs`. Lengths are in units of the surface or pixels of the
//! display, which are the same, see `Phone::on_display`: about 16 per millimetre.

use std::convert::Infallible;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::ops::RangeInclusive;
use std::os::fd::AsRawFd;
use std::process::ExitCode;
use std::time::{Duration, Instant};

mod android;
mod cursor;
mod inputs;
mod surface;
mod trackpad;
mod wheel;

use android::{log, properties};
use inputs::{Event, Inputs, Retry};
use surface::{Mode, Surface};
use wheel::Wheel;

extern "C" {
    fn ioctl(fd: i32, request: i32, ...) -> i32;
    fn poll(fds: *mut PollFd, nfds: u64, timeout: i32) -> i32;
    fn clock_gettime(clock: i32, time: *mut [i64; 2]) -> i32;
}

#[repr(C)]
struct PollFd {
    fd: i32,
    events: i16,
    revents: i16,
}

const CLOCK_MONOTONIC: i32 = 1;
const CLOCK_BOOTTIME: i32 = 7;
const UI_SET_EVBIT: u32 = 0x4004_5564;
const UI_SET_KEYBIT: u32 = 0x4004_5565;
const UI_SET_RELBIT: u32 = 0x4004_5566;
const UI_SET_ABSBIT: u32 = 0x4004_5567;
const UI_SET_PROPBIT: u32 = 0x4004_556e;
const UI_DEV_SETUP: u32 = 0x405c_5503;
const UI_ABS_SETUP: u32 = 0x401c_5504;
const UI_DEV_CREATE: u32 = 0x5501;

const EV_SYN: u16 = 0;
const EV_KEY: u16 = 1;
const EV_REL: u16 = 2;
const EV_ABS: u16 = 3;
const SYN_REPORT: u16 = 0;
const SYN_MT_REPORT: u16 = 2;
const SYN_DROPPED: u16 = 3;
const BTN_TOUCH: u16 = 0x14a;
const ABS_MT_SLOT: u16 = 0x2f;
const ABS_MT_POSITION_X: u16 = 0x35;
const ABS_MT_POSITION_Y: u16 = 0x36;
const ABS_MT_TOOL_TYPE: u16 = 0x37;
const ABS_MT_TRACKING_ID: u16 = 0x39;
const MT_TOOL_FINGER: i32 = 0;
const MT_TOOL_PALM: i32 = 2;
const INPUT_PROP_DIRECT: i32 = 1;

/// Bytes in `struct input_event` on 64-bit Linux.
const EVENT_SIZE: usize = 24;
/// Keeps the start of a touch out of the back-gesture zones at the edges of the
/// picture, which are up to 75 pixels wide, and off the edges of a narrower app. This and the
/// next two are for 300 dpi, see `Phone::pixels`.
const X_MARGIN: i32 = 80;
/// Pixels a touch must move on the display before it is shown: more than Android's touch
/// slop, 15 at the default display size.
const MIN_SHOWN: i32 = 16;
/// Exceeds the touch slop at every display size; at the largest it is 23 pixels.
/// A touch that moved less is cancelled when it ends or gets `MAX_UNCLEAR` old.
const MIN_CLEAR: i32 = 24;
/// Less than Android's shortest long-press delay: 400 ms, in the launcher 300 ms.
const MAX_UNCLEAR: Micros = 250_000;
/// Surface units a finger can move between two frames: twice Android's maximum fling speed.
const MAX_STEP: i32 = 300;
/// How far back the start of a replayed touch may lie. Android runs its press (100 ms) and
/// long-press timers from there.
const HISTORY: Micros = 80_000;
/// Android discards earlier positions after a gap of more than 40 ms.
const STOP_GAP: Micros = 42_000;
/// Surface units of travel before `HISTORY` that would distort the fling speed.
const DRIFT: i32 = 4;

const BACKLIGHT_POLL: Duration = Duration::from_millis(250);

/// What the daemon has to know about the phone, from read-only properties. The makefile of the
/// product sets them, see docs/port.md.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
struct Phone {
    display: Point,
    /// The surface is as wide as the display. How many units its driver counts from left to right;
    /// everything else here is in pixels of the display.
    surface_units: i32,
    surface_height: i32,
    units_per_mm: i32,
    /// Dots per inch as Android counts them, at the default display size.
    density: i32,
    /// Codes of the keys that change the mode, 0 for none.
    side_key: u16,
    fn_key: u16,
    /// Codes of other keys that type nothing, besides those in `surface`; the rest is 0.
    quiet_keys: [u16; 8],
}

impl Phone {
    /// Or the name of a property that is missing or not a positive number.
    fn read(get: impl Fn(&str) -> String) -> Result<Phone, &'static str> {
        let number = |name| get(name).parse().ok().filter(|&n| n > 0).ok_or(name);
        let key = |name| get(name).parse().unwrap_or(0);
        let mut quiet_keys = [0; 8];
        let quiet = get("ro.opk.key.quiet");
        for (key, code) in quiet_keys.iter_mut().zip(quiet.split(',')) {
            *key = code.parse().unwrap_or(0);
        }
        let display = (number("ro.opk.display.width")?, number("ro.opk.display.height")?);
        let surface_units = number("ro.opk.touchpad.width").unwrap_or(display.0);
        let pixels = |units: i32| units * display.0 / surface_units;
        Ok(Phone {
            display,
            surface_units,
            surface_height: pixels(number("ro.opk.touchpad.height")?),
            units_per_mm: pixels(number("ro.opk.touchpad.units_per_mm")?),
            density: number("ro.sf.lcd_density")?,
            side_key: key("ro.opk.key.side"),
            fn_key: key("ro.opk.key.fn"),
            quiet_keys,
        })
    }

    /// A coordinate as the driver reports it, in pixels of the display. 0 if nothing is known
    /// about the surface, whose events still arrive while the keys are read for the backlight.
    fn on_display(&self, units: i32) -> i32 {
        units * self.display.0 / self.surface_units.max(1)
    }

    /// As many pixels of this display as `pixels` at 300 dpi.
    fn pixels(&self, pixels: i32) -> i32 {
        pixels * self.density / 300
    }

    /// Added to surface Y so that swipes land in the middle of the display.
    fn y_offset(&self) -> i32 {
        (self.display.1 - self.surface_height) / 2
    }
}

/// Levels of the keyboard backlight as its driver counts them, from read-only properties.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Levels {
    /// The least one that lights the keys.
    min: i32,
    /// With the darkest and with the brightest display.
    dimmest: i32,
    max: i32,
}

impl Levels {
    fn read(get: impl Fn(&str) -> String) -> Levels {
        let number = |name: &str, default: i32| {
            let value = get(&format!("ro.opk.backlight.{name}")).parse().ok();
            value.filter(|&value| value > 0).unwrap_or(default)
        };
        let max = number("max", 100);
        Levels { min: number("min", 1), dimmest: number("dimmest", max / 5), max }
    }
}

/// Properties with whole numbers; on and off are 1 and 0. A missing, malformed or
/// out-of-range value is the default. KeyboardSettings.java has the same table.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Settings {
    phone: Phone,
    levels: Levels,
    /// What a finger on the surface does, and what it does while the side key is held.
    mode: Mode,
    second: Mode,
    /// Whether a tap on Fn switches between the two as well.
    fn_key: bool,
    /// Display pixels per 100 surface units.
    speed: i32,
    sideways: bool,
    reverse: bool,
    /// Surface units a finger must travel before a touch counts as a swipe.
    travel: i32,
    /// How long after a key press fingers are ignored, see `surface`.
    pause: Micros,
    /// Surface units per character in cursor mode.
    cursor_step: i32,
    /// Whether a tap followed by a touch holds the trackpad's button.
    drag: bool,
    backlight: bool,
    /// Whether the keyboard backlight dims with the display, and turns off with it.
    dim: bool,
    turn_off: bool,
    /// How long after the last key press it turns off, 0 for never.
    timeout: Micros,
    /// Percent of the usual keyboard backlight.
    level: i32,
    /// Pixel columns with a picture, in the middle of the display. For a ROM that
    /// narrows the picture; Android ignores touches that start beside them.
    width: i32,
}

impl Settings {
    fn read(phone: Phone, get: impl Fn(&str) -> String) -> Settings {
        let number = |name: &str, range: RangeInclusive<i32>, default: i32| {
            let value = get(&format!("persist.opk.{name}")).parse().ok();
            value.filter(|value| range.contains(value)).unwrap_or(default)
        };
        let flag = |name: &str, default: bool| number(name, 0..=1, default.into()) == 1;
        let mode =
            |name: &str, default: Mode| Mode::ALL[number(name, 0..=3, default as i32) as usize];
        let columns = phone.display.0;
        Settings {
            phone,
            levels: Levels::read(&get),
            mode: mode("touchpad", Mode::Scroll),
            second: mode("touchpad.second", Mode::Cursor),
            fn_key: flag("touchpad.fn", false),
            speed: number("swipe.speed", 50..=200, 100),
            sideways: flag("swipe.sideways", true),
            reverse: flag("swipe.reverse", false),
            travel: number("swipe.travel", 16..=60, 24),
            pause: Micros::from(number("swipe.pause", 0..=1000, 0)) * 1000,
            cursor_step: number("cursor.step", 24..=120, 40),
            drag: flag("trackpad.drag", true),
            backlight: flag("backlight", true),
            dim: flag("backlight.dim", true),
            turn_off: flag("backlight.turn_off", true),
            timeout: Micros::from(number("backlight.timeout", 0..=600, 0)) * 1_000_000,
            level: number("backlight.level", 10..=100, 100),
            width: number("display.width", columns / 2..=columns, columns),
        }
    }

    /// Whether one of the modes is `mode`.
    fn uses(&self, mode: Mode) -> bool {
        self.mode == mode || self.second == mode
    }

    /// Display pixels per 100 surface units along each axis.
    fn scale(&self) -> Point {
        let speed = if self.reverse { -self.speed } else { self.speed };
        (if self.sideways { speed } else { 0 }, speed)
    }

    /// Whether a finger that went from `from` to `to` is swiping. Without
    /// sideways swipes it has to move more up or down than sideways. `shown` is
    /// the least travel on the display.
    fn is_swipe(&self, from: Point, to: Point, shown: i32) -> bool {
        let (x, y) = ((to.0 - from.0).abs(), (to.1 - from.1).abs());
        let travel = if self.sideways { x.max(y) } else { y };
        (self.sideways || y >= x) && travel >= self.travel && scaled(travel, self.speed) >= shown
    }
}

/// `travel` times `percent`, rounded to the nearest pixel.
fn scaled(travel: i32, percent: i32) -> i32 {
    ((travel * percent) as f32 / 100.0).round() as i32
}

/// Display brightness from 0 to 1, or `None` while the display is off or the phone asleep. This
/// and the next three come from system_server (patches/frameworks/base).
fn display_brightness() -> Option<f32> {
    let brightness: Option<f32> = properties::get("sys.opk.display_brightness").parse().ok();
    brightness.filter(|&brightness| brightness >= 0.0)
}

/// Whether a text field has the focus and takes input.
fn in_text_field() -> bool {
    properties::get("sys.opk.text_field") == "1"
}

/// Whether a screen reader takes touches as its own gestures.
fn is_exploring() -> bool {
    properties::get("sys.opk.touch_exploration") == "1"
}

/// The columns of the app in front, unless it fills the picture: the first, and the one after
/// the last.
fn app_columns() -> Option<Point> {
    parse_columns(&properties::get("sys.opk.app_columns"))
}

fn parse_columns(value: &str) -> Option<Point> {
    let (first, end) = value.split_once(' ')?;
    Some((first.parse().ok()?, end.parse().ok()?))
}

/// Keyboard backlight level for a display brightness, in proportion to it if the
/// backlight dims with the display. A display that is off then counts as darkest.
fn key_level(display: Option<f32>, settings: &Settings) -> i32 {
    if !settings.backlight || settings.turn_off && display.is_none() {
        return 0;
    }
    let brightness = if settings.dim { display.unwrap_or(0.0).clamp(0.0, 1.0) } else { 1.0 };
    let Levels { min, dimmest, max } = settings.levels;
    let level = (dimmest + ((max - dimmest) as f32 * brightness) as i32) * settings.level / 100;
    level.max(min)
}

/// The keyboard backlight, and what it depends on besides the settings.
#[derive(Default)]
struct Backlight {
    /// The driver's file, which takes a level, 0 for off. Empty if the phone has none.
    node: String,
    retry: Retry,
    /// The level now set, if setting it worked.
    level: Option<i32>,
    /// When the keys were last used, the display turned on or a setting changed, by
    /// `boot_time`.
    used: Micros,
    /// Whether it is off because that was too long ago.
    expired: bool,
    display_on: bool,
}

impl Backlight {
    /// Whether the use of the keys matters: with a timeout, unless it is off anyway.
    fn needs_keys(&self, settings: &Settings) -> bool {
        settings.backlight && settings.timeout > 0 && (self.display_on || !settings.turn_off)
    }

    /// The level for now. The display turning on restarts the timeout.
    fn update(&mut self, time: Micros, display: Option<f32>, settings: &Settings) -> i32 {
        if display.is_some() && !self.display_on {
            self.used = time;
        }
        self.display_on = display.is_some();
        self.expired = settings.timeout > 0 && time - self.used >= settings.timeout;
        if self.expired { 0 } else { key_level(display, settings) }
    }

    /// Only writes a new level: every write blanks the light for a moment.
    fn sync(&mut self, settings: &Settings) {
        let level = self.update(boot_time(), display_brightness(), settings);
        if self.level == Some(level) || !self.retry.is_due(now()) {
            return;
        }
        let written = match &*self.node {
            "" => Ok(()),
            node => fs::write(node, level.to_string()),
        };
        self.level = written.is_ok().then_some(level);
        match written {
            Ok(()) => self.retry.worked(),
            Err(error) => {
                if self.retry.failed(now()) {
                    log::error(&format!("{}: {error}", self.node));
                }
            }
        }
    }
}

/// Microseconds on the monotonic clock, the one Android uses for touches.
type Micros = i64;
type Point = (i32, i32);

fn now() -> Micros {
    read_clock(CLOCK_MONOTONIC)
}

/// Microseconds on the clock that goes on while the phone sleeps, so that the backlight
/// timeout does too.
fn boot_time() -> Micros {
    read_clock(CLOCK_BOOTTIME)
}

fn read_clock(clock: i32) -> Micros {
    let mut time = [0; 2];
    // SAFETY: a timespec is two 64-bit numbers.
    unsafe { clock_gettime(clock, &mut time) };
    time[0] * 1_000_000 + time[1] / 1000
}

fn check(ret: i32) -> io::Result<()> {
    if ret < 0 { Err(io::Error::last_os_error()) } else { Ok(()) }
}

/// An axis of a virtual device: code, minimum, maximum, units per millimetre.
type Axis = (u16, i32, i32, i32);

/// Creates a virtual input device. Android merges devices with equal ids, so
/// each has its own `product`.
fn create_device(
    name: &str,
    product: u8,
    property: Option<i32>,
    keys: &[u16],
    axes: &[Axis],
    wheel: Option<u16>,
) -> io::Result<File> {
    let file = OpenOptions::new().write(true).open("/dev/uinput")?;
    let fd = file.as_raw_fd();
    // SAFETY: the requests take a number or read a buffer of the size of their structure.
    unsafe {
        check(ioctl(fd, UI_SET_EVBIT as i32, EV_KEY as i32))?;
        for &key in keys {
            check(ioctl(fd, UI_SET_KEYBIT as i32, key as i32))?;
        }
        if let Some(property) = property {
            check(ioctl(fd, UI_SET_PROPBIT as i32, property))?;
        }
        if !axes.is_empty() {
            check(ioctl(fd, UI_SET_EVBIT as i32, EV_ABS as i32))?;
        }
        for &(code, min, max, resolution) in axes {
            check(ioctl(fd, UI_SET_ABSBIT as i32, code as i32))?;
            // struct uinput_abs_setup: code, padding, then input_absinfo (value,
            // minimum, maximum, fuzz, flat, resolution).
            let mut abs = [0u8; 28];
            abs[0..2].copy_from_slice(&code.to_ne_bytes());
            abs[8..12].copy_from_slice(&min.to_ne_bytes());
            abs[12..16].copy_from_slice(&max.to_ne_bytes());
            abs[24..28].copy_from_slice(&resolution.to_ne_bytes());
            check(ioctl(fd, UI_ABS_SETUP as i32, abs.as_ptr()))?;
        }
        if let Some(wheel) = wheel {
            check(ioctl(fd, UI_SET_EVBIT as i32, EV_REL as i32))?;
            check(ioctl(fd, UI_SET_RELBIT as i32, wheel as i32))?;
        }
        // struct uinput_setup: input_id (bus 0x06 virtual, product at offset 4),
        // name[80], ff_effects_max.
        let mut setup = [0u8; 92];
        setup[0] = 0x06;
        setup[4] = product;
        setup[8..8 + name.len()].copy_from_slice(name.as_bytes());
        check(ioctl(fd, UI_DEV_SETUP as i32, setup.as_ptr()))?;
        check(ioctl(fd, UI_DEV_CREATE as i32))?;
    }
    Ok(file)
}

fn create_touchscreen(phone: &Phone) -> io::Result<File> {
    // Only slot 0 is used, but Android ignores slots with a maximum of 0 and would then lose
    // the axis that does not change.
    let axes = [
        (ABS_MT_SLOT, 0, 1, 0),
        (ABS_MT_TRACKING_ID, 0, 0xffff, 0),
        (ABS_MT_TOOL_TYPE, 0, MT_TOOL_PALM, 0),
        (ABS_MT_POSITION_X, 0, phone.display.0 - 1, 0),
        (ABS_MT_POSITION_Y, 0, phone.display.1 - 1, 0),
    ];
    // Launcher3 knows the device by this name, see patches/packages/apps/Launcher3.
    create_device("opk-touchscreen", 0, Some(INPUT_PROP_DIRECT), &[BTN_TOUCH], &axes, None)
}

/// The larger of the horizontal and vertical distance between two points.
fn distance(a: Point, b: Point) -> i32 {
    (a.0 - b.0).abs().max((a.1 - b.1).abs())
}

/// Where the events of a virtual device go.
struct Output<W> {
    file: W,
    last_time: Micros,
}

impl<W: Write> Output<W> {
    fn new(file: W) -> Self {
        Output { file, last_time: 0 }
    }

    /// Writes one frame. Times must not go backwards: Android would move the
    /// frame to the time of the previous one.
    fn frame(&mut self, time: Micros, events: &[(u16, u16, i32)]) -> io::Result<()> {
        self.last_time = self.last_time.max(time);
        let mut buf = Vec::with_capacity(EVENT_SIZE * 8);
        for (kind, code, value) in events.iter().chain(&[(EV_SYN, SYN_REPORT, 0)]) {
            buf.extend((self.last_time / 1_000_000).to_ne_bytes());
            buf.extend((self.last_time % 1_000_000).to_ne_bytes());
            buf.extend(kind.to_ne_bytes());
            buf.extend(code.to_ne_bytes());
            buf.extend(value.to_ne_bytes());
        }
        self.file.write_all(&buf)
    }
}

/// The virtual touchscreen, which shows at most one touch.
struct Screen<W> {
    out: Output<W>,
    last_id: i32,
    /// Where the current touch started, on the surface and on the display.
    start: (Point, Point),
    started: Micros,
    /// Display pixels per 100 surface units. Fixed for the whole touch.
    scale: Point,
    /// How far the current touch has been from its start.
    reach: i32,
    /// `MIN_CLEAR` on this display.
    min_clear: i32,
    /// See `app_columns`.
    app: Option<Point>,
}

impl<W: Write> Screen<W> {
    /// The first and last column where a touch may start: in the app, but not at its edges.
    fn start_columns(&self, settings: &Settings) -> Point {
        let bar = (settings.phone.display.0 - settings.width) / 2;
        let width = settings.phone.display.0 - 2 * bar;
        let margin = settings.phone.pixels(X_MARGIN);
        let picture = 0..=width;
        let (first, end) = self
            .app
            .filter(|app| picture.contains(&app.0) && picture.contains(&app.1))
            .filter(|app| app.1 - app.0 > 2 * margin)
            .unwrap_or((0, width));
        (bar + first + margin, bar + end - 1 - margin)
    }

    fn put_down(&mut self, time: Micros, at: Point, settings: &Settings) -> io::Result<()> {
        // Moving the whole touch keeps its movement exact. Android accepts moves
        // beyond the edge of the app, only the start has to be in it.
        let (first, last) = self.start_columns(settings);
        let (x, y) = (at.0.clamp(first, last), at.1 + settings.phone.y_offset());
        self.start = (at, (x, y));
        self.scale = settings.scale();
        self.reach = 0;
        self.last_id = (self.last_id + 1) & 0x7fff;
        self.out.frame(
            time,
            &[
                (EV_ABS, ABS_MT_SLOT, 0),
                (EV_ABS, ABS_MT_TRACKING_ID, self.last_id),
                (EV_ABS, ABS_MT_TOOL_TYPE, MT_TOOL_FINGER),
                (EV_KEY, BTN_TOUCH, 1),
                (EV_ABS, ABS_MT_POSITION_X, x),
                (EV_ABS, ABS_MT_POSITION_Y, y),
            ],
        )?;
        self.started = self.out.last_time;
        Ok(())
    }

    /// Scales the travel since the start, not each step, so that fractions of a
    /// pixel are never lost.
    fn move_to(&mut self, time: Micros, at: Point) -> io::Result<()> {
        let (from, start) = self.start;
        let x = start.0 + scaled(at.0 - from.0, self.scale.0);
        let y = start.1 + scaled(at.1 - from.1, self.scale.1);
        self.reach = self.reach.max(distance((x, y), start));
        self.out.frame(time, &[(EV_ABS, ABS_MT_POSITION_X, x), (EV_ABS, ABS_MT_POSITION_Y, y)])
    }

    /// Ends the touch where it is, which can start a fling.
    fn finish(&mut self, time: Micros) -> io::Result<()> {
        if self.reach < self.min_clear { self.cancel(time) } else { self.lift(time) }
    }

    fn lift(&mut self, time: Micros) -> io::Result<()> {
        self.out.frame(time, &[(EV_ABS, ABS_MT_TRACKING_ID, -1), (EV_KEY, BTN_TOUCH, 0)])
    }

    /// Ends the touch without a tap or fling. Android cancels a touch that
    /// turns into a palm.
    fn cancel(&mut self, time: Micros) -> io::Result<()> {
        self.out.frame(time, &[(EV_ABS, ABS_MT_TOOL_TYPE, MT_TOOL_PALM)])?;
        self.lift(time)
    }
}

/// A finger on the surface.
struct Finger {
    /// Where its travel is measured from.
    origin: Point,
    /// Its positions in the last `HISTORY`, and the one before.
    trail: Vec<(Micros, Point)>,
    swiping: bool,
    /// Set once its touch was cancelled for being unclear: when it may be shown
    /// again, if it has then moved `MIN_CLEAR`.
    retry_at: Option<Micros>,
}

impl Finger {
    fn new(time: Micros, at: Point) -> Finger {
        Finger { origin: at, trail: vec![(time, at)], swiping: false, retry_at: None }
    }

    fn at(&self) -> Point {
        self.trail[self.trail.len() - 1].1
    }

    fn move_to(&mut self, time: Micros, at: Point) {
        self.trail.push((time, at));
        let old = self.trail.iter().take_while(|point| point.0 <= time - HISTORY).count();
        self.trail.drain(..old.saturating_sub(1));
    }
}

/// Finds swipes in the events of the surface and replays them on the display.
struct Touch<W> {
    screen: Screen<W>,
    /// Scrolls instead of the screen while `by_wheel`, which only changes between swipes.
    wheel: Wheel<W>,
    by_wheel: bool,
    /// Apply from the next swipe.
    settings: Settings,
    fingers: Vec<Finger>,
}

impl<W: Write> Touch<W> {
    fn new(screen: W, wheel: W, settings: Settings) -> Self {
        let start = ((0, 0), (0, 0));
        Touch {
            screen: Screen {
                out: Output::new(screen),
                last_id: 0,
                start,
                started: 0,
                scale: (0, 0),
                reach: 0,
                min_clear: settings.phone.pixels(MIN_CLEAR),
                app: None,
            },
            wheel: Wheel::new(wheel),
            by_wheel: false,
            settings,
            fingers: Vec::new(),
        }
    }

    /// Handles one event from the keys. A press ends a swipe without a fling.
    fn key_event(&mut self, event: &Event) -> io::Result<()> {
        // Lost events are most likely key presses.
        let lost = (event.kind, event.code) == (EV_SYN, SYN_DROPPED);
        if lost || event.kind == EV_KEY && event.value != 0 {
            self.release(event.time)?;
        }
        Ok(())
    }

    /// Not for use during a swipe. What a finger did so far does not count.
    fn set_by_wheel(&mut self, by_wheel: bool) {
        if std::mem::replace(&mut self.by_wheel, by_wheel) != by_wheel {
            self.fingers.clear();
        }
    }

    /// Handles one frame of the surface: the contacts that are down.
    fn frame(&mut self, time: Micros, contacts: Vec<Point>) -> io::Result<()> {
        if !contacts.is_empty() {
            self.wheel.stop();
        }
        self.track(time, contacts)
    }

    fn swiping(&self) -> bool {
        self.fingers.iter().any(|finger| finger.swiping)
    }

    /// When the touch on the display has to be cancelled unless it moves on.
    fn deadline(&self) -> Option<Micros> {
        let unclear = !self.by_wheel && self.swiping() && self.screen.reach < self.screen.min_clear;
        unclear.then_some(self.screen.started + MAX_UNCLEAR)
    }

    /// Cancels a touch past its deadline. The surface is silent while a finger rests, so this
    /// cannot wait for its next event. The finger is shown again if it moves on.
    fn expire(&mut self, time: Micros) -> io::Result<()> {
        if self.deadline().is_none_or(|deadline| time < deadline) {
            return Ok(());
        }
        for finger in self.fingers.iter_mut().filter(|finger| finger.swiping) {
            finger.swiping = false;
            finger.trail = vec![(time, finger.at())];
            finger.retry_at = Some(time + STOP_GAP);
        }
        self.screen.cancel(time)
    }

    /// Forgets all fingers, cancels the touch on the display and stops a fling.
    fn release(&mut self, time: Micros) -> io::Result<()> {
        self.wheel.stop();
        if self.fingers.drain(..).any(|finger| finger.swiping) && !self.by_wheel {
            self.screen.cancel(time)?;
        }
        Ok(())
    }

    /// Matches the contacts of a frame to the known fingers, nearest first, and replays the
    /// finger that is swiping. Contacts carry no identity, and their order can change.
    fn track(&mut self, time: Micros, mut contacts: Vec<Point>) -> io::Result<()> {
        let mut gone = std::mem::take(&mut self.fingers);
        while let Some((step, i, j)) = gone
            .iter()
            .enumerate()
            .flat_map(|(i, finger)| {
                contacts.iter().enumerate().map(move |(j, &at)| (distance(finger.at(), at), i, j))
            })
            .min()
        {
            if step > MAX_STEP {
                break;
            }
            let mut finger = gone.swap_remove(i);
            finger.move_to(time, contacts.swap_remove(j));
            self.fingers.push(finger);
        }
        if let Some(finger) = gone.iter().find(|finger| finger.swiping) {
            if self.by_wheel {
                // Another finger that is down already would not stop the fling while it rests.
                if self.fingers.is_empty() && contacts.is_empty() {
                    self.wheel.finish(time, finger);
                }
            } else {
                self.screen.finish(time)?;
            }
            for finger in &mut self.fingers {
                *finger = Finger::new(time, finger.at());
            }
        }
        self.fingers.extend(contacts.iter().map(|&at| Finger::new(time, at)));

        if let Some(finger) = self.fingers.iter().find(|finger| finger.swiping) {
            if self.by_wheel {
                return self.wheel.move_to(time, finger.at().1);
            }
            return self.screen.move_to(time, finger.at());
        }
        // The wheel only scrolls up and down.
        let sideways = self.settings.sideways && !self.by_wheel;
        let settings = Settings { sideways, ..self.settings };
        let moved = |finger: &&mut Finger| {
            let shown = if finger.retry_at.is_some() { MIN_CLEAR } else { MIN_SHOWN };
            let shown = settings.phone.pixels(shown);
            finger.retry_at.is_none_or(|at| time >= at)
                && settings.is_swipe(finger.origin, finger.at(), shown)
        };
        if let Some(finger) = self.fingers.iter_mut().find(moved) {
            finger.swiping = true;
            if self.by_wheel {
                self.wheel.start(finger.at().1, &settings);
                return Ok(());
            }
            return replay(&mut self.screen, finger, time, &settings);
        }
        Ok(())
    }
}

/// Starts a touch where the finger landed and repeats its moves up to `time`.
fn replay(
    screen: &mut Screen<impl Write>,
    finger: &Finger,
    time: Micros,
    settings: &Settings,
) -> io::Result<()> {
    let (since, first) = finger.trail[0];
    let down = since.max(time - HISTORY);
    // Travel before the trail appears as one jump. A gap keeps it out of the fling speed.
    let drifted = distance(first, finger.origin) >= DRIFT;
    let from = if drifted { down + STOP_GAP } else { down };
    screen.put_down(down, finger.origin, settings)?;
    for &(time, at) in finger.trail[1..].iter().filter(|point| point.0 >= from) {
        screen.move_to(time, at)?;
    }
    Ok(())
}

/// Passes on what the inputs in `ready` report: surface, keys and side keys.
fn pass_on(
    inputs: &mut Inputs,
    ready: [bool; 3],
    surface: &mut Surface<impl Write>,
) -> io::Result<()> {
    if ready[2] {
        inputs.side.read().iter().for_each(|event| surface.side_event(event));
    }
    if ready[1] {
        inputs.keys.read().iter().try_for_each(|event| surface.key_event(event))?;
    }
    if ready[0] {
        if !surface.busy() {
            surface.display_on = display_brightness().is_some();
        }
        inputs.pad.read().iter().try_for_each(|event| surface.surface_event(event))?;
    }
    if surface.is_flinging() && inputs.screen.is_touched() {
        surface.stop_fling();
    }
    surface.expire(now())
}

fn run() -> io::Result<Infallible> {
    let phone = match Phone::read(properties::get) {
        _ if properties::get("ro.opk.input.touchpad").is_empty() => None,
        Ok(phone) => Some(phone),
        Err(name) => {
            log::error(&format!("{name} is not set to a positive number: no swiping"));
            None
        }
    };
    let read_settings = || {
        let settings = Settings::read(phone.unwrap_or_default(), properties::get);
        if phone.is_none() {
            return Settings { mode: Mode::Off, second: Mode::Off, ..settings };
        }
        settings
    };
    // The serial is read first, so that no later change is missed.
    let mut serial = properties::serial();
    let mut settings = read_settings();
    let mut inputs = Inputs::new(properties::get);
    let mut surface: Surface<File> = Surface::new(settings);
    (surface.text_field, surface.exploring) = (in_text_field(), is_exploring());
    surface.app = app_columns();
    // For the virtual devices of the surface.
    let mut retry = Retry::default();
    let node = properties::get("ro.opk.backlight.node");
    let mut backlight = Backlight { node, ..Backlight::default() };
    let mut backlight_checked: Option<Instant> = None;
    // The serial for which the backlight was last set.
    let mut backlight_serial = None;

    loop {
        if !surface.in_use() {
            // Also while the keys are read for the backlight: a tap on Fn must not change
            // the mode then.
            surface.forget();
        }
        let mut ready = [false; 3];
        if surface.in_use() || backlight.needs_keys(&settings) {
            inputs.open();
            let left = surface.deadline().map_or(i64::MAX, |at| ((at - now()).max(0) + 999) / 1000);
            ready = inputs.wait(left.min(BACKLIGHT_POLL.as_millis() as i64) as i32)?;
        } else {
            inputs.close();
            // The display brightness is a property too, so there is nothing to poll.
            if backlight_serial == Some(serial) {
                properties::wait(serial);
            }
            // Dimming the display changes it with every frame.
            std::thread::sleep(BACKLIGHT_POLL);
        }

        let current = properties::serial();
        if current != serial {
            serial = current;
            let new = read_settings();
            if new != settings {
                // Lights the keys, so that the change is visible.
                settings = new;
                backlight.used = boot_time();
                surface.set(settings);
            }
            (surface.text_field, surface.exploring) = (in_text_field(), is_exploring());
            surface.app = app_columns();
        }

        let mut passed = Ok(());
        // Without the surface, Android would only show devices that do nothing.
        if retry.is_due(now()) && (inputs.pad.is_open() || !surface.in_use()) {
            passed = surface.set_up().map(|()| retry.worked());
        }
        if let Err(error) = passed.and_then(|()| pass_on(&mut inputs, ready, &mut surface)) {
            if retry.failed(now()) {
                log::error(&format!("virtual input devices: {error}"));
            }
            surface.tear_down();
        }

        // In a text field a finger on the keys is about to type; elsewhere it scrolls, and
        // the keys stay dark.
        let used = ready[1] || ready[0] && surface.text_field;
        if used {
            backlight.used = boot_time();
        }
        // The backlight node can be slow, so it waits while a finger is moving, unless the
        // keys are dark and needed.
        let idle = !ready.contains(&true) || surface.idle();
        if used && backlight.expired
            || idle && backlight_checked.is_none_or(|at| at.elapsed() >= BACKLIGHT_POLL)
        {
            // Without the keys there is no telling when they were last used.
            let timeout = if inputs.keys.is_open() { settings.timeout } else { 0 };
            backlight.sync(&Settings { timeout, ..settings });
            backlight_checked = Some(Instant::now());
            backlight_serial = backlight.level.map(|_| serial);
        }
    }
}

fn main() -> ExitCode {
    log::info("started");
    let Err(error) = run();
    log::error(&format!("stopped: {error}"));
    ExitCode::FAILURE
}

#[cfg(test)]
mod tests;
