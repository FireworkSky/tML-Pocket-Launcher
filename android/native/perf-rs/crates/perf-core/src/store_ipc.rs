//! Unix-socket client for the managed store runtime. Keeps line framing,
//! response limits, progress events and cancellation out of the Kotlin heap.

use std::ffi::{c_void, CStr, CString};
use std::io::{ErrorKind, Read, Write};
use std::os::raw::{c_char, c_int};
use std::os::unix::net::UnixStream;
use std::path::Path;
use std::ptr;
use std::slice;
use std::time::{Duration, Instant};

use crate::store_protocol::{
    build_request_line, build_transfer_params, parse_response_line, ParsedResponse, StoreError,
    StoreResult,
};

const MAX_RESPONSE_BYTES: usize = 2_000_000;
const READ_POLL: Duration = Duration::from_millis(1000);

fn timeout_for(method: &str) -> Duration {
    if method.ends_with("download") || method == "gog.import" {
        Duration::from_millis(7_500_000)
    } else {
        Duration::from_millis(120_000)
    }
}

fn send_cancel(endpoint: &str, secret: &str, transfer_id: &str) -> StoreResult<bool> {
    let params = build_transfer_params(transfer_id);
    let mut never_cancel = || Ok(false);
    let mut no_progress = |_message: &str, _percent: i32| Ok(());
    let data = request_store(
        endpoint,
        secret,
        "cancel",
        None,
        &params,
        &mut never_cancel,
        &mut no_progress,
    )?;
    let Some(bytes) = data else {
        return Ok(true);
    };
    let text =
        std::str::from_utf8(&bytes).map_err(|_| StoreError::io("Invalid store response."))?;
    Ok(text.trim() == "true")
}

pub fn request_store(
    endpoint: &str,
    secret: &str,
    method: &str,
    transfer_id: Option<&str>,
    params: &[u8],
    cancel: &mut dyn FnMut() -> StoreResult<bool>,
    progress: &mut dyn FnMut(&str, i32) -> StoreResult<()>,
) -> StoreResult<Option<Vec<u8>>> {
    if cancel()? {
        return Err(StoreError::interrupted("Operation canceled."));
    }
    let deadline = Instant::now() + timeout_for(method);
    let mut stream = UnixStream::connect(Path::new(endpoint))
        .map_err(|_| StoreError::io("The store runtime is unavailable. Try again."))?;
    let mut line = build_request_line(secret, method, transfer_id, params);
    line.push(b'\n');
    stream
        .write_all(&line)
        .and_then(|_| stream.flush())
        .map_err(|_| StoreError::io("The store connection closed. Try again."))?;

    let mut partial = Vec::with_capacity(256);
    let mut chunk = [0u8; 8192];
    let mut cancel_sent = false;
    loop {
        if Instant::now() >= deadline {
            return Err(StoreError::io("The store request timed out. Try again."));
        }
        if cancel()? {
            if let Some(transfer_id) = transfer_id {
                if !cancel_sent {
                    cancel_sent = send_cancel(endpoint, secret, transfer_id)?;
                }
            } else {
                return Err(StoreError::interrupted("Operation canceled."));
            }
        }
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            return Err(StoreError::io("The store request timed out. Try again."));
        }
        let wait = remaining.min(READ_POLL).max(Duration::from_millis(1));
        stream
            .set_read_timeout(Some(wait))
            .map_err(|_| StoreError::io("The store connection closed. Try again."))?;
        match stream.read(&mut chunk) {
            Ok(0) => return Err(StoreError::io("The store connection closed. Try again.")),
            Ok(count) => {
                for &byte in &chunk[..count] {
                    if byte == b'\n' {
                        let response_line = std::mem::take(&mut partial);
                        match parse_response_line(&response_line)? {
                            ParsedResponse::Progress {
                                message,
                                progress: percent,
                            } => progress(&message, percent)?,
                            ParsedResponse::Final { data } => return Ok(data),
                        }
                    } else {
                        if partial.len() >= MAX_RESPONSE_BYTES {
                            return Err(StoreError::argument("The runtime response is too large."));
                        }
                        partial.push(byte);
                    }
                }
            }
            Err(error)
                if matches!(
                    error.kind(),
                    ErrorKind::WouldBlock | ErrorKind::TimedOut | ErrorKind::Interrupted
                ) => {}
            Err(_) => return Err(StoreError::io("The store connection closed. Try again.")),
        }
    }
}

pub type StoreCancelFn = unsafe extern "C" fn(*mut c_void) -> c_int;
pub type StoreProgressFn = unsafe extern "C" fn(*const u8, usize, c_int, *mut c_void) -> c_int;

