import { Alert, Anchor, Badge, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { kindLabel, pageText, useSections } from './useSections'

/** The chapters and sections of a book with their printed and PDF pages; each links into the reader. */
export function ContentsPanel({ bookId }: { bookId: string }) {
  const query = useSections(bookId)
  if (query.isPending) return <Loader size="sm" />
  if (query.isError) {
    return (
      <Alert color="red" title="Contents unavailable" data-testid="contents-error">
        {query.error.message}
      </Alert>
    )
  }
  const { source, sections } = query.data
  if (sections.length === 0) return null
  return (
    <Stack gap="xs" data-testid="contents-panel">
      <Group justify="space-between">
        <Title order={4}>Contents</Title>
        <Text size="sm" c="dimmed" data-testid="contents-source">
          {sourceText(source ?? null)}
        </Text>
      </Group>
      <Table withRowBorders={false} verticalSpacing={2}>
        <Table.Tbody>
          {sections.map((section) => {
            const kind = kindLabel(section)
            return (
              <Table.Tr key={section.id} data-testid="contents-row">
                <Table.Td pl={`${(section.level - 1) * 20}px`}>
                  {section.pdfPageStart == null ? (
                    <Text size="sm" c="dimmed">
                      {section.title}
                    </Text>
                  ) : (
                    <Anchor component={Link} size="sm" to={`/books/${bookId}/read?page=${section.pdfPageStart}`}>
                      {section.title}
                    </Anchor>
                  )}{' '}
                  {kind && (
                    <Badge size="xs" variant="light" color="gray">
                      {kind}
                    </Badge>
                  )}
                </Table.Td>
                <Table.Td w={170}>
                  <Text size="xs" c="dimmed" data-testid="contents-page">
                    {pageText(section)}
                  </Text>
                </Table.Td>
              </Table.Tr>
            )
          })}
        </Table.Tbody>
      </Table>
    </Stack>
  )
}

function sourceText(source: string | null): string {
  switch (source) {
    case 'TOC':
      return 'From the table of contents'
    case 'OUTLINE':
      return 'From the PDF outline'
    case 'HEADINGS':
      return 'From the headings in the text'
    case 'SYNTHETIC':
      return 'No contents found: blocks of pages'
    default:
      return ''
  }
}
