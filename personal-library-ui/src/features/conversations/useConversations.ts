import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type ConversationOrder } from '../../api/client'

export const conversationsKey = ['conversations'] as const
export const conversationKey = (id: string) => ['conversation', id] as const

export function useConversations(filter: { q?: string; order?: ConversationOrder } = {}) {
  return useQuery({
    queryKey: [...conversationsKey, filter.q ?? '', filter.order ?? 'RECENT'],
    queryFn: () => api.conversations(filter),
    select: (list) => list.items,
  })
}

/** Renames a conversation; the title is then the owner's and is never replaced by a generated one. */
export function useRenameConversation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ id, title }: { id: string; title: string }) => api.updateConversation(id, { title }),
    onSuccess: (_, { id }) =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: conversationsKey }),
        queryClient.invalidateQueries({ queryKey: conversationKey(id) }),
      ]),
  })
}

/** Shows another path of the conversation's tree. */
export function useSelectPath(conversationId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (messageId: string) => api.selectPath(conversationId, messageId),
    onSuccess: () =>
      queryClient.invalidateQueries({
        queryKey: conversationKey(conversationId),
      }),
  })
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
  return useQuery({
    queryKey: ['conversation-defaults'],
    queryFn: api.conversationDefaults,
    staleTime: Infinity,
  })
}
