use crate::{require, ConvResult};

const FRAME_SIZE: usize = 32_768;
const MAIN_SYMBOLS: usize = 512;
const LENGTH_SYMBOLS: usize = 249;

struct Bits<'a> {
    data: &'a [u8],
    position: usize,
    word: u32,
    remaining: u32,
}

impl<'a> Bits<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self {
            data,
            position: 0,
            word: 0,
            remaining: 0,
        }
    }

    fn align_for_raw_block(&mut self) -> ConvResult<()> {
        // LZX consumes an entire alignment word when already aligned.
        if self.remaining == 0 {
            self.read(16)?;
        }
        self.remaining = 0;
        Ok(())
    }

    fn raw_byte(&mut self) -> ConvResult<u8> {
        require(
            self.remaining == 0 && self.position < self.data.len(),
            "Invalid XNB raw byte",
        )?;
        let value = self.data[self.position];
        self.position += 1;
        Ok(value)
    }

    fn raw_u32(&mut self) -> ConvResult<u32> {
        let mut value = 0u32;
        for shift in (0..32).step_by(8) {
            value |= (self.raw_byte()? as u32) << shift;
        }
        Ok(value)
    }

    fn read(&mut self, count: u32) -> ConvResult<u32> {
        require(count <= 24, "Invalid XNB bit count")?;
        let mut value = 0u32;
        for _ in 0..count {
            if self.remaining == 0 {
                require(
                    self.position + 1 < self.data.len(),
                    "Truncated XNB bit stream",
                )?;
                self.word = (self.data[self.position] as u32)
                    | ((self.data[self.position + 1] as u32) << 8);
                self.position += 2;
                self.remaining = 16;
            }
            self.remaining -= 1;
            value = (value << 1) | ((self.word >> self.remaining) & 1);
        }
        Ok(value)
    }
}

struct Tree {
    counts: [u16; 17],
    first_code: [u32; 17],
    first_symbol: [u32; 17],
    symbols: Vec<u16>,
}

impl Tree {
    fn from_lengths(lengths: &[u8]) -> ConvResult<Self> {
        let mut counts = [0u16; 17];
        for &length in lengths {
            require(length <= 16, "Invalid XNB Huffman length")?;
            if length > 0 {
                counts[length as usize] += 1;
            }
        }
        let mut first_code = [0u32; 17];
        for i in 1..=16 {
            first_code[i] = (first_code[i - 1] + counts[i - 1] as u32) << 1;
        }
        let mut first_symbol = [0u32; 17];
        let mut total = 0u32;
        for i in 1..=16 {
            first_symbol[i] = total;
            total += counts[i] as u32;
        }
        let mut symbols = vec![0u16; total as usize];
        let mut next = first_symbol;
        for (symbol, &length) in lengths.iter().enumerate() {
            if length > 0 {
                let index = next[length as usize] as usize;
                symbols[index] = symbol as u16;
                next[length as usize] += 1;
            }
        }
        Ok(Self {
            counts,
            first_code,
            first_symbol,
            symbols,
        })
    }

    fn read(&self, bits: &mut Bits<'_>) -> ConvResult<usize> {
        let mut code = 1u32;
        for length in 1..=16 {
            code = (code << 1) | bits.read(1)?;
            let count = self.counts[length] as u32;
            if count == 0 {
                continue;
            }
            let base = (1u32 << length) + self.first_code[length];
            if code >= base && code - base < count {
                let index = self.first_symbol[length] as usize + (code - base) as usize;
                return Ok(self.symbols[index] as usize);
            }
        }
        Err("Invalid XNB Huffman code".to_string())
    }
}

