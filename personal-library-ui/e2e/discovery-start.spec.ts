import { expect, test } from "@playwright/test";
import { askAboutBook, unique, uploadIndexedBook } from "./books";
import { tocAtBackBook } from "./tocPdf";

// The stub models read concepts and rank passages offline. Two uploaded books are ready for discovery once the knowledge
// stages follow their indexing; then a subject finds them, "What should I read next?" asks again from a conversation, and
// "Trace connections" lists what the books share (or says why there is nothing to trace).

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

test("find a starting point for a subject, ask what to read next from a conversation and trace connections", async ({
  page,
}) => {
  test.setTimeout(420_000);
  const first = unique("Discovery Book One");
  const second = unique("Discovery Book Two");
  // words that only the first book has, so that it ranks first among the books other specs left in the library
  const token = `zq${Math.random().toString(36).slice(2, 8).replace(/[0-9]/g, "x")}`;
  const sentence = `${token} gazetteer ${token} cartography`;
  const subject = `${token} gazetteer cartography`;
  const idOne = await uploadIndexedBook(page, first, tocAtBackBook(sentence).pdf, unique("Author One"));
  const idTwo = await uploadIndexedBook(page, second, undefined, unique("Author Two"));
  await discoveryReady(page, idOne);
  await discoveryReady(page, idTwo);

  // what discovery can use is said before anything is asked
  await page.goto("/discovery");
  await expect(page.getByTestId("coverage-line")).toContainText("ready for discovery");

  // books on a subject: the ranking names the books and each carries citations that open the reader
  await page.getByTestId("discovery-text").fill(subject);
  await page.getByTestId("discovery-submit").click();
  const run = page.getByTestId("discovery-run");
  await expect(run).toBeVisible({ timeout: 60_000 });
  const entry = run.getByTestId("subject-book").filter({ hasText: first });
  await expect(entry).toBeVisible();
  await expect(entry.getByTestId("discovery-book")).toHaveAttribute("href", `/books/${idOne}`);
  await entry.getByTestId("citation-chip").first().click();
  await expect(page.getByTestId("citation-open")).toHaveAttribute("href", new RegExp(`/books/${idOne}/read[?]page=[0-9]+`));
  await page.keyboard.press("Escape");

  // what to read next from a conversation: its question is asked again, with a reason tied to it
  await askAboutBook(page, first, subject);
  await page.getByTestId("read-next").click();
  await expect(page).toHaveURL(/\/discovery[?]mode=next&question=/);
  const reads = page.getByTestId("next-read");
  await expect(reads.first()).toBeVisible({ timeout: 60_000 });
  const mine = reads.filter({ hasText: first });
  await expect(mine.getByTestId("next-read-reason")).toContainText(subject);

  // trace connections: the concepts of several books, or the reason there are none
  await page.goto("/discovery?tab=trace");
  await expect(page.getByTestId("concept-list").or(page.getByTestId("concepts-empty"))).toBeVisible();
  await page.getByTestId("concept-shared").uncheck();
  const options = page.getByTestId("concept-option");
  await expect(options.first()).toBeVisible({ timeout: 30_000 });
  await options.first().click();
  await expect(page.getByTestId("concept-chapters")).toBeVisible();
  await expect(page.getByTestId("chapters-book").first()).toBeVisible();
  await page.getByTestId("chapter-link").first().click();
  await expect(page).toHaveURL(/\/books\/[0-9a-f-]{36}\/read[?]page=[0-9]+/);
});
