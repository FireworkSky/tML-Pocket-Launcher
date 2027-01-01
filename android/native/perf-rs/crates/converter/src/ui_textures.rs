//! Software rasterizer for PE replacement UI textures (replaces Android Canvas draws on conversion).

use std::cell::RefCell;
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::rc::Rc;

use crate::preview::{decode_raw_image_file, MAX_RAW_IMAGE_BYTES};
use crate::xnb::write_xnb_rgba;
use crate::{require, ConvResult};

const WORKSHOP_PROGRESS_PATH: &str = "Images/UI/Workshop/InProgress.xnb";

const fn rgb(r: u32, g: u32, b: u32) -> u32 {
    0xff00_0000 | (r << 16) | (g << 8) | b
}

const fn argb(a: u32, r: u32, g: u32, b: u32) -> u32 {
    (a << 24) | (r << 16) | (g << 8) | b
}

const INK: u32 = rgb(18, 29, 48);
const SLATE: u32 = rgb(45, 67, 94);
const EDGE: u32 = rgb(121, 158, 184);
const MINT: u32 = rgb(111, 215, 189);
const GOLD: u32 = rgb(255, 200, 101);
const WHITE: u32 = rgb(231, 241, 244);

pub struct Sprite {
    pub width: i32,
    pub height: i32,
    /// Straight (unpremultiplied) RGBA bytes.
    pub rgba: Vec<u8>,
}

pub trait SpriteProvider {
    fn get(&self, name: &str) -> ConvResult<Rc<Sprite>>;
}

pub struct FileSprites {
    dir: PathBuf,
    cache: RefCell<HashMap<String, Rc<Sprite>>>,
}

impl FileSprites {
    pub fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            cache: RefCell::new(HashMap::new()),
        }
    }
}

impl SpriteProvider for FileSprites {
    fn get(&self, name: &str) -> ConvResult<Rc<Sprite>> {
        if let Some(existing) = self.cache.borrow().get(name) {
            return Ok(existing.clone());
        }
        let file = self.dir.join(format!("{name}.rawimg"));
        let decoded =
            decode_raw_image_file(&file, 1024, 1024, 1_048_576, MAX_RAW_IMAGE_BYTES, false)
                .map_err(|_| format!("Invalid mobile sprite: {}", file.display()))?;
        let mut rgba = Vec::with_capacity(decoded.pixels.len() * 4);
        for &px in &decoded.pixels {
            rgba.push(((px >> 16) & 0xff) as u8);
            rgba.push(((px >> 8) & 0xff) as u8);
            rgba.push((px & 0xff) as u8);
            rgba.push(((px >> 24) & 0xff) as u8);
        }
        let sprite = Rc::new(Sprite {
            width: decoded.width,
            height: decoded.height,
            rgba,
        });
        self.cache
            .borrow_mut()
            .insert(name.to_string(), sprite.clone());
        Ok(sprite)
    }
}

struct Canvas {
    width: i32,
    height: i32,
    /// Premultiplied RGBA pixels, matching Android Bitmap internal storage.
    premul: Vec<u8>,
    paint_alpha: u32,
    /// Affine (tx, ty, sx, sy) mapping local coordinates to canvas coordinates.
    transform: (f32, f32, f32, f32),
}

impl Canvas {
    fn new(width: i32, height: i32) -> Self {
        Self {
            width,
            height,
            premul: vec![0u8; (width * height * 4) as usize],
            paint_alpha: 255,
            transform: (0.0, 0.0, 1.0, 1.0),
        }
    }

    fn map_point(&self, x: f32, y: f32) -> (f32, f32) {
        let (tx, ty, sx, sy) = self.transform;
        (tx + x * sx, ty + y * sy)
    }

    fn blend_premul(&mut self, px: i32, py: i32, sr: u32, sg: u32, sb: u32, sa_raw: u32) {
        if px < 0 || py < 0 || px >= self.width || py >= self.height {
            return;
        }
        let sa = (sa_raw.min(255) * self.paint_alpha / 255) as u32;
        if sa == 0 {
            return;
        }
        let pr = sr.min(255) * sa / 255;
        let pg = sg.min(255) * sa / 255;
        let pb = sb.min(255) * sa / 255;
        let off = ((py * self.width + px) * 4) as usize;
        let da = self.premul[off + 3] as u32;
        let dr = self.premul[off] as u32;
        let dg = self.premul[off + 1] as u32;
        let db = self.premul[off + 2] as u32;
        let inv = 255 - sa;
        let out_a = sa + da * inv / 255;
        let out_r = (pr + dr * inv / 255).min(out_a);
        let out_g = (pg + dg * inv / 255).min(out_a);
        let out_b = (pb + db * inv / 255).min(out_a);
        self.premul[off] = out_r as u8;
        self.premul[off + 1] = out_g as u8;
        self.premul[off + 2] = out_b as u8;
        self.premul[off + 3] = out_a.min(255) as u8;
    }

    fn blend_argb(&mut self, px: i32, py: i32, color: u32) {
        self.blend_premul(
            px,
            py,
            (color >> 16) & 0xff,
            (color >> 8) & 0xff,
            color & 0xff,
            (color >> 24) & 0xff,
        );
    }

