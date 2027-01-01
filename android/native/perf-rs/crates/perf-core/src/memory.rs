//! Process RSS/PSS sampling in Rust without per-line JVM string allocations or JNI calls.
//!
//! Reads `/proc/self/status` into a fixed stack buffer (VmRSS) instead of scanning smaps,
//! avoiding mmap_lock stalls on heavily modded heaps. A background sampler refreshes the
//! cached value every 3 s while a consumer is actively polling, and sleeps when idle.

use std::fs::File;
use std::io::Read;
use std::sync::atomic::{AtomicI32, AtomicU64, Ordering};
use std::sync::{Once, OnceLock};
use std::time::{Duration, Instant};

const STATUS_BUFFER_BYTES: usize = 16 * 1024;
const SMARA_BUFFER_BYTES: usize = 4 * 1024;
const ACTIVE_SAMPLE_INTERVAL_MS: u64 = 3_000;
const IDLE_SAMPLE_INTERVAL_MS: u64 = 2_000;
const IDLE_AFTER_MS: u64 = 15_000;

static CACHE_START: OnceLock<Instant> = OnceLock::new();
static LAST_QUERY_MS: AtomicU64 = AtomicU64::new(0);
static CACHED_RSS_KIB: AtomicI32 = AtomicI32::new(0);
static SAMPLER_START: Once = Once::new();

pub fn parse_named_kib(bytes: &[u8], key: &[u8]) -> Option<u64> {
    for raw_line in bytes.split(|&b| b == b'\n') {
        let line = raw_line.strip_suffix(b"\r").unwrap_or(raw_line);
        if !line.starts_with(key) {
            continue;
        }
        let mut pos = key.len();
        while pos < line.len() && matches!(line[pos], b' ' | b'\t') {
            pos += 1;
        }
        let digits_start = pos;
        let mut value = 0u64;
        while pos < line.len() && line[pos].is_ascii_digit() {
            value = value
                .saturating_mul(10)
                .saturating_add(u64::from(line[pos] - b'0'));
            pos += 1;
        }
        if pos > digits_start {
            return Some(value);
        }
    }
    None
}

fn read_into(path: &str, buffer: &mut [u8]) -> usize {
    let Ok(mut file) = File::open(path) else {
        return 0;
    };
    let mut total = 0usize;
    while total < buffer.len() {
        match file.read(&mut buffer[total..]) {
            Ok(0) => break,
            Ok(count) => total += count,
            Err(err) if err.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => return total,
        }
    }
    total
}

/// Reads current RSS in KiB from `/proc/self/status`, falling back to `/proc/self/smaps_rollup` Pss.
pub fn read_process_rss_kib() -> u32 {
    let mut status_buf = [0u8; STATUS_BUFFER_BYTES];
    let n = read_into("/proc/self/status", &mut status_buf);
    if let Some(kib) = parse_named_kib(&status_buf[..n], b"VmRSS:") {
        if kib > 0 {
            return kib.min(u32::MAX as u64) as u32;
        }
    }

    let mut smaps_buf = [0u8; SMARA_BUFFER_BYTES];
    let m = read_into("/proc/self/smaps_rollup", &mut smaps_buf);
    parse_named_kib(&smaps_buf[..m], b"Pss:")
        .unwrap_or(0)
        .min(u32::MAX as u64) as u32
}

fn elapsed_ms() -> u64 {
    CACHE_START.get_or_init(Instant::now).elapsed().as_millis() as u64
}

fn sampler_loop() {
    loop {
        let now = elapsed_ms();
        let last_query = LAST_QUERY_MS.load(Ordering::Relaxed);
        let active = last_query == 0 || now.saturating_sub(last_query) < IDLE_AFTER_MS;
        if active {
            let rss = read_process_rss_kib();
            if rss > 0 && rss <= i32::MAX as u32 {
                CACHED_RSS_KIB.store(rss as i32, Ordering::Release);
            }
            std::thread::sleep(Duration::from_millis(ACTIVE_SAMPLE_INTERVAL_MS));
        } else {
            std::thread::sleep(Duration::from_millis(IDLE_SAMPLE_INTERVAL_MS));
        }
    }
}

/// Last asynchronously sampled RSS/PSS in KiB. Non-blocking; updates caller activity timestamp.
#[no_mangle]
pub extern "C" fn rs_perf_memory_recent_rss_kib() -> i32 {
    let now = elapsed_ms();
    LAST_QUERY_MS.store(now, Ordering::Relaxed);
    SAMPLER_START.call_once(|| {
        CACHE_START.get_or_init(Instant::now);
        let _ = std::thread::Builder::new()
            .name("tml-rss-sampler".to_string())
            .spawn(sampler_loop);
    });
    CACHED_RSS_KIB.load(Ordering::Acquire).max(0)
}

/// Synchronous RSS sample in KiB (used by native tests and diagnostics).
#[no_mangle]
pub extern "C" fn rs_perf_memory_read_rss_now_kib() -> i32 {
    let rss = read_process_rss_kib();
    rss.min(i32::MAX as u32) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_vm_rss_and_pss_lines_without_confusing_other_keys() {
        let status = b"Name:\tfoo\nVmPeak:\t1000 kB\nVmRSS:\t  123456 kB\nVmSize:\t999999 kB\n";
        assert_eq!(parse_named_kib(status, b"VmRSS:"), Some(123456));
        assert_eq!(parse_named_kib(status, b"VmSize:"), Some(999999));
        assert_eq!(parse_named_kib(status, b"Pss:"), None);
        assert_eq!(parse_named_kib(b"VmRSS: abc\n", b"VmRSS:"), None);
        assert_eq!(
            parse_named_kib(b"VmRSS:\t  789 kB\r\n", b"VmRSS:"),
            Some(789)
        );
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    #[test]
    fn reads_live_process_rss_from_proc_status() {
        let rss = read_process_rss_kib();
        assert!(rss > 0, "expected non-zero process RSS on Linux, got {rss}");
        assert!(rs_perf_memory_read_rss_now_kib() > 0);
        assert!(rs_perf_memory_recent_rss_kib() >= 0);
    }
}
