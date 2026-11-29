import { expect, test } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";

// The stub model profile answers deterministically: "According to <title>, <first sentence of the passage> [P1]."
// The fixture book (generated, never committed) has two front pages numbered i and ii, so a printed page is two less
// than its PDF page: a citation that shows only one of them would be wrong.

test("ask about one book in strict mode: the chip shows both page numbers and opens the reader at the PDF page", async ({
  page,
}) => {
  const title = unique("Askable Book");
  const bookId = await uploadIndexedBook(page, title);

  await page.goto("/conversations");
  await page.getByTestId("new-conversation").click();
  await expect(page).toHaveURL(/\/conversations\/new$/);
  await page.getByRole("radio", { name: "One book" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  await expect(page.getByTestId("scope-books")).toContainText(title);
  await expect(page.getByRole("radio", { name: /Strict library/ })).toBeChecked();

  await page.getByTestId("composer-text").fill("Some words of running text on a page");
  await page.getByTestId("composer-send").click();

  // the answer is written, checked and stored; the address becomes that of the conversation
  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  const answer = page.getByTestId("answer").last();
  await expect(answer).toHaveAttribute("data-state", "complete");
  await expect(answer.getByTestId("answer-body")).toContainText("According to");
  await expect(answer.getByTestId("unsupported-claims")).toHaveCount(0);

  const chip = answer.getByTestId("citation-chip").first();
  await expect(chip).toBeVisible();
  await chip.click();
  const card = page.getByTestId("citation-card");
  await expect(card).toContainText(title);
  const pages = (await card.getByTestId("citation-pages").textContent()) ?? "";
  const match = /pp?\. (\d+)(?:–\d+)? · PDF pp?\. (\d+)(?:–\d+)?/.exec(pages);
  expect(match, `both page numbers in "${pages}"`).not.toBeNull();
  const printed = Number(match![1]);
  const pdfPage = Number(match![2]);
  expect(pdfPage - printed).toBe(2);

  await card.getByTestId("citation-open").click();
  await expect(page).toHaveURL(new RegExp(`/books/${bookId}/read\\?page=${pdfPage}(&|$)`));
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-page-number", String(pdfPage));

  // the conversation is listed with its question, grounding and scope
  await page.goto("/conversations");
  const row = page.getByTestId("conversation-row").first();
  await expect(row).toContainText("Strict library");
  await expect(row).toContainText("One book");
  await expect(row.getByTestId("conversation-questions")).toHaveText("1");
});

test("ask about the books selected in the library: the scope is prefilled", async ({ page }) => {
  const title = unique("Selected Book");
  const bookId = await uploadIndexedBook(page, title);

  await page.goto(`/?q=${encodeURIComponent(title)}`);
  await page.getByTestId("select-books-toggle").click();
  await page.getByRole("checkbox", { name: `Select ${title}` }).check();
  await page.getByTestId("ask-about-books").click();

  await expect(page).toHaveURL(new RegExp(`/conversations/new\\?books=${bookId}$`));
  await expect(page.getByRole("radio", { name: "Selected books" })).toBeChecked();
  await expect(page.getByTestId("scope-books")).toContainText(title);
  await expect(page.getByTestId("composer-send")).toBeDisabled();
  await page.getByTestId("composer-text").fill("Some words of running text");
  await expect(page.getByTestId("composer-send")).toBeEnabled();
});
