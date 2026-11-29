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
 * <p>The unit of comparison is the <em>author</em> ({@link Voice}): the books of the scope that have the same authors
 * are one voice, and a book with other authors is another voice. Every item of a voice cites passages of that voice's
 * books only; an item that could not keep such a citation is not in the result but in {@link #droppedItems}.
 *
 * @param outcome        {@code COMPARED} (at least two authors have passages), {@code ONE_SIDED} (one has), {@code NOTHING_FOUND}
 *                       (none has: nothing was generated)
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
public record Comparison(int version, Outcome outcome, @Schema(nullable = true) String topic,
        @Schema(nullable = true) TopicRelation topicRelation, @Schema(nullable = true) String relationNote,
        List<Voice> authors, List<ProposedDisagreement> disagreements,
        List<ProposedDisagreement> rejectedDisagreements, List<DroppedItem> droppedItems, Coverage coverage,
        Checks checks) {

    public static final int CURRENT_VERSION = 1;

    public Comparison {
        authors = List.copyOf(authors);
        disagreements = List.copyOf(disagreements);
        rejectedDisagreements = List.copyOf(rejectedDisagreements);
        droppedItems = List.copyOf(droppedItems);
    }

    public enum Outcome { COMPARED, ONE_SIDED, NOTHING_FOUND }

    public enum TopicRelation { SAME_TOPIC, RELATED, DIFFERENT_TOPICS }

    public enum Category { DEFINITION, ASSUMPTION, LIMITATION, POSITION }

    /** Whether the claim check judged the item supported by the passages it cites. */
    public enum Support {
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
    public record Voice(String key, String name, List<ComparedBook> books, int passageCount, boolean hasEvidence,
            List<Item> definitions, List<Item> assumptions, List<Item> limitations, List<Item> positions) {
        public Voice {
            books = List.copyOf(books);
            definitions = List.copyOf(definitions);
            assumptions = List.copyOf(assumptions);
            limitations = List.copyOf(limitations);
            positions = List.copyOf(positions);
        }

        public List<Item> items(Category category) {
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
    public record Item(String id, @Schema(nullable = true) String term, String text, List<String> labels,
            List<Integer> citations, Support support, @Schema(nullable = true) Double supportProbability) {
        public Item {
            labels = List.copyOf(labels);
            citations = List.copyOf(citations);
        }

        public Item withCitations(List<Integer> citations) {
            return new Item(id, term, text, labels, citations, support, supportProbability);
        }

        public Item withSupport(Support support, Double probability) {
            return new Item(id, term, text, labels, citations, support, probability);
        }
    }

    /** One side of a disagreement: an item of one author. */
    public record Side(String author, String authorName, String itemId, String text, List<Integer> citations) {
        public Side {
            citations = List.copyOf(citations);
        }
    }

    public enum Stance { CONFLICTING, ALTERNATIVE, AGREEING, UNRELATED }

    public enum RejectReason {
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
    public record ProposedDisagreement(String id, String topic, String summary, Side left, Side right,
            @Schema(nullable = true) Stance stance, @Schema(nullable = true) Double confidence,
            @Schema(nullable = true) RejectReason reason, @Schema(nullable = true) String problem) {
    }

    public enum DropReason {
        /** After the citations of other authors were removed the item cited no passage of its own author. */
        NO_OWN_CITATION,
        /** The item names no author of the comparison, or no text. */
        INVALID,
        /** More items than one category of one author may hold. */
        OVER_LIMIT,
        /** The repair pass removed it because the passages do not support it. */
        REMOVED_BY_REPAIR
    }

    /**
     * An item the model wrote that is not in the result.
     *
     * @param author  key of the author it was written for; null when it named none
     * @param labels  the labels it cited, as the model wrote them
     */
    public record DroppedItem(@Schema(nullable = true) String author, @Schema(nullable = true) Category category,
            String text, List<String> labels, DropReason reason) {
        public DroppedItem {
            labels = List.copyOf(labels);
        }
    }

    /**
     * Which authors of the scope are in the comparison.
     *
     * @param booksInScope        books the scope consults
     * @param authorsInScope      authors (voices) among the books listed by the scope
     * @param maxAuthors          the most authors one comparison holds
     * @param passagesPerAuthor   the most passages of one author's books the model is given
     * @param withoutEvidence     names of authors without relevant passages that are not shown as a column (at most {@value #LISTED_NAMES}); {@code withoutEvidenceCount} is the total
     * @param omitted             names of authors with passages that did not fit {@code maxAuthors}, weakest first omitted (at most {@value #LISTED_NAMES})
     */
    public record Coverage(int booksInScope, int authorsInScope, int maxAuthors, int passagesPerAuthor,
            List<String> withoutEvidence, int withoutEvidenceCount, List<String> omitted, int omittedCount) {
        public static final int LISTED_NAMES = 10;

        public Coverage {
            withoutEvidence = List.copyOf(withoutEvidence);
            omitted = List.copyOf(omitted);
        }
    }

    public enum CheckStatus {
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
    public record Checks(int foreignCitationsRemoved, int itemsDropped, int itemsOverLimit, CheckStatus claimCheck,
            int itemsChecked, int itemsFlaggedFirst, boolean repaired, int itemsUnsupported, int itemsUnchecked,
            @Schema(nullable = true) String claimCheckReason, int disagreementsProposed, int disagreementsMalformed,
            int disagreementsOverLimit, CheckStatus stanceCheck, @Schema(nullable = true) String stanceReason) {
    }
}
