package com.personallibrary.conversation;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The structured result of a {@code COMPARE} answer: what each author says about the subject (definitions, assumptions,
 * limitations, positions), the disagreements between authors that were verified, and the ones that were not. Stored in
 * {@code message.structured} next to the rendered text ({@code message.content}) and the citations of the same answer
 * version; reopening a conversation shows it from stored data only.
 *
 * <p>The unit of comparison is the <em>author unit</em> of the catalog ({@code AuthorUnits}, {@link ComparedVoice}): the books of
 * the scope that have exactly the same authors are one voice, and a book with other authors (also a co-authored one) is
 * another voice. Every item of a voice cites passages of that voice's
 * books only; an item that could not keep such a citation is not in the result but in {@link #droppedItems}.
 *
 * @param outcome        see {@link ComparisonOutcome}
 * @param topic          the subject the passages were compared on, in the language of the answer; null when nothing was
 *                       compared
 * @param topicRelation  whether the authors' passages are about the same subject; null unless two authors were compared
 * @param relationNote   one sentence on how they relate, in the language of the answer; null when none
 * @param authors        the voices that are compared, those with passages first
 * @param disagreements  the proposed disagreements that the stance decision accepted as conflicting
 * @param rejectedDisagreements the proposals that were not accepted, each with the reason
 * @param droppedItems   items the model wrote that are not in the result, each with the reason
 * @param coverage       which authors of the scope are in the comparison and which are not
 * @param checks         what was checked by rule and by model decision, with the counts
 */
public record Comparison(int version, ComparisonOutcome outcome, @Schema(nullable = true) String topic,
        @Schema(nullable = true) ComparisonTopicRelation topicRelation, @Schema(nullable = true) String relationNote,
        List<ComparedVoice> authors, List<ComparedDisagreement> disagreements,
        List<ComparedDisagreement> rejectedDisagreements, List<ComparedDroppedItem> droppedItems, ComparisonCoverage coverage,
        ComparisonChecks checks) {

    public static final int CURRENT_VERSION = 1;

    public Comparison {
        authors = List.copyOf(authors);
        disagreements = List.copyOf(disagreements);
        rejectedDisagreements = List.copyOf(rejectedDisagreements);
        droppedItems = List.copyOf(droppedItems);
    }

    public enum ComparisonOutcome {
        /** At least two authors have statements: they are set side by side. */
        COMPARED,
        /** Only one author has passages on the question. */
        ONE_SIDED,
        /** Several authors have passages, but fewer than two yielded a statement that kept its citations. */
        INCOMPLETE,
        /** No author has a passage: nothing was generated. */
        NOTHING_FOUND
    }

    public enum ComparisonTopicRelation { SAME_TOPIC, RELATED, DIFFERENT_TOPICS }

    public enum ItemCategory { DEFINITION, ASSUMPTION, LIMITATION, POSITION }

    /** Whether the claim check judged the item supported by the passages it cites. */
    public enum ItemSupport {
        /** Strict mode: the cited passages (as the model was shown them) support the item. */
        SUPPORTED,
        /** Strict mode: the check doubts it after the repair pass; it stays visible and says so. */
        UNSUPPORTED,
        /** No check was made (not strict mode), or the check could not be made or gave no usable verdict. */
        NOT_CHECKED
    }

    public record ComparedBook(UUID id, String title) {
    }

    /**
     * One author (or the authors of a book) of the comparison.
     *
     * @param key         {@code A1}, {@code A2}, ...: how the model named it
     * @param name        the authors as the catalog names them, or the title of a book without authors
     * @param books       the books of the scope that belong to it and have passages in this answer, or, for an author
     *                    without passages, those of the scope
     * @param passageCount passages of its books the model was given
     * @param hasEvidence at least one passage was found
     */
    public record ComparedVoice(String key, String name, List<ComparedBook> books, int passageCount, boolean hasEvidence,
            List<ComparedItem> definitions, List<ComparedItem> assumptions, List<ComparedItem> limitations, List<ComparedItem> positions) {
        public ComparedVoice {
            books = List.copyOf(books);
            definitions = List.copyOf(definitions);
            assumptions = List.copyOf(assumptions);
            limitations = List.copyOf(limitations);
            positions = List.copyOf(positions);
        }

        /** At least one statement kept its citations. */
        public boolean hasItems() {
            return !definitions.isEmpty() || !assumptions.isEmpty() || !limitations.isEmpty() || !positions.isEmpty();
        }

        public List<ComparedItem> items(ItemCategory category) {
            return switch (category) {
                case DEFINITION -> definitions;
                case ASSUMPTION -> assumptions;
                case LIMITATION -> limitations;
                case POSITION -> positions;
            };
        }
    }

    /**
     * A claim about one author.
     *
     * @param id        {@code A1.d1}, {@code A1.p2}, ...: unique in the comparison
     * @param term      the term a definition defines; null for the other categories
     * @param labels    the passages it cites, all of its author's books
     * @param citations the ordinals of the citations of this answer made from those labels (what the reader opens)
     */
    public record ComparedItem(String id, @Schema(nullable = true) String term, String text, List<String> labels,
            List<Integer> citations, ItemSupport support, @Schema(nullable = true) Double supportProbability) {
        public ComparedItem {
            labels = List.copyOf(labels);
            citations = List.copyOf(citations);
        }

        public ComparedItem withCitations(List<Integer> citations) {
            return new ComparedItem(id, term, text, labels, citations, support, supportProbability);
        }

        public ComparedItem withSupport(ItemSupport support, Double probability) {
            return new ComparedItem(id, term, text, labels, citations, support, probability);
        }
    }

    /** One side of a disagreement: an item of one author. */
    public record ComparedSide(String author, String authorName, String itemId, String text, List<Integer> citations) {
        public ComparedSide {
            citations = List.copyOf(citations);
        }
    }

    public enum DisagreementStance { CONFLICTING, ALTERNATIVE, AGREEING, UNRELATED }

    public enum DisagreementRejectReason {
        /** The stance decision chose another stance with enough confidence. */
        OTHER_STANCE,
        /** The stance decision leaned to "conflicting" without enough confidence. */
        NOT_SURE,
        /** The stance decision could not be made for this pair (vendor failure, refusal, invalid answer). */
        NOT_VERIFIED,
        /** A side was not supported by its passages in the claim check, so it cannot carry a disagreement. */
        SIDE_UNSUPPORTED
    }

    /**
     * A disagreement the model proposed between two authors.
     *
     * @param id         {@code D1}, ...
     * @param topic      what the two disagree about, in the language of the answer
     * @param summary    one sentence on the point of disagreement, in the language of the answer
     * @param stance     what the stance decision chose; null when it was not made
     * @param confidence the decision's confidence in that stance; null when it was not made
     * @param reason     why it is rejected; null for an accepted disagreement
     * @param problem    why the decision could not be made ({@code NOT_VERIFIED}); null otherwise
     */
    public record ComparedDisagreement(String id, String topic, String summary, ComparedSide left, ComparedSide right,
            @Schema(nullable = true) DisagreementStance stance, @Schema(nullable = true) Double confidence,
            @Schema(nullable = true) DisagreementRejectReason reason, @Schema(nullable = true) String problem) {
    }

    public enum ItemDropReason {
        /** After the citations of other authors were removed the item cited no passage of its own author. */
        NO_OWN_CITATION,
        /** The item names no author of the comparison: the {@code detail} of the dropped item says what it wrote. */
        UNKNOWN_AUTHOR,
        /** The item has no text. */
        EMPTY_TEXT,
        /** Written by an earlier version of the service for either of the two reasons above; no longer produced. */
        INVALID,
        /** More items than one category of one author may hold. */
        OVER_LIMIT,
        /** The repair pass removed it because the passages do not support it. */
        REMOVED_BY_REPAIR,
        /** The text repeats another item of the same author and category. */
        DUPLICATE
    }

    /**
     * An item the model wrote that is not in the result.
     *
     * @param author  key of the author it was written for; null when it named none
     * @param labels  the labels it cited, as the model wrote them
     * @param detail  what is wrong in the reason's terms (the author the model named, the labels that are no passage of the
     *                question); null when the reason says it all
     */
    public record ComparedDroppedItem(@Schema(nullable = true) String author, @Schema(nullable = true) ItemCategory category,
            String text, List<String> labels, ItemDropReason reason, @Schema(nullable = true) String detail) {
        public ComparedDroppedItem {
            labels = List.copyOf(labels);
        }

        public ComparedDroppedItem(String author, ItemCategory category, String text, List<String> labels,
                ItemDropReason reason) {
            this(author, category, text, labels, reason, null);
        }

        /** True when the item was dropped for the shape of the model's answer and not for what its passages say. */
        public boolean structural() {
            return reason == ItemDropReason.UNKNOWN_AUTHOR || reason == ItemDropReason.EMPTY_TEXT
                    || reason == ItemDropReason.INVALID;
        }
    }

    /**
     * Which authors of the scope are in the comparison.
     *
     * @param booksInScope        books the scope consults
     * @param authorsInScope      author units among all the books the scope consults
     * @param maxAuthors          the most authors one comparison holds
     * @param passagesPerAuthor   the most passages of one author's books the model is given
     * @param withoutEvidence     names of author units without relevant passages that are not shown as a column (at most {@value #LISTED_NAMES}); {@code withoutEvidenceCount} is the total
     * @param omitted             names of authors with passages that did not fit {@code maxAuthors}, weakest first omitted (at most {@value #LISTED_NAMES})
     */
    public record ComparisonCoverage(int booksInScope, int authorsInScope, int maxAuthors, int passagesPerAuthor,
            List<String> withoutEvidence, int withoutEvidenceCount, List<String> omitted, int omittedCount) {
        public static final int LISTED_NAMES = 10;

        public ComparisonCoverage {
            withoutEvidence = List.copyOf(withoutEvidence);
            omitted = List.copyOf(omitted);
        }
    }

    public enum ComparisonCheckStatus {
        /** Made and usable. */
        DONE,
        /** Could not be made (vendor failure, no usable verdict): {@code reason} says why; nothing is claimed about what was not checked. */
        UNAVAILABLE,
        /** Not made: nothing to check, or the grounding mode makes no claim check. */
        SKIPPED
    }

    /**
     * What was checked.
     *
     * @param foreignCitationsRemoved labels of another author's books removed from items by rule
     * @param itemsDropped            items not in the result ({@link #droppedItems})
     * @param itemsOverLimit          items beyond the per-category limit that were left out (also listed as dropped)
     * @param claimCheck              strict mode: the claim check of every item against the passages it cites
     * @param itemsChecked            items put to the claim check
     * @param itemsFlaggedFirst       items flagged by the first check
     * @param repaired                a repair pass was made
     * @param itemsUnsupported        items still flagged after the repair pass (shown as unsupported)
     * @param itemsUnchecked          items without a usable verdict
     * @param claimCheckReason        why the claim check could not be made; null otherwise
     * @param disagreementsProposed   disagreements the model proposed and that were well formed
     * @param disagreementsMalformed  proposals that named an unknown item or two items of one author
     * @param disagreementsOverLimit  proposals beyond the limit that were not verified
     * @param stanceCheck             the stance decision over the proposals
     * @param stanceReason            why it could not be made; null otherwise
     */
    public record ComparisonChecks(int foreignCitationsRemoved, int itemsDropped, int itemsOverLimit, ComparisonCheckStatus claimCheck,
            int itemsChecked, int itemsFlaggedFirst, boolean repaired, int itemsUnsupported, int itemsUnchecked,
            @Schema(nullable = true) String claimCheckReason, int disagreementsProposed, int disagreementsMalformed,
            int disagreementsOverLimit, ComparisonCheckStatus stanceCheck, @Schema(nullable = true) String stanceReason) {
    }
}
