import { expect, test, type Page } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";

// A conversation is a tree: it is reopened after a page reload with every answer and its citations, a question asked after
// an earlier answer is a branch, an answer can be made again with other retrieval settings and both versions compared.
// The stub model profile answers deterministically, so the texts below are the stub's.

const FIRST = "Some words of running text on a page";
const FOLLOW_UP = "And some more words of running text";
const BRANCH = "Other words of running text on a page";

async function ask(page: Page, text: string) {
  const before = await page.getByTestId("answer").count();
  await page.getByTestId("composer-text").fill(text);
  await page.getByTestId("composer-send").click();
  await expect(page.getByTestId("composer-send")).toBeVisible({ timeout: 60_000 });
  await expect(page.getByTestId("answer")).toHaveCount(before + 1, { timeout: 60_000 });
  await expect(page.getByTestId("answer").last()).toHaveAttribute("data-state", "complete");
}

test("reopen, follow up, branch, switch, regenerate and compare, rename and search", async ({ page }) => {
  const title = unique("Tree Book");
  await uploadIndexedBook(page, title);

  // the first question creates the conversation
  await page.goto("/conversations/new");
  await page.getByRole("radio", { name: "One book" }).check();
  await page.getByTestId("book-select").fill(title);
  await page.getByRole("option", { name: new RegExp(title) }).click();
  await page.getByTestId("composer-text").fill(FIRST);
  await page.getByTestId("composer-send").click();
  await expect(page).toHaveURL(/\/conversations\/[0-9a-f-]{36}$/, { timeout: 60_000 });
  await expect(page.getByTestId("answer").last()).toHaveAttribute("data-state", "complete");
  const conversationUrl = page.url();

  // reopened after a reload: the question, the answer and its citation chip are there, with working links
  await page.reload();
  await expect(page.getByTestId("question")).toHaveText(FIRST);
  const chip = page.getByTestId("answer").first().getByTestId("citation-chip").first();
  await expect(chip).toBeVisible();
  await chip.click();
  await expect(page.getByTestId("citation-card")).toContainText(title);
  await expect(page.getByTestId("citation-open")).toHaveAttribute("href", /\/books\/[0-9a-f-]{36}\/read\?page=\d+/);

  // the follow-up is the second exchange of the path
  await ask(page, FOLLOW_UP);
  await expect(page.getByTestId("question")).toHaveCount(2);

  // branch from the first answer: another question after it
  await page.getByTestId("answer-block").first().getByTestId("branch-from-here").click();
  await expect(page.getByTestId("branch-banner")).toContainText("a new question after this answer");
  await page.getByTestId("composer-text").fill(BRANCH);
  await page.getByTestId("composer-send").click();
  await expect(page.getByTestId("question").last()).toHaveText(BRANCH, { timeout: 60_000 });
  await expect(page.getByTestId("answer").last()).toHaveAttribute("data-state", "complete", { timeout: 60_000 });
  await expect(page.getByTestId("branch-banner")).toHaveCount(0);
  await expect(page.getByTestId("question")).toHaveCount(2);
  const switcher = page.getByTestId("question-block").nth(1).getByTestId("branch-position");
  await expect(switcher).toHaveText("2 / 2");

  // switch to the first branch; the choice is remembered after a reload
  await page.getByTestId("question-block").nth(1).getByTestId("branch-prev").click();
  await expect(page.getByTestId("question").nth(1)).toHaveText(FOLLOW_UP);
  await page.reload();
  await expect(page.getByTestId("question").nth(1)).toHaveText(FOLLOW_UP);
  await expect(page.getByTestId("question-block").nth(1).getByTestId("branch-position")).toHaveText("1 / 2");

  // regenerate the first answer with other retrieval settings: a second version next to the first
  await page.getByTestId("answer-block").first().getByTestId("regenerate").click();
  const limit = page.getByTestId("regen-limit");
  await limit.fill("2");
  await page.getByTestId("regen-submit").click();
  await expect(page.getByTestId("answer-block").first().getByTestId("branch-position")).toHaveText("2 / 2", {
    timeout: 60_000,
  });
  await expect(page.getByTestId("answer").last()).toHaveAttribute("data-state", "complete");

  // both versions are kept, and each says what it was made with
  const first = page.getByTestId("answer-block").first();
  await first.getByTestId("compare-toggle").click();
  await expect(first.getByTestId("compare-diff")).toContainText("Passages: 2 → 10");
  const versions = first.getByTestId("compare-version");
  await expect(versions).toHaveCount(2);
  await expect(versions.nth(0)).toContainText("top 2 passages");
  await expect(versions.nth(1)).toContainText("top 10 passages");

  // switching back to the first version brings back its follow-up
  await first.getByTestId("branch-prev").click();
  await expect(page.getByTestId("question")).toHaveCount(2);

  // rename: the title is the owner's, the list finds the conversation by it, and by a word of a question
  const renamed = unique("Quokka notes");
  await page.getByTestId("title-edit").click();
  await page.getByTestId("title-input").fill(renamed);
  await page.getByTestId("title-save").click();
  await expect(page.getByTestId("conversation-title")).toHaveText(renamed);

  await page.goto("/conversations");
  await page.getByTestId("conversation-search").fill(renamed);
  await expect(page.getByTestId("conversation-row")).toHaveCount(1);
  await expect(page.getByTestId("conversation-title")).toHaveText(renamed);
  await page.getByTestId("conversation-search").fill("Other words of running");
  await expect(page.getByTestId("conversation-row")).toHaveCount(1);
  await expect(page.getByTestId("conversation-snippet")).toContainText("Other words of running");
  await page.getByTestId("conversation-title").click();
  await expect(page).toHaveURL(conversationUrl);
});
