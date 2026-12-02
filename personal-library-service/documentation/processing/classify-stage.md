# CLASSIFY stage: model tags and category assignment

The indexing stage that gives a book model tags and a category from the owner's taxonomy. Module `knowledge`
(`knowledge/internal/ClassifyStage`); the writes go through the `organization` module's `replaceModelTags` and
`replaceModelCategories` (see [../organization/tags-categories.md](../organization/tags-categories.md)). Stage contract:
[pipeline-and-jobs.md](pipeline-and-jobs.md).

## Code locations

- `knowledge/internal/ClassifyStage` (the stage), `ClassifyRules` (limits and thresholds, pure), `BookProfile` and
  `BookProfiles` (what the models see of a book), `ClassifyStubs` (stub responder and deciders).
- `knowledge/ClassificationService` and `ClassificationReport` (public port: last run's report, re-run),
  `knowledge/web/ClassificationController`.
- `knowledge/internal/TagRelevance` (which existing tags a book is asked about), `ClassifyRequeue` (re-queues a skipped
  book), `organization/TagMatch` (when two labels are the same tag), `TagVocabulary` (candidate tags by name
  similarity, tombstones), `CategorySuggestions` (table `category_suggestion`,
  migration `V114_1__category_suggestions.sql`), `web/CategorySuggestionController`.
- `processing/StageMemo` (memoised answers shared by the stages), `Stage.enrichment()`.
- Prompts `prompts/organization/`: `propose-tags` (generation, anthropic `claude-haiku-5-5`), `tag-canonical`,
  `book-tags`, `book-category`, `book-subcategory` (decisions, typesafe `jev-1.14.0`; OpenAI Decisions API is the
  alternative through `accept-at-by-vendor`). Schema `prompts/schemas/propose-tags.json`.
- Tests: `ClassifyStageIT`, `CategoryAssignmentIT`, `OwnerCategoryRulesIT`, `ClassifyAtomicityIT`, `RerunGuardIT`,
  `VocabularyHygieneIT`, `SuggestionBanIT`, `SkippedRequeueIT`, `LargeVocabularyCostIT`, `TagVocabularyNearestIT`,
  `ClassifyBatchIT`, `BookProfileBudgetTest`, `TagCanonicalisationTest`, `TagTieBreakAndPromptTest`, `TagMatchTest`.

## Flow

1. `BookProfile`: title, authors, publisher, year, language, description (2,000 characters), the owner's tags (they
   count as evidence), the contents outline (8,000 characters, top levels first, "... and N more entries") and the
   opening passages (24,000 characters); the whole stays within 24,000 tokens. The proposal prompt gets that profile.
   The four decision prompts get the *compact* profile (summary, an outline of at most 1,500 characters and the first
   3,000 characters of the opening), which is what keeps their cost small. Without evidence beyond the title the stage
   finishes "Not enough to classify" (see "Skipped books").
2. Generation (`organization/propose-tags`, hot-reloadable, versioned): at most 8 candidate labels with descriptions and
   a proposed category path. Memoised by prompt sha256 plus the profile. A label whose name the owner deleted from the
   vocabulary (a tombstone) is dropped here.
3. For each proposal: if `TagMatch.same` finds an existing tag (hyphen and space are equal, trailing punctuation and
   case are ignored, a parenthesised acronym is a second name; `C`, `C++`, `C#` stay distinct) that tag is used without
   a call. Otherwise the decision `organization/tag-canonical` asks "same as which existing tag?" among at most 20
   similar tags (`pg_trgm`, `%` operator with the GIN index `tag_name_trgm_idx`, threshold at least 0.3 set per
   statement); none means a new tag. At most 3 new tags per book; the rest are `CAPPED`.
