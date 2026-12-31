// SPDX-License-Identifier: MIT

use super::*;
use crate::tests::{line, Surface};

fn trackpad() -> Surface {
    Surface::with(&[("touchpad", "3")])
}

/// A finger that lands at `start` and stays for `length` milliseconds.
fn tap(surface: &mut Surface, start: f64, length: f64) {
    surface.frame(start, &[(500, 300)]);
    surface.frame(start + length, &[]);
}

fn moved(surface: &Surface) -> bool {
    !surface.all.trackpad.as_ref().unwrap().out.file.is_empty()
}

#[test]
fn a_tap_clicks_when_the_finger_lifts() {
    for (length, clicks) in [(20.0, false), (60.0, true), (190.0, true), (250.0, false)] {
        let mut surface = trackpad();
        tap(&mut surface, 1000.0, length);
        surface.wait(3000.0);
        let lift = 1000.0 + length;
        let expected = [(lift, 1), (lift + 180.0, 0)];
        assert_eq!(surface.button(), if clicks { &expected[..] } else { &[] });
    }
    let mut surface = Surface::with(&[("touchpad", "3"), ("trackpad.drag", "0")]);
    tap(&mut surface, 1000.0, 100.0);
    surface.wait(3000.0);
    assert_eq!(surface.button(), [(1100.0, 1), (1150.0, 0)]);
}

#[test]
fn a_touch_after_a_tap_holds_the_button() {
    let mut surface = trackpad();
    tap(&mut surface, 1000.0, 100.0);
    surface.frames(&line(1200.0, (500, 300), (10, 0), 50));
    surface.wait(1690.0);
    assert_eq!(surface.button(), [(1100.0, 1)]);
    surface.frame(1700.0, &[]);
    assert_eq!(surface.button(), [(1100.0, 1), (1700.0, 0)]);
}

#[test]
fn without_dragging_a_touch_after_a_tap_holds_nothing() {
    let mut surface = Surface::with(&[("touchpad", "3"), ("trackpad.drag", "0")]);
    tap(&mut surface, 1000.0, 100.0);
    // It lands while the click lasts, and moves the pointer.
    surface.frames(&line(1130.0, (500, 300), (10, 0), 30));
    surface.frame(1430.0, &[]);
    assert_eq!(surface.button(), [(1100.0, 1), (1150.0, 0)]);
    assert!(moved(&surface));
    // A second tap that lands as early still clicks 50 ms after it lifts.
    let mut surface = Surface::with(&[("touchpad", "3"), ("trackpad.drag", "0")]);
    tap(&mut surface, 1000.0, 100.0);
    tap(&mut surface, 1130.0, 50.0);
    surface.wait(3000.0);
    assert_eq!(surface.button(), [(1100.0, 1), (1150.0, 0), (1230.0, 1), (1280.0, 0)]);
}

#[test]
fn a_double_tap_clicks_twice() {
    let mut surface = trackpad();
    tap(&mut surface, 1000.0, 100.0);
    tap(&mut surface, 1200.0, 100.0);
    surface.wait(3000.0);
    assert_eq!(surface.button(), [(1100.0, 1), (1300.0, 0), (1350.0, 1), (1400.0, 0)]);
}

#[test]
fn typing_does_not_click() {
    // A finger is down before its key and stays until after the pause.
    for length in [100.0, 500.0] {
        let mut surface = trackpad();
        surface.frame(1000.0, &[(500, 300)]);
        surface.key(1050.0, EV_KEY, 30, 1);
        surface.frame(1050.0 + length, &[(501, 300)]);
        surface.frame(1100.0 + length, &[]);
        // Nor does one that misses its key a little later.
        tap(&mut surface, 2000.0, 100.0);
        surface.wait(4000.0);
        assert!(surface.button().is_empty(), "{length}");
        // After that, or once the pointer has moved, taps work again.
        tap(&mut surface, 4000.0, 100.0);
        assert_eq!(surface.button().len(), 1);
    }
    let mut surface = trackpad();
    surface.key(1000.0, EV_KEY, 30, 1);
    surface.frames(&line(1600.0, (500, 300), (30, 0), 5));
    surface.frame(1650.0, &[]);
    tap(&mut surface, 1800.0, 100.0);
    assert_eq!(surface.button(), [(1900.0, 1)]);
}

#[test]
fn a_key_press_lets_go_of_the_button() {
    let mut surface = trackpad();
    tap(&mut surface, 1000.0, 100.0);
    surface.frames(&line(1200.0, (500, 300), (10, 0), 10));
    surface.key(1295.0, EV_KEY, 30, 1);
    surface.frames(&line(1300.0, (600, 300), (10, 0), 5));
    surface.frame(1350.0, &[]);
    surface.wait(3000.0);
    assert_eq!(surface.button(), [(1100.0, 1), (1295.0, 0)]);
}

