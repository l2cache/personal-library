import {
  keepPreviousData,
  useInfiniteQuery,
  useMutation,
  useQuery,
  useQueryClient,
  type InfiniteData,
  type QueryClient,
} from '@tanstack/react-query'
import {
  api,
  type BookCardPage,
  type BookCategories,
  type BookTags,
  type CategoryNode,
  type ReadingState,
  type ReadingStatus,
  type ShelfAction,
  type ShelfTarget,
} from '../../api/client'
import { refreshSmartCollections } from '../../shared/collectionRefresh'
import { queryKeys } from '../../shared/queryKeys'

/**
 * A change of tags or categories alters which books the filtered lists contain, but not what a card shows. The cached
 * lists are marked stale (they reload when next shown) instead of being reloaded while the owner is working elsewhere.
 */
function markListsStale(queryClient: QueryClient) {
  // smart collections are searches over the same tags and categories: their counts and books may change too
  refreshSmartCollections(queryClient)
  return queryClient.invalidateQueries({
    queryKey: queryKeys.bookLists,
    refetchType: 'none',
  })
}

/** The first page of the tag vocabulary, optionally narrowed by a typed text; used for suggestions. */
export function useTagVocabulary(text = '') {
  return useQuery({
    queryKey: queryKeys.tagSuggestions(text),
    queryFn: () => api.tags(text, null, 20),
    select: (d) => d.items,
  })
}

/** The tag vocabulary matching `text`, page by page: the options of the tag filter. */
export function useTagSearch(text: string) {
  return useInfiniteQuery({
    queryKey: queryKeys.tagSearch(text),
    queryFn: ({ pageParam }) => api.tags(text, pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  })
}

/** The tags with these ids (those that exist), to show the names of the ids in the address bar. */
export function useTagsByIds(ids: string[]) {
  return useQuery({
    queryKey: queryKeys.tagsByIds(ids),
    queryFn: () => api.tagsByIds(ids),
    enabled: ids.length > 0,
    select: (d) => d.items,
  })
}

/** The authors with these ids (those that exist), to show the names of the ids in the address bar. */
export function useAuthorsByIds(ids: string[]) {
  return useQuery({
    queryKey: queryKeys.authorsByIds(ids),
    queryFn: () => api.authorsByIds(ids),
    enabled: ids.length > 0,
    select: (d) => d.items,
  })
}

/** The two-level taxonomy with book counts. */
export function useCategories() {
  return useQuery({
    queryKey: queryKeys.categories,
    queryFn: () => api.categories(),
    select: (data) => data.items,
  })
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
  return useQuery({
    queryKey: queryKeys.bookTags(bookId),
    queryFn: () => api.bookTags(bookId),
  })
}

/**
 * Add, remove and restore one tag of a book. Each call touches only that tag on the service, so the screen cannot undo
 * what changed meanwhile; the answer (the tags of the book now) replaces the cached tags.
 */
export function useBookTagActions(bookId: string) {
  const queryClient = useQueryClient()
  const saved = async (state: BookTags) => {
    queryClient.setQueryData(queryKeys.bookTags(bookId), state)
    await Promise.all([markListsStale(queryClient), queryClient.invalidateQueries({ queryKey: queryKeys.tags })])
  }
  return {
    add: useMutation({
      mutationFn: (name: string) => api.addBookTag(bookId, name),
      onSuccess: saved,
    }),
    remove: useMutation({
      mutationFn: (tagId: string) => api.removeBookTag(bookId, tagId),
      onSuccess: saved,
    }),
    restore: useMutation({
      mutationFn: (tagId: string) => api.restoreBookTag(bookId, tagId),
      onSuccess: saved,
    }),
  }
}

export function useBookCategories(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookCategories(bookId),
    queryFn: () => api.bookCategories(bookId),
  })
}

/** Assign, unassign and restore one category of a book; see {@link useBookTagActions}. */
export function useBookCategoryActions(bookId: string) {
  const queryClient = useQueryClient()
  const saved = async (state: BookCategories) => {
    queryClient.setQueryData(queryKeys.bookCategories(bookId), state)
    await Promise.all([markListsStale(queryClient), queryClient.invalidateQueries({ queryKey: queryKeys.categories })])
  }
  return {
    assign: useMutation({
      mutationFn: (id: string) => api.assignBookCategory(bookId, id),
      onSuccess: saved,
    }),
    unassign: useMutation({
      mutationFn: (id: string) => api.unassignBookCategory(bookId, id),
      onSuccess: saved,
    }),
    restore: useMutation({
      mutationFn: (id: string) => api.restoreBookCategory(bookId, id),
      onSuccess: saved,
    }),
  }
}

/** The open category suggestions of a book: shelves the model proposed because none of the owner's fits. */
export function useCategorySuggestions(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookCategorySuggestions(bookId),
    queryFn: () => api.categorySuggestions(bookId),
    select: (d) => d.items,
  })
}

/**
 * Accept (creates the category and assigns the book as the owner's) or dismiss (remembered, not proposed again) one
 * suggestion. The suggestions, the categories of the book and the tree are reloaded afterwards.
 */
export function useCategorySuggestionActions(bookId: string) {
  const queryClient = useQueryClient()
  const done = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: queryKeys.bookCategorySuggestions(bookId) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.bookCategories(bookId) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.categories }),
      markListsStale(queryClient),
    ])
  }
  return {
    accept: useMutation({ mutationFn: (id: string) => api.acceptCategorySuggestion(id), onSuccess: done }),
    dismiss: useMutation({ mutationFn: (id: string) => api.dismissCategorySuggestion(id), onSuccess: done }),
    never: useMutation({ mutationFn: (id: string) => api.neverSuggestCategory(id), onSuccess: done }),
  }
}

