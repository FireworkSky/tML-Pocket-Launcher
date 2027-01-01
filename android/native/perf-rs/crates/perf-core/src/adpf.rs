use std::env;
use std::ffi::c_void;
use std::os::raw::{c_char, c_int};
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicIsize, AtomicU32, AtomicUsize, Ordering};
use std::sync::Mutex;

use crate::log;

pub const THERMAL_PRESSURE_NORMAL: i32 = 0;
pub const THERMAL_PRESSURE_WARM: i32 = 1;
pub const THERMAL_PRESSURE_THROTTLING: i32 = 2;

pub const DEFAULT_TARGET_WORK_DURATION_NANOS: i64 = 16_666_667;
pub const MIN_TARGET_WORK_DURATION_NANOS: i64 = 4_000_000;
pub const MAX_TARGET_WORK_DURATION_NANOS: i64 = 100_000_000;
pub const MAX_VALID_ACTUAL_WORK_DURATION_NANOS: i64 = 2_000_000_000;

#[cfg(target_pointer_width = "64")]
const RTLD_NOW: c_int = 2;
#[cfg(target_pointer_width = "32")]
const RTLD_NOW: c_int = 0;
const RTLD_NOLOAD: c_int = 4;

#[repr(C)]
struct APerformanceHintManager {
    _private: [u8; 0],
}

#[repr(C)]
struct APerformanceHintSession {
    _private: [u8; 0],
}

type GetManagerFn = unsafe extern "C" fn() -> *mut APerformanceHintManager;
type CreateSessionFn = unsafe extern "C" fn(
    *mut APerformanceHintManager,
    *const i32,
    usize,
    i64,
) -> *mut APerformanceHintSession;
type UpdateTargetFn = unsafe extern "C" fn(*mut APerformanceHintSession, i64) -> c_int;
type ReportActualFn = unsafe extern "C" fn(*mut APerformanceHintSession, i64) -> c_int;
type CloseSessionFn = unsafe extern "C" fn(*mut APerformanceHintSession);
type SetThreadsFn =
    unsafe extern "C" fn(*mut APerformanceHintSession, *const c_int, usize) -> c_int;
type GetPreferredRateFn = unsafe extern "C" fn(*mut APerformanceHintManager) -> i64;

#[cfg(target_os = "android")]
extern "C" {
    fn __system_property_get(name: *const c_char, value: *mut c_char) -> c_int;
    fn gettid() -> c_int;
    fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    fn rs_bridge_adpf_java_report_frame_work(
        tid: i32,
        target_duration_nanos: i64,
        actual_duration_nanos: i64,
    ) -> c_int;
}

