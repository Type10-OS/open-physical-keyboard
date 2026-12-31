// SPDX-License-Identifier: MIT

use super::*;
use crate::tests::{line, Frame, Surface};

/// A surface in a text field.
fn field(values: &[(&str, &str)]) -> Surface {
    let mut surface = Surface::with(values);
    surface.all.text_field = true;
    surface
}

fn total(surface: &Surface) -> i32 {
    surface.turned().iter().map(|turn| turn.1).sum()
}

fn lifted(mut frames: Vec<Frame>, after: f64) -> Vec<Frame> {
    frames.push((frames[frames.len() - 1].0 + after, vec![]));
    frames
}

#[test]
fn the_content_follows_the_finger_exactly_and_nothing_is_touched() {
    for (step, slop) in [((1, 7), 28), ((-2, -9), 27), ((0, 1), 24)] {
        let mut surface = field(&[]);
        surface.frames(&line(1000.0, (500, 300), step, 31));
        assert_eq!(total(&surface), step.1 * 30 - slop * step.1.signum(), "{step:?}");
        assert!(surface.turned().iter().all(|turn| turn.1 == step.1));
        assert!(surface.shown().is_empty());
    }
}

#[test]
fn fractions_of_a_pixel_are_carried() {
    let mut surface = field(&[("swipe.speed", "150")]);
    surface.frames(&line(1000.0, (500, 100), (0, 1), 225));
    assert_eq!(total(&surface), 300);
    assert!(surface.turned().iter().all(|turn| (1..=2).contains(&turn.1)));
    let mut surface = field(&[("swipe.reverse", "1")]);
    surface.frames(&line(1000.0, (500, 100), (0, 10), 21));
    assert_eq!(total(&surface), -170);
}

#[test]
fn sideways_swipes_do_nothing() {
    let mut surface = field(&[]);
    surface.frames(&lifted(line(1000.0, (100, 300), (30, 12), 25), 10.0));
    surface.wait(9000.0);
    assert!(surface.turned().is_empty() && surface.shown().is_empty());
}

#[test]
fn a_fling_goes_as_far_and_as_long_as_androids() {
    let cases = [(20, 408.0, 582.0), (-20, -408.0, 582.0), (60, 2746.0, 1307.0)];
    for (step, distance, duration) in cases {
        let mut surface = field(&[]);
        let frames = lifted(line(1000.0, (500, 300 - 4 * step), (0, step), 9), 10.0);
        surface.frames(&frames[..9]);
        let before = total(&surface);
        surface.frames(&frames[9..]);
        surface.wait(9000.0);
        assert!((f64::from(total(&surface) - before) - distance).abs() < 2.0, "{step}");
        let turns = surface.turned();
        // The last pixel comes early.
        let took = turns[turns.len() - 1].0 - 1090.0;
        assert!((duration * 0.8..duration + 5.0).contains(&took), "{step} {took}");
        // It starts as fast as the finger was.
        let first = turns.iter().find(|turn| turn.0 > 1090.0).unwrap();
        assert!((f64::from(first.1) - f64::from(step) * 0.4).abs() <= 1.0, "{first:?}");
    }
}

#[test]
fn a_fling_has_the_speed_of_the_last_moment() {
    let fling = |frames: Vec<Frame>| {
        let mut surface = field(&[]);
        surface.frames(&frames);
        let before = total(&surface);
        surface.frame(1100.0, &[]);
        surface.wait(9000.0);
        total(&surface) - before
    };
    let mut slowed = line(1000.0, (500, 0), (0, 40), 6);
    slowed.extend(line(1060.0, (500, 210), (0, 10), 4));
    assert_eq!(fling(slowed), fling(line(1000.0, (500, 100), (0, 10), 10)));
}

#[test]
fn a_fling_is_no_faster_than_androids_fastest() {
    // After a rest, 80 pixels in a microsecond.
    let burst = [(1000.0, 100), (1010.0, 140), (1100.0, 140), (1100.001, 180)];
    let burst = burst.iter().map(|&(time, y)| (time, vec![(500, y)])).collect();
    // 15000 pixels per second, and twice that.
    let cases = [line(1000.0, (500, 0), (0, 75), 5), line(1000.0, (500, 0), (0, 150), 5), burst];
    for (case, frames) in cases.into_iter().enumerate() {
        let frames = lifted(frames, 10.0);
        let (moves, lift) = frames.split_at(frames.len() - 1);
        let mut surface = field(&[("swipe.speed", "200")]);
        surface.frames(moves);
        let before = total(&surface);
        surface.frames(lift);
        surface.wait(9000.0);
        assert_eq!(total(&surface) - before, 13474, "{case}");
    }
}

#[test]
fn a_finger_that_stopped_or_crept_does_not_fling() {
    let mut surface = field(&[]);
    surface.frames(&lifted(line(1000.0, (500, 300), (0, 20), 9), 60.0));
    surface.wait(9000.0);
    assert_eq!(total(&surface), 120);
    let mut surface = field(&[]);
    // 50 pixels per second.
    let creep = (0..60).map(|i| (1000.0 + 20.0 * f64::from(i), vec![(500, 300 + i)]));
    surface.frames(&lifted(creep.collect(), 10.0));
    surface.wait(9000.0);
    assert_eq!(total(&surface), 35);
}

