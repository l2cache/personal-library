import { expect, test } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";

// The stub model answers a comparison from the passages it is given: every author gets a definition, an assumption, a
// limitation and a position, each citing that author's own passages, and the stance check confirms one disagreement.

test("compare two books of different authors in strict mode and open a citation from each author's panel", async ({
  page,
}) => {
  test.setTimeout(240_000);
  const first = unique("Compared Book One");
  const second = unique("Compared Book Two");
  const authorOne = unique("Author One");
  const authorTwo = unique("Author Two");
  const idOne = await uploadIndexedBook(page, first, undefined, authorOne);
  const idTwo = await uploadIndexedBook(page, second, undefined, authorTwo);

  await page.goto(`/conversations/new?books=${idOne}&books=${idTwo}`);
  await expect(page.getByRole("radio", { name: "Selected books" })).toBeChecked();
  await page.getByTestId("intent-select").click();
  await page.getByRole("option", { name: "Compare authors" }).click();
  await page.getByTestId("composer-text").fill("Compare some words of running text on a page");
  await page.getByTestId("composer-send").click();

  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  const answer = page.getByTestId("answer").last();
  await expect(answer).toHaveAttribute("data-state", "complete", { timeout: 90_000 });
  await expect(answer.getByTestId("intent-badge")).toHaveText("Compare authors");

  const view = answer.getByTestId("comparison-view");
  await expect(view).toHaveAttribute("data-outcome", "COMPARED");
  const columns = view.getByTestId("voice-column");
  await expect(columns).toHaveCount(2);
  await expect(columns.nth(0)).toContainText(authorOne);
  await expect(columns.nth(1)).toContainText(authorTwo);
  await expect(columns.first().getByTestId("category-definitions")).toBeVisible();
  await expect(view.getByTestId("disagreement-row")).toHaveCount(1);

  // the evidence of each author on its own: its own book only, each opening the reader
  const panel = view.getByTestId("evidence-panel");
  for (const [tab, book] of [
    [authorOne, first],
    [authorTwo, second],
  ] as const) {
    await panel.getByRole("tab", { name: tab }).click();
    const cards = panel.getByTestId("evidence-citation");
    await expect(cards.first()).toBeVisible();
    for (const text of await cards.allTextContents()) expect(text).toContain(book);
    await expect(cards.first().getByTestId("evidence-open")).toHaveAttribute("href", /\/books\/[0-9a-f-]{36}\/read\?/);
  }
  await panel.getByTestId("evidence-open").first().click();
  await expect(page).toHaveURL(/\/books\/[0-9a-f-]{36}\/read\?/);
  await page.goBack();

  // reopening shows the comparison again
  await page.reload();
  await expect(page.getByTestId("comparison-view").first()).toBeVisible();
  await expect(page.getByTestId("voice-column")).toHaveCount(2);
});
