package app.com.tmlpocket.feature.launcher.ui;

import java.io.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Lossless Q4_K_M reader. Authenticate all layout and rANS tables before decoding. */
final class WorkshopQ4 {
    private static final int INDEX_SIZE = 5_821_419, WEIGHTS_SIZE = 1_044_979_963;
    private static final String INDEX_HASH = "a30566b5e665b5c1dfddda793fd1bc780fe13b286d2d40d9a8d3931409c90f5f";
    private static final int FRAME = 4096, LOWER = 1 << 22;
    private static final class Table {
        final byte[] symbol = new byte[4096];
        final int[] transition;
        Table(int symbols) { transition = new int[symbols]; }
    }
    private final Table[] tables = new Table[3072];
    private final byte[] bytes = new byte[INDEX_SIZE];
    private final DataInputStream index;
    private final ZipEntry weights;

    WorkshopQ4(ZipFile zip) throws Exception {
        ZipEntry meta = zip.getEntry("tml.index");
        weights = zip.getEntry("tml.weights");
        if (meta == null || weights == null || meta.getSize() != INDEX_SIZE ||
                weights.getMethod() != ZipEntry.STORED || weights.getSize() != WEIGHTS_SIZE ||
                weights.getCompressedSize() != WEIGHTS_SIZE) throw new IOException("size");
        try (DataInputStream in = new DataInputStream(zip.getInputStream(meta))) {
            in.readFully(bytes);
            if (in.read() != -1) throw new IOException("size");
        }
        WorkshopPack.verify(MessageDigest.getInstance("SHA-256").digest(bytes), INDEX_HASH);
        index = new DataInputStream(new ByteArrayInputStream(bytes));
        if (index.readInt() != 0x51413431) throw new IOException("digest");
        for (int id; (id = index.readUnsignedShort()) != 65535;) {
            int symbols = index.readUnsignedShort();
            Table t = tables[id] = new Table(symbols);
            int total = 0;
            for (int n = 0; n < symbols; ++n) {
                int v = index.readUnsignedByte(), count = index.readUnsignedShort();
                // One lookup for the byte value, frequency minus one and start slot.
                t.transition[n] = (v << 24) | ((count - 1) << 12) | total;
                Arrays.fill(t.symbol, total, total + count, (byte)n);
                total += count;
            }
            if (total != 4096) throw new IOException("digest");
        }
    }

    void unpack(ZipFile zip, OutputStream out) throws IOException {
        // Frames have independent rANS states. Only this thread touches the ZIP,
        // writes the model and updates its digest. Reuse slots in submission order.
        int workers = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        Frame[] slots = new Frame[workers + 1];
        int submitted = 0;
        try (DataInputStream in = new DataInputStream(zip.getInputStream(weights))) {
            for (int tensors = index.readInt(); tensors > 0; --tensors) {
                int raw = index.readInt();
                int offset = bytes.length - index.available();
                if (index.skipBytes(raw) != raw) throw new IOException("size");
                boolean q4 = index.readUnsignedShort() == 12;
                int width = index.readUnsignedShort();
                for (int left = index.readInt(); left > 0;) {
                    int n = Math.min(left, FRAME / width * width);
                    int slot = submitted++ % slots.length;
                    if (slots[slot] == null) slots[slot] = new Frame();
                    Frame task = slots[slot];
                    task.flushTo(out);
                    task.headerOffset = offset;
                    task.headerSize = raw;
                    raw = 0;
                    task.size = index.readInt();
                    if (task.size < 4 || task.size > task.frame.length) throw new IOException("size");
                    in.readFully(task.frame, 0, task.size);
                    task.result = pool.submit(() -> task.decode(n, width, q4));
                    left -= n;
                }
            }
            for (int i = Math.max(0, submitted - slots.length); i < submitted; i++) {
                slots[i % slots.length].flushTo(out);
            }
            if (index.read() != -1 || in.read() != -1) throw new IOException("size");
        } finally {
            pool.shutdownNow();
        }
    }

    private final class Frame {
        private final byte[] frame = new byte[FRAME * 224], output = new byte[FRAME * 210];
        private final long[] scales = new long[384];
        private int pos, size, x, headerOffset, headerSize;
        private Future<Integer> result;

        void flushTo(OutputStream out) throws IOException {
            if (result == null) return;
            try {
                int length = result.get();
                if (headerSize > 0) out.write(bytes, headerOffset, headerSize);
                out.write(output, 0, length);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException) throw (IOException)e.getCause();
                throw new IOException("decode", e.getCause());
            }
        }

