# Recreation and the durability of links

Recreating the containers must not break a link the owner saved, in particular a citation link
(`/books/{id}/read?page=N&citation={id}&...`).

## What is recreated, what is kept

`scripts\recreate.ps1` removes the containers and starts them again (`docker compose down`, `up -d --build --wait`).
Kept: the database in the host directory (`PL_DATA_DIR`), which holds the books (PDFs as large objects), the extracted
text, the conversations and the citations with their highlight rectangles. Lost with `-WipeCache`: the `pl-cache`
volume, the disposable local copies of PDFs.

## The check: recreation with an empty cache

```powershell
cd personal-library-application
.\scripts\recreate.ps1 -WipeCache
```

Then open a citation link saved before (or follow a citation card). It must open the same PDF page with the passage marked,
and the book must still stream. Why it works: the citation (including its rectangles) is read from PostgreSQL; the PDF is
streamed from the large object with Range requests, never through the cache; a citation without stored rectangles
materialises the PDF into the empty cache once and stores them. Details:
[the service's citation topic](../../../personal-library-service/documentation/conversation/citations.md).

## The same check in the end-to-end stack

`recreate.ps1 -E2e [-Instance <name>]` does the same to the isolated end-to-end stack (project `pl-e2e` or
`pl-e2e-<name>`, `compose.e2e.yaml`, the ports and the data directory derived from `-Instance` by `Resolve-E2eStack` in `scripts/common.ps1`, the function `e2e.ps1` uses too,
so both always mean the same stack); it
does not check the branch and does not load API keys. The Playwright spec `e2e/recreation/citation-link.spec.ts` runs it
with `-WipeCache` and opens the link again; `e2e.ps1` exports `PL_E2E_INSTANCE` so that the spec aims at its own stack.

## Rules

- `recreate.ps1` without `-E2e` MUST stay refused off `master` (see [../testing/parallel-e2e.md](../testing/parallel-e2e.md)).
  Reason: it would replace the owner's containers and could migrate the real database.
- A feature MUST NOT keep anything the owner needs in the cache volume. Reason: `-WipeCache` and every volume loss delete it.
