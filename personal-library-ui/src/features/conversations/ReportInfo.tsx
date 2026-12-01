import { Alert, Badge, Button, Collapse, Group, List, Stack, Text } from '@mantine/core'
import { useState } from 'react'
import type { AnswerReport, MessageSnapshot, SearchQuery } from '../../api/client'
import { EXCLUSION_LABEL } from '../search/scope'
import { retrievalLine } from './settingsDiff'

type Note = AnswerReport['notes'][number]

export const NOTE_TEXT: Record<Note, string> = {
  QUERY_TRUNCATED: 'The question was longer than the search can use and was shortened.',
  FULL_TEXT_TERMS_LIMITED: 'Only the first words of the question were used for the word search.',
  BIBLIOGRAPHY_INCLUDED_BY_SCOPE: 'Bibliographies were searched because the scope asked for them.',
  PUBLISHER_MATTER_INCLUDED_BY_SCOPE: 'Publisher pages were searched because the scope asked for them.',
  NO_RELEVANT_PASSAGE_IN_BOOKS: 'No passage of the books bears on the question.',
  RELEVANCE_PARTLY_UNJUDGED: 'The relevance of some passages could not be judged; they were kept.',
  RELEVANCE_UNAVAILABLE: 'The relevance check was not available; all passages found were used.',
  BOOKS_EXCLUDED: 'Some books of the scope could not be searched (see below).',
  RELEVANCE_CANDIDATES_BOUNDED: 'Only the best candidates were judged for relevance.',
  RERANKER_UNAVAILABLE: 'The reranker was not available; the passages are in the order of the plain search.',
}

const GROUNDING_TEXT = {
  STRICT_LIBRARY: 'Strict library',
  LIBRARY_FIRST: 'Library first',
  GENERAL: 'General',
}

/** The query the passages were searched with, when it is not the question as typed. */
export function SearchLine({ search }: { search: SearchQuery | null | undefined }) {
  if (!search || search.source === 'TYPED') return null
  return (
    <Text size="xs" c="dimmed" data-testid="search-query">
      {search.source === 'CONDENSED'
        ? `Searched for: ${search.used}`
        : `The question could not be condensed${search.reason ? ` (${search.reason})` : ''}; searched as typed.`}
    </Text>
  )
}

/**
 * What the owner must not miss about an answer, always visible: a failed support check, the answer that rests on no
 * passage at all, a scope that could not be used.
 */
export function ReportAlerts({ report }: { report: AnswerReport | null | undefined }) {
  if (!report) return null
  return (
    <Stack gap={6} data-testid="report-alerts">
      {report.outcome === 'NO_MATCHES' && (
        <Alert color="yellow" p="xs" data-testid="report-no-matches">
          No passage of the chosen books was found for this question.
        </Alert>
      )}
      {report.outcome === 'SCOPE_UNUSABLE' && (
        <Alert color="red" p="xs" data-testid="report-scope-unusable">
          The chosen books cannot be searched right now.
        </Alert>
      )}
      {report.weakEvidence && (
        <Alert color="yellow" p="xs" data-testid="report-weak-evidence">
          The passages found were kept only to give the answer something to work with; the relevance check judged none
          of them to bear on the question.
        </Alert>
      )}
      {report.summaryScope && (
        <Alert color="blue" p="xs" data-testid="report-summary-scope">
          This summary reads {report.summaryScope.shown} of the {report.summaryScope.total} stored summaries of the book's
          sections, spread evenly over it; the sections whose summary was not read are not described.
        </Alert>
      )}
      {report.support?.status === 'UNAVAILABLE' && (
        <Alert color="orange" p="xs" title="Support check UNAVAILABLE" data-testid="report-support-unavailable">
          {report.support.repaired || report.support.flaggedFirst > 0
            ? 'The check could not be completed'
            : 'The claims of this answer were not checked against the passages'}
          {report.support.reason ? `: ${report.support.reason}` : '.'}
        </Alert>
      )}
      {report.support?.status === 'PARTIAL' && (
        <Alert color="yellow" p="xs" title="Claim check incomplete" data-testid="report-support-partial">
          {report.support.unchecked} sentence
          {report.support.unchecked === 1 ? ' was' : 's were'} not checked
          {report.support.reason ? `: ${report.support.reason}` : '.'}
        </Alert>
      )}
    </Stack>
  )
}