fn read_lengths(
    bits: &mut Bits<'_>,
    values: &mut [u8],
    start: usize,
    end: usize,
) -> ConvResult<()> {
    let mut pre_lengths = [0u8; 20];
    for length in &mut pre_lengths {
        *length = bits.read(4)? as u8;
    }
    let tree = Tree::from_lengths(&pre_lengths)?;
    let mut index = start;
    while index < end {
        match tree.read(bits)? {
            symbol @ (17 | 18) => {
                let count = bits.read(if symbol == 17 { 4 } else { 5 })? as usize
                    + if symbol == 17 { 4 } else { 20 };
                require(count <= end - index, "Invalid XNB zero run")?;
                values[index..index + count].fill(0);
                index += count;
            }
            19 => {
                let count = bits.read(1)? as usize + 4;
                let delta = tree.read(bits)? as i32;
                let value = ((values[index] as i32 + 17 - delta).rem_euclid(17)) as u8;
                require(count <= end - index, "Invalid XNB zero run")?;
                for slot in &mut values[index..index + count] {
                    *slot = value;
                }
                index += count;
            }
            symbol => {
                values[index] = ((values[index] as i32 + 17 - symbol as i32).rem_euclid(17)) as u8;
                index += 1;
            }
        }
    }
    Ok(())
}

fn read_frame_byte(bytes: &[u8], position: &mut usize) -> ConvResult<u8> {
    let value = *bytes
        .get(*position)
        .ok_or_else(|| "Truncated XNB frame".to_string())?;
    *position += 1;
    Ok(value)
}

fn read_frame_u16_big(bytes: &[u8], position: &mut usize) -> ConvResult<usize> {
    let high = read_frame_byte(bytes, position)? as usize;
    let low = read_frame_byte(bytes, position)? as usize;
    Ok((high << 8) | low)
}

