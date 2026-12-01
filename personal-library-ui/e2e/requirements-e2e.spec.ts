import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test, type Page } from "@playwright/test";

// The example end-to-end check of the requirements, in two phases with a recreation of the stack in between (the
// script `e2e.ps1 -Scenario requirements` runs phase 1, removes the containers and the cache volume, starts the stack
// again and runs phase 2; PL_E2E_PHASE selects the phase). The two sample books are written by
// `gradlew generateSamplePdfs` to the directory in PL_SAMPLES_DIR; the same file runs against the real vendors with
// `-Live` (then only PL_E2E_TIMEOUT_MINUTES differs).
//
// "I upload a book whose contents are at the back and choose batch indexing. I find its cover in the catalog and read
// it while indexing is pending. Once ready, I compare it with a second title in strict library mode. I follow a
// citation for each author, reopen the conversation after container recreation, and use the same links to inspect the
// highlighted passages."

const phase = process.env.PL_E2E_PHASE;
const samples = process.env.PL_SAMPLES_DIR ?? resolve(process.cwd(), "..", "..", "personal-library-data", "samples");
// one state file per stack (the script sets PL_E2E_STATE), so two runs from one checkout do not overwrite each other
const stateFile = process.env.PL_E2E_STATE ?? resolve(process.cwd(), "e2e", ".state", "urls.json");
const live = process.env.PL_E2E_LIVE === "1";
const minutes = Number(process.env.PL_E2E_TIMEOUT_MINUTES ?? "5");
const wait = minutes * 60_000;

const bookA = {
  file: "boundaries-by-responsibility.pdf",
  title: "Service Boundaries by Responsibility",
  author: "Maren Okafor",
  offset: 2, // printed page n is PDF page n + 2
};
const bookB = {
  file: "boundaries-by-change.pdf",
  title: "Service Boundaries by Change",
  author: "Tomas Lindqvist",
  offset: 3,
};

interface SavedCitation {
  author: string;
  bookId: string;
  readerPath: string;
  printed: number;
  pdfPage: number;
  rects: number;
}
interface State {
  conversationUrl: string;
  bookAId: string;
  bookASha256: string;
  citations: SavedCitation[];
}

async function upload(page: Page, book: typeof bookA, indexingMode: "BATCH" | "SYNC") {
  const buffer = readFileSync(resolve(samples, book.file));
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page.locator('input[type="file"]').setInputFiles({ name: book.file, mimeType: "application/pdf", buffer });
  await page.getByLabel("Title", { exact: true }).fill(book.title);
  const authors = page.getByLabel("Authors", { exact: true }).and(page.locator('input:not([type="hidden"])'));
  await authors.fill(book.author);
  await authors.press("Enter");
  await page.getByLabel("Indexing mode").selectOption(indexingMode);
  await page.getByRole("button", { name: "Upload" }).click();
  await expect(page.getByTestId("upload-success")).toBeVisible({ timeout: 120_000 });
  await page.getByRole("button", { name: "Close" }).click();
  const { items } = (await (await page.request.get("/api/books?limit=200")).json()) as {
    items: { id: string; title: string }[];
  };
  const found = items.find((b) => b.title === book.title);
  if (!found) throw new Error(`Book ${book.title} not found`);
  return { id: found.id, sha256: createHash("sha256").update(buffer).digest("hex") };
}

/** Both page numbers of the reader's citation line, and the highlight, checked against the offset of the book. */
async function expectCitationInReader(page: Page, offset: number, rects?: number) {
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true", { timeout: 60_000 });
  await expect(page.getByTestId("highlight-rect").first()).toBeVisible();
  await expect(page.getByTestId("reader-highlight-marked")).toContainText("Marked on PDF");
  const line = (await page.getByTestId("reader-citation-pages").textContent()) ?? "";
  const match = /pp?\. (\d+)(?:–\d+)? · PDF pp?\. (\d+)(?:–\d+)?/.exec(line);
  expect(match, `printed and PDF page in "${line}"`).not.toBeNull();
  const printed = Number(match![1]);
  const pdfPage = Number(match![2]);
  expect(pdfPage - printed).toBe(offset);
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-page-number", String(pdfPage));
  await expect(page.getByTestId("page-indicator")).toContainText(`p. ${printed} · PDF ${pdfPage}`);
  const count = await page.getByTestId("highlight-rect").count();
  if (rects !== undefined) expect(count).toBe(rects);
  return { printed, pdfPage, rects: count };
}

