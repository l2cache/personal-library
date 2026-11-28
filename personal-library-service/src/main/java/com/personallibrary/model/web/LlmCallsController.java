package com.personallibrary.model.web;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.internal.LlmCallLog;

/** Read access to the call log. */
@RestController
@RequestMapping(path = "/api/llm-calls", produces = MediaType.APPLICATION_JSON_VALUE)
class LlmCallsController {

    private final LlmCallLog log;

    LlmCallsController(LlmCallLog log) {
        this.log = log;
    }

    @GetMapping
    LlmCallLog.LlmCallPage list(@RequestParam(required = false) String purpose, @RequestParam(required = false) String prompt,
            @RequestParam(required = false) String role, @RequestParam(required = false) String vendor,
            @RequestParam(required = false) String model, @RequestParam(required = false) UUID book,
            @RequestParam(required = false) UUID conversation, @RequestParam(required = false) UUID trace,
            @RequestParam(required = false) String status, @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        int bounded = Math.max(1, Math.min(limit, 200));
        return log.list(new LlmCallLog.LlmCallFilter(blank(purpose), blank(prompt), blank(role), blank(vendor),
                blank(model), book, conversation, trace, blank(status), from, to), bounded, Math.max(0, offset));
    }

    @GetMapping("/{id}")
    LlmCallLog.LlmCallDetail get(@PathVariable UUID id) {
        return log.find(id).orElseThrow(
                () -> new ModelException(HttpStatus.NOT_FOUND, "LLM_CALL_NOT_FOUND", "No such model call"));
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
