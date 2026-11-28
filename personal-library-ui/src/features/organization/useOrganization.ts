import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { api, type CategoryNode, type ReadingStatus } from '../../api/client'

/** What changes the cards of the grid (favourite, reading status, tags, categories): every cached list is reloaded. */
function refreshLists(queryClient: QueryClient) {
  return queryClient.invalidateQueries({ queryKey: ['books', 'list'] })
}

/** The tag vocabulary, optionally narrowed by a typed text; used for suggestions and the filter. */
export function useTagVocabulary(text = '') {
  return useQuery({ queryKey: ['tags', text], queryFn: () => api.tags(text), select: (data) => data.items })
}

/** The two-level taxonomy with book counts. */
export function useCategories() {
  return useQuery({ queryKey: ['categories'], queryFn: () => api.categories(), select: (data) => data.items })
}

/** A category's name with its parent's, "Science / Physics". */
export function categoryPath(tree: CategoryNode[], id: string): string {
  for (const top of tree) {
    if (top.id === id) return top.name
    const sub = top.children.find((c) => c.id === id)
    if (sub) return `${top.name} / ${sub.name}`
  }
  return id
}

export function useBookTags(bookId: string) {
  return useQuery({ queryKey: ['books', bookId, 'tags'], queryFn: () => api.bookTags(bookId), select: (d) => d.tags })
}

/** Makes the given names the tags the book shows; the cached tags, the vocabulary and the grid follow. */
export function useSetBookTags(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (names: string[]) => api.setBookTags(bookId, names),
    onSuccess: async (saved) => {
      queryClient.setQueryData(['books', bookId, 'tags'], saved)
      await Promise.all([refreshLists(queryClient), queryClient.invalidateQueries({ queryKey: ['tags'] })])
    },
  })
}

export function useBookCategories(bookId: string) {
  return useQuery({
    queryKey: ['books', bookId, 'categories'],
    queryFn: () => api.bookCategories(bookId),
    select: (d) => d.categories,
  })
}

export function useSetBookCategories(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (ids: string[]) => api.setBookCategories(bookId, ids),
    onSuccess: async (saved) => {
      queryClient.setQueryData(['books', bookId, 'categories'], saved)
      await Promise.all([refreshLists(queryClient), queryClient.invalidateQueries({ queryKey: ['categories'] })])
    },
  })
}

export function useReadingState(bookId: string) {
  return useQuery({ queryKey: ['books', bookId, 'reading-state'], queryFn: () => api.readingState(bookId) })
}

/** Sets the favourite flag or the reading status of one book; the grid and the book page follow. */
export function useSetReadingState(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (patch: { favorite?: boolean; readingStatus?: ReadingStatus }) => api.setReadingState(bookId, patch),
    onSuccess: async (saved) => {
      queryClient.setQueryData(['books', bookId, 'reading-state'], saved)
      await refreshLists(queryClient)
    },
  })
}

/** Create, rename, move and delete categories; the tree is reloaded afterwards. */
export function useCategoryActions() {
  const queryClient = useQueryClient()
  const done = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['categories'] }),
      queryClient.invalidateQueries({ queryKey: ['books'] }),
    ])
  }
  return {
    create: useMutation({
      mutationFn: (v: { name: string; parentId?: string }) => api.createCategory(v.name, v.parentId),
      onSuccess: done,
    }),
    rename: useMutation({
      mutationFn: (v: { id: string; name: string }) => api.renameCategory(v.id, v.name),
      onSuccess: done,
    }),
    move: useMutation({
      mutationFn: (v: { id: string; parentId: string | null }) => api.moveCategory(v.id, v.parentId),
      onSuccess: done,
    }),
    remove: useMutation({ mutationFn: (id: string) => api.deleteCategory(id), onSuccess: done }),
  }
}

/** The authors of the library with their book counts, by sort name, page by page. */
export function useAuthors(text = '') {
  return useInfiniteQuery({
    queryKey: ['authors', 'list', text],
    queryFn: ({ pageParam }) => api.authors(text, pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  })
}

export function useAuthor(id: string) {
  return useQuery({ queryKey: ['authors', 'one', id], queryFn: () => api.author(id) })
}
