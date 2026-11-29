import { expect, test } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";

// The stub model profile routes by words of the question ("summar..." goes to SUMMARIZE) and answers every intent with
// "... according to <title>, <first sentence of the passage> [P1].". The fixture book has no summaries (its chapters
// are too short), so a summary is written from a sample of the chapter's passages, which are cited all the same.

test("a summary of a chapter, asked in Auto, is routed, shows its citations, and can be asked again with another intent", async ({
  page,
}) => {
  test.setTimeout(150_000);
  const title = unique("Summarised Book");
  await uploadIndexedBook(page, title);

  await page.goto("/conversations/new");
  await page.getByRole("radio", { name: "Chapter or section" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  await page.getByTestId("section-option").filter({ hasText: "Chapter 2 Attention" }).click();
  await expect(page.getByTestId("scope-section")).toContainText("Chapter 2 Attention");

  // the selector starts on Auto
  await expect(page.getByTestId("intent-select")).toHaveValue("Auto");
  await page.getByTestId("composer-text").fill("Please summarise this chapter: some words of running text on a page");
  await page.getByTestId("composer-send").click();

  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  const answer = page.getByTestId("answer").last();
  await expect(answer).toHaveAttribute("data-state", "complete", { timeout: 60_000 });
  await expect(answer.getByTestId("intent-badge")).toHaveText("Summarize");
  await expect(answer.getByTestId("intent-routed")).toContainText("Chosen from your question");
  await expect(answer.getByTestId("answer-body")).toContainText("In summary");
  const chips = answer.getByTestId("citation-chip");
  await expect(chips.first()).toBeVisible();
  await chips.first().click();
  // a summary of Chapter 2 cites Chapter 2 only
  await expect(page.getByTestId("citation-card")).toContainText("Chapter 2 Attention");
  await page.keyboard.press("Escape");

  // the question shows what it was routed to
  await expect(page.getByTestId("question-intent").first()).toContainText("Summarize (chosen from your question)");

  // reopening the conversation shows the same
  await page.reload();
  await expect(page.getByTestId("intent-badge").first()).toHaveText("Summarize");
  await expect(page.getByTestId("intent-routed").first()).toBeVisible();

  // asking again with another intent keeps the first answer and shows the new one next to it
  await page.getByTestId("reask-intent").first().click();
  const dialog = page.getByTestId("regenerate-dialog");
  await dialog.getByTestId("regen-intent-select").click();
  await page.getByRole("option", { name: "Explain", exact: true }).click();
  await dialog.getByTestId("regen-submit").click();

  const block = page.getByTestId("answer-block").last();
  await expect(block.getByTestId("branch-position")).toHaveText(/2\s*\/\s*2/, { timeout: 60_000 });
  // the card of the version shown (the compare view, folded away, holds cards of its own)
  const shown = block.getByTestId("answer").first();
  await expect(shown.getByTestId("intent-badge")).toHaveText("Explain", { timeout: 60_000 });
  await expect(shown.getByTestId("answer-body")).toContainText("In plain words");
  // the first version is still there, with its intent, one switch away
  await block.getByTestId("branch-prev").click();
  await expect(shown.getByTestId("intent-badge")).toHaveText("Summarize");
});

test("an Apply question needs its problem, and the answer shows it", async ({ page }) => {
  const title = unique("Applied Book");
  await uploadIndexedBook(page, title);

  await page.goto("/conversations/new");
  await page.getByRole("radio", { name: "One book" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  await page.getByTestId("intent-select").click();
  await page.getByRole("option", { name: "Apply to a problem" }).click();
  await page.getByTestId("composer-text").fill("Some words of running text on a page");
  await expect(page.getByTestId("composer-send")).toBeDisabled();
  await page.getByTestId("intent-problem").fill("Some words of running text break on my page");
  await expect(page.getByTestId("composer-send")).toBeEnabled();
  await page.getByTestId("composer-send").click();

  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  const answer = page.getByTestId("answer").last();
  await expect(answer).toHaveAttribute("data-state", "complete", { timeout: 60_000 });
  await expect(answer.getByTestId("intent-badge")).toHaveText("Apply to a problem");
  await expect(answer.getByTestId("intent-problem")).toContainText("Some words of running text break");
  await expect(answer.getByTestId("answer-body")).toContainText("For the problem");
  // the application to the problem is marked as the answer's own reading, not the book's
  await expect(answer.getByTestId("app-span")).toContainText("Applied to your problem: not from the book");
});

test("the explanation language is saved in the settings and a translation uses it", async ({ page }) => {
  const title = unique("Translated Book");
  await uploadIndexedBook(page, title);

  await page.goto("/settings");
  await page.getByTestId("language-input").fill("German");
  await page.getByTestId("language-save").click();
  await expect(page.getByTestId("language-save")).toBeDisabled();
  await page.reload();
  await expect(page.getByTestId("language-input")).toHaveValue("German");

  await page.goto("/conversations/new");
  await page.getByRole("radio", { name: "One book" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  await page.getByTestId("intent-select").click();
  await page.getByRole("option", { name: "Translate and explain" }).click();
  await expect(page.getByTestId("intent-language")).toHaveAttribute("placeholder", /German/);
  await page.getByTestId("composer-text").fill("Some words of running text on a page");
  await page.getByTestId("composer-send").click();

  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  const answer = page.getByTestId("answer").last();
  await expect(answer).toHaveAttribute("data-state", "complete", { timeout: 60_000 });
  await expect(answer.getByTestId("intent-language")).toHaveText("In German");
  await expect(answer.getByTestId("answer-body")).toContainText("[German]");

  // leave the setting as it was found
  await page.goto("/settings");
  await page.getByTestId("language-input").fill("");
  await page.getByTestId("language-save").click();
  await expect(page.getByTestId("language-save")).toBeDisabled();
});
