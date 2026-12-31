// SPDX-License-Identifier: MIT

//! What the daemon needs from Android: system properties and the log. The cargo build has
//! neither: every property is unset, and messages go to the standard error output.

#[cfg(target_os = "android")]
pub mod properties {
    use std::ffi::{c_char, c_int, c_void, CString};
    use std::ptr::null;

    const PROP_VALUE_MAX: usize = 92;

    extern "C" {
        fn __system_property_get(name: *const c_char, value: *mut c_char) -> c_int;
        fn __system_property_area_serial() -> u32;
        fn __system_property_wait(
            info: *const c_void,
            old: u32,
            new: *mut u32,
            timeout: *const c_void,
        ) -> bool;
    }

    /// The value, empty if the property is not set.
    pub fn get(name: &str) -> String {
        let Ok(name) = CString::new(name) else { return String::new() };
        let mut value = [0u8; PROP_VALUE_MAX];
        // SAFETY: the name ends with a zero, and no value is longer than the buffer.
        let len = unsafe { __system_property_get(name.as_ptr(), value.as_mut_ptr().cast()) };
        String::from_utf8_lossy(&value[..len.max(0) as usize]).into_owned()
    }

    /// A number that changes with every change of any property.
    pub fn serial() -> u32 {
        // SAFETY: the function has no requirements.
        unsafe { __system_property_area_serial() }
    }

    /// Sleeps until `serial` is no longer current.
    pub fn wait(serial: u32) {
        let mut new = 0;
        // SAFETY: `new` is valid during the call; null means any property and no timeout.
        unsafe { __system_property_wait(null(), serial, &mut new, null()) };
    }
}

#[cfg(not(target_os = "android"))]
pub mod properties {
    pub fn get(_name: &str) -> String {
        String::new()
    }

    pub fn serial() -> u32 {
        0
    }

    pub fn wait(_serial: u32) {}
}

/// Messages must not say what is typed, and none may repeat in normal operation.
pub mod log {
    #[cfg(target_os = "android")]
    fn write(priority: i32, text: &str) {
        use std::ffi::{c_char, c_int, CString};

        extern "C" {
            fn __android_log_write(
                priority: c_int,
                tag: *const c_char,
                text: *const c_char,
            ) -> c_int;
        }

        let Ok(text) = CString::new(text) else { return };
        // SAFETY: both strings end with a zero.
        unsafe { __android_log_write(priority, c"opkd".as_ptr(), text.as_ptr()) };
    }

    #[cfg(not(target_os = "android"))]
    fn write(_priority: i32, text: &str) {
        eprintln!("{text}");
    }

    pub fn info(text: &str) {
        write(4, text);
    }

    pub fn error(text: &str) {
        write(6, text);
    }
}
