package com.personallibrary.conversation;

import com.personallibrary.conversation.internal.ConversationStore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** An answer that was being written when the application stopped never finishes: at startup it is marked as failed. */
@Component
class InterruptedAnswers implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(InterruptedAnswers.class);

    private final ConversationStore store;

    InterruptedAnswers(ConversationStore store) {
        this.store = store;
    }

    @Override
    public void run(ApplicationArguments args) {
        int failed = store.failInterrupted();
        if (failed > 0) {
            log.warn("{} answer(s) were interrupted by a restart and are marked as failed", failed);
        }
    }
}