/** How an answer was made, folded away: scope and its exclusions, books without evidence, relevance, support check, settings. */
export function ReportDetails({
  report,
  snapshot,
}: {
  report: AnswerReport | null | undefined
  snapshot: MessageSnapshot | null | undefined
}) {
  const [open, setOpen] = useState(false)
  if (!report && !snapshot) return null
  const ignored = Object.keys(snapshot?.model.ignored ?? {})
  const excluded = snapshot?.scope.excluded ?? []
  const answeredBy = snapshot?.answer?.answeringModel ?? snapshot?.model.willAnswer
  return (
    <Stack gap={4} data-testid="report-info">
      <Group>
        <Button variant="subtle" size="compact-xs" onClick={() => setOpen((v) => !v)} data-testid="report-toggle">
          {open ? 'Hide details' : 'How this was answered'}
        </Button>
      </Group>
      <Collapse expanded={open}>
        <Stack gap={6} pl="xs" data-testid="report-details">
          {snapshot && (
            <Stack gap={2} data-testid="report-snapshot">
              <Text size="sm">
                <b>Grounding:</b> {GROUNDING_TEXT[snapshot.grounding]}
                {snapshot.intent === 'EXPLAIN' ? ' · explained in plain language' : ''}
              </Text>
              <Text size="sm">
                <b>Model:</b> {snapshot.model.vendor}/{snapshot.model.model}
                {snapshot.model.effortApplied ? ` · effort ${snapshot.model.effortApplied}` : ''}
                {snapshot.model.temperatureApplied != null ? ` · temperature ${snapshot.model.temperatureApplied}` : ''}
              </Text>
              {answeredBy && (
                <Text size="sm" data-testid="report-answering-model">
                  <b>Answered by:</b> {answeredBy}
                </Text>
              )}
              {ignored.length > 0 && (
                <Text size="sm" c="orange.8" data-testid="report-ignored">
                  Ignored by the model: {ignored.join(', ')}
                  {snapshot.model.temperature != null && ignored.includes('temperature')
                    ? ` (the temperature ${snapshot.model.temperature} was not sent)`
                    : ''}
                  .
                </Text>
              )}
              <Text size="sm" data-testid="report-retrieval">
                <b>Retrieval:</b> {retrievalLine(snapshot.retrieval)}
              </Text>
              <Text size="sm">
                <b>Books consulted:</b> {snapshot.scope.bookCount}
                {snapshot.scope.section ? ' (one chapter or section)' : ''}
              </Text>
            </Stack>
          )}
          {excluded.length > 0 && (
            <Stack gap={2} data-testid="report-excluded">
              <Text size="sm" fw={500}>
                Not consulted
              </Text>
              <List size="sm">
                {excluded.map((e) => (
                  <List.Item key={e.bookId}>
                    {e.title ?? 'A book'} — {EXCLUSION_LABEL[e.reason]}
                  </List.Item>
                ))}
              </List>
            </Stack>
          )}
          {report && report.booksWithoutEvidence.length > 0 && (
            <Text size="sm" data-testid="report-without-evidence">
              <b>No evidence found in:</b> {report.booksWithoutEvidence.map((b) => b.title).join('; ')}
            </Text>
          )}
          {report && (
            <Text size="sm" data-testid="report-passages">
              {report.passageCount} passage
              {report.passageCount === 1 ? '' : 's'} used
              {report.droppedPassages > 0 ? `, ${report.droppedPassages} dropped as not relevant` : ''}.
            </Text>
          )}
          {report?.relevance && report.relevance.requested && !report.relevance.applied && (
            <Text size="sm" c="orange.8" data-testid="report-relevance-unavailable">
              Relevance unavailable
              {report.relevance.reason ? `: ${report.relevance.reason}` : ''}.
            </Text>
          )}
          {report?.rerank && report.rerank.requested && !report.rerank.applied && (
            <Text size="sm" c="orange.8" data-testid="report-rerank-unavailable">
              Reranker unavailable
              {report.rerank.reason ? `: ${report.rerank.reason}` : ''}.
            </Text>
          )}
          {report?.support && report.support.status !== 'UNAVAILABLE' && (
            <Text size="sm" data-testid="report-support">
              {report.support.status === 'SKIPPED'
                ? 'Claim check: not needed, there was nothing to check against the passages.'
                : `Claim check: ${report.support.checkedSentences} sentences checked, ${report.support.flaggedFirst} flagged${report.support.repaired ? ', repaired once' : ''}${report.support.unchecked > 0 ? `, ${report.support.unchecked} not checked` : ''}${report.support.applied > 0 ? `; ${report.support.applied} sentences apply the books to your problem and are not from them` : ''}.`}
            </Text>
          )}
          {report && !report.support && snapshot && snapshot.grounding !== 'STRICT_LIBRARY' && (
            <Text size="sm" data-testid="report-support">
              Claim check: not run in this grounding mode.
            </Text>
          )}
          {report && report.unsourced.length > 0 && (
            <Text size="sm" data-testid="report-unsourced">
              {report.unsourced.length} sentence
              {report.unsourced.length === 1 ? '' : 's'} state something without naming a source.
            </Text>
          )}
          {snapshot?.search && snapshot.search.source !== 'TYPED' && (
            <Text size="sm" data-testid="report-search">
              <b>Searched for:</b> {snapshot.search.used}
            </Text>
          )}
          {report && report.unknownLabels.length > 0 && (
            <Text size="sm" c="dimmed" data-testid="report-unknown-labels">
              Markers of passages that do not exist were removed: {report.unknownLabels.join(', ')}.
            </Text>
          )}
          {report?.notes.map((note) => (
            <Badge key={note} variant="light" color="gray" tt="none" data-testid="report-note">
              {NOTE_TEXT[note]}
            </Badge>
          ))}
        </Stack>
      </Collapse>
    </Stack>
  )
}
