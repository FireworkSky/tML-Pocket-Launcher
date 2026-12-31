pub mod adpcm;
pub mod control_art;
pub mod converter;
pub mod lzx;
pub mod lzx_decode;
pub mod preview;
pub mod reader;
pub mod texture_pack;
pub mod unity;
pub mod xnb;
pub mod zip;

use std::ffi::{c_void, CStr, CString};
use std::os::raw::{c_char, c_int, c_uint, c_ulong};
use std::path::Path;
use std::ptr;
use std::slice;
use std::time::{Duration, Instant};

pub type ConvResult<T> = Result<T, String>;

#[inline]
pub fn require(cond: bool, msg: &str) -> ConvResult<()> {
    if cond {
        Ok(())
    } else {
        Err(msg.to_string())
    }
}

pub const LZ4_MAX_INPUT_SIZE: usize = 0x7e00_0000;

pub type TmlPcmSinkFn = unsafe extern "C" fn(
    pcm: *const u8,
    size: usize,
    channels: c_int,
    rate: c_int,
    userdata: *mut c_void,
) -> c_int;

#[cfg(target_os = "android")]
extern "C" {
    pub fn LZ4_compressBound(input_size: c_int) -> c_int;
    pub fn LZ4_compress_default(
        src: *const c_char,
        dst: *mut c_char,
        src_size: c_int,
        dst_capacity: c_int,
    ) -> c_int;
    pub fn LZ4_decompress_safe(
        src: *const c_char,
        dst: *mut c_char,
        compressed_size: c_int,
        dst_capacity: c_int,
    ) -> c_int;
    pub fn crc32(crc: c_ulong, buf: *const u8, len: c_uint) -> c_ulong;
    pub fn tml_decode_fsb5_stream(
        input: *const c_char,
        sink: TmlPcmSinkFn,
        userdata: *mut c_void,
        channels: *mut c_int,
        rate: *mut c_int,
    ) -> c_int;
    fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
mod stubs {
    use super::*;
    pub unsafe fn LZ4_compressBound(input_size: c_int) -> c_int {
        input_size + (input_size / 255) + 16
    }
    pub unsafe fn LZ4_compress_default(
        src: *const c_char,
        dst: *mut c_char,
        src_size: c_int,
        dst_capacity: c_int,
    ) -> c_int {
        // Minimal valid literal-only LZ4 block so host unit tests can exercise LZX/TexturePack.
        if src_size < 0 {
            return 0;
        }
        let n = src_size as usize;
        let mut out = Vec::with_capacity(n + 16);
        if n < 15 {
            out.push((n as u8) << 4);
        } else {
            out.push(15u8 << 4);
            let mut rem = n - 15;
            while rem >= 255 {
                out.push(255);
                rem -= 255;
            }
            out.push(rem as u8);
        }
        let src_slice = std::slice::from_raw_parts(src as *const u8, n);
        out.extend_from_slice(src_slice);
        if out.len() > dst_capacity as usize {
            return 0;
        }
        ptr::copy_nonoverlapping(out.as_ptr(), dst as *mut u8, out.len());
        out.len() as c_int
    }
    pub unsafe fn LZ4_decompress_safe(
        _src: *const c_char,
        _dst: *mut c_char,
        _compressed_size: c_int,
        _dst_capacity: c_int,
    ) -> c_int {
        -1
    }
    pub unsafe fn crc32(crc: c_ulong, buf: *const u8, len: c_uint) -> c_ulong {
        let mut c = !(crc as u32);
        let data = if buf.is_null() || len == 0 {
            &[]
        } else {
            std::slice::from_raw_parts(buf, len as usize)
        };
        for &b in data {
            c ^= b as u32;
            for _ in 0..8 {
                let mask = (c & 1).wrapping_neg();
                c = (c >> 1) ^ (0xedb8_8320 & mask);
            }
        }
        (!c) as c_ulong
    }
    pub unsafe fn tml_decode_fsb5_stream(
        _input: *const c_char,
        _sink: TmlPcmSinkFn,
        _userdata: *mut c_void,
        _channels: *mut c_int,
        _rate: *mut c_int,
    ) -> c_int {
        -1
    }
}
#[cfg(not(target_os = "android"))]
pub use stubs::*;

pub fn crc32_update(crc: u32, data: &[u8]) -> u32 {
    if data.is_empty() {
        return crc;
    }
    unsafe { crc32(crc as c_ulong, data.as_ptr(), data.len() as c_uint) as u32 }
}

pub fn crc32_bytes(data: &[u8]) -> u32 {
    crc32_update(0, data)
}

pub fn purge_native_heap() {
    #[cfg(target_os = "android")]
    unsafe {
        const M_PURGE: c_int = -101;
        #[cfg(target_pointer_width = "64")]
        const RTLD_NOW: c_int = 2;
        #[cfg(target_pointer_width = "32")]
        const RTLD_NOW: c_int = 0;
        const RTLD_NOLOAD: c_int = 4;

        let handle = dlopen(
            b"libc.so\0".as_ptr() as *const c_char,
            RTLD_NOW | RTLD_NOLOAD,
        );
        if !handle.is_null() {
            let sym = dlsym(handle, b"mallopt\0".as_ptr() as *const c_char);
            if !sym.is_null() {
                let func: unsafe extern "C" fn(c_int, c_int) -> c_int = std::mem::transmute(sym);
                let _ = func(M_PURGE, 0);
            }
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ConversionMode {
    Legacy = 0,
    Install = 1,
    TexturePack = 2,
}

impl ConversionMode {
    pub fn from_raw(value: c_int) -> ConvResult<Self> {
        match value {
            0 => Ok(Self::Legacy),
            1 => Ok(Self::Install),
            2 => Ok(Self::TexturePack),
            _ => Err("Unknown Terraria conversion mode".to_string()),
        }
    }
}

/// Progress callback invoked from Rust into JNI.
/// Return: 1 = continue, 0 = cancelled, <0 = JNI exception already pending.
pub type RsProgressFn = unsafe extern "C" fn(
    stage: *const c_char,
    current: c_int,
    total: c_int,
    userdata: *mut c_void,
) -> c_int;

pub struct ProgressReporter<'a> {
    cb: &'a mut dyn FnMut(&str, i32, i32) -> ConvResult<()>,
    last_stage: String,
    last_emit: Instant,
}

impl<'a> ProgressReporter<'a> {
    pub fn new(cb: &'a mut dyn FnMut(&str, i32, i32) -> ConvResult<()>) -> Self {
        Self {
            cb,
            last_stage: String::new(),
            last_emit: Instant::now(),
        }
    }

    pub fn report(&mut self, stage: &str, current: usize, total: usize) -> ConvResult<()> {
        let stage_changed = self.last_stage != stage;
        let first = current == 0 && total > 0;
        let last = total > 0 && current >= total.saturating_sub(1);
        if !stage_changed && !first && !last && self.last_emit.elapsed() < Duration::from_millis(33)
        {
            return Ok(());
        }
        self.last_stage.clear();
        self.last_stage.push_str(stage);
        self.last_emit = Instant::now();
        (self.cb)(stage, current as i32, total as i32)
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_terraria_convert(
    workspace: *const c_char,
    output: *const c_char,
    mode: c_int,
    progress_cb: Option<RsProgressFn>,
    userdata: *mut c_void,
    out_report: *mut *mut c_char,
    out_error: *mut *mut c_char,
) -> c_int {
    if !out_report.is_null() {
        *out_report = ptr::null_mut();
    }
    if !out_error.is_null() {
        *out_error = ptr::null_mut();
    }

    let result = (|| -> ConvResult<String> {
        require(
            !workspace.is_null() && !output.is_null(),
            "Unable to read converter path",
        )?;
        let ws = CStr::from_ptr(workspace)
            .to_str()
            .map_err(|_| "Unable to read converter path".to_string())?;
        let out = CStr::from_ptr(output)
            .to_str()
            .map_err(|_| "Unable to read converter path".to_string())?;
        let conv_mode = ConversionMode::from_raw(mode)?;

        let mut cb_wrapper = |stage: &str, current: i32, total: i32| -> ConvResult<()> {
            if let Some(cb) = progress_cb {
                let c_stage = CString::new(stage)
                    .map_err(|_| "Unable to report conversion progress".to_string())?;
                let rc = cb(c_stage.as_ptr(), current, total, userdata);
                if rc < 0 {
                    return Err("Conversion progress callback failed".to_string());
                }
                if rc == 0 {
                    return Err("Mobile Terraria conversion cancelled".to_string());
                }
            }
            Ok(())
        };
        let mut progress = ProgressReporter::new(&mut cb_wrapper);
        converter::convert(Path::new(ws), Path::new(out), &mut progress, conv_mode)
    })();

    match result {
        Ok(report) => {
            if !out_report.is_null() {
                if let Ok(cstr) = CString::new(report) {
                    *out_report = cstr.into_raw();
                }
            }
            0
        }
        Err(err) => {
            if !out_error.is_null() {
                let sanitized = err.replace('\0', " ");
                if let Ok(cstr) = CString::new(sanitized) {
                    *out_error = cstr.into_raw();
                }
            }
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_terraria_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}

unsafe fn cstr_path<'a>(ptr: *const c_char) -> Result<&'a str, String> {
    if ptr.is_null() {
        return Err("Unable to read converter path".to_string());
    }
    CStr::from_ptr(ptr)
        .to_str()
        .map_err(|_| "Unable to read converter path".to_string())
}

unsafe fn store_sprite<T>(
    result: ConvResult<Option<T>>,
    out_width: *mut c_int,
    out_height: *mut c_int,
    out_pixels: *mut *mut u32,
    unpack: impl FnOnce(T) -> (i32, i32, Vec<u32>),
) -> c_int {
    if !out_pixels.is_null() {
        *out_pixels = ptr::null_mut();
    }
    let Ok(Some(image)) = result else {
        return 0;
    };
    let (width, height, pixels) = unpack(image);
    if !out_width.is_null() {
        *out_width = width;
    }
    if !out_height.is_null() {
        *out_height = height;
    }
    if !out_pixels.is_null() {
        let boxed = pixels.into_boxed_slice();
        *out_pixels = Box::into_raw(boxed) as *mut u32;
    }
    1
}

#[no_mangle]
pub unsafe extern "C" fn rs_converter_load_sprite(
    content: *const c_char,
    cache: *const c_char,
    name: *const c_char,
    max_width: c_int,
    max_rows: c_int,
    strip_world_frame: c_int,
    out_width: *mut c_int,
    out_height: *mut c_int,
    out_pixels: *mut *mut u32,
) -> c_int {
    let result = (|| -> ConvResult<Option<preview::PreviewImage>> {
        let name = cstr_path(name)?;
        let content_path = if content.is_null() {
            None
        } else {
            Some(Path::new(cstr_path(content)?))
        };
        let cache_path = if cache.is_null() {
            None
        } else {
            Some(Path::new(cstr_path(cache)?))
        };
        preview::load_sprite(
            content_path,
            cache_path,
            name,
            max_width,
            max_rows,
            strip_world_frame != 0,
        )
    })();
    store_sprite(result, out_width, out_height, out_pixels, |image| {
        (image.width, image.height, image.pixels)
    })
}

#[no_mangle]
pub unsafe extern "C" fn rs_converter_decode_raw_image(
    path: *const c_char,
    max_width: c_int,
    max_height: c_int,
    max_pixels: c_int,
    max_file_bytes: c_int,
    strip_world_frame: c_int,
    out_width: *mut c_int,
    out_height: *mut c_int,
    out_pixels: *mut *mut u32,
) -> c_int {
    let result = (|| -> ConvResult<Option<preview::PreviewImage>> {
        if max_file_bytes <= 0 {
            return Ok(None);
        }
        let path = Path::new(cstr_path(path)?);
        preview::decode_raw_image_file(
            path,
            max_width,
            max_height,
            max_pixels,
            max_file_bytes as usize,
            strip_world_frame != 0,
        )
        .map(Some)
    })();
    store_sprite(result, out_width, out_height, out_pixels, |image| {
        (image.width, image.height, image.pixels)
    })
}

#[no_mangle]
pub unsafe extern "C" fn rs_converter_free_u32(ptr: *mut u32, len: usize) {
    if !ptr.is_null() && len > 0 {
        drop(Box::from_raw(ptr::slice_from_raw_parts_mut(ptr, len)));
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_converter_write_xnb_rgba(
    path: *const c_char,
    width: c_int,
    height: c_int,
    argb: *const u32,
    argb_len: c_int,
    out_error: *mut *mut c_char,
) -> c_int {
    if !out_error.is_null() {
        *out_error = ptr::null_mut();
    }
    let result = (|| -> ConvResult<()> {
        if argb.is_null() || argb_len <= 0 {
            return Err("Invalid ARGB pixel buffer".to_string());
        }
        let path = Path::new(cstr_path(path)?);
        let pixels = slice::from_raw_parts(argb, argb_len as usize);
        let mut rgba = Vec::with_capacity(pixels.len() * 4);
        for &pixel in pixels {
            rgba.push(((pixel >> 16) & 0xff) as u8);
            rgba.push(((pixel >> 8) & 0xff) as u8);
            rgba.push((pixel & 0xff) as u8);
            rgba.push(((pixel >> 24) & 0xff) as u8);
        }
        xnb::write_xnb_rgba(path, width, height, &rgba, false)
    })();
    match result {
        Ok(()) => 0,
        Err(error) => {
            if !out_error.is_null() {
                if let Ok(cstr) = CString::new(error.replace('\0', " ")) {
                    *out_error = cstr.into_raw();
                }
            }
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_converter_extract_zip_entry(
    archive: *const c_char,
    entry: *const c_char,
    destination: *const c_char,
    max_bytes: u64,
    current: c_int,
    total: c_int,
    progress_cb: Option<RsProgressFn>,
    userdata: *mut c_void,
    out_error: *mut *mut c_char,
) -> c_int {
    if !out_error.is_null() {
        *out_error = ptr::null_mut();
    }
    let result = (|| -> ConvResult<zip::ExtractStatus> {
        let archive = Path::new(cstr_path(archive)?);
        let entry = cstr_path(entry)?;
        let destination = Path::new(cstr_path(destination)?);
        let stage = CString::new("extract")
            .map_err(|_| "Unable to report conversion progress".to_string())?;
        let mut last_emit: Option<Instant> = None;
        let mut progress = || -> ConvResult<bool> {
            if let Some(cb) = progress_cb {
                let should_emit =
                    last_emit.map_or(true, |last| last.elapsed() >= Duration::from_millis(33));
                if should_emit {
                    last_emit = Some(Instant::now());
                    let rc = cb(stage.as_ptr(), current, total, userdata);
                    if rc < 0 {
                        return Err("Conversion progress callback failed".to_string());
                    }
                    if rc == 0 {
                        return Ok(false);
                    }
                }
            }
            Ok(true)
        };
        zip::extract_zip_entry(archive, entry, destination, max_bytes, &mut progress)
    })();
    match result {
        Ok(zip::ExtractStatus::Missing) => 0,
        Ok(zip::ExtractStatus::Extracted) => 1,
        Ok(zip::ExtractStatus::Cancelled) => 2,
        Err(error) => {
            if !out_error.is_null() {
                if let Ok(cstr) = CString::new(error.replace('\0', " ")) {
                    *out_error = cstr.into_raw();
                }
            }
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_converter_verify_texture_index(
    workspace: *const c_char,
    index: *const c_char,
    pack: *const c_char,
    out_error: *mut *mut c_char,
) -> c_int {
    if !out_error.is_null() {
        *out_error = ptr::null_mut();
    }
    let result = (|| -> ConvResult<()> {
        texture_pack::verify_texture_index(
            Path::new(cstr_path(workspace)?),
            Path::new(cstr_path(index)?),
            Path::new(cstr_path(pack)?),
        )
    })();
    match result {
        Ok(()) => 0,
        Err(error) => {
            if !out_error.is_null() {
                if let Ok(cstr) = CString::new(error.replace('\0', " ")) {
                    *out_error = cstr.into_raw();
                }
            }
            -1
        }
    }
}
