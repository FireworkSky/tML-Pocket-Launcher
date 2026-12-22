package app.com.tmlpocket.feature.launcher.ui;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Properties;

/** Language-specific parsing patterns, model prompts and terminology, not launcher UI labels. */
final class WorkshopLexicon {
    private static final Properties RULES = new Properties();

    static {
        try (InputStreamReader reader = new InputStreamReader(Objects.requireNonNull(
                WorkshopLexicon.class.getResourceAsStream("/i18n/workshop-zh.properties")), StandardCharsets.UTF_8)) {
            RULES.load(reader);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private WorkshopLexicon() {}

    static String get(String name) {
        return Objects.requireNonNull(RULES.getProperty(name), name);
    }
}