#[cfg(target_os = "android")]
fn device_api_level() -> c_int {
    let mut buf = [0u8; 92];
    let len = unsafe {
        __system_property_get(
            b"ro.build.version.sdk\0".as_ptr() as *const c_char,
            buf.as_mut_ptr() as *mut c_char,
        )
    };
    if len < 1 {
        return -1;
    }
    let slice = &buf[..(len as usize).min(buf.len() - 1)];
    std::str::from_utf8(slice)
        .ok()
        .and_then(|s| s.trim().parse::<c_int>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(-1)
}

#[cfg(not(target_os = "android"))]
fn device_api_level() -> c_int {
    0
}
#[cfg(not(target_os = "android"))]
unsafe fn gettid() -> c_int {
    1
}
#[cfg(not(target_os = "android"))]
unsafe fn dlopen(_filename: *const c_char, _flags: c_int) -> *mut c_void {
    ptr::null_mut()
}
#[cfg(not(target_os = "android"))]
unsafe fn dlsym(_handle: *mut c_void, _symbol: *const c_char) -> *mut c_void {
    ptr::null_mut()
}
#[cfg(not(target_os = "android"))]
unsafe fn rs_bridge_adpf_java_report_frame_work(
    _tid: i32,
    _target_duration_nanos: i64,
    _actual_duration_nanos: i64,
) -> c_int {
    -1
}

pub const fn clamp_target_duration_nanos(target_nanos: i64) -> i64 {
    if target_nanos <= 0 {
        DEFAULT_TARGET_WORK_DURATION_NANOS
    } else if target_nanos < MIN_TARGET_WORK_DURATION_NANOS {
        MIN_TARGET_WORK_DURATION_NANOS
    } else if target_nanos > MAX_TARGET_WORK_DURATION_NANOS {
        MAX_TARGET_WORK_DURATION_NANOS
    } else {
        target_nanos
    }
}

pub const fn is_valid_actual_duration_nanos(actual_nanos: i64) -> bool {
    actual_nanos > 0 && actual_nanos <= MAX_VALID_ACTUAL_WORK_DURATION_NANOS
}

pub const fn clamp_thermal_pressure(pressure_level: i32) -> i32 {
    if pressure_level <= THERMAL_PRESSURE_NORMAL {
        THERMAL_PRESSURE_NORMAL
    } else if pressure_level >= THERMAL_PRESSURE_THROTTLING {
        THERMAL_PRESSURE_THROTTLING
    } else {
        pressure_level
    }
}

pub fn profile_target_scale_pct(profile: Option<&str>) -> i32 {
    match profile {
        Some("power-saving") => 115,
        Some("high") => 92,
        Some("max") => 85,
        Some("ultra") => 78,
        _ => 100,
    }
}

pub fn is_disabled_value(value: Option<&str>) -> bool {
    matches!(value, Some("0") | Some("false") | Some("FALSE"))
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum AdpfBackend {
    Uninitialized,
    Unavailable,
    Ndk,
    JavaFallback,
}

struct AdpfState {
    backend: AdpfBackend,
    android_lib: *mut c_void,
    get_manager: Option<GetManagerFn>,
    create_session: Option<CreateSessionFn>,
    update_target: Option<UpdateTargetFn>,
    report_actual: Option<ReportActualFn>,
    close_session: Option<CloseSessionFn>,
    set_threads: Option<SetThreadsFn>,
    get_preferred_rate: Option<GetPreferredRateFn>,
    manager: *mut APerformanceHintManager,
    session: *mut APerformanceHintSession,
    session_tid: i32,
    target_nanos: i64,
    failed_target_nanos: i64,
    target_scale_pct: i32,
    logged_report_error: bool,
}

// Guarded exclusively by ADPF_STATE mutex.
unsafe impl Send for AdpfState {}

impl AdpfState {
    const fn new() -> Self {
        Self {
            backend: AdpfBackend::Uninitialized,
            android_lib: ptr::null_mut(),
            get_manager: None,
            create_session: None,
            update_target: None,
            report_actual: None,
            close_session: None,
            set_threads: None,
            get_preferred_rate: None,
            manager: ptr::null_mut(),
            session: ptr::null_mut(),
            session_tid: 0,
            target_nanos: 0,
            failed_target_nanos: 0,
            target_scale_pct: 100,
            logged_report_error: false,
        }
    }

    fn close_ndk_session(&mut self) {
        if !self.session.is_null() {
            if let Some(close_fn) = self.close_session {
                unsafe { close_fn(self.session) };
            }
        }
        self.session = ptr::null_mut();
        self.session_tid = 0;
        self.target_nanos = 0;
        self.logged_report_error = false;
        LOGGED_FAST_ERROR.store(false, Ordering::Relaxed);
    }

    fn ensure_initialized(&mut self) {
        if self.backend != AdpfBackend::Uninitialized {
            return;
        }

        let profile = env::var("TML_PERFORMANCE_PROFILE").ok();
        self.target_scale_pct = profile_target_scale_pct(profile.as_deref());
        TARGET_SCALE_PCT.store(self.target_scale_pct, Ordering::Relaxed);

        let adpf_env = env::var("TML_PERF_ADPF").ok();
        if is_disabled_value(adpf_env.as_deref()) {
            self.backend = AdpfBackend::Unavailable;
            UNAVAILABLE.store(true, Ordering::Release);
            log::info("ADPF: disabled via TML_PERF_ADPF=0");
            return;
        }

        let api_level = device_api_level();
        if api_level < 31 {
            self.backend = AdpfBackend::Unavailable;
            UNAVAILABLE.store(true, Ordering::Release);
            log::info(&format!(
                "ADPF: unavailable on API {api_level} (< 31); using clean no-op"
            ));
            return;
        }

        if api_level >= 33 {
            if self.android_lib.is_null() {
                let lib_name = b"libandroid.so\0".as_ptr() as *const c_char;
                self.android_lib = unsafe { dlopen(lib_name, RTLD_NOW | RTLD_NOLOAD) };
                if self.android_lib.is_null() {
                    self.android_lib = unsafe { dlopen(lib_name, RTLD_NOW) };
                }
            }
            if !self.android_lib.is_null() {
                unsafe {
                    let sym = |name: &[u8]| dlsym(self.android_lib, name.as_ptr() as *const c_char);
                    let p_mgr = sym(b"APerformanceHint_getManager\0");
                    let p_create = sym(b"APerformanceHint_createSession\0");
                    let p_update = sym(b"APerformanceHint_updateTargetWorkDuration\0");
                    let p_report = sym(b"APerformanceHint_reportActualWorkDuration\0");
                    let p_close = sym(b"APerformanceHint_closeSession\0");
                    let p_threads = sym(b"APerformanceHint_setThreads\0");
                    let p_rate = sym(b"APerformanceHint_getPreferredUpdateRateNanos\0");

                    self.get_manager = if p_mgr.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_mgr))
                    };
                    self.create_session = if p_create.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_create))
                    };
                    self.update_target = if p_update.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_update))
                    };
                    self.report_actual = if p_report.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_report))
                    };
                    self.close_session = if p_close.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_close))
                    };
                    self.set_threads = if p_threads.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_threads))
                    };
                    self.get_preferred_rate = if p_rate.is_null() {
                        None
                    } else {
                        Some(std::mem::transmute(p_rate))
                    };
                }

                if let (Some(get_mgr), Some(_), Some(_), Some(_), Some(_)) = (
                    self.get_manager,
                    self.create_session,
                    self.update_target,
                    self.report_actual,
                    self.close_session,
                ) {
                    self.manager = unsafe { get_mgr() };
                    if !self.manager.is_null() {
                        let preferred_rate = self
                            .get_preferred_rate
                            .map_or(-1, |f| unsafe { f(self.manager) });
                        self.backend = AdpfBackend::Ndk;
                        NDK_REPORT_FN.store(
                            self.report_actual.map_or(0, |f| f as usize),
                            Ordering::Relaxed,
                        );
                        log::info(&format!(
                            "ADPF: NDK APerformanceHint initialized (api={api_level}, preferredUpdateRateNs={preferred_rate}, setThreads={})",
                            if self.set_threads.is_some() { 1 } else { 0 }
                        ));
                        return;
                    }
                }
            }
        }

        // API 31-32 (or API 33+ without NDK manager): fall back to Java PerformanceHintManager.
        self.backend = AdpfBackend::JavaFallback;
        log::info(&format!(
            "ADPF: using Java PerformanceHintManager fallback (api={api_level})"
        ));
    }
}

