package com.personallibrary.model;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;

/**
 * The substitution follows the key: without {@code PL_TYPESAFE_API_KEY} the decisions are answered by OpenAI and the
 * overview says so (the restored key is in VendorAvailabilityRestoredIT).
 */
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=placeholder-a",
        "personal-library.vendors.openai.api-key=placeholder-o",
        "personal-library.vendors.typesafe.api-key=",
        "personal-library.vendors.voyage.api-key=placeholder-v" })
class VendorAvailabilityIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Test
    void withoutTheTypeSafeKeyOpenAiAnswersAndTheSubstitutionIsShown() throws Exception {
        mvc.perform(get("/api/models")).andExpect(status().isOk())
                .andExpect(jsonPath("$.substitutions[?(@.vendor=='typesafe')].active").value(true))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].requestedVendor").value("typesafe"))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].vendor").value("openai"))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].substituted").value(true))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].substitutionReason")
                        .value("no API key for typesafe"));
    }
}
