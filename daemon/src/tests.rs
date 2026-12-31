// SPDX-License-Identifier: MIT

//! The daemon's output is read back the way the kernel and Android would: see
//! `Shown`. Times are in milliseconds.

use super::*;

/// Contacts of one surface frame; none means lifted.
pub type Frame = (f64, Vec<Point>);

/// One touch on the display.
#[derive(Default, Debug)]
pub struct Shown {
    path: Vec<(f64, Point)>,
    lifted: Option<f64>,
    cancelled: bool,
}

/// The whole surface with every mode, of which most tests use the default.
pub struct Surface {
    pub all: surface::Surface<Vec<u8>>,
}

/// The Titan 2 Elite.
pub const PHONE: Phone = Phone {
    display: (1080, 1200),
    surface_units: 1080,
    surface_height: 600,
    units_per_mm: 16,
    density: 300,
    side_key: 249,
    fn_key: 251,
    quiet_keys: [253, 0, 0, 0, 0, 0, 0, 0],
};
const LEVELS: Levels = Levels { min: 11, dimmest: 20, max: 100 };
const Y_OFFSET: i32 = 300;

/// Settings from properties, named without `persist.opk.`; the others are unset. The backlight is
/// that of the Titan 2 Elite.
fn settings(values: &[(&str, &str)]) -> Settings {
    settings_on(PHONE, values)
}

fn settings_on(phone: Phone, values: &[(&str, &str)]) -> Settings {
    Settings::read(phone, |name| {
        let value = values.iter().find(|value| name == format!("persist.opk.{}", value.0));
        match name {
            "ro.opk.backlight.min" => LEVELS.min.to_string(),
            "ro.opk.backlight.dimmest" => LEVELS.dimmest.to_string(),
            _ => value.map_or(String::new(), |value| value.1.into()),
        }
    })
}

/// Default of `travel`.
const SLOP: i32 = 24;

impl Surface {
    fn new() -> Surface {
        Surface::with(&[])
    }

    pub fn with(values: &[(&str, &str)]) -> Surface {
        Surface::on(PHONE, values)
    }

    pub fn on(phone: Phone, values: &[(&str, &str)]) -> Surface {
        let settings = settings_on(phone, values);
        let mut all = surface::Surface::new(settings);
        all.scroll = Some(Touch::new(Vec::new(), Vec::new(), settings));
        all.cursor = Some(cursor::Cursor::new(Vec::new(), settings));
        all.trackpad = Some(trackpad::Trackpad::new(Vec::new(), settings));
        Surface { all }
    }

    fn touch(&self) -> &Touch<Vec<u8>> {
        self.all.scroll.as_ref().unwrap()
    }

    fn send(&mut self, time: f64, kind: u16, code: u16, value: i32) {
        let event = Event { time: micros(time), kind, code, value };
        self.all.surface_event(&event).unwrap();
    }

    /// Time passes without events, as in the main loop.
    pub fn wait(&mut self, until: f64) {
        while let Some(deadline) = self.all.deadline().filter(|&at| at <= micros(until)) {
            self.all.expire(deadline).unwrap();
        }
    }

    pub fn frame(&mut self, time: f64, contacts: &[Point]) {
        self.wait(time);
        for &(x, y) in contacts {
            self.send(time, EV_ABS, ABS_MT_POSITION_X, x);
            self.send(time, EV_ABS, ABS_MT_POSITION_Y, y);
            self.send(time, EV_SYN, SYN_MT_REPORT, 0);
        }
        if contacts.is_empty() {
            self.send(time, EV_KEY, BTN_TOUCH, 0);
            self.send(time, EV_SYN, SYN_MT_REPORT, 0);
        }
        self.send(time, EV_SYN, SYN_REPORT, 0);
    }

    pub fn frames(&mut self, frames: &[Frame]) {
        frames.iter().for_each(|(time, contacts)| self.frame(*time, contacts));
    }

    pub fn key(&mut self, time: f64, kind: u16, code: u16, value: i32) {
        self.all.key_event(&Event { time: micros(time), kind, code, value }).unwrap();
    }

    /// The side key.
    pub fn side(&mut self, time: f64, value: i32) {
        self.all.side_event(&Event { time: micros(time), kind: EV_KEY, code: 249, value });
    }

    /// Events of a virtual device: time, code, value.
    fn events(out: &[u8], kind: u16, codes: &[u16]) -> Vec<(f64, u16, i32)> {
        let event = |ev: &[u8]| {
            let long = |i: usize| i64::from_ne_bytes(ev[i..i + 8].try_into().unwrap());
            let short = |i: usize| u16::from_ne_bytes([ev[i], ev[i + 1]]);
            let value = i32::from_ne_bytes(ev[20..24].try_into().unwrap());
            let time = (long(0) * 1_000_000 + long(8)) as f64 / 1000.0;
            (short(16) == kind && codes.contains(&short(18))).then_some((time, short(18), value))
        };
        out.chunks_exact(EVENT_SIZE).filter_map(event).collect()
    }

    /// Arrows and Shifts of the virtual keyboard as code and value.
    pub fn typed(&self) -> Vec<(u16, i32)> {
        let out = &self.all.cursor.as_ref().unwrap().out.file;
        Self::events(out, EV_KEY, &[42, 103, 105, 106, 108]).iter().map(|key| (key.1, key.2)).collect()
    }

    /// Arrows pressed.
    pub fn arrows(&self) -> Vec<u16> {
        let pressed = |&(code, value): &(u16, i32)| (code != 42 && value == 1).then_some(code);
        self.typed().iter().filter_map(pressed).collect()
    }

    /// Time and value of one kind of event of the trackpad.
    pub fn pad(&self, kind: u16, code: u16) -> Vec<(f64, i32)> {
        let out = &self.all.trackpad.as_ref().unwrap().out.file;
        Self::events(out, kind, &[code]).iter().map(|event| (event.0, event.2)).collect()
    }

    /// Changes of the trackpad's button.
    pub fn button(&self) -> Vec<(f64, i32)> {
        self.pad(EV_KEY, 0x110)
    }

    /// Time and pixels of each movement of the wheel.
    pub fn turned(&self) -> Vec<(f64, i32)> {
        let out = &self.touch().wheel.out.file;
        Self::events(out, EV_REL, &[0x0b]).iter().map(|turn| (turn.0, turn.2)).collect()
    }

