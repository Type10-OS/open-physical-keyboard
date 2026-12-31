// SPDX-License-Identifier: MIT

use super::*;

#[test]
fn events_without_monotonic_times_get_the_time_of_the_read() {
    let path = std::env::temp_dir().join(format!("opkd-{}", std::process::id()));
    let mut bytes = Vec::new();
    bytes.extend(7i64.to_ne_bytes());
    bytes.extend(5i64.to_ne_bytes());
    bytes.extend(EV_ABS.to_ne_bytes());
    bytes.extend(ABS_MT_POSITION_X.to_ne_bytes());
    bytes.extend((-3i32).to_ne_bytes());
    fs::write(&path, &bytes).unwrap();
    let open = |monotonic| Device { file: File::open(&path).unwrap(), monotonic };
    let mut devices = [open(true), open(false)];
    fs::remove_file(&path).unwrap();
    let start = now();
    let [event, other] = devices.each_mut().map(|device| device.read().unwrap().remove(0));
    assert_eq!((event.time, event.kind, event.code, event.value), (7_000_005, 3, 0x35, -3));
    assert!((start..=now()).contains(&other.time));
}

#[test]
fn an_input_that_fails_reports_lost_events_and_is_retried_later() {
    // Reading a directory fails.
    let device = Device { file: File::open("/").unwrap(), monotonic: true };
    let mut input = Input::new("opk-test".into());
    input.device = Some(device);
    let events = input.read();
    let lost = events.iter().map(|event| (event.kind, event.code)).collect::<Vec<_>>();
    assert_eq!(lost, [(EV_SYN, SYN_DROPPED)]);
    assert!(!input.is_open() && !input.is_touched() && !input.retry.is_due(now()));
    assert!(input.read().is_empty());

    // A touchscreen is only asked, never read.
    let mut screen = Input::new("opk-test".into());
    screen.device = Some(Device { file: File::open("/").unwrap(), monotonic: true });
    assert!(!screen.is_touched() && !screen.is_open());
}

#[test]
fn the_delay_grows_until_it_works() {
    let mut retry = Retry::default();
    assert!(retry.is_due(0));
    for (failure, seconds) in [1, 2, 4, 8, 16, 32, 64, 64].into_iter().enumerate() {
        assert_eq!(retry.failed(0), failure == 0);
        assert!(!retry.is_due(seconds * 1_000_000 - 1) && retry.is_due(seconds * 1_000_000));
    }
    retry.worked();
    assert!(retry.is_due(0) && retry.failed(0));
}