static ADPF_STATE: Mutex<AdpfState> = Mutex::new(AdpfState::new());
// Readers hold NDK_GATE briefly while reading the NDK session tuple so close/recreate
// never frees the session underneath a lock-free frame report. Writers hold ADPF_STATE.
static NDK_GATE: AtomicIsize = AtomicIsize::new(0);
static NDK_FAST_SESSION: AtomicUsize = AtomicUsize::new(0);
static NDK_FAST_TID: AtomicI32 = AtomicI32::new(0);
static NDK_FAST_TARGET: AtomicI32 = AtomicI32::new(0);
static NDK_REPORT_FN: AtomicUsize = AtomicUsize::new(0);
static TARGET_SCALE_PCT: AtomicI32 = AtomicI32::new(100);
static LOGGED_FAST_ERROR: AtomicBool = AtomicBool::new(false);
static PAUSED: AtomicBool = AtomicBool::new(false);
static UNAVAILABLE: AtomicBool = AtomicBool::new(false);
static THERMAL_PRESSURE: AtomicI32 = AtomicI32::new(THERMAL_PRESSURE_NORMAL);
static THERMAL_HEADROOM_BITS: AtomicU32 = AtomicU32::new(f32::NAN.to_bits());

fn gate_enter_reader() -> bool {
    let mut cur = NDK_GATE.load(Ordering::Acquire);
    loop {
        if cur < 0 {
            return false;
        }
        match NDK_GATE.compare_exchange_weak(cur, cur + 1, Ordering::AcqRel, Ordering::Acquire) {
            Ok(_) => return true,
            Err(next) => cur = next,
        }
    }
}

fn gate_exit_reader() {
    NDK_GATE.fetch_sub(1, Ordering::AcqRel);
}