    /// What the display got: the kernel drops unchanged values and empty frames.
    pub fn shown(&self) -> Vec<Shown> {
        let mut touches: Vec<Shown> = Vec::new();
        let mut slot = [0; 0x40];
        slot[usize::from(ABS_MT_TRACKING_ID)] = -1;
        let (mut at, mut moved, mut last_time) = ((0, 0), false, 0);
        for ev in self.touch().screen.out.file.chunks_exact(EVENT_SIZE) {
            let long = |i: usize| i64::from_ne_bytes(ev[i..i + 8].try_into().unwrap());
            let micros = long(0) * 1_000_000 + long(8);
            let time = micros as f64 / 1000.0;
            assert!(micros >= last_time, "time goes backwards");
            last_time = micros;
            let kind = u16::from_ne_bytes([ev[16], ev[17]]);
            let code = u16::from_ne_bytes([ev[18], ev[19]]);
            let value = i32::from_ne_bytes([ev[20], ev[21], ev[22], ev[23]]);
            if kind == EV_ABS && std::mem::replace(&mut slot[usize::from(code)], value) == value {
                continue;
            }
            match (kind, code) {
                (EV_ABS, ABS_MT_POSITION_X) => (at.0, moved) = (value, true),
                (EV_ABS, ABS_MT_POSITION_Y) => (at.1, moved) = (value, true),
                (EV_ABS, ABS_MT_TRACKING_ID) if value >= 0 => {
                    touches.push(Shown::default());
                    moved = true;
                }
                (EV_ABS, ABS_MT_TRACKING_ID) => touches.last_mut().unwrap().lifted = Some(time),
                (EV_ABS, ABS_MT_TOOL_TYPE) => {
                    touches.last_mut().unwrap().cancelled = value == MT_TOOL_PALM
                }
                (EV_SYN, SYN_REPORT) if std::mem::take(&mut moved) => {
                    touches.last_mut().unwrap().path.push((time, at));
                }
                _ => {}
            }
        }
        touches
    }
}

fn micros(millis: f64) -> Micros {
    (millis * 1000.0).round() as Micros
}

fn show(frames: &[Frame]) -> Vec<Shown> {
    show_with(&[], frames)
}

fn show_with(values: &[(&str, &str)], frames: &[Frame]) -> Vec<Shown> {
    let mut surface = Surface::with(values);
    surface.frames(frames);
    surface.shown()
}

/// Android's fling speed in pixels per second along one axis: the slope at the
/// end of a quadratic least-squares fit over the last 100 ms (VelocityTracker,
/// LSQ2), limited to 8000 dp/s; 0 below the minimum of 50 dp/s.
fn fling(touch: &Shown, axis: fn(Point) -> i32) -> f64 {
    let mut points: Vec<(f64, f64)> = Vec::new();
    for &(time, at) in &touch.path {
        if points.last().is_some_and(|last| time - last.0 > 40.0) {
            points.clear();
        }
        points.push((time, f64::from(axis(at))));
        points.retain(|point| time - point.0 <= 100.0);
    }
    let end = points.last().unwrap().0;
    if touch.cancelled || touch.lifted.unwrap() - end > 40.0 || points.len() < 2 {
        return 0.0;
    }
    let speed = if let [a, b] = points[..] {
        (b.1 - a.1) / (b.0 - a.0) * 1000.0
    } else {
        let n = points.len() as f64;
        let sum = |f: &dyn Fn(f64, f64) -> f64| -> f64 {
            points.iter().map(|p| f((p.0 - end) / 1000.0, p.1)).sum()
        };
        let (sx, sx2, sy) = (sum(&|x, _| x), sum(&|x, _| x * x), sum(&|_, y| y));
        let sxx = sx2 - sx * sx / n;
        let sxy = sum(&|x, y| x * y) - sx * sy / n;
        let sxx2 = sum(&|x, _| x * x * x) - sx * sx2 / n;
        let sx2y = sum(&|x, y| x * x * y) - sx2 * sy / n;
        let sx2x2 = sum(&|x, _| x * x * x * x) - sx2 * sx2 / n;
        (sxy * sx2x2 - sx2y * sxx2) / (sxx * sx2x2 - sxx2 * sxx2)
    };
    if speed.abs() < 94.0 {
        0.0
    } else {
        speed.clamp(-15000.0, 15000.0)
    }
}

const X: fn(Point) -> i32 = |at| at.0;
const Y: fn(Point) -> i32 = |at| at.1;

/// `count` frames 10 ms apart from `start`, moving by `step`.
pub fn line(start: f64, from: Point, step: Point, count: i32) -> Vec<Frame> {
    (0..count)
        .map(|i| (start + f64::from(i) * 10.0, vec![(from.0 + step.0 * i, from.1 + step.1 * i)]))
        .collect()
}

#[test]
fn crossing_the_threshold_shows_the_finger_with_its_own_times() {
    let mut surface = Surface::new();
    surface.frames(&line(1000.0, (500, 300), (0, 10), 3));
    assert!(surface.shown().is_empty());
    surface.frame(1030.0, &[(500, 330)]);
    let path = &surface.shown()[0].path;
    let expected: Vec<_> =
        (0..4).map(|i| (1000.0 + f64::from(i) * 10.0, (500, 600 + i * 10))).collect();
    assert_eq!(*path, expected);
    // From here on every frame is passed on at once.
    surface.frame(1041.0, &[(501, 331)]);
    assert_eq!(surface.shown()[0].path.last(), Some(&(1041.0, (501, 631))));
}

#[test]
fn a_short_fast_flick_keeps_its_speed() {
    // Two and three frames at 4000 pixels per second.
    for count in [2, 3] {
        let mut frames = line(1000.0, (500, 500), (0, -40), count);
        frames.push((1000.0 + f64::from(count) * 10.0, vec![]));
        let touches = show(&frames);
        assert_eq!(touches.len(), 1);
        assert!((fling(&touches[0], Y) + 4000.0).abs() < 1.0, "{touches:?}");
    }
}

#[test]
fn a_flick_after_a_rest_flings_the_way_the_finger_went() {
    // Android fits a curve to the touch, which must not point down for a flick upwards.
    let path = [
        (0.0, 500, 300),
        (30.0, 500, 300),
        (60.0, 501, 300),
        (90.0, 502, 300),
        (100.0, 505, 295),
        (110.0, 510, 280),
        (120.0, 520, 240),
    ];
    let mut frames: Vec<Frame> = path.iter().map(|&(t, x, y)| (1000.0 + t, vec![(x, y)])).collect();
    frames.push((1130.0, vec![]));
    let speed = fling(&show(&frames)[0], Y);
    assert!((speed + 2402.0).abs() < 1.0, "{speed}");
}

#[test]
fn a_slow_drag_loses_no_distance_and_never_flings_backwards() {
    // Lift after every possible number of frames, at 100 to 400 pixels per second.
    for step in 1..=4 {
        for count in 2..60 {
            let mut frames = line(1000.0, (500, 100), (0, step), count);
            let end = frames.last().unwrap().clone();
            frames.push((end.0 + 10.0, vec![]));
            let touches = show(&frames);
            let Some(touch) = touches.first() else {
                assert!((count - 1) * step < SLOP);
                continue;
            };
            assert_eq!(touch.path[0].1, (500, 400));
            assert_eq!(touch.path.last().unwrap(), &(end.0, (500, end.1[0].1 + Y_OFFSET)));
            let speed = fling(touch, Y);
            let native = f64::from(step) * 100.0;
            assert!((speed - native).abs() < 1.0, "step {step} count {count}: {speed}");
        }
    }
}

#[test]
fn the_touch_starts_no_earlier_than_the_history_allows() {
    let mut surface = Surface::new();
    surface.frame(1000.0, &[(500, 300)]);
    surface.frame(3000.0, &[(500, 310)]);
    surface.frame(3010.0, &[(500, 330)]);
    assert_eq!(
        surface.shown()[0].path,
        [(2930.0, (500, 600)), (3000.0, (500, 610)), (3010.0, (500, 630))]
    );
    assert_eq!(surface.touch().fingers[0].trail.len(), 3);
}

