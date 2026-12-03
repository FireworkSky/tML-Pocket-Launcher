/**
 * Compact zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1–9).
 * Supports up to 230 UTF-8 bytes and renders as a crisp inline SVG path.
 */

interface VersionSpec {
  version: number;
  blocks: number;
  dataPerBlock: number;
  ecPerBlock: number;
  align: readonly number[];
}

const VERSIONS: readonly VersionSpec[] = [
  { version: 1, blocks: 1, dataPerBlock: 19, ecPerBlock: 7, align: [] },
  { version: 2, blocks: 1, dataPerBlock: 34, ecPerBlock: 10, align: [6, 18] },
  { version: 3, blocks: 1, dataPerBlock: 55, ecPerBlock: 15, align: [6, 22] },
  { version: 4, blocks: 1, dataPerBlock: 80, ecPerBlock: 20, align: [6, 26] },
  { version: 5, blocks: 1, dataPerBlock: 108, ecPerBlock: 26, align: [6, 30] },
  { version: 6, blocks: 2, dataPerBlock: 68, ecPerBlock: 18, align: [6, 34] },
  { version: 7, blocks: 2, dataPerBlock: 78, ecPerBlock: 20, align: [6, 22, 38] },
  { version: 8, blocks: 2, dataPerBlock: 97, ecPerBlock: 24, align: [6, 24, 42] },
  { version: 9, blocks: 2, dataPerBlock: 116, ecPerBlock: 30, align: [6, 26, 46] },
];

// Version info bitstrings for versions 7..9 (BCH(18,6)).
const VERSION_INFO: Record<number, number> = {
  7: 0x07c94,
  8: 0x085bc,
  9: 0x09a99,
};

// Format info for ECC Level L (01) + Mask 0 (000) after XOR with 0x5412.
const FORMAT_INFO_L_MASK0 = 0x77c4;

const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
}

