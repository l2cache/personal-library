package com.personallibrary.model.internal;

import org.springframework.stereotype.Component;

import com.personallibrary.model.StubResponder;

/** Stub answer of {@code system/ping}: the requested word. */
@Component
class PingStubResponder implements StubResponder {

    @Override
    public String promptId() {
        return "system/ping";
    }

    @Override
    public String respond(Request request) {
        return String.valueOf(request.variables().get("word"));
    }
}
