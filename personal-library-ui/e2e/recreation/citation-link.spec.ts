import { execFileSync } from "node:child_process";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { askAboutBook, unique, uploadIndexedBook } from "../books";

// The durability of a citation link: after the containers were recreated with an empty cache (the script of the real
// stack, aimed at this e2e stack), the same address opens the same page with the passage marked, and the book still
// streams. The project `recreation` runs after every other spec because the stack restarts.

// It restarts containers: only under e2e.ps1 (the marker), never against a stack someone else started.
test.skip(process.env.PL_E2E_SCRIPT !== "1", "restarts the stack: runs only under scripts/e2e.ps1");

test("a citation link marks the passage again after the stack was recreated with an empty cache", async ({ page }) => {
  test.setTimeout(10 * 60_000);
  const title = unique("Durable Link Book");
  const bookId = await uploadIndexedBook(page, title);
  const { citationId, readerPath } = await askAboutBook(page, title);
  const conversationUrl = page.url();
  await page.goto(readerPath);
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true");
  await expect(page.getByTestId("highlight-rect").first()).toBeVisible();
  const marked = await page.getByTestId("highlight-rect").count();
  const before = (await (await page.request.get(`/api/citations/${citationId}`)).json()) as { highlight: unknown };

  const script = resolve(process.cwd(), "..", "personal-library-application", "scripts", "recreate.ps1");
  const instance = process.env.PL_E2E_INSTANCE ?? "";
  execFileSync(
    "pwsh",
    ["-NoProfile", "-File", script, "-E2e", ...(instance ? ["-Instance", instance] : []), "-WipeCache"],
    { stdio: "inherit", timeout: 8 * 60_000 },
  );

  // same address, nothing remembered by the browser's page: the service answers from PostgreSQL
  await expect
    .poll(async () => (await page.request.get(`/api/citations/${citationId}`)).status(), { timeout: 120_000 })
    .toBe(200);
  const after = (await (await page.request.get(`/api/citations/${citationId}`)).json()) as { highlight: unknown };
  expect(after.highlight).toEqual(before.highlight);
  const range = await page.request.get(`/api/books/${bookId}/file`, { headers: { Range: "bytes=0-99" } });
  expect(range.status()).toBe(206);

  await page.goto(readerPath);
  await expect(page.getByTestId("pdf-page")).toHaveAttribute("data-rendered", "true", { timeout: 60_000 });
  await expect(page.getByTestId("highlight-rect")).toHaveCount(marked);
  await expect(page.getByTestId("reader-highlight-marked")).toContainText("Marked on PDF");

  // the conversation itself is reopened from PostgreSQL: its question, its answer, and the same link on the chip
  await page.goto(conversationUrl);
  await expect(page.getByTestId("question")).toHaveText("Some words of running text on a page");
  const answer = page.getByTestId("answer").first();
  await expect(answer).toHaveAttribute("data-state", "complete");
  await answer.getByTestId("citation-chip").first().click();
  await expect(page.getByTestId("citation-open")).toHaveAttribute("href", readerPath);
});
