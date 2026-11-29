package com.personallibrary.system.web;

import com.personallibrary.system.UserSettings;
import com.personallibrary.system.UserSettingsService;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class UserSettingsController {

    private final UserSettingsService settings;

    UserSettingsController(UserSettingsService settings) {
        this.settings = settings;
    }

    @Operation(summary = "The owner's settings")
    @GetMapping(path = "/api/settings", produces = MediaType.APPLICATION_JSON_VALUE)
    UserSettings get() {
        return settings.get();
    }

    @Operation(summary = "Changes the owner's settings",
            description = "Replaces them: a blank language clears it. 400 LANGUAGE_INVALID.")
    @PutMapping(path = "/api/settings", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    UserSettings put(@RequestBody UserSettings body) {
        return settings.update(body);
    }
}
