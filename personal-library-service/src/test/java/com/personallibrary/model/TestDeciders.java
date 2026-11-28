package com.personallibrary.model;

import java.util.Map;
import java.util.function.Function;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Scripted stub deciders of the decision files that model-layer tests create in temporary prompt directories. */
@Configuration
class TestDeciders {

    /** What {@code test/scripted} answers; set by the test, questions it leaves out fall back to the stub's text scoring. */
    static volatile Function<StubDecider.Request, Map<String, StubDecider.Verdict>> script = r -> Map.of();

    @Bean
    StubDecider scriptedDecider() {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return "test/scripted";
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                return script.apply(request);
            }
        };
    }

    /** Always says yes with probability 0.6, so a threshold edit alone flips acceptance. */
    @Bean
    StubDecider hotDecider() {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return "test/hot-decision";
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                return Map.of("ok", StubDecider.yes(0.6));
            }
        };
    }
}
