import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../../api/client'

const key = ['embedding-spaces']

/** The embedding spaces; looked at again every few seconds while a switch is under way. */
export function useEmbeddingSpaces() {
  return useQuery({
    queryKey: key,
    queryFn: api.embeddingSpaces,
    refetchInterval: (query) => (query.state.data?.backfillingKey ? 3000 : false),
  })
}

export function useActivateSpace() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ vendor, model }: { vendor: string; model: string }) => api.activateEmbeddingSpace(vendor, model),
    onSuccess: (spaces) => queryClient.setQueryData(key, spaces),
  })
}

export function useCancelSwitch() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => api.cancelEmbeddingSwitch(),
    onSuccess: (spaces) => queryClient.setQueryData(key, spaces),
  })
}

/** Deletes the vectors of an inactive space; the answer carries the overview after the deletion. */
export function useDeleteSpace() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ vendor, model }: { vendor: string; model: string }) => api.deleteEmbeddingSpace(vendor, model),
    onSuccess: (result) => queryClient.setQueryData(key, result.overview),
    onError: () => queryClient.invalidateQueries({ queryKey: key }),
  })
}