#[test]
fn jitter_after_the_threshold_is_passed_on_unchanged() {
    let mut frames = line(1000.0, (500, 300), (0, 12), 3);
    frames.extend((0..100).map(|i| (1030.0 + f64::from(i) * 10.0, vec![(500 + i % 2, 324)])));
    let touches = show(&frames);
    assert_eq!(touches.len(), 1);
    assert_eq!(touches[0].path.len(), 3 + 99);
    assert!(touches[0].path[3..].iter().all(|(_, at)| at.1 == 624 && (500..=501).contains(&at.0)));
    // The trail does not grow with the touch.
    let mut surface = Surface::new();
    surface.frames(&frames);
    assert!(surface.touch().fingers[0].trail.len() < 12);
}

#[test]
fn a_reversal_after_the_threshold_is_followed_at_once() {
    let mut frames = line(1000.0, (500, 300), (0, 13), 3);
    frames.extend(line(1030.0, (500, 306), (0, -20), 6));
    frames.push((1090.0, vec![]));
    let touches = show(&frames);
    assert_eq!(touches.len(), 1);
    let path = &touches[0].path;
    assert_eq!(path[2..5], [(1020.0, (500, 626)), (1030.0, (500, 606)), (1040.0, (500, 586))]);
    assert!(fling(&touches[0], Y) < -1500.0);
}

#[test]
fn a_second_finger_does_not_move_the_swipe() {
    // The swiping finger is reported second while another one rests, and the
    // resting one stays behind when it lifts.
    let mut frames = vec![(1000.0, vec![(900, 500)])];
    for i in 0..15 {
        let mut contacts = vec![(900, 500), (300, 100 + i * 20)];
        if i % 4 == 3 {
            contacts.reverse();
        }
        frames.push((1010.0 + f64::from(i) * 10.0, contacts));
    }
    frames.push((1160.0, vec![(900, 500)]));
    frames.push((1170.0, vec![(900, 501)]));
    frames.push((1180.0, vec![]));
    let touches = show(&frames);
    assert_eq!(touches.len(), 1);
    assert_eq!(touches[0].lifted, Some(1160.0));
    assert!(touches[0].path.iter().all(|(_, at)| at.0 == 300));
    assert_eq!(touches[0].path.last().unwrap(), &(1150.0, (300, 100 + 14 * 20 + Y_OFFSET)));
}

#[test]
fn a_key_press_cancels_the_swipe_and_pauses_the_surface() {
    let mut surface = Surface::with(&[("swipe.pause", "500")]);
    surface.frames(&line(1000.0, (500, 500), (0, -30), 6));
    surface.key(1052.0, EV_KEY, 30, 0);
    assert_eq!(surface.shown()[0].lifted, None);
    surface.key(1055.0, EV_KEY, 30, 1);
    // The finger keeps moving during the pause, then lifts.
    surface.frames(&line(1060.0, (500, 320), (0, -30), 5));
    surface.frame(1110.0, &[]);
    let touches = surface.shown();
    assert_eq!(touches.len(), 1);
    assert!(touches[0].cancelled);
    assert_eq!(touches[0].lifted, Some(1055.0));
    assert_eq!(touches[0].path.len(), 6);
    assert_eq!(fling(&touches[0], Y), 0.0);
    // The next swipe is an ordinary one again.
    surface.frames(&line(1600.0, (500, 500), (0, -30), 6));
    surface.frame(1660.0, &[]);
    let touches = surface.shown();
    assert_eq!(touches.len(), 2);
    assert!(!touches[1].cancelled);
    assert!((fling(&touches[1], Y) + 3000.0).abs() < 1.0);
}

#[test]
fn lost_surface_events_cancel_the_swipe() {
    let mut surface = Surface::new();
    surface.frames(&line(1000.0, (500, 500), (0, -30), 4));
    surface.send(1100.0, EV_SYN, SYN_DROPPED, 0);
    // The rest of an incomplete frame.
    surface.send(1100.0, EV_ABS, ABS_MT_POSITION_Y, 10);
    surface.send(1100.0, EV_SYN, SYN_MT_REPORT, 0);
    surface.send(1100.0, EV_SYN, SYN_REPORT, 0);
    let touches = surface.shown();
    assert!(touches[0].cancelled && touches[0].lifted == Some(1100.0));
    assert!(surface.touch().fingers.is_empty());
    // The finger is still there: it starts a new swipe from where it is now.
    surface.frames(&line(1110.0, (500, 200), (0, -30), 2));
    let touches = surface.shown();
    assert_eq!(touches.len(), 2);
    assert_eq!(touches[1].path, [(1110.0, (500, 500)), (1120.0, (500, 470))]);
}

#[test]
fn lost_key_events_count_as_a_press() {
    let mut surface = Surface::with(&[("swipe.pause", "500")]);
    surface.frames(&line(1000.0, (500, 500), (0, -30), 4));
    surface.key(1035.0, EV_SYN, SYN_DROPPED, 0);
    surface.frame(1040.0, &[(500, 380)]);
    assert!(surface.shown()[0].cancelled);
    assert!(surface.touch().fingers.is_empty());
}

#[test]
fn edges_move_the_start_but_not_the_movement() {
    let mut frames = line(1000.0, (150, 300), (-15, 0), 11);
    frames.push((1110.0, vec![]));
    let touches = show(&frames);
    assert_eq!(touches[0].path.last().unwrap().1, (0, 600));
    assert!((fling(&touches[0], X) + 1500.0).abs() < 1.0);

    let touches = show(&line(1000.0, (10, 300), (20, 0), 5));
    let xs: Vec<_> = touches[0].path.iter().map(|(_, at)| at.0).collect();
    assert_eq!(xs, [80, 100, 120, 140, 160]);
}

#[test]
fn touches_start_inside_a_narrower_picture() {
    for (width, landed, start) in [
        ("675", 10, 282),
        ("675", 500, 500),
        ("675", 1070, 797),
        ("539", 10, 80),
        ("1080", 1070, 999),
    ] {
        let mut surface = Surface::with(&[("display.width", width)]);
        for (time, contacts) in swipe((landed, 300), (0, 20), 5) {
            surface.frame(time, &contacts);
        }
        let path = &surface.shown()[0].path;
        assert_eq!((path[0].1, path.last().unwrap().1), ((start, 600), (start, 680)), "{width}");
    }
}

#[test]
fn touches_start_inside_an_app_that_does_not_fill_the_picture() {
    for (width, app, landed, start) in [
        ("1080", "203 878", 10, 283),
        ("1080", "203 878", 500, 500),
        ("1080", "203 878", 1070, 797),
        // Turned by 90 degrees, the app is at the top.
        ("1080", "405 1080", 10, 485),
        // In a narrower picture, whose columns the app counts.
        ("675", "34 640", 10, 316),
        ("675", "34 640", 1070, 761),
        // Unusable: too narrow for both margins, outside the picture, turned round.
        ("1080", "500 660", 10, 80),
        ("1080", "-10 878", 10, 80),
        ("1080", "203 1081", 10, 80),
        ("1080", "878 203", 10, 80),
        ("1080", "", 10, 80),
        ("1080", "203", 10, 80),
        ("1080", "203 878 ", 10, 80),
    ] {
        let mut surface = Surface::with(&[("display.width", width)]);
        surface.all.app = parse_columns(app);
        for (time, contacts) in swipe((landed, 300), (0, 20), 5) {
            surface.frame(time, &contacts);
        }
        let path = &surface.shown()[0].path;
        let shown = (path[0].1, path.last().unwrap().1);
        assert_eq!(shown, ((start, 600), (start, 680)), "{width} {app:?} {landed}");
    }
}

