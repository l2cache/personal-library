package com.personallibrary.knowledge.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.knowledge.PositionStances;
import com.personallibrary.model.StubDecider;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The offline answer of {@code knowledge/position-stance}: a pair is {@code conflicting} (0.9) unless a statement or a
 * passage of it contains {@code AGREEING}, {@code ALTERNATIVE} or {@code UNRELATED}, which the stance is then chosen
 * with (0.9); {@code UNSURE} gives {@code conflicting} with 0.4 (below the threshold) and {@code STANCEFAIL} makes the
 * decision refuse that pair.
 */
@Configuration
class StanceStubs {

    @Bean
    StubDecider positionStanceStubDecider() {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return PositionStances.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String text = question.text();
                    List<String> options = question.options();
                    if (text.contains("STANCEFAIL")) {
                        verdicts.put(question.key(), StubDecider.refuse("the stub refuses to judge this pair"));
                    } else if (text.contains("AGREEING")) {
                        verdicts.put(question.key(), StubDecider.choose(options, "agreeing", 0.9));
                    } else if (text.contains("ALTERNATIVE")) {
                        verdicts.put(question.key(), StubDecider.choose(options, "alternative", 0.9));
                    } else if (text.contains("UNRELATED")) {
                        verdicts.put(question.key(), StubDecider.choose(options, "unrelated", 0.9));
                    } else {
                        verdicts.put(question.key(), StubDecider.choose(options, "conflicting",
                                text.contains("UNSURE") ? 0.4 : 0.9));
                    }
                }
                return verdicts;
            }
        };
    }
}
