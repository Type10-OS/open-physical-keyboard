// SPDX-License-Identifier: MIT

//! The input devices the daemon listens to. One that is missing or fails is tried again with a
//! growing delay, and the others go on without it.

use super::*;

const EVIOCGNAME_256: u32 = 0x8100_4506;
const EVIOCGKEY_96: u32 = 0x8060_4518;
const EVIOCSCLOCKID: u32 = 0x4004_45a0;

/// When to try again what failed: after 1 second, then after twice as long each time, up to 64.
#[derive(Default)]
pub struct Retry {
    failures: u32,
    at: Micros,
}

impl Retry {
    pub fn is_due(&self, time: Micros) -> bool {
        time >= self.at
    }

    /// Returns whether it worked before.
    pub fn failed(&mut self, time: Micros) -> bool {
        self.at = time + (1_000_000 << self.failures.min(6));
        self.failures = self.failures.saturating_add(1);
        self.failures == 1
    }

    pub fn worked(&mut self) {
        *self = Retry::default();
    }
}

pub struct Event {
    pub time: Micros,
    pub kind: u16,
    pub code: u16,
    pub value: i32,
}

pub struct Device {
    pub file: File,
    /// Whether its events carry monotonic times.
    pub monotonic: bool,
}

impl Device {
    fn open(name: &str) -> io::Result<Device> {
        let mut error = io::Error::new(io::ErrorKind::NotFound, "no such device");
        for entry in fs::read_dir("/dev/input")? {
            let file = match OpenOptions::new().read(true).open(entry?.path()) {
                Ok(file) => file,
                Err(denied) => {
                    error = denied;
                    continue;
                }
            };
            let fd = file.as_raw_fd();
            let mut buf = [0u8; 256];
            // SAFETY: the request writes at most 256 bytes.
            if unsafe { ioctl(fd, EVIOCGNAME_256 as i32, buf.as_mut_ptr()) } < 0 {
                continue;
            }
            let end = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
            if &buf[..end] == name.as_bytes() {
                // SAFETY: the request reads an int.
                let monotonic = unsafe { ioctl(fd, EVIOCSCLOCKID as i32, &CLOCK_MONOTONIC) } >= 0;
                return Ok(Device { file, monotonic });
            }
        }
        Err(error)
    }

    /// Waiting events. Without monotonic times they get the time of the read.
    pub fn read(&mut self) -> io::Result<Vec<Event>> {
        let mut buf = [0u8; EVENT_SIZE * 64];
        let n = self.file.read(&mut buf)?;
        let read_at = now();
        let parse = |ev: &[u8]| {
            let long = |i: usize| i64::from_ne_bytes(ev[i..i + 8].try_into().unwrap());
            Event {
                time: if self.monotonic { long(0) * 1_000_000 + long(8) } else { read_at },
                kind: u16::from_ne_bytes([ev[16], ev[17]]),
                code: u16::from_ne_bytes([ev[18], ev[19]]),
                value: i32::from_ne_bytes([ev[20], ev[21], ev[22], ev[23]]),
            }
        };
        Ok(buf[..n].chunks_exact(EVENT_SIZE).map(parse).collect())
    }
}

pub struct Input {
    /// Empty if the phone has no such device.
    name: String,
    device: Option<Device>,
    retry: Retry,
    /// What the log last said: whether the device works.
    logged: Option<bool>,
}

impl Input {
    pub fn new(name: String) -> Input {
        Input { name, device: None, retry: Retry::default(), logged: None }
    }

    pub fn is_open(&self) -> bool {
        self.device.is_some()
    }

    fn open(&mut self) {
        if self.name.is_empty() || self.is_open() || !self.retry.is_due(now()) {
            return;
        }
        match Device::open(&self.name) {
            Ok(device) => {
                if self.logged.replace(true) != Some(true) {
                    let clock = if device.monotonic { "" } else { ", without monotonic times" };
                    log::info(&format!("{}: opened{clock}", self.name));
                }
                self.device = Some(device);
            }
            Err(error) => self.fail(&error),
        }
    }

    fn fail(&mut self, error: &io::Error) {
        if self.logged.replace(false) != Some(false) {
            log::error(&format!("{}: {error}", self.name));
        }
        self.device = None;
        self.retry.failed(now());
    }

    /// Waiting events. After an error it reports lost events, so that nothing stays pressed.
    pub fn read(&mut self) -> Vec<Event> {
        let Some(device) = &mut self.device else { return Vec::new() };
        match device.read() {
            Ok(events) => {
                self.retry.worked();
                events
            }
            Err(error) => {
                self.fail(&error);
                vec![Event { time: now(), kind: EV_SYN, code: SYN_DROPPED, value: 0 }]
            }
        }
    }

    /// Whether a finger is on this touchscreen.
    pub fn is_touched(&mut self) -> bool {
        let Some(device) = &self.device else { return false };
        let mut keys = [0u8; 96];
        // SAFETY: the request writes at most 96 bytes.
        let len = unsafe { ioctl(device.file.as_raw_fd(), EVIOCGKEY_96 as i32, keys.as_mut_ptr()) };
        match check(len) {
            Ok(()) => self.retry.worked(),
            Err(error) => self.fail(&error),
        }
        keys[usize::from(BTN_TOUCH / 8)] & (1 << (BTN_TOUCH % 8)) != 0
    }
}

pub struct Inputs {
    pub pad: Input,
    pub keys: Input,
    /// The keys at the side of the phone.
    pub side: Input,
    /// The display. Its events are not read, see `Input::is_touched`.
    pub screen: Input,
}

impl Inputs {
    pub fn new(get: impl Fn(&str) -> String) -> Inputs {
        let input = |name: &str| Input::new(get(&format!("ro.opk.input.{name}")));
        Inputs {
            pad: input("touchpad"),
            keys: input("keyboard"),
            side: input("side_keys"),
            screen: input("touchscreen"),
        }
    }

    fn all(&mut self) -> [&mut Input; 4] {
        [&mut self.pad, &mut self.keys, &mut self.side, &mut self.screen]
    }

    pub fn open(&mut self) {
        self.all().into_iter().for_each(Input::open);
    }

    /// So that events neither wake the daemon nor pile up.
    pub fn close(&mut self) {
        self.all().into_iter().for_each(|input| input.device = None);
    }

    /// Waits up to `timeout` milliseconds. Returns whether surface, keys and side keys have
    /// events.
    pub fn wait(&self, timeout: i32) -> io::Result<[bool; 3]> {
        // poll ignores negative descriptors.
        let mut fds = [&self.pad, &self.keys, &self.side].map(|input| PollFd {
            fd: input.device.as_ref().map_or(-1, |device| device.file.as_raw_fd()),
            events: 1,
            revents: 0,
        });
        // SAFETY: the array has the three entries.
        check(unsafe { poll(fds.as_mut_ptr(), 3, timeout) })?;
        Ok(fds.map(|fd| fd.revents != 0))
    }
}

#[cfg(test)]
mod tests;
