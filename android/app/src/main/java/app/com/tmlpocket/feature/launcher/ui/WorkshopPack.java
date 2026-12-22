package app.com.tmlpocket.feature.launcher.ui;

import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** Only the losslessly packed HY-MT1.5-1.8B Q4 five-language bundle can be imported. */
enum WorkshopPack {
    Q4_K_M;
    private static final long SIZE = 1_133_080_512L;
    private static final String HASH = "4383ac0c3c8e476de98ff979c2a3f069f8c4fb385e7860cf2d28da896cc477c7";
    File model(File dir) { return new File(dir, "HY-MT1.5-1.8B-Q4_K_M.gguf"); }

    static WorkshopPack installed(File dir) {
        return Q4_K_M.model(dir).length() == SIZE && new File(dir, WorkshopGlossary.FILE).length() == WorkshopGlossary.SIZE ? Q4_K_M : null;
    }

    static void verify(byte[] digest, String expected) throws IOException {
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest) hex.append(Integer.toHexString((b & 255) | 256).substring(1));
        if (!expected.contentEquals(hex)) throw new IOException("digest");
    }

    static WorkshopPack copy(File source, File staging, IntConsumer progress) throws Exception {
        if (!source.getName().toLowerCase(Locale.ROOT).endsWith(".zip") || source.length() > SIZE) throw new IOException("size");
        try (ZipFile zip = new ZipFile(source)) {
            ZipEntry glossary = zip.getEntry(WorkshopGlossary.FILE);
            ZipEntry terms = zip.getEntry(WorkshopTermPack.FILE);
            if (zip.size() != (terms == null ? 5 : 6) || glossary == null || glossary.getSize() != WorkshopGlossary.SIZE ||
                    zip.getEntry("License.txt") == null || zip.getEntry("Notice.txt") == null) throw new IOException("size");
            byte[] data;
            try (InputStream in = zip.getInputStream(glossary)) { data = WorkshopGlossary.verified(in); }
            byte[] extra = terms == null ? null : WorkshopTermPack.verified(zip, terms);
            WorkshopQ4 decoder = new WorkshopQ4(zip);
            if (staging.getParentFile().getUsableSpace() <= SIZE + 100_000_000L) throw new IOException("space");
            if (!staging.mkdir()) throw new IOException("staging");
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            // Write straight to the inactive slot. Never create an intermediate unpacked ZIP.
            try (FileOutputStream file = new FileOutputStream(Q4_K_M.model(staging))) {
                decoder.unpack(zip, new FilterOutputStream(file) {
                    long written;
                    int last;
                    @Override public void write(byte[] bytes, int at, int length) throws IOException {
                        written += length;
                        if (written > SIZE) throw new IOException("size");
                        hash.update(bytes, at, length);
                        out.write(bytes, at, length);
                        int percent = (int)(written * 100 / SIZE);
                        if (percent >= last + 5) { progress.accept(percent); last = percent; }
                    }
                });
                verify(hash.digest(), HASH);
                file.getFD().sync();
            }
            try (FileOutputStream out = new FileOutputStream(new File(staging, WorkshopGlossary.FILE))) {
                out.write(data);
                out.getFD().sync();
            }
            if (extra != null) {
                try (FileOutputStream out = new FileOutputStream(new File(staging, WorkshopTermPack.FILE))) {
                    out.write(extra);
                    out.getFD().sync();
                }
            }
            return Q4_K_M;
        } catch (ZipException | EOFException e) { throw new IOException("digest", e); }
    }

    // Only retire the private files made by the previous installer, never users' shared downloads.
    static void removeLegacy(File root) {
        for (String name:new String[]{"opus-a","opus-b"}) {
            File dir=new File(root,name);
            if(!dir.isDirectory()) continue;
            for(String file:new String[]{"NOTICE.txt","LICENSE.txt","vocab.bin","encoder_model.onnx","decoder_model_merged.onnx"})
                new File(dir,file).delete();
            dir.delete();
        }
    }
}