test.describe("phase 1: upload, indexing, comparison, citations", () => {
  test.skip(phase !== "1", "runs as phase 1 of e2e.ps1 -Scenario requirements");

  test("a book with its contents at the back is catalogued, read while indexing is pending, and compared with a second title", async ({
    page,
  }) => {
    test.setTimeout(wait * 4 + 5 * 60_000);

    // 1. book A: contents at the back, batch indexing
    const a = await upload(page, bookA, "BATCH");

    // 2. its cover and identifying details in the catalog, with indexing still pending
    await page.goto("/");
    const card = page.getByTestId("book-card").filter({ hasText: bookA.title });
    await expect(card).toHaveCount(1);
    await expect(card.getByTestId("book-authors")).toHaveText(bookA.author);
    const cover = card.getByRole("img", { name: `Cover of ${bookA.title}` });
    await expect.poll(() => cover.evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth)).toBeGreaterThan(0);
    await expect(card.getByTestId("readiness-badge")).toHaveText("Catalogued · indexing pending (batch)", {
      timeout: 60_000,
    });

    // 3. it is read while the badge says pending
    await card.getByRole("link", { name: `Read ${bookA.title}` }).click();
    await expect(page).toHaveURL(new RegExp(`/books/${a.id}/read`));
    await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true", { timeout: 60_000 });
    await page.goto("/");
    await expect(
      page.getByTestId("book-card").filter({ hasText: bookA.title }).getByTestId("readiness-badge"),
    ).toHaveText("Catalogued · indexing pending (batch)");

    // 4. the contents at the back list the chapters: the book page links them to the PDF page (printed 4 is PDF 6)
    await page.goto(`/books/${a.id}`);
    const contents = page.getByTestId("contents-panel");
    await expect(contents).toBeVisible({ timeout: wait });
    const row = contents.getByTestId("contents-row").filter({ hasText: "Chapter 2 Data Ownership" });
    await expect(row.getByTestId("contents-page")).toHaveText(`p. 4 · PDF ${4 + bookA.offset}`);

    // 5. ready for questions
    await expect(page.getByTestId("readiness-badge").first()).toHaveText("Ready for questions", { timeout: wait });

    // 6. book B, contents at the front, synchronous
    const b = await upload(page, bookB, "SYNC");
    await page.goto(`/books/${b.id}`);
    await expect(page.getByTestId("readiness-badge").first()).toHaveText("Ready for questions", { timeout: wait });
    const sectionsB = (await (await page.request.get(`/api/books/${b.id}/sections`)).json()) as { source: string | null };
    expect(sectionsB.source).toBe("TOC");

    // 7. a conversation over the selected books A and B, strict library, compare
    await page.goto(`/conversations/new?books=${a.id}&books=${b.id}`);
    await expect(page.getByRole("radio", { name: "Selected books" })).toBeChecked();
    await expect(page.getByRole("radio", { name: /Strict library/ })).toBeChecked();
    if (live) {
      // a live run asks with Haiku (the repository rule for live checks)
      await page.getByTestId("model-select").click();
      await page.getByRole("option", { name: "anthropic/claude-haiku-5-5" }).click();
    }
    await page.getByTestId("intent-select").click();
    await page.getByRole("option", { name: "Compare authors" }).click();
    await page.getByTestId("composer-text").fill("The author on the service boundary");
    await page.getByTestId("composer-send").click();
    await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
    const conversationUrl = new URL(page.url()).pathname;
    const answer = page.getByTestId("answer").last();
    await expect(answer).toHaveAttribute("data-state", "complete", { timeout: wait });
    const view = answer.getByTestId("comparison-view");
    await expect(view).toHaveAttribute("data-outcome", "COMPARED");
    // strict: every claim is supported. The stub guarantees it; a real model may leave a claim marked, which the live run
    // reports for the owner instead of failing on it.
    const unsupported = await answer.getByTestId("unsupported-claims").count();
    if (live) {
      test.info().annotations.push({ type: "unsupported-claims", description: String(unsupported) });
      console.log(`live run: ${unsupported} unsupported-claims block(s) in the strict comparison`);
    } else {
      expect(unsupported).toBe(0);
    }
    const columns = view.getByTestId("voice-column");
    await expect(columns).toHaveCount(2);
    await expect(columns.filter({ hasText: bookA.author })).toHaveCount(1);
    await expect(columns.filter({ hasText: bookB.author })).toHaveCount(1);

    // 8. one citation per author, each opening its own book at the cited page with the passage marked
    const citations: SavedCitation[] = [];
    const panel = view.getByTestId("evidence-panel");
    for (const [book, id] of [
      [bookA, a.id],
      [bookB, b.id],
    ] as const) {
      await panel.getByRole("tab", { name: book.author }).click();
      const cards = panel.getByTestId("evidence-citation");
      await expect(cards.first()).toBeVisible();
      for (const text of await cards.allTextContents()) expect(text).toContain(book.title);
      const open = cards.first().getByTestId("evidence-open");
      const readerPath = (await open.getAttribute("href")) ?? "";
      expect(readerPath).toContain(`/books/${id}/read?`);
      expect(readerPath).toContain("citation=");
      await open.click();
      await expect(page).toHaveURL(new RegExp(`/books/${id}/read\\?`));
      const seen = await expectCitationInReader(page, book.offset);
      citations.push({ author: book.author, bookId: id, readerPath, ...seen });
      await page.goto(conversationUrl);
      await expect(page.getByTestId("comparison-view").first()).toBeVisible();
    }

    mkdirSync(resolve(stateFile, ".."), { recursive: true });
    const state: State = { conversationUrl, bookAId: a.id, bookASha256: a.sha256, citations };
    writeFileSync(stateFile, JSON.stringify(state, null, 2));
  });
});