// Caller holds ADPF_STATE lock, so only one writer can be active.
fn gate_enter_writer() {
    while NDK_GATE
        .compare_exchange(0, -1, Ordering::AcqRel, Ordering::Acquire)
        .is_err()
    {
        std::thread::yield_now();
    }
}

fn gate_exit_writer() {
    NDK_GATE.store(0, Ordering::Release);
}

fn scaled_target_nanos(raw_target: i64, scale_pct: i32) -> i64 {
    let mut target = clamp_target_duration_nanos(raw_target);
    if scale_pct != 100 {
        target = clamp_target_duration_nanos((target.saturating_mul(scale_pct as i64)) / 100);
    }
    target
}

// Caller holds ADPF_STATE lock.
fn publish_ndk_fast_session(state: &AdpfState) {
    gate_enter_writer();
    TARGET_SCALE_PCT.store(state.target_scale_pct, Ordering::Relaxed);
    if state.backend == AdpfBackend::Ndk && !state.session.is_null() && state.target_nanos > 0 {
        NDK_FAST_TID.store(state.session_tid, Ordering::Relaxed);
        NDK_FAST_TARGET.store(
            state.target_nanos.min(i32::MAX as i64) as i32,
            Ordering::Relaxed,
        );
        NDK_FAST_SESSION.store(state.session as usize, Ordering::Release);
    } else {
        NDK_FAST_SESSION.store(0, Ordering::Release);
    }
    gate_exit_writer();
}

#[no_mangle]
pub extern "C" fn rs_perf_adpf_set_paused(paused: bool) {
    PAUSED.store(paused, Ordering::Relaxed);
}

