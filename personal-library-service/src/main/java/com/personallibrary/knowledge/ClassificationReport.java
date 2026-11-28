package com.personallibrary.knowledge;

import java.util.List;
import java.util.UUID;

/**
 * What the last classification run of a book found and decided, for the owner who asks why a tag or a category is
 * there. The call ids lead to the call log.
 *
 * @param proposals the labels the generation proposed and what became of each
 * @param tags      the tags the run assigned
 * @param tagsAsked how many tags the applicability decision was asked about (the vocabulary and the new labels)
 */
public record ClassificationReport(List<ProposalOutcome> proposals, List<TagOutcome> tags, int tagsAsked,
        CategoryOutcome category, Calls calls) {

    /**
     * @param outcome {@code EXISTING} (the same as a tag the vocabulary has, by name or by the decision), {@code NEW}
     *                (a label the vocabulary lacks), {@code OWNER_HAS_IT} (the owner attached that tag already),
     *                {@code REJECTED} (the owner removed that tag from this book), {@code CAPPED} (more new labels
     *                than one book may introduce)
     * @param tag     the name of the tag it was mapped to; for {@code NEW} the label itself
     */
    public record ProposalOutcome(String label, String description, String outcome, String tag) {
    }

    /** @param isNew the run introduced the label to the vocabulary */
    public record TagOutcome(String name, double probability, boolean isNew) {
    }

    /**
     * @param state        {@code ASSIGNED}, {@code NONE} (no category fits), {@code NO_TAXONOMY} (the owner has no
     *                     categories yet) or {@code OWNER_CATEGORISED} (the owner put the book in a category, so the
     *                     model leaves categories alone)
     * @param category     the top-level category assigned, null when none
     * @param subcategory  the subcategory assigned, null when none
     * @param probability  the confidence of the most specific assignment
     * @param suggestion   the path proposed to the owner (one or two names), empty when none
     */
    public record CategoryOutcome(String state, String category, String subcategory, Double probability,
            List<String> suggestion) {
    }

    /** The calls that decided, null where the step did not need a call or its answer was reused. */
    public record Calls(UUID propose, UUID canonical, UUID applies, UUID category, UUID subcategory) {
    }
}