/// A straight swipe of `count` frames that ends with a lift.
fn swipe(from: Point, step: Point, count: i32) -> Vec<Frame> {
    let mut frames = line(1000.0, from, step, count);
    frames.push((1000.0 + f64::from(count) * 10.0, vec![]));
    frames
}

#[test]
fn unusable_settings_are_the_default() {
    let default = Settings {
        phone: PHONE,
        levels: LEVELS,
        mode: Mode::Scroll,
        second: Mode::Cursor,
        fn_key: false,
        speed: 100,
        sideways: true,
        reverse: false,
        travel: SLOP,
        pause: 0,
        cursor_step: 40,
        drag: true,
        backlight: true,
        dim: true,
        turn_off: true,
        timeout: 0,
        level: 100,
        width: 1080,
    };
    assert_eq!(settings(&[]), default);
    for value in ["", " ", "-1", "2147483648", "1e2", "0x64", "100 ", "true", "9999", "\u{663}"] {
        let names = [
            "touchpad",
            "touchpad.second",
            "touchpad.fn",
            "cursor.step",
            "trackpad.drag",
            "swipe.speed",
            "swipe.sideways",
            "swipe.reverse",
            "swipe.travel",
            "swipe.pause",
            "backlight",
            "backlight.dim",
            "backlight.turn_off",
            "backlight.timeout",
            "backlight.level",
            "display.width",
        ];
        assert_eq!(settings(&names.map(|name| (name, value))), default, "{value:?}");
    }
    for (name, low, high) in
        [("swipe.speed", 50, 200), ("swipe.travel", 16, 60), ("backlight.level", 10, 100)]
    {
        for (value, valid) in [(low - 1, false), (low, true), (high, true), (high + 1, false)] {
            let read = settings(&[(name, &value.to_string())]);
            let got = [read.speed, read.travel, read.level].contains(&value);
            assert!(got == valid || !valid && read == default, "{name} {value}");
        }
    }
    for mode in Mode::ALL {
        let value = (mode as i32).to_string();
        let read = settings(&[("touchpad", &value), ("touchpad.second", &value)]);
        assert_eq!((read.mode, read.second), (mode, mode));
    }
    assert_eq!(settings(&[("touchpad", "4")]), default);
    for (value, pause) in [("0", 0), ("1", 1), ("1000", 1000), ("1001", 0)] {
        let read = settings(&[("swipe.pause", value)]);
        assert_eq!(read, Settings { pause: pause * 1000, ..default });
    }
    // Unknown names.
    assert_eq!(settings(&[("swipe.typing", "0"), ("swipe.key_pause", "0")]), default);
    for (value, seconds) in [("0", 0), ("5", 5), ("600", 600), ("601", 0)] {
        let read = settings(&[("backlight.timeout", value)]);
        assert_eq!(read, Settings { timeout: seconds * 1_000_000, ..default });
    }
    assert_eq!(settings(&[("backlight", "0")]), Settings { backlight: false, ..default });
    assert_eq!(settings(&[("backlight.dim", "0")]), Settings { dim: false, ..default });
    assert_eq!(settings(&[("backlight.turn_off", "0")]), Settings { turn_off: false, ..default });
}

#[test]
fn the_phone_is_described_by_properties() {
    let values = [
        ("ro.opk.display.width", "1080"),
        ("ro.opk.display.height", "1200"),
        ("ro.opk.touchpad.height", "600"),
        ("ro.opk.touchpad.units_per_mm", "16"),
        ("ro.sf.lcd_density", "300"),
        ("ro.opk.key.side", "249"),
        ("ro.opk.key.fn", "251"),
        ("ro.opk.key.quiet", "253"),
    ];
    let read = |values: &[(&str, &str)]| {
        Phone::read(|name| {
            let value = values.iter().find(|value| value.0 == name);
            value.map_or(String::new(), |value| value.1.into())
        })
    };
    assert_eq!(read(&values), Ok(PHONE));
    let without_keys = Phone { side_key: 0, fn_key: 0, quiet_keys: [0; 8], ..PHONE };
    assert_eq!(read(&values[..5]), Ok(without_keys));
    for missing in 0..5 {
        for value in ["", "0", "-1", "16.0"] {
            let mut values = values;
            values[missing].1 = value;
            assert_eq!(read(&values), Err(values[missing].0));
        }
    }
    let quiet = |value| {
        let phone = Phone::read(|name| if name == "ro.opk.key.quiet" { value } else { "1" }.into());
        phone.unwrap().quiet_keys
    };
    assert_eq!(quiet("253,x,464"), [253, 0, 464, 0, 0, 0, 0, 0]);
    assert_eq!(quiet("1,2,3,4,5,6,7,8,9"), [1, 2, 3, 4, 5, 6, 7, 8]);
}

#[test]
fn the_backlight_has_the_range_of_its_driver() {
    let read = |[max, min, dimmest]: [&str; 3]| {
        Levels::read(|name| match name {
            "ro.opk.backlight.max" => max.into(),
            "ro.opk.backlight.min" => min.into(),
            _ => dimmest.into(),
        })
    };
    assert_eq!(read(["100", "11", "20"]), LEVELS);
    assert_eq!(read(["", "0", "-3"]), Levels { min: 1, dimmest: 20, max: 100 });
    let levels = read(["255", "4", ""]);
    assert_eq!(levels, Levels { min: 4, dimmest: 51, max: 255 });
    let settings = |values| Settings { levels, ..settings(values) };
    for (display, expected) in [(0.0, 51), (0.5, 153), (1.0, 255)] {
        assert_eq!(key_level(Some(display), &settings(&[])), expected);
    }
    assert_eq!(key_level(Some(0.0), &settings(&[("backlight.level", "10")])), 5);
}

/// A property as the makefile of the example sets it.
fn example(name: &str) -> String {
    let makefile = include_str!("../../example/titan2elite/keyboard.mk");
    let words = makefile.split_whitespace();
    let value = words.filter_map(|word| word.split_once('=')).find(|word| word.0 == name);
    value.map_or(String::new(), |word| word.1.into())
}

#[test]
fn the_example_is_the_phone_of_these_tests() {
    assert_eq!(Phone::read(example), Ok(PHONE));
    assert_eq!(Levels::read(example), LEVELS);
}

