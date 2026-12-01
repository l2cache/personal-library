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

/** The counterpart of {@link VendorAvailabilityIT}: the TypeSafe key is back, the substitution is gone. */
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=placeholder-a",
        "personal-library.vendors.openai.api-key=placeholder-o",
        "personal-library.vendors.typesafe.api-key=placeholder-t",
        "personal-library.vendors.voyage.api-key=placeholder-v" })
class VendorAvailabilityRestoredIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Test
    void withTheKeyRestoredTypeSafeAnswersAgain() throws Exception {
        mvc.perform(get("/api/models")).andExpect(status().isOk())
                .andExpect(jsonPath("$.substitutions[?(@.vendor=='typesafe')].active").value(false))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].vendor").value("typesafe"))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].substituted").value(false));
    }
}