unsafe fn required_cstr<'a>(pointer: *const c_char) -> StoreResult<&'a str> {
    if pointer.is_null() {
        return Err(StoreError::argument("Unable to read store request."));
    }
    CStr::from_ptr(pointer)
        .to_str()
        .map_err(|_| StoreError::argument("Unable to read store request."))
}

#[no_mangle]
pub unsafe extern "C" fn tml_store_request(
    endpoint: *const c_char,
    secret: *const c_char,
    method: *const c_char,
    transfer_id: *const c_char,
    params: *const u8,
    params_len: usize,
    cancel_cb: Option<StoreCancelFn>,
    cancel_ud: *mut c_void,
    progress_cb: Option<StoreProgressFn>,
    progress_ud: *mut c_void,
    out_data: *mut *mut u8,
    out_len: *mut u32,
    out_present: *mut c_int,
    out_error: *mut *mut c_char,
    out_kind: *mut c_int,
) -> c_int {
    if !out_data.is_null() {
        *out_data = ptr::null_mut();
    }
    if !out_len.is_null() {
        *out_len = 0;
    }
    if !out_present.is_null() {
        *out_present = 0;
    }
    if !out_error.is_null() {
        *out_error = ptr::null_mut();
    }
    if !out_kind.is_null() {
        *out_kind = 0;
    }
    let result = (|| -> StoreResult<Option<Vec<u8>>> {
        let endpoint = required_cstr(endpoint)?;
        let secret = required_cstr(secret)?;
        let method = required_cstr(method)?;
        let transfer_id = if transfer_id.is_null() {
            None
        } else {
            let value = required_cstr(transfer_id)?;
            if value.is_empty() {
                None
            } else {
                Some(value)
            }
        };
        if params.is_null() && params_len > 0 {
            return Err(StoreError::argument("Invalid store request parameters."));
        }
        let parameter_bytes = if params_len == 0 {
            &[]
        } else {
            slice::from_raw_parts(params, params_len)
        };
        let mut cancel = || -> StoreResult<bool> {
            if let Some(callbacks) = cancel_cb {
                let rc = callbacks(cancel_ud);
                if rc < 0 {
                    return Err(StoreError::io("Store cancellation callback failed."));
                }
                return Ok(rc == 0);
            }
            Ok(false)
        };
        let mut progress = |message: &str, percent: i32| -> StoreResult<()> {
            if let Some(callback) = progress_cb {
                let rc = callback(
                    message.as_ptr(),
                    message.len(),
                    percent as c_int,
                    progress_ud,
                );
                if rc < 0 {
                    return Err(StoreError::io("Store progress callback failed."));
                }
            }
            Ok(())
        };
        request_store(
            endpoint,
            secret,
            method,
            transfer_id,
            parameter_bytes,
            &mut cancel,
            &mut progress,
        )
    })();
    match result {
        Ok(data) => {
            if let Some(bytes) = data {
                let len = bytes.len();
                if !out_data.is_null() {
                    let boxed = bytes.into_boxed_slice();
                    *out_data = Box::into_raw(boxed) as *mut u8;
                }
                if !out_len.is_null() {
                    *out_len = len.min(u32::MAX as usize) as u32;
                }
                if !out_present.is_null() {
                    *out_present = 1;
                }
            }
            0
        }
        Err(error) => {
            if !out_error.is_null() {
                if let Ok(text) = CString::new(error.message.replace('\0', " ")) {
                    *out_error = text.into_raw();
                }
            }
            if !out_kind.is_null() {
                *out_kind = error.kind as i32;
            }
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_store_free_bytes(pointer: *mut u8, len: u32) {
    if !pointer.is_null() {
        drop(Box::from_raw(ptr::slice_from_raw_parts_mut(
            pointer,
            len as usize,
        )));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_store_free_text(pointer: *mut c_char) {
    if !pointer.is_null() {
        drop(CString::from_raw(pointer));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timeout_budget_matches_download_methods() {
        assert_eq!(timeout_for("status"), Duration::from_millis(120_000));
        assert_eq!(
            timeout_for("workshop.download"),
            Duration::from_millis(7_500_000)
        );
        assert_eq!(timeout_for("gog.import"), Duration::from_millis(7_500_000));
    }

    #[test]
    fn rejects_cancelled_requests_before_connecting() {
        let mut cancel = || Ok(true);
        let mut progress = |_message: &str, _percent: i32| Ok(());
        let error = request_store(
            "/tmp/tml-no-store.sock",
            "secret",
            "status",
            None,
            b"{}",
            &mut cancel,
            &mut progress,
        )
        .unwrap_err();
        assert_eq!(
            error.kind,
            crate::store_protocol::StoreErrorKind::Interrupted
        );
        assert_eq!(error.message, "Operation canceled.");
    }
}
