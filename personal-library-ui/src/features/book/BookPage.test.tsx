import { MantineProvider } from "@mantine/core";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { MemoryRouter, Route, Routes } from "react-router";
import { describe, expect, it } from "vitest";
import type { BookDetail, BookPatch } from "../../api/client";
import {
  bookOrganizationHandlers,
  sampleBook,
  sampleTag,
} from "../../test/handlers";
import { server } from "../../test/server";
import { BookPage } from "./BookPage";

function renderPage(id = sampleBook.id) {
  render(
    <MantineProvider>
      <QueryClientProvider
        client={
          new QueryClient({ defaultOptions: { queries: { retry: false } } })
        }
      >
        <MemoryRouter initialEntries={[`/books/${id}`]}>
          <Routes>
            <Route path="/books/:bookId" element={<BookPage />} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  );
}

describe("BookPage", () => {
  it("shows cover, identification with provenance, tags, readiness, Read and Download", async () => {
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(sampleBook),
      ),
      ...bookOrganizationHandlers(sampleBook.id, undefined, [sampleTag]),
    );
    renderPage();

    expect(await screen.findByTestId("book-page-title")).toHaveTextContent(
      "Domain-Driven Design",
    );
    expect(screen.getByTestId("book-page-authors")).toHaveTextContent(
      "Eric Evans",
    );
    expect(
      screen.getByRole("img", { name: "Cover of Domain-Driven Design" }),
    ).toHaveAttribute("src", `/api/books/${sampleBook.id}/cover?size=full`);
    expect(screen.getByTestId("readiness-badge")).toHaveTextContent(
      "Catalogued · processing queued",
    );
    expect(screen.getByLabelText(/^Title/)).toHaveValue("Domain-Driven Design");
    expect(screen.getByLabelText("Publisher")).toHaveValue("Addison-Wesley");
    expect(
      screen.getAllByText("Identified by the model").length,
    ).toBeGreaterThan(0);
    expect(await screen.findByText("architecture · you")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Read" })).toHaveAttribute(
      "href",
      `/books/${sampleBook.id}/read`,
    );
    expect(screen.getByRole("link", { name: "Download" })).toHaveAttribute(
      "href",
      `/api/books/${sampleBook.id}/file?download=true`,
    );
  });

  it("saves only the corrected fields and shows them as entered by the owner", async () => {
    let sent: BookPatch | undefined;
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(sampleBook),
      ),
      http.patch(`/api/books/${sampleBook.id}`, async ({ request }) => {
        sent = (await request.json()) as BookPatch;
        const saved: BookDetail = {
          ...sampleBook,
          title: sent.title ?? sampleBook.title,
          sources: { ...sampleBook.sources, TITLE: "USER" },
        };
        return HttpResponse.json(saved);
      }),
    );
    renderPage();
    const user = userEvent.setup();

    const title = await screen.findByLabelText(/^Title/);
    expect(screen.getByRole("button", { name: "Save changes" })).toBeDisabled();
    await user.clear(title);
    await user.type(title, "DDD");
    await user.click(screen.getByRole("button", { name: "Save changes" }));

    expect(await screen.findByTestId("metadata-saved")).toBeInTheDocument();
    expect(sent).toEqual({ title: "DDD" });
    await waitFor(() =>
      expect(screen.getByTestId("book-page-title")).toHaveTextContent("DDD"),
    );
    expect(
      within(screen.getByTestId("metadata-form")).getByText("Entered by you"),
    ).toBeInTheDocument();
  });

  it("sends the version of the book it loaded as If-Match", async () => {
    let ifMatch: string | null = null;
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json({ ...sampleBook, version: 7 }),
      ),
      http.patch(`/api/books/${sampleBook.id}`, ({ request }) => {
        ifMatch = request.headers.get("If-Match");
        return HttpResponse.json({ ...sampleBook, version: 8 });
      }),
    );
    renderPage();
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText("Publisher"), "!");
    await user.click(screen.getByRole("button", { name: "Save changes" }));

    await screen.findByTestId("metadata-saved");
    expect(ifMatch).toBe('"7"');
  });

  it("tells the owner when the book changed since the page was loaded", async () => {
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(sampleBook),
      ),
      http.patch(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(
          {
            status: 412,
            code: "BOOK_VERSION_CONFLICT",
            detail: "The book was changed since you loaded it",
          },
          {
            status: 412,
            headers: { "Content-Type": "application/problem+json" },
          },
        ),
      ),
    );
    renderPage();
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText("Publisher"), "!");
    await user.click(screen.getByRole("button", { name: "Save changes" }));

    expect(await screen.findByTestId("metadata-error")).toHaveTextContent(
      "changed since you loaded it",
    );
  });

  it("offers a retry for a book the model could not identify and shows the result", async () => {
    const fallback = {
      ...sampleBook,
      identificationState: "FALLBACK" as const,
      identificationFailure: "MODEL_VENDOR_UNAVAILABLE: The vendor is down",
      sources: { TITLE: "FILENAME" as const },
    };
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(fallback),
      ),
      http.post(`/api/books/${sampleBook.id}/identification`, () =>
        HttpResponse.json({
          book: sampleBook,
          outcome: "IDENTIFIED",
          message: null,
          callId: null,
        }),
      ),
    );
    renderPage();
    const user = userEvent.setup();

    expect(await screen.findByTestId("identification-alert")).toHaveTextContent(
      "was not identified",
    );
    expect(screen.getByTestId("identification-failure")).toHaveTextContent(
      "The vendor is down",
    );
    expect(screen.getByTestId("identification-badge")).toHaveTextContent(
      "Not identified",
    );
    expect(screen.getByRole("link", { name: "Failed call" })).toHaveAttribute(
      "href",
      `/system/llm-calls/${sampleBook.identificationCallId}`,
    );
    await user.click(screen.getByRole("button", { name: "Identify again" }));

    await waitFor(() =>
      expect(
        screen.queryByTestId("identification-alert"),
      ).not.toBeInTheDocument(),
    );
    expect(
      screen.queryByTestId("identification-badge"),
    ).not.toBeInTheDocument();
    expect(screen.getByTestId("identification-outcome")).toHaveTextContent(
      "Identified again.",
    );
  });

  it('offers "Identify again" for an identified book and says when the earlier result was kept', async () => {
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(sampleBook),
      ),
      http.post(`/api/books/${sampleBook.id}/identification`, () =>
        HttpResponse.json({
          book: sampleBook,
          outcome: "KEPT",
          message:
            "The model returned no title: its answer was empty in 2 attempts",
          callId: null,
        }),
      ),
    );
    renderPage();
    const user = userEvent.setup();

    await user.click(
      await screen.findByRole("button", { name: "Identify again" }),
    );

    expect(
      await screen.findByTestId("identification-outcome"),
    ).toHaveTextContent("earlier identification was kept");
    expect(
      screen.queryByTestId("identification-alert"),
    ).not.toBeInTheDocument();
  });

  it("shows the reason of a book that is still not identified once", async () => {
    const fallback = {
      ...sampleBook,
      identificationState: "FALLBACK" as const,
      identificationFailure: "The model returned no title",
      sources: { TITLE: "FILENAME" as const },
    };
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(fallback),
      ),
      http.post(`/api/books/${sampleBook.id}/identification`, () =>
        HttpResponse.json({
          book: fallback,
          outcome: "FALLBACK",
          message: "The model returned no title",
          callId: null,
        }),
      ),
    );
    renderPage();
    const user = userEvent.setup();

    await user.click(
      await screen.findByRole("button", { name: "Identify again" }),
    );

    expect(
      await screen.findByTestId("identification-outcome"),
    ).toHaveTextContent("Not identified");
    expect(screen.getAllByText(/The model returned no title/)).toHaveLength(1);
  });

  it("shows why a refused identification could not run", async () => {
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(sampleBook),
      ),
      http.post(`/api/books/${sampleBook.id}/identification`, () =>
        HttpResponse.json(
          {
            status: 409,
            code: "BOOK_IDENTIFICATION_IN_PROGRESS",
            detail: "The book is being identified right now",
          },
          {
            status: 409,
            headers: { "Content-Type": "application/problem+json" },
          },
        ),
      ),
    );
    renderPage();
    const user = userEvent.setup();

    await user.click(
      await screen.findByRole("button", { name: "Identify again" }),
    );

    expect(
      await screen.findByTestId("identification-retry-error"),
    ).toHaveTextContent("being identified right now");
  });

  it("does not allow saving an empty title", async () => {
    server.use(
      http.get(`/api/books/${sampleBook.id}`, () =>
        HttpResponse.json(sampleBook),
      ),
    );
    renderPage();
    const user = userEvent.setup();

    await user.clear(await screen.findByLabelText(/^Title/));

    expect(screen.getByRole("button", { name: "Save changes" })).toBeDisabled();
  });

  it("says so when the book does not exist", async () => {
    server.use(
      http.get("/api/books/:id", () =>
        HttpResponse.json(
          { status: 404, code: "BOOK_NOT_FOUND", detail: "No book" },
          {
            status: 404,
            headers: { "Content-Type": "application/problem+json" },
          },
        ),
      ),
    );
    renderPage("0196a000-0000-7000-8000-0000000000ff");

    expect(await screen.findByText("Book not found")).toBeInTheDocument();
  });
});
