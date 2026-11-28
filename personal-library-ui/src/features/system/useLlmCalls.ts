import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { api, type LlmCallFilter } from '../../api/client'

export const PAGE_SIZE = 25

export function useLlmCalls(filter: LlmCallFilter, offset: number) {
  return useQuery({
    queryKey: ['llm-calls', filter, offset],
    queryFn: () => api.llmCalls(filter, PAGE_SIZE, offset),
    placeholderData: keepPreviousData,
  })
}

export function useLlmCall(id: string) {
  return useQuery({ queryKey: ['llm-calls', id], queryFn: () => api.llmCall(id) })
}

export function usePromptRevision(id: string | null | undefined, enabled: boolean) {
  return useQuery({
    queryKey: ['prompt-revisions', id],
    queryFn: () => api.promptRevision(id as string),
    enabled: enabled && !!id,
  })
}
