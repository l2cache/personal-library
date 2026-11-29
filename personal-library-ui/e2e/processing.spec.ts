import { expect, test, type Page } from "@playwright/test";
import { testPdf } from "./testPdf";

// Every test uploads its own uniquely named book and looks only at that book.

async function upload(page: Page, buffer: Buffer) {
  const name = `processing-${Date.now()}-${Math.random().toString(36).slice(2, 8)}.pdf`;
  await page.goto("/");
  await page.getByRole("button", { name: "Add book" }).click();
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name, mimeType: "application/pdf", buffer });
  await page.getByRole("button", { name: "Upload" }).click();
  await expect(page.getByTestId("upload-success")).toBeVisible({
    timeout: 120_000,
  });
  await page.getByRole("button", { name: "Close" }).click();
  const { items } = (await (
    await page.request.get("/api/books?limit=200")
  ).json()) as {
    items: { id: string; originalFilename: string }[];
  };
  const book = items.find((b) => b.originalFilename === name);
  if (!book) throw new Error(`Book ${name} not found`);
  return book.id;
}

test("the processing panel follows the stages to completion and the reader shows inferred printed pages", async ({
  page,
}) => {
  // No /PageLabels in the PDF; the footer of PDF page 3 on carries printed page 1, 2, ...
  const bookId = await upload(
    page,
    testPdf({
      pages: 12,
      romanPages: 0,
      pageLabels: false,
      footerNumbersFrom: 3,
      runningText: true,
    }),
  );

  await page.goto(`/books/${bookId}`);
  const panel = page.getByTestId("processing-panel");
  await expect(panel).toBeVisible();
  await expect(panel.getByTestId("processing-progress")).toHaveText(
    "10 of 10 stages finished",
    { timeout: 60_000 },
  );
  for (const stage of ["COVER", "EXTRACT_TEXT", "PAGE_LABELS", "TOC_LOCATE", "SECTION_MAP", "CHUNK", "EMBED"]) {
    await expect(
      panel.getByTestId(`stage-${stage}`).getByTestId("stage-status"),
    ).toHaveText("Done");
  }
  await expect(
    panel.getByTestId("stage-EXTRACT_TEXT").getByTestId("stage-detail"),
  ).toContainText("12 pages");
  await expect(
    panel.getByTestId("stage-PAGE_LABELS").getByTestId("stage-detail"),
  ).toContainText("inferred");
  await expect(
    panel.getByTestId("stage-CHUNK").getByTestId("stage-detail"),
  ).toContainText("chunks");
  await expect(
    panel.getByTestId("stage-EMBED").getByTestId("stage-detail"),
  ).toContainText("embedded in");
  await expect(page.getByTestId("readiness-badge")).toHaveText(
    "Ready for questions",
  );
  await expect(page.getByTestId("readiness-detail")).toContainText(
    "Embedded in",
  );

  // The reader's indicator uses the inferred labels: PDF page 5 is printed page 3.
  await page.goto(`/books/${bookId}/read?page=5`);
  await expect(page.getByTestId("page-indicator")).toHaveText("p. 3 · PDF 5");
  const labels = (await (
    await page.request.get(`/api/books/${bookId}/pages`)
  ).json()) as {
    source: string;
    labels: (string | null)[];
  };
  expect(labels.source).toBe("HEADER_FOOTER");
  expect(labels.labels.slice(0, 3)).toEqual([null, null, "1"]);
});

test('the library badge leaves "processing queued" once processing finished', async ({
  page,
}) => {
  const bookId = await upload(
    page,
    testPdf({ pages: 4, romanPages: 0, runningText: true }),
  );

  await expect
    .poll(
      async () =>
        (
          (await (
            await page.request.get(`/api/books/${bookId}/processing`)
          ).json()) as { indexingStatus: string }
        ).indexingStatus,
      {
        timeout: 60_000,
      },
    )
    .toBe("READY");
  await page.goto("/");
  const card = page
    .getByTestId("book-card")
    .filter({ has: page.locator(`a[href="/books/${bookId}"]`) });
  await expect(card.getByTestId("readiness-badge")).toHaveText(
    "Ready for questions",
  );
});