#[test]
fn the_right_edge_scrolls() {
    let mut surface = trackpad();
    surface.frames(&line(1000.0, (1040, 100), (0, 20), 20));
    surface.frame(1200.0, &[]);
    tap(&mut surface, 1500.0, 0.0);
    assert_eq!((surface.shown().len(), moved(&surface)), (1, false));
    // A finger that lands elsewhere may cross it.
    surface.frames(&line(2000.0, (900, 100), (20, 0), 8));
    assert_eq!((surface.shown().len(), moved(&surface)), (1, true));
}

#[test]
fn a_resting_finger_shows_nothing() {
    let mut surface = trackpad();
    surface.frames(&line(1000.0, (500, 300), (1, 0), 12));
    surface.frame(3000.0, &[]);
    assert!(!moved(&surface));
}

#[test]
fn the_pointer_follows_from_where_the_finger_landed() {
    let mut surface = trackpad();
    surface.frame(700.0, &[(500, 300)]);
    surface.frames(&line(1000.0, (500, 300), (4, 2), 5));
    surface.frame(1050.0, &[]);
    // Shown once it has moved 12 units, from 80 ms before.
    let pad = |code| surface.pad(EV_ABS, code);
    assert_eq!(pad(ABS_MT_POSITION_X), [(950.0, 500), (1030.0, 512), (1040.0, 516)]);
    assert_eq!(pad(ABS_MT_POSITION_Y), [(950.0, 300), (1030.0, 306), (1040.0, 308)]);
    // It leaves as a palm, which Android takes for no tap.
    assert_eq!(pad(ABS_MT_TOOL_TYPE).last(), Some(&(1049.0, MT_TOOL_PALM)));
    assert_eq!(surface.pad(EV_KEY, BTN_TOOL_FINGER).last(), Some(&(1050.0, 0)));
}

fn both(main: &str, second: &str) -> Surface {
    Surface::with(&[("touchpad", main), ("touchpad.second", second)])
}

fn side(surface: &mut Surface, time: f64, value: i32) {
    let time = (time * 1000.0) as i64;
    surface.all.side_event(&crate::Event { time, kind: EV_KEY, code: 249, value });
}

#[test]
fn small_slip_keeps_the_typing_guard() {
    for slip in [12, 50, 99] {
        let mut surface = trackpad();
        surface.key(1000.0, EV_KEY, 30, 1);
        surface.frame(1600.0, &[(500, 300)]);
        surface.frame(1650.0, &[(500 + slip, 300)]);
        surface.frame(1700.0, &[]);
        tap(&mut surface, 1800.0, 100.0);
        surface.wait(3000.0);
        assert_eq!(surface.button(), [], "slip {slip}");
    }
}

#[test]
fn first_tap_after_an_early_release_clicks() {
    let mut surface = both("1", "3");
    side(&mut surface, 900.0, 1);
    surface.frame(1000.0, &[(500, 300)]);
    side(&mut surface, 1100.0, 0);
    surface.frame(1150.0, &[(501, 300)]);
    surface.frame(1200.0, &[]);
    side(&mut surface, 2000.0, 1);
    tap(&mut surface, 2100.0, 100.0);
    surface.wait(4000.0);
    assert_eq!(surface.button().len(), 2);
}

#[test]
fn a_resting_finger_that_changes_mode_does_not_click() {
    for main in ["0", "1", "2"] {
        let mut surface = both(main, "3");
        surface.frame(0.0, &[(500, 300)]);
        side(&mut surface, 900.0, 1);
        surface.frame(910.0, &[(501, 300)]);
        surface.frame(1000.0, &[]);
        surface.wait(4000.0);
        assert_eq!(surface.button(), [], "main {main}");
    }
}

#[test]
fn a_lift_lost_with_dropped_events_is_forgotten() {
    let mut surface = trackpad();
    surface.frame(1000.0, &[(1050, 300)]);
    let time = 1_100_000;
    surface.all.surface_event(&crate::Event { time, kind: 0, code: 3, value: 0 }).unwrap();
    surface.all.surface_event(&crate::Event { time, kind: 0, code: 0, value: 0 }).unwrap();
    surface.frames(&line(3000.0, (400, 300), (10, 0), 10));
    surface.frame(3100.0, &[]);
    assert_eq!((surface.shown().len(), moved(&surface)), (0, true));
}

#[test]
fn closing_the_devices_forgets_held_keys() {
    let mut surface = both("2", "0");
    surface.key(900.0, EV_KEY, 42, 1);
    surface.frames(&line(1000.0, (300, 300), (10, 0), 10));
    surface.frame(1100.0, &[]);
    let set = |mode: &str| {
        crate::Settings::read(crate::tests::PHONE, |name| match name {
            "persist.opk.touchpad" => mode.into(),
            "persist.opk.touchpad.second" => "0".into(),
            _ => String::new(),
        })
    };
    // Both modes off, as the main loop does it; Shift is let go of meanwhile.
    surface.all.set(set("0"));
    assert!(!surface.all.in_use());
    surface.all.forget();
    assert!(surface.all.cursor.is_none());
}
