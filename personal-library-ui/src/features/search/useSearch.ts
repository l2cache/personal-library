import { useMutation, useQuery } from '@tanstack/react-query'
import { api, type PassageSearchRequest, type ScopeDocument } from '../../api/client'
import { isComplete } from './scope'

/**
 * What a scope means right now. A collection is evaluated when this runs, so the answer is never kept: it is asked
 * again whenever the component mounts or the scope changes.
 */
export function useScopeResolution(scope: ScopeDocument) {
  return useQuery({
    queryKey: ['scope-resolution', JSON.stringify(scope)],
    queryFn: () => api.resolveScope(scope),
    enabled: isComplete(scope),
    staleTime: 0,
    gcTime: 0,
  })
}

export function useSearchPassages() {
  return useMutation({ mutationFn: (request: PassageSearchRequest) => api.searchPassages(request) })
}
