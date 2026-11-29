package com.personallibrary.system;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Reads and changes the owner's settings (one row, {@code user_settings}). */
@Service
public class UserSettingsService {

    /** Longest language name accepted (characters). */
    public static final int MAX_LANGUAGE_CHARS = 40;

    private final JdbcClient jdbc;

    UserSettingsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UserSettings get() {
        return new UserSettings(jdbc.sql("SELECT language FROM user_settings WHERE id = 1").query(String.class)
                .optional().orElse(null));
    }

    /**
     * The language as it is stored: stripped, null when blank.
     *
     * @throws ApiException {@code LANGUAGE_INVALID} (400): longer than {@value #MAX_LANGUAGE_CHARS} characters, or not a
     *                      name (letters, spaces, hyphens, apostrophes and underscores and digits only)
     */
    public static String normaliseLanguage(String raw) {
        String language = raw == null ? null : raw.strip();
        if (language != null && language.isEmpty()) {
            return null;
        }
        if (language != null && (language.length() > MAX_LANGUAGE_CHARS
                || !language.matches("[\\p{L}\\p{M}\\p{N} '\\-_]+"))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LANGUAGE_INVALID", "The language is a name such as \"German\""
                    + " or a tag such as \"de\", at most " + MAX_LANGUAGE_CHARS + " characters");
        }
        return language;
    }

    /** Replaces the settings. A blank language clears it. */
    public UserSettings update(UserSettings settings) {
        String language = normaliseLanguage(settings == null ? null : settings.language());
        jdbc.sql("""
                INSERT INTO user_settings (id, language) VALUES (1, :language)
                ON CONFLICT (id) DO UPDATE SET language = EXCLUDED.language, updated_at = now()""")
                .param("language", language).update();
        return new UserSettings(language);
    }
}
