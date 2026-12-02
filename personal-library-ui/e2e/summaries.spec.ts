import { expect, test } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";
import { tocAtBackBook } from "./tocPdf";

// The stub model writes a summary of the first words of the text and names the first passages as its support, so a
// book whose chapters have enough text gets a summary per chapter and one for the book without any real model.

test("the summaries of a book are read on the book page, open the reader at a passage, and are reachable in the reader", async ({
  page,
}) => {
  test.setTimeout(240_000);
  const title = unique("Summarised Reading Book");
  const bookId = await uploadIndexedBook(page, title, tocAtBackBook(undefined, true).pdf);

  await expect
    .poll(
      async () => {
        const o = (await (await page.request.get(`/api/books/${bookId}/summaries`)).json()) as { state: string };
        return o.state;
      },
      { timeout: 180_000 },
    )
    .toBe("DONE");

  await page.goto(`/books/${bookId}`);
  const section = page.getByTestId("summaries-section");
  await expect(section).toBeVisible();
  await expect(section.getByTestId("book-summary")).toContainText("The whole book");

  await section.getByRole("button", { name: /Chapter 2 Attention/ }).click();
  const chapter = section.getByTestId("summary-section").filter({ hasText: "Chapter 2 Attention" });
  await expect(chapter.getByTestId("summary-text")).toBeVisible();
  await expect(chapter.getByTestId("summary-made")).toContainText("words");

  // a passage the summary rests on opens in the reader
  await chapter.getByTestId("summary-support").first().click();
  await expect(page).toHaveURL(
    (url) => url.pathname === `/books/${bookId}/read` && /^[0-9]+-[0-9]+$/.test(url.searchParams.get("hl") ?? ""),
  );

  // the reader shows the summary of the section the page is in
  await page.getByTestId("reader-summary-toggle").click();
  const panel = page.getByTestId("reader-summary");
  await expect(panel.getByTestId("reader-summary-title")).toContainText("Chapter 2 Attention");
  await expect(panel.getByTestId("summary-text")).toBeVisible();
  await panel.getByRole("button", { name: "Close summary" }).click();
  await expect(panel).toBeHidden();

  // "Read this section" from the book page
  await page.goto(`/books/${bookId}`);
  await page.getByTestId("summaries-section").getByRole("button", { name: /Chapter 3 Language/ }).click();
  await page.getByTestId("read-section").first().click();
  await expect(page).toHaveURL((url) => url.pathname === `/books/${bookId}/read` && url.searchParams.has("page"));
});
