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
