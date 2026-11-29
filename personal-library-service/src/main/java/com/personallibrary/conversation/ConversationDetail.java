package com.personallibrary.conversation;

import java.util.List;

/**
 * A conversation with its whole message tree, oldest message first; each message carries its citations and the passages
 * it was given (without their text). The reader follows {@code parentId} from the active leaf to show a path.
 */
public record ConversationDetail(Conversation conversation, List<MessageView> messages) {

    public ConversationDetail {
        messages = List.copyOf(messages);
    }

    /** A message with what belongs to it. */
    public record MessageView(Message message, List<Citation> citations, List<PassageView> passages) {
        public MessageView {
            citations = List.copyOf(citations);
            passages = List.copyOf(passages);
        }
    }
}
