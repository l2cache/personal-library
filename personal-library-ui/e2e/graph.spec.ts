import { expect, test, type Page } from "@playwright/test";
import { unique, uploadIndexedBook } from "./books";

// Two uploaded books become ready for discovery once the knowledge stages follow their indexing. The library map then
// draws them (a real canvas: the drawing reports its node and edge counts and the layout time as data attributes), a table
// lists the same books for keyboards, a book opens its panel, and the book page shows its concept map and reading order.

async function discoveryReady(page: Page, id: string) {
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

test("the library map draws the ready books, opens a book and leads to its concept map and the neighbourhood of a concept", async ({
  page,
}) => {
  test.setTimeout(420_000);
  const first = unique("Graph Book One");
  const second = unique("Graph Book Two");
  const idOne = await uploadIndexedBook(page, first, undefined, unique("Graph Author One"));
  const idTwo = await uploadIndexedBook(page, second, undefined, unique("Graph Author Two"));
  await discoveryReady(page, idOne);
  await discoveryReady(page, idTwo);

  // the map is reachable from the navigation and draws at least these two books
  await page.goto("/");
  await page.getByRole("link", { name: "Library map" }).click();
  await expect(page).toHaveURL(/\/graph$/);
  const canvas = page.getByTestId("graph-canvas");
  await expect(canvas).toHaveAttribute("data-ready", "true", { timeout: 60_000 });
  expect(Number(await canvas.getAttribute("data-nodes"))).toBeGreaterThanOrEqual(2);
  expect(await page.locator("canvas").count()).toBeGreaterThan(0);
  await expect(page.getByTestId("graph-legend").first()).toBeVisible();
  await expect(page.getByTestId("map-counts")).toContainText("books");

  // the table lists the same books; choosing one opens its panel with the links to the book and to its graphs
  await page.getByTestId("map-table-tab").click();
  const row = page.getByTestId("graph-node-row").filter({ hasText: first });
  await expect(row).toBeVisible();
  await row.getByRole("button").click();
  const panel = page.getByTestId("book-panel");
  await expect(panel).toContainText(first);
  await expect(panel.getByTestId("panel-book-link")).toHaveAttribute("href", `/books/${idOne}`);
  await expect(panel.getByTestId("show-reading-order")).toHaveAttribute("href", `/books/${idOne}/graph?view=order`);

  // a kind can be switched off and the drawing follows
  await page.getByTestId("kind-OVERLAP").uncheck();
  await page.getByTestId("kind-SHARED_CONCEPTS").uncheck();
  await page.getByTestId("kind-CITES").uncheck();
  await page.getByTestId("kind-BUILDS_ON").uncheck();
  await expect(page.getByTestId("map-counts")).toContainText("0 links shown");
  await page.getByTestId("kind-SHARED_CONCEPTS").check();

  // the search box finds a book and selects it
  await page.getByTestId("map-search").fill(first);
  await page.getByRole("option", { name: first }).click();
  await expect(page.getByTestId("book-panel")).toContainText(first);

  // the concept map of the book (full page): real concepts drawn, a concept opens its place and its neighbourhood
  await page.getByTestId("show-concept-map").click();
  await expect(page).toHaveURL(new RegExp(`/books/${idOne}/graph[?]view=concepts`));
  await expect(page.getByTestId("graph-canvas")).toHaveAttribute("data-ready", "true", { timeout: 60_000 });
  expect(Number(await page.getByTestId("graph-canvas").getAttribute("data-nodes"))).toBeGreaterThan(0);
  await page.getByTestId("concepts-table-tab").click();
  await page.getByTestId("graph-node-row").first().getByRole("button").click();
  const concept = page.getByTestId("concept-panel");
  await expect(concept).toBeVisible();
  await expect(concept.getByTestId("concept-reader-link")).toHaveAttribute("href", new RegExp(`/books/${idOne}/read[?]page=[0-9]+`));
  await concept.getByTestId("explore-concept").click();
  await expect(page).toHaveURL(/\/concepts\/[0-9a-f-]{36}\/graph$/);
  await expect(page.getByTestId("graph-canvas").or(page.getByTestId("neighbourhood-empty"))).toBeVisible({ timeout: 30_000 });
  await expect(page.getByTestId("trail-item").first()).toBeVisible();
  // the books that speak of the concept are drawn around it
  const drawn = page.getByTestId("graph-canvas");
  await expect(drawn).toHaveAttribute("data-ready", "true", { timeout: 60_000 });
  expect(Number(await drawn.getAttribute("data-nodes"))).toBeGreaterThanOrEqual(2);
});

test("the book page opens the reading order and the concept map of the book, or says why there is none", async ({ page }) => {
  test.setTimeout(420_000);
  const title = unique("Graph Page Book");
  const id = await uploadIndexedBook(page, title, undefined, unique("Graph Page Author"));
  await discoveryReady(page, id);

  await page.goto(`/books/${id}`);
  await expect(page.getByTestId("graph-canvas")).toHaveCount(0);
  await page.getByTestId("graph-section-toggle").click();
  // nothing teaches what a lone stub book needs: the reading order says so, honestly, instead of an empty drawing
  await expect(page.getByTestId("order-empty").or(page.getByTestId("graph-canvas"))).toBeVisible({ timeout: 30_000 });
  await page.getByTestId("section-tab-concepts").click();
  await expect(page.getByTestId("graph-canvas").or(page.getByTestId("concepts-empty"))).toBeVisible({ timeout: 30_000 });
  await expect(page.getByTestId("graph-section-large")).toHaveAttribute("href", `/books/${id}/graph?view=concepts`);
  await page.getByTestId("graph-section-large").click();
  await expect(page.getByTestId("book-graph-page")).toBeVisible();
});

test("the concept neighbourhood opens from Trace connections", async ({ page }) => {
  test.setTimeout(420_000);
  const id = await uploadIndexedBook(page, unique("Graph Trace Book"), undefined, unique("Graph Trace Author"));
  await discoveryReady(page, id);

  await page.goto("/discovery?tab=trace");
  await page.getByTestId("concept-shared").uncheck();
  const options = page.getByTestId("concept-option");
  await expect(options.first()).toBeVisible({ timeout: 30_000 });
  await options.first().click();
  await page.getByTestId("explore-as-graph").click();
  await expect(page).toHaveURL(/\/concepts\/[0-9a-f-]{36}\/graph$/);
  await expect(page.getByTestId("trail-item").first()).toBeVisible({ timeout: 30_000 });
  await expect(page.getByTestId("graph-canvas")).toHaveAttribute("data-ready", "true", { timeout: 60_000 });
});
