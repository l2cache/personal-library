package com.personallibrary.model;

import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Stub answers of the prompts the model-layer tests create in temporary prompt directories. */
@Configuration
class TestResponders {

    private static StubResponder responder(String id, java.util.function.Function<StubResponder.Request, String> fn) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return id;
            }

            @Override
            public String respond(Request request) {
                return fn.apply(request);
            }
        };
    }

    /** Answers with the rendered user message, so tests can see which prompt body was used. */
    @Bean
    StubResponder echoResponder() {
        return responder("test/echo", StubResponder.Request::user);
    }

    @Bean
    StubResponder hotResponder() {
        return responder("test/hot", StubResponder.Request::user);
    }

    @Bean
    StubResponder structuredResponder() {
        return responder("test/structured", r -> "{\"answer\":\"" + r.variables().get("question") + "\"}");
    }

    @Bean
    StubResponder txnResponder() {
        return responder("test/txn", StubResponder.Request::user);
    }

    /** Valid JSON that does not satisfy the schema of its prompt. */
    @Bean
    StubResponder wrongShapeResponder() {
        return responder("test/wrongshape", r -> "{\"answer\":5}");
    }

    @Bean
    StubResponder badJsonResponder() {
        return responder("test/badjson", r -> "not json");
    }

    /** Calls the first tool with a fixed argument and answers with its result. */
    @Bean
    StubResponder toolResponder() {
        return responder("test/tools", r -> r.tools().get(0).handler().apply("{\"q\":\"x\"}"));
    }

    /** Calls the first tool with an argument that holds the JSON escape of U+0000. */
    @Bean
    StubResponder nulToolResponder() {
        return responder("test/nultools", r -> r.tools().get(0).handler().apply("{\"q\":\"x\\u0000y\"}"));
    }

}
