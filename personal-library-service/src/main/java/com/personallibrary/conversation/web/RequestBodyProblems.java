package com.personallibrary.conversation.web;

import java.util.Map;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.exc.InvalidFormatException;

/**
 * A setting that fails its own validation while the body is read (an invalid retrieval setting, a scope without books,
 * a value that is none of an enum's) is reported with the code of what it belongs to, not as a malformed body.
 */
@RestControllerAdvice(assignableTypes = {ConversationController.class, AnswerController.class})
class RequestBodyProblems {

    private static final Map<String, String> ENUM_CODES = Map.of("grounding", "CONVERSATION_SETTINGS_INVALID",
            "effort", "MODEL_SELECTION_INVALID", "intent", "INTENT_INVALID", "mode", "RETRIEVAL_SETTINGS_INVALID",
            "kind", "SCOPE_INVALID");

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException e) {
        Throwable cause = e;
        while (cause != null && !(cause instanceof ApiException)) {
            cause = cause.getCause();
        }
        ApiException problem = cause instanceof ApiException api ? api : null;
        if (problem == null) {
            for (Throwable c = e; c != null; c = c.getCause()) {
                if (c instanceof InvalidFormatException invalid && !invalid.getPath().isEmpty()) {
                    String property = invalid.getPath().get(invalid.getPath().size() - 1).getPropertyName();
                    String code = ENUM_CODES.get(property);
                    if (code != null) {
                        problem = new ApiException(HttpStatus.BAD_REQUEST, code,
                                "\"" + invalid.getValue() + "\" is not a known value of " + property);
                    }
                    break;
                }
            }
        }
        ProblemDetail detail;
        if (problem != null) {
            detail = ProblemDetail.forStatusAndDetail(problem.status(), problem.getMessage());
            detail.setProperty("code", problem.code());
        } else {
            detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                    "The request body is not valid JSON of the expected shape");
            detail.setProperty("code", HttpStatus.BAD_REQUEST.name());
        }
        return ResponseEntity.status(detail.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(detail);
    }
}
