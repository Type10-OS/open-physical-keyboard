// SPDX-License-Identifier: MIT

use crate::tests::*;
use crate::{Point, EV_KEY};

const LEFT: u16 = 105;
const RIGHT: u16 = 106;
const UP: u16 = 103;
const DOWN: u16 = 108;
const SHIFT: u16 = 42;

fn cursor() -> Surface {
    Surface::with(&[("touchpad", "2")])
}

/// Arrows of a swipe with a frame every 10 ms.
fn arrows(from: Point, step: Point, frames: i32) -> Vec<u16> {
    let mut surface = cursor();
    surface.frames(&line(1000.0, from, step, frames + 1));
    surface.arrows()
}

#[test]
fn slow_travel_gives_one_arrow_per_step() {
    // 300 units: 7 characters of 40, 4 lines of 70.
    for (step, arrow, count) in
        [((3, 0), RIGHT, 7), ((-3, 0), LEFT, 7), ((0, 3), DOWN, 4), ((0, -3), UP, 4)]
    {
        assert_eq!(arrows((500, 300), step, 100), vec![arrow; count]);
    }
}

#[test]
fn fast_travel_counts_up_to_two_and_a_half_times() {
    // 600, 1800 and 3000 units per second.
    for (step, frames, count) in [(6, 50, 7), (18, 12, 8), (30, 11, 19)] {
        assert_eq!(arrows((100, 300), (step, 0), frames).len(), count, "{step}");
    }
    // A finger that slows down soon counts once again.
    let mut surface = cursor();
    surface.frames(&line(1000.0, (100, 300), (30, 0), 12));
    surface.frames(&line(1120.0, (436, 300), (6, 0), 33));
    assert_eq!(surface.arrows().len(), 19 + 5);
}

#[test]
fn a_resting_or_barely_moving_finger_does_nothing() {
    assert_eq!(arrows((500, 300), (0, 0), 200), []);
    assert_eq!(arrows((500, 300), (1, 0), 39), []);
}

#[test]
fn every_arrow_is_released_before_the_next() {
    let mut surface = cursor();
    surface.frames(&line(1000.0, (100, 300), (60, 0), 12));
    let typed = surface.typed();
    // One for the start, then the two that a frame may have.
    assert_eq!(typed.len(), 2 * (1 + 10 * 2));
    assert!(typed.chunks(2).all(|tap| *tap == [(RIGHT, 1), (RIGHT, 0)]));
}

#[test]
fn a_slanted_swipe_stays_on_its_line_and_a_clear_turn_leaves_it() {
    assert!(arrows((200, 100), (5, 4), 100).iter().all(|&key| key == RIGHT));
    assert!(arrows((500, 100), (2, 4), 100).iter().all(|&key| key == DOWN));
    let mut surface = cursor();
    surface.frames(&line(1000.0, (300, 100), (4, 0), 21));
    // 100 units to turn, then one line.
    surface.frames(&line(1210.0, (380, 104), (0, 4), 44));
    assert_eq!(surface.arrows(), [RIGHT, RIGHT, DOWN]);
}

#[test]
fn held_shift_selects_until_it_is_released() {
    let mut surface = cursor();
    surface.key(900.0, EV_KEY, SHIFT, 1);
    surface.frames(&line(1000.0, (300, 300), (10, 0), 5));
    surface.key(1045.0, EV_KEY, SHIFT, 0);
    // The rest of this swipe would drop the selection.
    surface.frames(&line(1050.0, (350, 300), (10, 0), 20));
    surface.frame(1260.0, &[]);
    assert_eq!(surface.typed(), [(SHIFT, 1), (RIGHT, 1), (RIGHT, 0), (SHIFT, 0)]);
    surface.frames(&line(1300.0, (300, 300), (10, 0), 5));
    assert_eq!(surface.typed()[4..], [(RIGHT, 1), (RIGHT, 0)]);
}

#[test]
fn a_lift_lost_after_shift_was_released_does_not_cost_the_next_swipe() {
    let mut surface = cursor();
    surface.key(900.0, EV_KEY, SHIFT, 1);
    surface.frames(&line(1000.0, (300, 300), (10, 0), 5));
    surface.key(1045.0, EV_KEY, SHIFT, 0);
    // Events are lost, the lift among them.
    let time = 1_050_000;
    surface.all.surface_event(&crate::Event { time, kind: 0, code: 3, value: 0 }).unwrap();
    surface.all.surface_event(&crate::Event { time, kind: 0, code: 0, value: 0 }).unwrap();
    assert_eq!(surface.typed(), [(SHIFT, 1), (RIGHT, 1), (RIGHT, 0), (SHIFT, 0)]);
    surface.frames(&line(6000.0, (300, 300), (10, 0), 5));
    assert_eq!(surface.typed()[4..], [(RIGHT, 1), (RIGHT, 0)]);
}

#[test]
fn the_step_can_be_changed() {
    for (step, count) in [("24", 12), ("60", 5), ("120", 2)] {
        let mut surface = Surface::with(&[("touchpad", "2"), ("cursor.step", step)]);
        surface.frames(&line(1000.0, (300, 300), (3, 0), 101));
        assert_eq!(surface.arrows().len(), count);
    }
}
