import { Alert, Anchor, Badge, Button, Center, Group, Loader, Stack, Table, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import type { ModelTestResult } from '../../api/client'
import { formatDuration } from '../../shared/format'
import { RoleSwitchPanel } from './RoleSwitchPanel'
import { useModelsOverview, useTestModel } from './useModels'

function TestOutcome({ result }: { result: ModelTestResult }) {
  if (!result.ok) {
    return (
      <Alert color="red" title="Test failed" data-testid="test-result">
        {result.errorCode}: {result.error}
      </Alert>
    )
  }
  return (
    <Alert color="green" title="Test passed" data-testid="test-result">
      <Stack gap={2}>
        <Text>
          Answer: <b>{result.text}</b> from {result.vendor} / {result.model}
          {result.substituted && (
            <>
              {' '}
              <Badge color="yellow" variant="light">
                substituted
              </Badge>{' '}
              (requested {result.vendorRequested} / {result.modelRequested})
            </>
          )}
        </Text>
        <Text size="sm">
          {result.inputTokens} tokens in, {result.outputTokens} out, {formatDuration(result.latencyMs ?? 0)}, prompt
          version {result.promptVersion}.{' '}
          {result.callId && (
            <Anchor component={Link} to={`/system/llm-calls/${result.callId}`}>
              Open the call
            </Anchor>
          )}
        </Text>
      </Stack>
    </Alert>
  )
}

/** Vendor availability per role, substitutions, the model catalog and a test call per generation vendor. */
export function ModelsPanel() {
  const overview = useModelsOverview()
  const test = useTestModel()

  if (overview.isPending) {
    return (
      <Center mih={160}>
        <Loader />
      </Center>
    )
  }
  if (overview.isError) {
    return <Alert color="red">The model configuration could not be loaded.</Alert>
  }
  const o = overview.data
  const roleLabel = (role: string) => role.charAt(0).toUpperCase() + role.slice(1)

  return (
    <Stack>
      <Group justify="space-between">
        <Title order={3}>Models</Title>
        <Text size="sm" c="dimmed">
          Model profile {o.profile}
          {o.strictVendors ? ', strict vendors' : ''}
        </Text>
      </Group>

      <Table data-testid="vendor-table">
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Vendor</Table.Th>
            <Table.Th>API key</Table.Th>
            <Table.Th>Roles</Table.Th>
            <Table.Th />
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {o.vendors.map((vendor) => (
            <Table.Tr key={vendor.key}>
              <Table.Td>{vendor.key}</Table.Td>
              <Table.Td>
                {vendor.credentialsPresent ? (
                  <Badge color="green">present</Badge>
                ) : (
                  <Badge color="gray">absent</Badge>
                )}
              </Table.Td>
              <Table.Td>
                <Group gap={6}>
                  {vendor.roles.map((role) => (
                    <Badge key={role.role} color={role.available ? 'green' : 'gray'} variant="light">
                      {roleLabel(role.role)}: {role.available ? 'available' : 'unavailable'}
                    </Badge>
                  ))}
                </Group>
              </Table.Td>
              <Table.Td>
                <Group gap="xs" wrap="nowrap">
                  {vendor.roles.some((role) => role.role === 'generation') && (
                    <Button
                      size="xs"
                      variant="light"
                      loading={test.isPending && test.variables?.vendor === vendor.key && test.variables?.role === 'generation'}
                      aria-label={`Test model ${vendor.key}`}
                      onClick={() => test.mutate({ role: 'generation', vendor: vendor.key })}
                    >
                      Test model
                    </Button>
                  )}
                  {vendor.roles.some((role) => role.role === 'classification') && (
                    <Button
                      size="xs"
                      variant="light"
                      loading={
                        test.isPending && test.variables?.vendor === vendor.key && test.variables?.role === 'classification'
                      }
                      aria-label={`Test decisions ${vendor.key}`}
                      onClick={() => test.mutate({ role: 'classification', vendor: vendor.key })}
                    >
                      Test decisions
                    </Button>
                  )}
                </Group>
              </Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
      {test.isError && <Alert color="red">The test call could not be made.</Alert>}
      {test.isSuccess && <TestOutcome result={test.data} />}

      <RoleSwitchPanel overview={o} />

      <Title order={4}>Classification decisions</Title>
      {o.classification.problem != null ? (
        <Alert color="red" data-testid="classification-status">
          No vendor can answer decisions: {o.classification.problem}
        </Alert>
      ) : (
        <Text size="sm" data-testid="classification-status">
          Decision files request {o.classification.vendorRequested} / <b>{o.classification.modelRequested}</b> (the
          model is pinned in each file, so thresholds stay calibrated). Answered by {o.classification.vendor} /{' '}
          {o.classification.model}
          {o.classification.substituted && (
            <>
              {' '}
              <Badge color="yellow" variant="light">
                substituted
              </Badge>
            </>
          )}
          {o.classification.source === 'role-switch' && (
            <>
              {' '}
              <Badge variant="light">role switch</Badge>
            </>
          )}
          .
        </Text>
      )}

      <Title order={4}>Substitutions</Title>
      <Text size="sm" c="dimmed">
        Used only while the requested vendor has no API key; a rejected key is never substituted.
      </Text>
      {o.substitutions.length === 0 && <Text size="sm">None configured.</Text>}
      {o.substitutions.length > 0 && (
        <Table data-testid="substitution-table">
          <Table.Tbody>
            {o.substitutions.map((s) => (
              <Table.Tr key={s.vendor}>
                <Table.Td>{s.vendor}</Table.Td>
                <Table.Td>
                  becomes {s.substituteVendor} / {s.substituteModel}
                </Table.Td>
                <Table.Td>
                  {s.active ? (
                    <Badge color="yellow">in effect</Badge>
                  ) : (
                    <Badge color="gray" variant="light">
                      not needed
                    </Badge>
                  )}
                </Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      )}
      {o.roleSwitches.length > 0 && (
        <Text size="sm">
          Role switches:{' '}
          {o.roleSwitches.map((r) => `${r.role} uses ${r.vendor} / ${r.model} (${r.source})`).join('; ')}
        </Text>
      )}

      <Title order={4}>Model catalog</Title>
      <Table data-testid="model-catalog">
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Vendor / model</Table.Th>
            <Table.Th>Roles</Table.Th>
            <Table.Th>Effort</Table.Th>
            <Table.Th>Temperature</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {o.models.map((m) => (
            <Table.Tr key={`${m.vendor}/${m.model}`}>
              <Table.Td>
                {m.vendor} / {m.model}
              </Table.Td>
              <Table.Td>{m.roles.join(', ')}</Table.Td>
              <Table.Td>{m.supportsEffort ? m.effortLevels.join(', ') : 'not supported'}</Table.Td>
              <Table.Td>{m.supportsTemperature ? 'supported' : 'not supported'}</Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
    </Stack>
  )
}