pub fn decode_xnb_lzx(bytes: &[u8], start: usize, size: usize) -> ConvResult<Vec<u8>> {
    require(
        size > 0 && size <= 4 * 1024 * 1024 && start <= bytes.len(),
        "Invalid XNB LZX size",
    )?;
    let mut result = vec![0u8; size];
    let mut main = [0u8; MAIN_SYMBOLS];
    let mut length = [0u8; LENGTH_SYMBOLS];
    let mut recent = [1i32, 1, 1];
    let mut position = start;
    let mut remaining = 0usize;
    let mut intel_size = 0i32;
    let mut intel_frames: Vec<(usize, usize)> = Vec::new();
    let mut block_type = 0u32;
    let mut odd_raw_block = false;
    let mut main_tree: Option<Tree> = None;
    let mut length_tree: Option<Tree> = None;
    let mut aligned: Option<Tree> = None;
    let mut output = 0usize;

    while output < size {
        let first = read_frame_byte(bytes, &mut position)?;
        let (frame, block) = if first == 255 {
            let frame = read_frame_u16_big(bytes, &mut position)?;
            let block = read_frame_u16_big(bytes, &mut position)?;
            (frame, block)
        } else {
            let block = ((first as usize) << 8) | read_frame_byte(bytes, &mut position)? as usize;
            (FRAME_SIZE, block)
        };
        require(
            frame >= 1
                && frame <= FRAME_SIZE.min(size - output)
                && block > 0
                && position <= bytes.len()
                && block <= bytes.len() - position,
            "Invalid XNB LZX frame",
        )?;
        let (block_start, block_end) = (position, position + block);
        position = block_end;
        let mut bits = Bits::new(&bytes[block_start..block_end]);
        if output == 0 && bits.read(1)? != 0 {
            let high = bits.read(16)?;
            let low = bits.read(16)?;
            intel_size = ((high << 16) | low) as i32;
            require(intel_size >= 0, "Invalid XNB Intel transform size")?;
        }
        let end = output + frame;
        if intel_size > 0 {
            intel_frames.push((output, end));
        }
        while output < end {
            if remaining == 0 {
                if odd_raw_block {
                    bits.raw_byte()?;
                }
                block_type = bits.read(3)?;
                require((1..=3).contains(&block_type), "Invalid XNB block type")?;
                remaining = bits.read(24)? as usize;
                require(
                    remaining >= 1 && remaining <= size - output,
                    "Invalid XNB block size",
                )?;
                odd_raw_block = block_type == 3 && remaining % 2 != 0;
                if block_type == 3 {
                    bits.align_for_raw_block()?;
                    for slot in &mut recent {
                        *slot = bits.raw_u32()? as i32;
                    }
                } else {
                    aligned = if block_type == 2 {
                        let mut lengths = [0u8; 8];
                        for length in &mut lengths {
                            *length = bits.read(3)? as u8;
                        }
                        Some(Tree::from_lengths(&lengths)?)
                    } else {
                        None
                    };
                    read_lengths(&mut bits, &mut main, 0, 256)?;
                    read_lengths(&mut bits, &mut main, 256, MAIN_SYMBOLS)?;
                    read_lengths(&mut bits, &mut length, 0, LENGTH_SYMBOLS)?;
                    main_tree = Some(Tree::from_lengths(&main)?);
                    length_tree = Some(Tree::from_lengths(&length)?);
                }
            }
            if block_type == 3 {
                let count = remaining.min(end - output);
                for _ in 0..count {
                    result[output] = bits.raw_byte()?;
                    output += 1;
                }
                remaining -= count;
                continue;
            }
            let symbol = main_tree
                .as_ref()
                .ok_or_else(|| "Missing XNB main tree".to_string())?
                .read(&mut bits)?;
            if symbol < 256 {
                require(remaining > 0, "Invalid XNB literal")?;
                result[output] = symbol as u8;
                output += 1;
                remaining -= 1;
                continue;
            }
            let primary = (symbol - 256) & 7;
            let mut count = 2 + primary;
            if primary == 7 {
                count += length_tree
                    .as_ref()
                    .ok_or_else(|| "Missing XNB length tree".to_string())?
                    .read(&mut bits)?;
            }
            let slot = (symbol - 256) >> 3;
            let distance = if slot < 3 {
                let value = recent[slot];
                recent[slot] = recent[0];
                recent[0] = value;
                value
            } else {
                let extra = if slot == 3 {
                    0u32
                } else {
                    ((slot >> 1) - 1) as u32
                };
                let base = if slot == 3 {
                    3u32
                } else {
                    (2 + (slot & 1) as u32) << extra
                };
                let offset = if extra >= 3 && aligned.is_some() {
                    (bits.read(extra - 3)? << 3) | aligned.as_ref().unwrap().read(&mut bits)? as u32
                } else {
                    bits.read(extra)?
                };
                let value = base as i32 - 2 + offset as i32;
                recent[2] = recent[1];
                recent[1] = recent[0];
                recent[0] = value;
                value
            };
            require(
                distance >= 1
                    && distance <= output.min(65_536) as i32
                    && count <= end - output
                    && count <= remaining,
                "Invalid XNB LZX match",
            )?;
            remaining -= count;
            for _ in 0..count {
                let source = output - distance as usize;
                result[output] = result[source];
                output += 1;
            }
        }
    }

    let trailing_ok = if position == bytes.len() {
        true
    } else {
        bytes.len() > position
            && bytes.len() - position == 5
            && bytes[position..].iter().all(|&byte| byte == 0)
    };
    require(trailing_ok, "Invalid XNB LZX trailer")?;

    // XNA's content pipeline may enable the Intel E8 transform even on textures.
    // Apply it after LZ decoding so back-references still see the encoded bytes.
    for (start, end) in intel_frames {
        let mut index = start;
        let limit = end.saturating_sub(10);
        while index < limit {
            if result[index] == 0xe8 {
                let address = i32::from_le_bytes([
                    result[index + 1],
                    result[index + 2],
                    result[index + 3],
                    result[index + 4],
                ]);
                let position_i32 = index as i32;
                if address >= -position_i32 && address < intel_size {
                    let adjusted = if address >= 0 {
                        address - position_i32
                    } else {
                        address + intel_size
                    };
                    result[index + 1..index + 5].copy_from_slice(&adjusted.to_le_bytes());
                }
                index += 5;
            } else {
                index += 1;
            }
        }
    }
    Ok(result)
}