#[test]
fn a_surface_can_count_other_units_than_the_display() {
    let phone = Phone::read(|name| {
        let value = match name {
            "ro.opk.display.width" => "1080",
            "ro.opk.display.height" => "1200",
            "ro.opk.touchpad.width" => "540",
            "ro.opk.touchpad.height" => "300",
            "ro.opk.touchpad.units_per_mm" => "8",
            "ro.sf.lcd_density" => "300",
            "ro.opk.key.side" => "249",
            "ro.opk.key.fn" => "251",
            "ro.opk.key.quiet" => "253",
            _ => "",
        };
        value.into()
    });
    assert_eq!(phone, Ok(Phone { surface_units: 540, ..PHONE }));
    let mut coarse = Surface::on(phone.unwrap(), &[]);
    coarse.frames(&swipe((250, 150), (5, -15), 8));
    assert_eq!(coarse.shown()[0].path, show(&swipe((500, 300), (10, -30), 8))[0].path);
    assert_eq!(Phone::default().on_display(500), 0);
}

#[test]
fn a_denser_display_moves_the_limits_with_androids() {
    // Touch slop of 24 pixels, edges of 120.
    let phone = Phone {
        display: (1440, 1440),
        surface_units: 1440,
        surface_height: 720,
        density: 480,
        ..PHONE
    };
    for (moved, shown) in [(24, 0), (25, 1), (38, 1)] {
        let mut surface = Surface::on(phone, &[]);
        surface.frames(&swipe((10, 300), (0, moved), 2));
        let touches = surface.shown();
        assert_eq!(touches.len(), shown, "{moved}");
        for touch in touches {
            assert_eq!((touch.path[0].1, touch.cancelled), ((128, 660), moved < 38));
        }
    }
    // The wheel moves the content as far as the finger: 64 dp per 120 units.
    let mut surface = Surface::on(phone, &[]);
    surface.all.text_field = true;
    surface.frames(&line(1000.0, (500, 100), (0, 16), 11));
    let units: i32 = surface.turned().iter().map(|turn| turn.1).sum();
    assert!((units * 64 * 3 / 120 - (160 - 32)).abs() <= 2, "{units}");
}

#[test]
fn the_backlight_level_follows_display_and_settings() {
    let level = |display, values: &[(&str, &str)]| key_level(display, &settings(values));
    for (display, expected) in [(0.0, 20), (0.5, 60), (0.999, 99), (1.0, 100), (7.0, 100)] {
        assert_eq!(level(Some(display), &[]), expected);
    }
    assert_eq!(level(Some(1.0), &[("backlight.level", "50")]), 50);
    assert_eq!(level(Some(0.5), &[("backlight.level", "50")]), 30);
    // Not so low that the driver turns the light off.
    for (display, percent) in [(0.0, "50"), (0.0, "10"), (1.0, "10")] {
        assert_eq!(level(Some(display), &[("backlight.level", percent)]), LEVELS.min);
    }
    for values in [&[][..], &[("backlight.level", "50")], &[("backlight", "0")]] {
        assert_eq!(level(None, values), 0);
    }
    assert_eq!(level(Some(1.0), &[("backlight", "0"), ("backlight.level", "50")]), 0);
}

#[test]
fn the_backlight_can_stay_steady_or_lit() {
    let level = |display, values: &[(&str, &str)]| key_level(display, &settings(values));
    let steady = ("backlight.dim", "0");
    let lit = ("backlight.turn_off", "0");
    let half = ("backlight.level", "50");
    for display in [0.0, 0.5, 1.0, f32::NAN] {
        assert_eq!(level(Some(display), &[steady]), 100);
        assert_eq!(level(Some(display), &[steady, half]), 50);
        // Staying lit changes nothing while the display is on.
        assert_eq!(level(Some(display), &[lit]), level(Some(display), &[]));
        assert_eq!(level(Some(display), &[steady, lit, half]), 50);
    }
    assert_eq!(level(None, &[steady]), 0);
    assert_eq!(level(None, &[steady, lit]), 100);
    assert_eq!(level(None, &[steady, lit, half]), 50);
    // As with the darkest display.
    assert_eq!(level(None, &[lit]), 20);
    assert_eq!(level(None, &[lit, half]), LEVELS.min);
    let off = ("backlight", "0");
    for display in [None, Some(1.0)] {
        assert_eq!(level(display, &[off, steady, lit]), 0);
    }
}

/// Levels of a backlight over time: (seconds, display, whether a key is pressed then).
fn levels(values: &[(&str, &str)], looks: &[(i64, Option<f32>, bool)]) -> Vec<i32> {
    let mut backlight = Backlight::default();
    let look = |&(time, display, pressed): &(i64, Option<f32>, bool)| {
        if pressed {
            backlight.used = time * 1_000_000;
        }
        backlight.update(time * 1_000_000, display, &settings(values))
    };
    looks.iter().map(look).collect()
}

#[test]
fn the_backlight_turns_off_after_typing_if_the_user_wants() {
    let on = Some(1.0);
    let looks = [
        (1000, on, false),
        (1009, on, false),
        (1010, on, false),
        (2000, Some(0.5), false),
        (2001, Some(0.5), true),
        (2010, on, false),
        (2011, on, false),
    ];
    assert_eq!(levels(&[], &looks), [100, 100, 100, 60, 60, 100, 100]);
    let timeout = ("backlight.timeout", "10");
    assert_eq!(levels(&[timeout], &looks), [100, 100, 0, 0, 60, 100, 0]);
    let steady = [timeout, ("backlight.dim", "0"), ("backlight.level", "50")];
    assert_eq!(levels(&steady, &looks), [50, 50, 0, 0, 50, 50, 0]);
    assert_eq!(levels(&[timeout, ("backlight", "0")], &looks), [0; 7]);
}

#[test]
fn the_timeout_goes_with_the_display() {
    let on = Some(1.0);
    // Turning the display on lights the keys, a key press while it is off does not.
    let looks = [
        (1000, on, false),
        (1005, None, true),
        (1006, None, false),
        (3000, on, false),
        (3010, on, false),
    ];
    let timeout = ("backlight.timeout", "10");
    assert_eq!(levels(&[timeout], &looks), [100, 0, 0, 100, 0]);
    // Keys that stay lit without the display go out as well.
    let lit = [timeout, ("backlight.turn_off", "0")];
    let looks = [(1000, on, false), (1009, None, false), (1010, None, false), (1100, None, true)];
    assert_eq!(levels(&lit, &looks), [100, 20, 0, 20]);
}

#[test]
fn keys_are_only_read_for_the_backlight_if_it_depends_on_them() {
    let needs = |display_on, values: &[(&str, &str)]| {
        Backlight { display_on, ..Default::default() }.needs_keys(&settings(values))
    };
    let timeout = ("backlight.timeout", "10");
    assert!(needs(true, &[timeout]));
    assert!(!needs(true, &[]));
    assert!(!needs(true, &[timeout, ("backlight", "0")]));
    assert!(!needs(false, &[timeout]));
    assert!(needs(false, &[timeout, ("backlight.turn_off", "0")]));
}

#[test]
fn no_swipes_are_shown_when_they_are_off() {
    assert!(show_with(&[("touchpad", "0")], &swipe((500, 500), (0, -30), 8)).is_empty());
}

