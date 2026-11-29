import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../../api/client'

export const conversationsKey = ['conversations'] as const
export const conversationKey = (id: string) => ['conversation', id] as const

export function useConversations() {
  return useQuery({ queryKey: conversationsKey, queryFn: api.conversations, select: (list) => list.items })
}

export function useConversation(id: string | null) {
  return useQuery({
    queryKey: conversationKey(id ?? ''),
    queryFn: () => api.conversation(id ?? ''),
    enabled: id !== null,
  })
}

export function useDeleteConversation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (id: string) => api.deleteConversation(id),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: conversationsKey }),
  })
}

/** What a conversation does where its settings say nothing: the default model of each intent, the relevance filter of each mode. */
export function useConversationDefaults() {
  return useQuery({ queryKey: ['conversation-defaults'], queryFn: api.conversationDefaults, staleTime: Infinity })
}
