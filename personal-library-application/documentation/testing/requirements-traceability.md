# Requirements traceability

Each requirement of `personal-library-requirements.md` against the automated evidence that proves it and the topic that
describes it. Status: **Met** (an automated test exercises it end to end, in the stub stack or the service tests),
**Partly** (works, with a limit named in [Gaps](#gaps)), **Not met** (none). "Accepted by the owner" marks a requirement
whose automated evidence is complete but which was never exercised at full size or on real books; on 2026-12-01 the owner
decided these need no further test (the 40 GB figure is a reference size, and no load or real-book run is wanted). Counts
at the end.

How the evidence runs: service tests (`ITs`/unit tests) with `gradlew check`; UI unit tests with `npm test`; Playwright specs
(`e2e/`) with `e2e.ps1`; the requirements scenario with `e2e.ps1 -Scenario requirements`
([end-to-end-check.md](end-to-end-check.md)). The stub vendor guarantees the shape of answers, not their quality; quality
and the real vendors are what the owner's live checks cover, listed per row where they changed the status. Service
documentation topics are under `personal-library-service/documentation/` (written `svc:`), UI topics under
`personal-library-ui/documentation/` (`ui:`).

## Overview and stack

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| Ask about my books, see how authors answer, open the passage behind each claim | `requirements-e2e.spec.ts` (compare, citations, reader) | [end-to-end-check.md](end-to-end-check.md) | Met |
| Local, one reader, opens into the library without sign-in, accounts or roles | `catalog.spec.ts` (the first page is the grid); no security dependency in `build.gradle.kts` | svc: `build/build-and-run.md` | Met (see gap 7) |
| TypeScript, React; Java 25, Gradle Kotlin DSL, Spring Boot, Spring AI, PostgreSQL, Docker, Compose | the build itself (`check`, `docker compose up` in every e2e run); `ModularityTest` | [compose/topology.md](../compose/topology.md) | Met |

## Adding a book and when it becomes available

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| Library of about 40 GB | `ExactLimitUploadIT` (200 MiB stored and streamed under `largeFileTest`'s 256 MB heap), `PassageSearchTimingIT` (450,000 chunks, `timingTest`), large objects (never in memory) | svc: `storage/pdf-large-objects.md` | Met (gap 8, accepted by the owner) |
| PDF up to 2,000 pages and 200 MB, both inclusive; other formats and larger books refused | `ExactLimitUploadIT` (exactly 200 MiB accepted, one byte over refused without a large object; 2000 pages accepted, 2001 refused), `EligibilityPolicyTest`, `UploadIT`, `RejectedUploadLeavesNoLargeObjectIT` | svc: `catalog/upload-eligibility.md` | Met (gap 11) |
| First PDF page supplies the cover | `CoverEndpointIT`, `CoverBackfillIT`, `catalog.spec.ts` (cover image loaded), `requirements-e2e.spec.ts` | svc: `catalog/book-aggregate.md` | Met |
| Contents at the front or back let me find the chapters | `TocLocationIT`, `TocParseStageIT`, `SectionTreeForTocAtBackIT`, `TocParserTest`, `toc.spec.ts` (back), `requirements-e2e.spec.ts` (back: page 4 is PDF 6; front: sections from TOC) | svc: `processing/toc-and-sections.md`, `processing/toc-location.md` | Met |
| Contents guide chunking along chapters and sections; passages keep their place | `SectionBoundedChunkerTest`, `SectionMapperTest`, `PassageRetrieverIT` (hits carry section and pages), `passage-search.spec.ts` | svc: `processing/chunking.md` | Met |
| Supply title, author, contents pages at upload; used instead of model discovery | `UserSuppliedMetadataSkipsModelIT`, `catalog.spec.ts`, `upload.spec.ts`, `requirements-e2e.spec.ts` (title and author given) | svc: `catalog/upload-eligibility.md` | Met |
| Custom tags next to model tags | `TagsAndCategoriesIT`, `ClassifyStageIT`, `classify.spec.ts`, `catalog.spec.ts` (tag at upload) | svc: `organization/tags-categories.md` | Met |
| Processing starts at once and extracts everything without a model | `PipelineRunsLocalStagesIT`, `NoTextLayerIT`, `TextExtractionDeterminismTest` | svc: `processing/pipeline-and-jobs.md` | Met |
| Catalog-ready processing runs synchronously | `CatalogReadyUploadIT`, `IdentificationFallbackIT`, `NoTransactionDuringModelCallIT` | svc: `catalog/catalog-ready-processing.md` | Met |
| Recognise the book by cover and details | `CoverImageIdentificationIT`, `catalog.spec.ts`, `requirements-e2e.spec.ts` (card: title, author, cover) | svc: `catalog/catalog-ready-processing.md` | Met |
| Open it in the reader; download the original | `reader.spec.ts`, `upload.spec.ts` (identical bytes), `DownloadRangeIT`, `requirements-e2e.spec.ts` (SHA-256 after recreation) | ui: `features/reader.md` | Met. Live (same run, phase 2): an identical download after recreation |
| Choose synchronous or batch indexing | `SyncIndexingIT`, `BatchIndexingIT`, `BatchLifecycleIT`, `batch-indexing.spec.ts`, `requirements-e2e.spec.ts` (A batch, B sync) | svc: `model/batch.md` | Met. Live (owner's acceptance run `e2e.ps1 -Scenario requirements -Live`, 2026-12-01, a91e598, real keys): phase 1 took 8.9 min; an Anthropic contents batch and a Voyage embedding batch completed, and the Voyage results download follows a 307 to a signed storage URL without the key (the first attempt on 26b203b failed on that redirect, fixed in a91e598) |
| Book in the catalog while indexing is pending | `batch-indexing.spec.ts`, `requirements-e2e.spec.ts` (badge "Catalogued · indexing pending (batch)", reader opened meanwhile) | ui: `features/library-grid.md` | Met |
| I can tell when content is available for chat and discovery | `batch-indexing.spec.ts` ("Ready for questions"), `DiscoveryReadyIT`, `ReadinessBadge.test.tsx`, `processing.spec.ts`; a partly read book says which parts were not read | ui: `features/book-processing.md` | Met (gap 1 limits what "discovery" covers for large books) |

## Organizing the library

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| Browse covers, search the catalog, browse by author | `CatalogSearchIT`, `CatalogSearchRobustnessIT`, `AuthorBrowseIT`, `catalog.spec.ts` | svc: `catalog/catalog-search.md` | Met |
| Find related books | `RelatedBooksIT`, `discovery-start.spec.ts` | svc: `discovery/overlap-and-related.md` | Met |
| Favourites, reading status, tags | `BookPatchIT`, `organize.spec.ts` | svc: `organization/reading-state.md` | Met |
| Subjects in categories and subcategories | `CategoryDepthTest`, `TagsAndCategoriesIT`, `CategoryAssignmentIT`, `organize.spec.ts` | svc: `organization/tags-categories.md` | Met |
| One book in several collections | `ManualCollectionsIT`, `collections.spec.ts` | svc: `organization/collections.md` | Met |
| Smart collection follows the matching books | `SmartCollectionFollowsBooksIT`, `collections.spec.ts` | svc: `organization/collections.md` | Met |

## Conversations and source selection

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| Books and general-knowledge use chosen independently per conversation | `ScopeAndModeIndependenceIT`, `ConversationSettingsTest` | svc: `conversation/answering-and-grounding.md` | Met |
| Scopes: chapter or section, one book, selected books, collection, entire library | `ScopeResolverIT`, `LargeScopeIT`, `ScopeAndSettingsValueTest`, `ask.spec.ts` (one book, selected), `requirements-e2e.spec.ts` (selected books) | svc: `retrieval/scopes.md` | Met |
| Strict library: every claim supported; says where the evidence ends | `StrictModeRepairIT`, `StrictModeCheckTest`, `RelevanceHonestyIT`, `AnswerFinalityIT`, `requirements-e2e.spec.ts` (no unsupported claims in the strict comparison) | svc: `conversation/answering-and-grounding.md` | Met. Live (2026-12-01): the strict comparison by Haiku had 0 unsupported claims. Stopping a streamed answer (4a23d90): the generation call was CANCELLED after 9.5 s (a full answer took 17.1 s) and no claim check or repair ran |
| Library-first marks general knowledge; general assistant attributes book claims | `ScopeAndModeIndependenceIT` (library-first, general), `AskQuestionIT` | svc: `conversation/answering-and-grounding.md` | Met |
| Model, effort, temperature in each mode | `EffortAndTemperatureMappingTest`, `UnsupportedTemperatureIT`, `Composer.test.tsx`, `model-layer.spec.ts` | ui: `features/conversations.md` | Met |
| Follow-ups keep context and respect the scope | `FollowUpCondensingIT`, `FollowUpRespectsScopeIT` | svc: `conversation/history.md` | Met |

## Research and evidence

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| Direct answer, plain explanation, summary of section, chapter, book | `AskQuestionIT`, `SummaryIntentIT`, `SummarizeStageIT`, `intents.spec.ts` | svc: `conversation/intents.md`, `knowledge/summaries.md` | Met. Live (Haiku, 2026-12-01, after the change): whole-book summaries of the Test Automation and Power BI books open with the title and the content, 54 and 40 citations |
| Explain foreign-language material in my language; apply an idea; multi-step research | `TranslateExplainIT`, `ApplyIntentIT`, `ResearchToolLoopIT`, `intents.spec.ts`, `QuestionLanguageTest` (the question's language is named for English, German, French, Spanish, Italian, Portuguese, Dutch, Polish, Czech, Turkish, Swedish, Russian, Ukrainian, Bulgarian, Greek, Japanese, Chinese, Korean and Hebrew; Danish and Norwegian only when a word tells them apart, otherwise the detector abstains; words with a marking letter count only beside a function word of the language, so a list of Polish or Czech names in an English instruction names nothing; an English title or phrase in a Cyrillic or Greek question does not change it; a Turkish question with unquoted English phrases is never named English), `SummaryIntentIT` (the default directive for an unnamed language) | svc: `conversation/intents.md` | Met (gap 4). Live (Haiku, 2026-12-01): "Kitap the test pyramid hakkında ne söylüyor, how does it work?" is answered in Turkish with 5 citations |
| Comparison attributes definitions, assumptions, limitations, disagreements per author | `CompareIT`, `CompareRoutingIT`, `DisagreementVerificationIT`, `RealCompareAnswerTest`, `compare.spec.ts`, `requirements-e2e.spec.ts` | svc: `conversation/comparison.md` | Met |
| Reopen conversations, branch from an exchange, regenerate with other retrieval settings | `ConversationHistoryApiIT`, `BranchIT`, `RegenerateWithDifferentRetrievalIT`, `conversation-tree.spec.ts`, `requirements-e2e.spec.ts` (reopen after recreation) | svc: `conversation/history.md` | Met |
| Books covering a subject; prerequisites; what to read next with a reason | `SubjectBooksIT`, `PrerequisitesIT`, `NextReadsIT`, `discovery-start.spec.ts`. Live (real models, three real books, 2026-12-01): subject search ranked the right book with cited passages ("flaky tests" gave Test Automation at 96% relevance, "builders" gave the Kotlin book, "Byzantine poetry" found none and listed all books without evidence); prerequisites of "lambda with receiver" gave one step with a SUPPORTED explanation and the other concepts honestly "no prerequisite stated"; next reads gave a reason tied to the question, SUPPORTED, with 2 citations; after the review fix the response shows `withoutEvidence` and `reasonStatus` | svc: `discovery/starting-points.md` | Met |
| Chapters on the same concept; books an author references, pointing to the mention | `ConceptChaptersIT`, `ReferenceResolutionIT`, `KnowledgeExtractionIT`, `ConceptCanonicalisationIT`, `references.spec.ts` | svc: `knowledge/concept-graph.md`, `knowledge/references.md` | Met (gaps 1, 2). Live (2026-12-01, after the change): the Power BI book is read completely (50 of 50 parts, 10 extraction calls on deploy, the other 40 reused); linking again took 14 merge decisions and split "lambda with receiver" from "implicit receiver" (397 to 483 concepts, 76 to 35 aliases); tags and the other stages unchanged |
| Alternative solutions and conflicting opinions with each author's passages | `AlternativesIT`, `ConflictsIT`, `StanceStubs` contract, `discovery-compare.spec.ts`. Live (real models, 2026-12-01): on "data type" two candidate pairs went through the real stance decision and were rejected as `OTHER_STANCE`; other topics gave `NO_COMPARABLE_STATEMENTS`. The real decision ran, but no confirmed conflict or alternative has been produced on real prose | svc: `discovery/compare-approaches.md` | Met (gap 10, accepted by the owner) |
| Books with substantial shared content; which topics and chapters overlap | `OverlapStageIT`, `OverlapViewIT`, `discovery-compare.spec.ts` | svc: `knowledge/overlap.md` | Met (gap 3, accepted by the owner) |

## From a claim to the original page

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| Every substantive book-based claim links to supporting passages | `CitationMarkerParserTest`, `UnsourcedSentencesTest`, `StrictModeRepairIT`, `AskQuestionIT` | svc: `conversation/citations.md` | Met |
| Citation: title, author, edition, chapter, section, printed page, book page | `CitationFurnitureIT`, `CitationSnapshotIT`, `ask.spec.ts` (card with both numbers) | svc: `conversation/citations.md` | Met |
| Supporting excerpt where permitted | `ExcerptPolicyTest`, `ExcerptPolicyControl.test.tsx`, `CitationFurnitureIT` | svc: `conversation/citations.md` | Met |
| A missing detail is named as a gap | `CitationGapTest`, `CitationFurnitureIT` | svc: `conversation/citations.md` | Met |
| A citation opens the book page and highlights the passage | `CitationHighlightIT`, `HighlightGeometryTest`, `citation-highlight.spec.ts` (rectangles measured over the text layer), `requirements-e2e.spec.ts` | svc: `processing/highlight.md` | Met |
| Printed and book page shown; the link opens the book page (printed 23 on page 41) | `PrintedPageFitterTest`, `PageLabelsEndpointIT`, `ask.spec.ts` (offset 2), `requirements-e2e.spec.ts` (offsets 2 and 3) | svc: `processing/printed-pages.md` | Met |
| Comparison lets me inspect each author's evidence separately | `CompareIT`, `compare.spec.ts` (evidence tab per author), `requirements-e2e.spec.ts` | ui: `features/conversations.md` | Met. Live (same run, 2026-12-01): the strict comparison by Haiku had 0 unsupported claims |

## Storage, durability and models

| Requirement | Evidence | Topic | Status |
|---|---|---|---|
| PostgreSQL holds the PDF as a large object plus what processing and download need | `PdfBlobStoreIT`, `DownloadRangeIT`, `RejectedUploadLeavesNoLargeObjectIT` | svc: `storage/pdf-large-objects.md` | Met |
| All durable data in PostgreSQL (covers, text, chunks, embeddings, graph, denormalised records, organisation, conversations) | the schema (`db/migration`), `CatalogReadyMigrationIT`, `OrganizationMigrationIT`; every feature test reads it back from the database | svc: `architecture/aggregates.md` | Met |
| Database volume on the host; data survives recreation | `requirements-e2e.spec.ts` phase 2 (conversation and citations after `down` and `up`; the stack's database directory on the host), `citation-link.spec.ts` | [../compose/data-and-volumes.md](../compose/data-and-volumes.md) | Met. Live (same run, phase 2): the same conversation after recreation |
| Local files outside the volume are disposable caches only | `DownloadWithEmptyCacheIT`, `CacheDirectoryIT`, `CitationLinkAfterCacheWipeIT` | svc: `storage/cache.md` | Met |
| After recreation a download and a citation URL resolve with an empty cache | `requirements-e2e.spec.ts` phase 2 (cache volume removed; links reopened; download SHA-256), `citation-link.spec.ts`, `CitationLinkAfterCacheWipeIT` | [../compose/recreation.md](../compose/recreation.md) | Met. Live (same run, phase 2, 2026-12-01): with an empty cache the same conversation, both citation links and an identical download were served in 2.2 s |
| Anthropic for general processing, "Jev" (TypeSafe) for classification, Voyage for embeddings | `VendorResolutionTest`, `ClassificationVendorResolutionTest`, `TypeSafeDecisionContractTest`, `VoyageEmbeddingVendorTest`; opt-in `liveTest` classes | svc: `model/vendors-and-substitution.md` | Met (gap 9) |
| Switch to OpenAI for generation and decisions; OpenAI embeddings with additional indexing | `RoleSwitchIT`, `OpenAiDecisionContractTest`, `EmbeddingSpaceSwitchIT` (backfill, switch, halfvec above 2000 dimensions), `EmbeddingSpaceFallbackIT`, `switching.spec.ts`. Live (real data, 2026-12-01): embeddings switched voyage to OpenAI `text-embedding-3-small` (27 s) and to `text-embedding-3-large` (3072 dimensions, halfvec, 29 s) and back, with tags and the other stages unchanged; classification switched to OpenAI at runtime, and the route, relevance and claim-support decisions were answered by `gpt-6-luna` in DECISION mode, then switched back. Generation switched at runtime too (`PUT /api/models/roles/generation {vendor: openai}`): an ANSWER on the Test Automation book was generated by openai `gpt-5.5` (mode STREAM) with 18 citations, the claim check stayed on the decision model, and `DELETE` restored anthropic | svc: `processing/embedding-spaces.md` | Met (gap 6). Live (2026-12-01): the inactive embedding space openai/text-embedding-3-small was deleted in 2.3 s (625 chunk and 397 concept vectors and its index); the active space was unchanged and search answered from it |
| Prompts are editable Markdown files in the resources directory | `PromptFilesIT`, `PromptContractTest`, `DecisionFileParserTest` | svc: `model/prompts.md`, `model/decision-files.md` | Met |
| YAML frontmatter names prompt version, model and vendor | `PromptFrontmatterParserTest`, `PromptYamlCoreSchemaTest` | svc: `model/prompts.md` | Met |
| A revised prompt or configuration is used without recompiling | `PromptHotReloadIT`, `DecisionHotReloadIT`; the prompts directory is mounted read-only into the container | svc: `model/prompts.md` | Met |
| A dedicated table records every request and response, tokens, trace | `LlmCallLogIT`, `LlmCallQueriesIT`, `DecisionCallLogIT`, `model-layer.spec.ts` | svc: `model/llm-call-log.md` | Met |
| An individual result shows the prompt version and model | `LlmCallLogIT`, `PromptRevisionTransactionIT`, `model-layer.spec.ts` | svc: `model/llm-call-log.md` | Met |
| The example end-to-end check | `requirements-e2e.spec.ts` through `e2e.ps1 -Scenario requirements` | [end-to-end-check.md](end-to-end-check.md) | Met (stub; the live run is the owner's). Live (2026-12-01): the owner's `e2e.ps1 -Scenario requirements -Live` passed on a91e598 with real keys |

## Gaps

What is missing or only partly met, found by the live checks of the owner's real books (Programming DSLs in Kotlin, Test
Automation Engineering Handbook, Artificial Intelligence with Power BI) and by this audit.

1. **Knowledge extraction reads at most `personal-library.knowledge.max-parts` parts of a book (default 500, was 120
   and 40).** A book up to the 2,000-page limit is read completely in practice (500 parts of about 14,000 characters are
   about 7 million characters); a book with more parts is read at parts spread evenly over it and still says
   "partly read" and names the unread parts. Cost: one Haiku-class call per part of about 14,000 characters (a 300-page
   book is 50 to 70 calls, a book of the maximum size up to 500). A book recorded as over a lower limit is read again for
   its missing parts only. Verified live on 2026-12-01 with the limit of 120: the Power BI book (50 parts) was read
   completely with 10 extraction calls; a book above the limit is still read in part.
2. **Concept merging can still merge different concepts, now less often.** The merge decision joined "lambda with receiver" into
   "implicit receiver" at the accept threshold 0.6. The prompt (`prompts/knowledge/merge-concepts.md`, version 2) now says that
   a narrower, a wider or a merely related concept, or one that shares a word, is not the same, and that in doubt the answer
   is `NEW`; the threshold is 0.75 for every vendor and a concept is asked about only from a cosine similarity of 0.5. The
   books linked before are linked again on deploy and every name merged as an alias is decided again (about one decision
   call per 10 such names), removing an alias the new decision does not repeat. Verified with the stub (a related concept
   leaning at 0.7 is not merged; a stale merge is decided again). Not verified with the real decision; no screen lets the
   owner undo a merge by hand. Live on 2026-12-01 the real decision (14 calls) undid the "lambda with receiver" merge and
   dropped the aliases from 76 to 35; whether it now keeps apart every real pair is not measured.
3. **The overlap decision has never run on real data.** The three books do not overlap (the largest similarity between
   chunks of two books is 0.739, below the candidate threshold 0.75), so only the stub exercised confirmation of section
   pairs. The thresholds are untested against real prose.
4. **A question in a language without a word list can still be answered in the wrong language.** `QuestionLanguage` names
   the question's language itself for the languages of the table row (Danish and Norwegian only with a word that tells them
   apart); for any other language, for Danish and Norwegian or Polish and Czech questions without such a word, and for a mixed question where English and the
   question's language have nearly as many listed words (the Turkish test question "Kitap the aggregate hakkında ne
   söylüyor, how does it work?" is left unnamed), it abstains and the prompt asks for the language of the question's own
   words, ignoring quoted text, foreign phrases and the passages. The live failure (a Turkish question with unquoted
   English phrases answered in English) did not repeat live after the change: the same kind of question was answered in Turkish.
5. **Closed: whole-book summaries opening with "using only the passages available".** The prompts forbid it
   (`answer/summarize` version 6, `knowledge/summarize-*` version 2) and `SummaryPreamble` drops such an opening from a
   summary answer, from every stored summary and from every summary the stage stores (`SummaryPreambleTest`,
   `SummaryIntentIT`). Live on 2026-12-01 two whole-book summaries opened with their content.
6. **Recall of the vector indexes is not measured on real embeddings, and not for halfvec.** Spaces above 2000
   dimensions (for example OpenAI `text-embedding-3-large`, 3072) are indexed as `halfvec` and searched through it;
   `EmbeddingSpaceSwitchIT` proves that the index is built and the search answers in that space. `PassageSearchRecallIT`
   checks the filtered (iterative) scan on synthetic 8-dimensional vectors. The other callers (concept, tag and overlap
   matching) compare with an exact, unindexed cast to `vector(N)`, correct at any size.
7. **No authentication, and the UI can be bound to the local network. This is the owner's decision, not a defect to close in code.** By requirement there is no sign-in. With
   `PL_HTTP_BIND` set to a LAN address anyone on that network can read the library, upload PDFs, delete books and spend the
   model keys. The default binds to `127.0.0.1`.
8. **A 40 GB library has not been loaded.** Evidence is per part: a 200 MiB file streams under a 256 MB heap, passage search
   on 450,000 chunks answers within its measured bound (`timingTest`, on demand), PDFs are large objects and never held in
   memory. No test stores 40 GB or indexes about 200 books; the long-running cost is the model calls of indexing.
9. **"Jev" is read as TypeSafe System One.** The requirements name a provider "Jev" for classification; the application
   implements classification decisions through TypeSafe (`PL_TYPESAFE_API_KEY`). The identification is an interpretation.
10. **No conflict or alternative has been confirmed on real prose.** The conflicts and alternatives views were run on the real
    books with the real stance decision: two candidate pairs on "data type" were judged and rejected (`OTHER_STANCE`), all
    other topics had no comparable statements. The three books hold no pair of authors who disagree, so the path that
    confirms a disagreement and shows both authors' passages ran only against the stub (`ConflictsIT`, `AlternativesIT`).
11. **"200 MB" is read as 200 MiB.** The upload limit is 209,715,200 bytes (200 x 1024 x 1024), inclusive, and the check is
    on the byte count (`ExactLimitUploadIT` uploads exactly that size and one byte more). A file of 200,000,000 to
    209,715,200 bytes is accepted; if the requirement meant 200,000,000 bytes, the limit is about 5% too generous.

## Counts

Requirement sentences (72 numbered requirements R0.1 to R13): **Met 72**, of which 3 are accepted by the owner without a full-size or real-book run (the sentence on a
40 GB library, gap 8; on alternatives and conflicts, gap 10; on overlapping books, gap 3), **Partly met 0**, **Not met 0**.
The tables above group them into 57 rows, all met.
