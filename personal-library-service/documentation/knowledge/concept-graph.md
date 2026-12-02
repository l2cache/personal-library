# Concept graph: EXTRACT_KNOWLEDGE and LINK_KNOWLEDGE

Two indexing stages that turn the text of a book into the library's concept graph: the concepts the author speaks of, the
places where the author speaks of them, the relations the text states between concepts, and the same concept across books.
References to other works are in [references.md](references.md), the comparison of books in [overlap.md](overlap.md). Module
`knowledge`; the stage contract is in [../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md). Both stages
only enrich the book (`enrichment()`): they take no part in its indexing status and never hold up questions.

## Code locations

- `knowledge/KnowledgeStages` (the stage keys), `knowledge/internal/ExtractKnowledgeStage`, `ExtractionPlan` (which parts of
  the book are read; pure), `ConceptLinker`, `LinkKnowledgeStage`, `KnowledgeRules` (every limit and the stage versions),
  `Concepts` (name normalisation), `KnowledgeLocks`, `CommitLocks`, `KnowledgeProperties` (`link-concurrency`), `StageVendor`, `KnowledgeStubs` (offline answers and test switches).
- `knowledge/KnowledgeGraph` (public read port: `concept`, `concepts`, `book`, `discoveryReady`, `readiness`) and
  `knowledge/Concepts`; controller `knowledge/web/KnowledgeController`.
- Migrations `V119_1__knowledge_graph.sql`, `V119_2__knowledge_review.sql` (the gap count of the readiness, the trigger that reopens a reference whose book was deleted) and `V119_3__discovery_skipped.sql` (the skipped and total parts of the readiness).
- Prompts `prompts/knowledge/extract-knowledge` (generation, structured output `prompts/schemas/extract-knowledge.json`) and
  the decision `prompts/knowledge/merge-concepts`.
- Tests: `LinkConcurrencyIT` (books linked at once, every branch of the check), `LinkDeltaTimingTest`, `ExtractionPlanTest`, `ExtractionPlanEquivalenceIT`, `ExtractionMemoryIT`, `KnowledgeExtractionIT`, `ConceptCanonicalisationIT`.

## EXTRACT_KNOWLEDGE

