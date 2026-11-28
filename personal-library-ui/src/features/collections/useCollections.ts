import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../shared/queryKeys'
import { api, type Collection, type CollectionKind, type CriteriaBody } from '../../api/client'

/** Collection counts, lists and the books of smart collections can all change; everything under `collections`. */
function refresh(queryClient: QueryClient, bookId?: string) {
  return Promise.all([
    queryClient.invalidateQueries({ queryKey: queryKeys.collections }),
    bookId
      ? queryClient.invalidateQueries({
          queryKey: queryKeys.bookCollections(bookId),
        })
      : undefined,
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
  const done = () => refresh(queryClient, bookId)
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
  const done = () => refresh(queryClient)
  return {
    move: useMutation({
      mutationFn: (v: { bookId: string; position: number }) => api.addToCollection(collectionId, v.bookId, v.position),
      onSuccess: done,
    }),
    remove: useMutation({
      mutationFn: (bookId: string) => api.removeFromCollection(collectionId, bookId),
      onSuccess: async (_c, bookId) => refresh(queryClient, bookId),
    }),
  }
}

/** Create, change and delete collections. */
export function useCollectionActions() {
  const queryClient = useQueryClient()
  const done = () => refresh(queryClient)
  return {
    create: useMutation({
      mutationFn: (v: { name: string; kind: CollectionKind; description?: string; criteria?: CriteriaBody }) =>
        api.createCollection(v),
      onSuccess: done,
    }),
    update: useMutation({
      mutationFn: (v: { id: string; name?: string; description?: string; criteria?: CriteriaBody }) =>
        api.updateCollection(v.id, v),
      onSuccess: done,
    }),
    remove: useMutation({
      mutationFn: (id: string) => api.deleteCollection(id),
      onSuccess: done,
    }),
  }
}

/** How many references of a smart collection's criteria no longer exist. */
export function danglingCount(collection: Collection): number {
  const d = collection.dangling
  return d.authorIds.length + d.tagIds.length + d.categoryIds.length
}
