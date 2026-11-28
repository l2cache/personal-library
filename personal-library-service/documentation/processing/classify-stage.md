# CLASSIFY stage: model tags and category assignment

The indexing stage that gives a book model tags and a category from the owner's taxonomy. Module `knowledge`
(`knowledge/internal/ClassifyStage`); the writes go through the `organization` module's `assignModelTags` and
`assignModelCategories` (see [../organization/tags-categories.md](../organization/tags-categories.md)). Stage contract:
[pipeline-and-jobs.md](pipeline-and-jobs.md).

## Code locations

- `knowledge/internal/ClassifyStage` (the stage), `ClassifyRules` (limits and thresholds, pure), `BookProfile` and
  `BookProfiles` (what the models see of a book), `ClassifyStubs` (stub responder and deciders).
- `knowledge/ClassificationService` and `ClassificationReport` (public port: last run's report, re-run),
  `knowledge/web/ClassificationController`.
- `organization/TagVocabulary` (candidate tags by name similarity), `CategorySuggestions` (table `category_suggestion`,
  migration `V114_1__category_suggestions.sql`), `web/CategorySuggestionController`.
- `processing/StageMemo` (memoised answers shared by the stages), `Stage.enrichment()`.
- Prompts `prompts/organization/`: `propose-tags` (generation, anthropic `claude-haiku-5-5`), `tag-canonical`,
  `book-tags`, `book-category`, `book-subcategory` (decisions, typesafe `jev-1.14.0`; OpenAI Decisions API is the
  alternative through `accept-at-by-vendor`). Schema `prompts/schemas/propose-tags.json`.
- Tests: `ClassifyStageIT`, `CategoryAssignmentIT`, `LargeVocabularySplitIT`, `ClassifyBatchIT`,
  `BookProfileBudgetTest`, `TagCanonicalisationTest`.

## Flow

1. `BookProfile`: title, authors, publisher, year, language, description (2,000 characters), the owner's tags (they
   count as evidence), the contents outline (8,000 characters, top levels first, "... and N more entries") and the
   opening passages (24,000 characters); the whole stays within 24,000 tokens. Without evidence beyond the title the
   stage finishes with "nothing to classify".
2. Generation (`organization/propose-tags`, hot-reloadable, versioned): at most 8 candidate labels with descriptions and
   a proposed category path. Memoised by prompt sha256 plus the profile.
3. For each proposal the decision `organization/tag-canonical` asks "same as which existing tag?" among at most 20
   similar existing tags (`pg_trgm` similarity at least 0.3); below threshold means a new tag. At most 3 new tags per
   book; the rest are `CAPPED`.
4. `organization/book-tags` asks for every candidate (existing tags from step 3 and the vocabulary, split into
   requests of at most 1,500 questions) whether it applies. Thresholds `accept-at` 0.70 (OpenAI 0.75); below is "not
   assigned". At most 10 model tags per book.
5. `organization/book-category`, then `organization/book-subcategory` among the chosen category's subcategories
   (threshold 0.6, abstain option `NONE_OF_THESE`). When nothing fits, the proposed path becomes an open
   `category_suggestion` the owner accepts or dismisses; nothing is created by the model. A dismissed suggestion is not
   proposed again for the book.
6. The result replaces the book's MODEL tags and categories in one transaction (idempotent).

## Rules

- Model tags never override the owner: a tag the owner has (any source `USER`) is not duplicated, an owner-categorised
  book gets no model categories, and owner tags are never removed or renamed.
- `rejected_by_user` is never re-added.
- Provenance: every model row carries `llm_call_id`; the UI links it ("why").
- A vendor outage means the stage waits (`StageWaitingException`) or ends degraded with a reason; never a silent
  heuristic.
- Stage version `ClassifyRules.STAGE_VERSION`; answers are memoised, so a re-run with unchanged inputs makes no model
  call ("no model call" in the summary). Bumping a prompt revision invalidates the memo.
- Enrichment: `Stage.enrichment()` is true; the stage is not part of the book's `indexing_status` or batch hint, so
  CLASSIFY never blocks "ready for questions". In BATCH mode the proposal goes through the vendor batch and the
  decisions stay online.

## API

| Call | Notes |
|---|---|
| `GET /api/books/{id}/classification` | `{report}`: proposals with outcome, accepted tags, category state (`ASSIGNED`, `NONE_FITS`, `NO_TAXONOMY`, `OWNER_CATEGORISED`), call ids; report is null before a run |
| `POST /api/books/{id}/classification/rerun` | `{queued}`; asks the models again |
| `GET /api/category-suggestions?bookId=&status=` | open by default |
| `POST /api/category-suggestions/{id}/accept`, `.../dismiss` | accept creates the categories and assigns as `USER`; `409 CATEGORY_SUGGESTION_RESOLVED` when already decided |
| `GET /api/books/{id}/processing` | stages carry `enrichment` |

## Rules for changing this

- A change of a prompt body or decision file MUST bump its `version`. Reason: the memo and the provenance key on it.
- Model tags MUST be written only through `assignModelTags`. Reason: it honours removals.
