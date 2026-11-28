import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { api, type LlmCallFilter } from '../../api/client'

export const PAGE_SIZE = 25

export function useLlmCalls(filter: LlmCallFilter, cursor: string | null) {
  return useQuery({
    queryKey: ['llm-calls', filter, cursor],
    queryFn: () => api.llmCalls(filter, PAGE_SIZE, cursor),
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

/** All stored revisions of a prompt, the active one flagged; used to compare a call's revision with the file now. */
export function usePromptRevisions(promptId: string | null | undefined, enabled: boolean) {
  return useQuery({
    queryKey: ['prompt-revisions-of', promptId],
    queryFn: () => api.promptRevisions(promptId as string),
    enabled: enabled && !!promptId,
  })
}