Reads the book's own text (parts, chapters, sections, appendices; never contents, index, bibliography or front and back
matter) part by part. The plan is made from the outline of the chunks (`BookIndex.contentOutlineSized`: ids, sections, pages,
hashes and the length of each chunk's own text, without the text), and the text of a part's chunks is read
(`BookIndex.chunksByIds`) just before that part's call, so at most one part's text (about 14,000 characters) is in memory
whatever the size of the book. A part whose answer is stored is reused without reading its text.

- **Parts** (`ExtractionPlan`): consecutive chunks up to `PART_CHARS` (14,000 characters); a part is closed at a section
  boundary once it is half full. A part with fewer than `MIN_PART_CHARS` (600) characters is not read (`TOO_SMALL`).
- **Cost bound**: at most `personal-library.knowledge.max-parts` parts are read (`KnowledgeProperties`, default 500, in
  `application.yml`). A part is about 14,000 characters and costs one Haiku-class call, so a 300-page book is about 50 to 70
  calls, and 500 parts (about 7 million characters) read the whole text of practically any book up to the 2,000-page limit (a very dense one can still have more parts); a book of
  that size costs up to 500 calls. A longer book is read at parts spread evenly over it, the first and
  the last included; the others are recorded as skipped (`OVER_LIMIT`, with a reason that names no number) and the result line
  says how many. The limit is read when a book is processed.
- **Raising the limit reaches the books read before**: `ExtractKnowledgeStage.outdated` is true for a book with parts recorded
  as over the limit while the limit now allows more parts than the reading holds. The next time the book's jobs are queued
  (startup, upload) EXTRACT_KNOWLEDGE runs again with the stages behind it. An answer is stored with the hash of everything
  its call was given (not of the part's position), so the parts read before are reused and only the parts without an answer
  are asked: 10 more calls for a book of 50 parts of which 40 were read. `KnowledgeExtractionIT` shows it.
- **One call per part** (`knowledge/extract-knowledge`): concepts with mentions (`label`, `kind`, `statement`), relations and
  referenced works. Only labelled passages of the request can be named; the answer is checked before it is stored (a label
  that is not in the request, a concept without a place and a relation between names that are no concepts of the answer are
  dropped). The names a relation may use are exactly the concepts that are recorded: a concept dropped for
  `MAX_CONCEPTS_PER_PART` or for having no place is not a name, so a relation to it is dropped too (the check never throws
  for what a model said; an answer that is unusable is a gap). Every place is kept as a chunk id with a position inside the
  chunk's own text. Texts of the book that are shortened for the prompt or the answer are cut at a character, never inside
  a surrogate pair (`shared/SafeText`).
- **Gaps**: a part whose calls give no usable answer in `MAX_ATTEMPTS` (2) attempts is a gap with the reason; the stage still
  finishes ("N parts could not be read"). Two kinds are told apart. An answer the model gave that is not usable (it breaks the
  output schema, or has none of the three lists) is a final gap: only a retry of the stage asks for it again. A call that
  failed (the vendor rejected the request, an error in a batch result) makes the stage end *degraded*
  (`StageOutcome.degraded`): the engine runs it again with its backoff and attempt budget, and each run asks only for the
  parts that have no answer. The book is usable for discovery whatever its gaps; the gaps are counted in its readiness (see
  [overlap.md](overlap.md)).
- **Length without text**: the length of a chunk's text is computed in the database as the code points after the overlap plus
  one for each code point outside the Basic Multilingual Plane, which is `String.length()` (UTF-16 units) of the text
  `chunksByIds` gives; the part boundaries and the input hashes are the ones the plan made from the full text gave
  (`ExtractionPlanEquivalenceIT`).
- **Reuse**: the answer is stored in `knowledge_extraction` (status `DONE`, `GAP`, `SKIPPED`) with the hash of everything the
  call was given, so a run that repeats, and a run after the chunks were made again without a change of text, asks no model
  ("no model call"). Raising `KnowledgeRules.EXTRACT_VERSION` reads every book again.
- **Batch**: in `BATCH` indexing mode the parts without an answer go into one vendor batch (`supportsBatch`); the stage waits
  (`AWAITING_BATCH`) and collects the results as `SUMMARIZE` does.
- **Vendor failures**: an authentication failure is fatal for the stage; an unavailable vendor makes it wait and retry.
- The stage follows `EMBED` softly (`softAfter`): it runs after the embedding when that finishes and is not held by its
  failure.

## LINK_KNOWLEDGE: concepts

The stage writes the graph of one book anew in one commit transaction (several books at a time, `link-concurrency`, see "Several books at once" below; a book that finds the turn full is queued again and frees its worker, see [overlap.md](overlap.md#several-books-at-once)). The
concepts and their aliases are kept between runs.

`ConceptLinker.decide` decides which concept of the library each concept name of the book is (the `MAX_BOOK_CONCEPTS` = 250 names
with the most mentions):

1. A name that is the normalised name or an alias of a concept is that concept (`EXACT`, no model). A name whose stored
   decision is stale (the hash below differs: another prompt version or another text) is decided again, so only a concept of
   that very name counts as exact for it, not an alias an earlier decision made.
2. Otherwise the concepts nearest in the embedding space (vector of "name - description", `concept_embedding`, at most
   `SHORTLIST` = 20 with cosine similarity of at least `SHORTLIST_FLOOR` = 0.5: a concept that is not near in meaning is never asked about) are the options of the decision
   `knowledge/merge-concepts`, with `NEW` as the option for none of them. A name without a near concept is `NEW` without a
   question.
3. A choice of a concept at or above the threshold (`accept-at` 0.75 for every vendor) merges the name into it (`MERGED`)
   and the name becomes its alias; an alias an earlier decision made for the name to another concept is removed, and the other books that were linked to the
   name through that alias follow the new decision (their link, and their mentions when the name is all they have in the
   old concept; otherwise their next run writes the mentions from the links), so a name is one concept. The prompt
   (version 2) says that a narrower, a wider or a merely related concept, one that shares a word, or one that only appears in
   the same passage is not the same, and that in doubt the answer is `NEW`: a wrong merge puts the chapters of two concepts
   under one name, a missed merge leaves two records. A
   choice below the threshold leaves a new concept (`NEW_UNSURE`; the result line counts "not sure enough to merge"); that
   is an answer and is remembered. A refusal or an invalid answer is not an answer: nothing is remembered, no concept is made
   for the name (a concept made now would be found by its name and never asked about), and the stage ends degraded so that
   the engine asks again. The result line separates the names merged into a concept that
   another book has ("merged with concepts of other books") from those merged into a concept only this book has ("merged with
   concepts of this book": the shortlist includes the concepts earlier groups of the same book created).
4. Names are decided in groups of `MERGE_GROUP` = 10; the concepts a group creates are among the options of the next, so two
   names of one book that mean the same are found out.

What was decided for a name is kept in `book_concept_link` with a hash of the name and description, so a run that repeats asks
nothing. The decision runs online in both indexing modes.

**Changed decisions reach the books linked before.** `LINK_STAGE_VERSION` (2) is the version of the stage: a book linked by
an earlier version is linked again the next time its jobs are queued (startup, upload), with OVERLAP behind it. The prompt
version is part of every stored decision's hash, so each name that was merged as an alias (or reached by an alias) is asked
again with the stricter decision, about one decision call per 10 such names; a name that is a concept of its own, and every
extraction answer, is reused. `LINK_VERSION` (part of the hash of the reference decisions too) is unchanged, so the reference
answers are reused. Tests: `ConceptCanonicalisationIT` (a related concept is not merged; a stale merge is decided again and
its alias removed; another book that shared the alias follows), `MergeConceptsPromptTest`.

### Several books at once

`LINK_KNOWLEDGE` runs for several books at the same time (`personal-library.knowledge.link-concurrency`, default 4, read when a
job asks for its place, so a change applies to the next job; `KnowledgeLocks.link`). A run is two steps.

1. **Deciding** (`ConceptLinker.decide`, slow, in parallel): the vectors, the nearest concepts of the library and the model
   decision, as above, against the concepts of the library as they are when the run looks. It **writes nothing** (but the
   vectors of concepts that lack one in the active space, made by one book at a time). The concepts a name would make exist
   only in the plan, each with the id it will have, and later groups of the same book have them among their options (their
   cosine is computed in memory), so the plan is what the serial run would have decided.
2. **Commit** (`LinkKnowledgeStage.commit`, short, one after the other): first the check that grows with the library is done
   without the lock (`ConceptLinker.precheck`, the same `verify` on a connection of its own, see below); then one transaction
   that takes the advisory lock `ConceptLinker.COMMIT_LOCK` (not the lock of OVERLAP), checks the plan again (`verify`, now
   only about what was created since the precheck), and writes the concepts, their vectors, the aliases and links (`write`),
   the mentions and relations, and removes what the book no longer has and the concepts nobody uses. The references follow
   the commit (they do not depend on concepts); the stage completes after them.

**The lock is tried, not waited for** (`CommitLocks`): a transaction that waits for an advisory lock holds a pooled connection
(the pool is `PL_DB_POOL_SIZE`, 10 by default, next to up to `PL_WORKERS` workers, their heartbeats and the requests), so the
commit only asks `pg_try_advisory_xact_lock`; when another commit holds it the transaction is given up at once, the stage
pauses without a connection (20 ms doubling to 400 ms, with jitter, cancellable) and tries again in a new transaction. The
OVERLAP commit does the same with its own lock (`OverlapStage.COMMIT_LOCK`). The time under the lock is logged ("lock held N ms
(verify, write)") and is in the result line ("commit N ms under the lock"); in the tests it is tens of milliseconds.

What the check looks at is what the plan did not see, all of it made by books that committed meanwhile:

- **Concepts created since a name was compared.** `concept.created_at` of a concept made by the commit is `clock_timestamp()`
  taken under the lock, so the timestamps are in the order of the commits (this relies on a clock of the database server that
  does not go back; the lock keeps two commits from writing at the same time). The instant a name was decided is the newest
  `created_at` the run could see, taken before the search of the name's group, and each check moves it to the newest it saw
  (`Entry.checked`); a concept created strictly after it that comes into the name's shortlist (cosine at or above
  `SHORTLIST_FLOOR` and among the best `SHORTLIST`) changes the options of the decision, so the name is decided again. The
  vectors of the newer concepts are read as arrays (`embedding::real[]`) and compared in memory, so the check costs the new
  concepts, not a search per name: 1,000 names against 1,500 new concepts of 1,024 dimensions take about 2 seconds
  (`LinkDeltaTimingTest`), and that work is done in the precheck, outside the lock; under the lock only the concepts created
  since the precheck are compared.
- **The name is a concept now** (an equal name, or an alias of it): the name is that concept without a question (`EXACT`).
  This is how two books that create "Eigenvalue" at once end with one concept (`normalized_name` is also unique, so a
  second one could not be written).
- **A concept the name was merged into, or was exactly, is gone**, or a reused link of an earlier run was moved or removed by
  another book's decision (a reused link takes the concept it has now).

The names found are decided again outside the lock (`redecide`: first the exact lookup, then the shortlist as it is now, with
the concepts the earlier groups of the book make; the model is asked only for those names, in their groups). A name that was
merged into a concept of this book that is no longer made is decided again too, and so is a later name that a concept made
newly by the repeat comes near. Then the commit is tried again (the run warns after 5 rounds and fails after 20, so that the engine runs it again against the library as it is then); the result line says "N names decided again at the commit". A
book that commits second therefore finds the concepts of the book that committed first, as if it had run after it.

**Order dependence.** A serial run is itself order dependent: the book that runs second finds the concepts of the first and
merges into them, the first never looked at the second. With several books the order is the order of the commits, and the result
equals the serial run in that order: every name sees the concepts of all the books that committed before its book, either because
its run looked after them or because the check decided it again. What can still differ from a serial run is what the model says
to a question it is asked again, and the order among equal cosines. The G1 caches (`BookPairs`, the aggregates) are keyed by the
books that are ready for discovery and read `concept_mention`; the mentions of a book change only in its commit transaction, so
a reader sees the graph of a book before or after its commit, never a part of it.

**Vectors and a space switch.** The vector of a concept made by a commit is the one of the plan's space; if another space became
active between the deciding and the commit, the concept has no vector in the new space, and the deciding of the next run makes it
(`ensureVectors`, one run at a time: a run waits for it with a cancellable wait, and finds nothing missing when it gets its
turn if another run made the vectors meanwhile).

**Failure and repeats.** The deciding writes nothing, so a run that is cancelled (lease lost, restart) or fails before its
commit leaves no trace and the retry decides again (the decision calls of that run are asked again); from the commit on the
decisions are in `book_concept_link`, so a run after a commit asks nothing. The commit is one transaction through the job's fence:
a lost lease writes nothing. A degraded run (names the model gave no answer for) commits what it has and the retry asks for the
rest. A rerun of a book that is ready for discovery works the same way: its old mentions and links are replaced in the commit.

`LinkConcurrencyIT` holds the runs of four books just before their first commit (`LinkKnowledgeStage.beforeCommit`), so that all
of them have decided against the empty library, and lets them commit in a fixed order (`afterCommit`): the concepts, aliases,
links and mention counts are those of the same books linked one after the other in that order (two books name "Builders" at
once, two name "Gardening", two name something that is "Builders"); with the check switched off (`recheck`) the merge of the
second book is lost.

## Tables

| Table | Holds |
|---|---|
| `knowledge_extraction` | One row per part answer: status, result (jsonb), `input_hash`; unique per book and hash |
| `concept`, `concept_alias`, `concept_embedding` | The library's concepts, their other names and the vector of each in the active embedding space |
| `concept_mention` | Where a book speaks of a concept: chunk, position, PDF page, kind, the statement |
| `concept_relation` | A relation of a type between two concepts that a book states, with the mention it rests on |
| `book_concept_link` | How a name of a book became a concept (`EXACT`, `MERGED`, `NEW`, `NEW_UNSURE`), with the input hash |

## API

- `GET /api/concepts/{id}`: name, description, aliases, every book that speaks of it with its mentions and example places
  (each with a `readerPath` to the passage), and the relations to other concepts. 404 `CONCEPT_NOT_FOUND`.
- `GET /api/concepts?shared=&q=&limit=`: concepts of the library, optionally only those of more than one book or matching a
  name.
- `GET /api/books/{id}/knowledge`: the book's graph at a glance, for checking a processed book: readiness for discovery, the
  counts (concepts, concepts shared with other books, mentions, relations, references, resolved references, cited-by,
  overlapping books and sections), what the extraction read, could not read (gaps) and skipped on purpose with the reason,
  the model calls the knowledge stages made by purpose, and the concepts with an example mention each and the other books
  that have the concept.

`/api/books/{id}/knowledge`, `/references`, `/cited-by` and `/overlaps` answer 404 `BOOK_NOT_FOUND` for a book that does not
exist. The cost of `/knowledge` counts the calls made about the book; the questions about the references of *other* books
that its arrival triggers are logged under those books (purpose `RESOLVE_REFERENCES`), and the result line of the book's
`LINK_KNOWLEDGE` says how many of its calls they were.