4. `organization/book-tags` asks, for each *candidate*, whether it applies. The candidates are the book's own proposals,
   their canonical matches, and the top N (`personal-library.classify.relevant-tags`, default 40) existing tags by
   relevance (`TagRelevance`): the tags whose words occur in the title, outline or proposals, alternating with the tags
   whose name+description vector is closest (cosine at least `MIN_TAG_MEANING` 0.3) to the mean vector of the book's
   chunks in the active embedding space. Tag vectors are cached in `tag_embedding` per text hash. Tags the owner has on
   the book or removed from it are not asked. **Cost does not grow with the vocabulary**, and the memo key hashes only
   the candidates actually asked, so a new tag elsewhere in the library that is not among a book's candidates does not
   make that book be asked again. Thresholds `accept-at` 0.70 (OpenAI 0.75). At most 10 model tags per book; the order
   among equal probabilities prefers an existing tag over a new one, then the more relevant, then the name.
5. `organization/book-category`, then `organization/book-subcategory` among the chosen category's subcategories
   (threshold 0.6, abstain option `NONE_OF_THESE`). Category state is `ASSIGNED`, `NONE` (nothing fits), `NO_TAXONOMY`
   or `OWNER_CATEGORISED`. When nothing fits, the proposed path becomes an open `category_suggestion`; nothing is
   created by the model. See "Owner categorisation" for the owner's case.
6. The result is written through `BookTagging.replaceModelTags` and `CategoryService.replaceModelCategories`, and
   `CategorySuggestions.replaceOpen`, in one fenced transaction. The decisions take minutes, so what is decided about
   the owner's rights is decided *inside* those methods under `OrganizationLock` from the rows as they are then: tags
   the owner added or removed since the read, the room left next to the owner's tags (`TAGS_MAX`), tombstones, and the
   owner's categories. Running it twice changes nothing.

## Books classified after categories exist

Step 5 gives the model the owner's whole category tree: `decideCategory` offers every top-level category that the owner
did not remove from the book, each labelled `Name (sub1, sub2, ...)`, and then asks `book-subcategory` among the chosen
one's subcategories. So once a shelf has been accepted, a later book can be assigned to it (`ASSIGNED`, source `MODEL`)
instead of getting a new suggestion; a proposed shelf becomes a suggestion only when the decision picks nothing that
deep. The prompt grows with the taxonomy (one line per category with its subcategory names), and the stored decision
is keyed by the tree's signature, so changing the taxonomy asks again on the next run of a book.

## Owner categorisation

The owner's categorisation of a book is authoritative.

- When the owner assigns any category to a book, the book's MODEL categories are removed in that command
  (`BookCategories.assigned`), not at the next run.
- While the book has a USER category CLASSIFY assigns no category and asks no category decision. When the owner removes
  the last one, the next run may assign again.
- When the owner chose only a top-level category that has subcategories, the model asks `book-subcategory` once and
  *suggests* the answer (an existing path, one click to accept); it never assigns it.
- "Dismiss" hides one suggestion for that book. "Never suggest this category" (`POST .../never`) bans the path
  (`category_suggestion_ban`) for every book and dismisses its open suggestions.

## Vocabulary hygiene (trade-off)

A MODEL-origin tag that no book carries (as MODEL or USER) and that the owner never touched (kept, renamed, described,
used in a collection's criteria, merged, or rejected on a book; a rejection row is remembered and counts as a book row)
is deleted when its last model assignment is replaced (`BookTagging.prune`, flag `tag.owner_touched`). A tag a smart
collection references is never deleted by a model action. Tags of origin MODEL with no book are hidden from pickers and
facets (`TagVocabulary.VISIBLE`). *Trade-off:* a re-run can make a tag vanish and a later run recreate it with a new id;
that is acceptable because the owner never used it, and a collection or rejection pins it. The alternative, never
deleting, fills the picker with the model's one-off labels.

When the owner deletes a tag, the folded name goes to `tag_tombstone`; CLASSIFY does not create it again and the "same
as" mapping does not use it. The owner lifts the tombstone by creating the tag again (by name on a book or in the
vocabulary).

## Re-classify and "ask the model again"