/// Turns of the wheel from `time` on after a fast swipe that ends at 1090 ms.
fn after(time: f64, act: impl Fn(&mut Surface)) -> usize {
    let mut surface = field(&[]);
    surface.frames(&lifted(line(1000.0, (500, 100), (0, 40), 9), 10.0));
    surface.wait(time - 1.0);
    act(&mut surface);
    surface.wait(9000.0);
    surface.turned().iter().filter(|turn| turn.0 >= time).count()
}

#[test]
fn a_touch_a_key_or_another_focus_stops_a_fling() {
    assert!(after(1200.0, |_| ()) > 50);
    assert_eq!(after(1200.0, |surface| surface.frame(1200.0, &[(500, 300)])), 0);
    assert_eq!(after(1200.0, |surface| surface.key(1200.0, EV_KEY, 30, 1)), 0);
    assert_eq!(after(1200.0, |surface| surface.all.text_field = false), 0);
}

#[test]
fn a_finger_in_the_pause_stops_a_fling() {
    let mut surface = field(&[("touchpad.second", "1"), ("swipe.pause", "1000")]);
    surface.key(900.0, EV_KEY, 30, 1);
    surface.side(950.0, 1);
    surface.frames(&lifted(line(1000.0, (500, 100), (0, 40), 9), 10.0));
    surface.side(1100.0, 0);
    surface.wait(1200.0);
    let before = surface.turned().len();
    assert!(before > 20);
    surface.frame(1201.0, &[(500, 300)]);
    surface.wait(9000.0);
    assert_eq!(surface.turned().len(), before);
}

#[test]
fn no_fling_starts_under_another_finger() {
    let mut surface = field(&[]);
    surface.frames(&line(1000.0, (900, 100), (0, 40), 9));
    let before = surface.turned().len();
    // It lands as the first one lifts, and rests.
    surface.frame(1090.0, &[(200, 300)]);
    surface.wait(9000.0);
    assert_eq!(surface.turned().len(), before);
}

#[test]
fn a_key_press_ends_the_swipe_without_a_fling() {
    let mut surface = field(&[("swipe.pause", "500")]);
    surface.frames(&line(1000.0, (500, 100), (0, 30), 9));
    let before = surface.turned().len();
    assert!(before > 0);
    surface.key(1085.0, EV_KEY, 30, 1);
    surface.frames(&lifted(line(1090.0, (500, 370), (0, 30), 5), 10.0));
    surface.wait(9000.0);
    assert_eq!(surface.turned().len(), before);
}

#[test]
fn elsewhere_swipes_are_touches_and_a_running_one_stays_what_it_is() {
    let frames = lifted(line(1000.0, (500, 100), (0, 30), 12), 10.0);
    for in_field in [false, true] {
        let mut surface = field(&[]);
        surface.all.text_field = in_field;
        surface.frames(&frames[..6]);
        surface.all.text_field = !in_field;
        surface.frames(&frames[6..]);
        surface.wait(9000.0);
        assert_eq!(surface.shown().len(), usize::from(!in_field));
        // It follows the finger to the end, but does not fling into another window.
        assert_eq!(total(&surface), if in_field { 300 } else { 0 });
    }
}

#[test]
fn a_slow_swipe_is_not_cancelled_for_being_unclear() {
    let mut surface = field(&[]);
    surface.frames(&line(1000.0, (500, 300), (0, 1), 26));
    surface.wait(3000.0);
    surface.frames(&line(3000.0, (500, 326), (0, 1), 10));
    assert_eq!(total(&surface), 11);
}

#[test]
fn with_a_screen_reader_the_wheel_scrolls_everywhere() {
    for in_field in [false, true] {
        let mut surface = Surface::with(&[]);
        (surface.all.text_field, surface.all.exploring) = (in_field, true);
        surface.frames(&lifted(line(1000.0, (500, 100), (0, 30), 12), 10.0));
        assert_eq!(total(&surface), 300);
        assert!(surface.all.is_flinging());
        surface.wait(1200.0);
        let before = total(&surface);
        assert!(before > 330 && surface.shown().is_empty());
        surface.all.stop_fling();
        surface.wait(9000.0);
        assert_eq!(total(&surface), before);
    }
}

#[test]
fn a_swipe_starts_anew_after_the_virtual_devices_were_dropped() {
    let mut surface = field(&[]);
    surface.frames(&line(1000.0, (500, 100), (0, 30), 5));
    surface.all.tear_down();
    // Nothing takes the swipe, and nothing waits for it.
    surface.frames(&line(1050.0, (500, 250), (0, 30), 5));
    assert!(surface.all.scroll.is_none() && surface.all.deadline().is_none());
    assert!(!surface.all.busy());
}

#[test]
fn a_flick_that_ends_as_soon_as_it_is_clear_flings() {
    let mut surface = field(&[]);
    surface.frames(&lifted(line(1000.0, (500, 100), (0, 12), 3), 10.0));
    assert!(surface.turned().is_empty());
    surface.wait(9000.0);
    assert!(total(&surface) > 100);
}
