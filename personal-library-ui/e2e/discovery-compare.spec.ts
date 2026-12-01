import { expect, test } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";
import { tocAtBackBook } from "./tocPdf";

// Two books by different authors say something about one concept (a word only they use). The stub models read that
// concept from both, so "Compare approaches" finds the pair, the stub stance decision calls it a conflict, and each
// author's side opens the reader; the book page lists the other book as related and "Assess overlap" compares the pair.

async function discoveryReady(page: import("@playwright/test").Page, id: string) {
  await expect
    .poll(
      async () => {
        const detail = (await (await page.request.get(`/api/books/${id}`)).json()) as { discoveryReadyAt?: string | null };
        return Boolean(detail.discoveryReadyAt);
      },
      { timeout: 150_000 },
    )
    .toBe(true);
}

test("compare the approaches of two authors, see the related book and assess the overlap of the pair", async ({ page }) => {
  test.setTimeout(480_000);
  const first = unique("Compare Book One");
  const second = unique("Compare Book Two");
  const token = `zq${Math.random().toString(36).slice(2, 8).replace(/[0-9]/g, "x")}`;
  const idOne = await uploadIndexedBook(
    page,
    first,
    tocAtBackBook(`${token} supports a method. ${token} is used with the method in practice.`).pdf,
    unique("Author One"),
  );
  const idTwo = await uploadIndexedBook(
    page,
    second,
    tocAtBackBook(`${token} however has a limitation. ${token} fails when the method is applied.`).pdf,
    unique("Author Two"),
  );
  await discoveryReady(page, idOne);
  await discoveryReady(page, idTwo);

  // conflicting opinions: each author's side with its own book and a place that opens the reader
  await page.goto("/discovery?tab=compare");
  await page.getByTestId("compare-text").fill(token);
  await page.getByTestId("compare-submit").click();
  const items = page.getByTestId("approach-item");
  await expect(items.first()).toBeVisible({ timeout: 90_000 });
  const sides = items.first().getByTestId("approach-side");
  await expect(sides).toHaveCount(2);
  const books = await sides.getByTestId("approach-book").evaluateAll((els) => els.map((e) => e.getAttribute("href")));
  expect(books.sort()).toEqual([`/books/${idOne}`, `/books/${idTwo}`].sort());
  await sides.first().getByTestId("approach-open").click();
  await expect(page).toHaveURL(/\/books\/[0-9a-f-]{36}\/read[?]page=[0-9]+/);

  // alternatives: the stub decision calls the pair a conflict, so it is listed apart and says where it is
  await page.goto("/discovery?tab=compare");
  await page.getByText("Alternative solutions").click();
  await page.getByTestId("compare-text").fill(token);
  await page.getByTestId("compare-submit").click();
  await expect(page.getByTestId("discovery-run")).toBeVisible({ timeout: 90_000 });
  await expect(page.getByTestId("approach-item")).toHaveCount(0);
  await expect(page.getByTestId("run-note").filter({ hasText: /alternative/i }).first()).toBeVisible();
  await expect(page.getByTestId("rejected-pairs")).toBeVisible();

  // the book page: the other book is related, with the reason
  await page.goto(`/books/${idOne}`);
  const related = page.getByTestId("related-book").filter({ hasText: second });
  await expect(related).toBeVisible({ timeout: 30_000 });
  await expect(related.getByTestId("related-reason").first()).toBeVisible();
  await expect(page.getByTestId("book-overlap-section")).toBeVisible();

  // the pair is assessed: compared, with a score line or the note that nothing overlaps
  await page.goto(`/discovery?tab=overlap&a=${idOne}&b=${idTwo}`);
  const result = page.getByTestId("overlap-result");
  await expect(result).toBeVisible({ timeout: 30_000 });
  await expect(result).toHaveAttribute("data-compared", "true");
  await expect(result.getByTestId("overlap-score")).toBeVisible();
});
