package app.com.tmlpocket.feature.launcher.ui;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Optional, display-only phrase overrides. Never feed user-supplied translations to inference. */
final class WorkshopTermPack {
    static final String FILE = "workshop-terms-v1.tsv";
    private static final int MAX_TEXT = 2 * 1024 * 1024;
    private static final Pattern SPACE = Pattern.compile("[ \\t\\p{Zs}]+");
    private final List<String> languages = new ArrayList<>();
    private static final Pattern NUMBER = Pattern.compile("[+\\-]?\\d+(?:[.,]\\d+)?%?");
    private final Map<String, String[]> labels = new HashMap<>();
    private final Map<String, Map<String, String>> corrections = new HashMap<>();

    // Apply literal fixes to both fresh results and old journal entries. No regex from a ZIP.
    String correct(String lang, String source, String translation) {
        Map<String, String> rules = corrections.get(lang);
        if (rules == null || translation.equals(source)) return translation;
        for (Map.Entry<String, String> rule : rules.entrySet()) {
            if (!translation.contains(rule.getKey())) continue;
            String fixed = translation.replace(rule.getKey(), rule.getValue());
            if (WorkshopWords.checked(source, fixed, lang, false) != null) return fixed;
        }
        return translation;
    }

    private static String key(String s) {
        return SPACE.matcher(s.trim()).replaceAll(" ").toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('“', '"').replace('”', '"');
    }

    String lookup(String source, String lang) {
        int dest = languages.indexOf(lang);
        if (dest < 0 || source.length() > 420) return null;
        String k = key(source);
        String[] row = labels.get(k);
        if (row != null) return row[dest];
        if (k.endsWith(":") || k.endsWith("：")) {
            row = labels.get(k.substring(0, k.length() - 1).trim());
            if (row != null) return row[dest] + (lang.equals("zh") ? "：" : ":");
        }
        return null;
    }

    private static List<String> numbers(String value) {
        List<String> result = new ArrayList<>();
        java.util.regex.Matcher matcher = NUMBER.matcher(value);
        while (matcher.find()) result.add(matcher.group());
        return result;
    }

    // Header: language codes. Rows: localized names, then aliases. Corrections: @locale, old, new.
    private WorkshopTermPack(byte[] data) throws IOException {
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        int count = 0;
        BufferedReader lines = new BufferedReader(new StringReader(text));
        for (String line; (line = lines.readLine()) != null;) {
            if (line.isEmpty()) continue;
            if (line.length() > 4096 || ++count > 16001) throw new IOException("size");
            if (line.codePoints().anyMatch(c -> c != '\t' && (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)))
                throw new IOException("digest");
            String[] row = line.split("\\t", -1);
            if (languages.isEmpty()) {
                if (row.length < 2 || row.length > 32) throw new IOException("size");
                for (String code : row) {
                    if (!code.matches("[a-z]{2,3}(?:-[a-z0-9]{2,8})*") || languages.contains(code))
                        throw new IOException("digest");
                    languages.add(code);
                }
                continue;
            }
            if (row.length == 3 && row[0].startsWith("@")) {
                String lang = row[0].substring(1);
                if (!languages.contains(lang) || row[1].trim().length() < 3 || row[1].length() > 256 ||
                        row[2].trim().isEmpty() || row[2].length() > 256 || !numbers(row[1]).equals(numbers(row[2])))
                    throw new IOException("digest");
                Map<String, String> rules = corrections.computeIfAbsent(lang, k -> new LinkedHashMap<>());
                if (rules.size() >= 64 || rules.put(row[1], row[2]) != null) throw new IOException("size");
                continue;
            }
            if (row.length < languages.size() || row.length > languages.size() + 24) throw new IOException("size");
            List<String> expected = numbers(row[0]);
            for (String value : row) {
                String k = key(value);
                if (k.isEmpty() || value.length() > 420 || !numbers(value).equals(expected)) throw new IOException("digest");
                if (labels.size() >= 80000) throw new IOException("size");
                String[] old = labels.put(k, row);
                if (old != null && old != row) throw new IOException("digest");
            }
        }
        if (labels.isEmpty()) throw new IOException("size");
    }

    private static byte[] read(InputStream input, long length) throws IOException {
        if (length < 1 || length > MAX_TEXT) throw new IOException("size");
        byte[] data = new byte[(int)length];
        try (DataInputStream in = new DataInputStream(input)) {
            in.readFully(data);
            if (in.read() != -1) throw new IOException("size");
        }
        return data;
    }

    static WorkshopTermPack load(File dir) throws IOException {
        File file = new File(dir, FILE);
        if (!file.isFile()) return null;
        try (FileInputStream stream = new FileInputStream(file)) {
            return new WorkshopTermPack(read(stream, file.length()));
        }
    }

    static byte[] verified(ZipFile zip, ZipEntry entry) throws IOException {
        if (entry.getSize() <= 0 || entry.getSize() > MAX_TEXT || entry.getCompressedSize() > MAX_TEXT + 1024)
            throw new IOException("size");
        byte[] data = read(zip.getInputStream(entry), entry.getSize());
        CRC32 crc = new CRC32();
        crc.update(data);
        if (crc.getValue() != entry.getCrc()) throw new IOException("digest");
        new WorkshopTermPack(data); // Reject bad rows before the expensive model decode.
        return data;
    }
}
