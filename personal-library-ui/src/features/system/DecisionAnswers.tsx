import { Badge, Group, Progress, Stack, Table, Text, Title } from '@mantine/core'
import type { LlmCallDetail } from '../../api/client'

type Json = Record<string, unknown>

const isRecord = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value)
const number = (value: unknown): number | null => (typeof value === 'number' ? value : null)
const percent = (value: number | null) => (value == null ? '-' : `${Math.round(value * 100)} %`)

function Probabilities({ labels, values }: { labels: string[]; values: number[] }) {
  return (
    <Stack gap={2}>
      {labels.map((label, index) => (
        <Group key={label} gap="xs" wrap="nowrap">
          <Text size="xs" w={140} truncate>
            {label}
          </Text>
          <Progress value={(values[index] ?? 0) * 100} w={120} size="sm" aria-label={`${label} probability`} />
          <Text size="xs">{percent(values[index] ?? 0)}</Text>
        </Group>
      ))}
    </Stack>
  )
}

/** The chosen option or level of one answer and, below it, the probabilities. */
function Answer({ answer, question }: { answer: Json; question: Json | undefined }) {
  if (answer.refused === true) {
    return (
      <Text size="sm" c="orange">
        Refused{typeof answer.reason === 'string' && answer.reason ? `: ${answer.reason}` : ''}
      </Text>
    )
  }
  if (answer.failed === true) {
    return (
      <Text size="sm" c="red">
        Failed ({String(answer.code ?? '')}): {String(answer.reason ?? '')}
      </Text>
    )
  }
  const type = answer.type
  if (type === 'yes-no') {
    return (
      <Text size="sm">
        probability of yes {percent(number(answer.probability))}
        {answer.confidentNo === true ? ' - confident no' : ''}
      </Text>
    )
  }
  if (type === 'choice' && isRecord(answer.probabilities)) {
    const options = Object.keys(answer.probabilities)
    return (
      <Stack gap={4}>
        <Text size="sm">
          <b>{String(answer.option)}</b> (confidence {percent(number(answer.confidence))})
          {answer.abstained === true && ' - the abstain option'}
          {answer.local === true && ' - decided locally, not by the model'}
        </Text>
        <Probabilities labels={options} values={options.map((o) => number((answer.probabilities as Json)[o]) ?? 0)} />
      </Stack>
    )
  }
  if (type === 'score' && Array.isArray(answer.probabilities)) {
    const levels = isRecord(question) && Array.isArray(question.levels) ? (question.levels as Json[]) : []
    const labels = (answer.probabilities as unknown[]).map((_, i) => `${i}: ${String(levels[i]?.label ?? '')}`.trim())
    return (
      <Stack gap={4}>
        <Text size="sm">
          level <b>{String(answer.levelLabel)}</b> (score {number(answer.value)?.toFixed(2)}, confidence{' '}
          {percent(number(answer.confidence))})
        </Text>
        <Probabilities labels={labels} values={(answer.probabilities as unknown[]).map((v) => number(v) ?? 0)} />
      </Stack>
    )
  }
  return null
}

/**
 * What a decision asked and what it was told: per question the typed answer with its probabilities, the threshold
 * applied and whether it was accepted, and the requested model next to the one that answered.
 */
export function DecisionAnswers({ call }: { call: LlmCallDetail }) {
  const answers = isRecord(call.result) && isRecord(call.result.answers) ? call.result.answers : null
  if (!answers) return null
  const questions = Array.isArray(call.request.questions) ? (call.request.questions as Json[]) : []
  const byKey = new Map(questions.map((q) => [String(q.key), q]))
  const thresholds = isRecord(call.parameters.thresholds) ? call.parameters.thresholds : {}
  const split = typeof call.parameters.split === 'string' ? call.parameters.split : null

  return (
    <Stack gap="xs" data-testid="decision-answers">
      <Group justify="space-between">
        <Title order={4}>Decision</Title>
        <Text size="sm" c="dimmed" data-testid="decision-models">
          requested {call.vendorRequested} / {call.modelRequested}, answered by {call.vendor} / {call.model}
          {split && split !== '1/1' ? `, request ${split}` : ''}
        </Text>
      </Group>
      <Table>
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Question</Table.Th>
            <Table.Th>Answer</Table.Th>
            <Table.Th>Threshold</Table.Th>
            <Table.Th />
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {Object.entries(answers).map(([key, value]) => {
            const answer = isRecord(value) ? value : {}
            const question = byKey.get(key)
            const threshold = isRecord(thresholds[key]) ? (thresholds[key] as Json) : {}
            const accepted = answer.accepted === true
            return (
              <Table.Tr key={key} data-testid={`decision-answer-${key}`}>
                <Table.Td>
                  <Text size="sm" fw={500}>
                    {key}
                  </Text>
                  <Text size="xs" c="dimmed">
                    {String(answer.type ?? '')}
                    {typeof question?.instructions === 'string' ? ` - ${question.instructions}` : ''}
                  </Text>
                </Table.Td>
                <Table.Td>
                  <Answer answer={answer} question={question} />
                </Table.Td>
                <Table.Td>
                  <Text size="sm">
                    accept at {percent(number(threshold.acceptAt))}
                    {number(threshold.rejectAt) != null ? `, reject at ${percent(number(threshold.rejectAt))}` : ''}
                    {number(threshold.minLevel) != null ? `, min level ${String(threshold.minLevel)}` : ''}
                    {typeof threshold.abstain === 'string' ? `, abstain ${threshold.abstain}` : ''}
                  </Text>
                </Table.Td>
                <Table.Td>
                  <Badge color={accepted ? 'green' : 'gray'} variant={accepted ? 'filled' : 'light'}>
                    {accepted ? 'accepted' : 'not accepted'}
                  </Badge>
                </Table.Td>
              </Table.Tr>
            )
          })}
        </Table.Tbody>
      </Table>
    </Stack>
  )
}
