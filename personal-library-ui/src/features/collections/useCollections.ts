import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../shared/queryKeys'
import { api, type Collection, type CollectionKind, type CriteriaBody } from '../../api/client'

/**
 * What a change of one collection's books touches: the lists (counts), that collection's own page and the collections
 * of the book. Other collections are not refetched.
 */
function refreshMembership(queryClient: QueryClient, collectionId: string, bookId: string) {
  return Promise.all([
    queryClient.invalidateQueries({ queryKey: queryKeys.collectionLists }),
    queryClient.invalidateQueries({ queryKey: queryKeys.collection(collectionId) }),
    queryClient.invalidateQueries({ queryKey: queryKeys.collectionBooks(collectionId) }),
    queryClient.invalidateQueries({ queryKey: queryKeys.bookCollections(bookId) }),
  ])
}

/** The collections by name with their current book counts; `kind` narrows the list. */
export function useCollections(kind?: CollectionKind) {
  return useQuery({
    queryKey: queryKeys.collectionList(kind ?? 'all'),
    queryFn: () => api.collections(kind),
    select: (data) => data.items,
  })
}

export function useCollection(id: string) {
  return useQuery({
    queryKey: queryKeys.collection(id),
    queryFn: () => api.collection(id),
  })
}

/** The books of a collection, page by page, in the collection's own order. */
export function useCollectionBooks(id: string) {
  return useInfiniteQuery({
    queryKey: queryKeys.collectionBooks(id),
    queryFn: ({ pageParam }) => api.collectionBooks(id, pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  })
}

/** The manual collections that hold a book. */
export function useBookCollections(bookId: string, enabled = true) {
  return useQuery({
    queryKey: queryKeys.bookCollections(bookId),
    queryFn: () => api.bookCollections(bookId),
    select: (data) => data.items,
    enabled,
  })
}

/** Put one book into, or take it out of, one manual collection. Each call touches only that membership. */
export function useMembershipActions(bookId: string) {
  const queryClient = useQueryClient()
  const done = (_: unknown, collectionId: string) => refreshMembership(queryClient, collectionId, bookId)
  return {
    add: useMutation({
      mutationFn: (collectionId: string) => api.addToCollection(collectionId, bookId),
      onSuccess: done,
    }),
    remove: useMutation({
      mutationFn: (collectionId: string) => api.removeFromCollection(collectionId, bookId),
      onSuccess: done,
    }),
  }
}

/** Move a book inside a manual collection, or take it out (used on the collection page). */
export function useCollectionOrder(collectionId: string) {
  const queryClient = useQueryClient()
  return {
    move: useMutation({
      mutationFn: (v: { bookId: string; position: number }) => api.addToCollection(collectionId, v.bookId, v.position),
      onSuccess: (_c, v) => refreshMembership(queryClient, collectionId, v.bookId),
    }),
    remove: useMutation({
      mutationFn: (bookId: string) => api.removeFromCollection(collectionId, bookId),
      onSuccess: (_c, bookId) => refreshMembership(queryClient, collectionId, bookId),
    }),
  }
}

/**
 * Create, change and delete collections. A change of a collection refetches the lists and that collection; deleting
 * one first removes its queries, so its page does not refetch a collection that is gone ("not found" flash).
 */
export function useCollectionActions() {
  const queryClient = useQueryClient()
  return {
    create: useMutation({
      mutationFn: (v: { name: string; kind: CollectionKind; description?: string; criteria?: CriteriaBody }) =>
        api.createCollection(v),
      onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.collectionLists }),
    }),
    update: useMutation({
      mutationFn: (v: {
        id: string
        /** The version the change is based on (`If-Match`). */
        version: number
        name?: string
        description?: string
        criteria?: CriteriaBody
      }) => api.updateCollection(v.id, { name: v.name, description: v.description, criteria: v.criteria }, v.version),
      onSuccess: (_c, v) =>
        Promise.all([
          queryClient.invalidateQueries({ queryKey: queryKeys.collectionLists }),
          queryClient.invalidateQueries({ queryKey: queryKeys.collection(v.id) }),
          queryClient.invalidateQueries({ queryKey: queryKeys.collectionBooks(v.id) }),
        ]),
    }),
    remove: useMutation({
      mutationFn: (id: string) => api.deleteCollection(id),
      onSuccess: (_r, id) => {
        queryClient.removeQueries({ queryKey: queryKeys.collection(id) })
        queryClient.removeQueries({ queryKey: queryKeys.collectionBooks(id) })
        return queryClient.invalidateQueries({ queryKey: queryKeys.collectionLists })
      },
    }),
  }
}

/** How many references of a smart collection's criteria no longer exist. */
export function danglingCount(collection: Collection): number {
  const d = collection.dangling
  return d.authorIds.length + d.tagIds.length + d.categoryIds.length
}