#[test]
fn speed_scales_the_travel_without_losing_fractions() {
    for speed in 50..=200 {
        for step in [-7, -3, 1, 3, 11] {
            let frames = swipe((500, 300), (step, -step), 40);
            let touches = show_with(&[("swipe.speed", &speed.to_string())], &frames);
            let touch = &touches[0];
            assert_eq!(touch.path[0].1, (500, 600), "the start is not scaled");
            for &(time, at) in &touch.path[1..] {
                let finger = f64::from(step) * (time - 1000.0) / 10.0 * f64::from(speed) / 100.0;
                assert!((f64::from(at.0 - 500) - finger).abs() <= 0.501, "{speed} {step} {at:?}");
                assert_eq!(at.0 - 500, 600 - at.1);
            }
            // Whole pixels leave the fitted speed a little uncertain.
            let native = f64::from(step) * f64::from(speed);
            if native.abs() > 200.0 {
                let error = (fling(touch, X) - native).abs();
                assert!(error < 30.0, "{speed} {step} {error}");
            }
        }
    }
}

#[test]
fn reversed_swipes_mirror_the_travel() {
    let frames = swipe((500, 300), (5, -20), 8);
    let (plain, reversed) = (show(&frames), show_with(&[("swipe.reverse", "1")], &frames));
    assert_eq!(plain[0].path[0], reversed[0].path[0]);
    for (a, b) in plain[0].path.iter().zip(&reversed[0].path) {
        assert_eq!((a.0, a.1 .0 - 500, a.1 .1 - 600), (b.0, 500 - b.1 .0, 600 - b.1 .1));
    }
    assert!((fling(&plain[0], Y) + fling(&reversed[0], Y)).abs() < 1.0);
}

const UP_DOWN: &[(&str, &str)] = &[("swipe.sideways", "0")];

#[test]
fn up_down_only_ignores_sideways_swipes() {
    assert!(show_with(UP_DOWN, &swipe((200, 300), (30, 0), 20)).is_empty());
    // A thumb moves in an arc: 80 units down along 600 sideways.
    assert!(show_with(UP_DOWN, &swipe((200, 300), (30, 4), 20)).is_empty());
}

#[test]
fn up_down_only_keeps_diagonal_swipes_straight() {
    let frames = swipe((300, 300), (15, -20), 8);
    let touches = show_with(UP_DOWN, &frames);
    assert_eq!(touches.len(), 1);
    assert!(touches[0].path.iter().all(|(_, at)| at.0 == 300));
    assert_eq!(touches[0].path.last().unwrap().1 .1, 600 - 7 * 20);
    assert!(!touches[0].cancelled);
    assert_eq!(fling(&touches[0], X), 0.0);
    assert!((fling(&touches[0], Y) + 2000.0).abs() < 1.0);
    // One that starts sideways counts as soon as it is mostly vertical.
    let mut frames = line(1000.0, (300, 300), (10, 0), 5);
    frames.extend(line(1050.0, (340, 290), (0, -10), 10));
    let touches = show_with(UP_DOWN, &frames);
    assert_eq!(touches[0].path.last().unwrap().1, (300, 500));
}

#[test]
fn travel_sets_when_a_swipe_starts() {
    for travel in [16, 24, 40, 60] {
        let values = [("swipe.travel", &*travel.to_string())];
        assert!(show_with(&values, &swipe((500, 300), (0, travel - 1), 2)).is_empty());
        assert_eq!(show_with(&values, &swipe((500, 300), (0, travel), 2)).len(), 1);
    }
}

#[test]
fn no_touch_can_be_a_tap() {
    // Shown touches pass Android's touch slop; it is 15 pixels, or 23 at the
    // largest display size. A lifted touch between the two is cancelled.
    for speed in ["50", "70", "100", "200"] {
        for travel in ["16", "24", "40"] {
            for step in 1..60 {
                let values = [("swipe.speed", speed), ("swipe.travel", travel)];
                for touch in show_with(&values, &swipe((500, 300), (0, step), 2)) {
                    let moved = touch.path.last().unwrap().1 .1 - 600;
                    assert!(moved > 15);
                    assert_eq!(touch.cancelled, moved < 24, "{speed} {travel} {step}");
                }
            }
        }
    }
}

#[test]
fn no_touch_can_be_a_long_press() {
    for speed in ["50", "70", "100", "200"] {
        for travel in ["16", "24", "40"] {
            for step in 1..60 {
                // The finger moves, then rests: the surface sends nothing more.
                let mut surface =
                    Surface::with(&[("swipe.speed", speed), ("swipe.travel", travel)]);
                surface.frames(&line(1000.0, (500, 300), (0, step), 2));
                surface.wait(3000.0);
                for touch in surface.shown() {
                    let moved = touch.path.last().unwrap().1 .1 - 600;
                    assert_eq!(touch.cancelled, moved < 24, "{speed} {travel} {step}");
                    assert_eq!(touch.lifted, touch.cancelled.then_some(1250.0));
                }
                surface.frame(3010.0, &[]);
                assert!(surface.shown().len() < 2);
            }
        }
    }
}

#[test]
fn a_cancelled_touch_comes_back_once_when_the_finger_moves_on() {
    let mut surface = Surface::with(&[("swipe.travel", "16")]);
    surface.frames(&line(1000.0, (500, 300), (0, 9), 3));
    surface.wait(1249.9);
    assert_eq!(surface.shown()[0].lifted, None);
    surface.wait(2000.0);
    assert_eq!(surface.shown()[0].lifted, Some(1250.0));
    // Jitter below the largest touch slop is not shown.
    surface.frames(&[(2000.0, vec![(500, 323)]), (2010.0, vec![(500, 317)])]);
    assert_eq!(surface.shown().len(), 1);
    // No travel is lost, and the earlier part does not count for the fling.
    surface.frames(&line(2100.0, (500, 324), (0, 20), 6));
    surface.wait(2155.0);
    surface.frame(2160.0, &[]);
    let touches = surface.shown();
    assert_eq!(touches.len(), 2);
    assert_eq!(touches[1].path[0].1, (500, 600));
    assert_eq!(touches[1].path.last().unwrap().1, (500, 724));
    assert!(!touches[1].cancelled);
    assert!((fling(&touches[1], Y) - 2000.0).abs() < 1.0, "{touches:?}");
}

#[test]
fn a_slow_drag_is_interrupted_at_most_once() {
    // 5 to 50 units per second, 200 units in all.
    for speed in ["50", "70", "100"] {
        for pause in [20, 50, 100, 200] {
            let frames: Vec<Frame> =
                (0..=200).map(|i| (1000.0 + f64::from(i * pause), vec![(500, 100 + i)])).collect();
            let touches = show_with(&[("swipe.travel", "16"), ("swipe.speed", speed)], &frames);
            assert!(touches.len() <= 2, "{speed} {pause}");
            let last = touches.last().unwrap();
            assert_eq!(last.lifted, None);
            let travel = scaled(200, speed.parse().unwrap());
            assert_eq!(last.path.last().unwrap().1, (500, 400 + travel));
        }
    }
}

