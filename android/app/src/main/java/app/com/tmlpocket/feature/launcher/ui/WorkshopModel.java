package app.com.tmlpocket.feature.launcher.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Owned exclusively by the translation worker. UTF-8 bytes avoid JNI's modified UTF-8 for emoji. */
final class WorkshopModel implements AutoCloseable {
    static { System.loadLibrary("workshop_hy"); }
    private static native long openNative(byte[] path);
    private static native byte[] inferNative(long handle, byte[] source, BooleanSupplier cancelled);
    private static native void closeNative(long handle);
    private long handle;

    WorkshopModel(File dir) {
        WorkshopPack pack = WorkshopPack.installed(dir);
        if (pack == null) throw new IllegalStateException("model");
        handle = openNative(pack.model(dir).getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        if (handle == 0) throw new IllegalStateException("model");
    }

    String infer(String source, String target, BooleanSupplier cancelled) {
        return infer(source, target, false, "", cancelled);
    }

    String infer(String source, String target, boolean title, String context, BooleanSupplier cancelled) {
        if (handle == 0) throw new IllegalStateException("closed");
        if (cancelled.getAsBoolean()) throw new CancellationException();
        String language;
        switch (target) {
            case "zh": language="Simplified Chinese"; break;
            case "ru": language="Russian"; break;
            case "es": language="Spanish"; break;
            case "pt": language="Portuguese"; break;
            default: language="English";
        }
        String prompt = target.equals("zh")
            ? WorkshopTerms.prompt(source, title, context)
            : "Translate the following " + (title ? "game mod title" : "game mod text") + " into " + language + ", keeping numbers and line breaks. Output only the translation.\n\n";
        byte[] result = inferNative(handle, (prompt+source).getBytes(StandardCharsets.UTF_8), cancelled);
        if (cancelled.getAsBoolean()) throw new CancellationException();
        if (result == null) return source;
        String text = new String(result,StandardCharsets.UTF_8).trim();
        return text.isEmpty() || text.indexOf('\uFFFD')>=0 ? source : text;
    }

    @Override public void close() {
        if (handle != 0) closeNative(handle);
        handle = 0;
    }
}