    fn in_round_rect(&self, px: f32, py: f32, x: f32, y: f32, w: f32, h: f32, r: f32) -> bool {
        if px < x || py < y || px >= x + w || py >= y + h {
            return false;
        }
        let rx = r.abs().min(w.abs() * 0.5).min(h.abs() * 0.5).max(0.0);
        if rx <= 1e-6 {
            return true;
        }
        let cx = px.clamp(x + rx, x + w - rx);
        let cy = py.clamp(y + rx, y + h - rx);
        let dx = px - cx;
        let dy = py - cy;
        dx * dx + dy * dy <= rx * rx + 1e-4
    }

    fn local_round_contains(
        &self,
        px: f32,
        py: f32,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        r: f32,
    ) -> bool {
        // Inverse-map to local coordinates so non-uniform transforms scale corners cleanly.
        let (tx, ty, sx, sy) = self.transform;
        if sx.abs() < 1e-8 || sy.abs() < 1e-8 {
            return false;
        }
        let lx = (px - tx) / sx;
        let ly = (py - ty) / sy;
        self.in_round_rect(lx, ly, x, y, w, h, r)
    }

    fn round(&mut self, x: f32, y: f32, w: f32, h: f32, color: u32, radius: f32) {
        let (tx, ty, sx, sy) = self.transform;
        let min_x = (tx + x * sx).floor() as i32 - 1;
        let max_x = (tx + (x + w) * sx).ceil() as i32 + 1;
        let min_y = (ty + y * sy).floor() as i32 - 1;
        let max_y = (ty + (y + h) * sy).ceil() as i32 + 1;
        for py in min_y.max(0)..max_y.min(self.height) {
            for px in min_x.max(0)..max_x.min(self.width) {
                if self.local_round_contains(px as f32 + 0.5, py as f32 + 0.5, x, y, w, h, radius) {
                    self.blend_argb(px, py, color);
                }
            }
        }
    }

    fn frame(&mut self, x: f32, y: f32, w: f32, h: f32, color: u32) {
        let corner = (5.0f32).min(w.min(h) / 5.0);
        let (tx, ty, sx, sy) = self.transform;
        let min_x = (tx + (x - 2.0) * sx).floor() as i32 - 1;
        let max_x = (tx + (x + w + 2.0) * sx).ceil() as i32 + 1;
        let min_y = (ty + (y - 2.0) * sy).floor() as i32 - 1;
        let max_y = (ty + (y + h + 2.0) * sy).ceil() as i32 + 1;
        for py in min_y.max(0)..max_y.min(self.height) {
            for px in min_x.max(0)..max_x.min(self.width) {
                let cx = px as f32 + 0.5;
                let cy = py as f32 + 0.5;
                let outer = self.local_round_contains(
                    cx,
                    cy,
                    x - 1.0,
                    y - 1.0,
                    w + 2.0,
                    h + 2.0,
                    corner + 1.0,
                );
                if !outer {
                    continue;
                }
                let inner = if w > 2.0 && h > 2.0 {
                    self.local_round_contains(
                        cx,
                        cy,
                        x + 1.0,
                        y + 1.0,
                        w - 2.0,
                        h - 2.0,
                        (corner - 1.0).max(0.0),
                    )
                } else {
                    false
                };
                if !inner {
                    self.blend_argb(px, py, color);
                }
            }
        }
    }

    fn dot(&mut self, cx: f32, cy: f32, radius: f32, color: u32) {
        let (mx, my) = self.map_point(cx, cy);
        let (_, _, sx, sy) = self.transform;
        let rx = (radius * sx).abs();
        let ry = (radius * sy).abs();
        if rx <= 0.0 || ry <= 0.0 {
            return;
        }
        let min_x = (mx - rx).floor() as i32;
        let max_x = (mx + rx).ceil() as i32;
        let min_y = (my - ry).floor() as i32;
        let max_y = (my + ry).ceil() as i32;
        for py in min_y.max(0)..max_y.min(self.height) {
            for px in min_x.max(0)..max_x.min(self.width) {
                let dx = (px as f32 + 0.5 - mx) / rx;
                let dy = (py as f32 + 0.5 - my) / ry;
                if dx * dx + dy * dy <= 1.0 + 1e-4 {
                    self.blend_argb(px, py, color);
                }
            }
        }
    }

    fn shape(&mut self, color: u32, points: &[f32]) {
        if points.len() < 6 || points.len() % 2 != 0 {
            return;
        }
        let mut mapped = Vec::with_capacity(points.len());
        let mut min_x = f32::MAX;
        let mut max_x = f32::MIN;
        let mut min_y = f32::MAX;
        let mut max_y = f32::MIN;
        for pt in points.chunks_exact(2) {
            let (mx, my) = self.map_point(pt[0], pt[1]);
            min_x = min_x.min(mx);
            max_x = max_x.max(mx);
            min_y = min_y.min(my);
            max_y = max_y.max(my);
            mapped.push((mx, my));
        }
        let count = mapped.len();
        for py in (min_y.floor() as i32).max(0)..(max_y.ceil() as i32).min(self.height) {
            for px in (min_x.floor() as i32).max(0)..(max_x.ceil() as i32).min(self.width) {
                let x = px as f32 + 0.5;
                let y = py as f32 + 0.5;
                let mut winding = 0i32;
                for i in 0..count {
                    let (x1, y1) = mapped[i];
                    let (x2, y2) = mapped[(i + 1) % count];
                    if y1 <= y {
                        if y2 > y && (x2 - x1) * (y - y1) - (x - x1) * (y2 - y1) > 0.0 {
                            winding += 1;
                        }
                    } else if y2 <= y && (x2 - x1) * (y - y1) - (x - x1) * (y2 - y1) < 0.0 {
                        winding -= 1;
                    }
                }
                if winding != 0 {
                    self.blend_argb(px, py, color);
                }
            }
        }
    }