/** The proposed shelves (open suggestions grouped by path), all of them: a library has some hundreds at most. */
export function useSuggestedShelves() {
  return useQuery({ queryKey: queryKeys.suggestedShelves, queryFn: () => api.suggestedShelves(500, 0) })
}

/** How many shelves and books wait for review (one shelf fetched). */
export function useSuggestedShelfTotals() {
  return useQuery({
    queryKey: [...queryKeys.suggestedShelves, 'totals'],
    queryFn: () => api.suggestedShelves(1, 0),
    select: (d) => ({ shelves: d.totalShelves, books: d.totalBooks }),
  })
}

/** The first `limit` books of one shelf, fetched when the owner asks to see them; a larger limit shows more. */
export function useShelfBooks(path: string, limit: number, enabled: boolean) {
  return useQuery({
    queryKey: [...queryKeys.shelfBooks(path), limit],
    queryFn: () => api.shelfBooks(path, limit, 0),
    enabled,
    placeholderData: keepPreviousData,
  })
}

/** The service takes at most this many shelves in one accept; a larger selection goes in several requests. */
export const SHELF_BATCH = 50

/** The service returns at most this many books of a shelf in one request. */
export const SHELF_BOOKS_MAX = 1000

/**
 * Accept, dismiss or never-suggest whole shelves. Every book page's suggestions, categories and the tree change, so
 * they are all marked stale along with the shelves.
 */
export function useShelfActions() {
  const queryClient = useQueryClient()
  const done = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: queryKeys.suggestedShelves }),
      queryClient.invalidateQueries({ queryKey: queryKeys.categories }),
      queryClient.invalidateQueries({ queryKey: queryKeys.books, refetchType: 'none' }),
      markListsStale(queryClient),
    ])
  }
  return {
    accept: useMutation({
      mutationFn: async (v: { paths: string[]; target?: ShelfTarget }) => {
        const results: ShelfAction['results'] = []
        for (let i = 0; i < v.paths.length; i += SHELF_BATCH) {
          try {
            results.push(...(await api.acceptShelves(v.paths.slice(i, i + SHELF_BATCH), v.target)).results)
          } catch (e) {
            if (results.length === 0) throw e
            // the earlier batches are committed: report them, and the shelves that were not reached
            const error = e instanceof Error ? e.message : 'The request failed'
            for (const path of v.paths.slice(i)) results.push({ path, categoryId: null, books: 0, error })
            break
          }
        }
        return { results }
      },
      // also after a failure: a request that stopped halfway has changed some shelves
      onSettled: done,
    }),
    dismiss: useMutation({ mutationFn: (paths: string[]) => api.dismissShelves(paths), onSettled: done }),
    never: useMutation({ mutationFn: (paths: string[]) => api.neverSuggestShelves(paths), onSettled: done }),
  }
}

/** What the last classification run of the book found and decided. */
export function useClassification(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookClassification(bookId),
    queryFn: () => api.classification(bookId),
  })
}

/** Classifies the book again; the processing view shows the stage running and the tags follow when it is done. */
export function useReclassify(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (force: boolean) => api.reclassify(bookId, force),
    onSuccess: () =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: queryKeys.bookProcessing(bookId) }),
        queryClient.invalidateQueries({ queryKey: queryKeys.bookClassification(bookId) }),
      ]),
  })
}

export function useReadingState(bookId: string) {
  return useQuery({
    queryKey: queryKeys.bookReadingState(bookId),
    queryFn: () => api.readingState(bookId),
  })
}

/** Writes the new reading state into the card of the book in every cached page of the grid, and nothing else. */
function updateCachedCard(queryClient: QueryClient, bookId: string, state: ReadingState) {
  queryClient.setQueriesData<InfiniteData<BookCardPage>>({ queryKey: queryKeys.bookLists }, (data) => {
    if (!data) return data
    return {
      ...data,
      pages: data.pages.map((page) => ({
        ...page,
        items: page.items.map((card) =>
          card.id === bookId
            ? {
                ...card,
                favorite: state.favorite,
                readingStatus: state.readingStatus,
              }
            : card,
        ),
      })),
    }
  })
}

/**
 * Sets the favourite flag or the reading status of one book. The card in the cached pages of the grid is updated in
 * place with the answer (no page is reloaded); the lists are marked stale, because a filtered list may now contain
 * other books, and reload when next shown.
 */
export function useSetReadingState(bookId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (patch: { favorite?: boolean; readingStatus?: ReadingStatus }) => api.setReadingState(bookId, patch),
    onSuccess: async (saved) => {
      queryClient.setQueryData(queryKeys.bookReadingState(bookId), saved)
      updateCachedCard(queryClient, bookId, saved)
      await markListsStale(queryClient)
    },
  })
}

/** Create, rename, move, reorder and delete categories; the tree is reloaded afterwards. */
export function useCategoryActions() {
  const queryClient = useQueryClient()
  const done = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: queryKeys.categories }),
      queryClient.invalidateQueries({ queryKey: queryKeys.books }),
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
    shift: useMutation({
      mutationFn: (v: { id: string; direction: 'UP' | 'DOWN' }) => api.shiftCategory(v.id, v.direction),
      onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.categories }),
    }),
    remove: useMutation({
      mutationFn: (id: string) => api.deleteCategory(id),
      onSuccess: done,
    }),
  }
}

/** The authors of the library matching `text` with their book counts, by sort name, page by page. */
export function useAuthors(text = '') {
  return useInfiniteQuery({
    queryKey: queryKeys.authorList(text),
    queryFn: ({ pageParam }) => api.authors(text, pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  })
}

export function useAuthor(id: string) {
  return useQuery({
    queryKey: queryKeys.author(id),
    queryFn: () => api.author(id),
  })
}