        int decode(int n, int width, boolean q4) throws IOException {
            int stride = q4 ? 144 : 210;
            x = ((frame[0]&255)<<24) | ((frame[1]&255)<<16) | ((frame[2]&255)<<8) | (frame[3]&255);
            pos = 4;
            if (x < LOWER || x >= LOWER * 256) throw new IOException("digest");
            Arrays.fill(output, 0, n*stride, (byte)0);
            for (int row = 0; row < n*stride; row += stride*width) decodeRow(row, width, stride, q4);
            if (pos != size || x != LOWER) throw new IOException("digest");
            return n*stride;
        }

        private int get(Table t) throws IOException {
            if (t == null) throw new IOException("digest");
            int slot = x & 4095;
            int entry = t.transition[t.symbol[slot] & 255];
            x = (1 + ((entry >>> 12) & 4095)) * (x >>> 12) + slot - (entry & 4095);
            while (x < LOWER) {
                if (pos >= size) throw new IOException("digest");
                x = (x << 8) | (frame[pos++] & 255);
            }
            return entry >>> 24;
        }

        private int scale(int at) throws IOException {
            int h = (output[at]&255) | ((output[at+1]&127)<<8);
            if (h >= 14336) throw new IOException("digest");
            return h < 1024 ? h : (1024 + (h & 1023)) << ((h >> 10)-1);
        }

        private void decodeRow(int row, int width, int stride, boolean q4) throws IOException {
            int groups = q4 ? 8 : 16;
            long sum = 0;
            // Recover the exact packed superblock metadata before calculating row contexts.
            for (int i = 0, p = row; i < width; ++i, p += stride) {
                if (q4) {
                    for (int j=0; j<3; j++) output[p+j] = (byte)get(tables[j]);
                    output[p+3] = (byte)get(tables[2816+Math.min(63,output[p+1]&255)]);
                    int d = scale(p), minScale = Math.max(1,scale(p+2));
                    for (int g=0; g<8; g++) {
                        int s = get(tables[4]);
                        int expected = (int)Math.min(63L,15L*d*s/(2L*minScale));
                        int m = get(tables[2752+expected]);
                        if (g < 4) {
                            output[p+4+g] = (byte)s;
                            output[p+8+g] = (byte)m;
                        } else {
                            output[p+g] |= (byte)((s>>4)<<6);
                            output[p+4+g] |= (byte)((m>>4)<<6);
                            output[p+8+g] = (byte)((s&15) | (m<<4));
                        }
                        sum += scales[i*8+g] = (long)d*s;
                    }
                } else {
                    for (int j=0; j<18; j++) output[p+192+j] = (byte)get(tables[j<16 ? 6 : j-9]);
                    int d = scale(p+208);
                    for (int g=0; g<16; g++) sum += scales[i*16+g] = (long)d*Math.abs((int)output[p+192+g]);
                }
            }
            long mean = Math.max(1L, sum/(width*groups));
            for (int i=0, p=row; i<width; i++, p+=stride) {
                for (int g=0; g<groups; g++) {
                    long s = scales[i*groups+g];
                    int bin = Math.max(0, Math.min(15, (int)(s*16/mean)-8));
                    if (q4) {
                        int m = g<4 ? output[p+8+g]&63 : ((output[p+8+g]&255)>>4) | ((output[p+4+g]&192)>>2);
                        int z = Math.max(0, Math.min(39, (int)(4L*scale(p+2)*m/Math.max(1L,s))-10));
                        int id = 64+z*16+bin;
                        int lo = get(tables[40]), hi = get(tables[2624+bin]);
                        int at = p+16+(g/2)*32, shift = 4*(g%2);
                        for (int j=0; j<32; j++) {
                            int v = j==lo ? 0 : j==hi ? 15 : get(tables[id+(j<lo?640:0)+(j<hi?1280:0)]);
                            output[at+j] |= (byte)(v<<shift);
                        }
                    } else {
                        int peak = get(tables[2736+bin]);
                        int first = peak == 32 ? 16 : peak%16;
                        int id = 2640+bin+32*(peak/16);
                        int low = p+(g/8)*64+(g%4)*16, high = p+128+(g/8)*32+(g%2)*16;
                        int a = 4*((g/4)%2), b = 2*((g/2)%4);
                        for (int j=0; j<16; j++) {
                            int v = j==first ? peak/16 : get(tables[id+(j<first?16:0)]);
                            output[low+j] |= (byte)((v&15)<<a);
                            output[high+j] |= (byte)((v>>4)<<b);
                        }
                    }
                }
            }
        }
    }
}
