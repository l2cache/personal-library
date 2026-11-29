import { expect, test, type Locator, type Page } from "@playwright/test";
import { askAboutBook, unique, uploadIndexedBook } from "./books";

// The highlight is measured, not just looked for: every rectangle of the overlay must lie on the page and over text
// that pdf.js draws on the page (the text layer), and the same address must mark the same place again.

interface Box {
  x: number;
  y: number;
  width: number;
  height: number;
}

async function boxOf(locator: Locator): Promise<Box> {
  const box = await locator.boundingBox();
  if (!box) throw new Error("element has no box");
  return box;
}

function overlap(a: Box, b: Box): number {
  const w = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x);
  const h = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y);
  return w > 0 && h > 0 ? w * h : 0;
}

/** Each overlay rectangle lies inside the page and covers a good part of some text-layer span. */
async function expectMarkOverText(page: Page) {
  const pageBox = await boxOf(page.getByTestId("pdf-page"));
  const rects = page.getByTestId("highlight-rect");
  await expect(rects.first()).toBeVisible();
  const spans = page.getByTestId("text-layer").locator("span");
  const spanBoxes: Box[] = [];
  for (let i = 0; i < (await spans.count()); i++) {
    const b = await spans.nth(i).boundingBox();
    if (b && b.width > 0) spanBoxes.push(b);
  }
  expect(spanBoxes.length).toBeGreaterThan(0);
  for (let i = 0; i < (await rects.count()); i++) {
    const r = await boxOf(rects.nth(i));
    expect(r.x).toBeGreaterThanOrEqual(pageBox.x - 1);
    expect(r.y).toBeGreaterThanOrEqual(pageBox.y - 1);
    expect(r.x + r.width).toBeLessThanOrEqual(pageBox.x + pageBox.width + 1);
    expect(r.y + r.height).toBeLessThanOrEqual(pageBox.y + pageBox.height + 1);
    const best = Math.max(...spanBoxes.map((s) => overlap(r, s) / (r.width * r.height)));
    expect(best, `rectangle ${i} covers text`).toBeGreaterThan(0.4);
  }
}

test("a citation opens its page with the passage marked over the text, both page numbers visible", async ({ page }) => {
  const title = unique("Highlighted Book");
  const bookId = await uploadIndexedBook(page, title);
  const { citationId, readerPath } = await askAboutBook(page, title);

  await page.getByTestId("citation-open").click();

  await expect(page).toHaveURL(new RegExp(`/books/${bookId}/read\\?page=\\d+&citation=${citationId}`));
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true");
  await expectMarkOverText(page);
  // "printed page 23 appears on book page 41": here printed n is PDF page n + 2
  const pages = (await page.getByTestId("reader-citation-pages").textContent()) ?? "";
  const match = /pp?\. (\d+)(?:–\d+)? · PDF pp?\. (\d+)(?:–\d+)?/.exec(pages);
  expect(match, `both page numbers in "${pages}"`).not.toBeNull();
  expect(Number(match![2]) - Number(match![1])).toBe(2);
  await expect(page.getByTestId("page-indicator")).toContainText(`p. ${match![1]} · PDF ${match![2]}`);
  await expect(page.getByTestId("reader-highlight-marked")).toContainText("Marked on PDF");
  await expect(page.getByTestId("reader-citation-excerpt")).toContainText("Some words of running text");

  // the stored citation says the same
  const citation = (await (await page.request.get(`/api/citations/${citationId}`)).json()) as {
    highlight: { status: string; pages: { page: number; rects: unknown[] }[] };
    textGeneration: number;
    charStart: number;
    charEnd: number;
    pdfPage: number;
  };
  expect(citation.highlight.status).toBe("LOCATED");
  expect(citation.highlight.pages.length).toBeGreaterThan(0);

  // a passage link of the search page (no citation) marks the same place
  await page.goto(`/books/${bookId}/read?page=${citation.pdfPage}&hl=${citation.charStart}-${citation.charEnd}&gen=${citation.textGeneration}`);
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true");
  await expectMarkOverText(page);
  await expect(page.getByTestId("reader-citation-pages")).toHaveCount(0);

  // a link made for another text of the book cannot be marked, and the reader says so
  await page.goto(`/books/${bookId}/read?page=${citation.pdfPage}&hl=${citation.charStart}-${citation.charEnd}&gen=${citation.textGeneration + 1000}`);
  await expect(page.getByTestId("reader-highlight-note")).toContainText("extracted again");
  await expect(page.getByTestId("highlight-rect")).toHaveCount(0);

  expect(readerPath).toContain(citationId);
});
