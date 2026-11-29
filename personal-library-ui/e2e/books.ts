import { expect, type Page } from "@playwright/test";
import { tocAtBackBook } from "./tocPdf";

/** A title nobody else uses, so that a spec looks only at its own book. */
export function unique(prefix: string) {
  return `${prefix} ${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
}

/**
 * Uploads a generated PDF (by default the 23-page book of `tocAtBackBook`: two front pages numbered i and ii, so the
 * printed page n is PDF page n + 2) under the title, and waits until the book is ready for questions: chunked, embedded
 * in the active space, and its contents read. Returns the id of the book.
 */
export async function uploadIndexedBook(page: Page, title: string, pdf: Buffer = tocAtBackBook().pdf) {
  const name = `${title.replace(/\s+/g, "-")}.pdf`;
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: "application/pdf", buffer: pdf });
  await page.getByLabel("Title", { exact: true }).fill(title);
  await page.getByRole("button", { name: "Upload" }).click();
  await expect(page.getByTestId("upload-success")).toBeVisible({ timeout: 120_000 });
  await page.getByRole("button", { name: "Close" }).click();
  const { items } = (await (await page.request.get("/api/books?limit=200")).json()) as {
    items: { id: string; title: string }[];
  };
  const book = items.find((b) => b.title === title);
  if (!book) throw new Error(`Book ${title} not found`);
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