    fn with_normalized<F: FnOnce(&mut Self)>(&mut self, x: f32, y: f32, w: f32, h: f32, draw: F) {
        let prev = self.transform;
        let (tx, ty, sx, sy) = prev;
        self.transform = (tx + x * sx, ty + y * sy, sx * (w / 24.0), sy * (h / 24.0));
        draw(self);
        self.transform = prev;
    }

    fn package_icon(&mut self) {
        let w = self.width as f32;
        let h = self.height as f32;
        self.with_normalized(0.0, 0.0, w, h, |c| {
            c.round(4.0, 9.0, 16.0, 11.0, SLATE, 2.0);
            c.shape(
                MINT,
                &[
                    3.0, 9.0, 6.0, 5.0, 18.0, 5.0, 21.0, 9.0, 19.0, 12.0, 5.0, 12.0,
                ],
            );
            c.round(10.0, 6.0, 4.0, 10.0, GOLD, 1.0);
        });
    }

    fn glyph(&mut self, name: &str, x: f32, y: f32, w: f32, h: f32, color: u32) {
        self.with_normalized(x, y, w, h, |c| match name {
            "left" => c.shape(color, &[16.0, 3.0, 6.0, 12.0, 16.0, 21.0]),
            "right" => c.shape(color, &[8.0, 3.0, 18.0, 12.0, 8.0, 21.0]),
            "down" => c.shape(color, &[3.0, 8.0, 21.0, 8.0, 12.0, 18.0]),
            "warning" => {
                c.shape(color, &[12.0, 2.0, 23.0, 22.0, 1.0, 22.0]);
                c.round(11.0, 8.0, 2.0, 7.0, INK, 1.0);
                c.dot(12.0, 18.0, 1.3, INK);
            }
            "keyboard" => {
                c.round(2.0, 5.0, 20.0, 14.0, color, 2.0);
                for row in 0..2 {
                    for col in 0..4 {
                        c.round(
                            5.0 + col as f32 * 4.0,
                            8.0 + row as f32 * 3.0,
                            2.0,
                            2.0,
                            INK,
                            0.0,
                        );
                    }
                }
                c.round(7.0, 14.0, 10.0, 2.0, INK, 0.0);
            }
            "backspace" => {
                c.shape(
                    color,
                    &[2.0, 12.0, 8.0, 5.0, 22.0, 5.0, 22.0, 19.0, 8.0, 19.0],
                );
                c.shape(INK, &[10.0, 8.0, 12.0, 8.0, 18.0, 16.0, 16.0, 16.0]);
                c.shape(INK, &[16.0, 8.0, 18.0, 8.0, 12.0, 16.0, 10.0, 16.0]);
            }
            "upload" => c.shape(
                color,
                &[
                    3.0, 11.0, 12.0, 3.0, 21.0, 11.0, 15.0, 11.0, 15.0, 21.0, 9.0, 21.0, 9.0, 11.0,
                ],
            ),
            "people" => {
                for px in [7.0f32, 17.0] {
                    c.dot(px, 7.0, 3.0, color);
                    c.round(px - 4.0, 11.0, 8.0, 8.0, color, 3.0);
                }
            }
            "lock" => {
                c.frame(7.0, 3.0, 10.0, 11.0, color);
                c.round(5.0, 10.0, 14.0, 11.0, color, 2.0);
                c.dot(12.0, 15.0, 2.0, INK);
            }
            "tag" => {
                c.shape(
                    color,
                    &[3.0, 13.0, 13.0, 3.0, 21.0, 3.0, 21.0, 11.0, 11.0, 21.0],
                );
                c.dot(17.0, 7.0, 1.7, INK);
            }
            _ => {}
        });
    }

    fn biome(&mut self, x: f32, unlocked: bool) {
        let hw = self.width as f32 / 2.0;
        let h = self.height as f32;
        self.with_normalized(x, 0.0, hw, h, |c| {
            let light = if unlocked { MINT } else { EDGE };
            c.round(
                0.0,
                0.0,
                24.0,
                24.0,
                if unlocked { SLATE } else { INK },
                0.0,
            );
            c.dot(16.0, 6.0, 3.0, if unlocked { GOLD } else { SLATE });
            c.shape(
                light,
                &[
                    1.0, 20.0, 6.0, 9.0, 9.0, 17.0, 14.0, 11.0, 19.0, 19.0, 23.0, 14.0, 23.0, 23.0,
                    1.0, 23.0,
                ],
            );
        });
    }

