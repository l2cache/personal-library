import { expect, test, type Page } from "@playwright/test";
import { tocAtBackBook } from "./tocPdf";

// Every test uploads its own uniquely named book and looks only at that book.

async function upload(page: Page, buffer: Buffer) {
  const name = `toc-${Date.now()}-${Math.random().toString(36).slice(2, 8)}.pdf`;
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: "application/pdf", buffer });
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
  return book.id;
}

test("chapter 3 in the reader's contents opens its first page, with the contents at the back of the book", async ({
  page,
}) => {
  const book = tocAtBackBook();
  const bookId = await upload(page, book.pdf);

  await expect
    .poll(
      async () =>
        (
          (await (await page.request.get(`/api/books/${bookId}/sections`)).json()) as {
            source: string | null;
          }
        ).source,
      { timeout: 90_000 },
    )
    .toBe("TOC");

  await page.goto(`/books/${bookId}/read`);
  const toc = page.getByTestId("toc");
  // six listed entries, the two front pages and the contents page itself
  await expect(toc.getByTestId("toc-entry")).toHaveCount(8);
  await toc.getByText("Chapter 3 Language").click();

  // printed page 9 is PDF page 11: two front pages come first and the book is numbered from the third
  await expect(page).toHaveURL(/page=11$/);
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-page-number", "11");
  await expect(page.getByTestId("page-indicator")).toHaveText("p. 9 · PDF 11");
  await expect(page.getByTestId("text-layer")).toContainText("page 11");

  // the PDF's own outline stays one click away
  await page.getByTestId("sidebar-switch").getByText("PDF outline").click();
  await expect(page.getByTestId("outline-empty")).toBeVisible();
});

test("the book page lists the chapters with printed and PDF pages and links into the reader", async ({
  page,
}) => {
  const bookId = await upload(page, tocAtBackBook().pdf);
  await page.goto(`/books/${bookId}`);

  const panel = page.getByTestId("contents-panel");
  await expect(panel).toBeVisible({ timeout: 90_000 });
  await expect(panel.getByTestId("contents-row")).toHaveCount(8);
  const row = panel.getByTestId("contents-row").filter({ hasText: "Chapter 2 Attention" });
  await expect(row.getByTestId("contents-page")).toHaveText("p. 5 · PDF 7");
  // the text no entry lists has sections of its own
  await expect(panel.getByTestId("contents-row").first()).toContainText("Front matter");
  await expect(panel.getByTestId("contents-row").last()).toContainText("Contents");
  await row.getByRole("link", { name: "Chapter 2 Attention" }).click();
  await expect(page).toHaveURL(/\/read\?page=7$/);
});
