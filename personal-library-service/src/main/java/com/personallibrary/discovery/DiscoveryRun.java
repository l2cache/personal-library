package com.personallibrary.discovery;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.conversation.Citation;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A discovery query with its result, as it was stored. Exactly one of {@code subjectBooks}, {@code prerequisites} and
 * {@code nextReads} and {@code approaches} is set, the one of {@code kind} ({@code SUBJECT_BOOKS}, {@code PREREQUISITES},
 * {@code NEXT_READS}, {@code ALTERNATIVES}, {@code CONFLICTS}; the last two share {@code approaches}); all are
 * null when the stored result could not be read ({@code notes} then holds {@code RESULT_UNREADABLE}). Every statement of
 * the result that rests on a passage names it by the ordinal of an entry of {@code citations}.
 *
 * @param coverage       which books the query could use and which not, as they were when it ran
 * @param notes          what the reader needs to know to read the result: why it is empty, what was left out, what is partial
 * @param promptVersions the versions of the prompt files the query used (empty without a generation call)
 * @param traceId        ties the model calls of the query in the call log
 */
public record DiscoveryRun(UUID id, String kind, String question, Instant createdAt, DiscoveryCoverage coverage,
        List<DiscoveryNote> notes, @Schema(nullable = true) SubjectBooksResult subjectBooks,
        @Schema(nullable = true) PrerequisitesResult prerequisites, @Schema(nullable = true) NextReadsResult nextReads,
        @Schema(nullable = true) ApproachesResult approaches, List<Citation> citations, Map<String, Integer> promptVersions, @Schema(nullable = true) UUID traceId) {

    public static final String SUBJECT_BOOKS = "SUBJECT_BOOKS";
    public static final String PREREQUISITES = "PREREQUISITES";
    public static final String NEXT_READS = "NEXT_READS";
    public static final String ALTERNATIVES = "ALTERNATIVES";
    public static final String CONFLICTS = "CONFLICTS";

    public DiscoveryRun {
        notes = List.copyOf(notes);
        citations = List.copyOf(citations);
        promptVersions = Map.copyOf(promptVersions);
    }

    /** A line of the list of runs. */
    public record DiscoveryRunLine(UUID id, String kind, String question, Instant createdAt) {
    }

    /** What the reader should know about a result. {@code code} is stable; {@code message} is a sentence. */
    public record DiscoveryNote(String code, String message) {
    }

    /**
     * A book as discovery sees it. {@code partial} is true when the book was read only in part for the knowledge graph
     * ({@code gaps} parts could not be read, {@code skipped} parts were left unread of {@code parts}): what the result says
     * about the book may be incomplete.
     *
     * @param readingStatus the owner's reading status
     */
    public record DiscoveryBook(UUID id, String title, List<String> authors, boolean partial, int gaps, int skipped, int parts,
            String readingStatus) {
        public DiscoveryBook {
            authors = List.copyOf(authors);
        }
    }

    /**
     * A book that cannot be used and why.
     *
     * @param reason in words: still being indexed, or its concepts and overlaps are not computed yet
     */
    public record UnusableBook(UUID id, String title, List<String> authors, String reason) {
        public UnusableBook {
            authors = List.copyOf(authors);
        }
    }

    /**
     * @param libraryBooks the books of the catalog
     * @param readyBooks   books ready for discovery on their current text, the only ones a query uses
     * @param partialBooks of those, books that were read only in part
     * @param notReady     books that are not ready, at most {@value #LISTED}; {@code notReadyCount} counts all
     */
    public record DiscoveryCoverage(int libraryBooks, int readyBooks, int partialBooks, int notReadyCount,
            List<UnusableBook> notReady) {
        public static final int LISTED = 20;

        public DiscoveryCoverage {
            notReady = List.copyOf(notReady);
        }
    }

    /**
     * What discovery can use at the moment, for a screen to explain an empty result before a question is asked.
     *
     * @param readyBooks     the first 100 books a query uses, in the order they became ready ({@code coverage.readyBooks}
     *                       counts all of them)
     * @param concepts       concepts of the knowledge graph that the ready books speak of
     * @param sharedConcepts of those, concepts that at least two ready books speak of: the links between books
     */
    public record DiscoveryOverview(DiscoveryCoverage coverage, List<DiscoveryNote> notes, List<DiscoveryBook> readyBooks,
            int concepts, int sharedConcepts) {
        public DiscoveryOverview {
            notes = List.copyOf(notes);
            readyBooks = List.copyOf(readyBooks);
        }
    }

    /** A concept that a text was matched to: {@code how} is {@code NAME}, {@code ALIAS} or {@code SIMILAR} (near in meaning). */
    public record MatchedConcept(UUID id, String name, String how, double similarity, int books, int mentions) {
    }

    /** A place in a book where an author speaks of a concept; {@code readerPath} opens the reader there. */
    public record ConceptPlace(DiscoveryBook book, String sectionTitle, String headingPath, int pdfPage, String kind,
            String statement, @Schema(nullable = true) String readerPath) {
    }

    // ----------------------------------------------------------------------------------------------- subject books

    /**
     * @param books           the books that speak of the subject, best first
     * @param withoutEvidence ready books with nothing on it, at most 50
     */
    public record SubjectBooksResult(String subject, List<MatchedConcept> concepts, List<SubjectBook> books,
            List<DiscoveryBook> withoutEvidence) {
        public SubjectBooksResult {
            concepts = List.copyOf(concepts);
            books = List.copyOf(books);
            withoutEvidence = List.copyOf(withoutEvidence);
        }
    }

    /**
     * One book of the ranking.
     *
     * @param score           0 to 1: 0.7 of the relevance of its best passages and 0.3 of how much it speaks of the matched
     *                        concepts
     * @param passages        passages that bear on the subject (judged relevant by the relevance decision, or ranked by
     *                        the search when that could not run)
     * @param bestRelevance   probability of the best passage, null when no passage was judged
     * @param conceptMentions mentions of the matched concepts in the book
     * @param citations       ordinals of the run's citations that are this book's top passages
     * @param places          where the matched concepts are spoken of in the book, at most 3
     */
    public record SubjectBook(DiscoveryBook book, int rank, double score, int passages,
            @Schema(nullable = true) Double bestRelevance, int conceptMentions, List<String> matchedConcepts,
            List<Integer> citations, List<ConceptPlace> places) {
        public SubjectBook {
            matchedConcepts = List.copyOf(matchedConcepts);
            citations = List.copyOf(citations);
            places = List.copyOf(places);
        }
    }

    // ------------------------------------------------------------------------------------------------ prerequisites

    /**
     * @param targets           the concepts the topic was matched to
     * @param steps             what must be understood first, nearest first
     * @param targetPlaces      where the topic itself is explained
     * @param overview          one or two sentences on the order, from the synthesis; null without one
     * @param overviewCitations ordinals of its citations
     * @param overviewSupport   the claim check of the overview (see {@link PrerequisiteStep#support})
     * @param synthesis         {@code DONE}, {@code NONE} (nothing to synthesise: the books state no prerequisite) or
     *                          {@code UNAVAILABLE} (the model could not be asked; {@code synthesisProblem} says why)
     * @param overviewStatus    {@code WRITTEN}; {@code NOT_NEEDED} (a single prerequisite has no order to describe, none is
     *                          asked for); {@code NOT_SUPPORTED} (the passages did not support an order, or the model gave none);
     *                          {@code NONE} (no synthesis)
     */
    public record PrerequisitesResult(String topic, List<MatchedConcept> targets, List<PrerequisiteStep> steps,
            List<ConceptPlace> targetPlaces, @Schema(nullable = true) String overview, List<Integer> overviewCitations,
            String overviewSupport, String synthesis, @Schema(nullable = true) String synthesisProblem,
            String overviewStatus) {
        public PrerequisitesResult {
            targets = List.copyOf(targets);
            steps = List.copyOf(steps);
            targetPlaces = List.copyOf(targetPlaces);
            overviewCitations = List.copyOf(overviewCitations);
        }
    }

    /**
     * A concept to understand before another.
     *
     * @param depth       1: needed for the topic itself; 2: needed for a concept of depth 1; and so on
     * @param requiredFor the concept this one is a prerequisite of
     * @param statedBy    the books whose authors state the relation
     * @param readIn      where books explain the concept, at most 3
     * @param explanation why it is needed, from the synthesis; null when there is none the passages support
     * @param citations   ordinals of the citations of the explanation
     * @param support     claim check of the explanation: {@code SUPPORTED}, {@code UNSUPPORTED} (the passages it cites do
     *                    not support it; it is shown marked), {@code UNCHECKED} (no verdict) or {@code NONE}
     */
    public record PrerequisiteStep(UUID conceptId, String concept, int depth, String requiredFor,
            List<DiscoveryBook> statedBy, List<ConceptPlace> readIn, @Schema(nullable = true) String explanation,
            List<Integer> citations, String support) {
        public PrerequisiteStep {
            statedBy = List.copyOf(statedBy);
            readIn = List.copyOf(readIn);
            citations = List.copyOf(citations);
        }
    }

    // --------------------------------------------------------------------------------------------------- next reads

    /**
     * @param reads      books to read next, best first
     * @param excluded   ready books left out because the owner finished them, at most 50
     * @param candidates ready books that are not finished
     * @param withoutEvidence candidates considered and left out because no passage of them bears on the question and none
     *                   speaks of a concept it is about, at most 50
     * @param withoutEvidenceTotal how many candidates have none ({@code withoutEvidence} lists the first 50)
     * @param notShown   candidates with evidence that ranked below the limit
     */
    public record NextReadsResult(String question, List<NextRead> reads, List<DiscoveryBook> excluded, int candidates,
            List<DiscoveryBook> withoutEvidence, int withoutEvidenceTotal, int notShown) {
        public NextReadsResult {
            reads = List.copyOf(reads);
            excluded = List.copyOf(excluded);
            withoutEvidence = withoutEvidence == null ? List.of() : List.copyOf(withoutEvidence);
        }
    }

    /**
     * @param reason   why this book, tied to the question, from the synthesis; null when there is none the passages support
     * @param basis    what the ranking rests on, in words
     * @param cautions what to keep in mind, in words (for example that much of it overlaps a book already finished)
     * @param support  as {@link PrerequisiteStep#support} for the reason
     * @param reasonStatus {@code WRITTEN}; {@code NO_PASSAGE} (no passage of the book bears on the question, it is listed for
     *                 the concepts it speaks of, so no reason could be written); {@code NOT_WRITTEN} (the model wrote none the
     *                 passages support); {@code SYNTHESIS_UNAVAILABLE} (the model could not be asked)
     */
    public record NextRead(DiscoveryBook book, int rank, double score, @Schema(nullable = true) String reason,
            List<String> basis, List<String> cautions, List<Integer> citations, String support, String reasonStatus) {
        public NextRead {
            basis = List.copyOf(basis);
            cautions = List.copyOf(cautions);
            citations = List.copyOf(citations);
        }
    }

    // ----------------------------------------------------------------------------------------------- concept chapters

    /** The sections of the books that speak of one concept, book by book. */
    public record ConceptChapters(UUID id, String name, @Schema(nullable = true) String description, List<String> aliases,
            List<ChaptersOfBook> books, List<UnusableBook> notReady, List<DiscoveryNote> notes) {
        public ConceptChapters {
            aliases = List.copyOf(aliases);
            books = List.copyOf(books);
            notReady = List.copyOf(notReady);
            notes = List.copyOf(notes);
        }
    }

    public record ChaptersOfBook(DiscoveryBook book, int mentions, List<ChapterMention> chapters) {
        public ChaptersOfBook {
            chapters = List.copyOf(chapters);
        }
    }

    /**
     * A section that speaks of the concept, in the book's reading order.
     *
     * @param statement  what the author says there, from the strongest mention ({@code DEFINES} first)
     * @param readerPath opens the reader at that mention
     */
    public record ChapterMention(@Schema(nullable = true) UUID sectionId, String title, String headingPath, int pdfPage,
            int mentions, List<String> kinds, String statement, @Schema(nullable = true) String readerPath) {
        public ChapterMention {
            kinds = List.copyOf(kinds);
        }
    }

    // ------------------------------------------------------------------------------------- alternatives and conflicts

    /** A voice of the comparison: the books of one author unit (one author or the same set of co-authors). */
    public record Voice(String name, List<DiscoveryBook> books) {
        public Voice {
            books = List.copyOf(books);
        }
    }

    /**
     * What one voice holds in a pair.
     *
     * @param statement   what the author says about the concept at that place, as the knowledge graph has it (the extractor's
     *                    words, not checked again)
     * @param position    the position in the words of the synthesis, written from the passage and checked against it; null
     *                    when none the passage supports was written (the statement above is then all there is)
     * @param assumptions what the author takes for granted or conditions the position on, checked like the position
     * @param citations   ordinals of the citations of the position
     * @param support     claim check of the position as {@link PrerequisiteStep#support}
     * @param readerPath  opens the reader at the place of the statement
     */
    public record ApproachSide(Voice voice, DiscoveryBook book, String kind, String statement,
            @Schema(nullable = true) String position, List<Assumption> assumptions, List<Integer> citations, String support,
            @Schema(nullable = true) String readerPath) {
        public ApproachSide {
            assumptions = List.copyOf(assumptions);
            citations = List.copyOf(citations);
        }
    }

    public record Assumption(String text, List<Integer> citations, String support) {
        public Assumption {
            citations = List.copyOf(citations);
        }
    }

    /**
     * Two voices on one concept that the stance decision confirmed as the relation asked for.
     *
     * @param concept    the concept both speak of
     * @param title      what the pair is about, from the synthesis; null without one
     * @param confidence of the stance decision
     * @param sides      one per voice
     */
    public record ApproachItem(UUID conceptId, String concept, @Schema(nullable = true) String title, double confidence,
            List<ApproachSide> sides) {
        public ApproachItem {
            sides = List.copyOf(sides);
        }
    }

    /**
     * A pair that was considered and is not in the result.
     *
     * @param stance   what the decision chose; null when it gave no answer
     * @param reason   {@code OTHER_STANCE} (judged something else with confidence), {@code NOT_SURE} (below the threshold) or
     *                 {@code NOT_VERIFIED} (the decision could not be made: never counted as an answer)
     */
    public record RejectedPair(String concept, String leftVoice, String leftStatement, String rightVoice,
            String rightStatement, @Schema(nullable = true) String stance, @Schema(nullable = true) Double confidence,
            String reason) {
    }

    /**
     * @param relation      {@code CONFLICTING} (the conflicts of a topic) or {@code ALTERNATIVE} (alternative solutions)
     * @param voices        the voices of the ready books (at most 20 named)
     * @param pairsFound    candidate pairs of statements of two voices on the same concept
     * @param pairsJudged   pairs the stance decision was asked about
     * @param items         the pairs the decision confirmed with enough confidence as {@code relation}
     * @param rejected      the other judged pairs, at most 20
     * @param synthesis     {@code DONE}, {@code NONE} (no pair was confirmed: nothing to write) or {@code UNAVAILABLE} (the
     *                      model could not be asked; the items then carry the graph's statements only)
     */
    public record ApproachesResult(String topic, String relation, List<MatchedConcept> concepts, List<Voice> voices,
            int pairsFound, int pairsJudged, List<ApproachItem> items, List<RejectedPair> rejected, String synthesis,
            @Schema(nullable = true) String synthesisProblem) {
        public ApproachesResult {
            concepts = List.copyOf(concepts);
            voices = List.copyOf(voices);
            items = List.copyOf(items);
            rejected = List.copyOf(rejected);
        }
    }

    // --------------------------------------------------------------------------------------------------------- overlap

    public record OverlapBook(UUID id, String title, List<String> authors, boolean ready) {
        public OverlapBook {
            authors = List.copyOf(authors);
        }
    }

    /**
     * A passage of one side of a section pair.
     *
     * @param text a text within the book's excerpt policy; null when the policy permits none
     */
    public record OverlapPassage(@Schema(nullable = true) String text, String headingPath, int pdfPage,
            @Schema(nullable = true) String printedPage, String readerPath) {
    }

    public record OverlapSample(OverlapPassage a, OverlapPassage b, double similarity) {
    }

    public record OverlapSection(com.personallibrary.knowledge.BookOverlaps.OverlapSide a,
            com.personallibrary.knowledge.BookOverlaps.OverlapSide b, String level, double score, double similarity,
            String topic, @Schema(nullable = true) UUID topicConceptId, List<OverlapSample> samples) {
        public OverlapSection {
            samples = List.copyOf(samples);
        }
    }

    /** A topic two books share: the sections under one label. */
    public record OverlapTopic(String topic, @Schema(nullable = true) UUID conceptId, int sectionPairs, String level) {
    }

    /**
     * What two books share. {@code compared} is false when a book is not ready for discovery: the overlap of the pair has not
     * been worked out and nothing is said about it.
     *
     * @param score   the larger of the two shares of text that lies in overlapping sections; null when not compared
     * @param sharedA the share of book A's text in the overlapping sections; {@code sharedB} the same for B
     */
    public record BookPairOverlap(OverlapBook a, OverlapBook b, boolean compared, @Schema(nullable = true) Double score,
            double sharedA, double sharedB, List<OverlapTopic> topics, List<OverlapSection> sections,
            List<DiscoveryNote> notes) {
        public BookPairOverlap {
            topics = List.copyOf(topics);
            sections = List.copyOf(sections);
            notes = List.copyOf(notes);
        }
    }

    // ------------------------------------------------------------------------------------------------------- related

    /**
     * Why a book is related. {@code kind}: {@code OVERLAP}, {@code SHARED_CONCEPTS}, {@code REFERS_TO} (this book refers to
     * it), {@code REFERRED_BY} (it refers to this book), {@code SAME_AUTHOR}, {@code SAME_CATEGORY}; {@code text} says it
     * in a sentence.
     */
    public record RelatedReason(String kind, String text) {
    }

    /** @param score orders the list only: the sum of the weights of the reasons; it is not a measure */
    public record RelatedBook(UUID id, String title, List<String> authors, boolean ready, double score,
            List<RelatedReason> reasons) {
        public RelatedBook {
            authors = List.copyOf(authors);
            reasons = List.copyOf(reasons);
        }
    }

    /**
     * @param discoveryReady whether this book is ready for discovery; when it is not, only authors and categories relate books
     */
    public record RelatedBooks(UUID bookId, boolean discoveryReady, List<RelatedBook> related, List<DiscoveryNote> notes) {
        public RelatedBooks {
            related = List.copyOf(related);
            notes = List.copyOf(notes);
        }
    }
}
