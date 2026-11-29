package com.personallibrary.model.decision;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/**
 * Wire-contract tests against local mocks of both decision vendors. The mocks live for the whole JVM on fixed
 * properties, so every subclass shares one Spring context. Both vendors have keys; a test that wants OpenAI to answer
 * says so with a model override.
 */
@ActiveProfiles(profiles = {}, inheritProfiles = false)
abstract class AbstractDecisionContractTest extends AbstractIntegrationTest {

    static final MockVendorServer TYPESAFE = new MockVendorServer();
    static final MockVendorServer OPENAI = new MockVendorServer();
    static final MockVendorServer ANTHROPIC = new MockVendorServer();
    static final Path PROMPTS = temporaryPrompts();

    private static Path temporaryPrompts() {
        try {
            return Files.createTempDirectory("pl-decision-contract-prompts");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void vendors(DynamicPropertyRegistry registry) {
        registry.add("personal-library.vendors.typesafe.api-key", () -> "test-typesafe-key");
        registry.add("personal-library.vendors.typesafe.base-url", TYPESAFE::baseUrl);
        registry.add("personal-library.vendors.openai.api-key", () -> "test-openai-key");
        registry.add("personal-library.vendors.openai.base-url", () -> OPENAI.baseUrl() + "/v1");
        registry.add("personal-library.vendors.anthropic.api-key", () -> "test-anthropic-key");
        registry.add("personal-library.vendors.anthropic.base-url", ANTHROPIC::baseUrl);
        // Embeddings go to OpenAI (the mock); a Voyage key from the developer's environment must not reach the real vendor.
        registry.add("personal-library.vendors.voyage.api-key", () -> "");
        registry.add("personal-library.prompts.directory", PROMPTS::toString);
    }
}