    fn boss_bar(&mut self) -> ConvResult<()> {
        require(
            self.width == 516 && self.height == 348,
            "Invalid boss bar dimensions",
        )?;
        self.frame(28.0, 21.0, 464.0, 28.0, EDGE);
        self.round(1.0, 17.0, 28.0, 34.0, INK, 4.0);
        self.round(32.0, 3.0 * 58.0 + 24.0, 456.0, 22.0, INK, 0.0);
        let colors = [GOLD, rgb(201, 92, 113), WHITE, MINT];
        for (index, frame) in [1.0f32, 2.0, 4.0, 5.0].iter().enumerate() {
            let y = frame * 58.0 + 24.0;
            self.round(32.0, y, 2.0, 22.0, colors[index], 0.0);
            self.round(32.0, y, 2.0, 3.0, WHITE, 0.0);
        }
        Ok(())
    }

    fn blit_sprite_scaled(
        &mut self,
        sprite: &Sprite,
        left: i32,
        top: i32,
        dw: i32,
        dh: i32,
        flip: bool,
        pivot_x: f32,
        alpha: u32,
        filter: bool,
    ) {
        if dw <= 0 || dh <= 0 || sprite.width <= 0 || sprite.height <= 0 {
            return;
        }
        let saved_alpha = self.paint_alpha;
        self.paint_alpha = alpha.min(255);
        for py in top.max(0)..(top + dh).min(self.height) {
            for px in left.max(0)..(left + dw).min(self.width) {
                let base_dx = if flip {
                    2.0 * pivot_x - (px as f32 + 0.5)
                } else {
                    px as f32 + 0.5
                };
                let u = (base_dx - left as f32) * sprite.width as f32 / dw as f32;
                let v = (py as f32 + 0.5 - top as f32) * sprite.height as f32 / dh as f32;
                let (r, g, b, a) = if filter {
                    self.bilinear_sample(sprite, u - 0.5, v - 0.5)
                } else {
                    let sx = u.floor() as i32;
                    let sy = v.floor() as i32;
                    let sx = sx.clamp(0, sprite.width - 1);
                    let sy = sy.clamp(0, sprite.height - 1);
                    let off = ((sy * sprite.width + sx) * 4) as usize;
                    (
                        sprite.rgba[off] as f32,
                        sprite.rgba[off + 1] as f32,
                        sprite.rgba[off + 2] as f32,
                        sprite.rgba[off + 3] as f32,
                    )
                };
                self.blend_premul(
                    px,
                    py,
                    r.round() as u32,
                    g.round() as u32,
                    b.round() as u32,
                    a.round() as u32,
                );
            }
        }
        self.paint_alpha = saved_alpha;
    }

    fn bilinear_sample(&self, sprite: &Sprite, fx: f32, fy: f32) -> (f32, f32, f32, f32) {
        let x0 = fx.floor() as i32;
        let y0 = fy.floor() as i32;
        let tx = (fx - x0 as f32).clamp(0.0, 1.0);
        let ty = (fy - y0 as f32).clamp(0.0, 1.0);
        let sample = |x: i32, y: i32| -> (f32, f32, f32, f32) {
            let x = x.clamp(0, sprite.width - 1);
            let y = y.clamp(0, sprite.height - 1);
            let off = ((y * sprite.width + x) * 4) as usize;
            (
                sprite.rgba[off] as f32,
                sprite.rgba[off + 1] as f32,
                sprite.rgba[off + 2] as f32,
                sprite.rgba[off + 3] as f32,
            )
        };
        let (r00, g00, b00, a00) = sample(x0, y0);
        let (r10, g10, b10, a10) = sample(x0 + 1, y0);
        let (r01, g01, b01, a01) = sample(x0, y0 + 1);
        let (r11, g11, b11, a11) = sample(x0 + 1, y0 + 1);
        let mix = |a: f32, b: f32, c: f32, d: f32| {
            (a * (1.0 - tx) + b * tx) * (1.0 - ty) + (c * (1.0 - tx) + d * tx) * ty
        };
        (
            mix(r00, r10, r01, r11),
            mix(g00, g10, g01, g11),
            mix(b00, b10, b01, b11),
            mix(a00, a10, a01, a11),
        )
    }

    fn into_straight_rgba(self) -> Vec<u8> {
        let mut out = Vec::with_capacity(self.premul.len());
        for px in self.premul.chunks_exact(4) {
            let a = px[3] as u32;
            if a == 0 {
                out.extend_from_slice(&[0, 0, 0, 0]);
            } else if a == 255 {
                out.extend_from_slice(&px[..4]);
            } else {
                let r = ((px[0] as u32 * 255 + a / 2) / a).min(255) as u8;
                let g = ((px[1] as u32 * 255 + a / 2) / a).min(255) as u8;
                let b = ((px[2] as u32 * 255 + a / 2) / a).min(255) as u8;
                out.extend_from_slice(&[r, g, b, a as u8]);
            }
        }
        out
    }
}

struct UiPainter<'a, P: SpriteProvider> {
    sprites: &'a P,
}