`POST .../classification/rerun` reuses every memoised answer whose inputs did not change (cheap). With `?force=true` the
memo is forgotten except the last REPORT and the FORCED marker: the models are asked again, which is paid. It is
refused with `409 CLASSIFICATION_BUSY` while the stage is queued or running and with `429 CLASSIFICATION_COOLDOWN` for
ten minutes after the previous forced run. "How the model decided" keeps showing the last completed run (with its time,
and `running: true` while a new one is on its way) until a new run completes.

## Skipped books

A book with nothing to go by is skipped as "Not enough to classify". It is queued again when the owner adds a tag
(`OwnerTagAdded`), when its metadata or description changes (`BookMetadataChanged`), and when its text or sections become
available (`Stage.outdated`). A classified book is never queued by itself.

## Outage and batch behaviour

- Vendor outage: the stage waits (`StageWaitingException`, retried with growing pauses up to the waiting horizon, the
  summary says what it waits for); the answers already stored are kept. A rejected key is a fatal failure
  (`StageFatalException`). There is no heuristic and no degraded result.
- BATCH books: only the proposal is batchable; **the tag and category decisions run online** (about 4 small calls per
  book; the upload dialog and the processing panel say so). CLASSIFY is softly after `EMBED`; when `EMBED` is
  `BATCH_INCOMPLETE` (the owner has not decided) CLASSIFY is released too (`Stage.proceedsWhileOwnerDecides`) but starts
  no new vendor batch behind the owner's back: the proposal waits visibly ("waiting for your decision") and the
  processing view marks the stage `waitingForOwner`, so clients stop polling.
- Prompts treat names and descriptions of tags and categories as data: they are cleaned (`ClassifyStage.data`: quotes,
  angle brackets, control characters, length) and framed between the random boundary tokens of the request.

## Rules

- Model tags never override the owner: a tag the owner has (any source `USER`) is not duplicated, an owner-categorised
  book gets no model categories, and owner tags are never removed or renamed.
- `rejected_by_user` is never re-added.
- Provenance: every model row carries `llm_call_id`; the UI links it ("why").
- Stage version `ClassifyRules.STAGE_VERSION`; answers are memoised, so a re-run with unchanged inputs makes no model
  call. Bumping a prompt revision invalidates the memo.
- Enrichment: `Stage.enrichment()` is true; the stage is not part of the book's `indexing_status` or batch hint, so
  CLASSIFY never blocks "ready for questions".

## API

| Call | Notes |
|---|---|
| `GET /api/books/{id}/classification` | `{report, completedAt, running, nextForceAt}`: the last completed run (proposals with outcome, accepted tags, category state `ASSIGNED`, `NONE`, `NO_TAXONOMY`, `OWNER_CATEGORISED`, call ids); report is null before a run |
| `POST /api/books/{id}/classification/rerun[?force=true]` | `{queued}`; default reuses answers, `force` asks again (paid; 409 `CLASSIFICATION_BUSY`, 429 `CLASSIFICATION_COOLDOWN`) |
| `GET /api/category-suggestions?bookId=&status=` | open by default |
| `GET /api/category-suggestions/shelves`, `POST .../shelves/accept`, `.../shelves/dismiss`, `.../shelves/never` | the same decisions for every book of a path at once; see [../organization/tags-categories.md](../organization/tags-categories.md) |
| `POST /api/category-suggestions/{id}/accept`, `.../dismiss`, `.../never` | accept creates the categories and assigns as `USER`; `never` bans the path library-wide; `404` for an unknown id, `409 CATEGORY_SUGGESTION_RESOLVED` when already decided |
| `GET /api/books/{id}/processing` | stages carry `enrichment` and `waitingForOwner` |

## Rules for changing this

- A change of a prompt body or decision file MUST bump its `version`. Reason: the memo and the provenance key on it.
- Model tags and categories MUST be written only through `replaceModelTags` and `replaceModelCategories`. Reason: they
  re-check the owner's rights under the lock after the long model calls.
- The memo key of a decision MUST contain only what was asked. Reason: otherwise unrelated changes cost money.
