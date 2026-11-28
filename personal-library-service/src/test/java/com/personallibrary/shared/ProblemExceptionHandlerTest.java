package com.personallibrary.shared;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exercises the problem+json handler with a throwaway controller in a standalone MockMvc, so the controller is not
 * part of the application context (and not of the OpenAPI document).
 */
class ProblemExceptionHandlerTest {

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ThrowingController())
                .setControllerAdvice(new ProblemExceptionHandler())
                .build();
    }

    @Test
    void apiExceptionUsesItsStatusCodeAndMessage() throws Exception {
        mvc.perform(get("/boom/api"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UPLOAD_TOO_LARGE"))
                .andExpect(jsonPath("$.detail").value("File is too large"))
                .andExpect(jsonPath("$.status").value(422));
    }

    @Test
    void unexpectedExceptionIs500WithoutLeakingTheMessage() throws Exception {
        mvc.perform(get("/boom/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"))
                .andExpect(jsonPath("$.detail").value("Unexpected server error"))
                .andExpect(content().string(Matchers.not(Matchers.containsString("secret internal detail"))));
    }

    @Test
    void oversizedMultipartIsUploadTooLarge() throws Exception {
        mvc.perform(get("/boom/multipart"))
                .andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UPLOAD_TOO_LARGE"));
    }

    @RestController
    static class ThrowingController {

        @GetMapping("/boom/api")
        String api() {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "UPLOAD_TOO_LARGE", "File is too large");
        }

        @GetMapping("/boom/multipart")
        String multipart() {
            throw new org.springframework.web.multipart.MaxUploadSizeExceededException(1024);
        }

        @GetMapping("/boom/unexpected")
        String unexpected() {
            throw new IllegalStateException("secret internal detail");
        }
    }
}