impl<'a, P: SpriteProvider> UiPainter<'a, P> {
    fn sprite(
        &self,
        canvas: &mut Canvas,
        name: &str,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        flip: bool,
        alpha: u32,
    ) -> ConvResult<()> {
        let sprite = self.sprites.get(name)?;
        let scale = (w / sprite.width as f32).min(h / sprite.height as f32);
        let dw = ((sprite.width as f32 * scale).round() as i32).max(1);
        let dh = ((sprite.height as f32 * scale).round() as i32).max(1);
        let left = (x + (w - dw as f32) / 2.0).round() as i32;
        let top = (y + (h - dh as f32) / 2.0).round() as i32;
        canvas.blit_sprite_scaled(&sprite, left, top, dw, dh, flip, x + w / 2.0, alpha, false);
        Ok(())
    }

    fn fit_sprite(&self, canvas: &mut Canvas, name: &str) -> ConvResult<()> {
        self.sprite(
            canvas,
            name,
            0.0,
            0.0,
            canvas.width as f32,
            canvas.height as f32,
            false,
            255,
        )
    }

    fn panel(&self, canvas: &mut Canvas, fill: u32, outline: Option<u32>) {
        let w = canvas.width as f32;
        let h = canvas.height as f32;
        let r = (6.0f32).min(w / 4.0);
        canvas.round(1.0, 1.0, w - 2.0, h - 2.0, fill, r);
        if let Some(o) = outline {
            canvas.frame(1.0, 1.0, w - 2.0, h - 2.0, o);
        }
    }

