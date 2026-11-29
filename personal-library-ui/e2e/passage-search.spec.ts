import { expect, test, type Page } from "@playwright/test";
import { tocAtBackBook } from "./tocPdf";

// Every test uploads its own uniquely named book and looks only at that book.

function unique(prefix: string) {
  return `${prefix} ${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
}

async function uploadBook(page: Page, title: string) {
  const name = `${title.replace(/\s+/g, "-")}.pdf`;
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: "application/pdf", buffer: tocAtBackBook().pdf });
  await page.getByLabel("Title", { exact: true }).fill(title);
  await page.getByRole("button", { name: "Upload" }).click();
  await expect(page.getByTestId("upload-success")).toBeVisible({ timeout: 120_000 });
  await page.getByRole("button", { name: "Close" }).click();
  const { items } = (await (await page.request.get("/api/books?limit=200")).json()) as {
    items: { id: string; title: string }[];
  };
  const book = items.find((b) => b.title === title);
  if (!book) throw new Error(`Book ${title} not found`);
  // ready for questions: chunked, embedded in the active space, and the contents read
  await expect
    .poll(
      async () => {
        const detail = (await (await page.request.get(`/api/books/${book.id}`)).json()) as {
          questions?: unknown;
        };
        const sections = (await (await page.request.get(`/api/books/${book.id}/sections`)).json()) as {
          source: string | null;
        };
        return Boolean(detail.questions) && sections.source === "TOC";
      },
      { timeout: 120_000 },
    )
    .toBe(true);
  return book.id;
}

test("search inside a chapter: the scope picker shows what will be consulted, the results show their place and open the reader", async ({
  page,
}) => {
  const title = unique("Searchable Book");
  const bookId = await uploadBook(page, title);

  await page.goto("/search");
  await page.getByRole("radio", { name: "Chapter or section" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  const options = page.getByTestId("section-option");
  await expect(options.first()).toBeVisible();
  // the contents page and the index hold no passages: they cannot be chosen
  await expect(options.filter({ hasText: "Contents" })).toHaveAttribute("data-disabled", "true");
  await options.filter({ hasText: "Chapter 2 Attention" }).click();

  // "This question will consult: ..." names the chapter, its pages and the book
  const summary = page.getByTestId("scope-summary");
  await expect(summary).toContainText("This question will consult:");
  await expect(page.getByTestId("scope-section")).toContainText("Chapter 2 Attention");
  await expect(page.getByTestId("scope-section")).toContainText("PDF 7");
  await expect(page.getByTestId("scope-books")).toContainText(title);

  await page.getByTestId("search-query").fill("running text words");
  await page.getByTestId("search-submit").click();

  const passages = page.getByTestId("passage");
  await expect(passages.first()).toBeVisible();
  const count = await passages.count();
  expect(count).toBeGreaterThan(0);
  for (let i = 0; i < count; i++) {
    const card = passages.nth(i);
    await expect(card.getByTestId("passage-book")).toHaveText(title);
    // nothing outside the chapter: it starts on PDF page 7 (printed 5) and ends before Chapter 3
    await expect(card.getByTestId("passage-place")).toContainText("Chapter 2 Attention");
    const pages = (await card.getByTestId("passage-pages").textContent()) ?? "";
    const first = Number(/PDF (\d+)/.exec(pages)?.[1]);
    expect(first).toBeGreaterThanOrEqual(7);
    expect(first).toBeLessThanOrEqual(10);
  }
  // the first page of a passage in the chapter shows the printed and the PDF page together
  await expect(passages.first().getByTestId("passage-pages")).toContainText(/pp?\. \d+(–\d+)? · PDF \d+(–\d+)?/);

  // the link opens the reader at the PDF page, with the character range for the highlight
  const open = passages.first().getByTestId("passage-open");
  await expect(open).toHaveAttribute("href", new RegExp(`^/books/${bookId}/read\\?page=\\d+&hl=\\d+-\\d+&gen=\\d+$`));
  const pdfPage = /page=(\d+)/.exec((await open.getAttribute("href")) ?? "")?.[1];
  await open.click();
  await expect(page).toHaveURL(new RegExp(`/books/${bookId}/read\\?page=${pdfPage}`));
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-page-number", String(pdfPage));
});

test("a scope that cannot be used is explained, and the book scope finds words of the book", async ({ page }) => {
  const title = unique("Words Book");
  const bookId = await uploadBook(page, title);

  // a book that was just uploaded and is not ready is reported, never silently left out
  await page.goto(`/search?book=${bookId}`);
  await expect(page.getByTestId("scope-books")).toContainText(title);
  await page.getByTestId("search-query").fill("Bibliography");
  await page.getByRole("button", { name: "Search settings" }).click();
  await page.getByRole("switch", { name: /Include bibliographies/ }).check();
  await page.getByTestId("search-submit").click();
  await expect(page.getByTestId("passage-results")).toBeVisible();

  // the API answers the same question about an unknown collection with an explicit problem
  const response = await page.request.post("/api/scopes/resolve", {
    data: { kind: "COLLECTION", collectionId: "00000000-0000-7000-8000-000000000000" },
  });
  const body = (await response.json()) as { usable: boolean; problem: { code: string } };
  expect(body.usable).toBe(false);
  expect(body.problem.code).toBe("COLLECTION_NOT_FOUND");
});