#[test]
fn a_touch_that_expires_after_swiping_was_switched_off_stays_away() {
    let mut surface = Surface::with(&[("swipe.travel", "16")]);
    surface.frames(&line(1000.0, (500, 300), (0, 9), 3));
    surface.all.set(settings(&[("touchpad", "0")]));
    surface.wait(1500.0);
    assert!(!surface.touch().swiping());
    surface.frames(&line(1600.0, (500, 330), (0, 20), 6));
    assert_eq!(surface.shown().len(), 1);
}

/// The three modes, and scrolling in a text field.
const EVERYWHERE: [(&str, bool); 4] = [("1", false), ("1", true), ("2", false), ("3", false)];

/// A surface with `mode` and `pause`.
fn paused(mode: &str, in_field: bool, pause: &str) -> Surface {
    let second = if mode == "1" { "2" } else { "1" };
    let values = [("touchpad", mode), ("touchpad.second", second), ("swipe.pause", pause)];
    let mut surface = Surface::with(&values);
    surface.all.text_field = in_field;
    surface
}

/// Whether anything was passed on to Android.
fn acted(surface: &Surface) -> bool {
    let pointer = &surface.all.trackpad.as_ref().unwrap().out.file;
    let quiet = surface.shown().is_empty() && surface.turned().is_empty();
    !quiet || !surface.arrows().is_empty() || !pointer.is_empty()
}

#[test]
fn a_finger_that_lands_during_the_pause_does_nothing_until_it_is_lifted() {
    for (mode, in_field) in EVERYWHERE {
        for (pause, ms) in [("0", 0.0), ("500", 500.0), ("1000", 1000.0)] {
            for (after, acts) in [(ms - 1.0, false), (ms, true)] {
                if after < 0.0 {
                    continue;
                }
                let mut surface = paused(mode, in_field, pause);
                surface.key(1000.0 - after, EV_KEY, 30, 1);
                // Goes on long after the pause.
                surface.frames(&line(1000.0, (300, 20), (2, 8), 70));
                surface.frame(1700.0, &[]);
                assert_eq!(acted(&surface), acts, "{mode} {in_field} {pause} {after}");
                // The next one is an ordinary swipe.
                surface.frames(&line(3000.0, (300, 20), (2, 8), 70));
                assert!(acted(&surface), "{mode} {in_field} {pause} {after}");
            }
        }
    }
}

#[test]
fn a_finger_that_rests_on_the_keys_during_the_pause_does_nothing_until_it_is_lifted() {
    for (mode, in_field) in EVERYWHERE {
        for (pause, acts) in [("0", true), ("500", false), ("1000", false)] {
            let mut surface = paused(mode, in_field, pause);
            // The surface is silent while it rests.
            surface.frame(1000.0, &[(300, 20)]);
            surface.key(1100.0, EV_KEY, 30, 1);
            surface.key(1200.0, EV_KEY, 30, 0);
            surface.frames(&line(9000.0, (300, 20), (2, 8), 30));
            assert_eq!(acted(&surface), acts, "{mode} {in_field} {pause}");
        }
    }
}

#[test]
fn a_key_press_ends_a_swipe_in_every_mode() {
    for (mode, in_field) in EVERYWHERE {
        for (pause, goes_on) in [("0", true), ("500", false)] {
            let mut surface = paused(mode, in_field, pause);
            let done = |surface: &Surface| {
                let pointer = surface.all.trackpad.as_ref().unwrap().out.file.len();
                (surface.shown().len(), surface.turned().len(), surface.arrows().len(), pointer)
            };
            surface.frames(&line(1000.0, (300, 20), (2, 8), 15));
            assert!(surface.all.busy());
            surface.key(1145.0, EV_KEY, 30, 1);
            assert!(!surface.all.busy());
            let before = done(&surface);
            surface.frames(&line(1150.0, (330, 140), (2, 8), 15));
            // Without a pause the finger starts anew.
            assert_eq!(done(&surface) != before, goes_on, "{mode} {in_field} {pause}");
        }
    }
}

#[test]
fn keys_that_type_nothing_do_not_start_the_pause() {
    for (mode, in_field) in EVERYWHERE {
        for key in [42, 54, 56, 253, 251, 102, 158, 580] {
            let mut surface = paused(mode, in_field, "500");
            surface.key(990.0, EV_KEY, key, 1);
            surface.frames(&line(1000.0, (300, 20), (2, 8), 30));
            assert!(acted(&surface), "{mode} {key}");
            // Nor do they end one.
            let mut surface = paused(mode, in_field, "500");
            surface.key(980.0, EV_KEY, 30, 1);
            surface.key(990.0, EV_KEY, key, 1);
            surface.frames(&line(1000.0, (300, 20), (2, 8), 30));
            assert!(!acted(&surface), "{mode} {key}");
        }
    }
}

#[test]
fn a_held_key_keeps_the_pause_going() {
    let mut surface = Surface::with(&[("swipe.pause", "500")]);
    surface.key(1000.0, EV_KEY, 14, 1);
    for i in 0..20 {
        surface.key(1400.0 + 50.0 * f64::from(i), EV_KEY, 14, 2);
    }
    surface.frames(&line(2800.0, (500, 300), (0, 10), 8));
    assert!(surface.shown().is_empty());
}

#[test]
fn holding_the_side_key_skips_the_pause() {
    for (mode, in_field) in EVERYWHERE {
        // Before the finger lands, or while it rests from typing.
        for landed in [1000.0, 800.0] {
            let mut surface = paused(mode, in_field, "1000");
            surface.frame(landed, &[(300, 20)]);
            surface.key(900.0, EV_KEY, 30, 1);
            surface.side(950.0, 1);
            surface.frames(&line(1010.0, (300, 20), (2, 8), 15));
            assert!(acted(&surface) && surface.all.busy(), "{mode} {in_field}");
            // The swipe goes on without the key, the next one is ignored again.
            surface.side(1155.0, 0);
            surface.frames(&line(1160.0, (330, 140), (2, 8), 5));
            assert!(surface.all.busy());
            surface.frame(1210.0, &[]);
            surface.frames(&line(1220.0, (300, 20), (2, 8), 15));
            assert!(!surface.all.busy(), "{mode} {in_field}");
        }
    }
}

#[test]
fn a_finger_in_the_pause_leaves_no_trace_when_the_side_key_is_let_go() {
    let mut surface = paused("1", false, "1000");
    surface.key(900.0, EV_KEY, 30, 1);
    surface.side(950.0, 1);
    surface.frames(&line(1000.0, (300, 300), (5, 0), 4));
    surface.side(1035.0, 0);
    surface.frames(&line(1040.0, (320, 300), (0, 10), 20));
    surface.frame(1240.0, &[]);
    assert!(!acted(&surface));
}

#[test]
fn a_change_applies_from_the_next_swipe() {
    let mut surface = Surface::new();
    let frames = swipe((500, 500), (10, -30), 8);
    surface.frames(&frames[..4]);
    surface.all.set(settings(&[
        ("touchpad", "0"),
        ("swipe.speed", "200"),
        ("swipe.reverse", "1"),
        ("swipe.sideways", "0"),
    ]));
    surface.frames(&frames[4..]);
    assert_eq!(surface.shown()[0].path, show(&frames)[0].path);
    assert_eq!(surface.shown()[0].lifted, Some(1080.0));
    surface.frames(&line(2000.0, (500, 500), (0, -30), 8));
    assert_eq!(surface.shown().len(), 1);
}

