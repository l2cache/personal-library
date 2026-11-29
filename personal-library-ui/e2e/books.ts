import { expect, type Page } from "@playwright/test";
import { tocAtBackBook } from "./tocPdf";

/** A title nobody else uses, so that a spec looks only at its own book. */
export function unique(prefix: string) {
  return `${prefix} ${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
}

/**
 * Uploads a generated PDF (by default the 23-page book of `tocAtBackBook`: two front pages numbered i and ii, so the
 * printed page n is PDF page n + 2) under the title, and waits until the book is ready for questions: chunked, embedded
 * in the active space, and its contents read. With `author` the book is uploaded under that author. Returns the id of the book.
 */
export async function uploadIndexedBook(
  page: Page,
  title: string,
  pdf: Buffer = tocAtBackBook().pdf,
  author?: string,
) {
  const name = `${title.replace(/\s+/g, "-")}.pdf`;
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: "application/pdf", buffer: pdf });
  await page.getByLabel("Title", { exact: true }).fill(title);
  if (author) {
    const box = page.getByLabel("Authors", { exact: true }).and(page.locator('input:not([type="hidden"])'));
    await box.fill(author);
    await box.press("Enter");
  }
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

/**
 * Asks a question about one book in strict mode through the UI, waits for the stored answer and returns the first
 * citation as the service has it (`GET /api/citations/{id}`), found through the chip's reader link.
 */
export async function askAboutBook(page: Page, title: string, question = "Some words of running text on a page") {
  await page.goto("/conversations");
  await page.getByTestId("new-conversation").click();
  await page.getByRole("radio", { name: "One book" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  await expect(page.getByTestId("scope-books")).toContainText(title);
  await page.getByTestId("composer-text").fill(question);
  await page.getByTestId("composer-send").click();
  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  const answer = page.getByTestId("answer").last();
  await expect(answer).toHaveAttribute("data-state", "complete");
  const chip = answer.getByTestId("citation-chip").first();
  await expect(chip).toBeVisible();
  await chip.click();
  const href = await page.getByTestId("citation-open").getAttribute("href");
  const id = /citation=([0-9a-f-]{36})/.exec(href ?? "")?.[1];
  if (!id) throw new Error(`No citation in ${href}`);
  return { citationId: id, readerPath: href! };
}