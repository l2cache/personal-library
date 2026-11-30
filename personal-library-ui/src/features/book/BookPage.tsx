import {
  Alert,
  Anchor,
  Button,
  Center,
  Grid,
  Group,
  Loader,
  Stack,
  Text,
  Title,
} from "@mantine/core";
import { Link, useParams } from "react-router";
import { ApiProblem, bookFileUrl } from "../../api/client";
import { BookCover } from "../../shared/BookCover";
import { formatBytes, formatInstant } from "../../shared/format";
import { ReadinessBadge } from "../../shared/ReadinessBadge";
import { bookPageSections } from "./bookPageSections";
import { MetadataForm } from "./MetadataForm";
import { useBookDetail, useIdentifyAgain } from "./useBookDetail";

/** `/books/:bookId`: the cover, the editable identification, readiness, tags and the actions features contribute. */
export function BookPage() {
  const { bookId = "" } = useParams();
  const query = useBookDetail(bookId);
  const identifyAgain = useIdentifyAgain(bookId);

  if (query.isPending) {
    return (
      <Center mih={240}>
        <Loader />
      </Center>
    );
  }
  if (query.isError) {
    const missing =
      query.error instanceof ApiProblem && query.error.status === 404;
    return (
      <Alert
        color="red"
        title={missing ? "Book not found" : "The book could not be loaded"}
      >
        <Anchor component={Link} to="/">
          Back to the library
        </Anchor>
      </Alert>
    );
  }

  const book = query.data;
  const actions = bookPageSections.filter((s) => s.area === "actions");
  const body = bookPageSections.filter((s) => s.area === "body");
  const toc = book.tocPages
    .map((r) => (r.from === r.to ? `${r.from}` : `${r.from}-${r.to}`))
    .join(", ");
  return (
    <Stack>
      <Anchor component={Link} to="/" size="sm">
        Library
      </Anchor>
      <Grid gap="xl">
        <Grid.Col span={{ base: 12, sm: 4, md: 3 }}>
          <Stack>
            <BookCover
              bookId={book.id}
              title={book.title}
              hasCover={book.hasCover}
            />
            <ReadinessBadge
              catalogReadyAt={book.catalogReadyAt}
              questions={book.questions}
              discoveryReadyAt={book.discoveryReadyAt}
              discoveryGaps={book.discoveryGaps}
              discoverySkipped={book.discoverySkipped}
              discoveryParts={book.discoveryParts}
              detail
              indexingStatus={book.indexingStatus}
              identificationState={book.identificationState}
            />
          </Stack>
        </Grid.Col>
        <Grid.Col span={{ base: 12, sm: 8, md: 9 }}>
          <Stack>
            <Title order={2} data-testid="book-page-title">
              {book.title}
            </Title>
            <Text c="dimmed" data-testid="book-page-authors">
              {book.authors.length > 0
                ? book.authors.map((a) => a.name).join(", ")
                : "Author unknown"}
            </Text>
            {book.identificationState === "FALLBACK" && (
              <Alert
                color="orange"
                title="This book was not identified"
                data-testid="identification-alert"
              >
                <Stack gap="xs">
                  <Text size="sm">
                    The model could not identify the book, so the title and
                    authors come from your input, the PDF properties or the file
                    name. Correct them below, or try the identification again.
                  </Text>
                  {book.identificationFailure && (
                    <Text
                      size="xs"
                      c="dimmed"
                      data-testid="identification-failure"
                    >
                      {book.identificationFailure}
                    </Text>
                  )}
                  {book.identificationCallId && (
                    <Anchor
                      component={Link}
                      to={`/system/llm-calls/${book.identificationCallId}`}
                      size="xs"
                    >
                      Failed call
                    </Anchor>
                  )}
                </Stack>
              </Alert>
            )}
            <Group gap="sm" align="center">
              <Button
                size="xs"
                variant="default"
                onClick={() => identifyAgain.mutate()}
                loading={identifyAgain.isPending}
                data-testid="identify-again"
              >
                Identify again
              </Button>
              {identifyAgain.isError && (
                <Text
                  size="sm"
                  c="red"
                  data-testid="identification-retry-error"
                >
                  {identifyAgain.error.message}
                </Text>
              )}
              {identifyAgain.data &&
                identifyAgain.data.book.id === book.id &&
                identifyAgain.data.book.version === book.version && (
                  <Text
                    size="sm"
                    c={
                      identifyAgain.data.outcome === "IDENTIFIED"
                        ? "green"
                        : "orange"
                    }
                    data-testid="identification-outcome"
                  >
                    {identifyAgain.data.outcome === "IDENTIFIED"
                      ? "Identified again."
                      : identifyAgain.data.outcome === "KEPT"
                        ? `The earlier identification was kept: ${identifyAgain.data.message ?? "the model gave no usable answer"}.`
                        : "Not identified; the reason is shown above."}
                  </Text>
                )}
            </Group>
            <Group>
              {actions.map(({ id, component: Section }) => (
                <Section key={id} book={book} />
              ))}
              <Button
                component="a"
                href={bookFileUrl(book.id, true)}
                download
                variant="default"
              >
                Download
              </Button>
            </Group>
            <Text size="sm" c="dimmed" data-testid="book-facts">
              {book.originalFilename} · {book.pageCount} pages ·{" "}
              {formatBytes(book.sizeBytes)} · added{" "}
              {formatInstant(book.createdAt)}
            </Text>
            <Text size="sm" c="dimmed" data-testid="book-indexing-plan">
              Indexing:{" "}
              {book.indexingMode === "BATCH" ? "batch" : "synchronous"}
              {toc ? ` · table of contents on PDF pages ${toc}` : ""}
            </Text>
            <MetadataForm key={book.id} book={book} />
            {body.map(({ id, component: Section }) => (
              <Section key={id} book={book} />
            ))}
          </Stack>
        </Grid.Col>
      </Grid>
    </Stack>
  );
}