test.describe("phase 2: the same links after the stack was recreated with an empty cache", () => {
  test.skip(phase !== "2", "runs as phase 2 of e2e.ps1 -Scenario requirements");

  test("the conversation, both citation links and the download of book A are the same as before", async ({ page }) => {
    test.setTimeout(wait + 5 * 60_000);
    const state = JSON.parse(readFileSync(stateFile, "utf8")) as State;

    // the conversation is read from PostgreSQL: question, comparison of both authors and the same evidence links
    await page.goto(state.conversationUrl);
    await expect(page.getByTestId("question")).toContainText("The author on the service boundary");
    const answer = page.getByTestId("answer").last();
    await expect(answer).toHaveAttribute("data-state", "complete");
    const view = answer.getByTestId("comparison-view");
    await expect(view.getByTestId("voice-column")).toHaveCount(2);
    await expect(view.getByTestId("voice-column").filter({ hasText: bookA.author })).toHaveCount(1);
    await expect(view.getByTestId("voice-column").filter({ hasText: bookB.author })).toHaveCount(1);
    for (const c of state.citations) {
      await view.getByTestId("evidence-panel").getByRole("tab", { name: c.author }).click();
      await expect(
        view.getByTestId("evidence-open").and(page.locator(`[href="${c.readerPath}"]`)).first(),
      ).toBeVisible();
    }

    // the saved citation links open the same pages with the same passages marked
    for (const c of state.citations) {
      await page.goto(c.readerPath);
      const seen = await expectCitationInReader(page, c.pdfPage - c.printed, c.rects);
      expect(seen.printed).toBe(c.printed);
      expect(seen.pdfPage).toBe(c.pdfPage);
    }

    // the database is on the host: its directory (PL_E2E_DATA_DIR, set by the script) outlived the containers
    const dataDir = process.env.PL_E2E_DATA_DIR;
    expect(dataDir, "PL_E2E_DATA_DIR").toBeTruthy();
    expect(existsSync(resolve(dataDir!, "postgres"))).toBe(true);
    expect(readdirSync(resolve(dataDir!, "postgres")).length).toBeGreaterThan(0);

    // the book A the library serves is byte for byte the file that was uploaded
    const download = await page.request.get(`/api/books/${state.bookAId}/file?download=true`);
    expect(download.status()).toBe(200);
    expect(createHash("sha256").update(await download.body()).digest("hex")).toBe(state.bookASha256);
  });
});
