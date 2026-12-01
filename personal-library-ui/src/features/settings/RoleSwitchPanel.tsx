import { Alert, Badge, Group, NativeSelect, Stack, Table, Text, Title } from '@mantine/core'
import { ApiProblem, type ModelsOverview, type RoleEffect } from '../../api/client'
import { useSwitchRole } from './useModels'

const DEFAULT_CHOICE = ''

function choicesOf(overview: ModelsOverview, role: string) {
  return overview.models
    .filter((m) => m.roles.includes(role))
    .map((m) => ({ value: `${m.vendor}/${m.model}`, label: `${m.vendor} / ${m.model}` }))
}

function Effect({ effect }: { effect: RoleEffect }) {
  if (effect.problem != null) {
    return <Text c="red">No vendor can answer: {effect.problem}</Text>
  }
  return (
    <Group gap={6}>
      <Text>
        {effect.vendor} / {effect.model}
      </Text>
      {effect.substituted && (
        <Badge color="yellow" variant="light" title={effect.substitutionReason ?? undefined}>
          substituted
        </Badge>
      )}
    </Group>
  )
}

/** Chooses the vendor of the generation and classification roles at runtime, and shows what that comes to per role. */
export function RoleSwitchPanel({ overview }: { overview: ModelsOverview }) {
  const switchRole = useSwitchRole()
  return (
    <Stack>
      <Title order={4}>Vendor per role</Title>
      <Text size="sm" c="dimmed">
        The choice replaces the vendor every prompt or decision file of the role asks for, until it is set back to the
        default. Decision thresholds follow the answering vendor.
      </Text>
      {switchRole.isError && (
        <Alert color="red" data-testid="role-switch-error">
          {switchRole.error instanceof ApiProblem ? switchRole.error.message : 'The switch could not be made.'}
        </Alert>
      )}
      <Table data-testid="role-effects">
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Role</Table.Th>
            <Table.Th>Files request</Table.Th>
            <Table.Th>Use instead</Table.Th>
            <Table.Th>Requested</Table.Th>
            <Table.Th>Answered by</Table.Th>
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {overview.roleEffects.map((effect) => {
            const current =
              effect.switchVendor != null ? `${effect.switchVendor}/${effect.switchModel}` : DEFAULT_CHOICE
            return (
              <Table.Tr key={effect.role} data-testid={`role-${effect.role}`}>
                <Table.Td>{effect.role}</Table.Td>
                <Table.Td>
                  {effect.fileVendor} / {effect.fileModel}
                </Table.Td>
                <Table.Td>
                  <NativeSelect
                    aria-label={`Vendor for ${effect.role}`}
                    data-testid={`role-select-${effect.role}`}
                    value={current}
                    disabled={switchRole.isPending}
                    data={[
                      { value: DEFAULT_CHOICE, label: 'Default (the files decide)' },
                      ...choicesOf(overview, effect.role),
                    ]}
                    onChange={(event) => {
                      const value = event.currentTarget.value
                      const [vendor = '', ...model] = value.split('/')
                      switchRole.mutate({
                        role: effect.role,
                        choice: value === DEFAULT_CHOICE ? null : { vendor, model: model.join('/') },
                      })
                    }}
                  />
                  {effect.switchSource === 'configuration' && (
                    <Text size="xs" c="dimmed">
                      set by the configuration
                    </Text>
                  )}
                </Table.Td>
                <Table.Td>
                  {effect.requestedVendor} / {effect.requestedModel}
                </Table.Td>
                <Table.Td data-testid={`role-effect-${effect.role}`}>
                  <Effect effect={effect} />
                </Table.Td>
              </Table.Tr>
            )
          })}
        </Table.Tbody>
      </Table>
    </Stack>
  )
}
