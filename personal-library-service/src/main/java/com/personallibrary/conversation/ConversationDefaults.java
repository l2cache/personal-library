package com.personallibrary.conversation;

import java.util.List;

/**
 * What a conversation does when its settings leave something out, as the running application has it: the grounding mode,
 * whether the relevance filter runs in each mode, and the model each intent answers with (the model of its prompt file).
 *
 * @param grounding the grounding mode of a conversation that names none
 */
public record ConversationDefaults(GroundingMode grounding, List<GroundingDefault> groundings,
        List<IntentModel> models) {

    public ConversationDefaults {
        groundings = List.copyOf(groundings);
        models = List.copyOf(models);
    }

    /** @param relevanceFilter whether the relevance filter runs in this mode unless the conversation says otherwise */
    public record GroundingDefault(GroundingMode mode, boolean relevanceFilter) {
    }

    /** The model an intent answers with when the conversation selects none. */
    public record IntentModel(Intent intent, String vendor, String model) {
    }
}