    fn draw(&self, canvas: &mut Canvas, name: &str) -> ConvResult<()> {
        let w = canvas.width as f32;
        let h = canvas.height as f32;
        match name {
            "Achievement_InnerPanelBottom"
            | "Achievement_InnerPanelBottom_Large"
            | "Achievement_InnerPanelTop" => self.panel(canvas, SLATE, Some(EDGE)),
            "Bestiary" => {
                self.sprite(
                    canvas,
                    "MobileMenu/PauseBestiary",
                    0.0,
                    0.0,
                    32.0,
                    h,
                    false,
                    255,
                )?;
                self.sprite(
                    canvas,
                    "MobileMenu/PauseBestiary",
                    32.0,
                    0.0,
                    32.0,
                    h,
                    false,
                    255,
                )?;
                canvas.frame(33.0, 2.0, 30.0, h - 4.0, GOLD);
            }
            "Bestiary/Biome_Hallow" => {
                canvas.biome(0.0, false);
                canvas.biome(w / 2.0, true);
            }
            "Bestiary/Button_Back" | "Bestiary/Button_Forward" => {
                let glyph = if name.ends_with("Forward") {
                    "right"
                } else {
                    "left"
                };
                canvas.glyph(glyph, 0.0, 0.0, w, h, WHITE);
            }
            "Bestiary/Button_Border"
            | "Bestiary/Button_Search_Border"
            | "Bestiary/Button_Wide_Border"
            | "Bestiary/Slot_Selection"
            | "Creative/Journey_Toggle_MouseOver" => {
                canvas.frame(1.0, 1.0, w - 2.0, h - 2.0, GOLD);
            }
            "Bestiary/Button_Filtering" | "Bestiary/Button_Sorting" | "Bestiary/Button_Search" => {
                self.panel(canvas, SLATE, Some(EDGE));
                let icon = if name.ends_with("Sorting") {
                    None
                } else if name.ends_with("Filtering") {
                    Some("MobileMenu/WorldGeneral")
                } else {
                    Some("MobileInventory/Search")
                };
                let m = w.min(h) - 4.0;
                if let Some(icon) = icon {
                    self.sprite(canvas, icon, 2.0, 2.0, m, h - 4.0, false, 255)?;
                } else {
                    canvas.glyph("down", 2.0, 2.0, m, h - 4.0, WHITE);
                }
            }
            "Bestiary/Slot_Back" => self.panel(canvas, INK, Some(SLATE)),
            "Bestiary/Slot_Front" => canvas.frame(1.0, 1.0, w - 2.0, h - 2.0, EDGE),
            "Bestiary/Slot_Overlay" => canvas.round(
                1.0,
                1.0,
                w - 2.0,
                h - 2.0,
                argb(168, 27, 42, 67),
                (6.0f32).min(w / 4.0),
            ),
            "Bestiary/Stat_Panel" => self.panel(canvas, WHITE, None),
            "Creative/Infinite_Icons" => {
                let icons = [
                    "Category10",
                    "Category9",
                    "Loadout",
                    "Category7",
                    "Category6",
                    "Bag",
                    "Tool",
                    "House",
                    "Category0",
                    "Category8",
                    "Craft",
                ];
                for (index, icon) in icons.iter().enumerate() {
                    self.sprite(
                        canvas,
                        &format!("MobileInventory/{icon}"),
                        index as f32 * 30.0,
                        0.0,
                        28.0,
                        h,
                        false,
                        255,
                    )?;
                }
            }
            "Creative/Infinite_Tabs_A" | "Creative/Infinite_Tabs_B" => {
                let (cols, rows) = if name.ends_with("_A") { (4, 2) } else { (2, 4) };
                let cw = w / cols as f32;
                let ch = h / rows as f32;
                for index in 0..(cols * rows) {
                    let x = (index % cols) as f32 * cw;
                    let y = (index / cols) as f32 * ch;
                    if (2..=3).contains(&index) {
                        canvas.frame(x + 2.0, y + 2.0, cw - 4.0, ch - 4.0, GOLD);
                    } else {
                        let tex = if index % 2 == 0 {
                            "MobileMenu/SelectionNormal"
                        } else {
                            "MobileInventory/TabSelected"
                        };
                        self.sprite(canvas, tex, x, y, cw, ch, false, 255)?;
                    }
                }
            }
            "Creative/Journey_Toggle" => self.fit_sprite(canvas, "MobileMenu/PauseJourney")?,
            "DefaultResourcePackIcon" | "ModPackLocation" => canvas.package_icon(),
            "DisplaySlots_0" | "DisplaySlots_1" => {
                self.fit_sprite(canvas, "MobileInventory/Loadout")?
            }
            "DisplaySlots_2" | "DisplaySlots_3" | "DisplaySlots_6" => {
                if name.ends_with("_6") {
                    canvas.frame(1.0, 1.0, w - 2.0, h - 2.0, GOLD);
                }
                self.fit_sprite(canvas, "MobileInventory/Equipment")?;
            }
            "DisplaySlots_7" => self.fit_sprite(canvas, "MobileInventory/House")?,
            "DisplaySlots_8" | "DisplaySlots_9" | "DisplaySlots_10" => { /* Photo mode disabled for PE. */
            }
            "HotbarRadial_0" => {
                self.panel(canvas, SLATE, Some(EDGE));
                self.sprite(
                    canvas,
                    "MobileControls/DirectionalArrowsOriginal",
                    w / 4.0,
                    h / 4.0,
                    w / 2.0,
                    h / 2.0,
                    false,
                    255,
                )?;
            }
            "HotbarRadial_1" => self.fit_sprite(canvas, "MobileInventory/SlotSelected")?,
            "HotbarRadial_2" => self.fit_sprite(canvas, "MobileControls/PhoneRadialRing")?,
            "Scrollbar" => self.panel(canvas, INK, Some(EDGE)),
            "ScrollbarInner" => self.fit_sprite(canvas, "MobileInventory/SliderKnob")?,
            "Settings_Inputs" | "Settings_Inputs_2" => {
                let cw = w / 2.0;
                let ch = h / 2.0;
                for index in 0..4 {
                    let x = (index % 2) as f32 * cw;
                    let y = (index / 2) as f32 * ch;
                    let color = if index < 2 { SLATE } else { INK };
                    canvas.round(
                        x + 2.0,
                        y + 2.0,
                        cw - 4.0,
                        ch - 4.0,
                        color,
                        ((cw - 4.0).min(ch - 4.0)) * 0.15,
                    );
                    if name == "Settings_Inputs" && index % 2 == 0 {
                        canvas.glyph(
                            "keyboard",
                            x + cw * 0.25,
                            y + ch * 0.2,
                            cw * 0.5,
                            ch * 0.6,
                            if index < 2 { WHITE } else { EDGE },
                        );
                    } else {
                        let icon = if name == "Settings_Inputs" {
                            "MobileMenu/Tab6"
                        } else if index % 2 == 0 {
                            "MobileInventory/Tool"
                        } else {
                            "MobileMenu/WorldGeneral"
                        };
                        self.sprite(
                            canvas,
                            icon,
                            x + 3.0,
                            y + 3.0,
                            cw - 6.0,
                            ch - 6.0,
                            false,
                            if index < 2 { 255 } else { 130 },
                        )?;
                    }
                }
            }
            "Settings_Inputs_Border" | "Settings_Inputs_2_Border" => {
                canvas.frame(1.0, 1.0, w - 2.0, h - 2.0, WHITE);
            }
            "Settings_Panel" | "Settings_Panel_2" => self.panel(canvas, WHITE, Some(EDGE)),
            "Settings_Toggle" => {
                let half = (w - 2.0) / 2.0;
                self.sprite(
                    canvas,
                    "MobileMenu/ToggleOff",
                    0.0,
                    0.0,
                    half,
                    h,
                    false,
                    255,
                )?;
                self.sprite(
                    canvas,
                    "MobileMenu/ToggleOn",
                    half + 2.0,
                    0.0,
                    half,
                    h,
                    false,
                    255,
                )?;
            }
            "UI_BossBar" => canvas.boss_bar()?,
            "VK_Backspace" => canvas.glyph("backspace", 0.0, 0.0, w, h, WHITE),
            "VK_Shift" => canvas.glyph("upload", 0.0, 0.0, w, h, WHITE),
            "Workshop/DefaultPreviewImage" => {
                self.fit_sprite(canvas, "MobileMenu/WorldPreviewSky")?
            }
            "Workshop/HubPublishResourcepacks"
            | "Workshop/HubResourcepacks"
            | "Workshop/HubPublishWorlds"
            | "Workshop/HubWorlds" => {
                self.panel(canvas, INK, Some(EDGE));
                if name.ends_with("Worlds") {
                    self.sprite(
                        canvas,
                        "MobileMenu/WorldPreviewMedium",
                        5.0,
                        4.0,
                        w - 10.0,
                        h - 8.0,
                        false,
                        255,
                    )?;
                } else {
                    canvas.package_icon();
                }
                if name.contains("Publish") {
                    canvas.glyph("upload", w * 0.61, h * 0.62, w * 0.34, h * 0.34, MINT);
                }
            }
            "Workshop/IssueButton" => canvas.glyph("warning", 0.0, 0.0, w, h, GOLD),
            "Workshop/IssueButton_Outline" => canvas.frame(2.0, 2.0, w - 4.0, h - 4.0, GOLD),
            "Workshop/ListBackground" => self.panel(canvas, SLATE, Some(EDGE)),
            "Workshop/PublicityFriendsOnly" => canvas.glyph("people", 0.0, 0.0, w, h, WHITE),
            "Workshop/PublicityPrivate" => canvas.glyph("lock", 0.0, 0.0, w, h, WHITE),
            "Workshop/PublicityPublic" => self.fit_sprite(canvas, "MobileMenu/WorldSizeLarge")?,
            "Workshop/Publish" => canvas.glyph("upload", 0.0, 0.0, w, h, MINT),
            "Workshop/Tags" => canvas.glyph("tag", 0.0, 0.0, w, h, WHITE),
            other => return Err(format!("Missing PE UI drawing rule: {other}")),
        }
        Ok(())
    }
}

