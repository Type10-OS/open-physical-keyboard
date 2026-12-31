// SPDX-License-Identifier: MIT

//! Scrolling in text fields and with a screen reader. A page can drop its text field when it is
//! touched, but not when a wheel scrolls it. A screen reader takes touches as its own gestures.
//!
//! The virtual device is a high-resolution wheel. Android scrolls 64 dp per 120 units, so a
//! unit is a pixel at 300 dpi. What scrolls is set by opk-wheel.idc and
//! patches/frameworks/native. Only up and down: views disagree about the direction
//! of sideways scrolls.
//!
//! Android gives a wheel no fling, so it is made here with Android's own curve.

use super::*;

const REL_WHEEL_HI_RES: u16 = 0x0b;

/// The speed at lifting is measured over this time.
const SPEED_TIME: Micros = 40_000;
/// Units per second below which there is no fling: Android's 50 dp.
const MIN_FLING: f64 = 94.0;
/// Units per second above which a fling gets no faster: Android's 8000 dp. Two frames a
/// few microseconds apart would otherwise give a speed that no finger has.
const MAX_FLING: f64 = 15000.0;
/// Time between two movements of a fling: half a frame at 120 Hz, so that no frame goes
/// without one.
const TICK: Micros = 4_000;
/// Android's OverScroller: friction in pixels at 300 dpi, the exponent of its slowing down
/// (ln 0.78 / ln 0.9) and the tension at its start.
const FRICTION: f64 = 0.015 * 9.80665 * 39.37 * 300.0 * 0.84;
const DECELERATION: f64 = 2.3582;
const TENSION: f64 = 0.35;

pub fn create() -> io::Result<File> {
    create_device("opk-wheel", 4, None, &[], &[], Some(REL_WHEEL_HI_RES))
}

struct Fling {
    start: Micros,
    next: Micros,
    /// Units passed on before it, and those it adds.
    from: i32,
    distance: f64,
    duration: f64,
}

pub struct Wheel<W> {
    pub out: Output<W>,
    /// Surface Y at which the scrolling started.
    start: i32,
    /// Units of the wheel per 100 of the surface.
    scale: i32,
    /// Units passed on since the start.
    passed: i32,
    fling: Option<Fling>,
}

impl<W: Write> Wheel<W> {
    pub fn new(out: W) -> Self {
        Wheel { out: Output::new(out), start: 0, scale: 0, passed: 0, fling: None }
    }

    /// Starts where the finger is now.
    pub fn start(&mut self, y: i32, settings: &Settings) {
        let scale = settings.scale().1 * 300 / settings.phone.density;
        (self.start, self.scale, self.passed, self.fling) = (y, scale, 0, None);
    }

    pub fn move_to(&mut self, time: Micros, y: i32) -> io::Result<()> {
        self.scroll_to(time, scaled(y - self.start, self.scale))
    }

    /// Passes on what is missing to `pixels` since the start, so that no fraction is lost.
    fn scroll_to(&mut self, time: Micros, pixels: i32) -> io::Result<()> {
        let step = pixels - std::mem::replace(&mut self.passed, pixels);
        if step == 0 {
            return Ok(());
        }
        self.out.frame(time, &[(EV_REL, REL_WHEEL_HI_RES, step)])
    }

    /// Goes on by itself if the finger was moving when it lifted.
    pub fn finish(&mut self, time: Micros, finger: &Finger) {
        let Some((&(end, at), before)) = finger.trail.split_last() else { return };
        let recent = before.iter().find(|point| point.0 >= end - SPEED_TIME);
        let Some(&(since, from)) = recent.or(before.last()) else { return };
        if time - end >= STOP_GAP || end == since {
            return;
        }
        let travel = f64::from(at.1 - from.1) * f64::from(self.scale) / 100.0;
        let speed = (travel * 1e6 / (end - since) as f64).clamp(-MAX_FLING, MAX_FLING);
        if speed.abs() < MIN_FLING {
            return;
        }
        let force = (TENSION * speed.abs() / FRICTION).ln();
        let distance = FRICTION * (DECELERATION / (DECELERATION - 1.0) * force).exp();
        self.fling = Some(Fling {
            start: time,
            next: time + TICK,
            from: self.passed,
            distance: distance.copysign(speed),
            duration: (force / (DECELERATION - 1.0)).exp() * 1e6,
        });
    }

    pub fn stop(&mut self) {
        self.fling = None;
    }

    pub fn deadline(&self) -> Option<Micros> {
        self.fling.as_ref().map(|fling| fling.next)
    }

    /// Moves a fling on if it is due.
    pub fn expire(&mut self, time: Micros) -> io::Result<()> {
        let Some(fling) = self.fling.as_mut().filter(|fling| fling.next <= time) else {
            return Ok(());
        };
        let left = 1.0 - ((time - fling.start) as f64 / fling.duration).min(1.0);
        // Starts with the speed of the finger and stays within 2.5 % of the distance from
        // Android's spline.
        let part = 1.0 - left.powf(1.0 / TENSION);
        let pixels = fling.from.saturating_add((fling.distance * part).round() as i32);
        fling.next = time + TICK;
        if left == 0.0 {
            self.fling = None;
        }
        self.scroll_to(time, pixels)
    }
}

#[cfg(test)]
mod tests;
