package com.personallibrary.system;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The owner's settings.
 *
 * @param language the language explanations are written in, as the owner names it ("German", "Español", "de"); null:
 *                 none chosen, an explanation then follows the language of the question
 */
public record UserSettings(@Schema(nullable = true) String language) {
}