pub fn write_ui_textures_with<P: SpriteProvider>(
    output_root: &Path,
    requests: &[(String, i32, i32)],
    sprites: &P,
    progress: Option<(i32, i32, &[u32])>,
) -> ConvResult<usize> {
    let progress_sprite: Option<Rc<Sprite>> = match progress {
        Some((w, h, argb)) => {
            require(
                w > 0 && h > 0 && argb.len() == (w * h) as usize,
                "Invalid workshop progress image",
            )?;
            let mut rgba = Vec::with_capacity(argb.len() * 4);
            for &px in argb {
                rgba.push(((px >> 16) & 0xff) as u8);
                rgba.push(((px >> 8) & 0xff) as u8);
                rgba.push((px & 0xff) as u8);
                rgba.push(((px >> 24) & 0xff) as u8);
            }
            Some(Rc::new(Sprite {
                width: w,
                height: h,
                rgba,
            }))
        }
        None => None,
    };
    let painter = UiPainter { sprites };
    let mut written = 0usize;
    for (path, width, height) in requests {
        require(
            (1..=1024).contains(width) && (1..=1024).contains(height),
            "UI texture dimensions exceed the limit",
        )?;
        let mut canvas = Canvas::new(*width, *height);
        if path == WORKSHOP_PROGRESS_PATH {
            let ps = match progress_sprite.as_ref() {
                Some(s) => s,
                None => return Err("Workshop progress image missing".to_string()),
            };
            canvas.blit_sprite_scaled(ps, 0, 0, *width, *height, false, 0.0, 255, true);
        } else {
            require(
                path.starts_with("Images/UI/") && path.ends_with(".xnb"),
                "Invalid UI texture path",
            )?;
            let name = &path["Images/UI/".len()..path.len() - ".xnb".len()];
            painter.draw(&mut canvas, name)?;
        }
        let out_path = output_root.join("Content").join(path);
        if let Some(parent) = out_path.parent() {
            fs::create_dir_all(parent)
                .map_err(|e| format!("Could not create UI texture folder: {e}"))?;
        }
        let rgba = canvas.into_straight_rgba();
        write_xnb_rgba(&out_path, *width, *height, &rgba, false)?;
        written += 1;
    }
    Ok(written)
}

