package com.personallibrary.system;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Reads and changes the owner's settings (one row, {@code user_settings}). */
@Service
public class UserSettingsService implements com.personallibrary.model.RoleSwitches {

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

    private static String column(com.personallibrary.model.ModelRole role) {
        return switch (role) {
            case GENERATION -> "generation";
            case CLASSIFICATION -> "classification";
            default -> throw new IllegalArgumentException("The " + role.key() + " role has no runtime switch");
        };
    }

    /** The owner's runtime switch of the role; empty when none is set (or the role has none). */
    @Override
    public java.util.Optional<com.personallibrary.model.ModelProperties.Choice> runtime(
            com.personallibrary.model.ModelRole role) {
        if (role != com.personallibrary.model.ModelRole.GENERATION
                && role != com.personallibrary.model.ModelRole.CLASSIFICATION) {
            return java.util.Optional.empty();
        }
        String c = column(role);
        return jdbc.sql("SELECT " + c + "_vendor, " + c + "_model FROM user_settings WHERE id = 1")
                .query((rs, n) -> rs.getString(1) == null ? null
                        : new com.personallibrary.model.ModelProperties.Choice(rs.getString(1), rs.getString(2)))
                .list().stream().filter(java.util.Objects::nonNull).findFirst();
    }

    /** Sets the switch of a role (validated by the caller); a null choice clears it. */
    public void setRoleSwitch(com.personallibrary.model.ModelRole role,
            com.personallibrary.model.ModelProperties.Choice choice) {
        String c = column(role);
        jdbc.sql("UPDATE user_settings SET " + c + "_vendor = :vendor, " + c + "_model = :model, updated_at = now()"
                + " WHERE id = 1").param("vendor", choice == null ? null : choice.vendor())
                .param("model", choice == null ? null : choice.model()).update();
    }
}
