package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class TagMatchTest {

    @Test
    void theseAreTheSameTag() {
        List<List<String>> same = List.of(
                List.of("domain-driven design", "Domain driven design"),
                List.of("Domain Driven Design.", "domain driven design"),
                List.of("domain_driven_design", "domain driven design"),
                List.of("Domain driven design (DDD)", "DDD"),
                List.of("Domain driven design (DDD)", "domain-driven design"),
                List.of("machine learning!", "Machine  Learning"),
                List.of("Test/driven development", "test driven development"),
                List.of("Café", "cafe"));
        for (List<String> pair : same) {
            assertThat(TagMatch.same(pair.get(0), pair.get(1))).as(pair.toString()).isTrue();
        }
    }

    @Test
    void theseAreNot() {
        List<List<String>> different = List.of(
                List.of("C", "C++"),
                List.of("C++", "C#"),
                List.of("C", "C#"),
                List.of(".NET", "NET"),
                List.of("domain driven design", "domain design"),
                List.of("Java", "JavaScript"));
        for (List<String> pair : different) {
            assertThat(TagMatch.same(pair.get(0), pair.get(1))).as(pair.toString()).isFalse();
        }
    }
}