pub fn write_ui_textures(
    output_root: &Path,
    requests: &[(String, i32, i32)],
    progress: Option<(i32, i32, &[u32])>,
) -> ConvResult<usize> {
    let sprites = FileSprites::new(output_root.join("mobile-controls"));
    write_ui_textures_with(output_root, requests, &sprites, progress)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    struct MockSprites {
        cache: RefCell<HashMap<String, Rc<Sprite>>>,
    }

    impl SpriteProvider for MockSprites {
        fn get(&self, name: &str) -> ConvResult<Rc<Sprite>> {
            if let Some(s) = self.cache.borrow().get(name) {
                return Ok(s.clone());
            }
            let seed = name
                .bytes()
                .fold(0u32, |acc, b| acc.wrapping_mul(31).wrapping_add(b as u32));
            let mut rgba = Vec::with_capacity(16 * 16 * 4);
            for y in 0..16u32 {
                for x in 0..16u32 {
                    rgba.push(((seed >> 8) as u8).wrapping_add(x as u8 * 11));
                    rgba.push(((seed >> 16) as u8).wrapping_add(y as u8 * 13));
                    rgba.push(120u8.wrapping_add((x * y) as u8));
                    rgba.push(if (x + y) % 4 == 0 { 200 } else { 255 });
                }
            }
            let sprite = Rc::new(Sprite {
                width: 16,
                height: 16,
                rgba,
            });
            self.cache
                .borrow_mut()
                .insert(name.to_string(), sprite.clone());
            Ok(sprite)
        }
    }

    fn temp_dir() -> PathBuf {
        static N: AtomicU64 = AtomicU64::new(0);
        let id = N.fetch_add(1, Ordering::Relaxed);
        let p = std::env::temp_dir().join(format!("tml-ui-tex-{}-{id}", std::process::id()));
        let _ = fs::remove_dir_all(&p);
        fs::create_dir_all(&p).unwrap();
        p
    }

    const NAMES: &[&str] = &[
        "Achievement_InnerPanelBottom",
        "Achievement_InnerPanelBottom_Large",
        "Achievement_InnerPanelTop",
        "Bestiary",
        "Bestiary/Biome_Hallow",
        "Bestiary/Button_Back",
        "Bestiary/Button_Border",
        "Bestiary/Button_Filtering",
        "Bestiary/Button_Forward",
        "Bestiary/Button_Search",
        "Bestiary/Button_Search_Border",
        "Bestiary/Button_Sorting",
        "Bestiary/Button_Wide_Border",
        "Bestiary/Slot_Back",
        "Bestiary/Slot_Front",
        "Bestiary/Slot_Overlay",
        "Bestiary/Slot_Selection",
        "Bestiary/Stat_Panel",
        "Creative/Infinite_Icons",
        "Creative/Infinite_Tabs_A",
        "Creative/Infinite_Tabs_B",
        "Creative/Journey_Toggle",
        "Creative/Journey_Toggle_MouseOver",
        "DefaultResourcePackIcon",
        "DisplaySlots_0",
        "DisplaySlots_1",
        "DisplaySlots_10",
        "DisplaySlots_2",
        "DisplaySlots_3",
        "DisplaySlots_6",
        "DisplaySlots_7",
        "DisplaySlots_8",
        "DisplaySlots_9",
        "HotbarRadial_0",
        "HotbarRadial_1",
        "HotbarRadial_2",
        "ModPackLocation",
        "Scrollbar",
        "ScrollbarInner",
        "Settings_Inputs",
        "Settings_Inputs_2",
        "Settings_Inputs_2_Border",
        "Settings_Inputs_Border",
        "Settings_Panel",
        "Settings_Panel_2",
        "Settings_Toggle",
        "UI_BossBar",
        "VK_Backspace",
        "VK_Shift",
        "Workshop/DefaultPreviewImage",
        "Workshop/HubPublishResourcepacks",
        "Workshop/HubPublishWorlds",
        "Workshop/HubResourcepacks",
        "Workshop/HubWorlds",
        "Workshop/InProgress",
        "Workshop/IssueButton",
        "Workshop/IssueButton_Outline",
        "Workshop/ListBackground",
        "Workshop/PublicityFriendsOnly",
        "Workshop/PublicityPrivate",
        "Workshop/PublicityPublic",
        "Workshop/Publish",
        "Workshop/Tags",
    ];

    #[test]
    fn renders_all_63_inventory_ui_textures_deterministically() {
        assert_eq!(NAMES.len(), 63);
        let root = temp_dir();
        let mock = MockSprites {
            cache: RefCell::new(HashMap::new()),
        };
        let progress_argb = vec![0xff40_80c0u32; 64 * 64];
        let mut requests = Vec::new();
        for name in NAMES {
            let (w, h) = if *name == "UI_BossBar" {
                (516, 348)
            } else if *name == "Creative/Infinite_Icons" {
                (330, 28)
            } else {
                (64, 64)
            };
            requests.push((format!("Images/UI/{name}.xnb"), w, h));
        }
        let count = write_ui_textures_with(&root, &requests, &mock, Some((64, 64, &progress_argb)))
            .unwrap();
        assert_eq!(count, 63);
        for (path, _, _) in &requests {
            let file = root.join("Content").join(path);
            let bytes = fs::read(&file).unwrap();
            assert!(bytes.len() > 32, "empty xnb for {path}");
            assert_eq!(&bytes[..3], b"XNB");
        }
        assert!(write_ui_textures_with(
            &root,
            &[("Images/UI/MissingRule.xnb".into(), 32, 32)],
            &mock,
            None
        )
        .is_err());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn primitives_draw_solid_pixels_shapes_and_blits_with_alpha() {
        let mut c = Canvas::new(32, 32);
        c.round(2.0, 2.0, 28.0, 28.0, rgb(255, 0, 0), 0.0);
        assert_eq!(c.premul[((4 * 32 + 4) * 4) as usize], 255);
        assert_eq!(c.premul[0], 0);
        c.shape(rgb(0, 255, 0), &[0.0, 0.0, 8.0, 0.0, 0.0, 8.0]);
        assert_eq!(c.premul[((1 * 32 + 1) * 4 + 1) as usize], 255);

        // Sprite nearest-neighbor blit and horizontal flip.
        let rgba: Vec<u8> = (0..4)
            .flat_map(|i| vec![(i * 60) as u8, 0, 0, 255])
            .collect();
        let sprite = Sprite {
            width: 4,
            height: 1,
            rgba,
        };
        let mut canvas = Canvas::new(8, 8);
        canvas.blit_sprite_scaled(&sprite, 0, 0, 8, 8, false, 4.0, 255, false);
        let straight = canvas.into_straight_rgba();
        assert_eq!(straight[0], 0);
        assert_eq!(straight[((2 * 8 + 7) * 4) as usize], 180);

        let mut flipped = Canvas::new(8, 8);
        flipped.blit_sprite_scaled(&sprite, 0, 0, 8, 8, true, 4.0, 255, false);
        let fs = flipped.into_straight_rgba();
        assert_eq!(fs[0], 180);
    }
}
