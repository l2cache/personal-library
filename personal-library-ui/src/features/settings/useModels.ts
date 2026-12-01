import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type ModelTestRequest } from '../../api/client'

export function useModelsOverview() {
  return useQuery({ queryKey: ['models'], queryFn: api.modelsOverview })
}

export function usePrompts() {
  return useQuery({ queryKey: ['prompts'], queryFn: api.prompts })
}

/** Runs the ping prompt through a vendor; the new row shows up in the call log. */
export function useTestModel() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (request: ModelTestRequest) => api.testModel(request),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['llm-calls'] }),
  })
}

/** The models a question can be answered with: the catalog entries of the generation role. */
export function useGenerationModels() {
  return useQuery({
    queryKey: ['models'],
    queryFn: api.modelsOverview,
    select: (overview) => overview.models.filter((m) => m.roles.includes('generation')),
  })
}

/** Sets (or, without a model choice, clears) the runtime switch of a role; the answer is the new overview. */
export function useSwitchRole() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ role, choice }: { role: string; choice: { vendor: string; model: string } | null }) =>
      choice ? api.switchRole(role, choice.vendor, choice.model) : api.clearRoleSwitch(role),
    onSuccess: (overview) => queryClient.setQueryData(['models'], overview),
  })
}
