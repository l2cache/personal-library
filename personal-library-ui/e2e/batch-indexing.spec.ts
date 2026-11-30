import { expect, test, type Page } from "@playwright/test";
import { tocAtBackBook } from "./tocPdf";

// The book is uploaded with batch indexing. The e2e stack's stub vendor keeps every batch "in progress" for a few
// seconds (see compose.e2e.yaml), which is long enough to look at the pending state.

async function uploadBatch(page: Page, buffer: Buffer) {
  const name = `batch-${Date.now()}-${Math.random().toString(36).slice(2, 8)}.pdf`;
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: "application/pdf", buffer });
  await page.getByLabel("Indexing mode").selectOption("BATCH");
  await page.getByRole("button", { name: "Upload" }).click();
  await expect(page.getByTestId("upload-success")).toBeVisible({
    timeout: 120_000,
  });
  await page.getByRole("button", { name: "Close" }).click();
  const { items } = (await (
    await page.request.get("/api/books?limit=200")
  ).json()) as { items: { id: string; originalFilename: string }[] };
  const book = items.find((b) => b.originalFilename === name);
  if (!book) throw new Error(`Book ${name} not found`);
  return { id: book.id, name };
}

test("a batch-indexed book is in the catalog and readable while indexing is pending, then becomes ready by itself", async ({
  page,
}) => {
  // Two stub batches of 12 s each, one after the other, plus upload and identification.
  test.setTimeout(180_000);
  const { id, name } = await uploadBatch(page, tocAtBackBook().pdf);

  // 1. pending: the card says so, the processing panel names the vendor batch
  await page.goto("/");
  const card = page.getByTestId("book-card").filter({ hasText: name.replace(/\.pdf$/, "") });
  await expect(card.getByTestId("readiness-badge")).toHaveText(
    "Catalogued · indexing pending (batch)",
    { timeout: 60_000 },
  );
  await expect(card.getByTestId("batch-hint")).toContainText("Batch submitted");
  await expect(card.getByTestId("batch-hint")).toContainText(/\d+ of \d+ requests? done/);
  await page.goto(`/books/${id}`);
  const panel = page.getByTestId("processing-panel");
  await expect(panel.getByTestId("indexing-mode-value")).toHaveText("batch");
  await expect(
    panel.getByTestId("stage-TOC_PARSE").getByTestId("stage-status"),
  ).toHaveText("Awaiting batch", { timeout: 30_000 });
  await expect(
    panel.getByTestId("stage-TOC_PARSE").getByTestId("stage-batch"),
  ).toContainText("Indexing pending: batch submitted");
  await expect(
    panel.getByTestId("stage-TOC_PARSE").getByTestId("stage-batch"),
  ).toContainText(/\d+ of \d+ requests? done/);

  // 2. the book can be read meanwhile
  await page.goto(`/books/${id}/read?page=5`);
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true");
  await expect(page.getByTestId("page-indicator")).toContainText("PDF 5");

  // 3. the batches end: ready for questions without any action
  await page.goto(`/books/${id}`);
  await expect(page.getByTestId("readiness-badge").first()).toHaveText(
    "Ready for questions",
    { timeout: 120_000 },
  );
  await expect(
    page.getByTestId("processing-panel").getByTestId("processing-progress"),
  ).toHaveText("13 of 13 stages finished", { timeout: 60_000 }); // the tags, categories, summaries and knowledge stages follow the embeddings
  await expect(
    page.getByTestId("processing-panel").getByTestId("stage-EMBED").getByTestId("stage-detail"),
  ).toContainText("batch API");
  await expect(page.getByTestId("processing-panel").getByTestId("switch-indexing-mode")).toHaveCount(0);
});

test("a waiting batch book can be switched to synchronous indexing and finishes at once", async ({ page }) => {
  test.setTimeout(120_000);
  const { id } = await uploadBatch(page, tocAtBackBook().pdf);
  await page.goto(`/books/${id}`);
  const panel = page.getByTestId("processing-panel");
  await expect(
    panel.getByTestId("stage-TOC_PARSE").getByTestId("stage-status"),
  ).toHaveText("Awaiting batch", { timeout: 60_000 });

  await panel.getByRole("button", { name: "Switch to synchronous indexing" }).click();

  await expect(panel.getByTestId("indexing-mode-value")).toHaveText("synchronous");
  await expect(panel.getByTestId("processing-progress")).toHaveText("13 of 13 stages finished", {
    timeout: 60_000,
  });
  await expect(page.getByTestId("readiness-badge").first()).toHaveText("Ready for questions");
});