function gfMul(a: number, b: number): number {
  return a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function rsGenerator(degree: number): Uint8Array {
  let poly = new Uint8Array([1]);
  for (let i = 0; i < degree; i++) {
    const next = new Uint8Array(poly.length + 1);
    const factor = GF_EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}

function rsRemainder(data: Uint8Array, ecLen: number): Uint8Array {
  const gen = rsGenerator(ecLen);
  const rem = new Uint8Array(ecLen);
  for (let i = 0; i < data.length; i++) {
    const factor = data[i] ^ rem[0];
    rem.copyWithin(0, 1);
    rem[ecLen - 1] = 0;
    if (factor !== 0) {
      for (let j = 0; j < ecLen; j++) rem[j] ^= gfMul(gen[j + 1], factor);
    }
  }
  return rem;
}

export interface QrMatrix {
  size: number;
  modules: Uint8Array;
}

export function encodeQrMatrix(text: string): QrMatrix | null {
  const payload = new TextEncoder().encode(text);
  // Byte mode header (4 bits) + 8-bit length + payload bytes <= totalDataCodewords
  const spec = VERSIONS.find((v) => payload.length + 2 <= v.blocks * v.dataPerBlock);
  if (!spec) return null;

  const totalData = spec.blocks * spec.dataPerBlock;
  const bits: number[] = [];
  const pushBits = (val: number, count: number) => {
    for (let i = count - 1; i >= 0; i--) bits.push((val >>> i) & 1);
  };
  pushBits(0b0100, 4); // Byte mode
  pushBits(payload.length, 8);
  for (const b of payload) pushBits(b, 8);
  pushBits(0, Math.min(4, totalData * 8 - bits.length));
  while (bits.length % 8 !== 0) bits.push(0);

  const dataBytes = new Uint8Array(totalData);
  for (let i = 0; i < bits.length / 8; i++) {
    let v = 0;
    for (let b = 0; b < 8; b++) v = (v << 1) | bits[i * 8 + b];
    dataBytes[i] = v;
  }
  const padCycle = [0xec, 0x11];
  for (let i = bits.length / 8, p = 0; i < totalData; i++, p ^= 1) {
    dataBytes[i] = padCycle[p];
  }

  const dataBlocks: Uint8Array[] = [];
  const ecBlocks: Uint8Array[] = [];
  for (let b = 0; b < spec.blocks; b++) {
    const slice = dataBytes.subarray(b * spec.dataPerBlock, (b + 1) * spec.dataPerBlock);
    dataBlocks.push(slice);
    ecBlocks.push(rsRemainder(slice, spec.ecPerBlock));
  }

  const codewords: number[] = [];
  for (let i = 0; i < spec.dataPerBlock; i++) {
    for (const blk of dataBlocks) codewords.push(blk[i]);
  }
  for (let i = 0; i < spec.ecPerBlock; i++) {
    for (const blk of ecBlocks) codewords.push(blk[i]);
  }

  const size = 17 + 4 * spec.version;
  const modules = new Uint8Array(size * size);
  const isFunc = new Uint8Array(size * size);
  const setFunc = (r: number, c: number, dark: boolean) => {
    if (r < 0 || c < 0 || r >= size || c >= size) return;
    modules[r * size + c] = dark ? 1 : 0;
    isFunc[r * size + c] = 1;
  };

  // Finder patterns + separators
  const drawFinder = (top: number, left: number) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const dist = Math.max(Math.abs(dr - 3), Math.abs(dc - 3));
        setFunc(top + dr, left + dc, dist !== 2 && dist !== 4);
      }
    }
  };
  drawFinder(0, 0);
  drawFinder(0, size - 7);
  drawFinder(size - 7, 0);

  // Timing patterns
  for (let i = 8; i < size - 8; i++) {
    setFunc(6, i, i % 2 === 0);
    setFunc(i, 6, i % 2 === 0);
  }

  // Alignment patterns
  for (const r of spec.align) {
    for (const c of spec.align) {
      if (isFunc[r * size + c]) continue;
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          setFunc(r + dr, c + dc, Math.max(Math.abs(dr), Math.abs(dc)) !== 1);
        }
      }
    }
  }

  // Reserve & write format info (Level L, Mask 0)
  for (let i = 0; i <= 5; i++) setFunc(8, i, ((FORMAT_INFO_L_MASK0 >>> (14 - i)) & 1) === 1);
  setFunc(8, 7, ((FORMAT_INFO_L_MASK0 >>> 8) & 1) === 1);
  setFunc(8, 8, ((FORMAT_INFO_L_MASK0 >>> 7) & 1) === 1);
  setFunc(7, 8, ((FORMAT_INFO_L_MASK0 >>> 6) & 1) === 1);
  for (let i = 9; i < 15; i++) setFunc(14 - i, 8, ((FORMAT_INFO_L_MASK0 >>> (14 - i)) & 1) === 1);
  for (let i = 0; i < 8; i++) setFunc(8, size - 1 - i, ((FORMAT_INFO_L_MASK0 >>> i) & 1) === 1);
  for (let i = 8; i < 15; i++) setFunc(size - 15 + i, 8, ((FORMAT_INFO_L_MASK0 >>> i) & 1) === 1);
  setFunc(size - 8, 8, true); // Dark module

  // Version info for versions 7..9
  if (spec.version >= 7) {
    const vbits = VERSION_INFO[spec.version];
    for (let i = 0; i < 18; i++) {
      const bit = ((vbits >>> i) & 1) === 1;
      const a = size - 11 + (i % 3);
      const b = Math.floor(i / 3);
      setFunc(a, b, bit);
      setFunc(b, a, bit);
    }
  }

  // Place data bits in zigzag columns with Mask 0 ((r + c) % 2 === 0)
  let bitIdx = 0;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    const upward = ((right + 1) & 2) === 0;
    for (let vert = 0; vert < size; vert++) {
      const r = upward ? size - 1 - vert : vert;
      for (let j = 0; j < 2; j++) {
        const c = right - j;
        if (isFunc[r * size + c]) continue;
        const cw = codewords[bitIdx >>> 3] ?? 0;
        const bit = ((cw >>> (7 - (bitIdx & 7))) & 1) === 1;
        bitIdx++;
        modules[r * size + c] = (bit !== ((r + c) % 2 === 0)) ? 1 : 0;
      }
    }
  }

  return { size, modules };
}

export function qrMatrixToSvgPath(matrix: QrMatrix, quietZone = 4): string {
  const parts: string[] = [];
  const { size, modules } = matrix;
  for (let r = 0; r < size; r++) {
    for (let c = 0; c < size; c++) {
      if (modules[r * size + c]) {
        parts.push(`M${c + quietZone},${r + quietZone}h1v1h-1z`);
      }
    }
  }
  return parts.join('');
}