#[test]
fn the_side_key_applies_the_second_mode_while_it_is_held() {
    let mut surface = Surface::new();
    let frames = |start| -> Vec<Frame> {
        swipe((300, 300), (10, 0), 20).into_iter().map(|(t, at)| (t - 1000.0 + start, at)).collect()
    };
    surface.side(900.0, 1);
    surface.frames(&frames(1000.0));
    assert_eq!((surface.shown().len(), surface.arrows()), (0, vec![106; 5]));
    surface.side(1300.0, 0);
    surface.frames(&frames(1400.0));
    assert_eq!((surface.shown().len(), surface.arrows().len()), (1, 5));
    // A press alone does nothing, and neither does a lost release.
    surface.side(1700.0, 1);
    surface.all.side_event(&Event { time: 0, kind: EV_SYN, code: SYN_DROPPED, value: 0 });
    surface.frames(&frames(1800.0));
    assert_eq!((surface.shown().len(), surface.arrows().len()), (2, 5));
}

#[test]
fn a_swipe_keeps_its_mode_but_a_resting_finger_changes_it() {
    // Pressed and released during a swipe.
    for (first, scrolls) in [(false, true), (true, false)] {
        let mut surface = Surface::new();
        surface.side(990.0, first.into());
        let frames = swipe((300, 300), (10, 0), 20);
        surface.frames(&frames[..8]);
        surface.side(1075.0, (!first).into());
        surface.frames(&frames[8..]);
        assert_eq!(
            (surface.shown().len(), surface.arrows().len()),
            if scrolls { (1, 0) } else { (0, 5) }
        );
    }
    // Pressed under a finger that has not moved yet.
    let mut surface = Surface::new();
    surface.frame(1000.0, &[(300, 300)]);
    surface.side(1500.0, 1);
    surface.frames(&line(1600.0, (300, 300), (10, 0), 20));
    assert_eq!((surface.shown().len(), surface.arrows().len()), (0, 5));
}

#[test]
fn modes_other_than_scrolling_need_the_display() {
    for mode in ["2", "3"] {
        let mut surface = Surface::with(&[("touchpad", mode)]);
        surface.all.display_on = false;
        surface.frames(&swipe((300, 300), (10, 0), 20));
        surface.frames(&[(2000.0, vec![(300, 300)]), (2090.0, vec![])]);
        surface.wait(3000.0);
        assert!(surface.arrows().is_empty());
        assert!(surface.all.trackpad.as_ref().unwrap().out.file.is_empty());
    }
}

#[test]
fn a_tap_on_fn_switches_modes_if_the_user_wants() {
    let press = |surface: &mut Surface, start: f64, end: f64| {
        surface.key(start, EV_KEY, 251, 1);
        surface.key(end, EV_KEY, 251, 0);
        let frames = line(end + 400.0, (300, 300), (10, 0), 20);
        let before = surface.arrows().len();
        surface.frames(&frames);
        surface.frame(end + 600.0, &[]);
        surface.arrows().len() > before
    };
    let mut surface = Surface::with(&[("touchpad.fn", "1")]);
    assert!(press(&mut surface, 1000.0, 1100.0));
    assert!(!press(&mut surface, 2000.0, 2100.0));
    assert!(!press(&mut surface, 3000.0, 4000.0), "held");
    // Fn as a modifier of another key.
    surface.key(5000.0, EV_KEY, 251, 1);
    surface.key(5050.0, EV_KEY, 30, 1);
    surface.key(5100.0, EV_KEY, 251, 0);
    surface.frames(&line(6000.0, (300, 300), (10, 0), 20));
    assert_eq!(surface.arrows().len(), 5, "only those of the first swipe");
    assert!(!press(&mut Surface::new(), 1000.0, 1100.0), "off by default");
}

#[test]
fn swipes_up_or_down_start_in_text_fields_as_elsewhere() {
    for travel in [16, 24, 40, 60] {
        for (moved, starts) in [(travel - 1, false), (travel, true)] {
            let mut surface = Surface::with(&[("swipe.travel", &travel.to_string())]);
            surface.all.text_field = true;
            surface.frames(&line(1000.0, (500, 300), (0, moved), 2));
            assert_eq!(surface.all.busy(), starts, "{travel}");
            assert!(surface.shown().is_empty());
        }
    }
}

#[test]
fn the_other_modes_and_the_side_key_work_in_text_fields() {
    let frames = swipe((300, 100), (0, 20), 20);
    for (mode, second, side) in [("2", "1", false), ("1", "2", true), ("0", "1", true)] {
        let values = [("touchpad", mode), ("touchpad.second", second)];
        let mut surface = Surface::with(&values);
        surface.all.text_field = true;
        surface.side(900.0, side.into());
        surface.frames(&frames);
        let by_wheel = (mode, side) == ("0", true);
        let did = (!surface.turned().is_empty(), !surface.arrows().is_empty());
        assert_eq!(did, (by_wheel, !by_wheel), "{mode} {second}");
        assert!(surface.shown().is_empty());
    }
    let mut surface = Surface::with(&[("touchpad", "3")]);
    surface.all.text_field = true;
    surface.frames(&frames);
    assert!(!surface.all.trackpad.as_ref().unwrap().out.file.is_empty());
    assert!(surface.turned().is_empty());
    // The edge of the trackpad scrolls.
    surface.frames(&line(3000.0, (1060, 300), (0, 20), 10));
    assert_eq!((surface.shown().len(), surface.turned().is_empty()), (0, false));
}

#[test]
fn a_running_swipe_goes_on_when_a_text_field_gets_the_focus() {
    let mut surface = Surface::new();
    let frames = swipe((500, 500), (10, -30), 12);
    surface.frames(&frames[..5]);
    surface.all.text_field = true;
    surface.frames(&frames[5..]);
    assert_eq!(surface.shown()[0].path, show(&frames)[0].path);
    assert!(!surface.shown()[0].cancelled);
}

#[test]
fn a_finger_starts_anew_when_a_text_field_gets_or_loses_the_focus() {
    for active in [true, false] {
        let mut surface = Surface::new();
        surface.all.text_field = active;
        // Not a swipe yet, or none in a text field.
        let step = if active { (15, 0) } else { (0, 2) };
        surface.frames(&line(1000.0, (300, 300), step, 10));
        surface.all.text_field = !active;
        let at = (300 + step.0 * 9, 300 + step.1 * 9);
        surface.frames(&[(1100.0, vec![at]), (1200.0, vec![(at.0, at.1 + 20)])]);
        assert!(surface.shown().is_empty() && surface.turned().is_empty());
        // It scrolls from where it was then.
        surface.frames(&line(1210.0, (at.0, at.1 + 30), (0, 10), 8));
        let (shown, turned) = (surface.shown(), surface.turned());
        assert_eq!((shown.len(), turned.is_empty()), (usize::from(active), active));
        assert!(shown.iter().all(|touch| touch.path[0].1 .1 == at.1 + Y_OFFSET));
        assert!(active || turned.iter().map(|turn| turn.1).sum::<i32>() == 100 - 30);
    }
}