#[no_mangle]
pub extern "C" fn rs_perf_adpf_report_frame_work(
    target_duration_nanos: i64,
    actual_duration_nanos: i64,
) {
    if PAUSED.load(Ordering::Relaxed) || UNAVAILABLE.load(Ordering::Acquire) {
        return;
    }
    if !is_valid_actual_duration_nanos(actual_duration_nanos) {
        return;
    }

    thread_local! {
        static THIS_TID: i32 = unsafe { gettid() };
    }
    let tid = THIS_TID.with(|t| *t);

    // Atomic fast path: established NDK session, same thread and scaled target.
    if NDK_FAST_SESSION.load(Ordering::Relaxed) != 0 && gate_enter_reader() {
        let session = NDK_FAST_SESSION.load(Ordering::Relaxed);
        if session != 0 && NDK_FAST_TID.load(Ordering::Relaxed) == tid {
            let target = scaled_target_nanos(
                target_duration_nanos,
                TARGET_SCALE_PCT.load(Ordering::Relaxed),
            );
            if target == NDK_FAST_TARGET.load(Ordering::Relaxed) as i64 {
                let report_addr = NDK_REPORT_FN.load(Ordering::Relaxed);
                if report_addr != 0 {
                    let report_fn: ReportActualFn = unsafe { std::mem::transmute(report_addr) };
                    let rc = unsafe {
                        report_fn(
                            session as *mut APerformanceHintSession,
                            actual_duration_nanos,
                        )
                    };
                    gate_exit_reader();
                    if rc != 0 && !LOGGED_FAST_ERROR.swap(true, Ordering::Relaxed) {
                        log::warn(&format!("ADPF: reportActualWorkDuration failed (rc={rc})"));
                    }
                    return;
                }
            }
        }
        gate_exit_reader();
    }

    let clamped_target: i64;
    let mut use_java_fallback = false;
    {
        let mut state = match ADPF_STATE.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        state.ensure_initialized();

        if state.backend == AdpfBackend::Unavailable {
            publish_ndk_fast_session(&state);
            return;
        }

        clamped_target = scaled_target_nanos(target_duration_nanos, state.target_scale_pct);

        if state.backend == AdpfBackend::JavaFallback {
            use_java_fallback = true;
        } else if state.backend == AdpfBackend::Ndk {
            let create_fn = match state.create_session {
                Some(f) => f,
                None => return,
            };
            let update_fn = match state.update_target {
                Some(f) => f,
                None => return,
            };
            let report_fn = match state.report_actual {
                Some(f) => f,
                None => return,
            };

            if state.session.is_null() {
                state.session = unsafe { create_fn(state.manager, &tid, 1, clamped_target) };
                if state.session.is_null() {
                    log::warn(&format!(
                        "ADPF: APerformanceHint_createSession returned null (tid={tid}, targetNs={clamped_target}); disabling"
                    ));
                    state.backend = AdpfBackend::Unavailable;
                    UNAVAILABLE.store(true, Ordering::Release);
                    return;
                }
                state.session_tid = tid;
                state.target_nanos = clamped_target;
                log::info(&format!(
                    "ADPF: NDK hint session created (tid={tid}, targetNs={clamped_target})"
                ));
            } else if state.session_tid != tid {
                let mut updated = false;
                if let Some(set_threads) = state.set_threads {
                    if unsafe { set_threads(state.session, &tid, 1) } == 0 {
                        state.session_tid = tid;
                        updated = true;
                        log::info(&format!(
                            "ADPF: updated NDK hint session thread (tid={tid})"
                        ));
                    }
                }
                if !updated {
                    state.close_ndk_session();
                    state.session = unsafe { create_fn(state.manager, &tid, 1, clamped_target) };
                    if state.session.is_null() {
                        log::warn(&format!(
                            "ADPF: failed to recreate session for tid={tid}; disabling"
                        ));
                        state.backend = AdpfBackend::Unavailable;
                        UNAVAILABLE.store(true, Ordering::Release);
                        return;
                    }
                    state.session_tid = tid;
                    state.target_nanos = clamped_target;
                    log::info(&format!(
                        "ADPF: recreated NDK hint session (tid={tid}, targetNs={clamped_target})"
                    ));
                }
            }

            if state.target_nanos != clamped_target && state.failed_target_nanos != clamped_target {
                let rc = unsafe { update_fn(state.session, clamped_target) };
                if rc == 0 {
                    log::info(&format!(
                        "ADPF: target duration updated ({} -> {} ns)",
                        state.target_nanos, clamped_target
                    ));
                    state.target_nanos = clamped_target;
                    state.failed_target_nanos = 0;
                } else {
                    state.failed_target_nanos = clamped_target;
                }
            }

            publish_ndk_fast_session(&state);
            let rc = unsafe { report_fn(state.session, actual_duration_nanos) };
            if rc != 0 && !state.logged_report_error {
                state.logged_report_error = true;
                log::warn(&format!("ADPF: reportActualWorkDuration failed (rc={rc})"));
            }
            return;
        }
    }

    if use_java_fallback {
        let rc = unsafe {
            rs_bridge_adpf_java_report_frame_work(tid, clamped_target, actual_duration_nanos)
        };
        if rc < 0 {
            let mut state = match ADPF_STATE.lock() {
                Ok(g) => g,
                Err(e) => e.into_inner(),
            };
            if state.backend == AdpfBackend::JavaFallback {
                state.backend = AdpfBackend::Unavailable;
                UNAVAILABLE.store(true, Ordering::Release);
                log::info(
                    "ADPF: Java PerformanceHintManager unsupported on this device; disabling",
                );
            }
        }
    }
}

#[no_mangle]
pub extern "C" fn rs_perf_adpf_update_thermal_state(pressure_level: i32, headroom: f32) {
    THERMAL_PRESSURE.store(clamp_thermal_pressure(pressure_level), Ordering::Relaxed);
    let sanitized = if headroom.is_finite() && headroom >= 0.0 {
        headroom
    } else {
        f32::NAN
    };
    THERMAL_HEADROOM_BITS.store(sanitized.to_bits(), Ordering::Relaxed);
}

#[no_mangle]
pub extern "C" fn rs_perf_adpf_get_thermal_pressure() -> i32 {
    THERMAL_PRESSURE.load(Ordering::Relaxed)
}

#[no_mangle]
pub extern "C" fn rs_perf_adpf_get_thermal_headroom() -> f32 {
    f32::from_bits(THERMAL_HEADROOM_BITS.load(Ordering::Relaxed))
}

#[no_mangle]
pub extern "C" fn rs_perf_adpf_shutdown() {
    PAUSED.store(false, Ordering::Relaxed);
    THERMAL_PRESSURE.store(THERMAL_PRESSURE_NORMAL, Ordering::Relaxed);
    THERMAL_HEADROOM_BITS.store(f32::NAN.to_bits(), Ordering::Relaxed);

    let mut state = match ADPF_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    gate_enter_writer();
    NDK_FAST_SESSION.store(0, Ordering::Release);
    state.close_ndk_session();
    gate_exit_writer();
    UNAVAILABLE.store(false, Ordering::Release);
    state.backend = AdpfBackend::Uninitialized;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clamps_target_and_thermal_values() {
        assert_eq!(
            clamp_target_duration_nanos(0),
            DEFAULT_TARGET_WORK_DURATION_NANOS
        );
        assert_eq!(
            clamp_target_duration_nanos(-10),
            DEFAULT_TARGET_WORK_DURATION_NANOS
        );
        assert_eq!(
            clamp_target_duration_nanos(1_000_000),
            MIN_TARGET_WORK_DURATION_NANOS
        );
        assert_eq!(
            clamp_target_duration_nanos(500_000_000),
            MAX_TARGET_WORK_DURATION_NANOS
        );
        assert_eq!(clamp_target_duration_nanos(8_333_333), 8_333_333);

        assert!(!is_valid_actual_duration_nanos(0));
        assert!(!is_valid_actual_duration_nanos(-1));
        assert!(is_valid_actual_duration_nanos(1));
        assert!(is_valid_actual_duration_nanos(
            MAX_VALID_ACTUAL_WORK_DURATION_NANOS
        ));
        assert!(!is_valid_actual_duration_nanos(
            MAX_VALID_ACTUAL_WORK_DURATION_NANOS + 1
        ));

        assert_eq!(clamp_thermal_pressure(-5), THERMAL_PRESSURE_NORMAL);
        assert_eq!(clamp_thermal_pressure(1), THERMAL_PRESSURE_WARM);
        assert_eq!(clamp_thermal_pressure(99), THERMAL_PRESSURE_THROTTLING);
    }

    #[test]
    fn thermal_state_sanitizes_negative_and_non_finite_headroom() {
        rs_perf_adpf_update_thermal_state(2, 0.75);
        assert_eq!(rs_perf_adpf_get_thermal_pressure(), 2);
        assert_eq!(rs_perf_adpf_get_thermal_headroom(), 0.75);

        rs_perf_adpf_update_thermal_state(0, -0.5);
        assert_eq!(rs_perf_adpf_get_thermal_pressure(), 0);
        assert!(rs_perf_adpf_get_thermal_headroom().is_nan());

        rs_perf_adpf_update_thermal_state(1, f32::INFINITY);
        assert!(rs_perf_adpf_get_thermal_headroom().is_nan());
    }

    #[test]
    fn profile_scaling_matches_cpp() {
        assert_eq!(profile_target_scale_pct(Some("power-saving")), 115);
        assert_eq!(profile_target_scale_pct(Some("high")), 92);
        assert_eq!(profile_target_scale_pct(Some("max")), 85);
        assert_eq!(profile_target_scale_pct(Some("ultra")), 78);
        assert_eq!(profile_target_scale_pct(Some("balanced")), 100);
        assert_eq!(profile_target_scale_pct(None), 100);
    }

    struct TestReaderGuard;
    impl Drop for TestReaderGuard {
        fn drop(&mut self) {
            gate_exit_reader();
        }
    }

    #[test]
    fn ndk_reader_gate_never_observes_torn_session_updates() {
        use std::sync::Arc;
        let shared_value = Arc::new(AtomicUsize::new(0));
        let shared_target = Arc::new(AtomicUsize::new(0));
        let stop = Arc::new(AtomicBool::new(false));
        let mut handles = Vec::new();
        for _ in 0..4 {
            let v = shared_value.clone();
            let t = shared_target.clone();
            let stop_flag = stop.clone();
            handles.push(std::thread::spawn(move || {
                while !stop_flag.load(Ordering::Relaxed) {
                    if gate_enter_reader() {
                        let _guard = TestReaderGuard;
                        let value = v.load(Ordering::Relaxed);
                        let target = t.load(Ordering::Relaxed);
                        assert_eq!(value, target, "torn session tuple");
                    }
                }
            }));
        }
        for i in 1..=1000 {
            gate_enter_writer();
            shared_value.store(i, Ordering::Relaxed);
            shared_target.store(i, Ordering::Relaxed);
            gate_exit_writer();
        }
        stop.store(true, Ordering::Relaxed);
        for h in handles {
            h.join().unwrap();
        }
        assert_eq!(NDK_GATE.load(Ordering::Relaxed), 0);
    }
}
